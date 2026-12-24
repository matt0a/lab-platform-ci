import { readdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'

import { describe, expect, it } from 'vitest'

import { ApiError } from '@/api/problem'
import type { TestDefinition } from '@/api/entry'
import { ELISA_LOTS, LOT_CHANGE_DAY, LOTS } from '@/test/qcBackend'
import { asRead } from '@/test/text'

import {
  controlLabel,
  controlsFor,
  kitLimitExample,
  kitLimitHint,
  againstLimit,
  distanceText,
  parseControlValue,
  qcRunRejection,
  qcRunSchema,
  qcRunSubject,
  takesNumber,
  toQcRunRequest,
  withControlNames,
  type QcRunValues,
} from './qcRunModel'

/*
 * The QC run form's rules (plan S2.9b): which lots a run uses, the
 * messages, the request, and where the server's errors go. Synthetic lots.
 */

const LOT_LIST = Object.values(LOTS)
const GLUCOSE: TestDefinition = {
  code: 'glucose',
  name: 'Glucose',
  resultType: 'numeric',
  formSchemaVersion: 1,
  unit: 'mmol/L',
  displayDecimals: 1,
  retired: false,
}
/** 18 Nov 2026, 12:00 in Guyana. */
const NOW = Date.parse('2026-11-18T16:00:00Z')

const values = (overrides: Partial<QcRunValues> = {}): QcRunValues => ({
  test: 'glucose',
  runDate: '2026-11-18',
  runTime: '0930',
  readings: { 'level-1': '5.1', 'level-2': '15.0' },
  ...overrides,
})

function messages(input: QcRunValues): Record<string, string> {
  const parsed = qcRunSchema(LOT_LIST, [GLUCOSE], () => NOW).safeParse(input)
  if (parsed.success) return {}
  return Object.fromEntries(
    parsed.error.issues.map((issue) => [issue.path.join('.'), issue.message]),
  )
}

describe('qcRunModel', () => {
  it('offers each level with the lot in use at the run’s time, across a lot change', () => {
    const after = controlsFor(LOT_LIST, 'glucose', Date.parse(`${LOT_CHANGE_DAY}T12:00:00Z`))
    expect(after.map((control) => [control.key, control.name, control.lot?.lotNo])).toEqual([
      ['level-1', 'Level 1', 'GLU-L1-2611'],
      ['level-2', 'Level 2', 'GLU-L2-2611'],
    ])
    const before = controlsFor(LOT_LIST, 'glucose', Date.parse('2026-08-19T12:00:00Z'))
    expect(before.map((control) => control.lot?.lotNo)).toEqual(['GLU-L1-2608', 'GLU-L2-2608'])
    const kits = controlsFor(LOT_LIST, 'dengue_igm', NOW)
    expect(kits.map((control) => [control.key, control.name, control.type])).toEqual([
      ['kit-1', 'Positive control', 'categorical'],
      ['kit-2', 'Negative control', 'categorical'],
    ])
  })

  it('offers three levels for haemoglobin (low, normal, high; S2.15) and sends all three', () => {
    const haemoglobinLot = (level: number, mean: number) => ({
      ...LOTS.glucoseL1,
      id: `00000000-0000-7000-a300-00000000000${level}`,
      test: 'haemoglobin',
      level,
      lotNo: `HB-L${level}-2611`,
      targetMean: mean,
      targetSd: 0.2,
    })
    // Given out of order: the form lists them by level.
    const lots = [haemoglobinLot(3, 16.5), haemoglobinLot(1, 6.0), haemoglobinLot(2, 12.5)]
    const controls = controlsFor(lots, 'haemoglobin', NOW)
    expect(controls.map((control) => [control.key, control.name, control.lot?.lotNo])).toEqual([
      ['level-1', 'Level 1', 'HB-L1-2611'],
      ['level-2', 'Level 2', 'HB-L2-2611'],
      ['level-3', 'Level 3', 'HB-L3-2611'],
    ])
    const haemoglobin: TestDefinition = {
      ...GLUCOSE,
      code: 'haemoglobin',
      name: 'Haemoglobin',
      unit: 'g/dL',
    }
    const input = {
      test: 'haemoglobin',
      runDate: '2026-11-18',
      runTime: '0930',
      readings: { 'level-1': '6.1', 'level-2': '12.4', 'level-3': '' },
    }
    const missing = qcRunSchema(lots, [haemoglobin], () => NOW).safeParse(input)
    expect(missing.error?.issues.map((issue) => [issue.path.join('.'), issue.message])).toEqual([
      ['readings.level-3', 'Enter the level 3 value in g/dL.'],
    ])
    const parsed = qcRunSchema(lots, [haemoglobin], () => NOW).parse({
      ...input,
      readings: { ...input.readings, 'level-3': '16.4' },
    })
    expect(toQcRunRequest('haem-chem', parsed, lots).request.readings).toEqual([
      { lotId: '00000000-0000-7000-a300-000000000001', value: 6.1 },
      { lotId: '00000000-0000-7000-a300-000000000002', value: 12.4 },
      { lotId: '00000000-0000-7000-a300-000000000003', value: 16.4 },
    ])
  })

  it('accepts a complete run and builds the request in Guyana time with numbers', () => {
    expect(messages(values())).toEqual({})
    const parsed = qcRunSchema(LOT_LIST, [GLUCOSE], () => NOW).parse(values())
    const { request, controls } = toQcRunRequest('haem-chem', parsed, LOT_LIST)
    expect(request).toEqual({
      department: 'haem-chem',
      testCode: 'glucose',
      runAt: '2026-11-18T09:30:00-04:00',
      readings: [
        { lotId: LOTS.glucoseL1.id, value: 5.1 },
        { lotId: LOTS.glucoseL2.id, value: 15 },
      ],
    })
    expect(controls.map((control) => control.key)).toEqual(['level-1', 'level-2'])
  })

  it('says what is missing or wrong, with the unit', () => {
    expect(messages(values({ test: '' }))).toEqual({ test: 'Choose the test.' })
    expect(messages(values({ readings: { 'level-1': '', 'level-2': '15,2' } }))).toEqual({
      'readings.level-1': 'Enter the level 1 value in mmol/L.',
      // Named like every other message about a control, so the summary needs no prefix (S3.6).
      'readings.level-2':
        'Enter the level 2 value in mmol/L with a full stop for decimals, for example 15.2.',
    })
    // A long number typed with a comma: the lot's mean as the example, not the number (S3.6 review).
    expect(
      messages(values({ readings: { 'level-1': `5,${'1'.repeat(40)}`, 'level-2': '15' } })),
    ).toEqual({
      'readings.level-1':
        'Enter the level 1 value in mmol/L with a full stop for decimals, for example 5.0.',
    })
    // A comma that is not between digits: the lot's mean as the example, as for any other text.
    expect(messages(values({ readings: { 'level-1': '5,', 'level-2': '15' } }))).toEqual({
      'readings.level-1':
        'Enter the level 1 value in mmol/L with a full stop for decimals, for example 5.0.',
    })
    expect(messages(values({ readings: { 'level-1': 'five', 'level-2': '15' } }))).toEqual({
      'readings.level-1': 'Enter the level 1 value as a number in mmol/L, for example 5.0.',
    })
    expect(messages(values({ runDate: '', runTime: '25:00' }))).toEqual({
      runDate: 'Enter the date of the run.',
      runTime: 'Enter the time of the run as hours and minutes, for example 08:30.',
    })
    // More than the API's 5 minutes ahead of the clock.
    expect(messages(values({ runTime: '12:06' }))).toEqual({
      runTime: 'The date and time of the run must not be in the future.',
    })
    // Before the first lot of the fixture: no lot in use.
    expect(messages(values({ runDate: '2026-01-02' }))['readings.level-1']).toBe(
      'No level 1 lot is in use at this date and time. Check the date and time of the run.',
    )
  })

  it('asks for every kit control, also when no option was chosen (null from the browser)', () => {
    const dengue: TestDefinition = {
      code: 'dengue_igm',
      name: 'Dengue IgM ELISA',
      resultType: 'qualitative',
      formSchemaVersion: 1,
      unit: null,
      displayDecimals: null,
      retired: false,
    }
    const parsed = qcRunSchema(LOT_LIST, [dengue], () => NOW).safeParse({
      test: 'dengue_igm',
      runDate: '2026-11-18',
      runTime: '09:30',
      readings: { 'kit-1': null, 'kit-2': 'NEGATIVE' },
    })
    expect(parsed.success).toBe(false)
    expect(parsed.error?.issues.map((issue) => [issue.path.join('.'), issue.message])).toEqual([
      ['readings.kit-1', 'Choose the reading of the positive control.'],
    ])
  })

  describe('the plausible range of the test’s form (S2.16, D69)', () => {
    const ranges = new Map([
      ['glucose', { minimum: 0.5, maximum: 60, testName: 'Glucose', unit: 'mmol/L', decimals: 1 }],
    ])
    const ranged = (readings: QcRunValues['readings']): Record<string, string> => {
      const parsed = qcRunSchema(LOT_LIST, [GLUCOSE], () => NOW, ranges).safeParse(
        values({ readings }),
      )
      if (parsed.success) return {}
      return Object.fromEntries(
        parsed.error.issues.map((issue) => [issue.path.join('.'), issue.message]),
      )
    }

    it('refuses a value below or above it with the API’s message, before anything is sent', () => {
      const message = 'Enter a glucose value between 0.5 and 60.0 mmol/L.'
      expect(ranged({ 'level-1': '0.49', 'level-2': '15.0' })).toEqual({
        'readings.level-1': message,
      })
      expect(ranged({ 'level-1': '5.0', 'level-2': '60.0001' })).toEqual({
        'readings.level-2': message,
      })
      expect(ranged({ 'level-1': '-1', 'level-2': '99999' })).toEqual({
        'readings.level-1': message,
        'readings.level-2': message,
      })
    })

    it('accepts both bounds, and a real QC failure far outside the lot’s limits', () => {
      expect(ranged({ 'level-1': '0.5', 'level-2': '60' })).toEqual({})
      expect(ranged({ 'level-1': '0.50000', 'level-2': '60.0' })).toEqual({})
      // Level 1 is 5.0 ± 0.15: +6 SD is 5.9, refused by no range (the rules flag it).
      expect(ranged({ 'level-1': '5.9', 'level-2': '15.0' })).toEqual({})
    })

    it('a test with no range known in the browser is left to the server', () => {
      expect(messages(values({ readings: { 'level-1': '99999', 'level-2': '15.0' } }))).toEqual({})
    })

    it('the summary puts the control’s name before a message that does not name it', () => {
      const controls = controlsFor(LOT_LIST, 'glucose', NOW)
      const message = 'Enter a glucose value between 0.5 and 60.0 mmol/L.'
      const errors = [
        { field: 'runDate', message: 'Enter the date of the run.' },
        { field: 'readings.level-1', message },
        { field: 'readings.level-2', message },
        { field: null, message: 'The request could not be read. Reload the page and try again.' },
      ]
      expect(withControlNames(errors, controls)).toEqual([
        { field: 'runDate', message: 'Enter the date of the run.' },
        { field: 'readings.level-1', message: `Level 1: ${message}` },
        { field: 'readings.level-2', message: `Level 2: ${message}` },
        { field: null, message: 'The request could not be read. Reload the page and try again.' },
      ])
      // A message that already names its control is left as it is.
      const named = [
        { field: 'readings.level-1', message: 'Enter the level 1 value in mmol/L.' },
        { field: 'readings.level-2', message: "The level 2 lot is not in use on the run's date." },
      ]
      expect(withControlNames(named, controls)).toEqual(named)
      const kits = controlsFor(LOT_LIST, 'dengue_igm', NOW)
      const kit = [
        { field: 'readings.kit-1', message: 'Choose the reading of the positive control.' },
      ]
      expect(withControlNames(kit, kits)).toEqual(kit)
    })

    it('shows the API’s refusal on the control it names, word for word', () => {
      const controls = controlsFor(LOT_LIST, 'glucose', NOW)
      const error = new ApiError(
        400,
        {
          status: 400,
          title: 'Bad Request',
          errors: [
            {
              field: 'readings[1].value',
              message: 'Enter a glucose value between 0.5 and 60.0 mmol/L.',
            },
          ],
        },
        null,
      )
      expect(qcRunRejection(error, controls)).toEqual([
        {
          field: 'readings.level-2',
          message: 'Enter a glucose value between 0.5 and 60.0 mmol/L.',
        },
      ])
    })
  })

  it('reads plain numbers only', () => {
    expect(parseControlValue(' 5.10 ')).toBe(5.1)
    expect(parseControlValue('-0.5')).toBe(-0.5)
    expect(parseControlValue('.5')).toBe(0.5)
    for (const bad of ['', '5,1', '1e3', '0x10', '5.1.2', 'Infinity']) {
      expect(parseControlValue(bad)).toBeNull()
    }
  })

  it('describes the distance from the target as the chart writes z-scores, strictly beyond a limit', () => {
    expect(distanceText(LOTS.glucoseL1, '5.6')).toBe('+4.00 SD from the target mean, beyond 3 SD.')
    expect(distanceText(LOTS.glucoseL1, '4.65')).toBe('−2.33 SD from the target mean, beyond 2 SD.')
    // Exactly 2 SD is not beyond 2 SD.
    expect(distanceText(LOTS.glucoseL2, '15.8')).toBe('+2.00 SD from the target mean.')
    expect(distanceText(LOTS.glucoseL1, 'x')).toBeNull()
    expect(distanceText(LOTS.denguePositive, '1')).toBeNull()
  })

  it.each([
    // Glucose level 2: mean 15.0, SD 0.4. Exactly on a limit is not beyond it (D11); the
    // smallest step past it is, whatever binary floating point makes of the z-score.
    ['15.8', '+2.00 SD from the target mean.'],
    ['15.800000000001', '+2.0000 SD from the target mean, beyond 2 SD.'],
    ['15.799999999999', '+2.0000 SD from the target mean.'],
    ['14.2', '−2.00 SD from the target mean.'],
    ['14.199999999999', '−2.0000 SD from the target mean, beyond 2 SD.'],
    ['14.200000000001', '−2.0000 SD from the target mean.'],
    ['16.2', '+3.00 SD from the target mean, beyond 2 SD.'],
    ['16.200000000001', '+3.0000 SD from the target mean, beyond 3 SD.'],
    ['16.199999999999', '+3.0000 SD from the target mean, beyond 2 SD.'],
    ['13.8', '−3.00 SD from the target mean, beyond 2 SD.'],
    ['13.799999999999', '−3.0000 SD from the target mean, beyond 3 SD.'],
    ['15.4', '+1.00 SD from the target mean.'],
  ])('level 2 at %s: %s', (value, text) => {
    expect(distanceText(LOTS.glucoseL2, value)).toBe(text)
  })

  it.each([
    // Glucose level 1: mean 5.0, SD 0.15, where 0.3 and 0.45 are not exact in binary.
    ['5.3', '+2.00 SD from the target mean.'],
    ['5.45', '+3.00 SD from the target mean, beyond 2 SD.'],
    ['4.55', '−3.00 SD from the target mean, beyond 2 SD.'],
    ['4.549', '−3.01 SD from the target mean, beyond 3 SD.'],
  ])('level 1 at %s: %s', (value, text) => {
    expect(distanceText(LOTS.glucoseL1, value)).toBe(text)
  })

  it('compares with exact multiples of the SD, on either side', () => {
    expect(againstLimit(15.8, 15, 0.4, 2)).toEqual({ beyond: 0, on: true })
    expect(againstLimit(15.800000000001, 15, 0.4, 2)).toEqual({ beyond: 1, on: false })
    expect(againstLimit(14.199999999999, 15, 0.4, 2)).toEqual({ beyond: -1, on: false })
    expect(againstLimit(15.1, 15, 0.4, 2)).toEqual({ beyond: 0, on: false })
    expect(againstLimit(1e21, 15, 0.4, 3)).toEqual({ beyond: 1, on: false })
    expect(againstLimit(1e-7, 0, 1e-7, 1)).toEqual({ beyond: 0, on: true })
  })

  it('puts the server’s reading errors on the control they name', () => {
    const controls = controlsFor(LOT_LIST, 'glucose', NOW)
    const error = new ApiError(
      400,
      {
        status: 400,
        title: 'Bad Request',
        errors: [
          { field: 'readings[0].value', message: 'must be a number for this control' },
          { field: 'runAt', message: 'must not be in the future' },
          { field: 'department', message: 'is required' },
        ],
      },
      null,
    )
    expect(qcRunRejection(error, controls)).toEqual([
      {
        field: 'readings.level-1',
        message: 'The level 1 value must be a number for this control.',
      },
      { field: 'runDate', message: 'Date and time of the run must not be in the future.' },
      { field: null, message: 'The request could not be read. Reload the page and try again.' },
    ])
  })

  describe('limit controls (HIV Ag/Ab ELISA, S3.13 U4b1b)', () => {
    const ELISA: TestDefinition = {
      code: 'hiv_elisa',
      name: 'HIV Ag/Ab ELISA',
      resultType: 'qualitative',
      formSchemaVersion: 1,
      unit: null,
      displayDecimals: null,
      retired: false,
    }
    // In no particular order, as a list may come; a kit control of the same test sorts last.
    const kit = { ...LOTS.denguePositive, id: 'kit-on-elisa', test: 'hiv_elisa' }
    const lots = [
      ELISA_LOTS.antigenPositive,
      kit,
      ELISA_LOTS.negativeMean,
      ELISA_LOTS.antibodyPositive,
      ELISA_LOTS.highestNegative,
    ]

    it('keys a limit control by level, names it as configured and types it as a limit', () => {
      expect(
        controlsFor(lots, 'hiv_elisa', NOW).map((control) => [
          control.key,
          control.name,
          control.type,
          control.lot?.lotNo,
        ]),
      ).toEqual([
        ['level-1', 'Negative control mean', 'limit', 'HIVE-2611'],
        ['level-2', 'Highest negative control', 'limit', 'HIVE-2611'],
        ['level-3', 'Antibody positive control', 'limit', 'HIVE-2611'],
        ['level-4', 'Antigen positive control', 'limit', 'HIVE-2611'],
        ['kit-1', 'Positive control', 'categorical', 'IGM-POS-2605'],
      ])
    })

    it('bounds the decimal-comma example: a long number typed is not repeated back (S3.6 review)', () => {
      const elisaLots = Object.values(ELISA_LOTS)
      const issues = (reading: string) => {
        const parsed = qcRunSchema(elisaLots, [ELISA], () => NOW).safeParse({
          test: 'hiv_elisa',
          runDate: '2026-11-18',
          runTime: '10:00',
          readings: {
            'level-1': reading,
            'level-2': '0.094',
            'level-3': '2.120',
            'level-4': '0.840',
          },
        })
        return parsed.success ? [] : parsed.error.issues.map((issue) => issue.message)
      }
      // Up to 12 characters, the value typed with a full stop.
      expect(issues('1234567,8901')).toEqual([
        'Enter the negative control mean value in OD with a full stop for decimals, for example 1234567.8901.',
      ])
      // Longer: a short example in the control's unit and decimals (3 for OD), not the text typed,
      // on the valid side of the kit limit (below 0.150 OD: half of it).
      const long = `0,${'7'.repeat(200)}`
      expect(issues(long)).toEqual([
        'Enter the negative control mean value in OD with a full stop for decimals, for example 0.075.',
      ])
      expect(issues('1234567,89012')).toEqual([
        'Enter the negative control mean value in OD with a full stop for decimals, for example 0.075.',
      ])
    })

    it('gives every kit-limit control an example on the valid side of its limit (S3.6 review)', () => {
      const elisaLots = Object.values(ELISA_LOTS)
      const valid = {
        'level-1': '0.071',
        'level-2': '0.094',
        'level-3': '2.120',
        'level-4': '1.700',
      }
      const exampleFor = (key: keyof typeof valid, reading: string) => {
        const parsed = qcRunSchema(elisaLots, [ELISA], () => NOW).safeParse({
          test: 'hiv_elisa',
          runDate: '2026-11-18',
          runTime: '10:00',
          readings: { ...valid, [key]: reading },
        })
        const messages = parsed.success ? [] : parsed.error.issues.map((issue) => issue.message)
        expect(messages).toHaveLength(1)
        return /for example (\S+)\.$/.exec(messages[0]!)?.[1]
      }
      const controls = controlsFor(elisaLots, 'hiv_elisa', NOW)
      const shown: Record<string, string | undefined> = {}
      for (const control of controls) {
        const key = control.key as keyof typeof valid
        const { limitSide, limitValue } = control.lot!
        // "0," (the review's case) and a long number both get the fixed example.
        for (const reading of ['0,', ',', `0,${'7'.repeat(40)}`]) {
          const example = exampleFor(key, reading)
          expect(example, `${control.name}, typed ${reading.slice(0, 8)}`).toBeDefined()
          const value = Number(example)
          // Valid as the kit decides it: strictly on the limit's side, never on it.
          if (limitSide === 'below') expect(value).toBeLessThan(limitValue!)
          else expect(value).toBeGreaterThan(limitValue!)
          // Written as it is typed, in the control's decimals (3 for OD).
          expect(example).toMatch(/^-?\d+\.\d{3}$/)
          shown[control.name] = example
        }
      }
      expect(shown).toEqual({
        'Negative control mean': '0.075',
        'Highest negative control': '0.085',
        'Antibody positive control': '1.800',
        'Antigen positive control': '1.800',
      })
    })

    it('keeps the kit-limit example valid for every limit configured, at any decimals (S3.6 review)', () => {
      // Tests run from frontend/, as the entry test backend reads the same config.
      const departments = join(process.cwd(), '..', 'backend/src/main/resources/config/departments')
      type LimitControl = { name: string; below?: number; above?: number }
      const configured: LimitControl[] = readdirSync(departments)
        .filter((file) => file.endsWith('.json'))
        .flatMap((file) => {
          const config = JSON.parse(readFileSync(join(departments, file), 'utf8')) as {
            qc?: { tests?: { limitControls?: LimitControl[] }[] }
          }
          return (config.qc?.tests ?? []).flatMap((entry) => entry.limitControls ?? [])
        })
      // Both directions are configured today (HIV Ag/Ab ELISA); the check fails if that changes unseen.
      expect(configured.some((control) => control.below !== undefined)).toBe(true)
      expect(configured.some((control) => control.above !== undefined)).toBe(true)
      for (const control of configured) {
        const side = control.below !== undefined ? 'below' : 'above'
        const limit = (control.below ?? control.above)!
        for (let decimals = 0; decimals <= 6; decimals++) {
          const example = kitLimitExample(side, limit, decimals)
          expect(example, `${control.name}, ${decimals} decimals`).not.toBeNull()
          const value = Number(example)
          if (side === 'below') expect(value).toBeLessThan(limit)
          else expect(value).toBeGreaterThan(limit)
        }
      }
    })

    it('writes a kit-limit example that rounding cannot push onto or past the limit', () => {
      // Half or twice the limit, in the decimals given.
      expect(kitLimitExample('below', 0.15, 3)).toBe('0.075')
      expect(kitLimitExample('below', 0.17, 3)).toBe('0.085')
      expect(kitLimitExample('above', 0.9, 3)).toBe('1.800')
      expect(kitLimitExample('above', 0.9, 1)).toBe('1.8')
      // Half of 0.001 rounds up to the limit itself: one place further down instead.
      expect(kitLimitExample('below', 0.001, 3)).toBe('0.000')
      expect(kitLimitExample('below', 0.01, 1)).toBe('0.0')
      // A limit at or below zero moves by its own size (by 1 at zero), still on the valid side.
      expect(kitLimitExample('below', 0, 1)).toBe('-0.5')
      expect(kitLimitExample('below', -1, 1)).toBe('-1.5')
      expect(kitLimitExample('above', 0, 1)).toBe('1.0')
      expect(kitLimitExample('above', -1, 2)).toBe('0.00')
      expect(kitLimitExample('below', -0.001, 1)).toBe('-0.1')
      // No thousands separator in a value to type; at most 6 places; none for an unwritable limit.
      expect(kitLimitExample('above', 2500, 1)).toBe('5000.0')
      expect(kitLimitExample('below', 0.15, 9)).toBe('0.075000')
      expect(kitLimitExample('above', 1e300, 3)).toBeNull()
    })

    it('takes a number for a limit control and sends it as one', () => {
      const elisaLots = Object.values(ELISA_LOTS)
      const controls = controlsFor(elisaLots, 'hiv_elisa', NOW)
      expect(controls.map(takesNumber)).toEqual([true, true, true, true])
      expect(takesNumber({ type: 'categorical' })).toBe(false)
      expect(takesNumber({ type: 'numeric' })).toBe(true)
      const input = {
        test: 'hiv_elisa',
        runDate: '2026-11-18',
        runTime: '10:00',
        readings: {
          'level-1': '0.071',
          'level-2': '0.094',
          'level-3': '2.120',
          'level-4': '0.840',
        },
      }
      const parsed = qcRunSchema(elisaLots, [ELISA], () => NOW).parse(input)
      expect(toQcRunRequest('serology', parsed, elisaLots).request.readings).toEqual([
        { lotId: ELISA_LOTS.negativeMean.id, value: 0.071 },
        { lotId: ELISA_LOTS.highestNegative.id, value: 0.094 },
        { lotId: ELISA_LOTS.antibodyPositive.id, value: 2.12 },
        { lotId: ELISA_LOTS.antigenPositive.id, value: 0.84 },
      ])
      // A missing or unreadable value is asked for by the control's name.
      expect(
        qcRunSchema(elisaLots, [ELISA], () => NOW)
          .safeParse({
            ...input,
            readings: { ...input.readings, 'level-1': '', 'level-4': 'high' },
          })
          .error?.issues.map((issue) => [issue.path.join('.'), issue.message]),
      ).toEqual([
        ['readings.level-1', 'Enter the negative control mean value in OD.'],
        ['readings.level-4', 'Enter the antigen positive control value as a number in OD.'],
      ])
    })

    it('hints at the side of the kit limit a valid reading lies on (S3.13 U4b3)', () => {
      expect(kitLimitHint(ELISA_LOTS.negativeMean)).toBe('Valid below 0.150 OD (kit limit).')
      expect(kitLimitHint(ELISA_LOTS.highestNegative)).toBe('Valid below 0.170 OD (kit limit).')
      expect(kitLimitHint(ELISA_LOTS.antigenPositive)).toBe('Valid above 0.900 OD (kit limit).')
      expect(kitLimitHint(LOTS.glucoseL1)).toBeUndefined()
    })

    it('keeps a limit’s own decimals and leaves out the unit when the lot has neither (U4b review)', () => {
      const bare = (lot: (typeof ELISA_LOTS)[keyof typeof ELISA_LOTS]) => ({
        ...lot,
        displayDecimals: null,
        unit: null,
      })
      // Never "Valid below 0" or "Valid above 1".
      expect(kitLimitHint(bare(ELISA_LOTS.negativeMean))).toBe('Valid below 0.15 (kit limit).')
      expect(kitLimitHint(bare(ELISA_LOTS.highestNegative))).toBe('Valid below 0.17 (kit limit).')
      expect(kitLimitHint(bare(ELISA_LOTS.antigenPositive))).toBe('Valid above 0.9 (kit limit).')
      // Null precision with a unit, and a unit with null precision.
      expect(kitLimitHint({ ...ELISA_LOTS.negativeMean, displayDecimals: null })).toBe(
        'Valid below 0.15 OD (kit limit).',
      )
      expect(kitLimitHint({ ...ELISA_LOTS.antigenPositive, unit: null })).toBe(
        'Valid above 0.900 (kit limit).',
      )
    })

    it('labels a limit control with its lot’s unit, a numeric level with the test’s', () => {
      const [negativeMean] = controlsFor(Object.values(ELISA_LOTS), 'hiv_elisa', NOW)
      expect(controlLabel(negativeMean!, null)).toBe('Negative control mean (OD)')
      const [level1] = controlsFor(LOT_LIST, 'glucose', NOW)
      expect(controlLabel(level1!, 'mmol/L')).toBe('Level 1 (mmol/L)')
      const [positive] = controlsFor(LOT_LIST, 'dengue_igm', NOW)
      expect(controlLabel(positive!, 'mmol/L')).toBe('Positive control')
    })
  })

  it('names the run in save messages', () => {
    expect(asRead(qcRunSubject('Glucose', '2026-11-18T13:30:00Z'))).toBe(
      'the glucose QC run of 18 Nov 2026, 09:30',
    )
    expect(asRead(qcRunSubject('WBC', '2026-11-18T13:30:00Z'))).toBe(
      'the WBC QC run of 18 Nov 2026, 09:30',
    )
  })
})
