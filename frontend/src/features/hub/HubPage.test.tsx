import { act, cleanup, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import { hubKeys } from '@/api/hub'
import { lowConfidenceNote } from '@/components/charts/kpiText'
import {
  DIRECTOR_WITH_MICRO,
  FACILITY_FIGURES,
  NATIONAL_FIGURES,
  NO_FIGURES,
  stubAmrBackend,
} from '@/test/amrBackend'
import {
  defaultFigures,
  hubFixture,
  periods,
  stubDashboardBackend,
  type DashboardBackendOptions,
  type DashboardFigures,
  type QcState,
} from '@/test/dashboardBackend'
import { D51_BANNED, TREATMENT_WORDS } from '@/test/d51'
import { jsonResponse, problem, resetSession, sentRequests, signIn } from '@/test/fakeApi'
import { ME_FIXTURES, type SeededLogin } from '@/test/meFixtures'
import { renderRoute } from '@/test/renderRoute'
import { asRead } from '@/test/text'
import { CULTURE_TILE_HEIGHT, PHENOTYPE_LABELS } from '@/features/amr/amrView'
import { QC_NOT_PERMITTED_TEXT, QC_PREPARING_TEXT } from '@/features/dashboard/QcKpi'

/*
 * The Director hub (plan S2.10b) on the real route tree against a fake
 * backend: one panel per department with volume, positivity where
 * configured, median turnaround and the QC status, each figure for one
 * period; the range in the URL; the drill-in to each dashboard; the QC
 * section states (S2.5, S2.10a); and who may open it. Synthetic figures only.
 */

const HOUR = 3_600_000

/** 18 Nov 2026, 12:00 in Guyana: every expected date below follows from it. */
const NOW = new Date('2026-11-18T16:00:00Z')

function asUser(login: SeededLogin, options: Partial<DashboardBackendOptions> = {}) {
  const backend = stubDashboardBackend({ me: ME_FIXTURES[login], now: NOW, ...options })
  const expiresAt = new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString()
  signIn(`test-token-${login}`, expiresAt)
  return backend
}

function hubRequests(backend: ReturnType<typeof stubDashboardBackend>) {
  return sentRequests(backend)
    .map((request) => new URL(request.url))
    .filter((url) => url.pathname === '/api/v1/hub')
    .map((url) => Object.fromEntries(url.searchParams))
}

async function openHub(path = '/hub') {
  const view = renderRoute(path)
  await screen.findByRole('heading', { level: 1, name: 'Director hub' }, { timeout: 5_000 })
  return { ...view, user: userEvent.setup() }
}

/** A department's panel, by its heading. */
const panel = (name: string) => screen.findByRole('region', { name })

async function tileIn(department: string, label: string) {
  return within(await panel(department)).findByRole('group', { name: label })
}

const HAEM_CHEM = 'Haematology/Chemistry'
const SEROLOGY = 'Serology'
const MICRO = 'Microbiology'

/** The Microbiology panel's tiles (S3b.10): the dashboard's three culture tiles, then resistance. */
const CULTURE_LABELS = [
  'Cultures received',
  'Blood cultures positive',
  'Blood cultures possibly contaminated',
] as const
const RESISTANCE_LABEL = 'Priority resistance, share of screened isolates'

/** Nothing anywhere: no tests, results, QC runs (each department) in the period. */
const emptyFigures = (days: number): DashboardFigures => ({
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
})

/** The Director with Microbiology (S3b.1) on the hub's fake backend, Microbiology figures given. */
function asDirectorWithMicro(options: Partial<DashboardBackendOptions> = {}) {
  return asUser('director', { me: DIRECTOR_WITH_MICRO, ...options })
}

const isPageReady = () =>
  document.getElementById('main-content')?.getAttribute('data-ready') === 'true'

describe('/hub Director hub', () => {
  beforeAll(async () => {
    await import('./HubPage')
    await import('@/features/dashboard/DashboardPage')
    await import('@/features/amr/AmrDashboardPage')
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

  describe('panels', () => {
    it('shows one panel per department with volume, positivity where configured, turnaround and QC', async () => {
      const backend = asUser('director')
      await openHub()
      expect(document.title).toBe('Director hub – NPHRL Lab Data Platform')

      // 30 days by default: 20 Oct – 18 Nov 2026, against 20 Sep – 19 Oct.
      expect(
        await screen.findByText(
          'Figures for 20 Oct – 18 Nov 2026, today so far. Updated 18 Nov 2026, 12:00.',
        ),
      ).toBeVisible()
      const panels = within(screen.getByRole('region', { name: 'Departments' }))
        .getAllByRole('heading', { level: 2 })
        .map((heading) => heading.textContent)
      expect(panels).toEqual([HAEM_CHEM, SEROLOGY])

      const volume = await tileIn(HAEM_CHEM, 'Tests completed')
      expect(volume).toHaveTextContent('1,200')
      expect(volume).toHaveTextContent('up 11.1% vs 20 Sep – 19 Oct')
      const median = await tileIn(HAEM_CHEM, 'Median turnaround time')
      expect(median).toHaveTextContent('5.2 hours')
      expect(median).toHaveTextContent('down 0.4 hours vs 20 Sep – 19 Oct')
      // Haem/Chem has no positivity configured: no tile, no empty slot named for it.
      expect(
        within(await panel(HAEM_CHEM)).queryByRole('group', { name: /positivity/i }),
      ).toBeNull()

      const positivity = await tileIn(SEROLOGY, 'Dengue IgM positivity')
      expect(positivity).toHaveTextContent('25.0%')
      expect(positivity).toHaveTextContent('up 9.4 pts vs 20 Sep – 19 Oct')
      expect(positivity).toHaveTextContent('95% confidence interval')
      expect(await tileIn(SEROLOGY, 'Tests completed')).toHaveTextContent('1,200')

      // QC: plain status text and a labelled badge, with the last violation.
      const qc = await tileIn(HAEM_CHEM, 'QC status')
      expect(within(qc).getByText('Reject')).toHaveAttribute('data-variant', 'error')
      expect(qc).toHaveTextContent('1 rejected')
      expect(qc).toHaveTextContent('of 60 runs, 2 with warnings.')
      expect(qc).toHaveTextContent('1 awaiting corrective action.')
      expect(qc).toHaveTextContent(
        'Last violation: 1-3s and 2-2s on Glucose (level 2), 17 Nov 2026, 09:12.',
      )
      // The date and time never wrap mid-date.
      expect(within(qc).getByText('17 Nov 2026, 09:12')).toHaveClass('whitespace-nowrap')
      expect(await tileIn(SEROLOGY, 'QC status')).toHaveTextContent(
        'Last violation: kit control mismatch on Dengue IgM ELISA (positive control), 16 Nov 2026, 10:05.',
      )

      expect(hubRequests(backend)).toEqual([{ range: '30d' }])
    })

    it('equals each department dashboard for the same range', async () => {
      asUser('director')
      const texts = async (department: string, labels: string[]) => {
        const out: string[] = []
        for (const label of labels) out.push((await tileIn(department, label)).textContent ?? '')
        return out
      }
      await openHub('/hub?range=90d')
      await screen.findByText(/^Figures for 21 Aug – 18 Nov 2026/)
      const haemChem = await texts(HAEM_CHEM, ['Tests completed', 'Median turnaround time'])
      const serology = await texts(SEROLOGY, [
        'Tests completed',
        'Dengue IgM positivity',
        'Median turnaround time',
      ])
      cleanup()

      const dashboardTile = (label: string) => screen.findByRole('group', { name: label })
      renderRoute('/d/haem-chem?range=90d')
      await screen.findByText(/^Figures for 21 Aug – 18 Nov 2026/, {}, { timeout: 5_000 })
      expect((await dashboardTile('Tests completed')).textContent).toBe(haemChem[0])
      expect((await dashboardTile('Median turnaround time')).textContent).toBe(haemChem[1])
      cleanup()

      renderRoute('/d/serology?range=90d')
      await screen.findByText(/^Figures for 21 Aug – 18 Nov 2026/, {}, { timeout: 5_000 })
      expect((await dashboardTile('Tests completed')).textContent).toBe(serology[0])
      expect((await dashboardTile('Dengue IgM positivity')).textContent).toBe(serology[1])
      expect((await dashboardTile('Median turnaround time')).textContent).toBe(serology[2])
    })

    it('says when the user has no department panels', async () => {
      asUser('director', {
        hub: () => {
          const { range, previousRange } = periods({ range: '30d' }, NOW)
          return jsonResponse(200, hubFixture([], range, previousRange, defaultFigures(30)))
        },
      })
      await openHub()
      expect(
        await screen.findByRole('heading', { name: 'No department dashboards are set up yet.' }),
      ).toBeVisible()
    })

    it('says when a period has no QC runs, and when it has runs but no violation', async () => {
      asUser('director', {
        hub: () => {
          const { range, previousRange } = periods({ range: '30d' }, NOW)
          const figures = defaultFigures(30)
          const hub = hubFixture(['haem-chem', 'serology'], range, previousRange, figures)
          const [haemChem, serology] = hub.departments
          haemChem!.qc = {
            ...haemChem!.qc,
            openRejectedRuns: 0,
            runs: { runs: 0, accepted: 0, warning: 0, rejected: 0, reviewOpen: 0, reviewClosed: 0 },
            lastViolation: null,
          }
          serology!.qc = {
            ...serology!.qc,
            openRejectedRuns: 0,
            runs: {
              runs: 60,
              accepted: 60,
              warning: 0,
              rejected: 0,
              reviewOpen: 0,
              reviewClosed: 0,
            },
            lastViolation: null,
          }
          return jsonResponse(200, hub)
        },
      })
      await openHub()
      const empty = await tileIn(HAEM_CHEM, 'QC status')
      expect(empty).toHaveTextContent('No QC runs')
      expect(empty).not.toHaveTextContent('Last violation')
      const clean = await tileIn(SEROLOGY, 'QC status')
      expect(within(clean).getByText('Pass')).toHaveAttribute('data-variant', 'success')
      expect(clean).toHaveTextContent('No rule violations in this period.')
    })

    it('under a Reject badge, words a warning as "Latest warning (not a rejection)" (S2.10b UI review)', async () => {
      const creatinineWarning = {
        test: 'creatinine',
        testName: 'Creatinine',
        level: 1,
        control: null,
        rules: ['1-2s' as const],
        reject: false,
        measuredAt: '2026-11-14T11:29:00Z', // 07:29 in Guyana
      }
      asUser('director', {
        hub: () => {
          const { range, previousRange } = periods({ range: '30d' }, NOW)
          const hub = hubFixture(
            ['haem-chem', 'serology'],
            range,
            previousRange,
            defaultFigures(30),
          )
          const [haemChem, serology] = hub.departments
          // Haem/Chem: rejected runs (Reject badge), but the latest flagged reading is a warning.
          haemChem!.qc = { ...haemChem!.qc, lastViolation: creatinineWarning }
          // Serology: warnings only (Warning badge), the latest a warning too.
          serology!.qc = {
            ...serology!.qc,
            openRejectedRuns: 0,
            runs: {
              runs: 60,
              accepted: 58,
              warning: 2,
              rejected: 0,
              reviewOpen: 0,
              reviewClosed: 0,
            },
            lastViolation: {
              ...creatinineWarning,
              testName: 'Dengue IgM ELISA',
              level: null,
              control: 'Negative control',
            },
          }
          return jsonResponse(200, hub)
        },
      })
      await openHub()
      const rejected = await tileIn(HAEM_CHEM, 'QC status')
      expect(within(rejected).getByText('Reject')).toHaveAttribute('data-variant', 'error')
      expect(rejected).toHaveTextContent(
        'Latest warning (not a rejection): 1-2s on Creatinine (level 1), 14 Nov 2026, 07:29.',
      )
      expect(rejected).not.toHaveTextContent('Last violation')
      expect(within(rejected).getByText('14 Nov 2026, 07:29')).toHaveClass('whitespace-nowrap')

      const warnings = await tileIn(SEROLOGY, 'QC status')
      expect(within(warnings).getByText('Warning')).toHaveAttribute('data-variant', 'warning')
      expect(warnings).toHaveTextContent(
        'Last violation: 1-2s warning on Dengue IgM ELISA (negative control), 14 Nov 2026, 07:29.',
      )
    })

    it('says there is no data to compare when the comparison window had no test at all, as the dashboard does (S2.15b UI review)', async () => {
      // The data starts on 1 Jan, so the comparison window (2025) lies wholly before it (S2.16).
      asUser('director', {
        figures: (days) => ({
          ...defaultFigures(days),
          previousVolume: 0,
          dataFrom: () => '2026-01-01',
        }),
      })
      await openHub('/hub?range=year')
      for (const department of [HAEM_CHEM, SEROLOGY]) {
        const volume = await tileIn(department, 'Tests completed')
        await waitFor(() => expect(volume).toHaveTextContent('12,880'))
        expect(volume).toHaveTextContent('No data for 13 Feb – 31 Dec 2025 to compare.')
        expect(volume).not.toHaveTextContent('from 0')
      }
    })

    it('says "on" a single day in its empty state (S2.16 browser review)', async () => {
      asUser('director', {
        figures: () => ({
          ...defaultFigures(1),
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
        }),
      })
      await openHub('/hub?range=custom&from=2025-01-15&to=2025-01-15')
      expect(
        await screen.findByRole('heading', {
          name: (name) => asRead(name) === 'No tests, results or QC runs on 15 Jan 2025.',
        }),
      ).toBeVisible()
    })

    it('decides each panel’s test count from its own department’s dataFrom (S2.16)', async () => {
      // Haem/Chem's data starts on 8 Nov, inside the 7 days' comparison window (5 – 11 Nov);
      // Serology's long before.
      asUser('director', {
        figures: (days) => ({
          ...defaultFigures(days),
          dataFrom: (department) => (department === 'haem-chem' ? '2026-11-08' : '2026-01-05'),
        }),
      })
      await openHub('/hub?range=7d')
      const haemChem = await tileIn(HAEM_CHEM, 'Tests completed')
      await waitFor(() => expect(haemChem).toHaveTextContent('280'))
      expect(haemChem).toHaveTextContent(
        /^Tests completed280Data starts 8 Nov 2026, so there is no full earlier period to compare\.$/,
      )
      expect(await tileIn(SEROLOGY, 'Tests completed')).toHaveTextContent(
        '280up 11.1% vs 5 Nov – 11 Nov',
      )
      // Turnaround is not affected.
      expect(await tileIn(HAEM_CHEM, 'Median turnaround time')).toHaveTextContent(
        'vs 5 Nov – 11 Nov',
      )
    })

    it('shows a panel whose current window starts before its data with "Data starts …" only (S2.16)', async () => {
      asUser('director', {
        figures: (days) => ({
          ...defaultFigures(days),
          dataFrom: (department) => (department === 'serology' ? '2026-11-01' : '2026-01-05'),
        }),
      })
      await openHub()
      expect(await tileIn(SEROLOGY, 'Tests completed')).toHaveTextContent(
        /^Tests completed1,200Data starts 1 Nov 2026\.$/,
      )
      expect(await tileIn(HAEM_CHEM, 'Tests completed')).toHaveTextContent(
        '1,200up 11.1% vs 20 Sep – 19 Oct',
      )
    })

    it('says once, for the page, when no department has any figure in the period (S2.10b UI review)', async () => {
      const empty = {
        ...defaultFigures(31),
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
      }
      asUser('director', { figures: () => empty })
      await openHub('/hub?range=custom&from=2025-01-01&to=2025-01-31')
      // Accessible names keep the dates' no-break spaces: compare as read.
      const notice = await screen.findByRole('heading', {
        name: (name) => asRead(name) === 'No tests, results or QC runs in 1 Jan – 31 Jan 2025.',
      })
      expect(notice.closest('[data-slot="empty-state"]')).toHaveTextContent(
        'Choose another time range.',
      )
      // One hint for the page; the tiles stay, each saying what is missing, without repeating it.
      expect(screen.getAllByText(/Choose another time range\./)).toHaveLength(1)
      for (const department of [HAEM_CHEM, SEROLOGY]) {
        expect(await tileIn(department, 'Tests completed')).toHaveTextContent('No tests')
        expect(await tileIn(department, 'Median turnaround time')).toHaveTextContent(
          'No results released',
        )
        expect(await tileIn(department, 'QC status')).toHaveTextContent('No QC runs')
        expect(await panel(department)).not.toHaveTextContent('Choose another time range')
        expect(await panel(department)).not.toHaveTextContent('None recorded')
      }
      expect(await tileIn(SEROLOGY, 'Dengue IgM positivity')).toHaveTextContent(
        'No eligible results',
      )
    })

    it('keeps each tile’s own hint when some department has figures', async () => {
      asUser('director', {
        hub: () => {
          const { range, previousRange } = periods({ range: '30d' }, NOW)
          const hub = hubFixture(
            ['haem-chem', 'serology'],
            range,
            previousRange,
            defaultFigures(30),
          )
          const [haemChem] = hub.departments
          haemChem!.qc = {
            ...haemChem!.qc,
            openRejectedRuns: 0,
            runs: { runs: 0, accepted: 0, warning: 0, rejected: 0, reviewOpen: 0, reviewClosed: 0 },
            lastViolation: null,
          }
          return jsonResponse(200, hub)
        },
      })
      await openHub()
      expect(await tileIn(HAEM_CHEM, 'QC status')).toHaveTextContent(
        'None recorded in 20 Oct – 18 Nov 2026. Choose another time range.',
      )
      expect(screen.queryByText(/^No tests, results or QC runs in /)).toBeNull()
    })

    it('lays the panels out on shared rows, so tiles line up across departments (S2.10b UI review)', async () => {
      asUser('director')
      await openHub()
      const panels = within(
        await screen.findByRole('region', { name: 'Departments' }),
      ).getAllByRole('region')
      expect(panels).toHaveLength(2)
      for (const department of panels) {
        // Each panel takes three rows of the page grid (heading, two tile rows) as a subgrid.
        expect(department).toHaveClass('grid-rows-subgrid', 'row-span-3')
        const rows = department.querySelectorAll(':scope > [data-slot="hub-row"]')
        expect(rows).toHaveLength(2)
      }
      // The same tiles sit in the same rows in every panel.
      const rowLabels = (department: HTMLElement) =>
        Array.from(department.querySelectorAll(':scope > [data-slot="hub-row"]')).map((row) =>
          Array.from(row.querySelectorAll('[data-slot="kpi"] > p:first-child')).map(
            (label) => label.textContent,
          ),
        )
      expect(rowLabels(panels[0]!)).toEqual([
        ['Tests completed', 'Median turnaround time'],
        ['QC status'],
      ])
      expect(rowLabels(panels[1]!)).toEqual([
        ['Tests completed', 'Median turnaround time'],
        ['Dengue IgM positivity', 'QC status'],
      ])
    })

    it('keeps the results panels on shared rows with the Microbiology panel on the hub (S2.10b, D80)', async () => {
      asDirectorWithMicro()
      await openHub()
      await tileIn(MICRO, 'Cultures received')
      for (const name of [HAEM_CHEM, SEROLOGY]) {
        const department = await panel(name)
        // Still three rows of the page grid as a subgrid, with two tile rows.
        expect(department).toHaveClass('grid-rows-subgrid', 'row-span-3')
        expect(department.querySelectorAll(':scope > [data-slot="hub-row"]')).toHaveLength(2)
      }
    })
  })

  describe('time range in the URL', () => {
    it('30 → 90 days updates the URL, the request, the query key and the numbers', async () => {
      const backend = asUser('director')
      const { router, user, queryClient } = await openHub()
      expect(await tileIn(HAEM_CHEM, 'Tests completed')).toHaveTextContent('1,200')
      expect(router.state.location.searchStr).toBe('')

      await user.click(screen.getByRole('button', { name: '90 days' }))
      await waitFor(() => expect(router.state.location.search).toEqual({ range: '90d' }))
      await waitFor(async () =>
        expect(await tileIn(HAEM_CHEM, 'Tests completed')).toHaveTextContent('3,600'),
      )
      expect(await tileIn(SEROLOGY, 'Tests completed')).toHaveTextContent('3,600')
      expect(hubRequests(backend)).toEqual([{ range: '30d' }, { range: '90d' }])
      expect(queryClient.getQueryData(hubKeys.figures({ range: '90d' }))).toBeDefined()
      expect(hubKeys.figures({ range: '30d' })).not.toEqual(hubKeys.figures({ range: '90d' }))
    })

    it('this quarter and this year update the URL by name, the request and the numbers (S2.15)', async () => {
      const backend = asUser('director')
      const { router, user } = await openHub()
      expect(await tileIn(HAEM_CHEM, 'Tests completed')).toHaveTextContent('1,200')
      // 1 Oct – 18 Nov: 49 days.
      await user.click(screen.getByRole('button', { name: 'This quarter' }))
      await waitFor(() => expect(router.state.location.search).toEqual({ range: 'quarter' }))
      await waitFor(async () =>
        expect(await tileIn(HAEM_CHEM, 'Tests completed')).toHaveTextContent('1,960'),
      )
      expect(await tileIn(HAEM_CHEM, 'Tests completed')).toHaveTextContent('vs 13 Aug – 30 Sep')
      // 1 Jan – 18 Nov: 322 days.
      await user.click(screen.getByRole('button', { name: 'This year' }))
      await waitFor(() => expect(router.state.location.search).toEqual({ range: 'year' }))
      await waitFor(async () =>
        expect(await tileIn(SEROLOGY, 'Tests completed')).toHaveTextContent('12,880'),
      )
      expect(hubRequests(backend)).toEqual([
        { range: '30d' },
        { range: 'quarter' },
        { range: 'year' },
      ])
    })

    it('keeps every panel in one period, busy and named, while the next period loads', async () => {
      let hold = false
      let release: (() => void) | undefined
      asUser('director', {
        hub: (request) => {
          if (!hold || new URL(request.url).searchParams.get('range') !== '90d') return undefined
          const { range, previousRange } = periods({ range: '90d' }, NOW)
          const body = hubFixture(
            ['haem-chem', 'serology'],
            range,
            previousRange,
            defaultFigures(90),
          )
          return new Promise<Response>((resolve) => {
            release = () => resolve(jsonResponse(200, body))
          })
        },
      })
      const { user } = await openHub()
      expect(await tileIn(HAEM_CHEM, 'Tests completed')).toHaveTextContent('1,200')

      hold = true
      await user.click(screen.getByRole('button', { name: '90 days' }))
      expect(
        await screen.findByText('Showing 20 Oct – 18 Nov 2026 while the 90-day figures load.'),
      ).toBeVisible()
      expect(screen.getByRole('region', { name: 'Departments' })).toHaveAttribute(
        'aria-busy',
        'true',
      )
      // Every tile of every panel still shows the 30-day figures with their own comparison.
      for (const department of [HAEM_CHEM, SEROLOGY]) {
        expect(await tileIn(department, 'Tests completed')).toHaveTextContent(
          '1,200up 11.1% vs 20 Sep – 19 Oct',
        )
        expect(await tileIn(department, 'Median turnaround time')).toHaveTextContent(
          'vs 20 Sep – 19 Oct',
        )
        expect(await tileIn(department, 'QC status')).toHaveTextContent('of 60 runs')
      }
      expect(await tileIn(SEROLOGY, 'Dengue IgM positivity')).toHaveTextContent(
        'vs 20 Sep – 19 Oct',
      )

      release?.()
      await waitFor(async () =>
        expect(await tileIn(HAEM_CHEM, 'Tests completed')).toHaveTextContent(
          '3,600up 11.1% vs 23 May – 20 Aug',
        ),
      )
      for (const department of [HAEM_CHEM, SEROLOGY]) {
        expect(await tileIn(department, 'Median turnaround time')).toHaveTextContent(
          'vs 23 May – 20 Aug',
        )
        expect(await tileIn(department, 'QC status')).toHaveTextContent('of 180 runs')
      }
      expect(await tileIn(SEROLOGY, 'Dengue IgM positivity')).toHaveTextContent(
        'vs 23 May – 20 Aug',
      )
      expect(screen.queryByText(/while the 90-day figures load/)).toBeNull()
      expect(
        screen.getByText(
          'Figures for 21 Aug – 18 Nov 2026, today so far. Updated 18 Nov 2026, 12:00.',
        ),
      ).toBeVisible()
      expect(screen.getByRole('region', { name: 'Departments' })).not.toHaveAttribute('aria-busy')
    })

    describe('a period that includes today (S2.16)', () => {
      const note = 'Counts include today, which is not over yet, so they may still go up.'

      it('says once for the hub, right after the status line and outside it, not in each panel', async () => {
        asUser('director')
        await openHub()
        await tileIn(HAEM_CHEM, 'Tests completed')
        const lines = screen.getAllByText(note)
        expect(lines).toHaveLength(1)
        const line = lines[0]!
        expect(line).toBeVisible()
        expect(line.tagName).toBe('P')
        const status = screen.getByText(/^Figures for 20 Oct – 18 Nov 2026, today so far\./)
        expect(status).toHaveAttribute('role', 'status')
        // Its own paragraph directly after the status line, never inside it.
        expect(status.nextElementSibling).toBe(line)
        expect(status).not.toContainElement(line)
        expect(line.closest('[role="status"]')).toBeNull()
        expect(line.closest('[data-slot="hub-panel"]')).toBeNull()
      })

      it('says nothing above the hub-wide empty state, though the range ends today', async () => {
        asUser('director', {
          figures: () => ({
            ...defaultFigures(30),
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
          }),
        })
        await openHub()
        expect(
          await screen.findByRole('heading', {
            name: (name) => asRead(name).startsWith('No tests, results or QC runs in '),
          }),
        ).toBeVisible()
        expect(screen.getByText(/^Figures for 20 Oct – 18 Nov 2026, today so far\./)).toBeVisible()
        expect(screen.queryByText(note)).toBeNull()
      })

      it('says nothing for a range ending yesterday', async () => {
        asUser('director')
        await openHub('/hub?range=custom&from=2026-10-19&to=2026-11-17')
        await waitFor(async () =>
          expect(await tileIn(HAEM_CHEM, 'Tests completed')).toHaveTextContent(
            'vs 19 Sep – 18 Oct',
          ),
        )
        expect(screen.queryByText(note)).toBeNull()
      })

      it('stays unchanged while an update loads, following the figures on screen', async () => {
        let hold = false
        let release: (() => void) | undefined
        asUser('director', {
          hub: (request) => {
            if (!hold || new URL(request.url).searchParams.get('from') !== '2026-11-10') {
              return undefined
            }
            const { range, previousRange } = periods({ from: '2026-11-10', to: '2026-11-17' }, NOW)
            const body = hubFixture(
              ['haem-chem', 'serology'],
              range,
              previousRange,
              defaultFigures(8),
            )
            return new Promise<Response>((resolve) => {
              release = () => resolve(jsonResponse(200, body))
            })
          },
        })
        const { router } = await openHub()
        await tileIn(HAEM_CHEM, 'Tests completed')
        const before = screen.getByText(note)

        hold = true
        await router.navigate({
          to: '/hub',
          search: { range: 'custom', from: '2026-11-10', to: '2026-11-17' },
        })
        expect(
          await screen.findByText(/^Showing 20 Oct – 18 Nov 2026 while the figures for /),
        ).toBeVisible()
        // The same line, still there: the figures on screen still end today.
        expect(screen.getByText(note)).toBe(before)

        release?.()
        await waitFor(() => expect(screen.queryByText(/^Showing /)).toBeNull())
        expect(screen.queryByText(note)).toBeNull()
      })
    })

    it('sends a custom range from the URL as from and to', async () => {
      const backend = asUser('director')
      await openHub('/hub?range=custom&from=2026-10-01&to=2026-10-31')
      await screen.findByText(/^Figures for 1 Oct – 31 Oct 2026\. /)
      expect(hubRequests(backend)).toEqual([{ from: '2026-10-01', to: '2026-10-31' }])
    })

    it('falls back to 30 days for a URL range the API refuses (dashboard bounds)', async () => {
      const backend = asUser('director')
      const { router } = await openHub('/hub?range=custom&from=1999-12-01&to=1999-12-31')
      await screen.findByText(/^Figures for 20 Oct – 18 Nov 2026/)
      expect(hubRequests(backend)).toEqual([{ range: '30d' }])
      expect(router.state.location.searchStr).toBe('')
    })
  })

  describe('drill-in', () => {
    it('opens each department dashboard, keeping the range', async () => {
      asUser('director')
      const { router, user } = await openHub('/hub?range=90d')
      await screen.findByText(/^Figures for 21 Aug – 18 Nov 2026/)
      await user.click(screen.getByRole('link', { name: 'View Serology dashboard' }))
      await screen.findByRole(
        'heading',
        { level: 1, name: 'Serology dashboard' },
        { timeout: 5_000 },
      )
      expect(router.state.location.pathname).toBe('/d/serology')
      expect(router.state.location.search).toEqual({ range: '90d' })
    })

    it('links to the dashboard without a range when the range is the default', async () => {
      asUser('director')
      await openHub()
      expect(
        await within(await panel(HAEM_CHEM)).findByRole('link', {
          name: 'View Haematology/Chemistry dashboard',
        }),
      ).toHaveAttribute('href', '/d/haem-chem')
    })
  })

  describe('QC readiness (S2.5)', () => {
    it.each(['PREPARING', 'FAILED', 'DISABLED'] as const)(
      'a QC section typed unavailable (%s) says it is being prepared, never passing or zero',
      async (state) => {
        asUser('director', { hubQcState: () => state })
        await openHub()
        for (const department of [HAEM_CHEM, SEROLOGY]) {
          const qc = await tileIn(department, 'QC status')
          expect(qc).toHaveTextContent(QC_PREPARING_TEXT)
          expect(qc).not.toHaveTextContent(/\d/)
          expect(qc).not.toHaveTextContent(/accepted|pass|rejected|No QC runs|Last violation/i)
          expect(within(qc).queryByText(/./, { selector: '[data-slot="badge"]' })).toBeNull()
          // The results figures are unaffected.
          expect(await tileIn(department, 'Tests completed')).toHaveTextContent('1,200')
        }
      },
    )

    it('replaces the notice with the figures when QC results become ready', async () => {
      let state: QcState = 'PREPARING'
      asUser('director', { hubQcState: () => state })
      const { queryClient } = await openHub()
      expect(await tileIn(HAEM_CHEM, 'QC status')).toHaveTextContent(QC_PREPARING_TEXT)

      state = 'READY'
      await queryClient.refetchQueries({ queryKey: hubKeys.all() })
      await waitFor(async () =>
        expect(await tileIn(HAEM_CHEM, 'QC status')).toHaveTextContent('1 rejected'),
      )
      for (const department of [HAEM_CHEM, SEROLOGY]) {
        const qc = await tileIn(department, 'QC status')
        expect(qc).not.toHaveTextContent(QC_PREPARING_TEXT)
        expect(within(qc).getByText('Reject')).toBeVisible()
      }
    })

    it('a department without QC_READ says so, never "being prepared", with no figures', async () => {
      asUser('director', {
        hubQcState: (department) => (department === 'haem-chem' ? 'NOT_PERMITTED' : 'READY'),
      })
      await openHub()
      const qc = await tileIn(HAEM_CHEM, 'QC status')
      expect(qc).toHaveTextContent(QC_NOT_PERMITTED_TEXT)
      expect(qc).toHaveTextContent(
        'You do not have access to quality-control results for this department.',
      )
      expect(qc).not.toHaveTextContent(QC_PREPARING_TEXT)
      expect(qc).not.toHaveTextContent(/\d|rejected|No QC runs|Last violation/)
      expect(within(qc).queryByText(/./, { selector: '[data-slot="badge"]' })).toBeNull()
      // The other department is unaffected.
      expect(await tileIn(SEROLOGY, 'QC status')).toHaveTextContent('1 rejected')
    })
  })

  describe('states', () => {
    it('shows a loading state until the figures arrive', async () => {
      let release: (() => void) | undefined
      asUser('director', {
        hub: () => {
          const { range, previousRange } = periods({ range: '30d' }, NOW)
          const body = hubFixture(
            ['haem-chem', 'serology'],
            range,
            previousRange,
            defaultFigures(30),
          )
          return new Promise<Response>((resolve) => {
            release = () => resolve(jsonResponse(200, body))
          })
        },
      })
      await openHub()
      expect(await screen.findByText('Loading the figures…')).toHaveAttribute('role', 'status')
      release?.()
      expect(await tileIn(HAEM_CHEM, 'Tests completed')).toHaveTextContent('1,200')
      expect(screen.queryByText('Loading the figures…')).not.toBeInTheDocument()
    })

    it('says statistics are being prepared on a 503, and shows the figures once ready', async () => {
      let preparing = true
      const backend = asUser('director', {
        hub: () =>
          preparing
            ? jsonResponse(503, problem(503, 'Statistics are being prepared'), {
                'Retry-After': '10',
              })
            : undefined,
      })
      const { queryClient } = await openHub()
      expect(await screen.findByText('Statistics are being prepared')).toBeVisible()
      expect(screen.getByText(/This page tries again in 10 seconds\./)).toBeVisible()
      expect(screen.queryByRole('region', { name: HAEM_CHEM })).toBeNull()
      expect(hubRequests(backend)).toHaveLength(1)

      preparing = false
      await queryClient.refetchQueries({ queryKey: hubKeys.all() })
      expect(await tileIn(HAEM_CHEM, 'Tests completed')).toHaveTextContent('1,200')
      expect(screen.queryByText('Statistics are being prepared')).not.toBeInTheDocument()
    })

    it('shows an error with a way to try again', async () => {
      let failing = true
      asUser('director', {
        hub: () => (failing ? jsonResponse(500, problem(500, 'Internal Server Error')) : undefined),
      })
      const { user } = await openHub()
      const alert = await screen.findByRole('alert', {}, { timeout: 5_000 })
      expect(alert).toHaveTextContent('The figures could not be loaded.')
      expect(alert).toHaveTextContent(
        'Something went wrong on the server. Try again in a few minutes.',
      )
      failing = false
      await user.click(screen.getByRole('button', { name: 'Try again' }))
      expect(await tileIn(HAEM_CHEM, 'Tests completed')).toHaveTextContent('1,200')
    })
  })

  describe('access', () => {
    it.each(['haemchem.head', 'haemchem.entry', 'serology.head', 'serology.entry'] as const)(
      '%s gets Page not found inside the shell, without asking the API, and no hub link',
      async (login) => {
        const backend = asUser(login)
        renderRoute('/hub')
        expect(
          await screen.findByRole(
            'heading',
            { level: 1, name: 'Page not found' },
            { timeout: 5_000 },
          ),
        ).toBeVisible()
        const nav = screen.getByRole('navigation', { name: 'Main navigation' })
        expect(within(nav).queryByRole('link', { name: 'Director hub' })).toBeNull()
        expect(hubRequests(backend)).toEqual([])
      },
    )

    it('shows Page not found when the server refuses the hub (403)', async () => {
      asUser('director', { hub: () => jsonResponse(403, problem(403, 'Forbidden')) })
      renderRoute('/hub')
      expect(
        await screen.findByRole(
          'heading',
          { level: 1, name: 'Page not found' },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      expect(screen.queryByRole('heading', { level: 1, name: 'Director hub' })).toBeNull()
    })

    it.each(['director', 'admin'] as const)(
      'sends %s from / to the hub, with the Director hub first and current',
      async (login) => {
        asUser(login)
        const { router } = renderRoute('/')
        await screen.findByRole('heading', { level: 1, name: 'Director hub' }, { timeout: 5_000 })
        expect(router.state.location.pathname).toBe('/hub')
        const nav = screen.getByRole('navigation', { name: 'Main navigation' })
        expect(within(nav).getAllByRole('heading')[0]).toHaveTextContent('Overview')
        const links = within(nav).getAllByRole('link')
        expect(links[0]).toHaveTextContent('Director hub')
        expect(links[0]).toHaveAttribute('aria-current', 'page')
      },
    )
  })

  describe('Microbiology panel (S3b.10)', () => {
    it('comes after the results panels, across the full width, in one row of four tiles with no QC tile (D80)', async () => {
      asDirectorWithMicro()
      await openHub()
      expect(screen.getByText("Each department's main figures, side by side.")).toBeVisible()
      await tileIn(MICRO, 'Cultures received')
      const departments = within(screen.getByRole('region', { name: 'Departments' }))
      // The API orders by code (haem-chem, micro, serology); the page draws results panels first.
      expect(departments.getAllByRole('heading', { level: 2 }).map((h) => h.textContent)).toEqual([
        HAEM_CHEM,
        SEROLOGY,
        MICRO,
      ])

      const micro = await panel(MICRO)
      expect(micro).toHaveAttribute('data-slot', 'hub-panel')
      // Not part of the results panels' shared rows; the full width at xl.
      expect(micro).not.toHaveClass('grid-rows-subgrid')
      expect(micro).not.toHaveClass('row-span-3')
      expect(micro).toHaveClass('xl:col-span-2')
      // Exactly two direct children: the heading block, then one tile row.
      const children = Array.from(micro.children) as HTMLElement[]
      expect(children).toHaveLength(2)
      const [heading, row] = children
      expect(heading).not.toHaveAttribute('data-slot', 'hub-row')
      expect(within(heading!).getByRole('heading', { level: 2, name: MICRO })).toBeVisible()
      expect(
        within(heading!).getByRole('link', { name: 'View Microbiology dashboard' }),
      ).toBeVisible()
      expect(within(heading!).getByText('All facilities')).toBeVisible()
      expect(row).toHaveAttribute('data-slot', 'hub-row')
      expect(row).toHaveClass('xl:grid-cols-5')
      expect(
        Array.from(row!.querySelectorAll('[data-slot="kpi"] > p:first-child')).map(
          (label) => label.textContent,
        ),
      ).toEqual([...CULTURE_LABELS, RESISTANCE_LABEL])
      // The panel's KPIs include the all-specimens "Cultures positive" (S3b.15): never on the hub.
      expect(within(micro).queryByRole('group', { name: 'Cultures positive' })).toBeNull()
      expect(micro).not.toHaveTextContent('Cultures positive')
      // The resistance tile takes the last two of the five columns.
      expect(await tileIn(MICRO, RESISTANCE_LABEL)).toHaveClass('xl:col-span-2')

      // No QC tile for Microbiology; the other departments keep theirs.
      expect(within(micro).queryByRole('group', { name: 'QC status' })).toBeNull()
      expect(within(micro).queryByText(/QC|quality control/i)).toBeNull()
      for (const department of [HAEM_CHEM, SEROLOGY]) {
        expect(await tileIn(department, 'QC status')).toHaveTextContent('1 rejected')
      }
    })

    it.each([
      [
        '90 days, a share for every phenotype',
        '/hub?range=90d',
        '/d/micro?range=90d',
        NATIONAL_FIGURES,
        false,
      ],
      ['30 days, blood cultures under 30', '/hub', '/d/micro', FACILITY_FIGURES, false],
      [
        'an empty hub',
        '/hub?range=custom&from=2025-01-01&to=2025-01-31',
        '/d/micro?range=custom&from=2025-01-01&to=2025-01-31',
        NO_FIGURES,
        true,
      ],
    ] as const)(
      'the culture tiles read exactly as on the Microbiology dashboard: %s',
      async (_case, hubPath, dashboardPath, amr, empty) => {
        asDirectorWithMicro({
          amrFigures: () => amr,
          ...(empty ? { figures: emptyFigures } : {}),
        })
        await openHub(hubPath)
        await screen.findByText(/^Figures for /)
        const hubTexts: string[] = []
        for (const label of CULTURE_LABELS) {
          hubTexts.push((await tileIn(MICRO, label)).textContent ?? '')
        }
        if (amr === FACILITY_FIGURES) {
          // Rates from fewer than 30 blood cultures carry the low-confidence note (D64).
          const note = lowConfidenceNote(12, 'blood cultures')!
          expect(await tileIn(MICRO, 'Blood cultures positive')).toHaveTextContent(note)
          expect(await tileIn(MICRO, 'Blood cultures possibly contaminated')).toHaveTextContent(
            note,
          )
        }
        cleanup()
        vi.unstubAllGlobals()

        stubAmrBackend({ me: DIRECTOR_WITH_MICRO, now: NOW, figures: () => amr })
        renderRoute(dashboardPath)
        await screen.findByText(/^Figures for /, {}, { timeout: 5_000 })
        for (const [index, label] of CULTURE_LABELS.entries()) {
          const shown = (await screen.findByRole('group', { name: label })).textContent ?? ''
          // The one stated exemption: on an empty hub the page says the advice once, not in a tile.
          const expected = empty ? shown.replace('Choose another time range.', '') : shown
          if (empty) expect(shown).toContain('Choose another time range.')
          expect(hubTexts[index]).toBe(expected)
        }
      },
    )

    it('an empty hub says "Choose another time range." once, in no Microbiology tile', async () => {
      asDirectorWithMicro({ figures: emptyFigures, amrFigures: () => NO_FIGURES })
      await openHub('/hub?range=custom&from=2025-01-01&to=2025-01-31')
      await screen.findByRole('heading', {
        name: (name) => asRead(name) === 'No tests, results or QC runs in 1 Jan – 31 Jan 2025.',
      })
      expect(screen.getAllByText(/Choose another time range\./)).toHaveLength(1)
      expect(await panel(MICRO)).not.toHaveTextContent('Choose another time range')
      expect(await tileIn(MICRO, 'Cultures received')).toHaveTextContent('No cultures received')
      const resistance = await tileIn(MICRO, RESISTANCE_LABEL)
      expect(resistance).toHaveTextContent('No isolates')
      expect(resistance).not.toHaveTextContent('A share is shown from 30')
    })

    it('is not called empty while a culture is in the period', async () => {
      asDirectorWithMicro({
        figures: emptyFigures,
        amrFigures: () => ({ ...NO_FIGURES, cultures: { performed: 1, rejected: 0 } }),
      })
      await openHub('/hub?range=custom&from=2025-01-01&to=2025-01-31')
      expect(await tileIn(MICRO, 'Cultures received')).toHaveTextContent('1 performed, 0 rejected.')
      expect(screen.queryByText(/^No tests, results or QC runs in /)).toBeNull()
    })

    it('labels each phenotype as the dashboard does, the organism group in italics', async () => {
      asDirectorWithMicro()
      await openHub()
      const tile = await tileIn(MICRO, RESISTANCE_LABEL)
      const terms = Array.from(tile.querySelectorAll('dt'))
      expect(terms.map((term) => term.textContent)).toEqual([
        PHENOTYPE_LABELS.ESBL,
        PHENOTYPE_LABELS.CRE,
        PHENOTYPE_LABELS.MRSA,
      ])
      expect(
        terms.map((term) => term.querySelector('i[data-slot="organism"]')?.textContent),
      ).toEqual(['Enterobacterales', 'Enterobacterales', 'Staphylococcus aureus'])
      // The API's shares, with the counts behind them; no interval (it stays on the dashboard).
      expect(tile).toHaveTextContent('27.5%')
      expect(tile).not.toHaveTextContent('confidence interval')
      expect(tile).not.toHaveTextContent('A share is shown from 30 screened isolates.')
    })

    it('lists ESBL, CRE and MRSA in a <dl>, each label, headline and the hub’s two count lines (D80)', async () => {
      asDirectorWithMicro()
      await openHub()
      const tile = await tileIn(MICRO, RESISTANCE_LABEL)
      const list = tile.querySelector('dl')!
      const groups = Array.from(list.children) as HTMLElement[]
      expect(groups.map((group) => group.dataset.phenotype)).toEqual(['ESBL', 'CRE', 'MRSA'])
      const expected = {
        ESBL: ['27.5%', '22 of 80 screened isolates.', '4 not screened.'],
        CRE: ['6.3%', '5 of 80 screened isolates.', '4 not screened.'],
        MRSA: ['29.0%', '9 of 31 screened isolates.', '2 not screened.'],
      } as const
      for (const group of groups) {
        const parts = Array.from(group.children)
        // Exactly three element children: label, headline, counts (a three-row subgrid from lg).
        expect(parts.map((part) => part.tagName)).toEqual(['DT', 'DD', 'DD'])
        expect(group).toHaveClass('lg:grid-rows-subgrid', 'lg:row-span-3')
        const [headline, first, second] = expected[group.dataset.phenotype as keyof typeof expected]
        expect(parts[0]).toHaveTextContent(
          PHENOTYPE_LABELS[group.dataset.phenotype as keyof typeof expected],
        )
        expect(parts[1]).toHaveTextContent(headline)
        expect(parts[1]).toHaveClass('tabular-nums')
        // The two count lines, each its own line, without the phenotype (the label names it).
        expect(Array.from(parts[2]!.children).map((line) => line.textContent)).toEqual([
          first,
          second,
        ])
      }
      expect(list).toHaveClass('lg:grid-cols-3')
    })

    it('never shows a percentage under 30 screened isolates, shows one from 30, and says when there are none', async () => {
      asDirectorWithMicro({
        amrFigures: () => ({
          ...NATIONAL_FIGURES,
          phenotypes: { ESBL: [3, 9, 1], CRE: [9, 30, 0], MRSA: [0, 0, 0] },
        }),
      })
      await openHub()
      const tile = await tileIn(MICRO, RESISTANCE_LABEL)
      const entry = (phenotype: string) =>
        tile.querySelector<HTMLElement>(`[data-phenotype="${phenotype}"]`)!
      const lines = (phenotype: string) =>
        Array.from(entry(phenotype).querySelectorAll('dd:nth-of-type(2) > span')).map(
          (line) => line.textContent,
        )
      // Too few: the words (muted, not a figure) and the counts, never a percentage.
      expect(entry('ESBL')).toHaveTextContent('Too few isolates')
      // Regular weight: the theme defines no medium weight (code review round 2).
      expect(entry('ESBL').querySelector('dd')).toHaveClass('text-sm', 'text-muted')
      expect(entry('ESBL').querySelector('dd')).not.toHaveClass('font-medium')
      expect(lines('ESBL')).toEqual(['3 of 9 screened isolates.', '1 not screened.'])
      expect(entry('ESBL').textContent).not.toContain('%')
      // Exactly 30 screened: the API's share.
      expect(entry('CRE')).toHaveTextContent('30.0%')
      expect(lines('CRE')).toEqual(['9 of 30 screened isolates.', '0 not screened.'])
      expect(entry('CRE')).not.toHaveTextContent('Too few isolates')
      // None screened or unscreened: "No isolates" and neither count line (two children only).
      expect(entry('MRSA')).toHaveTextContent('No isolates')
      expect(entry('MRSA').children).toHaveLength(2)
      expect(entry('MRSA').querySelectorAll('dd')).toHaveLength(1)
      expect(entry('MRSA').textContent).not.toMatch(/\d/)
      // A phenotype with isolates has no share: the footnote says why, once.
      expect(within(tile).getAllByText('A share is shown from 30 screened isolates.')).toHaveLength(
        1,
      )
    })

    it('reserves no height: the Microbiology row stretches to its tallest tile (D83)', async () => {
      asDirectorWithMicro()
      await openHub()
      const classes = (element: Element) => Array.from(element.classList)
      // Plain or with a breakpoint prefix (`xl:items-start`, `xl:min-h-81`).
      const ALIGN = /(^|:)items-/
      const MIN_HEIGHT = /(^|:)min-h-/
      // No align-items class: the grid's default stretch gives the four tiles one height.
      const row = (await panel(MICRO)).querySelector(':scope > [data-slot="hub-row"]')!
      expect(classes(row).filter((name) => ALIGN.test(name))).toEqual([])
      // The culture tiles drop the dashboard's reserve: min-h-0 and no other min-height.
      for (const label of CULTURE_LABELS) {
        const tile = await tileIn(MICRO, label)
        expect(tile).toHaveClass('min-h-0')
        expect(tile).not.toHaveClass(CULTURE_TILE_HEIGHT)
        expect(classes(tile).filter((name) => MIN_HEIGHT.test(name))).toEqual(['min-h-0'])
      }
      // The resistance tile's root has none (its label keeps its two-line min-h-10).
      const resistance = await tileIn(MICRO, RESISTANCE_LABEL)
      expect(classes(resistance).filter((name) => MIN_HEIGHT.test(name))).toEqual([])
    })

    it('drills in to the Microbiology dashboard for the same range, every facility', async () => {
      asDirectorWithMicro()
      await openHub('/hub?range=90d')
      await screen.findByText(/^Figures for 21 Aug – 18 Nov 2026/)
      const link = within(await panel(MICRO)).getByRole('link', {
        name: 'View Microbiology dashboard',
      })
      expect(link).toHaveAttribute('href', '/d/micro?range=90d')
      cleanup()

      asDirectorWithMicro()
      await openHub()
      expect(
        await within(await panel(MICRO)).findByRole('link', {
          name: 'View Microbiology dashboard',
        }),
      ).toHaveAttribute('href', '/d/micro')
      expect(document.body.innerHTML).not.toMatch(/facility=|resistance=/)
    })

    it('names, ranks and recommends no antibiotic (D51)', async () => {
      asDirectorWithMicro({ amrFigures: () => FACILITY_FIGURES })
      await openHub()
      await tileIn(MICRO, RESISTANCE_LABEL)
      // The shared D51 lists (src/test/d51.ts, read from the backend's test resources; S3b.12).
      expect(document.body.textContent).not.toMatch(D51_BANNED)
      expect(document.body.textContent).not.toMatch(TREATMENT_WORDS)
    })

    it('is ready with Microbiology’s QC not configured, and not while Haem/Chem’s is being prepared', async () => {
      asDirectorWithMicro()
      await openHub()
      await tileIn(MICRO, 'Cultures received')
      await waitFor(() => expect(isPageReady()).toBe(true))
      cleanup()
      vi.unstubAllGlobals()

      asDirectorWithMicro({
        hubQcState: (department) => (department === 'haem-chem' ? 'PREPARING' : 'READY'),
      })
      await openHub()
      expect(await tileIn(HAEM_CHEM, 'QC status')).toHaveTextContent(QC_PREPARING_TEXT)
      await tileIn(MICRO, 'Cultures received')
      expect(isPageReady()).toBe(false)
      await act(() => new Promise((resolve) => setTimeout(resolve, 300)))
      expect(isPageReady()).toBe(false)
    })

    it('keeps the "counts include today" line once, after the status line, while a new range loads', async () => {
      const note = 'Counts include today, which is not over yet, so they may still go up.'
      let hold = false
      let release: (() => void) | undefined
      asDirectorWithMicro({
        hub: (request) => {
          if (!hold || new URL(request.url).searchParams.get('range') !== '90d') return undefined
          const { range, previousRange } = periods({ range: '90d' }, NOW)
          const body = hubFixture(
            ['haem-chem', 'micro', 'serology'],
            range,
            previousRange,
            defaultFigures(90),
          )
          return new Promise<Response>((resolve) => {
            release = () => resolve(jsonResponse(200, body))
          })
        },
      })
      const { user } = await openHub()
      await tileIn(MICRO, 'Cultures received')
      const lines = screen.getAllByText(note)
      expect(lines).toHaveLength(1)
      const line = lines[0]!
      const status = screen.getByText(/^Figures for 20 Oct – 18 Nov 2026, today so far\./)
      expect(status.nextElementSibling).toBe(line)
      expect(line.closest('[data-slot="hub-panel"]')).toBeNull()

      hold = true
      await user.click(screen.getByRole('button', { name: '90 days' }))
      expect(
        await screen.findByText('Showing 20 Oct – 18 Nov 2026 while the 90-day figures load.'),
      ).toBeVisible()
      // The old panel stays on screen, busy; the line is the same one.
      expect(screen.getByRole('region', { name: 'Departments' })).toHaveAttribute(
        'aria-busy',
        'true',
      )
      expect(await tileIn(MICRO, 'Cultures received')).toHaveTextContent('420')
      expect(screen.getAllByText(note)).toEqual([line])

      release?.()
      await waitFor(() => expect(screen.queryByText(/^Showing /)).toBeNull())
      expect(screen.getAllByText(note)).toHaveLength(1)
    })

    it('a results department without QC shows no QC tile, its positivity across the row', async () => {
      asDirectorWithMicro({
        hubQcState: (department) => (department === 'serology' ? 'NOT_CONFIGURED' : 'READY'),
      })
      await openHub()
      const serology = await panel(SEROLOGY)
      await within(serology).findByRole('group', { name: 'Dengue IgM positivity' })
      expect(within(serology).queryByRole('group', { name: 'QC status' })).toBeNull()
      expect(within(serology).getByRole('group', { name: 'Dengue IgM positivity' })).toHaveClass(
        'col-span-2',
      )
      expect(await tileIn(HAEM_CHEM, 'QC status')).toHaveTextContent('1 rejected')
    })

    it('a results department with neither positivity nor QC renders no empty second row', async () => {
      // Haem/Chem configures no positivity; here it configures no QC either.
      asDirectorWithMicro({
        hubQcState: (department) => (department === 'haem-chem' ? 'NOT_CONFIGURED' : 'READY'),
      })
      await openHub()
      const haemChem = await panel(HAEM_CHEM)
      await within(haemChem).findByRole('group', { name: 'Tests completed' })
      // Still three rows of the page grid, so the panels beside it keep their alignment.
      expect(haemChem).toHaveClass('grid-rows-subgrid', 'row-span-3')
      // The heading block and one tile row: no empty row.
      const children = Array.from(haemChem.children)
      expect(children).toHaveLength(2)
      const rows = haemChem.querySelectorAll(':scope > [data-slot="hub-row"]')
      expect(rows).toHaveLength(1)
      expect(
        Array.from(rows[0]!.querySelectorAll('[data-slot="kpi"] > p:first-child')).map(
          (label) => label.textContent,
        ),
      ).toEqual(['Tests completed', 'Median turnaround time'])
      expect(within(haemChem).queryByRole('group', { name: 'QC status' })).toBeNull()
      // Serology keeps its two rows; Microbiology has its own one row (D80).
      expect(
        (await panel(SEROLOGY)).querySelectorAll(':scope > [data-slot="hub-row"]'),
      ).toHaveLength(2)
      expect((await panel(MICRO)).querySelectorAll(':scope > [data-slot="hub-row"]')).toHaveLength(
        1,
      )
    })
  })

  describe('Microbiology for the Admin (S3b.10)', () => {
    it('shows nothing of Microbiology, and asks for nothing but the hub', async () => {
      const backend = asUser('admin')
      await openHub()
      await tileIn(HAEM_CHEM, 'Tests completed')
      expect(
        within(screen.getByRole('region', { name: 'Departments' }))
          .getAllByRole('heading', { level: 2 })
          .map((heading) => heading.textContent),
      ).toEqual([HAEM_CHEM, SEROLOGY])
      expect(document.body.textContent).not.toMatch(/Microbiology|culture|ESBL|isolate/i)
      const sent = sentRequests(backend)
        .map((request) => new URL(request.url).pathname)
        .filter((path) => path !== '/api/v1/me' && !path.startsWith('/api/v1/notifications'))
      // S3.6a: the shell's own departments list (for the Quality control link; the API
      // scopes it to the Admin's departments), asked exactly once, like /me.
      expect(sent.filter((path) => path === '/api/v1/departments')).toEqual(['/api/v1/departments'])
      const figures = sent.filter((path) => path !== '/api/v1/departments')
      expect(figures.length).toBeGreaterThan(0)
      for (const path of figures) expect(path).toBe('/api/v1/hub')
    })
  })
})
