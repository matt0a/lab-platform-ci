import type { DashboardChart, MetricResult } from '@/api/dashboard'
import type { ChartSpec } from '@/components/charts/chartSpec'
import { qcViolationsChart, type QcViolationBar } from '@/components/charts/qcViolationsChart'
import { inPeriod } from '@/lib/format'

/*
 * The dashboard's "QC rule violations by test" chart (plan S2.8b, Haem/Chem
 * config), from a ready QC section's `qc.violations` series: one point per
 * test of the department, with its readings, reject-rule violations and 1-2s
 * warnings. Used only when the QC section is available (S2.5 readiness
 * contract); otherwise the panel shows the section's state, never figures.
 */

/** Some QC reading was made in the period. */
export function hasQcReadings(result: MetricResult): boolean {
  return (result.value.qcViolations?.readings ?? 0) > 0
}

export function qcViolationsEmptyText(dateRange: string): string {
  return `No QC readings ${inPeriod(dateRange)}. Choose another time range.`
}

/** The bars: each test's name, readings and violations. */
export function qcViolationBars(result: MetricResult): QcViolationBar[] {
  return result.series.map((point) => {
    const violations = point.value.qcViolations
    return {
      category: point.label ?? point.key,
      readings: violations?.readings ?? 0,
      rejections: violations?.rejections ?? 0,
      warnings: violations?.warnings ?? 0,
    }
  })
}

export function qcViolationsSpec(chart: DashboardChart, result: MetricResult): ChartSpec {
  return qcViolationsChart({
    categoryTitle: chart.groupBy === 'test' ? 'Test' : 'Category',
    bars: qcViolationBars(result),
  })
}
