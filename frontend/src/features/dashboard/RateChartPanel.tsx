import { useCallback } from 'react'

import type { DashboardChart, MetricResult } from '@/api/dashboard'

import { ChartPanel, type Drawn } from './ChartPanel'
import { hasRateData, positivitySpec, rateBarSpec, rateEmptyText } from './rateSpec'

interface RateChartPanelProps {
  chart: DashboardChart
  result: MetricResult
  /** `positivity`: a line with its band over time; `bars`: a rate by test or region. */
  shape: 'positivity' | 'bars'
  /** The positivity line's name, as the KPI names it: "Dengue NS1 positivity". */
  seriesName: string
  /** The test's name, for a positivity line without a KPI of its own. */
  testName: string
  /** Today in Guyana, `yyyy-MM-dd`: its week is "so far". */
  today: string
  /** The page's figures are those of the previous period while the new ones load. */
  updating?: boolean
}

/**
 * A rate chart of the dashboard (plan S2.8b): positivity over time with its
 * 95% Wilson band, or a positivity or abnormal rate by test or region. All
 * figures come with the dashboard answer, so there is no second request.
 */
export function RateChartPanel({
  chart,
  result,
  shape,
  seriesName,
  testName,
  today,
  updating = false,
}: RateChartPanelProps) {
  const build = useCallback(
    (drawn: Drawn) =>
      shape === 'positivity'
        ? positivitySpec(chart, drawn.result, seriesName, testName, today)
        : rateBarSpec(chart, drawn.result),
    [chart, shape, seriesName, testName, today],
  )
  const titleFor = useCallback(() => chart.title, [chart])
  const emptyText = useCallback((dateRange: string) => rateEmptyText(chart, dateRange), [chart])

  return (
    <ChartPanel
      result={result}
      companion={null}
      hasData={hasRateData}
      emptyText={emptyText}
      titleFor={titleFor}
      build={build}
      updating={updating}
    />
  )
}
