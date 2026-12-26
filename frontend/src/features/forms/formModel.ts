/*
 * The result form as the UI needs it, read from the API's form schema (plan
 * §2.7, department-config skill): the JSON Schema (draft 2020-12, the
 * allow-listed subset the backend's SchemaConventionChecker accepts) and the UI
 * layout `{ version, layout: [{ type: "section", title, fields }], widgets }`.
 *
 * Only shapes from that subset are understood. Anything else is a
 * configuration error: the form is not shown rather than shown wrongly.
 */

export type FieldType = 'string' | 'number' | 'integer' | 'boolean' | 'array' | 'object'

/** A scalar field's type (what a conditional `if` can test). */
type ScalarType = Exclude<FieldType, 'array' | 'object'>

/**
 * Widgets the UI layout may name, plus those the schema decides: `checkbox`
 * for boolean fields, `checkboxes` for a multi-select (an array of enum
 * strings), `group` for a repeatable group (an array of objects), S3b.4, and
 * `panel` for a group entry's susceptibility results (a closed object of
 * S/I/R letters with `x-panels`, S3b.13). The layout never names the last four.
 */
export type Widget =
  | 'number'
  | 'text'
  | 'textarea'
  | 'select'
  | 'radio'
  | 'date'
  | 'checkbox'
  | 'checkboxes'
  | 'group'
  | 'panel'

const LAYOUT_WIDGETS: ReadonlySet<string> = new Set([
  'number',
  'text',
  'textarea',
  'select',
  'radio',
  'date',
])

export interface Range {
  low: number
  high: number
}

/** `x-reference-range`: one range for everyone, or one per sex (`bySex`). */
export type ReferenceRange =
  { kind: 'common'; range: Range } | { kind: 'bySex'; ranges: Partial<Record<'F' | 'M', Range>> }

export interface FieldOption {
  /** The value sent to the API (a string code, or a number for numeric enums). */
  value: string | number
  /** Display text from `x-enum-labels`, or the code itself. */
  label: string
}

export interface FormField {
  /** Property name in `attributes`. */
  name: string
  type: FieldType
  widget: Widget
  /** Visible label with the unit in brackets: "Glucose (mmol/L)". */
  label: string
  /** The label without the bracketed unit, for messages: "Glucose". */
  noun: string
  /** Help text (`description`). */
  description?: string
  /** Required by the schema's top-level `required`. Conditional rules come on top. */
  required: boolean
  unit?: string
  decimals?: number
  minimum?: number
  maximum?: number
  exclusiveMinimum?: number
  exclusiveMaximum?: number
  minLength?: number
  maxLength?: number
  pattern?: string
  options?: readonly FieldOption[]
  /** Only capital letters are allowed (pattern without a-z): typed text is upper-cased. */
  uppercase?: boolean
  referenceRange?: ReferenceRange
  criticalRange?: Partial<Range>
  /** Multi-select and group: the fewest and most entries. */
  minItems?: number
  maxItems?: number
  /** `x-enum-groups`: each option's group (an organism's organism group). */
  optionGroups?: Readonly<Record<string, string>>
  /** `x-eligible-groups` on a multi-select: the groups each option applies to. */
  eligibleGroups?: Readonly<Record<string, readonly string[]>>
  /** Repeatable group: the label of one entry ("Isolate"). */
  itemLabel?: string
  /** Repeatable group: the fields and rules of one entry. */
  item?: FormShape
  /** Susceptibility results (`panel`): the panels, exclusions and notes from the schema's hints. */
  panel?: SusceptibilityPanel
  /**
   * Susceptibility results (`panel`): one field per antibiotic property (name =
   * its code, label = its title, options S, I and R), in panel order, so an
   * error on `/isolates/0/susceptibility/CIP` has a field to stand at.
   */
  members?: readonly FormField[]
  /** For one antibiotic of a `panel` field: the panel field's name ("susceptibility"). */
  memberOf?: string
}

/** One run of a panel's caption: its text, set in italics or upright, as `x-panels` states it. */
export interface LabelRun {
  text: string
  italic: boolean
}

/** One organism group's panel (`x-panels`): the group code, its caption and its antibiotics in order. */
export interface PanelGroup {
  group: string
  label: readonly LabelRun[]
  antibiotics: readonly string[]
}

/**
 * The hints of a susceptibility object (plan S3b.13, "One source per fact"):
 * which antibiotics each organism group has, which an organism leaves out,
 * which count for urine isolates only, and the illustrative-panel line.
 */
export interface SusceptibilityPanel {
  groups: readonly PanelGroup[]
  /** `x-panel-exclusions`: organism code to the antibiotic codes not reported for it. */
  exclusions: Readonly<Record<string, readonly string[]>>
  /** `x-urine-only`: codes reported for urine isolates only (shown as "(urine isolates)"). */
  urineOnly: readonly string[]
  /** `x-breakpoints`. */
  breakpoints?: string
  /** `x-illustrative-panel`: the line shown with the panel while it is invented. */
  illustrative?: string
}

/** Fields and conditional rules: the whole form, or one entry of a repeatable group. */
export interface FormShape {
  fields: readonly FormField[]
  rules: readonly ConditionalRule[]
}

export interface FormSection {
  title: string
  fields: readonly FormField[]
}

/** One property test of a conditional `if` (const/enum/type, or a boolean subschema). */
type Condition =
  | { kind: 'any' }
  | { kind: 'never' }
  | { kind: 'values'; values: readonly unknown[] | null; type: ScalarType | null }

interface ConditionalBranch {
  required: readonly string[]
  /** Properties set to `false`: must be left empty. */
  forbidden: readonly string[]
}

export interface ConditionalRule {
  when: Readonly<Record<string, Condition>>
  whenRequired: readonly string[]
  then: ConditionalBranch
  otherwise: ConditionalBranch
}

export interface FormModel extends FormShape {
  /** The JSON Schema as received; Ajv validates against exactly this. */
  schema: Record<string, unknown>
  sections: readonly FormSection[]
  /** Every field once, in layout order. */
  fields: readonly FormField[]
  rules: readonly ConditionalRule[]
}

/** A form schema the UI cannot show safely. The message is for developers, never shown. */
export class FormConfigError extends Error {
  constructor(message: string) {
    super(message)
    this.name = 'FormConfigError'
  }
}

/** Field names the form uses as React Hook Form paths: no dots or brackets. */
const FIELD_NAME = /^[a-z][a-z0-9_]{0,63}$/

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function finite(value: unknown): number | undefined {
  return typeof value === 'number' && Number.isFinite(value) ? value : undefined
}

function text(value: unknown): string | undefined {
  return typeof value === 'string' && value.trim() !== '' ? value : undefined
}

function readRange(value: unknown): Range | undefined {
  if (!isRecord(value)) return undefined
  const low = finite(value.low)
  const high = finite(value.high)
  return low !== undefined && high !== undefined ? { low, high } : undefined
}

function readReferenceRange(value: unknown): ReferenceRange | undefined {
  if (!isRecord(value)) return undefined
  if (isRecord(value.bySex)) {
    const ranges: Partial<Record<'F' | 'M', Range>> = {}
    const female = readRange(value.bySex.F)
    const male = readRange(value.bySex.M)
    if (female) ranges.F = female
    if (male) ranges.M = male
    return { kind: 'bySex', ranges }
  }
  const range = readRange(value)
  return range ? { kind: 'common', range } : undefined
}

function readCriticalRange(value: unknown): Partial<Range> | undefined {
  if (!isRecord(value)) return undefined
  const low = finite(value.low)
  const high = finite(value.high)
  if (low === undefined && high === undefined) return undefined
  return { ...(low !== undefined ? { low } : {}), ...(high !== undefined ? { high } : {}) }
}

/** "Glucose (mmol/L)" → "Glucose"; a label without a bracket is its own noun. */
export function nounOf(label: string): string {
  return label.replace(/\s*\([^()]*\)\s*$/, '').trim() || label
}

function readOptions(name: string, schema: Record<string, unknown>): FieldOption[] | undefined {
  if (!Array.isArray(schema.enum)) return undefined
  const labels = isRecord(schema['x-enum-labels']) ? schema['x-enum-labels'] : {}
  return schema.enum.map((value) => {
    if (typeof value !== 'string' && typeof value !== 'number') {
      throw new FormConfigError(`enum of ${name} must hold strings or numbers`)
    }
    const label = text(labels[String(value)])
    return { value, label: label ?? String(value) }
  })
}

/**
 * Fields whose options are shown in label order, so they read the same on
 * every form (the method lists of the Serology tests differ in schema order).
 */
const ORDER_BY_LABEL: ReadonlySet<string> = new Set(['method'])

function sortByLabel(options: FieldOption[]): FieldOption[] {
  return [...options].sort((a, b) => a.label.localeCompare(b.label, 'en'))
}

function defaultWidget(type: ScalarType, options: FieldOption[] | undefined): Widget {
  if (type === 'boolean') return 'checkbox'
  if (options) return 'select'
  return type === 'string' ? 'text' : 'number'
}

function readWidget(
  name: string,
  type: ScalarType,
  options: FieldOption[] | undefined,
  configured: unknown,
): Widget {
  if (configured === undefined) return defaultWidget(type, options)
  if (typeof configured !== 'string' || !LAYOUT_WIDGETS.has(configured)) {
    throw new FormConfigError(`unknown widget for ${name}`)
  }
  const widget = configured as Widget
  if ((widget === 'select' || widget === 'radio') && !options) {
    throw new FormConfigError(`${widget} needs an enum on ${name}`)
  }
  if (widget === 'number' && type !== 'number' && type !== 'integer') {
    throw new FormConfigError(`number widget on a ${type} field ${name}`)
  }
  if ((widget === 'text' || widget === 'textarea' || widget === 'date') && type !== 'string') {
    throw new FormConfigError(`${widget} widget on a ${type} field ${name}`)
  }
  if (type === 'boolean') throw new FormConfigError(`boolean field ${name} takes no widget`)
  return widget
}

function readField(
  name: string,
  value: unknown,
  required: boolean,
  widgets: Record<string, unknown>,
  inGroup = false,
): FormField {
  if (!FIELD_NAME.test(name)) throw new FormConfigError(`unsupported field name ${name}`)
  if (!isRecord(value)) throw new FormConfigError(`field ${name} must be an object`)
  const type = value.type
  if (type === 'array') return readArrayField(name, value, required, widgets, inGroup)
  if (type === 'object') return readPanelField(name, value, required, widgets, inGroup)
  if (type !== 'string' && type !== 'number' && type !== 'integer' && type !== 'boolean') {
    throw new FormConfigError(`field ${name} has an unsupported type`)
  }
  const options = readOptions(name, value)
  const unit = text(value['x-unit'])
  const title = text(value.title) ?? name
  // The label always carries the unit (ui-standards copy rules).
  const label = unit && !title.includes('(') ? `${title} (${unit})` : title
  const decimals = finite(value['x-decimals'])
  const field: FormField = {
    name,
    type,
    widget: readWidget(name, type, options, widgets[name]),
    label,
    noun: nounOf(label),
    required,
  }
  const description = text(value.description)
  if (description) field.description = description
  if (unit) field.unit = unit
  if (decimals !== undefined && Number.isInteger(decimals) && decimals >= 0 && decimals <= 6) {
    field.decimals = decimals
  }
  for (const key of [
    'minimum',
    'maximum',
    'exclusiveMinimum',
    'exclusiveMaximum',
    'minLength',
    'maxLength',
  ] as const) {
    const number = finite(value[key])
    if (number !== undefined) field[key] = number
  }
  if (typeof value.pattern === 'string') {
    field.pattern = value.pattern
    if (/A-Z/.test(value.pattern) && !/a-z/.test(value.pattern)) field.uppercase = true
  }
  if (options) field.options = ORDER_BY_LABEL.has(name) ? sortByLabel(options) : options
  const reference = readReferenceRange(value['x-reference-range'])
  if (reference) field.referenceRange = reference
  const critical = readCriticalRange(value['x-critical-range'])
  if (critical) field.criticalRange = critical
  const groups = readOptionGroups(name, value['x-enum-groups'], options)
  if (groups) field.optionGroups = groups
  return field
}

function readOptionGroups(
  name: string,
  value: unknown,
  options: FieldOption[] | undefined,
): Record<string, string> | undefined {
  if (value === undefined) return undefined
  if (!isRecord(value) || !options) throw new FormConfigError(`x-enum-groups of ${name}`)
  const groups: Record<string, string> = {}
  for (const option of options) {
    const group = text(value[String(option.value)])
    if (!group) throw new FormConfigError(`x-enum-groups of ${name} misses an option`)
    groups[String(option.value)] = group
  }
  return groups
}

function readCount(name: string, value: unknown, key: string): number | undefined {
  if (value === undefined) return undefined
  if (typeof value !== 'number' || !Number.isInteger(value) || value < 0) {
    throw new FormConfigError(`${key} of ${name} must be a whole number`)
  }
  return value
}

function readEligibleGroups(
  name: string,
  value: unknown,
  options: FieldOption[],
): Record<string, readonly string[]> {
  if (!isRecord(value)) throw new FormConfigError(`x-eligible-groups of ${name}`)
  const groups: Record<string, readonly string[]> = {}
  for (const option of options) {
    const list = value[String(option.value)]
    if (!Array.isArray(list) || !list.every((group) => typeof group === 'string')) {
      throw new FormConfigError(`x-eligible-groups of ${name} misses an option`)
    }
    groups[String(option.value)] = list as string[]
  }
  return groups
}

/**
 * The order of a group entry's fields. The layout names only the group, and
 * the API serves the schema from PostgreSQL `jsonb`, which does not keep the
 * order of object keys, so the order comes from the fields themselves: the
 * field that names the entry's group (the organism) first, then the other
 * choices and inputs, then yes/no fields (the resistance screen), then the
 * multi-selects they unlock (the phenotypes), then the susceptibility
 * results (S3b.13: under the phenotypes); by name within each kind.
 */
function entryOrder(fields: FormField[]): FormField[] {
  const rank = (field: FormField) =>
    field.optionGroups
      ? 0
      : field.widget === 'panel'
        ? 4
        : field.widget === 'checkboxes'
          ? 3
          : field.type === 'boolean'
            ? 2
            : 1
  return [...fields].sort((a, b) => rank(a) - rank(b) || a.name.localeCompare(b.name, 'en'))
}

/** An antibiotic code as the loader allows it (the `result_isolate.organism_code` format). */
const ANTIBIOTIC_CODE = /^[A-Z][A-Z0-9_]{0,31}$/

function readCodes(
  name: string,
  key: string,
  value: unknown,
  known: ReadonlySet<string>,
): string[] {
  if (
    !Array.isArray(value) ||
    !value.every((code) => typeof code === 'string' && known.has(code))
  ) {
    throw new FormConfigError(`${key} of ${name} names an antibiotic the form does not have`)
  }
  return value as string[]
}

function readLabelRuns(name: string, value: unknown): LabelRun[] {
  if (!Array.isArray(value) || value.length === 0) {
    throw new FormConfigError(`x-panels of ${name} needs a label`)
  }
  const runs = value.map((run) => {
    if (!isRecord(run) || typeof run.text !== 'string' || run.text === '') {
      throw new FormConfigError(`x-panels of ${name} has a label run without text`)
    }
    if (typeof run.italic !== 'boolean') {
      throw new FormConfigError(`x-panels of ${name} has a label run without italic`)
    }
    return { text: run.text, italic: run.italic }
  })
  if (
    runs
      .map((run) => run.text)
      .join('')
      .trim() === ''
  ) {
    throw new FormConfigError(`x-panels of ${name} has a blank label`)
  }
  return runs
}

/**
 * A group entry's susceptibility results (plan S3b.13): a closed object with
 * one string enum (S, I, R) per antibiotic code, read with its hints
 * (`x-panels`, `x-panel-exclusions`, `x-urine-only`, `x-breakpoints`,
 * `x-illustrative-panel`). The panels are lists, so their order survives the
 * API's `jsonb`; the antibiotics are kept in the order the panels first name
 * them. Only inside a group entry, and only with a panel list.
 */
function readPanelField(
  name: string,
  value: Record<string, unknown>,
  required: boolean,
  widgets: Record<string, unknown>,
  inGroup: boolean,
): FormField {
  if (!inGroup) throw new FormConfigError(`object field ${name} outside a group`)
  if (widgets[name] !== undefined) throw new FormConfigError(`object field ${name} takes no widget`)
  if (value.additionalProperties !== false || !isRecord(value.properties)) {
    throw new FormConfigError(`object field ${name} must be a closed object`)
  }
  const properties = value.properties
  const codes = new Set(Object.keys(properties))
  for (const code of codes) {
    const property = properties[code]
    if (!ANTIBIOTIC_CODE.test(code) || !isRecord(property) || property.type !== 'string') {
      throw new FormConfigError(`object field ${name} holds only string results by code`)
    }
    if (!Array.isArray(property.enum) || property.enum.length === 0) {
      throw new FormConfigError(`result ${code} of ${name} needs an enum`)
    }
  }
  if (!Array.isArray(value['x-panels'])) throw new FormConfigError(`${name} needs x-panels`)
  const groups: PanelGroup[] = value['x-panels'].map((entry) => {
    if (!isRecord(entry) || typeof entry.group !== 'string' || entry.group === '') {
      throw new FormConfigError(`x-panels of ${name} needs a group`)
    }
    return {
      group: entry.group,
      label: readLabelRuns(name, entry.label),
      antibiotics: readCodes(name, 'x-panels', entry.antibiotics, codes),
    }
  })
  const exclusionsHint = value['x-panel-exclusions'] ?? {}
  if (!isRecord(exclusionsHint)) throw new FormConfigError(`x-panel-exclusions of ${name}`)
  const exclusions: Record<string, readonly string[]> = {}
  for (const [organism, list] of Object.entries(exclusionsHint)) {
    exclusions[organism] = readCodes(name, 'x-panel-exclusions', list, codes)
  }
  const urineOnly = readCodes(name, 'x-urine-only', value['x-urine-only'] ?? [], codes)
  // Panel order first; a property no panel names (none in a loaded version) after them, by code.
  const order = [
    ...new Set([...groups.flatMap((group) => group.antibiotics), ...[...codes].sort()]),
  ]
  const members = order.map((code): FormField => {
    const property = properties[code] as Record<string, unknown>
    const label = text(property.title) ?? code
    return {
      name: code,
      type: 'string',
      widget: 'radio',
      label,
      // Messages name an antibiotic by its code only (D51: names stay in their slots).
      noun: code,
      required: false,
      options: readOptions(code, property),
      memberOf: name,
    }
  })
  const title = text(value.title) ?? name
  const description = text(value.description)
  const breakpoints = text(value['x-breakpoints'])
  const illustrative = text(value['x-illustrative-panel'])
  return {
    name,
    type: 'object',
    widget: 'panel',
    label: title,
    noun: nounOf(title),
    required,
    ...(description ? { description } : {}),
    panel: {
      groups,
      exclusions,
      urineOnly,
      ...(breakpoints ? { breakpoints } : {}),
      ...(illustrative ? { illustrative } : {}),
    },
    members,
  }
}

/**
 * The two array shapes of S3b.4 (department-config skill): a multi-select
 * (unique enum strings with `maxItems`) or a repeatable group of closed
 * objects (`maxItems`, never a group inside a group). Neither takes a layout
 * widget: the schema decides how they are shown.
 */
function readArrayField(
  name: string,
  value: Record<string, unknown>,
  required: boolean,
  widgets: Record<string, unknown>,
  inGroup: boolean,
): FormField {
  if (widgets[name] !== undefined) throw new FormConfigError(`array field ${name} takes no widget`)
  const items = value.items
  if (!isRecord(items)) throw new FormConfigError(`array field ${name} needs items`)
  const maxItems = readCount(name, value.maxItems, 'maxItems')
  if (maxItems === undefined || maxItems < 1) {
    throw new FormConfigError(`array field ${name} needs maxItems`)
  }
  const minItems = readCount(name, value.minItems, 'minItems') ?? 0
  if (minItems > maxItems) throw new FormConfigError(`minItems above maxItems on ${name}`)
  const title = text(value.title) ?? name
  const description = text(value.description)
  const base = {
    name,
    type: 'array' as const,
    label: title,
    noun: nounOf(title),
    required,
    minItems,
    maxItems,
    ...(description ? { description } : {}),
  }
  if (items.type === 'string') {
    // The form shows a multi-select only inside a group entry (the phenotypes of an isolate).
    if (!inGroup) throw new FormConfigError(`multi-select ${name} outside a group`)
    if (value.uniqueItems !== true) {
      throw new FormConfigError(`multi-select ${name} needs uniqueItems`)
    }
    const options = readOptions(name, items)
    if (!options) throw new FormConfigError(`multi-select ${name} needs an enum`)
    const field: FormField = { ...base, widget: 'checkboxes', options }
    if (value['x-eligible-groups'] !== undefined) {
      field.eligibleGroups = readEligibleGroups(name, value['x-eligible-groups'], options)
    }
    return field
  }
  if (items.type === 'object') {
    if (inGroup) throw new FormConfigError(`group ${name} inside a group`)
    if (!isRecord(items.properties)) throw new FormConfigError(`group ${name} needs properties`)
    const itemRequired = new Set(readStrings(items.required))
    const fields = entryOrder(
      Object.entries(items.properties).map(([itemName, schema]) =>
        readField(itemName, schema, itemRequired.has(itemName), {}, true),
      ),
    )
    const item: FormShape = { fields, rules: readRules(items.allOf) }
    const grouped = fields.filter((field) => field.optionGroups)
    const panels = fields.filter((field) => field.widget === 'panel')
    if (
      (fields.some((field) => field.eligibleGroups) || panels.length > 0) &&
      grouped.length !== 1
    ) {
      throw new FormConfigError(`${name} needs exactly one field with x-enum-groups`)
    }
    // A panel names only groups and organisms of that field (the backend loader checks the rest).
    const groupOf = grouped[0]?.optionGroups ?? {}
    const knownGroups = new Set(Object.values(groupOf))
    for (const panel of panels) {
      if (panel.panel!.groups.some((group) => !knownGroups.has(group.group))) {
        throw new FormConfigError(`x-panels of ${panel.name} names an unknown group`)
      }
      if (Object.keys(panel.panel!.exclusions).some((organism) => !(organism in groupOf))) {
        throw new FormConfigError(`x-panel-exclusions of ${panel.name} names an unknown option`)
      }
    }
    return {
      ...base,
      widget: 'group',
      itemLabel: text(value['x-item-label']) ?? nounOf(title),
      item,
    }
  }
  throw new FormConfigError(`array field ${name} has unsupported items`)
}

function readCondition(value: unknown): Condition {
  if (value === true) return { kind: 'any' }
  if (value === false) return { kind: 'never' }
  if (!isRecord(value)) throw new FormConfigError('unsupported condition')
  const values =
    'const' in value ? [value.const] : Array.isArray(value.enum) ? (value.enum as unknown[]) : null
  const type =
    value.type === 'string' ||
    value.type === 'number' ||
    value.type === 'integer' ||
    value.type === 'boolean'
      ? value.type
      : null
  return { kind: 'values', values, type }
}

function readStrings(value: unknown): string[] {
  return Array.isArray(value)
    ? value.filter((item): item is string => typeof item === 'string')
    : []
}

function readBranch(value: unknown): ConditionalBranch {
  if (!isRecord(value)) return { required: [], forbidden: [] }
  const properties = isRecord(value.properties) ? value.properties : {}
  return {
    required: readStrings(value.required),
    forbidden: Object.entries(properties)
      .filter(([, schema]) => schema === false)
      .map(([name]) => name),
  }
}

function readRules(allOf: unknown): ConditionalRule[] {
  if (allOf === undefined) return []
  if (!Array.isArray(allOf)) throw new FormConfigError('allOf must be a list')
  return allOf.map((block) => {
    if (!isRecord(block) || !isRecord(block.if)) {
      throw new FormConfigError('allOf holds only if/then/else blocks')
    }
    const properties = isRecord(block.if.properties) ? block.if.properties : {}
    const when: Record<string, Condition> = {}
    for (const [name, schema] of Object.entries(properties)) when[name] = readCondition(schema)
    return {
      when,
      whenRequired: readStrings(block.if.required),
      then: readBranch(block.then),
      otherwise: readBranch(block.else),
    }
  })
}

/**
 * Build the form model from `GET /departments/{code}/form-schema` (`schema`
 * and `ui`). Fields follow the layout order; a field the layout leaves out is
 * added to the last section rather than dropped, so a required field can
 * never become impossible to fill in.
 *
 * @throws FormConfigError when the schema or layout is outside what the form understands
 */
export function buildFormModel(schema: unknown, ui: unknown): FormModel {
  if (!isRecord(schema) || schema.type !== 'object' || !isRecord(schema.properties)) {
    throw new FormConfigError('the schema must be an object schema with properties')
  }
  const layout = isRecord(ui) && Array.isArray(ui.layout) ? ui.layout : []
  const widgets = isRecord(ui) && isRecord(ui.widgets) ? ui.widgets : {}
  const required = new Set(readStrings(schema.required))
  const properties = schema.properties
  const fieldsByName = new Map<string, FormField>()
  for (const [name, value] of Object.entries(properties)) {
    fieldsByName.set(name, readField(name, value, required.has(name), widgets))
  }

  const placed = new Set<string>()
  const sections: FormSection[] = []
  for (const block of layout) {
    if (!isRecord(block) || block.type !== 'section') continue
    const fields = readStrings(block.fields).flatMap((name) => {
      const field = fieldsByName.get(name)
      if (!field || placed.has(name)) return []
      placed.add(name)
      return [field]
    })
    if (fields.length > 0) sections.push({ title: text(block.title) ?? 'Result', fields })
  }
  const unplaced = [...fieldsByName.values()].filter((field) => !placed.has(field.name))
  if (unplaced.length > 0) {
    const last = sections.pop()
    sections.push(
      last
        ? { title: last.title, fields: [...last.fields, ...unplaced] }
        : { title: 'Result', fields: unplaced },
    )
  }
  return {
    schema,
    sections,
    fields: sections.flatMap((section) => section.fields),
    rules: readRules(schema.allOf),
  }
}

function conditionHolds(condition: Condition, present: boolean, value: unknown): boolean {
  // JSON Schema `properties` only tests members that are present.
  if (!present || condition.kind === 'any') return true
  if (condition.kind === 'never') return false
  if (condition.type !== null && !hasType(value, condition.type)) return false
  return condition.values === null || condition.values.some((allowed) => allowed === value)
}

function hasType(value: unknown, type: ScalarType): boolean {
  switch (type) {
    case 'string':
      return typeof value === 'string'
    case 'boolean':
      return typeof value === 'boolean'
    case 'number':
      return typeof value === 'number' && Number.isFinite(value)
    case 'integer':
      return typeof value === 'number' && Number.isInteger(value)
  }
}

function ruleApplies(rule: ConditionalRule, document: Readonly<Record<string, unknown>>): boolean {
  if (rule.whenRequired.some((name) => !(name in document))) return false
  return Object.entries(rule.when).every(([name, condition]) =>
    conditionHolds(condition, name in document, document[name]),
  )
}

/**
 * Field names required for this document: the schema's `required` plus the
 * `then`/`else` requirements whose condition currently holds (e.g. the ELISA
 * index value once the method is ELISA). Used to mark fields "(required)" as
 * the user fills in the form; Ajv remains the validator.
 */
export function requiredFields(
  model: FormShape,
  document: Readonly<Record<string, unknown>>,
): Set<string> {
  const required = new Set(model.fields.filter((field) => field.required).map((f) => f.name))
  for (const rule of model.rules) {
    const branch = ruleApplies(rule, document) ? rule.then : rule.otherwise
    for (const name of branch.required) required.add(name)
  }
  return required
}

/**
 * What a field must be left empty for, in words, when one simple condition
 * decides it: "RDT" (Dengue NS1 v2: no index value for method RDT), or "a
 * non-reactive result" (RPR: the titre is only for reactive results, the one
 * other option). Null when the rule cannot be put that simply.
 */
export function forbiddenFor(model: FormShape, name: string): string | null {
  for (const rule of model.rules) {
    const entries = Object.entries(rule.when)
    const [conditionName, condition] = entries.length === 1 ? entries[0]! : [null, null]
    if (!conditionName || condition?.kind !== 'values' || condition.values?.length !== 1) continue
    const value = condition.values[0]
    if (rule.then.forbidden.includes(name)) {
      if (typeof value === 'string' && /^[A-Z]{2,8}$/.test(value)) return value
    }
    if (rule.otherwise.forbidden.includes(name)) {
      const field = model.fields.find((candidate) => candidate.name === conditionName)
      const others = field?.options?.filter((option) => option.value !== value) ?? []
      if (field && others.length === 1) {
        return `a ${others[0]!.label.toLowerCase()} ${field.noun.toLowerCase()}`
      }
    }
  }
  return null
}

/**
 * A short line for a field the current choices disable: "Not used for RDT."
 * (Dengue NS1 v2 index value) or "Only for a reactive result." (RPR titre).
 */
export function disabledNote(model: FormShape, name: string): string | null {
  for (const rule of model.rules) {
    const entries = Object.entries(rule.when)
    const [conditionName, condition] = entries.length === 1 ? entries[0]! : [null, null]
    if (!conditionName || condition?.kind !== 'values' || condition.values?.length !== 1) continue
    const value = condition.values[0]
    if (rule.then.forbidden.includes(name) && typeof value === 'string') {
      const field = model.fields.find((candidate) => candidate.name === conditionName)
      const option = field?.options?.find((candidate) => candidate.value === value)
      const words = /^[A-Z]{2,8}$/.test(value) ? value : option?.label.toLowerCase()
      if (words) return `Not used for ${words}.`
    }
    if (rule.otherwise.forbidden.includes(name)) {
      const field = model.fields.find((candidate) => candidate.name === conditionName)
      const option = field?.options?.find((candidate) => candidate.value === value)
      if (field && option) {
        return `Only for a ${option.label.toLowerCase()} ${field.noun.toLowerCase()}.`
      }
    }
  }
  // A group has no help text that says when it applies (a field's own description does).
  const group = model.fields.find((field) => field.name === name)?.widget === 'group'
  const when = group ? requiredWhen(model, name) : null
  return when ? `Only when ${when}.` : null
}

/** "Culture result" → "culture result"; "WBC" keeps its capitals. */
function lowerFirst(noun: string): string {
  const firstWord = noun.split(/\s+/)[0] ?? ''
  if (/[A-Z].*[A-Z]/.test(firstWord)) return noun
  return noun.charAt(0).toLowerCase() + noun.slice(1)
}

/**
 * The one choice that makes a field required, in words, when a single rule
 * with a single value decides it: "the culture result is “Organism isolated”"
 * (the isolates), "“Resistance screen complete” is ticked" (the phenotypes).
 * Null when the rule cannot be put that simply.
 */
export function requiredWhen(model: FormShape, name: string): string | null {
  for (const rule of model.rules) {
    const entries = Object.entries(rule.when)
    if (entries.length !== 1 || !rule.then.required.includes(name)) continue
    const [conditionName, condition] = entries[0]!
    if (condition.kind !== 'values' || condition.values?.length !== 1) continue
    const field = model.fields.find((candidate) => candidate.name === conditionName)
    const value = condition.values[0]
    if (field?.type === 'boolean' && value === true) return `“${field.label}” is ticked`
    const option = field?.options?.find((candidate) => candidate.value === value)
    if (field && option) return `the ${lowerFirst(field.noun)} is “${option.label}”`
  }
  return null
}

/** Field names that must be left empty for this document (an `else` with `false`). */
export function forbiddenFields(
  model: FormShape,
  document: Readonly<Record<string, unknown>>,
): Set<string> {
  const forbidden = new Set<string>()
  for (const rule of model.rules) {
    const branch = ruleApplies(rule, document) ? rule.then : rule.otherwise
    for (const name of branch.forbidden) forbidden.add(name)
  }
  return forbidden
}

/**
 * Fields the current choices switch off: those they forbid, plus a
 * repeatable group that a rule requires only for one choice, while that
 * choice is not made (the isolates until the culture result is "Organism
 * isolated"). They are shown disabled and emptied.
 */
export function inactiveFields(
  model: FormShape,
  document: Readonly<Record<string, unknown>>,
): Set<string> {
  const inactive = forbiddenFields(model, document)
  const required = requiredFields(model, document)
  for (const field of model.fields) {
    if (field.widget !== 'group' || required.has(field.name)) continue
    if (model.rules.some((rule) => rule.then.required.includes(field.name)))
      inactive.add(field.name)
  }
  return inactive
}

/**
 * Susceptibility results as the form holds them: antibiotic code to "S", "I"
 * or "R"; "" (or no member) is "Not tested".
 */
export type Letters = Record<string, string>

/**
 * One entry of a repeatable group: text, true/false, the ticked values of a
 * multi-select, or the letters of its susceptibility results; plus `_key`
 * (the entry's stable identity, so errors follow it when entries are added
 * or removed), `_kept_<field>` (ticked values of a multi-select that are kept
 * but not sent while they do not apply), `_cleared_<field>` (letters were
 * just cleared by an organism change, for the note) and `_empty_<field>` (a
 * restored document held an empty susceptibility object). Names with a
 * leading underscore are never schema fields (FIELD_NAME) and never sent:
 * `toDocument` reads only the schema's fields.
 */
export type ItemValues = Record<string, string | boolean | string[] | Letters>

/**
 * Form control values: text for inputs, selects and radios; true/false for
 * checkboxes; the ticked values of a multi-select; the entries of a group.
 */
export type AttributeValue = string | boolean | string[] | Letters | ItemValues[]
export type AttributeValues = Record<string, AttributeValue>

/** The member of an entry holding its stable identity. */
export const ENTRY_KEY = '_key'

/** The member of an entry holding a multi-select's kept values. */
export function keptKey(name: string): string {
  return `_kept_${name}`
}

/** The member of an entry saying its organism change just cleared letters of a `panel` field. */
export function clearedKey(name: string): string {
  return `_cleared_${name}`
}

/**
 * The member of an entry saying the document it shows held an empty `panel`
 * object (`{}`, which the schema accepts). Only `toFormValues` sets it, so a
 * restored document is sent back unchanged; the renderer never does, so what
 * the user enters never sends `{}` (plan S3b.13).
 */
export function emptyObjectKey(name: string): string {
  return `_empty_${name}`
}

/** The letters of a `panel` value: its string members, in the order held. */
export function lettersOf(value: unknown): Letters {
  if (!isRecord(value)) return {}
  return Object.fromEntries(
    Object.entries(value).filter(
      (entry): entry is [string, string] => typeof entry[1] === 'string',
    ),
  )
}

/** The letters actually set ("Not tested" left out). */
function setLetters(value: unknown): Letters {
  return Object.fromEntries(Object.entries(lettersOf(value)).filter(([, letter]) => letter !== ''))
}

let entrySequence = 0

/** A new stable identity for a group entry (memory only, never sent). */
export function newEntryKey(): string {
  entrySequence += 1
  return `entry-${entrySequence}`
}

const NUMBER_LITERAL = /^[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?$/

function isRecordList(value: unknown): value is Record<string, unknown>[] {
  return Array.isArray(value) && value.every(isRecord)
}

/**
 * The `attributes` document for the API from the form's control values.
 * Empty controls are left out (so `required` catches them). Text that is not a
 * number stays text, so Ajv reports the wrong type instead of a silent 0 or NaN.
 * A multi-select or group with nothing in it is sent as an empty list only
 * while the rules require it (a complete resistance screen that found no
 * phenotype); otherwise it is left out, like an empty input. A group the
 * current choices switch off (the isolates of a culture with no organism
 * isolated) is left out too: its entries are kept on the form, not sent.
 * Susceptibility results (S3b.13) are sent only with at least one letter set,
 * never as `{}` (unless a restored document held `{}`, `emptyObjectKey`), and
 * never while the rules forbid them (an organism without a panel).
 */
export function toDocument(
  model: FormShape,
  values: Readonly<Record<string, unknown>>,
): Record<string, unknown> {
  const document: Record<string, unknown> = {}
  const lists: [FormField, unknown[]][] = []
  const panels: [FormField, Letters][] = []
  for (const field of model.fields) {
    const raw = values[field.name]
    if (raw === undefined) continue
    if (field.widget === 'panel') {
      panels.push([field, setLetters(raw)])
      continue
    }
    if (field.widget === 'checkboxes') {
      if (Array.isArray(raw)) lists.push([field, raw.filter((item) => typeof item === 'string')])
      continue
    }
    if (field.widget === 'group') {
      if (isRecordList(raw)) lists.push([field, raw.map((entry) => toDocument(field.item!, entry))])
      continue
    }
    if (field.type === 'boolean') {
      if (typeof raw === 'boolean') document[field.name] = raw
      continue
    }
    if (typeof raw !== 'string') continue
    const trimmed = raw.trim()
    if (trimmed === '') continue
    if (field.type === 'number' || field.type === 'integer') {
      document[field.name] = NUMBER_LITERAL.test(trimmed) ? Number(trimmed) : trimmed
    } else {
      document[field.name] = field.widget === 'textarea' ? raw.trim() : trimmed
    }
  }
  // Lists last: whether an empty one is required, or a group is off, depends on the other values.
  const required = requiredFields(model, document)
  const inactive = inactiveFields(model, document)
  for (const [field, list] of lists) {
    if (field.widget === 'group' && inactive.has(field.name)) continue
    if (list.length > 0 || required.has(field.name)) document[field.name] = list
  }
  for (const [field, letters] of panels) {
    if (inactive.has(field.name)) continue
    if (Object.keys(letters).length > 0) document[field.name] = letters
    else if (values[emptyObjectKey(field.name)] === true) document[field.name] = {}
  }
  return document
}

/** Control values that show `document` (used to restore a locked form, and in tests). */
export function toFormValues(
  model: FormShape,
  document: Readonly<Record<string, unknown>>,
): AttributeValues {
  const values: AttributeValues = {}
  for (const field of model.fields) {
    const value = document[field.name]
    if (field.widget === 'checkboxes') {
      values[field.name] = Array.isArray(value)
        ? value.filter((item): item is string => typeof item === 'string')
        : []
    } else if (field.widget === 'group') {
      values[field.name] = isRecordList(value)
        ? value.map((entry) => ({
            ...(toFormValues(field.item!, entry) as ItemValues),
            [ENTRY_KEY]: newEntryKey(),
          }))
        : []
    } else if (field.widget === 'panel') {
      values[field.name] = lettersOf(value)
      if (isRecord(value) && Object.keys(value).length === 0) {
        values[emptyObjectKey(field.name)] = true
      }
    } else if (field.type === 'boolean') values[field.name] = value === true
    else values[field.name] = value === undefined || value === null ? '' : String(value)
  }
  return values
}

/** Empty control values for every field (checkboxes unticked, lists empty). */
export function emptyFormValues(model: FormShape): AttributeValues {
  return toFormValues(model, {})
}

/** Empty control values for one new entry of a repeatable group, with its own identity. */
export function emptyItemValues(group: FormField): ItemValues {
  return {
    ...(emptyFormValues(group.item ?? { fields: [], rules: [] }) as ItemValues),
    [ENTRY_KEY]: newEntryKey(),
  }
}

/** Nothing typed or chosen, unticked, an empty list, or susceptibility results all "Not tested". */
export function isEmptyValue(value: unknown): boolean {
  return (
    value === undefined ||
    value === null ||
    value === '' ||
    value === false ||
    (Array.isArray(value) && value.length === 0) ||
    (isRecord(value) && Object.keys(setLetters(value)).length === 0)
  )
}

/** The empty control value of a field: '', false, an empty list or no letters. */
export function emptyValueOf(field: FormField): AttributeValue {
  if (field.widget === 'panel') return {}
  if (field.widget === 'checkboxes' || field.widget === 'group') return []
  return field.type === 'boolean' ? false : ''
}

/** Whether an entry holds anything the user entered (its fields, or kept values). */
export function entryHasValues(
  item: FormShape,
  values: Readonly<Record<string, unknown>>,
): boolean {
  return item.fields.some(
    (field) => !isEmptyValue(values[field.name]) || !isEmptyValue(values[keptKey(field.name)]),
  )
}

// ---- repeatable groups and multi-selects (S3b.4, S3b.5) ----

/** The entry field whose options carry groups (`x-enum-groups`: the organism). */
export function groupingField(item: FormShape): FormField | undefined {
  return item.fields.find((field) => field.optionGroups)
}

/**
 * The options of a multi-select that apply to an entry now: all of them
 * without `x-eligible-groups`; otherwise those eligible for the group of the
 * chosen organism, and none while no organism is chosen.
 */
export function applicableOptions(
  item: FormShape,
  field: FormField,
  values: Readonly<Record<string, unknown>>,
): readonly FieldOption[] {
  const options = field.options ?? []
  if (!field.eligibleGroups) return options
  const grouping = groupingField(item)
  const code = grouping ? values[grouping.name] : undefined
  const group = typeof code === 'string' ? grouping?.optionGroups?.[code] : undefined
  if (!group) return []
  return options.filter((option) => field.eligibleGroups?.[String(option.value)]?.includes(group))
}

/** What a `panel` field shows for an entry now (plan S3b.13). */
export type PanelRows =
  | { kind: 'no-organism' }
  | { kind: 'no-panel' }
  /** One row per antibiotic on the organism group's panel, in panel order, exclusions left out. */
  | { kind: 'rows'; group: PanelGroup; members: readonly FormField[] }

/**
 * The rows of an entry's susceptibility results: none while no organism is
 * chosen; none for an organism whose group has no panel (`OTHER`); otherwise
 * its group's panel in the panel's own order, never sorted, without the
 * antibiotics `x-panel-exclusions` leaves out for that organism.
 */
export function panelRows(
  item: FormShape,
  field: FormField,
  values: Readonly<Record<string, unknown>>,
): PanelRows {
  const grouping = groupingField(item)
  const code = grouping ? values[grouping.name] : undefined
  if (typeof code !== 'string' || code === '') return { kind: 'no-organism' }
  const groupCode = grouping?.optionGroups?.[code]
  const group = field.panel?.groups.find((candidate) => candidate.group === groupCode)
  if (!group) return { kind: 'no-panel' }
  const excluded = new Set(field.panel?.exclusions[code] ?? [])
  const members = group.antibiotics.flatMap((antibiotic) => {
    if (excluded.has(antibiotic)) return []
    const member = field.members?.find((candidate) => candidate.name === antibiotic)
    return member ? [member] : []
  })
  return { kind: 'rows', group, members }
}

/** Whether an antibiotic of a `panel` field is recorded for urine isolates only (`x-urine-only`). */
export function isUrineOnly(field: FormField, code: string): boolean {
  return field.panel?.urineOnly.includes(code) ?? false
}

/** "ESBL (extended-spectrum beta-lactamase)" → "ESBL": an option's label without its explanation. */
export function shortOptionLabel(field: FormField, value: string): string {
  const label = field.options?.find((option) => String(option.value) === value)?.label ?? value
  return nounOf(label)
}

function strings(value: unknown): string[] {
  return Array.isArray(value)
    ? value.filter((item): item is string => typeof item === 'string')
    : []
}

/**
 * An entry with its multi-selects settled after its other values changed
 * (the organism, the resistance screen): every value ticked so far, shown or
 * kept, is shown again if it applies now and is allowed (the screen is
 * complete), and kept, not sent, otherwise. Going back to an organism or
 * re-ticking the screen therefore brings the phenotypes back.
 *
 * Susceptibility results are not kept (plan S3b.13): letters for antibiotics
 * that are not rows for the organism now are cleared, and `_cleared_<field>`
 * says so until the organism changes again without clearing any, or a letter
 * is set by hand.
 */
export function settleEntry(
  item: FormShape,
  values: Readonly<ItemValues>,
  previous: Readonly<ItemValues> = values,
): ItemValues {
  const next: ItemValues = { ...values }
  const forbidden = forbiddenFields(item, toDocument(item, values))
  const grouping = groupingField(item)
  // Values shown before this change were ticked for the organism chosen then.
  const before = grouping ? previous[grouping.name] : undefined
  const origin = typeof before === 'string' && before !== '' ? before : null
  const organismChanged = grouping ? before !== values[grouping.name] : false
  for (const field of item.fields) {
    if (field.widget === 'panel') {
      const rows = panelRows(item, field, values)
      const allowed = new Set(rows.kind === 'rows' ? rows.members.map((member) => member.name) : [])
      const letters = setLetters(values[field.name])
      const kept = Object.fromEntries(Object.entries(letters).filter(([code]) => allowed.has(code)))
      const cleared = Object.keys(kept).length < Object.keys(letters).length
      next[field.name] = kept
      next[clearedKey(field.name)] =
        cleared || (!organismChanged && values[clearedKey(field.name)] === true)
      continue
    }
    if (field.widget !== 'checkboxes') continue
    const shown = strings(values[field.name])
    const all = new Set([...shown, ...strings(values[keptKey(field.name)])])
    const applicable = forbidden.has(field.name)
      ? new Set<string>()
      : new Set(applicableOptions(item, field, values).map((option) => String(option.value)))
    const ordered = (field.options ?? [])
      .map((option) => String(option.value))
      .filter((value) => all.has(value))
    const kept = ordered.filter((value) => !applicable.has(value))
    next[field.name] = ordered.filter((value) => applicable.has(value))
    next[keptKey(field.name)] = kept
    // Where each kept value was ticked: an earlier origin stays; a value kept now gets this one.
    const origins = new Map(
      strings(values[keptFromKey(field.name)]).map((pair) => pair.split('=') as [string, string]),
    )
    next[keptFromKey(field.name)] = kept.flatMap((value) => {
      const from = origins.get(value) ?? (shown.includes(value) ? origin : null)
      return from ? [`${value}=${from}`] : []
    })
  }
  return next
}

/** The member of an entry recording which organism each kept value was ticked for ("MRSA=STAPHYLOCOCCUS_AUREUS"). */
export function keptFromKey(name: string): string {
  return `_kept_from_${name}`
}

/** Why ticked values of a multi-select are kept but not sent. */
export type KeptReason =
  /** The rules do not allow the list now: "until “Resistance screen complete” is ticked". */
  | { kind: 'not-allowed'; until: string | null }
  /**
   * They do not apply to the chosen organism (its label), or none is chosen
   * (null); `from` is the organism they were ticked for, when known.
   */
  | { kind: 'not-applicable'; to: string | null; noun: string; from: string | null }

/** Ticked values kept but not sent, per multi-select of an entry and per reason. */
export interface KeptValues {
  field: FormField
  /** Short labels in option order ("ESBL", "CRE"). */
  labels: string[]
  reason: KeptReason
}

/** The kept values of an entry, with the reason each is kept, grouped by the organism they came from. */
export function keptValues(item: FormShape, values: Readonly<ItemValues>): KeptValues[] {
  const forbidden = forbiddenFields(item, toDocument(item, values))
  const grouping = groupingField(item)
  const labelOf = (code: unknown) =>
    grouping?.options?.find((option) => String(option.value) === code)?.label ?? null
  const organism = labelOf(grouping ? values[grouping.name] : undefined)
  return item.fields.flatMap((field): KeptValues[] => {
    if (field.widget !== 'checkboxes') return []
    const kept = strings(values[keptKey(field.name)])
    if (kept.length === 0) return []
    if (forbidden.has(field.name)) {
      const until = requiredWhen(item, field.name)
      return [
        {
          field,
          labels: kept.map((value) => shortOptionLabel(field, value)),
          reason: { kind: 'not-allowed', until },
        },
      ]
    }
    const origins = new Map(
      strings(values[keptFromKey(field.name)]).map((pair) => pair.split('=') as [string, string]),
    )
    const byOrigin = new Map<string | null, string[]>()
    for (const value of kept) {
      const from = labelOf(origins.get(value))
      byOrigin.set(from, [...(byOrigin.get(from) ?? []), shortOptionLabel(field, value)])
    }
    return [...byOrigin].map(([from, labels]) => ({
      field,
      labels,
      reason: { kind: 'not-applicable', to: organism, noun: grouping?.noun ?? 'Organism', from },
    }))
  })
}

/**
 * The fields of an entry whose rules or options depend on `name`: those a
 * rule conditioned on it requires or forbids (the phenotypes, on the screen
 * and on the organism), and, for the field naming the entry's group (the
 * organism), the multi-selects whose options depend on that group. Their
 * errors are out of date once `name` changes.
 */
export function dependentFields(shape: FormShape, name: string): Set<string> {
  const dependent = new Set<string>()
  for (const rule of shape.rules) {
    if (!(name in rule.when) && !rule.whenRequired.includes(name)) continue
    for (const branch of [rule.then, rule.otherwise]) {
      for (const field of [...branch.required, ...branch.forbidden]) dependent.add(field)
    }
  }
  if (groupingField(shape)?.name === name) {
    for (const field of shape.fields) if (field.eligibleGroups) dependent.add(field.name)
  }
  dependent.delete(name)
  return dependent
}

/** The one choice that makes a field required, by field and option ("Culture result", "Organism isolated"). */
export function requiredChoice(
  model: FormShape,
  name: string,
): { field: FormField; label: string } | null {
  for (const rule of model.rules) {
    const entries = Object.entries(rule.when)
    if (entries.length !== 1 || !rule.then.required.includes(name)) continue
    const [conditionName, condition] = entries[0]!
    if (condition.kind !== 'values' || condition.values?.length !== 1) continue
    const field = model.fields.find((candidate) => candidate.name === conditionName)
    const option = field?.options?.find((candidate) => candidate.value === condition.values![0])
    if (field && option) return { field, label: option.label }
  }
  return null
}

/** A field's place in the form, from a JSON Pointer into `attributes`. */
export interface FieldLocation {
  /** The path below `attributes` as React Hook Form names it: "value", "isolates.0.organism". */
  path: string
  field: FormField
  /** For a field of a group entry: the group and the entry's position (from 0). */
  entry?: { group: FormField; index: number }
  /** For one antibiotic of susceptibility results: the `panel` field it belongs to. */
  parent?: FormField
}

const POSITION = /^(?:0|[1-9]\d{0,2})$/

/**
 * The field a JSON Pointer names (Ajv's `instancePath`, or the server's
 * `attributes/<pointer>` without `attributes`): a field; a value of a
 * multi-select, which is its field (`/isolates/0/phenotypes/1` →
 * isolates.0.phenotypes); one antibiotic of susceptibility results, by its
 * code (`/isolates/0/susceptibility/CIP` → isolates.0.susceptibility.CIP,
 * S3b.13); or a field of a group entry. Null for anything the form does not
 * show (an unknown member or antibiotic code, a group entry as a whole).
 */
export function locateField(model: FormShape, pointer: string): FieldLocation | null {
  if (!pointer.startsWith('/')) return null
  const [name, ...rest] = pointer.slice(1).split('/')
  const field = model.fields.find((candidate) => candidate.name === name)
  if (!field) return null
  if (rest.length === 0) return { path: field.name, field }
  if (field.widget === 'checkboxes' && rest.length === 1 && POSITION.test(rest[0]!)) {
    return { path: field.name, field }
  }
  if (field.widget === 'panel') {
    const member = rest.length === 1 ? field.members?.find((m) => m.name === rest[0]) : undefined
    return member ? { path: `${field.name}.${member.name}`, field: member, parent: field } : null
  }
  if (field.widget !== 'group' || !field.item || rest.length < 2 || !POSITION.test(rest[0]!)) {
    return null
  }
  const index = Number(rest[0])
  const inner = locateField(field.item, `/${rest.slice(1).join('/')}`)
  if (!inner || inner.entry) return null
  return {
    path: `${field.name}.${index}.${inner.path}`,
    field: inner.field,
    entry: { group: field, index },
    ...(inner.parent ? { parent: inner.parent } : {}),
  }
}
