import { useEffect, useRef, useState } from 'react'
import { CircleAlert, Info } from 'lucide-react'
import {
  useFieldArray,
  useFormContext,
  useFormState,
  useWatch,
  type UseFormRegisterReturn,
  type UseFormReturn,
} from 'react-hook-form'

import { Field } from '@/components/form/Field'
import { Button } from '@/components/ui/button'
import { Checkbox } from '@/components/ui/checkbox'

import { attributeFieldId } from './ajvResolver'
import { lowerNoun } from './fieldMessages'
import {
  applicableOptions,
  clearedKey,
  emptyItemValues,
  entryHasValues,
  groupingField,
  keptFromKey,
  keptKey,
  keptValues,
  requiredFields,
  settleEntry,
  toDocument,
  type FormField,
  type FormShape,
  type ItemValues,
} from './formModel'
import { fullGroupNote, groupKeptNote, keptNote } from './groupText'
import { SchemaField } from './SchemaField'
import { SusceptibilityField } from './SusceptibilityField'

/** The form values as this component reads them: repeatable groups under `attributes`. */
type GroupForm = { attributes: Record<string, ItemValues[]> }
type EntryPath = `attributes.${string}.${number}.${string}`

interface RepeatableGroupFieldProps {
  /** The group (widget `group`): its item form, item label and entry limits. */
  field: FormField
  /**
   * The layout section is not named after the group: the group shows its own
   * label and is a labelled group. Otherwise the section's heading names it.
   */
  showLabel: boolean
  /** React Hook Form `register` for a path below `attributes`. */
  register: (path: string) => UseFormRegisterReturn
  /** The error message at a path below `attributes` ("isolates", "isolates.0.organism"). */
  errorFor: (path: string) => string | undefined
  /** The current choices switch the group off (the culture result is not "Organism isolated"). */
  disabled: boolean
  /** Why it is off: "Only when the culture result is “Organism isolated”." */
  disabledNote?: string | null
  /** The choice that switches it on ("Culture result", "Organism isolated"), for the kept-entries note. */
  requiredChoice?: { field: FormField; label: string } | null
}

/**
 * A repeatable group of a schema-driven form (plan S3b.5): the culture's
 * isolates. Each entry is a bordered fieldset ("Isolate 1") with its own
 * fields; entries are added up to the schema's `maxItems` and removed down to
 * its `minItems`. A multi-select shows only the options that apply to the
 * entry's organism (`x-eligible-groups` through `x-enum-groups`) and only
 * once its screen is ticked. Nothing the user ticked is lost: values that stop
 * applying (another organism, the screen unticked) are kept, not sent, and
 * come back when they apply again; a note says so until the user changes that
 * entry's phenotypes. While the group is switched off its entries are kept
 * too, hidden and not sent. An entry's susceptibility results (S3b.13) show
 * the rows of its organism's panel; an organism change clears the letters
 * that are no longer rows, with a note. Validation is Ajv's.
 */
export function RepeatableGroupField({
  field,
  showLabel,
  register,
  errorFor,
  disabled,
  disabledNote,
  requiredChoice,
}: RepeatableGroupFieldProps) {
  const form = useFormContext() as unknown as UseFormReturn<GroupForm>
  const { control, getValues, setValue, trigger } = form
  const { isSubmitted } = useFormState({ control })
  const name = `attributes.${field.name}` as const
  const { fields: entries, append, remove } = useFieldArray({ control, name })
  const values = useWatch({ control, name }) as ItemValues[] | undefined
  const item: FormShape = field.item ?? { fields: [], rules: [] }
  const itemLabel = field.itemLabel ?? field.noun
  const min = field.minItems ?? 0
  const max = field.maxItems ?? 1
  const [announcement, setAnnouncement] = useState('')
  const focusAfter = useRef<number | 'add' | null>(null)
  const addButton = useRef<HTMLButtonElement>(null)

  // The live region is emptied when the group is switched off or emptied (a save, a reset),
  // so an old "Isolate 2 added." is not read again later.
  const quiet = disabled || entries.length === 0
  const [wasQuiet, setWasQuiet] = useState(quiet)
  if (quiet !== wasQuiet) {
    setWasQuiet(quiet)
    if (quiet) setAnnouncement('')
  }

  // A group the form needs starts with one empty entry (at least one isolate is required).
  const started = useRef(false)
  useEffect(() => {
    if (disabled || entries.length > 0) {
      started.current = false
      return
    }
    if (started.current) return
    started.current = true
    append(emptyItemValues(field), { shouldFocus: false })
  }, [disabled, entries.length, append, field])

  useEffect(() => {
    const target = focusAfter.current
    if (target === null) return
    focusAfter.current = null
    if (target === 'add') {
      addButton.current?.focus()
      return
    }
    const first = item.fields[0]
    if (first)
      document.getElementById(attributeFieldId(`${field.name}.${target}.${first.name}`))?.focus()
  }, [entries.length, field.name, item.fields])

  const groupId = attributeFieldId(field.name)
  const hintId = `${groupId}-hint`
  const errorId = `${groupId}-error`
  const groupError = errorFor(field.name)
  // Switched off: the entries are hidden but kept. A note in the group's status region says
  // they will not be saved and how to use them; with none entered, the help says when it applies.
  const kept = (values ?? []).filter((entry) => entryHasValues(item, entry)).length
  const keptNoteText =
    disabled && kept > 0 ? groupKeptNote(kept, itemLabel, requiredChoice ?? null) : null
  const hint = disabled ? (keptNoteText ? null : disabledNote) : field.description

  const add = () => {
    if (entries.length >= max) return
    focusAfter.current = entries.length
    append(emptyItemValues(field), { shouldFocus: false })
    setAnnouncement(`${itemLabel} ${entries.length + 1} added.`)
  }

  const removeAt = (index: number) => {
    if (entries.length <= min) return
    const remaining = entries.length - 1
    focusAfter.current = remaining === 0 ? 'add' : Math.min(index, remaining - 1)
    remove(index)
    setAnnouncement(
      index < remaining
        ? `${itemLabel} ${index + 1} removed. The ${lowerNoun(itemLabel)}s after it are numbered again.`
        : `${itemLabel} ${index + 1} removed.`,
    )
  }

  /**
   * Show again, or keep, the entry's ticked values after its organism or
   * screen changed (`previous`: the entry before the change). After a refused
   * save the lists are checked again even when their values did not change,
   * so an error on a list the change switched off or made empty goes.
   */
  const settle = (index: number, previous: ItemValues) => {
    const path = `${name}.${index}` as const
    const current = getValues(path) ?? emptyItemValues(field)
    const next = settleEntry(item, current, previous)
    for (const multi of item.fields) {
      // A multi-select's shown, kept and origin values; susceptibility letters and their note.
      const keys =
        multi.widget === 'checkboxes'
          ? [multi.name, keptKey(multi.name), keptFromKey(multi.name)]
          : multi.widget === 'panel'
            ? [multi.name, clearedKey(multi.name)]
            : []
      for (const key of keys) {
        const empty = key === clearedKey(multi.name) ? false : multi.widget === 'panel' ? {} : []
        if (JSON.stringify(current[key] ?? empty) === JSON.stringify(next[key] ?? empty)) continue
        setValue(`${path}.${key}` as EntryPath, next[key] ?? empty, { shouldDirty: true })
      }
      if (keys.length > 0 && isSubmitted) void trigger(`${path}.${multi.name}` as EntryPath)
    }
  }

  return (
    <div
      id={groupId}
      tabIndex={-1}
      {...(showLabel ? { role: 'group', 'aria-label': field.label } : {})}
      aria-describedby={
        [groupError ? errorId : null, hint ? hintId : null].filter(Boolean).join(' ') || undefined
      }
      data-slot="repeatable-group"
      className="flex flex-col gap-4 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus"
    >
      {showLabel ? <p className="text-sm font-semibold text-text">{field.label}</p> : null}
      {hint ? (
        <p id={hintId} data-slot="group-hint" className="text-sm text-muted">
          {hint}
        </p>
      ) : null}
      {groupError ? (
        <p id={errorId} className="flex items-start gap-1 text-sm font-semibold text-error">
          <CircleAlert aria-hidden="true" className="mt-0.5 size-4 shrink-0" />
          <span>
            <span className="sr-only">Error:</span> {groupError}
          </span>
        </p>
      ) : null}
      {disabled
        ? null
        : entries.map((entry, index) => (
            <GroupEntry
              key={entry.id}
              group={field}
              item={item}
              index={index}
              values={values?.[index] ?? emptyItemValues(field)}
              register={register}
              errorFor={errorFor}
              showHelp={index === 0}
              canRemove={entries.length > min}
              onRemove={() => removeAt(index)}
              onSettle={(previous) => settle(index, previous)}
              onTick={(multi, next) => {
                // Changing the phenotypes by hand ends what was kept for this entry.
                setValue(`${name}.${index}.${multi.name}` as EntryPath, next, {
                  shouldDirty: true,
                  shouldValidate: isSubmitted,
                })
                for (const key of [keptKey(multi.name), keptFromKey(multi.name)]) {
                  setValue(`${name}.${index}.${key}` as EntryPath, [], { shouldDirty: true })
                }
              }}
              onLetter={(panel, code, letter) => {
                // The antibiotic's own path, so a server error on it goes when it changes.
                setValue(`${name}.${index}.${panel.name}.${code}` as EntryPath, letter, {
                  shouldDirty: true,
                  shouldValidate: isSubmitted,
                })
                // A letter set by hand ends the note about cleared letters.
                if (getValues(`${name}.${index}.${clearedKey(panel.name)}` as EntryPath) === true) {
                  setValue(`${name}.${index}.${clearedKey(panel.name)}` as EntryPath, false, {
                    shouldDirty: true,
                  })
                }
              }}
            />
          ))}
      {disabled ? null : entries.length < max ? (
        <div>
          <Button ref={addButton} type="button" variant="secondary" onClick={add}>
            Add {lowerNoun(itemLabel)}
          </Button>
        </div>
      ) : (
        <p data-slot="group-full" className="text-sm text-muted">
          {fullGroupNote(entries.length, max, itemLabel)}
        </p>
      )}
      {/* One status region: the kept-entries note while switched off (shown, in the info style),
          otherwise the add and remove announcements (read only). */}
      <p
        data-slot="group-status"
        role="status"
        aria-live="polite"
        className={keptNoteText ? 'flex items-start gap-1 text-sm text-text' : 'sr-only'}
      >
        {keptNoteText ? (
          <>
            <Info aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-info" />
            <span>{keptNoteText}</span>
          </>
        ) : (
          announcement
        )}
      </p>
    </div>
  )
}

interface GroupEntryProps {
  group: FormField
  item: FormShape
  index: number
  values: ItemValues
  register: (path: string) => UseFormRegisterReturn
  errorFor: (path: string) => string | undefined
  /** Long help is shown once, on the first entry. */
  showHelp: boolean
  canRemove: boolean
  onRemove: () => void
  /** The organism or the screen changed: settle the entry's ticked values (`previous`: before the change). */
  onSettle: (previous: ItemValues) => void
  onTick: (field: FormField, next: string[]) => void
  /** A letter of the susceptibility results chosen by hand ("" for Not tested). */
  onLetter: (field: FormField, code: string, letter: string) => void
}

/** Settle the entry after the control's own change has reached the form. */
function settling(
  registration: UseFormRegisterReturn,
  previous: ItemValues,
  onSettle: (previous: ItemValues) => void,
): UseFormRegisterReturn {
  return {
    ...registration,
    onChange: async (event: { target: unknown; type?: unknown }) => {
      const result = await registration.onChange(event)
      onSettle(previous)
      return result
    },
  }
}

/** One entry ("Isolate 2"): its fields in order, the kept note and its remove button. */
function GroupEntry({
  group,
  item,
  index,
  values,
  register,
  errorFor,
  showHelp,
  canRemove,
  onRemove,
  onSettle,
  onTick,
  onLetter,
}: GroupEntryProps) {
  const label = `${group.itemLabel ?? group.noun} ${index + 1}`
  const document = toDocument(item, values)
  const required = requiredFields(item, document)
  const grouping = groupingField(item)
  const pathOf = (inner: FormField) => `${group.name}.${index}.${inner.name}`
  const legendId = `${attributeFieldId(group.name)}-${index}-legend`
  const note = keptNote(keptValues(item, values))
  const organism = grouping
    ? (grouping.options?.find((option) => option.value === values[grouping.name])?.label ?? null)
    : null
  return (
    <fieldset
      aria-labelledby={legendId}
      data-slot="group-entry"
      className="m-0 flex min-w-0 flex-col gap-4 rounded-md border border-border p-4"
    >
      <legend id={legendId} className="px-1 text-base font-semibold text-text">
        {label}
      </legend>
      {item.fields.map((inner) => {
        // Susceptibility results come after the kept note, which belongs to the phenotypes.
        if (inner.widget === 'panel') return null
        const path = pathOf(inner)
        const error = errorFor(path)
        if (inner.widget === 'checkboxes') {
          return (
            <MultiSelect
              key={inner.name}
              item={item}
              field={inner}
              path={path}
              values={values}
              error={error}
              showHelp={showHelp}
              organism={organism}
              onTick={(next) => onTick(inner, next)}
            />
          )
        }
        if (inner.type === 'boolean') {
          return (
            <EntryCheckbox
              key={inner.name}
              field={inner}
              path={path}
              error={error}
              showHelp={showHelp}
              registration={settling(register(path), values, onSettle)}
            />
          )
        }
        const registration = register(path)
        return (
          <SchemaField
            key={inner.name}
            field={inner}
            path={path}
            registration={
              inner === grouping ? settling(registration, values, onSettle) : registration
            }
            error={error}
            required={required.has(inner.name)}
            disabled={false}
            showHelp={showHelp}
          />
        )
      })}
      <p
        data-slot="kept-note"
        role="status"
        aria-live="polite"
        className={note ? 'flex items-start gap-1 text-sm text-text' : 'sr-only'}
      >
        {note ? (
          <>
            <Info aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-info" />
            <span>{note}</span>
          </>
        ) : null}
      </p>
      {item.fields
        .filter((inner) => inner.widget === 'panel')
        .map((inner) => (
          <SusceptibilityField
            key={inner.name}
            item={item}
            field={inner}
            path={pathOf(inner)}
            values={values}
            errorFor={errorFor}
            showHelp={showHelp}
            onLetter={(code, letter) => onLetter(inner, code, letter)}
          />
        ))}
      {canRemove ? (
        <div>
          <Button type="button" variant="secondary" onClick={onRemove}>
            Remove {label.charAt(0).toLowerCase() + label.slice(1)}
          </Button>
        </div>
      ) : null}
    </fieldset>
  )
}

interface EntryCheckboxProps {
  field: FormField
  path: string
  error?: string
  showHelp: boolean
  registration: UseFormRegisterReturn
}

/** A yes/no field of an entry: one checkbox named by the field's label, its help and error below. */
function EntryCheckbox({ field, path, error, showHelp, registration }: EntryCheckboxProps) {
  const id = attributeFieldId(path)
  const help = showHelp ? field.description : undefined
  const hintId = help ? `${id}-hint` : undefined
  const errorId = error ? `${id}-error` : undefined
  return (
    <div data-slot="field" className="flex flex-col gap-1">
      <Checkbox
        id={id}
        label={<span className="font-semibold">{field.label}</span>}
        aria-describedby={[errorId, hintId].filter(Boolean).join(' ') || undefined}
        aria-invalid={error ? true : undefined}
        {...registration}
      />
      {help ? (
        <p id={hintId} className="pl-7 text-sm text-muted">
          {help}
        </p>
      ) : null}
      {error ? (
        <p id={errorId} className="flex items-start gap-1 pl-7 text-sm font-semibold text-error">
          <CircleAlert aria-hidden="true" className="mt-0.5 size-4 shrink-0" />
          <span>
            <span className="sr-only">Error:</span> {error}
          </span>
        </p>
      ) : null}
    </div>
  )
}

interface MultiSelectProps {
  item: FormShape
  field: FormField
  path: string
  values: ItemValues
  error?: string
  showHelp: boolean
  /** The entry's organism in words, or null while none is chosen. */
  organism: string | null
  onTick: (next: string[]) => void
}

/**
 * The ticked values of a multi-select, shown only when the entry's rules
 * want it (a complete screen) and listing only the options that apply to the
 * organism. With none that apply, a line says so.
 */
function MultiSelect({
  item,
  field,
  path,
  values,
  error,
  showHelp,
  organism,
  onTick,
}: MultiSelectProps) {
  const document = toDocument(item, values)
  // Shown only while the rules require it (the resistance screen is complete), or to show an error.
  if (!requiredFields(item, document).has(field.name) && !error) return null
  const id = attributeFieldId(path)
  const ticked = Array.isArray(values[field.name]) ? (values[field.name] as string[]) : []
  const options = applicableOptions(item, field, values)
  if (options.length === 0) {
    return (
      <div data-slot="field" className="flex flex-col gap-1">
        <p className="text-sm font-semibold text-text">{field.label}</p>
        <p id={id} tabIndex={-1} className="text-sm text-muted">
          {organism ? `None of these apply to ${organism}.` : 'Choose the organism first.'}
        </p>
        {error ? (
          <p className="flex items-start gap-1 text-sm font-semibold text-error">
            <CircleAlert aria-hidden="true" className="mt-0.5 size-4 shrink-0" />
            <span>
              <span className="sr-only">Error:</span> {error}
            </span>
          </p>
        ) : null}
      </div>
    )
  }
  return (
    <Field
      id={id}
      label={field.label}
      hint={showHelp ? field.description : undefined}
      error={error}
      group
    >
      {(control) => (
        <div className="flex flex-col gap-2">
          {options.map((option, position) => {
            const value = String(option.value)
            return (
              <Checkbox
                key={value}
                id={position === 0 ? control.id : `${control.id}-${position}`}
                name={path}
                value={value}
                aria-invalid={control['aria-invalid']}
                checked={ticked.includes(value)}
                onChange={(event) =>
                  onTick(
                    options
                      .map((candidate) => String(candidate.value))
                      .filter((candidate) =>
                        candidate === value ? event.target.checked : ticked.includes(candidate),
                      ),
                  )
                }
                label={option.label}
              />
            )
          })}
        </div>
      )}
    </Field>
  )
}
