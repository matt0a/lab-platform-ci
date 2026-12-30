import { useEffect, useId, useRef, useState, type FocusEvent, type FormEvent } from 'react'

import type { AuditDepartment } from '@/api/audit'
import { ErrorSummary } from '@/components/form/ErrorSummary'
import { Field } from '@/components/form/Field'
import type { FieldError } from '@/components/form/fieldErrors'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Select } from '@/components/ui/select'
import { formatDate } from '@/lib/format'

import { ACTION_LABELS } from './auditDisplay'
import { AUDIT_ACTIONS, FIRST_DAY, isAuditDay, LAST_DAY, type AuditSearch } from './auditSearch'

export type AuditFilterValues = Pick<AuditSearch, 'department' | 'action' | 'from' | 'to'>

interface AuditFiltersProps {
  /** The filters in the URL; the form starts again from them whenever they change from outside. */
  value: AuditFilterValues
  /**
   * Departments for the filter, code and name: the audit log's own list (every department,
   * restricted ones included) once it has answered, before that the ones the client knows.
   */
  departments: readonly AuditDepartment[]
  /** Apply valid filters (writes them to the URL, back to page 1). */
  onApply: (filters: AuditFilterValues) => void
}

/** A date input the browser holds a partial date in (`11/20/yyyy`): its value is '' then. */
const isPartial = (input: HTMLInputElement | null) => input?.validity.badInput === true

const filtersKey = (value: AuditFilterValues) =>
  [value.department, value.action, value.from, value.to].join('|')

/**
 * The audit log's filters (plan S3.5): department, action and a range of
 * Guyana calendar days, applied together with one button, so a half-typed
 * date never sends a request. Invalid or incomplete dates are named in an
 * error summary that takes focus (ui-standards "Error summary"). The form is
 * never remounted, so focus stays where the user left it on submit.
 */
export function AuditFilters({ value, departments, onApply }: AuditFiltersProps) {
  const idBase = useId()
  const fieldId = (field: string) => `${idBase}-${field}`
  const [department, setDepartment] = useState(value.department ?? '')
  const [action, setAction] = useState<string>(value.action ?? '')
  const [from, setFrom] = useState(value.from ?? '')
  const [to, setTo] = useState(value.to ?? '')
  const [partial, setPartial] = useState({ from: false, to: false })
  const [errors, setErrors] = useState<FieldError[]>([])
  const [submitCount, setSubmitCount] = useState(0)
  const fromRef = useRef<HTMLInputElement>(null)
  const toRef = useRef<HTMLInputElement>(null)

  // New filters from outside (back, a link, a value the page dropped): start again from them.
  const [synced, setSynced] = useState(() => filtersKey(value))
  const key = filtersKey(value)
  if (key !== synced) {
    setSynced(key)
    setDepartment(value.department ?? '')
    setAction(value.action ?? '')
    setFrom(value.from ?? '')
    setTo(value.to ?? '')
    setPartial({ from: false, to: false })
    setErrors([])
  }

  // The native date controls follow the URL too. A half-typed date is held by the browser alone
  // (value '' with badInput), so setting React state to '' again would leave it on screen: write
  // the DOM value, which clears it (Codex round 3).
  const urlFrom = value.from ?? ''
  const urlTo = value.to ?? ''
  useEffect(() => {
    if (fromRef.current) fromRef.current.value = urlFrom
    if (toRef.current) toRef.current.value = urlTo
  }, [key, urlFrom, urlTo])

  /** On leaving a date field: say at once whether it holds an incomplete date (design round 2). */
  const checkPartial = (field: 'from' | 'to') => (event: FocusEvent<HTMLInputElement>) => {
    const bad = event.currentTarget.validity.badInput
    setPartial((now) => (now[field] === bad ? now : { ...now, [field]: bad }))
  }

  // A department the list does not name (yet) stays chosen as "Department not found" (M1.7, C26):
  // never its code, and never a name the client was not given (a restricted department, D55).
  const listed = department === '' || departments.some((option) => option.code === department)

  function apply(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const fromPartial = isPartial(fromRef.current)
    const toPartial = isPartial(toRef.current)
    setPartial({ from: fromPartial, to: toPartial })
    const found: FieldError[] = []
    if (fromPartial || (from !== '' && !isAuditDay(from))) {
      found.push({
        field: 'from',
        message: 'Enter a complete first day, for example 16 Nov 2026, or clear it.',
      })
    }
    if (toPartial || (to !== '' && !isAuditDay(to))) {
      found.push({
        field: 'to',
        message: 'Enter a complete last day, for example 16 Nov 2026, or clear it.',
      })
    }
    if (found.length === 0 && from !== '' && to !== '' && to < from) {
      found.push({
        field: 'to',
        message: 'The last day must be the same as or after the first day.',
      })
    }
    setErrors(found)
    setSubmitCount((count) => count + 1)
    if (found.length > 0) return
    onApply({
      department: department || undefined,
      action: (action || undefined) as AuditFilterValues['action'],
      from: from || undefined,
      to: to || undefined,
    })
  }

  const errorFor = (field: 'from' | 'to') => errors.find((e) => e.field === field)?.message
  const fromHint = partial.from
    ? 'Not a complete date'
    : from === ''
      ? 'Any day'
      : isAuditDay(from)
        ? formatDate(from)
        : 'Not a complete date'
  const toHint = partial.to
    ? 'Not a complete date'
    : to === ''
      ? 'Includes this day'
      : isAuditDay(to)
        ? `Up to and including ${formatDate(to)}`
        : 'Not a complete date'

  return (
    <form
      noValidate
      onSubmit={apply}
      aria-label="Audit log filters"
      className="flex flex-col gap-4"
      data-slot="audit-filters"
    >
      <ErrorSummary errors={errors} fieldId={fieldId} focusKey={submitCount} />
      {/* Fixed-width columns that fit at 1366 px with a scrollbar; an error wraps under its own field. */}
      <div className="flex flex-wrap items-start gap-4">
        <Field id={fieldId('department')} label="Department" className="w-56">
          {(control) => (
            <Select
              {...control}
              name="department"
              value={department}
              onChange={(event) => setDepartment(event.target.value)}
            >
              <option value="">All departments</option>
              {departments.map((option) => (
                <option key={option.code} value={option.code}>
                  {option.name}
                </option>
              ))}
              {listed ? null : <option value={department}>Department not found</option>}
            </Select>
          )}
        </Field>
        <Field id={fieldId('action')} label="Action" className="w-64">
          {(control) => (
            <Select
              {...control}
              name="action"
              value={action}
              onChange={(event) => setAction(event.target.value)}
            >
              <option value="">All actions</option>
              {AUDIT_ACTIONS.map((key) => (
                <option key={key} value={key}>
                  {ACTION_LABELS[key]}
                </option>
              ))}
            </Select>
          )}
        </Field>
        <Field
          id={fieldId('from')}
          label="From"
          hint={fromHint}
          error={errorFor('from')}
          className="w-44"
        >
          {(control) => (
            <Input
              {...control}
              ref={fromRef}
              type="date"
              name="from"
              min={FIRST_DAY}
              max={LAST_DAY}
              value={from}
              onChange={(event) => {
                setFrom(event.target.value)
                setPartial((now) => ({ ...now, from: false }))
              }}
              onBlur={checkPartial('from')}
            />
          )}
        </Field>
        <Field id={fieldId('to')} label="To" hint={toHint} error={errorFor('to')} className="w-44">
          {(control) => (
            <Input
              {...control}
              ref={toRef}
              type="date"
              name="to"
              min={FIRST_DAY}
              max={LAST_DAY}
              value={to}
              onChange={(event) => {
                setTo(event.target.value)
                setPartial((now) => ({ ...now, to: false }))
              }}
              onBlur={checkPartial('to')}
            />
          )}
        </Field>
        {/* Below the label row, centred on the 40 px inputs. */}
        <div className="mt-6 flex h-10 items-center">
          <Button type="submit" variant="primary">
            Apply filters
          </Button>
        </div>
      </div>
      <p className="text-sm text-muted">
        Days are Guyana calendar days. Leave a field empty to include everything.
      </p>
    </form>
  )
}
