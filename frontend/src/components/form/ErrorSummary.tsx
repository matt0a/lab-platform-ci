import { useEffect, useId, useRef, type MouseEvent } from 'react'

import { fieldIdFor, type FieldError } from './fieldErrors'

interface ErrorSummaryProps {
  /** Field errors from client validation or the server's Problem Details. */
  errors: readonly FieldError[]
  /** Map a field path to the DOM id of its control (default `fieldIdFor`). */
  fieldId?: (field: string) => string
  /**
   * Change this on every failed submit (e.g. React Hook Form's `submitCount`)
   * to move focus to the summary again. Focus also moves when it first appears.
   */
  focusKey?: unknown
  title?: string
  /**
   * One sentence that says everything the user needs, shown in place of the
   * list and exposed as the region's description, so it is read with the title
   * when the summary takes focus.
   */
  description?: string
}

/**
 * "There is a problem" summary at the top of a form (ui-standards "Error
 * summary"). It takes focus when it appears or `focusKey` changes; each link
 * moves focus to its field. Renders nothing when there are no errors.
 */
export function ErrorSummary({
  errors,
  fieldId = fieldIdFor,
  focusKey,
  title = 'There is a problem',
  description,
}: ErrorSummaryProps) {
  const ref = useRef<HTMLDivElement>(null)
  const headingId = useId()
  const descriptionId = useId()
  const hasErrors = errors.length > 0

  useEffect(() => {
    if (hasErrors) ref.current?.focus()
  }, [hasErrors, focusKey])

  if (!hasErrors) return null

  const focusField = (event: MouseEvent<HTMLAnchorElement>, id: string) => {
    const target = document.getElementById(id)
    if (!target) return
    event.preventDefault()
    // Bring the label or legend into view with the control, then focus it.
    const container = target.closest('[data-slot="field"]') ?? target
    container.scrollIntoView?.({ block: 'start' })
    target.focus({ preventScroll: true })
  }

  return (
    <div
      ref={ref}
      tabIndex={-1}
      role="region"
      aria-labelledby={headingId}
      aria-describedby={description ? descriptionId : undefined}
      data-slot="error-summary"
      className="flex flex-col gap-2 rounded-md border-2 border-error bg-error-bg p-4 text-text focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus"
    >
      <h2 id={headingId} className="text-lg">
        {title}
      </h2>
      {description ? (
        <p id={descriptionId} className="text-sm font-semibold text-error">
          {description}
        </p>
      ) : (
        <ul className="flex list-none flex-col gap-1 p-0 text-sm">
          {errors.map((error, index) => {
            const key = `${error.field ?? ''}-${index}`
            if (!error.field) {
              return (
                <li key={key} className="font-semibold text-error">
                  {error.message}
                </li>
              )
            }
            const id = fieldId(error.field)
            return (
              <li key={key}>
                <a
                  href={`#${id}`}
                  onClick={(event) => focusField(event, id)}
                  className="font-semibold text-error underline underline-offset-2 hover:no-underline"
                >
                  {error.message}
                </a>
              </li>
            )
          })}
        </ul>
      )}
    </div>
  )
}
