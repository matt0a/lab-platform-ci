import { useEffect, useRef, useState, type FormEvent, type MouseEvent, type ReactNode } from 'react'
import { useWatch, type UseFormReturn } from 'react-hook-form'

import type { QcRun } from '@/api/qc'
import { ErrorSummary } from '@/components/form/ErrorSummary'
import { Field } from '@/components/form/Field'
import { fieldIdFor, type FieldError } from '@/components/form/fieldErrors'
import { SaveStatus, type SaveState } from '@/components/form/SaveStatus'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog'
import { Textarea } from '@/components/ui/textarea'

import { readingName, rulesText } from './qcDisplay'
import {
  ACTION_MAX_LENGTH,
  characterCount,
  PERSONAL_DATA_HINT,
  type CorrectiveActionValues,
} from './correctiveActionForm'

interface CorrectiveActionDialogProps {
  /** The run whose review the action closes; null: the dialog is closed. */
  run: QcRun | null
  /** "Glucose run of 21 Nov 2026, 10:15". */
  runName: string
  form: UseFormReturn<CorrectiveActionValues>
  /** The form is locked (saving, checking, status unknown): read-only, the button does nothing. */
  locked: boolean
  /**
   * A save is on its way and its outcome is not known yet: the dialog cannot
   * be closed (Cancel, the close button, Escape and clicks outside do
   * nothing), because closing it would not stop the save (S2.9b UI review).
   */
  blocked: boolean
  /** "Cancel", or "Close" once there is nothing left to cancel. */
  closeLabel: string
  /** A line above the buttons, e.g. "Closing this window does not stop the save." */
  closeNote?: string
  /** False when the action can no longer be recorded (the review was closed meanwhile). */
  canSubmit: boolean
  /** Field errors to list at the top and next to the text box. */
  errors: readonly FieldError[]
  /** Changes on each failed press, so the summary takes focus again. */
  failures: number
  summaryTitle?: string
  summaryDescription?: string
  /** The save's progress ("Save status unknown") while the dialog is open. */
  progress: ReactNode
  /**
   * Outcomes of earlier saves that arrived while the dialog was open (UI review
   * of 8 Dec, blocking 2), oldest first, in the words shown above the list,
   * which the dialog hides.
   */
  outcomes?: readonly { key: string; text: string }[]
  status: SaveState
  announce: boolean
  onSubmit: (event: FormEvent<HTMLFormElement>) => void
  onClose: () => void
  /** Where focus goes when the dialog closes; return true when it was moved. */
  onClosedFocus: () => boolean
}

/** While a control does nothing it says so (`aria-disabled`) and keeps the focus. */
const inactive = 'aria-disabled:cursor-not-allowed aria-disabled:opacity-50'

/**
 * The corrective-action dialog for lab heads (plan S2.9b): what was done
 * about one rejected run whose review is open. Recording it closes the
 * review. The text box says, under it, that it takes QC information only
 * (S2.6b privacy review), with a running count of the characters left.
 * While a save is on its way the dialog stays open until its outcome is
 * known, and focus stays where it was (the text box is read-only and the
 * buttons are marked inactive rather than disabled). Otherwise Escape and
 * Cancel close it; focus is trapped while it is open and returns to the
 * button that opened it (or to the outcome on the page).
 */
export function CorrectiveActionDialog({
  run,
  runName,
  form,
  locked,
  blocked,
  closeLabel,
  closeNote,
  canSubmit,
  errors,
  failures,
  summaryTitle,
  summaryDescription,
  progress,
  outcomes = [],
  status,
  announce,
  onSubmit,
  onClose,
  onClosedFocus,
}: CorrectiveActionDialogProps) {
  const action = useWatch({ control: form.control, name: 'action' }) ?? ''
  /*
   * The outcomes stay listed in the dialog, but only the newest is in its live line (Codex
   * M1-U2b round 3, suggestion 2): the earlier ones move to plain lines, so a later outcome never
   * announces an earlier one again. The newest goes into the live line a frame after it arrives,
   * so it is announced: a live region whose text is already there when it appears may not be read.
   *
   * An announcement is one outcome: its key and its text (Codex M1-U2b confirm round, finding 1).
   * Two saves started in the same minute have the same words but different keys; each new key
   * (or a changed text) empties the live line at once and fills it in the next frame, so the
   * second is announced too. The same outcome again changes nothing. A fill still pending when a
   * newer outcome arrives, or when the dialog goes, is cancelled, and the line only ever shows
   * the text of the outcome that is newest now.
   */
  const newest = outcomes.at(-1) ?? null
  const earlierLines = outcomes.slice(0, -1)
  const newestKey = newest?.key ?? null
  const newestText = newest?.text ?? ''
  const [announced, setAnnounced] = useState<{ key: string; text: string } | null>(null)
  useEffect(() => {
    const frame = requestAnimationFrame(() =>
      setAnnounced(newestKey === null ? null : { key: newestKey, text: newestText }),
    )
    return () => cancelAnimationFrame(frame)
  }, [newestKey, newestText])
  const liveText =
    announced !== null && announced.key === newestKey && announced.text === newestText
      ? announced.text
      : ''
  const outcomeLine = useRef<HTMLParagraphElement>(null)
  useEffect(() => {
    if (!announced) return
    // Focus that fell with the waiting line it was on (to the page, or to the dialog itself)
    // goes to the outcome; focus anywhere else in the dialog stays where it is.
    const active = document.activeElement
    if (active === null || active === document.body || active.getAttribute('role') === 'dialog') {
      outcomeLine.current?.focus()
    }
  }, [announced])
  const flagged = run?.readings.filter((reading) => reading.violations.length > 0) ?? []
  const problems = flagged
    .map((reading) => `${readingName(reading)}: ${rulesText(reading.violations)}`)
    .join('; ')
  const error = errors.find((item) => item.field === 'action')?.message
  const keepOpen = (event: Event) => {
    if (blocked) event.preventDefault()
  }
  /**
   * A mouse press on the backdrop while saving: the browser would move focus to the page
   * before the dialog hears of it, so the press is stopped there (S2.16, UI review S2.9b
   * round 3).
   */
  const keepFocusOnPress = (event: MouseEvent<HTMLDivElement>) => {
    if (blocked) event.preventDefault()
  }
  /** A click outside while saving: the dialog stays, and so does the focus (UI review, round 2). */
  const keepOpenAndFocus = (event: Event) => {
    if (!blocked) return
    event.preventDefault()
    const focused = document.activeElement
    if (focused instanceof HTMLElement) setTimeout(() => focused.focus(), 0)
  }
  const onCancel = (event: MouseEvent<HTMLButtonElement>) => {
    // Radix skips its own close when the click's default is prevented.
    if (blocked) event.preventDefault()
  }

  return (
    <Dialog
      open={run !== null}
      onOpenChange={(open) => {
        if (!open && !blocked) onClose()
      }}
    >
      <DialogContent
        // Anchored near the top, not centred: when a waiting line or an outcome comes or goes,
        // the dialog keeps its place (UI review of 8 Dec, blocking 2).
        className="top-16 max-h-[calc(100dvh-6rem)] max-w-xl translate-y-0"
        // The footer's Cancel (or Close) is the one way out with the mouse; Escape also closes.
        showCloseButton={false}
        // Focus starts on the text box (read-only while locked), never on "Cancel the earlier
        // save" above it, a destructive action (UI review of 8 Dec, note 5).
        onOpenAutoFocus={(event) => {
          event.preventDefault()
          form.setFocus('action')
        }}
        onEscapeKeyDown={keepOpen}
        onInteractOutside={keepOpenAndFocus}
        onOverlayMouseDown={keepFocusOnPress}
        onCloseAutoFocus={(event) => {
          if (onClosedFocus()) event.preventDefault()
        }}
      >
        <DialogHeader>
          <DialogTitle>Record corrective action</DialogTitle>
          <DialogDescription>
            {runName}
            {problems ? `, rejected (${problems})` : ''}. Recording what was done closes the
            run&rsquo;s review.
          </DialogDescription>
        </DialogHeader>
        {newest ? (
          <div data-slot="dialog-outcome" className="flex flex-col gap-1">
            {earlierLines.map((line) => (
              <p key={line.key}>{line.text}</p>
            ))}
            <p
              ref={outcomeLine}
              role="status"
              tabIndex={-1}
              className="focus:outline-2 focus:outline-offset-2 focus:outline-focus"
            >
              {/* Empty for the frame before the newest is announced, never the previous text. */}
              {liveText}
            </p>
          </div>
        ) : null}
        {progress}
        <ErrorSummary
          errors={errors}
          focusKey={failures}
          title={summaryTitle}
          description={summaryDescription}
        />
        <form noValidate onSubmit={onSubmit} className="flex flex-col gap-4">
          <Field
            id={fieldIdFor('action')}
            label={`What was done (up to ${ACTION_MAX_LENGTH.toLocaleString('en-GB')} characters)`}
            hint={
              <>
                <span>{PERSONAL_DATA_HINT}</span>{' '}
                <span data-slot="character-count" className="block">
                  {characterCount(action.length)}
                </span>
              </>
            }
            error={error}
            required
          >
            {(controlProps) => (
              <Textarea
                {...controlProps}
                {...form.register('action')}
                readOnly={locked}
                aria-readonly={locked || undefined}
                rows={5}
                spellCheck
                className="resize-y read-only:bg-subtle"
              />
            )}
          </Field>
          <SaveStatus state={status} announce={announce} />
          {closeNote ? <p className="text-sm text-muted">{closeNote}</p> : null}
          <DialogFooter>
            <DialogClose asChild>
              <Button
                type="button"
                variant="secondary"
                aria-disabled={blocked || undefined}
                onClick={onCancel}
                className={inactive}
              >
                {closeLabel}
              </Button>
            </DialogClose>
            {canSubmit ? (
              <Button type="submit" aria-disabled={locked || undefined} className={inactive}>
                Record corrective action
              </Button>
            ) : null}
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}
