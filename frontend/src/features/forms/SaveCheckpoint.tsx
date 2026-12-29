import { useId, useLayoutEffect, useRef, useState, useSyncExternalStore } from 'react'

import { identityToken, isCurrentIdentity, onSignedIn } from '@/api/identity'
import { sessionStore } from '@/api/session'
import { Button } from '@/components/ui/button'

import { CHECKPOINT_WORDS } from './checkpointText'
import type { SaveKind } from './entryMemory'
import type { SaveView } from './saveFlow'

interface SaveCheckpointProps<T> {
  view: SaveView<T>
  kind: SaveKind
  /** The department's name, as in "in Haematology and Chemistry". */
  department: string
  /**
   * A listed record's details, only the fields the plan's table names for the
   * kind, e.g. "NPHRL-261208-0012: patient P-7F3K9Q, received 8 Dec 2026, 10:30."
   */
  describe: (record: T) => string
  /**
   * A fact the client can state from the form's own values, e.g. "Same
   * accession number as the one in the form."; null when there is none.
   */
  fact?: (record: T) => string | null
  /** What saving would do after a failed check, for this kind and entry. */
  failureBody: string
  /** "Back to the form": nothing is sent; the surface returns focus to its Save button. */
  onBack: () => void
  /** "…, save it" or "… it anyway". */
  onSave: () => void
  /** "Already …, discard this one". */
  onDiscard: () => void
  /** "Try again" after a failed list. */
  onRetry: () => void
  /**
   * Bring the choices into view when they appear (default). False inside a
   * dialog (the corrective action, M1.6e), which keeps its own place.
   */
  scrollIntoView?: boolean
}

/** Re-render when the session ends or someone signs in. */
function subscribeIdentity(listener: () => void): () => void {
  const ended = sessionStore.onEnd(() => listener())
  const signedIn = onSignedIn(() => listener())
  return () => {
    ended()
    signedIn()
  }
}

/**
 * The check before a save that follows an earlier save that was not made
 * (Amendment 8, D166), where the surface shows its save progress.
 * "checking-since": one status line while the list is read. "confirming": a
 * region labelled by its heading with what the person saved since then, oldest
 * first, and the choices; the default "Back to the form" is focused and is the
 * only choice that changes nothing. When the list could not be read, the same
 * region says so and what saving would do for this entry. Renders nothing in
 * every other phase, and nothing at all once the session has ended or another
 * user has signed in: the listed records never outlive the session they were
 * read in.
 */
export function SaveCheckpoint<T>({
  view,
  kind,
  department,
  describe,
  fact,
  failureBody,
  onBack,
  onSave,
  onDiscard,
  onRetry,
  scrollIntoView = true,
}: SaveCheckpointProps<T>) {
  const words = CHECKPOINT_WORDS[kind]
  const headingId = useId()
  const region = useRef<HTMLElement>(null)
  const back = useRef<HTMLButtonElement>(null)
  const line = useRef<HTMLParagraphElement>(null)
  // The session this panel was first shown in; it shows nothing for any later one.
  const [token] = useState(identityToken)
  const current = useSyncExternalStore(subscribeIdentity, () => isCurrentIdentity(token))

  const checkpoint = current ? (view.checkpoint ?? null) : null
  const checking = view.phase === 'checking-since' && checkpoint !== null
  // A new object each time the choices are shown (also after "Try again").
  const shown = view.phase === 'confirming' ? checkpoint : null

  useLayoutEffect(() => {
    if (!shown) return
    if (scrollIntoView) region.current?.scrollIntoView?.({ block: 'start' })
    back.current?.focus({ preventScroll: true })
  }, [shown, scrollIntoView])

  useLayoutEffect(() => {
    if (!checking) return
    // "Try again" has just gone, or the Save button was disabled under the focus: the line keeps it.
    const active = document.activeElement
    if (active === null || active === document.body || active.matches(':disabled')) {
      line.current?.focus({ preventScroll: true })
    }
  }, [checking])

  if (checking) {
    return (
      <p
        ref={line}
        role="status"
        tabIndex={-1}
        data-slot="save-checkpoint-checking"
        className="text-sm text-muted focus:outline-2 focus:outline-offset-2 focus:outline-focus"
      >
        {words.checking}
      </p>
    )
  }
  if (!shown) return null

  const failure = shown.failure
  const heading =
    failure === 'retry'
      ? words.failed
      : failure === 'unavailable'
        ? words.unavailable
        : words.heading

  return (
    <section
      ref={region}
      role="region"
      aria-labelledby={headingId}
      data-slot="save-checkpoint"
      className="flex flex-col gap-3 rounded-md border border-warning bg-warning-bg px-4 py-3 text-sm text-text"
    >
      <h2 id={headingId} className="text-base font-semibold">
        {heading}
      </h2>
      {failure === null ? (
        <>
          <p>{words.intro(shown.since, department)}</p>
          <ul data-slot="save-checkpoint-saves" className="m-0 flex list-disc flex-col gap-2 pl-5">
            {shown.saves.map((save, index) => {
              const same = save.record !== null ? (fact?.(save.record) ?? null) : null
              return (
                <li key={`${save.savedAt}-${index}`}>
                  {save.record !== null
                    ? words.savedAt
                      ? `${describe(save.record)} ${words.savedAt(save.savedAt)}`
                      : describe(save.record)
                    : words.unread(save.savedAt)}
                  {same ? <span className="block font-semibold">{same}</span> : null}
                </li>
              )
            })}
          </ul>
          {shown.more ? <p>{words.more}</p> : null}
        </>
      ) : (
        <p>{failureBody}</p>
      )}
      <div className="flex flex-wrap gap-3">
        <Button ref={back} type="button" onClick={onBack}>
          {words.back}
        </Button>
        {failure === 'retry' ? (
          <Button type="button" variant="secondary" onClick={onRetry}>
            Try again
          </Button>
        ) : null}
        {failure === null ? (
          <Button type="button" variant="secondary" onClick={onSave}>
            {words.save}
          </Button>
        ) : null}
        <Button type="button" variant="secondary" onClick={onDiscard}>
          {words.discard}
        </Button>
        {failure !== null ? (
          <Button type="button" variant="secondary" onClick={onSave}>
            {words.anyway}
          </Button>
        ) : null}
      </div>
    </section>
  )
}
