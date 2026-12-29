import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { api } from '@/api/client'
import type { Result } from '@/api/entry'
import { jsonResponse, resetSession, sentRequests, signIn } from '@/test/fakeApi'
import {
  encodeFakeCursor,
  OFFSET_PAGE_PROBLEM,
  OFFSET_PAGE_REFUSED,
  refusedOffsetPage,
} from '@/test/fakeCursor'
import {
  expectAvailableStep,
  expectHeldLink,
  expectNoCurrentPage,
  expectPendingLink,
  expectUnavailableStep,
  liveTexts,
  pagerLine,
  watchPagerLine,
} from '@/test/pagerSteps'
import {
  resultFixture,
  sampleFixture,
  stubEntryBackend,
  type EntryBackendOptions,
} from '@/test/entryBackend'
import { ME_FIXTURES, type SeededLogin } from '@/test/meFixtures'
import { renderRoute } from '@/test/renderRoute'
import { formatDateTime } from '@/lib/format'
import { asRead } from '@/test/text'
import { resolveTimeRange } from '@/lib/timeRange'

/*
 * The results table (plan S1.14) on the real route tree against the fake
 * backend: filters, sort and page in the URL and in the API query, number,
 * flag and date formatting, empty, loading and error states, row detail, and
 * department isolation. Synthetic values only.
 */

const HOUR = 3_600_000

/**
 * The clock for every test: 18 Nov 2026, 12:00 in Guyana. Fixtures are made
 * relative to it and some filters name fixed November dates, so the tests
 * give the same answer on any day they run. Only Date is faked; timers stay
 * real for Testing Library and the query client.
 */
const NOW = new Date('2026-11-18T16:00:00Z')

/** A result id (UUIDv7-like, synthetic) for the n-th fixture. */
const idOf = (n: number) => `0193a1b2-0000-7000-8000-${String(n).padStart(12, '0')}`
const accessionOf = (n: number) => `NPHRL-261118-${String(n).padStart(4, '0')}`

/** `count` glucose results, received one hour apart, the newest an hour ago. */
function glucoseResults(count: number, overrides: Partial<Result> = {}): Result[] {
  return Array.from({ length: count }, (_, index) => {
    const received = new Date(Date.now() - (index + 1) * HOUR).toISOString()
    return resultFixture({
      id: idOf(index + 1),
      accessionNo: accessionOf(index + 1),
      valueNumeric: 5 + (index % 10) / 10,
      flags: [],
      receivedAt: received,
      enteredAt: received,
      releasedAt: received,
      ...overrides,
    })
  })
}

function asUser(login: SeededLogin, options: Partial<EntryBackendOptions> = {}) {
  const backend = stubEntryBackend({ me: ME_FIXTURES[login], ...options })
  // The session store keeps the real Date.now from when it was imported, so
  // its expiry follows the real clock, not the pinned one.
  const expiresAt = new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString()
  signIn(`test-token-${login}`, expiresAt)
  return backend
}

/** The `GET /results` queries the page sent, as plain objects. */
function listQueries(backend: ReturnType<typeof stubEntryBackend>) {
  return sentRequests(backend.fetch)
    .map((request) => new URL(request.url))
    .filter((url) => url.pathname === '/api/v1/results')
    .map((url) => Object.fromEntries(url.searchParams))
}

async function openTable(path: string) {
  const view = renderRoute(path)
  await screen.findByRole('heading', { level: 1, name: 'Results' })
  return { ...view, user: userEvent.setup() }
}

async function table() {
  return screen.findByRole('table')
}

function bodyRows(tableElement: HTMLElement) {
  return within(tableElement).getAllByRole('row').slice(1)
}

function summary() {
  return screen.getByText(/^Showing /)
}

/** The cursor of the page after the n-th of `glucoseResults` (newest first), as the API writes it. */
function cursorAfter(n: number) {
  return encodeFakeCursor({
    dir: 'after',
    at: new Date(NOW.getTime() - n * HOUR).toISOString(),
    id: idOf(n),
  })
}

/** A cursor before every row of the fixtures (newest first): its page is the newest rows. */
const BEFORE_ALL = encodeFakeCursor({
  dir: 'after',
  at: new Date(NOW.getTime() + HOUR).toISOString(),
  id: idOf(0),
})

/** The pager's navigation. */
function pager() {
  return screen.getByRole('navigation', { name: 'Pages' })
}

describe('/d/$dept/results', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(NOW)
    resetSession()
  })
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  it('runs on the pinned clock', () => {
    expect(new Date().toISOString()).toBe(NOW.toISOString())
  })

  describe('table', () => {
    it('shows each result with formatted values, flags as text and Guyana times', async () => {
      const received = '2026-11-18T13:05:00Z'
      const released = '2026-11-18T18:32:00Z'
      asUser('haemchem.entry', {
        results: [
          resultFixture({
            id: idOf(1),
            valueNumeric: 27.25,
            flags: ['HIGH', 'CRITICAL_HIGH'],
            receivedAt: new Date(Date.now() - HOUR).toISOString(),
          }),
          resultFixture({
            id: idOf(2),
            accessionNo: accessionOf(2),
            test: 'creatinine',
            testName: 'Creatinine',
            unit: 'mg/dL',
            valueNumeric: 1.2849,
            flags: [],
            receivedAt: received,
            releasedAt: released,
          }),
        ],
      })
      await openTable('/d/haem-chem/results?range=custom&from=2026-11-01&to=2026-11-18')
      const rows = bodyRows(await table())
      expect(
        within(table_())
          .getAllByRole('columnheader')
          .map((th) => th.textContent),
      ).toEqual([
        // No Interpretation column: no Haem/Chem test has one.
        'Accession number',
        'Test',
        'Value',
        'Flags',
        'Received',
        'Released',
        'Status',
      ])
      const creatinine = rows.find((row) => row.textContent?.includes('Creatinine'))!
      const cells = within(creatinine).getAllByRole('cell')
      // Value with unit, right-aligned, rounded for display only.
      expect(cells[1]).toHaveTextContent('1.28 mg/dL')
      expect(cells[1]).toHaveClass('text-right')
      // Dates in Guyana time (UTC-4), 24-hour.
      expect(cells[3]).toHaveTextContent('18 Nov 2026, 09:05')
      expect(cells[4]).toHaveTextContent('18 Nov 2026, 14:32')
      expect(cells[5]).toHaveTextContent('Entered')
      // No flags: a dash, read as "None".
      expect(within(cells[2]!).getByText('None')).toHaveClass('sr-only')
      const glucose = rows.find((row) => row.textContent?.includes('Glucose'))!
      expect(within(glucose).getAllByRole('cell')[1]).toHaveTextContent('27.3 mmol/L')
      expect(within(glucose).getByText('High')).toHaveAttribute('data-variant', 'warning')
      expect(within(glucose).getByText('Critical high')).toHaveAttribute('data-variant', 'error')
      // The accession number heads the row and opens the result; the test tells
      // apart the links of one sample's several results.
      const link = within(within(glucose).getByRole('rowheader')).getByRole('link')
      expect(link).toHaveAccessibleName(`${accessionOf(1)}, Glucose`)
      // The name is one exact string (no stray space before the comma); the text stays the number.
      expect(link).toHaveAttribute('aria-label', `${accessionOf(1)}, Glucose`)
      expect(link.textContent).toBe(accessionOf(1))
      expect(link).not.toHaveAttribute('aria-current')
    })

    it.each([
      // As the dashboard's latest results: "in" a range, "on" a single day (S3.6).
      ['2026-11-01', '2026-11-18', 'Results received in 1 Nov – 18 Nov 2026, newest first.'],
      ['2026-11-18', '2026-11-18', 'Results received on 18 Nov 2026, newest first.'],
    ])('names the table by its period, %s to %s (S3.6)', async (from, to, caption) => {
      asUser('haemchem.entry', {
        results: [resultFixture({ id: idOf(1), receivedAt: '2026-11-18T13:05:00Z' })],
      })
      await openTable(`/d/haem-chem/results?range=custom&from=${from}&to=${to}`)
      const tableElement = await table()
      const name = tableElement.querySelector('caption > span[id]')!.textContent
      expect(asRead(name ?? '')).toBe(caption)
      expect(tableElement).toHaveAccessibleName(/^Results received (in|on) .*, newest first\.$/)
    })

    it('explains the Released and Status columns, under the caption and as each header’s description (S2.16)', async () => {
      const at = new Date(Date.now() - HOUR).toISOString()
      asUser('haemchem.entry', {
        results: [
          resultFixture({ id: idOf(1), receivedAt: at, enteredAt: at, releasedAt: at }),
          // Entered, with no release time.
          resultFixture({
            id: idOf(2),
            accessionNo: accessionOf(2),
            receivedAt: at,
            enteredAt: at,
            releasedAt: null,
          }),
        ],
      })
      await openTable('/d/haem-chem/results')
      const tableElement = await table()
      const released =
        'When the result was released. Not released: the result has not been released yet.'
      const status =
        'Entered: the result has been entered. In this version, entering a result also releases it, unless Released says Not released.'
      // A visible help line under the caption.
      const help = tableElement.querySelector('caption [data-slot="results-column-help"]')!
      expect(help).toBeVisible()
      expect(help).toHaveTextContent(`Released${released}Status${status}`)
      // The same text as each header's accessible description; Verified is not described.
      const header = (name: string) =>
        within(tableElement)
          .getAllByRole('columnheader')
          .find((th) => th.textContent === name)!
      expect(header('Released')).toHaveAccessibleDescription(released)
      expect(header('Status')).toHaveAccessibleDescription(status)
      expect(help).not.toHaveTextContent('Verified')
      // The table is still named by its caption alone.
      expect(tableElement).toHaveAccessibleName(/^Results received .*, newest first\.$/)
      // The row with no release time: Released says "Not released" in muted text, on one line,
      // never a dash or "None" (S2.16 browser review); status Entered.
      const unreleased = bodyRows(tableElement).find((row) =>
        row.textContent?.includes(accessionOf(2)),
      )!
      const cells = within(unreleased).getAllByRole('cell')
      expect(cells.at(-2)!.textContent).toBe('Not released')
      expect(within(cells.at(-2)!).getByText('Not released')).toHaveClass('text-muted')
      expect(cells.at(-2)).toHaveClass('whitespace-nowrap')
      expect(within(cells.at(-2)!).queryByText('None')).toBeNull()
      expect(cells.at(-1)).toHaveTextContent('Entered')
    })

    it('shows coded results in words, with the titre, OD or index value, also of a retired test (S2.15)', async () => {
      const at = new Date(Date.now() - HOUR).toISOString()
      const serology = { department: 'serology', resultType: 'qualitative' as const, unit: null }
      asUser('serology.head', {
        results: [
          resultFixture({
            ...serology,
            id: idOf(1),
            test: 'syphilis_rpr',
            testName: 'Syphilis RPR',
            interpretation: 'REACTIVE',
            valueNumeric: 8,
            flags: [],
            receivedAt: at,
          }),
          resultFixture({
            ...serology,
            id: idOf(2),
            accessionNo: accessionOf(2),
            test: 'dengue_ns1',
            testName: 'Dengue NS1 antigen',
            interpretation: 'POS',
            valueNumeric: 2.4,
            flags: [],
            receivedAt: at,
          }),
          resultFixture({
            ...serology,
            id: idOf(3),
            accessionNo: accessionOf(3),
            test: 'dengue_igm',
            testName: 'Dengue IgM ELISA',
            interpretation: 'POSITIVE',
            valueNumeric: 0.812,
            flags: [],
            receivedAt: at,
          }),
        ],
      })
      await openTable('/d/serology/results')
      const rows = bodyRows(await table())
      // No Flags column: Serology's tests are all coded, without reference ranges.
      expect(
        within(table_())
          .getAllByRole('columnheader')
          .map((th) => th.textContent),
      ).toEqual([
        'Accession number',
        'Test',
        'Value',
        'Interpretation',
        'Received',
        'Released',
        'Status',
      ])
      const rpr = rows.find((row) => row.textContent?.includes('Syphilis RPR'))!
      expect(within(rpr).getAllByRole('cell')[1]).toHaveTextContent('1:8')
      expect(within(rpr).getAllByRole('cell')[2]).toHaveTextContent('Reactive')
      // Dengue NS1 is retired (S2.15): its stored result still reads in words, from its form.
      const dengue = rows.find((row) => row.textContent?.includes('Dengue NS1'))!
      expect(within(dengue).getAllByRole('cell')[1]).toHaveTextContent('2.40 ratio')
      expect(within(dengue).getAllByRole('cell')[2]).toHaveTextContent('Positive')
      const igm = rows.find((row) => row.textContent?.includes('Dengue IgM'))!
      expect(within(igm).getAllByRole('cell')[1]).toHaveTextContent('0.812 OD')
      expect(within(igm).getAllByRole('cell')[2]).toHaveTextContent('Positive')
    })

    it('asks the API for the department’s last 30 days, newest first, 50 per page', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(3) })
      await openTable('/d/haem-chem/results')
      await table()
      const range = resolveTimeRange({ range: '30d' }, new Date())
      expect(listQueries(backend)).toEqual([
        {
          department: 'haem-chem',
          from: range.start,
          to: range.end,
          size: '50',
          sort: 'receivedAt,desc',
        },
      ])
      expect(summary()).toHaveTextContent('Showing 1 to 3 of 3 results.')
    })

    it('puts the unit in the header when one numeric test is shown, with bare numbers', async () => {
      asUser('haemchem.entry', { results: glucoseResults(2) })
      await openTable('/d/haem-chem/results?test=glucose')
      const tableElement = await table()
      expect(
        within(tableElement)
          .getAllByRole('columnheader')
          .map((th) => th.textContent),
      ).toEqual([
        'Accession number',
        'Test',
        'Value (mmol/L)',
        'Flags',
        'Received',
        'Released',
        'Status',
      ])
      const value = within(bodyRows(tableElement)[0]!).getAllByRole('cell')[1]!
      expect(value.textContent).toBe('5.0')
      expect(value).toHaveClass('text-right')
    })

    it('keeps the unit in each cell for a qualitative test', async () => {
      asUser('serology.head', {
        results: [
          resultFixture({
            id: idOf(1),
            department: 'serology',
            test: 'dengue_igm',
            testName: 'Dengue IgM ELISA',
            resultType: 'qualitative',
            unit: null,
            interpretation: 'NEGATIVE',
            valueNumeric: 0.15,
            flags: [],
            receivedAt: new Date(Date.now() - HOUR).toISOString(),
          }),
        ],
      })
      await openTable('/d/serology/results?test=dengue_igm')
      const tableElement = await table()
      expect(within(tableElement).getByRole('columnheader', { name: 'Value' })).toBeVisible()
      expect(within(bodyRows(tableElement)[0]!).getAllByRole('cell')[1]).toHaveTextContent(
        '0.150 OD',
      )
    })

    it('keeps the unit in each cell for a retired qualitative test too (S2.15)', async () => {
      asUser('serology.head', {
        results: [
          resultFixture({
            id: idOf(1),
            department: 'serology',
            test: 'dengue_ns1',
            testName: 'Dengue NS1 antigen',
            resultType: 'qualitative',
            unit: null,
            interpretation: 'POS',
            valueNumeric: 2.4,
            flags: [],
            receivedAt: new Date(Date.now() - HOUR).toISOString(),
          }),
        ],
      })
      await openTable('/d/serology/results?test=dengue_ns1')
      const tableElement = await table()
      expect(within(tableElement).getByRole('columnheader', { name: 'Value' })).toBeVisible()
      expect(within(bodyRows(tableElement)[0]!).getAllByRole('cell')[1]).toHaveTextContent(
        '2.40 ratio',
      )
    })

    it('keeps the entry actions for users who may enter', async () => {
      asUser('haemchem.entry', { results: glucoseResults(1) })
      await openTable('/d/haem-chem/results')
      const main = screen.getByRole('main')
      expect(within(main).getByRole('link', { name: 'Register sample' })).toBeVisible()
      expect(within(main).getByRole('link', { name: 'Enter result' })).toHaveClass('bg-primary')
    })

    it('puts the department and every filter in the query key', async () => {
      asUser('haemchem.entry', { results: glucoseResults(2) })
      const { queryClient } = await openTable(
        `/d/haem-chem/results?test=glucose&status=entered&range=7d&cursor=${BEFORE_ALL}&row=51&size=25`,
      )
      await table()
      const keys = queryClient
        .getQueryCache()
        .getAll()
        .map((query) => query.queryKey)
        .filter((key) => key.includes('list'))
      const range = resolveTimeRange({ range: '7d' }, new Date())
      expect(keys).toContainEqual([
        'departments',
        'haem-chem',
        'results',
        'list',
        {
          department: 'haem-chem',
          test: 'glucose',
          status: 'ENTERED',
          from: range.start,
          to: range.end,
          cursor: BEFORE_ALL,
          size: 25,
          sort: 'receivedAt,desc',
        },
      ])
      // The display-only row is in no query key.
      for (const key of keys) {
        for (const part of key) {
          if (typeof part === 'object' && part !== null) expect(part).not.toHaveProperty('row')
        }
      }
    })
  })

  describe('filters in the URL', () => {
    it('filters by test: URL, API query and table, back on page 1', async () => {
      const backend = asUser('haemchem.entry', {
        results: [
          ...glucoseResults(60),
          resultFixture({
            id: idOf(900),
            accessionNo: accessionOf(900),
            test: 'wbc',
            testName: 'White blood cell count',
            unit: '×10⁹/L',
            valueNumeric: 6.2,
            flags: [],
            receivedAt: new Date(Date.now() - 2 * HOUR).toISOString(),
          }),
        ],
      })
      const { router, user } = await openTable(
        `/d/haem-chem/results?cursor=${cursorAfter(50)}&row=51`,
      )
      await table()
      const select = screen.getByRole('combobox', { name: 'Test' })
      expect(
        within(select)
          .getAllByRole('option')
          .map((option) => option.textContent),
      ).toEqual([
        'All tests',
        'Haemoglobin (g/dL)',
        'White blood cell count (×10⁹/L)',
        'Glucose (mmol/L)',
        'Creatinine (mg/dL)',
      ])
      await user.selectOptions(select, 'wbc')
      await waitFor(() => expect(router.state.location.search).toEqual({ test: 'wbc' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 1 of 1 result.'))
      expect(listQueries(backend).at(-1)).toMatchObject({ test: 'wbc' })
      // Back on the first page: neither a cursor nor a page number is sent.
      expect(listQueries(backend).at(-1)).not.toHaveProperty('cursor')
      expect(listQueries(backend).at(-1)).not.toHaveProperty('page')
      expect(bodyRows(table_())).toHaveLength(1)
    })

    it('filters by status, offering only the statuses the MVP uses (S2.16: no Verified, D8)', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(2) })
      const { router, user } = await openTable('/d/haem-chem/results')
      await table()
      const select = screen.getByRole('combobox', { name: 'Status' })
      expect(
        within(select)
          .getAllByRole('option')
          .map((option) => option.textContent),
      ).toEqual(['All statuses', 'Entered'])
      await user.selectOptions(select, 'entered')
      await waitFor(() => expect(router.state.location.search).toEqual({ status: 'entered' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 2 of 2 results.'))
      expect(listQueries(backend).at(-1)).toMatchObject({ status: 'ENTERED' })
    })

    it('treats an old address asking for Verified as all statuses (S2.16)', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(2) })
      await openTable('/d/haem-chem/results?status=verified')
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 2 of 2 results.'))
      expect(screen.getByRole('combobox', { name: 'Status' })).toHaveValue('')
      expect(listQueries(backend).every((query) => !('status' in query))).toBe(true)
    })

    it('filters by date range with the presets', async () => {
      const backend = asUser('haemchem.entry', {
        results: [
          ...glucoseResults(1),
          resultFixture({
            id: idOf(500),
            accessionNo: accessionOf(500),
            flags: [],
            receivedAt: new Date(Date.now() - 50 * 24 * HOUR).toISOString(),
          }),
        ],
      })
      const { router, user } = await openTable('/d/haem-chem/results')
      await waitFor(() => expect(summary()).toHaveTextContent('of 1 result.'))
      await user.click(screen.getByRole('button', { name: '90 days' }))
      await waitFor(() => expect(router.state.location.search).toEqual({ range: '90d' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 2 of 2 results.'))
      const range = resolveTimeRange({ range: '90d' }, new Date())
      expect(listQueries(backend).at(-1)).toMatchObject({ from: range.start, to: range.end })
      expect(screen.getByText(asRead(range.label))).toBeVisible()
    })

    it('filters by this quarter and this year, kept in the URL by name (S2.15)', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(1) })
      const { router, user } = await openTable('/d/haem-chem/results')
      await table()
      await user.click(screen.getByRole('button', { name: 'This quarter' }))
      await waitFor(() => expect(router.state.location.search).toEqual({ range: 'quarter' }))
      const quarter = resolveTimeRange({ range: 'quarter' }, new Date())
      expect(quarter.from).toBe('2026-10-01')
      await waitFor(() =>
        expect(listQueries(backend).at(-1)).toMatchObject({
          from: quarter.start,
          to: quarter.end,
        }),
      )
      await user.click(screen.getByRole('button', { name: 'This year' }))
      await waitFor(() => expect(router.state.location.search).toEqual({ range: 'year' }))
      const year = resolveTimeRange({ range: 'year' }, new Date())
      expect(year.start).toBe('2026-01-01T04:00:00.000Z')
      await waitFor(() =>
        expect(listQueries(backend).at(-1)).toMatchObject({ from: year.start, to: year.end }),
      )
    })

    it('applies a URL with every setting, and falls back safely on unusable values', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(3) })
      await openTable(
        '/d/haem-chem/results?test=Glucose%3B&status=gone&sort=sideways&page=0&cursor=not%20a%20cursor&row=0&size=7&range=12d',
      )
      await table()
      expect(listQueries(backend)[0]).toEqual(
        expect.objectContaining({ size: '50', sort: 'receivedAt,desc' }),
      )
      expect(listQueries(backend)[0]).not.toHaveProperty('page')
      expect(listQueries(backend)[0]).not.toHaveProperty('cursor')
      expect(listQueries(backend)[0]).not.toHaveProperty('test')
      expect(listQueries(backend)[0]).not.toHaveProperty('status')
      expect(screen.getByRole('combobox', { name: 'Test' })).toHaveValue('')
      expect(screen.getByRole('button', { name: '30 days' })).toHaveAttribute(
        'aria-pressed',
        'true',
      )
    })

    it('offers only the tests in use; an old address naming a retired test still lists its results (S2.15)', async () => {
      const at = new Date(Date.now() - HOUR).toISOString()
      const serology = { department: 'serology', resultType: 'qualitative' as const, unit: null }
      const backend = asUser('serology.head', {
        results: [
          resultFixture({
            ...serology,
            id: idOf(1),
            test: 'dengue_ns1',
            testName: 'Dengue NS1 antigen',
            interpretation: 'NEG',
            valueNumeric: 0.4,
            flags: [],
            receivedAt: at,
          }),
          resultFixture({
            ...serology,
            id: idOf(2),
            accessionNo: accessionOf(2),
            test: 'hiv_rapid',
            testName: 'HIV rapid test',
            interpretation: 'NEGATIVE',
            valueNumeric: null,
            flags: [],
            receivedAt: at,
          }),
        ],
      })
      const { router, user } = await openTable('/d/serology/results?test=dengue_ns1')
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 1 of 1 result.'))
      expect(listQueries(backend)).toHaveLength(1)
      expect(listQueries(backend)[0]).toMatchObject({ department: 'serology', test: 'dengue_ns1' })
      const row = bodyRows(table_())[0]!
      expect(row).toHaveTextContent('Dengue NS1 antigen')
      expect(within(row).getAllByRole('cell')[2]).toHaveTextContent('Negative')
      const select = screen.getByRole('combobox', { name: 'Test' })
      expect(select).toHaveValue('dengue_ns1')
      // The retired test is listed only while the address names it, and says it is no longer offered.
      const options = () =>
        within(select)
          .getAllByRole('option')
          .map((option) => option.textContent)
      expect(options()).toEqual([
        'All tests',
        'Dengue IgM ELISA',
        'HIV Ag/Ab ELISA',
        'HIV rapid test',
        'Syphilis RPR',
        'Dengue NS1 antigen (no longer offered)',
      ])
      await user.selectOptions(select, '')
      await waitFor(() => expect(router.state.location.search).toEqual({}))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 2 of 2 results.'))
      expect(options()).toEqual([
        'All tests',
        'Dengue IgM ELISA',
        'HIV Ag/Ab ELISA',
        'HIV rapid test',
        'Syphilis RPR',
      ])
    })

    it('shows all tests for a test that is not one of the department’s, says so and drops it from the address', async () => {
      const backend = asUser('serology.entry', { results: [] })
      const { router, user } = await openTable('/d/serology/results?test=glucose&range=7d')
      await screen.findByText('No results in Serology yet.')
      // The list, then the "any results at all?" check: neither names the unknown test.
      expect(listQueries(backend).length).toBeGreaterThan(0)
      for (const query of listQueries(backend)) expect(query).not.toHaveProperty('test')
      expect(screen.getByRole('combobox', { name: 'Test' })).toHaveValue('')
      // Only the API's 404 for that test's form says the department never had it (S2.15b).
      expect(screen.getByText('No test with that code. Showing all tests.')).toBeVisible()
      await waitFor(() => expect(router.state.location.search).toEqual({ range: '7d' }))
      // Back does not return to the unusable address.
      expect(router.history.length).toBe(1)
      // The note goes once the user changes a setting.
      await user.click(screen.getByRole('button', { name: '30 days' }))
      await waitFor(() => expect(router.state.location.search).toEqual({}))
      expect(screen.queryByText('No test with that code. Showing all tests.')).toBeNull()
    })

    it('a failed lookup of a test in the address is an error with a retry, never every test’s rows (Codex S2.15b round 1)', async () => {
      const at = new Date(Date.now() - HOUR).toISOString()
      const serology = { department: 'serology', resultType: 'qualitative' as const, unit: null }
      const backend = asUser('serology.head', {
        results: [
          resultFixture({
            ...serology,
            id: idOf(1),
            test: 'dengue_ns1',
            testName: 'Dengue NS1 antigen',
            interpretation: 'NEG',
            valueNumeric: 0.4,
            flags: [],
            receivedAt: at,
          }),
          resultFixture({
            ...serology,
            id: idOf(2),
            accessionNo: accessionOf(2),
            test: 'hiv_rapid',
            testName: 'HIV rapid test',
            interpretation: 'NEGATIVE',
            valueNumeric: null,
            flags: [],
            receivedAt: at,
          }),
        ],
      })
      // The retired test's lookup, and its one automatic retry, are lost on the network.
      let failing = true
      const original = backend.fetch.getMockImplementation()!
      backend.fetch.mockImplementation(async (input: RequestInfo | URL) => {
        const request = input instanceof Request ? input : new Request(input)
        const url = new URL(request.url)
        if (
          failing &&
          url.pathname.endsWith('/form-schema') &&
          url.searchParams.get('test') === 'dengue_ns1'
        ) {
          throw new TypeError('Failed to fetch')
        }
        return original(input)
      })
      const { router, user } = await openTable('/d/serology/results?test=dengue_ns1')
      const alert = await screen.findByRole('alert', {}, { timeout: 5_000 })
      expect(alert).toHaveTextContent('Results could not be loaded.')
      // No results asked for, none shown, the address keeps the test and no note claims it is unknown.
      expect(listQueries(backend)).toEqual([])
      expect(screen.queryByRole('table')).toBeNull()
      expect(router.state.location.search).toEqual({ test: 'dengue_ns1' })
      expect(screen.queryByText(/No test with that code/)).toBeNull()

      failing = false
      await user.click(screen.getByRole('button', { name: 'Try again' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 1 of 1 result.'))
      expect(listQueries(backend)).toHaveLength(1)
      expect(listQueries(backend)[0]).toMatchObject({ test: 'dengue_ns1' })
      expect(bodyRows(table_())[0]).toHaveTextContent('Dengue NS1 antigen')
      expect(screen.getByRole('combobox', { name: 'Test' })).toHaveValue('dengue_ns1')
    }, 15_000)

    it('shows no rows while the test in the address is being looked up, not the cached rows of every test (Codex S2.15b round 2)', async () => {
      const at = new Date(Date.now() - HOUR).toISOString()
      const serology = { department: 'serology', resultType: 'qualitative' as const, unit: null }
      const backend = asUser('serology.head', {
        // Rows of tests in use only, so the retired test's form is first asked for by the lookup.
        results: [
          resultFixture({
            ...serology,
            id: idOf(1),
            test: 'syphilis_rpr',
            testName: 'Syphilis RPR',
            interpretation: 'NON_REACTIVE',
            valueNumeric: null,
            flags: [],
            receivedAt: at,
          }),
          resultFixture({
            ...serology,
            id: idOf(2),
            accessionNo: accessionOf(2),
            test: 'hiv_rapid',
            testName: 'HIV rapid test',
            interpretation: 'NEGATIVE',
            valueNumeric: null,
            flags: [],
            receivedAt: at,
          }),
        ],
      })
      // The retired test's lookup is held until released.
      let release: (() => void) | undefined
      const original = backend.fetch.getMockImplementation()!
      backend.fetch.mockImplementation(async (input: RequestInfo | URL) => {
        const request = input instanceof Request ? input : new Request(input)
        const url = new URL(request.url)
        if (
          url.pathname.endsWith('/form-schema') &&
          url.searchParams.get('test') === 'dengue_ns1' &&
          !release
        ) {
          await new Promise<void>((resolve) => {
            release = resolve
          })
        }
        return original(input)
      })
      // Every test's rows first: they are in the cache under the unfiltered key.
      const { router } = await openTable('/d/serology/results')
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 2 of 2 results.'))
      expect(listQueries(backend)).toHaveLength(1)

      await router.navigate({ href: '/d/serology/results?test=dengue_ns1' })
      await waitFor(() => expect(release).toBeDefined())
      // While the lookup is pending: loading, no rows, no row count, nothing new asked for.
      expect(screen.getByText('Loading results…')).toBeVisible()
      expect(screen.queryByRole('table')).toBeNull()
      expect(screen.queryByText(/^Showing /)).toBeNull()
      expect(listQueries(backend)).toHaveLength(1)

      release!()
      // Then only that test's results: none in these 30 days.
      expect(await screen.findByText('No results match these filters.')).toBeVisible()
      expect(listQueries(backend)[1]).toMatchObject({ test: 'dengue_ns1' })
      expect(screen.queryByRole('table')).toBeNull()
    })

    it('a 5xx on the lookup is an error too, not an unknown test', async () => {
      const backend = asUser('serology.head', { results: [] })
      let failing = true
      const original = backend.fetch.getMockImplementation()!
      backend.fetch.mockImplementation(async (input: RequestInfo | URL) => {
        const request = input instanceof Request ? input : new Request(input)
        const url = new URL(request.url)
        if (
          failing &&
          url.pathname.endsWith('/form-schema') &&
          url.searchParams.get('test') === 'dengue_ns1'
        ) {
          return new Response(JSON.stringify({ status: 503, title: 'Service Unavailable' }), {
            status: 503,
            headers: { 'Content-Type': 'application/problem+json' },
          })
        }
        return original(input)
      })
      const { router } = await openTable('/d/serology/results?test=dengue_ns1')
      expect(await screen.findByRole('alert', {}, { timeout: 5_000 })).toHaveTextContent(
        'Results could not be loaded.',
      )
      expect(listQueries(backend)).toEqual([])
      expect(router.state.location.search).toEqual({ test: 'dengue_ns1' })
      failing = false
    }, 15_000)

    it('follows back and forward', async () => {
      asUser('haemchem.entry', { results: glucoseResults(2) })
      const { router, user } = await openTable('/d/haem-chem/results')
      await table()
      await user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), 'glucose')
      await waitFor(() => expect(router.state.location.search).toEqual({ test: 'glucose' }))
      router.history.back()
      await waitFor(() => expect(screen.getByRole('combobox', { name: 'Test' })).toHaveValue(''))
    })
  })

  describe('sorting', () => {
    it('sorts by received time, newest first by default, with aria-sort', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(3) })
      const { router, user } = await openTable('/d/haem-chem/results')
      const tableElement = await table()
      const header = within(tableElement).getByRole('columnheader', { name: /Received/ })
      expect(header).toHaveAttribute('aria-sort', 'descending')
      expect(bodyRows(tableElement)[0]).toHaveTextContent(accessionOf(1))
      // Only the received column is sortable: the API sorts by received time only.
      expect(within(tableElement).getAllByRole('button')).toHaveLength(1)

      await user.click(within(header).getByRole('button', { name: 'Received' }))
      await waitFor(() => expect(router.state.location.search).toEqual({ sort: 'received-asc' }))
      await waitFor(() => expect(bodyRows(table_())[0]).toHaveTextContent(accessionOf(3)))
      expect(within(table_()).getByRole('columnheader', { name: /Received/ })).toHaveAttribute(
        'aria-sort',
        'ascending',
      )
      expect(listQueries(backend).at(-1)).toMatchObject({ sort: 'receivedAt,asc' })
    })
  })

  describe('pagination', () => {
    it('pages through the results by cursor, with the row count of each page', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(120) })
      const { router, user } = await openTable('/d/haem-chem/results')
      await table()
      expect(summary()).toHaveTextContent('Showing 1 to 50 of 120 results.')
      // Nowhere to go back to: an unavailable step (Amendment 10: the link role, disabled).
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'Previous page' }))
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'First page' }))
      expect(pagerLine()).toHaveTextContent('1 to 50 of 120')

      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() =>
        expect(router.state.location.search).toEqual({ cursor: cursorAfter(50), row: 51 }),
      )
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 120 results.'))
      // The page is the cursor alone: no page number, and the row never leaves the browser.
      expect(listQueries(backend).at(-1)).toEqual(
        expect.objectContaining({ cursor: cursorAfter(50), size: '50' }),
      )
      expect(listQueries(backend).at(-1)).not.toHaveProperty('page')
      expect(listQueries(backend).at(-1)).not.toHaveProperty('row')
      // Focus moves to the row count above the new rows.
      await waitFor(() => expect(summary()).toHaveFocus())

      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 101 to 120 of 120 results.'))
      expect(router.state.location.search).toEqual({ cursor: cursorAfter(100), row: 101 })
      expect(bodyRows(table_())).toHaveLength(20)
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'Next page' }))
      expect(pagerLine()).toHaveTextContent('101 to 120 of 120')
      // Focus moves again: a cursor page reports page 0 like the one before, so the page is told by its cursor.
      screen.getByRole('combobox', { name: 'Test' }).focus()
      await user.click(within(pager()).getByRole('link', { name: 'Previous page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 120 results.'))
      await waitFor(() => expect(summary()).toHaveFocus())
      expect(router.state.location.search).toEqual({
        cursor: expect.any(String),
        row: 51,
      })
    })

    it('shows each row once over the pages, forward and back', async () => {
      asUser('haemchem.entry', { results: glucoseResults(120) })
      const { user } = await openTable('/d/haem-chem/results?size=25')
      await table()
      const accessionsShown = () =>
        bodyRows(table_()).map((row) => within(row).getByRole('rowheader').textContent)
      const seen: string[] = [...(accessionsShown() as string[])]
      for (const expected of ['26 to 50', '51 to 75', '76 to 100', '101 to 120']) {
        await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
        await waitFor(() => expect(summary()).toHaveTextContent(`Showing ${expected} of 120`))
        seen.push(...(accessionsShown() as string[]))
      }
      expect(seen).toHaveLength(120)
      expect(new Set(seen).size).toBe(120)
      expect(seen).toEqual(Array.from({ length: 120 }, (_, index) => accessionOf(index + 1)))
      // And back: the same pages in reverse, with their positions.
      for (const expected of ['76 to 100', '51 to 75', '26 to 50', '1 to 25']) {
        await user.click(within(pager()).getByRole('link', { name: 'Previous page' }))
        await waitFor(() => expect(summary()).toHaveTextContent(`Showing ${expected} of 120`))
      }
      expect(accessionsShown()).toEqual(
        Array.from({ length: 25 }, (_, index) => accessionOf(index + 1)),
      )
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'Previous page' }))
    })

    it('never marks a page link as the current page', async () => {
      asUser('haemchem.entry', { results: glucoseResults(120) })
      const { user } = await openTable('/d/haem-chem/results')
      await table()
      const pageLinks = () => within(pager()).queryAllByRole('link')
      for (const step of ['Next page', 'Next page'] as const) {
        expect(pageLinks().filter((link) => link.hasAttribute('aria-current'))).toEqual([])
        await user.click(within(pager()).getByRole('link', { name: step }))
        await waitFor(() => expect(summary()).not.toHaveTextContent('Updating'))
      }
      // The last page: First page and Previous page lead somewhere; Next page is unavailable.
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 101 to 120'))
      expect(
        pageLinks()
          .filter((link) => link.tagName === 'A')
          .map((link) => link.textContent),
      ).toEqual(['First page', 'Previous page'])
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'Next page' }))
      expect(pageLinks().filter((link) => link.hasAttribute('aria-current'))).toEqual([])
      // Nothing in the page body claims to be the current page.
      const main = screen.getByRole('main')
      expect(main.querySelectorAll('[aria-current]')).toHaveLength(0)
    })

    it('keeps the summary of the rows on screen while the next page loads, then changes it once', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(120) })
      const { user } = await openTable('/d/haem-chem/results')
      await table()
      const line = summary()
      const texts: string[] = [line.textContent ?? '']
      const observer = new MutationObserver(() => {
        if (texts.at(-1) !== line.textContent) texts.push(line.textContent ?? '')
      })
      observer.observe(line, { childList: true, subtree: true, characterData: true })

      backend.network.results.push('hold')
      const pagerTexts = watchPagerLine()
      const next = within(pager()).getByRole('link', { name: 'Next page' })
      await user.click(next)
      // The old rows stay, under the old summary and "Updating…": no new position is announced yet.
      await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
      expect(summary()).toHaveTextContent('Showing 1 to 50 of 120 results. Updating…')
      expect(bodyRows(table_())[0]).toHaveTextContent(accessionOf(1))
      // Focus stays where it was until the new page is on screen (M1-U6 review round 1).
      expect(next).toHaveFocus()
      expect(summary()).not.toHaveFocus()
      // The pager's short line keeps the old position with "Updating…"; the list is busy.
      expect(pagerLine()).toHaveTextContent(/^1 to 50 of 120 Updating…$/)
      expect(summary().closest('[aria-busy]')).toHaveAttribute('aria-busy', 'true')
      // The pager belongs to the rows on screen, and while the next page is pending its Next page
      // is the same anchor, temporarily unavailable, with no address (M1-U6 Codex round 3).
      expect(within(pager()).getByRole('link', { name: 'Next page' })).toBe(next)
      expectPendingLink(next)
      await waitFor(() => {
        backend.release()
        expect(summary()).toHaveTextContent('Showing 51 to 100 of 120 results.')
      })
      observer.disconnect()
      expect(summary()).not.toHaveTextContent('Updating')
      expect(texts).toEqual([
        'Showing 1 to 50 of 120 results.',
        'Showing 1 to 50 of 120 results. Updating…',
        'Showing 51 to 100 of 120 results.',
      ])
      // The short line changed once too: old position, "Updating…", new position (Amendment 10).
      pagerTexts.stop()
      expect(pagerTexts.texts).toEqual([
        '1 to 50 of 120',
        '1 to 50 of 120 Updating…',
        '51 to 100 of 120',
      ])
      // The short line changed with it; the list is no longer busy.
      expect(pagerLine()).toHaveTextContent(/^51 to 100 of 120$/)
      expect(summary().closest('[aria-busy]')).toBeNull()
      // Then focus moves to the row count above the new rows.
      await waitFor(() => expect(summary()).toHaveFocus())
      expect(pagerLine()).not.toHaveFocus()
    })

    it('a page served from the cache is a new page too: the summary changes at once and focus moves', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(120) })
      const { router, user } = await openTable('/d/haem-chem/results')
      await table()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 120 results.'))
      router.history.back()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 120 results.'))
      const sent = listQueries(backend).length

      // The second page again, from the cache: no request, no "Updating…", focus on the row count.
      screen.getByRole('combobox', { name: 'Test' }).focus()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 120 results.'))
      expect(summary()).not.toHaveTextContent('Updating')
      // The pager's short line changed at once too, without "Updating…" (Amendment 10).
      expect(pagerLine()).toHaveTextContent(/^51 to 100 of 120$/)
      await waitFor(() => expect(summary()).toHaveFocus())
      expect(listQueries(backend)).toHaveLength(sent)
    })

    it('Back and Forward walk the pages visited, each with its summary', async () => {
      asUser('haemchem.entry', { results: glucoseResults(120) })
      const { router, user } = await openTable('/d/haem-chem/results')
      await table()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100'))
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 101 to 120'))

      router.history.back()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 120 results.'))
      expect(router.state.location.search).toEqual({ cursor: cursorAfter(50), row: 51 })
      router.history.back()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 120 results.'))
      expect(router.state.location.search).toEqual({})
      router.history.forward()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 120 results.'))
      router.history.forward()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 101 to 120 of 120 results.'))
      expect(router.state.location.search).toEqual({ cursor: cursorAfter(100), row: 101 })
    })

    it('the row cannot affect data: any row, or none, gives the same request, the same rows and no redirect', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(120) })
      const cursor = cursorAfter(50)
      const { router } = await openTable(`/d/haem-chem/results?cursor=${cursor}&row=51`)
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 120 results.'))
      const rows = () => bodyRows(table_()).map((row) => row.textContent)
      const first = rows()
      expect(first[0]).toContain(accessionOf(51))

      for (const [row, text] of [
        // Another row that fits the answer: shown as given (an estimate, never corrected).
        ['7', 'Showing 7 to 56 of 120 results.'],
        // Rows that cannot be right for this answer, or none: the position-less line.
        ['500', 'Showing 50 of 120 results.'],
        ['72', 'Showing 50 of 120 results.'],
        [null, 'Showing 50 of 120 results.'],
      ] as const) {
        const href = `/d/haem-chem/results?cursor=${cursor}${row === null ? '' : `&row=${row}`}`
        await router.navigate({ href })
        await waitFor(() => expect(summary()).toHaveTextContent(text))
        expect(rows()).toEqual(first)
        // No redirect: the address keeps what was asked for.
        expect(router.state.location.search).toEqual(
          row === null ? { cursor } : { cursor, row: Number(row) },
        )
      }
      // One request in all: the same parameters and query key for every row.
      expect(listQueries(backend)).toHaveLength(1)
      expect(listQueries(backend)[0]).toEqual(expect.objectContaining({ cursor }))
    })

    it('"First page": unavailable on the first page; from page 3 it leads to the first page with the filters kept, focus on the count line; Back and Forward walk it (Amendment 10)', async () => {
      asUser('haemchem.entry', { results: glucoseResults(120) })
      const { router, user } = await openTable('/d/haem-chem/results?test=glucose')
      await table()
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'First page' }))
      for (const text of ['Showing 51 to 100 of 120', 'Showing 101 to 120 of 120']) {
        await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
        await waitFor(() => expect(summary()).toHaveTextContent(text))
      }
      const third = router.state.location.href
      const thirdRows = bodyRows(table_()).map((row) => row.textContent)
      expect(pagerLine()).toHaveTextContent('101 to 120 of 120')

      const first = within(pager()).getByRole('link', { name: 'First page' })
      expectAvailableStep(first)
      await user.click(first)
      // The first page: no cursor and no row; the filter kept.
      await waitFor(() => expect(router.state.location.search).toEqual({ test: 'glucose' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 120 results.'))
      await waitFor(() => expect(summary()).toHaveFocus())
      expect(pagerLine()).toHaveTextContent('1 to 50 of 120')
      expect(bodyRows(table_())[0]).toHaveTextContent(accessionOf(1))

      router.history.back()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 101 to 120 of 120 results.'))
      expect(router.state.location.href).toBe(third)
      expect(bodyRows(table_()).map((row) => row.textContent)).toEqual(thirdRows)
      expect(pagerLine()).toHaveTextContent('101 to 120 of 120')
      router.history.forward()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 120 results.'))
      expect(router.state.location.search).toEqual({ test: 'glucose' })
      expect(pagerLine()).toHaveTextContent('1 to 50 of 120')
    })

    it('the pager’s short line: known, unknown, and none without rows (Amendment 10)', async () => {
      asUser('haemchem.entry', { results: glucoseResults(120) })
      const cursor = cursorAfter(50)
      const { router } = await openTable(`/d/haem-chem/results?cursor=${cursor}&row=51`)
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 120'))
      expect(pagerLine()).toHaveTextContent(/^51 to 100 of 120$/)
      // Not a live region, never focused.
      expect(pagerLine()!.closest('[role="status"], [role="alert"], [aria-live]')).toBeNull()
      expect(pagerLine()).not.toHaveFocus()
      await router.navigate({ href: `/d/haem-chem/results?cursor=${cursor}` })
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 50 of 120 results.'))
      expect(pagerLine()).toHaveTextContent(/^50 shown of 120$/)
      await router.navigate({ href: `/d/haem-chem/results?cursor=${cursorAfter(120)}&row=121` })
      expect(
        await screen.findByRole('heading', { level: 2, name: 'No more records.' }),
      ).toBeVisible()
      expect(pagerLine()).toBeNull()
    })

    it('the drift: a row added at the top while page 2 is open withdraws the positions it would contradict; the URLs stay as the steps wrote them (Amendment 10)', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(120) })
      const { router, user } = await openTable('/d/haem-chem/results')
      await table()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 120 results.'))

      // A newer result arrives: it is the newest row of the list.
      backend.results.push(
        resultFixture({
          id: idOf(999),
          accessionNo: accessionOf(999),
          flags: [],
          receivedAt: new Date(Date.now() - HOUR / 2).toISOString(),
        }),
      )
      await user.click(within(pager()).getByRole('link', { name: 'Previous page' }))
      // The page before has a page before it: row 1 cannot be right, so no positions.
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 50 of 121 results.'))
      expect(pagerLine()).toHaveTextContent(/^50 shown of 121$/)
      // The URL is what the step wrote (row 1), not rewritten by the withdrawal.
      expect(router.state.location.search).toMatchObject({ row: 1 })
      expectAvailableStep(within(pager()).getByRole('link', { name: 'Previous page' }))
      expectAvailableStep(within(pager()).getByRole('link', { name: 'First page' }))

      await user.click(within(pager()).getByRole('link', { name: 'Previous page' }))
      // The short first page: the new row alone, no positions, nowhere back.
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 of 121 results.'))
      expect(bodyRows(table_())).toHaveLength(1)
      expect(pagerLine()).toHaveTextContent(/^1 shown of 121$/)
      // From an unknown position the step wrote no row.
      expect(router.state.location.search).toEqual({ cursor: expect.any(String) })
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'Previous page' }))
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'First page' }))
    })

    describe('focus after "Go to the first page" (Amendment 10, Change 5)', () => {
      it('a first page with rows, delayed: "No more records." stays with its link focused and unavailable, then the count line (Amendment 12)', async () => {
        const backend = asUser('haemchem.entry', { results: glucoseResults(60) })
        const { router, user } = await openTable(
          `/d/haem-chem/results?cursor=${cursorAfter(60)}&row=61`,
        )
        await screen.findByRole('heading', { level: 2, name: 'No more records.' })
        backend.network.results.push('hold')
        const link = screen.getByRole('link', { name: 'Go to the first page' })
        await user.click(link)
        await waitFor(() => expect(router.state.location.search).toEqual({}))
        // Until the first page answers: the same link, focused, unavailable; the old state kept.
        await expectHeldLink(link, user, () => listQueries(backend).length, router)
        expect(screen.getByRole('heading', { level: 2, name: 'No more records.' })).toBeVisible()
        expect(document.querySelector('[data-slot="empty-state-updating"]')).toHaveTextContent(
          'Updating…',
        )
        expect(screen.queryByText('Loading results…')).toBeNull()
        expect(liveTexts().filter((text) => /Loading|Showing/.test(text))).toEqual([])
        await waitFor(() => {
          backend.release()
          expect(summary()).toHaveTextContent('Showing 1 to 50 of 60 results.')
        })
        await waitFor(() => expect(summary()).toHaveFocus())
        expect(document.activeElement).not.toBe(document.body)
      })

      it('a first page with rows, from the cache: the count line at once', async () => {
        const backend = asUser('haemchem.entry', { results: glucoseResults(60) })
        const { router, user } = await openTable('/d/haem-chem/results')
        await table()
        await router.navigate({ href: `/d/haem-chem/results?cursor=${cursorAfter(60)}&row=61` })
        await screen.findByRole('heading', { level: 2, name: 'No more records.' })
        const sent = listQueries(backend).length
        await user.click(screen.getByRole('link', { name: 'Go to the first page' }))
        await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 60 results.'))
        await waitFor(() => expect(summary()).toHaveFocus())
        expect(document.activeElement).not.toBe(document.body)
        expect(listQueries(backend)).toHaveLength(sent)
      })

      it('a first page with no rows (the filters now match nothing), delayed: the empty state’s heading', async () => {
        const backend = asUser('haemchem.entry', { results: glucoseResults(60) })
        const { router, user } = await openTable(
          `/d/haem-chem/results?test=wbc&cursor=${cursorAfter(5)}&row=51`,
        )
        await screen.findByRole('heading', { level: 2, name: 'No more records.' })
        // The first page and then the department-wide check are both held.
        backend.network.results.push('hold', 'hold')
        const link = screen.getByRole('link', { name: 'Go to the first page' })
        await user.click(link)
        await waitFor(() => expect(router.state.location.search).toEqual({ test: 'wbc' }))
        const held = () => {
          expect(document.activeElement).toBe(link)
          expectPendingLink(link)
          expect(screen.getByRole('heading', { level: 2, name: 'No more records.' })).toBeVisible()
          expect(screen.queryByText('Loading results…')).toBeNull()
          expect(screen.queryByText('No results match these filters.')).toBeNull()
        }
        await expectHeldLink(link, user, () => listQueries(backend).length, router)
        held()
        // The first page answers empty; the department-wide check is still on its way.
        backend.release()
        await waitFor(() =>
          expect(listQueries(backend).filter((query) => query.size === '1')).toHaveLength(1),
        )
        held()
        backend.release()
        const heading = await screen.findByRole('heading', {
          level: 2,
          name: 'No results match these filters.',
        })
        expect(heading).toHaveAttribute('tabindex', '-1')
        await waitFor(() => expect(heading).toHaveFocus())
        expect(document.activeElement).not.toBe(document.body)
      })

      it('a first page with no rows, from the cache: the empty state’s heading', async () => {
        asUser('haemchem.entry', { results: glucoseResults(60) })
        const { router, user } = await openTable('/d/haem-chem/results?test=wbc')
        await screen.findByRole('heading', { level: 2, name: 'No results match these filters.' })
        await router.navigate({
          href: `/d/haem-chem/results?test=wbc&cursor=${cursorAfter(5)}&row=51`,
        })
        await screen.findByRole('heading', { level: 2, name: 'No more records.' })
        await user.click(screen.getByRole('link', { name: 'Go to the first page' }))
        const heading = await screen.findByRole('heading', {
          level: 2,
          name: 'No results match these filters.',
        })
        await waitFor(() => expect(heading).toHaveFocus())
        expect(document.activeElement).not.toBe(document.body)
      })
    })

    it('a modified click on Next leaves no focus request behind: pages 1 and 2, Back, Ctrl-click Next, a filter, Forward: focus stays on the filter (M1-U6 Codex round 3)', async () => {
      asUser('haemchem.entry', { results: glucoseResults(120) })
      const { router, user } = await openTable('/d/haem-chem/results')
      await table()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 120 results.'))
      router.history.back()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 120 results.'))
      // A Ctrl-click opens the page elsewhere: this tab stays where it is.
      await user.keyboard('{Control>}')
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await user.keyboard('{/Control}')
      expect(router.state.location.search).toEqual({})
      const filter = screen.getByRole('combobox', { name: 'Test' })
      filter.focus()
      router.history.forward()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 120 results.'))
      await new Promise((resolve) => setTimeout(resolve, 50))
      expect(filter).toHaveFocus()
      expect(summary()).not.toHaveFocus()
    })

    it('no paging control is marked as the current page, settled or while a middle page’s request is held (M1-U6 Codex round 3)', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(120) })
      const { user } = await openTable(`/d/haem-chem/results?cursor=${cursorAfter(50)}&row=51`)
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 120 results.'))
      expectNoCurrentPage()
      backend.network.results.push('hold')
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
      // First, Previous and Next all pending: none of them claims the address being loaded.
      const steps = within(pager()).getAllByRole('link')
      expect(steps.map((step) => step.textContent)).toEqual([
        'First page',
        'Previous page',
        'Next page',
      ])
      for (const step of steps) expect(step).not.toHaveAttribute('aria-current')
      expectNoCurrentPage()
      await waitFor(() => {
        backend.release()
        expect(summary()).toHaveTextContent('Showing 101 to 120 of 120 results.')
      })
      expectNoCurrentPage()
    })

    it('changes the page size and goes back to the first page, at position 1', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(120) })
      const { router, user } = await openTable(
        `/d/haem-chem/results?cursor=${cursorAfter(50)}&row=51`,
      )
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100'))
      await user.selectOptions(screen.getByRole('combobox', { name: 'Results per page' }), '25')
      await waitFor(() => expect(router.state.location.search).toEqual({ size: 25 }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 25 of 120 results.'))
      expect(listQueries(backend).at(-1)).toMatchObject({ size: '25' })
      expect(listQueries(backend).at(-1)).not.toHaveProperty('cursor')
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'Previous page' }))
    })

    it('a cursor with no rows after it says "No more records.", with a way to the first page', async () => {
      asUser('haemchem.entry', { results: glucoseResults(60) })
      const { router, user } = await openTable(
        `/d/haem-chem/results?cursor=${cursorAfter(60)}&row=61`,
      )
      expect(
        await screen.findByRole('heading', { level: 2, name: 'No more records.' }),
      ).toBeVisible()
      expect(screen.queryByText(/^Showing /)).toBeNull()
      expect(screen.queryByRole('table')).toBeNull()
      expect(screen.queryByRole('alert')).toBeNull()
      const first = screen.getByRole('link', { name: 'Go to the first page' })
      expect(first).not.toHaveAttribute('aria-current')
      await user.click(first)
      await waitFor(() => expect(router.state.location.search).toEqual({}))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 60 results.'))
      // The link went with the empty state: focus is on the first page's row count, never the body.
      await waitFor(() => expect(summary()).toHaveFocus())
      expect(document.activeElement).not.toBe(document.body)
    })

    it('a cursor the API refuses (400 on cursor) drops back to the first page, without an error or a loop', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(60) })
      // Well-formed in the address, but not a position the API wrote: base64url of "not-a-cursor".
      const { router } = await openTable('/d/haem-chem/results?cursor=bm90LWEtY3Vyc29y&row=51')
      await waitFor(() => expect(router.state.location.search).toEqual({}))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 60 results.'))
      expect(screen.queryByRole('alert')).toBeNull()
      // Replaced, so Back does not return to the refused address.
      expect(router.history.length).toBe(1)
      const queries = listQueries(backend)
      expect(queries).toHaveLength(2)
      expect(queries[0]).toMatchObject({ cursor: 'bm90LWEtY3Vyc29y' })
      expect(queries[1]).not.toHaveProperty('cursor')
    })

    it('a cursor that is not even shaped like one is never sent: the first page', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(60) })
      await openTable('/d/haem-chem/results?cursor=not%20a%20cursor&row=51')
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 60 results.'))
      expect(screen.queryByRole('alert')).toBeNull()
      for (const query of listQueries(backend)) expect(query).not.toHaveProperty('cursor')
    })

    it('a refused cursor with a filter keeps the filter', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(60) })
      const { router } = await openTable(
        '/d/haem-chem/results?test=glucose&range=7d&cursor=bm90LWEtY3Vyc29y&row=51',
      )
      await waitFor(() =>
        expect(router.state.location.search).toEqual({ test: 'glucose', range: '7d' }),
      )
      await waitFor(() => expect(summary()).toHaveTextContent('of 60 results.'))
      expect(listQueries(backend).at(-1)).toMatchObject({ test: 'glucose' })
      expect(listQueries(backend).at(-1)).not.toHaveProperty('cursor')
    })

    it.each([
      [
        'the test filter',
        async (user: ReturnType<typeof userEvent.setup>) =>
          user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), 'glucose'),
        'Showing 1 to 50 of 120 results.',
        ['test=glucose', 'row=51'],
        // Every fixture is a glucose result: the new list's 50th row is the old one's.
        cursorAfter(50),
      ],
      [
        'the sort',
        async (user: ReturnType<typeof userEvent.setup>) =>
          user.click(within(table_()).getByRole('button', { name: 'Received' })),
        'Showing 1 to 50 of 120 results.',
        ['sort=received-asc', 'row=51'],
        // Oldest first: the 50th row is the 71st newest.
        encodeFakeCursor({
          dir: 'after',
          at: new Date(NOW.getTime() - 71 * HOUR).toISOString(),
          id: idOf(71),
        }),
      ],
      [
        'the page size',
        async (user: ReturnType<typeof userEvent.setup>) =>
          user.selectOptions(screen.getByRole('combobox', { name: 'Results per page' }), '25'),
        'Showing 1 to 25 of 120 results.',
        ['size=25', 'row=26'],
        cursorAfter(25),
      ],
    ] as const)(
      'while %s changes and the old rows are still shown, the steps go nowhere: no old cursor under the new settings',
      async (_, act, settledText, nextParts, nextCursor) => {
        const backend = asUser('haemchem.entry', { results: glucoseResults(120) })
        const oldCursor = cursorAfter(50)
        const { user } = await openTable(`/d/haem-chem/results?cursor=${oldCursor}&row=51`)
        await waitFor(() =>
          expect(summary()).toHaveTextContent('Showing 51 to 100 of 120 results.'),
        )

        backend.network.results.push('hold')
        await act(user)
        await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
        // The old rows and their summary stay, but no step leads anywhere from them.
        expect(summary()).toHaveTextContent('Showing 51 to 100 of 120 results. Updating…')
        // Every step of the old answer is temporarily unavailable (Amendment 12, Change 2): the
        // same anchor, aria-disabled, still tabbable, addressed to the address being loaded.
        const steps = within(pager()).getAllByRole('link')
        expect(steps.map((step) => step.textContent)).toEqual([
          'First page',
          'Previous page',
          'Next page',
        ])
        for (const step of steps) expectPendingLink(step)
        const main = screen.getByRole('main')
        expect(main.querySelectorAll('a[href*="cursor="]')).toHaveLength(0)

        await waitFor(() => {
          backend.release()
          expect(summary()).toHaveTextContent(settledText)
        })
        expect(summary()).not.toHaveTextContent('Updating')
        // The new first page's steps: nowhere back, onwards in the new list, by the new answer's cursor.
        expectUnavailableStep(within(pager()).getByRole('link', { name: 'Previous page' }))
        const next = within(pager()).getByRole('link', { name: 'Next page' })
        for (const part of nextParts) expect(next.getAttribute('href')).toContain(part)
        const href = new URL(next.getAttribute('href') ?? '', 'http://localhost')
        expect(href.searchParams.get('cursor')).toBe(nextCursor)
      },
    )

    it('while the next page loads, Next page is the same anchor, temporarily unavailable: a second click and Enter start nothing (Amendment 12)', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(120) })
      const { router, user } = await openTable('/d/haem-chem/results')
      await table()
      const next = within(pager()).getByRole('link', { name: 'Next page' })
      const previousBefore = within(pager()).getByRole('link', { name: 'Previous page' })

      backend.network.results.push('hold')
      await user.click(next)
      await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
      expect(within(pager()).getByRole('link', { name: 'Next page' })).toBe(next)
      await expectHeldLink(next, user, () => listQueries(backend).length, router)
      // The step at the end stays what it was: a span that cannot take focus.
      expect(within(pager()).getByRole('link', { name: 'Previous page' })).toBe(previousBefore)
      expectUnavailableStep(previousBefore)
      // No live region speaks of the page that has not answered.
      expect(liveTexts().filter((text) => /Loading|Showing 51/.test(text))).toEqual([])
      await waitFor(() => {
        backend.release()
        expect(summary()).toHaveTextContent('Showing 51 to 100 of 120 results.')
      })
      expect(router.state.location.search).toEqual({ cursor: cursorAfter(50), row: 51 })
      await waitFor(() => expect(summary()).toHaveFocus())
      // Available again once the answer is in.
      expect(within(pager()).getByRole('link', { name: 'Previous page' })).not.toHaveAttribute(
        'aria-disabled',
      )
    })

    it('while Previous page loads: the same anchor, focused and temporarily unavailable (Amendment 12)', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(120) })
      const { router, user } = await openTable(
        `/d/haem-chem/results?cursor=${cursorAfter(50)}&row=51`,
      )
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 120'))
      const previous = within(pager()).getByRole('link', { name: 'Previous page' })
      backend.network.results.push('hold')
      await user.click(previous)
      await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
      expect(within(pager()).getByRole('link', { name: 'Previous page' })).toBe(previous)
      await expectHeldLink(previous, user, () => listQueries(backend).length, router)
      await waitFor(() => {
        backend.release()
        expect(summary()).toHaveTextContent('Showing 1 to 50 of 120 results.')
      })
      await waitFor(() => expect(summary()).toHaveFocus())
    })

    it('a held ordinary filter change (no page step before it): focus stays on the filter when the answer settles (Amendment 12)', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(120) })
      const { user } = await openTable('/d/haem-chem/results')
      await table()
      backend.network.results.push('hold')
      const filter = screen.getByRole('combobox', { name: 'Test' })
      await user.selectOptions(filter, 'glucose')
      await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
      expect(filter).toHaveFocus()
      await waitFor(() => {
        backend.release()
        expect(summary()).not.toHaveTextContent('Updating')
      })
      expect(filter).toHaveFocus()
      expect(summary()).not.toHaveFocus()
    })

    it.each([
      [
        'a filter',
        async (user: ReturnType<typeof userEvent.setup>) => {
          const filter = screen.getByRole('combobox', { name: 'Test' })
          await user.selectOptions(filter, 'glucose')
          return filter
        },
      ],
      [
        'the page size',
        async (user: ReturnType<typeof userEvent.setup>) => {
          const size = screen.getByRole('combobox', { name: 'Results per page' })
          await user.selectOptions(size, '25')
          return size
        },
      ],
    ] as const)(
      'a page step still loading, superseded by %s: its answer never takes focus from the control the user is on (M1-U6 Codex round 2)',
      async (_, supersede) => {
        const backend = asUser('haemchem.entry', { results: glucoseResults(120) })
        const { user } = await openTable('/d/haem-chem/results')
        await table()
        backend.network.results.push('hold', 'hold')
        await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
        await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
        const control = await supersede(user)
        expect(control).toHaveFocus()
        // Both answers come in; the replacement settles.
        await waitFor(() => {
          backend.release()
          expect(summary()).not.toHaveTextContent('Updating')
        })
        await waitFor(() => expect(summary()).toHaveTextContent(/^Showing 1 to/))
        expect(control).toHaveFocus()
        expect(summary()).not.toHaveFocus()
      },
    )

    it('a page step still loading, superseded by Back: the answer Back shows takes no focus (M1-U6 Codex round 2)', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(120) })
      const { router, user } = await openTable('/d/haem-chem/results')
      await table()
      const filter = screen.getByRole('combobox', { name: 'Test' })
      backend.network.results.push('hold')
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
      filter.focus()
      router.history.back()
      // Back to the first page, from the cache; then the held page answers too.
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 120 results.'))
      backend.release()
      await waitFor(() => expect(summary()).not.toHaveTextContent('Updating'))
      expect(filter).toHaveFocus()
      expect(summary()).not.toHaveFocus()
      // Forward to the page asked for earlier: no focus request is left over for it.
      router.history.forward()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 120 results.'))
      expect(filter).toHaveFocus()
    })

    it.each([
      ['an uncached cursor', 'cursor'],
      ['a filter change', 'filter'],
    ] as const)(
      'from a settled empty first page to %s: the empty state stays, marked as updating, and "No more records." only once the cursor has answered empty (Amendment 12)',
      async (_, move) => {
        const backend = asUser('haemchem.entry', { results: glucoseResults(60) })
        const { router, user } = await openTable('/d/haem-chem/results?test=wbc')
        await screen.findByRole('heading', { level: 2, name: 'No results match these filters.' })
        backend.network.results.push('hold')
        if (move === 'cursor') {
          void router.navigate({
            href: `/d/haem-chem/results?test=wbc&cursor=${cursorAfter(5)}&row=51`,
          })
        } else {
          await user.selectOptions(screen.getByRole('combobox', { name: 'Status' }), 'entered')
        }
        await waitFor(() =>
          expect(document.querySelector('[data-slot="empty-state-updating"]')).toHaveTextContent(
            'Updating…',
          ),
        )
        // The first page's own empty state, as it was answered; nothing claims "No more records.".
        expect(
          screen.getByRole('heading', { level: 2, name: 'No results match these filters.' }),
        ).toBeVisible()
        expect(screen.queryByRole('heading', { name: 'No more records.' })).toBeNull()
        expect(screen.queryByRole('table')).toBeNull()
        expect(document.querySelector('[data-slot="empty-state"]')).toHaveAttribute(
          'aria-busy',
          'true',
        )
        backend.release()
        if (move === 'cursor') {
          expect(
            await screen.findByRole('heading', { level: 2, name: 'No more records.' }),
          ).toBeVisible()
        } else {
          await waitFor(() =>
            expect(document.querySelector('[data-slot="empty-state-updating"]')).toBeNull(),
          )
          expect(
            screen.getByRole('heading', { level: 2, name: 'No results match these filters.' }),
          ).toBeVisible()
        }
        expect(document.querySelector('[data-slot="empty-state-updating"]')).toBeNull()
      },
    )

    it('a cursor under filters that now match nothing is still "No more records.", and its first-page link leads to the filters’ empty state', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(60) })
      const { router, user } = await openTable(
        `/d/haem-chem/results?test=wbc&cursor=${cursorAfter(5)}&row=51`,
      )
      expect(
        await screen.findByRole('heading', { level: 2, name: 'No more records.' }),
      ).toBeVisible()
      expect(screen.queryByText('No results match these filters.')).toBeNull()
      // The department-wide "any results at all?" check is not asked for.
      expect(listQueries(backend).filter((query) => query.size === '1')).toEqual([])
      await user.click(screen.getByRole('link', { name: 'Go to the first page' }))
      await waitFor(() => expect(router.state.location.search).toEqual({ test: 'wbc' }))
      expect(await screen.findByText('No results match these filters.')).toBeVisible()
    })

    it('a 400 that is not about the cursor is shown as the error it is, not taken for a refused cursor', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(60) })
      const original = backend.fetch.getMockImplementation()!
      backend.fetch.mockImplementation(async (input: RequestInfo | URL) => {
        const request = input instanceof Request ? input : new Request(input)
        const url = new URL(request.url)
        // A page number goes on to the fake: 401, then 403, then its refusal, as the API (M1.20).
        if (refusedOffsetPage(url.searchParams)) return original(input)
        if (url.pathname === '/api/v1/results' && url.searchParams.has('cursor')) {
          // A field error on another field than `cursor`: the API's refusal of a page number.
          return jsonResponse(400, OFFSET_PAGE_PROBLEM)
        }
        return original(input)
      })
      const { router } = await openTable(`/d/haem-chem/results?cursor=${cursorAfter(50)}&row=51`)
      const alert = await screen.findByRole('alert')
      expect(alert).toHaveTextContent('Results could not be loaded.')
      expect(alert).toHaveTextContent(OFFSET_PAGE_REFUSED.message)
      // The address keeps its cursor: no drop to the first page.
      expect(router.state.location.search).toEqual({ cursor: cursorAfter(50), row: 51 })
      expect(screen.getByRole('button', { name: 'Try again' })).toBeVisible()
    })

    // M1.20 (Amendment 17): a paging request written in a form no pattern of the source scan sees
    // (a query built in a variable, the name taken from the refusal) fails here as on the API.
    it.each([
      ['a page number', '2'],
      ['an empty value', ''],
    ])(
      'the fake refuses a page number sent through the API client, %s: a 400 on that field with the API’s text',
      async (_, nextPage) => {
        const backend = asUser('haemchem.entry', { results: glucoseResults(60) })
        const query = { department: 'haem-chem', [OFFSET_PAGE_REFUSED.field]: nextPage }
        const { data, error, response } = await api.GET('/api/v1/results', { params: { query } })
        // The parameter left the client, with its value.
        expect(listQueries(backend)).toEqual([query])
        expect(response.status).toBe(400)
        expect(data).toBeUndefined()
        expect(error).toEqual({
          type: 'about:blank',
          title: 'Invalid request',
          status: 400,
          detail: 'Check the highlighted fields.',
          errors: [{ field: 'page', message: OFFSET_PAGE_REFUSED.message }],
        })
      },
    )

    it('an unsigned request with a page number gets the fake’s 401, not the refusal: the API’s order (M1.20)', async () => {
      // No sign-in: the session store is empty, so the client sends no token.
      const backend = stubEntryBackend({
        me: ME_FIXTURES['haemchem.entry'],
        results: glucoseResults(3),
      })
      const query = { department: 'haem-chem', [OFFSET_PAGE_REFUSED.field]: '2' }
      const { data, error, response } = await api.GET('/api/v1/results', { params: { query } })
      expect(listQueries(backend)).toEqual([query])
      expect(sentRequests(backend.fetch)[0]!.headers.get('Authorization')).toBeNull()
      expect(response.status).toBe(401)
      expect(data).toBeUndefined()
      expect(error).toEqual({ status: 401, title: 'Unauthorized' })
    })

    it('Next page leading to no rows (the list shrank) moves focus to "No more records."', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(60) })
      const { user } = await openTable('/d/haem-chem/results')
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 60 results.'))
      // The ten oldest results go before the next page is asked for.
      backend.results.splice(50)
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      const heading = await screen.findByRole('heading', { level: 2, name: 'No more records.' })
      await waitFor(() => expect(heading).toHaveFocus())
      expect(screen.getByRole('link', { name: 'Go to the first page' })).toBeVisible()
    })
  })

  describe('empty, loading and error states', () => {
    it('says when the department has no results yet', async () => {
      asUser('serology.entry', { results: [] })
      await openTable('/d/serology/results')
      expect(
        await screen.findByRole('heading', { level: 2, name: 'No results in Serology yet.' }),
      ).toBeVisible()
      expect(screen.getByText('Use Enter result to add one.')).toBeVisible()
    })

    it('tells a reader without entry rights where results will appear', async () => {
      asUser('director', { results: [] })
      await openTable('/d/serology/results')
      expect(await screen.findByText('Results entered in Serology will appear here.')).toBeVisible()
    })

    it('tells "none in this range" apart from "none yet"', async () => {
      asUser('haemchem.entry', {
        results: glucoseResults(1, {
          receivedAt: new Date(Date.now() - 40 * 24 * HOUR).toISOString(),
        }),
      })
      await openTable('/d/haem-chem/results')
      const range = resolveTimeRange({ range: '30d' }, new Date())
      expect(
        await screen.findByRole('heading', { level: 2, name: 'No results in this range.' }),
      ).toBeVisible()
      expect(
        screen.getByText(
          asRead(`No results received in ${range.label}. Choose another time range.`),
        ),
      ).toBeVisible()
      expect(screen.queryByText(/yet\./)).not.toBeInTheDocument()
    })

    it('offers to clear the filters when they match nothing', async () => {
      asUser('haemchem.entry', { results: glucoseResults(2) })
      const { router, user } = await openTable('/d/haem-chem/results?test=wbc&status=entered')
      expect(await screen.findByText('No results match these filters.')).toBeVisible()
      expect(
        screen.getByText(
          /^No White blood cell count results received in .* have the status Entered. /,
        ),
      ).toBeVisible()
      const showAll = screen.getByRole('link', { name: 'Show all tests and statuses' })
      expect(showAll).not.toHaveAttribute('aria-current')
      await user.click(showAll)
      await waitFor(() => expect(router.state.location.search).toEqual({}))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 2 of 2 results.'))
    })

    it('shows found results after the "any results?" check failed for an empty filter', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(2) })
      // The first list and the empty WBC list arrive; the department-wide
      // check behind "none yet" gets no answer, nor does its automatic retry.
      backend.network.results.push('deliver', 'deliver', 'lose-request', 'lose-request')
      const { router, user } = await openTable('/d/haem-chem/results')
      await table()
      await user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), 'wbc')
      expect(await screen.findByRole('alert', {}, { timeout: 4000 })).toHaveTextContent(
        'Results could not be loaded.',
      )
      await user.selectOptions(screen.getByRole('combobox', { name: 'Test' }), '')
      await waitFor(() => expect(router.state.location.search).toEqual({}))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 2 of 2 results.'))
      expect(screen.queryByRole('alert')).not.toBeInTheDocument()
      expect(bodyRows(table_())).toHaveLength(2)
    })

    it('shows loading while the results are on their way', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(2) })
      backend.network.results.push('hold')
      await openTable('/d/haem-chem/results')
      expect(await screen.findByRole('status')).toHaveTextContent('Loading results…')
      // The request may not have reached the fake server yet: release until the rows show.
      await waitFor(() => {
        backend.release()
        expect(summary()).toBeInTheDocument()
      })
    })

    it('says what happened when the results cannot be loaded, and tries again', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(2) })
      // The first attempt and its automatic retry both get no answer.
      backend.network.results.push('lose-request', 'lose-request')
      const { user } = await openTable('/d/haem-chem/results')
      const alert = await screen.findByRole('alert', {}, { timeout: 4000 })
      expect(alert).toHaveTextContent('Results could not be loaded.')
      expect(alert).toHaveTextContent(
        'The server could not be reached. Check the connection and try again.',
      )
      await user.click(screen.getByRole('button', { name: 'Try again' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 2 of 2 results.'))
    })
  })

  describe('result detail', () => {
    it('opens a result by its internal id and goes back to the same view', async () => {
      const [first] = glucoseResults(1, { flags: ['HIGH'], attributes: { value: 7.2 } })
      const backend = asUser('haemchem.entry', {
        results: [{ ...first!, valueNumeric: 7.2 }],
        samples: [sampleFixture({ accessionNo: accessionOf(1), patientCode: 'P-7F3K9Q' })],
      })
      const { router, user } = await openTable('/d/haem-chem/results?range=7d&test=glucose')
      await table()
      await user.click(screen.getByRole('link', { name: `${accessionOf(1)}, Glucose` }))
      expect(await screen.findByRole('heading', { level: 1, name: 'Glucose result' })).toBeVisible()
      // Only the internal id is in the address; the table's settings come along.
      expect(router.state.location.pathname).toBe(`/d/haem-chem/results/${idOf(1)}`)
      expect(router.state.location.href).not.toContain('NPHRL')
      expect(router.state.location.search).toEqual({ range: '7d', test: 'glucose' })

      const resultSection = screen.getByRole('region', { name: 'Result' })
      expect(within(resultSection).getByText('7.2 mmol/L')).toBeVisible()
      expect(within(resultSection).getByText('High')).toBeVisible()
      expect(within(resultSection).getByText('Released').nextElementSibling).toHaveTextContent(
        asRead(formatDateTime(first!.releasedAt!)),
      )
      const sample = screen.getByRole('region', { name: 'Sample' })
      expect(await within(sample).findByText('P-7F3K9Q')).toBeVisible()
      expect(within(sample).getByText('Female')).toBeVisible()
      // No facility named and none required in Haem/Chem: no Facility row (S3b.14). The page
      // renders only once the departments request has answered, so this is not a loading state.
      expect(
        sentRequests(backend.fetch).filter(
          (request) => new URL(request.url).pathname === '/api/v1/departments',
        ),
      ).toHaveLength(1)
      expect(within(sample).queryByText('Facility')).toBeNull()
      const entered = screen.getByRole('region', { name: 'Entered on the form' })
      expect(within(entered).getByText('Glucose (mmol/L)')).toBeVisible()

      const back = screen.getByRole('link', { name: 'Back to results' })
      expect(back).not.toHaveAttribute('aria-current')
      expect(screen.getByRole('main').querySelectorAll('[aria-current]')).toHaveLength(0)
      await user.click(back)
      await waitFor(() => expect(router.state.location.pathname).toBe('/d/haem-chem/results'))
      expect(router.state.location.search).toEqual({ range: '7d', test: 'glucose' })
    })

    it('shows no Facility row for a Haem/Chem sample without one when the departments request fails (S3b.14)', async () => {
      const backend = asUser('haemchem.head', {
        results: glucoseResults(1),
        samples: [sampleFixture({ accessionNo: accessionOf(1), patientCode: 'P-7F3K9Q' })],
      })
      // A 403 (never retried): the page renders without it, the sample alone decides.
      let refused = 0
      vi.stubGlobal('fetch', async (input: RequestInfo | URL) => {
        const request = input instanceof Request ? input : new Request(input)
        if (new URL(request.url).pathname === '/api/v1/departments') {
          refused += 1
          return jsonResponse(403, { status: 403, title: 'Forbidden' })
        }
        return backend.fetch(request)
      })
      renderRoute(`/d/haem-chem/results/${idOf(1)}`)
      await screen.findByRole('heading', { level: 1, name: 'Glucose result' })
      expect(refused).toBe(1)
      const sample = screen.getByRole('region', { name: 'Sample' })
      expect(await within(sample).findByText('P-7F3K9Q')).toBeVisible()
      expect(within(sample).queryByText('Facility')).toBeNull()
    })

    it('shows the facility of a Haem/Chem sample that names one (S3b.14)', async () => {
      asUser('haemchem.head', {
        results: glucoseResults(1),
        samples: [
          sampleFixture({
            accessionNo: accessionOf(1),
            patientCode: 'P-7F3K9Q',
            facility: { code: 'GPH', name: 'Georgetown Public Hospital' },
          }),
        ],
      })
      renderRoute(`/d/haem-chem/results/${idOf(1)}`)
      await screen.findByRole('heading', { level: 1, name: 'Glucose result' })
      const sample = screen.getByRole('region', { name: 'Sample' })
      expect(await within(sample).findByText('P-7F3K9Q')).toBeVisible()
      expect(within(sample).getByText('Facility').nextElementSibling).toHaveTextContent(
        /^GPH – Georgetown Public Hospital$/,
      )
      // After Region, before Collected.
      expect([...sample.querySelectorAll('dt')].map((term) => term.textContent)).toEqual([
        'Accession number',
        'Patient code',
        'Sex',
        'Age band',
        'Region',
        'Facility',
        'Collected',
        'Received',
      ])
    })

    it('shows a retired test’s stored result with its labels (S2.15)', async () => {
      asUser('serology.head', {
        results: [
          resultFixture({
            id: idOf(7),
            accessionNo: accessionOf(7),
            department: 'serology',
            test: 'dengue_ns1',
            testName: 'Dengue NS1 antigen',
            resultType: 'qualitative',
            unit: null,
            formSchemaVersion: 2,
            interpretation: 'POS',
            valueNumeric: 2.45,
            flags: [],
            attributes: {
              method: 'ELISA',
              result: 'POS',
              index_value: 2.45,
              kit_lot: 'NS1-2611-A',
            },
            receivedAt: new Date(Date.now() - 40 * 24 * HOUR).toISOString(),
          }),
        ],
        samples: [sampleFixture({ department: 'serology', accessionNo: accessionOf(7) })],
      })
      renderRoute(`/d/serology/results/${idOf(7)}`)
      expect(
        await screen.findByRole('heading', { level: 1, name: 'Dengue NS1 antigen result' }),
      ).toBeVisible()
      const resultSection = screen.getByRole('region', { name: 'Result' })
      expect(within(resultSection).getByText('2.45 ratio')).toBeVisible()
      expect(within(resultSection).getByText('Positive')).toBeVisible()
      const entered = screen.getByRole('region', { name: 'Entered on the form' })
      expect(within(entered).getByText('Method')).toBeVisible()
      expect(within(entered).getByText('ELISA')).toBeVisible()
      expect(within(entered).getByText('Kit lot number')).toBeVisible()
      expect(screen.queryByText('POS')).toBeNull()
    })

    it('marks Results as the current page in the navigation', async () => {
      asUser('haemchem.entry', { results: glucoseResults(1) })
      renderRoute(`/d/haem-chem/results/${idOf(1)}`)
      await screen.findByRole('heading', { level: 1, name: 'Glucose result' })
      const nav = screen.getByRole('navigation', { name: 'Main navigation' })
      expect(within(nav).getByRole('link', { current: 'page' })).toHaveTextContent('Results')
    })

    it('treats an address that is not a result id as not found, without asking the API', async () => {
      const backend = asUser('haemchem.entry', { results: glucoseResults(1) })
      renderRoute('/d/haem-chem/results/NPHRL-261118-0001')
      expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
      expect(sentRequests(backend.fetch).filter((r) => r.url.includes('/api/v1/results'))).toEqual(
        [],
      )
    })

    it('shows an unknown result as not found', async () => {
      asUser('haemchem.entry', { results: glucoseResults(1) })
      renderRoute(`/d/haem-chem/results/${idOf(999)}`)
      expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    })
  })

  describe('department isolation', () => {
    it('shows another department’s results page as not found, without asking for results', async () => {
      const backend = asUser('serology.entry', { results: glucoseResults(3) })
      renderRoute('/d/haem-chem/results')
      expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
      expect(listQueries(backend)).toEqual([])
      expect(document.body.textContent).not.toMatch(/Glucose|NPHRL-/)
    })

    it('shows another department’s result as not found, even by its id', async () => {
      asUser('serology.entry', { results: glucoseResults(1) })
      renderRoute(`/d/serology/results/${idOf(1)}`)
      expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
      expect(document.body.textContent).not.toMatch(/Glucose|NPHRL-/)
    })

    it('never shows a Director a result under the wrong department', async () => {
      // The Director can read both departments: the API answers, the page still refuses.
      asUser('director', { results: glucoseResults(1) })
      renderRoute(`/d/serology/results/${idOf(1)}`)
      expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
      expect(document.body.textContent).not.toMatch(/NPHRL-/)
    })

    it('lists only the department’s own results', async () => {
      asUser('director', {
        results: [
          ...glucoseResults(2),
          resultFixture({
            id: idOf(700),
            accessionNo: accessionOf(700),
            department: 'serology',
            test: 'hiv_screen',
            testName: 'HIV screen',
            resultType: 'qualitative',
            unit: null,
            valueNumeric: null,
            interpretation: 'NON_REACTIVE',
            flags: [],
            receivedAt: new Date(Date.now() - HOUR).toISOString(),
          }),
        ],
      })
      await openTable('/d/serology/results')
      await table()
      expect(summary()).toHaveTextContent('Showing 1 to 1 of 1 result.')
      expect(screen.queryByText('Glucose')).not.toBeInTheDocument()
    })
  })
})

/** The table already on screen. */
function table_() {
  return screen.getByRole('table')
}

describe('/d/$dept/results/$resultId: the back link from an alert (S3.6)', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(NOW)
    resetSession()
  })
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  const backLink = () => screen.getByRole('link', { name: /^Back to / })

  /** Opens a result as an alert's "View result" link does: the origin in the history state. */
  async function openFromAlert(resultBack: unknown) {
    const view = await openTable('/d/haem-chem/results')
    await view.router.navigate({
      to: '/d/$dept/results/$resultId',
      params: { dept: 'haem-chem', resultId: idOf(1) },
      // An unknown value as a stale or tampered history entry may hold.
      state: { chartBack: resultBack } as { chartBack?: 'alerts' },
    })
    await screen.findByRole('heading', { level: 1, name: 'Glucose result' })
    return view
  }

  function withOneResult(login: SeededLogin) {
    asUser(login, {
      results: glucoseResults(1),
      samples: [sampleFixture({ accessionNo: accessionOf(1), patientCode: 'P-7F3K9Q' })],
    })
  }

  it('goes back to the alerts page, adding nothing to the address', async () => {
    withOneResult('haemchem.head')
    const { router, user } = await openFromAlert('alerts')
    expect(backLink()).toHaveAccessibleName('Back to alerts')
    expect(backLink()).toHaveAttribute('href', '/alerts')
    expect(router.state.location.href).not.toMatch(/alert|back/i)
    await user.click(backLink())
    await waitFor(() => expect(router.state.location.pathname).toBe('/alerts'))
    expect(router.state.location.search).toEqual({})
  })

  it('goes back to the All tab when opened from it', async () => {
    withOneResult('director')
    await openFromAlert('all-alerts')
    expect(backLink()).toHaveAccessibleName('Back to alerts')
    expect(backLink()).toHaveAttribute('href', '/alerts?state=all')
  })

  it('goes back to the results when not opened from an alert', async () => {
    withOneResult('haemchem.head')
    await openFromAlert(undefined)
    expect(backLink()).toHaveAccessibleName('Back to results')
    expect(backLink()).toHaveAttribute('href', '/d/haem-chem/results')
  })

  it('offers no way back to alerts to someone who has no alerts page', async () => {
    withOneResult('haemchem.entry')
    await openFromAlert('alerts')
    expect(backLink()).toHaveAccessibleName('Back to results')
  })

  it('ignores an origin it does not know', async () => {
    withOneResult('haemchem.head')
    await openFromAlert('results')
    expect(backLink()).toHaveAccessibleName('Back to results')
  })
})

describe('/d/$dept/results: the caption names the rows on screen (S3.6)', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(NOW)
    resetSession()
  })
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  const captionText = () =>
    asRead(screen.getByRole('table').querySelector('caption > span[id]')!.textContent ?? '')

  it('keeps the old range in the caption while a new range loads, then names the new one', async () => {
    const backend = asUser('haemchem.entry', { results: glucoseResults(3) })
    const { user, router } = await openTable(
      '/d/haem-chem/results?range=custom&from=2026-11-12&to=2026-11-18',
    )
    await table()
    const before = 'Results received in 12 Nov – 18 Nov 2026, newest first.'
    expect(captionText()).toBe(before)

    backend.network.results.push('hold')
    await user.click(screen.getByRole('button', { name: '30 days' }))
    // 30 days is the default: the address loses the range.
    await waitFor(() => expect(router.state.location.search).toEqual({}))
    await waitFor(() => expect(summary()).toHaveTextContent('Updating…'))
    // The old rows are still on screen: the caption is still theirs.
    expect(captionText()).toBe(before)

    await waitFor(() => {
      backend.release()
      expect(summary()).not.toHaveTextContent('Updating')
    })
    expect(captionText()).toBe('Results received in 20 Oct – 18 Nov 2026, newest first.')
  })

  it('keeps the old order in the caption while the new order loads', async () => {
    const backend = asUser('haemchem.entry', { results: glucoseResults(3) })
    const { user } = await openTable(
      '/d/haem-chem/results?range=custom&from=2026-11-12&to=2026-11-18',
    )
    await table()
    backend.network.results.push('hold')
    await user.click(screen.getByRole('button', { name: /^Received/ }))
    await waitFor(() => expect(summary()).toHaveTextContent('Updating…'))
    expect(captionText()).toBe('Results received in 12 Nov – 18 Nov 2026, newest first.')
    await waitFor(() => {
      backend.release()
      expect(summary()).not.toHaveTextContent('Updating')
    })
    expect(captionText()).toBe('Results received in 12 Nov – 18 Nov 2026, oldest first.')
  })
})

describe('/d/$dept/results: the empty state reads naturally on one day (S3.6)', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(NOW)
    resetSession()
  })
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  it('a single day: the heading and the line under it both say the day', async () => {
    // A result on another day, so the department has results but none on this one.
    asUser('haemchem.entry', {
      results: glucoseResults(1, {
        receivedAt: new Date(Date.now() - 40 * 24 * HOUR).toISOString(),
      }),
    })
    await openTable('/d/haem-chem/results?range=custom&from=2026-11-17&to=2026-11-17')
    expect(
      await screen.findByRole('heading', { level: 2, name: 'No results on this day.' }),
    ).toBeVisible()
    expect(
      screen.getByText(asRead('No results received on 17 Nov 2026. Choose another time range.')),
    ).toBeVisible()
    expect(screen.queryByText(/in this range/)).not.toBeInTheDocument()
  })

  it('a status filter comes after the period, never beside "received"', async () => {
    asUser('haemchem.entry', { results: glucoseResults(2) })
    await openTable(
      '/d/haem-chem/results?test=wbc&status=entered&range=custom&from=2026-11-17&to=2026-11-17',
    )
    expect(await screen.findByText('No results match these filters.')).toBeVisible()
    expect(
      screen.getByText(
        asRead(
          'No White blood cell count results received on 17 Nov 2026 have the status Entered. Choose another time range or show all tests and statuses.',
        ),
      ),
    ).toBeVisible()
  })
})
