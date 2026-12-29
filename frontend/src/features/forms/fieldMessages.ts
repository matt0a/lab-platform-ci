import { formatNumber } from '@/lib/format'

import type { FormField } from './formModel'

/*
 * Plain error messages for result-form fields (ui-standards copy rules: say
 * what is wrong and how to fix it, sentence case, a full stop, never the
 * submitted value). The same message is used for an Ajv error and for the
 * backend's field error with the same keyword, so the user reads one wording.
 */

/** Shown for a property that is not part of the form; its name is never echoed. */
export const UNKNOWN_FIELD_MESSAGE =
  'The form sent a field that is not part of it. Reload the page and enter the result again.'

/** "Glucose" stays a sentence start; mid-sentence it is "glucose", but "WBC" keeps its capitals. */
export function lowerNoun(noun: string): string {
  const firstWord = noun.split(/\s+/)[0] ?? ''
  if (/[A-Z].*[A-Z]/.test(firstWord)) return noun
  return noun.charAt(0).toLowerCase() + noun.slice(1)
}

/** Units that are not shown after a number ("from 0 to 50", not "from 0 to 50 ratio"). */
const DIMENSIONLESS_UNITS = new Set(['ratio'])

function number(field: FormField, value: number): string {
  const decimals = field.type === 'integer' ? 0 : (field.decimals ?? 0)
  // Keep extra decimals of the limit itself (a limit of 0.25 with 1 decimal stays 0.25).
  const written = String(value).split('.')[1]?.length ?? 0
  return formatNumber(value, Math.min(6, Math.max(decimals, written)))
}

/*
 * The range message names the field as the API's plausible-range message
 * names a QC test (QcPlausibleRange.java, S3.6 review), so the two forms
 * read alike: the same first-word rule decides both the casing and the article.
 */

/**
 * True if the first word of the (stripped) name is kept as written: it has an
 * upper-case letter after its first character ("WBC", "HbA1c", "MCV"), or is
 * longer than one character with no lower-case letter ("T4", "B12", "CO2").
 * Code points and the Unicode Uppercase and Lowercase properties, as Java's
 * `Character.isUpperCase` and `isLowerCase`.
 */
function keptAsWritten(trimmed: string): boolean {
  const end = trimmed.indexOf(' ')
  const firstWord = Array.from(end < 0 ? trimmed : trimmed.slice(0, end))
  const capitalAfterFirst = firstWord.slice(1).some((character) => /\p{Uppercase}/u.test(character))
  const noLowerCase =
    firstWord.length > 1 && !firstWord.some((character) => /\p{Lowercase}/u.test(character))
  return capitalAfterFirst || noLowerCase
}

/**
 * Java's `String.strip()`: removes `Character.isWhitespace` characters at both
 * ends (never a no-break space), unlike `String.prototype.trim`.
 */
function javaStrip(text: string): string {
  const space = String.raw`(?:(?![\u00A0\u2007\u202F])[\p{Zs}\p{Zl}\p{Zp}\t\n\u000B\f\r\u001C-\u001F])`
  return text.replace(new RegExp(`^${space}+|${space}+$`, 'gu'), '')
}

/** The name inside the sentence: "glucose", but "WBC count", "HbA1c", "T4", "B12 level" as written. */
function sentenceName(name: string): string {
  const trimmed = javaStrip(name)
  if (trimmed === '' || keptAsWritten(trimmed)) return trimmed
  return `${trimmed.slice(0, 1).toLowerCase()}${trimmed.slice(1)}`
}

/** Letters whose spoken names start with a vowel sound ("ay", "ee", "ef", "aitch", ...). */
const VOWEL_SOUND_LETTERS = 'AEFHILMNORSX'

/**
 * "a" or "an" before a name as `sentenceName` writes it, as it is read: a first
 * word kept as written is read letter by letter ("an HbA1c", "an MCV", "an
 * RPR", "a WBC", "a T4"); any other name takes "an" before a, e, i or o ("an
 * iron", "an index value", "a glucose", "a urea").
 */
function article(name: string): string {
  if (name === '') return 'a'
  const first = name.charAt(0)
  if (keptAsWritten(name)) return VOWEL_SOUND_LETTERS.includes(first.toUpperCase()) ? 'an' : 'a'
  return 'aeio'.includes(first.toLowerCase()) ? 'an' : 'a'
}

/**
 * Out of range, or not a number (S3.6): one wording with the QC form and the
 * API's plausible-range message, which says what to do: "Enter a glucose value
 * between 0.5 and 60.0 mmol/L.", "Enter an index value between 0.00 and
 * 50.00." A whole-number field says so: "Enter the days since symptom onset as
 * a whole number between 0 and 60."
 */
function rangeMessage(field: FormField): string {
  const unit = field.unit && !DIMENSIONLESS_UNITS.has(field.unit) ? ` ${field.unit}` : ''
  const low = field.minimum ?? field.exclusiveMinimum
  const high = field.maximum ?? field.exclusiveMaximum
  let bounds = ''
  if (low !== undefined && high !== undefined) {
    bounds =
      field.minimum !== undefined && field.maximum !== undefined
        ? `between ${number(field, low)} and ${number(field, high)}`
        : `${field.minimum !== undefined ? 'of at least' : 'above'} ${number(field, low)} and ${field.maximum !== undefined ? 'at most' : 'below'} ${number(field, high)}`
  } else if (low !== undefined) {
    bounds = `${field.minimum !== undefined ? 'of at least' : 'above'} ${number(field, low)}`
  } else if (high !== undefined) {
    bounds = `${field.maximum !== undefined ? 'of at most' : 'below'} ${number(field, high)}`
  }
  const noun = sentenceName(field.noun)
  if (field.type === 'integer') {
    return `Enter the ${noun} as a whole number${bounds ? ` ${bounds}` : ''}${unit}.`
  }
  if (!bounds) return `Enter the ${noun} as a number${unit ? ` in${unit}` : ''}.`
  // "Index value" is already a value: "an index value", not "an index value value".
  const valueNoun = /(^|\s)value$/i.test(noun) ? noun : `${noun} value`
  return `Enter ${article(valueNoun)} ${valueNoun} ${bounds}${unit}.`
}

const CHARACTER_CLASS_PARTS: readonly [string, string][] = [
  ['A-Z', 'capital letters'],
  ['a-z', 'small letters'],
  ['0-9', 'digits'],
  ['-', 'hyphens'],
  ['_', 'underscores'],
]

function joinWords(words: readonly string[]): string {
  if (words.length <= 1) return words.join('')
  return `${words.slice(0, -1).join(', ')} or ${words[words.length - 1]}`
}

/**
 * A plain description of simple patterns like `^[A-Z0-9-]{3,20}$`
 * ("3 to 20 capital letters, digits or hyphens"); null for anything else.
 */
export function describePattern(pattern: string): string | null {
  const match = /^\^\[([^\]]+)\]\{(\d+),(\d+)\}\$$/.exec(pattern)
  if (!match) return null
  let rest = match[1]!
  const words: string[] = []
  for (const [part, word] of CHARACTER_CLASS_PARTS) {
    if (rest.includes(part)) {
      words.push(word)
      rest = rest.replace(part, '')
    }
  }
  if (rest !== '' || words.length === 0) return null
  const [min, max] = [match[2], match[3]]
  return `${min === max ? min : `${min} to ${max}`} ${joinWords(words)}`
}

function hasChoices(field: FormField): boolean {
  return field.options !== undefined
}

export interface MessageContext {
  /** The submitted value, when known (never shown; only its shape is used). */
  value?: unknown
  /** What the field must be left empty for, e.g. "RDT" (`forbiddenFor`). */
  forbiddenFor?: string | null
  /** The one choice that makes the field required (`requiredWhen`), for "leave empty unless …". */
  requiredWhen?: string | null
  /** A multi-select with `x-eligible-groups`: the noun of the field that decides them ("Organism"). */
  appliesTo?: string | null
  /** Ticked values that do not apply, by short label ("VRE"), for "VRE does not apply to …". */
  notApplying?: readonly string[] | null
  /** The chosen value they do not apply to, in words ("Staphylococcus aureus"). */
  chosen?: string | null
  /** The checkbox that allows the field, by label ("Resistance screen complete"). */
  unlockedBy?: string | null
}

const DECIMAL_COMMA = /^[+-]?\d+,\d+$/

/** "ESBL", "ESBL and CRE", "ESBL, CRE and MBL". */
export function joinAnd(words: readonly string[]): string {
  if (words.length <= 1) return words.join('')
  return `${words.slice(0, -1).join(', ')} and ${words[words.length - 1]}`
}

/** "isolate" → "isolates" (the item labels are regular nouns). */
export function pluralOf(noun: string): string {
  return noun.endsWith('s') ? noun : `${noun}s`
}
const plural = pluralOf

/** Leave-empty wording: for a choice ("for RDT"), unless another choice is made, or plain. */
function leaveEmpty(noun: string, context: MessageContext): string {
  if (context.forbiddenFor) return `Leave the ${noun} empty for ${context.forbiddenFor}.`
  if (context.requiredWhen) return `Leave the ${noun} empty unless ${context.requiredWhen}.`
  return `Leave the ${noun} empty for this result.`
}

/** A multi-select (ticked values of a list). */
function multiSelectMessage(field: FormField, keyword: string, context: MessageContext): string {
  const noun = lowerNoun(field.noun)
  const notApplying = context.notApplying ?? []
  // Named when known: "VRE does not apply to Staphylococcus aureus. Untick it."
  // Labels after the first read in lower case ("MRSA and inducible clindamycin resistance").
  const listed = joinAnd(
    notApplying.map((label, index) => (index === 0 ? label : lowerNoun(label))),
  )
  const named =
    notApplying.length > 0 && context.chosen
      ? `${listed} ${notApplying.length === 1 ? 'does' : 'do'} not apply to ${context.chosen}. Untick ${notApplying.length === 1 ? 'it' : 'them'}.`
      : null
  const applying = context.appliesTo
    ? `Tick only the options that apply to the ${lowerNoun(context.appliesTo)}.`
    : null
  switch (keyword) {
    case 'required':
    case 'minItems':
    case 'type':
      return `Tick the ${noun}, or leave them all unticked if none.`
    case 'uniqueItems':
      return `Tick each of the ${noun} only once.`
    case 'enum':
    case 'const':
      return named ?? applying ?? `Tick only the ${noun} shown.`
    case 'maxItems':
      return (
        named ?? applying ?? `Tick at most ${formatNumber(field.maxItems ?? 0)} of the ${noun}.`
      )
    case 'false':
      return context.unlockedBy
        ? `Untick the ${noun}, or tick “${context.unlockedBy}”.`
        : leaveEmpty(noun, context)
    default:
      return `${field.noun} is not valid. Check the values and try again.`
  }
}

/** A repeatable group (entries such as isolates). */
function groupMessage(field: FormField, keyword: string, context: MessageContext): string {
  const item = lowerNoun(field.itemLabel ?? field.noun)
  switch (keyword) {
    case 'required':
    case 'minItems':
      return (field.minItems ?? 1) > 1
        ? `Add at least ${formatNumber(field.minItems ?? 1)} ${plural(item)}.`
        : `Add at least one ${item}.`
    case 'maxItems':
      return `Record at most ${formatNumber(field.maxItems ?? 0)} ${plural(item)}.`
    case 'false':
      return leaveEmpty(plural(item), context)
    default:
      return `The ${plural(item)} could not be read. Enter them again.`
  }
}

/** What to do about susceptibility results the form cannot show as they were sent. */
const RELOAD = 'Reload the page and enter the result again.'

/**
 * Susceptibility results as a whole (plan S3b.13). The form never sends them
 * for an organism without a panel, so a refusal means the page and the server
 * disagree about the form.
 */
function panelMessage(field: FormField, keyword: string): string {
  if (keyword === 'false') return `There is no antibiotic panel for this organism. ${RELOAD}`
  return `The ${lowerNoun(field.noun)} could not be read. ${RELOAD}`
}

/**
 * One antibiotic of susceptibility results, named by its code only: a full
 * antibiotic name appears only in its row label (D51, plan S3b.13 "D51 scans").
 */
function letterMessage(field: FormField, keyword: string): string {
  if (keyword === 'false') {
    return `${field.noun} is not on the antibiotic panel for this organism. ${RELOAD}`
  }
  return `Choose S, I, R or Not tested for ${field.noun}.`
}

/** The message for one failed keyword on one field (backend and Ajv keyword names). */
export function fieldErrorMessage(
  field: FormField,
  keyword: string,
  context: MessageContext = {},
): string {
  if (field.memberOf) return letterMessage(field, keyword)
  if (field.widget === 'panel') return panelMessage(field, keyword)
  if (field.widget === 'checkboxes') return multiSelectMessage(field, keyword, context)
  if (field.widget === 'group') return groupMessage(field, keyword, context)
  const noun = lowerNoun(field.noun)
  const unit = field.unit && !DIMENSIONLESS_UNITS.has(field.unit) ? field.unit : null
  if (field.type === 'boolean' && (keyword === 'required' || keyword === 'type')) {
    return `Tick or leave unticked “${field.label}”.`
  }
  switch (keyword) {
    case 'required':
      if (hasChoices(field)) return `Choose the ${noun}.`
      if ((field.type === 'number' || field.type === 'integer') && unit) {
        return `Enter the ${noun} result in ${unit}.`
      }
      return `Enter the ${noun}.`
    case 'enum':
    case 'const':
      if (field.widget === 'radio') return `Choose the ${noun} from the options shown.`
      if (field.widget === 'select') return `Choose the ${noun} from the list.`
      return `${field.noun} is not one of the allowed values.`
    case 'type':
      if (typeof context.value === 'string' && DECIMAL_COMMA.test(context.value.trim())) {
        return `${field.noun}: use a full stop for decimals, for example 5.4.`
      }
      if (field.type === 'number' || field.type === 'integer') return rangeMessage(field)
      if (hasChoices(field)) return `Choose the ${noun}.`
      return `Enter the ${noun} as text.`
    case 'minimum':
    case 'maximum':
    case 'exclusiveMinimum':
    case 'exclusiveMaximum':
      return rangeMessage(field)
    case 'multipleOf':
      return `${field.noun} has too many decimal places.`
    case 'maxLength':
      return `${field.noun} must be ${formatNumber(field.maxLength ?? 0)} characters or fewer.`
    case 'minLength':
      return `${field.noun} must be at least ${formatNumber(field.minLength ?? 0)} characters.`
    case 'pattern': {
      const described = field.pattern ? describePattern(field.pattern) : null
      return described
        ? `${field.noun} must be ${described}.`
        : `${field.noun} is not in the expected format.`
    }
    case 'false':
      return leaveEmpty(noun, context)
    case 'format':
      return `Enter a real date for ${noun}.`
    default:
      return `${field.noun} is not valid. Check the value and try again.`
  }
}

/**
 * The backend's fixed field-error texts (ResultService.fieldError) back to the
 * keyword they stand for, so a server error on `attributes/<field>` reads the
 * same as the browser's own check.
 */
const SERVER_MESSAGE_KEYWORDS: Readonly<Record<string, string>> = {
  'is required': 'required',
  'contains a field that is not part of this form': 'additionalProperties',
  'has the wrong type': 'type',
  'is below the lowest plausible value': 'minimum',
  'is above the highest plausible value': 'maximum',
  'is not one of the allowed values': 'enum',
  'is too long': 'maxLength',
  'is too short': 'minLength',
  'has the wrong format': 'pattern',
  'must be left empty for this result': 'false',
  'has too many decimal places': 'multipleOf',
  // Lists (S3b.4): a multi-select or a repeatable group.
  'lists the same value more than once': 'uniqueItems',
  'has too many entries': 'maxItems',
  'needs at least one entry': 'minItems',
}

export function keywordOfServerMessage(message: string): string | null {
  return SERVER_MESSAGE_KEYWORDS[message.trim().replace(/\.$/, '')] ?? null
}
