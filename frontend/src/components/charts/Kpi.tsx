import { useId } from 'react'

import { periodPreposition } from '@/lib/format'
import { cn } from '@/lib/utils'

import {
  describeChange,
  formatKpiValue,
  intervalText,
  lowConfidenceNote,
  TOO_FEW_TO_COMPARE,
  type KpiKind,
} from './kpiText'
import { KPI_TILE_FRAME, KPI_VALUE } from './kpiTile'
import { LOW_CONFIDENCE_N } from './positivityChart'

interface KpiProps {
  /** Sentence case: "Tests completed", "Dengue NS1 positivity". */
  label: string
  /** Current value: a count, a proportion 0–1 (`rate`) or hours. null: no data. */
  value: number | null
  kind: KpiKind
  /** Shown after the value: "tests", "hours". Rates carry their own "%". */
  unit?: string
  /** Same measure in the previous period; null or absent: no data then. */
  previous?: number | null
  /** The previous window, short form: "18 Sep – 17 Oct". */
  comparisonLabel: string
  /**
   * Number of tests behind the value (rates, turnaround). n = 0 suppresses the
   * value; 0 < n < 30 adds a low-confidence note. Leave out for plain counts.
   */
  n?: number
  /**
   * n in the previous period. For rates and turnaround, the change is shown
   * only when both periods have at least 30 (S2.8a UI review); with fewer it
   * says "Too few results to compare." Counts always show their change.
   * Leave out to compare regardless (as before).
   */
  previousN?: number
  /** What n counts, plural: "tests" (default), "results". */
  nNoun?: string
  /**
   * Headline when n = 0, if "No <nNoun>" is not exact enough: turnaround with
   * no released results is "No results released".
   */
  emptyText?: string
  /**
   * The 95% interval of a rate (proportions 0–1), shown under the value when
   * the dashboard asks for it (`ci`). Ignored for counts and hours.
   */
  interval?: { lower: number; upper: number } | null
  /**
   * Say "Choose another time range." under an empty value (default). False
   * where the page already says it once for every tile (the hub, S2.10b).
   */
  hint?: boolean
  /**
   * Said instead of the change line when there is no fair comparison: the
   * data starts inside this period or its comparison window (S2.16), "Data
   * starts 1 Nov 2026."
   */
  changeText?: string
  className?: string
}

/**
 * A KPI tile (ui-standards "KPI"): label, a 32px tabular value with its unit,
 * the change vs the previous period in words, and a low-confidence note. A
 * card (1px border, no shadow) because it groups a value with its comparison.
 */
export function Kpi({
  label,
  value,
  kind,
  unit,
  previous,
  comparisonLabel,
  n,
  previousN,
  nNoun = 'tests',
  emptyText,
  interval,
  hint = true,
  changeText,
  className,
}: KpiProps) {
  const labelId = useId()
  // A count of 0 with no count before (0 or none) is nothing to show, not "0, no change"
  // (S2.8a UI review): the tile says so, like the tiles beside it.
  const noCount = kind === 'count' && value === 0 && !previous
  const suppressed = n === 0 || value == null || noCount
  const note = suppressed ? null : lowConfidenceNote(n, nNoun)

  return (
    <div
      role="group"
      aria-labelledby={labelId}
      data-slot="kpi"
      className={cn('flex flex-col gap-1', KPI_TILE_FRAME, className)}
    >
      {/* Two label lines reserved, so values line up across a row of tiles. */}
      <p id={labelId} className="min-h-10 text-sm font-semibold text-text">
        {label}
      </p>
      {suppressed || value == null ? (
        <>
          {/* Body size: a sentence, not a value (S2.8a UI review), so it never wraps like one. */}
          <p className="text-base text-muted">
            {n === 0 || noCount ? (emptyText ?? `No ${nNoun}`) : 'No data'}
          </p>
          {previous == null || noCount ? (
            hint ? (
              <p className="text-sm text-muted">Choose another time range.</p>
            ) : null
          ) : (
            <p className="text-sm text-muted">
              {formatKpiValue(kind, previous)}
              {unit && kind !== 'rate' ? ` ${unit}` : ''} {periodPreposition(comparisonLabel)}{' '}
              <DateRange label={comparisonLabel} />
            </p>
          )}
        </>
      ) : (
        <>
          <p className={KPI_VALUE}>
            {formatKpiValue(kind, value)}
            {unit && kind !== 'rate' ? (
              <span className="text-base font-normal text-muted"> {unit}</span>
            ) : null}
          </p>
          {kind === 'rate' && interval ? (
            <p className="text-sm text-muted">{intervalText(interval.lower, interval.upper)}</p>
          ) : null}
          <p className="text-sm text-muted">
            {changeText ? (
              changeText
            ) : previous != null && !comparable(kind, n, previousN) ? (
              TOO_FEW_TO_COMPARE
            ) : (
              <WithUnbrokenRange
                text={describeChange(kind, value, previous, comparisonLabel)}
                range={comparisonLabel}
              />
            )}
          </p>
          {note ? <p className="text-sm text-warning">{note}</p> : null}
        </>
      )}
    </div>
  )
}

/**
 * A rate or a turnaround is compared only when both periods rest on at least
 * 30 results: a change between two small samples is mostly noise. Counts are
 * always compared. Without `previousN` the caller has not asked for the check.
 */
function comparable(kind: KpiKind, n: number | undefined, previousN: number | undefined): boolean {
  if (kind === 'count' || previousN === undefined) return true
  return (n ?? 0) >= LOW_CONFIDENCE_N && previousN >= LOW_CONFIDENCE_N
}

/** A date range that never wraps across lines ("18 Sep – 17 Oct"). */
function DateRange({ label }: { label: string }) {
  return <span className="whitespace-nowrap">{label}</span>
}

/** The change text with its comparison range kept on one line. */
function WithUnbrokenRange({ text, range }: { text: string; range: string }) {
  const at = text.indexOf(range)
  if (at === -1) return <>{text}</>
  return (
    <>
      {text.slice(0, at)}
      <DateRange label={range} />
      {text.slice(at + range.length)}
    </>
  )
}
