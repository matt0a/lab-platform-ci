import Ajv2020 from 'ajv/dist/2020'
import addFormats from 'ajv-formats'
import type { ErrorObject, ValidateFunction } from 'ajv'
import type { FieldErrors, FieldValues, Resolver } from 'react-hook-form'

import { fieldIdFor, type FieldError } from '@/components/form/fieldErrors'

import { fieldErrorMessage, lowerNoun, UNKNOWN_FIELD_MESSAGE } from './fieldMessages'
import {
  applicableOptions,
  forbiddenFor,
  groupingField,
  locateField,
  requiredWhen,
  shortOptionLabel,
  toDocument,
  type AttributeValues,
  type FieldLocation,
  type FormField,
  type FormModel,
  type FormShape,
} from './formModel'

/*
 * Our own React Hook Form resolver around one configured Ajv 2020 instance
 * (plan §2.7), not `@hookform/resolvers/ajv`, which builds a default draft-07
 * Ajv that rejects our `x-*` keywords in strict mode. Errors are compared with
 * the backend's after the normalisation in
 * backend/src/test/resources/config-fixtures/README.md.
 */

/**
 * The annotation keywords (= backend ConfigContentTest.X_VOCABULARY): units,
 * ranges and labels, plus the repeatable-group hints of S3b.4 (`x-item-label`,
 * `x-enum-groups`, `x-eligible-groups`), read by the culture form renderer (S3b.5),
 * and the panel hints of a culture isolate's susceptibility results (S3b.13).
 */
export const X_VOCABULARY = [
  'x-unit',
  'x-decimals',
  'x-reference-range',
  'x-critical-range',
  'x-enum-labels',
  'x-illustrative',
  'x-item-label',
  'x-enum-groups',
  'x-eligible-groups',
  'x-panels',
  'x-panel-exclusions',
  'x-urine-only',
  'x-breakpoints',
  'x-illustrative-panel',
] as const

/** Ajv 2020, all errors, strict mode, formats and our vocabulary (config-fixtures README). */
export function createFormAjv(): Ajv2020 {
  const ajv = new Ajv2020({ allErrors: true, strict: true })
  addFormats(ajv)
  ajv.addVocabulary([...X_VOCABULARY])
  return ajv
}

/** The app's one validator instance. */
const formAjv = createFormAjv()

/**
 * The compiled validator for a form schema. A published version is immutable
 * and its `$id` names the version (`nphrl:serology/dengue_ns1/v1`), so a
 * schema already compiled under that `$id` is reused.
 */
export function compileFormSchema(schema: object): ValidateFunction {
  const id = (schema as { $id?: unknown }).$id
  if (typeof id === 'string') {
    const existing = formAjv.getSchema(id)
    if (existing) return existing
  }
  return formAjv.compile(schema)
}

/** One field error as the shared fixtures state it: JSON Pointer and keyword. */
export interface NormalisedError {
  path: string
  keyword: string
}

/**
 * Ajv errors reduced to `(path, keyword)` pairs (config-fixtures README):
 * `required` and `additionalProperties` on the property itself, the `if`
 * summary dropped, `false schema` named `false`, duplicates removed.
 */
export function normaliseAjvErrors(
  errors: readonly ErrorObject[] | null | undefined,
): NormalisedError[] {
  const found: NormalisedError[] = []
  const seen = new Set<string>()
  for (const error of errors ?? []) {
    if (error.keyword === 'if') continue
    let path = error.instancePath
    if (error.keyword === 'required') {
      path += `/${String((error.params as { missingProperty?: unknown }).missingProperty)}`
    } else if (error.keyword === 'additionalProperties') {
      path += `/${String((error.params as { additionalProperty?: unknown }).additionalProperty)}`
    }
    const keyword = error.keyword === 'false schema' ? 'false' : error.keyword
    const key = `${path}\u0000${keyword}`
    if (seen.has(key)) continue
    seen.add(key)
    found.push({ path, keyword })
  }
  return found
}

/** Validate an `attributes` document; the normalised errors (empty when valid). */
export function validateAttributes(
  model: FormModel,
  document: Record<string, unknown>,
): NormalisedError[] {
  const validate = compileFormSchema(model.schema)
  return validate(document) ? [] : normaliseAjvErrors(validate.errors)
}

interface KeyedFieldError extends FieldError {
  keyword: string
  /** The field's path below `attributes` ("value", "isolates.0.organism"), or null for the whole form. */
  name: string | null
  /** The message without the entry's name (what React Hook Form holds; see `withEntryLabel`). */
  base: string
}

/** React Hook Form path of an attribute field; also what ErrorSummary links to. */
export function attributePath(name: string): string {
  return `attributes.${name}`
}

/**
 * DOM id of an attribute's control (`name` may be a nested path such as
 * "isolates.0.organism"); server errors on `attributes/<pointer>` map to the same id.
 */
export function attributeFieldId(name: string): string {
  return fieldIdFor(attributePath(name))
}

/** The value at a JSON Pointer into a document (for message context only). */
function valueAt(document: Readonly<Record<string, unknown>>, pointer: string): unknown {
  let current: unknown = document
  for (const segment of pointer.slice(1).split('/')) {
    if (typeof current !== 'object' || current === null) return undefined
    current = (current as Record<string, unknown>)[segment]
  }
  return current
}

/** The checkbox whose tick a field needs ("Resistance screen complete" for the phenotypes), by label. */
function unlockingCheckbox(shape: FormShape, name: string): string | null {
  for (const rule of shape.rules) {
    const entries = Object.entries(rule.when)
    if (entries.length !== 1) continue
    const [conditionName, condition] = entries[0]!
    if (condition.kind !== 'values' || condition.values?.length !== 1) continue
    const field = shape.fields.find((candidate) => candidate.name === conditionName)
    if (field?.type !== 'boolean') continue
    const value = condition.values[0]
    if (
      (value === true && rule.then.required.includes(name)) ||
      (value === false && rule.then.forbidden.includes(name))
    ) {
      return field.label
    }
  }
  return null
}

/**
 * For a multi-select with `x-eligible-groups`: the ticked values the error is
 * about that do not apply to the entry's organism, by short label, and the
 * organism in words. A value at `…/phenotypes/1` names that one value; an
 * error on the list names every ticked value that does not apply. Values
 * that are not options of the form are never named.
 */
function notApplying(
  shape: FormShape,
  field: FormField,
  entry: unknown,
  position: number | null,
): { values: string[]; chosen: string | null } | null {
  if (!field.eligibleGroups || typeof entry !== 'object' || entry === null) return null
  const values = entry as Record<string, unknown>
  const ticked = Array.isArray(values[field.name]) ? (values[field.name] as unknown[]) : []
  const named = position === null ? ticked : [ticked[position]]
  const applicable = new Set(applicableOptions(shape, field, values).map((o) => String(o.value)))
  const known = new Set((field.options ?? []).map((option) => String(option.value)))
  const offending = (field.options ?? [])
    .map((option) => String(option.value))
    .filter((value) => named.includes(value) && known.has(value) && !applicable.has(value))
  const grouping = groupingField(shape)
  const code = grouping ? values[grouping.name] : undefined
  const chosen = grouping?.options?.find((option) => option.value === code)?.label ?? null
  return { values: offending.map((value) => shortOptionLabel(field, value)), chosen }
}

/**
 * The plain message for one failed keyword at a located field, without the
 * entry's name ("Choose the organism."). `document` is the attributes the
 * message is about, when known: it lets a phenotype that does not apply be
 * named. `pointer` is the error's JSON Pointer (a list value's position).
 */
export function baseMessage(
  model: FormModel,
  location: FieldLocation,
  keyword: string,
  document?: Readonly<Record<string, unknown>>,
  pointer?: string,
): string {
  const shape = location.entry?.group.item ?? model
  const name = location.field.name
  const entry =
    location.entry && document
      ? (document[location.entry.group.name] as unknown[] | undefined)?.[location.entry.index]
      : document
  const position = pointer ? /\/(\d+)$/.exec(pointer) : null
  const listValue =
    position && location.field.widget === 'checkboxes' && !pointer!.endsWith(`/${name}`)
      ? Number(position[1])
      : null
  const naming = notApplying(shape, location.field, entry, listValue)
  return fieldErrorMessage(location.field, keyword, {
    value: pointer && document ? valueAt(document, pointer) : undefined,
    forbiddenFor: forbiddenFor(shape, name),
    requiredWhen: requiredWhen(shape, name),
    appliesTo: location.field.eligibleGroups ? (groupingField(shape)?.noun ?? null) : null,
    notApplying: naming?.values ?? null,
    chosen: naming?.chosen ?? null,
    unlockedBy: location.field.widget === 'checkboxes' ? unlockingCheckbox(shape, name) : null,
  })
}

/** A field of a group entry, or one antibiotic of its susceptibility results ("isolates.1.susceptibility.CIP"). */
const ENTRY_PATH = /^([a-z][a-z0-9_]*)\.(\d+)\.[a-z][a-z0-9_]*(?:\.[A-Z][A-Z0-9_]*)?$/

/**
 * A message as shown at a path below `attributes`: a field of a group entry
 * is named by the entry's current position ("Isolate 2: choose the
 * organism."), so the name follows the entry when others are added or removed.
 */
export function withEntryLabel(model: FormModel, path: string, message: string): string {
  const match = ENTRY_PATH.exec(path)
  const group = match ? model.fields.find((field) => field.name === match[1]) : undefined
  if (!match || group?.widget !== 'group') return message
  const label = `${group.itemLabel ?? group.noun} ${Number(match[2]) + 1}`
  // "Choose the organism." → "choose …"; an acronym first ("MRSA does not …") keeps its capitals.
  return `${label}: ${lowerNoun(message)}`
}

/**
 * The plain message for one failed keyword at a located field, a field of a
 * group entry named by its entry: "Isolate 2: choose the organism."
 */
export function locationMessage(
  model: FormModel,
  location: FieldLocation,
  keyword: string,
  document?: Readonly<Record<string, unknown>>,
  pointer?: string,
): string {
  return withEntryLabel(
    model,
    location.path,
    baseMessage(model, location, keyword, document, pointer),
  )
}

/**
 * Sort key of a location: layout order, then entry position, then the entry's
 * field order, then an antibiotic's place in its susceptibility results.
 */
function locationOrder(model: FormModel, location: FieldLocation): number[] {
  if (!location.entry) {
    return [model.fields.indexOf(location.field), -1, -1, -1]
  }
  const { group, index } = location.entry
  const parent = location.parent
  return [
    model.fields.indexOf(group),
    index,
    group.item?.fields.indexOf(parent ?? location.field) ?? 0,
    parent ? (parent.members?.indexOf(location.field) ?? 0) : -1,
  ]
}

function compareOrder(a: readonly number[], b: readonly number[]): number {
  for (let i = 0; i < a.length; i += 1) {
    if (a[i] !== b[i]) return a[i]! - b[i]!
  }
  return 0
}

/**
 * Plain messages for normalised errors: one per field (a field of each group
 * entry counts on its own), in layout order, then at most one form-level
 * message for properties that are not on the form (whose names are never shown).
 */
export function messagesFor(
  model: FormModel,
  errors: readonly NormalisedError[],
  document: Record<string, unknown> = {},
): KeyedFieldError[] {
  const located: { location: FieldLocation; error: NormalisedError }[] = []
  let unknown: NormalisedError | null = null
  for (const error of errors) {
    const location = locateField(model, error.path)
    if (!location) {
      unknown ??= error
      continue
    }
    // The first error at a field is the one shown (as Ajv reports them).
    if (located.some((found) => found.location.path === location.path)) continue
    located.push({ location, error })
  }
  located.sort((a, b) =>
    compareOrder(locationOrder(model, a.location), locationOrder(model, b.location)),
  )
  const out: KeyedFieldError[] = located.map(({ location, error }) => {
    const base = baseMessage(model, location, error.keyword, document, error.path)
    return {
      field: attributePath(location.path),
      name: location.path,
      keyword: error.keyword,
      base,
      message: withEntryLabel(model, location.path, base),
    }
  })
  if (unknown) {
    out.push({
      field: null,
      name: null,
      keyword: unknown.keyword,
      base: UNKNOWN_FIELD_MESSAGE,
      message: UNKNOWN_FIELD_MESSAGE,
    })
  }
  return out
}

/** A React Hook Form error: what the resolver returns at a path. */
interface HookError {
  type: string
  message: string
}

/**
 * Put an error at a path below `attributes` in the nested shape React Hook
 * Form reads (`isolates.0.organism` → `{ isolates: [{ organism }] }`). A
 * group's errors are an array, so React Hook Form moves its entries' errors
 * with the entries when one is removed; an error on the group as a whole goes
 * to the array's `root`, as React Hook Form keeps field-array errors.
 */
function setError(target: Record<string, unknown>, path: string, error: HookError, group: boolean) {
  const segments = path.split('.')
  let node: Record<string, unknown> = target
  segments.forEach((segment, position) => {
    const last = position === segments.length - 1
    if (last && !group) {
      node[segment] = error
      return
    }
    const nextIsIndex = !last && /^\d+$/.test(segments[position + 1]!)
    if (typeof node[segment] !== 'object' || node[segment] === null) {
      node[segment] = nextIsIndex || (last && group) ? [] : {}
    }
    node = node[segment] as Record<string, unknown>
    if (last) node.root = error
  })
}

/**
 * The message React Hook Form holds at a path below `attributes` (from the
 * resolver), including a group's own error at its `root`.
 */
export function hookErrorAt(errors: unknown, path: string): string | undefined {
  let node: unknown = errors
  for (const segment of path.split('.')) {
    if (typeof node !== 'object' || node === null) return undefined
    node = (node as Record<string, unknown>)[segment]
  }
  if (typeof node !== 'object' || node === null) return undefined
  const { message, root } = node as { message?: unknown; root?: { message?: unknown } }
  if (typeof message === 'string') return message
  return typeof root?.message === 'string' ? root.message : undefined
}

/**
 * Every place an error can be shown below `attributes`, in page order: each
 * field, and for a group, the group itself and then each entry's fields; for
 * susceptibility results, the results as a whole and then each antibiotic.
 */
export function attributeErrorPaths(model: FormModel, values: Readonly<AttributeValues>): string[] {
  return model.fields.flatMap((field) => {
    if (field.widget !== 'group' || !field.item) return [field.name]
    const entries = values[field.name]
    const count = Math.max(Array.isArray(entries) ? entries.length : 0, field.maxItems ?? 0)
    const item = field.item
    return [
      field.name,
      ...Array.from({ length: count }, (_, index) =>
        item.fields.flatMap((inner) => {
          const path = `${field.name}.${index}.${inner.name}`
          return [path, ...(inner.members ?? []).map((member) => `${path}.${member.name}`)]
        }),
      ).flat(),
    ]
  })
}

/** Validate a document and describe the errors for the error summary. */
export function attributeErrors(model: FormModel, document: Record<string, unknown>): FieldError[] {
  return messagesFor(model, validateAttributes(model, document), document).map(
    ({ field, message }) => ({
      field,
      message,
    }),
  )
}

/**
 * React Hook Form resolver for form values shaped `{ attributes, ... }`:
 * converts the controls to the API document (`toDocument`), validates it with
 * Ajv and returns errors at `attributes.<field>` (a property that is not on
 * the form goes to `root`). Other values are left to the caller.
 */
export function attributesResolver<T extends FieldValues & { attributes: AttributeValues }>(
  model: FormModel,
): Resolver<T> {
  return async (values) => {
    const document = toDocument(model, values.attributes)
    const found = messagesFor(model, validateAttributes(model, document), document)
    if (found.length === 0) return { values, errors: {} }
    const attributes: Record<string, unknown> = {}
    const errors: Record<string, unknown> = {}
    // Groups as a whole first, so their entries' errors are added inside them.
    const groups = new Set(
      model.fields.filter((field) => field.widget === 'group').map((field) => field.name),
    )
    const ordered = [...found].sort(
      (a, b) => Number(!groups.has(a.name ?? '')) - Number(!groups.has(b.name ?? '')),
    )
    for (const error of ordered) {
      // Without the entry's name: the form adds it from the entry's position when it shows the error.
      const hookError = { type: error.keyword, message: error.base }
      if (error.name === null) errors.root = hookError
      else setError(attributes, error.name, hookError, groups.has(error.name))
    }
    if (Object.keys(attributes).length > 0) errors.attributes = attributes
    return { values: {}, errors: errors as FieldErrors<T> }
  }
}
