import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import type { Me } from '@/api/auth'
import { api } from '@/api/client'
import { dashboardKeys } from '@/api/dashboard'
import {
  dashboardFixture,
  defaultFigures,
  periods,
  stubDashboardBackend,
  type DashboardBackendOptions,
} from '@/test/dashboardBackend'
import { jsonResponse, problem, resetSession, sentRequests, signIn } from '@/test/fakeApi'
import { OFFSET_PAGE_REFUSED } from '@/test/fakeCursor'
import {
  ME_FIXTURES,
  VIEWER_AND_ENTRY,
  VIEWER_HAEM,
  VIEWER_TWO_DEPARTMENTS,
  type SeededLogin,
} from '@/test/meFixtures'
import { openNavGroup } from '@/test/navigation'
import { renderRoute } from '@/test/renderRoute'
import { resultFixture } from '@/test/entryBackend'
import { asRead } from '@/test/text'
import { emptyRangeText } from '@/features/results/resultDisplay'
import { resolveTimeRange } from '@/lib/timeRange'

import { NEEDS_WHOLE_WEEK } from '@/components/charts/chartSpec'
import { CHART_HEIGHTS } from '@/components/charts/chartSize'

import { QC_NOT_PERMITTED_TEXT, QC_PREPARING_TEXT } from './QcKpi'

/*
 * The department dashboard (plan S2.8a) on the real route tree against a
 * fake backend: KPI values and wording, the time range in the URL and in
 * the query keys, the volume chart, the loading, error, empty and "being
 * prepared" states, typed unavailable QC sections, and department isolation.
 * Synthetic figures only.
 */

const HOUR = 3_600_000

/**
 * The clock for every test: 18 Nov 2026, 12:00 in Guyana. Every expected
 * date below follows from it, so the tests give the same answer on any day
 * they run. Only Date is faked; timers stay real for Testing Library and
 * the query client.
 */
const NOW = new Date('2026-11-18T16:00:00Z')

/**
 * Two departments, but dashboards in Serology only: Haem/Chem gives this
 * account results but not DASHBOARD_READ (a mixed grant, S2.8a review).
 */
const NO_HAEM_CHEM_DASHBOARD: Me = {
  username: 'mixed.reader',
  displayName: 'Mixed grants',
  role: 'DATA_ENTRY',
  permissions: ME_FIXTURES['serology.entry'].permissions,
  allDepartments: false,
  departments: [
    { code: 'haem-chem', name: 'Haematology/Chemistry', permissions: ['RESULT_READ'] },
    { code: 'serology', name: 'Serology', permissions: ME_FIXTURES['serology.entry'].permissions },
  ],
}

function asMe(me: Me, options: Partial<DashboardBackendOptions> = {}) {
  const backend = stubDashboardBackend({ me, now: NOW, ...options })
  const expiresAt = new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString()
  signIn(`test-token-${me.username}`, expiresAt)
  return backend
}

function asUser(login: SeededLogin, options: Partial<DashboardBackendOptions> = {}) {
  const backend = stubDashboardBackend({ me: ME_FIXTURES[login], now: NOW, ...options })
  // The session store keeps the real Date.now from when it was imported.
  const expiresAt = new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString()
  signIn(`test-token-${login}`, expiresAt)
  return backend
}

/** The `GET /departments/{code}/dashboard` requests, as path and query. */
function dashboardRequests(backend: ReturnType<typeof stubDashboardBackend>) {
  return sentRequests(backend)
    .map((request) => new URL(request.url))
    .filter((url) => url.pathname.endsWith('/dashboard'))
    .map((url) => ({ path: url.pathname, query: Object.fromEntries(url.searchParams) }))
}

function metricRequests(backend: ReturnType<typeof stubDashboardBackend>) {
  return sentRequests(backend)
    .map((request) => new URL(request.url))
    .filter((url) => url.pathname.startsWith('/api/v1/metrics/'))
    .map((url) => ({ path: url.pathname, query: Object.fromEntries(url.searchParams) }))
}

/** The QC chart's panel: whatever holds its heading (a chart, or a state message). */
const qcChartPanel = () =>
  screen
    .getByRole('heading', { level: 2, name: 'QC rule violations by test' })
    .closest('section, figure') as HTMLElement

/** The volume comparison requests only (the turnaround chart asks for its P90 too). */
function volumeRequests(backend: ReturnType<typeof stubDashboardBackend>) {
  return metricRequests(backend).filter((request) => request.path.endsWith('/results.volume'))
}

async function openDashboard(path: string) {
  const view = renderRoute(path)
  await screen.findByRole('heading', { level: 1, name: / dashboard$/ }, { timeout: 5_000 })
  return { ...view, user: userEvent.setup() }
}

const tile = (name: string) => screen.findByRole('group', { name })

/**
 * A chart once drawn: the figure holding its image. (While the chart code
 * loads, a placeholder figure with the same name takes its place.)
 */
async function drawnChart(title: string) {
  const literal = title.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  const image = await screen.findByRole(
    'img',
    { name: new RegExp(`^${literal}, `) },
    { timeout: 5_000 },
  )
  return image.closest('figure') as HTMLElement
}

describe('/d/$dept dashboard', () => {
  // The page and the chart wrapper load on first use (route code splitting,
  // LazyEChart); load them once here so no test pays for it within its timeout.
  beforeAll(async () => {
    await import('@/components/charts/EChart')
    await import('./DashboardPage')
  }, 60_000)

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

  describe('KPI tiles', () => {
    it('shows Haem/Chem KPIs with values, units and the change in words', async () => {
      const backend = asUser('haemchem.entry')
      await openDashboard('/d/haem-chem')
      expect(document.title).toBe('Dashboard – Haematology/Chemistry – NPHRL Lab Data Platform')
      expect(
        screen.getByRole('heading', { level: 1, name: 'Haematology/Chemistry dashboard' }),
      ).toBeVisible()

      // 30 days by default: 20 Oct – 18 Nov 2026, against 20 Sep – 19 Oct.
      const volume = await tile('Tests completed')
      expect(volume).toHaveTextContent('1,200')
      expect(volume).toHaveTextContent('up 11.1% vs 20 Sep – 19 Oct')

      const abnormal = await tile('Abnormal results')
      expect(abnormal).toHaveTextContent('25.0%')
      expect(abnormal).toHaveTextContent('up 9.4 pts vs 20 Sep – 19 Oct')
      // No interval unless the dashboard config asks for it.
      expect(abnormal).not.toHaveTextContent('confidence interval')

      // Turnaround in hours (the API answers in minutes): 312 min = 5.2 h, before 336 min = 5.6 h.
      const median = await tile('Median turnaround time')
      expect(median).toHaveTextContent('5.2 hours')
      expect(median).toHaveTextContent('down 0.4 hours vs 20 Sep – 19 Oct')
      const p90 = await tile('90th percentile turnaround time')
      expect(p90).toHaveTextContent('9.0 hours')
      expect(p90).toHaveTextContent('up 3.4 hours vs 20 Sep – 19 Oct')

      const qc = await tile('QC status')
      // The value is short ("1 rejected"), its status a word beside it; the runs are on the
      // line below, and no count is said twice (S2.8a UI review).
      expect(
        within(qc).getByText((_, element) => element?.textContent === '1 rejected', {
          selector: 'span',
        }),
      ).toBeVisible()
      expect(within(qc).getByText('Reject')).toHaveAttribute('data-variant', 'error')
      expect(qc).toHaveTextContent('of 60 runs, 2 with warnings.')
      expect(qc).toHaveTextContent('1 awaiting corrective action.')
      expect(qc).not.toHaveTextContent(/accepted|Runs rejected/)
      // A number never wraps away from its word.
      for (const phrase of ['of 60 runs', '2 with warnings', '1 awaiting']) {
        expect(within(qc).getByText(phrase)).toHaveClass('whitespace-nowrap')
      }

      expect(
        screen.getByText(
          'Figures for 20 Oct – 18 Nov 2026, today so far. Updated 18 Nov 2026, 12:00.',
        ),
      ).toBeVisible()
      expect(dashboardRequests(backend)).toEqual([
        { path: '/api/v1/departments/haem-chem/dashboard', query: { range: '30d' } },
      ])
    })

    it('shows Serology positivity with its interval and a low-confidence note under 30 tests', async () => {
      asUser('serology.head', {
        figures: (days) => ({
          ...defaultFigures(days),
          rateNumerator: 6,
          rateDenominator: 20,
          previousRateNumerator: 4,
          previousRateDenominator: 25,
        }),
      })
      await openDashboard('/d/serology')
      const positivity = await tile('Dengue IgM positivity')
      expect(positivity).toHaveTextContent('30.0%')
      expect(positivity).toHaveTextContent('95% confidence interval 25.0% to 35.0%.')
      // 20 eligible results now, 25 before: too few on both sides for a change in points.
      expect(positivity).toHaveTextContent('Too few results to compare.')
      expect(positivity).not.toHaveTextContent('pts')
      expect(positivity).toHaveTextContent('Low confidence: based on 20 eligible results.')
      // Counts keep their change.
      expect(await tile('Dengue IgM tests')).toHaveTextContent('400')
      expect(await tile('Dengue IgM tests')).toHaveTextContent('up 11.1% vs 20 Sep – 19 Oct')
    })

    it('says "No eligible results" for positivity when every result is excluded (S2.8a review)', async () => {
      // Tests, but no eligible results: the API's answer when a positivity rule excludes every
      // result (Dengue NS1's equivocal, before S2.15). Dengue IgM excludes none, but the page must
      // still say it plainly if a rule ever does.
      asUser('serology.entry', {
        figures: (days) => ({
          ...defaultFigures(days),
          rateNumerator: 0,
          rateDenominator: 0,
          previousRateNumerator: 0,
          previousRateDenominator: 0,
        }),
      })
      await openDashboard('/d/serology')
      expect(await tile('Dengue IgM tests')).toHaveTextContent('400')
      const positivity = await tile('Dengue IgM positivity')
      expect(positivity).toHaveTextContent('No eligible results')
      expect(positivity).not.toHaveTextContent('No tests')
    })

    it('says there is no data to compare when the comparison window had no test at all, never "up from 0" (S2.15b UI review)', async () => {
      // This year, before the data began: tests now, none in the 322 days before 1 Jan.
      asUser('serology.head', {
        figures: (days) => ({
          ...defaultFigures(days),
          previousVolume: 0,
          // The data starts on 1 Jan: the comparison window (2025) lies wholly before it (S2.16).
          dataFrom: () => '2026-01-01',
        }),
      })
      await openDashboard('/d/serology?range=year')
      const volume = await tile('Tests completed')
      await waitFor(() => expect(volume).toHaveTextContent('12,880'))
      expect(volume).toHaveTextContent(
        /^Tests completed12,880No data for 13 Feb – 31 Dec 2025 to compare\.$/,
      )
      expect(volume).not.toHaveTextContent(/from 0|up|down/)
      const dengue = await tile('Dengue IgM tests')
      expect(dengue).toHaveTextContent('No data for 13 Feb – 31 Dec 2025 to compare.')
      expect(dengue).not.toHaveTextContent('from 0')
    })

    it('still gives a fall to 0 and a rise from a small count (S2.15b UI review)', async () => {
      asUser('haemchem.head', {
        figures: (days) => ({ ...defaultFigures(days), volume: 0, previousVolume: 4 }),
      })
      await openDashboard('/d/haem-chem?range=7d')
      expect(await tile('Tests completed')).toHaveTextContent('down from 4 vs 5 Nov – 11 Nov')
    })

    it('says "on" a single day in tiles and chart empty states (S2.16 browser review)', async () => {
      asUser('haemchem.head', {
        figures: (days) => ({
          ...defaultFigures(days),
          volume: 0,
          previousVolume: 0,
          rateNumerator: 0,
          rateDenominator: 0,
          previousRateNumerator: 0,
          previousRateDenominator: 8,
          tatMedian: null,
          tatP90: null,
          tatN: 0,
          previousTatMedian: 750,
          qc: { runs: 0, accepted: 0, warning: 0, rejected: 0, reviewOpen: 0, reviewClosed: 0 },
          qcViolations: () => [0, 0, 0],
        }),
      })
      await openDashboard('/d/haem-chem?range=custom&from=2026-11-17&to=2026-11-17')
      // The previous period is 16 Nov: its figures are "on 16 Nov", never "in 16 Nov".
      await waitFor(async () =>
        expect(await tile('Abnormal results')).toHaveTextContent('0.0% on 16 Nov'),
      )
      expect(await tile('Median turnaround time')).toHaveTextContent('12.5 hours on 16 Nov')
      expect(await tile('QC status')).toHaveTextContent(
        'None recorded on 17 Nov 2026. Choose another time range.',
      )
      for (const text of [
        'No tests on 17 Nov 2026. Choose another time range.',
        'No results on 17 Nov 2026. Choose another time range.',
        'No results released on 17 Nov 2026. Choose another time range.',
        'No QC readings on 17 Nov 2026. Choose another time range.',
      ]) {
        expect(screen.getByText(text)).toBeVisible()
      }
      expect(screen.queryByText(/ in 1[67] Nov/)).toBeNull()
    })

    describe('where the data starts, from the API’s dataFrom (S2.16)', () => {
      const startingOn =
        (day: string, figures: Partial<ReturnType<typeof defaultFigures>> = {}) =>
        (days: number) => ({ ...defaultFigures(days), ...figures, dataFrom: () => day })

      it('current window straddling the start: the count with "Data starts …" only', async () => {
        asUser('haemchem.head', { figures: startingOn('2026-11-01') })
        await openDashboard('/d/haem-chem')
        const volume = await tile('Tests completed')
        expect(volume).toHaveTextContent(/^Tests completed1,200Data starts 1 Nov 2026\.$/)
        expect(volume).not.toHaveTextContent(/vs |No data for/)
        // Rates and turnaround keep their comparison.
        expect(await tile('Abnormal results')).toHaveTextContent('up 9.4 pts vs 20 Sep – 19 Oct')
      })

      it('comparison window straddling the start: no comparison, and why', async () => {
        asUser('haemchem.head', { figures: startingOn('2026-11-08') })
        await openDashboard('/d/haem-chem?range=7d')
        const volume = await tile('Tests completed')
        await waitFor(() => expect(volume).toHaveTextContent('280'))
        expect(volume).toHaveTextContent(
          /^Tests completed280Data starts 8 Nov 2026, so there is no full earlier period to compare\.$/,
        )
      })

      it('comparison window wholly before the start: no data to compare', async () => {
        asUser('haemchem.head', { figures: startingOn('2026-11-12') })
        await openDashboard('/d/haem-chem?range=7d')
        const volume = await tile('Tests completed')
        await waitFor(() => expect(volume).toHaveTextContent('280'))
        expect(volume).toHaveTextContent(
          /^Tests completed280No data for 5 Nov – 11 Nov to compare\.$/,
        )
      })

      it('comparison window wholly inside the data: a real rise from 0 reads as a rise', async () => {
        asUser('haemchem.head', { figures: startingOn('2026-01-05', { previousVolume: 0 }) })
        await openDashboard('/d/haem-chem?range=7d')
        expect(await tile('Tests completed')).toHaveTextContent('280up from 0 vs 5 Nov – 11 Nov')
      })

      it('current window wholly before the start: the tile’s existing no-data state', async () => {
        asUser('haemchem.head', {
          figures: startingOn('2026-05-26', { volume: 0, previousVolume: 0 }),
        })
        await openDashboard('/d/haem-chem?range=custom&from=2025-01-01&to=2025-01-31')
        const volume = await tile('Tests completed')
        await waitFor(() => expect(volume).toHaveTextContent('No tests'))
        // Verbatim, as before S2.16: never "0 tests" with a comparison.
        expect(volume).toHaveTextContent(/^Tests completedNo testsChoose another time range\.$/)
      })
    })

    describe('a period that includes today (S2.16)', () => {
      const note = 'Counts include today, which is not over yet, so they may still go up.'

      it('says once, under the KPI row, that today’s counts may still go up', async () => {
        asUser('haemchem.head')
        await openDashboard('/d/haem-chem')
        await tile('Tests completed')
        const lines = screen.getAllByText(note)
        expect(lines).toHaveLength(1)
        expect(lines[0]).toBeVisible()
        expect(lines[0]!.closest('[data-slot="kpi"]')).toBeNull()
        expect(screen.getByRole('region', { name: 'Key figures' })).toContainElement(lines[0]!)
        // The figures themselves are unchanged.
        expect(await tile('Tests completed')).toHaveTextContent('1,200up 11.1% vs 20 Sep – 19 Oct')
      })

      it('says nothing for a range ending yesterday', async () => {
        asUser('haemchem.head')
        await openDashboard('/d/haem-chem?range=custom&from=2026-10-19&to=2026-11-17')
        await waitFor(async () =>
          expect(await tile('Tests completed')).toHaveTextContent('vs 19 Sep – 18 Oct'),
        )
        expect(screen.queryByText(note)).toBeNull()
      })

      it('follows the figures on screen: unchanged while a range ending yesterday loads', async () => {
        let hold = false
        let release: (() => void) | undefined
        asUser('haemchem.head', {
          dashboard: (request) => {
            if (!hold || new URL(request.url).searchParams.get('from') !== '2026-11-10') {
              return undefined
            }
            const { range, previousRange } = periods({ from: '2026-11-10', to: '2026-11-17' }, NOW)
            const body = dashboardFixture('haem-chem', range, previousRange, defaultFigures(8))
            return new Promise<Response>((resolve) => {
              release = () => resolve(jsonResponse(200, body))
            })
          },
        })
        const { router } = await openDashboard('/d/haem-chem')
        await tile('Tests completed')
        expect(screen.getByText(note)).toBeVisible()

        hold = true
        await router.navigate({
          to: '/d/$dept',
          params: { dept: 'haem-chem' },
          search: { range: 'custom', from: '2026-11-10', to: '2026-11-17' },
        })
        expect(
          await screen.findByText(/^Showing 20 Oct – 18 Nov 2026 while the figures for /),
        ).toBeVisible()
        // The 30 days ending today are still on screen: the line stays.
        expect(screen.getByText(note)).toBeVisible()

        release?.()
        await waitFor(() => expect(screen.queryByText(/^Showing /)).toBeNull())
        expect(screen.queryByText(note)).toBeNull()
      })
    })

    it('says when there is nothing to compare with or no data', async () => {
      asUser('haemchem.head', {
        figures: (days) => ({
          ...defaultFigures(days),
          volume: 0,
          previousVolume: 0,
          rateNumerator: 0,
          rateDenominator: 0,
          previousRateNumerator: 0,
          previousRateDenominator: 0,
          tatMedian: null,
          tatP90: null,
          tatN: 0,
          previousTatMedian: null,
          qc: { runs: 0, accepted: 0, warning: 0, rejected: 0, reviewOpen: 0, reviewClosed: 0 },
          qcViolations: () => [0, 0, 0],
        }),
      })
      await openDashboard('/d/haem-chem?range=7d')
      // No tests in either period: said in words, like the tiles beside it (S2.8a UI review).
      const volume = await tile('Tests completed')
      expect(within(volume).getByText('No tests')).toHaveClass('text-base')
      expect(volume).toHaveTextContent('Choose another time range.')
      expect(volume).not.toHaveTextContent('no change')
      // n = 0: the rate and turnaround are suppressed, never shown as 0.
      const abnormal = await tile('Abnormal results')
      expect(abnormal).toHaveTextContent('No tests')
      expect(abnormal).not.toHaveTextContent('0.0%')
      expect(await tile('Median turnaround time')).toHaveTextContent('No results released')
      const qc = await tile('QC status')
      expect(within(qc).getByText('No QC runs')).toHaveClass('text-base')
      expect(qc).toHaveTextContent(
        'None recorded in 12 Nov – 18 Nov 2026. Choose another time range.',
      )
      expect(abnormal).toHaveTextContent('Choose another time range.')
      // Each chart says what is missing and what to do.
      expect(
        screen.getByText('No tests in 12 Nov – 18 Nov 2026. Choose another time range.'),
      ).toBeVisible()
      expect(
        screen.getByText('No results in 12 Nov – 18 Nov 2026. Choose another time range.'),
      ).toBeVisible()
      expect(
        screen.getByText('No results released in 12 Nov – 18 Nov 2026. Choose another time range.'),
      ).toBeVisible()
      expect(
        screen.getByText('No QC readings in 12 Nov – 18 Nov 2026. Choose another time range.'),
      ).toBeVisible()
      expect(screen.queryByRole('img')).not.toBeInTheDocument()
    })
  })

  describe('time range in the URL', () => {
    it('this quarter and this year: kept in the URL by name, sent to the API, compared with as many days before (S2.15)', async () => {
      const backend = asUser('haemchem.entry')
      const { router, user } = await openDashboard('/d/haem-chem')
      expect(await tile('Tests completed')).toHaveTextContent('1,200')

      // 1 Oct – 18 Nov: 49 days, compared with the 49 days before 1 Oct.
      await user.click(screen.getByRole('button', { name: 'This quarter' }))
      await waitFor(() => expect(router.state.location.search).toEqual({ range: 'quarter' }))
      expect(router.state.location.searchStr).toBe('?range=quarter')
      await waitFor(async () =>
        expect(await tile('Tests completed')).toHaveTextContent('1,960up 11.1% vs 13 Aug – 30 Sep'),
      )
      expect(screen.getByRole('button', { name: 'This quarter' })).toHaveAttribute(
        'aria-pressed',
        'true',
      )
      expect(document.querySelector('[data-slot="time-range-resolved"]')).toHaveTextContent(
        '1 Oct – 18 Nov 2026 (49 days)',
      )

      // 1 Jan – 18 Nov: 322 days, compared with the 322 days that end on 31 Dec 2025.
      await user.click(screen.getByRole('button', { name: 'This year' }))
      await waitFor(() => expect(router.state.location.search).toEqual({ range: 'year' }))
      await waitFor(async () => expect(await tile('Tests completed')).toHaveTextContent('12,880'))
      expect(await tile('Tests completed')).toHaveTextContent('vs 13 Feb – 31 Dec 2025')

      expect(dashboardRequests(backend).map((request) => request.query)).toEqual([
        { range: '30d' },
        { range: 'quarter' },
        { range: 'year' },
      ])

      // Back keeps the quarter, from the address alone.
      router.history.back()
      await waitFor(() => expect(router.state.location.search).toEqual({ range: 'quarter' }))
      await waitFor(async () => expect(await tile('Tests completed')).toHaveTextContent('1,960'))
    })

    it('names this quarter’s figures while they load (S2.15)', async () => {
      let release: (() => void) | undefined
      asUser('haemchem.entry', {
        dashboard: (request) => {
          if (new URL(request.url).searchParams.get('range') !== 'quarter') return undefined
          const { range, previousRange } = periods({ range: 'quarter' }, NOW)
          const body = dashboardFixture('haem-chem', range, previousRange, defaultFigures(49))
          return new Promise<Response>((resolve) => {
            release = () => resolve(jsonResponse(200, body))
          })
        },
      })
      const { user } = await openDashboard('/d/haem-chem')
      expect(await tile('Tests completed')).toHaveTextContent('1,200')
      await user.click(screen.getByRole('button', { name: 'This quarter' }))
      expect(
        await screen.findByText('Showing 20 Oct – 18 Nov 2026 while this quarter’s figures load.'),
      ).toBeVisible()
      release?.()
      await waitFor(async () => expect(await tile('Tests completed')).toHaveTextContent('1,960'))
      expect(screen.queryByText(/while this quarter’s figures load/)).toBeNull()
    })

    it('changing the range updates the URL, the request, the query key and the numbers', async () => {
      const backend = asUser('haemchem.entry')
      const { router, user, queryClient } = await openDashboard('/d/haem-chem')
      expect(await tile('Tests completed')).toHaveTextContent('1,200')
      // The default range stays out of the address.
      expect(router.state.location.searchStr).toBe('')

      await user.click(screen.getByRole('button', { name: '7 days' }))
      await waitFor(() => expect(router.state.location.search).toEqual({ range: '7d' }))
      await waitFor(async () => expect(await tile('Tests completed')).toHaveTextContent('280'))
      expect(await tile('Tests completed')).toHaveTextContent('vs 5 Nov – 11 Nov')

      await user.click(screen.getByRole('button', { name: '90 days' }))
      await waitFor(() => expect(router.state.location.search).toEqual({ range: '90d' }))
      await waitFor(async () => expect(await tile('Tests completed')).toHaveTextContent('3,600'))

      // Back to the default: 30 days is left out of the URL.
      await user.click(screen.getByRole('button', { name: '30 days' }))
      await waitFor(() => expect(router.state.location.searchStr).toBe(''))
      await waitFor(async () => expect(await tile('Tests completed')).toHaveTextContent('1,200'))

      // 30 days again comes from the cache: no new request.
      expect(dashboardRequests(backend).map((request) => request.query)).toEqual([
        { range: '30d' },
        { range: '7d' },
        { range: '90d' },
      ])
      // One cache entry per department and period.
      for (const range of ['30d', '7d', '90d'] as const) {
        expect(
          queryClient.getQueryData(dashboardKeys.dashboard('haem-chem', { range })),
        ).toBeDefined()
      }
      expect(dashboardKeys.dashboard('haem-chem', { range: '7d' })).not.toEqual(
        dashboardKeys.dashboard('haem-chem', { range: '90d' }),
      )
      expect(dashboardKeys.dashboard('haem-chem', { range: '7d' })).not.toEqual(
        dashboardKeys.dashboard('serology', { range: '7d' }),
      )
    })

    it('sends a custom range from the URL as from and to', async () => {
      const backend = asUser('haemchem.entry')
      await openDashboard('/d/haem-chem?range=custom&from=2026-10-01&to=2026-10-31')
      expect(await tile('Tests completed')).toHaveTextContent('1,240')
      expect(await tile('Tests completed')).toHaveTextContent('vs 31 Aug – 30 Sep')
      expect(dashboardRequests(backend)[0]?.query).toEqual({ from: '2026-10-01', to: '2026-10-31' })
    })

    it('falls back to 30 days for a URL range before 2000, which the API refuses (S2.8a review)', async () => {
      const backend = asUser('haemchem.entry')
      await openDashboard('/d/haem-chem?range=custom&from=1999-01-01&to=1999-01-31')
      expect(await tile('Tests completed')).toHaveTextContent('1,200')
      expect(dashboardRequests(backend)[0]?.query).toEqual({ range: '30d' })
    })

    it('keeps a URL range starting on 1 Jan 2000', async () => {
      const backend = asUser('haemchem.entry')
      await openDashboard('/d/haem-chem?range=custom&from=2000-01-01&to=2000-01-31')
      await tile('Tests completed')
      expect(dashboardRequests(backend)[0]?.query).toEqual({
        from: '2000-01-01',
        to: '2000-01-31',
      })
    })

    it('names the year of a comparison period in another year (S2.8a UI review)', async () => {
      asUser('haemchem.entry')
      await openDashboard('/d/haem-chem?range=custom&from=2025-01-01&to=2025-01-31')
      expect(await tile('Tests completed')).toHaveTextContent('vs 1 Dec – 31 Dec 2024')
      // The chart's dashed line says which window it is, with its year.
      const chart = await drawnChart('Tests completed per day')
      expect(
        within(chart).getByText(
          'Dashed line: 5 weeks earlier (27 Nov – 27 Dec 2024), shifted by whole weeks so weekdays line up.',
        ),
      ).toBeVisible()
    })

    it('falls back to 30 days for an unusable range in the URL', async () => {
      const backend = asUser('haemchem.entry')
      await openDashboard('/d/haem-chem?range=custom&from=2026-12-01&to=2026-12-31')
      expect(await tile('Tests completed')).toHaveTextContent('1,200')
      expect(dashboardRequests(backend)[0]?.query).toEqual({ range: '30d' })
      expect(screen.getByRole('button', { name: '30 days' })).toHaveAttribute(
        'aria-pressed',
        'true',
      )
    })

    it('follows back and forward', async () => {
      asUser('haemchem.entry')
      const { router, user } = await openDashboard('/d/haem-chem')
      await user.click(await screen.findByRole('button', { name: '7 days' }))
      await waitFor(async () => expect(await tile('Tests completed')).toHaveTextContent('280'))
      router.history.back()
      await waitFor(async () => expect(await tile('Tests completed')).toHaveTextContent('1,200'))
      expect(screen.getByRole('button', { name: '30 days' })).toHaveAttribute(
        'aria-pressed',
        'true',
      )
    })

    it('links to the results with the same range', async () => {
      asUser('haemchem.entry')
      await openDashboard('/d/haem-chem?range=7d')
      const main = screen.getByRole('main')
      expect(within(main).getByRole('link', { name: 'View results' })).toHaveAttribute(
        'href',
        '/d/haem-chem/results?range=7d',
      )
      expect(within(main).getByRole('link', { name: 'Enter result' })).toHaveAttribute(
        'href',
        '/d/haem-chem/results/new',
      )
    })
  })

  describe('volume chart', () => {
    /** Figures with no tests at all (an empty period). */
    const noTests = (days: number) => ({
      ...defaultFigures(days),
      volume: 0,
      previousVolume: 0,
      rateNumerator: 0,
      rateDenominator: 0,
      previousRateNumerator: 0,
      previousRateDenominator: 0,
      tatMedian: null,
      tatP90: null,
      tatN: 0,
      previousTatMedian: null,
    })
    /** The volume panel: whatever holds its heading (a chart, its placeholder or a message). */
    const volumePanel = () =>
      screen
        .getByRole('heading', { level: 2, name: 'Tests completed per day' })
        .closest('section, figure') as HTMLElement
    /** Comparison requests answer at once until held; held ones wait for release. */
    function comparisonGate() {
      let held = false
      const waiting: (() => void)[] = []
      return {
        hold: () => {
          held = true
        },
        release: () => {
          held = false
          waiting.splice(0).forEach((go) => go())
        },
        metric: () =>
          held
            ? new Promise<Response>((resolve) => {
                // Released: answered by the default handler's figures (a plain 30-day series).
                waiting.push(() => resolve(jsonResponse(500, problem(500, 'Released'))))
              })
            : undefined,
      }
    }
    /** January 2025 has no tests; every other period has the default figures. */
    const emptyJanuary = (request: Request) => {
      const url = new URL(request.url)
      if (url.searchParams.get('from') !== '2025-01-01') return undefined
      const { range, previousRange } = periods({ from: '2025-01-01', to: '2025-01-07' }, NOW)
      return jsonResponse(200, dashboardFixture('haem-chem', range, previousRange, noTests(7)))
    }

    it('populated to empty while the comparison is pending: the panel shows one period (S2.8a review)', async () => {
      const gate = comparisonGate()
      asUser('haemchem.entry', { metric: gate.metric, dashboard: emptyJanuary })
      const { router } = await openDashboard('/d/haem-chem?range=7d')
      await drawnChart('Tests completed per day')

      gate.hold()
      await router.navigate({
        to: '/d/$dept',
        params: { dept: 'haem-chem' },
        search: { range: 'custom', from: '2025-01-01', to: '2025-01-07' },
      })
      await waitFor(async () =>
        expect(await tile('Tests completed')).toHaveTextContent(/^Tests completedNo tests/),
      )
      await waitFor(() =>
        expect(volumePanel()).toHaveTextContent(
          'No tests in 1 Jan – 7 Jan 2025. Choose another time range.',
        ),
      )
      // Heading, dates and message all belong to the new, empty period.
      expect(within(volumePanel()).getByText('1 Jan – 7 Jan 2025')).toBeVisible()
      expect(volumePanel()).not.toHaveTextContent('12 Nov – 18 Nov 2026')
      gate.release()
    })

    it('empty to populated while the comparison is pending: no chart or dates of the empty period remain (S2.8a review)', async () => {
      const gate = comparisonGate()
      asUser('haemchem.entry', { metric: gate.metric, dashboard: emptyJanuary })
      const { router } = await openDashboard(
        '/d/haem-chem?range=custom&from=2025-01-01&to=2025-01-07',
      )
      await waitFor(() =>
        expect(volumePanel()).toHaveTextContent('No tests in 1 Jan – 7 Jan 2025.'),
      )

      gate.hold()
      await router.navigate({
        to: '/d/$dept',
        params: { dept: 'haem-chem' },
        search: { range: '7d' },
      })
      await waitFor(async () => expect(await tile('Tests completed')).toHaveTextContent('280'))
      // The new period's frame, waiting for its comparison: its own dates, nothing of January.
      await waitFor(() => expect(volumePanel()).toHaveTextContent('Loading the chart…'))
      expect(within(volumePanel()).getByText('12 Nov – 18 Nov 2026')).toBeVisible()
      expect(volumePanel()).not.toHaveTextContent('2025')
      expect(volumePanel()).not.toHaveTextContent('No tests')
      expect(screen.queryByRole('img', { name: /^Tests completed per day, 1 Jan/ })).toBeNull()
      gate.release()
    })

    it('keeps the KPI tiles in one period while new figures load', async () => {
      let hold = false
      let release: (() => void) | undefined
      asUser('haemchem.entry', {
        dashboard: (request) => {
          if (!hold || new URL(request.url).searchParams.get('range') !== '7d') return undefined
          const { range, previousRange } = periods({ range: '7d' }, NOW)
          const body = dashboardFixture('haem-chem', range, previousRange, defaultFigures(7))
          return new Promise<Response>((resolve) => {
            release = () => resolve(jsonResponse(200, body))
          })
        },
      })
      const { user } = await openDashboard('/d/haem-chem')
      expect(await tile('Tests completed')).toHaveTextContent('1,200')

      hold = true
      await user.click(screen.getByRole('button', { name: '7 days' }))
      // The period shown is named while the requested one loads (S2.8a UI review round 2).
      expect(
        await screen.findByText('Showing 20 Oct – 18 Nov 2026 while the 7-day figures load.'),
      ).toBeVisible()
      expect(screen.getByRole('region', { name: 'Key figures' })).toHaveAttribute(
        'aria-busy',
        'true',
      )
      const chart = await drawnChart('Tests completed per day')
      expect(chart).toHaveAttribute('aria-busy', 'true')
      expect(within(chart).getByText('Updating the chart…')).toBeVisible()
      expect(within(chart).getByText('20 Oct – 18 Nov 2026')).toBeVisible()
      // Every tile still shows the 30-day figures with their own comparison window.
      expect(await tile('Tests completed')).toHaveTextContent('1,200up 11.1% vs 20 Sep – 19 Oct')
      expect(await tile('Abnormal results')).toHaveTextContent('vs 20 Sep – 19 Oct')
      expect(await tile('Median turnaround time')).toHaveTextContent('vs 20 Sep – 19 Oct')

      release?.()
      await waitFor(async () =>
        expect(await tile('Tests completed')).toHaveTextContent('280up 11.1% vs 5 Nov – 11 Nov'),
      )
      expect(await tile('Abnormal results')).toHaveTextContent('vs 5 Nov – 11 Nov')
      expect(screen.queryByText(/while the 7-day figures load/)).toBeNull()
      expect(
        screen.getByText(
          'Figures for 12 Nov – 18 Nov 2026, today so far. Updated 18 Nov 2026, 12:00.',
        ),
      ).toBeVisible()
      expect(screen.getByRole('region', { name: 'Key figures' })).not.toHaveAttribute('aria-busy')
      await waitFor(async () =>
        expect(await drawnChart('Tests completed per day')).not.toHaveAttribute('aria-busy'),
      )
      expect(screen.queryByText('Updating the chart…')).toBeNull()
    })

    it('draws daily volume against the same weekdays 5 weeks earlier, through the chart wrapper', async () => {
      const backend = asUser('haemchem.entry')
      await openDashboard('/d/haem-chem')
      const chart = await drawnChart('Tests completed per day')
      expect(within(chart).getByText('20 Oct – 18 Nov 2026')).toBeVisible()
      expect(within(chart).getByRole('img')).toHaveAccessibleName(
        'Tests completed per day, 20\u00a0Oct\u00a0– 18\u00a0Nov\u00a02026',
      )
      expect(volumeRequests(backend)).toEqual([
        {
          path: '/api/v1/metrics/results.volume',
          query: { department: 'haem-chem', from: '2026-09-15', to: '2026-10-14', groupBy: 'day' },
        },
      ])
      expect(
        within(chart).getByText(
          'Dashed line: 5 weeks earlier (15 Sep – 14 Oct), shifted by whole weeks so weekdays line up.',
        ),
      ).toBeVisible()
      // One note names the window; the legend is a short key (S2.8a UI review).
      expect(within(chart).queryAllByText(/weekdays/)).toHaveLength(1)
      // The data table under the chart has every day, today marked "so far".
      const table = within(chart).getByRole('table', { hidden: true })
      expect(within(table).getAllByRole('row', { hidden: true })).toHaveLength(31)
    })

    it('does not ask for a comparison window that lies before the data, and says so at once (S2.16)', async () => {
      // The data starts on 20 Oct: the chart's comparison window (15 Sep – 14 Oct) is before it.
      const backend = asUser('haemchem.entry', {
        figures: (days) => ({ ...defaultFigures(days), dataFrom: () => '2026-10-20' }),
      })
      await openDashboard('/d/haem-chem')
      const chart = await drawnChart('Tests completed per day')
      expect(
        within(chart).getByText(
          (_, element) =>
            element?.tagName === 'LI' &&
            (element.textContent ?? '').replace(/\s/g, ' ') ===
              'No data for 15 Sep – 14 Oct to compare.',
        ),
      ).toBeVisible()
      expect(within(chart).queryByText(/^Dashed line/)).toBeNull()
      expect(volumeRequests(backend)).toEqual([])
    })

    it('draws no dashed line when there is no stored result at all (dataFrom null, S2.16)', async () => {
      const backend = asUser('haemchem.entry', {
        figures: (days) => ({ ...defaultFigures(days), dataFrom: () => null }),
      })
      await openDashboard('/d/haem-chem')
      const chart = await drawnChart('Tests completed per day')
      expect(within(chart).queryByText(/^Dashed line/)).toBeNull()
      expect(chart).toHaveTextContent('No data for 15 Sep – 14 Oct to compare.')
      expect(volumeRequests(backend)).toEqual([])
    })

    it('keeps the drawn chart on screen while the next period loads (S2.8a UI review)', async () => {
      let hold = false
      let release: (() => void) | undefined
      asUser('haemchem.entry', {
        metric: () => {
          if (!hold) return undefined
          return new Promise<Response>((resolve) => {
            release = () => {
              hold = false
              resolve(jsonResponse(500, problem(500, 'Internal Server Error')))
            }
          })
        },
      })
      const { user } = await openDashboard('/d/haem-chem?range=7d')
      const drawn = await drawnChart('Tests completed per day')
      expect(within(drawn).getByText('12 Nov – 18 Nov 2026')).toBeVisible()

      hold = true
      await user.click(screen.getByRole('button', { name: '30 days' }))
      expect(await tile('Tests completed')).toHaveTextContent('1,200')
      // The new figures are in, the new comparison is not: the same chart stays drawn,
      // still labelled with its own period, and nothing shows "Loading the chart".
      expect(screen.getByRole('figure', { name: 'Tests completed per day' })).toBe(drawn)
      expect(within(drawn).getByText('12 Nov – 18 Nov 2026')).toBeVisible()
      expect(drawn).toHaveAttribute('aria-busy', 'true')
      expect(within(drawn).getByText('Updating the chart…')).toBeVisible()
      expect(screen.queryByText('Loading the chart…')).toBeNull()
      release?.()
    })

    it('draws a range over 31 days per week and says so in the title', async () => {
      asUser('haemchem.entry')
      await openDashboard('/d/haem-chem?range=90d')
      expect(await drawnChart('Tests completed per week')).toBeVisible()
    })

    it('draws the chart without the comparison if it cannot be loaded', async () => {
      asUser('haemchem.entry', {
        metric: () => jsonResponse(500, problem(500, 'Internal Server Error')),
      })
      await openDashboard('/d/haem-chem')
      // The comparison is retried once (about 1 s) before the chart is drawn without it.
      expect(await drawnChart('Tests completed per day')).toBeVisible()
      expect(
        await screen.findByText(
          'The comparison period could not be loaded, so only this period is shown.',
        ),
      ).toBeVisible()
    })

    it('draws Serology tests by region as bars, with the test name', async () => {
      const backend = asUser('serology.entry')
      await openDashboard('/d/serology')
      const chart = await drawnChart('Dengue IgM tests by region')
      const table = within(chart).getByRole('table', { hidden: true })
      expect(
        within(table)
          .getAllByRole('columnheader', { hidden: true })
          .map((th) => th.textContent),
      ).toEqual(['Region', 'Dengue IgM tests (count)'])
      expect(within(table).getByText('Region 4')).toBeInTheDocument()
      // Region bars need no comparison window.
      expect(volumeRequests(backend)).toEqual([])
    })
  })

  describe('positivity, rates and turnaround (S2.8b)', () => {
    /** The figure of a drawn chart, with its data table opened. */
    async function chartWithTable(title: string) {
      const chart = await drawnChart(title)
      await userEvent
        .setup()
        .click(within(chart).getByRole('button', { name: `Show data table: ${title}` }))
      return { chart, table: within(chart).getByRole('table') }
    }

    it('draws Serology positivity by week with its 95% band, gaps and hollow markers explained', async () => {
      asUser('serology.entry', {
        figures: (days) => ({
          ...defaultFigures(days),
          // 20 Oct – 18 Nov: weeks of 19 Oct (part), 26 Oct, 2 Nov (no eligible result),
          // 9 Nov (20, under 30) and 16 Nov (this week so far).
          weekRate: ({ days: inWeek, index }) =>
            index === 2 ? [0, 0] : index === 3 ? [3, 20] : [inWeek, inWeek * 8],
        }),
      })
      await openDashboard('/d/serology')
      const { chart, table } = await chartWithTable('Dengue IgM positivity by week')
      expect(within(chart).getByText('20 Oct – 18 Nov 2026')).toBeVisible()
      expect(
        within(chart).getByText(
          'Hollow marker: read with care, fewer than 30 eligible results that week.',
        ),
      ).toBeVisible()
      expect(within(chart).getByText('Gaps show weeks with no eligible results.')).toBeVisible()
      expect(
        within(table)
          .getAllByRole('columnheader')
          .map((th) => th.textContent),
      ).toEqual([
        'Week starting',
        'Eligible results (count)',
        'Positive (count)',
        'Positivity (%)',
        '95% confidence interval (%)',
        'Note',
      ])
      const rows = within(table).getAllByRole('row').slice(1)
      // The week with no eligible result is a gap, never 0%.
      expect(rows[2]).toHaveTextContent('No eligible results')
      expect(rows[2]).not.toHaveTextContent('0.0%')
      expect(rows[3]).toHaveTextContent('15.0%')
      expect(rows[3]).toHaveTextContent('10.0% to 20.0%')
      expect(rows[3]).toHaveTextContent('Low confidence')
      // Part weeks are listed and stated, not plotted (S2.7 rule for weekly charts).
      expect(rows[0]).toHaveTextContent('19 Oct 2026 (part week, 6 of 7 days)')
      expect(rows[4]).toHaveTextContent('16 Nov 2026 (part week, 3 of 7 days, so far)')
      expect(
        within(chart).getByText(
          'Week starting 16 Nov 2026 (3 of 7 days, so far), not plotted: 12.5% (95% confidence interval 7.5% to 17.5%) from 24 eligible results.',
        ),
      ).toBeVisible()
    })

    it('over 7 days, shows the weekly charts’ figures in words instead of an empty grid (S2.8b UI review)', async () => {
      asUser('serology.entry')
      await openDashboard('/d/serology?range=7d')
      for (const title of [
        'Dengue IgM positivity by week',
        'Turnaround time by week (median and 90th percentile)',
      ]) {
        const figure = await screen.findByRole('figure', { name: title })
        await waitFor(() => expect(within(figure).getByText(NEEDS_WHOLE_WEEK)).toBeVisible())
        // The period's own dates, no ECharts grid, the drawing area's reserved height.
        expect(within(figure).getByText('12 Nov – 18 Nov 2026')).toBeVisible()
        expect(within(figure).queryByRole('img')).toBeNull()
        expect(figure.querySelector('svg')).toBeNull()
        expect(figure.querySelector('[data-slot="chart-area"]')).toHaveClass(CHART_HEIGHTS.default)
        // The data table and the part-week notes stay.
        expect(
          within(figure).getByRole('button', { name: `Show data table: ${title}` }),
        ).toBeVisible()
        expect(within(figure).getAllByText(/, not plotted: /)).toHaveLength(2)
      }
      const positivity = screen.getByRole('figure', { name: 'Dengue IgM positivity by week' })
      expect(positivity).toHaveTextContent(/Dengue IgM positivity for the whole period: \d+\.\d%/)
      const turnaround = screen.getByRole('figure', {
        name: 'Turnaround time by week (median and 90th percentile)',
      })
      expect(turnaround).toHaveTextContent(
        /Turnaround for the whole period: median \d+\.\d hours, 90th percentile \(P90\) \d+\.\d hours/,
      )
    })

    it('draws positivity and abnormal results by test as bars', async () => {
      asUser('serology.entry')
      await openDashboard('/d/serology')
      const { table } = await chartWithTable('Positivity by test')
      expect(within(table).getByRole('rowheader', { name: 'Dengue IgM ELISA' })).toBeVisible()
      expect(within(table).getAllByRole('columnheader')[0]).toHaveTextContent('Test')
      expect(
        within(table).getByRole('columnheader', { name: '95% confidence interval (%)' }),
      ).toBeVisible()
      resetSession()
      asUser('haemchem.entry')
      await openDashboard('/d/haem-chem')
      const abnormal = await chartWithTable('Abnormal results by test')
      expect(
        within(abnormal.table).getByRole('columnheader', { name: 'Abnormal results (%)' }),
      ).toBeVisible()
      expect(within(abnormal.table).queryByRole('columnheader', { name: /confidence/ })).toBeNull()
    })

    it('draws turnaround as median and P90 lines in hours, asking for the P90 of the same weeks', async () => {
      const backend = asUser('haemchem.entry')
      await openDashboard('/d/haem-chem')
      const { chart, table } = await chartWithTable(
        'Turnaround time by week (median and 90th percentile)',
      )
      expect(within(chart).getByText('20 Oct – 18 Nov 2026')).toBeVisible()
      expect(
        metricRequests(backend).filter((request) => request.path.endsWith('/results.tat_p90')),
      ).toEqual([
        {
          path: '/api/v1/metrics/results.tat_p90',
          query: { department: 'haem-chem', from: '2026-10-20', to: '2026-11-18', groupBy: 'week' },
        },
      ])
      expect(
        within(table)
          .getAllByRole('columnheader')
          .map((th) => th.textContent),
      ).toEqual([
        'Week starting',
        'Results released (count)',
        'Median (hours)',
        '90th percentile (P90) (hours)',
      ])
      // Week 1: median 300 + 6 minutes = 5.1 hours, P90 546 minutes = 9.1 hours.
      expect(within(table).getAllByRole('row')[2]).toHaveTextContent(/5\.1.*9\.1/)
    })

    it('draws the median alone, under its own title, when the P90 cannot be loaded', async () => {
      asUser('haemchem.entry', {
        p90: () => jsonResponse(500, problem(500, 'Internal Server Error')),
      })
      await openDashboard('/d/haem-chem')
      // The P90 is retried once (about 1 s) before the median is drawn alone.
      const chart = await drawnChart('Turnaround time by week (median and 90th percentile)')
      expect(chart).toBeVisible()
      expect(
        await screen.findByText(
          'The 90th percentile could not be loaded, so only the median is shown.',
        ),
      ).toBeVisible()
      // The configured title is kept (no title of the browser's own); the table has the median only.
      await userEvent.setup().click(
        within(chart).getByRole('button', {
          name: `Show data table: Turnaround time by week (median and 90th percentile)`,
        }),
      )
      expect(
        within(within(chart).getByRole('table'))
          .getAllByRole('columnheader')
          .map((th) => th.textContent),
      ).toEqual(['Week starting', 'Results released (count)', 'Median (hours)'])
    })

    it('counts whole tests on the volume axis and keeps the legend a short key', async () => {
      asUser('haemchem.entry')
      await openDashboard('/d/haem-chem?range=7d')
      const chart = await drawnChart('Tests completed per day')
      // The legend is drawn in the SVG: the comparison's key, without its dates.
      await waitFor(() =>
        expect(chart.querySelector('svg')).toHaveTextContent('Tests completed1 week earlier'),
      )
      expect(chart.querySelector('svg')).not.toHaveTextContent('Same weekdays')
    })
  })

  describe('latest results (S2.8b)', () => {
    const serologyResult = (n: number, receivedAt: string) =>
      resultFixture({
        id: `0193a1b2-0000-7000-8000-${String(700 + n).padStart(12, '0')}`,
        accessionNo: `NPHRL-261118-${String(n).padStart(4, '0')}`,
        department: 'serology',
        test: 'dengue_igm',
        testName: 'Dengue IgM ELISA',
        resultType: 'qualitative',
        unit: null,
        valueNumeric: null,
        interpretation: n % 2 ? 'POSITIVE' : 'NEGATIVE',
        flags: [],
        attributes: { result: n % 2 ? 'POSITIVE' : 'NEGATIVE', od_value: 0.5, kit_lot: 'IGM-2611' },
        receivedAt,
        releasedAt: null,
      })
    const results = [
      ...Array.from({ length: 12 }, (_, n) =>
        serologyResult(n + 1, new Date(Date.UTC(2026, 10, 17, 12, n)).toISOString()),
      ),
      // Received before the period: never listed for it.
      serologyResult(99, '2026-10-01T12:00:00Z'),
    ]

    it('lists the 10 newest results of the period with what the Results page shows, and no more', async () => {
      const backend = asUser('serology.entry', { results })
      await openDashboard('/d/serology')
      const panel = await screen.findByRole('region', { name: 'Latest results' })
      expect(within(panel).getByText('20 Oct – 18 Nov 2026')).toBeVisible()
      const table = await within(panel).findByRole('table')
      expect(
        within(table)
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
      // The same column help as the Results page (S2.16), seen and as the headers' descriptions.
      const released =
        'When the result was released. Not released: the result has not been released yet.'
      const status =
        'Entered: the result has been entered. In this version, entering a result also releases it, unless Released says Not released.'
      expect(table.querySelector('caption [data-slot="results-column-help"]')).toHaveTextContent(
        `Released${released}Status${status}`,
      )
      const headers = within(table).getAllByRole('columnheader')
      expect(headers.find((th) => th.textContent === 'Released')).toHaveAccessibleDescription(
        released,
      )
      expect(headers.find((th) => th.textContent === 'Status')).toHaveAccessibleDescription(status)
      const rows = within(table).getAllByRole('row').slice(1)
      expect(rows).toHaveLength(10)
      // Newest first, linked to the result by its internal id.
      const first = within(rows[0]!).getByRole('link', {
        name: 'NPHRL-261118-0012, Dengue IgM ELISA',
      })
      expect(first).toHaveAttribute(
        'href',
        expect.stringContaining('/d/serology/results/0193a1b2-'),
      )
      expect(rows[0]).toHaveTextContent('Negative')
      expect(
        within(table).getByText(/most recently received of 12 results in 20 Oct – 18 Nov 2026/),
      ).toBeInTheDocument()
      // Nothing about the patient: no patient code, sex, age band or region.
      expect(panel).not.toHaveTextContent(/P-[0-9A-Z]{6}|Patient|Sex|Age|Region/)
      // The same request as the Results page: department, period, 10 newest.
      const listed = sentRequests(backend)
        .map((request) => new URL(request.url))
        .filter((url) => url.pathname === '/api/v1/results')
        .map((url) => Object.fromEntries(url.searchParams))
      expect(listed).toEqual([
        {
          department: 'serology',
          from: '2026-10-20T04:00:00.000Z',
          to: '2026-11-19T04:00:00.000Z',
          size: '10',
          sort: 'receivedAt,desc',
        },
      ])
      expect(within(panel).getByRole('link', { name: 'View all results' })).toHaveAttribute(
        'href',
        '/d/serology/results',
      )
    })

    it('shows a retired test’s results in words too (S2.15)', async () => {
      const retired = resultFixture({
        id: '0193a1b2-0000-7000-8000-000000000799',
        accessionNo: 'NPHRL-261118-0099',
        department: 'serology',
        test: 'hiv_screen',
        testName: 'HIV screen',
        resultType: 'qualitative',
        unit: null,
        valueNumeric: null,
        interpretation: 'NON_REACTIVE',
        flags: [],
        attributes: { method: 'ELISA', result: 'NON_REACTIVE', kit_lot: 'HIV-2611' },
        receivedAt: '2026-11-18T12:30:00Z',
        releasedAt: null,
      })
      asUser('serology.entry', { results: [retired, ...results] })
      await openDashboard('/d/serology')
      const panel = await screen.findByRole('region', { name: 'Latest results' })
      const table = await within(panel).findByRole('table')
      const rows = within(table).getAllByRole('row').slice(1)
      expect(rows).toHaveLength(10)
      within(rows[0]!).getByRole('link', { name: 'NPHRL-261118-0099, HIV screen' })
      expect(rows[0]).toHaveTextContent('Non-reactive')
      expect(rows[0]).not.toHaveTextContent('NON_REACTIVE')
    })

    it('says when the period has no results', async () => {
      asUser('serology.entry', { results: [] })
      await openDashboard('/d/serology?range=7d')
      const panel = await screen.findByRole('region', { name: 'Latest results' })
      expect(
        await within(panel).findByText(
          'No results received in 12 Nov – 18 Nov 2026. Choose another time range.',
        ),
      ).toBeVisible()
      expect(within(panel).queryByRole('table')).toBeNull()
      // Nothing is listed, so nothing is said about how many could be (S2.8b UI review).
      expect(within(panel).queryByText(/Up to 10 results/)).toBeNull()
    })

    it('says "on" a single day and "in" a longer period (S2.16 browser review)', async () => {
      asUser('serology.entry', { results })
      await openDashboard('/d/serology?range=custom&from=2026-11-17&to=2026-11-17')
      const panel = await screen.findByRole('region', { name: 'Latest results' })
      expect(
        await within(panel).findByText(
          'The 10 most recently received of 12 results on 17 Nov 2026, newest first.',
        ),
      ).toBeInTheDocument()
      expect(within(panel).queryByText(/ in 17 Nov 2026/)).toBeNull()
    })

    it('says "on" a single day when it has no results (S2.16 browser review)', async () => {
      asUser('serology.entry', { results: [] })
      await openDashboard('/d/serology?range=custom&from=2026-11-17&to=2026-11-17')
      const panel = await screen.findByRole('region', { name: 'Latest results' })
      expect(
        await within(panel).findByText(
          'No results received on 17 Nov 2026. Choose another time range.',
        ),
      ).toBeVisible()
    })

    it.each([
      ['/d/serology?range=7d', { range: '7d' as const }],
      [
        '/d/serology?range=custom&from=2026-11-17&to=2026-11-17',
        { range: 'custom' as const, from: '2026-11-17', to: '2026-11-17' },
      ],
    ])(
      'says what the Results page says for the same range with no results, %s (S3.6)',
      async (path, search) => {
        asUser('serology.entry', { results: [] })
        await openDashboard(path)
        const panel = await screen.findByRole('region', { name: 'Latest results' })
        const empty = await within(panel).findByText(/^No results received /)
        // The Results page's empty state, for the range label that page resolves from its URL.
        const onResultsPage = emptyRangeText(
          undefined,
          undefined,
          resolveTimeRange(search, NOW).label,
        )
        expect(asRead(empty.textContent ?? '')).toBe(asRead(onResultsPage))
      },
    )

    it('keeps the rows of one period, named as such, while the next period loads', async () => {
      let hold = false
      const waiting: (() => void)[] = []
      const backend = asUser('serology.entry', {
        results,
        resultsList: () =>
          hold
            ? new Promise<Response>((resolve) =>
                waiting.push(() =>
                  resolve(
                    jsonResponse(200, {
                      items: [],
                      size: 10,
                      totalItems: 0,
                      nextCursor: null,
                      previousCursor: null,
                    }),
                  ),
                ),
              )
            : undefined,
      })
      const { user } = await openDashboard('/d/serology')
      const panel = await screen.findByRole('region', { name: 'Latest results' })
      await within(panel).findByRole('table')
      hold = true
      await user.click(screen.getByRole('button', { name: '7 days' }))
      await waitFor(() => expect(panel).toHaveAttribute('aria-busy', 'true'))
      // The rows on screen are still the 30 days', and the panel says so.
      expect(within(panel).getByText('20 Oct – 18 Nov 2026')).toBeVisible()
      expect(within(panel).getByRole('status')).toHaveTextContent('Updating the table…')
      expect(within(panel).getAllByRole('row')).toHaveLength(11)
      hold = false
      waiting.splice(0).forEach((go) => go())
      await waitFor(() => expect(within(panel).getByText('12 Nov – 18 Nov 2026')).toBeVisible())
      expect(panel).not.toHaveAttribute('aria-busy')
      expect(dashboardRequests(backend).at(-1)?.query).toEqual({ range: '7d' })
    })

    it('is left out for a user who may not read the department’s results', async () => {
      const dashboardOnly: Me = {
        ...ME_FIXTURES['serology.entry'],
        username: 'dashboard.only',
        departments: [{ code: 'serology', name: 'Serology', permissions: ['DASHBOARD_READ'] }],
      }
      const backend = asMe(dashboardOnly, { results })
      await openDashboard('/d/serology')
      await tile('Tests completed')
      expect(screen.queryByRole('region', { name: 'Latest results' })).toBeNull()
      expect(
        sentRequests(backend).filter(
          (request) => new URL(request.url).pathname === '/api/v1/results',
        ),
      ).toEqual([])
    })

    // M1.20 (Amendment 17): a paging request written in a form no pattern of the source scan sees
    // (a query built in a variable, the name taken from the refusal) fails here as on the API,
    // before a test's own answer of the list.
    it.each([
      ['a page number', '2'],
      ['an empty value', ''],
    ])(
      'the fake refuses a page number sent through the API client, %s: a 400 on that field with the API’s text',
      async (_, nextPage) => {
        let ownAnswerAsked = false
        const backend = asUser('serology.entry', {
          results,
          resultsList: () => {
            ownAnswerAsked = true
            return undefined
          },
        })
        const query = { department: 'serology', [OFFSET_PAGE_REFUSED.field]: nextPage }
        const { data, error, response } = await api.GET('/api/v1/results', { params: { query } })
        // The parameter left the client, with its value.
        expect(
          sentRequests(backend)
            .map((request) => new URL(request.url))
            .filter((url) => url.pathname === '/api/v1/results')
            .map((url) => Object.fromEntries(url.searchParams)),
        ).toEqual([query])
        expect(response.status).toBe(400)
        expect(data).toBeUndefined()
        expect(error).toEqual({
          type: 'about:blank',
          title: 'Invalid request',
          status: 400,
          detail: 'Check the highlighted fields.',
          errors: [{ field: 'page', message: OFFSET_PAGE_REFUSED.message }],
        })
        expect(ownAnswerAsked).toBe(false)
      },
    )
  })

  describe('states', () => {
    it('shows a loading state until the figures arrive', async () => {
      let release: (() => void) | undefined
      asUser('haemchem.entry', {
        dashboard: () => {
          const { range, previousRange } = periods({ range: '30d' }, NOW)
          const body = dashboardFixture(
            'haem-chem',
            range,
            previousRange,
            defaultFigures(range.days),
          )
          return new Promise<Response>((resolve) => {
            release = () => resolve(jsonResponse(200, body))
          })
        },
      })
      await openDashboard('/d/haem-chem')
      expect(await screen.findByText('Loading the dashboard…')).toHaveAttribute('role', 'status')
      release?.()
      expect(await tile('Tests completed')).toHaveTextContent('1,200')
      expect(screen.queryByText('Loading the dashboard…')).not.toBeInTheDocument()
    })

    it('says statistics are being prepared on a 503, and shows the figures once ready', async () => {
      let preparing = true
      const backend = asUser('haemchem.entry', {
        dashboard: () =>
          preparing
            ? jsonResponse(503, problem(503, 'Statistics are being prepared'), {
                'Retry-After': '10',
              })
            : undefined,
      })
      const { queryClient } = await openDashboard('/d/haem-chem')
      expect(await screen.findByText('Statistics are being prepared')).toBeVisible()
      expect(screen.getByText(/This page tries again in 10 seconds\./)).toBeVisible()
      // No figures, no error wording, and no immediate retry storm.
      expect(screen.queryByRole('group', { name: 'Tests completed' })).not.toBeInTheDocument()
      expect(screen.queryByText('The dashboard could not be loaded.')).not.toBeInTheDocument()
      expect(dashboardRequests(backend)).toHaveLength(1)

      preparing = false
      await queryClient.refetchQueries({ queryKey: dashboardKeys.all('haem-chem') })
      expect(await tile('Tests completed')).toHaveTextContent('1,200')
      expect(screen.queryByText('Statistics are being prepared')).not.toBeInTheDocument()
    })

    it('shows an error with a way to try again', async () => {
      let failing = true
      asUser('haemchem.entry', {
        dashboard: () =>
          failing ? jsonResponse(500, problem(500, 'Internal Server Error')) : undefined,
      })
      const { user } = await openDashboard('/d/haem-chem')
      const alert = await screen.findByRole('alert', {}, { timeout: 5_000 })
      expect(alert).toHaveTextContent('The dashboard could not be loaded.')
      expect(alert).toHaveTextContent(
        'Something went wrong on the server. Try again in a few minutes.',
      )
      failing = false
      await user.click(screen.getByRole('button', { name: 'Try again' }))
      expect(await tile('Tests completed')).toHaveTextContent('1,200')
    })

    it('says when no dashboard is set up for the department', async () => {
      asUser('haemchem.entry', {
        dashboard: () => {
          const { range, previousRange } = periods({ range: '30d' }, NOW)
          return jsonResponse(200, {
            ...dashboardFixture('haem-chem', range, previousRange, defaultFigures(30)),
            kpis: [],
            charts: [],
          })
        },
      })
      await openDashboard('/d/haem-chem')
      expect(
        await screen.findByRole('heading', {
          name: 'No dashboard is set up for Haematology/Chemistry yet.',
        }),
      ).toBeVisible()
      expect(screen.getByText("Use View results to see the department's results.")).toBeVisible()
    })

    it('gives a Viewer the empty state without an instruction for the results it cannot read', async () => {
      // Code review of unit M3-U2, round 2, suggestion 2.
      asMe(VIEWER_HAEM, {
        dashboard: () => {
          const { range, previousRange } = periods({ range: '30d' }, NOW)
          return jsonResponse(200, {
            ...dashboardFixture('haem-chem', range, previousRange, defaultFigures(30)),
            kpis: [],
            charts: [],
          })
        },
      })
      await openDashboard('/d/haem-chem')
      expect(
        await screen.findByRole('heading', {
          name: 'No dashboard is set up for Haematology/Chemistry yet.',
        }),
      ).toBeVisible()
      expect(
        screen.getByText('Its figures will appear here once a dashboard is set up.'),
      ).toBeVisible()
      expect(screen.queryByText(/View results/)).toBeNull()
    })
  })

  describe('QC readiness (S2.5)', () => {
    it.each(['PREPARING', 'FAILED', 'DISABLED'] as const)(
      'a QC section typed unavailable (%s) says it is being prepared, never passing or zero',
      async (state) => {
        asUser('haemchem.head', { qcState: state })
        await openDashboard('/d/haem-chem')
        const qc = await tile('QC status')
        expect(qc).toHaveTextContent(QC_PREPARING_TEXT)
        expect(qc).not.toHaveTextContent(/\d/)
        expect(qc).not.toHaveTextContent(/accepted|pass|rejected|No QC runs/i)
        expect(within(qc).queryByText(/./, { selector: '[data-slot="badge"]' })).toBeNull()
        // The QC chart shows the same state, with its title and period, and no figures.
        const chart = qcChartPanel()
        expect(chart).toHaveTextContent('Quality-control results are being prepared.')
        expect(chart).toHaveTextContent(
          'This chart appears when they are ready. The page checks again every 30 seconds.',
        )
        expect(within(chart).getByText('20 Oct – 18 Nov 2026')).toBeVisible()
        expect(within(chart).queryByRole('img')).toBeNull()
        expect(within(chart).queryByRole('table')).toBeNull()
        expect(chart).not.toHaveTextContent(/Glucose|QC readings|warnings|Reject/)
        // The results figures are unaffected.
        expect(await tile('Tests completed')).toHaveTextContent('1,200')
      },
    )
  })

  describe('QC rule violations by test (S2.8b)', () => {
    it('draws the configured QC chart: violations by test on a whole-number axis, with a data table', async () => {
      asUser('haemchem.head', {
        figures: (days) => ({
          ...defaultFigures(days),
          qcViolations: (test) =>
            test === 'glucose' ? [60, 3, 2] : test === 'creatinine' ? [0, 0, 0] : [58, 0, 1],
        }),
      })
      await openDashboard('/d/haem-chem')
      const chart = await drawnChart('QC rule violations by test')
      expect(within(chart).getByText('20 Oct – 18 Nov 2026')).toBeVisible()
      expect(
        within(chart).getByText(
          'Reject rules: 1-3s, 2-2s, R-4s, 4-1s, 10x and kit control mismatch. 1-2s is a warning. Counted per QC reading.',
        ),
      ).toBeVisible()
      expect(within(chart).getByText('No bar: no QC readings for that test.')).toBeVisible()
      await userEvent.setup().click(
        within(chart).getByRole('button', {
          name: 'Show data table: QC rule violations by test',
        }),
      )
      const table = within(chart).getByRole('table')
      expect(
        within(table)
          .getAllByRole('columnheader')
          .map((th) => th.textContent),
      ).toEqual([
        'Test',
        'QC readings (count)',
        'Reject-rule violations (count)',
        '1-2s warnings (count)',
      ])
      expect(
        within(table).getByRole('rowheader', { name: 'Glucose' }).closest('tr'),
      ).toHaveTextContent('Glucose6032')
      // No QC reading is not "no violations": a dash, not 0.
      expect(
        within(table).getByRole('rowheader', { name: 'Creatinine' }).closest('tr'),
      ).toHaveTextContent('Creatinine0––')
    })

    it('every S2.8b chart keeps one period, its place and aria-busy while the next period loads (S2.8a guarantees)', async () => {
      let hold = false
      let release: (() => void) | undefined
      asUser('serology.entry', {
        dashboard: (request) => {
          if (!hold || new URL(request.url).searchParams.get('range') !== '60d') return undefined
          const { range, previousRange } = periods({ range: '60d' }, NOW)
          const body = dashboardFixture('serology', range, previousRange, defaultFigures(60))
          return new Promise<Response>((resolve) => {
            release = () => resolve(jsonResponse(200, body))
          })
        },
      })
      const { user } = await openDashboard('/d/serology')
      const titles = [
        'Dengue IgM positivity by week',
        'Positivity by test',
        'Turnaround time by week (median and 90th percentile)',
      ]
      const heights: string[] = []
      for (const title of titles) {
        const chart = await drawnChart(title)
        heights.push(chart.querySelector('[data-slot="chart-area"]')!.className)
      }

      hold = true
      await user.click(screen.getByRole('button', { name: '60 days' }))
      await screen.findByText('Showing 20 Oct – 18 Nov 2026 while the 60-day figures load.')
      for (const title of titles) {
        // The chart drawn for 30 days stays, with its own dates, marked busy: one period, no jump.
        const chart = await drawnChart(title)
        expect(chart).toHaveAttribute('aria-busy', 'true')
        expect(within(chart).getByText('20 Oct – 18 Nov 2026')).toBeVisible()
        expect(within(chart).getByText('Updating the chart…')).toBeVisible()
      }

      release?.()
      for (const [index, title] of titles.entries()) {
        await waitFor(async () => {
          const chart = await drawnChart(title)
          expect(within(chart).getByText('20 Sep – 18 Nov 2026')).toBeVisible()
          expect(chart).not.toHaveAttribute('aria-busy')
        })
        const chart = await drawnChart(title)
        // The drawing area keeps its reserved height class.
        expect(chart.querySelector('[data-slot="chart-area"]')!.className).toBe(heights[index])
        expect(within(chart).queryByText('20 Oct – 18 Nov 2026')).toBeNull()
      }
      expect(screen.queryByText('Updating the chart…')).toBeNull()
    })

    it('says when no QC reading was made in the period', async () => {
      asUser('haemchem.head', {
        figures: (days) => ({ ...defaultFigures(days), qcViolations: () => [0, 0, 0] }),
      })
      await openDashboard('/d/haem-chem?range=7d')
      await tile('Tests completed')
      expect(
        await screen.findByText(
          'No QC readings in 12 Nov – 18 Nov 2026. Choose another time range.',
        ),
      ).toBeVisible()
      expect(screen.queryByRole('figure', { name: 'QC rule violations by test' })).toBeNull()
    })
  })

  describe('QC results the user may not read (NOT_PERMITTED, S2.10a)', () => {
    it('says so in the QC tile, never "being prepared", with no figures, and does not ask again', async () => {
      const backend = asUser('haemchem.head', { qcState: 'NOT_PERMITTED' })
      await openDashboard('/d/haem-chem')
      const qc = await tile('QC status')
      expect(qc).toHaveTextContent(QC_NOT_PERMITTED_TEXT)
      expect(qc).toHaveTextContent(
        'You do not have access to quality-control results for this department.',
      )
      expect(qc).not.toHaveTextContent(QC_PREPARING_TEXT)
      expect(qc).not.toHaveTextContent(/\d|accepted|rejected|No QC runs/)
      expect(within(qc).queryByText(/./, { selector: '[data-slot="badge"]' })).toBeNull()
      expect(await tile('Tests completed')).toHaveTextContent('1,200')
      // The QC chart says the same, once, with no figures and never "being prepared".
      const chart = qcChartPanel()
      expect(chart).toHaveTextContent(QC_NOT_PERMITTED_TEXT)
      expect(chart).not.toHaveTextContent(QC_PREPARING_TEXT)
      expect(within(chart).queryByRole('img')).toBeNull()
      // Nothing to wait for: the dashboard is asked once.
      expect(dashboardRequests(backend)).toHaveLength(1)
    })
  })

  describe('DASHBOARD_READ per department (S2.8a review)', () => {
    it('sends a direct dashboard address without DASHBOARD_READ to the results, asking nothing', async () => {
      const backend = asMe(NO_HAEM_CHEM_DASHBOARD)
      const { router } = renderRoute('/d/haem-chem?range=7d')
      expect(
        await screen.findByRole('heading', { level: 1, name: 'Results' }, { timeout: 5_000 }),
      ).toBeVisible()
      expect(router.state.location.pathname).toBe('/d/haem-chem/results')
      expect(dashboardRequests(backend)).toEqual([])
    })

    it('still opens the dashboard of a department where the grant includes it', async () => {
      const backend = asMe(NO_HAEM_CHEM_DASHBOARD)
      const { user } = await openDashboard('/d/serology')
      expect(await tile('Dengue IgM positivity')).toBeVisible()
      expect(dashboardRequests(backend).map((request) => request.path)).toEqual([
        '/api/v1/departments/serology/dashboard',
      ])
      // S3.6a: the Haem/Chem group is opened first, so its links are all counted.
      await openNavGroup(user, 'Haematology/Chemistry')
      const nav = screen.getByRole('navigation', { name: 'Main navigation' })
      expect(
        within(nav)
          .getAllByRole('link', { name: 'Dashboard' })
          .map((link) => link.getAttribute('href')),
      ).toEqual(['/d/serology'])
    })

    it('links each department on /departments to its dashboard only with DASHBOARD_READ', async () => {
      asMe(NO_HAEM_CHEM_DASHBOARD)
      renderRoute('/departments')
      expect(await screen.findByRole('heading', { level: 1, name: 'Departments' })).toBeVisible()
      const main = screen.getByRole('main')
      expect(
        within(main).getByText('for Haematology/Chemistry.', { exact: false }),
      ).toHaveTextContent('Results for Haematology/Chemistry.')
      expect(
        within(main).queryByRole('link', { name: 'Dashboard, Haematology/Chemistry' }),
      ).toBeNull()
      expect(
        within(main).getByRole('link', { name: 'Results, Haematology/Chemistry' }),
      ).toHaveAttribute('href', '/d/haem-chem/results')
      expect(within(main).getByText('for Serology.', { exact: false })).toHaveTextContent(
        'Dashboard and results for Serology.',
      )
      expect(within(main).getByRole('link', { name: 'Dashboard, Serology' })).toHaveAttribute(
        'href',
        '/d/serology',
      )
      expect(within(main).getByRole('link', { name: 'Results, Serology' })).toHaveAttribute(
        'href',
        '/d/serology/results',
      )
    })
  })

  describe('RESULT_READ per department: the Viewer (main-application plan M3.4)', () => {
    // Code review of unit M3-U2, round 1, finding 2: a Viewer holds DASHBOARD_READ only (the
    // fixtures write its list out), so nothing offers it the results it cannot read.
    const resultRequests = (backend: ReturnType<typeof stubDashboardBackend>) =>
      sentRequests(backend)
        .map((request) => new URL(request.url).pathname)
        .filter((path) => path.startsWith('/api/v1/results') || path.endsWith('/tests'))

    it('shows a Viewer the figures, with no results link, no latest results and no results request', async () => {
      const backend = asMe(VIEWER_HAEM)
      await openDashboard('/d/haem-chem')
      expect(await tile('Tests completed')).toBeVisible()
      expect(screen.queryByRole('link', { name: 'View results' })).toBeNull()
      expect(screen.queryByRole('heading', { level: 2, name: 'Latest results' })).toBeNull()
      expect(screen.queryByRole('link', { name: 'View all results' })).toBeNull()
      const nav = screen.getByRole('navigation', { name: 'Main navigation' })
      expect(within(nav).getByRole('link', { name: 'Dashboard' })).toHaveAttribute(
        'href',
        '/d/haem-chem',
      )
      expect(within(nav).queryByRole('link', { name: 'Results' })).toBeNull()
      expect(within(nav).queryByRole('link', { name: 'Quality control' })).toBeNull()
      expect(resultRequests(backend)).toEqual([])
    })

    it('offers results only in the department where a mixed grant reads them', async () => {
      asMe(VIEWER_AND_ENTRY)
      const { user } = await openDashboard('/d/haem-chem')
      expect(await tile('Tests completed')).toBeVisible()
      expect(screen.queryByRole('link', { name: 'View results' })).toBeNull()
      await openNavGroup(user, 'Haematology/Chemistry')
      await openNavGroup(user, 'Serology')
      const nav = screen.getByRole('navigation', { name: 'Main navigation' })
      expect(
        within(nav)
          .getAllByRole('link', { name: 'Results' })
          .map((link) => link.getAttribute('href')),
      ).toEqual(['/d/serology/results'])
      expect(
        within(nav)
          .getAllByRole('link', { name: 'Dashboard' })
          .map((link) => link.getAttribute('href')),
      ).toEqual(['/d/haem-chem', '/d/serology'])
    })

    it('shows the dashboard of the department where the mixed grant reads results with its link', async () => {
      asMe(VIEWER_AND_ENTRY)
      await openDashboard('/d/serology')
      expect(await screen.findByRole('link', { name: 'View results' })).toHaveAttribute(
        'href',
        expect.stringMatching(/^\/d\/serology\/results/),
      )
    })

    it('links a Viewer of two departments to each dashboard only, in one sentence each', async () => {
      asMe(VIEWER_TWO_DEPARTMENTS)
      renderRoute('/departments')
      expect(await screen.findByRole('heading', { level: 1, name: 'Departments' })).toBeVisible()
      const main = screen.getByRole('main')
      expect(
        within(main).getByText('for Haematology/Chemistry.', { exact: false }),
      ).toHaveTextContent(/^Dashboard for Haematology\/Chemistry\.$/)
      expect(within(main).getByText('for Serology.', { exact: false })).toHaveTextContent(
        /^Dashboard for Serology\.$/,
      )
      expect(within(main).queryByRole('link', { name: /^Results, / })).toBeNull()
      expect(
        within(main).getByRole('link', { name: 'Dashboard, Haematology/Chemistry' }),
      ).toHaveAttribute('href', '/d/haem-chem')
    })

    // Register item 110 (a review of Errata 2 to section 5a, round 5, findings 3 and 4): the
    // fourth sentence of the departments index and a mixed grant's index were not tested.
    /** The departments index row of one department: its list item, found by its heading. */
    const departmentRow = (name: string) => {
      const heading = within(screen.getByRole('main')).getByRole('heading', { level: 2, name })
      const row = heading.closest('li')
      expect(row, `the row of ${name}`).not.toBeNull()
      return row as HTMLElement
    }

    it('says a department with neither dashboard nor results is not open, with no link in its row', async () => {
      // /me lists a department only where the account holds some permission: QC_READ alone here.
      const qcOnlyInHaemChem: Me = {
        username: 'probe.qc.reader.entry',
        displayName: 'Synthetic test login',
        role: 'DATA_ENTRY',
        permissions: ME_FIXTURES['serology.entry'].permissions,
        allDepartments: false,
        departments: [
          { code: 'haem-chem', name: 'Haematology/Chemistry', permissions: ['QC_READ'] },
          {
            code: 'serology',
            name: 'Serology',
            permissions: ME_FIXTURES['serology.entry'].permissions,
          },
        ],
      }
      asMe(qcOnlyInHaemChem)
      renderRoute('/departments')
      expect(await screen.findByRole('heading', { level: 1, name: 'Departments' })).toBeVisible()
      const haem = departmentRow('Haematology/Chemistry')
      expect(within(haem).getByText(/are open to your account\./)).toHaveTextContent(
        /^No dashboard or results of Haematology\/Chemistry are open to your account\.$/,
      )
      expect(within(haem).queryAllByRole('link')).toEqual([])
      // The account's other department keeps its own sentence and links.
      const serology = departmentRow('Serology')
      expect(within(serology).getByText('for Serology.', { exact: false })).toHaveTextContent(
        /^Dashboard and results for Serology\.$/,
      )
      expect(
        within(serology)
          .getAllByRole('link')
          .map((link) => link.getAttribute('href')),
      ).toEqual(['/d/serology', '/d/serology/results'])
    })

    it('gives a mixed grant (Viewer in one department, Data entry in another) each row its own links', async () => {
      asMe(VIEWER_AND_ENTRY)
      renderRoute('/departments')
      expect(await screen.findByRole('heading', { level: 1, name: 'Departments' })).toBeVisible()
      const haem = departmentRow('Haematology/Chemistry')
      expect(
        within(haem).getByText('for Haematology/Chemistry.', { exact: false }),
      ).toHaveTextContent(/^Dashboard for Haematology\/Chemistry\.$/)
      expect(
        within(haem)
          .getAllByRole('link')
          .map((link) => [link.getAttribute('aria-label'), link.getAttribute('href')]),
      ).toEqual([['Dashboard, Haematology/Chemistry', '/d/haem-chem']])
      const serology = departmentRow('Serology')
      expect(within(serology).getByText('for Serology.', { exact: false })).toHaveTextContent(
        /^Dashboard and results for Serology\.$/,
      )
      expect(within(serology).getByRole('link', { name: 'Dashboard, Serology' })).toHaveAttribute(
        'href',
        '/d/serology',
      )
      expect(within(serology).getByRole('link', { name: 'Results, Serology' })).toHaveAttribute(
        'href',
        '/d/serology/results',
      )
      expect(within(serology).getAllByRole('link')).toHaveLength(2)
    })

    it.each([
      ['/d/haem-chem/results', 'the results list'],
      ['/d/haem-chem/results/0193a1b2-0000-7000-8000-000000000701', 'a result'],
    ])(
      'gives a Viewer "Page not found" at %s (%s), asking nothing of the results API',
      async (path) => {
        const backend = asMe(VIEWER_HAEM)
        renderRoute(path)
        expect(
          await screen.findByRole(
            'heading',
            { level: 1, name: 'Page not found' },
            { timeout: 5_000 },
          ),
        ).toBeVisible()
        expect(resultRequests(backend)).toEqual([])
      },
    )
  })

  describe('department isolation', () => {
    it("shows another department's dashboard as Page not found, without asking the API", async () => {
      const backend = asUser('serology.entry')
      renderRoute('/d/haem-chem')
      expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
      expect(dashboardRequests(backend)).toEqual([])
      const nav = screen.getByRole('navigation', { name: 'Main navigation' })
      expect(within(nav).queryByText('Haematology/Chemistry')).not.toBeInTheDocument()
    })

    it('shows an error, not figures, when the API does not find the department', async () => {
      asUser('haemchem.entry', {
        dashboard: () => jsonResponse(404, problem(404, 'Not Found')),
      })
      await openDashboard('/d/haem-chem')
      expect(await screen.findByRole('alert')).toHaveTextContent(
        'The dashboard could not be loaded.The page or record was not found.',
      )
      expect(screen.queryByRole('group', { name: 'Tests completed' })).not.toBeInTheDocument()
    })

    it('lets the Director open both dashboards', async () => {
      const backend = asUser('director')
      const { user } = await openDashboard('/d/serology')
      expect(await tile('Dengue IgM positivity')).toBeVisible()
      // No entry action for the Director.
      expect(
        within(screen.getByRole('main')).queryByRole('link', { name: 'Enter result' }),
      ).toBeNull()
      // S3.6a: the Haem/Chem group is closed on a Serology page until opened.
      const haemChem = await openNavGroup(user, 'Haematology/Chemistry')
      await user.click(within(haemChem).getByRole('link', { name: 'Dashboard' }))
      expect(await tile('Abnormal results')).toBeVisible()
      expect(dashboardRequests(backend).map((request) => request.path)).toEqual([
        '/api/v1/departments/serology/dashboard',
        '/api/v1/departments/haem-chem/dashboard',
      ])
    })
  })

  describe('landing and navigation', () => {
    it('sends a department user from / to their dashboard', async () => {
      asUser('serology.entry')
      const { router } = renderRoute('/')
      await screen.findByRole('heading', { level: 1, name: 'Serology dashboard' })
      expect(router.state.location.pathname).toBe('/d/serology')
    })

    it('marks Dashboard as the current page in the navigation', async () => {
      asUser('serology.entry')
      await openDashboard('/d/serology')
      const nav = screen.getByRole('navigation', { name: 'Main navigation' })
      expect(within(nav).getByRole('link', { name: 'Dashboard' })).toHaveAttribute(
        'aria-current',
        'page',
      )
      expect(within(nav).getByRole('link', { name: 'Results' })).not.toHaveAttribute('aria-current')
    })
  })
})
