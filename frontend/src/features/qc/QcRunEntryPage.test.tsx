import { act, screen, waitFor, within } from '@testing-library/react'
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
import type { CreateQcRunRequest, QcRun } from '@/api/qc'
import { sessionStore } from '@/api/session'
import { clearEntryMemory } from '@/features/forms/entryMemory'
import { configuredForms } from '@/test/entryBackend'
import { jsonResponse, problem, resetSession, sentRequests, signIn } from '@/test/fakeApi'
import { FakeOperations } from '@/test/fakeOperations'
import { ME_FIXTURES, type SeededLogin } from '@/test/meFixtures'
import { ELISA_LOTS, LOTS, stubQcBackend, type QcBackendOptions } from '@/test/qcBackend'
import { formatTime } from '@/lib/format'
import { renderRoute } from '@/test/renderRoute'
import { asRead } from '@/test/text'

/*
 * The new QC run form (plan S2.9b) on the real route tree against a fake
 * backend: every control of a test at once, the three save outcomes of
 * S1.13b (Saved with the run's verdict, Not saved with the field errors,
 * Save status unknown retried with the same key), the recovery gate, and
 * who may open it. Synthetic values only.
 */

const HOUR = 3_600_000
/** 18 Nov 2026, 12:00 in Guyana. */
const NOW = new Date('2026-11-18T16:00:00Z')
const PAGE = '/d/haem-chem/qc/new'

function asMe(me: Me, options: Partial<QcBackendOptions> = {}) {
  const backend = stubQcBackend({ me, ...options })
  const expiresAt = new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString()
  signIn(`test-token-${me.username}`, expiresAt)
  return backend
}

const asUser = (login: SeededLogin, options: Partial<QcBackendOptions> = {}) =>
  asMe(ME_FIXTURES[login], options)

async function openForm(path = PAGE) {
  const view = renderRoute(path)
  await screen.findByRole('heading', { level: 1, name: 'Enter QC run' }, { timeout: 5_000 })
  await waitFor(() => expect(screen.getByRole('combobox', { name: 'Test' })).toBeEnabled(), {
    timeout: 5_000,
  })
  return { ...view, user: userEvent.setup() }
}

type User = ReturnType<typeof userEvent.setup>

async function enterGlucose(user: User, level1: string, level2: string) {
  await user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), 'glucose')
  await user.type(screen.getByRole('textbox', { name: 'Level 1 (mmol/L)' }), level1)
  await user.type(screen.getByRole('textbox', { name: 'Level 2 (mmol/L)' }), level2)
}

const saveButton = () => screen.getByRole('button', { name: 'Save QC run' })

/** The text of a summary's description (its `aria-describedby`). */
function summaryDescription(summary: HTMLElement): string {
  const id = summary.getAttribute('aria-describedby')
  return (id ? document.getElementById(id)?.textContent : null) ?? ''
}

function saveStatus() {
  return screen
    .getAllByRole('status')
    .find((element) => element.closest('[data-slot="save-status"]'))!
}

// Journeys that type values and wait for saves: room for a busy machine (coverage on).
describe('/d/$dept/qc/new', { timeout: 30_000 }, () => {
  beforeAll(async () => {
    await import('./QcRunEntryPage')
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

  it.each([
    ['director', PAGE],
    ['admin', PAGE],
    ['serology.entry', PAGE],
  ] as const)(
    '%s gets "Page not found" on %s, and nothing is asked of the QC API',
    async (login, path) => {
      const backend = asUser(login)
      renderRoute(path)
      expect(
        await screen.findByRole(
          'heading',
          { level: 1, name: 'Page not found' },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      expect(
        backend.mock.calls
          .map(([input]) => new URL((input as Request).url).pathname)
          .filter((pathname) => pathname.startsWith('/api/v1/qc/')),
      ).toEqual([])
    },
  )

  it('a 1-3s run is saved with both levels in one request and shows the violation at once', async () => {
    const backend = asUser('haemchem.entry')
    const { user } = await openForm()
    expect(document.title).toBe('Enter QC run – Haematology/Chemistry – NPHRL Lab Data Platform')
    // The first field has focus when the form unlocks.
    await waitFor(() => expect(screen.getByRole('combobox', { name: 'Test' })).toHaveFocus())

    await enterGlucose(user, '5.6', '15.1')
    // Each level names its lot and targets, and how far the value typed is from the target.
    const level1 = screen.getByRole('textbox', { name: 'Level 1 (mmol/L)' })
    expect(level1).toHaveAccessibleDescription(
      'Lot GLU-L1-2611: target mean 5.0 mmol/L, SD 0.15 mmol/L. Plausible range 0.5 to 60.0 mmol/L. This value is +4.00 SD from the target mean, beyond 3 SD.',
    )
    expect(screen.getByRole('textbox', { name: 'Level 2 (mmol/L)' })).toHaveAccessibleDescription(
      'Lot GLU-L2-2611: target mean 15.0 mmol/L, SD 0.40 mmol/L. Plausible range 0.5 to 60.0 mmol/L. This value is +0.25 SD from the target mean.',
    )
    await user.click(saveButton())

    const saved = await screen.findByRole('group', { name: 'Saved QC run' }, { timeout: 5_000 })
    await waitFor(() => expect(saved).toHaveFocus())
    // Focused after a mouse press too: the ring shows on any focus, as for the registered
    // sample and the saved result (S2.16 browser review S4).
    expect(saved).toHaveClass('focus:outline-2', 'focus:outline-offset-2', 'focus:outline-focus')
    expect(asRead(saved.textContent ?? '')).toContain(
      'Saved: the glucose QC run of 18 Nov 2026, 12:00',
    )
    // A saved result, not a form error, nor a success: a rejected run takes the warning frame
    // (S3.6, S3.13 U4b browser review); the verdict is in the badges (UI review).
    expect(saved.querySelector('[data-slot="alert"]')).toHaveAttribute('data-variant', 'warning')
    expect(within(saved).getByText('Rejected')).toHaveAttribute('data-variant', 'error')
    expect(within(saved).getByText('Open')).toHaveAttribute('data-slot', 'badge')
    // With each lot's precision over all its readings, as in the runs list (5.600, not 5.6).
    expect(saved).toHaveTextContent('Level 1: 5.600 mmol/L (+4.00 SD). Rules broken: 1-3s, 1-2s.')
    expect(saved).toHaveTextContent('Level 2: 15.100 mmol/L (+0.25 SD). No rules broken.')
    expect(saved).toHaveTextContent('A lab head records the corrective action')
    expect(within(saved).getByRole('link', { name: 'Show the glucose QC runs' })).toHaveAttribute(
      'href',
      '/d/haem-chem/qc?test=glucose',
    )
    expect(asRead(saveStatus().textContent ?? '')).toMatch(
      /^Saved at \d{2}:\d{2}: the glucose QC run of 18 Nov 2026, 12:00\.$/,
    )

    // One create, under the key the server issued, with both levels.
    expect(backend.creates).toHaveLength(1)
    const [create] = backend.creates
    expect(create!.key).toBe(backend.operations.operations()[0]!.key)
    expect(create!.body).toEqual({
      department: 'haem-chem',
      testCode: 'glucose',
      runAt: '2026-11-18T12:00:00-04:00',
      readings: [
        { lotId: LOTS.glucoseL1.id, value: 5.6 },
        { lotId: LOTS.glucoseL2.id, value: 15.1 },
      ],
    } satisfies CreateQcRunRequest)
    // Acknowledged once shown, then ready for the next run.
    await waitFor(() => expect(backend.operations.operations()[0]!.acknowledgedAt).not.toBeNull())
    await waitFor(() => expect(saveButton()).toBeEnabled())
    expect(screen.getByRole('combobox', { name: 'Test' })).toHaveValue('')

    // Save again with nothing changed (UI review, round 2): nothing is sent and nothing is
    // "Not saved"; the saved run's verdict stays and takes focus again.
    await user.click(saveButton())
    await waitFor(() => expect(saved).toHaveFocus())
    expect(screen.queryByRole('region', { name: 'There is a problem' })).toBeNull()
    expect(saveStatus()).not.toHaveTextContent('Not saved')
    expect(asRead(saveStatus().textContent ?? '')).toMatch(/^Saved at \d{2}:\d{2}: the glucose/)
    expect(backend.creates).toHaveLength(1)

    // A change starts the next run: a press with problems lists them, names no run, and the
    // verdict of the run before goes.
    await user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), 'glucose')
    await user.click(saveButton())
    await screen.findByRole('region', { name: 'There is a problem' })
    expect(screen.queryByRole('group', { name: 'Saved QC run' })).toBeNull()
    expect(saveStatus().textContent).toBe(
      'Not saved: fix the problems listed at the top of the form.',
    )
    expect(backend.creates).toHaveLength(1)
  })

  it('an empty press lists every problem at the top, in page order, and sends nothing', async () => {
    const backend = asUser('haemchem.entry')
    const { user } = await openForm()
    await user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), 'glucose')
    await user.type(screen.getByRole('textbox', { name: 'Level 2 (mmol/L)' }), '15,1')
    await user.click(saveButton())

    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    await waitFor(() => expect(summary).toHaveFocus())
    expect(
      within(summary)
        .getAllByRole('link')
        .map((link) => link.textContent),
    ).toEqual([
      // One pattern: each line names its control in a sentence that says what to do (S3.6).
      'Enter the level 1 value in mmol/L.',
      'Enter the level 2 value in mmol/L with a full stop for decimals, for example 15.1.',
    ])
    // Next to the field, word for word.
    expect(screen.getByRole('textbox', { name: 'Level 2 (mmol/L)' })).toHaveAccessibleDescription(
      /^Error: Enter the level 2 value in mmol\/L with a full stop for decimals, for example 15\.1\. Lot GLU-L2-2611/,
    )
    expect(screen.getByRole('textbox', { name: 'Level 1 (mmol/L)' })).toHaveAccessibleDescription(
      /^Error: Enter the level 1 value in mmol\/L\. Lot GLU-L1-2611/,
    )
    expect(saveStatus()).toHaveTextContent(
      'Not saved: fix the problems listed at the top of the form.',
    )
    expect(backend.creates).toHaveLength(0)
    expect(backend.operations.operations()).toHaveLength(0)
  })

  it('a run the server refuses is Not saved, with the error next to the level and the values kept', async () => {
    const backend = asUser('haemchem.entry', {
      runWork: () => ({
        status: 400,
        body: {
          status: 400,
          title: 'Bad Request',
          errors: [{ field: 'readings[1].lotId', message: "is not in use on the run's date" }],
        },
      }),
    })
    const { user } = await openForm()
    await enterGlucose(user, '5.0', '15.0')
    await user.click(saveButton())

    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    expect(summary).toHaveTextContent("The level 2 lot is not in use on the run's date.")
    expect(screen.getByRole('textbox', { name: 'Level 2 (mmol/L)' })).toHaveAccessibleDescription(
      /^Error: The level 2 lot is not in use on the run's date\./,
    )
    await waitFor(() => expect(saveButton()).toBeEnabled())
    expect(screen.getByRole('textbox', { name: 'Level 1 (mmol/L)' })).toHaveValue('5.0')
    // The key was abandoned under the server's lock and the outcome acknowledged.
    await waitFor(() =>
      expect(backend.operations.operations()[0]).toMatchObject({ status: 'ABANDONED' }),
    )
    await waitFor(() => expect(backend.operations.operations()[0]!.acknowledgedAt).not.toBeNull())
  })

  describe('the plausible range of the test’s current form (S2.16, D69)', () => {
    const RANGE_MESSAGE = 'Enter a glucose value between 0.5 and 60.0 mmol/L.'

    it('shows the range under each level and refuses a value outside it before anything is sent', async () => {
      const backend = asUser('haemchem.entry')
      const { user } = await openForm()
      await enterGlucose(user, '99999', '-1')
      await user.click(saveButton())
      const summary = await screen.findByRole('region', { name: 'There is a problem' })
      await waitFor(() => expect(summary).toHaveFocus())
      expect(
        within(summary)
          .getAllByRole('link')
          .map((link) => link.textContent),
      ).toEqual([`Level 1: ${RANGE_MESSAGE}`, `Level 2: ${RANGE_MESSAGE}`])
      expect(screen.getByRole('textbox', { name: 'Level 1 (mmol/L)' })).toHaveAccessibleDescription(
        `Error: ${RANGE_MESSAGE} Lot GLU-L1-2611: target mean 5.0 mmol/L, SD 0.15 mmol/L. Plausible range 0.5 to 60.0 mmol/L.`,
      )
      expect(saveStatus().textContent).toBe(
        'Not saved: fix the problems listed at the top of the form.',
      )
      expect(backend.creates).toEqual([])

      // On the bounds, and a real failure far outside the lot's limits, are sent.
      const level1 = screen.getByRole('textbox', { name: 'Level 1 (mmol/L)' })
      const level2 = screen.getByRole('textbox', { name: 'Level 2 (mmol/L)' })
      await user.clear(level1)
      await user.type(level1, '5.9')
      await user.clear(level2)
      await user.type(level2, '60.0')
      await user.click(saveButton())
      await screen.findByRole('group', { name: 'Saved QC run' }, { timeout: 5_000 })
      expect(backend.creates).toHaveLength(1)
      expect((backend.creates[0]!.body as CreateQcRunRequest).readings.map((r) => r.value)).toEqual(
        [5.9, 60],
      )
    })

    describe('changing the test clears the errors of the readings (S2.16 browser review B1)', () => {
      /** Choose another test, then glucose again: the fake has control lots for glucose only. */
      async function chooseTestAgain(user: ReturnType<typeof userEvent.setup>) {
        const testList = screen.getByRole('combobox', { name: 'Test' })
        await user.selectOptions(testList, '')
        await user.selectOptions(testList, 'glucose')
      }

      function expectCleanLevels() {
        for (const name of ['Level 1 (mmol/L)', 'Level 2 (mmol/L)']) {
          const field = screen.getByRole('textbox', { name })
          expect(field).toHaveValue('')
          expect(field).not.toHaveAttribute('aria-invalid', 'true')
          expect(field).not.toHaveAccessibleDescription(/Error:|Enter a glucose value/)
        }
        expect(screen.queryByRole('region', { name: 'There is a problem' })).toBeNull()
        expect(saveStatus()).not.toHaveTextContent('Not saved')
      }

      it('the browser’s errors go: no red field, no message, no summary, no "Not saved"', async () => {
        const backend = asUser('haemchem.entry')
        const { user } = await openForm()
        await enterGlucose(user, '99999', '-1')
        await user.click(saveButton())
        const summary = await screen.findByRole('region', { name: 'There is a problem' })
        expect(within(summary).getAllByRole('link')).toHaveLength(2)

        await chooseTestAgain(user)
        expectCleanLevels()
        expect(backend.creates).toEqual([])
      })

      it('the server’s errors go too', async () => {
        const backend = asUser('haemchem.entry', {
          runWork: () => ({
            status: 400,
            body: {
              status: 400,
              title: 'Bad Request',
              errors: [{ field: 'readings[1].lotId', message: "is not in use on the run's date" }],
            },
          }),
        })
        const { user } = await openForm()
        await enterGlucose(user, '5.0', '15.0')
        await user.click(saveButton())
        const summary = await screen.findByRole('region', { name: 'There is a problem' })
        expect(summary).toHaveTextContent("The level 2 lot is not in use on the run's date.")
        await waitFor(() => expect(saveButton()).toBeEnabled())

        await chooseTestAgain(user)
        expectCleanLevels()
        expect(backend.creates).toHaveLength(1)
      })
    })

    it('shows the API’s field error in the summary when the server still refuses', async () => {
      // A form that disagrees with the server's (changed since the page was opened): the
      // browser lets 99999 through and the API refuses it with its own message.
      const glucoseForm = configuredForms('haem-chem').find((form) => form.test.code === 'glucose')!
      const wider = structuredClone(glucoseForm)
      ;(wider.schema.properties as { value: { maximum: number } }).value.maximum = 100_000
      const backend = asUser('haemchem.entry', {
        answer: (request) => {
          const url = new URL(request.url)
          return url.pathname === '/api/v1/departments/haem-chem/form-schema' &&
            url.searchParams.get('test') === 'glucose'
            ? jsonResponse(200, wider)
            : undefined
        },
        runWork: (body) =>
          body.readings.some((reading) => Number(reading.value) > 60)
            ? {
                status: 400,
                body: {
                  status: 400,
                  title: 'Bad Request',
                  errors: [{ field: 'readings[0].value', message: RANGE_MESSAGE }],
                },
              }
            : undefined,
      })
      const { user } = await openForm()
      await enterGlucose(user, '99999', '15.0')
      await user.click(saveButton())

      const summary = await screen.findByRole('region', { name: 'There is a problem' })
      // The API's words, after the control's name in the summary only.
      expect(within(summary).getByRole('link').textContent).toBe(`Level 1: ${RANGE_MESSAGE}`)
      expect(within(summary).getByRole('link')).toHaveAttribute(
        'href',
        `#${screen.getByRole('textbox', { name: 'Level 1 (mmol/L)' }).id}`,
      )
      expect(screen.getByRole('textbox', { name: 'Level 1 (mmol/L)' })).toHaveAccessibleDescription(
        new RegExp(`^Error: ${RANGE_MESSAGE.replace(/\./g, '\\.')}`),
      )
      expect(asRead(saveStatus().textContent ?? '')).toMatch(
        /^Not saved \(the glucose QC run of 18 Nov 2026, \d{2}:\d{2}\): /,
      )
      expect(backend.creates).toHaveLength(1)
      await waitFor(() =>
        expect(backend.operations.operations()[0]).toMatchObject({ status: 'ABANDONED' }),
      )
    })
  })

  it('a lost answer is "Save status unknown", locked, and the retry uses the same key', async () => {
    const backend = asUser('haemchem.entry')
    backend.network.push('lose-response')
    const { user } = await openForm()
    await enterGlucose(user, '5.1', '15.2')
    await user.click(saveButton())

    const unknown = await screen.findByRole('region', { name: 'Save status unknown' })
    await waitFor(() => expect(unknown).toHaveFocus())
    expect(unknown).toHaveTextContent(
      'We could not confirm whether the glucose QC run of 18 Nov 2026, 12:00 was saved. Do not enter it again.',
    )
    expect(screen.getByRole('textbox', { name: 'Level 1 (mmol/L)' })).toBeDisabled()
    expect(saveButton()).toBeDisabled()

    await user.click(within(unknown).getByRole('button', { name: 'Check now' }))
    const saved = await screen.findByRole('group', { name: 'Saved QC run' }, { timeout: 5_000 })
    expect(within(saved).getByText('Accepted')).toHaveAttribute('data-variant', 'success')
    // Both attempts used the one key; the server wrote one run.
    expect(backend.creates.map((create) => create.key)).toEqual([
      backend.creates[0]!.key,
      backend.creates[0]!.key,
    ])
    expect(backend.entered).toHaveLength(1)
  })

  it('a run saved in another session is shown as "Saved earlier" with its verdict before the form unlocks', async () => {
    const operations = new FakeOperations()
    const first = asUser('haemchem.entry', { operations })
    // The earlier session: a key issued and a run saved, its answer never seen.
    const { key } = operations.issue('haemchem.entry', 'qc_run', 'haem-chem').body as {
      key: string
    }
    first.network.push('lose-response')
    await expect(
      fetch(
        new Request('http://localhost/api/v1/qc/runs', {
          method: 'POST',
          headers: {
            Authorization: 'Bearer earlier',
            'Content-Type': 'application/json',
            'Idempotency-Key': key,
          },
          body: JSON.stringify({
            department: 'haem-chem',
            testCode: 'glucose',
            runAt: '2026-11-18T08:00:00-04:00',
            readings: [
              { lotId: LOTS.glucoseL1.id, value: 4.6 },
              { lotId: LOTS.glucoseL2.id, value: 15.0 },
            ],
          }),
        }),
      ),
    ).rejects.toThrow()

    await openForm()
    const earlier = await screen.findByRole('group', { name: 'Earlier saves' })
    expect(asRead(earlier.textContent ?? '')).toContain(
      'Saved earlier: the glucose QC run of 18 Nov 2026, 08:00',
    )
    expect(within(earlier).getByText('Warning')).toHaveAttribute('data-variant', 'warning')
    await waitFor(() =>
      expect(earlier).toHaveTextContent('Level 1: 4.600 mmol/L (−2.67 SD). Rules broken: 1-2s.'),
    )
    await waitFor(() => expect(operations.operations()[0]!.acknowledgedAt).not.toBeNull())
  })

  /*
   * A press refused because an earlier QC run of this user is unresolved (Amendment 7, plan
   * review round 2, finding 2): the summary takes the focus and says what became of the earlier
   * run and what to do with both; its error line and the status line say the same; the
   * "Earlier saves" notice stays quiet (no focus, no second announcement).
   */
  describe('a press refused because an earlier QC run is unresolved', () => {
    const SUBJECT = 'the glucose QC run of 18 Nov 2026, 12:00'
    const NOT_SAVED_REASON =
      'Another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.'
    const SAVED_REASON =
      'Another save of yours was still in progress, so this one was not sent. If this is the same entry, it is already saved: do not save it again. If it is a different entry, check the values and save it here.'

    async function refusedPress(user: User) {
      await enterGlucose(user, '5.0', '15.0')
      await user.click(saveButton())
      const summary = await screen.findByRole(
        'region',
        { name: (name) => asRead(name) === `Not saved (${SUBJECT})` },
        { timeout: 5_000 },
      )
      await waitFor(() => expect(summary).toHaveFocus())
      return summary
    }

    function expectQuietNotice(text: string) {
      const outcomes = screen.getByRole('group', { name: 'Earlier saves' })
      expect(asRead(outcomes.textContent ?? '')).toContain(text)
      expect(outcomes).not.toHaveFocus()
      expect(within(outcomes).queryByRole('status')).toBeNull()
    }

    it('the earlier run did not go through: the summary, its error line and the status line agree', async () => {
      const backend = asUser('haemchem.entry')
      const { user } = await openForm()
      // Another session's run, whose window stopped more than the lease ago.
      const { key } = backend.operations.issue('haemchem.entry', 'qc_run', 'haem-chem').body as {
        key: string
      }
      backend.operations.lapse(key)
      const startedAt = formatTime(backend.operations.operations()[0]!.issuedAt)
      const summary = await refusedPress(user)

      expect(asRead(summaryDescription(summary))).toBe(
        `Your QC run started at ${startedAt} in another tab or window did not go through. ${NOT_SAVED_REASON}`,
      )
      // The summary shows its description instead of an error list; the description ends with the
      // same sentence as the status line (the error line, as the form reads the refusal).
      expect(within(summary).queryAllByRole('listitem')).toEqual([])
      expect(asRead(saveStatus().textContent ?? '')).toBe(
        `Not saved (${SUBJECT}): a${NOT_SAVED_REASON.slice(1)}`,
      )
      expect(saveStatus()).toHaveAttribute('aria-live', 'off')
      expectQuietNotice(
        `Your QC run started at ${startedAt} in another tab or window did not go through.`,
      )
      expect(backend.creates).toHaveLength(0)
    })

    it('the earlier run was saved: the summary, its error line and the status line agree', async () => {
      const backend = asUser('haemchem.entry')
      const { user } = await openForm()
      // Another session saved a run and never saw the answer.
      const { key } = backend.operations.issue('haemchem.entry', 'qc_run', 'haem-chem').body as {
        key: string
      }
      backend.network.push('lose-response')
      await expect(
        fetch(
          new Request('http://localhost/api/v1/qc/runs', {
            method: 'POST',
            headers: {
              Authorization: 'Bearer earlier',
              'Content-Type': 'application/json',
              'Idempotency-Key': key,
            },
            body: JSON.stringify({
              department: 'haem-chem',
              testCode: 'glucose',
              runAt: '2026-11-18T08:00:00-04:00',
              readings: [
                { lotId: LOTS.glucoseL1.id, value: 4.6 },
                { lotId: LOTS.glucoseL2.id, value: 15.0 },
              ],
            }),
          }),
        ),
      ).rejects.toThrow()
      const summary = await refusedPress(user)

      expect(asRead(summaryDescription(summary))).toBe(
        `Your QC run in another tab or window was saved: the glucose QC run of 18 Nov 2026, 08:00. ${SAVED_REASON}`,
      )
      // The summary shows its description instead of an error list; the description ends with the
      // same sentence as the status line (the error line, as the form reads the refusal).
      expect(within(summary).queryAllByRole('listitem')).toEqual([])
      expect(asRead(saveStatus().textContent ?? '')).toBe(
        `Not saved (${SUBJECT}): a${SAVED_REASON.slice(1)}`,
      )
      expectQuietNotice('Saved earlier: the glucose QC run of 18 Nov 2026, 08:00')
      expect(backend.creates).toHaveLength(1)
    })
  })

  it('Serology kit controls are chosen by their readings in words; a mismatch is shown as rejected', async () => {
    const backend = asUser('serology.entry')
    const { user } = await openForm('/d/serology/qc/new')
    await user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), 'dengue_igm')
    // Nothing chosen yet: one problem per kit control.
    await user.click(saveButton())
    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    expect(
      within(summary)
        .getAllByRole('link')
        .map((link) => link.textContent),
    ).toEqual([
      'Choose the reading of the positive control.',
      'Choose the reading of the negative control.',
    ])
    expect(backend.creates).toHaveLength(0)
    const positive = screen.getByRole('group', { name: 'Positive control (required)' })
    expect(positive).toHaveAccessibleDescription(
      'Error: Choose the reading of the positive control. Lot IGM-POS-2605. Expected reading: Positive.',
    )
    await user.click(within(positive).getByRole('radio', { name: 'Negative' }))
    const negative = screen.getByRole('group', { name: 'Negative control (required)' })
    await user.click(within(negative).getByRole('radio', { name: 'Negative' }))
    await user.click(saveButton())

    const saved = await screen.findByRole('group', { name: 'Saved QC run' }, { timeout: 5_000 })
    expect(saved).toHaveTextContent(
      'Positive control: Negative (expected Positive). Rules broken: kit control mismatch.',
    )
    expect(within(saved).getByText('Rejected')).toHaveAttribute('data-variant', 'error')
    expect(backend.creates[0]!.body).toMatchObject({
      testCode: 'dengue_igm',
      readings: [
        { lotId: LOTS.denguePositive.id, value: 'NEGATIVE' },
        { lotId: LOTS.dengueNegative.id, value: 'NEGATIVE' },
      ],
    })
  })

  describe('HIV Ag/Ab ELISA limit controls (S3.13 U4b3, row 24)', () => {
    const ELISA_FIELDS = [
      ['Negative control mean (OD)', 'Valid below 0.150 OD (kit limit).'],
      ['Highest negative control (OD)', 'Valid below 0.170 OD (kit limit).'],
      ['Antibody positive control (OD)', 'Valid above 0.900 OD (kit limit).'],
      ['Antigen positive control (OD)', 'Valid above 0.900 OD (kit limit).'],
    ] as const
    const field = (label: string) => screen.getByRole('textbox', { name: label })

    it('offers four OD fields with their kit limits, in Tab order, and saves the readings as numbers', async () => {
      const backend = asUser('serology.entry', { elisa: true })
      const { user } = await openForm('/d/serology/qc/new')
      await user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), 'hiv_elisa')
      for (const [label, hint] of ELISA_FIELDS) {
        expect(field(label)).toHaveAccessibleDescription(hint)
        expect(field(label)).toHaveAttribute('inputmode', 'decimal')
      }
      // No target mean, SD or distance: a limit control has none.
      expect(screen.queryByText(/target mean|SD from the target/)).not.toBeInTheDocument()

      // Tab moves through the four controls in their order (levels 1 to 4).
      await user.click(field(ELISA_FIELDS[0][0]))
      for (const [label] of ELISA_FIELDS.slice(1)) {
        await user.tab()
        expect(field(label)).toHaveFocus()
      }

      const values = ['0.071', '0.094', '2.120', '0.840']
      for (const [index, [label]] of ELISA_FIELDS.entries()) {
        await user.type(field(label), values[index]!)
      }
      await user.click(saveButton())

      const saved = await screen.findByRole('group', { name: 'Saved QC run' }, { timeout: 5_000 })
      expect(asRead(saved.textContent ?? '')).toContain(
        'Saved: the HIV Ag/Ab ELISA QC run of 18 Nov 2026, 12:00',
      )
      expect(saved).toHaveTextContent('Negative control mean: 0.071 OD. No rules broken.')
      expect(saved).toHaveTextContent('Antibody positive control: 2.120 OD. No rules broken.')
      expect(saved).toHaveTextContent(
        'Antigen positive control: 0.840 OD. Rules broken: outside kit limit.',
      )
      expect(saved).not.toHaveTextContent(/SD\)|Level \d/)
      expect(within(saved).getByText('Rejected')).toHaveAttribute('data-variant', 'error')
      expect(backend.creates[0]!.body).toEqual({
        department: 'serology',
        testCode: 'hiv_elisa',
        runAt: '2026-11-18T12:00:00-04:00',
        readings: [
          { lotId: ELISA_LOTS.negativeMean.id, value: 0.071 },
          { lotId: ELISA_LOTS.highestNegative.id, value: 0.094 },
          { lotId: ELISA_LOTS.antibodyPositive.id, value: 2.12 },
          { lotId: ELISA_LOTS.antigenPositive.id, value: 0.84 },
        ],
      } satisfies CreateQcRunRequest)
    })

    it('asks for each missing OD by its control, in OD', async () => {
      const backend = asUser('serology.entry', { elisa: true })
      const { user } = await openForm('/d/serology/qc/new')
      await user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), 'hiv_elisa')
      await user.type(field('Negative control mean (OD)'), '0,071')
      await user.click(saveButton())
      const summary = await screen.findByRole('region', { name: 'There is a problem' })
      expect(
        within(summary)
          .getAllByRole('link')
          .map((link) => link.textContent),
      ).toEqual([
        // Every line names its control the same way, the comma one too (S3.6, S3.13 U4b review).
        'Enter the negative control mean value in OD with a full stop for decimals, for example 0.071.',
        'Enter the highest negative control value in OD.',
        'Enter the antibody positive control value in OD.',
        'Enter the antigen positive control value in OD.',
      ])
      expect(backend.creates).toHaveLength(0)
    })

    it('sends a value outside the range to the server, and shows its refusal at the field', async () => {
      const message = 'Enter an HIV Ag/Ab ELISA value between 0.000 and 4.000 OD.'
      const backend = asUser('serology.entry', {
        elisa: true,
        runWork: () => ({
          status: 400,
          body: {
            status: 400,
            title: 'Bad Request',
            errors: [{ field: 'readings[3].value', message }],
          },
        }),
      })
      const { user } = await openForm('/d/serology/qc/new')
      await user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), 'hiv_elisa')
      const values = ['0.071', '0.094', '2.120', '4.001']
      for (const [index, [label]] of ELISA_FIELDS.entries()) {
        await user.type(field(label), values[index]!)
      }
      await user.click(saveButton())

      const summary = await screen.findByRole('region', { name: 'There is a problem' })
      // No browser check for a limit control: the request went, and the server's words are shown.
      expect(backend.creates).toHaveLength(1)
      expect(summary).toHaveTextContent(`Antigen positive control: ${message}`)
      expect(field('Antigen positive control (OD)')).toHaveAccessibleDescription(
        `Error: ${message} Valid above 0.900 OD (kit limit).`,
      )
      expect(field('Antigen positive control (OD)')).toHaveAttribute('aria-invalid', 'true')
      await waitFor(() => expect(saveButton()).toBeEnabled())
      expect(field('Antigen positive control (OD)')).toHaveValue('4.001')
    })
  })

  it('offers only the tests in use, never a retired one (S2.15)', async () => {
    asUser('serology.entry')
    await openForm('/d/serology/qc/new')
    const select = screen.getByRole('combobox', { name: 'Test' })
    const options = within(select)
      .getAllByRole('option')
      .map((option) => option.getAttribute('value'))
    expect(options).toContain('dengue_igm')
    expect(options).not.toContain('dengue_ns1')
    expect(options).not.toContain('hiv_screen')
  })

  it('a 409 for a test retired since the page loaded is "Not saved" with what to do (S2.15)', async () => {
    const backend = asUser('serology.entry', {
      runWork: () => ({
        status: 409,
        body: {
          status: 409,
          title: 'Test no longer offered',
          detail: 'This test is no longer offered.',
        },
      }),
    })
    const { user } = await openForm('/d/serology/qc/new')
    await user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), 'dengue_igm')
    const positive = screen.getByRole('group', { name: 'Positive control (required)' })
    await user.click(within(positive).getByRole('radio', { name: 'Positive' }))
    const negative = screen.getByRole('group', { name: 'Negative control (required)' })
    await user.click(within(negative).getByRole('radio', { name: 'Negative' }))
    await user.click(saveButton())
    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    expect(summary).toHaveTextContent(
      'This test is no longer offered. Reload the page to see the tests in use.',
    )
    expect(backend.creates).toHaveLength(1)
    // The readings stay on the form.
    expect(within(positive).getByRole('radio', { name: 'Positive' })).toBeChecked()
  })

  it('starts on the test from the address, and the runs list offers the form with its filter', async () => {
    asUser('haemchem.entry')
    await openForm('/d/haem-chem/qc/new?test=glucose')
    expect(screen.getByRole('combobox', { name: 'Test' })).toHaveValue('glucose')
    expect(screen.getByRole('textbox', { name: 'Level 1 (mmol/L)' })).toBeVisible()
  })
})

describe(
  '/d/$dept/qc/new: the check after a QC run save that was not made (M1.6e, Amendment 8)',
  { timeout: 30_000 },
  () => {
    const OWNER = 'haemchem.entry'
    const DEPARTMENT = 'haem-chem'
    const HEADING = 'Was this run already entered?'
    const DISCARDED =
      'Not entered again. Nothing was saved, and the form is empty for the next run.'
    /** The run the other window (B) saved: rejected, 18 Nov 2026, 12:00 Guyana time. */
    const B_RUN: QcRun = {
      id: '0193c000-0000-7000-8000-0000000000b1',
      department: DEPARTMENT,
      test: 'glucose',
      runAt: '2026-11-18T16:00:00.000Z',
      status: 'REJECTED',
      reviewState: 'OPEN',
      readings: [],
    }
    const B_ITEM = /^Glucose run of 18 Nov 2026, 12:00: rejected\. Entered at \d{2}:\d{2}\.$/

    beforeAll(async () => {
      await import('./QcRunEntryPage')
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

    /** The first QC run create, held before the server sees it, until released. */
    function holdingFirstCreate() {
      let release: () => void = () => {}
      let armed = true
      return {
        hold: (request: Request) => {
          if (!armed || request.method !== 'POST') return undefined
          if (new URL(request.url).pathname !== '/api/v1/qc/runs') return undefined
          armed = false
          return new Promise<void>((resolve) => {
            release = resolve
          })
        },
        release: () => release(),
      }
    }

    /** The save calls in the order they left the browser: the check, the key, the create. */
    function saveCalls(backend: ReturnType<typeof asUser>): string[] {
      return sentRequests(backend).flatMap((request) => {
        const { pathname } = new URL(request.url)
        if (pathname.endsWith('/later-saves')) return ['later-saves']
        if (request.method === 'POST' && pathname === '/api/v1/operations') return ['issue']
        if (request.method === 'POST' && pathname === '/api/v1/qc/runs') return ['create']
        return []
      })
    }

    /** The other window (B) saves its run completely. */
    function savedByB(backend: ReturnType<typeof asUser>) {
      const { key } = backend.operations.issue(OWNER, 'qc_run', DEPARTMENT).body as { key: string }
      backend.operations.create(OWNER, key, 'qc_run', DEPARTMENT, () => {
        backend.entered.push(B_RUN)
        return { status: 201, body: B_RUN }
      })
      backend.operations.ack(OWNER, key)
    }

    /**
     * A enters a glucose run and presses Save; before it reaches the server, B
     * cancels it and saves the run itself; A's save then arrives and is refused
     * as cancelled. A's form keeps its values.
     */
    async function cancelledFromB() {
      const held = holdingFirstCreate()
      const backend = asUser(OWNER, { hold: held.hold })
      const { user } = await openForm()
      await enterGlucose(user, '5.6', '15.1')
      await user.click(saveButton())
      await waitFor(() => expect(saveCalls(backend)).toEqual(['issue', 'create']))
      const aKey = backend.operations.operations()[0]!.key
      backend.operations.abandon(OWNER, aKey)
      backend.operations.ack(OWNER, aKey)
      savedByB(backend)
      held.release()
      await waitFor(() => expect(saveStatus()).toHaveTextContent(/^Not saved/))
      await waitFor(() => expect(saveButton()).toBeEnabled())
      expect(screen.getByRole('textbox', { name: 'Level 1 (mmol/L)' })).toHaveValue('5.6')
      expect(backend.entered).toEqual([B_RUN])
      return { backend, user }
    }

    /** A QC run save of this user cancelled before the page opened (anchor (e)): the form opens armed. */
    function cancelledBeforeOpening(backend: ReturnType<typeof asUser>) {
      const { key } = backend.operations.issue(OWNER, 'qc_run', DEPARTMENT).body as { key: string }
      backend.operations.abandon(OWNER, key)
      backend.operations.ack(OWNER, key)
    }

    it('A sees the run B saved, focus on "Back to the form"; going back sends nothing and keeps the values; the discard empties the form and its notice takes focus', async () => {
      const { backend, user } = await cancelledFromB()
      const before = saveCalls(backend).length

      await user.click(saveButton())
      let region = await screen.findByRole('region', { name: HEADING })
      expect(asRead(region.textContent ?? '')).toMatch(
        /^Was this run already entered\?Your QC run started at \d{2}:\d{2} was not saved\. Since then you entered these runs in Haematology\/Chemistry\. Compare them with the one in the form\./,
      )
      const items = within(region).getAllByRole('listitem')
      expect(items).toHaveLength(1)
      expect(asRead(items[0]!.textContent ?? '')).toMatch(B_ITEM)
      await waitFor(() =>
        expect(within(region).getByRole('button', { name: 'Back to the form' })).toHaveFocus(),
      )
      expect(saveCalls(backend).slice(before)).toEqual(['later-saves'])
      expect(screen.getByRole('textbox', { name: 'Level 1 (mmol/L)' })).toBeDisabled()
      expect(saveButton()).toBeDisabled()

      await user.click(within(region).getByRole('button', { name: 'Back to the form' }))
      expect(screen.queryByRole('region', { name: HEADING })).toBeNull()
      await waitFor(() => expect(saveButton()).toHaveFocus())
      expect(screen.getByRole('textbox', { name: 'Level 1 (mmol/L)' })).toHaveValue('5.6')
      expect(saveCalls(backend).slice(before)).toEqual(['later-saves'])

      // The anchor is kept: asked again, then discarded.
      await user.click(saveButton())
      region = await screen.findByRole('region', { name: HEADING })
      await user.click(
        within(region).getByRole('button', { name: 'Already entered, discard this one' }),
      )
      const discarded = document.querySelector('[data-slot="save-discarded"]') as HTMLElement
      expect(discarded).toHaveTextContent(DISCARDED)
      expect(discarded).toHaveAttribute('role', 'status')
      await waitFor(() => expect(discarded).toHaveFocus())
      expect(screen.getByRole('combobox', { name: 'Test' })).toHaveValue('')
      expect(saveCalls(backend).slice(before)).toEqual(['later-saves', 'later-saves'])
      expect(backend.entered).toEqual([B_RUN])
    })

    it('"This is a different run, save it" saves a second run', async () => {
      const { backend, user } = await cancelledFromB()
      const before = saveCalls(backend).length
      await user.click(saveButton())
      const region = await screen.findByRole('region', { name: HEADING })
      await user.click(
        within(region).getByRole('button', { name: 'This is a different run, save it' }),
      )
      expect(
        await screen.findByRole('group', { name: 'Saved QC run' }, { timeout: 5_000 }),
      ).toBeVisible()
      expect(saveCalls(backend).slice(before)).toEqual(['later-saves', 'issue', 'create'])
      expect(backend.entered).toHaveLength(2)
    })

    it('the list could not be read: the QC run body, "Try again" asks again, "Save it anyway" saves', async () => {
      let failLater = true
      const backend = asUser(OWNER, {
        answer: (request) =>
          failLater && new URL(request.url).pathname.endsWith('/later-saves')
            ? jsonResponse(503, problem(503, 'Service Unavailable'))
            : undefined,
      })
      cancelledBeforeOpening(backend)
      const { user } = await openForm()
      await enterGlucose(user, '5.0', '15.0')
      await user.click(saveButton())
      let region = await screen.findByRole('region', {
        name: 'Could not check what you entered since then',
      })
      expect(region).toHaveTextContent(
        'Look in the other window first. If this run is already entered there, saving it here makes a second copy.',
      )
      await waitFor(() =>
        expect(within(region).getByRole('button', { name: 'Back to the form' })).toHaveFocus(),
      )
      await user.click(within(region).getByRole('button', { name: 'Try again' }))
      region = await screen.findByRole('region', {
        name: 'Could not check what you entered since then',
      })
      expect(saveCalls(backend)).toEqual(['later-saves', 'later-saves'])
      failLater = false
      await user.click(within(region).getByRole('button', { name: 'Save it anyway' }))
      expect(
        await screen.findByRole('group', { name: 'Saved QC run' }, { timeout: 5_000 }),
      ).toBeVisible()
      expect(saveCalls(backend)).toEqual(['later-saves', 'later-saves', 'issue', 'create'])
    })

    it('an armed form really asks: a press of Save calls the later-saves endpoint before any issue or create (privacy review of M1-U2c)', async () => {
      const backend = asUser(OWNER)
      cancelledBeforeOpening(backend)
      const { user } = await openForm()
      await enterGlucose(user, '5.0', '15.0')
      await user.click(saveButton())
      expect(
        await screen.findByRole('group', { name: 'Saved QC run' }, { timeout: 5_000 }),
      ).toBeVisible()
      const calls = saveCalls(backend)
      expect(calls).toEqual(['later-saves', 'issue', 'create'])
      expect(calls.indexOf('later-saves')).toBeLessThan(calls.indexOf('issue'))
      expect(calls.indexOf('later-saves')).toBeLessThan(calls.indexOf('create'))
      expect(screen.queryByRole('region', { name: HEADING })).toBeNull()
    })

    it('the session ends while the choices are shown: nothing of the listed run is left on screen', async () => {
      const { user } = await cancelledFromB()
      await user.click(saveButton())
      const region = await screen.findByRole('region', { name: HEADING })
      expect(asRead(region.textContent ?? '')).toContain('Glucose run of 18 Nov 2026, 12:00')
      act(() => sessionStore.end('expired'))
      await screen.findByRole('heading', { level: 1, name: 'Sign in' }, { timeout: 5_000 })
      expect(screen.queryByRole('region', { name: HEADING })).toBeNull()
      expect(asRead(document.body.textContent ?? '')).not.toContain('Glucose run of 18 Nov 2026')
    })

    it('another user signs in while the choices are shown: the panel and the listed run are gone', async () => {
      const { backend, user } = await cancelledFromB()
      await user.click(saveButton())
      await screen.findByRole('region', { name: HEADING })
      act(() => announceSignedIn('serology.entry'))
      expect(screen.queryByRole('region', { name: HEADING })).toBeNull()
      expect(asRead(document.body.textContent ?? '')).not.toContain('Glucose run of 18 Nov 2026')
      expect(backend.entered).toEqual([B_RUN])
    })

    it.each(['an empty answer', 'the choices', 'a failure'] as const)(
      'while the list is read, the checking text is beside Save QC run in its status area and announced once; gone after %s (M1-U2d browser review)',
      async (outcome) => {
        const CHECKING = 'Checking what you entered since the save that was not made…'
        let release: () => void = () => {}
        let holding = true
        const backend = asUser(OWNER, {
          hold: (request) => {
            if (!holding || !new URL(request.url).pathname.endsWith('/later-saves')) {
              return undefined
            }
            holding = false
            return new Promise<void>((resolve) => {
              release = resolve
            })
          },
        })
        cancelledBeforeOpening(backend)
        if (outcome === 'the choices') savedByB(backend)
        const { user } = await openForm()
        await enterGlucose(user, '5.0', '15.0')
        await user.click(saveButton())
        const area = document.querySelector('[data-slot="save-status"]') as HTMLElement
        // Beside the button, where "Saving…" shows for an ordinary save.
        await waitFor(() => expect(within(area).getByText(CHECKING)).toBeVisible())
        // Announced once: by the check's own status line above the form, not by the area.
        const announced = screen
          .getAllByRole('status')
          .filter((element) => element.textContent?.includes(CHECKING))
        expect(announced).toHaveLength(1)
        expect(announced[0]).toHaveAttribute('data-slot', 'save-checkpoint-checking')
        expect(area.contains(announced[0]!)).toBe(false)

        if (outcome === 'a failure') backend.operations.revoked.add(`${OWNER}|${DEPARTMENT}`)
        release()
        if (outcome === 'an empty answer') {
          expect(
            await screen.findByRole('group', { name: 'Saved QC run' }, { timeout: 5_000 }),
          ).toBeVisible()
        } else if (outcome === 'the choices') {
          expect(await screen.findByRole('region', { name: HEADING })).toBeVisible()
        } else {
          expect(
            await screen.findByRole('region', { name: 'Cannot show what you entered since then' }),
          ).toBeVisible()
        }
        expect(within(area).queryByText(CHECKING)).toBeNull()
        expect(screen.queryByText(CHECKING)).toBeNull()
        backend.operations.revoked.clear()
      },
    )
  },
)
