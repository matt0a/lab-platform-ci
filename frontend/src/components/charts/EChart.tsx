import { useEffect, useId, useRef, useState, type ReactNode } from 'react'
import { BarChart, LineChart, ScatterChart } from 'echarts/charts'
import {
  GridComponent,
  LegendComponent,
  MarkAreaComponent,
  MarkLineComponent,
  TooltipComponent,
} from 'echarts/components'
import * as echarts from 'echarts/core'
import { SVGRenderer } from 'echarts/renderers'

import { Button } from '@/components/ui/button'
import {
  Table,
  TableBody,
  TableCaption,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import { cn } from '@/lib/utils'

import { ChartFrame } from './ChartFrame'
import { CHART_HEIGHTS, type ChartSize } from './chartSize'
import { CHART_THEME_NAME, chartTheme } from './chartTheme'
import { CHART_ANIMATION_MS } from './chartTokens'
import { frameText, type ChartSpec } from './chartSpec'
import { usePrefersReducedMotion } from './usePrefersReducedMotion'

echarts.use([
  LineChart,
  BarChart,
  ScatterChart,
  GridComponent,
  LegendComponent,
  TooltipComponent,
  MarkAreaComponent,
  MarkLineComponent,
  SVGRenderer,
])
echarts.registerTheme(CHART_THEME_NAME, chartTheme)

/**
 * The plot area of the chart's single grid, in pixels, once laid out. Read
 * from the chart's model (stable across ECharts 5 and 6); null if absent.
 */
function gridRect(chart: echarts.ECharts) {
  type Rect = { x: number; y: number; width: number; height: number }
  const model = (
    chart as unknown as {
      getModel?: () => {
        getComponent: (type: string, index: number) => { coordinateSystem?: { getRect(): Rect } }
      }
    }
  ).getModel?.()
  const rect = model?.getComponent('grid', 0)?.coordinateSystem?.getRect()
  if (!rect) return null
  return { left: rect.x, top: rect.y, right: rect.x + rect.width, bottom: rect.y + rect.height }
}

/**
 * The spec's placement step on the laid-out chart (pixels), its option
 * merged in (series matched by id). Returns the placement's notes, or null
 * when the chart has no grid to measure yet.
 */
function placeOnChart(chart: echarts.ECharts, spec: ChartSpec): readonly string[] | null {
  if (!spec.place) return []
  const plot = gridRect(chart)
  if (!plot) return null
  const placement = spec.place({
    toPixel: (x, y) => chart.convertToPixel({ gridIndex: 0 }, [x, y]) as [number, number],
    plot,
  })
  chart.setOption(placement.option)
  const element = chart.getDom()
  for (const [name, value] of Object.entries(placement.attributes ?? {})) {
    element.setAttribute(`data-${name}`, value)
  }
  return placement.notes
}

/**
 * A wrapping header with a unit, "Performed cultures (count)": it breaks only before its unit,
 * so it takes at most two lines (S3.6 browser review). The text, and so the column's name, is
 * unchanged. A header without a unit (an organism's name) wraps freely.
 */
function wrappingHeader(label: string): ReactNode {
  const parts = /^(.+) (\([^()]+\))$/.exec(label)
  if (!parts) return label
  return (
    <>
      <span className="whitespace-nowrap">{parts[1]}</span>{' '}
      <span className="whitespace-nowrap">{parts[2]}</span>
    </>
  )
}

/** Size used only when the container has no layout yet (tests, hidden tabs). */
const FALLBACK_SIZE = { width: 640, height: 320 } as const

interface EChartProps {
  /** Text title, sentence case: "Dengue NS1 positivity by week". */
  title: string
  /** The resolved date range: "18 Oct – 16 Nov 2026". */
  dateRange: string
  /** From a chart builder (lineChart, positivityChart, leveyJenningsChart, ...). */
  spec: ChartSpec
  /** Controls for this chart (a level switch, an export link), top right. */
  actions?: ReactNode
  headingLevel?: 2 | 3
  size?: ChartSize
  /** The chart shows older figures while new ones load (`aria-busy`). */
  busy?: boolean
  /**
   * The id of a table on the page that lists every point of this chart (the
   * QC Readings table). The drawing is then described by that table
   * (`aria-describedby`) and gets no "Show data table" toggle of its own, so
   * the page never holds two tables of the same data (S2.9a UI review).
   */
  describedBy?: string
  className?: string
}

/**
 * The single ECharts wrapper (ui-standards "Charts"): our theme, the SVG
 * renderer, resizing with its container, 150 ms transitions (none under
 * prefers-reduced-motion), `data-ready="true"` once drawn, and an accessible
 * summary: the drawing is an image named by its title and date range, with
 * the same data available as a table behind "Show data table".
 */
export function EChart({
  title,
  dateRange,
  spec,
  actions,
  headingLevel = 3,
  size = 'default',
  busy,
  describedBy,
  className,
}: EChartProps) {
  const containerRef = useRef<HTMLDivElement>(null)
  const chartRef = useRef<echarts.ECharts | null>(null)
  const [showTable, setShowTable] = useState(false)
  const reducedMotion = usePrefersReducedMotion()
  const titleId = useId()
  const tableId = useId()
  /** Notes from the spec's placement step (e.g. labels left off), with the spec's own. */
  const [placementNotes, setPlacementNotes] = useState<readonly string[]>([])
  /** The spec drawn last, for placing again after a resize. */
  const specRef = useRef(spec)
  const showNotes = (notes: readonly string[]) =>
    setPlacementNotes((current) => (current.join('|') === notes.join('|') ? current : notes))
  // Nothing to plot (no whole week in a weekly range): text in the drawing area, no grid.
  const plotted = !spec.textOnly

  useEffect(() => {
    const element = containerRef.current
    if (!plotted || !element) return
    const chart = echarts.init(element, CHART_THEME_NAME, {
      renderer: 'svg',
      width: element.clientWidth ? undefined : FALLBACK_SIZE.width,
      height: element.clientHeight ? undefined : FALLBACK_SIZE.height,
    })
    chartRef.current = chart
    element.dataset.ready = 'false'
    // Set on the element directly: tests and Playwright wait for it, React need not re-render.
    chart.on('finished', () => {
      element.dataset.ready = 'true'
    })

    const resize = () => {
      if (!element.clientWidth || !element.clientHeight) return
      chart.resize()
      const notes = placeOnChart(chart, specRef.current)
      if (notes) showNotes(notes)
    }
    let observer: ResizeObserver | undefined
    if (typeof ResizeObserver !== 'undefined') {
      observer = new ResizeObserver(resize)
      observer.observe(element)
    } else {
      window.addEventListener('resize', resize)
    }

    return () => {
      observer?.disconnect()
      window.removeEventListener('resize', resize)
      chart.dispose()
      chartRef.current = null
    }
  }, [plotted])

  useEffect(() => {
    const chart = chartRef.current
    const element = containerRef.current
    if (!chart || !element) return
    element.dataset.ready = 'false'
    chart.setOption(
      {
        ...spec.option,
        animation: !reducedMotion,
        animationDuration: CHART_ANIMATION_MS,
        animationDurationUpdate: CHART_ANIMATION_MS,
        animationEasing: 'cubicOut',
        animationEasingUpdate: 'cubicOut',
      },
      { notMerge: true },
    )
    specRef.current = spec
    const notes = placeOnChart(chart, spec)
    if (notes) showNotes(notes)
  }, [spec, reducedMotion])

  const { columns, rows } = spec.table
  const toggleText = showTable ? 'Hide data table' : 'Show data table'

  return (
    <ChartFrame
      titleId={titleId}
      title={title}
      dateRange={dateRange}
      headingLevel={headingLevel}
      actions={actions}
      {...frameText(spec)}
      notes={placementNotes.length > 0 ? [...spec.notes, ...placementNotes] : spec.notes}
      busy={busy}
      className={className}
      tableRow={
        describedBy ? (
          false
        ) : (
          <>
            <Button
              type="button"
              variant="quiet"
              className="h-auto px-0"
              aria-expanded={showTable}
              aria-controls={tableId}
              // A unique name per chart that starts with the visible words (WCAG 2.5.3 label in name).
              aria-label={`${toggleText}: ${title}`}
              onClick={() => setShowTable((shown) => !shown)}
            >
              {toggleText}
            </Button>
            <div
              id={tableId}
              hidden={!showTable}
              role="region"
              aria-label={`Data table: ${title}`}
              data-slot="chart-data-table"
              tabIndex={showTable ? 0 : undefined}
              className="max-h-96 w-full overflow-auto focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus"
            >
              <Table>
                <TableCaption className="sr-only">
                  {title}, {dateRange}
                </TableCaption>
                <TableHeader>
                  <TableRow>
                    {columns.map((column) => (
                      <TableHead
                        key={column.label}
                        numeric={column.numeric}
                        className={column.wrapHeader ? 'whitespace-normal' : undefined}
                      >
                        {column.content ??
                          (column.wrapHeader ? wrappingHeader(column.label) : column.label)}
                      </TableHead>
                    ))}
                  </TableRow>
                </TableHeader>
                <TableBody>
                  {rows.map((row, rowIndex) => (
                    <TableRow key={`${rowIndex}-${row[0]}`}>
                      {/* The first column (the date, week or category) names the row (S2.8a UI review);
                          it sits at the top with its figures when a cell of the row wraps (S3.6). */}
                      {row.map((value, columnIndex) =>
                        columnIndex === 0 ? (
                          <TableHead
                            key={columns[0]?.label ?? 0}
                            scope="row"
                            numeric={columns[0]?.numeric}
                            className="align-top font-normal"
                          >
                            {value}
                          </TableHead>
                        ) : (
                          <TableCell
                            key={columns[columnIndex]?.label ?? columnIndex}
                            numeric={columns[columnIndex]?.numeric}
                          >
                            {value}
                          </TableCell>
                        ),
                      )}
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            </div>
          </>
        )
      }
    >
      {spec.textOnly ? (
        // The same height as the drawing, so nothing moves when a range can be plotted again.
        // Its own key: React must never reuse the element ECharts draws into (or the reverse).
        // The figure for the period first, then its part weeks directly under it, then why
        // there is no chart, all inside the reserved height (S2.8b UI review round 2, S2.16).
        <div
          key="text"
          data-slot="chart-area"
          data-ready="true"
          className={cn('flex w-full min-w-0 flex-col justify-start gap-2', CHART_HEIGHTS[size])}
        >
          {spec.textOnly.slice(0, 1).map((line) => (
            <p key={line} className="text-sm text-text">
              {line}
            </p>
          ))}
          {spec.footnotes && spec.footnotes.length > 0 ? (
            <ul
              data-slot="chart-text-footnotes"
              className="m-0 flex list-none flex-col gap-1 p-0 text-sm text-text"
            >
              {spec.footnotes.map((footnote) => (
                <li key={footnote}>{footnote}</li>
              ))}
            </ul>
          ) : null}
          {spec.textOnly.slice(1).map((line) => (
            <p key={line} className="text-sm text-muted">
              {line}
            </p>
          ))}
        </div>
      ) : (
        <div
          key="chart"
          ref={containerRef}
          data-slot="chart-area"
          role="img"
          aria-label={`${title}, ${dateRange}`}
          aria-describedby={describedBy}
          // SVG text gets an inline `font` shorthand, which resets numerals; keep them tabular.
          className={cn('w-full min-w-0 [&_text]:tabular-nums!', CHART_HEIGHTS[size])}
        />
      )}
    </ChartFrame>
  )
}
