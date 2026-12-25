/**
 * Heights of a chart's drawing area. In their own module so a page can reserve
 * the same space while the chart code (LazyEChart) loads, without loading it.
 */
export const CHART_HEIGHTS = {
  default: 'h-80',
  tall: 'h-96',
  /**
   * Levey-Jennings: as the default on a 1366 px screen (no scrolling to the
   * table), taller on large screens so the plot is about 300 px high and
   * rule labels have room (S2.9a UI review, round 4).
   */
  qc: 'h-80 2xl:h-104',
} as const

export type ChartSize = keyof typeof CHART_HEIGHTS
