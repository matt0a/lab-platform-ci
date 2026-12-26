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

import type { Me } from '@/api/auth'
import { sessionStore } from '@/api/session'
import { announceSignedIn } from '@/api/identity'
import { dashboardKeys } from '@/api/dashboard'
import {
  clearEntryMemory,
  entryMemorySize,
  heldSaves,
  setHandoff,
} from '@/features/forms/entryMemory'
import { formatTime } from '@/lib/format'
import { retryDelayMs, WAIT_POLL_MS } from '@/features/forms/saveFlow'
import { hoursFromNow, jsonResponse, resetSession, sentRequests, signIn } from '@/test/fakeApi'
import { FAKE_LEASE_MS } from '@/test/fakeOperations'
import {
  resultFixture,
  sampleFixture,
  stubEntryBackend,
  type EntryBackendOptions,
} from '@/test/entryBackend'
import { ME_FIXTURES, MIXED_GRANT, type SeededLogin } from '@/test/meFixtures'
import { openNavGroup } from '@/test/navigation'
import { renderRoute } from '@/test/renderRoute'

const GLUCOSE_PAGE = '/d/haem-chem/results/new?test=glucose'
const SAMPLE = sampleFixture()
const SUBJECT = 'Glucose for NPHRL-261118-0001'

type User = ReturnType<typeof userEvent.setup>

function asUser(login: SeededLogin, options: Partial<EntryBackendOptions> = {}) {
  const backend = stubEntryBackend({ me: ME_FIXTURES[login], samples: [SAMPLE], ...options })
  signIn(`test-token-${login}`)
  return backend
}

/** Advance fake timers with userEvent (pointer and keyboard delays). */
function setupUser(): User {
  return userEvent.setup({ advanceTimers: vi.advanceTimersByTime.bind(vi) })
}

async function openPage(path = GLUCOSE_PAGE) {
  const user = setupUser()
  const view = renderRoute(path)
  await screen.findByRole('heading', { level: 1, name: 'Enter result' })
  return { user, ...view }
}

/** Wait until the recovery gate has unlocked the form. */
async function unlocked(name = 'Glucose (mmol/L)') {
  await waitFor(() => expect(screen.getByRole('textbox', { name })).toBeEnabled())
}

/**
 * After a save: wait until the form unlocks. The notice shows before the
 * acknowledgement returns, and the test list and fields stay disabled until
 * it does; an action on a disabled control is silently lost.
 */
async function unlockedAfterSave(field = 'Kit lot number') {
  await unlocked(field)
  await waitFor(() => expect(screen.getByRole('combobox', { name: 'Test' })).toBeEnabled())
}

async function openGlucose() {
  const opened = await openPage()
  await unlocked()
  return opened
}

async function findSample(user: User, accession = SAMPLE.accessionNo) {
  const input = screen.getByRole('textbox', { name: 'Accession number' })
  await user.clear(input)
  await user.type(input, accession)
  await user.click(screen.getByRole('button', { name: 'Find sample' }))
}

async function enterGlucose(user: User, value = '7.2', accession = SAMPLE.accessionNo) {
  await findSample(user, accession)
  await screen.findByRole('group', { name: 'Sample found' })
  const input = screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })
  await user.clear(input)
  await user.type(input, value)
  await user.click(screen.getByRole('button', { name: 'Save result' }))
}

function saveStatus() {
  return screen
    .getAllByRole('status')
    .find((element) => element.closest('[data-slot="save-status"]'))!
}

function unknownPanel() {
  return screen.getByRole('region', { name: 'Save status unknown' })
}

/** The line while the page waits for an earlier save that is still being sent (M1.5d). */
const WAITING_LINE =
  /^An earlier save of yours, started at \d{2}:\d{2}, is still being sent\. Waiting for it…$/

/** The query of every abandon sent so far: `?ifInactive=true` for the conditional one (M1.5d). */
function abandonQueries(backend: ReturnType<typeof stubEntryBackend>) {
  return sentRequests(backend.fetch)
    .map((request) => new URL(request.url))
    .filter((url) => url.pathname.endsWith('/abandon'))
    .map((url) => url.search)
}

/** Unmount and start again with an empty memory: what a page reload does. */
function reload() {
  cleanup()
  clearEntryMemory()
}

describe('/d/$dept/results/new', () => {
  beforeAll(async () => {
    // Code-split route modules: load once so the first test does not time out.
    await import('./ResultEntryPage')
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

  describe('access by department permission', () => {
    it.each([
      ['director', '/d/haem-chem/results/new'],
      ['admin', '/d/haem-chem/results/new'],
      ['serology.entry', '/d/haem-chem/results/new'],
      ['haemchem.entry', '/d/serology/results/new'],
    ] as const)('%s gets "Page not found" on %s', async (login, path) => {
      asUser(login)
      renderRoute(path)
      expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    })

    it('a mixed-grant user enters results only where that department allows it', async () => {
      stubEntryBackend({ me: MIXED_GRANT })
      signIn()
      renderRoute('/d/haem-chem/results/new')
      expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
      cleanup()
      renderRoute('/d/serology/results/new')
      expect(await screen.findByRole('heading', { level: 1, name: 'Enter result' })).toBeVisible()
      const nav = screen.getByRole('navigation', { name: 'Main navigation' })
      const hrefs = () =>
        within(nav)
          .getAllByRole('link')
          .map((link) => link.getAttribute('href'))
      // S3.6a: only the group holding the current page is open at first.
      expect(hrefs()).toEqual([
        '/departments',
        '/d/serology',
        '/d/serology/results',
        '/d/serology/qc',
        '/d/serology/samples/new',
        '/d/serology/results/new',
      ])
      await openNavGroup(setupUser(), 'Haematology/Chemistry')
      expect(hrefs()).toEqual([
        '/departments',
        '/d/haem-chem',
        '/d/haem-chem/results',
        '/d/haem-chem/qc',
        '/d/serology',
        '/d/serology/results',
        '/d/serology/qc',
        '/d/serology/samples/new',
        '/d/serology/results/new',
      ])
    })

    // S3.6a: for Director and Admin the Serology group starts closed on a Haem/Chem
    // page (its three links not shown until it is opened); the full list is unchanged.
    const DIRECTOR_HAEM_CHEM_OPEN = [
      'Director hub',
      'Departments',
      'Dashboard',
      'Results',
      'Quality control',
      'Audit log',
    ]
    it.each([
      [
        'haemchem.entry',
        ['Dashboard', 'Results', 'Quality control', 'Register sample', 'Enter result'],
        null,
      ],
      [
        'director',
        [
          'Director hub',
          'Departments',
          'Dashboard',
          'Results',
          'Quality control',
          'Dashboard',
          'Results',
          'Quality control',
          'Audit log',
        ],
        DIRECTOR_HAEM_CHEM_OPEN,
      ],
      [
        'admin',
        [
          'Director hub',
          'Departments',
          'Dashboard',
          'Results',
          'Quality control',
          'Dashboard',
          'Results',
          'Quality control',
          'Audit log',
        ],
        DIRECTOR_HAEM_CHEM_OPEN,
      ],
    ] as const)('%s sees the nav links %j', async (login, links, beforeOpening) => {
      asUser(login)
      renderRoute('/d/haem-chem/results')
      await screen.findByRole('heading', { level: 1, name: 'Results' })
      const nav = screen.getByRole('navigation', { name: 'Main navigation' })
      const texts = () =>
        within(nav)
          .getAllByRole('link')
          .map((link) => link.textContent)
      if (beforeOpening) {
        expect(texts()).toEqual(beforeOpening)
        await openNavGroup(setupUser(), 'Serology')
      }
      expect(texts()).toEqual(links)
    })

    it('offers the entry actions on the results page only to users who may enter', async () => {
      asUser('haemchem.entry')
      renderRoute('/d/haem-chem/results')
      await screen.findByRole('heading', { level: 1, name: 'Results' })
      const main = screen.getByRole('main')
      expect(within(main).getByRole('link', { name: 'Enter result' })).toHaveClass('bg-primary')
      expect(
        await within(main).findByText('No results in Haematology/Chemistry yet.'),
      ).toBeVisible()
      expect(within(main).getByText('Use Enter result to add one.')).toBeVisible()
      cleanup()
      asUser('director')
      renderRoute('/d/haem-chem/results')
      await screen.findByRole('heading', { level: 1, name: 'Results' })
      // In the page (S3.6a): the Director's navigation links are checked by "%s sees the nav links %j".
      expect(
        within(screen.getByRole('main')).queryByRole('link', { name: 'Enter result' }),
      ).not.toBeInTheDocument()
      expect(
        await screen.findByText('Results entered in Haematology/Chemistry will appear here.'),
      ).toBeVisible()
    })

    it('marks Enter result as the current page', async () => {
      asUser('haemchem.entry')
      await openGlucose()
      const nav = screen.getByRole('navigation', { name: 'Main navigation' })
      expect(within(nav).getByRole('link', { current: 'page' })).toHaveTextContent('Enter result')
    })
  })

  describe('choosing a test', () => {
    it('lists only the tests in use, focuses the list, and loads the chosen form (Dengue IgM ELISA)', async () => {
      const backend = asUser('serology.entry', {
        samples: [sampleFixture({ department: 'serology' })],
      })
      const { user, router } = await openPage('/d/serology/results/new')
      const select = screen.getByRole('combobox', { name: 'Test' })
      await waitFor(() => expect(select).toHaveFocus())
      // Dengue NS1 and HIV screen are retired (S2.15): never offered for a new result.
      expect(
        within(select)
          .getAllByRole('option')
          .map((o) => o.textContent),
      ).toEqual([
        'Choose a test',
        'Dengue IgM ELISA',
        'HIV Ag/Ab ELISA',
        'HIV rapid test',
        'Syphilis RPR',
      ])
      await user.selectOptions(select, 'dengue_igm')
      const result = await screen.findByRole('group', { name: 'Result (required)' })
      expect(router.state.location.search).toEqual({ test: 'dengue_igm' })
      expect(screen.getByRole('textbox', { name: 'Optical density (OD)' })).toBeVisible()
      // Result options in the same order on both positive-or-negative tests: Positive, then Negative.
      expect(
        within(result)
          .getAllByRole('radio')
          .map((radio) => radio.getAttribute('value')),
      ).toEqual(['POSITIVE', 'NEGATIVE'])
      // The list now sits on the form: find it again.
      await user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), 'hiv_rapid')
      await waitFor(() =>
        expect(screen.queryByRole('textbox', { name: 'Optical density (OD)' })).toBeNull(),
      )
      const hivResult = await screen.findByRole('group', { name: 'Result (required)' })
      expect(
        within(hivResult)
          .getAllByRole('radio')
          .map((radio) => radio.getAttribute('value')),
      ).toEqual(['POSITIVE', 'NEGATIVE'])
      expect(backend.calls[0]).toBe('list')
    })

    it('an address naming a retired test says it is no longer offered, with a way back (S2.15)', async () => {
      const backend = asUser('serology.entry', {
        samples: [sampleFixture({ department: 'serology' })],
      })
      const { user, router } = await openPage('/d/serology/results/new?test=dengue_ns1')
      expect(await screen.findByText('This test is no longer offered.')).toBeVisible()
      // No form for it, and nothing that could be saved.
      expect(screen.queryByRole('textbox', { name: 'Accession number' })).toBeNull()
      expect(screen.queryByRole('button', { name: 'Save result' })).toBeNull()
      expect(screen.queryByText(/has no test with that code/)).toBeNull()
      expect(screen.getByText(/Choose a test from the list to enter a result\./)).toBeVisible()
      // Its earlier results stay in the results list, filtered by it.
      const link = screen.getByRole('link', { name: 'results list' })
      expect(link).toHaveAttribute('href', '/d/serology/results?test=dengue_ns1&range=year')
      // The way back: the list of tests in use, without the retired one.
      const select = screen.getByRole('combobox', { name: 'Test' })
      expect(
        within(select)
          .getAllByRole('option')
          .map((o) => o.textContent),
      ).toEqual([
        'Choose a test',
        'Dengue IgM ELISA',
        'HIV Ag/Ab ELISA',
        'HIV rapid test',
        'Syphilis RPR',
      ])
      await waitFor(() => expect(select).toBeEnabled())
      await user.selectOptions(select, 'hiv_rapid')
      expect(await screen.findByRole('group', { name: 'Result (required)' })).toBeVisible()
      expect(router.state.location.search).toEqual({ test: 'hiv_rapid' })
      expect(screen.queryByText('This test is no longer offered.')).toBeNull()
      expect(backend.creates).toEqual([])
    })

    it('a code the department never had is still "no test with that code"', async () => {
      asUser('serology.entry', { samples: [sampleFixture({ department: 'serology' })] })
      await openPage('/d/serology/results/new?test=glucose')
      expect(
        await screen.findByText(
          'Serology has no test with that code. Choose a test from the list.',
        ),
      ).toBeVisible()
      expect(screen.queryByText('This test is no longer offered.')).toBeNull()
    })

    it('a failed lookup never claims the department has no such test, and a retry recovers (Codex S2.15b round 1)', async () => {
      const backend = asUser('serology.entry', {
        samples: [sampleFixture({ department: 'serology' })],
      })
      // The form lookup and its one automatic retry are lost on the network.
      backend.network.schema = ['lose-request', 'lose-request']
      const { user } = await openPage('/d/serology/results/new?test=dengue_ns1')
      expect(
        await screen.findByText('This test could not be looked up.', undefined, {
          timeout: 5_000,
        }),
      ).toBeVisible()
      expect(screen.queryByText(/has no test with that code/)).toBeNull()
      expect(screen.queryByText('This test is no longer offered.')).toBeNull()
      await user.click(screen.getByRole('button', { name: 'Try again' }))
      expect(await screen.findByText('This test is no longer offered.')).toBeVisible()
      expect(screen.queryByText('This test could not be looked up.')).toBeNull()
      // The way to its earlier results opens on this year: they are older than 30 days.
      expect(screen.getByRole('link', { name: 'results list' })).toHaveAttribute(
        'href',
        '/d/serology/results?test=dengue_ns1&range=year',
      )
    }, 15_000)
  })

  describe('sample lookup', () => {
    it('says a missing sample is not in this department, without saying more', async () => {
      asUser('haemchem.entry')
      const { user } = await openGlucose()
      await findSample(user, 'NPHRL-261118-0999')
      const summary = await screen.findByRole('region', { name: 'There is a problem' })
      expect(summary).toHaveTextContent(
        'No sample with that accession number in Haematology/Chemistry.',
      )
    })

    it('sends the accession number in a request body, never in the address', async () => {
      const backend = asUser('haemchem.entry')
      const { user } = await openGlucose()
      await findSample(user)
      await screen.findByRole('group', { name: 'Sample found' })
      const urls = backend.fetch.mock.calls.map(([input]) => (input as Request).url)
      expect(urls.some((url) => url.includes('NPHRL'))).toBe(false)
      expect(urls.some((url) => url.endsWith('/api/v1/samples/lookup'))).toBe(true)
    })

    it('treats another department’s sample exactly like no sample', async () => {
      const entryInHaemReadInSerology: Me = {
        ...MIXED_GRANT,
        departments: [
          {
            code: 'haem-chem',
            name: 'Haematology/Chemistry',
            permissions: ['RESULT_ENTER', 'RESULT_READ'],
          },
          { code: 'serology', name: 'Serology', permissions: ['RESULT_READ'] },
        ],
      }
      stubEntryBackend({
        me: entryInHaemReadInSerology,
        samples: [sampleFixture({ department: 'serology' })],
      })
      signIn()
      const { user } = await openGlucose()
      await findSample(user)
      expect(await screen.findByRole('region', { name: 'There is a problem' })).toHaveTextContent(
        'No sample with that accession number in Haematology/Chemistry.',
      )
      expect(screen.queryByText(/P-7F3K9Q/)).not.toBeInTheDocument()
    })

    it('shows the sample on one line and uses its sex for the reference range', async () => {
      asUser('haemchem.entry', { samples: [sampleFixture({ sex: 'M' })] })
      const { user } = await openPage('/d/haem-chem/results/new?test=haemoglobin')
      await unlocked('Haemoglobin (g/dL)')
      expect(
        screen.getByText('Reference range female 12.0 to 15.5, male 13.5 to 17.5 g/dL'),
      ).toBeVisible()
      await findSample(user)
      const found = await screen.findByRole('group', { name: 'Sample found' })
      expect(found).toHaveTextContent(
        'NPHRL-261118-0001: P-7F3K9Q, male, 25 to 34 years, Region 4, received 18 Nov 2026, 09:05.',
      )
      expect(screen.getByText(/Reference range \(male\) 13\.5 to 17\.5 g\/dL/)).toBeVisible()
    })
  })

  describe('entry aids', () => {
    it('shows "Above reference range" while a value is typed', async () => {
      asUser('haemchem.entry')
      const { user } = await openGlucose()
      const input = screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })
      await user.type(input, '7.2')
      expect(screen.getByText('Above reference range')).toBeVisible()
      await user.clear(input)
      await user.type(input, '30')
      expect(screen.getByText('Above critical limit')).toBeVisible()
      await user.clear(input)
      await user.type(input, '5')
      expect(screen.queryByText(/reference range$|critical limit$/)).not.toBeInTheDocument()
    })

    it('says to use a full stop for a decimal comma, and names the unit when the value is missing', async () => {
      asUser('haemchem.entry')
      const { user } = await openGlucose()
      await findSample(user)
      await screen.findByRole('group', { name: 'Sample found' })
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      const summary = await screen.findByRole('region', { name: 'There is a problem' })
      expect(summary).toHaveTextContent('Enter the glucose result in mmol/L.')
      await user.type(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' }), '7,2')
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      await waitFor(() =>
        expect(screen.getByRole('region', { name: 'There is a problem' })).toHaveTextContent(
          'Glucose: use a full stop for decimals, for example 5.4.',
        ),
      )
    })

    it('upper-cases the kit lot and remembers it, not the result, for the next sample (HIV rapid test)', async () => {
      const backend = asUser('serology.entry', {
        samples: [
          sampleFixture({ department: 'serology' }),
          sampleFixture({
            id: '0193a1b2-0000-7000-8000-000000000002',
            department: 'serology',
            accessionNo: 'NPHRL-261118-0002',
          }),
        ],
      })
      const { user } = await openPage('/d/serology/results/new?test=hiv_rapid')
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Kit lot number' })).toBeEnabled(),
      )
      await findSample(user)
      await screen.findByRole('group', { name: 'Sample found' })
      await user.click(screen.getByRole('radio', { name: 'Negative' }))
      await user.type(screen.getByRole('textbox', { name: 'Kit lot number' }), 'hiv-2611-b')
      expect(screen.getByRole('textbox', { name: 'Kit lot number' })).toHaveValue('HIV-2611-B')
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      expect(
        await screen.findByText(/^Result saved: HIV rapid test for NPHRL-261118-0001$/),
      ).toBeVisible()
      expect(backend.creates[0]!.body).toMatchObject({ test: 'hiv_rapid', formSchemaVersion: 1 })
      expect(backend.creates[0]!.body.attributes).toEqual({
        result: 'NEGATIVE',
        kit_lot: 'HIV-2611-B',
      })
      expect(screen.getByRole('textbox', { name: 'Kit lot number' })).toHaveValue('HIV-2611-B')
      expect(screen.getByRole('radio', { name: 'Negative' })).not.toBeChecked()
      expect(screen.getByRole('radio', { name: 'Positive' })).not.toBeChecked()
    })

    it('remembers a method too, on a form that has one (Dengue NS1 v2, answered as still in use)', async () => {
      // No form in use has a method group since S2.15; the memory of one is kept for forms that do.
      const backend = asUser('serology.entry', {
        samples: [
          sampleFixture({ department: 'serology' }),
          sampleFixture({
            id: '0193a1b2-0000-7000-8000-000000000002',
            department: 'serology',
            accessionNo: 'NPHRL-261118-0002',
          }),
        ],
        stillOffered: ['dengue_ns1'],
      })
      const { user } = await openPage('/d/serology/results/new?test=dengue_ns1')
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Kit lot number' })).toBeEnabled(),
      )
      await findSample(user)
      await screen.findByRole('group', { name: 'Sample found' })
      await user.click(screen.getByRole('radio', { name: 'Rapid diagnostic test' }))
      await user.click(screen.getByRole('radio', { name: 'Negative' }))
      await user.type(screen.getByRole('textbox', { name: 'Kit lot number' }), 'rdt-0425')
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      expect(await screen.findByText(/^Result saved: Dengue NS1 antigen for/)).toBeVisible()
      expect(backend.creates[0]!.body.attributes).toEqual({
        method: 'RDT',
        result: 'NEG',
        kit_lot: 'RDT-0425',
      })
      expect(screen.getByRole('textbox', { name: 'Kit lot number' })).toHaveValue('RDT-0425')
      expect(screen.getByRole('radio', { name: 'Rapid diagnostic test' })).toBeChecked()
      expect(screen.getByRole('radio', { name: 'Negative' })).not.toBeChecked()
    })

    it('Syphilis RPR: the titre is disabled and emptied for a non-reactive result', async () => {
      const backend = asUser('serology.entry', {
        samples: [sampleFixture({ department: 'serology' })],
      })
      const { user } = await openPage('/d/serology/results/new?test=syphilis_rpr')
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Kit lot number' })).toBeEnabled(),
      )
      await findSample(user)
      await screen.findByRole('group', { name: 'Sample found' })
      const titre = screen.getByRole('combobox', { name: 'Titre (1:n)' })
      await user.click(screen.getByRole('radio', { name: 'Reactive' }))
      await waitFor(() => expect(titre).toBeEnabled())
      await user.selectOptions(titre, '8')
      await user.click(screen.getByRole('radio', { name: 'Non-reactive' }))
      await waitFor(() => expect(titre).toBeDisabled())
      expect(titre).toHaveValue('')
      await user.type(screen.getByRole('textbox', { name: 'Kit lot number' }), 'RPR-0425')
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      expect(await screen.findByText(/^Result saved: Syphilis RPR for/)).toBeVisible()
      expect(backend.creates[0]!.body).toMatchObject({
        formSchemaVersion: 1,
        attributes: { result: 'NON_REACTIVE', kit_lot: 'RPR-0425' },
      })
      expect(backend.creates[0]!.body.attributes).not.toHaveProperty('titre')
    })

    it('Dengue NS1 v2 (answered as still in use): the index value is disabled and emptied for RDT', async () => {
      const backend = asUser('serology.entry', {
        samples: [sampleFixture({ department: 'serology' })],
        stillOffered: ['dengue_ns1'],
      })
      const { user } = await openPage('/d/serology/results/new?test=dengue_ns1')
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Kit lot number' })).toBeEnabled(),
      )
      await findSample(user)
      await screen.findByRole('group', { name: 'Sample found' })
      const index = screen.getByRole('textbox', { name: 'Index value (ratio)' })
      await user.click(screen.getByRole('radio', { name: 'ELISA' }))
      await user.type(index, '0.3')
      await user.click(screen.getByRole('radio', { name: 'Rapid diagnostic test' }))
      await waitFor(() => expect(index).toBeDisabled())
      expect(index).toHaveValue('')
      await user.click(screen.getByRole('radio', { name: 'Negative' }))
      await user.type(screen.getByRole('textbox', { name: 'Kit lot number' }), 'RDT-0425')
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      expect(await screen.findByText(/^Result saved: Dengue NS1 antigen for/)).toBeVisible()
      expect(backend.creates[0]!.body).toMatchObject({
        formSchemaVersion: 2,
        attributes: { method: 'RDT', result: 'NEG', kit_lot: 'RDT-0425' },
      })
    })
  })

  describe('the saved-result notice keeps its own words when the test changes (S2.15b UI review)', () => {
    const names: Record<string, string> = {
      dengue_igm: 'Dengue IgM ELISA',
      hiv_rapid: 'HIV rapid test',
    }
    let saved = 0
    // A coded result as the API stores it: the interpretation and the OD value in typed columns.
    const qualitativeWork = (body: Record<string, unknown>) => {
      saved += 1
      const attributes = body.attributes as Record<string, unknown>
      return {
        status: 201,
        body: resultFixture({
          id: `0193a1b2-0000-7000-8000-${String(950 + saved).padStart(12, '0')}`,
          accessionNo: String(body.accessionNo),
          department: 'serology',
          test: String(body.test),
          testName: names[String(body.test)] ?? String(body.test),
          resultType: 'qualitative',
          unit: null,
          valueNumeric: typeof attributes.od_value === 'number' ? attributes.od_value : null,
          interpretation: String(attributes.result),
          flags: [],
          attributes,
        }),
      }
    }
    const twoSamples = () =>
      asUser('serology.entry', {
        resultWork: qualitativeWork,
        samples: [
          sampleFixture({ department: 'serology' }),
          sampleFixture({
            id: '0193a1b2-0000-7000-8000-000000000002',
            department: 'serology',
            accessionNo: 'NPHRL-261118-0002',
          }),
        ],
      })

    it('Dengue IgM saved, then HIV rapid test chosen: still "Positive, optical density 1.250"', async () => {
      twoSamples()
      const { user } = await openPage('/d/serology/results/new?test=dengue_igm')
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Kit lot number' })).toBeEnabled(),
      )
      await findSample(user)
      await screen.findByRole('group', { name: 'Sample found' })
      await user.click(screen.getByRole('radio', { name: 'Positive' }))
      await user.type(screen.getByRole('textbox', { name: 'Optical density (OD)' }), '1.25')
      await user.type(screen.getByRole('textbox', { name: 'Kit lot number' }), 'IGM-2611-A')
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      const notice = await screen.findByText(
        /^Dengue IgM ELISA: Positive, optical density 1\.250\./,
      )
      expect(notice).toBeVisible()

      await unlockedAfterSave()
      await user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), 'hiv_rapid')
      await waitFor(() =>
        expect(screen.queryByRole('textbox', { name: 'Optical density (OD)' })).toBeNull(),
      )
      expect(
        screen.getByText(/^Dengue IgM ELISA: Positive, optical density 1\.250\./),
      ).toBeVisible()
      expect(screen.queryByText(/POSITIVE/)).toBeNull()
    })

    it('HIV rapid test saved, then Dengue IgM chosen: still "Negative"', async () => {
      twoSamples()
      const { user } = await openPage('/d/serology/results/new?test=hiv_rapid')
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Kit lot number' })).toBeEnabled(),
      )
      await findSample(user)
      await screen.findByRole('group', { name: 'Sample found' })
      await user.click(screen.getByRole('radio', { name: 'Negative' }))
      await user.type(screen.getByRole('textbox', { name: 'Kit lot number' }), 'HIV-2611-B')
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      expect(await screen.findByText(/^HIV rapid test: Negative\./)).toBeVisible()

      await unlockedAfterSave()
      await user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), 'dengue_igm')
      await screen.findByRole('textbox', { name: 'Optical density (OD)' })
      expect(screen.getByText(/^HIV rapid test: Negative\./)).toBeVisible()
      expect(screen.queryByText(/NEGATIVE/)).toBeNull()
    })

    it('a result saved earlier keeps its words on another test’s form', async () => {
      const backend = twoSamples()
      backend.network.create = ['lose-response']
      const { user } = await openPage('/d/serology/results/new?test=hiv_rapid')
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Kit lot number' })).toBeEnabled(),
      )
      await findSample(user)
      await screen.findByRole('group', { name: 'Sample found' })
      await user.click(screen.getByRole('radio', { name: 'Negative' }))
      await user.type(screen.getByRole('textbox', { name: 'Kit lot number' }), 'HIV-2611-B')
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      await waitFor(() => expect(unknownPanel()).toBeVisible())
      reload()
      await openPage('/d/serology/results/new?test=dengue_igm')
      expect(
        await screen.findByText('Saved earlier: HIV rapid test for NPHRL-261118-0001'),
      ).toBeVisible()
      expect(await screen.findByText(/^HIV rapid test: Negative\./)).toBeVisible()
      expect(screen.queryByText(/NEGATIVE/)).toBeNull()
    })
  })

  describe('saving', () => {
    it('issues a key, sends test code, accession number and form version; Saved with the HIGH flag', async () => {
      const backend = asUser('haemchem.entry')
      const { user } = await openGlucose()
      await enterGlucose(user)

      expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
      expect(screen.getByText('High')).toBeVisible()
      expect(saveStatus()).toHaveTextContent(new RegExp(`Saved at \\d{2}:\\d{2}: ${SUBJECT}\\.`))
      expect(backend.calls).toEqual(['list', 'issue', 'create', 'ack'])
      const [operation] = backend.operations.operations()
      expect(backend.creates).toEqual([
        {
          path: '/api/v1/results',
          key: operation!.key,
          body: {
            department: 'haem-chem',
            accessionNo: 'NPHRL-261118-0001',
            test: 'glucose',
            formSchemaVersion: 1,
            attributes: { value: 7.2 },
          },
        },
      ])
      expect(operation).toMatchObject({ status: 'COMPLETED' })
      expect(operation!.acknowledgedAt).not.toBeNull()

      // Ready for the next sample: fields empty, focus on the accession number.
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveFocus(),
      )
      expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toHaveValue('')
      // The status line clears as soon as the next entry starts.
      await user.type(screen.getByRole('textbox', { name: 'Accession number' }), 'N')
      expect(saveStatus()).toBeEmptyDOMElement()
    })

    describe('save, then press again (S2.16, the S2.9b approach)', () => {
      const SECOND = sampleFixture({
        id: '0193a1b2-0000-7000-8000-000000000002',
        accessionNo: 'NPHRL-261118-0002',
      })
      /** Saved below 50 mmol/L; refused by the server above it. */
      const work = (body: Record<string, unknown>) => {
        const value = (body.attributes as { value: number }).value
        return value > 50
          ? {
              status: 400,
              body: {
                status: 400,
                title: 'Bad Request',
                errors: [
                  { field: 'attributes/value', message: 'is above the highest plausible value' },
                ],
              },
            }
          : {
              status: 201,
              body: resultFixture({
                accessionNo: String(body.accessionNo),
                valueNumeric: value,
                attributes: { value },
              }),
            }
      }
      const alreadyLine = () => document.querySelector('[data-slot="already-saved"]')!
      const savedResult = () => screen.getByRole('group', { name: 'Saved result' })

      it('nothing is sent, the saved result takes focus and a line says so; Enter does the same', async () => {
        const backend = asUser('haemchem.entry', { resultWork: work })
        const { user } = await openGlucose()
        await enterGlucose(user)
        expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
        await unlockedAfterSave('Glucose (mmol/L)')
        await waitFor(() =>
          expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveFocus(),
        )
        expect(alreadyLine()).toBeEmptyDOMElement()
        expect(alreadyLine()).toHaveAttribute('role', 'status')

        await user.click(screen.getByRole('button', { name: 'Save result' }))
        await waitFor(() => expect(savedResult()).toHaveFocus())
        // Focused by a mouse press too: the ring shows on any focus (S2.16 browser review S4).
        expect(savedResult()).toHaveClass(
          'focus:outline-2',
          'focus:outline-offset-2',
          'focus:outline-focus',
        )
        expect(savedResult()).toHaveTextContent(`Result saved: ${SUBJECT}`)
        expect(alreadyLine()).toHaveTextContent(
          /^Glucose for NPHRL-261118-0001 is saved\. Fill in the form to enter another result\.$/,
        )
        expect(alreadyLine()).toBeVisible()
        expect(screen.queryByRole('region', { name: 'There is a problem' })).toBeNull()
        expect(saveStatus()).not.toHaveTextContent('Not saved')
        expect(saveStatus()).toHaveTextContent(
          new RegExp(`^Saved at \\d{2}:\\d{2}: ${SUBJECT}\\.$`),
        )

        // Enter in the last field is the same press.
        screen.getByRole('textbox', { name: 'Comment' }).focus()
        await user.keyboard('{Enter}')
        await waitFor(() => expect(savedResult()).toHaveFocus())
        expect(backend.creates).toHaveLength(1)
        expect(backend.calls).toEqual(['list', 'issue', 'create', 'ack'])

        // A change starts the next result: the line goes, and a problem found in the browser
        // names no record (never the one just saved).
        await user.type(screen.getByRole('textbox', { name: 'Accession number' }), 'N')
        expect(alreadyLine()).toBeEmptyDOMElement()
        await user.click(screen.getByRole('button', { name: 'Save result' }))
        expect(await screen.findByRole('region', { name: 'There is a problem' })).toHaveFocus()
        expect(saveStatus()).toHaveTextContent(
          /^Not saved: fix the problems listed at the top of the form\.$/,
        )
        expect(saveStatus()).not.toHaveTextContent('NPHRL-')
        expect(backend.creates).toHaveLength(1)
      })

      it('a sample not found after a save names no record either', async () => {
        const backend = asUser('haemchem.entry', { resultWork: work })
        const { user } = await openGlucose()
        await enterGlucose(user)
        expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
        await unlockedAfterSave('Glucose (mmol/L)')
        await user.type(
          screen.getByRole('textbox', { name: 'Accession number' }),
          'NPHRL-261118-0099',
        )
        await user.type(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' }), '7.0')
        await user.click(screen.getByRole('button', { name: 'Save result' }))
        await waitFor(() =>
          expect(saveStatus()).toHaveTextContent(
            /^Not saved: fix the problems listed at the top of the form\.$/,
          ),
        )
        expect(backend.creates).toHaveLength(1)
      })

      it('a refusal by the server names the record it refused, not the one saved before', async () => {
        const backend = asUser('haemchem.entry', {
          resultWork: work,
          samples: [SAMPLE, SECOND],
        })
        const { user } = await openGlucose()
        await enterGlucose(user)
        expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
        await unlockedAfterSave('Glucose (mmol/L)')
        await enterGlucose(user, '55', SECOND.accessionNo)
        await waitFor(() =>
          expect(saveStatus()).toHaveTextContent(
            'Not saved (Glucose for NPHRL-261118-0002): fix the problems listed at the top of the form.',
          ),
        )
        expect(saveStatus()).not.toHaveTextContent('NPHRL-261118-0001')
        // The notice of the result saved before has gone: this press was about another sample.
        expect(screen.queryByRole('group', { name: 'Saved result' })).toBeNull()
        expect(backend.creates).toHaveLength(2)
      })
    })

    it('after a save, asks whether the figures include it and refreshes the dashboard once they do (S2.4b, S2.8b)', async () => {
      const backend = asUser('haemchem.entry')
      const { user, queryClient } = await openGlucose()
      // The department's dashboard was open before: its figures are cached.
      const dashboardKey = dashboardKeys.dashboard('haem-chem', { range: '30d' })
      queryClient.setQueryData(dashboardKey, { cached: true })
      await enterGlucose(user)
      expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()

      const saved = backend.results.at(-1)!
      expect(saved.eventId).toBeTruthy()
      await waitFor(() => expect(backend.projections).toEqual([saved.eventId]))
      await waitFor(() => expect(queryClient.getQueryState(dashboardKey)?.isInvalidated).toBe(true))
    })

    it('keeps asking every 2 s while the save is not in the figures yet', async () => {
      let status: 'PENDING' | 'DONE' = 'PENDING'
      const backend = asUser('haemchem.entry', { projection: () => status })
      const { user, queryClient } = await openGlucose()
      const dashboardKey = dashboardKeys.dashboard('haem-chem', { range: '30d' })
      queryClient.setQueryData(dashboardKey, { cached: true })
      await enterGlucose(user)
      expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
      await waitFor(() => expect(backend.projections).toHaveLength(1))
      await vi.advanceTimersByTimeAsync(2_000)
      await waitFor(() => expect(backend.projections).toHaveLength(2))
      expect(queryClient.getQueryState(dashboardKey)?.isInvalidated).toBe(false)
      status = 'DONE'
      await vi.advanceTimersByTimeAsync(2_000)
      await waitFor(() => expect(queryClient.getQueryState(dashboardKey)?.isInvalidated).toBe(true))
    })

    it('stays locked until the recovery check is done', async () => {
      const backend = asUser('haemchem.entry')
      backend.network.list = ['hold']
      await openPage()
      const input = await screen.findByRole('textbox', { name: 'Glucose (mmol/L)' })
      expect(input).toBeDisabled()
      expect(screen.getByText('Checking for earlier saves in this department…')).toBeVisible()
      expect(screen.getByRole('button', { name: 'Save result' })).toBeDisabled()
      backend.release()
      await unlocked()
    })

    it('checks the fields in the browser first and sends nothing when they are wrong', async () => {
      const backend = asUser('haemchem.entry')
      const { user } = await openGlucose()
      await enterGlucose(user, '75')
      const summary = await screen.findByRole('region', { name: 'There is a problem' })
      expect(summary).toHaveFocus()
      expect(within(summary).getByRole('link')).toHaveTextContent(
        'Enter a glucose value between 0.5 and 60.0 mmol/L.',
      )
      expect(saveStatus()).toHaveTextContent(
        'Not saved: fix the problems listed at the top of the form.',
      )
      expect(backend.calls).toEqual(['list'])
    })

    it('a first-attempt 400 abandons the key, says "Not saved", and the correction gets a new key', async () => {
      const backend = asUser('haemchem.entry', {
        resultWork: (body) =>
          (body.attributes as { value: number }).value > 50
            ? {
                status: 400,
                body: {
                  status: 400,
                  title: 'Bad Request',
                  errors: [
                    { field: 'attributes/value', message: 'is above the highest plausible value' },
                  ],
                },
              }
            : {
                status: 201,
                body: { ...(sampleFixture() as object), ...resultBody() },
              },
      })
      const { user } = await openGlucose()
      await enterGlucose(user, '55')
      const summary = await screen.findByRole('region', { name: 'There is a problem' })
      expect(within(summary).getByRole('link')).toHaveTextContent(
        'Enter a glucose value between 0.5 and 60.0 mmol/L.',
      )
      expect(saveStatus()).toHaveTextContent(
        `Not saved (${SUBJECT}): fix the problems listed at the top of the form.`,
      )
      expect(backend.calls).toEqual(['list', 'issue', 'create', 'abandon', 'ack'])
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toBeEnabled(),
      )
      const input = screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })
      await user.clear(input)
      await user.type(input, '7.2')
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
      const [first, second] = backend.operations.operations()
      expect(first).toMatchObject({ status: 'ABANDONED' })
      expect(second).toMatchObject({ status: 'COMPLETED' })
      expect(backend.creates.map((create) => create.key)).toEqual([first!.key, second!.key])
    })

    it('a first-attempt 409 is "Not saved" with the server’s reason', async () => {
      asUser('haemchem.entry', {
        resultWork: () => ({
          status: 409,
          body: {
            status: 409,
            title: 'Result already recorded',
            detail: 'This sample already has a result for this test.',
          },
        }),
      })
      const { user } = await openGlucose()
      await enterGlucose(user)
      expect(await screen.findByRole('region', { name: 'There is a problem' })).toHaveTextContent(
        'This sample already has a glucose result. Check the accession number and test.',
      )
      expect(saveStatus()).toHaveTextContent(
        'this sample already has a glucose result. Check the accession number and test.',
      )
    })

    it('a 409 for a test retired since the page loaded is "Not saved" with what to do (S2.15)', async () => {
      // The page listed Dengue IgM; the server has retired it since.
      const backend = asUser('serology.entry', {
        samples: [sampleFixture({ department: 'serology' })],
        resultWork: () => ({
          status: 409,
          body: {
            status: 409,
            title: 'Test no longer offered',
            detail: 'This test is no longer offered.',
          },
        }),
      })
      const { user } = await openPage('/d/serology/results/new?test=dengue_igm')
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Kit lot number' })).toBeEnabled(),
      )
      await findSample(user)
      await screen.findByRole('group', { name: 'Sample found' })
      await user.click(screen.getByRole('radio', { name: 'Positive' }))
      await user.type(screen.getByRole('textbox', { name: 'Optical density (OD)' }), '1.25')
      await user.type(screen.getByRole('textbox', { name: 'Kit lot number' }), 'IGM-2611-A')
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      const summary = await screen.findByRole('region', { name: 'There is a problem' })
      expect(summary).toHaveTextContent(
        'This test is no longer offered. Reload the page to see the tests in use.',
      )
      expect(saveStatus()).toHaveTextContent(
        'Not saved (Dengue IgM ELISA for NPHRL-261118-0001): this test is no longer offered. Reload the page to see the tests in use.',
      )
      // The values stay on the form; nothing was saved.
      expect(screen.getByRole('textbox', { name: 'Optical density (OD)' })).toHaveValue('1.25')
      expect(backend.results).toEqual([])
    })

    it('lost answers: the timers retry with the same key until saved; the panel is at the top and focused', async () => {
      const backend = asUser('haemchem.entry')
      backend.network.create = ['lose-request', 'lose-response']
      const { user } = await openGlucose()
      await enterGlucose(user)
      await waitFor(() => expect(unknownPanel()).toHaveFocus())
      expect(unknownPanel()).toHaveTextContent(
        `We could not confirm whether ${SUBJECT} was saved. Do not enter it again.`,
      )
      expect(unknownPanel()).toHaveTextContent(
        'Checking whether the save went through. You can leave this page; it will be checked again when you come back.',
      )
      // The panel comes before the form in the page.
      expect(
        unknownPanel().compareDocumentPosition(screen.getByRole('combobox', { name: 'Test' })) &
          Node.DOCUMENT_POSITION_FOLLOWING,
      ).toBeTruthy()
      expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toBeDisabled()
      expect(screen.getByRole('combobox', { name: 'Test' })).toBeDisabled()

      await vi.advanceTimersByTimeAsync(retryDelayMs(1, null))
      await waitFor(() => expect(unknownPanel()).toHaveTextContent('Checked again 1 time.'))
      await vi.advanceTimersByTimeAsync(retryDelayMs(2, null))
      expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
      expect(backend.creates).toHaveLength(3)
      expect(new Set(backend.creates.map((create) => create.key)).size).toBe(1)
      expect(backend.operations.creates.filter((create) => create.wrote)).toHaveLength(1)
      expect(backend.calls.filter((call) => call === 'issue')).toHaveLength(1)
    })

    it('a retry answered with a domain 409 ends as "Not saved", never stuck', async () => {
      const backend = asUser('haemchem.entry', {
        resultWork: () => ({
          status: 409,
          body: {
            status: 409,
            title: 'Result already recorded',
            detail: 'This sample already has a result for this test.',
          },
        }),
      })
      backend.network.create = ['lose-request']
      const { user } = await openGlucose()
      await enterGlucose(user)
      await waitFor(() => expect(unknownPanel()).toBeVisible())
      await vi.advanceTimersByTimeAsync(retryDelayMs(1, null))
      await waitFor(() => expect(saveStatus()).toHaveTextContent('Not saved'))
      expect(screen.queryByRole('region', { name: 'Save status unknown' })).not.toBeInTheDocument()
      await waitFor(() => expect(screen.getByRole('button', { name: 'Save result' })).toBeEnabled())
      await vi.advanceTimersByTimeAsync(10 * 60_000)
      // The lost first request and the one retry: nothing after the definite answer.
      expect(backend.creates).toHaveLength(2)
    })

    it('a lost abandon answer stays unknown, then the abandon is retried', async () => {
      const backend = asUser('haemchem.entry', {
        resultWork: () => ({
          status: 422,
          body: { status: 422, title: 'Unprocessable', errors: [] },
        }),
      })
      backend.network.abandon = ['lose-response']
      const { user } = await openGlucose()
      await enterGlucose(user)
      await waitFor(() => expect(unknownPanel()).toBeVisible())
      await vi.advanceTimersByTimeAsync(retryDelayMs(1, null))
      await waitFor(() => expect(saveStatus()).toHaveTextContent('Not saved'))
      expect(backend.calls.filter((call) => call === 'abandon')).toHaveLength(2)
    })

    it('commit, lost answer, access removed: stays unknown and locked, never a new key', async () => {
      const backend = asUser('haemchem.entry')
      backend.network.create = ['lose-response']
      const { user } = await openGlucose()
      await enterGlucose(user)
      await waitFor(() => expect(unknownPanel()).toBeVisible())
      backend.operations.revoked.add('haemchem.entry|haem-chem')
      for (const attempt of [1, 2, 3]) {
        await vi.advanceTimersByTimeAsync(retryDelayMs(attempt, null))
      }
      expect(unknownPanel()).toBeVisible()
      expect(saveStatus()).not.toHaveTextContent('Not saved')
      expect(screen.queryByRole('region', { name: 'There is a problem' })).not.toBeInTheDocument()
      expect(screen.getByRole('button', { name: 'Save result' })).toBeDisabled()
      expect(backend.calls.filter((call) => call === 'issue')).toHaveLength(1)
      expect(new Set(backend.creates.map((create) => create.key)).size).toBe(1)
    })
  })

  describe('submissions stay with their own form (Codex S1.13 round 2)', () => {
    it('locks the test list and the form while a save looks up its sample', async () => {
      const backend = asUser('haemchem.entry')
      const { user } = await openGlucose()
      await user.type(screen.getByRole('textbox', { name: 'Accession number' }), SAMPLE.accessionNo)
      await user.type(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' }), '7.2')
      backend.network.lookup = ['hold']
      // Save without finding the sample first: the save looks it up.
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      await waitFor(() => expect(screen.getByRole('combobox', { name: 'Test' })).toBeDisabled())
      expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toBeDisabled()
      expect(screen.getByRole('button', { name: 'Save result' })).toBeDisabled()
      backend.release()
      expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
      expect(backend.creates).toHaveLength(1)
    })

    it('a form that went away during its lookup neither saves nor clears another form', async () => {
      const backend = asUser('haemchem.entry')
      const { user, router } = await openGlucose()
      await user.type(screen.getByRole('textbox', { name: 'Accession number' }), SAMPLE.accessionNo)
      await user.type(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' }), '7.2')
      backend.network.lookup = ['hold']
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      await waitFor(() => expect(screen.getByRole('combobox', { name: 'Test' })).toBeDisabled())
      // Forced away (e.g. the browser's back button), then another test's form.
      await router.navigate({ href: '/d/haem-chem/results' })
      await screen.findByRole('heading', { level: 1, name: 'Results' })
      await router.navigate({ href: '/d/haem-chem/results/new?test=wbc' })
      const wbc = await screen.findByRole('textbox', { name: 'White blood cell count (×10⁹/L)' })
      await waitFor(() => expect(wbc).toBeEnabled())
      await user.type(wbc, '12')
      backend.release()
      await vi.advanceTimersByTimeAsync(1000)
      expect(backend.calls.filter((call) => call === 'issue')).toHaveLength(0)
      expect(backend.creates).toHaveLength(0)
      expect(wbc).toHaveValue('12')
      expect(screen.queryByText(/Result saved/)).not.toBeInTheDocument()
    })
  })

  describe('a save refused because another session holds one (S1.15)', () => {
    const LOGIN = 'haemchem.entry'
    const REASON =
      'Another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.'
    /** After an earlier save that was saved, or whose outcome could not be confirmed (Amendment 7). */
    const REASON_SAVED =
      'Another save of yours was still in progress, so this one was not sent. If this is the same entry, it is already saved: do not save it again. If it is a different entry, check the values and save it here.'
    const REASON_UNCONFIRMED =
      'Another save of yours was still in progress, so this one was not sent. If this is the same entry, check that it was not saved before you save it here. If it is a different entry, check the values and save it here.'
    const OTHER_ACCESSION = 'NPHRL-261118-0009'

    /** A save of another session: on the server, with nothing of it in this page's memory. */
    function otherSessionKey(backend: ReturnType<typeof asUser>) {
      return (backend.operations.issue(LOGIN, 'result', 'haem-chem').body as { key: string }).key
    }

    it('shows the other sample as saved and this sample as not saved; the second press saves once', async () => {
      const other = resultFixture({
        id: '0193a1b2-0000-7000-8000-000000000077',
        accessionNo: OTHER_ACCESSION,
      })
      const backend = asUser(LOGIN, { results: [other] })
      const { user } = await openGlucose()
      backend.operations.create(LOGIN, otherSessionKey(backend), 'result', 'haem-chem', () => ({
        status: 201,
        body: other,
      }))
      await enterGlucose(user, '5.0')

      // This sample's outcome is named, takes the focus and is announced.
      const summary = await screen.findByRole('region', { name: `Not saved (${SUBJECT})` })
      await waitFor(() => expect(summary).toHaveFocus())
      expect(summary).toHaveAccessibleDescription(
        `Your result save in another tab or window was saved: Glucose for ${OTHER_ACCESSION}. ${REASON_SAVED}`,
      )
      expect(saveStatus()).toHaveTextContent(`Not saved (${SUBJECT}): another save of yours`)
      // The error line and the status line say what the summary says about this one (Amendment 7).
      // The summary shows its description instead of an error list; the description ends with the
      // same sentence as the status line (the error line, as the form reads the refusal).
      expect(within(summary).queryAllByRole('listitem')).toEqual([])
      expect(saveStatus()).toHaveTextContent(`Not saved (${SUBJECT}): a${REASON_SAVED.slice(1)}`)
      // The other sample's outcome stays separate from it.
      const outcomes = screen.getByRole('group', { name: 'Earlier saves' })
      expect(outcomes).toHaveTextContent(`Saved earlier: Glucose for ${OTHER_ACCESSION}`)
      expect(outcomes).not.toContainElement(summary)
      expect(outcomes).not.toHaveTextContent(SAMPLE.accessionNo)
      // Read once, from the focused summary: nothing else announces the same news.
      expect(within(outcomes).queryByRole('status')).toBeNull()
      expect(saveStatus()).toHaveAttribute('aria-live', 'off')
      // Nothing on the other sample's notice can take this form to that sample.
      expect(screen.queryByRole('button', { name: /^Enter another test/ })).toBeNull()
      expect(entryMemorySize().handoff).toBe(false)
      // What the user typed is still there, and nothing was sent for it.
      expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toHaveValue('5.0')
      expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveValue(
        SAMPLE.accessionNo,
      )
      expect(backend.creates).toHaveLength(0)

      await user.click(screen.getByRole('button', { name: 'Save result' }))
      expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
      expect(backend.creates).toHaveLength(1)
      expect(backend.creates[0]!.body).toMatchObject({ accessionNo: SAMPLE.accessionNo })
      expect(screen.queryByRole('region', { name: `Not saved (${SUBJECT})` })).toBeNull()
      // Back to normal: outcomes are announced again.
      expect(saveStatus()).toHaveAttribute('aria-live', 'polite')
    })

    it('the action stays hidden after the user starts correcting the value', async () => {
      const other = resultFixture({
        id: '0193a1b2-0000-7000-8000-000000000078',
        accessionNo: OTHER_ACCESSION,
      })
      const backend = asUser(LOGIN, { results: [other] })
      const { user } = await openGlucose()
      backend.operations.create(LOGIN, otherSessionKey(backend), 'result', 'haem-chem', () => ({
        status: 201,
        body: other,
      }))
      await enterGlucose(user, '5.0')
      await screen.findByRole('region', { name: `Not saved (${SUBJECT})` })

      await user.type(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' }), '1')

      expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toHaveValue('5.01')
      expect(screen.queryByRole('button', { name: /^Enter another test/ })).toBeNull()
      expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveValue(
        SAMPLE.accessionNo,
      )
    })

    it('with the other save lost, the description says it did not go through', async () => {
      const backend = asUser(LOGIN)
      const { user } = await openGlucose()
      // Premise (M1.5d): the other session's window stopped more than the lease ago.
      backend.operations.lapse(otherSessionKey(backend))
      await enterGlucose(user, '5.0')

      const summary = await screen.findByRole('region', { name: `Not saved (${SUBJECT})` })
      expect(summary).toHaveAccessibleDescription(
        new RegExp(
          `^Your result save started at \\d{2}:\\d{2} in another tab or window did not go through\\. ${REASON}$`,
        ),
      )
      // Focused; the error line and the status line say the same; the notice above stays quiet
      // and gives the fact only (Amendment 7, plan review round 2).
      await waitFor(() => expect(summary).toHaveFocus())
      // The summary shows its description instead of an error list; the description ends with the
      // same sentence as the status line (the error line, as the form reads the refusal).
      expect(within(summary).queryAllByRole('listitem')).toEqual([])
      expect(saveStatus()).toHaveTextContent(`Not saved (${SUBJECT}): a${REASON.slice(1)}`)
      const outcomes = screen.getByRole('group', { name: 'Earlier saves' })
      expect(outcomes).toHaveTextContent(
        /^Your result save started at \d{2}:\d{2} in another tab or window did not go through\.$/,
      )
      expect(outcomes).not.toHaveFocus()
      expect(within(outcomes).queryByRole('status')).toBeNull()
    })

    it('with the check interrupted, the description gives the outcome found afterwards', async () => {
      const other = resultFixture({
        id: '0193a1b2-0000-7000-8000-000000000079',
        accessionNo: OTHER_ACCESSION,
      })
      const backend = asUser(LOGIN, { results: [other] })
      const { user } = await openGlucose()
      backend.operations.create(LOGIN, otherSessionKey(backend), 'result', 'haem-chem', () => ({
        status: 201,
        body: other,
      }))
      backend.network.list = ['lose-request']
      await enterGlucose(user, '5.0')

      await waitFor(() => expect(unknownPanel()).toBeVisible())
      // Nothing was sent for this sample, so the panel makes no claim about it.
      expect(unknownPanel()).not.toHaveTextContent(SAMPLE.accessionNo)
      await user.click(screen.getByRole('button', { name: 'Check now' }))

      const summary = await screen.findByRole('region', { name: `Not saved (${SUBJECT})` })
      expect(summary).toHaveAccessibleDescription(
        `Your result save in another tab or window was saved: Glucose for ${OTHER_ACCESSION}. ${REASON_SAVED}`,
      )
    })

    it('with the outcome out of reach, the description says it could not be confirmed', async () => {
      const backend = asUser(LOGIN)
      const { user } = await openGlucose()
      const key = otherSessionKey(backend)
      backend.network.list = ['hold']
      await enterGlucose(user, '5.0')
      await waitFor(() => expect(backend.calls.at(-1)).toBe('list'))
      // The other session finishes and acknowledges its save before this page's check is answered.
      backend.operations.abandon(LOGIN, key)
      backend.operations.ack(LOGIN, key)
      backend.release()

      const summary = await screen.findByRole('region', { name: `Not saved (${SUBJECT})` })
      expect(summary).toHaveAccessibleDescription(
        `We could not confirm the outcome of your result save in another tab or window. ${REASON_UNCONFIRMED}`,
      )
      expect(saveStatus()).toHaveTextContent(
        `Not saved (${SUBJECT}): a${REASON_UNCONFIRMED.slice(1)}`,
      )
      expect(screen.queryByRole('group', { name: 'Earlier saves' })).toBeNull()
    })

    it('says so when the other save did not go through either', async () => {
      const backend = asUser(LOGIN)
      const { user } = await openGlucose()
      // Premise (M1.5d): the other session's window stopped more than the lease ago.
      backend.operations.lapse(otherSessionKey(backend))
      await enterGlucose(user, '5.0')

      expect(await screen.findByRole('region', { name: `Not saved (${SUBJECT})` })).toBeVisible()
      expect(screen.getByRole('group', { name: 'Earlier saves' })).toHaveTextContent(
        /^Your result save started at \d{2}:\d{2} in another tab or window did not go through\.$/,
      )
      expect(screen.getByRole('button', { name: 'Save result' })).toBeEnabled()
    })

    it('a page left during recovery shows nothing of the refused save', async () => {
      const backend = asUser(LOGIN)
      const { user, router } = await openGlucose()
      otherSessionKey(backend)
      backend.network.list = ['hold']
      await enterGlucose(user, '5.0')
      await waitFor(() => expect(backend.calls.at(-1)).toBe('list'))
      await router.navigate({ href: '/d/haem-chem/results' })
      await screen.findByRole('heading', { level: 1, name: 'Results' })
      backend.release()
      await vi.advanceTimersByTimeAsync(1000)

      expect(screen.queryByText(/Not saved/)).toBeNull()
      expect(backend.calls).not.toContain('ack')
      expect(backend.creates).toHaveLength(0)
    })
  })

  describe('speed of entry and recovery notices (ui review round 2)', () => {
    it('after a reload the recovery outcome is scrolled into view and focused', async () => {
      const backend = asUser('haemchem.entry')
      backend.network.create = ['lose-response']
      const { user } = await openGlucose()
      await enterGlucose(user)
      await waitFor(() => expect(unknownPanel()).toBeVisible())
      reload()
      backend.network.list = ['hold']
      await openPage()
      const main = screen.getByRole('main')
      main.scrollTop = 178
      backend.release()
      const outcomes = await screen.findByRole('group', { name: 'Earlier saves' })
      await waitFor(() => expect(outcomes).toHaveFocus())
      expect(main.scrollTop).toBe(0)
      expect(within(outcomes).getByRole('status')).toHaveTextContent(`Saved earlier: ${SUBJECT}`)
      // Unlocking does not take the focus away from it.
      await unlocked()
      expect(outcomes).toHaveFocus()
    })

    it('the page is back at the top as soon as the saved result is shown, not later when the form unlocks (UI review of 8 Dec, note 6)', async () => {
      const backend = asUser('haemchem.entry')
      const { user } = await openGlucose()
      await findSample(user)
      await screen.findByRole('group', { name: 'Sample found' })
      await user.type(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' }), '7.2')
      const main = screen.getByRole('main')
      main.scrollTop = 240
      // The acknowledgement is held: the saved result is shown, the form still locked.
      backend.network.ack = ['hold']
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      await screen.findByRole('group', { name: 'Saved result' })
      expect(screen.getByRole('textbox', { name: 'Accession number' })).toBeDisabled()
      expect(main.scrollTop).toBe(0)
      backend.release()
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveFocus(),
      )
      expect(main.scrollTop).toBe(0)
    })

    it('after a save the page is back at the top, as on QC entry: the heading in view, the save announced, focus on the accession number as before (M1.6)', async () => {
      asUser('haemchem.entry')
      const { user } = await openGlucose()
      await findSample(user)
      await screen.findByRole('group', { name: 'Sample found' })
      await user.type(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' }), '7.2')
      // Scrolled down to the button, as at 1366×768.
      const main = screen.getByRole('main')
      main.scrollTop = 240
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      const saved = await screen.findByRole('group', { name: 'Saved result' })
      // Announced by the polite status line; the next sample starts at the accession number.
      expect(saveStatus()).toHaveAttribute('aria-live', 'polite')
      expect(saveStatus()).toHaveTextContent(/^Saved at \d{2}:\d{2}: /)
      expect(saveStatus()).toHaveTextContent(`${SUBJECT}.`)
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveFocus(),
      )
      expect(main.scrollTop).toBe(0)
      expect(screen.getByRole('heading', { level: 1, name: 'Enter result' })).toBeVisible()
      expect(saved).not.toHaveFocus()
    })

    it('upper-cases the accession number as it is typed', async () => {
      asUser('haemchem.entry')
      const { user } = await openGlucose()
      await user.type(
        screen.getByRole('textbox', { name: 'Accession number' }),
        'nphrl-261118-0001',
      )
      expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveValue(
        'NPHRL-261118-0001',
      )
    })

    it('keeps the accession number when the test changes', async () => {
      asUser('haemchem.entry')
      const { user } = await openGlucose()
      await findSample(user)
      await screen.findByRole('group', { name: 'Sample found' })
      await user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), 'wbc')
      expect(await screen.findByRole('group', { name: 'Sample found' })).toHaveTextContent(
        SAMPLE.accessionNo,
      )
      expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveValue(
        SAMPLE.accessionNo,
      )
      await waitFor(() =>
        expect(
          screen.getByRole('textbox', { name: 'White blood cell count (×10⁹/L)' }),
        ).toHaveFocus(),
      )
    })

    it('"Enter another test for" the saved sample keeps its accession number', async () => {
      asUser('haemchem.entry')
      const { user } = await openGlucose()
      await enterGlucose(user)
      await user.click(
        await screen.findByRole('button', {
          name: `Enter another test for ${SAMPLE.accessionNo}`,
        }),
      )
      const select = screen.getByRole('combobox', { name: 'Test' })
      await waitFor(() => expect(select).toHaveFocus())
      await user.selectOptions(select, 'creatinine')
      expect(await screen.findByRole('group', { name: 'Sample found' })).toHaveTextContent(
        SAMPLE.accessionNo,
      )
    })

    it('after Find sample, focus skips a remembered method to the first empty field', async () => {
      // Only the Dengue NS1 v2 form has a method group before its result (retired in S2.15;
      // answered here as still in use, for the mechanics).
      asUser('serology.entry', {
        samples: [
          sampleFixture({ department: 'serology' }),
          sampleFixture({
            id: '0193a1b2-0000-7000-8000-000000000002',
            department: 'serology',
            accessionNo: 'NPHRL-261118-0002',
          }),
        ],
        stillOffered: ['dengue_ns1'],
      })
      const { user } = await openPage('/d/serology/results/new?test=dengue_ns1')
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Kit lot number' })).toBeEnabled(),
      )
      await findSample(user)
      await screen.findByRole('group', { name: 'Sample found' })
      await user.click(screen.getByRole('radio', { name: 'Rapid diagnostic test' }))
      await user.click(screen.getByRole('radio', { name: 'Positive' }))
      await user.type(screen.getByRole('textbox', { name: 'Kit lot number' }), 'RDT-0425')
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      await screen.findByText(/^Result saved: Dengue NS1 antigen/)
      await unlockedAfterSave()
      await findSample(user, 'NPHRL-261118-0002')
      await screen.findByRole('group', { name: 'Sample found' })
      await waitFor(() => expect(screen.getByRole('radio', { name: 'Positive' })).toHaveFocus())
    })

    it('a repeat Find goes to an empty result group (nothing chosen counts as empty)', async () => {
      asUser('serology.entry', { samples: [sampleFixture({ department: 'serology' })] })
      const { user } = await openPage('/d/serology/results/new?test=dengue_igm')
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Kit lot number' })).toBeEnabled(),
      )
      await findSample(user)
      await screen.findByRole('group', { name: 'Sample found' })
      await waitFor(() => expect(screen.getByRole('radio', { name: 'Positive' })).toHaveFocus())
      await user.click(screen.getByRole('button', { name: 'Find sample' }))
      await waitFor(() => expect(screen.getByRole('radio', { name: 'Positive' })).toHaveFocus())
    })

    it('a disabled field says why: index value for RDT, titre for a non-reactive result', async () => {
      // The index value for RDT: on the Dengue NS1 v2 form (retired in S2.15; answered as still in use).
      asUser('serology.entry', {
        samples: [sampleFixture({ department: 'serology' })],
        stillOffered: ['dengue_ns1'],
      })
      const { user, router } = await openPage('/d/serology/results/new?test=dengue_ns1')
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Kit lot number' })).toBeEnabled(),
      )
      await user.click(screen.getByRole('radio', { name: 'Rapid diagnostic test' }))
      const index = screen.getByRole('textbox', { name: 'Index value (ratio)' })
      await waitFor(() => expect(index).toBeDisabled())
      expect(index).toHaveAccessibleDescription(expect.stringMatching(/^Not used for RDT\./))
      expect(index).not.toHaveAccessibleDescription(expect.stringMatching(/leave empty for RDT/))
      expect(index).toHaveAccessibleDescription(
        expect.stringMatching(/^Not used for RDT\. Sample OD divided by the cut-off\./),
      )
      await router.navigate({ href: '/d/serology/results/new?test=syphilis_rpr' })
      const titre = await screen.findByRole('combobox', { name: 'Titre (1:n)' })
      await waitFor(() => expect(titre).toBeDisabled())
      expect(titre).toHaveAccessibleDescription(
        expect.stringMatching(/^Only for a reactive result\./),
      )
      // Said once (S2.15b UI review): the description's own "Reactive results only" is not repeated.
      expect(titre).toHaveAccessibleDescription(
        'Only for a reactive result. Highest dilution that is still reactive.',
      )
      await user.click(screen.getByRole('radio', { name: 'Reactive' }))
      await waitFor(() => expect(titre).toBeEnabled())
      // Enabled, the field's help is whole again.
      expect(titre).toHaveAccessibleDescription(
        'Highest dilution that is still reactive. Reactive results only; leave empty for non-reactive results.',
      )
    })

    it('"Saved earlier" for a result also offers another test for that sample', async () => {
      const backend = asUser('haemchem.entry')
      backend.network.create = ['lose-response']
      const { user } = await openGlucose()
      await enterGlucose(user)
      await waitFor(() => expect(unknownPanel()).toBeVisible())
      reload()
      await openPage()
      await screen.findByText(`Saved earlier: ${SUBJECT}`)
      await unlocked()
      await user.click(
        screen.getByRole('button', { name: `Enter another test for ${SAMPLE.accessionNo}` }),
      )
      await user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), 'creatinine')
      expect(await screen.findByRole('group', { name: 'Sample found' })).toHaveTextContent(
        SAMPLE.accessionNo,
      )
    })

    it('keeps Save in a bar at the bottom of the page', async () => {
      asUser('serology.entry', { samples: [sampleFixture({ department: 'serology' })] })
      await openPage('/d/serology/results/new?test=dengue_igm')
      const save = await screen.findByRole('button', { name: 'Save result' })
      expect(save.closest('[data-slot="form-actions"]')).toHaveClass('sticky')
    })
  })

  describe('no outcome is acknowledged without being shown (Codex S1.13 round 3)', () => {
    const rejectHigh = (body: Record<string, unknown>) =>
      (body.attributes as { value: number }).value > 50
        ? {
            status: 400,
            body: {
              status: 400,
              title: 'Bad Request',
              errors: [
                { field: 'attributes/value', message: 'is above the highest plausible value' },
              ],
            },
          }
        : { status: 201, body: { ...resultBody() } }

    it('a rejection that arrives after the user moved to another test is shown by the page', async () => {
      const backend = asUser('haemchem.entry', { resultWork: rejectHigh })
      const { user, router } = await openGlucose()
      backend.network.create = ['hold']
      await enterGlucose(user, '55')
      await waitFor(() => expect(backend.calls).toContain('create'))
      // Moved to WBC by address while the Glucose save is still running.
      await router.navigate({ href: '/d/haem-chem/results/new?test=wbc' })
      const wbc = await screen.findByRole('textbox', { name: 'White blood cell count (×10⁹/L)' })
      backend.release()
      const notice = await screen.findByRole('alert', { name: `Not saved (${SUBJECT})` })
      expect(notice).toHaveTextContent('Some values were not accepted. Enter the result again.')
      // The field error belongs to the Glucose form only: nothing on the WBC form.
      expect(wbc).not.toHaveAttribute('aria-invalid')
      expect(screen.queryByRole('region', { name: 'There is a problem' })).not.toBeInTheDocument()
      await waitFor(() => expect(backend.operations.operations()[0]!.acknowledgedAt).not.toBeNull())
      expect(notice).toBeVisible()
    })

    it('a fast rejection before the restored form is shown is still shown by the page', async () => {
      const backend = asUser('haemchem.entry', { resultWork: rejectHigh })
      backend.network.create = ['lose-request']
      const { user, router, queryClient } = await openGlucose()
      await enterGlucose(user, '55')
      await waitFor(() => expect(unknownPanel()).toBeVisible())
      await router.navigate({ href: '/d/haem-chem/results' })
      await screen.findByRole('heading', { level: 1, name: 'Results' })
      // Coming back: the form schema is slow, the retried save is refused at once.
      queryClient.removeQueries({ queryKey: ['departments', 'haem-chem', 'form-schema'] })
      backend.network.schema = ['hold']
      await router.navigate({ href: '/d/haem-chem/results/new' })
      const notice = await screen.findByRole('alert', { name: `Not saved (${SUBJECT})` })
      expect(notice).toBeVisible()
      await waitFor(() =>
        expect(backend.operations.operations()[0]).toMatchObject({ status: 'ABANDONED' }),
      )
      await waitFor(() => expect(backend.operations.operations()[0]!.acknowledgedAt).not.toBeNull())
      backend.release()
      await unlocked()
      expect(screen.getByRole('alert', { name: `Not saved (${SUBJECT})` })).toBeVisible()
    })

    it('a refused save whose abandon was answered after leaving: on return "did not go through", the values back, one record after correcting (M1.5d)', async () => {
      const backend = asUser('haemchem.entry', { resultWork: rejectHigh })
      const { user, router } = await openGlucose()
      // The 400 is settled by this tab's own abandon, answered only after the page was left.
      backend.network.abandon = ['hold']
      await enterGlucose(user, '55')
      await waitFor(() => expect(backend.calls.at(-1)).toBe('abandon'))
      await router.navigate({ href: '/d/haem-chem/results' })
      await screen.findByRole('heading', { level: 1, name: 'Results' })
      backend.release()
      await waitFor(() =>
        expect(backend.operations.operations()[0]).toMatchObject({
          status: 'ABANDONED',
          acknowledgedAt: null,
        }),
      )
      expect(entryMemorySize().pending).toBe(1)

      await router.navigate({ href: GLUCOSE_PAGE })
      expect(
        await screen.findByText(
          /^Your result save started at \d{2}:\d{2} did not go through\. Check it was not entered again in another window, then save it\.$/,
        ),
      ).toBeVisible()
      await unlocked()
      const input = screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })
      expect(input).toHaveValue('55')
      // This tab cancelled it itself: never "cancelled" by anyone else.
      expect(screen.queryByText(/was cancelled/)).toBeNull()
      expect(screen.queryByText(/Not saved/)).toBeNull()
      await waitFor(() => expect(backend.operations.operations()[0]!.acknowledgedAt).not.toBeNull())
      expect(entryMemorySize().pending).toBe(0)

      await user.clear(input)
      await user.type(input, '7.2')
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
      expect(backend.results).toHaveLength(1)
      expect(backend.creates).toHaveLength(2)
    })

    it('a refused save whose own abandon is still on its way on return: never sent again, "did not go through", never "cancelled" (M1.6)', async () => {
      const backend = asUser('haemchem.entry', { resultWork: rejectHigh })
      const { user, router } = await openGlucose()
      // The 400 is settled by this tab's own abandon, held on the network past the return.
      backend.network.abandon = ['hold']
      await enterGlucose(user, '55')
      await waitFor(() => expect(backend.calls.at(-1)).toBe('abandon'))
      await router.navigate({ href: '/d/haem-chem/results' })
      await screen.findByRole('heading', { level: 1, name: 'Results' })
      expect(backend.operations.operations()[0]).toMatchObject({ status: 'ISSUED' })
      const before = backend.calls.length
      // Were the save sent again on return, it would reach the server after the first abandon.
      backend.network.create = ['hold']

      await router.navigate({ href: GLUCOSE_PAGE })
      await waitFor(() => expect(backend.calls.slice(before)).toContain('list'))
      backend.release() // the first abandon lands
      await vi.advanceTimersByTimeAsync(0)
      backend.release() // anything held after it
      await unlocked()
      await vi.advanceTimersByTimeAsync(1000)
      // This tab cancelled it itself: never "cancelled" by anyone else, and not "Not saved".
      expect(screen.queryByText(/was cancelled/)).toBeNull()
      expect(screen.queryByText(/Not saved/)).toBeNull()
      expect(
        screen.getByText(
          /^Your result save started at \d{2}:\d{2} did not go through\. Check it was not entered again in another window, then save it\.$/,
        ),
      ).toBeVisible()
      const input = screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })
      expect(input).toHaveValue('55')
      // On return: the list, this tab's abandon sent again, the acknowledgement; no create.
      expect(backend.calls.slice(before)).toEqual(['list', 'abandon', 'ack'])
      expect(abandonQueries(backend)).toEqual(['', ''])
      expect(backend.creates).toHaveLength(1)
      expect(backend.operations.operations()[0]!.acknowledgedAt).not.toBeNull()
      expect(entryMemorySize().pending).toBe(0)

      backend.network.create = []
      await user.clear(input)
      await user.type(input, '7.2')
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
      expect(backend.results).toHaveLength(1)
      expect(backend.creates).toHaveLength(2)
    })

    it('the automatic lookup of a handed-over sample leaves focus on the recovery outcome', async () => {
      const backend = asUser('haemchem.entry')
      backend.network.create = ['lose-response']
      const { user } = await openGlucose()
      await enterGlucose(user)
      await waitFor(() => expect(unknownPanel()).toBeVisible())
      reload()
      announceSignedIn('haemchem.entry')
      setHandoff('haemchem.entry', 'haem-chem', SAMPLE.accessionNo)
      backend.network.lookup = ['hold']
      await openPage()
      const outcomes = await screen.findByRole('group', { name: 'Earlier saves' })
      await waitFor(() => expect(outcomes).toHaveFocus())
      backend.release()
      await screen.findByRole('group', { name: 'Sample found' })
      await unlocked()
      await vi.advanceTimersByTimeAsync(100)
      expect(outcomes).toHaveFocus()
      // An explicit Find sample still moves focus to the first empty field.
      await user.click(screen.getByRole('button', { name: 'Find sample' }))
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toHaveFocus(),
      )
    })
  })

  describe('recovery after leaving, reloading or signing in again', () => {
    it('lost answer → reload → "Saved earlier", with no new key and no new create', async () => {
      const backend = asUser('haemchem.entry')
      backend.network.create = ['lose-response']
      const { user } = await openGlucose()
      await enterGlucose(user)
      await waitFor(() => expect(unknownPanel()).toBeVisible())
      reload()
      const calls = backend.calls.length
      await openPage()
      expect(await screen.findByText(`Saved earlier: ${SUBJECT}`)).toBeVisible()
      await unlocked()
      expect(backend.calls.slice(calls)).toEqual(['list', 'ack'])
      expect(backend.creates).toHaveLength(1)
    })

    it('lost request → reload → abandoned, "did not go through"; the late original gets 409', async () => {
      const backend = asUser('haemchem.entry')
      backend.network.create = ['lose-request']
      const { user } = await openGlucose()
      await enterGlucose(user)
      await waitFor(() => expect(unknownPanel()).toBeVisible())
      const key = backend.operations.operations()[0]!.key
      reload()
      await openPage()
      // M1.5d: the lease is still fresh, so the reloaded page waits for it first; nothing is
      // cancelled until it lapses.
      expect(await screen.findByText(WAITING_LINE)).toBeVisible()
      expect(abandonQueries(backend)).toEqual(['?ifInactive=true'])
      await vi.advanceTimersByTimeAsync(FAKE_LEASE_MS + WAIT_POLL_MS)
      expect(abandonQueries(backend).every((query) => query === '?ifInactive=true')).toBe(true)
      expect(
        await screen.findByText(
          /^Your result save started at \d{2}:\d{2} did not go through\. If another window still shows it, save it there\. Otherwise enter it again\.$/,
        ),
      ).toBeVisible()
      await unlocked()
      expect(backend.operations.operations()[0]).toMatchObject({ status: 'ABANDONED' })
      const late = backend.operations.create('haemchem.entry', key, 'result', 'haem-chem', () => ({
        status: 201,
        body: { id: 'never' },
      }))
      expect(late).toMatchObject({ status: 409, body: { title: 'Save cancelled' } })
      expect(backend.results).toHaveLength(0)
    })

    it('a remount during a delayed first-attempt rejection attaches to it and unlocks', async () => {
      const backend = asUser('haemchem.entry', {
        resultWork: () => ({
          status: 400,
          body: {
            status: 400,
            title: 'Bad Request',
            errors: [
              { field: 'attributes/value', message: 'is above the highest plausible value' },
            ],
          },
        }),
      })
      backend.network.create = ['hold']
      const { user } = await openGlucose()
      await enterGlucose(user)
      const nav = screen.getByRole('navigation', { name: 'Main navigation' })
      await user.click(within(nav).getByRole('link', { name: 'Results' }))
      await screen.findByRole('heading', { level: 1, name: 'Results' })
      await user.click(within(nav).getByRole('link', { name: 'Enter result' }))
      await screen.findByRole('heading', { level: 1, name: 'Enter result' })
      // Reopened on the kept test, locked, with the kept values.
      const input = await screen.findByRole('textbox', { name: 'Glucose (mmol/L)' })
      expect(input).toHaveValue('7.2')
      expect(input).toBeDisabled()
      backend.release()
      await waitFor(() => expect(saveStatus()).toHaveTextContent('Not saved'))
      await waitFor(() => expect(input).toBeEnabled())
      expect(backend.creates).toHaveLength(1)
      expect(entryMemorySize().pending).toBe(0)
      // The corrected entry is a new save with a new key.
      await user.clear(input)
      await user.type(input, '7.4')
      await user.click(screen.getByRole('button', { name: 'Save result' }))
      await waitFor(() => expect(backend.creates).toHaveLength(2))
      expect(backend.creates[1]!.key).not.toBe(backend.creates[0]!.key)
      expect(backend.operations.operations()[0]).toMatchObject({ status: 'ABANDONED' })
    })

    it('a 401 on a retry: signing in again resumes the same save with its key', async () => {
      const me = ME_FIXTURES['haemchem.entry']
      const backend = stubEntryBackend({
        me,
        samples: [SAMPLE],
        login: () =>
          jsonResponse(200, {
            accessToken: 'test-token-second',
            expiresAt: hoursFromNow(8),
            user: { username: me.username, displayName: me.displayName },
          }),
      })
      signIn('test-token-first')
      backend.network.create = ['lose-request']
      const { user, router } = await openGlucose()
      await enterGlucose(user)
      await waitFor(() => expect(unknownPanel()).toBeVisible())
      // The session expires before the retry.
      sessionStore.end('expired')
      await screen.findByRole('heading', { level: 1, name: 'Sign in' })
      expect(entryMemorySize().pending).toBe(1)
      await user.type(screen.getByLabelText('Username'), 'haemchem.entry')
      await user.type(screen.getByLabelText('Password'), 'not-a-real-password')
      await user.click(screen.getByRole('button', { name: 'Sign in' }))
      await waitFor(() => expect(router.state.location.pathname).toBe('/d/haem-chem/results/new'))
      expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
      expect(backend.creates).toHaveLength(2)
      expect(new Set(backend.creates.map((create) => create.key)).size).toBe(1)
    })

    it('A → B → A: B never sees A’s save; A’s save is settled before A saves again', async () => {
      const a = ME_FIXTURES['haemchem.entry']
      const b = ME_FIXTURES['haemchem.head']
      const login = (request: Request) =>
        request
          .clone()
          .json()
          .then((body: { username: string }) =>
            jsonResponse(200, {
              accessToken: `token-${body.username}`,
              expiresAt: hoursFromNow(8),
              user: { username: body.username, displayName: body.username },
            }),
          )
      const backend = stubEntryBackend({
        me: a,
        users: { 'token-haemchem.entry': a, 'token-haemchem.head': b },
        samples: [SAMPLE],
        login,
      })
      signIn('token-haemchem.entry')
      backend.network.create = ['lose-response']
      const { user, router } = await openGlucose()
      await enterGlucose(user)
      await waitFor(() => expect(unknownPanel()).toBeVisible())
      await user.click(screen.getByRole('button', { name: 'Sign out' }))
      await screen.findByRole('heading', { level: 1, name: 'Sign in' })
      expect(entryMemorySize()).toMatchObject({ pending: 0 })

      const signInAs = async (username: string) => {
        await user.type(screen.getByLabelText('Username'), username)
        await user.type(screen.getByLabelText('Password'), 'not-a-real-password')
        await user.click(screen.getByRole('button', { name: 'Sign in' }))
      }
      await signInAs('haemchem.head')
      await waitFor(() => expect(router.state.location.pathname).toBe('/d/haem-chem'))
      await router.navigate({ href: GLUCOSE_PAGE })
      await unlocked()
      expect(screen.queryByText(/Saved earlier/)).not.toBeInTheDocument()
      await user.click(screen.getByRole('button', { name: 'Sign out' }))
      await screen.findByRole('heading', { level: 1, name: 'Sign in' })

      await signInAs('haemchem.entry')
      await waitFor(() => expect(router.state.location.pathname).toBe('/d/haem-chem'))
      await router.navigate({ href: GLUCOSE_PAGE })
      expect(await screen.findByText(`Saved earlier: ${SUBJECT}`)).toBeVisible()
      await unlocked()
      expect(backend.operations.operations()).toHaveLength(1)
    })

    it('A’s unknown save, expiry, then B signs in without opening a form: nothing of A’s is left', async () => {
      const a = ME_FIXTURES['haemchem.entry']
      const backend = stubEntryBackend({
        me: a,
        users: { 'token-b': ME_FIXTURES['haemchem.head'] },
        samples: [SAMPLE],
        login: () =>
          jsonResponse(200, {
            accessToken: 'token-b',
            expiresAt: hoursFromNow(8),
            user: { username: 'haemchem.head', displayName: 'Haem/Chem lab head' },
          }),
      })
      signIn()
      backend.network.create = ['lose-request']
      const { user } = await openGlucose()
      await enterGlucose(user)
      await waitFor(() => expect(unknownPanel()).toBeVisible())
      sessionStore.end('expired')
      await screen.findByRole('heading', { level: 1, name: 'Sign in' })
      expect(entryMemorySize()).toMatchObject({ owner: 'haemchem.entry', pending: 1 })
      await user.type(screen.getByLabelText('Username'), 'haemchem.head')
      await user.type(screen.getByLabelText('Password'), 'not-a-real-password')
      await user.click(screen.getByRole('button', { name: 'Sign in' }))
      await waitFor(() =>
        expect(entryMemorySize()).toMatchObject({
          owner: 'haemchem.head',
          pending: 0,
          handoff: false,
        }),
      )
    })
  })

  describe('waiting for an earlier save still being sent (M1.5d, D159)', () => {
    it('the form stays locked under a status line; "Cancel the earlier save" is reached by Tab and pressed with Enter', async () => {
      const backend = asUser('haemchem.entry')
      // Another window of this user is still sending a result: its lease is fresh.
      const { key } = backend.operations.issue('haemchem.entry', 'result', 'haem-chem').body as {
        key: string
      }
      const { user } = await openPage()
      const line = await screen.findByText(WAITING_LINE)
      expect(line).toHaveAttribute('role', 'status')
      const glucose = screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })
      expect(glucose).toBeDisabled()
      expect(glucose.closest('fieldset')).toBeDisabled()
      const cancel = screen.getByRole('button', { name: 'Cancel the earlier save' })
      expect(cancel).toBeEnabled()
      expect(cancel.closest('fieldset')).toBeNull()
      expect(cancel).toHaveAccessibleDescription(
        'Cancelling stops the earlier save unless it has already gone through. You will be told here what happened to it.',
      )
      expect(abandonQueries(backend)).toEqual(['?ifInactive=true'])

      for (let presses = 0; presses < 100 && document.activeElement !== cancel; presses += 1) {
        await user.tab()
      }
      expect(cancel).toHaveFocus()
      await user.keyboard('{Enter}')

      expect(
        await screen.findByText(
          // Cancelled by the button: it points at the window that may still show it (UI review of
          // 8 Dec, blocking 1).
          /^Your result save started at \d{2}:\d{2} was cancelled, so it was not saved\. If another window still shows it, save it there\. Otherwise enter it again\.$/,
        ),
      ).toBeVisible()
      await unlocked()
      expect(screen.queryByText(WAITING_LINE)).toBeNull()
      expect(screen.queryByRole('button', { name: 'Cancel the earlier save' })).toBeNull()
      expect(abandonQueries(backend)).toEqual(['?ifInactive=true', ''])
      expect(backend.operations.operations()[0]).toMatchObject({ key, status: 'ABANDONED' })
      expect(backend.operations.operations()[0]!.acknowledgedAt).not.toBeNull()
      expect(backend.creates).toHaveLength(0)
    })

    it('focus after the button: on the status line while the abandon runs, then on the outcome (Amendment 7, focus)', async () => {
      const backend = asUser('haemchem.entry')
      backend.operations.issue('haemchem.entry', 'result', 'haem-chem')
      const { user } = await openPage()
      await screen.findByText(WAITING_LINE)
      // The final abandon is held: the gap between the press and the outcome.
      backend.network.abandon = ['hold']
      await user.click(screen.getByRole('button', { name: 'Cancel the earlier save' }))
      const line = await screen.findByText('Cancelling the earlier save…')
      expect(line).toHaveFocus()
      backend.release()
      const outcomes = await screen.findByRole('group', { name: 'Earlier saves' })
      await waitFor(() => expect(outcomes).toHaveFocus())
      expect(screen.queryByText('Cancelling the earlier save…')).toBeNull()
    })
  })

  describe('keyboard only', () => {
    it('focus starts on the accession number; Enter finds, Enter saves, focus goes to the next sample', async () => {
      const backend = asUser('haemchem.entry')
      const { user } = await openGlucose()
      const accession = screen.getByRole('textbox', { name: 'Accession number' })
      await waitFor(() => expect(accession).toHaveFocus())
      await user.tab()
      expect(screen.getByRole('button', { name: 'Find sample' })).toHaveFocus()
      await user.tab()
      expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toHaveFocus()
      await user.tab()
      expect(screen.getByRole('textbox', { name: 'Comment' })).toHaveFocus()
      await user.tab()
      expect(screen.getByRole('button', { name: 'Save result' })).toHaveFocus()

      await user.click(accession)
      await user.keyboard('NPHRL-261118-0001{Enter}')
      await screen.findByRole('group', { name: 'Sample found' })
      await waitFor(() =>
        expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toHaveFocus(),
      )
      await user.keyboard('7.2{Tab}')
      // Enter on the last field (the comment) saves.
      await user.keyboard('{Enter}')
      expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
      expect(backend.creates).toHaveLength(1)
      expect(backend.creates[0]!.body.attributes).toEqual({ value: 7.2 })
      await waitFor(() => expect(accession).toHaveFocus())
    })
  })
})

function resultBody() {
  return {
    id: '0193a1b2-0000-7000-8000-0000000000bb',
    accessionNo: 'NPHRL-261118-0001',
    department: 'haem-chem',
    test: 'glucose',
    testName: 'Glucose',
    resultType: 'numeric',
    unit: 'mmol/L',
    formSchemaVersion: 1,
    valueNumeric: 7.2,
    valueText: null,
    interpretation: null,
    flags: ['HIGH'],
    attributes: { value: 7.2 },
    status: 'ENTERED',
    receivedAt: '2026-11-18T13:05:00Z',
    enteredAt: '2026-11-18T14:32:00Z',
    releasedAt: '2026-11-18T14:32:00Z',
  }
}

describe('/d/$dept/results/new: the check after a result save that was not made (M1.6d, Amendment 8)', () => {
  const OWNER = 'haemchem.entry'
  const DEPARTMENT = 'haem-chem'
  const HEADING = 'Was this result already entered?'
  const SAME_FACT = 'Same sample and test as the one in the form.'
  const DISCARDED =
    'Not entered again. Nothing was saved, and the form is empty for the next result.'
  /** The refusal after a check that listed the same sample and test (`$1`: when it was entered). */
  const AFTER_LISTED =
    /This sample already has a glucose result, entered at (\d{2}:\d{2}) after the earlier save was not made\. Compare its value with the one in the form before doing anything else\. If they differ, do not enter it again: find out which value is right first\./
  const AFTER_UNLISTED =
    'This sample already has a glucose result. It may have been entered in another window after the earlier save was not made. Compare its value with the one in the form before doing anything else. If they differ, do not enter it again: find out which value is right first.'
  /** Words a refusal after a check must never use: the task done, a value judged, correct input blamed. */
  const NEVER =
    /already saved|nothing (more |else )?to do|no need|is wrong|is correct|is the right|Check the accession number/i

  beforeAll(async () => {
    await import('./ResultEntryPage')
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

  /** A backend whose result create refuses a second result for the same sample and test, as the API does. */
  function asEntryUser() {
    const holder: { backend: ReturnType<typeof stubEntryBackend> | null } = { backend: null }
    let sequence = 0
    const backend = asUser(OWNER, {
      resultWork: (body) => {
        const stored = holder.backend!.results
        if (stored.some((r) => r.accessionNo === body.accessionNo && r.test === body.test)) {
          return {
            status: 409,
            body: {
              status: 409,
              title: 'Result already recorded',
              detail:
                'This sample already has a glucose result. Check the accession number and test.',
            },
          }
        }
        sequence += 1
        const attributes = body.attributes as Record<string, unknown>
        return {
          status: 201,
          body: resultFixture({
            id: `0193a1b2-0000-7000-8000-${String(700 + sequence).padStart(12, '0')}`,
            accessionNo: String(body.accessionNo),
            test: String(body.test),
            attributes,
            valueNumeric: Number(attributes.value),
          }),
        }
      },
    })
    holder.backend = backend
    return backend
  }

  /** The other window (B) saves a glucose result for the sample, completely. */
  function savedByB(backend: ReturnType<typeof stubEntryBackend>, value: number) {
    const { key } = backend.operations.issue(OWNER, 'result', DEPARTMENT).body as { key: string }
    const stored = resultFixture({
      id: '0193a1b2-0000-7000-8000-000000000b01',
      valueNumeric: value,
      attributes: { value },
    })
    backend.operations.create(OWNER, key, 'result', DEPARTMENT, () => {
      backend.results.push(stored)
      return { status: 201, body: stored }
    })
    backend.operations.ack(OWNER, key)
    return stored
  }

  /**
   * A enters glucose 7.2 and presses Save; before it reaches the server, B
   * cancels it and saves a glucose result for the same sample with `value`;
   * A's save then arrives and is refused as cancelled. A's form keeps 7.2.
   */
  async function cancelledFromB(
    backend: ReturnType<typeof stubEntryBackend>,
    user: User,
    value: number,
  ) {
    backend.network.create = ['hold']
    await enterGlucose(user, '7.2')
    await waitFor(() => expect(backend.creates).toHaveLength(1))
    const aKey = backend.creates[0]!.key!
    backend.operations.abandon(OWNER, aKey)
    backend.operations.ack(OWNER, aKey)
    savedByB(backend, value)
    backend.release()
    await waitFor(() => expect(saveStatus()).toHaveTextContent(/^Not saved/))
    await unlocked()
    expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toHaveValue('7.2')
  }

  /** A result save of this user cancelled before the page opened (anchor (e)): the form opens armed. */
  function cancelledBeforeOpening(backend: ReturnType<typeof stubEntryBackend>) {
    const { key } = backend.operations.issue(OWNER, 'result', DEPARTMENT).body as { key: string }
    backend.operations.abandon(OWNER, key)
    backend.operations.ack(OWNER, key)
  }

  function saveButton() {
    return screen.getByRole('button', { name: 'Save result' })
  }

  it('the list holds the same sample and test: the item says so; saving it anyway is refused with when it was entered', async () => {
    const backend = asEntryUser()
    const { user } = await openGlucose()
    await cancelledFromB(backend, user, 7.2)
    const before = backend.calls.length

    await user.click(saveButton())
    const region = await screen.findByRole('region', { name: HEADING })
    expect(region).toHaveTextContent(
      /Your result save started at \d{2}:\d{2} was not saved\. Since then you entered these results in Haematology\/Chemistry\. Compare them with the one in the form\./,
    )
    const [item] = within(region).getAllByRole('listitem')
    expect(item).toHaveTextContent(
      /^Glucose for NPHRL-261118-0001: 7\.2 mmol\/L\. Entered at (\d{2}:\d{2})\.Same sample and test as the one in the form\.$/,
    )
    const enteredAt = /Entered at (\d{2}:\d{2})/.exec(item!.textContent ?? '')![1]
    await waitFor(() =>
      expect(within(region).getByRole('button', { name: 'Back to the form' })).toHaveFocus(),
    )
    expect(backend.calls.slice(before)).toEqual(['later-saves'])

    await user.click(
      within(region).getByRole('button', { name: 'This is a different result, save it' }),
    )
    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    expect(summary).toHaveTextContent(AFTER_LISTED)
    expect(AFTER_LISTED.exec(summary.textContent ?? '')![1]).toBe(enteredAt)
    expect(summary).not.toHaveTextContent(NEVER)
    expect(saveStatus()).toHaveTextContent(
      `this sample already has a glucose result, entered at ${enteredAt} after the earlier save was not made.`,
    )
    expect(backend.calls.slice(before)).toEqual([
      'later-saves',
      'issue',
      'create',
      'abandon',
      'ack',
    ])
    expect(backend.results).toHaveLength(1)
    expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toHaveValue('7.2')
  })

  it('an empty answer, then a save in the other window before this one: the refusal says it may have been entered there', async () => {
    const backend = asEntryUser()
    cancelledBeforeOpening(backend)
    const { user } = await openGlucose()
    backend.network.issue = ['hold']
    const before = backend.calls.length
    await enterGlucose(user, '7.2')
    // Nothing saved since: the key is asked for at once, and held on its way.
    await waitFor(() => expect(backend.calls.slice(before)).toEqual(['later-saves', 'issue']))
    expect(screen.queryByRole('region', { name: HEADING })).toBeNull()
    // The other window saves the same sample and test meanwhile (the stated limit: a snapshot).
    savedByB(backend, 7.2)
    backend.release()

    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    expect(summary).toHaveTextContent(AFTER_UNLISTED)
    expect(summary).not.toHaveTextContent(NEVER)
    expect(saveStatus()).toHaveTextContent(
      'this sample already has a glucose result. It may have been entered in another window after the earlier save was not made.',
    )
    expect(backend.results).toHaveLength(1)
  })

  it('a stored value that differs from the form’s, the stored one being right: the text asks to compare and find out, judges neither value, and nothing is overwritten', async () => {
    const backend = asEntryUser()
    const { user } = await openGlucose()
    // B entered 5.4, the right value; A's form still holds 7.2.
    await cancelledFromB(backend, user, 5.4)

    await user.click(saveButton())
    const region = await screen.findByRole('region', { name: HEADING })
    const [item] = within(region).getAllByRole('listitem')
    // The stored value is shown as stored, beside the fact; never which one is right.
    expect(item).toHaveTextContent(/^Glucose for NPHRL-261118-0001: 5\.4 mmol\/L\. Entered at/)
    expect(item).toHaveTextContent(SAME_FACT)
    expect(region).not.toHaveTextContent(/duplicate|wrong|correct/i)

    await user.click(
      within(region).getByRole('button', { name: 'This is a different result, save it' }),
    )
    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    expect(summary).toHaveTextContent(AFTER_LISTED)
    expect(summary).toHaveTextContent(
      'Compare its value with the one in the form before doing anything else. If they differ, do not enter it again: find out which value is right first.',
    )
    expect(summary).not.toHaveTextContent(NEVER)
    expect(summary).not.toHaveTextContent(/5\.4|7\.2/)
    // The stored result stays as it was; the form keeps its value for the comparison.
    expect(backend.results.map((result) => result.valueNumeric)).toEqual([5.4])
    expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toHaveValue('7.2')
  })

  it('"Back to the form" sends nothing and returns focus to Save result; the discard sends nothing, empties the form and its notice takes focus', async () => {
    const backend = asEntryUser()
    const { user } = await openGlucose()
    await cancelledFromB(backend, user, 5.4)
    const before = backend.calls.length

    await user.click(saveButton())
    let region = await screen.findByRole('region', { name: HEADING })
    expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toBeDisabled()
    expect(screen.getByRole('combobox', { name: 'Test' })).toBeDisabled()
    await user.click(within(region).getByRole('button', { name: 'Back to the form' }))
    await waitFor(() => expect(saveButton()).toHaveFocus())
    expect(screen.queryByRole('region', { name: HEADING })).toBeNull()
    expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toHaveValue('7.2')
    expect(backend.calls.slice(before)).toEqual(['later-saves'])

    // Asked again; this time discarded.
    await user.click(saveButton())
    region = await screen.findByRole('region', { name: HEADING })
    await user.click(
      within(region).getByRole('button', { name: 'Already entered, discard this one' }),
    )
    const discarded = document.querySelector('[data-slot="save-discarded"]') as HTMLElement
    expect(discarded).toHaveTextContent(DISCARDED)
    expect(discarded).toHaveAttribute('role', 'status')
    await waitFor(() => expect(discarded).toHaveFocus())
    await unlocked()
    expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toHaveValue('')
    expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveValue('')
    expect(backend.calls.slice(before)).toEqual(['later-saves', 'later-saves'])
    expect(backend.creates).toHaveLength(1)
    expect(backend.results.map((result) => result.valueNumeric)).toEqual([5.4])

    // The next entry clears the notice.
    await user.type(screen.getByRole('textbox', { name: 'Accession number' }), 'N')
    expect(document.querySelector('[data-slot="save-discarded"]')).toBeNull()
  })

  it('an armed form really asks: a press of Save calls the later-saves endpoint before any issue or create (privacy review of M1-U2c)', async () => {
    const backend = asEntryUser()
    cancelledBeforeOpening(backend)
    const { user } = await openGlucose()
    // The recovery asked for this user's recently cancelled result saves (anchor (e)).
    expect(backend.recentlyAbandoned).toEqual(['result'])
    const before = backend.calls.length
    await enterGlucose(user, '7.2')
    expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
    const after = backend.calls.slice(before)
    expect(after).toEqual(['later-saves', 'issue', 'create', 'ack'])
    expect(after.indexOf('later-saves')).toBeLessThan(after.indexOf('issue'))
    expect(after.indexOf('later-saves')).toBeLessThan(after.indexOf('create'))
    expect(screen.queryByRole('region', { name: HEADING })).toBeNull()
  })

  it('the session ends while the choices are shown: the screen shows nothing of them afterwards', async () => {
    const backend = asEntryUser()
    const { user } = await openGlucose()
    await cancelledFromB(backend, user, 5.4)
    await user.click(saveButton())
    expect(await screen.findByRole('region', { name: HEADING })).toHaveTextContent('5.4 mmol/L')
    act(() => sessionStore.end('expired'))
    await screen.findByRole('heading', { level: 1, name: 'Sign in' })
    expect(screen.queryByRole('region', { name: HEADING })).toBeNull()
    expect(document.body).not.toHaveTextContent('NPHRL-261118-0001')
    expect(document.body).not.toHaveTextContent('5.4 mmol/L')
    expect(backend.results).toHaveLength(1)
  })

  it('another user signs in while the choices are shown: nothing of the listed result is on screen (M1-U2d privacy review, G1)', async () => {
    const backend = asEntryUser()
    const { user } = await openGlucose()
    await cancelledFromB(backend, user, 5.4)
    await user.click(saveButton())
    expect(await screen.findByRole('region', { name: HEADING })).toHaveTextContent('5.4 mmol/L')
    act(() => announceSignedIn('haemchem.head'))
    expect(screen.queryByRole('region', { name: HEADING })).toBeNull()
    // The listed result's value and its line: gone. (The form's own sample stays in its locked
    // form, as a dead session leaves any form; that sample is this user's entry, not a listed record.)
    expect(document.body).not.toHaveTextContent('5.4 mmol/L')
    expect(document.body).not.toHaveTextContent(SAME_FACT)
    expect(document.body).not.toHaveTextContent(/Entered at \d{2}:\d{2}\./)
    expect(saveButton()).toBeDisabled()
    expect(backend.results.map((result) => result.valueNumeric)).toEqual([5.4])
    expect(backend.creates).toHaveLength(1)
  })

  /*
   * M1-U2d review round 1, finding 1: the page is left while the create of a save made after a
   * check is still on its way, and opened again before the refusal arrives. The form that resumes
   * the save words the refusal as Amendment 8 says, from the two facts the pending save carries.
   */
  async function awayAndBack(router: ReturnType<typeof renderRoute>['router']) {
    await router.navigate({ href: '/d/haem-chem/results' })
    await screen.findByRole('heading', { level: 1, name: 'Results' })
    await router.navigate({ href: GLUCOSE_PAGE })
    await screen.findByRole('heading', { level: 1, name: 'Enter result' })
    // The resumed save's form is shown again (locked) before its refusal arrives.
    expect(await screen.findByRole('textbox', { name: 'Glucose (mmol/L)' })).toHaveValue('7.2')
  }

  it('left and opened again while "save it" after a listed match is on its way: the refusal still says when the listed result was entered and to compare', async () => {
    const backend = asEntryUser()
    const { user, router } = await openGlucose()
    await cancelledFromB(backend, user, 5.4)
    await user.click(saveButton())
    const region = await screen.findByRole('region', { name: HEADING })
    const enteredAt = /Entered at (\d{2}:\d{2})/.exec(
      within(region).getAllByRole('listitem')[0]!.textContent ?? '',
    )![1]
    backend.network.create = ['hold']
    const before = backend.creates.length
    await user.click(
      within(region).getByRole('button', { name: 'This is a different result, save it' }),
    )
    await waitFor(() => expect(backend.creates).toHaveLength(before + 1))
    // The pending save carries the two facts of the check, and nothing of the listed result.
    const [held] = heldSaves(OWNER)
    expect(held!.checkpoint).toEqual({ checked: true, sameSavedAt: expect.any(String) })
    expect(formatTime(held!.checkpoint!.sameSavedAt!)).toBe(enteredAt)
    expect(JSON.stringify({ ...held, inFlight: null, timer: null, heartbeat: null })).not.toMatch(
      /5\.4|0193a1b2-0000-7000-8000-000000000b01/,
    )

    await awayAndBack(router)
    backend.release()
    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    expect(summary).toHaveTextContent(AFTER_LISTED)
    expect(AFTER_LISTED.exec(summary.textContent ?? '')![1]).toBe(enteredAt)
    expect(summary).not.toHaveTextContent(NEVER)
    await waitFor(() => expect(entryMemorySize().pending).toBe(0))
    expect(backend.results.map((result) => result.valueNumeric)).toEqual([5.4])
  })

  it('left and opened again while the save after an empty check is on its way, the other window having saved meanwhile: the refusal still says it may have been entered there', async () => {
    const backend = asEntryUser()
    cancelledBeforeOpening(backend)
    const { user, router } = await openGlucose()
    backend.network.issue = ['hold']
    backend.network.create = ['hold']
    await enterGlucose(user, '7.2')
    await waitFor(() => expect(backend.calls.slice(-2)).toEqual(['later-saves', 'issue']))
    // The other window saves the same sample and test before this one's key arrives.
    savedByB(backend, 7.2)
    backend.release()
    await waitFor(() => expect(backend.calls.at(-1)).toBe('create'))
    const [held] = heldSaves(OWNER)
    expect(held!.checkpoint).toEqual({ checked: true, sameSavedAt: null })

    await awayAndBack(router)
    backend.release()
    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    expect(summary).toHaveTextContent(AFTER_UNLISTED)
    expect(summary).not.toHaveTextContent(NEVER)
    await waitFor(() => expect(entryMemorySize().pending).toBe(0))
    expect(backend.results).toHaveLength(1)
  })

  it.each(['an empty answer', 'the choices', 'a failure'] as const)(
    'while the list is read, the checking text is beside Save result in its status area and announced once; gone after %s (M1-U2d browser review)',
    async (outcome) => {
      const CHECKING = 'Checking what you entered since the save that was not made…'
      const backend = asEntryUser()
      cancelledBeforeOpening(backend)
      if (outcome === 'the choices') savedByB(backend, 5.4)
      const { user } = await openGlucose()
      backend.network['later-saves'] = ['hold']
      await enterGlucose(user, '7.2')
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
        expect(await screen.findByText(`Result saved: ${SUBJECT}`)).toBeVisible()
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
})
