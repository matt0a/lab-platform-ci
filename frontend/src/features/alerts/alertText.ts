import type { Me } from '@/api/auth'
import type { Notification } from '@/api/notifications'
import type { QcLot } from '@/api/qc'
import { AMR_DEPARTMENT } from '@/features/amr/amrSearch'
import { unknownControlType } from '@/features/qc/qcDisplay'
import { formatDateTime } from '@/lib/format'

/*
 * Words for an alert, built from its typed subject (plan S3.3): the test,
 * the rule and, for a QC run, the run's time in Guyana time. Nothing here
 * can carry a patient identifier: the API sends none.
 */

/** The test's name, if the alert names one. */
export function testName(alert: Notification): string | undefined {
  return alert.subject.test?.name
}

/** The Test column: "Glucose (level 2)" or "Dengue NS1 (negative control)" when the control is named, else "Glucose". */
export function testLabel(alert: Notification, control: string | undefined): string | undefined {
  const name = testName(alert)
  if (!name) return undefined
  return control ? `${name} (${control})` : name
}

const NO_BREAK_SPACE = String.fromCharCode(0xa0)

/** Rules that compare the levels of one run, or may (2-2s within a run): no single level to name. */
const ACROSS_LEVELS = new Set(['R-4s', '2-2s'])

/**
 * Which control an alert is about, from its lot (the department's QC lots):
 * "level 1" for a numeric control, "negative control" for a kit control (as
 * the hub names it), "antigen positive control" for a limit control (by its
 * name, S3.13 U4b1b). Nothing for R-4s, which is about two levels of one run,
 * nor for 2-2s, which may be (S3.4 UI review: never suggest only one level
 * failed); nothing while the lot is unknown.
 */
export function controlLabel(alert: Notification, lot: QcLot | undefined): string | undefined {
  if (!lot) return undefined
  switch (lot.controlType) {
    case 'numeric':
      // "level 1" is never split over two lines.
      return lot.level == null || ACROSS_LEVELS.has(alert.ruleCode)
        ? undefined
        : `level${NO_BREAK_SPACE}${lot.level}`
    case 'limit':
    case 'categorical':
      return controlNameInSentence(lot)
    default:
      return unknownControlType(lot.controlType)
  }
}

/** A kit or limit control's name in mid-sentence, as configured. */
function controlNameInSentence(lot: QcLot): string | undefined {
  const name = lot.controlName?.trim()
  if (!name) return undefined
  // A common noun in mid-sentence: "Negative control" becomes "negative control"; "NS1 control" stays.
  return /^[A-Z][a-z]/.test(name) ? name[0]!.toLowerCase() + name.slice(1) : name
}

/**
 * What the alert is about: "Glucose QC run of 21 Nov 2026, 10:57"; for a
 * result alert, the result with its finding and when the alert was raised
 * (Guyana time, to the minute; S3b.11 UI review): "Culture result with CRE
 * raised 22 Nov 2026, 16:13". Alerts raised in different minutes have
 * different names; within a minute the row tells them apart.
 */
export function subjectName(alert: Notification): string {
  const test = testName(alert)
  const { subject } = alert
  if (subject.type === 'QC_RUN') {
    const run = test ? `${test} QC run` : 'QC run'
    return subject.runAt ? `${run} of ${formatDateTime(subject.runAt)}` : run
  }
  const result = test ? `${test} result` : 'Result'
  return `${result} with ${ruleLabel(alert.ruleCode)} raised ${formatDateTime(alert.createdAt)}`
}

/**
 * The alert in a few words, for control names and notices: "Glucose QC run
 * of 21 Nov 2026, 10:57, rule 1-3s". A result alert's finding (CRE) is not a
 * rule, and its subject name already says it: "Culture result with CRE
 * raised 22 Nov 2026, 16:13".
 */
export function alertName(alert: Notification): string {
  if (alert.subject.type !== 'QC_RUN') return subjectName(alert)
  return `${subjectName(alert)}, rule ${ruleLabel(alert.ruleCode)}`
}

/*
 * The reject rules (lab-qc-statistics skill, "Westgard rules"; 1-2s is a
 * warning and raises no alert, D52), in the order the charts list them, with
 * one plain line each for readers who do not use Westgard codes every day.
 * "SD" is the control lot's target standard deviation; "the mean" its target mean.
 */
const RULES: ReadonlyArray<{ code: string; label?: string; meaning: string }> = [
  { code: '1-3s', meaning: 'One reading more than 3 SD from the mean.' },
  {
    code: '2-2s',
    meaning:
      'Two readings beyond the same 2 SD limit: two in a row of the same control lot and level across runs, or two levels in one run.',
  },
  { code: 'R-4s', meaning: 'In one run, one level above +2 SD and another below −2 SD.' },
  {
    code: '4-1s',
    meaning:
      'Four readings in a row of the same control lot and level across runs, beyond the same 1 SD limit.',
  },
  {
    code: '10x',
    meaning:
      'Ten readings in a row of the same control lot and level across runs, on the same side of the mean.',
  },
  {
    code: 'KIT_CONTROL_MISMATCH',
    label: 'Kit control mismatch',
    meaning: 'A kit control did not give its expected result.',
  },
  {
    code: 'KIT_LIMIT',
    label: 'Outside kit limit',
    meaning: "A control's optical density was outside the kit's limit, so the run is not valid.",
  },
  { code: '1-2s', meaning: 'One reading more than 2 SD from the mean (a warning only).' },
  /*
   * A result alert (plan S3b.11), after the QC rules. The phenotype is written
   * as the culture form labels it, so the words match what was ticked; no
   * antibiotic choice, ranking or advice (D51, D71, D73).
   */
  {
    code: 'CRE',
    meaning:
      'An isolate in this culture was recorded with CRE (carbapenemase or carbapenem resistance).',
  },
]
const BY_CODE = new Map(RULES.map((rule, index) => [rule.code, { ...rule, index }]))

/** A rule as shown: its code, or words where the code says little ("Kit control mismatch", "Outside kit limit"). */
export function ruleLabel(code: string): string {
  return BY_CODE.get(code)?.label ?? code
}

/** One plain line about a rule, or undefined for a code this page does not know. */
export function ruleMeaning(code: string): string | undefined {
  return BY_CODE.get(code)?.meaning
}

const rank = (code: string) => BY_CODE.get(code)?.index ?? RULES.length

/** The distinct rule codes, in the charts' order (unknown codes last, by code). */
export function sortedRuleCodes(codes: Iterable<string>): string[] {
  return [...new Set(codes)].sort((a, b) => rank(a) - rank(b) || a.localeCompare(b))
}

/**
 * The department whose cultures raise CRE alerts (S3b.11): Microbiology, the
 * one department with isolates. The AMR dashboard's own constant, so the code
 * is written once.
 */
const CRE_DEPARTMENT = AMR_DEPARTMENT

/** What can raise an alert for a user: QC runs (departments other than Microbiology), CRE cultures (Microbiology). */
export interface AlertSources {
  qc: boolean
  /** Microbiology's name as `/me` gives it, when the user receives its alerts. */
  cre?: string
}

/** From the departments where the user holds ALERT_READ (`/me`). */
export function alertSourcesFor(me: Pick<Me, 'departments'>): AlertSources {
  const receiving = me.departments.filter((department) =>
    department.permissions.includes('ALERT_READ'),
  )
  const micro = receiving.find((department) => department.code === CRE_DEPARTMENT)
  return {
    qc: receiving.some((department) => department.code !== CRE_DEPARTMENT),
    cre: micro?.name,
  }
}

const QC_SOURCE = 'a QC run in one of your departments is rejected'
const creSource = (department: string) => `a culture with CRE is saved in ${department}`

/**
 * The empty list's sentence (S3b.11): what can raise an alert for this user.
 * QC only keeps the S3.4 sentence; Microbiology only names cultures with CRE;
 * both name both.
 */
export function whatRaisesAlerts(sources: AlertSources): string {
  if (sources.cre && !sources.qc) return `An alert appears here when ${creSource(sources.cre)}.`
  if (sources.cre) {
    return `An alert appears here when ${QC_SOURCE}, or when ${creSource(sources.cre)}.`
  }
  return `An alert appears here when ${QC_SOURCE}.`
}

const ACKNOWLEDGE_HINT = 'Acknowledge an alert once you have looked at it.'

/** The page's one-line description: which alerts the user gets, and what to do with them. */
export function alertsDescription(sources: AlertSources): string {
  if (sources.cre && !sources.qc) {
    return `Cultures with CRE saved in ${sources.cre}. ${ACKNOWLEDGE_HINT}`
  }
  if (sources.cre) {
    return `Rejected QC runs in your departments and cultures with CRE saved in ${sources.cre}. ${ACKNOWLEDGE_HINT}`
  }
  return `Rejected QC runs in your departments. ${ACKNOWLEDGE_HINT}`
}

/*
 * A QC alert breaks a rule; a CRE alert reports a finding (S3b.11 UI review).
 * The table's column and the help under it are named for what the reader can
 * get: rules (QC only, the S3.4 words), findings (Microbiology only), or both.
 */

/** The heading of the table's rule column. */
export function ruleColumnHeading(sources: AlertSources): string {
  if (sources.cre && !sources.qc) return 'Finding'
  return sources.cre ? 'Rule or finding' : 'Rule'
}

/** The heading of the help under the table. */
export function meaningsHeading(sources: AlertSources): string {
  if (sources.cre && !sources.qc) return 'What the findings mean'
  return sources.cre ? 'What the rules and findings mean' : 'What the rules mean'
}

/** QC run alerts before result alerts (a CRE culture) raised at the same moment. */
const SUBJECT_ORDER: Readonly<Record<string, number>> = { QC_RUN: 0, RESULT: 1 }
const subjectRank = (alert: Notification) => SUBJECT_ORDER[alert.subject.type] ?? 2

/** A run time in ms, or undefined when the alert has none (a result alert) or it cannot be read. */
function runTime(alert: Notification): number | undefined {
  const time = Date.parse(alert.subject.runAt ?? '')
  return Number.isFinite(time) ? time : undefined
}

/**
 * The list's order: newest first, as the API answers. Alerts raised at the
 * same moment: QC run alerts before result alerts (S3b.11, code review), then
 * a known run time before an unknown one, the newest run first, then by rule
 * in the charts' order (1-3s, 2-2s, R-4s, 4-1s, 10x; CRE after every QC rule;
 * unknown codes last, by code). Each step compares one key, so the order is
 * the same whatever order the alerts arrive in.
 */
export function compareAlerts(a: Notification, b: Notification): number {
  const byRaised = Date.parse(b.createdAt) - Date.parse(a.createdAt)
  if (byRaised !== 0) return byRaised
  const bySubject = subjectRank(a) - subjectRank(b)
  if (bySubject !== 0) return bySubject
  const [runA, runB] = [runTime(a), runTime(b)]
  if (runA === undefined || runB === undefined) {
    if (runA !== runB) return runA === undefined ? 1 : -1
  } else if (runA !== runB) {
    return runB - runA
  }
  return rank(a.ruleCode) - rank(b.ruleCode) || a.ruleCode.localeCompare(b.ruleCode)
}
