import { lazy, type ComponentProps, type ComponentType } from 'react'
import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import type { EChart } from '@/components/charts/EChart'
import { ChartLoadError, loadChartModule } from '@/components/charts/chartLoader'
import { CHART_HEIGHTS } from '@/components/charts/chartSize'
import { reloadPage } from '@/lib/reloadPage'
import { stubDashboardBackend } from '@/test/dashboardBackend'
import { resetSession, signIn } from '@/test/fakeApi'
import { asRead } from '@/test/text'
import { ME_FIXTURES } from '@/test/meFixtures'
import { renderRoute } from '@/test/renderRoute'

/*
 * The dashboard while its chart code loads and when that load fails (S2.8a
 * review, findings 2 and 5). The lazily loaded chart wrapper is replaced per
 * test: a load that never settles, or one that is rejected the way a
 * missing chunk is. Reloading the page is mocked: jsdom cannot reload.
 */

type EChartProps = ComponentProps<typeof EChart>

const chart = vi.hoisted(() => ({
  component: null as null | ComponentType<EChartProps>,
}))

vi.mock('@/components/charts/LazyEChart', () => ({
  LazyEChart: (props: EChartProps) => {
    const Component = chart.component!
    return <Component {...props} />
  },
}))

vi.mock('@/lib/reloadPage', () => ({ reloadPage: vi.fn() }))

const NOW = new Date('2026-11-18T16:00:00Z')
const HOUR = 3_600_000

function asHaemChemHead() {
  stubDashboardBackend({ me: ME_FIXTURES['haemchem.head'], now: NOW })
  signIn('test-token-haemchem.head', new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString())
}

/** The real chart wrapper, loaded once before the tests (never inside a test's own time). */
let RealEChart: ComponentType<EChartProps>

/** A chart module whose arrival the test decides: `resolve()` hands over the real wrapper. */
function deferredChartCode() {
  let resolve!: () => void
  const arrived = new Promise<{ EChart: ComponentType<EChartProps> }>((done) => {
    resolve = () => done({ EChart: RealEChart })
  })
  return { load: () => loadChartModule<EChartProps>(() => arrived), resolve }
}

describe('dashboard chart loading and failure', () => {
  beforeAll(async () => {
    await import('./DashboardPage')
    RealEChart = (await import('@/components/charts/EChart')).EChart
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
    vi.mocked(reloadPage).mockReset()
    // React reports errors caught by an error boundary on the console.
    vi.restoreAllMocks()
  })

  it('reserves exactly the rows of the drawn chart while the chart code loads (S2.8a UI review)', async () => {
    /** The rows a chart frame takes: notes, drawing area, footnotes, data table row. */
    const rows = (figure: HTMLElement) => ({
      notes: [...figure.querySelectorAll('[data-slot="chart-notes"] li')].map(
        (li) => li.textContent,
      ),
      footnotes: [...figure.querySelectorAll('[data-slot="chart-footnotes"] li')].map(
        (li) => li.textContent,
      ),
      area: figure
        .querySelector('[data-slot="chart-area"]')
        ?.className.includes(CHART_HEIGHTS.default),
      tableRow: within(figure).queryAllByRole('button', { name: /data table/, hidden: true })
        .length,
    })

    // The chart code never arrives: the placeholder.
    chart.component = lazy(() => new Promise<{ default: ComponentType<EChartProps> }>(() => {}))
    asHaemChemHead()
    const first = renderRoute('/d/haem-chem')
    const placeholder = await screen.findByRole(
      'figure',
      { name: 'Tests completed per day' },
      { timeout: 5_000 },
    )
    expect(within(placeholder).getByRole('status')).toHaveTextContent('Loading the chart…')
    // The data table row is kept, but invisible and out of the tab order until the chart is drawn.
    expect(
      within(placeholder).getByRole('button', { name: /data table/, hidden: true }),
    ).toHaveClass('invisible')
    const reserved = rows(placeholder)
    first.unmount()
    resetSession()

    // The real chart wrapper: the same rows. Its code arrives when the test says so
    // (a deferred import, already loaded in beforeAll), so a busy machine cannot make
    // the wait for the drawn chart race the import (S2.8b, load-tolerance fix).
    const code = deferredChartCode()
    chart.component = lazy(code.load)
    asHaemChemHead()
    renderRoute('/d/haem-chem')
    await screen.findByRole('figure', { name: 'Tests completed per day' }, { timeout: 5_000 })
    await act(async () => code.resolve())
    const image = await screen.findByRole(
      'img',
      { name: /^Tests completed per day, / },
      { timeout: 10_000 },
    )
    const drawn = image.closest('figure') as HTMLElement
    expect(rows(drawn)).toEqual(reserved)
    expect(reserved).toMatchObject({ area: true, tableRow: 1 })
    expect(reserved.notes.length).toBeGreaterThan(0)
  }, 20_000)

  it('reserves the weekly volume chart’s three note lines, and keeps a 7-day text panel’s part weeks inside its area (S2.16)', async () => {
    const RESERVED = 'min-h-[calc(3lh+0.5rem)]'
    const notesOf = (figure: HTMLElement) =>
      figure.querySelector('[data-slot="chart-notes"]') as HTMLElement | null

    // The chart code never arrives: the placeholders.
    chart.component = lazy(() => new Promise<{ default: ComponentType<EChartProps> }>(() => {}))
    asHaemChemHead()
    const first = renderRoute('/d/haem-chem?range=90d')
    const weekly = await screen.findByRole(
      'figure',
      { name: 'Tests completed per week' },
      { timeout: 5_000 },
    )
    expect(notesOf(weekly)).toHaveClass(RESERVED)
    first.unmount()
    resetSession()

    asHaemChemHead()
    const second = renderRoute('/d/haem-chem?range=7d')
    const turnaround = await screen.findByRole(
      'figure',
      { name: 'Turnaround time by week (median and 90th percentile)' },
      { timeout: 5_000 },
    )
    // No part-week lines under the placeholder's area: the drawn panel has them inside its own.
    expect(turnaround.querySelector('[data-slot="chart-footnotes"]')).toBeNull()
    // A daily range reserves nothing extra.
    const daily = screen.getByRole('figure', { name: 'Tests completed per day' })
    expect(notesOf(daily)).not.toHaveClass(RESERVED)
    second.unmount()
    resetSession()

    // The real wrapper: the same rows.
    const code = deferredChartCode()
    chart.component = lazy(code.load)
    asHaemChemHead()
    renderRoute('/d/haem-chem?range=7d')
    await screen.findByRole(
      'figure',
      { name: 'Turnaround time by week (median and 90th percentile)' },
      { timeout: 5_000 },
    )
    await act(async () => code.resolve())
    await waitFor(
      () => {
        const drawn = screen.getByRole('figure', {
          name: 'Turnaround time by week (median and 90th percentile)',
        })
        const area = drawn.querySelector('[data-slot="chart-area"]')!
        expect(area).toHaveAttribute('data-ready', 'true')
        expect(area.querySelector('[data-slot="chart-text-footnotes"] li')).not.toBeNull()
        expect(drawn.querySelector('[data-slot="chart-footnotes"]')).toBeNull()
      },
      { timeout: 10_000 },
    )
  }, 30_000)

  it('keeps the figures and navigation when the chart code cannot be loaded, and offers a reload', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {})
    // The real loader around an import that fails the way a missing chunk does.
    chart.component = lazy(() =>
      loadChartModule<EChartProps>(() =>
        Promise.reject(new TypeError('Failed to fetch dynamically imported module')),
      ),
    )
    asHaemChemHead()
    renderRoute('/d/haem-chem')

    // The loading panel is replaced by the failure panel: find the panel again once it shows.
    // Every chart of the page fails the same way; each says so in its own panel.
    expect(
      (await screen.findAllByText('The chart could not be loaded.', {}, { timeout: 5_000 }))[0],
    ).toBeVisible()
    const panel = screen.getByRole('region', { name: 'Tests completed per day' })
    expect(within(panel).getByText('The chart could not be loaded.')).toBeVisible()
    expect(within(panel).getByText('20 Oct – 18 Nov 2026')).toBeVisible()
    // Everything else on the page is still there and usable.
    expect(
      screen.getByRole('heading', { level: 1, name: 'Haematology/Chemistry dashboard' }),
    ).toBeVisible()
    expect(screen.getByRole('group', { name: 'Tests completed' })).toHaveTextContent('1,200')
    const nav = screen.getByRole('navigation', { name: 'Main navigation' })
    expect(within(nav).getByRole('link', { name: 'Results' })).toBeVisible()
    expect(screen.queryByText('This page could not be loaded')).not.toBeInTheDocument()

    const user = userEvent.setup()
    await user.click(within(panel).getByRole('button', { name: 'Reload the page' }))
    expect(reloadPage).toHaveBeenCalledTimes(1)

    // Only a fresh page load can fetch the code again: a new range keeps the same message.
    await user.click(screen.getByRole('button', { name: '7 days' }))
    await waitFor(
      () => {
        const after = screen.getByRole('region', { name: 'Tests completed per day' })
        expect(within(after).getByText('12 Nov – 18 Nov 2026')).toBeVisible()
        expect(within(after).getByText('The chart could not be loaded.')).toBeVisible()
        expect(within(after).getByRole('button', { name: 'Reload the page' })).toBeVisible()
      },
      { timeout: 5_000 },
    )
  }, 15_000)

  it('shows a plain error when the chart fails to draw, and draws it again for healthy inputs (S2.8a review)', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {})
    // The chart code loads, but drawing the 30-day figures throws; other periods draw.
    const Fragile = (props: EChartProps) => {
      if (asRead(props.dateRange) === '20 Oct – 18 Nov 2026') {
        throw new Error('Cannot draw this series')
      }
      return (
        <figure aria-label={props.title}>
          <p>Chart drawn for {props.dateRange}</p>
        </figure>
      )
    }
    chart.component = lazy(() => loadChartModule(() => Promise.resolve({ EChart: Fragile })))
    asHaemChemHead()
    renderRoute('/d/haem-chem')

    expect(
      (await screen.findAllByText('The chart could not be drawn.', {}, { timeout: 5_000 }))[0],
    ).toBeVisible()
    const panel = screen.getByRole('region', { name: 'Tests completed per day' })
    expect(within(panel).getByText('The chart could not be drawn.')).toBeVisible()
    // Not a loading failure: no reload offered, the way out is another period.
    expect(within(panel).queryByText('The chart could not be loaded.')).toBeNull()
    expect(within(panel).queryByRole('button', { name: 'Reload the page' })).toBeNull()
    expect(screen.getByRole('group', { name: 'Tests completed' })).toHaveTextContent('1,200')

    await userEvent.setup().click(screen.getByRole('button', { name: '7 days' }))
    expect(
      (
        await screen.findAllByText('Chart drawn for 12 Nov – 18 Nov 2026', {}, { timeout: 5_000 })
      )[0],
    ).toBeVisible()
    expect(screen.getByRole('figure', { name: 'Tests completed per day' })).toHaveTextContent(
      'Chart drawn for 12 Nov – 18 Nov 2026',
    )
    expect(screen.queryByText('The chart could not be drawn.')).toBeNull()
    expect(reloadPage).not.toHaveBeenCalled()
  }, 15_000)

  it('never marks the page ready while a chart could not be drawn, and does once it is drawn (S2.11)', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {})
    const main = () => document.getElementById('main-content')!
    // Drawing the 30-day figures throws; other periods draw (and mark their area drawn, as the wrapper does).
    const Fragile = (props: EChartProps) => {
      if (asRead(props.dateRange) === '20 Oct – 18 Nov 2026') {
        throw new Error('Cannot draw this series')
      }
      return (
        <figure aria-label={props.title}>
          <div data-slot="chart-area" data-ready="true">
            Chart drawn for {props.dateRange}
          </div>
        </figure>
      )
    }
    chart.component = lazy(() => loadChartModule(() => Promise.resolve({ EChart: Fragile })))
    asHaemChemHead()
    renderRoute('/d/haem-chem')

    await screen.findAllByText('The chart could not be drawn.', {}, { timeout: 5_000 })
    expect(screen.getByRole('group', { name: 'Tests completed' })).toHaveTextContent('1,200')
    await act(() => new Promise((resolve) => setTimeout(resolve, 300)))
    expect(main()).not.toHaveAttribute('data-ready')

    await userEvent.setup().click(screen.getByRole('button', { name: '7 days' }))
    await screen.findAllByText('Chart drawn for 12 Nov – 18 Nov 2026', {}, { timeout: 5_000 })
    expect(screen.queryByText('The chart could not be drawn.')).toBeNull()
    await waitFor(() => expect(main()).toHaveAttribute('data-ready', 'true'), { timeout: 5_000 })
  }, 15_000)
})

describe('loadChartModule', () => {
  it('marks a failed import as a loading failure', async () => {
    const cause = new TypeError('Failed to fetch dynamically imported module')
    const error = await loadChartModule<object>(() => Promise.reject(cause)).catch(
      (e: unknown) => e,
    )
    expect(error).toBeInstanceOf(ChartLoadError)
    expect((error as ChartLoadError).cause).toBe(cause)
  })

  it('gives the loaded wrapper as the default export', async () => {
    const Stub = () => null
    await expect(loadChartModule(() => Promise.resolve({ EChart: Stub }))).resolves.toEqual({
      default: Stub,
    })
  })
})
