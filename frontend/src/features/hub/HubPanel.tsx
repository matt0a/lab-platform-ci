import { useId } from 'react'
import { Link } from '@tanstack/react-router'

import type { HubDepartment, HubQcViolation } from '@/api/hub'
import { Kpi } from '@/components/charts/Kpi'
import type { FigureTile } from '@/features/dashboard/dashboardView'
import { toDashboardSearch } from '@/features/dashboard/dashboardSearch'
import { QcKpi } from '@/features/dashboard/QcKpi'
import type { TimeRangeSearch } from '@/lib/timeRange'

import { HubAmrPanel } from './HubAmrPanel'
import { HubTileRow } from './HubTileRow'
import { hubFigureTiles, hubQcState, QC_LABEL, violationNote } from './hubView'

interface HubPanelProps {
  department: HubDepartment
  /** The range in the URL: the drill-in opens the dashboard for the same one. */
  requested: TimeRangeSearch
  /** The previous period, short form: "20 Sep – 19 Oct". */
  comparisonLabel: string
  /** The period: "20 Oct – 18 Nov 2026". */
  rangeLabel: string
  /**
   * Each empty tile says "Choose another time range." (default); false when
   * the page says it once for every department.
   */
  hints?: boolean
}

const link = 'text-sm text-primary underline underline-offset-2 hover:no-underline'

/**
 * One department in the hub, by the kind of its panel (S3b.10): the
 * Microbiology panel (AMR) or a results panel (every other department).
 */
export function HubPanel(props: HubPanelProps) {
  return props.department.kind === 'AMR' ? (
    <HubAmrPanel department={props.department} requested={props.requested} hints={props.hints} />
  ) : (
    <HubResultsPanel {...props} />
  )
}

/**
 * A results panel (plan S2.10b): the department's name and a link to its
 * dashboard, then the KPI tiles the dashboard uses (same card, same
 * wording), and the QC status as plain text with a labelled badge and the
 * latest rule violation. Every figure is for the hub's one period.
 *
 * The panel takes three rows of the page grid as a subgrid (heading, then
 * two rows of tiles), so with the departments side by side the same tiles
 * line up across panels whatever their text wraps to (S2.10b UI review):
 * row 1 tests completed and median turnaround, row 2 the positivity (where
 * configured) and the QC status. A department that configures no QC
 * (S3b.10) has no QC tile; its positivity, if any, then spans the row.
 */
function HubResultsPanel({
  department,
  requested,
  comparisonLabel,
  rangeLabel,
  hints = true,
}: HubPanelProps) {
  const headingId = useId()
  const tiles = hubFigureTiles(department)
  const rest = tiles.slice(2)
  const qc = hubQcState(department.qc)
  const withoutQc = qc === 'not-configured'
  const violation = department.qc.lastViolation
  const note =
    typeof qc === 'object' && qc.runs > 0 ? (
      violation ? (
        <ViolationText violation={violation} underRejectBadge={qc.rejected > 0} />
      ) : (
        'No rule violations in this period.'
      )
    ) : null

  const kpi = (tile: FigureTile, className?: string) => (
    <Kpi
      key={tile.label}
      className={className}
      label={tile.label}
      kind={tile.kind}
      value={tile.value}
      unit={tile.unit}
      previous={tile.previous}
      comparisonLabel={comparisonLabel}
      n={tile.n}
      previousN={tile.previousN}
      nNoun={tile.nNoun}
      emptyText={tile.emptyText}
      interval={tile.interval}
      changeText={tile.changeText}
      hint={hints}
    />
  )

  return (
    <section
      aria-labelledby={headingId}
      data-slot="hub-panel"
      className="row-span-3 grid grid-rows-subgrid gap-y-4"
    >
      <div className="flex flex-wrap items-baseline justify-between gap-x-4 gap-y-1 border-b border-border pb-2">
        <h2 id={headingId} className="text-lg font-semibold text-text">
          {department.departmentName}
        </h2>
        <Link
          to="/d/$dept"
          params={{ dept: department.department }}
          search={toDashboardSearch(requested)}
          className={link}
        >
          View {department.departmentName} dashboard
        </Link>
      </div>
      <HubTileRow>{tiles.slice(0, 2).map((tile) => kpi(tile))}</HubTileRow>
      {/* Neither a positivity nor QC: no empty row (the subgrid keeps its third row, empty). */}
      {rest.length > 0 || !withoutQc ? (
        <HubTileRow>
          {/* Without a QC tile (S3b.10) the positivity spans the row: no empty cell. */}
          {rest.map((tile) => kpi(tile, withoutQc && rest.length === 1 ? 'col-span-2' : undefined))}
          {/* No empty cell: beside the positivity when there is one, else across the row. */}
          {!withoutQc && (
            <QcKpi
              label={QC_LABEL}
              state={qc}
              rangeLabel={rangeLabel}
              note={note}
              hint={hints}
              className={rest.length === 0 ? 'col-span-2' : undefined}
            />
          )}
        </HubTileRow>
      ) : null}
    </section>
  )
}

function ViolationText({
  violation,
  underRejectBadge,
}: {
  violation: HubQcViolation
  underRejectBadge: boolean
}) {
  const { lead, what, when } = violationNote(violation, underRejectBadge)
  return (
    <>
      {lead}: {what}, <span className="whitespace-nowrap">{when}</span>.
    </>
  )
}
