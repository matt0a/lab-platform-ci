import { useId } from 'react'

import { KPI_TILE_FRAME } from '@/components/charts/kpiTile'
import { OrganismName } from '@/features/amr/OrganismName'
import { NO_ISOLATES, TOO_FEW_ISOLATES } from '@/features/amr/amrView'
import { formatPercent } from '@/lib/format'
import { cn } from '@/lib/utils'

import { PHENOTYPE_GROUPS, resistanceFootnote, type HubResistance } from './hubView'

interface HubResistanceTileProps {
  resistance: HubResistance
  /** Its place in the Microbiology row (column span). */
  className?: string
}

/**
 * The Microbiology panel's priority-resistance tile (plan S3b.10, layout
 * D80): ESBL, CRE and MRSA side by side from `lg` (stacked below), each with
 * the API's share, or "Too few isolates" (never a percentage below 30
 * screened isolates, D64, D65), or "No isolates", and its counts in two
 * short lines. The 95% intervals stay on the dashboard, one click away. The
 * same card as the other KPI tiles. It reserves no height (D83): it stretches
 * with the culture tiles to the tallest tile of the figures on screen.
 *
 * Each phenotype group has exactly three children (label, headline,
 * counts), two with no isolates; from `lg` the groups share a three-row
 * subgrid, so the headlines and counts line up whatever the labels wrap to.
 */
export function HubResistanceTile({ resistance, className }: HubResistanceTileProps) {
  const labelId = useId()
  const footnote = resistanceFootnote(resistance.phenotypes)
  return (
    <div
      role="group"
      aria-labelledby={labelId}
      data-slot="kpi"
      className={cn('flex flex-col gap-2', KPI_TILE_FRAME, className)}
    >
      {/* Two label lines reserved, as on the tiles beside it. */}
      <p id={labelId} className="min-h-10 text-sm font-semibold text-text">
        {resistance.label}
      </p>
      <dl className="grid gap-x-4 gap-y-3 lg:grid-cols-3 lg:gap-y-1">
        {resistance.phenotypes.map((tile) => (
          <div
            key={tile.phenotype}
            data-slot="phenotype"
            data-phenotype={tile.phenotype}
            className="flex min-w-0 flex-col gap-1 lg:row-span-3 lg:grid lg:grid-rows-subgrid"
          >
            <dt className="text-sm break-words text-text">
              {tile.phenotype} among <OrganismName name={PHENOTYPE_GROUPS[tile.phenotype]} />
            </dt>
            {tile.share != null ? (
              <dd className="text-lg text-text tabular-nums">{formatPercent(tile.share)}</dd>
            ) : (
              <dd className="text-sm text-muted">
                {tile.noIsolates ? NO_ISOLATES : TOO_FEW_ISOLATES}
              </dd>
            )}
            {tile.countLines ? (
              <dd className="text-sm text-muted tabular-nums">
                <span className="block">{tile.countLines[0]}</span>
                <span className="block">{tile.countLines[1]}</span>
              </dd>
            ) : null}
          </div>
        ))}
      </dl>
      {footnote ? <p className="text-sm text-muted">{footnote}</p> : null}
    </div>
  )
}
