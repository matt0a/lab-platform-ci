import { onlineManager, QueryClient, QueryClientProvider, useQuery } from '@tanstack/react-query'
import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import type { ReactNode } from 'react'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import {
  defaultFigures,
  stubDashboardBackend,
  type DashboardBackendOptions,
} from '@/test/dashboardBackend'
import type { Notification } from '@/api/notifications'
import { qcAlert, stubAlertsBackend } from '@/test/alertsBackend'
import { MICRO_HEAD, stubAmrBackend, type AmrBackendOptions } from '@/test/amrBackend'
import { resultFixture, stubEntryBackend } from '@/test/entryBackend'
import { jsonResponse, problem, resetSession, signIn } from '@/test/fakeApi'
import { refusedOffsetPage } from '@/test/fakeCursor'
import { ME_FIXTURES, type SeededLogin } from '@/test/meFixtures'
import { LOTS, stubQcBackend, type QcBackendState } from '@/test/qcBackend'
import { renderRoute } from '@/test/renderRoute'
import { TODAY_COUNTS_NOTE } from '@/features/dashboard/dashboardView'
import { QC_PREPARING_TEXT } from '@/features/dashboard/QcKpi'

import { mainContentReady, usePageReady } from './pageReady'
import { PageReadyProvider } from './PageReadyProvider'

/*
 * The page-ready marker (plan S2.11): `data-ready="true"` on `#main-content`
 * only when the page's real data is on screen, every query has settled and
 * every chart is drawn; never while loading, on an error, or while statistics
 * or QC results are being prepared. The browser timing (`e2e/perf.spec.ts`)
 * measures navigation start to this marker.
 */

const HOUR = 3_600_000
/** 18 Nov 2026, 12:00 in Guyana. */
const NOW = new Date('2026-11-18T16:00:00Z')

const main = () => document.getElementById('main-content')!
const isReady = () => main().getAttribute('data-ready') === 'true'

/** The marker stays off: checked now and again after the page had time to settle. */
async function expectNeverReady() {
  expect(isReady()).toBe(false)
  await act(() => new Promise((resolve) => setTimeout(resolve, 300)))
  expect(isReady()).toBe(false)
}

function fragment(html: string) {
  const element = document.createElement('main')
  element.innerHTML = html
  return element
}

describe('mainContentReady', () => {
  it('is true for content with every chart drawn, nothing busy and no error', () => {
    expect(mainContentReady(fragment('<p>Figures</p>'))).toBe(true)
    expect(
      mainContentReady(
        fragment(
          '<div data-slot="chart-area" data-ready="true"></div><div data-slot="chart-area" data-ready="true"></div>',
        ),
      ),
    ).toBe(true)
  })

  it('is false while any chart area is not drawn yet (lazy chart, or ECharts still drawing)', () => {
    expect(
      mainContentReady(
        fragment(
          '<div data-slot="chart-area" data-ready="true"></div><div data-slot="chart-area"></div>',
        ),
      ),
    ).toBe(false)
    expect(
      mainContentReady(fragment('<div data-slot="chart-area" data-ready="false"></div>')),
    ).toBe(false)
  })

  it('is false when a chart could not be loaded or drawn (its fallback is an error state)', () => {
    expect(
      mainContentReady(
        fragment(
          '<div data-slot="chart-area" data-ready="true"></div><section data-slot="chart-failed"><p>The chart could not be drawn.</p></section>',
        ),
      ),
    ).toBe(false)
  })

  it('is false while anything is busy, or when an error is shown', () => {
    expect(mainContentReady(fragment('<section aria-busy="true"></section>'))).toBe(false)
    expect(mainContentReady(fragment('<p role="alert">Could not be loaded.</p>'))).toBe(false)
  })
})

describe('PageReadyProvider with usePageReady', () => {
  let release: ((value: string) => void) | undefined

  function Page({ extra = false, ready }: { extra?: boolean; ready?: boolean }) {
    const query = useQuery({
      queryKey: ['figures'],
      queryFn: () => new Promise<string>((resolve) => (release = resolve)),
    })
    useQuery({
      queryKey: ['other'],
      queryFn: () => new Promise<string>(() => {}),
      enabled: extra,
    })
    usePageReady(ready ?? query.isSuccess)
    return <p>{query.data ?? 'Loading…'}</p>
  }

  function renderPage(page: ReactNode) {
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    const view = render(
      <QueryClientProvider client={client}>
        <main id="main-content">
          <PageReadyProvider>{page}</PageReadyProvider>
        </main>
      </QueryClientProvider>,
    )
    return { ...view, client }
  }

  it('is set once the page says its data is on screen and nothing is fetching', async () => {
    renderPage(<Page />)
    expect(isReady()).toBe(false)
    act(() => release?.('Figures'))
    await screen.findByText('Figures')
    await waitFor(() => expect(isReady()).toBe(true))
  })

  it('is not set while another query is still fetching', async () => {
    renderPage(<Page extra />)
    act(() => release?.('Figures'))
    await screen.findByText('Figures')
    await expectNeverReady()
  })

  it('is not set while the page says it is not ready (error, being prepared, older figures)', async () => {
    renderPage(<Page ready={false} />)
    act(() => release?.('Figures'))
    await screen.findByText('Figures')
    await expectNeverReady()
  })

  it('waits for every chart in the main content to be drawn', async () => {
    renderPage(
      <>
        <Page />
        <div data-slot="chart-area" data-testid="chart" />
      </>,
    )
    act(() => release?.('Figures'))
    await screen.findByText('Figures')
    await expectNeverReady()
    // The chart wrapper marks its area once ECharts has drawn it.
    act(() => screen.getByTestId('chart').setAttribute('data-ready', 'true'))
    await waitFor(() => expect(isReady()).toBe(true))
    // A redraw (new figures) takes it away until drawn again.
    act(() => screen.getByTestId('chart').setAttribute('data-ready', 'false'))
    await waitFor(() => expect(isReady()).toBe(false))
  })

  it('is removed when the page goes away, and absent for pages that never report', async () => {
    const view = renderPage(<Page />)
    act(() => release?.('Figures'))
    await waitFor(() => expect(isReady()).toBe(true))
    view.rerender(
      <QueryClientProvider client={view.client}>
        <main id="main-content">
          <PageReadyProvider>
            <p>Another page</p>
          </PageReadyProvider>
        </main>
      </QueryClientProvider>,
    )
    expect(isReady()).toBe(false)
    await expectNeverReady()
  })
})

/*
 * The six timed pages on the real route tree against the fake backends. Only
 * Date is faked (not at all for the alerts list); for the pages with charts it
 * moves on, so ECharts can finish drawing (with a frozen clock it never reports
 * "finished").
 */
describe('the timed pages', { timeout: 30_000 }, () => {
  beforeAll(async () => {
    await import('@/components/charts/EChart')
    await import('@/features/dashboard/DashboardPage')
    await import('@/features/hub/HubPage')
    await import('@/features/results/ResultsPage')
    await import('@/features/qc/LeveyJenningsPage')
    await import('@/features/amr/AmrDashboardPage')
    await import('@/features/alerts/AlertsPage')
  }, 60_000)

  beforeEach(() => resetSession())
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  function moving() {
    vi.useFakeTimers({ toFake: ['Date'], shouldAdvanceTime: true })
    vi.setSystemTime(NOW)
  }
  function frozen() {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(NOW)
  }
  function session(login: SeededLogin) {
    signIn(`test-token-${login}`, new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString())
  }
  function dashboardUser(login: SeededLogin, options: Partial<DashboardBackendOptions> = {}) {
    stubDashboardBackend({ me: ME_FIXTURES[login], now: NOW, ...options })
    session(login)
  }
  /** `micro.head` on the Microbiology (AMR) dashboard's fake backend (S3b.9c). */
  function amrUser(options: Partial<AmrBackendOptions> = {}) {
    stubAmrBackend({ me: MICRO_HEAD, now: NOW, ...options })
    signIn('test-token-micro.head', new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString())
  }
  /** Every chart area in the main content drawn by the chart wrapper. */
  async function chartsDrawn() {
    await waitFor(
      () => {
        const areas = main().querySelectorAll('[data-slot="chart-area"]')
        expect(areas.length).toBeGreaterThan(0)
        for (const area of areas) expect(area).toHaveAttribute('data-ready', 'true')
      },
      { timeout: 15_000 },
    )
  }

  describe('Director hub', () => {
    beforeEach(frozen)

    it('is ready once the figures are on screen', async () => {
      dashboardUser('director')
      renderRoute('/hub')
      expect(
        await screen.findByRole('region', { name: 'Haematology/Chemistry' }, { timeout: 5_000 }),
      ).toBeVisible()
      await waitFor(() => expect(isReady()).toBe(true))
    })

    it('is ready with the "counts include today" line and a "Data starts" tile on screen (S2.16)', async () => {
      dashboardUser('director', {
        figures: (days) => ({
          ...defaultFigures(days),
          dataFrom: (department) => (department === 'serology' ? '2026-11-01' : '2026-01-05'),
        }),
      })
      renderRoute('/hub')
      await screen.findByText(TODAY_COUNTS_NOTE, undefined, { timeout: 5_000 })
      await screen.findByText('Data starts 1 Nov 2026.', undefined, { timeout: 5_000 })
      await waitFor(() => expect(isReady()).toBe(true))
    })

    it('is not ready while the figures load', async () => {
      dashboardUser('director', { hub: () => new Promise<Response>(() => {}) })
      renderRoute('/hub')
      await screen.findByText('Loading the figures…', undefined, { timeout: 5_000 })
      await expectNeverReady()
    })

    it('is not ready while statistics are being prepared (503)', async () => {
      dashboardUser('director', {
        hub: () =>
          jsonResponse(503, problem(503, 'Statistics are being prepared'), { 'Retry-After': '10' }),
      })
      renderRoute('/hub')
      await screen.findByText('Statistics are being prepared', undefined, { timeout: 5_000 })
      await expectNeverReady()
    })

    it('is not ready while a department’s QC results are being prepared', async () => {
      dashboardUser('director', { hubQcState: () => 'PREPARING' })
      renderRoute('/hub')
      await screen.findAllByText(QC_PREPARING_TEXT, undefined, { timeout: 5_000 })
      await expectNeverReady()
    })

    it('is not ready on an error', async () => {
      dashboardUser('director', { hub: () => jsonResponse(500, problem(500, 'Server error')) })
      renderRoute('/hub')
      await screen.findByRole('alert', {}, { timeout: 5_000 })
      await expectNeverReady()
    })
  })

  describe('department dashboard', () => {
    /** Every chart area in the main content drawn by the chart wrapper. */
    async function everyChartDrawn() {
      await waitFor(
        () => {
          const areas = main().querySelectorAll('[data-slot="chart-area"]')
          expect(areas.length).toBeGreaterThan(0)
          for (const area of areas) expect(area).toHaveAttribute('data-ready', 'true')
        },
        { timeout: 15_000 },
      )
    }

    it('is ready once the figures are on screen and every chart is drawn', async () => {
      moving()
      dashboardUser('haemchem.head')
      renderRoute('/d/haem-chem')
      await screen.findByRole('group', { name: 'Tests completed' }, { timeout: 5_000 })
      await everyChartDrawn()
      await waitFor(() => expect(isReady()).toBe(true))
    })

    it('is ready with the data-start notes and the "counts include today" line on screen (S2.16)', async () => {
      moving()
      dashboardUser('haemchem.head', {
        figures: (days) => ({ ...defaultFigures(days), dataFrom: () => '2026-11-01' }),
      })
      renderRoute('/d/haem-chem')
      await screen.findByText(TODAY_COUNTS_NOTE, undefined, { timeout: 5_000 })
      // On the tile, and over the volume chart.
      expect(
        (await screen.findAllByText('Data starts 1 Nov 2026.', undefined, { timeout: 5_000 }))
          .length,
      ).toBeGreaterThan(0)
      await everyChartDrawn()
      await waitFor(() => expect(isReady()).toBe(true), { timeout: 15_000 })
    })

    it('is not ready while statistics are being prepared (503)', async () => {
      frozen()
      dashboardUser('haemchem.head', {
        dashboard: () =>
          jsonResponse(503, problem(503, 'Statistics are being prepared'), { 'Retry-After': '10' }),
      })
      renderRoute('/d/haem-chem')
      await screen.findByText('Statistics are being prepared', undefined, { timeout: 5_000 })
      await expectNeverReady()
    })

    it('is not ready while its QC sections are being prepared, though the other figures are shown', async () => {
      moving()
      dashboardUser('haemchem.head', { qcState: 'PREPARING' })
      renderRoute('/d/haem-chem')
      await screen.findByRole('group', { name: 'Tests completed' }, { timeout: 5_000 })
      await screen.findAllByText(new RegExp(QC_PREPARING_TEXT), undefined, { timeout: 5_000 })
      // Everything else finished: only the QC sections being prepared hold the marker back.
      await everyChartDrawn()
      await expectNeverReady()
    })

    it('is not ready on an error', async () => {
      frozen()
      dashboardUser('haemchem.head', {
        dashboard: () => jsonResponse(500, problem(500, 'Server error')),
      })
      renderRoute('/d/haem-chem')
      await screen.findByRole('alert', {}, { timeout: 5_000 })
      await expectNeverReady()
    })
  })

  describe('Microbiology (AMR) dashboard', () => {
    it('is ready once the tiles, every chart and the organisms table are on screen', async () => {
      moving()
      amrUser()
      renderRoute('/d/micro')
      await screen.findByRole('group', { name: 'Cultures received' }, { timeout: 5_000 })
      await screen.findByRole('table', { name: /^Top organisms/ }, { timeout: 5_000 })
      await chartsDrawn()
      await waitFor(() => expect(isReady()).toBe(true), { timeout: 15_000 })
    })

    it('is ready for one facility, and on the CRE tab', async () => {
      moving()
      amrUser()
      renderRoute('/d/micro?facility=GPH&resistance=cre')
      await screen.findByRole('heading', { name: /^CRE by month, GPH/ }, { timeout: 5_000 })
      await chartsDrawn()
      await waitFor(() => expect(isReady()).toBe(true), { timeout: 15_000 })
    })

    it('is not ready while a chart’s series loads', async () => {
      moving()
      amrUser({
        chart: (_request, metric) =>
          metric === 'amr.positivity' ? new Promise<Response>(() => {}) : undefined,
      })
      renderRoute('/d/micro')
      await screen.findByRole('group', { name: 'Cultures received' }, { timeout: 5_000 })
      await screen.findByText('Loading the chart…', undefined, { timeout: 5_000 })
      await expectNeverReady()
    })

    it('becomes ready once a held series arrives (never stuck unset)', async () => {
      moving()
      let hold = true
      let release: (() => void) | undefined
      const backend: Partial<AmrBackendOptions> = {
        chart: (_request, metric) =>
          // The organisms table's (and chart's) one request since S3b.15.
          hold && metric === 'amr.organisms'
            ? new Promise<Response>((resolve) => {
                release = () => {
                  hold = false
                  resolve(jsonResponse(500, problem(500, 'Server error')))
                }
              })
            : undefined,
      }
      amrUser(backend)
      renderRoute('/d/micro')
      await screen.findByText('Loading the table…', undefined, { timeout: 5_000 })
      await expectNeverReady()
      // The held request fails; the retry (shouldRetry: once) answers normally.
      release?.()
      await screen.findByRole('table', { name: /^Top organisms/ }, { timeout: 10_000 })
      await chartsDrawn()
      await waitFor(() => expect(isReady()).toBe(true), { timeout: 15_000 })
    })

    it('is not ready when a chart could not be loaded', async () => {
      moving()
      amrUser({
        chart: (_request, metric, groupBy) =>
          metric === 'amr.priority_resistance' && groupBy === 'month'
            ? jsonResponse(500, problem(500, 'Server error'))
            : undefined,
      })
      renderRoute('/d/micro')
      await screen.findByText('The chart could not be loaded.', undefined, { timeout: 10_000 })
      await expectNeverReady()
    })

    it('is not ready while statistics are being prepared (503)', async () => {
      frozen()
      amrUser({
        dashboard: () =>
          jsonResponse(503, problem(503, 'Statistics are being prepared'), { 'Retry-After': '10' }),
      })
      renderRoute('/d/micro')
      await screen.findByText('Statistics are being prepared', undefined, { timeout: 5_000 })
      await expectNeverReady()
    })

    it('is not ready on an error', async () => {
      frozen()
      amrUser({ dashboard: () => jsonResponse(500, problem(500, 'Server error')) })
      renderRoute('/d/micro')
      await screen.findByRole('alert', {}, { timeout: 5_000 })
      await expectNeverReady()
    })

    it('is not ready for a facility that is not found', async () => {
      frozen()
      amrUser()
      renderRoute('/d/micro?facility=NOPE')
      await screen.findByRole('heading', { name: 'Facility not found' }, { timeout: 5_000 })
      await expectNeverReady()
    })
  })

  describe('results table', () => {
    beforeEach(frozen)

    function entryUser(results: ReturnType<typeof resultFixture>[]) {
      const backend = stubEntryBackend({ me: ME_FIXTURES['haemchem.head'], results })
      session('haemchem.head')
      return backend
    }

    it('is ready once the rows are on screen', async () => {
      const received = new Date(NOW.getTime() - HOUR).toISOString()
      entryUser([
        resultFixture({ receivedAt: received, enteredAt: received, releasedAt: received }),
      ])
      renderRoute('/d/haem-chem/results')
      await screen.findByRole('table', undefined, { timeout: 5_000 })
      await waitFor(() => expect(isReady()).toBe(true))
    })

    it('is not ready on an error', async () => {
      const backend = entryUser([])
      const original = backend.fetch.getMockImplementation()!
      backend.fetch.mockImplementation(async (input: RequestInfo | URL) => {
        const request = input instanceof Request ? input : new Request(input)
        const url = new URL(request.url)
        // A page number goes on to the fake: 401, then 403, then its refusal, as the API (M1.20).
        if (refusedOffsetPage(url.searchParams)) return original(input)
        if (url.pathname === '/api/v1/results') {
          return jsonResponse(500, problem(500, 'Server error'))
        }
        return original(input)
      })
      renderRoute('/d/haem-chem/results')
      await screen.findByRole('alert', {}, { timeout: 5_000 })
      await expectNeverReady()
    })

    it('is not ready for an empty range (no rows to show)', async () => {
      entryUser([])
      renderRoute('/d/haem-chem/results')
      await screen.findByText(/No results in Haematology\/Chemistry yet\./, undefined, {
        timeout: 5_000,
      })
      await expectNeverReady()
    })
  })

  describe('Levey-Jennings chart', () => {
    it('is ready once the chart is drawn', async () => {
      moving()
      stubQcBackend({ me: ME_FIXTURES['haemchem.head'] })
      session('haemchem.head')
      renderRoute(`/d/haem-chem/qc/${LOTS.glucoseL2.id}`)
      await screen.findByRole(
        'img',
        { name: /^Glucose level 2 control readings, / },
        {
          timeout: 10_000,
        },
      )
      await waitFor(() => expect(isReady()).toBe(true), { timeout: 15_000 })
    })

    it('is ready with the "Readings start" note on screen (S2.16)', async () => {
      moving()
      stubQcBackend({ me: ME_FIXTURES['haemchem.head'] })
      session('haemchem.head')
      // The fake's readings begin on 23 May 2026; the period starts on 1 May.
      renderRoute(
        `/d/haem-chem/qc/${LOTS.glucoseL1Old.id}?range=custom&from=2026-05-01&to=2026-06-15`,
      )
      await screen.findByText(
        (_, element) =>
          element?.tagName === 'LI' &&
          (element.textContent ?? '').replace(/\s/g, ' ') === 'Readings start 23 May 2026.',
        undefined,
        { timeout: 10_000 },
      )
      await waitFor(() => expect(isReady()).toBe(true), { timeout: 15_000 })
    })

    it('is not ready while QC results are being prepared (503)', async () => {
      frozen()
      const state: QcBackendState = 'PREPARING'
      stubQcBackend({ me: ME_FIXTURES['haemchem.head'], state: () => state })
      session('haemchem.head')
      renderRoute(`/d/haem-chem/qc/${LOTS.glucoseL2.id}`)
      await screen.findByText(QC_PREPARING_TEXT, undefined, { timeout: 5_000 })
      await expectNeverReady()
    })
  })

  /*
   * Older figures kept on screen while another range loads (keepPreviousData).
   * The new range's request is held with the network offline, so it waits as
   * TanStack Query's "paused" (not "fetching"): only the page's own rule about
   * older figures, and the busy markers, can keep the marker off.
   */
  describe('while older figures are shown for a new range', () => {
    afterEach(() => onlineManager.setOnline(true))

    async function offlineThenChoose(range: string) {
      act(() => onlineManager.setOnline(false))
      await userEvent.setup().click(screen.getByRole('button', { name: range }))
    }

    it('the dashboard goes off and stays off', async () => {
      moving()
      dashboardUser('haemchem.head')
      renderRoute('/d/haem-chem')
      await screen.findByRole('group', { name: 'Tests completed' }, { timeout: 5_000 })
      await waitFor(() => expect(isReady()).toBe(true), { timeout: 15_000 })

      await offlineThenChoose('90 days')
      await waitFor(() =>
        expect(main().querySelector('[data-slot="dashboard-figures"]')).toHaveAttribute(
          'data-updating',
          'true',
        ),
      )
      await expectNeverReady()
    })

    it('the results list goes off and stays off', async () => {
      frozen()
      const received = new Date(NOW.getTime() - HOUR).toISOString()
      stubEntryBackend({
        me: ME_FIXTURES['haemchem.head'],
        results: [
          resultFixture({ receivedAt: received, enteredAt: received, releasedAt: received }),
        ],
      })
      session('haemchem.head')
      renderRoute('/d/haem-chem/results')
      await screen.findByRole('table', undefined, { timeout: 5_000 })
      await waitFor(() => expect(isReady()).toBe(true))

      await offlineThenChoose('7 days')
      await screen.findByText('Updating…', undefined, { timeout: 5_000 })
      await expectNeverReady()
    })

    it('the Microbiology dashboard goes off and stays off', async () => {
      moving()
      amrUser()
      renderRoute('/d/micro')
      await screen.findByRole('group', { name: 'Cultures received' }, { timeout: 5_000 })
      await chartsDrawn()
      await waitFor(() => expect(isReady()).toBe(true), { timeout: 15_000 })

      await offlineThenChoose('90 days')
      await waitFor(() =>
        expect(main().querySelector('[data-slot="dashboard-figures"]')).toHaveAttribute(
          'data-updating',
          'true',
        ),
      )
      await expectNeverReady()
    })

    it('the Director hub goes off and stays off', async () => {
      frozen()
      dashboardUser('director')
      renderRoute('/hub')
      await screen.findByRole('region', { name: 'Haematology/Chemistry' }, { timeout: 5_000 })
      await waitFor(() => expect(isReady()).toBe(true))

      await offlineThenChoose('90 days')
      await waitFor(() =>
        expect(main().querySelector('[data-slot="hub-figures"]')).toHaveAttribute(
          'data-updating',
          'true',
        ),
      )
      await expectNeverReady()
    })
  })

  /*
   * The alerts list (S3.7 check 3): ready once this tab's own list is on screen, the empty state
   * included (a fresh seed raises no alerts); never while a "Loading …" line shows, on an error,
   * or when the last update failed. Where a request would keep the marker off by itself (still
   * fetching), the network is taken offline instead, so the request waits as "paused" and only the
   * page's own rule can keep the marker off.
   */
  describe('alerts list', () => {
    afterEach(() => onlineManager.setOnline(true))

    const LOADING_ALL = 'Loading all your alerts…'
    const summary = () => main().querySelector('[data-slot="alerts-summary"]')

    function alertsUser(
      alerts: Notification[],
      intercept?: Parameters<typeof stubAlertsBackend>[0]['intercept'],
    ) {
      stubAlertsBackend({ me: ME_FIXTURES['haemchem.head'], alerts, intercept })
      session('haemchem.head')
    }

    it('is ready once the rows are on screen, with their chart links', async () => {
      alertsUser([qcAlert(1), qcAlert(2)])
      renderRoute('/alerts')
      await screen.findByRole('table', { name: /newest first\.$/ }, { timeout: 5_000 })
      await waitFor(() => expect(isReady()).toBe(true))
      // The lots the chart links need had settled too.
      expect(screen.getAllByRole('link', { name: /^View chart: / })).toHaveLength(2)
    })

    it('is ready on the empty state (a fresh seed raises no alerts)', async () => {
      alertsUser([])
      renderRoute('/alerts')
      await screen.findByRole('heading', { level: 2, name: 'No open alerts.' }, { timeout: 5_000 })
      await waitFor(() => expect(isReady()).toBe(true))
    })

    it('is not ready while the list loads', async () => {
      alertsUser([qcAlert(1)], (request) =>
        new URL(request.url).pathname === '/api/v1/notifications'
          ? new Promise<Response>(() => {})
          : undefined,
      )
      renderRoute('/alerts')
      await screen.findByText('Loading your open alerts…', undefined, { timeout: 5_000 })
      await expectNeverReady()
    })

    it('is not ready on an error', async () => {
      alertsUser([qcAlert(1)], (request) =>
        new URL(request.url).pathname === '/api/v1/notifications'
          ? jsonResponse(500, problem(500, 'Server error'))
          : undefined,
      )
      renderRoute('/alerts')
      // After the one retry.
      expect(await screen.findByRole('alert', {}, { timeout: 5_000 })).toHaveTextContent(
        'Alerts could not be loaded.',
      )
      await expectNeverReady()
    })

    it('goes off while another tab loads after an empty tab ("Loading …", nothing busy), and on again once it is shown', async () => {
      alertsUser([qcAlert(1, { state: 'ACKNOWLEDGED', acknowledgedAt: '2026-11-18T15:30:00Z' })])
      renderRoute('/alerts')
      await screen.findByRole('heading', { level: 2, name: 'No open alerts.' }, { timeout: 5_000 })
      await waitFor(() => expect(isReady()).toBe(true))

      act(() => onlineManager.setOnline(false))
      await userEvent.setup().click(screen.getByRole('tab', { name: 'All' }))
      await waitFor(() =>
        expect(main().querySelector('[data-slot="alerts-loading"]')).toHaveTextContent(LOADING_ALL),
      )
      // Nothing is fetching (the request is paused) and nothing is marked busy.
      expect(main().querySelector('[aria-busy="true"]')).toBeNull()
      await expectNeverReady()

      act(() => onlineManager.setOnline(true))
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 1 to 1 of 1 alert, newest first.'),
      )
      await waitFor(() => expect(isReady()).toBe(true))
    })

    it('goes off while another tab loads with the rows before kept on screen', async () => {
      alertsUser([qcAlert(1)])
      renderRoute('/alerts')
      await screen.findByRole('table', { name: /newest first\.$/ }, { timeout: 5_000 })
      await waitFor(() => expect(isReady()).toBe(true))

      act(() => onlineManager.setOnline(false))
      await userEvent.setup().click(screen.getByRole('tab', { name: 'All' }))
      await waitFor(() => expect(summary()).toHaveTextContent(LOADING_ALL))
      await expectNeverReady()
    })

    it('goes off when an update fails, with the older rows kept under a notice', async () => {
      let failing = false
      alertsUser([qcAlert(1)], (request) =>
        failing && new URL(request.url).pathname === '/api/v1/notifications'
          ? jsonResponse(500, problem(500, 'Server error'))
          : undefined,
      )
      const { queryClient } = renderRoute('/alerts')
      await screen.findByRole('table', { name: /newest first\.$/ }, { timeout: 5_000 })
      await waitFor(() => expect(isReady()).toBe(true))

      failing = true
      void queryClient.refetchQueries({ queryKey: ['notifications', 'list', 'open', 0] })
      // After the one retry. The notice is a status, not an error: only the page's rule keeps the
      // marker off.
      await waitFor(
        () => expect(main().querySelector('[data-slot="alerts-stale"]')).not.toBeNull(),
        { timeout: 5_000 },
      )
      expect(main().querySelector('[role="alert"]')).toBeNull()
      await expectNeverReady()
    })
  })
})
