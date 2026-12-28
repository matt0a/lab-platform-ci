import type { AntibioticReference, Result } from '@/api/entry'
import {
  groupingField,
  isUrineOnly,
  lettersOf,
  panelRows,
  shortOptionLabel,
  type FormField,
  type FormModel,
} from '@/features/forms/formModel'
import { entrySummary } from '@/features/forms/groupText'
import { STATUS_API, type StatusKey } from '@/features/results/resultsSearch'
import { formatNumber, inPeriod } from '@/lib/format'

/*
 * How a stored result reads in the table and the detail page: numbers with
 * their unit and the test's display decimals, coded results in words from the
 * form's `x-enum-labels`, flags and status as text. Never colour alone.
 */

/** Abnormal flags in words (API codes LOW, HIGH, CRITICAL_LOW, CRITICAL_HIGH). */
export const FLAG_LABELS: Readonly<Record<string, string>> = {
  LOW: 'Low',
  HIGH: 'High',
  CRITICAL_LOW: 'Critical low',
  CRITICAL_HIGH: 'Critical high',
}

export function flagLabel(flag: string): string {
  return FLAG_LABELS[flag] ?? flag
}

/** Critical flags in the error colour, the others in the warning colour; the text says which. */
export function flagVariant(flag: string): 'error' | 'warning' {
  return flag.startsWith('CRITICAL') ? 'error' : 'warning'
}

export const STATUS_LABELS: Readonly<Record<Result['status'], string>> = {
  ENTERED: 'Entered',
  VERIFIED: 'Verified',
}

/** Decimals for a number shown without a configured precision: whole numbers stay whole. */
function fallbackDecimals(value: number): number {
  return Number.isInteger(value) ? 0 : 2
}

/** The display text of a coded value from any field of the form, or null. */
export function optionLabel(model: FormModel | null, value: string | number): string | null {
  for (const field of model?.fields ?? []) {
    const option = field.options?.find((candidate) => candidate.value === value)
    if (option) return option.label
  }
  return null
}

/**
 * The result in words: a measured value with its unit, or the interpretation
 * with its titre or index ("Reactive 1:8", "Positive, index value 2.45"). Used
 * by the saved notice and by the check's list (Amendment 8).
 */
export function resultText(
  result: Result,
  model: FormModel | null,
  decimals: number | null,
): string | null {
  if (result.resultType === 'numeric') {
    if (result.valueNumeric === null) return null
    const unit = result.unit ? ` ${result.unit}` : ''
    return `${formatNumber(result.valueNumeric, decimals ?? 0)}${unit}`
  }
  if (!result.interpretation) return null
  const interpretation = optionLabel(model, result.interpretation) ?? result.interpretation
  if (result.valueNumeric === null) return interpretation
  const titre = optionLabel(model, result.valueNumeric)
  if (titre) return `${interpretation} ${titre}`
  const indexField = model?.fields.find(
    (field) => (field.type === 'number' || field.type === 'integer') && !field.options,
  )
  const decimalsOfIndex = indexField?.decimals ?? 2
  return indexField
    ? `${interpretation}, ${indexField.noun.toLowerCase()} ${formatNumber(result.valueNumeric, decimalsOfIndex)}`
    : interpretation
}

/** A free numeric field of a qualitative form (the index value), if any. */
function indexField(model: FormModel | null): FormField | undefined {
  return model?.fields.find(
    (field) => (field.type === 'number' || field.type === 'integer') && !field.options,
  )
}

export interface ResultValue {
  /** The number or titre as shown ("7.20", "1:8"), or null when there is none. */
  value: string | null
  /** Its unit ("mmol/L", "ratio"), or null. */
  unit: string | null
}

/**
 * The measured value of a result. Numeric tests: `valueNumeric` with the
 * test's display decimals and unit. Qualitative tests: the titre ("1:8") or
 * the index value with the form field's unit; nothing when there is neither.
 */
export function resultValue(
  result: Result,
  model: FormModel | null,
  decimals: number | null,
): ResultValue {
  const number = result.valueNumeric
  if (result.resultType === 'numeric') {
    if (number === null) return { value: result.valueText, unit: null }
    return {
      value: formatNumber(number, decimals ?? fallbackDecimals(number)),
      unit: result.unit,
    }
  }
  if (number === null) return { value: null, unit: null }
  const titre = optionLabel(model, number)
  if (titre) return { value: titre, unit: null }
  const field = indexField(model)
  return {
    value: formatNumber(number, field?.decimals ?? fallbackDecimals(number)),
    unit: field?.unit ?? result.unit,
  }
}

/** The coded interpretation in words ("Positive", "Non-reactive"); the code if the form has no label. */
export function interpretationText(result: Result, model: FormModel | null): string | null {
  if (!result.interpretation) return null
  return optionLabel(model, result.interpretation) ?? result.interpretation
}

/**
 * What to call the interpretation on the result page: the label of the form
 * field that holds it ("Culture result"), unless that label is the bare
 * "Result", which the "Result" section already says; then "Interpretation".
 */
export function interpretationLabel(result: Result, model: FormModel | null): string {
  const field = model?.fields.find(
    (candidate) =>
      candidate.options?.some((option) => option.value === result.interpretation) &&
      result.attributes[candidate.name] === result.interpretation,
  )
  return field && field.label !== 'Result' ? field.label : 'Interpretation'
}

/**
 * "No Glucose results received in 18 Oct – 16 Nov 2026 have the status
 * Entered. Choose another time range or show all tests and statuses." Worded
 * as the dashboards' empty states (S3.6): "in" a range, "on" a single day, and
 * "Choose another time range"; the status comes last, by the name the Status
 * column shows, so it never sits beside "received" (S3.6 browser review).
 */
export function emptyRangeText(
  testName: string | undefined,
  status: StatusKey | undefined,
  rangeLabel: string,
): string {
  const subject = testName ? `${testName} results` : 'results'
  const withStatus = status ? ` have the status ${STATUS_LABELS[STATUS_API[status]]}` : ''
  const advice =
    testName || status
      ? 'Choose another time range or show all tests and statuses.'
      : 'Choose another time range.'
  return `No ${subject} received ${inPeriod(rangeLabel)}${withStatus}. ${advice}`
}

export interface AttributeRow {
  /** The field's label with its unit in brackets, or the property name for a field the form no longer has. */
  label: string
  text: string
}

/** One entered value in words: option labels, numbers with the field's decimals and unit. */
function attributeText(field: FormField | undefined, value: unknown): string {
  if (value === null || value === undefined || value === '') return 'Not entered'
  if (typeof value === 'boolean') return value ? 'Yes' : 'No'
  // A multi-select (an isolate's phenotypes): short labels, or "None" for an empty list.
  if (field?.widget === 'checkboxes' && Array.isArray(value)) {
    if (value.length === 0) return 'None'
    return value
      .map((item) => (typeof item === 'string' ? shortOptionLabel(field, item) : String(item)))
      .join(', ')
  }
  if (typeof value === 'string' || typeof value === 'number') {
    const option = field?.options?.find((candidate) => candidate.value === value)
    if (option) return option.label
    if (typeof value === 'number' && Number.isFinite(value)) {
      const text = formatNumber(value, field?.decimals ?? fallbackDecimals(value))
      return field?.unit ? `${text} ${field.unit}` : text
    }
    return String(value)
  }
  return JSON.stringify(value)
}

/**
 * The values entered on the result form, in the form's field order, then any
 * property the current form does not have (a result entered on an older version).
 * A repeatable group is left out (it has its own table, `groupTables`), and so
 * is the field holding the result's `interpretation`, which the page already
 * shows as the result.
 */
export function attributeRows(
  attributes: Readonly<Record<string, unknown>>,
  model: FormModel | null,
  interpretation: string | null = null,
): AttributeRow[] {
  const fields = model?.fields ?? []
  const known = fields
    .filter((field) => field.name in attributes && field.widget !== 'group')
    .filter(
      (field) =>
        !(interpretation !== null && field.options && attributes[field.name] === interpretation),
    )
    .map((field) => ({ label: field.label, text: attributeText(field, attributes[field.name]) }))
  const unknown = Object.keys(attributes)
    .filter((name) => !fields.some((field) => field.name === name))
    .sort()
    .map((name) => ({ label: name, text: attributeText(undefined, attributes[name]) }))
  return [...known, ...unknown]
}

/** A repeatable group of a saved result as a small table: one row per entry. */
export interface GroupTable {
  /** The group's label ("Isolates"). */
  label: string
  /** Column headings: the entry's label ("Isolate"), then its fields' labels. */
  columns: string[]
  /** One row per entry: its number, then each field in words. */
  rows: string[][]
  /**
   * The column of the organism (the entry's field with organism groups, `x-enum-groups`),
   * when the group has one: the page sets its names in italics, as the antibiogram does (S3.6).
   */
  organismColumn?: number
}

/** A field left out of a saved entry. */
export const NOT_RECORDED = 'Not recorded'

/** One field of a saved entry in words; "Not recorded" for a field left out. */
function entryCellText(field: FormField, values: Readonly<Record<string, unknown>>): string {
  if (!(field.name in values)) return NOT_RECORDED
  return attributeText(field, values[field.name])
}

/**
 * The repeatable groups of a saved result (S3b.5), each as a table:
 * Isolate | Organism | Resistance screen complete | Resistance phenotypes detected.
 */
export function groupTables(
  attributes: Readonly<Record<string, unknown>>,
  model: FormModel | null,
): GroupTable[] {
  return (model?.fields ?? []).flatMap((field): GroupTable[] => {
    const value = attributes[field.name]
    if (field.widget !== 'group' || !field.item || !Array.isArray(value)) return []
    // Susceptibility results are not a column: the result page lists them per isolate (S3b.13 U2b).
    const inner = field.item.fields.filter((item) => item.widget !== 'panel')
    const organism = inner.findIndex((item) => item.optionGroups !== undefined)
    return [
      {
        ...(organism >= 0 ? { organismColumn: organism + 1 } : {}),
        label: field.label,
        columns: [field.itemLabel ?? field.noun, ...inner.map((item) => item.label)],
        rows: value.map((entry: unknown, index) => {
          const values =
            typeof entry === 'object' && entry !== null ? (entry as Record<string, unknown>) : {}
          return [String(index + 1), ...inner.map((item) => entryCellText(item, values))]
        }),
      },
    ]
  })
}

/** Shown on the result page for an isolate with no letter recorded (plan S3b.13). */
export const NO_LETTERS_TEXT = 'No susceptibility results recorded.'

/**
 * A recorded letter in words, whatever the form now holds: S, I and R mean the same in
 * every version (plan S3b.13), so an antibiotic taken off the current form still reads
 * "Susceptible (S)". Anything else (it cannot be stored) is shown as recorded.
 */
const LETTER_WORDS: Readonly<Record<string, string>> = {
  S: 'Susceptible',
  I: 'Intermediate',
  R: 'Resistant',
}

export function letterText(letter: string): string {
  const word = LETTER_WORDS[letter]
  return word ? `${word} (${letter})` : letter
}

/**
 * Whether a saved result holds any susceptibility letter (an isolate with a
 * `susceptibility` member set): the result page then needs the antibiotic
 * reference list for the names, and waits for it.
 */
export function hasSusceptibilityLetters(attributes: Readonly<Record<string, unknown>>): boolean {
  return Object.values(attributes).some(
    (value) =>
      Array.isArray(value) &&
      value.some(
        (entry: unknown) =>
          typeof entry === 'object' &&
          entry !== null &&
          Object.values(lettersOf((entry as Record<string, unknown>).susceptibility)).some(
            (letter) => letter !== '',
          ),
      ),
  )
}

/** One recorded susceptibility result of a saved isolate (plan S3b.13, the result page). */
export interface SusceptibilityRow {
  code: string
  /**
   * The antibiotic's reference name by code, from the antibiotic reference list
   * (`GET /config/antibiotics`, inactive entries included), so an older result shows
   * today's name even for an antibiotic the current form no longer has (loader check 2:
   * names shown to users come from the reference list). Null only for a code the list
   * does not hold (the table's foreign key makes that impossible through the API).
   */
  name: string | null
  /** Recorded for urine isolates only (`x-urine-only`): "(urine isolates)" after the code. */
  urineOnly: boolean
  /** "Susceptible (S)", "Intermediate (I)", "Resistant (R)". */
  result: string
}

/** The susceptibility results of one saved isolate. */
export interface IsolateSusceptibility {
  /** "Isolate 1". */
  label: string
  /** The organism in words, or null when none was recorded. */
  organism: string | null
  /** In the organism's panel order, then any other code recorded; empty when none were. */
  rows: SusceptibilityRow[]
}

/** The susceptibility results of a saved result's group (the culture's isolates). */
export interface SusceptibilityList {
  /** "Susceptibility results". */
  label: string
  /** The illustrative-panel line, while the panel is invented. */
  illustrative: string | null
  isolates: IsolateSusceptibility[]
}

/**
 * The susceptibility results of a saved culture (plan S3b.13, "Renderer"),
 * per isolate: the letters as recorded, in the current panel order of the
 * isolate's organism (never sorted by result), then any other code recorded
 * (an older panel) in the reference list's fixed order, then codes the list
 * does not hold, by code. Names come from `reference` by code. Only letters
 * that were recorded are listed; "Not tested" is not a row.
 */
export function susceptibilityLists(
  attributes: Readonly<Record<string, unknown>>,
  model: FormModel | null,
  reference: readonly Pick<AntibioticReference, 'code' | 'name'>[],
): SusceptibilityList[] {
  const names = new Map(reference.map((antibiotic) => [antibiotic.code, antibiotic.name]))
  const referenceOrder = reference.map((antibiotic) => antibiotic.code)
  return (model?.fields ?? []).flatMap((field): SusceptibilityList[] => {
    const value = attributes[field.name]
    const item = field.item
    const panel = item?.fields.find((inner) => inner.widget === 'panel')
    if (field.widget !== 'group' || !item || !panel || !Array.isArray(value)) return []
    if (value.length === 0) return []
    const grouping = groupingField(item)
    const isolates = value.map((entry: unknown, index): IsolateSusceptibility => {
      const values =
        typeof entry === 'object' && entry !== null ? (entry as Record<string, unknown>) : {}
      const letters = Object.entries(lettersOf(values[panel.name])).filter(([, l]) => l !== '')
      const recorded = new Map(letters)
      const rows = panelRows(item, panel, values)
      const panelOrder = rows.kind === 'rows' ? rows.members.map((member) => member.name) : []
      const unknown = [...recorded.keys()].filter((code) => !names.has(code)).sort()
      const order = [...new Set([...panelOrder, ...referenceOrder, ...unknown])]
      const code = grouping ? values[grouping.name] : undefined
      return {
        label: `${field.itemLabel ?? field.noun} ${index + 1}`,
        organism: grouping?.options?.find((option) => option.value === code)?.label ?? null,
        rows: order.flatMap((antibiotic) => {
          const letter = recorded.get(antibiotic)
          if (letter === undefined) return []
          return [
            {
              code: antibiotic,
              name: names.get(antibiotic) ?? null,
              urineOnly: isUrineOnly(panel, antibiotic),
              result: letterText(letter),
            },
          ]
        }),
      }
    })
    return [{ label: panel.label, illustrative: panel.panel?.illustrative ?? null, isolates }]
  })
}

/**
 * The entries of a saved result, one line each, for the saved notice:
 * "Isolate 1: Klebsiella pneumoniae, resistance screen complete, ESBL and CRE."
 */
export function entryLines(
  attributes: Readonly<Record<string, unknown>>,
  model: FormModel | null,
): string[] {
  return (model?.fields ?? []).flatMap((field) => {
    const value = attributes[field.name]
    if (field.widget !== 'group' || !field.item || !Array.isArray(value)) return []
    const item = field.item
    return value.map((entry: unknown, index) => {
      const values =
        typeof entry === 'object' && entry !== null ? (entry as Record<string, unknown>) : {}
      return `${field.itemLabel ?? field.noun} ${index + 1}: ${entrySummary(item, values)}`
    })
  })
}
