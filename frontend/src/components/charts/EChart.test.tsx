import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { getInstanceByDom } from 'echarts/core'
import { afterEach, beforeEach, describe, expect, it, vi, type MockInstance } from 'vitest'

import { NEEDS_WHOLE_WEEK } from './chartSpec'
import { CHART_HEIGHTS } from './chartSize'
import { EChart } from './EChart'
import { lineChart } from './lineChart'

const spec = lineChart({
  seriesName: 'Tests completed',
  quantity: 'Tests',
  unit: 'count',
  points: [
    { date: '2026-11-14', value: 41 },
    { date: '2026-11-15', value: 12 },
    { date: '2026-11-16', value: 1284 },
  ],
})

function mockReducedMotion(reduce: boolean) {
  const listeners = new Set<() => void>()
  window.matchMedia = vi.fn((query: string) => ({
    matches: reduce && query === '(prefers-reduced-motion: reduce)',
    media: query,
    onchange: null,
    addEventListener: (_: string, listener: () => void) => listeners.add(listener),
    removeEventListener: (_: string, listener: () => void) => listeners.delete(listener),
    addListener: () => {},
    removeListener: () => {},
    dispatchEvent: () => false,
  })) as unknown as typeof window.matchMedia
}

function renderChart() {
  render(<EChart title="Tests completed per day" dateRange="14 Nov – 16 Nov 2026" spec={spec} />)
  return screen.getByRole('img', { name: 'Tests completed per day, 14 Nov – 16 Nov 2026' })
}

const optionOf = (element: HTMLElement) =>
  getInstanceByDom(element)!.getOption() as Record<string, unknown>

describe('<EChart>', () => {
  const originalMatchMedia = window.matchMedia
  let consoleError: MockInstance
  let consoleWarn: MockInstance

  beforeEach(() => {
    consoleError = vi.spyOn(console, 'error')
    consoleWarn = vi.spyOn(console, 'warn')
  })

  afterEach(() => {
    expect(consoleError).not.toHaveBeenCalled()
    expect(consoleWarn).not.toHaveBeenCalled()
    window.matchMedia = originalMatchMedia
    vi.restoreAllMocks()
  })

  it('has a text title, the date range and an image named by both', () => {
    renderChart()
    const figure = screen.getByRole('figure', { name: 'Tests completed per day' })
    expect(within(figure).getByRole('heading', { level: 3 })).toHaveTextContent(
      'Tests completed per day',
    )
    expect(within(figure).getByText('14 Nov – 16 Nov 2026')).toBeInTheDocument()
  })

  it('sets data-ready="true" once ECharts has drawn the chart as SVG', async () => {
    const chart = renderChart()
    await waitFor(() => expect(chart).toHaveAttribute('data-ready', 'true'))
    expect(chart.querySelector('svg')).not.toBeNull()
    expect(chart.querySelector('canvas')).toBeNull()
  })

  it('shows the data as an accessible table on request', async () => {
    const user = userEvent.setup()
    renderChart()
    const toggle = screen.getByRole('button', { name: 'Show data table: Tests completed per day' })
    expect(toggle).toHaveAttribute('aria-expanded', 'false')
    expect(screen.queryByRole('table')).not.toBeInTheDocument()

    await user.click(toggle)
    expect(toggle).toHaveAttribute('aria-expanded', 'true')
    expect(toggle).toHaveAccessibleName('Hide data table: Tests completed per day')
    const table = screen.getByRole('table', {
      name: 'Tests completed per day, 14 Nov – 16 Nov 2026',
    })
    const headers = within(table).getAllByRole('columnheader')
    expect(headers.map((h) => h.textContent)).toEqual(['Date', 'Tests completed (count)'])
    expect(headers[0]).toHaveAttribute('scope', 'col')
    const rows = within(table).getAllByRole('row')
    // The date (or category) names its row: a row header (S2.8a UI review).
    const rowHeader = within(rows[3]).getByRole('rowheader')
    expect(rowHeader.tagName).toBe('TH')
    expect(rowHeader).toHaveAttribute('scope', 'row')
    expect(rowHeader.textContent).toBe('16\u00a0Nov\u00a02026')
    expect(
      within(rows[3])
        .getAllByRole('cell')
        .map((c) => c.textContent),
    ).toEqual(['1,284'])
    expect(within(rows[3]).getByRole('cell', { name: '1,284' })).toHaveClass('text-right')
    // Every cell of a row at the top, the row header too, so a label stays level with its
    // figures when a cell of the row wraps (S3.6 browser review).
    expect(rowHeader).toHaveClass('align-top')
    expect(rowHeader).not.toHaveClass('align-bottom')
    for (const cell of within(rows[3]).getAllByRole('cell')) expect(cell).toHaveClass('align-top')

    await user.click(toggle)
    expect(screen.queryByRole('table')).not.toBeInTheDocument()
  })

  it('keeps data-table headers on one line unless a column opts in to wrapping', async () => {
    const user = userEvent.setup()
    render(
      <EChart
        title="Organisms by month"
        dateRange="1 Aug – 16 Nov 2026"
        spec={{
          ...spec,
          table: {
            columns: [
              { label: 'Month', wrapHeader: true },
              { label: 'Acinetobacter baumannii complex', numeric: true, wrapHeader: true },
              { label: 'Escherichia coli', numeric: true },
            ],
            rows: [['1–16 Nov 2026 (part month)', '3', '12']],
          },
        }}
      />,
    )
    await user.click(screen.getByRole('button', { name: 'Show data table: Organisms by month' }))
    const headers = screen.getAllByRole('columnheader')
    expect(headers[0]).toHaveClass('whitespace-normal')
    expect(headers[0]).not.toHaveClass('whitespace-nowrap')
    expect(headers[1]).toHaveClass('whitespace-normal', 'text-right')
    expect(headers[1]).not.toHaveClass('whitespace-nowrap')
    // The default, which every other chart's table keeps.
    expect(headers[2]).toHaveClass('whitespace-nowrap')
    expect(headers[2]).not.toHaveClass('whitespace-normal')
  })

  it('breaks a wrapping header with a unit only before its unit, its name unchanged', async () => {
    const user = userEvent.setup()
    render(
      <EChart
        title="Culture positivity by specimen"
        dateRange="18 Oct – 16 Nov 2026"
        spec={{
          ...spec,
          table: {
            columns: [
              { label: 'Specimen' },
              { label: 'Performed cultures (count)', numeric: true, wrapHeader: true },
              { label: 'Escherichia coli', numeric: true, wrapHeader: true },
            ],
            rows: [['Blood', '3', '12']],
          },
        }}
      />,
    )
    await user.click(
      screen.getByRole('button', { name: 'Show data table: Culture positivity by specimen' }),
    )
    const region = screen.getByRole('region', {
      name: 'Data table: Culture positivity by specimen',
    })
    expect(region).toHaveAttribute('data-slot', 'chart-data-table')
    const headers = screen.getAllByRole('columnheader')
    expect(headers[1]).toHaveAccessibleName('Performed cultures (count)')
    expect(headers[1]!.textContent).toBe('Performed cultures (count)')
    const parts = Array.from(headers[1]!.querySelectorAll('span')).map((part) => [
      part.textContent,
      part.className,
    ])
    expect(parts).toEqual([
      ['Performed cultures', 'whitespace-nowrap'],
      ['(count)', 'whitespace-nowrap'],
    ])
    // No unit: the header wraps freely.
    expect(headers[2]!.querySelector('span')).toBeNull()
    expect(headers[2]!.textContent).toBe('Escherichia coli')
  })

  it('takes any final bracketed phrase of a wrapping header as its unit (a known limit)', async () => {
    // Documents the current behaviour, unchanged (S3.6, Codex round 2): no current header ends in
    // a bracket that is not a unit, so "(complex)" would be kept on a line of its own as well.
    const user = userEvent.setup()
    render(
      <EChart
        title="Organisms by month"
        dateRange="1 Aug – 16 Nov 2026"
        spec={{
          ...spec,
          table: {
            columns: [
              { label: 'Month' },
              { label: 'Enterobacter cloacae (complex)', numeric: true, wrapHeader: true },
            ],
            rows: [['Nov 2026', '3']],
          },
        }}
      />,
    )
    await user.click(screen.getByRole('button', { name: 'Show data table: Organisms by month' }))
    const header = screen.getAllByRole('columnheader')[1]!
    expect(header).toHaveAccessibleName('Enterobacter cloacae (complex)')
    expect(Array.from(header.querySelectorAll('span')).map((part) => part.textContent)).toEqual([
      'Enterobacter cloacae',
      '(complex)',
    ])
  })

  it('leaves every header of a table without the option on one line', async () => {
    const user = userEvent.setup()
    renderChart()
    await user.click(
      screen.getByRole('button', { name: 'Show data table: Tests completed per day' }),
    )
    for (const header of screen.getAllByRole('columnheader')) {
      expect(header).toHaveClass('whitespace-nowrap')
      expect(header).not.toHaveClass('whitespace-normal')
    }
  })

  it('shows text in the drawing area, not an empty grid, for a spec with nothing to plot', async () => {
    const user = userEvent.setup()
    render(
      <EChart
        title="Dengue NS1 positivity by week"
        dateRange="12 Nov – 18 Nov 2026"
        spec={{
          option: {},
          table: { columns: [{ label: 'Week starting' }], rows: [['9 Nov 2026 (part week)']] },
          notes: [],
          footnotes: ['Week starting 9 Nov 2026 (2 of 7 days), not plotted: 10.0%.'],
          textOnly: ['Dengue NS1 positivity for the whole period: 10.0%.', NEEDS_WHOLE_WEEK],
        }}
      />,
    )
    expect(screen.queryByRole('img')).toBeNull()
    const area = document.querySelector('[data-slot="chart-area"]')!
    expect(area).toHaveClass(CHART_HEIGHTS.default)
    expect(area).toHaveAttribute('data-ready', 'true')
    expect(area.querySelector('svg')).toBeNull()
    expect(screen.getByText(NEEDS_WHOLE_WEEK)).toBeVisible()
    expect(screen.getByText('Dengue NS1 positivity for the whole period: 10.0%.')).toBeVisible()
    expect(screen.getByText(/not plotted/)).toBeVisible()
    // The part weeks sit inside the reserved area, directly under the period's figure, and
    // before the line saying why there is no chart (S2.8b UI review round 2, S2.16).
    expect(area).toContainElement(screen.getByText(/not plotted/))
    expect([...area.children].map((child) => child.textContent)).toEqual([
      'Dengue NS1 positivity for the whole period: 10.0%.',
      'Week starting 9 Nov 2026 (2 of 7 days), not plotted: 10.0%.',
      NEEDS_WHOLE_WEEK,
    ])
    expect(document.querySelector('[data-slot="chart-footnotes"]')).toBeNull()
    await user.click(screen.getByRole('button', { name: /^Show data table: / }))
    expect(screen.getByRole('table')).toBeVisible()
  })

  it('keeps room for three note lines when the spec asks for it (S2.16)', () => {
    const spec = lineChart({
      seriesName: 'Tests completed',
      quantity: 'Tests per week',
      unit: 'count',
      bucket: 'week',
      points: [
        { date: '2026-11-02', value: 300 },
        { date: '2026-11-09', value: 280 },
      ],
      notes: ['Dashed line: one note only.'],
    })
    const view = render(
      <EChart
        title="Tests completed per week"
        dateRange="x"
        spec={{ ...spec, reservedNoteLines: 3 }}
      />,
    )
    const notes = document.querySelector('[data-slot="chart-notes"]')!
    expect(notes).toHaveClass('min-h-[calc(3lh+0.5rem)]')
    view.rerender(<EChart title="Tests completed per week" dateRange="x" spec={spec} />)
    expect(document.querySelector('[data-slot="chart-notes"]')).not.toHaveClass(
      'min-h-[calc(3lh+0.5rem)]',
    )
  })

  it('switches between a drawn chart and text without touching the nodes ECharts owns', async () => {
    const errors = vi.spyOn(console, 'error').mockImplementation(() => {})
    const drawn = lineChart({
      seriesName: 'Tests completed',
      quantity: 'Tests per day',
      unit: 'count',
      points: [
        { date: '2026-11-15', value: 3 },
        { date: '2026-11-16', value: 5 },
      ],
    })
    const text = { ...drawn, textOnly: ['Nothing to plot.', NEEDS_WHOLE_WEEK] }
    const view = render(<EChart title="Turnaround" dateRange="12 Nov – 18 Nov 2026" spec={drawn} />)
    await waitFor(() => expect(screen.getByRole('img')).toHaveAttribute('data-ready', 'true'))
    // Drawn → text (a 7-day range), → drawn again (30 days), → text: as a user switches ranges.
    view.rerender(<EChart title="Turnaround" dateRange="12 Nov – 18 Nov 2026" spec={text} />)
    expect(screen.queryByRole('img')).toBeNull()
    expect(screen.getByText(NEEDS_WHOLE_WEEK)).toBeVisible()
    view.rerender(<EChart title="Turnaround" dateRange="20 Oct – 18 Nov 2026" spec={drawn} />)
    await waitFor(() => expect(screen.getByRole('img')).toHaveAttribute('data-ready', 'true'))
    expect(screen.getByRole('img').querySelector('svg')).not.toBeNull()
    expect(screen.queryByText(NEEDS_WHOLE_WEEK)).toBeNull()
    view.rerender(<EChart title="Turnaround" dateRange="12 Nov – 18 Nov 2026" spec={text} />)
    expect(screen.getByText(NEEDS_WHOLE_WEEK)).toBeVisible()
    view.unmount()
    expect(errors).not.toHaveBeenCalled()
  })

  it('animates state changes for 150 ms by default', async () => {
    mockReducedMotion(false)
    const chart = renderChart()
    await waitFor(() => expect(chart).toHaveAttribute('data-ready', 'true'))
    expect(optionOf(chart)).toMatchObject({
      animation: true,
      animationDuration: 150,
      animationDurationUpdate: 150,
    })
  })

  it('does not animate under prefers-reduced-motion', async () => {
    mockReducedMotion(true)
    const chart = renderChart()
    await waitFor(() => expect(chart).toHaveAttribute('data-ready', 'true'))
    expect(optionOf(chart).animation).toBe(false)
  })

  it('disposes the chart when it unmounts', () => {
    const { unmount } = render(
      <EChart title="Tests completed per day" dateRange="14 Nov – 16 Nov 2026" spec={spec} />,
    )
    const chart = screen.getByRole('img')
    expect(getInstanceByDom(chart)).toBeDefined()
    unmount()
    expect(getInstanceByDom(chart)).toBeUndefined()
  })
})
