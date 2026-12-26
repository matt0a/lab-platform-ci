import type { ReactNode } from 'react'
import { CircleAlert } from 'lucide-react'

import { cn } from '@/lib/utils'

/** Props a Field hands to its control so label, help and error text are wired up. */
export interface FieldControlProps {
  id: string
  'aria-describedby'?: string
  'aria-invalid'?: true
  'aria-required'?: true
}

interface FieldProps {
  /** DOM id of the control (or of the first option in a group); ErrorSummary links here. */
  id: string
  /** Visible label, with the unit in brackets: "Glucose (mmol/L)". */
  label: ReactNode
  /** Help text below the control: units, plausible range, format. */
  hint?: ReactNode
  /** Error message: what is wrong and how to fix it. */
  error?: string
  /** Shows "(required)" in words; the control gets `aria-required`. */
  required?: boolean
  /**
   * For radio and checkbox groups: render a fieldset whose legend is the label.
   * The control function receives the id for the first option.
   */
  group?: boolean
  className?: string
  children: (control: FieldControlProps) => ReactNode
}

/**
 * A form field: visible label above, the control, help text and error text
 * below (ui-standards "Inputs"). Help and error text are linked to the control
 * with `aria-describedby`; the error has an icon and an "Error:" prefix for
 * screen readers, never colour alone.
 */
export function Field({
  id,
  label,
  hint,
  error,
  required = false,
  group = false,
  className,
  children,
}: FieldProps) {
  const hintId = hint ? `${id}-hint` : undefined
  const errorId = error ? `${id}-error` : undefined
  const describedBy = [errorId, hintId].filter(Boolean).join(' ') || undefined

  // In a fieldset the legend carries "required" for everyone; on a single
  // control `aria-required` announces it, so the visible words are hidden.
  // The space sits outside the span so it survives accessible-name trimming.
  const requiredMarker = required ? (
    <>
      {' '}
      <span className="font-normal text-muted" aria-hidden={group ? undefined : true}>
        (required)
      </span>
    </>
  ) : null

  const helpAndError = (
    <>
      {hint ? (
        <p id={hintId} className="text-sm text-muted">
          {hint}
        </p>
      ) : null}
      {error ? (
        <p
          id={errorId}
          className="relative flex items-start gap-1 text-sm font-semibold text-error"
        >
          <CircleAlert aria-hidden="true" className="mt-0.5 size-4 shrink-0" />
          <span>
            <span className="sr-only">Error:</span> {error}
          </span>
        </p>
      ) : null}
    </>
  )

  if (group) {
    return (
      <fieldset
        data-slot="field"
        id={`${id}-group`}
        aria-describedby={describedBy}
        className={cn('m-0 flex min-w-0 flex-col gap-2 border-0 p-0', className)}
      >
        <legend className="mb-2 p-0 text-sm font-semibold text-text">
          {label}
          {requiredMarker}
        </legend>
        {children({ id, 'aria-invalid': error ? true : undefined })}
        {helpAndError}
      </fieldset>
    )
  }

  return (
    <div data-slot="field" className={cn('flex flex-col gap-1', className)}>
      <label htmlFor={id} className="text-sm font-semibold text-text">
        {label}
        {requiredMarker}
      </label>
      {children({
        id,
        'aria-describedby': describedBy,
        'aria-invalid': error ? true : undefined,
        'aria-required': required ? true : undefined,
      })}
      {helpAndError}
    </div>
  )
}
