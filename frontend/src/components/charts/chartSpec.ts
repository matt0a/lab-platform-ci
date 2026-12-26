import type { BarSeriesOption, LineSeriesOption, ScatterSeriesOption } from 'echarts/charts'
import type {
  GridComponentOption,
  LegendComponentOption,
  MarkAreaComponentOption,
  MarkLineComponentOption,
  TooltipComponentOption,
} from 'echarts/components'
import type { ComposeOption } from 'echarts/core'
import type { XAXisComponentOption, YAXisComponentOption } from 'echarts'
import type { ReactNode } from 'react'

import { formatDate, formatDayMonth, formatNumber } from '@/lib/format'

/** The ECharts option types the builders may produce (no pie, no 3D). */
export type ChartOption = ComposeOption<
  | LineSeriesOption
  | BarSeriesOption
  | ScatterSeriesOption
  | GridComponentOption
  | LegendComponentOption
  | TooltipComponentOption
  | MarkAreaComponentOption
  | MarkLineComponentOption
>

export interface ChartTableColumn {
  label: string
  /** Right-aligned numbers. */
  numeric?: boolean
  /**
   * What the header cell shows, when it is more than the plain label (an organism's name
   * with its scientific part in italics, S3b.15); it reads as `label`.
   */
  content?: ReactNode
  /**
   * The header cell may wrap onto more lines (opt-in; headers stay on one line by default), for
   * a table with many long headers that would otherwise scroll sideways at 1366×768 (the
   * organisms-by-month table, S3b.15 UI review).
   */
  wrapHeader?: boolean
}

/** The chart's data as a table: the accessible summary under every chart. */
export interface ChartTable {
  columns: readonly ChartTableColumn[]
  rows: readonly (readonly string[])[]
}

/**
 * What a chart builder returns: the ECharts option, the same data as a table,
 * and notes that explain marks the legend cannot (hollow markers, gaps).
 */
export interface ChartSpec {
  option: ChartOption
  table: ChartTable
  notes: readonly string[]
  /**
   * Values that are deliberately not plotted (part weeks at either end of a
   * weekly range), stated in words under the chart.
   */
  footnotes?: readonly string[]
  /**
   * A short description of what the chart shows, for screen readers
   * (`aria-describedby`), where the full data table would be too long.
   */
  summary?: string
  /**
   * Work out positions that need the laid-out chart (pixels), e.g. labels
   * that must keep clear of lines and markers. The EChart wrapper calls it
   * after every drawing and resize and merges the option it returns; its
   * notes are shown with the chart's own.
   */
  place?: (geometry: ChartGeometry) => ChartPlacement
  /**
   * Set when nothing can be plotted although the range has data (a weekly
   * chart over a range with no whole Monday–Sunday week, S2.8b UI review):
   * these lines are shown in the drawing area instead of an empty grid. The
   * table and footnotes stay; the footnotes are then shown in the drawing
   * area, directly under the first line, inside its reserved height (S2.16).
   */
  textOnly?: readonly string[]
  /**
   * Note lines the frame keeps even while the chart has fewer, so it does not
   * grow when a later note arrives (S2.16: a weekly volume chart has up to
   * three one-line notes, some of which come with its comparison; S3b.9c: the
   * AMR charts reserve their notes in the frame shown before their figures).
   */
  reservedNoteLines?: ReservedNoteLines
}

/** How many note lines a chart frame may reserve (`ChartFrame`). */
export type ReservedNoteLines = 1 | 2 | 3 | 5

/**
 * What the chart frame shows around the drawing, for the drawn chart and for
 * its placeholder alike, so both take the same rows (S2.8a UI review): a
 * text-only chart shows its footnotes inside the drawing area instead
 * (S2.16), so the frame has none to add under it.
 */
export function frameText(
  spec: Pick<ChartSpec, 'notes' | 'footnotes' | 'textOnly' | 'reservedNoteLines'>,
) {
  return {
    notes: spec.notes,
    footnotes: spec.textOnly ? undefined : spec.footnotes,
    reservedNoteLines: spec.reservedNoteLines,
  }
}

/** The laid-out chart: data to pixels on the (single) grid, and the plot's edges in pixels. */
export interface ChartGeometry {
  toPixel: (x: number, y: number) => [number, number]
  plot: { left: number; top: number; right: number; bottom: number }
}

export interface ChartPlacement {
  /** Merged into the chart's option (series matched by id). */
  option: ChartOption
  /** Notes about the placement, e.g. labels left off. */
  notes: readonly string[]
  /**
   * Facts about the placement, written on the drawing as data-* attributes
   * (e.g. how many labels were left off), for tests and checks.
   */
  attributes?: Readonly<Record<string, string>>
}

/** A table's last "Note" column, left out when no row has a note (S2.8b UI review). */
export function withNotesIfAny(table: ChartTable): ChartTable {
  const last = table.columns.length - 1
  if (table.columns[last]?.label !== 'Note') return table
  if (table.rows.some((row) => (row[last] ?? '') !== '')) return table
  return {
    columns: table.columns.slice(0, last),
    rows: table.rows.map((row) => row.slice(0, last)),
  }
}

/** The line a weekly chart shows when the range holds no whole week (S2.8b UI review). */
export const NEEDS_WHOLE_WEEK =
  'The weekly chart needs at least one whole Monday–Sunday week. Choose 30 days or more to see it.'

/** Time bucket of a category axis. `category` is plain text (test names, regions). */
export type Bucket = 'day' | 'week' | 'category'

/**
 * Unit of a value. `count` has no suffix ("143"), `%` is appended ("31.4%"),
 * anything else follows a space ("5.4 mmol/L", "6.2 hours").
 */
export type ValueUnit = 'count' | '%' | (string & {})

/** Axis title with its unit: "Tests (count)", "Positivity (%)", "Glucose (mmol/L)". */
export function axisTitle(quantity: string, unit: ValueUnit): string {
  return `${quantity} (${unit})`
}

/** The minus sign (U+2212) used in chart text. Display only: never parse it back. */
export const MINUS = '−'

/** Swap a leading hyphen-minus for the real minus sign: "-0.50" -> "−0.50". */
export function withMinusSign(text: string): string {
  return text.startsWith('-') ? `${MINUS}${text.slice(1)}` : text
}

/** A number for chart text (labels, tooltips, tables): grouped, fixed decimals, real minus. */
export function chartNumber(value: number, decimals = 0): string {
  return withMinusSign(formatNumber(value, decimals))
}

/** Westgard limits a z-score is compared with (strictly beyond 1, 2 or 3 SD). */
const Z_LIMITS = [1, 2, 3]

/**
 * A z-score for display, the one formatter everywhere (chart tooltip, chart
 * table, the QC Readings table): two decimals, a plus sign above zero, the
 * real minus sign below: "+0.03", "0.00", "−1.42". A z that rounds to a
 * limit without being on it gets more decimals (up to 4), so a reading just
 * past −2 SD and one just inside never both read "−2.00" with different
 * verdicts (S2.9a UI review, round 2): "−2.003", "−1.997".
 */
export function zScoreText(z: number): string {
  let text = chartNumber(z, 2)
  for (let decimals = 3; decimals <= 4; decimals++) {
    const shown = Math.abs(Number(text.replace('−', '-').replaceAll(',', '')))
    if (!Z_LIMITS.includes(shown) || Math.abs(z) === shown) break
    text = chartNumber(z, decimals)
  }
  const zero = /^0\.0+$/.test(text)
  return z > 0 && !zero ? `+${text}` : text
}

/**
 * The digits of a number as JavaScript writes it (the shortest text that
 * reads back as the same number, "0.91256", "1.5e-7"), with any exponent
 * worked into the decimal point: no arithmetic, so no binary noise.
 */
function decimalDigits(value: number): { whole: string; fraction: string } {
  if (!Number.isFinite(value)) throw new RangeError(`Not a finite number: ${value}`)
  const [mantissa = '0', exponent = '0'] = String(Math.abs(value)).toLowerCase().split('e')
  const [integer = '0', fractionPart = ''] = mantissa.split('.')
  const digits = integer + fractionPart
  const point = integer.length + Number(exponent)
  let whole: string
  let fraction: string
  if (point <= 0) {
    whole = '0'
    fraction = '0'.repeat(-point) + digits
  } else if (point >= digits.length) {
    whole = digits + '0'.repeat(point - digits.length)
    fraction = ''
  } else {
    whole = digits.slice(0, point)
    fraction = digits.slice(point)
  }
  return { whole: whole.replace(/^0+(?=\d)/, ''), fraction: fraction.replace(/0+$/, '') }
}

/** Every decimal a stored number has, with no upper limit ("1.5e-7" has 8). */
export function storedDecimals(value: number): number {
  return decimalDigits(value).fraction.length
}

/**
 * A stored value (a lot's target mean or SD) with every decimal it has and at
 * least `minDecimals`: padded with zeros, never rounded; grouped and with the
 * real minus sign, as `chartNumber` writes it (S3.6 review).
 */
export function storedNumber(value: number, minDecimals = 0): string {
  const { whole, fraction } = decimalDigits(value)
  const grouped = whole.replace(/\B(?=(\d{3})+(?!\d))/g, ',')
  const padded = fraction.padEnd(minDecimals, '0')
  const text = padded ? `${grouped}.${padded}` : grouped
  return value < 0 && /[1-9]/.test(text) ? `${MINUS}${text}` : text
}

/** Decimals a number was recorded with (as JavaScript writes it), at most 4. */
function recordedDecimals(value: number): number {
  const [, fraction = ''] = String(value).split('.')
  return Math.min(4, /e/i.test(String(value)) ? 4 : fraction.length)
}

/**
 * A reading as recorded: at least the test's display decimals, more where it
 * was recorded with more ("73.99" and "74.01" for creatinine, shown with 0
 * decimals elsewhere, never both "74"; S2.9a UI review, round 2).
 */
export function recordedNumber(value: number, displayDecimals: number): string {
  return chartNumber(value, Math.max(displayDecimals, recordedDecimals(value)))
}

/**
 * Decimals for a column of readings of one lot: the most any of them was
 * recorded with, at least the test's display decimals, so the decimals line
 * up (15.480, 15.600) and no two readings that differ look the same (S2.9a
 * UI review, round 3).
 */
export function columnDecimals(values: Iterable<number>, displayDecimals: number): number {
  let decimals = displayDecimals
  for (const value of values) decimals = Math.max(decimals, recordedDecimals(value))
  return decimals
}

/** Decimals per lot (by any key) for readings grouped by lot. */
/**
 * Decimals to show a lot's values with: the most of the lot's precision over
 * all its readings (`whole`, from a read that may be older than the values on
 * screen), the precision of the values on screen (`shown`), and the test's
 * display decimals. A cached whole-lot answer never rounds a newer reading
 * (Codex S2.9a, round 5).
 */
export function lotPrecision(
  whole: number | undefined,
  shown: number | undefined,
  displayDecimals: number,
): number {
  return Math.max(whole ?? 0, shown ?? 0, displayDecimals)
}

export function decimalsByLot<K>(
  readings: Iterable<{ lot: K; value: number }>,
  displayDecimals: number,
): Map<K, number> {
  const values = new Map<K, number[]>()
  for (const { lot, value } of readings) values.set(lot, [...(values.get(lot) ?? []), value])
  return new Map([...values].map(([lot, list]) => [lot, columnDecimals(list, displayDecimals)]))
}

export function formatValue(value: number, unit: ValueUnit, decimals = 0): string {
  return withUnit(chartNumber(value, decimals), unit)
}

/** A number already written out, with its unit as `formatValue` places it. */
export function withUnit(number: string, unit: ValueUnit): string {
  if (unit === '%') return `${number}%`
  if (unit === 'count') return number
  return `${number} ${unit}`
}

/**
 * Every note that explains a hollow marker or bar starts with this phrase,
 * then the reason: "Hollow marker: read with care, fewer than 30 tests that week."
 */
export const HOLLOW = 'Hollow marker: read with care'

/**
 * The note when a range has no data at all (the chart still draws its axes,
 * and the table has its headers). It replaces the gap notes, which would say
 * the same thing piece by piece.
 */
export const NO_DATA_NOTE = 'No data in this range.'

/** A missing value in a table cell. */
export const NO_VALUE = '–'

export function cell(value: number | null, decimals = 0): string {
  return value == null ? NO_VALUE : chartNumber(value, decimals)
}

/**
 * Value-axis tick: thousands separators and the real minus sign. Without fixed
 * decimals it shows as many as the tick has (ECharts picks round ticks).
 */
export function tickLabel(value: number, decimals?: number): string {
  if (decimals != null) return chartNumber(value, decimals)
  const clean = Number(value.toPrecision(12))
  const places = Math.min(6, String(clean).split('.')[1]?.length ?? 0)
  return chartNumber(clean, places)
}

export function bucketAxisTitle(bucket: Bucket, categoryTitle = 'Category'): string {
  if (bucket === 'week') return 'Week starting'
  if (bucket === 'day') return 'Date'
  return categoryTitle
}

/** Short axis label: "16 Nov" for days and weeks, the text itself for categories. */
export function bucketTick(bucket: Bucket, value: string): string {
  return bucket === 'category' ? value : formatDayMonth(value)
}

/** Full label for tooltips and tables: "16 Nov 2026" or "Week starting 9 Nov 2026". */
export function bucketLong(bucket: Bucket, value: string): string {
  if (bucket === 'week') return `Week starting ${formatDate(value)}`
  if (bucket === 'day') return formatDate(value)
  return value
}

/** Table cell for a bucket (the column header already says "Week starting"). */
export function bucketCell(bucket: Bucket, value: string): string {
  return bucket === 'category' ? value : formatDate(value)
}

const HTML_ESCAPES: Record<string, string> = {
  '&': '&amp;',
  '<': '&lt;',
  '>': '&gt;',
  '"': '&quot;',
  "'": '&#39;',
}

function escapeHtml(text: string): string {
  return text.replace(/[&<>"']/g, (char) => HTML_ESCAPES[char])
}

/** Plain tooltip: the date (or category) in semibold, then one line per series. */
export function tooltipHtml(heading: string, lines: readonly string[]): string {
  const body = lines.map((line) => `<div>${escapeHtml(line)}</div>`).join('')
  return `<div style="font-weight:600">${escapeHtml(heading)}</div>${body}`
}

/** Category index of the hovered point, for axis and item tooltips alike. */
export function hoveredIndex(params: unknown): number {
  const first = (Array.isArray(params) ? params[0] : params) as
    { dataIndex?: number; value?: unknown } | undefined
  if (!first) return -1
  if (Array.isArray(first.value) && typeof first.value[0] === 'number') return first.value[0]
  return first.dataIndex ?? -1
}

/**
 * Plot area. ECharts 6 shrinks the plot so axis labels and titles fit inside
 * `outerBounds`. ECharts measures tick labels with proportional digits, but
 * we draw them with tabular numerals, which are wider; the 16px outer margin
 * on the left keeps the widened labels inside the chart. `top` leaves room
 * for the legend row and the y-axis title above the axis.
 */
export const GRID = {
  left: 16,
  right: 24,
  top: 64,
  bottom: 8,
  outerBounds: { left: 16, right: 8, top: 0, bottom: 4 },
} as const

/**
 * Legend: top left, and never a toggle. Clicking an entry would hide that
 * series (mouse only, no keyboard path, and the greyed entry fails contrast).
 */
export const LEGEND = { top: 0, left: 0, selectedMode: false } as const

/**
 * Legend and plot area for a chart's series. With one series the chart's
 * title already says what it is, so there is no legend and the plot moves up
 * into its row (S2.8a UI review); the y-axis title keeps its own room.
 */
export function legendAndGrid<T>(items: readonly T[]) {
  return items.length > 1
    ? { legend: { ...LEGEND, data: [...items] }, grid: { ...GRID } }
    : { legend: { ...LEGEND, show: false }, grid: { ...GRID, top: 40 } }
}

/**
 * Legend entry for a line series. When the line draws no markers, the icon
 * shows the line only (the marker is made transparent), so it matches the chart.
 */
export function lineLegendItem(
  name: string,
  showsMarkers: boolean,
): { name: string; itemStyle?: { opacity: number } } {
  return showsMarkers ? { name } : { name, itemStyle: { opacity: 0 } }
}

/** Legend entry for a bar series: a plain square-cornered swatch. */
export function barLegendItem(name: string): { name: string; icon: 'rect' } {
  return { name, icon: 'rect' }
}

/**
 * Axis options for a value in `unit`: counts step by whole numbers (S2.8a UI
 * review), so a small chart never shows "0.2 tests" on its axis.
 */
export function countSteps(unit: ValueUnit): { minInterval?: number } {
  return unit === 'count' ? { minInterval: 1 } : {}
}

/** Y-axis title above the axis, left-aligned, so it reads horizontally. */
export function valueAxis(
  name: string,
  options: {
    min?: number
    /** Top of the axis, when the data alone would not reach it (rate-bar intervals). */
    max?: number
    scale?: boolean
    boundaryGap?: [string, string]
    /** Fixed decimals on the tick labels ("14.5", "15.0"), so they line up. */
    labelDecimals?: number
    /** Smallest step between ticks: 1 for counts (`countSteps`). */
    minInterval?: number
  } = {},
): YAXisComponentOption {
  const { labelDecimals, ...rest } = options
  return {
    type: 'value',
    name,
    nameLocation: 'end',
    nameGap: 16,
    nameTextStyle: { align: 'left' },
    axisLabel: { formatter: (value: number) => tickLabel(value, labelDecimals) },
    ...rest,
  }
}

/** Category x-axis with short labels and a centred title below. */
export function categoryAxis(
  bucket: Bucket,
  categories: readonly string[],
  options: { name?: string; boundaryGap?: boolean } = {},
): XAXisComponentOption {
  return {
    type: 'category',
    data: [...categories],
    boundaryGap: options.boundaryGap ?? true,
    name: options.name ?? bucketAxisTitle(bucket),
    nameLocation: 'middle',
    nameGap: 32,
    axisLabel: {
      hideOverlap: true,
      formatter: (value: string) => bucketTick(bucket, value),
    },
  }
}
