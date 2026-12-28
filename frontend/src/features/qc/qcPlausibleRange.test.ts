import { readFileSync } from 'node:fs'
import { join } from 'node:path'

import { describe, expect, it } from 'vitest'

import type { TestDefinition } from '@/api/entry'
import { buildFormModel } from '@/features/forms/formModel'
import { configuredForms } from '@/test/entryBackend'

import {
  qcPlausibleRangeOf,
  rangeContains,
  rangeHint,
  rangeMessage,
  type QcPlausibleRange,
} from './qcPlausibleRange'

/*
 * The QC plausible range in the browser (plan S2.16 unit b1, D69) must give
 * the server's message word for word. The vectors are read from the server's
 * own unit test (QcPlausibleRangeTest.java), so the two cannot drift: if that
 * file changes shape, the parsing below fails rather than passing on nothing.
 */

// Vitest runs from frontend/.
const JAVA_TEST = join(
  process.cwd(),
  '..',
  'backend/src/test/java/gy/gov/moh/nphrl/labplatform/qc/internal/QcPlausibleRangeTest.java',
)
const java = readFileSync(JAVA_TEST, 'utf8').replace(/\s+/g, ' ')

/** `new BigDecimal("0.5")`, `BigDecimal.ONE`, `BigDecimal.TEN`, `BigDecimal.ZERO` as a number. */
const BIG_DECIMAL = String.raw`(?:new BigDecimal\("([^"]+)"\)|BigDecimal\.(ONE|TEN|ZERO))`
const CONSTANTS: Readonly<Record<string, number>> = { ONE: 1, TEN: 10, ZERO: 0 }
const bigDecimal = (text: string | undefined, constant: string | undefined): number =>
  text !== undefined ? Number(text) : CONSTANTS[constant!]!

const RANGE = String.raw`new QcPlausibleRange\( ?${BIG_DECIMAL}, ?${BIG_DECIMAL}, ?"([^"]*)", ?"([^"]*)", ?(\d+)\)`

function rangeFrom(match: RegExpExecArray, at: number): QcPlausibleRange {
  return {
    minimum: bigDecimal(match[at], match[at + 1]),
    maximum: bigDecimal(match[at + 2], match[at + 3]),
    testName: match[at + 4]!,
    unit: match[at + 5]!,
    decimals: Number(match[at + 6]),
  }
}

/** The GLUCOSE constant of the Java test. */
function glucose(): QcPlausibleRange {
  const match = new RegExp(String.raw`GLUCOSE = ${RANGE};`).exec(java)
  if (!match) throw new Error('GLUCOSE not found in QcPlausibleRangeTest.java')
  return rangeFrom(match, 1)
}

/** Every `….message()).[as(…)].isEqualTo("…")` of the Java test, with its range. */
function messageVectors(): { range: QcPlausibleRange; expected: string }[] {
  const tail = String.raw` ?\.message\(\) ?\)(?: ?\.as\("[^"]*"\))? ?\.isEqualTo\("([^"]*)"\)`
  const vectors: { range: QcPlausibleRange; expected: string }[] = []
  for (const match of java.matchAll(new RegExp(`${RANGE}${tail}`, 'g'))) {
    vectors.push({ range: rangeFrom(match, 1), expected: match[8]! })
  }
  for (const match of java.matchAll(new RegExp(`GLUCOSE${tail}`, 'g'))) {
    vectors.push({ range: glucose(), expected: match[1]! })
  }
  return vectors
}

/** The `@CsvSource` rows of the bounds test: value, inside. */
function containsVectors(): { value: string; inside: boolean }[] {
  const source = /@CsvSource\(\{([^}]*)\}\) void bothBoundsAreIncludedAndComparedExactly/.exec(java)
  if (!source) throw new Error('the bounds vectors were not found')
  return [...source[1]!.matchAll(/"([^",]+), (true|false)"/g)].map((match) => ({
    value: match[1]!,
    inside: match[2] === 'true',
  }))
}

describe('the QC plausible range: the server’s vectors (QcPlausibleRangeTest.java)', () => {
  const messages = messageVectors()
  const bounds = containsVectors()

  it('finds every vector in the server’s test', () => {
    // Every message the Java test asserts is parsed here: none is skipped silently.
    expect(messages.length).toBe(java.match(/isEqualTo\("Enter /g)?.length)
    expect(messages.length).toBeGreaterThanOrEqual(14)
    expect(bounds.length).toBeGreaterThanOrEqual(9)
  })

  it.each(messages.map((vector) => [vector.expected, vector.range] as const))(
    'message: %s',
    (expected, range) => {
      expect(rangeMessage(range)).toBe(expected)
    },
  )

  it.each(bounds.map((vector) => [vector.value, vector.inside] as const))(
    'glucose %s inside: %s',
    (value, inside) => {
      expect(rangeContains(glucose(), Number(value))).toBe(inside)
    },
  )
})

describe('the QC plausible range: the browser’s own cases', () => {
  const range = (overrides: Partial<QcPlausibleRange>): QcPlausibleRange => ({
    minimum: 0.5,
    maximum: 60,
    testName: 'Glucose',
    unit: 'mmol/L',
    decimals: 1,
    ...overrides,
  })

  it('writes bounds in plain decimals, never in exponent form, and never rounded', () => {
    expect(rangeMessage(range({ minimum: 0.0000001, maximum: 1e21, decimals: 0 }))).toBe(
      'Enter a glucose value between 0.0000001 and 1000000000000000000000 mmol/L.',
    )
    expect(rangeMessage(range({ minimum: -1, maximum: 2.25, decimals: 1 }))).toBe(
      'Enter a glucose value between -1.0 and 2.25 mmol/L.',
    )
  })

  it('"an" before e, i and o as well as a; "a" before u and consonants', () => {
    expect(rangeMessage(range({ testName: 'Iron' }))).toMatch(/^Enter an iron value/)
    expect(rangeMessage(range({ testName: 'Osmolality' }))).toMatch(/^Enter an osmolality value/)
    expect(rangeMessage(range({ testName: 'Ethanol' }))).toMatch(/^Enter an ethanol value/)
    expect(rangeMessage(range({ testName: 'Urea' }))).toMatch(/^Enter a urea value/)
    // A one-letter first word has no capital after its first letter: lower-cased.
    expect(rangeMessage(range({ testName: 'A test' }))).toMatch(/^Enter an a test value/)
  })

  it('follows Java’s Unicode rules where JavaScript’s defaults differ (S2.16 review)', () => {
    // Other_Uppercase (a circled capital) counts as a capital, as in Character.isUpperCase: the
    // word is kept as written, so it is read letter by letter ("ex", hence "an", since S3.6).
    expect(rangeMessage(range({ testName: 'xⒷ test' }))).toMatch(/^Enter an xⒷ test value/)
    // Other_Lowercase (ª) counts as lower case, as in Character.isLowerCase: not all capitals.
    expect(rangeMessage(range({ testName: 'Bª test' }))).toMatch(/^Enter a bª test value/)
    // String.strip() keeps a no-break space (trim() would remove it); the G after it is kept.
    expect(rangeMessage(range({ testName: '\u00A0Glucose' }))).toMatch(
      /^Enter a \u00A0Glucose value/,
    )
    expect(rangeMessage(range({ testName: '\u2003Glucose\t' }))).toMatch(/^Enter a glucose value/)
    // The article from the first unit's character mapping: capital dotted I (U+0130) is "i" for Java.
    expect(rangeMessage(range({ testName: '\u0130nsulin' }))).toMatch(
      /^Enter an i\u0307nsulin value/,
    )
  })

  it('keeps a first word with a capital after its first letter as written', () => {
    expect(rangeMessage(range({ testName: 'HbA1c' }))).toMatch(/^Enter an HbA1c value/)
    expect(rangeMessage(range({ testName: 'MCV' }))).toMatch(/^Enter an MCV value/)
    expect(rangeMessage(range({ testName: 'ALT activity' }))).toMatch(
      /^Enter an ALT activity value/,
    )
    expect(rangeMessage(range({ testName: 'Dengue NS1 antigen' }))).toMatch(
      /^Enter a dengue NS1 antigen value/,
    )
  })

  it('reads an abbreviation letter by letter for its article (S3.6 polish)', () => {
    expect(rangeMessage(range({ testName: 'HIV Ag/Ab ELISA' }))).toMatch(
      /^Enter an HIV Ag\/Ab ELISA value/,
    )
    expect(rangeMessage(range({ testName: 'RPR titre' }))).toMatch(/^Enter an RPR titre value/)
    expect(rangeMessage(range({ testName: 'ELISA' }))).toMatch(/^Enter an ELISA value/)
    expect(rangeMessage(range({ testName: 'WBC count' }))).toMatch(/^Enter a WBC count value/)
    expect(rangeMessage(range({ testName: 'Creatinine' }))).toMatch(/^Enter a creatinine value/)
    // A one-letter first word is an ordinary word: "x" is not read "ex".
    expect(rangeMessage(range({ testName: 'X' }))).toMatch(/^Enter a x value/)
  })

  it('the hint under the field: the same bounds as the message', () => {
    expect(rangeHint(range({}))).toBe('Plausible range 0.5 to 60.0 mmol/L.')
    expect(rangeHint(range({ minimum: 10, maximum: 3000, unit: 'µmol/L', decimals: 0 }))).toBe(
      'Plausible range 10 to 3000 µmol/L.',
    )
  })
})

describe('the QC plausible range of a test’s current form', () => {
  const forms = configuredForms('haem-chem')
  const of = (code: string) => {
    const form = forms.find((candidate) => candidate.test.code === code)!
    return qcPlausibleRangeOf(form.test, buildFormModel(form.schema, form.ui))
  }

  it('reads minimum, maximum, x-unit and x-decimals of the value field (Haem/Chem forms)', () => {
    expect(of('glucose')).toEqual({
      minimum: 0.5,
      maximum: 60,
      testName: 'Glucose',
      unit: 'mmol/L',
      decimals: 1,
    })
    expect(rangeMessage(of('glucose')!)).toBe('Enter a glucose value between 0.5 and 60.0 mmol/L.')
    expect(rangeMessage(of('creatinine')!)).toBe(
      'Enter a creatinine value between 0.10 and 35.00 mg/dL.',
    )
    expect(rangeMessage(of('haemoglobin')!)).toBe(
      'Enter a haemoglobin value between 1.0 and 25.0 g/dL.',
    )
    expect(rangeMessage(of('wbc')!)).toBe(
      'Enter a white blood cell count value between 0.0 and 500.0 ×10⁹/L.',
    )
  })

  it('trusts the field found only when its unit and decimals are the test’s (else the server alone checks)', () => {
    const glucoseForm = forms.find((candidate) => candidate.test.code === 'glucose')!
    const model = buildFormModel(glucoseForm.schema, glucoseForm.ui)
    expect(qcPlausibleRangeOf(glucoseForm.test, model)).not.toBeNull()
    expect(qcPlausibleRangeOf({ ...glucoseForm.test, unit: 'mg/dL' }, model)).toBeNull()
    expect(qcPlausibleRangeOf({ ...glucoseForm.test, displayDecimals: 2 }, model)).toBeNull()
    expect(qcPlausibleRangeOf({ ...glucoseForm.test, unit: null }, model)).toBeNull()

    // A form whose only measured field is not called "value" and carries other decimals.
    const schema = {
      $schema: 'https://json-schema.org/draft/2020-12/schema',
      type: 'object',
      additionalProperties: false,
      required: ['reading'],
      properties: {
        reading: {
          type: 'number',
          title: 'Glucose (mmol/L)',
          minimum: 0.5,
          maximum: 60,
          'x-unit': 'mmol/L',
          'x-decimals': 2,
        },
      },
    }
    const ui = { version: 1, layout: [{ type: 'section', title: 'Result', fields: ['reading'] }] }
    expect(qcPlausibleRangeOf(glucoseForm.test, buildFormModel(schema, ui))).toBeNull()
    expect(
      qcPlausibleRangeOf({ ...glucoseForm.test, displayDecimals: 2 }, buildFormModel(schema, ui)),
    ).toEqual({ minimum: 0.5, maximum: 60, testName: 'Glucose', unit: 'mmol/L', decimals: 2 })
  })

  it('has no range for a qualitative test, a form not loaded, or a value field without both bounds', () => {
    const serology = configuredForms('serology')[0]!
    expect(
      qcPlausibleRangeOf(serology.test, buildFormModel(serology.schema, serology.ui)),
    ).toBeNull()
    const glucoseForm = forms.find((candidate) => candidate.test.code === 'glucose')!
    expect(qcPlausibleRangeOf(glucoseForm.test, undefined)).toBeNull()

    const test: TestDefinition = { ...glucoseForm.test }
    const schema = structuredClone(glucoseForm.schema) as {
      properties: { value: Record<string, unknown> }
    }
    delete schema.properties.value.maximum
    expect(qcPlausibleRangeOf(test, buildFormModel(schema, glucoseForm.ui))).toBeNull()
  })
})
