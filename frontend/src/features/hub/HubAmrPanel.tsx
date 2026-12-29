import { useId } from 'react'
import { Link } from '@tanstack/react-router'

import type { HubDepartment } from '@/api/hub'
import { AmrKpi } from '@/features/amr/AmrKpi'
import { toDashboardSearch } from '@/features/dashboard/dashboardSearch'
import type { TimeRangeSearch } from '@/lib/timeRange'

import { HubResistanceTile } from './HubResistanceTile'
import { hubAmrTiles } from './hubView'

interface HubAmrPanelProps {
  /** A panel of kind AMR: its figures are `amrKpis`. */
  department: HubDepartment
  /** The range in the URL: the drill-in opens the dashboard for the same one. */
  requested: TimeRangeSearch
  /**
   * Each empty tile says "Choose another time range." (default); false when
   * the page says it once for every department.
   */
  hints?: boolean
}

const link = 'text-sm text-primary underline underline-offset-2 hover:no-underline'

/**
 * The Microbiology panel of the hub (plan S3b.10, layout D80): the AMR
 * figures of its dashboard for every facility, for the hub's one period. It
 * comes after the results panels and spans the hub's full width at `xl`; it
 * is not part of their shared rows. Two parts: the heading block (name, "All
 * facilities" and the drill-in), then one row of four tiles on five columns
 * at `xl`: cultures received, blood cultures positive and blood cultures
 * possibly contaminated (the dashboard's own tiles), then priority
 * resistance across two columns. Figures only, no antibiotic named (D51).
 */
export function HubAmrPanel({ department, requested, hints = true }: HubAmrPanelProps) {
  const headingId = useId()
  const { cultures, resistance } = hubAmrTiles(department, hints)
  return (
    <section
      aria-labelledby={headingId}
      data-slot="hub-panel"
      className="flex flex-col gap-4 xl:col-span-2"
    >
      <div className="flex flex-wrap items-baseline justify-between gap-x-4 gap-y-1 border-b border-border pb-2">
        <div className="flex flex-col">
          <h2 id={headingId} className="text-lg font-semibold text-text">
            {department.departmentName}
          </h2>
          {/* The hub is national: it has no facility filter (S3b.10). */}
          <p className="text-sm text-muted">All facilities</p>
        </div>
        <Link
          to="/d/$dept"
          params={{ dept: department.department }}
          search={toDashboardSearch(requested)}
          className={link}
        >
          View {department.departmentName} dashboard
        </Link>
      </div>
      {/*
        No reserved heights (D83): the tiles stretch to the tallest tile of the
        figures on screen. Nothing renders below this row, so nothing moves when
        its height follows a new range. `min-h-0` drops the dashboard's reserve (CULTURE_TILE_HEIGHT).
      */}
      <div data-slot="hub-row" className="grid grid-cols-2 gap-4 lg:grid-cols-3 xl:grid-cols-5">
        {cultures.map((tile) => (
          <AmrKpi key={tile.label} tile={tile} height="min-h-0" />
        ))}
        {resistance ? (
          <HubResistanceTile resistance={resistance} className="col-span-full xl:col-span-2" />
        ) : null}
      </div>
    </section>
  )
}
