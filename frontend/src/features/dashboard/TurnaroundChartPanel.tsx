import { useCallback } from 'react'
import { keepPreviousData, useQuery } from '@tanstack/react-query'

import { metricQueryOptions, type DashboardChart, type MetricResult } from '@/api/dashboard'

import { ChartPanel, type Drawn } from './ChartPanel'
import { hasTurnaroundData, turnaroundEmptyText, turnaroundSpec } from './turnaroundSpec'

interface TurnaroundChartPanelProps {
  department: string
  chart: DashboardChart
  /** The median by day or week, from the dashboard answer. */
  result: MetricResult
  /** Today in Guyana, `yyyy-MM-dd`: its week is "so far". */
  today: string
  /** The page's figures are those of the previous period while the new ones load. */
  updating?: boolean
}

/**
 * The turnaround chart of the dashboard (plan S2.8b): median and P90 lines
 * in hours. The config gives the median; the P90 for the same period, test
 * and grouping comes from the metric API. If it cannot be loaded, the median
 * is drawn alone and one line under the chart says so.
 */
export function TurnaroundChartPanel({
  department,
  chart,
  result,
  today,
  updating = false,
}: TurnaroundChartPanelProps) {
  const p90Query = useQuery({
    ...metricQueryOptions(department, {
      metric: 'results.tat_p90',
      ...(chart.test ? { test: chart.test } : {}),
      from: result.range.firstDay,
      to: result.range.lastDay,
      groupBy: chart.groupBy === 'week' ? 'week' : 'day',
    }),
    // A period with nothing released has nothing to draw.
    enabled: hasTurnaroundData(result),
    // The last P90 stays in hand while the next one loads.
    placeholderData: keepPreviousData,
  })

  const build = useCallback(
    (drawn: Drawn) =>
      turnaroundSpec({
        chart,
        median: drawn.result,
        p90: drawn.companion,
        p90Failed: drawn.companionFailed,
        today,
      }),
    [chart, today],
  )
  // The configured title names both lines; if the P90 fails, a note under the chart says so.
  const titleFor = useCallback(() => chart.title, [chart])

  return (
    <ChartPanel
      result={result}
      companion={p90Query}
      hasData={hasTurnaroundData}
      emptyText={turnaroundEmptyText}
      titleFor={titleFor}
      build={build}
      companionFailedText="The 90th percentile could not be loaded, so only the median is shown."
      updating={updating}
    />
  )
}
