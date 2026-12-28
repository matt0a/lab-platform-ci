import type { QcReading, QcReviewState, QcRun, QcRunStatus } from '@/api/qc'
import { classifyRules } from '@/components/charts/leveyJenningsChart'

/*
 * How QC runs, readings and reviews are put into words (plan S2.9a). Status
 * is always text; colour only reinforces it (ui-standards "Status badges").
 */

type BadgeVariant = 'success' | 'warning' | 'error' | 'neutral'

export const RUN_STATUS_LABELS: Readonly<Record<QcRunStatus, string>> = {
  ACCEPTED: 'Accepted',
  WARNING: 'Warning',
  REJECTED: 'Rejected',
}

export const RUN_STATUS_VARIANTS: Readonly<Record<QcRunStatus, BadgeVariant>> = {
  ACCEPTED: 'success',
  WARNING: 'warning',
  REJECTED: 'error',
}

/** NONE needs no review: plain text, no badge. */
export const REVIEW_LABELS: Readonly<Record<QcReviewState, string>> = {
  OPEN: 'Open',
  CLOSED: 'Closed',
  NONE: 'Not needed',
}

export const REVIEW_VARIANTS: Readonly<Record<'OPEN' | 'CLOSED', BadgeVariant>> = {
  OPEN: 'error',
  CLOSED: 'neutral',
}

/** The API's rule codes in words where the code alone says little. */
const RULE_WORDS: Readonly<Record<string, string>> = {
  KIT_CONTROL_MISMATCH: 'kit control mismatch',
  KIT_LIMIT: 'outside kit limit',
}

/**
 * A reading's rules, reject rules first (as the chart labels them), with
 * the kit-control mismatch and the kit limit in words: "1-3s, 1-2s",
 * "outside kit limit".
 */
export function rulesText(rules: readonly string[]): string {
  const { label } = classifyRules(rules)
  return label
    .split(', ')
    .filter(Boolean)
    .map((rule) => RULE_WORDS[rule] ?? rule)
    .join(', ')
}

/**
 * A test's name in the middle of a sentence (S2.9b UI review): a common noun
 * in lower case ("glucose", "white blood cells"); a name with an acronym or
 * another capital as configured ("Dengue NS1 antigen", "HIV screen",
 * "Syphilis RPR", "WBC"). The one helper for test names in QC sentences.
 */
export function testNameInSentence(name: string): string {
  if (/[A-Z]/.test(name.slice(1))) return name
  return name.charAt(0).toLowerCase() + name.slice(1)
}

/**
 * "Level 1" for a numeric control; the control's name for a limit control
 * ("Antigen positive control", S3.13 U4b1b) and a kit control.
 */
export function readingName(
  reading: Pick<QcReading, 'controlType' | 'level' | 'controlName'>,
): string {
  switch (reading.controlType) {
    case 'numeric':
      return reading.level != null ? `Level ${reading.level}` : (reading.controlName ?? 'Control')
    case 'limit':
      return reading.controlName ?? (reading.level != null ? `Level ${reading.level}` : 'Control')
    case 'categorical':
      return reading.controlName ?? 'Control'
    default:
      return unknownControlType(reading.controlType)
  }
}

/**
 * The chart a control of this type opens, in words: a numeric level's
 * "Levey-Jennings chart", a limit control's "control chart" (its kit limit
 * chart, S3.13 U4b2); none for a kit control.
 */
export function chartName(controlType: QcReading['controlType']): string | null {
  switch (controlType) {
    case 'numeric':
      return 'Levey-Jennings chart'
    case 'limit':
      return 'control chart'
    case 'categorical':
      return null
    default:
      return unknownControlType(controlType)
  }
}

/**
 * The runs table's caption: which links open a chart, by what the page's
 * runs hold (S3.13 U4b browser review). Limit controls alone: "Select a
 * control …"; with numeric levels too: "Select a level or control …";
 * otherwise a department with numeric tests keeps the Levey-Jennings line.
 */
export function runsCaption(
  departmentName: string,
  runs: readonly Pick<QcRun, 'readings'>[],
  numericTests: boolean,
): string {
  const lead = `QC runs in ${departmentName}, newest first.`
  const readings = runs.flatMap((run) => run.readings)
  const limits = readings.some((reading) => reading.controlType === 'limit')
  const levels = readings.some((reading) => reading.controlType === 'numeric')
  if (limits) {
    return levels
      ? `${lead} Select a level or control to open its chart.`
      : `${lead} Select a control to open its chart.`
  }
  return numericTests ? `${lead} Select a level to open its Levey-Jennings chart.` : lead
}

/** Whether a control of this type has a chart page to link to (`chartName`). */
export function hasChart(controlType: QcReading['controlType']): boolean {
  return chartName(controlType) !== null
}

/** The `never` check of an exhaustive switch over control types (plan S3.13, row 23). */
export function unknownControlType(type: never): never {
  throw new Error(`Unknown control type ${String(type)}`)
}
