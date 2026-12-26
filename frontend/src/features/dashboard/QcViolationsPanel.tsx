import { useCallback, useId } from 'react'

import type { DashboardChart, DashboardQcSection, MetricRange } from '@/api/dashboard'

import { ChartPanel, type Drawn } from './ChartPanel'
import { rangeLabel } from './dashboardView'
import { QC_NOT_PERMITTED_TEXT, QC_PREPARING_TEXT } from './QcKpi'
import { hasQcReadings, qcViolationsEmptyText, qcViolationsSpec } from './qcViolationsSpec'

interface QcViolationsPanelProps {
  chart: DashboardChart
  /** The chart's QC section from the dashboard answer. */
  qc: DashboardQcSection | null
  /** The period of the figures on screen, for a panel that shows only a state. */
  range: MetricRange
  /** The page's figures are those of the previous period while the new ones load. */
  updating?: boolean
}

const panel = 'm-0 flex min-w-0 flex-col gap-3 rounded-md border border-border bg-surface p-4'

/**
 * "QC rule violations by test" on the dashboard (plan S2.8b), under the QC
 * readiness contract (S2.5, S2.10a):
 * - ready: the chart, through the same panel as every other chart;
 * - being prepared (PREPARING, FAILED, DISABLED, or no figures): that state
 *   only, never figures or zeros; the page asks again every 30 s by itself;
 * - NOT_PERMITTED: the user may not read QC results here, said once.
 */
export function QcViolationsPanel({ chart, qc, range, updating = false }: QcViolationsPanelProps) {
  const headingId = useId()
  const build = useCallback((drawn: Drawn) => qcViolationsSpec(chart, drawn.result), [chart])
  const titleFor = useCallback(() => chart.title, [chart])

  if (qc?.available && qc.result) {
    return (
      <ChartPanel
        result={qc.result}
        companion={null}
        hasData={hasQcReadings}
        emptyText={qcViolationsEmptyText}
        titleFor={titleFor}
        build={build}
        updating={updating}
      />
    )
  }

  const notPermitted = qc?.state === 'NOT_PERMITTED'
  return (
    <section
      aria-labelledby={headingId}
      aria-busy={updating || undefined}
      className={panel}
      data-slot="qc-state"
    >
      <div className="min-w-0">
        <h2 id={headingId} className="text-lg text-text">
          {chart.title}
        </h2>
        <p className="text-sm text-muted">{rangeLabel(range)}</p>
      </div>
      {notPermitted ? (
        <p className="text-sm text-text">{QC_NOT_PERMITTED_TEXT}</p>
      ) : (
        <div className="flex flex-col gap-1">
          <p className="text-sm text-text">{QC_PREPARING_TEXT}.</p>
          <p className="text-sm text-muted">
            This chart appears when they are ready. The page checks again every 30 seconds.
          </p>
        </div>
      )}
    </section>
  )
}
