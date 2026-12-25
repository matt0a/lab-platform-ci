import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import {
  afterEach,
  beforeAll,
  beforeEach,
  describe,
  expect,
  it,
  vi,
  type MockInstance,
} from 'vitest'

import type { Me } from '@/api/auth'
import { announceSignedIn } from '@/api/identity'
import { sessionStore } from '@/api/session'
import { clearEntryMemory } from '@/features/forms/entryMemory'
import { jsonResponse, problem, resetSession, sentRequests, signIn } from '@/test/fakeApi'
import { ME_FIXTURES, type SeededLogin } from '@/test/meFixtures'
import { glucoseRun, LOTS, stubQcBackend, type QcBackendOptions } from '@/test/qcBackend'
import { formatTime } from '@/lib/format'
import { renderRoute } from '@/test/renderRoute'
import { asRead } from '@/test/text'

import { PERSONAL_DATA_HINT } from './correctiveActionForm'

/*
 * Corrective actions on the QC runs list (plan S2.9b): only lab heads see
 * the control, only on runs whose review is open; the dialog has the
 * personal-data hint under its text box; recording an action closes the
 * run in the list; a refused action keeps the dialog and the text. Data
 * entry is offered the new run form instead. Synthetic runs only.
 */

const HOUR = 3_600_000
/** 18 Nov 2026, 12:00 in Guyana: the fake's last day. */
const NOW = new Date('2026-11-18T16:00:00Z')
const RUN = '10 Nov 2026, 07:30'
const ACTION_NAME = `Record corrective action: glucose run of ${RUN}`

function asMe(me: Me, options: Partial<QcBackendOptions> = {}) {
  const backend = stubQcBackend({ me, ...options })
  const expiresAt = new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString()
  signIn(`test-token-${me.username}`, expiresAt)
  return backend
}

const asUser = (login: SeededLogin, options: Partial<QcBackendOptions> = {}) =>
  asMe(ME_FIXTURES[login], options)

async function openList(path = '/d/haem-chem/qc') {
  renderRoute(path)
  await screen.findByRole('heading', { level: 1, name: 'Quality control' }, { timeout: 5_000 })
  await screen.findByRole('table', { name: /^QC runs in / }, { timeout: 5_000 })
  return userEvent.setup()
}

async function row(dateTime: string) {
  const header = await screen.findByRole(
    'rowheader',
    { name: (name) => asRead(name) === dateTime },
    { timeout: 5_000 },
  )
  return header.closest('tr') as HTMLElement
}

const actionButton = () =>
  screen.findByRole('button', { name: (name) => asRead(name) === ACTION_NAME }, { timeout: 5_000 })

// Several journeys type text and wait for saves: room for a busy machine (coverage on).
describe('corrective actions on /d/$dept/qc', { timeout: 30_000 }, () => {
  beforeAll(async () => {
    await import('./QcRunsPage')
  }, 60_000)

  let consoleError: MockInstance
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(NOW)
    resetSession()
    clearEntryMemory()
    consoleError = vi.spyOn(console, 'error')
  })
  afterEach(() => {
    expect(consoleError).not.toHaveBeenCalled()
    resetSession()
    clearEntryMemory()
    vi.unstubAllGlobals()
    vi.useRealTimers()
    vi.restoreAllMocks()
  })

  it('data entry sees no corrective-action control, and is offered "Enter QC run" with the test filter', async () => {
    const backend = asUser('haemchem.entry')
    await openList('/d/haem-chem/qc?test=glucose')
    const open = await row(RUN)
    expect(within(open).getByText('Open')).toHaveAttribute('data-slot', 'badge')
    expect(screen.queryByRole('button', { name: /Record corrective action/ })).toBeNull()
    expect(screen.getByRole('link', { name: 'Enter QC run' })).toHaveAttribute(
      'href',
      '/d/haem-chem/qc/new?test=glucose',
    )
    // No corrective-action saves are looked for.
    expect(sentRequests(backend).filter((request) => request.url.includes('/operations'))).toEqual(
      [],
    )
  })

  it('the Director sees neither the control nor "Enter QC run"', async () => {
    asUser('director')
    await openList()
    await row(RUN)
    expect(screen.queryByRole('button', { name: /Record corrective action/ })).toBeNull()
    expect(screen.queryByRole('link', { name: 'Enter QC run' })).toBeNull()
  })

  it('a lab head has the control on every open run and nowhere else', async () => {
    asUser('haemchem.head')
    await openList()
    await actionButton()
    const rows = screen.getAllByRole('row').slice(1)
    for (const tableRow of rows) {
      const open = within(tableRow).queryByText('Open') !== null
      expect(
        within(tableRow).queryAllByRole('button', { name: /^Record corrective action: / }),
      ).toHaveLength(open ? 1 : 0)
    }
    expect(screen.getAllByRole('button', { name: /^Record corrective action: / }).length).toBe(
      rows.filter((tableRow) => within(tableRow).queryByText('Open') !== null).length,
    )
  })

  it('recording an action closes the run in the list', async () => {
    const backend = asUser('haemchem.head')
    const user = await openList()
    await user.click(await actionButton())

    const dialog = await screen.findByRole('dialog', { name: 'Record corrective action' })
    expect(dialog).toHaveAccessibleDescription(
      /^Glucose run of 10\s+Nov\s+2026, 07:30, rejected \(Level 2: 1-3s, 1-2s\)\. Recording what was done closes the run’s review\.$/,
    )
    const text = within(dialog).getByRole('textbox', {
      name: 'What was done (up to 1,000 characters)',
    })
    // The personal-data hint, under the text box (S2.6b privacy review).
    // With the running count of the characters left (S2.9b UI review).
    expect(text).toHaveAccessibleDescription(`${PERSONAL_DATA_HINT} 1,000 characters left.`)
    expect(PERSONAL_DATA_HINT).toBe(
      'QC information only. Do not enter patient names, contact details, patient codes or accession numbers.',
    )

    // Nothing typed: the problem is listed, nothing is sent.
    await user.click(within(dialog).getByRole('button', { name: 'Record corrective action' }))
    const summary = await within(dialog).findByRole('region', { name: 'There is a problem' })
    expect(summary).toHaveTextContent('Describe what was done about the rejected run.')
    expect(backend.creates).toHaveLength(0)

    const status = () =>
      within(dialog)
        .getAllByRole('status')
        .find((element) => element.closest('[data-slot="save-status"]'))
    expect(status()).toHaveTextContent('Not saved: fix the problems listed at the top of the form.')
    const typed = '  Recalibrated the analyser and re-ran both levels; within limits.  '
    await user.type(text, typed)
    // The "Not saved" line goes as soon as the text changes; the count follows the text.
    expect(status()?.textContent).toBe('')
    expect(text).toHaveAccessibleDescription(
      `${PERSONAL_DATA_HINT} ${1000 - typed.length} characters left.`,
    )
    await user.click(within(dialog).getByRole('button', { name: 'Record corrective action' }))

    const recorded = await screen.findByText(`Corrective action recorded: glucose run of ${RUN}`, {
      normalizer: asRead,
    })
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    await waitFor(() => expect(recorded.closest('[tabindex="-1"]')).toHaveFocus())
    // A past event, with its time: the list below says what the review is now.
    expect(recorded.closest('[data-outcome="corrective-action"]')).toHaveTextContent(
      'Recorded at 12:00. This closed the run’s review.',
    )
    // One create under a key of its own kind, with the text trimmed.
    expect(backend.creates).toHaveLength(1)
    expect(backend.creates[0]!.path).toBe(
      `/api/v1/qc/runs/${glucoseRun('2026-11-10').id}/corrective-actions`,
    )
    expect(backend.creates[0]!.body).toEqual({
      action: 'Recalibrated the analyser and re-ran both levels; within limits.',
    })
    expect(backend.operations.operations()[0]).toMatchObject({
      kind: 'qc_corrective_action',
      key: backend.creates[0]!.key,
    })
    // The list is read again: the run's review is Closed and the control is gone.
    await waitFor(async () => {
      const closed = await row(RUN)
      expect(within(closed).getByText('Closed')).toHaveAttribute('data-slot', 'badge')
      expect(within(closed).queryByRole('button')).toBeNull()
    })
    await waitFor(() => expect(backend.operations.operations()[0]!.acknowledgedAt).not.toBeNull())
  })

  it('an action refused because the review is no longer open says to close the window, and offers no save', async () => {
    const backend = asUser('haemchem.head', {
      actionWork: () => ({
        status: 409,
        body: {
          status: 409,
          title: 'Review not open',
          detail: 'Only a rejected run with an open review can be closed.',
        },
      }),
    })
    const user = await openList()
    await user.click(await actionButton())
    const dialog = await screen.findByRole('dialog', { name: 'Record corrective action' })
    const text = within(dialog).getByRole('textbox')
    await user.type(text, 'Re-ran the controls.')
    await user.click(within(dialog).getByRole('button', { name: 'Record corrective action' }))

    const summary = await within(dialog).findByRole('region', { name: 'There is a problem' })
    expect(summary).toHaveTextContent(
      'This run’s review has already been closed. Close this window to see the updated list.',
    )
    expect(
      within(dialog)
        .getAllByRole('status')
        .find((element) => element.closest('[data-slot="save-status"]')),
    ).toHaveTextContent(
      /^Not saved \(the corrective action for the glucose run of 10 Nov 2026, 07:30\): this run’s review has already been closed/,
    )
    expect(text).toHaveValue('Re-ran the controls.')
    // Nothing left to record: no save button, and Cancel reads Close.
    expect(within(dialog).queryByRole('button', { name: 'Record corrective action' })).toBeNull()
    await waitFor(() =>
      expect(backend.operations.operations()[0]).toMatchObject({ status: 'ABANDONED' }),
    )
    await user.click(within(dialog).getByRole('button', { name: 'Close' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    // The row's button may be gone: focus goes to the list's row count (UI review, round 2).
    await waitFor(() => expect(document.querySelector('[data-slot="qc-summary"]')).toHaveFocus())
  })

  it('after an action is recorded, a problem with the next one never names the one saved (UI review, round 2)', async () => {
    asUser('haemchem.head')
    const user = await openList()
    await user.click(await actionButton())
    let dialog = await screen.findByRole('dialog', { name: 'Record corrective action' })
    await user.type(within(dialog).getByRole('textbox'), 'Re-ran the controls.')
    await user.click(within(dialog).getByRole('button', { name: 'Record corrective action' }))
    await screen.findByText(`Corrective action recorded: glucose run of ${RUN}`, {
      normalizer: asRead,
    })
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())

    // Another run, nothing typed: the problem is about this form only.
    const other = await screen.findByRole('button', {
      name: (name) => asRead(name) === 'Record corrective action: glucose run of 5 Nov 2026, 07:30',
    })
    await waitFor(() => expect(other).toBeEnabled())
    await user.click(other)
    dialog = await screen.findByRole('dialog', { name: 'Record corrective action' })
    await user.click(within(dialog).getByRole('button', { name: 'Record corrective action' }))
    await within(dialog).findByRole('region', { name: 'There is a problem' })
    const status = within(dialog)
      .getAllByRole('status')
      .find((element) => element.closest('[data-slot="save-status"]'))
    expect(status?.textContent).toBe('Not saved: fix the problems listed at the top of the form.')
    // The notice of the action recorded before has gone with the new dialog.
    expect(
      screen.queryByText(`Corrective action recorded: glucose run of ${RUN}`, {
        normalizer: asRead,
      }),
    ).toBeNull()
  })

  it('while its save is on its way the dialog cannot be closed, and keeps the focus (UI review)', async () => {
    let release: () => void = () => {}
    const held = new Promise<void>((resolve) => {
      release = resolve
    })
    const backend = asUser('haemchem.head', {
      hold: (request) =>
        request.method === 'POST' && request.url.endsWith('/corrective-actions') ? held : undefined,
    })
    const user = await openList()
    await user.click(await actionButton())
    const dialog = await screen.findByRole('dialog', { name: 'Record corrective action' })
    const text = within(dialog).getByRole('textbox')
    await user.type(text, 'Re-ran the controls.')
    const submit = within(dialog).getByRole('button', { name: 'Record corrective action' })
    await user.click(submit)
    await waitFor(() =>
      expect(
        sentRequests(backend).filter(
          (request) => request.method === 'POST' && request.url.endsWith('/corrective-actions'),
        ),
      ).toHaveLength(1),
    )

    // Saving: read-only text, inactive buttons, no close button; focus stays on the button.
    expect(text).toHaveAttribute('readonly')
    expect(submit).toHaveAttribute('aria-disabled', 'true')
    expect(submit).toHaveFocus()
    // Nothing to cancel any more: Close, inactive while the save is on its way.
    expect(within(dialog).queryByRole('button', { name: 'Cancel' })).toBeNull()
    const cancel = within(dialog).getByRole('button', { name: 'Close' })
    expect(cancel).toHaveAttribute('aria-disabled', 'true')
    await user.keyboard('{Escape}')
    await user.click(cancel)
    expect(screen.getByRole('dialog', { name: 'Record corrective action' })).toBe(dialog)
    // A press outside (on the dimmed backdrop): the browser's mousedown would move focus to the
    // page before the dialog hears of it, so it is stopped there (S2.16, UI review S2.9b round 3).
    submit.focus()
    const overlay = document.querySelector<HTMLElement>('[data-slot="dialog-overlay"]')!
    expect(fireEvent.mouseDown(overlay)).toBe(false)
    expect(submit).toHaveFocus()
    expect(screen.getByRole('dialog', { name: 'Record corrective action' })).toBe(dialog)
    // A second press sends nothing more.
    await user.click(submit)

    release()
    await screen.findByText(`Corrective action recorded: glucose run of ${RUN}`, {
      normalizer: asRead,
    })
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(backend.creates).toHaveLength(1)
  })

  it('a press outside when nothing is being saved is not stopped', async () => {
    asUser('haemchem.head')
    const user = await openList()
    await user.click(await actionButton())
    await screen.findByRole('dialog', { name: 'Record corrective action' })
    const overlay = document.querySelector<HTMLElement>('[data-slot="dialog-overlay"]')!
    expect(fireEvent.mouseDown(overlay)).toBe(true)
  })

  describe('an unknown save that resolves after the dialog was closed (S2.16)', () => {
    /** Lose the answer, close the dialog: the list shows "Save status unknown". */
    async function closedWhileUnknown(options: Partial<QcBackendOptions> = {}) {
      const backend = asUser('haemchem.head', options)
      backend.network.push('lose-response')
      const user = await openList()
      await user.click(await actionButton())
      const dialog = await screen.findByRole('dialog', { name: 'Record corrective action' })
      await user.type(within(dialog).getByRole('textbox'), 'Re-ran the controls.')
      await user.click(within(dialog).getByRole('button', { name: 'Record corrective action' }))
      await within(dialog).findByRole('region', { name: 'Save status unknown' })
      await user.click(within(dialog).getByRole('button', { name: 'Close' }))
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
      const unknown = screen.getByRole('region', { name: 'Save status unknown' })
      return {
        user,
        backend,
        checkNow: within(unknown).getByRole('button', { name: 'Check now' }),
      }
    }

    async function recordedNotice() {
      const recorded = await screen.findByText(
        `Corrective action recorded: glucose run of ${RUN}`,
        { normalizer: asRead },
      )
      const alert = recorded.closest('[data-outcome="corrective-action"]')!
      // Announced either way.
      expect(alert).toHaveAttribute('role', 'status')
      return alert.parentElement!
    }

    it('focus in the vanishing "Save status unknown" notice moves to the "Corrective action recorded" notice', async () => {
      const { user, checkNow } = await closedWhileUnknown()
      await user.click(checkNow)
      const notice = await recordedNotice()
      await waitFor(() => expect(notice).toHaveFocus())
      expect(notice).toHaveAttribute('tabindex', '-1')
      // A ring on any focus, as the saved groups (S2.16 code review round 2).
      expect(notice).toHaveClass('focus:outline-2', 'focus:outline-offset-2', 'focus:outline-focus')
    })

    it('focus on the page itself moves to the notice', async () => {
      const { checkNow } = await closedWhileUnknown()
      ;(document.activeElement as HTMLElement | null)?.blur()
      expect(document.activeElement).toBe(document.body)
      // A click that moves no focus (the retry could equally come from the timer).
      fireEvent.click(checkNow)
      const notice = await recordedNotice()
      await waitFor(() => expect(notice).toHaveFocus())
    })

    it('focus on the submitted run’s own button, which goes once the run is closed, moves to the notice (browser review B2)', async () => {
      const { checkNow } = await closedWhileUnknown()
      // Close returned focus to the run's own "Record corrective action" button.
      const ownButton = await actionButton()
      await waitFor(() => expect(ownButton).toHaveFocus())
      fireEvent.click(checkNow)
      const notice = await recordedNotice()
      await waitFor(() => expect(notice).toHaveFocus())
      // The run reads Closed and its button has gone; the focus is still on the notice.
      await waitFor(() => expect(ownButton).not.toBeInTheDocument())
      expect(notice).toHaveFocus()
      expect(document.activeElement).not.toBe(document.body)
    })

    it('focus on another run’s link stays where it is', async () => {
      const { checkNow } = await closedWhileUnknown()
      const ownRow = (await actionButton()).closest('tr')!
      const otherLink = screen
        .getAllByRole('link')
        .find((link) => link.closest('tr') !== null && link.closest('tr') !== ownRow)!
      otherLink.focus()
      expect(otherLink).toHaveFocus()
      fireEvent.click(checkNow)
      const notice = await recordedNotice()
      await waitFor(() =>
        expect(screen.queryByRole('region', { name: 'Save status unknown' })).toBeNull(),
      )
      expect(notice).not.toHaveFocus()
      expect(otherLink).toHaveFocus()
    })

    /**
     * The backstop running: the save settled while focus was on an element of the page's own
     * (`holder`, not the run's button), with the list's re-read held so the run's button stays.
     */
    async function backstopRunning(beforeSettling: () => void = () => {}) {
      let holdRuns = false
      let releaseRuns: () => void = () => {}
      const runsHeld = new Promise<void>((resolve) => {
        releaseRuns = resolve
      })
      const { checkNow } = await closedWhileUnknown({
        hold: (request) =>
          holdRuns &&
          request.method === 'GET' &&
          new URL(request.url).pathname === '/api/v1/qc/runs'
            ? runsHeld
            : undefined,
      })
      const holder = document.createElement('button')
      holder.textContent = 'Passing control'
      document.getElementById('main-content')!.append(holder)
      holder.focus()
      holdRuns = true
      beforeSettling()
      fireEvent.click(checkNow)
      const notice = await recordedNotice()
      expect(holder).toHaveFocus()
      return { notice, holder, releaseRuns }
    }

    /** Let the page's MutationObserver callbacks run. */
    const settle = () => act(async () => {})

    it('a backstop: when the element that held focus goes before the list is read again, the notice takes the focus', async () => {
      const { notice, holder, releaseRuns } = await backstopRunning()
      holder.remove()
      await waitFor(() => expect(notice).toHaveFocus())
      releaseRuns()
    })

    it('the element and the run’s button going in the same change: the notice still takes the focus', async () => {
      const { notice, holder, releaseRuns } = await backstopRunning()
      // As when the list read again drops the whole run (a "review: open" filter): from the
      // backstop's view the run's button and the element go in one change.
      const ownButton = await actionButton()
      ownButton.removeAttribute('data-action-run')
      holder.remove()
      await waitFor(() => expect(notice).toHaveFocus())
      releaseRuns()
    })

    it('after the backstop has moved focus once, a later click on the background is left alone', async () => {
      const { notice, holder, releaseRuns } = await backstopRunning()
      holder.remove()
      await waitFor(() => expect(notice).toHaveFocus())
      // A deliberate click on the background, then the page changes: not pulled back.
      notice.blur()
      expect(document.activeElement).toBe(document.body)
      document.getElementById('main-content')!.append(document.createElement('div'))
      await settle()
      expect(document.activeElement).toBe(document.body)
      releaseRuns()
    })

    it('a click on the page background while the backstop runs is respected: focus is not moved', async () => {
      const { notice, holder, releaseRuns } = await backstopRunning()
      // A deliberate click on the background: focus is on the page, its holder still there.
      holder.blur()
      expect(document.activeElement).toBe(document.body)
      document.getElementById('main-content')!.append(document.createElement('div'))
      await settle()
      expect(notice).not.toHaveFocus()
      // The list read again (the run's button goes): still not moved.
      releaseRuns()
      await waitFor(async () =>
        expect(
          screen.queryByRole('button', { name: (name) => asRead(name) === ACTION_NAME }),
        ).toBeNull(),
      )
      await settle()
      expect(document.activeElement).toBe(document.body)
      holder.remove()
    })

    it('opening another run’s dialog ends the backstop', async () => {
      const observe = vi.spyOn(MutationObserver.prototype, 'observe')
      const disconnect = vi.spyOn(MutationObserver.prototype, 'disconnect')
      const { holder, releaseRuns } = await backstopRunning()
      // The backstop's own observer: the whole page, added and removed elements only (Testing
      // Library's waitFor also watches attributes and text).
      const watching = observe.mock.contexts.filter((_observer, index) => {
        const [target, options] = observe.mock.calls[index]!
        return (
          target === document.body &&
          options?.childList === true &&
          options.subtree === true &&
          !options.attributes &&
          !options.characterData
        )
      })
      expect(watching).toHaveLength(1)
      expect(disconnect.mock.contexts).not.toContain(watching[0])
      fireEvent.click(
        screen.getByRole('button', {
          name: (name) =>
            asRead(name) === 'Record corrective action: glucose run of 5 Nov 2026, 07:30',
        }),
      )
      await screen.findByRole('dialog', { name: 'Record corrective action' })
      expect(disconnect.mock.contexts).toContain(watching[0])
      releaseRuns()
      holder.remove()
    })

    it('the backstop stops after 15 s (a list that is never read again)', async () => {
      const { notice, holder, releaseRuns } = await backstopRunning(() => {
        vi.useFakeTimers({
          toFake: ['setTimeout', 'clearTimeout', 'Date'],
          shouldAdvanceTime: true,
        })
        vi.setSystemTime(NOW)
      })
      act(() => {
        vi.advanceTimersByTime(15_000)
      })
      holder.remove()
      await settle()
      expect(document.activeElement).toBe(document.body)
      expect(notice).not.toHaveFocus()
      releaseRuns()
    })

    it('focus elsewhere on the page stays where it is', async () => {
      const { checkNow } = await closedWhileUnknown()
      const elsewhere = screen.getAllByRole('combobox')[0]!
      elsewhere.focus()
      expect(elsewhere).toHaveFocus()
      fireEvent.click(checkNow)
      const notice = await recordedNotice()
      // Settled, and the focus never moved.
      await waitFor(() =>
        expect(screen.queryByRole('region', { name: 'Save status unknown' })).toBeNull(),
      )
      expect(notice).not.toHaveFocus()
      expect(elsewhere).toHaveFocus()
    })
  })

  it('the dialog is modal, named and described (S3.6)', async () => {
    asUser('haemchem.head')
    const user = await openList()
    await user.click(await actionButton())
    const dialog = await screen.findByRole('dialog', { name: 'Record corrective action' })
    expect(dialog).toHaveAttribute('aria-modal', 'true')
    expect(dialog).toHaveAccessibleDescription(/Recording what was done closes the run’s review\.$/)
  })

  it('Escape closes the dialog and focus returns to the run’s button', async () => {
    asUser('haemchem.head')
    const user = await openList()
    const button = await actionButton()
    await user.click(button)
    await screen.findByRole('dialog', { name: 'Record corrective action' })
    await user.keyboard('{Escape}')
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    await waitFor(() => expect(button).toHaveFocus())
  })

  it('while one run’s action is saving, no other run’s dialog opens, and a late "Not saved" goes back to that run with its own text (Codex round 1)', async () => {
    const runA = glucoseRun('2026-11-10')
    const backend = asUser('haemchem.head', {
      actionWork: (runId) =>
        runId === runA.id
          ? {
              status: 409,
              body: {
                status: 409,
                title: 'Review not open',
                detail: 'Only a rejected run with an open review can be closed.',
              },
            }
          : undefined,
    })
    backend.network.push('lose-request')
    const user = await openList()
    const buttonA = await actionButton()
    await user.click(buttonA)
    let dialog = await screen.findByRole('dialog', { name: 'Record corrective action' })
    await user.type(within(dialog).getByRole('textbox'), 'Text about the 10 Nov run.')
    await user.click(within(dialog).getByRole('button', { name: 'Record corrective action' }))
    const actionPosts = () =>
      sentRequests(backend).filter(
        (request) => request.method === 'POST' && request.url.endsWith('/corrective-actions'),
      )
    await waitFor(() => expect(actionPosts()).toHaveLength(1))

    // A's request was lost: status unknown. Its dialog may be closed now (the save goes on).
    await within(dialog).findByRole('region', { name: 'Save status unknown' })
    expect(dialog).toHaveTextContent('Closing this window does not stop the save.')
    await user.click(within(dialog).getByRole('button', { name: 'Close' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    const unknown = screen.getByRole('region', { name: 'Save status unknown' })
    expect(screen.getByText('Other runs can be recorded once it is saved.')).toBeVisible()
    // B's button does not open another dialog while A's outcome is unknown.
    const buttonB = screen.getByRole('button', {
      name: (name) => asRead(name) === 'Record corrective action: glucose run of 5 Nov 2026, 07:30',
    })
    expect(buttonB).toBeDisabled()
    await user.click(buttonB)
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(buttonA).toBeEnabled()

    // A's retry is refused: its own dialog opens again, with its own text and the reason.
    await user.click(within(unknown).getByRole('button', { name: 'Check now' }))
    dialog = await screen.findByRole('dialog', { name: 'Record corrective action' })
    expect(dialog).toHaveAccessibleDescription(/^Glucose run of 10\s+Nov\s+2026, 07:30, rejected/)
    expect(within(dialog).getByRole('textbox')).toHaveValue('Text about the 10 Nov run.')
    expect(
      await within(dialog).findByRole('region', { name: 'There is a problem' }),
    ).toHaveTextContent('This run’s review has already been closed.')
    // Settled: the other runs' buttons work again, and opening B starts empty.
    await waitFor(() => expect(within(dialog).getByRole('textbox')).not.toHaveAttribute('readonly'))
    await user.keyboard('{Escape}')
    await waitFor(() => expect(buttonB).toBeEnabled())
    await user.click(buttonB)
    dialog = await screen.findByRole('dialog', { name: 'Record corrective action' })
    expect(dialog).toHaveAccessibleDescription(/^Glucose run of 5\s+Nov\s+2026, 07:30/)
    expect(within(dialog).getByRole('textbox')).toHaveValue('')
    expect(backend.creates.map((create) => create.path)).toEqual([
      `/api/v1/qc/runs/${runA.id}/corrective-actions`,
      `/api/v1/qc/runs/${runA.id}/corrective-actions`,
    ])
  })

  it('a replayed action after the run was reopened says when it closed the review, not that it is closed now', async () => {
    const backend = asUser('haemchem.head')
    backend.network.push('lose-response')
    const user = await openList()
    await user.click(await actionButton())
    const dialog = await screen.findByRole('dialog', { name: 'Record corrective action' })
    await user.type(within(dialog).getByRole('textbox'), 'Re-ran the controls.')
    await user.click(within(dialog).getByRole('button', { name: 'Record corrective action' }))
    const unknown = await within(dialog).findByRole('region', { name: 'Save status unknown' })

    // A later reading reopened the run before the retry; the retry gets the stored answer.
    const runA = glucoseRun('2026-11-10')
    backend.reviews.set(runA.id, 'OPEN')
    await user.click(within(unknown).getByRole('button', { name: 'Check now' }))
    const recorded = await screen.findByText(`Corrective action recorded: glucose run of ${RUN}`, {
      normalizer: asRead,
    })
    const notice = recorded.closest('[data-outcome="corrective-action"]') as HTMLElement
    expect(notice).toHaveTextContent('Recorded at 12:00. This closed the run’s review.')
    expect(notice).not.toHaveTextContent(/review is closed/)
    // The list says what the review is now.
    await waitFor(async () => expect(within(await row(RUN)).getByText('Open')).toBeVisible())
    expect(backend.creates.map((create) => create.key)).toEqual([
      backend.creates[0]!.key,
      backend.creates[0]!.key,
    ])
  })

  it('waits for an earlier corrective action still being sent; "Cancel the earlier save" cancels it (M1.5d)', async () => {
    const backend = asUser('haemchem.head')
    // Another window of this lab head is still sending a corrective action: its lease is fresh.
    const { key } = backend.operations.issue('haemchem.head', 'qc_corrective_action', 'haem-chem')
      .body as { key: string }
    const user = await openList()
    const line = await screen.findByText(
      /^An earlier save of yours, started at \d{2}:\d{2}, is still being sent\. Waiting for it…$/,
      undefined,
      { timeout: 5_000 },
    )
    expect(line).toHaveAttribute('role', 'status')
    const cancel = screen.getByRole('button', { name: 'Cancel the earlier save' })
    expect(cancel).toHaveAccessibleDescription(
      'Cancelling stops the earlier save unless it has already gone through. You will be told here what happened to it.',
    )
    expect(screen.queryByRole('dialog')).toBeNull()

    await user.click(cancel)
    const earlier = await screen.findByRole('group', { name: 'Earlier saves' })
    // Cancelled by the button: it points at the window that may still show it (UI review of 8 Dec).
    expect(earlier).toHaveTextContent(
      /^Your corrective action started at \d{2}:\d{2} was cancelled, so it was not saved\. If another window still shows it, record it there\. Otherwise record it again\.$/,
    )
    expect(screen.queryByRole('button', { name: 'Cancel the earlier save' })).toBeNull()
    expect(backend.operations.operations()[0]).toMatchObject({ key, status: 'ABANDONED' })
    await waitFor(() => expect(backend.operations.operations()[0]!.acknowledgedAt).not.toBeNull())
    const abandons = sentRequests(backend)
      .map((request) => new URL(request.url))
      .filter((url) => url.pathname.endsWith('/abandon'))
      .map((url) => url.search)
    expect(abandons).toEqual(['?ifInactive=true', ''])
  })

  /*
   * Codex M1-U2b round 2, suggestion 1: once the wait stops (the button or the 45 s cap), the
   * list says it is checking while the final abandon is unanswered, as the forms do.
   */
  describe('the final abandon unanswered after the wait stops: the checking line above the list', () => {
    const WAITING =
      /^An earlier save of yours, started at \d{2}:\d{2}, is still being sent\. Waiting for it…$/
    // How the wait ended, in the line while the final abandon runs (UI review of 8 Dec, note 3).
    const CANCELLING = 'Cancelling the earlier save…'
    const CHECKING = 'Checking whether the earlier save went through…'

    /** Another window of this lab head still sending an action; the unconditional abandon held. */
    function heldFinalAbandon() {
      let release: () => void = () => {}
      const backend = asUser('haemchem.head', {
        hold: (request) => {
          const url = new URL(request.url)
          return request.method === 'POST' && url.pathname.endsWith('/abandon') && url.search === ''
            ? new Promise<void>((resolve) => {
                release = resolve
              })
            : undefined
        },
      })
      const { key } = backend.operations.issue('haemchem.head', 'qc_corrective_action', 'haem-chem')
        .body as { key: string }
      const unconditional = () =>
        sentRequests(backend).filter((request) => {
          const url = new URL(request.url)
          return url.pathname.endsWith('/abandon') && url.search === ''
        })
      return { backend, key, unconditional, release: () => release() }
    }

    async function settledAfterRelease(
      backend: ReturnType<typeof asUser>,
      key: string,
      release: () => void,
      line: string,
      outcome: RegExp,
    ) {
      release()
      const earlier = await screen.findByRole('group', { name: 'Earlier saves' })
      expect(earlier).toHaveTextContent(outcome)
      await waitFor(() => expect(screen.queryByText(line)).toBeNull())
      // The outcome takes the focus from the line (UI review of 8 Dec, note 3).
      await waitFor(() => expect(earlier).toHaveFocus())
      expect(backend.operations.operations()[0]).toMatchObject({ key, status: 'ABANDONED' })
    }

    it('after "Cancel the earlier save"', async () => {
      const { backend, key, unconditional, release } = heldFinalAbandon()
      const user = await openList()
      await screen.findByText(WAITING, undefined, { timeout: 5_000 })
      await user.click(screen.getByRole('button', { name: 'Cancel the earlier save' }))

      const checking = await screen.findByText(CANCELLING)
      expect(checking).toHaveAttribute('role', 'status')
      // The focus stays on the line while the abandon runs, never on the page (note 3).
      expect(checking).toHaveFocus()
      expect(screen.queryByText(WAITING)).toBeNull()
      expect(screen.queryByRole('button', { name: 'Cancel the earlier save' })).toBeNull()
      expect(unconditional()).toHaveLength(1)
      expect(backend.operations.operations()[0]).toMatchObject({ key, status: 'ISSUED' })

      await settledAfterRelease(
        backend,
        key,
        release,
        CANCELLING,
        /^Your corrective action started at \d{2}:\d{2} was cancelled, so it was not saved\. If another window still shows it, record it there\. Otherwise record it again\.$/,
      )
    })

    it('after the 45 s cap', async () => {
      vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'Date'], shouldAdvanceTime: true })
      vi.setSystemTime(NOW)
      const { backend, key, unconditional, release } = heldFinalAbandon()
      await openList()
      await screen.findByText(WAITING, undefined, { timeout: 5_000 })
      // Focus elsewhere on the page (Amendment 7, focus): the line does not take it.
      const elsewhere = await actionButton()
      elsewhere.focus()

      // The other window keeps its lease (a heartbeat every 5 s) until past the cap.
      for (let step = 0; step < 8; step += 1) {
        backend.operations.heartbeat('haemchem.head', key)
        await act(async () => {
          await vi.advanceTimersByTimeAsync(5_000)
        })
      }
      expect(unconditional()).toHaveLength(0)
      expect(screen.getByText(WAITING)).toBeInTheDocument()
      backend.operations.heartbeat('haemchem.head', key)
      await act(async () => {
        await vi.advanceTimersByTimeAsync(6_000)
      })

      await waitFor(() => expect(unconditional()).toHaveLength(1))
      const checking = await screen.findByText(CHECKING)
      expect(checking).toHaveAttribute('role', 'status')
      expect(checking).not.toHaveFocus()
      expect(elsewhere).toHaveFocus()
      expect(screen.queryByText(WAITING)).toBeNull()
      expect(screen.queryByRole('button', { name: 'Cancel the earlier save' })).toBeNull()
      expect(backend.operations.operations()[0]).toMatchObject({ key, status: 'ISSUED' })

      // The outcome then takes the focus, as every earlier outcome above the list does.
      await settledAfterRelease(
        backend,
        key,
        release,
        CHECKING,
        /^Your corrective action started at \d{2}:\d{2} did not go through\. If another window still shows it, record it there\. Otherwise record it again\.$/,
      )
    })
  })

  it('the button pressed inside an open dialog: focus on the dialog’s status line while the abandon runs, then on the outcome inside the dialog (Amendment 7, focus)', async () => {
    let release: () => void = () => {}
    const backend = asUser('haemchem.head', {
      hold: (request) => {
        const url = new URL(request.url)
        return request.method === 'POST' && url.pathname.endsWith('/abandon') && url.search === ''
          ? new Promise<void>((resolve) => {
              release = resolve
            })
          : undefined
      },
    })
    backend.operations.issue('haemchem.head', 'qc_corrective_action', 'haem-chem')
    const user = await openList()
    await screen.findByText(
      /^An earlier save of yours, started at \d{2}:\d{2}, is still being sent\. Waiting for it…$/,
      undefined,
      { timeout: 5_000 },
    )
    await user.click(await actionButton())
    const dialog = await screen.findByRole('dialog', { name: 'Record corrective action' })
    await user.click(within(dialog).getByRole('button', { name: 'Cancel the earlier save' }))
    const line = await within(dialog).findByText('Cancelling the earlier save…')
    expect(line).toHaveFocus()

    release()
    const outcome = await within(dialog).findByText(
      /^Your corrective action started at \d{2}:\d{2} was cancelled, so it was not saved\. If another window still shows it, record it there\. Otherwise record it again\.$/,
    )
    expect(outcome).toHaveAttribute('role', 'status')
    // The line it was on has gone: the outcome takes the focus (never the page).
    await waitFor(() => expect(outcome).toHaveFocus())
    expect(within(dialog).queryByText('Cancelling the earlier save…')).toBeNull()
  })

  it('a dialog opened during a wait: focus starts on the text box; the cap’s outcome is shown in the dialog, and on closing focus goes to it above the list (UI review of 8 Dec)', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'Date'], shouldAdvanceTime: true })
    vi.setSystemTime(NOW)
    const backend = asUser('haemchem.head')
    const { key } = backend.operations.issue('haemchem.head', 'qc_corrective_action', 'haem-chem')
      .body as { key: string }
    const user = await openList()
    await screen.findByText(
      /^An earlier save of yours, started at \d{2}:\d{2}, is still being sent\. Waiting for it…$/,
      undefined,
      { timeout: 5_000 },
    )
    await user.click(await actionButton())
    const dialog = await screen.findByRole('dialog', { name: 'Record corrective action' })
    // The waiting block is in the dialog too, but its destructive button does not take the focus
    // (note 5): the text box does, as it does with no wait.
    expect(within(dialog).getByRole('button', { name: 'Cancel the earlier save' })).toBeVisible()
    await waitFor(() => expect(within(dialog).getByRole('textbox')).toHaveFocus())

    // The other window keeps its lease (a heartbeat every 5 s) past the cap.
    for (let step = 0; step < 9; step += 1) {
      backend.operations.heartbeat('haemchem.head', key)
      await act(async () => {
        await vi.advanceTimersByTimeAsync(5_000)
      })
    }
    await act(async () => {
      await vi.advanceTimersByTimeAsync(1_000)
    })
    const inDialog = () =>
      within(dialog)
        .getAllByRole('status')
        .filter((status) => /did not go through/.test(status.textContent ?? ''))
    await waitFor(() => expect(inDialog()).toHaveLength(1))
    expect(inDialog()[0]).toHaveTextContent(
      /^Your corrective action started at \d{2}:\d{2} did not go through\. If another window still shows it, record it there\. Otherwise record it again\.$/,
    )
    expect(backend.operations.operations()[0]).toMatchObject({ key, status: 'ABANDONED' })
    // The text box kept the focus.
    expect(within(dialog).getByRole('textbox')).toHaveFocus()

    await user.click(within(dialog).getByRole('button', { name: 'Cancel' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    const outcomes = await screen.findByRole('group', { name: 'Earlier saves' })
    expect(outcomes).toHaveTextContent(
      /^Your corrective action started at \d{2}:\d{2} did not go through\. If another window still shows it, record it there\. Otherwise record it again\.$/,
    )
    await waitFor(() => expect(outcomes).toHaveFocus())
  })

  /*
   * A press refused because an earlier corrective action of this lab head is unresolved
   * (Amendment 7, plan review round 2, finding 2): the dialog's summary takes the focus and says
   * what became of the earlier action and what to do with both; its error line and the dialog's
   * status line say the same; the "Earlier saves" notice above the list stays quiet, and the
   * dialog adds no outcome line of its own.
   */
  describe('a press refused because an earlier corrective action is unresolved', () => {
    const NOT_SAVED_REASON =
      'Another save of yours was still in progress, so this one was not sent. If this is the same action, check the text and record it here, and do not record it in the other window as well. If it is a different action, check the text and record this one here; record the earlier one in the other window if it is still shown there, otherwise record it again.'
    const SAVED_REASON =
      'Another save of yours was still in progress, so this one was not sent. If this is the same action, it is already recorded: do not record it again. If it is a different action, check the text and record it here.'

    async function refusedPress(user: ReturnType<typeof userEvent.setup>, runName: string) {
      await user.click(
        await screen.findByRole(
          'button',
          {
            name: (name) => asRead(name) === `Record corrective action: glucose run of ${runName}`,
          },
          { timeout: 5_000 },
        ),
      )
      const dialog = await screen.findByRole('dialog', { name: 'Record corrective action' })
      await user.type(within(dialog).getByRole('textbox'), 'Re-ran the controls.')
      await user.click(within(dialog).getByRole('button', { name: 'Record corrective action' }))
      const subject = `the corrective action for the glucose run of ${runName}`
      const summary = await within(dialog).findByRole(
        'region',
        { name: (name) => asRead(name) === `Not saved (${subject})` },
        { timeout: 5_000 },
      )
      await waitFor(() => expect(summary).toHaveFocus())
      const id = summary.getAttribute('aria-describedby')
      const description = asRead((id ? document.getElementById(id)?.textContent : null) ?? '')
      const status = within(dialog)
        .getAllByRole('status')
        .find((element) => element.closest('[data-slot="save-status"]'))!
      return { dialog, summary, subject, description, status }
    }

    function expectQuietNotice(dialog: HTMLElement, text: string) {
      const outcomes = document.querySelector<HTMLElement>('[data-slot="earlier-outcomes"]')!
      expect(asRead(outcomes.textContent ?? '')).toContain(text)
      expect(outcomes).not.toHaveFocus()
      expect(outcomes.querySelector('[role="status"]')).toBeNull()
      expect(dialog.querySelector('[data-slot="dialog-outcome"]')).toBeNull()
    }

    it('the earlier action did not go through: the summary, its error line and the status line agree', async () => {
      const backend = asUser('haemchem.head')
      const user = await openList()
      await actionButton()
      const { key } = backend.operations.issue('haemchem.head', 'qc_corrective_action', 'haem-chem')
        .body as { key: string }
      backend.operations.lapse(key)
      const startedAt = formatTime(backend.operations.operations()[0]!.issuedAt)
      const { dialog, summary, subject, description, status } = await refusedPress(
        user,
        '10 Nov 2026, 07:30',
      )

      expect(description).toBe(
        `Your corrective action started at ${startedAt} in another tab or window did not go through. ${NOT_SAVED_REASON}`,
      )
      // The summary shows its description instead of an error list; the description ends with the
      // same sentence as the status line (the error line, as the form reads the refusal).
      expect(within(summary).queryAllByRole('listitem')).toEqual([])
      expect(asRead(status.textContent ?? '')).toBe(
        `Not saved (${subject}): a${NOT_SAVED_REASON.slice(1)}`,
      )
      expectQuietNotice(
        dialog,
        `Your corrective action started at ${startedAt} in another tab or window did not go through.`,
      )
      expect(backend.creates).toHaveLength(0)
    })

    it('the earlier action was recorded: the summary, its error line and the status line agree', async () => {
      const backend = asUser('haemchem.head')
      const runA = glucoseRun('2026-11-10')
      const user = await openList()
      await actionButton()
      // Another session recorded an action on the 10 Nov run and never saw the answer.
      const { key } = backend.operations.issue('haemchem.head', 'qc_corrective_action', 'haem-chem')
        .body as { key: string }
      backend.network.push('lose-response')
      await expect(
        fetch(
          new Request(`http://localhost/api/v1/qc/runs/${runA.id}/corrective-actions`, {
            method: 'POST',
            headers: {
              Authorization: 'Bearer earlier',
              'Content-Type': 'application/json',
              'Idempotency-Key': key,
            },
            body: JSON.stringify({ action: 'Re-ran the controls.' }),
          }),
        ),
      ).rejects.toThrow()
      // This lab head presses for another run.
      const { dialog, summary, subject, description, status } = await refusedPress(
        user,
        '5 Nov 2026, 07:30',
      )

      expect(description).toBe(
        `Your corrective action in another tab or window was recorded: a glucose run, recorded 12:00. ${SAVED_REASON}`,
      )
      // The summary shows its description instead of an error list; the description ends with the
      // same sentence as the status line (the error line, as the form reads the refusal).
      expect(within(summary).queryAllByRole('listitem')).toEqual([])
      expect(asRead(status.textContent ?? '')).toBe(
        `Not saved (${subject}): a${SAVED_REASON.slice(1)}`,
      )
      expectQuietNotice(dialog, 'Saved earlier: a corrective action you recorded')
      expect(backend.creates).toHaveLength(1)
    })
  })

  it('an action recovered after the run was reopened is described as a past closure', async () => {
    const backend = asUser('haemchem.head')
    const runA = glucoseRun('2026-11-10')
    // An earlier session recorded it and never saw the answer.
    const { key } = backend.operations.issue('haemchem.head', 'qc_corrective_action', 'haem-chem')
      .body as { key: string }
    backend.network.push('lose-response')
    await expect(
      fetch(
        new Request(`http://localhost/api/v1/qc/runs/${runA.id}/corrective-actions`, {
          method: 'POST',
          headers: {
            Authorization: 'Bearer earlier',
            'Content-Type': 'application/json',
            'Idempotency-Key': key,
          },
          body: JSON.stringify({ action: 'Re-ran the controls.' }),
        }),
      ),
    ).rejects.toThrow()
    // Then a later reading reopened the run.
    backend.reviews.set(runA.id, 'OPEN')

    await openList()
    const earlier = await screen.findByRole('group', { name: 'Earlier saves' })
    expect(asRead(earlier.textContent ?? '')).toContain(
      'Saved earlier: a corrective action you recordedFor a glucose run, recorded 18 Nov 2026, 12:00. This closed the run’s review.',
    )
    expect(earlier).not.toHaveTextContent(/review is closed/)
    expect(within(await row(RUN)).getByText('Open')).toBeVisible()
    await waitFor(() => expect(backend.operations.operations()[0]!.acknowledgedAt).not.toBeNull())
  })

  it('an action refused, left while this tab’s own abandon was on its way, and found abandoned on return: its text is back, "did not go through", the dialog closes and another run’s opens; nothing is sent again (M1-U2b review round 1, finding 1)', async () => {
    const runA = glucoseRun('2026-11-10')
    let holdAbandons = false
    let releaseAbandon: () => void = () => {}
    const backend = asUser('haemchem.head', {
      // The server refuses this action as it stands (a definite rejection).
      actionWork: () => ({
        status: 400,
        body: {
          status: 400,
          title: 'Bad Request',
          errors: [{ field: 'action', message: 'Describe what was done about the rejected run.' }],
        },
      }),
      hold: (request) =>
        holdAbandons && request.method === 'POST' && request.url.endsWith('/abandon')
          ? new Promise<void>((resolve) => {
              releaseAbandon = resolve
            })
          : undefined,
    })
    holdAbandons = true
    const { router } = renderRoute('/d/haem-chem/qc')
    await screen.findByRole('heading', { level: 1, name: 'Quality control' }, { timeout: 5_000 })
    await screen.findByRole('table', { name: /^QC runs in / }, { timeout: 5_000 })
    const user = userEvent.setup()
    await user.click(await actionButton())
    const dialog = await screen.findByRole('dialog', { name: 'Record corrective action' })
    await user.type(within(dialog).getByRole('textbox'), 'Text about the 10 Nov run.')
    await user.click(within(dialog).getByRole('button', { name: 'Record corrective action' }))
    const abandonsSent = () =>
      sentRequests(backend).filter(
        (request) => request.method === 'POST' && request.url.endsWith('/abandon'),
      )
    // This tab settles the refusal with its own abandon, which is still on its way when it leaves.
    await waitFor(() => expect(abandonsSent()).toHaveLength(1))
    expect(backend.operations.operations()[0]).toMatchObject({ status: 'ISSUED' })
    await router.navigate({
      to: '/d/$dept/qc/$lot',
      params: { dept: 'haem-chem', lot: LOTS.glucoseL2.id },
      search: {},
    })
    await screen.findByRole('heading', { level: 1, name: /level \d$/ }, { timeout: 5_000 })
    expect(screen.queryByRole('dialog')).toBeNull()

    // The abandon succeeds while the user is away; nobody hears its answer.
    holdAbandons = false
    releaseAbandon()
    await waitFor(() =>
      expect(backend.operations.operations()[0]).toMatchObject({
        status: 'ABANDONED',
        acknowledgedAt: null,
      }),
    )

    // Back to the runs list: the action's own text, settled.
    await router.navigate({ href: '/d/haem-chem/qc' })
    await screen.findByRole('heading', { level: 1, name: 'Quality control' }, { timeout: 5_000 })
    const restored = await screen.findByRole(
      'dialog',
      { name: 'Record corrective action' },
      { timeout: 5_000 },
    )
    expect(restored).toHaveAccessibleDescription(/^Glucose run of 10\s+Nov\s+2026, 07:30, rejected/)
    const text = within(restored).getByRole('textbox')
    expect(text).toHaveValue('Text about the 10 Nov run.')
    await waitFor(() => expect(backend.operations.operations()[0]!.acknowledgedAt).not.toBeNull())
    await waitFor(() => expect(text).not.toHaveAttribute('readonly'))
    // "did not go through", above the list (behind the dialog for now).
    expect(document.querySelector('[data-slot="earlier-outcomes"]')).toHaveTextContent(
      /^Your corrective action started at \d{2}:\d{2} did not go through\. Check it was not recorded again in another window, then record it\.$/,
    )
    // And inside the dialog, in its own status line, once (UI review of 8 Dec, blocking 2).
    await waitFor(() =>
      expect(
        within(restored)
          .getAllByRole('status')
          .filter((status) => /did not go through/.test(status.textContent ?? '')),
      ).toHaveLength(1),
    )
    expect(
      within(restored)
        .getAllByRole('status')
        .find((status) => /did not go through/.test(status.textContent ?? '')),
    ).toHaveTextContent(
      /^Your corrective action started at \d{2}:\d{2} did not go through\. Check it was not recorded again in another window, then record it\.$/,
    )
    // Nothing is being saved: the dialog can be closed.
    const close = within(restored).getByRole('button', { name: 'Cancel' })
    expect(close).not.toHaveAttribute('aria-disabled')
    await user.click(close)
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    const outcomes = await screen.findByRole('group', { name: 'Earlier saves' })
    expect(outcomes).toHaveTextContent(
      /^Your corrective action started at \d{2}:\d{2} did not go through\. Check it was not recorded again in another window, then record it\.$/,
    )
    // Focus goes to the outcome it had not had, not past it to the row count (blocking 2).
    await waitFor(() => expect(outcomes).toHaveFocus())

    // Another run's action opens, empty.
    const buttonB = screen.getByRole('button', {
      name: (name) => asRead(name) === 'Record corrective action: glucose run of 5 Nov 2026, 07:30',
    })
    expect(buttonB).toBeEnabled()
    await user.click(buttonB)
    const other = await screen.findByRole('dialog', { name: 'Record corrective action' })
    expect(other).toHaveAccessibleDescription(/^Glucose run of 5\s+Nov\s+2026, 07:30/)
    expect(within(other).getByRole('textbox')).toHaveValue('')

    // Nothing was sent again on return: one create, one abandon, one acknowledgement.
    expect(backend.creates.map((create) => create.path)).toEqual([
      `/api/v1/qc/runs/${runA.id}/corrective-actions`,
    ])
    expect(abandonsSent()).toHaveLength(1)
    expect(
      sentRequests(backend).filter(
        (request) => request.method === 'POST' && request.url.endsWith('/ack'),
      ),
    ).toHaveLength(1)
  })
})

describe(
  'the check after a corrective action that was not recorded (M1.6e, Amendment 8)',
  { timeout: 30_000 },
  () => {
    const OWNER = 'haemchem.head'
    const DEPARTMENT = 'haem-chem'
    const HEADING = 'Was this corrective action already recorded?'
    const DISCARDED = 'Not recorded again. Nothing was saved.'
    /** What the other window (B) typed: never shown in the list of the check. */
    const B_TEXT = 'Recalibrated the analyser in window B; within limits.'
    const runA = glucoseRun('2026-11-10')
    /** B's action on the 10 Nov run, recorded at 11:41 Guyana time. */
    const B_ACTION = {
      id: '0193d000-0000-7000-8000-0000000000b1',
      action: B_TEXT,
      department: DEPARTMENT,
      test: 'glucose',
      runId: runA.id,
      recordedAt: '2026-11-18T15:41:00Z',
    }
    const B_ITEM = 'For a glucose run, recorded 18 Nov 2026, 11:41.'
    const SAME_RUN_FACT = 'For the same run as this action.'

    beforeAll(async () => {
      await import('./QcRunsPage')
    }, 60_000)

    let consoleError: MockInstance
    beforeEach(() => {
      vi.useFakeTimers({ toFake: ['Date'] })
      vi.setSystemTime(NOW)
      resetSession()
      clearEntryMemory()
      consoleError = vi.spyOn(console, 'error')
    })
    afterEach(() => {
      expect(consoleError).not.toHaveBeenCalled()
      resetSession()
      clearEntryMemory()
      vi.unstubAllGlobals()
      vi.useRealTimers()
      vi.restoreAllMocks()
    })

    /** The save calls in the order they left the browser: the check, the key, the create. */
    function saveCalls(backend: ReturnType<typeof asUser>): string[] {
      return sentRequests(backend).flatMap((request) => {
        const { pathname } = new URL(request.url)
        if (pathname.endsWith('/later-saves')) return ['later-saves']
        if (request.method === 'POST' && pathname === '/api/v1/operations') return ['issue']
        if (request.method === 'POST' && pathname.endsWith('/corrective-actions')) return ['create']
        return []
      })
    }

    const dialog = () => screen.getByRole('dialog', { name: 'Record corrective action' })
    const recordButton = () =>
      within(dialog()).getByRole('button', { name: 'Record corrective action' })

    /** Open the 10 Nov run's dialog and type an action. */
    async function typedAction(
      user: ReturnType<typeof userEvent.setup>,
      text = 'Re-ran both levels.',
    ) {
      await user.click(await actionButton())
      await screen.findByRole('dialog', { name: 'Record corrective action' })
      await user.type(within(dialog()).getByRole('textbox'), text)
    }

    /**
     * A records an action on the 10 Nov run; before it reaches the server, B
     * cancels it and records an action on the same run itself; A's save then
     * arrives and is refused as cancelled. A's dialog keeps its text.
     */
    async function cancelledFromB() {
      let release: () => void = () => {}
      let armed = true
      const backend = asUser(OWNER, {
        hold: (request) => {
          if (!armed || request.method !== 'POST' || !request.url.endsWith('/corrective-actions')) {
            return undefined
          }
          armed = false
          return new Promise<void>((resolve) => {
            release = resolve
          })
        },
      })
      const user = await openList()
      await typedAction(user)
      await user.click(recordButton())
      await waitFor(() => expect(saveCalls(backend)).toEqual(['issue', 'create']))
      const aKey = backend.operations.operations()[0]!.key
      backend.operations.abandon(OWNER, aKey)
      backend.operations.ack(OWNER, aKey)
      const { key } = backend.operations.issue(OWNER, 'qc_corrective_action', DEPARTMENT).body as {
        key: string
      }
      backend.operations.create(OWNER, key, 'qc_corrective_action', DEPARTMENT, () => {
        backend.actions.push(B_ACTION)
        backend.reviews.set(runA.id, 'CLOSED')
        return { status: 201, body: B_ACTION }
      })
      backend.operations.ack(OWNER, key)
      release()
      await waitFor(() =>
        expect(within(dialog()).getByRole('textbox')).not.toHaveAttribute('readonly'),
      )
      expect(within(dialog()).getByRole('textbox')).toHaveValue('Re-ran both levels.')
      return { backend, user }
    }

    /** A corrective action of this lab head cancelled before the page opened (anchor (e)). */
    function cancelledBeforeOpening(backend: ReturnType<typeof asUser>) {
      const { key } = backend.operations.issue(OWNER, 'qc_corrective_action', DEPARTMENT).body as {
        key: string
      }
      backend.operations.abandon(OWNER, key)
      backend.operations.ack(OWNER, key)
    }

    it('the choices in the dialog: the action B recorded for this run, never its text; the dialog cannot be closed; "Back to the action" keeps the anchor; the discard closes it, the notice above the list takes focus, and another run’s action opens', async () => {
      const { backend, user } = await cancelledFromB()
      const before = saveCalls(backend).length

      await user.click(recordButton())
      let region = await within(dialog()).findByRole('region', { name: HEADING })
      expect(asRead(region.textContent ?? '')).toMatch(
        /^Was this corrective action already recorded\?Your corrective action started at \d{2}:\d{2} was not saved\. Since then you recorded these actions in Haematology\/Chemistry\. Compare them with this one\./,
      )
      const items = within(region).getAllByRole('listitem')
      expect(items).toHaveLength(1)
      expect(asRead(items[0]!.textContent ?? '')).toBe(`${B_ITEM}${SAME_RUN_FACT}`)
      // Never the action's text, anywhere on the page.
      expect(document.body.textContent).not.toContain(B_TEXT)
      await waitFor(() =>
        expect(within(region).getByRole('button', { name: 'Back to the action' })).toHaveFocus(),
      )
      expect(saveCalls(backend).slice(before)).toEqual(['later-saves'])

      // While the choices are shown the dialog cannot be closed: Escape, Close, a press outside.
      await user.keyboard('{Escape}')
      const close = within(dialog()).getByRole('button', { name: 'Close' })
      expect(close).toHaveAttribute('aria-disabled', 'true')
      await user.click(close)
      const overlay = document.querySelector<HTMLElement>('[data-slot="dialog-overlay"]')!
      expect(fireEvent.mouseDown(overlay)).toBe(false)
      expect(within(dialog()).getByRole('region', { name: HEADING })).toBeVisible()

      // "Back to the action": the text box, as it was; nothing sent; the dialog can be closed again.
      await user.click(within(region).getByRole('button', { name: 'Back to the action' }))
      const text = within(dialog()).getByRole('textbox')
      await waitFor(() => expect(text).toHaveFocus())
      expect(text).toHaveValue('Re-ran both levels.')
      expect(within(dialog()).queryByRole('region', { name: HEADING })).toBeNull()
      expect(within(dialog()).getByRole('button', { name: 'Cancel' })).not.toHaveAttribute(
        'aria-disabled',
      )
      expect(saveCalls(backend).slice(before)).toEqual(['later-saves'])

      // The anchor is kept: asked again; this time discarded.
      await user.click(recordButton())
      region = await within(dialog()).findByRole('region', { name: HEADING })
      await user.click(
        within(region).getByRole('button', { name: 'Already recorded, discard this one' }),
      )
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
      const discarded = document.querySelector('[data-slot="save-discarded"]') as HTMLElement
      expect(discarded).toHaveTextContent(DISCARDED)
      expect(discarded).toHaveAttribute('role', 'status')
      await waitFor(() => expect(discarded).toHaveFocus())
      expect(saveCalls(backend).slice(before)).toEqual(['later-saves', 'later-saves'])
      expect(backend.creates).toHaveLength(1)
      expect(backend.actions).toEqual([B_ACTION])

      // Another run's action opens afterwards, empty.
      const other = await screen.findByRole('button', {
        name: (name) =>
          asRead(name) === 'Record corrective action: glucose run of 5 Nov 2026, 07:30',
      })
      await waitFor(() => expect(other).toBeEnabled())
      await user.click(other)
      const next = await screen.findByRole('dialog', { name: 'Record corrective action' })
      expect(next).toHaveAccessibleDescription(/^Glucose run of 5\s+Nov\s+2026, 07:30/)
      expect(within(next).getByRole('textbox')).toHaveValue('')
      expect(document.querySelector('[data-slot="save-discarded"]')).toBeNull()
    })

    it('an action for the same run after its review was opened again is listed as a fact, and can be recorded', async () => {
      const { backend, user } = await cancelledFromB()
      // A later reading reopened the run (V20 allows another action then).
      backend.reviews.set(runA.id, 'OPEN')
      await user.click(recordButton())
      const region = await within(dialog()).findByRole('region', { name: HEADING })
      expect(within(region).getByText(SAME_RUN_FACT)).toBeVisible()
      expect(region).not.toHaveTextContent(/duplicate/i)
      await user.click(
        within(region).getByRole('button', { name: 'This is a different action, record it' }),
      )
      await screen.findByText(`Corrective action recorded: glucose run of ${RUN}`, {
        normalizer: asRead,
      })
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
      expect(backend.actions).toHaveLength(2)
      expect(backend.actions[1]).toMatchObject({ runId: runA.id, action: 'Re-ran both levels.' })
    })

    it('the list could not be read, in the dialog: the body, "Try again" asks again, and the discard closes it', async () => {
      const backend = asUser(OWNER, {
        answer: (request) =>
          new URL(request.url).pathname.endsWith('/later-saves')
            ? jsonResponse(503, problem(503, 'Service Unavailable'))
            : undefined,
      })
      cancelledBeforeOpening(backend)
      const user = await openList()
      await typedAction(user)
      await user.click(recordButton())
      let region = await within(dialog()).findByRole('region', {
        name: 'Could not check what you recorded since then',
      })
      expect(region).toHaveTextContent(
        'Look in the other window first. If this action is already recorded there, recording it here is refused unless the run’s review was opened again.',
      )
      expect(within(region).getByRole('button', { name: 'Record it anyway' })).toBeVisible()
      await waitFor(() =>
        expect(within(region).getByRole('button', { name: 'Back to the action' })).toHaveFocus(),
      )
      await user.click(within(region).getByRole('button', { name: 'Try again' }))
      region = await within(dialog()).findByRole('region', {
        name: 'Could not check what you recorded since then',
      })
      expect(saveCalls(backend)).toEqual(['later-saves', 'later-saves'])
      await user.click(
        within(region).getByRole('button', { name: 'Already recorded, discard this one' }),
      )
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
      const discarded = document.querySelector('[data-slot="save-discarded"]') as HTMLElement
      await waitFor(() => expect(discarded).toHaveFocus())
      expect(discarded).toHaveTextContent(DISCARDED)
      expect(backend.creates).toHaveLength(0)
    })

    it('the earlier action is no longer available, in the dialog: no "Try again"; "Back to the action", then "Record it anyway" records it', async () => {
      const backend = asUser(OWNER, {
        answer: (request) =>
          new URL(request.url).pathname.endsWith('/later-saves')
            ? jsonResponse(
                404,
                problem(404, 'Not Found', { detail: 'No save with this key is available to you.' }),
              )
            : undefined,
      })
      cancelledBeforeOpening(backend)
      const user = await openList()
      await typedAction(user)
      await user.click(recordButton())
      let region = await within(dialog()).findByRole('region', {
        name: 'Cannot show what you recorded since then',
      })
      expect(within(region).queryByRole('button', { name: 'Try again' })).toBeNull()
      await user.click(within(region).getByRole('button', { name: 'Back to the action' }))
      await waitFor(() => expect(within(dialog()).getByRole('textbox')).toHaveFocus())
      expect(within(dialog()).getByRole('textbox')).toHaveValue('Re-ran both levels.')

      await user.click(recordButton())
      region = await within(dialog()).findByRole('region', {
        name: 'Cannot show what you recorded since then',
      })
      await user.click(within(region).getByRole('button', { name: 'Record it anyway' }))
      await screen.findByText(`Corrective action recorded: glucose run of ${RUN}`, {
        normalizer: asRead,
      })
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
      expect(saveCalls(backend)).toEqual(['later-saves', 'later-saves', 'issue', 'create'])
      expect(backend.creates).toHaveLength(1)
    })

    it('an armed dialog really asks: a press of Record calls the later-saves endpoint before any issue or create (privacy review of M1-U2c)', async () => {
      const backend = asUser(OWNER)
      cancelledBeforeOpening(backend)
      const user = await openList()
      await typedAction(user)
      await user.click(recordButton())
      await screen.findByText(`Corrective action recorded: glucose run of ${RUN}`, {
        normalizer: asRead,
      })
      const calls = saveCalls(backend)
      expect(calls).toEqual(['later-saves', 'issue', 'create'])
      expect(calls.indexOf('later-saves')).toBeLessThan(calls.indexOf('issue'))
      expect(calls.indexOf('later-saves')).toBeLessThan(calls.indexOf('create'))
    })

    it('the session ends while the choices are shown in the dialog: nothing of the listed action is left on screen', async () => {
      const { user } = await cancelledFromB()
      await user.click(recordButton())
      const region = await within(dialog()).findByRole('region', { name: HEADING })
      expect(asRead(region.textContent ?? '')).toContain(B_ITEM)
      act(() => sessionStore.end('expired'))
      await screen.findByRole('heading', { level: 1, name: 'Sign in' }, { timeout: 5_000 })
      expect(screen.queryByRole('region', { name: HEADING })).toBeNull()
      expect(asRead(document.body.textContent ?? '')).not.toContain('recorded 18 Nov 2026, 11:41')
      expect(document.body.textContent).not.toContain(B_TEXT)
    })

    it('another user signs in while the choices are shown in the dialog: the panel and the listed action are gone', async () => {
      const { backend, user } = await cancelledFromB()
      await user.click(recordButton())
      await within(dialog()).findByRole('region', { name: HEADING })
      act(() => announceSignedIn('serology.entry'))
      expect(screen.queryByRole('region', { name: HEADING })).toBeNull()
      expect(asRead(document.body.textContent ?? '')).not.toContain('recorded 18 Nov 2026, 11:41')
      expect(backend.actions).toEqual([B_ACTION])
    })
  },
)
