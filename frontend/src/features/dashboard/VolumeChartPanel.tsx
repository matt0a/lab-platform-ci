import { useCallback } from 'react'
import { keepPreviousData, useQuery } from '@tanstack/react-query'

import { metricQueryOptions, type DashboardChart, type MetricResult } from '@/api/dashboard'
import { comparisonBeforeData } from '@/components/charts/volumeChart'
import { inPeriod } from '@/lib/format'

import { ChartPanel, type Drawn } from './ChartPanel'
import { volumeComparisonWindow, volumeSpec, volumeTitle } from './volumeSpec'

interface VolumeChartPanelProps {
  department: string
  chart: DashboardChart
  result: MetricResult
  /** Series name, as the KPI names it: "Tests completed", "Dengue NS1 tests". */
  seriesName: string
  /** Today in Guyana, `yyyy-MM-dd`. */
  today: string
  /** The page's figures are those of the previous period while the new ones load. */
  updating?: boolean
}

/** The period has tests to draw (an empty period shows a message instead). */
const hasTests = (result: MetricResult) => (result.value.count ?? 0) > 0

/**
 * One volume chart of the dashboard (plan S2.8a). A day-grouped chart also
 * fetches its comparison window (the same weekdays a whole number of weeks
 * earlier, S2.7) through the metric API, and names that window in a note;
 * if it fails, the chart is drawn without it and says so. The panel keeps
 * the drawn chart until the new figures and their comparison are both in.
 */
export function VolumeChartPanel({
  department,
  chart,
  result,
  seriesName,
  today,
  updating = false,
}: VolumeChartPanelProps) {
  const daily = chart.groupBy === 'day'
  const comparisonWindow = daily ? volumeComparisonWindow(result, today) : null
  // A comparison window before the data (or no stored data at all) has nothing to fetch: the
  // chart says so from dataFrom alone, at once (S2.16).
  const compares =
    daily && comparisonWindow !== null && !comparisonBeforeData(comparisonWindow, result.dataFrom)
  const comparisonQuery = useQuery({
    ...metricQueryOptions(department, {
      metric: 'results.volume',
      ...(chart.test ? { test: chart.test } : {}),
      from: comparisonWindow?.from ?? result.range.firstDay,
      to: comparisonWindow?.to ?? result.range.lastDay,
      groupBy: 'day',
    }),
    // An empty period has nothing to compare.
    enabled: compares && hasTests(result),
    // This chart's last comparison stays in hand while the next one loads.
    placeholderData: keepPreviousData,
  })

  const build = useCallback(
    (drawn: Drawn) =>
      volumeSpec({
        chart,
        result: drawn.result,
        seriesName,
        comparison: drawn.companion,
        withComparison: daily && !drawn.companionFailed,
        today,
      }),
    [chart, seriesName, daily, today],
  )
  const titleFor = useCallback((drawn: Drawn) => volumeTitle(chart, drawn.result), [chart])

  return (
    <ChartPanel
      result={result}
      companion={compares ? comparisonQuery : null}
      hasData={hasTests}
      emptyText={(dateRange) => `No tests ${inPeriod(dateRange)}. Choose another time range.`}
      titleFor={titleFor}
      build={build}
      companionFailedText="The comparison period could not be loaded, so only this period is shown."
      updating={updating}
    />
  )
}
