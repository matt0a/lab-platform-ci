import type { Me } from '@/api/auth'
import type {
  CreateQcRunRequest,
  QcCorrectiveAction,
  QcLeveyJennings,
  QcLeveyJenningsPoint,
  QcLot,
  QcLotBoundary,
  QcReading,
  QcRun,
  QcRunPage,
} from '@/api/qc'
import { addCalendarDays } from '@/lib/timeRange'

import { configuredForms } from './entryBackend'
import { heartbeatResponse, jsonResponse, problem, stubFetch } from './fakeApi'
import {
  CURSOR_REFUSAL,
  decodeFakeCursor,
  invalidRequest,
  readWindow,
  refusedOffsetPage,
} from './fakeCursor'
import { FakeOperations, type FakeAnswer, type FakeKind } from './fakeOperations'

/*
 * A fake backend for the QC pages (plan S2.9a), answering like the S2.6a and
 * S2.6b endpoints: `GET /qc/runs` (filters, newest first, paged by cursor as
 * the API pages since M1.11; a page number refused with a 400, as since M1.19), `GET
 * /qc/lots` and `GET /qc/levey-jennings` (one numeric lot in a window, with
 * its limits and boundaries); only the caller's departments (else 404); 503
 * "QC results are being prepared" with Retry-After while `state` is
 * PREPARING. For S2.9b it also takes QC saves with S1.13b operation keys:
 * `POST /qc/runs` (evaluated simply: 1-3s, 1-2s and kit mismatches only),
 * `POST /qc/runs/{id}/corrective-actions` (closes an open review, 409
 * otherwise), the records they link to, and the operations endpoints; a
 * create can lose its request or answer on purpose (`network`).
 * Synthetic and deterministic: glucose in Haem/Chem and Dengue
 * IgM kit controls in Serology (S2.15), one run a day for 180 days ending on
 * 18 Nov 2026, with the planted problems of the seed in miniature:
 *
 * - a lot change on 20 Aug 2026 (lots ...-2608 → ...-2611, new targets);
 * - glucose level 1, 1-2s on 1 Aug and 2-2s on 2 Aug (closed by a
 *   corrective action);
 * - glucose level 2 shift, 21 Oct – 5 Nov: 4-1s from the 4th day, 10x
 *   from the 10th (left open);
 * - glucose level 2, 1-3s on 10 Nov, on a run reopened after an action;
 * - Dengue IgM positive control reads NEGATIVE on 9 Oct (kit control mismatch).
 *
 * With `elisa: true` (S3.13 U4b1b) it also serves Serology's HIV Ag/Ab ELISA:
 * four limit controls of lot HIVE-2611 (optical density, 3 decimals), one
 * run on each working day (10:00 Guyana time), with the seed's two planted
 * failures: the antigen positive control at 0.840 on 1 Sep 2026 (closed by a
 * corrective action) and both negative controls on 5 Oct 2026 (left open).
 * Off by default, so the Serology lists of earlier tests keep their counts.
 */

export const QC_LAST_DAY = '2026-11-18'
export const QC_DAYS = 180
export const QC_FIRST_DAY = addCalendarDays(QC_LAST_DAY, -(QC_DAYS - 1))
export const LOT_CHANGE_DAY = '2026-08-20'

const ACTION_TEXT = 'Re-ran the controls with a fresh vial; within limits (synthetic).'

const uuid = (group: string, n: number) =>
  `00000000-0000-7000-${group}-${String(n).padStart(12, '0')}`

/** Guyana midnight of a day (UTC−4), as the API's instants. */
const midnight = (day: string) => `${day}T04:00:00Z`

interface LotFixture extends QcLot {
  /** For the fake's own bookkeeping: the lot of the same level on the other side of the change. */
  previous?: string
  next?: string
}

const numericLot = (
  n: number,
  level: number,
  lotNo: string,
  mean: number,
  sd: number,
  validFrom: string,
  validTo: string | null,
): LotFixture => ({
  id: uuid('a000', n),
  department: 'haem-chem',
  test: 'glucose',
  controlType: 'numeric',
  controlName: null,
  expectedValue: null,
  level,
  lotNo,
  targetMean: mean,
  targetSd: sd,
  limitSide: null,
  limitValue: null,
  unit: null,
  displayDecimals: null,
  validFrom,
  validTo,
})

export const LOTS = {
  glucoseL1Old: numericLot(
    1,
    1,
    'GLU-L1-2608',
    4.9,
    0.15,
    midnight(QC_FIRST_DAY),
    midnight(LOT_CHANGE_DAY),
  ),
  glucoseL2Old: numericLot(
    2,
    2,
    'GLU-L2-2608',
    14.7,
    0.4,
    midnight(QC_FIRST_DAY),
    midnight(LOT_CHANGE_DAY),
  ),
  glucoseL1: numericLot(3, 1, 'GLU-L1-2611', 5.0, 0.15, midnight(LOT_CHANGE_DAY), null),
  glucoseL2: numericLot(4, 2, 'GLU-L2-2611', 15.0, 0.4, midnight(LOT_CHANGE_DAY), null),
  denguePositive: {
    id: uuid('a000', 5),
    department: 'serology',
    test: 'dengue_igm',
    controlType: 'categorical',
    controlName: 'Positive control',
    expectedValue: 'POSITIVE',
    level: null,
    lotNo: 'IGM-POS-2605',
    targetMean: null,
    targetSd: null,
    limitSide: null,
    limitValue: null,
    unit: null,
    displayDecimals: null,
    validFrom: midnight(QC_FIRST_DAY),
    validTo: null,
  },
  dengueNegative: {
    id: uuid('a000', 6),
    department: 'serology',
    test: 'dengue_igm',
    controlType: 'categorical',
    controlName: 'Negative control',
    expectedValue: 'NEGATIVE',
    level: null,
    lotNo: 'IGM-NEG-2605',
    targetMean: null,
    targetSd: null,
    limitSide: null,
    limitValue: null,
    unit: null,
    displayDecimals: null,
    validFrom: midnight(QC_FIRST_DAY),
    validTo: null,
  },
} satisfies Record<string, LotFixture>

LOTS.glucoseL1Old.next = LOTS.glucoseL1.id
LOTS.glucoseL2Old.next = LOTS.glucoseL2.id
LOTS.glucoseL1.previous = LOTS.glucoseL1Old.id
LOTS.glucoseL2.previous = LOTS.glucoseL2Old.id

const ALL_LOTS: LotFixture[] = Object.values(LOTS)

/** Planted readings: level → day → z and rules. */
const PLANTED: Record<number, Record<string, { z: number; rules: string[] }>> = {
  1: {
    '2026-08-01': { z: -2.3, rules: ['1-2s'] },
    '2026-08-02': { z: -2.4, rules: ['1-2s', '2-2s'] },
  },
  2: {
    ...Object.fromEntries(
      Array.from({ length: 16 }, (_, i) => [
        addCalendarDays('2026-10-21', i),
        {
          z: 1.5 + (i % 3) / 10,
          rules: i >= 9 ? ['4-1s', '10x'] : i >= 3 ? ['4-1s'] : [],
        },
      ]),
    ),
    '2026-11-10': { z: 3.4, rules: ['1-2s', '1-3s'] },
  },
}

const CLOSED_DAYS = new Set(['2026-08-02'])
const REOPENED_DAYS = new Set(['2026-11-10'])
export const KIT_FAILURE_DAY = '2026-10-09'

/** Days of the fixture, oldest first. */
const DAYS = Array.from({ length: QC_DAYS }, (_, i) => addCalendarDays(QC_FIRST_DAY, i))

/** Small deterministic noise, |z| < 1, never a rule. */
const noise = (dayIndex: number, level: number) =>
  ((((dayIndex * (level === 1 ? 37 : 53)) % 17) - 8) / 10) * (level === 1 ? 1 : 0.9)

const isReject = (rules: readonly string[]) => rules.some((rule) => rule !== '1-2s')

interface GlucoseDay {
  run: QcRun
  points: Map<string, QcLeveyJenningsPoint>
}

function correctiveAction(runId: string, department: string, test: string, day: string) {
  const action: QcCorrectiveAction = {
    id: uuid('c000', DAYS.indexOf(day)),
    action: ACTION_TEXT,
    department,
    test,
    runId,
    recordedAt: `${day}T15:00:00Z`,
  }
  return action
}

/**
 * Verdicts: `seeded` as above; `cleared` as after a re-evaluation (a backfill
 * while QC was being prepared) that cleared the reject rules of the 2 Aug and
 * 10 Nov runs: 2 Aug is then a warning (its review stays CLOSED) and 10 Nov
 * a warning too, its 1-3s gone (review back to NONE, no longer reopened).
 */
export type QcVerdicts = 'seeded' | 'cleared'

function glucoseDay(day: string, dayIndex: number, verdicts: QcVerdicts): GlucoseDay {
  const runId = uuid('b000', dayIndex)
  const measuredAt = `${day}T11:30:00Z`
  const lots =
    day < LOT_CHANGE_DAY ? [LOTS.glucoseL1Old, LOTS.glucoseL2Old] : [LOTS.glucoseL1, LOTS.glucoseL2]
  const cleared = verdicts === 'cleared' && (CLOSED_DAYS.has(day) || REOPENED_DAYS.has(day))
  const levels = lots.map((lot) => {
    const level = lot.level!
    const planted = PLANTED[level]?.[day]
    const z = planted?.z ?? noise(dayIndex, level)
    const rules = planted?.rules ?? []
    return {
      lot,
      level,
      z,
      value: Math.round((lot.targetMean! + z * lot.targetSd!) * 1000) / 1000,
      rules: cleared ? rules.filter((rule) => !isReject([rule])) : rules,
    }
  })
  const all = levels.flatMap((l) => l.rules)
  const status: QcRun['status'] = isReject(all)
    ? 'REJECTED'
    : all.length > 0
      ? 'WARNING'
      : 'ACCEPTED'
  const reopened = REOPENED_DAYS.has(day) && !cleared
  const reviewState: QcRun['reviewState'] =
    CLOSED_DAYS.has(day) && !reopened ? 'CLOSED' : status !== 'REJECTED' ? 'NONE' : 'OPEN'
  const actions =
    CLOSED_DAYS.has(day) || REOPENED_DAYS.has(day)
      ? [
          correctiveAction(
            runId,
            'haem-chem',
            'glucose',
            REOPENED_DAYS.has(day) ? addCalendarDays(day, -1) : day,
          ),
        ]
      : []
  const readings: QcReading[] = levels.map(({ lot, level, z, value, rules }) => ({
    id: uuid(`d00${level}`, dayIndex),
    lotId: lot.id,
    lotNo: lot.lotNo,
    level,
    controlType: 'numeric',
    controlName: null,
    expectedValue: null,
    measuredAt,
    valueNumeric: value,
    valueText: null,
    zScore: z,
    violations: rules,
    evaluatedAt: measuredAt,
  }))
  const points = new Map(
    levels.map(({ lot, level, z, value, rules }) => [
      lot.id,
      {
        readingId: uuid(`d00${level}`, dayIndex),
        runId,
        measuredAt,
        value,
        zScore: z,
        violations: rules,
        runStatus: status,
        reviewState,
        reopened,
        correctiveActions: actions,
      } satisfies QcLeveyJenningsPoint,
    ]),
  )
  return {
    run: {
      id: runId,
      department: 'haem-chem',
      test: 'glucose',
      runAt: measuredAt,
      status,
      reviewState,
      readings,
    },
    points,
  }
}

function dengueRun(day: string, dayIndex: number): QcRun {
  const runAt = `${day}T13:00:00Z`
  const failed = day === KIT_FAILURE_DAY
  const readings: QcReading[] = [LOTS.denguePositive, LOTS.dengueNegative].map((lot, i) => {
    const valueText = failed && i === 0 ? 'NEGATIVE' : lot.expectedValue
    return {
      id: uuid(`e00${i}`, dayIndex),
      lotId: lot.id,
      lotNo: lot.lotNo,
      level: null,
      controlType: 'categorical',
      controlName: lot.controlName,
      expectedValue: lot.expectedValue,
      measuredAt: runAt,
      valueNumeric: null,
      valueText,
      zScore: null,
      violations: valueText === lot.expectedValue ? [] : ['KIT_CONTROL_MISMATCH'],
      evaluatedAt: runAt,
    }
  })
  return {
    id: uuid('f000', dayIndex),
    department: 'serology',
    test: 'dengue_igm',
    runAt,
    status: failed ? 'REJECTED' : 'ACCEPTED',
    reviewState: failed ? 'OPEN' : 'NONE',
    readings,
  }
}

const GLUCOSE: Readonly<Record<QcVerdicts, GlucoseDay[]>> = {
  seeded: DAYS.map((day, index) => glucoseDay(day, index, 'seeded')),
  cleared: DAYS.map((day, index) => glucoseDay(day, index, 'cleared')),
}
const DENGUE = DAYS.map(dengueRun)
const byNewest = (a: QcRun, b: QcRun) =>
  Date.parse(b.runAt) - Date.parse(a.runAt) || (a.id < b.id ? 1 : -1)
const RUNS: Readonly<Record<QcVerdicts, QcRun[]>> = {
  seeded: [...GLUCOSE.seeded.map((d) => d.run), ...DENGUE].sort(byNewest),
  cleared: [...GLUCOSE.cleared.map((d) => d.run), ...DENGUE].sort(byNewest),
}

// ---- HIV Ag/Ab ELISA limit controls (S3.13 U4b1b; opt-in with `elisa: true`) ----

const limitLot = (
  n: number,
  level: number,
  controlName: string,
  limitSide: 'below' | 'above',
  limitValue: number,
): LotFixture => ({
  id: uuid('a000', n),
  department: 'serology',
  test: 'hiv_elisa',
  controlType: 'limit',
  controlName,
  expectedValue: null,
  level,
  lotNo: 'HIVE-2611',
  targetMean: null,
  targetSd: null,
  limitSide,
  limitValue,
  unit: 'OD',
  displayDecimals: 3,
  validFrom: midnight(QC_FIRST_DAY),
  validTo: null,
})

/** The kit's four controls, as configured (plan S3.13 U4). */
export const ELISA_LOTS = {
  negativeMean: limitLot(11, 1, 'Negative control mean', 'below', 0.15),
  highestNegative: limitLot(12, 2, 'Highest negative control', 'below', 0.17),
  antibodyPositive: limitLot(13, 3, 'Antibody positive control', 'above', 0.9),
  antigenPositive: limitLot(14, 4, 'Antigen positive control', 'above', 0.9),
} satisfies Record<string, LotFixture>

const ELISA_LOT_LIST: LotFixture[] = Object.values(ELISA_LOTS)

/** The planted failures: day, then level, then the value (outside its limit). */
export const ELISA_PLANTS: Readonly<Record<string, Readonly<Record<number, number>>>> = {
  '2026-09-01': { 4: 0.84 },
  '2026-10-05': { 1: 0.163, 2: 0.188 },
}
export const ELISA_CLOSED_DAY = '2026-09-01'
export const ELISA_ACTION_TEXT =
  "Repeated the plate with a fresh antigen positive control; within the kit's limits (synthetic)."

const round3 = (value: number) => Math.round(value * 1000) / 1000

/** A working day's value of each control, well inside its limit; deterministic. */
function elisaValue(level: number, dayIndex: number): number {
  const negativeMean = 0.06 + ((dayIndex * 37) % 17) / 500
  switch (level) {
    case 1:
      return round3(negativeMean)
    case 2:
      return round3(negativeMean + 0.01 + ((dayIndex * 53) % 13) / 1000)
    case 3:
      return round3(2.1 + (((dayIndex * 29) % 21) - 10) / 100)
    default:
      return round3(1.7 + (((dayIndex * 31) % 19) - 9) / 100)
  }
}

const withinLimit = (lot: LotFixture, value: number) =>
  lot.limitSide === 'below' ? value < lot.limitValue! : value > lot.limitValue!

/** Monday to Friday (a calendar day's weekday is the same in Guyana). */
const isWorkingDay = (day: string) => {
  const weekday = new Date(`${day}T12:00:00Z`).getUTCDay()
  return weekday !== 0 && weekday !== 6
}

function elisaDay(day: string, dayIndex: number): GlucoseDay {
  const runId = uuid('f100', dayIndex)
  const measuredAt = `${day}T14:00:00Z`
  const levels = ELISA_LOT_LIST.map((lot) => {
    const value = ELISA_PLANTS[day]?.[lot.level!] ?? elisaValue(lot.level!, dayIndex)
    return { lot, value, rules: withinLimit(lot, value) ? [] : ['KIT_LIMIT'] }
  })
  const rejected = levels.some((level) => level.rules.length > 0)
  const closed = day === ELISA_CLOSED_DAY
  const status: QcRun['status'] = rejected ? 'REJECTED' : 'ACCEPTED'
  const reviewState: QcRun['reviewState'] = !rejected ? 'NONE' : closed ? 'CLOSED' : 'OPEN'
  const actions = closed
    ? [{ ...correctiveAction(runId, 'serology', 'hiv_elisa', day), action: ELISA_ACTION_TEXT }]
    : []
  const readings: QcReading[] = levels.map(({ lot, value, rules }) => ({
    id: uuid(`e10${lot.level}`, dayIndex),
    lotId: lot.id,
    lotNo: lot.lotNo,
    level: lot.level,
    controlType: 'limit',
    controlName: lot.controlName,
    expectedValue: null,
    measuredAt,
    valueNumeric: value,
    valueText: null,
    zScore: null,
    violations: rules,
    evaluatedAt: measuredAt,
  }))
  const points = new Map(
    levels.map(({ lot, value, rules }) => [
      lot.id,
      {
        readingId: uuid(`e10${lot.level}`, dayIndex),
        runId,
        measuredAt,
        value,
        zScore: null,
        violations: rules,
        runStatus: status,
        reviewState,
        reopened: false,
        correctiveActions: actions,
      } satisfies QcLeveyJenningsPoint,
    ]),
  )
  return {
    run: {
      id: runId,
      department: 'serology',
      test: 'hiv_elisa',
      runAt: measuredAt,
      status,
      reviewState,
      readings,
    },
    points,
  }
}

const ELISA = DAYS.flatMap((day, index) => (isWorkingDay(day) ? [elisaDay(day, index)] : []))

/** The glucose run of a day, as the fake serves it. */
export function glucoseRun(day: string, verdicts: QcVerdicts = 'seeded'): QcRun {
  return GLUCOSE[verdicts][DAYS.indexOf(day)]!.run
}

function boundaries(lot: LotFixture): QcLotBoundary[] {
  const other = (id: string | undefined) => ALL_LOTS.find((l) => l.id === id) ?? null
  const result: QcLotBoundary[] = []
  const previous = other(lot.previous)
  result.push({
    kind: 'STARTED',
    at: lot.validFrom,
    otherLotId: previous?.id ?? null,
    otherLotNo: previous?.lotNo ?? null,
  })
  if (lot.validTo) {
    const next = other(lot.next)
    result.push({
      kind: 'ENDED',
      at: lot.validTo,
      otherLotId: next?.id ?? null,
      otherLotNo: next?.lotNo ?? null,
    })
  }
  return result
}

/** The lot as the API sends it, without the fake's bookkeeping. */
function publicLot(lot: LotFixture): QcLot {
  const copy: LotFixture = { ...lot }
  delete copy.previous
  delete copy.next
  return copy
}

/** The chart readings of a lot in a window, from the fixture's days. */
function pointsIn(
  days: readonly GlucoseDay[],
  lot: LotFixture,
  from: string | null,
  to: string | null,
): QcLeveyJenningsPoint[] {
  return days.flatMap((day) => {
    const point = day.points.get(lot.id)
    if (!point) return []
    const at = Date.parse(point.measuredAt)
    if (from && at < Date.parse(from)) return []
    if (to && at >= Date.parse(to)) return []
    return [point]
  })
}

/**
 * The chart API's answer (S2.6b, S3.13 U4a5), by control type: a numeric
 * lot with its limits; a limit lot with its kit limit, no limits and no
 * z-scores; a kit control has no chart (null: the API's 400).
 */
function chartOf(
  lot: LotFixture,
  from: string | null,
  to: string | null,
  verdicts: QcVerdicts,
): QcLeveyJennings | null {
  switch (lot.controlType) {
    case 'numeric':
      return leveyJennings(lot, from, to, verdicts)
    case 'limit':
      return {
        department: lot.department,
        test: lot.test,
        lot: publicLot(lot),
        from,
        to,
        kitLimit: { side: lot.limitSide!, value: lot.limitValue! },
        limits: null,
        points: pointsIn(ELISA, lot, from, to),
        boundaries: boundaries(lot),
      }
    case 'categorical':
      return null
    default: {
      const unknown: never = lot.controlType
      throw new Error(`Unknown control type ${String(unknown)}`)
    }
  }
}

function leveyJennings(
  lot: LotFixture,
  from: string | null,
  to: string | null,
  verdicts: QcVerdicts,
): QcLeveyJennings {
  const mean = lot.targetMean!
  const sd = lot.targetSd!
  const points = pointsIn(GLUCOSE[verdicts], lot, from, to)
  return {
    department: lot.department,
    test: lot.test,
    lot: publicLot(lot),
    from,
    to,
    kitLimit: null,
    limits: {
      mean,
      sd,
      plus1Sd: mean + sd,
      plus2Sd: mean + 2 * sd,
      plus3Sd: mean + 3 * sd,
      minus1Sd: mean - sd,
      minus2Sd: mean - 2 * sd,
      minus3Sd: mean - 3 * sd,
    },
    points,
    boundaries: boundaries(lot),
  }
}

export type QcBackendState = 'READY' | 'PREPARING'

type Answer = Response | Promise<Response>

export interface QcBackendOptions {
  me: Me
  /**
   * READY, or PREPARING: the /qc/ read answers 503 with Retry-After. Asked on
   * every request, with its path and (Levey-Jennings) lot, so one endpoint or
   * one lot can be preparing while the others answer.
   */
  state?: (request: { path: string; lot: string | null }) => QcBackendState
  /** The verdicts served, asked on every request (default `seeded`). */
  verdicts?: () => QcVerdicts
  /** Answer a request yourself (holds, errors); return undefined for the default. */
  answer?: (request: Request) => Answer | undefined
  /** Wait before answering a request normally (a held answer); undefined: answer at once. */
  hold?: (request: Request) => Promise<void> | undefined
  /** Shared operations state (S1.13b keys for QC saves, S2.9b), to continue after a "reload". */
  operations?: FakeOperations
  /** The create's own answer for a QC run (default: evaluated as below and stored). */
  runWork?: (body: CreateQcRunRequest) => FakeAnswer | undefined
  /** The create's own answer for a corrective action (default: recorded, review closed). */
  actionWork?: (runId: string, action: string) => FakeAnswer | undefined
  /** Serve Serology's HIV Ag/Ab ELISA limit controls, lots and runs too (S3.13; default off). */
  elisa?: boolean
}

/** What happens to one QC create on the network (default: delivered). */
export type QcNetworkMode = 'deliver' | 'lose-response' | 'lose-request'

/**
 * One reading judged by its lot's control type (exhaustive, S3.13 U4b1a): a
 * numeric level by its z-score; a kit control against its expected reading;
 * a limit control against its kit limit, strictly (a value on the limit is
 * outside it), with no z-score.
 */
function evaluateReading(
  lot: LotFixture,
  value: number | string,
): { z: number | null; violations: string[] } {
  switch (lot.controlType) {
    case 'numeric': {
      const z = (Number(value) - lot.targetMean!) / lot.targetSd!
      const violations = Math.abs(z) > 3 ? ['1-2s', '1-3s'] : Math.abs(z) > 2 ? ['1-2s'] : []
      return { z, violations }
    }
    case 'categorical':
      return { z: null, violations: value === lot.expectedValue ? [] : ['KIT_CONTROL_MISMATCH'] }
    case 'limit': {
      const within =
        lot.limitSide === 'below'
          ? Number(value) < lot.limitValue!
          : Number(value) > lot.limitValue!
      return { z: null, violations: within ? [] : ['KIT_LIMIT'] }
    }
    default: {
      const unknown: never = lot.controlType
      throw new Error(`Unknown control type ${String(unknown)}`)
    }
  }
}

/**
 * A QC run evaluated the simple way the fake needs (S2.9b tests): a numeric
 * reading beyond 3 SD breaks 1-3s and 1-2s, beyond 2 SD 1-2s; a kit control
 * that does not read as expected is a mismatch. No rules across runs.
 */
function evaluateRun(
  body: CreateQcRunRequest,
  id: string,
  lots: readonly LotFixture[] = ALL_LOTS,
): FakeAnswer {
  const errors: { field: string; message: string }[] = []
  const readings: QcReading[] = []
  body.readings.forEach((request, index) => {
    const lot = lots.find(
      (candidate) =>
        candidate.id === request.lotId &&
        candidate.department === body.department &&
        candidate.test === body.testCode,
    )
    if (!lot) {
      errors.push({
        field: `readings[${index}].lotId`,
        message: 'is not a control lot of this test',
      })
      return
    }
    const takesNumber = lot.controlType !== 'categorical'
    if (takesNumber !== (typeof request.value === 'number')) {
      errors.push({
        field: `readings[${index}].value`,
        message: takesNumber
          ? 'must be a number for this control'
          : 'must be a coded reading such as POSITIVE for this control',
      })
      return
    }
    const { z, violations } = evaluateReading(lot, request.value)
    const numeric = takesNumber
    readings.push({
      id: `${id.slice(0, -4)}${String(index).padStart(4, '0')}`,
      lotId: lot.id,
      lotNo: lot.lotNo,
      level: lot.level,
      controlType: lot.controlType,
      controlName: lot.controlName,
      expectedValue: lot.expectedValue,
      measuredAt: body.runAt,
      valueNumeric: numeric ? Number(request.value) : null,
      valueText: numeric ? null : String(request.value),
      zScore: z,
      violations,
      evaluatedAt: body.runAt,
    })
  })
  if (errors.length > 0) {
    return { status: 400, body: problem(400, 'Bad Request', { errors }) }
  }
  const all = readings.flatMap((reading) => reading.violations)
  const status: QcRun['status'] = isReject(all)
    ? 'REJECTED'
    : all.length > 0
      ? 'WARNING'
      : 'ACCEPTED'
  const run: QcRun = {
    id,
    department: body.department,
    test: body.testCode,
    runAt: new Date(body.runAt).toISOString(),
    status,
    reviewState: status === 'REJECTED' ? 'OPEN' : 'NONE',
    readings,
  }
  return { status: 201, body: run }
}

const preparing = () =>
  jsonResponse(
    503,
    problem(503, 'QC results are being prepared', {
      type: 'https://nphrl.moh.gov.gy/problems/qc-preparing',
    }),
    { 'Retry-After': '7' },
  )

const notFound = () => jsonResponse(404, problem(404, 'Not Found'))

const PERMISSION_FOR: Readonly<Partial<Record<FakeKind, string>>> = {
  qc_run: 'QC_ENTER',
  qc_corrective_action: 'QC_CORRECTIVE_ACTION',
}

export function stubQcBackend(options: QcBackendOptions) {
  const operations = options.operations ?? new FakeOperations()
  /** Runs entered through the API (S2.9b), listed with the fixture's. */
  const entered: QcRun[] = []
  /** Reviews changed by a corrective action (or by a test, to reopen a run), by run id. */
  const reviews = new Map<string, QcRun['reviewState']>()
  const actions: QcCorrectiveAction[] = []
  /** Every QC create that left the browser: path, key and body. */
  const creates: { path: string; key: string | null; body: unknown }[] = []
  /** Per-create network behaviour, consumed in order. */
  const network: QcNetworkMode[] = []
  /** The key of every heartbeat that left the browser, in order (M1.5c). */
  const heartbeats: string[] = []
  let sequence = 0

  const lotsServed = options.elisa ? [...ALL_LOTS, ...ELISA_LOT_LIST] : ALL_LOTS
  const runsOf = (verdicts: QcVerdicts) =>
    [...entered, ...RUNS[verdicts], ...(options.elisa ? ELISA.map((day) => day.run) : [])]
      .map((run) => {
        const review = reviews.get(run.id)
        return review ? { ...run, reviewState: review } : run
      })
      .sort(byNewest)

  const mock = stubFetch(async (request) => {
    const url = new URL(request.url)
    const path = url.pathname
    if (!request.headers.get('Authorization'))
      return jsonResponse(401, problem(401, 'Unauthorized'))
    // The order follows the API: 401, then 403 (QC_READ's gate), then the refusal of a page number.
    const refused = options.me.permissions.includes('QC_READ')
      ? refusedOffsetPage(url.searchParams)
      : null
    if (refused && path === '/api/v1/qc/runs' && request.method === 'GET') {
      return jsonResponse(400, invalidRequest([refused]))
    }
    const custom = options.answer?.(request)
    if (custom) return custom
    const held = options.hold?.(request)
    if (held) await held
    const { me } = options
    const owner = me.username
    const verdicts = options.verdicts?.() ?? 'seeded'
    const isPreparing = () =>
      options.state?.({ path, lot: url.searchParams.get('lot') }) === 'PREPARING'
    if (path === '/api/v1/me') return jsonResponse(200, me)
    const sees = (code: string) => me.departments.some((d) => d.code === code)
    const may = (code: string, permission: string) =>
      me.departments.some((d) => d.code === code && d.permissions.includes(permission))
    const readsQc = (code: string) => may(code, 'QC_READ')
    const answer = (fake: FakeAnswer) => jsonResponse(fake.status, fake.body)

    const tests = /^\/api\/v1\/departments\/([^/]+)\/tests$/.exec(path)
    if (tests) {
      const code = decodeURIComponent(tests[1]!)
      if (!sees(code)) return notFound()
      return jsonResponse(
        200,
        configuredForms(code)
          .map((form) => form.test)
          .filter((test) => !test.retired),
      )
    }

    const formSchema = /^\/api\/v1\/departments\/([^/]+)\/form-schema$/.exec(path)
    if (formSchema) {
      const code = decodeURIComponent(formSchema[1]!)
      if (!sees(code)) return notFound()
      const form = configuredForms(code).find(
        (candidate) => candidate.test.code === url.searchParams.get('test'),
      )
      return form ? jsonResponse(200, form) : notFound()
    }

    // ---- operations (S1.13b), for the QC saves of S2.9b ----
    if (path === '/api/v1/operations' && request.method === 'POST') {
      const body = (await request.clone().json()) as { kind: FakeKind; department: string }
      const permission = PERMISSION_FOR[body.kind]
      if (!permission || !may(body.department, permission)) {
        return jsonResponse(403, problem(403, 'Forbidden'))
      }
      return answer(operations.issue(owner, body.kind, body.department))
    }
    if (path === '/api/v1/operations' && request.method === 'GET') {
      // M1.6a: the recently cancelled saves of one kind (Amendment 8).
      if (url.searchParams.get('recentlyAbandoned') === 'true') {
        return answer(
          operations.recentlyAbandoned(
            owner,
            url.searchParams.get('department') ?? '',
            url.searchParams.get('kind') as FakeKind,
          ),
        )
      }
      return answer(operations.list(owner, url.searchParams.get('department') ?? ''))
    }
    const laterSaves = /^\/api\/v1\/operations\/([^/]+)\/later-saves$/.exec(path)
    if (laterSaves && request.method === 'GET') {
      return answer(operations.laterSaves(owner, decodeURIComponent(laterSaves[1]!)))
    }
    const operation = /^\/api\/v1\/operations\/([^/]+?)(\/abandon|\/ack|\/heartbeat)?$/.exec(path)
    if (operation) {
      const key = decodeURIComponent(operation[1]!)
      // M1.5c: heartbeats are recorded in their own list.
      if (operation[2] === '/heartbeat' && request.method === 'POST') {
        heartbeats.push(key)
        return heartbeatResponse(operations.heartbeat(owner, key))
      }
      if (operation[2] === '/abandon') {
        const ifInactive = url.searchParams.get('ifInactive') === 'true'
        return answer(operations.abandon(owner, key, { ifInactive }))
      }
      if (operation[2] === '/ack') return answer(operations.ack(owner, key))
      return answer(operations.get(owner, key))
    }

    if (!path.startsWith('/api/v1/qc/')) return notFound()
    const query = url.searchParams

    /** One QC create: under its key, with the planned network behaviour. */
    const create = async (kind: FakeKind, department: string, work: () => FakeAnswer) => {
      const body: unknown = await request.clone().json()
      const key = request.headers.get('Idempotency-Key')
      creates.push({ path, key, body })
      const mode = network.shift() ?? 'deliver'
      if (mode === 'lose-request') throw new TypeError('Failed to fetch')
      const result = operations.create(owner, key, kind, department, work)
      if (mode === 'lose-response') throw new TypeError('Failed to fetch')
      return answer(result)
    }

    if (path === '/api/v1/qc/runs' && request.method === 'POST') {
      const body = (await request.clone().json()) as CreateQcRunRequest
      if (!may(body.department, 'QC_ENTER')) return jsonResponse(403, problem(403, 'Forbidden'))
      return create('qc_run', body.department, () => {
        sequence += 1
        const id = `0193c000-0000-7000-8000-${String(sequence).padStart(12, '0')}`
        const fake = options.runWork?.(body) ?? evaluateRun(body, id, lotsServed)
        if (fake.status === 201) entered.push(fake.body as QcRun)
        return fake
      })
    }

    const actionOn = /^\/api\/v1\/qc\/runs\/([0-9a-f-]{36})\/corrective-actions$/.exec(path)
    if (actionOn && request.method === 'POST') {
      const run = runsOf(verdicts).find((candidate) => candidate.id === actionOn[1])
      if (!run || !sees(run.department)) return notFound()
      if (!may(run.department, 'QC_CORRECTIVE_ACTION')) {
        return jsonResponse(403, problem(403, 'Forbidden'))
      }
      const { action } = (await request.clone().json()) as { action: string }
      return create('qc_corrective_action', run.department, () => {
        const custom = options.actionWork?.(run.id, action)
        if (custom) return custom
        if (run.reviewState !== 'OPEN') {
          return {
            status: 409,
            body: problem(409, 'Review not open', {
              detail: 'Only a rejected run with an open review can be closed.',
            }),
          }
        }
        sequence += 1
        const recorded: QcCorrectiveAction = {
          id: `0193d000-0000-7000-8000-${String(sequence).padStart(12, '0')}`,
          action,
          department: run.department,
          test: run.test,
          runId: run.id,
          recordedAt: '2026-11-18T16:00:00Z',
        }
        actions.push(recorded)
        reviews.set(run.id, 'CLOSED')
        return { status: 201, body: recorded }
      })
    }

    const runById = /^\/api\/v1\/qc\/runs\/([0-9a-f-]{36})$/.exec(path)
    if (runById && request.method === 'GET') {
      const run = runsOf(verdicts).find((candidate) => candidate.id === runById[1])
      if (!run || !readsQc(run.department)) return notFound()
      if (isPreparing()) return preparing()
      return jsonResponse(200, run)
    }
    const actionById = /^\/api\/v1\/qc\/corrective-actions\/([0-9a-f-]{36})$/.exec(path)
    if (actionById && request.method === 'GET') {
      const found = actions.find((candidate) => candidate.id === actionById[1])
      if (!found || !readsQc(found.department)) return notFound()
      return jsonResponse(200, found)
    }

    if (path === '/api/v1/qc/runs' || path === '/api/v1/qc/lots') {
      const code = query.get('department') ?? ''
      if (!sees(code)) return notFound()
      if (!readsQc(code)) return jsonResponse(403, problem(403, 'Forbidden'))
      if (isPreparing()) return preparing()
      const test = query.get('test')
      if (path === '/api/v1/qc/lots') {
        return jsonResponse(
          200,
          lotsServed
            .filter((lot) => lot.department === code && (!test || lot.test === test))
            .map(publicLot),
        )
      }
      const status = query.get('status')
      const review = query.get('review')
      const size = Number(query.get('size') ?? 50)
      // As `QcRunListQuery`: a blank cursor is none; no cursor is the first page.
      const cursorText = query.get('cursor')?.trim() ? query.get('cursor') : null
      const cursor = cursorText === null ? null : decodeFakeCursor(cursorText)
      if (cursorText !== null && cursor === null) {
        return jsonResponse(400, CURSOR_REFUSAL)
      }
      const matching = runsOf(verdicts).filter(
        (run) =>
          run.department === code &&
          (!test || run.test === test) &&
          (!status || run.status === status) &&
          (!review || run.reviewState === review),
      )
      // Newest first by run time, then id (`byNewest`), as the API's keyset on (run_at, id).
      const window = readWindow(
        matching,
        (run) => ({ at: run.runAt, id: run.id }),
        false,
        size,
        cursor ? { cursor } : { offset: 0 },
      )
      const body: QcRunPage = {
        items: window.items,
        size,
        totalItems: matching.length,
        nextCursor: window.nextCursor,
        previousCursor: window.previousCursor,
      }
      return jsonResponse(200, body)
    }

    if (path === '/api/v1/qc/levey-jennings') {
      const lot = lotsServed.find((candidate) => candidate.id === query.get('lot'))
      if (!lot || !sees(lot.department)) return notFound()
      if (!readsQc(lot.department)) return jsonResponse(403, problem(403, 'Forbidden'))
      if (isPreparing()) return preparing()
      const chart = chartOf(lot, query.get('from'), query.get('to'), verdicts)
      // A kit control has no chart: the API's 400.
      if (!chart) return jsonResponse(400, problem(400, 'Bad Request', { errors: [] }))
      return jsonResponse(200, chart)
    }
    return notFound()
  })
  return Object.assign(mock, {
    operations,
    creates,
    network,
    heartbeats,
    entered,
    actions,
    reviews,
  })
}
