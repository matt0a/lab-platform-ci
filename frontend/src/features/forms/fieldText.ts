import { formatNumber } from '@/lib/format'

import { describePattern } from './fieldMessages'
import type { FormField, Range } from './formModel'

/*
 * Help and reference-range text for result-form fields (ui-standards: units,
 * plausible range and format in the help text; numbers at the field's
 * display precision).
 */

export type PatientSex = 'F' | 'M' | 'U'

const SEX_WORDS: Readonly<Record<'F' | 'M', string>> = { F: 'female', M: 'male' }

function decimalsOf(field: FormField): number {
  return field.type === 'integer' ? 0 : (field.decimals ?? 0)
}

export function formatFieldNumber(field: FormField, value: number): string {
  const written = String(value).split('.')[1]?.length ?? 0
  return formatNumber(value, Math.min(6, Math.max(decimalsOf(field), written)))
}

function unitSuffix(field: FormField): string {
  return field.unit && field.unit !== 'ratio' ? ` ${field.unit}` : ''
}

function rangeText(field: FormField, range: Range): string {
  return `${formatFieldNumber(field, range.low)} to ${formatFieldNumber(field, range.high)}`
}

/**
 * The reference range shown next to a numeric field. With ranges by sex it
 * shows both until the sample's sex is known, then the one that applies; for
 * sex unknown it says that no reference range applies (the backend sets no
 * LOW/HIGH flag then; critical limits still apply). Null when the field has none.
 */
export function referenceRangeText(field: FormField, sex?: PatientSex | null): string | null {
  const reference = field.referenceRange
  if (!reference) return null
  const unit = unitSuffix(field)
  if (reference.kind === 'common')
    return `Reference range ${rangeText(field, reference.range)}${unit}`
  if (sex === 'F' || sex === 'M') {
    const range = reference.ranges[sex]
    return range
      ? `Reference range (${SEX_WORDS[sex]}) ${rangeText(field, range)}${unit}`
      : `No reference range for ${SEX_WORDS[sex]} patients`
  }
  if (sex === 'U') return 'No reference range: the patient’s sex is not known'
  const parts = (['F', 'M'] as const).flatMap((key) => {
    const range = reference.ranges[key]
    return range ? [`${SEX_WORDS[key]} ${rangeText(field, range)}`] : []
  })
  return parts.length > 0 ? `Reference range ${parts.join(', ')}${unit}` : null
}

/** "only", as a word: a help sentence that limits when the field applies. */
const ONLY = /\bonly\b/i

/**
 * A disabled field's help, its note first, without the sentences of the help
 * that say the same thing again (S2.15b UI review): beside "Only for a
 * reactive result.", the RPR titre's "Reactive results only; leave empty for
 * non-reactive results." is dropped; beside "Not used for RDT.", "ELISA only;
 * leave empty for RDT." too. A sentence repeats the note when it says "only"
 * and names the note's choice. Other sentences stay.
 */
export function hintBesideNote(note: string, help: string | undefined): string {
  const choice =
    /^Only for an? (.+) \S+\.$/.exec(note)?.[1] ?? /^Not used for (.+)\.$/.exec(note)?.[1] ?? null
  const sentences = (help ?? '').split(/(?<=\.)\s+/).filter(Boolean)
  const kept = choice
    ? sentences.filter(
        (sentence) =>
          !(ONLY.test(sentence) && sentence.toLowerCase().includes(choice.toLowerCase())),
      )
    : sentences
  return [note, ...kept].join(' ')
}

/** Help text below the control: the description, then the plausible range, format or length. */
export function fieldHint(field: FormField): string | undefined {
  const parts: string[] = []
  if (field.description) parts.push(field.description)
  if (field.type === 'number' || field.type === 'integer') {
    const unit = unitSuffix(field)
    if (field.minimum !== undefined && field.maximum !== undefined) {
      parts.push(
        `Plausible range ${formatFieldNumber(field, field.minimum)} to ${formatFieldNumber(field, field.maximum)}${unit}.`,
      )
    }
    const critical = field.criticalRange
    if (critical && (critical.low !== undefined || critical.high !== undefined)) {
      const below =
        critical.low !== undefined ? `below ${formatFieldNumber(field, critical.low)}` : null
      const above =
        critical.high !== undefined ? `above ${formatFieldNumber(field, critical.high)}` : null
      parts.push(`Critical ${[below, above].filter(Boolean).join(' or ')}${unit}.`)
    }
  }
  if (field.type === 'string' && field.pattern) {
    const described = describePattern(field.pattern)
    if (described) parts.push(`Use ${described}.`)
  }
  if (field.type === 'string' && field.maxLength !== undefined && !field.pattern) {
    parts.push(`Up to ${formatNumber(field.maxLength)} characters.`)
  }
  if (field.widget === 'textarea') parts.push('Press Shift and Enter for a new line.')
  return parts.length > 0 ? parts.join(' ') : undefined
}

/** The reference range that applies for this sex, if any. */
function applicableRange(field: FormField, sex?: PatientSex | null): Range | null {
  const reference = field.referenceRange
  if (!reference) return null
  if (reference.kind === 'common') return reference.range
  return sex === 'F' || sex === 'M' ? (reference.ranges[sex] ?? null) : null
}

/**
 * Shown next to a numeric value while it is typed (S1.13b): "Above reference
 * range", "Below critical limit", … as text, never colour alone. Null for a
 * value within range, not yet a number, or outside the plausible range (the
 * form says that when it is saved). Critical limits are strict, reference
 * ranges inclusive, as the backend flags them.
 */
export function rangeStatus(
  field: FormField,
  value: unknown,
  sex?: PatientSex | null,
): string | null {
  if (typeof value !== 'number' || !Number.isFinite(value)) return null
  if (field.minimum !== undefined && value < field.minimum) return null
  if (field.maximum !== undefined && value > field.maximum) return null
  const critical = field.criticalRange
  if (critical?.high !== undefined && value > critical.high) return 'Above critical limit'
  if (critical?.low !== undefined && value < critical.low) return 'Below critical limit'
  const range = applicableRange(field, sex)
  if (range && value > range.high) return 'Above reference range'
  if (range && value < range.low) return 'Below reference range'
  return null
}
