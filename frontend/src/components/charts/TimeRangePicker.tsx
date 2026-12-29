import { useId, useState, type FormEvent } from 'react'

import { ErrorSummary } from '@/components/form/ErrorSummary'
import { Field } from '@/components/form/Field'
import type { FieldError } from '@/components/form/fieldErrors'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { formatDate, formatDateRange, formatNumber, isCalendarDate } from '@/lib/format'
import {
  guyanaToday,
  inclusiveDays,
  MAX_CUSTOM_DAYS,
  RANGE_LABELS,
  RANGE_PRESETS,
  resolveTimeRange,
  validateCustomRange,
  type DateBounds,
  type RangeKey,
  type TimeRangeSearch,
} from '@/lib/timeRange'
import { cn } from '@/lib/utils'

interface TimeRangePickerProps {
  /** The range from the URL, parsed by `timeRangeSearchSchema` in the route's `validateSearch`. */
  value: TimeRangeSearch
  /** Write the new range back to the URL (`navigate({ search })`). */
  onChange: (next: TimeRangeSearch) => void
  /** The current time; injectable for tests. Defaults to now. */
  now?: Date
  /**
   * First and last day a custom range may use: the metrics API's on the
   * dashboard (`METRICS_DATE_BOUNDS`). None on the results page.
   */
  bounds?: DateBounds
  className?: string
}

const KEYS: readonly RangeKey[] = [...RANGE_PRESETS, 'custom']

const dayCount = (days: number) => `${formatNumber(days)} ${days === 1 ? 'day' : 'days'}`

/**
 * Time range picker (ui-standards "Date-range picker"): presets 7, 30, 60 and
 * 90 days, this quarter and this year (S2.15), and a custom range, in Guyana calendar days, with the resolved dates
 * shown ("18 Oct – 16 Nov 2026"). Controlled: the route keeps the value in the
 * URL. A custom range is only applied when its dates are valid.
 */
export function TimeRangePicker({ value, onChange, now, bounds, className }: TimeRangePickerProps) {
  const at = now ?? new Date()
  const resolved = resolveTimeRange(value, at)
  const today = guyanaToday(at)
  const idBase = useId()
  const labelId = `${idBase}-label`
  const fieldId = (field: string) => `${idBase}-${field}`

  const [customOpen, setCustomOpen] = useState(value.range === 'custom')
  const [from, setFrom] = useState(resolved.from)
  const [to, setTo] = useState(resolved.to)
  const [errors, setErrors] = useState<FieldError[]>([])
  const [submitCount, setSubmitCount] = useState(0)

  /*
   * Follow the URL. When the applied range changes from outside (back and
   * forward, a link, or our own onChange), reset the draft and the Custom
   * panel to match it. Ordinary re-renders keep unapplied edits. This is
   * React's "adjust state when a prop changes" pattern: set during render,
   * guarded by the previous key, so it settles in one extra render.
   */
  const appliedKey = `${value.range}|${value.from ?? ''}|${value.to ?? ''}`
  const [syncedKey, setSyncedKey] = useState(appliedKey)
  if (syncedKey !== appliedKey) {
    setSyncedKey(appliedKey)
    setCustomOpen(value.range === 'custom')
    setFrom(resolved.from)
    setTo(resolved.to)
    setErrors([])
  }

  const selected: RangeKey = customOpen ? 'custom' : value.range
  // Custom dates typed but not applied: preview them, so they are not mistaken for the range in use.
  // Only when the typed dates differ from the range in use (opening Custom on a preset is not a change).
  const pending = customOpen && (from !== resolved.from || to !== resolved.to)
  const draftValid = Object.keys(validateCustomRange(from, to, at, bounds)).length === 0

  const choose = (key: RangeKey) => {
    if (key === 'custom') {
      setFrom(resolved.from)
      setTo(resolved.to)
      setCustomOpen(true)
      return
    }
    setCustomOpen(false)
    setErrors([])
    onChange({ range: key })
  }

  const apply = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const found = validateCustomRange(from, to, at, bounds)
    const list: FieldError[] = (['from', 'to'] as const).flatMap((field) =>
      found[field] ? [{ field, message: found[field] }] : [],
    )
    setErrors(list)
    setSubmitCount((count) => count + 1)
    if (list.length === 0) onChange({ range: 'custom', from, to })
  }

  const errorFor = (field: 'from' | 'to') => errors.find((e) => e.field === field)?.message
  /** The range in use while a custom draft is pending. */
  const showing = resolved.label
  /** Under each date input: the date in house format, whatever the browser shows. */
  const dateHint = (date: string) => (isCalendarDate(date) ? formatDate(date) : 'No date entered')

  return (
    <div data-slot="time-range-picker" className={cn('flex flex-col gap-3', className)}>
      <div className="flex flex-wrap items-center gap-x-4 gap-y-2">
        <div role="group" aria-labelledby={labelId} className="flex items-center gap-3">
          <span id={labelId} className="text-sm font-semibold text-text">
            Time range
          </span>
          <div className="inline-flex">
            {KEYS.map((key, index) => {
              const pressed = selected === key
              return (
                <button
                  key={key}
                  type="button"
                  aria-pressed={pressed}
                  onClick={() => choose(key)}
                  className={cn(
                    'h-9 cursor-pointer border border-border-strong bg-surface px-3 text-sm font-semibold whitespace-nowrap text-text transition-colors hover:bg-subtle focus-visible:relative focus-visible:z-20 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus',
                    index > 0 && '-ml-px',
                    index === 0 && 'rounded-l-md',
                    index === KEYS.length - 1 && 'rounded-r-md',
                    pressed &&
                      'relative z-10 border-primary bg-primary text-on-primary hover:border-primary-hover hover:bg-primary-hover',
                  )}
                >
                  {RANGE_LABELS[key]}
                </button>
              )
            })}
          </div>
        </div>
        <p className="text-sm text-text" aria-live="polite" data-slot="time-range-resolved">
          {pending ? (
            draftValid ? (
              <>
                {formatDateRange(from, to)}
                <span className="text-muted">
                  {' '}
                  ({dayCount(inclusiveDays(from, to))}), not yet applied. Showing {showing}.
                </span>
              </>
            ) : (
              <span className="text-muted">
                Custom range not yet applied. Enter the dates, then select Apply range. Showing{' '}
                {showing}.
              </span>
            )
          ) : (
            <>
              {resolved.label}
              <span className="text-muted"> ({dayCount(resolved.days)})</span>
            </>
          )}
        </p>
      </div>

      {customOpen ? (
        <form
          noValidate
          onSubmit={apply}
          aria-label="Custom time range"
          className="flex max-w-(--form-max-width) flex-col gap-4"
        >
          <ErrorSummary errors={errors} fieldId={fieldId} focusKey={submitCount} />
          <div className="flex flex-wrap items-start gap-4">
            {/* Fixed-width columns: a long error wraps under its own field, never moving the next one. */}
            <Field
              id={fieldId('from')}
              label="From"
              hint={dateHint(from)}
              error={errorFor('from')}
              className="w-44"
            >
              {(control) => (
                <Input
                  {...control}
                  type="date"
                  name="from"
                  min={bounds?.first}
                  max={today}
                  className="w-full"
                  value={from}
                  onChange={(event) => setFrom(event.target.value)}
                />
              )}
            </Field>
            <Field
              id={fieldId('to')}
              label="To (inclusive)"
              className="w-44"
              hint={dateHint(to)}
              error={errorFor('to')}
            >
              {(control) => (
                <Input
                  {...control}
                  type="date"
                  name="to"
                  min={bounds?.first}
                  max={today}
                  className="w-full"
                  value={to}
                  onChange={(event) => setTo(event.target.value)}
                />
              )}
            </Field>
            {/* Offset by the label height so the button lines up with the inputs. */}
            <Button type="submit" variant="secondary" className="mt-6">
              Apply range
            </Button>
          </div>
          <p className="text-sm text-muted">
            Dates are Guyana calendar days{bounds ? ` from ${formatDate(bounds.first)}` : ''}. A
            range can be up to {MAX_CUSTOM_DAYS} days long.
          </p>
        </form>
      ) : null}
    </div>
  )
}
