import { joinAnd, lowerNoun, pluralOf } from './fieldMessages'
import {
  lettersOf,
  shortOptionLabel,
  type FormField,
  type FormShape,
  type KeptValues,
} from './formModel'

/*
 * Words for repeatable groups (plan S3b.5): what happens to values that are
 * not saved and how to keep them, the entry count, and one line per saved
 * entry. Option labels read in lower case mid-sentence; acronyms (ESBL, CRE,
 * MRSA, VRE) and organism names keep their capitals.
 */

/*
 * An isolate's susceptibility results (plan S3b.13, "Renderer"; texts as pinned there).
 * Results only: no text here names an antibiotic as a choice or ranks one (D51, D71, D73, D75).
 */

/** The choices of every antibiotic row, in this order; "Not tested" ("") sends nothing. */
export const LETTER_CHOICES: readonly { value: string; label: string }[] = [
  { value: 'S', label: 'S' },
  { value: 'I', label: 'I' },
  { value: 'R', label: 'R' },
  { value: '', label: 'Not tested' },
]

/** Shown instead of the rows while no organism is chosen. */
export const NO_ORGANISM_TEXT = 'Choose the organism first.'

/** Shown instead of the rows for an organism whose group has no panel. */
export const NO_PANEL_TEXT = 'There is no antibiotic panel for this organism.'

/** After an organism change cleared letters that are not rows for the new organism. */
export const CLEARED_LETTERS_NOTE =
  "Susceptibility results for antibiotics not on this organism's panel were cleared."

/** After the code of an antibiotic recorded for urine isolates only. */
export const URINE_ONLY_TEXT = '(urine isolates)'

/** "1 isolate", "2 isolates". */
export function countOf(count: number, noun: string): string {
  return `${count} ${count === 1 ? noun : pluralOf(noun)}`
}

/** "MRSA and inducible clindamycin resistance": the first label starts the sentence. */
function labelList(labels: readonly string[], first = true): string {
  return joinAnd(labels.map((label, index) => (first && index === 0 ? label : lowerNoun(label))))
}

/**
 * Ticked values of an entry that will not be saved, and how to keep them:
 * "MRSA does not apply to Enterococcus faecalis and will not be saved.
 * Choose Staphylococcus aureus again to keep it." or "CRE will not be saved
 * until “Resistance screen complete” is ticked." Null when nothing is kept.
 */
export function keptNote(kept: readonly KeptValues[]): string | null {
  const sentences = kept.map(({ labels, reason }) => {
    const one = labels.length === 1
    const subject = labelList(labels)
    if (reason.kind === 'not-allowed') {
      return reason.until
        ? `${subject} will not be saved until ${reason.until}.`
        : `${subject} will not be saved.`
    }
    const keep = reason.from ? ` Choose ${reason.from} again to keep ${one ? 'it' : 'them'}.` : ''
    return reason.to
      ? `${subject} ${one ? 'does' : 'do'} not apply to ${reason.to} and will not be saved.${keep}`
      : `${subject} will not be saved until the ${lowerNoun(reason.noun)} is chosen.${keep}`
  })
  return sentences.length > 0 ? sentences.join(' ') : null
}

/**
 * Entries kept, not saved, while the group is switched off, and how to use
 * them: "These 2 isolates will not be saved with this culture result. Choose
 * “Organism isolated” to use them."
 */
export function groupKeptNote(
  count: number,
  itemLabel: string,
  choice: { field: FormField; label: string } | null,
): string {
  const item = lowerNoun(itemLabel)
  const subject =
    count === 1
      ? `This ${item} will not be saved`
      : `These ${count} ${pluralOf(item)} will not be saved`
  if (!choice) return `${subject}.`
  return `${subject} with this ${lowerNoun(choice.field.noun)}. Choose “${choice.label}” to use ${count === 1 ? 'it' : 'them'}.`
}

/** "3 isolates entered. A result can have up to 3." */
export function fullGroupNote(count: number, max: number, itemLabel: string): string {
  return `${countOf(count, lowerNoun(itemLabel))} entered. A result can have up to ${max}.`
}

/** "Resistance screen complete" → "resistance screen not complete". */
function negated(label: string): string {
  const words = lowerNoun(label).split(' ')
  if (words.length < 2) return `not ${words.join(' ')}`
  return [...words.slice(0, -1), 'not', words[words.length - 1]].join(' ')
}

/** One part of a saved entry in words, and whether it follows a semicolon (a list). */
function entryPart(field: FormField, value: unknown): { text: string; list: boolean } | null {
  if (field.widget === 'panel') {
    // Counted, never named: an antibiotic's name appears only in its row label (D51, S3b.13).
    const count = Object.values(lettersOf(value)).filter((letter) => letter !== '').length
    return count > 0 ? { text: `${lowerNoun(field.noun)} recorded: ${count}`, list: true } : null
  }
  if (field.widget === 'checkboxes') {
    if (!Array.isArray(value)) return null
    // "Resistance phenotypes detected" → "detected: MRSA, inducible clindamycin resistance".
    const last = lowerNoun(field.noun).split(' ').pop() ?? ''
    const labels = value
      .filter((item): item is string => typeof item === 'string')
      .map((item) => lowerNoun(shortOptionLabel(field, item)))
    return {
      text: labels.length > 0 ? `${last}: ${labels.join(', ')}` : `none ${last}`,
      list: true,
    }
  }
  if (typeof value === 'boolean') {
    return { text: value ? lowerNoun(field.label) : negated(field.label), list: false }
  }
  if (typeof value === 'string' || typeof value === 'number') {
    const option = field.options?.find((candidate) => candidate.value === value)
    return { text: option ? option.label : String(value), list: false }
  }
  return null
}

/**
 * One saved entry in a line: "Klebsiella pneumoniae, resistance screen
 * complete; detected: ESBL, CRE." or "Escherichia coli, resistance screen
 * not complete; susceptibility results recorded: 3." The entry's fields in
 * form order, coded values in words.
 */
export function entrySummary(item: FormShape, entry: Readonly<Record<string, unknown>>): string {
  let line = ''
  for (const field of item.fields) {
    if (!(field.name in entry)) continue
    const part = entryPart(field, entry[field.name])
    if (!part) continue
    line = line === '' ? part.text : `${line}${part.list ? '; ' : ', '}${part.text}`
  }
  return line === '' ? 'Nothing entered.' : `${line}.`
}
