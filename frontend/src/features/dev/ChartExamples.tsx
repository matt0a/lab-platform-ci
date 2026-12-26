import { useNavigate, useSearch } from '@tanstack/react-router'

import { barChart, stackedBarChart } from '@/components/charts/barChart'
import { EChart } from '@/components/charts/EChart'
import { Kpi } from '@/components/charts/Kpi'
import { leveyJenningsChart } from '@/components/charts/leveyJenningsChart'

import { positivityChart } from '@/components/charts/positivityChart'
import { TimeRangePicker } from '@/components/charts/TimeRangePicker'
import { turnaroundChart } from '@/components/charts/turnaroundChart'
import { volumeChart } from '@/components/charts/volumeChart'
import { formatDateRange } from '@/lib/format'
import { guyanaToday } from '@/lib/timeRange'

import {
  dailyVolume30,
  dailyVolume30Comparison,
  dailyVolumeCurrent,
  dailyVolumePrevious,
  EXAMPLE_NOW,
  glucoseLevel2,
  kpiRange,
  outcomeSeries,
  outcomeWeeks,
  positivityLabel,
  positivityPoints,
  qcLabel,
  turnaroundPoints,
  volumeRange,
  volumeRange30,
  weeklyVolume,
  weeksLabel,
} from './chartExampleData'

// Built once: the data is fixed, so each chart keeps the same option object.
// 90 days: totals per calendar week vs the same weeks 13 weeks earlier.
const volume90 = volumeChart({
  seriesName: 'Tests completed',
  quantity: 'Tests',
  unit: 'count',
  from: volumeRange.from,
  to: volumeRange.to,
  daily: dailyVolumeCurrent,
  comparisonDaily: dailyVolumePrevious,
  today: guyanaToday(EXAMPLE_NOW),
})

// 30 days: daily, vs the same weekdays 5 weeks earlier.
const volume30 = volumeChart({
  seriesName: 'Tests completed',
  quantity: 'Tests',
  unit: 'count',
  from: volumeRange30.from,
  to: volumeRange30.to,
  daily: dailyVolume30,
  comparisonDaily: dailyVolume30Comparison,
  today: guyanaToday(EXAMPLE_NOW),
})

const weeklyBars = barChart({
  seriesName: 'Tests completed',
  quantity: 'Tests per week',
  unit: 'count',
  bucket: 'week',
  bars: weeklyVolume,
})

const outcomeBars = stackedBarChart({
  quantity: 'Results',
  unit: 'count',
  bucket: 'week',
  categories: outcomeWeeks.map((point) => point.period),
  series: outcomeSeries,
})

const dengue = positivityChart({ testName: 'Dengue NS1', bucket: 'week', points: positivityPoints })

const turnaround = turnaroundChart({ bucket: 'week', points: turnaroundPoints })

const glucoseQc = leveyJenningsChart(glucoseLevel2)

const weeksRange = formatDateRange(weeksLabel.from, weeksLabel.to)
const outcomeRange = formatDateRange(outcomeWeeks[0].period, weeksLabel.to)

/**
 * Charts, KPI tiles and the time range picker with synthetic data. The picker
 * writes to this page's URL (`?range=`); the charts use fixed example data.
 */
export function ChartExamples() {
  const search = useSearch({ from: '/dev/components' })
  const navigate = useNavigate({ from: '/dev/components' })

  return (
    <div className="flex flex-col gap-6">
      <p className="text-sm text-muted">
        Synthetic data. Today is fixed at 16 Nov 2026 in these examples. The time range picker
        changes this page&rsquo;s web address; the charts below keep their example ranges.
      </p>

      <TimeRangePicker
        value={search}
        onChange={(next) => void navigate({ search: next })}
        now={EXAMPLE_NOW}
      />

      <div className="grid grid-cols-2 gap-4 xl:grid-cols-4">
        <Kpi
          label="Tests completed"
          kind="count"
          value={3284}
          previous={2932}
          comparisonLabel={kpiRange.previous.shortLabel}
        />
        <Kpi
          label="Dengue NS1 positivity"
          kind="rate"
          value={0.314}
          previous={0.272}
          n={412}
          comparisonLabel={kpiRange.previous.shortLabel}
        />
        <Kpi
          label="Median turnaround"
          kind="hours"
          unit="hours"
          value={5.2}
          previous={5.6}
          n={2841}
          nNoun="results"
          comparisonLabel={kpiRange.previous.shortLabel}
        />
        <Kpi
          label="Samples rejected"
          kind="count"
          value={12}
          previous={12}
          comparisonLabel={kpiRange.previous.shortLabel}
        />
        <Kpi
          label="Dengue IgM positivity"
          kind="rate"
          value={0.222}
          previous={0.188}
          n={18}
          comparisonLabel={kpiRange.previous.shortLabel}
        />
        <Kpi
          label="QC runs rejected"
          kind="count"
          value={3}
          previous={0}
          comparisonLabel={kpiRange.previous.shortLabel}
        />
        <Kpi
          label="Chikungunya IgM tests completed"
          kind="count"
          value={41}
          previous={null}
          comparisonLabel={kpiRange.previous.shortLabel}
        />
        <Kpi
          label="Zika IgM positivity"
          kind="rate"
          value={null}
          previous={0.05}
          n={0}
          comparisonLabel={kpiRange.previous.shortLabel}
        />
      </div>

      <EChart title="Tests completed, last 90 days" dateRange={volumeRange.label} spec={volume90} />

      <EChart
        title="Tests completed, last 30 days"
        dateRange={volumeRange30.label}
        spec={volume30}
      />

      <div className="grid grid-cols-1 gap-4 xl:grid-cols-2">
        <EChart title="Tests completed per week" dateRange={weeksRange} spec={weeklyBars} />
        <EChart title="Dengue NS1 results by outcome" dateRange={outcomeRange} spec={outcomeBars} />
      </div>

      <EChart
        title="Dengue NS1 positivity by week"
        dateRange={formatDateRange(positivityLabel.from, positivityLabel.to)}
        spec={dengue}
      />

      <EChart
        title="Turnaround time, received to released"
        dateRange={weeksRange}
        spec={turnaround}
      />

      <EChart
        title="Glucose level 2 QC, Levey-Jennings"
        dateRange={formatDateRange(qcLabel.from, qcLabel.to)}
        spec={glucoseQc}
        size="tall"
      />
    </div>
  )
}
