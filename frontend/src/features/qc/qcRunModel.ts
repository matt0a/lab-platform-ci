import { z } from 'zod'

import type { TestDefinition } from '@/api/entry'
import type { CreateQcRunRequest, QcLot } from '@/api/qc'
import { chartNumber, recordedNumber, zScoreText } from '@/components/charts/chartSpec'
import { kitLimitNumber } from '@/components/charts/kitLimitChart'
import type { FieldError } from '@/components/form/fieldErrors'
import { lowerNoun } from '@/features/forms/fieldMessages'
import { sampleRejection } from '@/features/forms/saveErrors'
import {
  guyanaDateInput,
  guyanaInstant,
  guyanaTimeInput,
  normaliseTime,
} from '@/features/samples/sampleForm'
import { formatDateTime, isCalendarDate } from '@/lib/format'

import { testNameInSentence, unknownControlType } from './qcDisplay'
import { rangeContains, rangeMessage, type QcPlausibleRange } from './qcPlausibleRange'
import { QC_CLOCK_TOLERANCE_MS } from './qcSearch'

/*
 * The new QC run form (plan S2.9b): one run of one test with every control
 * of it at once (every level, or both kit controls), saved in one request
 * (S2.6a). The controls offered are the test's lots in use at the run's date
 * and time (Guyana time); the server checks the same. Same rules as the
 * backend's CreateQcRunRequest, checked in the browser first.
 */

/**
 * One control of a test: a numeric level, a limit control (a level with a
 * name and a kit limit, S3.13) or a kit control, with the lot in use at the
 * run's time.
 */
export interface QcControl {
  /** Stable within the test: `level-1` (a numeric level or a limit control), or `kit-1` for the first kit control. */
  key: string
  /** "Level 1", "Antigen positive control", "Positive control". */
  name: string
  type: QcLot['controlType']
  /** The lot in use at the run's time; null when none is. */
  lot: QcLot | null
}

export interface QcRunValues {
  test: string
  runDate: string
  runTime: string
  /** The value typed or chosen, by control key. */
  readings: Record<string, string | null>
}

/** "readings.level-1": the form field (and, through `fieldIdFor`, the DOM id) of a control. */
export function readingField(key: string): string {
  return `readings.${key}`
}

const inUseAt = (lot: QcLot, at: number) =>
  Date.parse(lot.validFrom) <= at && (lot.validTo === null || at < Date.parse(lot.validTo))

/**
 * How a control lot is grouped and named in the form (S3.13 U4b1b): a numeric
 * level and a limit control by level (`L1`, sorted first, as the API orders
 * them), a limit control named as configured; a kit control by name.
 */
function controlIdentity(lot: QcLot): {
  identity: string
  byLevel: boolean
  name: string
} {
  switch (lot.controlType) {
    case 'numeric':
      return { identity: `L${lot.level}`, byLevel: true, name: `Level ${lot.level}` }
    case 'limit':
      return {
        identity: `L${lot.level}`,
        byLevel: true,
        name: lot.controlName ?? `Level ${lot.level}`,
      }
    case 'categorical':
      return {
        identity: `K${lot.controlName}`,
        byLevel: false,
        name: lot.controlName ?? 'Kit control',
      }
    default:
      return unknownControlType(lot.controlType)
  }
}

/**
 * The controls of a test, in the API's order (levels and limit controls by
 * level, then kit controls), each with the lot in use at `at` (the newest
 * one if periods overlap).
 */
export function controlsFor(lots: readonly QcLot[], test: string, at: number): QcControl[] {
  const groups = new Map<string, { name: string; type: QcControl['type']; lots: QcLot[] }>()
  let kits = 0
  const levels = [...lots]
    .filter((lot) => lot.test === test)
    .sort((a, b) => {
      const [byLevelA, byLevelB] = [controlIdentity(a).byLevel, controlIdentity(b).byLevel]
      if (byLevelA !== byLevelB) return byLevelA ? -1 : 1
      return (a.level ?? 0) - (b.level ?? 0)
    })
  for (const lot of levels) {
    const { identity, name } = controlIdentity(lot)
    let group = groups.get(identity)
    if (!group) {
      group = { name, type: lot.controlType, lots: [] }
      groups.set(identity, group)
    }
    group.lots.push(lot)
  }
  return [...groups.entries()].map(([identity, group]) => {
    const key = identity.startsWith('L') ? `level-${identity.slice(1)}` : `kit-${(kits += 1)}`
    const current = group.lots
      .filter((lot) => inUseAt(lot, at))
      .sort((a, b) => Date.parse(b.validFrom) - Date.parse(a.validFrom))[0]
    return { key, name: group.name, type: group.type, lot: current ?? null }
  })
}

/** The run's instant from the form, or null while the date or time cannot be read. */
export function runInstant(values: Pick<QcRunValues, 'runDate' | 'runTime'>): number | null {
  const time = normaliseTime(values.runTime)
  if (!isCalendarDate(values.runDate) || !time) return null
  return Date.parse(guyanaInstant(values.runDate, time))
}

/** The tests that have QC lots, in the department's order. */
export function testsWithQc(
  tests: readonly TestDefinition[],
  lots: readonly QcLot[],
): TestDefinition[] {
  const withLots = new Set(lots.map((lot) => lot.test))
  return tests.filter((test) => withLots.has(test.code))
}

/** An empty form for the next run: the test kept, run now (Guyana time). */
export function emptyQcRunValues(test = '', now: number = Date.now()): QcRunValues {
  return {
    test,
    runDate: guyanaDateInput(now),
    runTime: guyanaTimeInput(now),
    readings: {},
  }
}

const NUMBER = /^-?(\d+(\.\d*)?|\.\d+)$/

/** The value of a numeric control as typed, or null when it is not a plain number. */
export function parseControlValue(raw: string): number | null {
  const value = raw.trim()
  if (!NUMBER.test(value)) return null
  const parsed = Number(value)
  return Number.isFinite(parsed) ? parsed : null
}

/** Whether a control's reading is typed as a number: a numeric level or a limit control's optical density. */
export function takesNumber(control: Pick<QcControl, 'type'>): boolean {
  switch (control.type) {
    case 'numeric':
    case 'limit':
      return true
    case 'categorical':
      return false
    default:
      return unknownControlType(control.type)
  }
}

/** "the level 1 value", "the antigen positive control value", "the positive control". */
function controlNoun(control: QcControl): string {
  return takesNumber(control)
    ? `the ${lowerNoun(control.name)} value`
    : `the ${lowerNoun(control.name)}`
}

/** "in mmol/L" after a value; nothing for a unitless test. */
const inUnit = (unit: string | null | undefined) => (unit ? ` in ${unit}` : '')

/**
 * The unit a control's value is typed in: the test's for a numeric level, the
 * lot's for a limit control ("OD", S3.13), none for a kit control.
 */
export function controlUnit(
  control: Pick<QcControl, 'type' | 'lot'>,
  testUnit: string | null | undefined,
): string | null {
  switch (control.type) {
    case 'numeric':
      return testUnit ?? null
    case 'limit':
      return control.lot?.unit ?? null
    case 'categorical':
      return null
    default:
      return unknownControlType(control.type)
  }
}

/** "Valid below 0.150 OD (kit limit).": a limit control's hint, from its lot (S3.13 U4b3). */
export function kitLimitHint(
  lot: Pick<QcLot, 'limitSide' | 'limitValue' | 'unit' | 'displayDecimals'>,
): string | undefined {
  if (lot.limitSide === null || lot.limitValue === null) return undefined
  const value = kitLimitNumber(lot.limitValue, lot.displayDecimals)
  return `Valid ${lot.limitSide} ${value}${lot.unit ? ` ${lot.unit}` : ''} (kit limit).`
}

/**
 * "Level 1 (mmol/L)": the label of a numeric control, with the test's unit;
 * "Negative control mean (OD)" for a limit control, with its lot's unit; a
 * kit control's name alone.
 */
export function controlLabel(control: QcControl, unit: string | null | undefined): string {
  const shown = controlUnit(control, unit)
  return shown ? `${control.name} (${shown})` : control.name
}

/** The longest value typed that a message repeats back as its example (S3.6 review). */
const MAX_TYPED_EXAMPLE = 12

/** Decimals a control's value is shown with: a limit control's lot's, else the test's. */
function controlDecimals(control: QcControl, test: TestDefinition): number {
  return (
    (control.type === 'limit' ? control.lot?.displayDecimals : null) ?? test.displayDecimals ?? 0
  )
}

/**
 * A value on the valid side of a kit limit, as it would be typed (a full stop, no thousands
 * separator), for the decimal-comma message's example (S3.6 review): half the limit below an
 * upper limit ("below 0.150" gives 0.075), twice it above a lower limit ("above 0.900" gives
 * 1.800). A limit of zero or less moves by its own size (by 1 at zero) the same way. Written
 * with `decimals` places (at most 6) and, if rounding reached the limit, one last place
 * further from it (rounding moves it by half a place at most), so the example never falls on
 * the limit or on its invalid side. Null for a limit too large to write that way.
 */
export function kitLimitExample(
  side: NonNullable<QcLot['limitSide']>,
  limit: number,
  decimals: number,
): string | null {
  const places = Math.min(Math.max(0, Math.trunc(decimals)), 6)
  const scale = 10 ** places
  const step = limit === 0 ? 1 : Math.abs(limit)
  const below = side === 'below'
  let units = Math.round((below ? limit - step / 2 : limit + step) * scale)
  if (!Number.isSafeInteger(units)) return null
  const valid = below ? units / scale < limit : units / scale > limit
  if (!valid) units += below ? -1 : 1
  return (units / scale).toFixed(places)
}

/**
 * The form's rules with plain messages (ui-standards copy rules). `lots`
 * are the department's control lots; the controls checked are the chosen
 * test's at the run's date and time.
 */
export function qcRunSchema(
  lots: readonly QcLot[],
  tests: readonly TestDefinition[],
  now: () => number = Date.now,
  /** Each numeric test's plausible range, from its current form (S2.16); absent: the server checks it. */
  ranges: ReadonlyMap<string, QcPlausibleRange> = new Map(),
) {
  return z
    .object({
      test: z.string(),
      runDate: z.string(),
      runTime: z.string(),
      // A kit control with no option chosen reads null (React Hook Form's empty radio group).
      readings: z.record(z.string(), z.string().nullable()),
    })
    .superRefine((values, context) => {
      const issue = (path: string[], message: string) =>
        context.addIssue({ code: 'custom', path, message })
      const test = tests.find((candidate) => candidate.code === values.test)
      if (!test) {
        issue(['test'], 'Choose the test.')
        return
      }
      const time = normaliseTime(values.runTime)
      if (!isCalendarDate(values.runDate)) issue(['runDate'], 'Enter the date of the run.')
      if (!time) {
        issue(['runTime'], 'Enter the time of the run as hours and minutes, for example 08:30.')
      }
      const at = runInstant(values)
      if (at !== null && at > now() + QC_CLOCK_TOLERANCE_MS) {
        issue(['runTime'], 'The date and time of the run must not be in the future.')
      }
      for (const control of controlsFor(lots, test.code, at ?? now())) {
        const path = ['readings', control.key]
        const raw = (values.readings[control.key] ?? '').trim()
        if (!control.lot) {
          issue(
            path,
            `No ${lowerNoun(control.name)} lot is in use at this date and time. Check the date and time of the run.`,
          )
          continue
        }
        if (!takesNumber(control)) {
          if (raw === '') issue(path, `Choose the reading of ${controlNoun(control)}.`)
          continue
        }
        const unit = controlUnit(control, test.unit)
        const meanExample =
          control.lot.targetMean !== null
            ? `, for example ${recordedNumber(control.lot.targetMean, test.displayDecimals ?? 0)}`
            : ''
        if (raw === '') {
          issue(path, `Enter ${controlNoun(control)}${inUnit(unit)}.`)
        } else if (/^-?\d*,\d*$/.test(raw)) {
          // Named like every other message about a control, so the error summary lists it in the
          // same form, with no control-name prefix (S3.6). The value typed with a full stop is the
          // example when the comma sits between digits and it is short; a long one is not repeated
          // back (S3.6 review): the lot's mean instead; with no mean, a value on the valid side of
          // the kit limit, so the example never contradicts the hint below the field (S3.6
          // review), or none if it cannot be written; else 1.5, each in the control's decimals.
          const pointed = raw.replace(',', '.')
          const decimals = Math.max(1, controlDecimals(control, test))
          const { limitSide, limitValue } = control.lot
          let fixed = meanExample
          if (!fixed && control.type === 'limit' && limitSide !== null && limitValue !== null) {
            const limitExample = kitLimitExample(limitSide, limitValue, decimals)
            fixed = limitExample === null ? '' : `, for example ${limitExample}`
          } else if (!fixed) {
            fixed = `, for example ${chartNumber(1.5, decimals)}`
          }
          const example =
            /^-?\d+,\d+$/.test(raw) && pointed.length <= MAX_TYPED_EXAMPLE
              ? `, for example ${pointed}`
              : fixed
          issue(
            path,
            `Enter ${controlNoun(control)}${inUnit(unit)} with a full stop for decimals${example}.`,
          )
        } else {
          const value = parseControlValue(raw)
          const range = ranges.get(test.code)
          if (value === null) {
            issue(path, `Enter ${controlNoun(control)} as a number${inUnit(unit)}${meanExample}.`)
          } else if (range && !rangeContains(range, value)) {
            // The API's own message (plan S2.16), so the browser and the server say the same.
            issue(path, rangeMessage(range))
          }
        }
      }
    })
}

export type ParsedQcRunValues = z.output<ReturnType<typeof qcRunSchema>>

/** The fields in page order, for the error summary. */
export function qcRunFieldOrder(controls: readonly QcControl[]): string[] {
  return ['test', 'runDate', 'runTime', ...controls.map((control) => readingField(control.key))]
}

/**
 * The errors as the summary at the top lists them (S2.16 review): the form's
 * own messages about a control all name it ("Enter the level 1 value in
 * mmol/L.", S3.6) and are listed word for word. A message that does not name
 * its control, the plausible range's ("Enter a glucose value between 0.5 and
 * 60.0 mmol/L.", the API's own wording) or another refusal from the API,
 * starts with the control's name, "Level 1: Enter a glucose value …", so two
 * levels never read as the same line. Next to the field the message stays
 * word for word.
 */
export function withControlNames(
  errors: readonly FieldError[],
  controls: readonly QcControl[],
): FieldError[] {
  return errors.map((error) => {
    const control = controls.find((candidate) => readingField(candidate.key) === error.field)
    if (!control || error.message.toLowerCase().includes(control.name.toLowerCase())) return error
    return { ...error, message: `${control.name}: ${error.message}` }
  })
}

/** The API request for valid form values, and the control of each reading in request order. */
export function toQcRunRequest(
  department: string,
  values: ParsedQcRunValues,
  lots: readonly QcLot[],
): { request: CreateQcRunRequest; controls: QcControl[] } {
  const time = normaliseTime(values.runTime) ?? values.runTime
  const runAt = guyanaInstant(values.runDate, time)
  const controls = controlsFor(lots, values.test, Date.parse(runAt)).filter(
    (control) => control.lot !== null,
  )
  return {
    request: {
      department,
      testCode: values.test,
      runAt,
      readings: controls.map((control) => {
        const raw = (values.readings[control.key] ?? '').trim()
        return {
          lotId: control.lot!.id,
          value: takesNumber(control) ? (parseControlValue(raw) ?? raw) : raw,
        }
      }),
    },
    controls,
  }
}

/** What the save is about: "the glucose QC run of 21 Nov 2026, 10:15". */
export function qcRunSubject(testName: string, runAt: string): string {
  return `the ${testNameInSentence(testName)} QC run of ${formatDateTime(runAt)}`
}

/**
 * Field errors for a refused run. The server names readings by their place
 * in the request (`readings[0].value`); `controls` gives the control of each.
 */
export function qcRunRejection(error: unknown, controls: readonly QcControl[]): FieldError[] {
  const fields: Record<string, string> = { testCode: 'test', runAt: 'runDate' }
  const labels: Record<string, string> = {
    testCode: 'Test',
    runAt: 'Date and time of the run',
  }
  controls.forEach((control, index) => {
    fields[`readings[${index}].value`] = readingField(control.key)
    fields[`readings[${index}].lotId`] = readingField(control.key)
    labels[`readings[${index}].value`] = `The ${lowerNoun(control.name)} value`
    labels[`readings[${index}].lotId`] = `The ${lowerNoun(control.name)} lot`
  })
  return sampleRejection(error, fields, labels)
}

/** An exact decimal: `units × 10^-scale`. */
interface Decimal {
  units: bigint
  scale: number
}

const DECIMAL = /^(-?)(\d+)(?:\.(\d*))?(?:e([+-]?\d+))?$/i

/**
 * The exact decimal a JavaScript number is written as (`String(n)`, the same
 * digits `JSON.stringify` sends to the server): 0.4 is 4 × 10^-1, never the
 * binary fraction nearest to it.
 */
function toDecimal(value: number): Decimal | null {
  if (!Number.isFinite(value)) return null
  const match = DECIMAL.exec(String(value))
  if (!match) return null
  const [, sign = '', whole = '0', fraction = '', exponent = '0'] = match
  let units = BigInt(`${sign}${whole}${fraction}`)
  let scale = fraction.length - Number(exponent)
  if (scale < 0) {
    units *= 10n ** BigInt(-scale)
    scale = 0
  }
  return { units, scale }
}

/** `a` and `b` on one scale. */
function aligned(a: Decimal, b: Decimal): [bigint, bigint] {
  const scale = Math.max(a.scale, b.scale)
  return [a.units * 10n ** BigInt(scale - a.scale), b.units * 10n ** BigInt(scale - b.scale)]
}

/**
 * Where a value lies against the lot's mean ± k SD, exactly, as the server's
 * Westgard evaluation decides it (QcEvaluator: the decimal difference from the
 * mean compared with the exact multiple k × SD, never a rounded z-score, plan
 * D11): `beyond` is 1 above +k SD, −1 below −k SD, 0 otherwise; `on` is true
 * exactly on one of the two limits (not beyond it).
 */
export function againstLimit(
  value: number,
  mean: number,
  sd: number,
  k: number,
): { beyond: -1 | 0 | 1; on: boolean } {
  const v = toDecimal(value)
  const m = toDecimal(mean)
  const s = toDecimal(sd)
  if (!v || !m || !s) return { beyond: 0, on: false }
  const [vu, mu] = aligned(v, m)
  const difference: Decimal = { units: vu - mu, scale: Math.max(v.scale, m.scale) }
  const [d, limit] = aligned(difference, { units: s.units * BigInt(k), scale: s.scale })
  if (d > limit) return { beyond: 1, on: false }
  if (d < -limit) return { beyond: -1, on: false }
  return { beyond: 0, on: d === limit || d === -limit }
}

/**
 * How far a numeric value is from the lot's target mean, in target SDs, as
 * typed: "+3.40 SD from the target mean, beyond 3 SD". "Beyond" is decided
 * exactly (`againstLimit`); only the z-score shown is rounded. A description
 * while typing; the rules are decided by the server when the run is saved.
 */
export function distanceText(lot: QcLot, raw: string): string | null {
  const value = parseControlValue(raw)
  if (value === null || lot.targetMean === null || lot.targetSd === null || lot.targetSd <= 0) {
    return null
  }
  const { targetMean: mean, targetSd: sd } = lot
  const beyond = [3, 2].find((k) => againstLimit(value, mean, sd, k).beyond !== 0) ?? null
  // A value exactly on a limit reads as that limit (15.8 against 15.0 ± 0.4 is +2.00, not the
  // binary 2.0000000000000018); any other z-score as the chart and the Readings table write it,
  // with more decimals where it would otherwise round onto a limit.
  let z = (value - mean) / sd
  const on = [1, 2, 3].find((k) => againstLimit(value, mean, sd, k).on)
  if (on !== undefined) z = Math.sign(value - mean) * on
  const distance = `${zScoreText(z)} SD from the target mean`
  return beyond ? `${distance}, beyond ${beyond} SD.` : `${distance}.`
}
