import { CircleAlert, Info } from 'lucide-react'

import { RadioGroup, RadioGroupItem } from '@/components/ui/radio-group'

import { attributeFieldId } from './ajvResolver'
import {
  clearedKey,
  isUrineOnly,
  lettersOf,
  panelRows,
  type FormField,
  type FormShape,
  type ItemValues,
} from './formModel'
import {
  CLEARED_LETTERS_NOTE,
  LETTER_CHOICES,
  NO_ORGANISM_TEXT,
  NO_PANEL_TEXT,
  URINE_ONLY_TEXT,
} from './groupText'

interface SusceptibilityFieldProps {
  item: FormShape
  /** The entry's susceptibility results (widget `panel`). */
  field: FormField
  /** Path below `attributes`: "isolates.0.susceptibility". */
  path: string
  values: ItemValues
  /** The error message at a path below `attributes` (the results, or one antibiotic). */
  errorFor: (path: string) => string | undefined
  /** Long help is shown once, on the first entry. */
  showHelp: boolean
  /** A letter chosen by hand ("" for Not tested). */
  onLetter: (code: string, letter: string) => void
}

function ErrorLine({ id, message }: { id?: string; message: string }) {
  return (
    <p id={id} className="flex items-start gap-1 text-sm font-semibold text-error">
      <CircleAlert aria-hidden="true" className="mt-0.5 size-4 shrink-0" />
      <span>
        <span className="sr-only">Error:</span> {message}
      </span>
    </p>
  )
}

/**
 * An isolate's susceptibility results (plan S3b.13, "Renderer"): a fieldset
 * under the phenotypes with the illustrative-panel line, then one row per
 * antibiotic on the chosen organism's panel, in the panel's fixed order, never
 * sorted, without the antibiotics left out for that organism. Each row is a
 * radio group S, I, R, Not tested ("Not tested" by default; it sends nothing):
 * Tab moves between rows, the arrow keys within one. The row label has three
 * parts: the reference name (the only part in the `antibiogram-agent-name`
 * slot), the code, and "(urine isolates)" for urine-only agents. Results
 * only: nothing here names an antibiotic as a choice, ranks or colours them.
 */
export function SusceptibilityField({
  item,
  field,
  path,
  values,
  errorFor,
  showHelp,
  onLetter,
}: SusceptibilityFieldProps) {
  const id = attributeFieldId(path)
  const legendId = `${id}-legend`
  const hintId = `${id}-hint`
  const illustrativeId = `${id}-illustrative`
  const errorId = `${id}-error`
  const error = errorFor(path)
  const help = showHelp ? field.description : undefined
  const illustrative = field.panel?.illustrative
  const rows = panelRows(item, field, values)
  const letters = lettersOf(values[field.name])
  const shown = new Set(rows.kind === 'rows' ? rows.members.map((member) => member.name) : [])
  // An error on an antibiotic that has no row now (only from the server): shown under the rows.
  const others = (field.members ?? []).flatMap((member) => {
    if (shown.has(member.name)) return []
    const message = errorFor(`${path}.${member.name}`)
    return message ? [{ member, message }] : []
  })
  const cleared = values[clearedKey(field.name)] === true
  return (
    <fieldset
      id={id}
      tabIndex={-1}
      aria-labelledby={legendId}
      aria-describedby={
        [error ? errorId : null, help ? hintId : null, illustrative ? illustrativeId : null]
          .filter(Boolean)
          .join(' ') || undefined
      }
      data-slot="susceptibility"
      className="m-0 flex min-w-0 flex-col gap-2 border-0 p-0 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus"
    >
      <legend id={legendId} className="mb-2 p-0 text-sm font-semibold text-text">
        {field.label}
      </legend>
      {help ? (
        <p id={hintId} className="text-sm text-muted">
          {help}
        </p>
      ) : null}
      {illustrative ? (
        <p id={illustrativeId} data-slot="illustrative-panel" className="text-sm text-muted">
          {illustrative}
        </p>
      ) : null}
      {error ? <ErrorLine id={errorId} message={error} /> : null}
      {rows.kind === 'no-organism' ? (
        <p data-slot="susceptibility-empty" className="text-sm text-muted">
          {NO_ORGANISM_TEXT}
        </p>
      ) : rows.kind === 'no-panel' ? (
        <p data-slot="susceptibility-empty" className="text-sm text-muted">
          {NO_PANEL_TEXT}
        </p>
      ) : (
        <div data-slot="susceptibility-rows" className="flex flex-col">
          {rows.members.map((member) => {
            const rowPath = `${path}.${member.name}`
            const rowId = attributeFieldId(rowPath)
            const rowError = errorFor(rowPath)
            const rowErrorId = `${rowId}-error`
            const urineOnly = isUrineOnly(field, member.name)
            const letter = letters[member.name] ?? ''
            return (
              <div
                key={member.name}
                role="radiogroup"
                aria-label={`${member.label}, ${member.name}${urineOnly ? ` ${URINE_ONLY_TEXT}` : ''}`}
                aria-describedby={rowError ? rowErrorId : undefined}
                data-slot="susceptibility-row"
                className="grid grid-cols-1 items-center gap-x-4 gap-y-1 border-b border-border-subtle py-2 sm:grid-cols-[minmax(0,1fr)_auto]"
              >
                <span data-slot="susceptibility-label" className="text-base text-text">
                  <span data-slot="antibiogram-agent-name">{member.label}</span>{' '}
                  <span className="text-sm text-muted">{member.name}</span>
                  {urineOnly ? (
                    <>
                      {' '}
                      <span className="text-sm text-muted">{URINE_ONLY_TEXT}</span>
                    </>
                  ) : null}
                </span>
                <RadioGroup className="flex-row flex-wrap gap-x-4 gap-y-1">
                  {LETTER_CHOICES.map((choice, position) => (
                    <RadioGroupItem
                      key={choice.label}
                      id={position === 0 ? rowId : `${rowId}-${position}`}
                      name={`attributes.${rowPath}`}
                      value={choice.value}
                      checked={letter === choice.value}
                      onChange={() => onLetter(member.name, choice.value)}
                      aria-invalid={rowError ? true : undefined}
                      label={choice.label}
                      className="items-center"
                    />
                  ))}
                </RadioGroup>
                {rowError ? (
                  <div className="sm:col-span-2">
                    <ErrorLine id={rowErrorId} message={rowError} />
                  </div>
                ) : null}
              </div>
            )
          })}
        </div>
      )}
      {others.map(({ member, message }) => (
        <div key={member.name} id={attributeFieldId(`${path}.${member.name}`)} tabIndex={-1}>
          <ErrorLine message={message} />
        </div>
      ))}
      <p
        data-slot="cleared-note"
        role="status"
        aria-live="polite"
        className={cleared ? 'flex items-start gap-1 text-sm text-text' : 'sr-only'}
      >
        {cleared ? (
          <>
            <Info aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-info" />
            <span>{CLEARED_LETTERS_NOTE}</span>
          </>
        ) : null}
      </p>
    </fieldset>
  )
}
