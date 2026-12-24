import { describe, expect, it } from 'vitest'

import { fieldErrorMessage } from './fieldMessages'
import type { FormField } from './formModel'

/*
 * The result form's out-of-range message (S3.6): one wording with the QC form
 * and the API's plausible-range message, which says what to do ("Enter a
 * creatinine value between 0.10 and 35.00 mg/dL.", the ui-standards copy
 * rule). Synthetic fields only.
 */

function numberField(overrides: Partial<FormField>): FormField {
  return {
    name: 'value',
    type: 'number',
    widget: 'number',
    label: 'Glucose (mmol/L)',
    noun: 'Glucose',
    required: true,
    unit: 'mmol/L',
    decimals: 1,
    minimum: 0.5,
    maximum: 60,
    ...overrides,
  }
}

describe('out-of-range wording, as the QC form says it (S3.6)', () => {
  it('says what to enter, between both limits, with the unit', () => {
    expect(fieldErrorMessage(numberField({}), 'maximum')).toBe(
      'Enter a glucose value between 0.5 and 60.0 mmol/L.',
    )
    expect(
      fieldErrorMessage(
        numberField({
          label: 'Creatinine (mg/dL)',
          noun: 'Creatinine',
          unit: 'mg/dL',
          decimals: 2,
          minimum: 0.1,
          maximum: 35,
        }),
        'minimum',
      ),
    ).toBe('Enter a creatinine value between 0.10 and 35.00 mg/dL.')
  })

  it('a number that is not a number reads the same as one out of range', () => {
    expect(fieldErrorMessage(numberField({}), 'type', { value: 'abc' })).toBe(
      'Enter a glucose value between 0.5 and 60.0 mmol/L.',
    )
  })

  it('"an" before a vowel, and never "value value"', () => {
    expect(
      fieldErrorMessage(
        numberField({
          label: 'Index value (ratio)',
          noun: 'Index value',
          unit: 'ratio',
          decimals: 2,
          minimum: 0,
          maximum: 50,
        }),
        'maximum',
      ),
    ).toBe('Enter an index value between 0.00 and 50.00.')
    expect(
      fieldErrorMessage(
        numberField({ label: 'Optical density (OD)', noun: 'Optical density', unit: 'OD' }),
        'maximum',
      ),
    ).toBe('Enter an optical density value between 0.5 and 60.0 OD.')
  })

  it('an acronym by the sound of its first letter', () => {
    expect(fieldErrorMessage(numberField({ noun: 'MCV', unit: 'fL' }), 'maximum')).toBe(
      'Enter an MCV value between 0.5 and 60.0 fL.',
    )
    expect(fieldErrorMessage(numberField({ noun: 'WBC', unit: 'fL' }), 'maximum')).toBe(
      'Enter a WBC value between 0.5 and 60.0 fL.',
    )
  })

  it('a whole-number field says so', () => {
    expect(
      fieldErrorMessage(
        numberField({
          type: 'integer',
          label: 'Days since symptom onset',
          noun: 'Days since symptom onset',
          unit: undefined,
          minimum: 0,
          maximum: 60,
        }),
        'maximum',
      ),
    ).toBe('Enter the days since symptom onset as a whole number between 0 and 60.')
  })

  it('one limit, or an exclusive one', () => {
    expect(fieldErrorMessage(numberField({ maximum: undefined }), 'minimum')).toBe(
      'Enter a glucose value of at least 0.5 mmol/L.',
    )
    expect(
      fieldErrorMessage(numberField({ minimum: undefined, exclusiveMinimum: 0 }), 'minimum'),
    ).toBe('Enter a glucose value above 0.0 and at most 60.0 mmol/L.')
    expect(
      fieldErrorMessage(numberField({ minimum: undefined, maximum: undefined }), 'type', {
        value: 'abc',
      }),
    ).toBe('Enter the glucose as a number in mmol/L.')
  })
})

/*
 * The vectors of QcPlausibleRangeTest.java (branch s3.6-polish-3-backend, S3.6
 * review): the field's name is cased and given its article exactly as the
 * API's plausible-range message does it, so the result form and the QC form
 * name a test alike. One difference is kept on purpose: the browser writes
 * thousands with a separator ("1,024"), as every number on the page; the API
 * writes "1024". "Index value" is the result form's own case (never "value
 * value"); the API has no such test.
 */
describe('the name and its article, as the API writes them (S3.6 review)', () => {
  const field = (noun: string, minimum: number, maximum: number, unit: string, decimals: number) =>
    numberField({ label: `${noun} (${unit})`, noun, unit, decimals, minimum, maximum })

  it.each([
    ['Glucose', 0.5, 60, 'mmol/L', 1, 'Enter a glucose value between 0.5 and 60.0 mmol/L.'],
    ['Creatinine', 0.1, 35, 'mg/dL', 2, 'Enter a creatinine value between 0.10 and 35.00 mg/dL.'],
    ['Urea', 1, 50, 'mmol/L', 1, 'Enter a urea value between 1.0 and 50.0 mmol/L.'],
    ['Sodium', 1, 10, 'mmol/L', 0, 'Enter a sodium value between 1 and 10 mmol/L.'],
    ['Albumin', 1, 10, 'g/L', 0, 'Enter an albumin value between 1 and 10 g/L.'],
    ['Iron', 50, 150, 'µg/dL', 0, 'Enter an iron value between 50 and 150 µg/dL.'],
    ['X', 1, 10, 'U', 0, 'Enter a x value between 1 and 10 U.'],
    ['WBC count', 1, 10, '×10⁹/L', 1, 'Enter a WBC count value between 1.0 and 10.0 ×10⁹/L.'],
    ['HbA1c', 3, 20, '%', 1, 'Enter an HbA1c value between 3.0 and 20.0 %.'],
    ['ALT activity', 5, 1000, 'U/L', 0, 'Enter an ALT activity value between 5 and 1,000 U/L.'],
    ['T4', 1, 300, 'nmol/L', 0, 'Enter a T4 value between 1 and 300 nmol/L.'],
    ['B12 level', 50, 2000, 'pg/mL', 0, 'Enter a B12 level value between 50 and 2,000 pg/mL.'],
    ['MCV', 50, 150, 'fL', 1, 'Enter an MCV value between 50.0 and 150.0 fL.'],
    [
      'HIV Ag/Ab ELISA',
      0,
      4,
      'OD',
      3,
      'Enter an HIV Ag/Ab ELISA value between 0.000 and 4.000 OD.',
    ],
    ['HIV', 0, 10, 'OD', 3, 'Enter an HIV value between 0.000 and 10.000 OD.'],
    ['ELISA', 0, 10, 'OD', 3, 'Enter an ELISA value between 0.000 and 10.000 OD.'],
    ['RPR titre', 1, 1024, 'dilution', 0, 'Enter an RPR titre value between 1 and 1,024 dilution.'],
    ['Index value', 0, 50, 'ratio', 2, 'Enter an index value between 0.00 and 50.00.'],
  ] as const)('%s → %s', (noun, minimum, maximum, unit, decimals, expected) => {
    expect(fieldErrorMessage(field(noun, minimum, maximum, unit, decimals), 'maximum')).toBe(
      expected,
    )
  })

  it('a whole-number field keeps the same casing: "the T4 dose", "the days since …"', () => {
    expect(
      fieldErrorMessage(
        numberField({ type: 'integer', noun: 'T4 dose', unit: undefined, minimum: 1, maximum: 9 }),
        'maximum',
      ),
    ).toBe('Enter the T4 dose as a whole number between 1 and 9.')
  })
})
