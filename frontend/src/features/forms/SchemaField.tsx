import type { KeyboardEvent } from 'react'
import type { UseFormRegisterReturn } from 'react-hook-form'

import { Field, type FieldControlProps } from '@/components/form/Field'
import { Checkbox } from '@/components/ui/checkbox'
import { Input } from '@/components/ui/input'
import { RadioGroup, RadioGroupItem } from '@/components/ui/radio-group'
import { Select } from '@/components/ui/select'
import { Textarea } from '@/components/ui/textarea'
import { cn } from '@/lib/utils'

import { attributeFieldId } from './ajvResolver'
import { lowerNoun } from './fieldMessages'
import { fieldHint, hintBesideNote, referenceRangeText, type PatientSex } from './fieldText'
import type { FormField } from './formModel'

interface SchemaFieldProps {
  field: FormField
  /** Path below `attributes`: the field's name, or "isolates.0.organism" in a group entry. */
  path?: string
  registration: UseFormRegisterReturn
  error?: string
  required: boolean
  status?: string | null
  disabled: boolean
  /** Why the field is disabled, e.g. "Not used for RDT." */
  disabledNote?: string | null
  sex?: PatientSex | null
  /** Show the help text (false repeats no long help on a second group entry). */
  showHelp?: boolean
  /**
   * For a radio or checkbox group that is the only field of its layout section
   * and named like it: the label is the section's heading, at this level, so
   * no heading sits above a field with the same name.
   */
  labelHeading?: 2 | 3
  /** The id of that heading (the section is labelled by it). */
  labelHeadingId?: string
}

/**
 * One scalar field of a schema-driven form (plan S1.13): a Field with its
 * label (unit in brackets), help text and the control for its widget.
 */
export function SchemaField({
  field,
  path = field.name,
  registration,
  error,
  required,
  status = null,
  disabled,
  disabledNote: note,
  sex,
  showHelp = true,
  labelHeading,
  labelHeadingId,
}: SchemaFieldProps) {
  const id = attributeFieldId(path)
  const help = showHelp ? fieldHint(field) : undefined
  const hint = disabled && note ? hintBesideNote(note, help) : help
  const group = field.widget === 'radio' || field.widget === 'checkbox'
  const Heading = labelHeading === 3 ? 'h3' : 'h2'
  // A disabled field reads as such: muted label, and the reason first in its help.
  const text = disabled ? <span className="text-muted">{field.label}</span> : field.label
  const label =
    labelHeading && group ? (
      <Heading id={labelHeadingId} className="inline text-lg font-semibold text-text">
        {text}
      </Heading>
    ) : (
      text
    )
  return (
    <Field id={id} label={label} hint={hint} error={error} required={required} group={group}>
      {(control) => (
        <FieldControl
          field={field}
          control={{ ...control, disabled: disabled || undefined }}
          registration={registration}
          status={status}
          sex={sex}
        />
      )}
    </Field>
  )
}

interface SchemaControlProps {
  field: FormField
  control: FieldControlProps & { disabled?: boolean }
  registration: UseFormRegisterReturn
  status: string | null
  sex?: PatientSex | null
}

/** Upper-case as typed, keeping the caret where it was (kit lot numbers). */
function withUppercase(registration: UseFormRegisterReturn): UseFormRegisterReturn {
  return {
    ...registration,
    onChange: (event: { target: unknown; type?: unknown }) => {
      const input = event.target as HTMLInputElement
      const upper = input.value.toUpperCase()
      if (upper !== input.value) {
        const { selectionStart, selectionEnd } = input
        input.value = upper
        input.setSelectionRange(selectionStart, selectionEnd)
      }
      return registration.onChange(event)
    },
  }
}

/** Enter in the last field (the comment) saves; Shift and Enter adds a new line. */
function submitOnEnter(event: KeyboardEvent<HTMLTextAreaElement>) {
  if (event.key !== 'Enter' || event.shiftKey || event.nativeEvent.isComposing) return
  event.preventDefault()
  event.currentTarget.form?.requestSubmit()
}

function FieldControl({ field, control, registration, status, sex }: SchemaControlProps) {
  switch (field.widget) {
    case 'number': {
      const reference = referenceRangeText(field, sex)
      const referenceId = `${control.id}-reference`
      const describedBy = [control['aria-describedby'], reference ? referenceId : null]
        .filter(Boolean)
        .join(' ')
      return (
        <div className="flex flex-wrap items-center gap-x-4 gap-y-1">
          <Input
            {...control}
            {...registration}
            aria-describedby={describedBy || undefined}
            inputMode={field.type === 'integer' ? 'numeric' : 'decimal'}
            autoComplete="off"
            spellCheck={false}
            className="max-w-40 text-right"
          />
          {reference || status ? (
            <p id={referenceId} className="text-sm text-muted">
              {reference}
              {status ? (
                <>
                  {reference ? '. ' : ''}
                  <span
                    data-slot="range-status"
                    className={cn(
                      'font-semibold',
                      /critical/i.test(status) ? 'text-error' : 'text-warning',
                    )}
                  >
                    {status}
                  </span>
                </>
              ) : null}
            </p>
          ) : null}
        </div>
      )
    }
    case 'textarea':
      return <Textarea {...control} {...registration} rows={2} onKeyDown={submitOnEnter} />
    case 'date':
      return <Input {...control} {...registration} type="date" className="max-w-48" />
    case 'select':
      return (
        <Select {...control} {...registration} className="max-w-80">
          <option value="">Choose the {lowerNoun(field.noun)}</option>
          {(field.options ?? []).map((option) => (
            <option key={String(option.value)} value={String(option.value)}>
              {option.label}
            </option>
          ))}
        </Select>
      )
    case 'radio':
      return (
        <RadioGroup>
          {(field.options ?? []).map((option, index) => (
            <RadioGroupItem
              key={String(option.value)}
              id={index === 0 ? control.id : `${control.id}-${index}`}
              aria-invalid={control['aria-invalid']}
              disabled={control.disabled}
              {...registration}
              value={String(option.value)}
              label={option.label}
            />
          ))}
        </RadioGroup>
      )
    case 'checkbox':
      return (
        <Checkbox
          id={control.id}
          aria-invalid={control['aria-invalid']}
          {...registration}
          label="Yes"
        />
      )
    case 'text':
      return (
        <Input
          {...control}
          {...(field.uppercase ? withUppercase(registration) : registration)}
          autoComplete="off"
          spellCheck={false}
          autoCapitalize={field.uppercase ? 'characters' : undefined}
          className="max-w-80"
        />
      )
    // Lists and susceptibility results are rendered by RepeatableGroupField (S3b.5, S3b.13),
    // never as a single control.
    case 'checkboxes':
    case 'group':
    case 'panel':
      return null
  }
}
