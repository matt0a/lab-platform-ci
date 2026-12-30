import { act, cleanup, screen, waitFor, within } from '@testing-library/react'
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

import type { QueryClient } from '@tanstack/react-query'

import { entryKeys, registrationKeys } from '@/api/entry'
import { announceSignedIn } from '@/api/identity'
import { sessionStore } from '@/api/session'
import { clearEntryMemory, entryMemorySize, peekHandoff } from '@/features/forms/entryMemory'
import { retryDelayMs } from '@/features/forms/saveFlow'
import { jsonResponse, problem, resetSession, sentRequests, signIn } from '@/test/fakeApi'
import { sampleFixture, stubEntryBackend, type EntryBackendOptions } from '@/test/entryBackend'
import { ME_FIXTURES, MICRO_ENTRY, MIXED_GRANT, type SeededLogin } from '@/test/meFixtures'
import { renderRoute } from '@/test/renderRoute'

import {
  guyanaDateInput,
  guyanaInstant,
  normaliseTime,
  sampleSchema,
  sampleServerMessage,
  toSampleRequest,
} from './sampleForm'

const PAGE = '/d/haem-chem/samples/new'

type User = ReturnType<typeof userEvent.setup>

function asUser(login: SeededLogin, options: Partial<EntryBackendOptions> = {}) {
  const backend = stubEntryBackend({ me: ME_FIXTURES[login], samples: [], ...options })
  signIn(`test-token-${login}`)
  return backend
}

async function openPage(path = PAGE) {
  const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime.bind(vi) })
  const view = renderRoute(path)
  await screen.findByRole('heading', { level: 1, name: 'Register sample' })
  await waitFor(() => expect(screen.getByRole('textbox', { name: 'Patient code' })).toBeEnabled())
  // The form has placed its first focus (the first field, or earlier outcomes), so typing that
  // follows is not moved to another field by it.
  await waitFor(() => {
    const active = document.activeElement
    const earlier = screen.queryByRole('group', { name: 'Earlier saves' })
    expect(
      active === screen.getByRole('textbox', { name: 'Accession number' }) ||
        (!!earlier && earlier.contains(active)),
    ).toBe(true)
  })
  return { user, ...view }
}

async function fillSample(user: User, patientCode = '') {
  if (patientCode)
    await user.type(screen.getByRole('textbox', { name: 'Patient code' }), patientCode)
  await user.click(screen.getByRole('radio', { name: 'Female' }))
  await user.selectOptions(screen.getByRole('combobox', { name: 'Age band' }), '25-34')
  await user.selectOptions(screen.getByRole('combobox', { name: 'Region' }), '4')
  const date = screen.getByLabelText(/^Date received/)
  await user.clear(date)
  await user.type(date, '2026-11-16')
  const time = screen.getByRole('textbox', { name: 'Time received (24-hour, Guyana time)' })
  await user.clear(time)
  await user.type(time, '0905')
}

function alreadyLine() {
  return document.querySelector('[data-slot="already-registered"]') as HTMLElement
}

function saveStatus() {
  return screen
    .getAllByRole('status')
    .find((element) => element.closest('[data-slot="save-status"]'))!
}

describe('/d/$dept/samples/new', () => {
  beforeAll(async () => {
    await import('./SampleRegistrationPage')
  })

  let consoleError: MockInstance
  beforeEach(() => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    resetSession()
    clearEntryMemory()
    consoleError = vi.spyOn(console, 'error')
  })
  afterEach(() => {
    expect(consoleError).not.toHaveBeenCalled()
    resetSession()
    clearEntryMemory()
    vi.useRealTimers()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it.each([
    ['director', '/d/haem-chem/samples/new'],
    ['admin', '/d/haem-chem/samples/new'],
    ['serology.entry', '/d/haem-chem/samples/new'],
  ] as const)('%s gets "Page not found" on %s', async (login, path) => {
    asUser(login)
    renderRoute(path)
    expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
  })

  it('a mixed-grant user registers samples only where that department allows it', async () => {
    stubEntryBackend({ me: MIXED_GRANT })
    signIn()
    renderRoute('/d/haem-chem/samples/new')
    expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    cleanup()
    renderRoute('/d/serology/samples/new')
    expect(await screen.findByRole('heading', { level: 1, name: 'Register sample' })).toBeVisible()
  })

  it('a registration refused because another session holds a save says so, keeps the values and saves on the second press', async () => {
    const backend = asUser('haemchem.entry')
    const { user } = await openPage()
    // Another session's registration: on the server, with nothing of it in this page's memory.
    const { key } = backend.operations.issue('haemchem.entry', 'sample', 'haem-chem').body as {
      key: string
    }
    // Premise (M1.5d): that session's window stopped more than the lease ago.
    backend.operations.lapse(key)
    await fillSample(user, 'P-7F3K9Q')
    await user.click(screen.getByRole('button', { name: 'Register sample' }))

    const summary = await screen.findByRole('region', { name: 'Not saved (the new sample)' })
    await waitFor(() => expect(summary).toHaveFocus())
    expect(summary).toHaveAccessibleDescription(
      /^Your sample registration started at \d{2}:\d{2} in another tab or window did not go through\. Another save of yours was still in progress, so this one was not sent\. If this is the same entry, check the values and save it here, and do not save it in the other window as well\. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again\.$/,
    )
    expect(saveStatus()).toHaveTextContent('Not saved (the new sample): another save of yours')
    // The error line and the status line say what the summary says (Amendment 7, round 2).
    // The summary shows its description instead of an error list; the description ends with the
    // same sentence as the status line (the error line, as the form reads the refusal).
    expect(within(summary).queryAllByRole('listitem')).toEqual([])
    expect(saveStatus()).toHaveTextContent(
      'Not saved (the new sample): another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
    )
    expect(saveStatus()).toHaveAttribute('aria-live', 'off')
    const outcomes = screen.getByRole('group', { name: 'Earlier saves' })
    expect(outcomes).not.toHaveFocus()
    expect(outcomes).toHaveTextContent(
      /^Your sample registration started at \d{2}:\d{2} in another tab or window did not go through\.$/,
    )
    expect(within(outcomes).queryByRole('status')).toBeNull()
    expect(screen.getByRole('textbox', { name: 'Patient code' })).toHaveValue('P-7F3K9Q')
    expect(backend.creates).toHaveLength(0)

    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    expect(await screen.findByText(/^Sample registered: NPHRL-/)).toBeVisible()
    expect(backend.creates).toHaveLength(1)
    expect(screen.queryByRole('region', { name: 'Not saved (the new sample)' })).toBeNull()
  })

  it('a refused registration offers no link to the other sample and keeps it out of the handoff', async () => {
    const backend = asUser('haemchem.entry')
    const { user } = await openPage()
    const { key } = backend.operations.issue('haemchem.entry', 'sample', 'haem-chem').body as {
      key: string
    }
    const other = sampleFixture({
      id: '0193a1b2-0000-7000-8000-000000000088',
      accessionNo: 'NPHRL-261118-0009',
    })
    backend.samples.push(other)
    backend.operations.create('haemchem.entry', key, 'sample', 'haem-chem', () => ({
      status: 201,
      body: other,
    }))
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))

    const summary = await screen.findByRole('region', { name: 'Not saved (the new sample)' })
    expect(summary).toHaveAccessibleDescription(
      'Your sample registration in another tab or window was saved: sample NPHRL-261118-0009. Another save of yours was still in progress, so this one was not sent. If this is the same entry, it is already saved: do not save it again. If it is a different entry, check the values and save it here.',
    )
    // Focused; the error line and the status line say the same; the notice stays quiet.
    await waitFor(() => expect(summary).toHaveFocus())
    // The summary shows its description instead of an error list; the description ends with the
    // same sentence as the status line (the error line, as the form reads the refusal).
    expect(within(summary).queryAllByRole('listitem')).toEqual([])
    expect(saveStatus()).toHaveTextContent(
      'Not saved (the new sample): another save of yours was still in progress, so this one was not sent. If this is the same entry, it is already saved: do not save it again. If it is a different entry, check the values and save it here.',
    )
    const outcomes = screen.getByRole('group', { name: 'Earlier saves' })
    expect(outcomes).toHaveTextContent('Saved earlier: sample NPHRL-261118-0009')
    expect(outcomes).not.toHaveFocus()
    expect(within(outcomes).queryByRole('status')).toBeNull()
    expect(screen.queryByRole('link', { name: /^Enter a result for/ })).toBeNull()
    expect(peekHandoff('haemchem.entry', 'haem-chem')).toBeNull()
  })

  it('registers a sample with a generated patient code; focus returns for the next sample', async () => {
    const backend = asUser('haemchem.entry')
    const { user } = await openPage()
    await waitFor(() =>
      expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveFocus(),
    )
    expect(screen.getByRole('textbox', { name: 'Patient code' })).toHaveAccessibleDescription(
      expect.stringContaining('Leave empty for a new patient; a code will be created.'),
    )
    expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveAccessibleDescription(
      expect.stringContaining('Leave empty and the next number for that day will be used.'),
    )
    await fillSample(user)
    expect(screen.getByText('16 Nov 2026')).toBeVisible()
    await user.click(screen.getByRole('button', { name: 'Register sample' }))

    expect(await screen.findByText('Sample registered: NPHRL-261118-0001')).toBeVisible()
    // The generated patient code, from the response.
    expect(screen.getByText(/Patient P-9KXT4M, received/)).toBeVisible()
    expect(saveStatus()).toHaveTextContent(/Saved at \d{2}:\d{2}: sample NPHRL-261118-0001\./)
    expect(backend.calls).toEqual(['list', 'issue', 'create', 'ack'])
    expect(backend.creates).toEqual([
      {
        path: '/api/v1/samples',
        key: backend.operations.operations()[0]!.key,
        body: {
          department: 'haem-chem',
          sex: 'F',
          ageBand: '25-34',
          region: 4,
          receivedAt: '2026-11-16T09:05:00-04:00',
          priority: 'ROUTINE',
        },
      },
    ])
    await waitFor(() =>
      expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveFocus(),
    )
    expect(screen.getByRole('textbox', { name: 'Patient code' })).toHaveValue('')
    // The status line clears as soon as the next entry starts.
    await user.type(screen.getByRole('textbox', { name: 'Accession number' }), 'N')
    expect(saveStatus()).toBeEmptyDOMElement()
  })

  it('hands the accession number to the result form in memory only, never in history', async () => {
    const backend = asUser('haemchem.entry')
    const { user, router } = await openPage()
    await fillSample(user, 'p-7f3k9q')
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    await user.click(
      await screen.findByRole('link', { name: 'Enter a result for NPHRL-261118-0001' }),
    )
    await user.selectOptions(await screen.findByRole('combobox', { name: 'Test' }), 'glucose')
    expect(await screen.findByRole('group', { name: 'Sample found' })).toHaveTextContent(
      'NPHRL-261118-0001',
    )
    // Used once: cleared from memory.
    expect(peekHandoff('haemchem.entry', 'haem-chem')).toBeNull()
    expect(JSON.stringify(window.history.state ?? null)).not.toMatch(/NPHRL|P-7F3K9Q/)
    expect(JSON.stringify(router.state.location.state)).not.toMatch(/NPHRL|P-7F3K9Q/)
    expect(router.state.location.href).not.toMatch(/NPHRL|P-7F3K9Q/)
    expect(window.sessionStorage.length).toBe(1) // the session only
    expect(JSON.stringify(window.sessionStorage.getItem('nphrl.session'))).not.toMatch(/NPHRL/)
    expect(backend.creates).toHaveLength(1)
  })

  it('drops the handoff when the session changes', async () => {
    asUser('haemchem.entry')
    const { user } = await openPage()
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    await screen.findByText('Sample registered: NPHRL-261118-0001')
    expect(peekHandoff('haemchem.entry', 'haem-chem')).toBe('NPHRL-261118-0001')
    sessionStore.end('expired')
    expect(entryMemorySize().handoff).toBe(false)
  })

  it('checks the patient code and the required choices in the browser, in page order', async () => {
    const backend = asUser('haemchem.entry')
    const { user } = await openPage()
    const time = screen.getByRole('textbox', { name: 'Time received (24-hour, Guyana time)' })
    await user.clear(time)
    await user.type(time, '25:70')
    await user.type(screen.getByRole('textbox', { name: 'Patient code' }), 'P-7F3K9O')
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    expect(summary).toHaveFocus()
    expect(
      within(summary)
        .getAllByRole('link')
        .map((link) => link.textContent),
    ).toEqual([
      'Enter the time received as hours and minutes, for example 09:30.',
      'Enter the patient code as P- and 6 capital letters or digits, without 0, 1, I, L or O, for example P-7F3K9Q.',
      'Choose the patient’s sex, or Not known.',
      'Choose the age band.',
      'Choose the region.',
    ])
    expect(saveStatus()).toHaveTextContent(
      'Not saved: fix the problems listed at the top of the form.',
    )
    expect(backend.calls).toEqual(['list'])
  })

  it.each([
    [
      'Accession number already registered',
      'This accession number is already registered. Check the number, or leave it empty to have one generated.',
    ],
    ['Patient code not created', 'A new patient code could not be created. Try again.'],
  ])('a first-attempt 409 "%s" abandons the key and says "Not saved"', async (title, detail) => {
    const backend = asUser('haemchem.entry', {
      sampleWork: () => ({ status: 409, body: { status: 409, title, detail } }),
    })
    const { user } = await openPage()
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    expect(await screen.findByRole('region', { name: 'There is a problem' })).toHaveTextContent(
      detail,
    )
    expect(saveStatus()).toHaveTextContent('Not saved')
    expect(backend.calls).toEqual(['list', 'issue', 'create', 'abandon', 'ack'])
    await waitFor(() =>
      expect(screen.getByRole('button', { name: 'Register sample' })).toBeEnabled(),
    )
  })

  it('a first-attempt 400 shows the server’s field errors at the fields', async () => {
    asUser('haemchem.entry', {
      sampleWork: () => ({
        status: 400,
        body: {
          status: 400,
          title: 'Bad Request',
          errors: [
            { field: 'receivedAt', message: 'must not be in the future' },
            { field: 'Idempotency-Key', message: 'is required' },
          ],
        },
      }),
    })
    const { user } = await openPage()
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    expect(within(summary).getByRole('link')).toHaveTextContent(
      'Date and time received must not be in the future.',
    )
    expect(within(summary).getByRole('link')).toHaveAttribute('href', '#field-receivedDate')
    expect(summary).toHaveTextContent(
      'The request could not be read. Reload the page and try again.',
    )
    expect(summary).not.toHaveTextContent('Idempotency-Key')
  })

  it('no answer: "Save status unknown" at the top, locked, retried by the timers with the same key', async () => {
    const backend = asUser('haemchem.entry')
    backend.network.create = ['lose-request', 'lose-request']
    const { user } = await openPage()
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    const panel = await screen.findByRole('region', { name: 'Save status unknown' })
    await waitFor(() => expect(panel).toHaveFocus())
    expect(panel).toHaveTextContent('We could not confirm whether the new sample was saved.')
    expect(screen.getByRole('button', { name: 'Register sample' })).toBeDisabled()
    expect(screen.getByRole('textbox', { name: 'Patient code' })).toBeDisabled()
    await vi.advanceTimersByTimeAsync(retryDelayMs(1, null))
    await waitFor(() => expect(panel).toHaveTextContent('Checked again 1 time.'))
    await vi.advanceTimersByTimeAsync(retryDelayMs(2, null))
    expect(await screen.findByText('Sample registered: NPHRL-261118-0001')).toBeVisible()
    expect(backend.creates).toHaveLength(3)
    expect(new Set(backend.creates.map((create) => create.key)).size).toBe(1)
    expect(backend.samples).toHaveLength(1)
  })

  it('generated accession, lost answer, reload: recovered as "Saved earlier", then a result is entered for it', async () => {
    const backend = asUser('haemchem.entry')
    backend.network.create = ['lose-response']
    const { user } = await openPage()
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    await screen.findByRole('region', { name: 'Save status unknown' })
    // Reload: memory is gone; the server's list is the source of truth.
    cleanup()
    clearEntryMemory()
    const { user: again } = await openPage()
    expect(await screen.findByText('Saved earlier: sample NPHRL-261118-0001')).toBeVisible()
    // Shown at the top, focused, announced; the first field does not take the focus.
    const outcomes = screen.getByRole('group', { name: 'Earlier saves' })
    await waitFor(() => expect(outcomes).toHaveFocus())
    expect(within(outcomes).getByRole('status')).toHaveTextContent(
      'Saved earlier: sample NPHRL-261118-0001',
    )
    expect(screen.getByRole('main').scrollTop).toBe(0)
    await again.click(screen.getByRole('link', { name: 'Enter a result for NPHRL-261118-0001' }))
    await again.selectOptions(await screen.findByRole('combobox', { name: 'Test' }), 'glucose')
    await screen.findByRole('group', { name: 'Sample found' })
    await waitFor(() =>
      expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toBeEnabled(),
    )
    await again.type(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' }), '7.2')
    await again.click(screen.getByRole('button', { name: 'Save result' }))
    expect(await screen.findByText(/^Result saved: Glucose for NPHRL-261118-0001$/)).toBeVisible()
    // Exactly one sample, created once, under one key.
    expect(backend.samples).toHaveLength(1)
    expect(backend.creates.filter((create) => create.path === '/api/v1/samples')).toHaveLength(1)
  })

  it('leaving while a recovered sample is fetched acknowledges nothing; the accession is still recoverable', async () => {
    const backend = asUser('haemchem.entry')
    backend.network.create = ['lose-response']
    const { user } = await openPage()
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    await screen.findByRole('region', { name: 'Save status unknown' })
    // Reload, and leave while the recovered sample is being fetched.
    cleanup()
    clearEntryMemory()
    backend.network.fetch = ['hold']
    const { router } = renderRoute(PAGE)
    await screen.findByRole('heading', { level: 1, name: 'Register sample' })
    await waitFor(() => expect(backend.calls.at(-1)).toBe('list'))
    await router.navigate({ href: '/d/haem-chem/results' })
    await screen.findByRole('heading', { level: 1, name: 'Results' })
    backend.release()
    await vi.advanceTimersByTimeAsync(1000)
    expect(backend.calls.at(-1)).toBe('list')
    expect(backend.operations.operations()[0]!.acknowledgedAt).toBeNull()
    expect(peekHandoff('haemchem.entry', 'haem-chem')).toBeNull()
    // The next visit still recovers it, with its accession number.
    cleanup()
    clearEntryMemory()
    await openPage()
    expect(await screen.findByText('Saved earlier: sample NPHRL-261118-0001')).toBeVisible()
    expect(screen.getByRole('link', { name: 'Enter a result for NPHRL-261118-0001' })).toBeVisible()
    expect(backend.samples).toHaveLength(1)
  })

  it('Enter on the last field submits the form', async () => {
    const backend = asUser('haemchem.entry')
    const { user } = await openPage()
    await fillSample(user)
    screen.getByRole('combobox', { name: 'Region' }).focus()
    await user.keyboard('{Enter}')
    expect(await screen.findByText('Sample registered: NPHRL-261118-0001')).toBeVisible()
    expect(backend.creates).toHaveLength(1)
  })

  it('the page is back at the top as soon as the save is known, not later when the form unlocks (UI review of 8 Dec, note 6)', async () => {
    const backend = asUser('haemchem.entry')
    const { user } = await openPage()
    await fillSample(user)
    const main = screen.getByRole('main')
    main.scrollTop = 240
    // The acknowledgement is held: the save is known, the form still locked (the registered
    // sample is shown when it unlocks, with the page already at the top).
    backend.network.ack = ['hold']
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    await waitFor(() => expect(backend.calls).toContain('ack'))
    expect(screen.getByRole('textbox', { name: 'Accession number' })).toBeDisabled()
    expect(main.scrollTop).toBe(0)
    backend.release()
    await screen.findByRole('group', { name: 'Registered sample' })
    await waitFor(() =>
      expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveFocus(),
    )
    expect(main.scrollTop).toBe(0)
  })

  it('after a save the page is back at the top, as on QC entry: the heading in view, the save announced, focus on the accession number as before (M1.6)', async () => {
    asUser('haemchem.entry')
    const { user } = await openPage()
    await fillSample(user)
    // Scrolled down to the button, as at 1366×768.
    const main = screen.getByRole('main')
    main.scrollTop = 240
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    const registered = await screen.findByRole('group', { name: 'Registered sample' })
    // Announced by the polite status line; the next sample starts at the first field.
    const status = screen
      .getAllByRole('status')
      .find((element) => element.closest('[data-slot="save-status"]'))!
    expect(status).toHaveAttribute('aria-live', 'polite')
    expect(status).toHaveTextContent(/^Saved at \d{2}:\d{2}: sample NPHRL-261118-0001\.$/)
    await waitFor(() =>
      expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveFocus(),
    )
    expect(main.scrollTop).toBe(0)
    expect(screen.getByRole('heading', { level: 1, name: 'Register sample' })).toBeVisible()
    expect(registered).not.toHaveFocus()
  })

  // ---- save, then press again (S2.9b approach, plan S3.6) ----

  it('save, then press again: nothing is sent, the registered sample takes focus and a line says so', async () => {
    const backend = asUser('haemchem.entry')
    const { user } = await openPage()
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    const registered = await screen.findByRole('group', { name: 'Registered sample' })
    expect(registered).toHaveTextContent('Sample registered: NPHRL-261118-0001')
    await waitFor(() =>
      expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveFocus(),
    )
    expect(alreadyLine()).toBeEmptyDOMElement()

    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    await waitFor(() => expect(registered).toHaveFocus())
    // Focused by a mouse press too: the ring shows on any focus, not only keyboard focus
    // (S2.16 browser review S4).
    expect(registered).toHaveClass(
      'focus:outline-2',
      'focus:outline-offset-2',
      'focus:outline-focus',
    )
    // Seen by a mouse user too, next to the button.
    // Announced (a status region) and seen by a mouse user too, next to the button.
    expect(alreadyLine()).toHaveAttribute('role', 'status')
    expect(alreadyLine()).toHaveTextContent(
      /^NPHRL-261118-0001 is registered\. Fill in the form to register another sample\.$/,
    )
    expect(alreadyLine()).toBeVisible()
    expect(screen.queryByRole('region', { name: 'There is a problem' })).toBeNull()
    expect(saveStatus()).not.toHaveTextContent('Not saved')
    expect(saveStatus()).toHaveTextContent(/^Saved at \d{2}:\d{2}: sample NPHRL-261118-0001\.$/)
    // Enter on the last field is the same press.
    screen.getByRole('combobox', { name: 'Region' }).focus()
    await user.keyboard('{Enter}')
    await waitFor(() => expect(registered).toHaveFocus())
    expect(backend.creates).toHaveLength(1)
    expect(backend.calls).toEqual(['list', 'issue', 'create', 'ack'])

    // A change starts the next sample: the line goes, its problems are listed and name no
    // sample, and the green panel of the sample before goes too.
    await user.type(screen.getByRole('textbox', { name: 'Patient code' }), 'P')
    expect(alreadyLine()).toBeEmptyDOMElement()
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    expect(await screen.findByRole('region', { name: 'There is a problem' })).toHaveFocus()
    expect(saveStatus()).toHaveTextContent(
      /^Not saved: fix the problems listed at the top of the form\.$/,
    )
    expect(saveStatus()).not.toHaveTextContent('NPHRL-')
    expect(screen.queryByRole('group', { name: 'Registered sample' })).toBeNull()
    expect(backend.creates).toHaveLength(1)
  })

  it('a duplicate accession number is shown at the field, names the refused sample and clears the panel of the sample before', async () => {
    let attempts = 0
    const backend = asUser('haemchem.entry', {
      sampleWork: (body) => {
        attempts += 1
        if (attempts === 1) {
          return {
            status: 201,
            body: sampleFixture({ accessionNo: 'NPHRL-261118-0001', region: body.region }),
          }
        }
        return {
          status: 409,
          body: {
            status: 409,
            title: 'Accession number already registered',
            detail:
              'This accession number is already registered. Check the number, or leave it empty to have one generated.',
          },
        }
      },
    })
    const { user } = await openPage()
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    await screen.findByRole('group', { name: 'Registered sample' })

    const accession = screen.getByRole('textbox', { name: 'Accession number' })
    await user.type(accession, 'NPHRL-261118-0001')
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    const link = within(summary).getByRole('link')
    expect(link).toHaveTextContent(
      'This accession number is already registered. Check the number, or leave it empty to have one generated.',
    )
    expect(link).toHaveAttribute('href', '#field-accessionNo')
    expect(accession).toHaveAttribute('aria-invalid', 'true')
    expect(accession).toHaveAccessibleDescription(
      /^Error: This accession number is already registered\./,
    )
    expect(saveStatus()).toHaveTextContent(/^Not saved \(sample NPHRL-261118-0001\): /)
    // The green panel was about the sample before, not this one.
    expect(screen.queryByRole('group', { name: 'Registered sample' })).toBeNull()
    expect(backend.creates).toHaveLength(2)
  })

  it('a refusal by the server after a save names the sample it refused, never the one saved before (S3.6)', async () => {
    let attempts = 0
    const backend = asUser('haemchem.entry', {
      sampleWork: (body) => {
        attempts += 1
        if (attempts === 1) {
          return {
            status: 201,
            body: sampleFixture({ accessionNo: 'NPHRL-261118-0001', region: body.region }),
          }
        }
        return {
          status: 400,
          body: {
            status: 400,
            title: 'Bad Request',
            errors: [{ field: 'receivedAt', message: 'must not be in the future' }],
          },
        }
      },
    })
    const { user } = await openPage()
    // The first sample: no accession number typed, the server gives NPHRL-261118-0001.
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    const registered = await screen.findByRole('group', { name: 'Registered sample' })
    expect(registered).toHaveTextContent('Sample registered: NPHRL-261118-0001')
    await waitFor(() =>
      expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveFocus(),
    )

    // A different sample, refused by the server with a field error.
    await user.type(screen.getByRole('textbox', { name: 'Accession number' }), 'NPHRL-261118-0002')
    await fillSample(user, 'P-4MQ8ZT')
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    expect(within(summary).getByRole('link')).toHaveTextContent(
      'Date and time received must not be in the future.',
    )
    expect(saveStatus()).toHaveTextContent(
      /^Not saved \(sample NPHRL-261118-0002\): fix the problems listed at the top of the form\.$/,
    )
    expect(saveStatus()).not.toHaveTextContent('NPHRL-261118-0001')
    // The green panel was about the sample before, not this one.
    expect(screen.queryByRole('group', { name: 'Registered sample' })).toBeNull()
    expect(backend.creates).toHaveLength(2)
    expect(backend.creates[1]!.body).toMatchObject({ accessionNo: 'NPHRL-261118-0002' })
  })

  it('a patient-details conflict is shown at the patient code', async () => {
    asUser('haemchem.entry', {
      sampleWork: () => ({
        status: 409,
        body: {
          status: 409,
          title: 'Patient details do not match',
          detail:
            'This patient code is already registered with a different sex, age band or region. Check the patient code and details.',
        },
      }),
    })
    const { user } = await openPage()
    await fillSample(user, 'P-7F3K9Q')
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    expect(within(summary).getByRole('link')).toHaveAttribute('href', '#field-patientCode')
    expect(screen.getByRole('textbox', { name: 'Patient code' })).toHaveAttribute(
      'aria-invalid',
      'true',
    )
  })
})

// ---- the facility (plan S3b.3) ----

describe('/d/$dept/samples/new: facility', () => {
  beforeAll(async () => {
    await import('./SampleRegistrationPage')
  })

  let consoleError: MockInstance
  beforeEach(() => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    resetSession()
    clearEntryMemory()
    consoleError = vi.spyOn(console, 'error')
  })
  afterEach(() => {
    expect(consoleError).not.toHaveBeenCalled()
    resetSession()
    clearEntryMemory()
    vi.useRealTimers()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  const MICRO_PAGE = '/d/micro/samples/new'

  function asMicroEntry(options: Partial<EntryBackendOptions> = {}) {
    const backend = stubEntryBackend({ me: MICRO_ENTRY, samples: [], ...options })
    signIn('test-token-micro.entry')
    return backend
  }

  /**
   * Microbiology answered as a department with no tests (as it was before
   * S3b.4 added its culture): the empty-department behaviour of S3b.3.
   */
  function asMicroEntryWithoutTests() {
    return asMicroEntry({ departmentsWithoutTests: ['micro'] })
  }

  const facilitySelect = () => screen.getByRole('combobox', { name: 'Facility' })
  const offered = () =>
    within(facilitySelect())
      .getAllByRole('option')
      .map((option) => option.textContent)
  const nav = () => screen.getByRole('navigation', { name: 'Main navigation' })

  it('Microbiology needs a facility: required, checked in the browser in page order, nothing sent', async () => {
    const backend = asMicroEntry()
    const { user } = await openPage(MICRO_PAGE)
    expect(facilitySelect()).toHaveAttribute('aria-required', 'true')
    expect(facilitySelect()).toHaveAccessibleDescription('The facility that sent the sample.')
    // One list, ordered by name, each read as "Name (CODE)"; no separate search box.
    expect(offered()).toEqual([
      'Choose the facility',
      'BRH – Bartica Regional Hospital',
      'FWH – Fort Wellington Hospital',
      'GPH – Georgetown Public Hospital',
      'LRH – Lethem Regional Hospital',
      'LHC – Linden Hospital Complex',
      'MRH – Mabaruma Regional Hospital',
      'MDRH – Mahdia Regional Hospital',
      'NARH – New Amsterdam Regional Hospital',
      'SRH – Suddie Regional Hospital',
      'WDRH – West Demerara Regional Hospital',
    ])
    expect(screen.queryByRole('textbox', { name: /facility/i })).toBeNull()
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))

    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    expect(summary).toHaveFocus()
    const link = within(summary).getByRole('link')
    expect(link).toHaveTextContent('Choose the facility that sent the sample.')
    expect(link).toHaveAttribute('href', '#field-facilityCode')
    expect(facilitySelect()).toHaveAccessibleDescription(
      'Error: Choose the facility that sent the sample. The facility that sent the sample.',
    )
    expect(saveStatus()).toHaveTextContent(
      /^Not saved: fix the problems listed at the top of the form\.$/,
    )
    expect(backend.calls).toEqual(['list'])
    expect(backend.creates).toHaveLength(0)

    // Choosing one clears the problem at once.
    await user.selectOptions(facilitySelect(), 'GPH')
    await waitFor(() =>
      expect(screen.queryByRole('region', { name: 'There is a problem' })).toBeNull(),
    )
  })

  it('micro.entry chooses a facility by keyboard and registers the sample with its code', async () => {
    const backend = asMicroEntry()
    const { user } = await openPage(MICRO_PAGE)
    expect(document.title).toBe('Register sample – Microbiology – NPHRL Lab Data Platform')
    // Tab from the accession number reaches the facility list.
    await user.tab()
    expect(facilitySelect()).toHaveFocus()
    await user.selectOptions(facilitySelect(), 'NARH')
    expect(facilitySelect()).toHaveDisplayValue('NARH – New Amsterdam Regional Hospital')

    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    const registered = await screen.findByRole('group', { name: 'Registered sample' })
    expect(registered).toHaveTextContent('Sample registered: NPHRL-261118-0001')
    expect(registered).toHaveTextContent('Facility: NARH – New Amsterdam Regional Hospital.')
    expect(backend.creates).toEqual([
      {
        path: '/api/v1/samples',
        key: backend.operations.operations()[0]!.key,
        body: {
          department: 'micro',
          facilityCode: 'NARH',
          sex: 'F',
          ageBand: '25-34',
          region: 4,
          receivedAt: '2026-11-16T09:05:00-04:00',
          priority: 'ROUTINE',
        },
      },
    ])
    // Ready for the next sample: no facility chosen.
    await waitFor(() =>
      expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveFocus(),
    )
    expect(facilitySelect()).toHaveValue('')

    // Save, then press again: nothing is sent, and the registered sample takes focus.
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    await waitFor(() => expect(registered).toHaveFocus())
    expect(screen.queryByRole('region', { name: 'There is a problem' })).toBeNull()
    expect(backend.creates).toHaveLength(1)
  })

  it('offers only active facilities, ordered by name whatever order they come in', async () => {
    asMicroEntry({
      facilities: [
        { code: 'NARH', name: 'New Amsterdam Regional Hospital', region: 6, active: true },
        { code: 'OLD', name: 'Closed Facility Example', region: 5, active: false },
        { code: 'GPH', name: 'Georgetown Public Hospital', region: 4, active: true },
      ],
    })
    await openPage(MICRO_PAGE)
    expect(offered()).toEqual([
      'Choose the facility',
      'GPH – Georgetown Public Hospital',
      'NARH – New Amsterdam Regional Hospital',
    ])
  })

  it.each([
    ['is required', 'Choose the facility that sent the sample.'],
    ['Choose a facility from the list', 'Choose a facility from the list.'],
  ])('the server’s facility error "%s" is shown at the facility', async (message, shown) => {
    const backend = asMicroEntry({
      sampleWork: () => ({
        status: 400,
        body: {
          status: 400,
          title: 'Bad Request',
          errors: [{ field: 'facilityCode', message }],
        },
      }),
    })
    const { user } = await openPage(MICRO_PAGE)
    await user.selectOptions(facilitySelect(), 'GPH')
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    const link = within(summary).getByRole('link')
    expect(link).toHaveTextContent(shown)
    expect(link).toHaveAttribute('href', '#field-facilityCode')
    expect(facilitySelect()).toHaveAccessibleDescription(
      `Error: ${shown} The facility that sent the sample.`,
    )
    // The values stay, and the line names the sample the server refused.
    expect(facilitySelect()).toHaveValue('GPH')
    expect(saveStatus()).toHaveTextContent(/^Not saved \(the new sample\): /)
    expect(backend.creates).toHaveLength(1)
  })

  it('Haem/Chem: the facility is optional, "not recorded" when none is chosen, sent when chosen', async () => {
    const backend = asUser('haemchem.entry')
    const { user } = await openPage()
    expect(facilitySelect()).not.toHaveAttribute('aria-required')
    expect(facilitySelect()).toHaveAccessibleDescription(
      'Optional. The facility that sent the sample.',
    )
    expect(offered()[0]).toBe('Not recorded')
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    const registered = await screen.findByRole('group', { name: 'Registered sample' })
    expect(registered).toHaveTextContent('Facility: not recorded.')
    expect(backend.creates[0]!.body).not.toHaveProperty('facilityCode')

    await user.selectOptions(facilitySelect(), 'GPH')
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    await screen.findByText('Sample registered: NPHRL-261118-0002')
    expect(backend.creates[1]!.body).toMatchObject({ department: 'haem-chem', facilityCode: 'GPH' })
    expect(screen.getByRole('group', { name: 'Registered sample' })).toHaveTextContent(
      'Facility: GPH – Georgetown Public Hospital.',
    )
  })

  it('waits for each list: no form until both the department rule and the facilities are in', async () => {
    const backend = asMicroEntry()
    backend.network.departments = ['hold']
    backend.network.facilities = ['hold']
    renderRoute(MICRO_PAGE)
    expect(await screen.findByText('Loading the registration form…')).toBeVisible()
    await waitFor(() => expect(backend.calls).toEqual([]))
    // One list in: still waiting for the other.
    backend.release()
    await vi.advanceTimersByTimeAsync(50)
    expect(screen.getByText('Loading the registration form…')).toBeVisible()
    expect(screen.queryByRole('combobox', { name: 'Facility' })).toBeNull()
    expect(backend.creates).toHaveLength(0)
    // Then the facilities: the form opens with the rule applied.
    backend.release()
    await waitFor(() => expect(facilitySelect()).toHaveAttribute('aria-required', 'true'))
    expect(screen.queryByText('Loading the registration form…')).toBeNull()
  })

  it('waits for each list the other way round too', async () => {
    const backend = asMicroEntry()
    backend.network.facilities = ['hold']
    renderRoute(MICRO_PAGE)
    expect(await screen.findByText('Loading the registration form…')).toBeVisible()
    await vi.advanceTimersByTimeAsync(50)
    // The department rule is in, the facilities are not: still no form.
    expect(screen.getByText('Loading the registration form…')).toBeVisible()
    expect(screen.queryByRole('combobox', { name: 'Facility' })).toBeNull()
    backend.release()
    await waitFor(() => expect(facilitySelect()).toBeEnabled())
  })

  it('a failed refresh of either list after editing keeps the form and the values entered', async () => {
    const backend = asMicroEntry()
    const { user, queryClient } = await openPage(MICRO_PAGE)
    await user.selectOptions(facilitySelect(), 'NARH')
    await user.type(screen.getByRole('textbox', { name: 'Patient code' }), 'P-7F3K9Q')
    backend.network.facilities = ['lose-request', 'lose-request']
    backend.network.departments = ['lose-request', 'lose-request']
    await act(async () => {
      await Promise.all([
        queryClient.refetchQueries({ queryKey: registrationKeys.facilities }),
        queryClient.refetchQueries({ queryKey: registrationKeys.departments }),
      ])
    })
    await vi.advanceTimersByTimeAsync(5_000)
    expect(queryClient.getQueryState(registrationKeys.facilities)?.status).toBe('error')
    expect(queryClient.getQueryState(registrationKeys.departments)?.status).toBe('error')
    expect(screen.queryByRole('alert')).toBeNull()
    expect(facilitySelect()).toHaveValue('NARH')
    expect(facilitySelect()).toHaveAttribute('aria-required', 'true')
    expect(screen.getByRole('textbox', { name: 'Patient code' })).toHaveValue('P-7F3K9Q')
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    expect(await screen.findByText('Sample registered: NPHRL-261118-0001')).toBeVisible()
    expect(backend.creates[0]!.body).toMatchObject({ facilityCode: 'NARH' })
  })

  it('Microbiology without its facility list says so and loads on "Try again"', async () => {
    const backend = asMicroEntry()
    backend.network.facilities = ['lose-request', 'lose-request']
    renderRoute(MICRO_PAGE)
    expect(await screen.findByRole('alert', {}, { timeout: 5_000 })).toHaveTextContent(
      'The registration form could not be loaded.',
    )
    expect(screen.queryByRole('combobox', { name: 'Facility' })).toBeNull()
    const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime.bind(vi) })
    await user.click(screen.getByRole('button', { name: 'Try again' }))
    await waitFor(() => expect(facilitySelect()).toBeEnabled())
    expect(facilitySelect()).toHaveAttribute('aria-required', 'true')
  })

  it('Haem/Chem without the facility list still registers: the field says the list could not be loaded', async () => {
    const backend = asUser('haemchem.entry')
    backend.network.facilities = ['lose-request', 'lose-request']
    const { user } = await openPage()
    expect(screen.queryByRole('alert')).toBeNull()
    expect(facilitySelect()).toBeDisabled()
    expect(facilitySelect()).toHaveAccessibleDescription(
      'Optional. The facility list could not be loaded. You can register the sample without one, or reload the page to try again.',
    )
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    const registered = await screen.findByRole('group', { name: 'Registered sample' })
    expect(registered).toHaveTextContent('Facility: not recorded.')
    expect(backend.creates[0]!.body).not.toHaveProperty('facilityCode')
  })

  it('a department with no tests: no "Enter result" in the navigation or on the registered sample', async () => {
    asMicroEntryWithoutTests()
    const { user } = await openPage(MICRO_PAGE)
    await user.selectOptions(facilitySelect(), 'GPH')
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    const registered = await screen.findByRole('group', { name: 'Registered sample' })
    expect(within(registered).queryByRole('link')).toBeNull()
    await waitFor(() =>
      expect(within(nav()).queryByRole('link', { name: 'Enter result' })).toBeNull(),
    )
    expect(within(nav()).getByRole('link', { name: 'Register sample' })).toBeVisible()
  })

  it('without RESULT_READ the test list is never asked for, and "Enter result" follows RESULT_ENTER as before', async () => {
    // Entry and registration in Microbiology, but no permission to read results there.
    const permissions = ['SAMPLE_REGISTER', 'RESULT_ENTER']
    const backend = stubEntryBackend({
      me: {
        ...MICRO_ENTRY,
        username: 'micro.noread',
        permissions,
        departments: [{ code: 'micro', name: 'Microbiology', permissions }],
      },
      samples: [],
    })
    signIn('test-token-micro.noread')
    const { user } = await openPage(MICRO_PAGE)
    await user.selectOptions(facilitySelect(), 'GPH')
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    const registered = await screen.findByRole('group', { name: 'Registered sample' })
    expect(
      within(registered).getByRole('link', { name: 'Enter a result for NPHRL-261118-0001' }),
    ).toBeVisible()
    expect(within(nav()).getByRole('link', { name: 'Enter result' })).toBeVisible()
    await vi.advanceTimersByTimeAsync(1_000)
    expect(backend.testLists).toEqual([])
  })

  it('with RESULT_READ the test list is asked for', async () => {
    const backend = asMicroEntry()
    await openPage(MICRO_PAGE)
    await waitFor(() => expect(backend.testLists).toContain('micro'))
    // The navigation and the page share one cached list.
    expect(new Set(backend.testLists)).toEqual(new Set(['micro']))
  })

  it('Microbiology has its culture test (S3b.4): "Enter result" in the navigation and on the registered sample', async () => {
    const backend = asMicroEntry()
    const { user } = await openPage(MICRO_PAGE)
    await user.selectOptions(facilitySelect(), 'GPH')
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    const registered = await screen.findByRole('group', { name: 'Registered sample' })
    expect(
      within(registered).getByRole('link', { name: 'Enter a result for NPHRL-261118-0001' }),
    ).toBeVisible()
    expect(within(nav()).getByRole('link', { name: 'Enter result' })).toBeVisible()
    await waitFor(() => expect(backend.testLists).toContain('micro'))
    expect(within(nav()).getByRole('link', { name: 'Enter result' })).toBeVisible()
  })

  it('Haem/Chem has tests: "Enter result" stays in the navigation and on the registered sample', async () => {
    asUser('haemchem.entry')
    const { user } = await openPage()
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    await screen.findByRole('link', { name: 'Enter a result for NPHRL-261118-0001' })
    expect(within(nav()).getByRole('link', { name: 'Enter result' })).toBeVisible()
  })

  it('Results page of a department with no tests: no "Enter result" action, and the empty state does not suggest it', async () => {
    asMicroEntryWithoutTests()
    renderRoute('/d/micro/results')
    expect(await screen.findByText('No results in Microbiology yet.')).toBeVisible()
    expect(screen.getByText('Results entered in Microbiology will appear here.')).toBeVisible()
    expect(screen.queryByText(/Use Enter result/)).toBeNull()
    const main = screen.getByRole('main')
    expect(within(main).queryByRole('link', { name: 'Enter result' })).toBeNull()
    expect(within(main).getByRole('link', { name: 'Register sample' })).toBeVisible()
  })

  it('dashboard of a department with no tests: no "Enter result" action once its empty test list is in', async () => {
    const backend = asMicroEntryWithoutTests()
    renderRoute('/d/micro')
    await screen.findByRole('heading', { level: 1 })
    await waitFor(() => expect(backend.testLists).toContain('micro'))
    await vi.advanceTimersByTimeAsync(50)
    expect(
      within(screen.getByRole('main')).queryByRole('link', { name: 'Enter result' }),
    ).toBeNull()
  })

  // ---- an empty list, then a failed refresh: "Enter result" comes back (Codex round 3) ----

  /** Refresh Microbiology's cached (empty) test list and let it fail; the old data stays. */
  async function failTestsRefresh(
    backend: ReturnType<typeof stubEntryBackend>,
    queryClient: QueryClient,
  ) {
    expect(queryClient.getQueryState(entryKeys.tests('micro'))?.status).toBe('success')
    expect(queryClient.getQueryData(entryKeys.tests('micro'))).toEqual([])
    backend.network.tests = ['lose-request', 'lose-request']
    void queryClient.refetchQueries({ queryKey: entryKeys.tests('micro') })
    await vi.advanceTimersByTimeAsync(5_000)
    await waitFor(() =>
      expect(queryClient.getQueryState(entryKeys.tests('micro'))?.status).toBe('error'),
    )
    expect(queryClient.getQueryData(entryKeys.tests('micro'))).toEqual([])
  }

  it('a failed refresh of an empty test list brings "Enter result" back: sidebar and registered sample', async () => {
    const backend = asMicroEntryWithoutTests()
    const { user, queryClient } = await openPage(MICRO_PAGE)
    await user.selectOptions(facilitySelect(), 'GPH')
    await fillSample(user)
    await user.click(screen.getByRole('button', { name: 'Register sample' }))
    const registered = await screen.findByRole('group', { name: 'Registered sample' })
    await waitFor(() =>
      expect(within(nav()).queryByRole('link', { name: 'Enter result' })).toBeNull(),
    )
    expect(within(registered).queryByRole('link')).toBeNull()

    await failTestsRefresh(backend, queryClient)
    expect(within(nav()).getByRole('link', { name: 'Enter result' })).toBeVisible()
    expect(
      within(registered).getByRole('link', { name: 'Enter a result for NPHRL-261118-0001' }),
    ).toBeVisible()
  })

  it('a failed refresh of an empty test list brings "Enter result" back on the dashboard', async () => {
    const backend = asMicroEntryWithoutTests()
    const { queryClient } = renderRoute('/d/micro')
    await screen.findByRole('heading', { level: 1 })
    await waitFor(() =>
      expect(queryClient.getQueryState(entryKeys.tests('micro'))?.status).toBe('success'),
    )
    const main = () => screen.getByRole('main')
    expect(within(main()).queryByRole('link', { name: 'Enter result' })).toBeNull()

    await failTestsRefresh(backend, queryClient)
    expect(within(main()).getByRole('link', { name: 'Enter result' })).toBeVisible()
  })

  it('a failed refresh of an empty test list brings "Enter result" back on the Results page', async () => {
    const backend = asMicroEntryWithoutTests()
    const { queryClient } = renderRoute('/d/micro/results')
    expect(await screen.findByText('No results in Microbiology yet.')).toBeVisible()
    const main = () => screen.getByRole('main')
    expect(within(main()).queryByRole('link', { name: 'Enter result' })).toBeNull()

    await failTestsRefresh(backend, queryClient)
    expect(within(main()).getByRole('link', { name: 'Enter result' })).toBeVisible()
  })

  it('the result form of a department with no tests says so', async () => {
    asMicroEntryWithoutTests()
    renderRoute('/d/micro/results/new')
    expect(await screen.findByText('Microbiology has no tests set up yet.')).toBeVisible()
    expect(screen.getByText('Results can be entered once its tests are configured.')).toBeVisible()
    expect(screen.queryByRole('combobox', { name: 'Test' })).toBeNull()
  })
})

describe('sampleForm rules', () => {
  const now = Date.UTC(2026, 10, 18, 16, 0) // 18 Nov 2026, 12:00 in Guyana
  const valid = {
    accessionNo: '',
    facilityCode: '',
    patientCode: 'P-7F3K9Q',
    sex: 'U',
    ageBand: '65+',
    region: '10',
    receivedDate: '2026-11-18',
    receivedTime: '11:30',
    collectedDate: '',
    collectedTime: '',
    priority: 'URGENT',
  }
  const issues = (values: Partial<typeof valid>) => {
    const result = sampleSchema(() => now).safeParse({ ...valid, ...values })
    return result.success
      ? []
      : result.error.issues.map((issue) => `${String(issue.path[0])}: ${issue.message}`)
  }

  it('accepts a valid sample, with or without a patient code', () => {
    expect(issues({})).toEqual([])
    expect(issues({ patientCode: '' })).toEqual([])
  })

  it.each([
    'P-7F3K9',
    'P-7F3K9QQ',
    'P-0F3K9Q',
    'P-1F3K9Q',
    'P-IF3K9Q',
    'P-LF3K9Q',
    'P-OF3K9Q',
    'X-7F3K9Q',
  ])('refuses the patient code %s', (patientCode) => {
    expect(issues({ patientCode })[0]).toMatch(/^patientCode: Enter the patient code as P-/)
  })

  it('upper-cases a typed patient code and accession number', () => {
    const parsed = sampleSchema(() => now).parse({
      ...valid,
      patientCode: ' p-7f3k9q ',
      accessionNo: 'nphrl-261118-0002',
    })
    expect(parsed.patientCode).toBe('P-7F3K9Q')
    expect(parsed.accessionNo).toBe('NPHRL-261118-0002')
  })

  it('refuses a received time in the future and a collection after receipt', () => {
    expect(issues({ receivedTime: '12:10' })).toEqual([
      'receivedDate: The date and time received must not be in the future.',
    ])
    expect(issues({ collectedDate: '2026-11-18', collectedTime: '11:45' })).toEqual([
      'collectedDate: The date and time collected must not be after the date and time received.',
    ])
    expect(issues({ collectedDate: '2026-11-18' })[0]).toMatch(/^collectedTime: /)
  })

  it('works in Guyana time whatever the browser’s zone, and accepts times like 0815', () => {
    expect(guyanaDateInput(Date.UTC(2026, 10, 19, 2, 0))).toBe('2026-11-18')
    expect(guyanaInstant('2026-11-18', '23:30')).toBe('2026-11-18T23:30:00-04:00')
    expect(normaliseTime('7:05')).toBe('07:05')
    expect(normaliseTime('0815')).toBe('08:15')
    expect(normaliseTime('815')).toBe('08:15')
    expect(normaliseTime('8.15')).toBe('08:15')
    expect(normaliseTime('24:00')).toBeNull()
    expect(normaliseTime('2400')).toBeNull()
    expect(normaliseTime('1260')).toBeNull()
  })

  const listed = [{ code: 'GPH' }, { code: 'NARH' }]
  const withFacility = (required: boolean, facilityCode: string) => {
    const result = sampleSchema(() => now, { required, facilities: listed }).safeParse({
      ...valid,
      facilityCode,
    })
    return result.success
      ? []
      : result.error.issues.map((issue) => `${String(issue.path[0])}: ${issue.message}`)
  }

  it('needs a facility only where the department requires one, and only a listed one', () => {
    expect(withFacility(true, '')).toEqual([
      'facilityCode: Choose the facility that sent the sample.',
    ])
    expect(withFacility(false, '')).toEqual([])
    expect(withFacility(true, 'NARH')).toEqual([])
    expect(withFacility(false, 'GPH')).toEqual([])
    // A code restored from an earlier visit that is no longer offered.
    expect(withFacility(true, 'OLD')).toEqual(['facilityCode: Choose a facility from the list.'])
    expect(withFacility(false, 'OLD')).toEqual(['facilityCode: Choose a facility from the list.'])
  })

  it('sends the facility as its code, and leaves it out when none is chosen', () => {
    const parse = (facilityCode: string) =>
      sampleSchema(() => now, { required: false, facilities: listed }).parse({
        ...valid,
        facilityCode,
      })
    expect(toSampleRequest('micro', parse('NARH'))).toEqual({
      department: 'micro',
      facilityCode: 'NARH',
      patientCode: 'P-7F3K9Q',
      sex: 'U',
      ageBand: '65+',
      region: 10,
      receivedAt: '2026-11-18T11:30:00-04:00',
      priority: 'URGENT',
    })
    expect(toSampleRequest('haem-chem', parse(''))).not.toHaveProperty('facilityCode')
  })

  it('puts the server’s facility messages in the form’s words and leaves other fields alone', () => {
    expect(sampleServerMessage('facilityCode', 'is required')).toBe(
      'Choose the facility that sent the sample.',
    )
    expect(sampleServerMessage('facilityCode', 'Choose a facility from the list')).toBe(
      'Choose a facility from the list.',
    )
    expect(sampleServerMessage('receivedAt', 'must not be in the future')).toBe(
      'must not be in the future',
    )
  })
})

describe('/d/$dept/samples/new: the patient code hint (S3.6)', () => {
  beforeAll(async () => {
    await import('./SampleRegistrationPage')
  })
  beforeEach(() => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    resetSession()
    clearEntryMemory()
  })
  afterEach(() => {
    resetSession()
    clearEntryMemory()
    vi.useRealTimers()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('reads as one sentence, with the example code kept on one line', async () => {
    asUser('haemchem.entry')
    await openPage()
    const field = screen.getByRole('textbox', { name: 'Patient code' })
    expect(field).toHaveAccessibleDescription(
      'Leave empty for a new patient; a code will be created. For a returning patient, enter their code, for example P-7F3K9Q. Never a name.',
    )
    const example = document.querySelector('[data-slot="patient-code-example"]')!
    expect(example).toHaveTextContent('P-7F3K9Q')
    expect(example).toHaveClass('whitespace-nowrap')
  })
})

describe('/d/$dept/samples/new: a choice left empty after focus (UI acceptance B6, C3)', () => {
  const SEX_MESSAGE = 'Choose the patient’s sex, or Not known.'
  const BUILT_IN = /Invalid input|expected .* received/i

  beforeAll(async () => {
    await import('./SampleRegistrationPage')
  })
  let consoleError: MockInstance
  beforeEach(() => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    resetSession()
    clearEntryMemory()
    consoleError = vi.spyOn(console, 'error')
  })
  afterEach(() => {
    expect(consoleError).not.toHaveBeenCalled()
    resetSession()
    clearEntryMemory()
    vi.useRealTimers()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('the Sex group focused and left, then sent without a choice, shows the field’s own message', async () => {
    const backend = asUser('haemchem.entry')
    const { user } = await openPage()
    // Into the Sex group and out again by keyboard, nothing chosen.
    screen.getByRole('textbox', { name: 'Patient code' }).focus()
    await user.tab()
    expect(screen.getByRole('radio', { name: 'Female' })).toHaveFocus()
    await user.tab()
    expect(screen.getByRole('combobox', { name: 'Age band' })).toHaveFocus()
    await user.click(screen.getByRole('button', { name: 'Register sample' }))

    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    expect(within(summary).getByRole('link', { name: SEX_MESSAGE })).toBeVisible()
    const group = screen.getByRole('group', { name: /^Sex/ })
    expect(group).toHaveTextContent(`Error: ${SEX_MESSAGE}`)
    expect(document.body.textContent).not.toMatch(BUILT_IN)
    expect(backend.calls).toEqual(['list'])
  })

  it.each([null, undefined, '', 3])('the schema gives sex %s the field’s own message', (sex) => {
    const result = sampleSchema(() => Date.parse('2026-11-30T12:00:00-04:00')).safeParse({
      accessionNo: '',
      facilityCode: '',
      patientCode: '',
      sex,
      ageBand: '25-34',
      region: '4',
      receivedDate: '2026-11-30',
      receivedTime: '09:05',
      collectedDate: '',
      collectedTime: '',
      priority: 'ROUTINE',
    })
    expect(result.success).toBe(false)
    expect(result.error?.issues.map((issue) => [issue.path.join('.'), issue.message])).toEqual([
      ['sex', SEX_MESSAGE],
    ])
  })

  it('a null sex does not hide the checks across fields (received time)', () => {
    const result = sampleSchema(() => Date.parse('2026-11-30T12:00:00-04:00')).safeParse({
      accessionNo: '',
      facilityCode: '',
      patientCode: '',
      sex: null,
      ageBand: '25-34',
      region: '4',
      receivedDate: '2026-11-30',
      receivedTime: '25:70',
      collectedDate: '',
      collectedTime: '',
      priority: 'ROUTINE',
    })
    expect(result.error?.issues.map((issue) => issue.path.join('.'))).toEqual([
      'sex',
      'receivedTime',
    ])
  })

  it.each([false, true])(
    'every field null gives only the form’s own messages (facility required: %s)',
    (required) => {
      const result = sampleSchema(Date.now, {
        required,
        facilities: [{ code: 'NARH' }],
      }).safeParse({
        accessionNo: null,
        facilityCode: null,
        patientCode: null,
        sex: null,
        ageBand: null,
        region: null,
        receivedDate: null,
        receivedTime: null,
        collectedDate: null,
        collectedTime: null,
        priority: null,
      })
      expect(result.success).toBe(false)
      const messages = result.error?.issues.map((issue) => issue.message) ?? []
      expect(messages.length).toBeGreaterThan(0)
      for (const message of messages) expect(message).not.toMatch(BUILT_IN)
    },
  )
})

describe('/d/$dept/samples/new: the check after a registration that was not made (M1.6d, Amendment 8)', () => {
  const OWNER = 'haemchem.entry'
  const DEPARTMENT = 'haem-chem'
  /** The sample the other window (B) registers: received 16 Nov 2026, 09:05 Guyana time. */
  const B_SAMPLE = sampleFixture({
    id: '0193a1b2-0000-7000-8000-000000000301',
    accessionNo: 'NPHRL-261208-0012',
    patientCode: 'P-7F3K9Q',
    receivedAt: '2026-11-16T13:05:00Z',
  })
  const B_ITEM =
    /^NPHRL-261208-0012: patient P-7F3K9Q, received 16 Nov 2026, 09:05\. Registered at \d{2}:\d{2}\.$/
  const HEADING = 'Was this sample already registered?'
  const DISCARDED =
    'Not registered again. Nothing was saved, and the form is empty for the next sample.'

  beforeAll(async () => {
    await import('./SampleRegistrationPage')
  })
  let consoleError: MockInstance
  beforeEach(() => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    resetSession()
    clearEntryMemory()
    consoleError = vi.spyOn(console, 'error')
  })
  afterEach(() => {
    expect(consoleError).not.toHaveBeenCalled()
    resetSession()
    clearEntryMemory()
    vi.useRealTimers()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  function registerButton() {
    return screen.getByRole('button', { name: 'Register sample' })
  }

  /**
   * The reported fault, up to A's second press: A fills in a sample with the
   * accession number left blank and presses Register; before A's save reaches
   * the server, B (another window of the same user) cancels it with "Cancel the
   * earlier save" and registers the sample itself; A's save then arrives and is
   * refused as cancelled. A's form keeps its values.
   */
  async function cancelledFromB(backend: ReturnType<typeof stubEntryBackend>, user: User) {
    backend.network.create = ['hold']
    await fillSample(user, 'P-7F3K9Q')
    await user.click(registerButton())
    await waitFor(() => expect(backend.creates).toHaveLength(1))
    const aKey = backend.creates[0]!.key!
    // B: the earlier save cancelled and acknowledged, then the sample registered there.
    backend.operations.abandon(OWNER, aKey)
    backend.operations.ack(OWNER, aKey)
    const { key: bKey } = backend.operations.issue(OWNER, 'sample', DEPARTMENT).body as {
      key: string
    }
    backend.operations.create(OWNER, bKey, 'sample', DEPARTMENT, () => {
      backend.samples.push(B_SAMPLE)
      return { status: 201, body: B_SAMPLE }
    })
    backend.operations.ack(OWNER, bKey)
    // A's held create reaches the server now: refused, "Save cancelled".
    backend.release()
    await waitFor(() => expect(saveStatus()).toHaveTextContent(/^Not saved/))
    await waitFor(() => expect(registerButton()).toBeEnabled())
    expect(screen.getByRole('textbox', { name: 'Patient code' })).toHaveValue('P-7F3K9Q')
    expect(backend.samples).toEqual([B_SAMPLE])
  }

  /** A save of this user cancelled before the page opened (anchor (e)): the form opens armed. */
  function cancelledBeforeOpening(backend: ReturnType<typeof stubEntryBackend>) {
    const { key } = backend.operations.issue(OWNER, 'sample', DEPARTMENT).body as { key: string }
    backend.operations.abandon(OWNER, key)
    backend.operations.ack(OWNER, key)
  }

  it('the reported fault: A sees what B registered, focus on "Back to the form"; going back leaves the form as it was and one sample', async () => {
    const backend = asUser(OWNER)
    const { user } = await openPage()
    await cancelledFromB(backend, user)
    const before = backend.calls.length

    await user.click(registerButton())
    const region = await screen.findByRole('region', { name: HEADING })
    expect(region).toHaveTextContent(
      /^Was this sample already registered\?Your sample registration started at \d{2}:\d{2} was not saved\. Since then you registered these samples in Haematology\/Chemistry\. Compare them with the one in the form\./,
    )
    const items = within(region).getAllByRole('listitem')
    expect(items).toHaveLength(1)
    // B's accession number and time received, and no fact: A's accession number was left blank.
    expect(items[0]).toHaveTextContent(B_ITEM)
    await waitFor(() =>
      expect(within(region).getByRole('button', { name: 'Back to the form' })).toHaveFocus(),
    )
    // Asked first; nothing issued or sent.
    expect(backend.calls.slice(before)).toEqual(['later-saves'])
    expect(backend.creates).toHaveLength(1)
    // The form stays locked while the choices are shown.
    expect(screen.getByRole('textbox', { name: 'Patient code' })).toBeDisabled()
    expect(registerButton()).toBeDisabled()

    await user.click(within(region).getByRole('button', { name: 'Back to the form' }))
    expect(screen.queryByRole('region', { name: HEADING })).toBeNull()
    await waitFor(() => expect(registerButton()).toHaveFocus())
    expect(screen.getByRole('textbox', { name: 'Patient code' })).toHaveValue('P-7F3K9Q')
    expect(screen.getByRole('combobox', { name: 'Region' })).toHaveValue('4')
    expect(backend.samples).toEqual([B_SAMPLE])
    expect(backend.creates).toHaveLength(1)
    expect(backend.calls.slice(before)).toEqual(['later-saves'])

    // The anchor is kept: the next press asks again.
    await user.click(registerButton())
    expect(await screen.findByRole('region', { name: HEADING })).toBeVisible()
    expect(backend.calls.slice(before)).toEqual(['later-saves', 'later-saves'])
  })

  it('the reported fault: "Already registered, discard this one" leaves one sample and an empty form, and the notice takes focus', async () => {
    const backend = asUser(OWNER)
    const { user } = await openPage()
    await cancelledFromB(backend, user)
    const before = backend.calls.length

    await user.click(registerButton())
    const region = await screen.findByRole('region', { name: HEADING })
    await user.click(
      within(region).getByRole('button', { name: 'Already registered, discard this one' }),
    )

    const discarded = document.querySelector('[data-slot="save-discarded"]') as HTMLElement
    expect(discarded).toHaveTextContent(DISCARDED)
    expect(discarded).toHaveAttribute('role', 'status')
    await waitFor(() => expect(discarded).toHaveFocus())
    expect(screen.queryByRole('region', { name: HEADING })).toBeNull()
    expect(screen.getByRole('textbox', { name: 'Patient code' })).toHaveValue('')
    expect(screen.getByRole('combobox', { name: 'Region' })).toHaveValue('')
    expect(screen.getByRole('textbox', { name: 'Patient code' })).toBeEnabled()
    // Nothing was sent: no key, no create; one sample, B's.
    expect(backend.calls.slice(before)).toEqual(['later-saves'])
    expect(backend.creates).toHaveLength(1)
    expect(backend.samples).toEqual([B_SAMPLE])
    expect(saveStatus()).toBeEmptyDOMElement()

    // The anchor is used up: the next sample goes straight through.
    await fillSample(user, 'P-4HQ2KM')
    expect(document.querySelector('[data-slot="save-discarded"]')).toBeNull()
    await user.click(registerButton())
    expect(await screen.findByText(/^Sample registered: NPHRL-/)).toBeVisible()
    expect(backend.calls.slice(before)).toEqual(['later-saves', 'issue', 'create', 'ack'])
    expect(backend.samples).toHaveLength(2)
  })

  it('the reported fault: "This is a different sample, register it" leaves two samples', async () => {
    const backend = asUser(OWNER)
    const { user } = await openPage()
    await cancelledFromB(backend, user)
    const before = backend.calls.length

    await user.click(registerButton())
    const region = await screen.findByRole('region', { name: HEADING })
    await user.click(
      within(region).getByRole('button', { name: 'This is a different sample, register it' }),
    )
    expect(await screen.findByText(/^Sample registered: NPHRL-/)).toBeVisible()
    expect(backend.calls.slice(before)).toEqual(['later-saves', 'issue', 'create', 'ack'])
    expect(backend.samples).toHaveLength(2)
    expect(backend.samples[1]!.patientCode).toBe('P-7F3K9Q')
  })

  it('a typed accession number equal to a listed sample’s is stated as a fact on that item', async () => {
    const backend = asUser(OWNER)
    const { user } = await openPage()
    backend.network.create = ['hold']
    await user.type(screen.getByRole('textbox', { name: 'Accession number' }), 'NPHRL-261208-0012')
    await fillSample(user, 'P-7F3K9Q')
    await user.click(registerButton())
    await waitFor(() => expect(backend.creates).toHaveLength(1))
    const aKey = backend.creates[0]!.key!
    backend.operations.abandon(OWNER, aKey)
    backend.operations.ack(OWNER, aKey)
    const { key: bKey } = backend.operations.issue(OWNER, 'sample', DEPARTMENT).body as {
      key: string
    }
    backend.operations.create(OWNER, bKey, 'sample', DEPARTMENT, () => {
      backend.samples.push(B_SAMPLE)
      return { status: 201, body: B_SAMPLE }
    })
    backend.operations.ack(OWNER, bKey)
    backend.release()
    await waitFor(() => expect(registerButton()).toBeEnabled())

    await user.click(registerButton())
    const region = await screen.findByRole('region', { name: HEADING })
    const [item] = within(region).getAllByRole('listitem')
    expect(item).toHaveTextContent('Same accession number as the one in the form.')
    expect(region).not.toHaveTextContent(/duplicate/i)
  })

  it.each([
    [
      'left blank',
      '',
      'Look in the other window first. If this sample is already registered there, registering it here makes a second copy.',
    ],
    [
      'typed',
      'NPHRL-261208-0044',
      'Look in the other window first. If this sample is already registered there with this accession number, registering it here will be refused.',
    ],
  ])(
    'the list could not be read, accession number %s: its own body; "Try again" asks again',
    async (_case, accession, body) => {
      const backend = asUser(OWNER)
      cancelledBeforeOpening(backend)
      const { user } = await openPage()
      if (accession)
        await user.type(screen.getByRole('textbox', { name: 'Accession number' }), accession)
      await fillSample(user)
      backend.network['later-saves'] = ['lose-request']
      const before = backend.calls.length
      await user.click(registerButton())

      const region = await screen.findByRole('region', {
        name: 'Could not check what you registered since then',
      })
      expect(region).toHaveTextContent(body)
      await waitFor(() =>
        expect(within(region).getByRole('button', { name: 'Back to the form' })).toHaveFocus(),
      )
      expect(within(region).getByRole('button', { name: 'Register it anyway' })).toBeVisible()
      expect(backend.calls.slice(before)).toEqual(['later-saves'])

      // Try again: nothing was registered since, so the save goes through with no question.
      await user.click(within(region).getByRole('button', { name: 'Try again' }))
      expect(await screen.findByText(/^Sample registered: NPHRL-/)).toBeVisible()
      expect(backend.calls.slice(before)).toEqual([
        'later-saves',
        'later-saves',
        'issue',
        'create',
        'ack',
      ])
    },
  )

  it('the earlier save is no longer available: no "Try again"; "Register it anyway" registers it', async () => {
    const backend = asUser(OWNER)
    cancelledBeforeOpening(backend)
    const { user } = await openPage()
    await user.type(screen.getByRole('textbox', { name: 'Accession number' }), 'NPHRL-261208-0044')
    await fillSample(user)
    // The earlier save's key is no longer available to this user (404).
    backend.operations.revoked.add(`${OWNER}|${DEPARTMENT}`)
    await user.click(registerButton())
    const region = await screen.findByRole('region', {
      name: 'Cannot show what you registered since then',
    })
    expect(region).toHaveTextContent(
      'Look in the other window first. If this sample is already registered there with this accession number, registering it here will be refused.',
    )
    expect(within(region).queryByRole('button', { name: 'Try again' })).toBeNull()
    await waitFor(() =>
      expect(within(region).getByRole('button', { name: 'Back to the form' })).toHaveFocus(),
    )
    backend.operations.revoked.clear()
    const before = backend.calls.length
    await user.click(within(region).getByRole('button', { name: 'Register it anyway' }))
    expect(await screen.findByText('Sample registered: NPHRL-261208-0044')).toBeVisible()
    expect(backend.calls.slice(before)).toEqual(['issue', 'create', 'ack'])
  })

  it('an armed form really asks: a press of Register calls the later-saves endpoint before any issue or create (privacy review of M1-U2c)', async () => {
    const backend = asUser(OWNER)
    cancelledBeforeOpening(backend)
    const { user } = await openPage()
    // The recovery asked for this user's recently cancelled registrations (anchor (e)).
    expect(backend.recentlyAbandoned).toEqual(['sample'])
    await fillSample(user)
    const before = backend.calls.length
    await user.click(registerButton())
    expect(await screen.findByText(/^Sample registered: NPHRL-/)).toBeVisible()
    const after = backend.calls.slice(before)
    expect(after).toEqual(['later-saves', 'issue', 'create', 'ack'])
    expect(after.indexOf('later-saves')).toBeLessThan(after.indexOf('issue'))
    expect(after.indexOf('later-saves')).toBeLessThan(after.indexOf('create'))
    // Nothing registered since: no question was shown.
    expect(screen.queryByRole('region', { name: HEADING })).toBeNull()
  })

  it('the session ends while the choices are shown: the screen shows nothing of them afterwards', async () => {
    const backend = asUser(OWNER)
    const { user } = await openPage()
    await cancelledFromB(backend, user)
    await user.click(registerButton())
    expect(await screen.findByRole('region', { name: HEADING })).toHaveTextContent(
      'NPHRL-261208-0012',
    )
    act(() => sessionStore.end('expired'))
    await screen.findByRole('heading', { level: 1, name: 'Sign in' })
    expect(screen.queryByRole('region', { name: HEADING })).toBeNull()
    expect(document.body).not.toHaveTextContent('NPHRL-261208-0012')
    expect(document.body).not.toHaveTextContent('P-7F3K9Q')
    // Nothing of the entry or the listed sample went to browser storage.
    for (const storage of [window.sessionStorage, window.localStorage]) {
      for (let index = 0; index < storage.length; index += 1) {
        const value = storage.getItem(storage.key(index)!) ?? ''
        expect(value).not.toContain('NPHRL-261208-0012')
        expect(value).not.toContain('P-7F3K9Q')
      }
    }
    expect(backend.samples).toEqual([B_SAMPLE])
  })

  it('another user signs in while the choices are shown: the panel and its records are gone', async () => {
    const backend = asUser(OWNER)
    const { user } = await openPage()
    await cancelledFromB(backend, user)
    await user.click(registerButton())
    expect(await screen.findByRole('region', { name: HEADING })).toBeVisible()
    act(() => announceSignedIn('haemchem.head'))
    expect(screen.queryByRole('region', { name: HEADING })).toBeNull()
    expect(document.body).not.toHaveTextContent('NPHRL-261208-0012')
    expect(backend.samples).toEqual([B_SAMPLE])
    expect(backend.creates).toHaveLength(1)
    /*
     * What the surface does with the typed entry (M1-U2d privacy review, G5): the form stays
     * locked with the first user's typed values in its fields, as a dead session leaves any form;
     * nothing can be sent from it. In the running application this state cannot be reached: one
     * session per tab, `/login` redirects while a session exists, and a session end unmounts the
     * page before anyone else can sign in. Pinned here so that it is deliberate, not accidental.
     */
    expect(screen.getByRole('textbox', { name: 'Patient code' })).toBeDisabled()
    expect(screen.getByRole('textbox', { name: 'Patient code' })).toHaveValue('P-7F3K9Q')
    expect(registerButton()).toBeDisabled()
    expect(document.querySelector('[data-slot="save-checkpoint-checking"]')).toBeNull()
  })

  it('nothing of the entry or the listed sample is in the address', async () => {
    const backend = asUser(OWNER)
    const { user, router } = await openPage()
    await cancelledFromB(backend, user)
    await user.click(registerButton())
    await screen.findByRole('region', { name: HEADING })
    expect(router.state.location.href).not.toMatch(/NPHRL|P-7F3K9Q/)
    expect(JSON.stringify(router.state.location.state)).not.toMatch(/NPHRL|P-7F3K9Q/)
    expect(JSON.stringify(window.history.state ?? null)).not.toMatch(/NPHRL|P-7F3K9Q/)
    for (const request of sentRequests(backend.fetch)) {
      const url = new URL(request.url)
      expect(url.href).not.toContain('NPHRL-261208-0012')
      expect(url.href).not.toContain('P-7F3K9Q')
    }
  })

  it('items whose record cannot be read (403, 404) or that have no record link read "A sample you registered at HH:MM." and show nothing of the record (M1-U2d privacy review, G2)', async () => {
    const backend = asUser(OWNER)
    const { user } = await openPage()
    await cancelledFromB(backend, user)
    // B registers three more: one whose record GET is refused (403), one whose record is gone
    // (404), and one listed without a record link.
    const refused = sampleFixture({
      id: '0193a1b2-0000-7000-8000-000000000302',
      accessionNo: 'NPHRL-261208-0021',
      patientCode: 'P-3MXW7R',
      receivedAt: '2026-11-16T13:10:00Z',
    })
    const gone = sampleFixture({
      id: '0193a1b2-0000-7000-8000-000000000303',
      accessionNo: 'NPHRL-261208-0022',
      patientCode: 'P-8WQH2D',
      receivedAt: '2026-11-16T13:15:00Z',
    })
    const noLink = sampleFixture({
      id: '0193a1b2-0000-7000-8000-000000000304',
      accessionNo: 'NPHRL-261208-0023',
      patientCode: 'P-6TJN4C',
      receivedAt: '2026-11-16T13:20:00Z',
    })
    for (const sample of [refused, gone, noLink]) {
      const { key } = backend.operations.issue(OWNER, 'sample', DEPARTMENT).body as {
        key: string
      }
      backend.operations.create(OWNER, key, 'sample', DEPARTMENT, () => {
        if (sample !== gone) backend.samples.push(sample)
        return { status: 201, body: sample }
      })
      backend.operations.ack(OWNER, key)
    }
    const original = backend.fetch.getMockImplementation()!
    backend.fetch.mockImplementation(async (input: RequestInfo | URL) => {
      const request = input instanceof Request ? input : new Request(input)
      const { pathname } = new URL(request.url)
      if (pathname === `/api/v1/samples/${refused.id}`) {
        return jsonResponse(403, problem(403, 'Forbidden'))
      }
      const response = await original(request)
      if (!pathname.endsWith('/later-saves') || !response.ok) return response
      const answer = (await response.json()) as {
        saves: { savedAt: string; resource: { id: string } | null }[]
        more: boolean
      }
      return jsonResponse(200, {
        ...answer,
        saves: answer.saves.map((save) =>
          save.resource?.id === noLink.id ? { ...save, resource: null } : save,
        ),
      })
    })

    await user.click(registerButton())
    const region = await screen.findByRole('region', { name: HEADING })
    const items = within(region).getAllByRole('listitem')
    expect(items).toHaveLength(4)
    // The readable one keeps its details.
    expect(items[0]).toHaveTextContent(B_ITEM)
    for (const item of items.slice(1)) {
      expect(item.textContent).toMatch(/^A sample you registered at \d{2}:\d{2}\.$/)
    }
    for (const text of [
      'NPHRL-261208-0021',
      'P-3MXW7R',
      'NPHRL-261208-0022',
      'P-8WQH2D',
      'NPHRL-261208-0023',
      'P-6TJN4C',
    ]) {
      expect(document.body).not.toHaveTextContent(text)
    }
    // The refused and the gone record were asked for; the one without a link was not.
    const asked = sentRequests(backend.fetch).map((request) => new URL(request.url).pathname)
    expect(asked).toContain(`/api/v1/samples/${refused.id}`)
    expect(asked).toContain(`/api/v1/samples/${gone.id}`)
    expect(asked).not.toContain(`/api/v1/samples/${noLink.id}`)
  })

  it.each([
    ['the status line while the list is read', 'hold'],
    ['the "could not check" variant', 'lose-request'],
  ] as const)(
    'the session ends during %s: afterwards neither is on screen and nothing was sent (M1-U2d privacy review, G3)',
    async (_case, mode) => {
      const CHECKING = 'Checking what you registered since the save that was not made…'
      const FAILED = 'Could not check what you registered since then'
      const backend = asUser(OWNER)
      cancelledBeforeOpening(backend)
      const { user } = await openPage()
      await fillSample(user, 'P-7F3K9Q')
      backend.network['later-saves'] = [mode]
      const before = backend.calls.length
      await user.click(registerButton())
      if (mode === 'hold') {
        // The announced line above the form (the same text also stands, plain, beside Register).
        expect(await screen.findByText(CHECKING, { selector: '[role="status"]' })).toHaveAttribute(
          'role',
          'status',
        )
      } else {
        expect(await screen.findByRole('region', { name: FAILED })).toBeVisible()
      }

      act(() => sessionStore.end('expired'))
      await screen.findByRole('heading', { level: 1, name: 'Sign in' })
      // A held list answer arrives after the end: nothing is shown or sent for it.
      backend.release()
      await act(async () => {
        await vi.advanceTimersByTimeAsync(1_000)
      })
      expect(screen.queryByText(CHECKING)).toBeNull()
      expect(screen.queryByRole('region', { name: FAILED })).toBeNull()
      expect(backend.calls.slice(before)).toEqual(['later-saves'])
      expect(backend.creates).toEqual([])
    },
  )

  it('the listed records never enter the query cache (M1-U2d privacy review, G4)', async () => {
    const backend = asUser(OWNER)
    const { user, queryClient } = await openPage()
    await cancelledFromB(backend, user)
    await user.click(registerButton())
    const region = await screen.findByRole('region', { name: HEADING })
    expect(region).toHaveTextContent('NPHRL-261208-0012')
    // Read through the flow's own requests, never through a cached query: a change that read them
    // with a query (and so kept them after the panel goes) fails here.
    const queries = queryClient.getQueryCache().getAll()
    expect(queries.length).toBeGreaterThan(0)
    for (const query of queries) {
      const held = JSON.stringify({ key: query.queryKey, data: query.state.data ?? null })
      expect(held).not.toContain('NPHRL-261208-0012')
      expect(held).not.toContain(B_SAMPLE.id)
    }
    for (const mutation of queryClient.getMutationCache().getAll()) {
      expect(JSON.stringify(mutation.state)).not.toContain('NPHRL-261208-0012')
    }
  })

  it.each(['an empty answer', 'the choices', 'a failure'] as const)(
    'while the list is read, the checking text is beside Register in its status area and announced once; gone after %s (M1-U2d browser review)',
    async (outcome) => {
      const CHECKING = 'Checking what you registered since the save that was not made…'
      const backend = asUser(OWNER)
      cancelledBeforeOpening(backend)
      if (outcome === 'the choices') {
        const { key } = backend.operations.issue(OWNER, 'sample', DEPARTMENT).body as {
          key: string
        }
        backend.operations.create(OWNER, key, 'sample', DEPARTMENT, () => {
          backend.samples.push(B_SAMPLE)
          return { status: 201, body: B_SAMPLE }
        })
        backend.operations.ack(OWNER, key)
      }
      const { user } = await openPage()
      await fillSample(user)
      backend.network['later-saves'] = ['hold']
      await user.click(registerButton())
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
      backend.release()
      if (outcome === 'an empty answer') {
        expect(await screen.findByText(/^Sample registered: NPHRL-/)).toBeVisible()
      } else if (outcome === 'the choices') {
        expect(await screen.findByRole('region', { name: HEADING })).toBeVisible()
      } else {
        expect(
          await screen.findByRole('region', { name: 'Cannot show what you registered since then' }),
        ).toBeVisible()
      }
      expect(within(area).queryByText(CHECKING)).toBeNull()
      expect(screen.queryByText(CHECKING)).toBeNull()
      backend.operations.revoked.clear()
    },
  )
})
