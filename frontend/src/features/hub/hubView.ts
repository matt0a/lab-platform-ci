import type { AmrPhenotypeShare } from '@/api/amr'
import type { DashboardKpi, MetricResult } from '@/api/dashboard'
import type { Hub, HubDepartment, HubQcSection, HubQcViolation } from '@/api/hub'
import {
  amrKpiTiles,
  type AmrCountTile,
  type AmrPhenotypeTile,
  type AmrRateTile,
  type AmrTile,
} from '@/features/amr/amrView'
import type { QcKpiState } from '@/features/dashboard/QcKpi'
import { kpiTile, type FigureTile } from '@/features/dashboard/dashboardView'
import { formatDateTime, formatNumber } from '@/lib/format'

/*
 * Turns one department of the hub answer (plan S2.10a) into what its panel
 * shows (S2.10b). The figure tiles go through the dashboard's own KPI
 * mapping, so the hub words a figure exactly as the department dashboard
 * does for the same period.
 */

/** The labels the department dashboards use for the same figures. */
export const VOLUME_LABEL = 'Tests completed'
export const TURNAROUND_LABEL = 'Median turnaround time'
export const QC_LABEL = 'QC status'

/** A hub figure as a compared dashboard KPI (the hub compares every figure with the previous period). */
function asKpi(label: string, result: MetricResult, ci = false): DashboardKpi {
  return {
    metric: result.metric,
    label,
    test: result.test,
    compare: true,
    ci,
    specimen: null,
    result,
    qc: null,
    amr: null,
  }
}

function figure(kpi: DashboardKpi): FigureTile[] {
  const tile = kpiTile(kpi)
  return tile?.type === 'figure' ? [tile] : []
}

/**
 * The figure tiles of a department's panel, in a fixed order so the panels
 * line up: tests completed, median turnaround, then the positivity where the
 * department has one configured (with its 95% interval, as on its dashboard).
 */
export function hubFigureTiles(department: HubDepartment): FigureTile[] {
  // An AMR panel (S3b.10) has no results figures: volume and turnaround are null.
  return [
    ...(department.volume ? figure(asKpi(VOLUME_LABEL, department.volume)) : []),
    ...(department.turnaroundMedian
      ? figure(asKpi(TURNAROUND_LABEL, department.turnaroundMedian))
      : []),
    ...(department.positivity
      ? figure(asKpi(department.positivity.label, department.positivity.result, true))
      : []),
  ]
}

/**
 * The hub's QC state: the QC tile's states, plus "not configured" for a
 * department that configures no QC (S3b.10), which shows no QC tile at all.
 */
export type HubQcState = QcKpiState | 'not-configured'

/**
 * The QC tile's state (S2.5, S2.10a): "not configured" for a department
 * without QC (S3b.10, decided first: never "being prepared"); the run counts
 * when READY; "not permitted" without QC_READ; otherwise "being prepared",
 * never a count or a pass.
 */
export function hubQcState(qc: HubQcSection): HubQcState {
  if (qc.state === 'NOT_CONFIGURED') return 'not-configured'
  if (qc.state === 'NOT_PERMITTED') return 'not-permitted'
  if (!qc.available || qc.state !== 'READY' || !qc.runs) return 'preparing'
  // The hub's open rejected runs are the runs whose review is still open.
  return { ...qc.runs, reviewOpen: qc.openRejectedRuns ?? qc.runs.reviewOpen }
}

const RULE_NAMES: Readonly<Record<HubQcViolation['rules'][number], string>> = {
  '1-2s': '1-2s',
  '1-3s': '1-3s',
  '2-2s': '2-2s',
  'R-4s': 'R-4s',
  '4-1s': '4-1s',
  '10x': '10x',
  KIT_CONTROL_MISMATCH: 'kit control mismatch',
  KIT_LIMIT: 'outside kit limit',
}

/** "1-3s", "1-3s and 2-2s", "1-2s, 1-3s and 2-2s". */
function ruleList(rules: HubQcViolation['rules']): string {
  const names = rules.map((rule) => RULE_NAMES[rule])
  if (names.length <= 1) return names.join('')
  return `${names.slice(0, -1).join(', ')} and ${names[names.length - 1]}`
}

/**
 * A control name inside a sentence: "Positive control" becomes "positive
 * control"; a name starting with an acronym ("HIV …", "IgM …") is kept.
 */
function inSentence(name: string): string {
  return /^[A-Z][a-z]/.test(name) && !/^[A-Z][a-z]*[A-Z]/.test(name.split(' ')[0] ?? '')
    ? `${name.charAt(0).toLowerCase()}${name.slice(1)}`
    : name
}

export interface ViolationNote {
  /** "Last violation", or "Latest warning (not a rejection)" under a Reject badge. */
  lead: string
  /** "1-3s and 2-2s on Glucose (level 2)". */
  what: string
  /** "17 Nov 2026, 09:12", kept on one line by the page. */
  when: string
}

/**
 * The latest flagged QC reading, in parts so the page keeps the date and
 * time on one line. Under a Reject badge (some run of the period was
 * rejected) a warning-only reading is named as such, so it is never read
 * as the latest problem being minor (S2.10b UI review): "Latest warning (not
 * a rejection): 1-2s on Creatinine (level 1)". Otherwise "Last violation:",
 * with "warning" after a warning-only rule ("1-2s warning on …").
 */
export function violationNote(violation: HubQcViolation, underRejectBadge: boolean): ViolationNote {
  const control =
    violation.control != null
      ? inSentence(violation.control)
      : violation.level != null
        ? `level ${violation.level}`
        : null
  const rules = ruleList(violation.rules)
  const on = `on ${violation.testName}${control ? ` (${control})` : ''}`
  const when = formatDateTime(violation.measuredAt)
  if (underRejectBadge && !violation.reject) {
    return { lead: 'Latest warning (not a rejection)', what: `${rules} ${on}`, when }
  }
  return {
    lead: 'Last violation',
    what: `${violation.reject ? rules : `${rules} warning`} ${on}`,
    when,
  }
}

/** True when a results panel has nothing for the period (its QC included, where configured). */
function resultsPanelIsEmpty(department: HubDepartment): boolean {
  // A department without QC (NOT_CONFIGURED, S3b.10) has no QC runs to wait for.
  const qcEmpty =
    department.qc.state === 'NOT_CONFIGURED' ||
    (department.qc.state === 'READY' && department.qc.runs?.runs === 0)
  return (
    (department.volume?.value.count ?? 0) === 0 &&
    (department.turnaroundMedian?.value.duration?.n ?? 0) === 0 &&
    (department.positivity?.result.value.rate?.denominator ?? 0) === 0 &&
    qcEmpty
  )
}

/** The cultures of an AMR panel's period (`amr.cultures`), rejected samples included. */
function amrCultureCount(department: HubDepartment): number {
  const cultures = (department.amrKpis ?? []).find((kpi) => kpi.amr?.metric === 'amr.cultures')
  return cultures?.amr?.value.count ?? 0
}

/**
 * True when no department has anything to show for the period: no tests, no
 * released results, no eligible results for its positivity and no QC runs
 * (S2.10b UI review); for the Microbiology panel, no cultures (S3b.10: an
 * isolate exists only on a culture of the period, so no cultures means no
 * isolates and no rates). The page then says so once instead of on every
 * tile. QC sections that are being prepared or not readable are not known to
 * be empty, so the hub is not called empty then; a department that
 * configures no QC is not waited for.
 */
export function hubIsEmpty(hub: Hub): boolean {
  return (
    hub.departments.length > 0 &&
    hub.departments.every((department) =>
      department.kind === 'AMR'
        ? amrCultureCount(department) === 0
        : resultsPanelIsEmpty(department),
    )
  )
}

/*
 * The Microbiology panel (plan S3b.10, layout D80): the AMR KPI row of its
 * dashboard for every facility, as the API gives it in `amrKpis`. The culture
 * tiles are the dashboard's own (`amrKpiTiles`), so they read exactly as on
 * `/d/micro`; priority resistance is one compact tile of three phenotype
 * columns with the hub's own short count lines, its intervals left to the
 * dashboard. Only the API's figures: a share appears only when the API gives
 * one, never one worked out here (D64, D65). No antibiotic is named, ranked
 * or recommended (D51).
 */

/** The culture tiles in the row's order, before the resistance tile. */
const CULTURE_METRICS = ['amr.cultures', 'amr.positivity', 'amr.contamination'] as const

/**
 * The all-specimens positivity KPI ("Cultures positive", plan S3b.15): on `/d/micro` only. The
 * hub's panel carries it (it equals the dashboard's KPIs) but leaves it out, so the hub keeps its
 * three culture tiles and the resistance tile in one row (D80).
 */
function isAllSpecimensPositivity(kpi: DashboardKpi): boolean {
  return kpi.amr?.metric === 'amr.positivity' && (kpi.amr.specimen ?? kpi.specimen ?? null) == null
}

/** One phenotype column of the resistance tile: the dashboard's tile, plus the hub's count lines. */
export interface HubPhenotype extends AmrPhenotypeTile {
  /**
   * The hub's two short count lines (D80): "412 of 1,503 screened
   * isolates." and "37 not screened."; null with no isolates at all.
   */
  countLines: readonly [string, string] | null
}

/** The priority-resistance tile: the KPI's own label and its three phenotypes. */
export interface HubResistance {
  /** The KPI's label from the API: "Priority resistance, share of screened isolates". */
  label: string
  /** ESBL, CRE and MRSA, in that order. */
  phenotypes: HubPhenotype[]
}

export interface HubAmrTiles {
  /** Cultures received, blood cultures positive, blood cultures possibly contaminated. */
  cultures: (AmrCountTile | AmrRateTile)[]
  /** Null when the panel has no priority-resistance KPI. */
  resistance: HubResistance | null
}

const isCultureTile = (tile: AmrTile): tile is AmrCountTile | AmrRateTile =>
  tile.type !== 'phenotype'
const isPhenotypeTile = (tile: AmrTile): tile is AmrPhenotypeTile => tile.type === 'phenotype'

/**
 * A phenotype's count lines on the hub (D80), from the API's counts. The
 * column's label already names the phenotype, so the lines do not: "412 of
 * 1,503 screened isolates." (singular for one screened isolate, the rule of
 * `counted()` on the dashboard), or "No screened isolates." when there are
 * only unscreened ones; then "37 not screened.", shown whenever there are
 * isolates, "0 not screened." included. Null with no isolates at all.
 */
export function phenotypeCountLines(
  entry: Pick<AmrPhenotypeShare, 'resistant' | 'screened' | 'notScreened'>,
): readonly [string, string] | null {
  if (entry.screened === 0 && entry.notScreened === 0) return null
  const noun = entry.screened === 1 ? 'isolate' : 'isolates'
  const screened =
    entry.screened === 0
      ? 'No screened isolates.'
      : `${formatNumber(entry.resistant)} of ${formatNumber(entry.screened)} screened ${noun}.`
  return [screened, `${formatNumber(entry.notScreened)} not screened.`]
}

/**
 * The Microbiology panel's tiles, from the dashboard's own tile mapping.
 * `hints` false (the whole hub is empty and the page says "Choose another
 * time range." once): no tile repeats it (`advice: null`).
 */
export function hubAmrTiles(department: HubDepartment, hints: boolean): HubAmrTiles {
  const kpis = department.amrKpis ?? []
  const quiet = <T extends AmrTile>(tile: T): T => (hints ? tile : { ...tile, advice: null })
  const cultures = CULTURE_METRICS.flatMap((metric) =>
    kpis
      .filter((kpi) => kpi.amr?.metric === metric && !isAllSpecimensPositivity(kpi))
      .flatMap(amrKpiTiles),
  )
    .filter(isCultureTile)
    .map(quiet)
  const resistanceKpi = kpis.find((kpi) => kpi.amr?.metric === 'amr.priority_resistance')
  const shares = resistanceKpi?.amr?.value.phenotypes ?? []
  return {
    cultures,
    resistance: resistanceKpi
      ? {
          label: resistanceKpi.label,
          phenotypes: amrKpiTiles(resistanceKpi)
            .filter(isPhenotypeTile)
            .map((tile): HubPhenotype => {
              const entry = shares.find((share) => share.phenotype === tile.phenotype)
              return {
                ...quiet(tile),
                countLines: entry && !tile.noIsolates ? phenotypeCountLines(entry) : null,
              }
            }),
        }
      : null,
  }
}

/**
 * The organism group each priority phenotype is counted among, for the
 * resistance tile's labels: "ESBL among Enterobacterales", the group in
 * italics. Pinned to the dashboard's `PHENOTYPE_LABELS` by a test.
 */
export const PHENOTYPE_GROUPS: Readonly<Record<AmrPhenotypeShare['phenotype'], string>> = {
  ESBL: 'Enterobacterales',
  CRE: 'Enterobacterales',
  MRSA: 'Staphylococcus aureus',
}

/** Said under the resistance tile's phenotypes when one with isolates has no share. */
export const SHARE_FROM_30 = 'A share is shown from 30 screened isolates.'

/**
 * The resistance tile's footnote: only when some phenotype has isolates but
 * no share (too few screened). With no isolates at all, "No isolates" says it.
 */
export function resistanceFootnote(phenotypes: readonly AmrPhenotypeTile[]): string | null {
  return phenotypes.some((tile) => !tile.noIsolates && tile.share == null) ? SHARE_FROM_30 : null
}
