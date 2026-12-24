import { useEffect, useId, useLayoutEffect, useRef, useState } from 'react'
import { TriangleAlert } from 'lucide-react'

import { Button } from '@/components/ui/button'
import { formatTime } from '@/lib/format'

import type { SaveView } from './saveFlow'

interface SaveProgressNoticeProps {
  view: SaveView<unknown>
  onRetry: () => void
  /** "Cancel the earlier save" while the form waits for one (M1.5d, D159). */
  onCancelEarlier: () => void
}

/**
 * The top-of-form notice while a save is unresolved (plan S1.13b UI fixes):
 * "Save status unknown" sits where the error summary goes, names the record,
 * says how it resolves, and takes focus so it is seen at 1366×768 even though
 * the form below is locked. While the recovery gate checks earlier saves, a
 * one-line status says so. While it waits for an earlier save that is still
 * being sent (M1.5d), a status line says so, with a button to cancel that save
 * instead; the button sits outside the locked form, so it works from the
 * keyboard while the form cannot be used. When the wait stops (the button or
 * the 45 s limit), the same line says "Cancelling the earlier save…" or
 * "Checking whether the earlier save went through…" and holds the focus and
 * the block's space until that save's outcome is shown (UI review of 8 Dec).
 * Renders nothing otherwise.
 */
export function SaveProgressNotice({ view, onRetry, onCancelEarlier }: SaveProgressNoticeProps) {
  const panel = useRef<HTMLDivElement>(null)
  const line = useRef<HTMLParagraphElement>(null)
  const button = useRef<HTMLButtonElement>(null)
  /*
   * Whether "Cancel the earlier save" holds the focus, kept from its own focus and blur (Codex
   * M1-U2b round 3, finding 1). A blur with no next element (the browser dropping the focus as
   * the control changes) does not clear it, so the line can still take the focus over.
   */
  const buttonHasFocus = useRef(false)
  const unknown = view.phase === 'unknown'
  const noteId = useId()
  // The earlier save whose cancellation was asked for: its button does nothing more.
  const [cancelled, setCancelled] = useState<string | null>(null)
  // The wait just stopped (UI review of 8 Dec, notes 3 and 4): its block stays, with its line
  // saying what is happening, until that save's outcome is shown in its place.
  const stopping =
    view.phase === 'checking' &&
    view.stopping !== null &&
    !view.earlier.some((outcome) => outcome.key === view.stopping?.key)
      ? view.stopping
      : null

  useEffect(() => {
    if (!unknown) return
    panel.current?.scrollIntoView?.({ block: 'start' })
    panel.current?.focus({ preventScroll: true })
  }, [unknown])

  // The cap ended the wait with the focus on the button, which no longer acts: the line takes it
  // in the same commit that hides the button, before the browser can drop it (note 3; Codex
  // round 3, finding 1). The button is never disabled here, only hidden and marked inactive, so
  // nothing blurs it before this runs; should the browser have dropped it all the same, the
  // focus is on the page and the button still owned it, so the line takes it then too.
  useLayoutEffect(() => {
    if (!stopping) return
    const active = document.activeElement
    const onButton = button.current !== null && active === button.current
    const dropped = buttonHasFocus.current && (active === null || active === document.body)
    buttonHasFocus.current = false
    if (onButton || dropped) line.current?.focus()
  }, [stopping])

  if ((view.phase === 'waiting' && view.waitingFor) || stopping) {
    const waitingFor = view.phase === 'waiting' ? view.waitingFor : null
    const text = waitingFor
      ? `An earlier save of yours, started at ${formatTime(waitingFor.issuedAt)}, is still being sent. Waiting for it…`
      : stopping?.endedBy === 'cancel'
        ? 'Cancelling the earlier save…'
        : 'Checking whether the earlier save went through…'
    return (
      <div data-slot="save-waiting" className="flex flex-col items-start gap-2 text-sm">
        <p
          ref={line}
          role="status"
          tabIndex={-1}
          className="focus:outline-2 focus:outline-offset-2 focus:outline-focus"
        >
          {text}
        </p>
        {/* After the wait the button and its note keep their space, hidden, until the outcome
            takes it, so the page does not jump twice (note 4). */}
        <Button
          ref={button}
          type="button"
          variant="secondary"
          aria-describedby={noteId}
          aria-hidden={waitingFor ? undefined : true}
          className={waitingFor ? undefined : 'invisible'}
          // Disabled only once pressed (the focus has moved to the line by then). After the wait
          // it is hidden and inactive, not disabled: disabling would let the browser drop the
          // focus before the line takes it.
          disabled={waitingFor !== null && cancelled === waitingFor.key}
          aria-disabled={waitingFor ? undefined : true}
          tabIndex={waitingFor ? undefined : -1}
          onFocus={() => {
            buttonHasFocus.current = true
          }}
          onBlur={(event) => {
            if (event.relatedTarget !== null) buttonHasFocus.current = false
          }}
          onClick={() => {
            if (!waitingFor) return
            setCancelled(waitingFor.key)
            // The button no longer acts once pressed: the line keeps the focus until the outcome.
            line.current?.focus()
            onCancelEarlier()
          }}
        >
          Cancel the earlier save
        </Button>
        <p
          className={waitingFor ? 'text-muted' : 'invisible text-muted'}
          aria-hidden={waitingFor ? undefined : true}
        >
          <span id={noteId}>
            Cancelling stops the earlier save unless it has already gone through. You will be told
            here what happened to it.
          </span>{' '}
          You can use the form once this is settled.
        </p>
      </div>
    )
  }

  if (view.phase === 'checking') {
    return (
      <p role="status" className="text-sm text-muted">
        {view.subject
          ? `Checking whether ${view.subject} was saved…`
          : 'Checking for earlier saves in this department…'}
      </p>
    )
  }
  if (!unknown) return null

  const progress = [
    view.attempts > 0
      ? view.attempts === 1
        ? 'Checked again 1 time.'
        : `Checked again ${view.attempts} times.`
      : null,
    view.nextRetryAt !== null ? `Next check at ${formatTime(view.nextRetryAt)}.` : null,
  ]
    .filter(Boolean)
    .join(' ')

  return (
    <div
      ref={panel}
      tabIndex={-1}
      role="region"
      aria-labelledby="save-unknown-title"
      data-slot="save-unknown"
      className="flex gap-2 rounded-md border border-warning bg-warning-bg px-4 py-3 text-sm text-text focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus"
    >
      <TriangleAlert aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-warning" />
      <div className="flex min-w-0 flex-col gap-2">
        <div className="flex flex-col gap-1" role="status" aria-live="polite">
          <h2 id="save-unknown-title" className="text-base font-semibold">
            Save status unknown
          </h2>
          <p>
            {view.subject
              ? `We could not confirm whether ${view.subject} was saved. Do not enter it again.`
              : 'We could not check whether an earlier save went through. Do not enter it again yet.'}
          </p>
          <p>
            Checking whether the save went through. You can leave this page; it will be checked
            again when you come back.
          </p>
          {progress ? <p className="text-muted">{progress}</p> : null}
          <p>If this does not resolve, contact the system administrator.</p>
        </div>
        <div>
          <Button type="button" variant="secondary" onClick={onRetry}>
            Check now
          </Button>
        </div>
      </div>
    </div>
  )
}
