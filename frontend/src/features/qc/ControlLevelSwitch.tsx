import { Link } from '@tanstack/react-router'

import type { QcLot } from '@/api/qc'
import type { DashboardSearch } from '@/features/dashboard/dashboardSearch'
import { cn } from '@/lib/utils'

import { readingName } from './qcDisplay'
import { chartState, type ChartOrigin } from './qcSearch'

interface ControlLevelSwitchProps {
  department: string
  /** One lot per control level, by level (`levelLots`). */
  lots: readonly QcLot[]
  /** The lot on screen. */
  currentLotId: string
  /** The chart's time range, kept when switching level. */
  search: DashboardSearch
  /** Where the chart was opened from (its back link), kept when switching level. */
  back?: ChartOrigin
}

const segment =
  'inline-flex h-9 items-center border border-border-strong bg-surface px-3 text-sm font-semibold whitespace-nowrap text-text transition-colors hover:bg-subtle focus-visible:relative focus-visible:z-20 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus'

/**
 * Switch between the control levels of the test (ui-standards "Tabs" for
 * views of the same thing: Level 1 / Level 2), or between a kit's limit
 * controls by name ("Negative control mean", S3.13 U4b2). Real links, so each
 * level's chart has its own address; the time range comes along.
 */
export function ControlLevelSwitch({
  department,
  lots,
  currentLotId,
  search,
  back,
}: ControlLevelSwitchProps) {
  if (lots.length < 2) return null
  // Limit controls are named, not numbered: the switch is between controls.
  const label = lots.some((lot) => lot.controlType === 'limit') ? 'Control' : 'Control level'
  return (
    <nav aria-label={label} className="flex items-center gap-3">
      <span className="text-sm font-semibold text-text" aria-hidden="true">
        {label}
      </span>
      <ul className="m-0 inline-flex list-none p-0">
        {lots.map((lot, index) => {
          const current = lot.id === currentLotId
          return (
            <li key={lot.id} className={cn(index > 0 && '-ml-px')}>
              <Link
                to="/d/$dept/qc/$lot"
                params={{ dept: department, lot: lot.id }}
                search={search}
                state={chartState(back)}
                aria-current={current ? 'page' : undefined}
                className={cn(
                  segment,
                  index === 0 && 'rounded-l-md',
                  index === lots.length - 1 && 'rounded-r-md',
                  current &&
                    'relative z-10 border-primary bg-primary text-on-primary hover:border-primary-hover hover:bg-primary-hover',
                )}
              >
                {readingName(lot)}
              </Link>
            </li>
          )
        })}
      </ul>
    </nav>
  )
}
