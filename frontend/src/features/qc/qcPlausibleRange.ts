import type { TestDefinition } from '@/api/entry'
import type { FormField, FormModel } from '@/features/forms/formModel'

/*
 * The plausible range of a numeric QC test's control readings (plan S2.16
 * unit b1, D69): the `minimum` and `maximum` of the value field in the test's
 * current form, both included, the same range the API refuses a reading
 * outside (QcPlausibleRange on the server). The browser checks it first and
 * gives the server's message word for word; the server's answer still counts
 * when the two disagree (a form changed since the page was opened).
 */

export interface QcPlausibleRange {
  minimum: number
  maximum: number
  /** The test's display name, e.g. "Glucose". */
  testName: string
  /** The value field's unit (`x-unit`), e.g. "mmol/L". */
  unit: string
  /** The value field's display precision (`x-decimals`). */
  decimals: number
}

const isMeasured = (field: FormField) =>
  (field.type === 'number' || field.type === 'integer') && !field.options

/**
 * The value field of a numeric test's form: the one named `value` (every
 * numeric form today), otherwise the only measured field with a unit.
 */
function valueField(model: FormModel): FormField | null {
  const measured = model.fields.filter(isMeasured)
  const named = measured.find((field) => field.name === 'value')
  if (named) return named
  const withUnit = measured.filter((field) => field.unit)
  return withUnit.length === 1 ? withUnit[0]! : null
}

/**
 * The range of a test's current form; null for a qualitative test, a form
 * that did not load, or a value field without both `minimum` and `maximum`.
 * The API names the value field in its configuration, which the browser does
 * not see: the field found here is trusted only when its `x-unit` and
 * `x-decimals` are the test's own unit and display decimals (which the server
 * takes from that configured field). Otherwise only the server checks it.
 */
export function qcPlausibleRangeOf(
  test: TestDefinition,
  model: FormModel | undefined,
): QcPlausibleRange | null {
  if (test.resultType !== 'numeric' || !model) return null
  const field = valueField(model)
  if (!field || field.minimum === undefined || field.maximum === undefined) return null
  const { unit, displayDecimals: decimals } = test
  if (!unit || decimals === null || field.unit !== unit || field.decimals !== decimals) return null
  if (field.minimum > field.maximum) return null
  return { minimum: field.minimum, maximum: field.maximum, testName: test.name, unit, decimals }
}

/** True if `minimum <= value <= maximum`. */
export function rangeContains(range: QcPlausibleRange, value: number): boolean {
  return value >= range.minimum && value <= range.maximum
}

const DECIMAL = /^(-?)(\d+)(?:\.(\d+))?(?:e([+-]?\d+))?$/i

/**
 * A bound as the server writes it: at least `decimals` decimals, more where the
 * bound has more (never rounded), plain digits (never "1e-7").
 */
export function boundText(value: number, decimals: number): string {
  const match = DECIMAL.exec(String(value))
  if (!match) return String(value)
  const [, sign = '', whole = '0', fraction = '', exponent = '0'] = match
  let digits = `${whole}${fraction}`.replace(/^0+(?=\d)/, '')
  let scale = fraction.length - Number(exponent)
  if (scale < 0) {
    digits += '0'.repeat(-scale)
    scale = 0
  }
  // Trailing zeros of the fraction do not count (the server strips them first).
  while (scale > 0 && digits.endsWith('0') && digits.length > 1) {
    digits = digits.slice(0, -1)
    scale -= 1
  }
  const target = Math.max(decimals, scale)
  digits += '0'.repeat(target - scale)
  const padded = digits.padStart(target + 1, '0')
  const integer = padded.slice(0, padded.length - target)
  const decimalsPart = padded.slice(padded.length - target)
  const negative = sign === '-' && /[1-9]/.test(digits)
  return `${negative ? '-' : ''}${integer}${target > 0 ? `.${decimalsPart}` : ''}`
}

/**
 * The test name inside the sentence, as the server writes it: its first word
 * kept as written when it has a capital after its first character ("HbA1c",
 * "MCV", "WBC count") or is longer than one character with no lower-case
 * letter ("T4", "B12"); otherwise with its first letter in lower case
 * ("glucose", a single "X" becomes "x").
 */
function sentenceName(name: string): string {
  const trimmed = javaStrip(name)
  if (trimmed === '' || keptAsWritten(trimmed)) return trimmed
  // The first UTF-16 unit, lower-cased as a string, as Java's `substring(0, 1).toLowerCase(ROOT)`.
  return `${trimmed.slice(0, 1).toLowerCase()}${trimmed.slice(1)}`
}

/**
 * True if the first word of the (stripped) name is kept as written: a capital
 * after its first character, or longer than one character with no lower-case
 * letter (the server's `keptAsWritten`).
 */
function keptAsWritten(trimmed: string): boolean {
  const end = trimmed.indexOf(' ')
  // Code points, as Java's `codePoints()`; `Uppercase` and `Lowercase` are the Unicode
  // properties behind Java's Character.isUpperCase and isLowerCase (Lu or Ll plus the
  // Other_Uppercase and Other_Lowercase characters).
  const firstWord = Array.from(end < 0 ? trimmed : trimmed.slice(0, end))
  const capitalAfterFirst = firstWord.slice(1).some((character) => /\p{Uppercase}/u.test(character))
  const noLowerCase =
    firstWord.length > 1 && !firstWord.some((character) => /\p{Lowercase}/u.test(character))
  return capitalAfterFirst || noLowerCase
}

/** Letters whose spoken names start with a vowel sound ("ay", "ee", "ef", "aitch", ...). */
const VOWEL_SOUND_LETTERS = 'AEFHILMNORSX'

/**
 * "a" or "an" as the name is read (S3.6 polish; the server's `article`): a
 * first word kept as written is an abbreviation read letter by letter ("an
 * HIV Ag/Ab ELISA", "an RPR", "an HbA1c", "a WBC count"); any other name takes
 * "an" before a, e, i and o ("an iron", "a glucose", "a urea").
 */
function article(name: string): string {
  if (name === '') return 'a'
  if (keptAsWritten(name)) {
    // Java's Character.toUpperCase of the first UTF-16 unit.
    const upper = name.charAt(0).toUpperCase()
    return upper.length === 1 && VOWEL_SOUND_LETTERS.includes(upper) ? 'an' : 'a'
  }
  // Java's Character.toLowerCase of the first UTF-16 unit: the first unit of the string mapping
  // ("İ" lower-cases to "i" plus a combining dot; Java's character mapping gives "i").
  const first = name.charAt(0).toLowerCase().charAt(0)
  return 'aeio'.includes(first) ? 'an' : 'a'
}

/**
 * Java's `String.strip()`: removes `Character.isWhitespace` characters at both
 * ends (Unicode space, line and paragraph separators and the ASCII controls
 * 9-13 and 28-31, but never a no-break space), unlike `String.prototype.trim`.
 */
function javaStrip(text: string): string {
  const space = String.raw`(?:(?![\u00A0\u2007\u202F])[\p{Zs}\p{Zl}\p{Zp}\t\n\u000B\f\r\u001C-\u001F])`
  return text.replace(new RegExp(`^${space}+|${space}+$`, 'gu'), '')
}

/** "Enter a glucose value between 0.5 and 60.0 mmol/L.", as the API says it. */
export function rangeMessage(range: QcPlausibleRange): string {
  const name = sentenceName(range.testName)
  return `Enter ${article(name)} ${name} value between ${boundText(range.minimum, range.decimals)} and ${boundText(range.maximum, range.decimals)} ${range.unit}.`
}

/** "Plausible range 0.5 to 60.0 mmol/L.": the hint under a control's field. */
export function rangeHint(range: QcPlausibleRange): string {
  return `Plausible range ${boundText(range.minimum, range.decimals)} to ${boundText(range.maximum, range.decimals)} ${range.unit}.`
}
