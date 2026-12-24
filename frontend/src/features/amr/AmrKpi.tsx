import { useId, type ReactNode } from 'react'

import { intervalText, lowConfidenceNote } from '@/components/charts/kpiText'
import { KPI_TILE_FRAME, KPI_VALUE } from '@/components/charts/kpiTile'
import { formatNumber, formatPercent } from '@/lib/format'

import { cn } from '@/lib/utils'

import {
  CULTURE_TILE_HEIGHT,
  NO_ISOLATES,
  RESISTANCE_TILE_HEIGHT,
  TOO_FEW_ISOLATES,
  type AmrTile,
} from './amrView'

/**
 * Organism names set in italics (taxonomic convention; UI review round 1):
 * the binomials and the order Enterobacterales. Only the styling changes;
 * the accessible name stays the same text.
 */
const ORGANISM_NAMES = /(Enterobacterales|Staphylococcus aureus)/

function withItalicOrganisms(text: string): ReactNode {
  const parts = text.split(ORGANISM_NAMES)
  if (parts.length === 1) return text
  return parts.map((part, index) =>
    index % 2 === 1 ? (
      <i key={index} data-slot="organism">
        {part}
      </i>
    ) : (
      part
    ),
  )
}

/**
 * One AMR KPI tile (plan S3b.9b), the same card as the other dashboards'
 * KPIs (ui-standards "KPI"): label, a 32px tabular value, and the count
 * behind it in words. No change from the previous period (the AMR figures
 * have none). A share is the API's: with too few isolates the tile says so
 * and gives the counts, never a percentage. What to do about an empty tile
 * is said once below the row, not in every tile (UI review round 1).
 *
 * A rate tile with `referenceText` (a facility's contamination, S3b.9d)
 * ends with the all-facilities line, after its own count, interval and
 * low-confidence note, so those plainly belong to the facility's figure.
 * `height` is the row's height reserve (a `min-h-*` class); by default the
 * culture or resistance row's (CULTURE_TILE_HEIGHT, RESISTANCE_TILE_HEIGHT).
 */
export function AmrKpi({ tile, height }: { tile: AmrTile; height?: string }) {
  const labelId = useId()
  let body: ReactNode
  if (tile.type === 'count') {
    body =
      tile.count === 0 ? (
        <>
          <Empty text={tile.emptyText} />
          {tile.advice ? <Line>{tile.advice}</Line> : null}
        </>
      ) : (
        <>
          <Value>{formatNumber(tile.count)}</Value>
          <Line>
            {formatNumber(tile.performed)} performed, {formatNumber(tile.rejected)} rejected.
          </Line>
        </>
      )
  } else if (tile.type === 'rate') {
    const note = lowConfidenceNote(tile.denominator, tile.noun)
    body =
      tile.rate == null ? (
        <>
          <Empty text={tile.emptyText} />
          {tile.advice ? <Line>{tile.advice}</Line> : null}
        </>
      ) : (
        <>
          <Value>{formatPercent(tile.rate)}</Value>
          <Line>{tile.countText}</Line>
          {tile.interval ? (
            <Line>{intervalText(tile.interval.lower, tile.interval.upper)}</Line>
          ) : null}
          {note ? <p className="text-sm text-warning">{note}</p> : null}
          {/* Set apart (4 px more) so it does not read as part of the interval above. */}
          {tile.referenceText ? (
            <Line slot="amr-reference" className="mt-1">
              {tile.referenceText}
            </Line>
          ) : null}
        </>
      )
  } else {
    /*
     * The same height in every state (browser review, S3b.9c): a share, "Too
     * few isolates" or "No isolates" never moves what is below. The headline
     * takes the value's line, the advice the interval's, and the body keeps
     * room for the headline and three lines.
     */
    body = (
      <div data-slot="phenotype-body" className="flex flex-col gap-1">
        {tile.share == null ? (
          <>
            <Empty text={tile.noIsolates ? NO_ISOLATES : TOO_FEW_ISOLATES} />
            {tile.countText ? <Line>{tile.countText}</Line> : null}
            {tile.notScreenedText ? <Line>{tile.notScreenedText}</Line> : null}
            {tile.advice ? <Line>{tile.advice}</Line> : null}
          </>
        ) : (
          <>
            <Value>{formatPercent(tile.share)}</Value>
            {tile.countText ? <Line>{tile.countText}</Line> : null}
            {tile.interval ? (
              <Line>{intervalText(tile.interval.lower, tile.interval.upper)}</Line>
            ) : null}
            {tile.notScreenedText ? <Line>{tile.notScreenedText}</Line> : null}
          </>
        )}
      </div>
    )
  }
  return (
    <div
      role="group"
      aria-labelledby={labelId}
      data-slot="kpi"
      className={cn(
        'flex flex-col gap-1',
        KPI_TILE_FRAME,
        height ?? (tile.type === 'phenotype' ? RESISTANCE_TILE_HEIGHT : CULTURE_TILE_HEIGHT),
      )}
    >
      {/* Two label lines reserved, so values line up across a row of tiles. */}
      <p id={labelId} className="min-h-10 text-sm font-semibold text-text">
        {withItalicOrganisms(tile.label)}
      </p>
      {body}
    </div>
  )
}

/** The value: 32 px with a 40 px line height (`text-2xl`), which a headline without one keeps too. */
function Value({ children }: { children: ReactNode }) {
  return <p className={KPI_VALUE}>{children}</p>
}

function Line({
  children,
  slot,
  className,
}: {
  children: ReactNode
  slot?: string
  className?: string
}) {
  return (
    <p data-slot={slot} className={cn('text-sm text-muted', className)}>
      {children}
    </p>
  )
}

/** Body size: a sentence, not a value (S2.8a UI review), so it never wraps like one. */
function Empty({ text }: { text: string }) {
  /*
   * At least the value's line (40 px, `text-2xl`), so a tile keeps its height when its figure
   * goes or comes; normal leading, so a headline that wraps at 1366 px ("No blood cultures
   * performed") keeps its two lines together (U2 review). One line stays centred in the 40 px,
   * on the baseline it had with `leading-10`.
   */
  return <p className="flex min-h-10 items-center text-base leading-6 text-muted">{text}</p>
}
