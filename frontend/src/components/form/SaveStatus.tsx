import { CircleAlert, CircleCheck, TriangleAlert } from 'lucide-react'

import { Button } from '@/components/ui/button'
import { formatTime, type Instant } from '@/lib/format'
import { cn } from '@/lib/utils'

/**
 * The outcome of a save (plan S1.8b). `not-saved` is only for a definite
 * first-attempt rejection (400/422 with field errors, 409), which proves nothing
 * was written; every other failure is `unknown`, and the caller keeps retrying
 * with the same Idempotency-Key and keeps the form locked.
 */
export type SaveState =
  | { status: 'idle' }
  | { status: 'saving' }
  | {
      /**
       * The check before a save (Amendment 8) is asking the server what was saved since
       * ("Checking what you registered since the save that was not made…"). Shown here, beside
       * the button, as plain text: the check's own status line above the form is the one live
       * announcement (M1-U2d browser review).
       */
      status: 'checking'
      text: string
    }
  | {
      status: 'saved'
      savedAt?: Instant
      /** What was saved, e.g. "Glucose for NPHRL-261118-0001". */
      subject?: string
    }
  | {
      status: 'not-saved'
      reason: string
      /** What was not saved, e.g. "Glucose for NPHRL-261118-0001". */
      subject?: string
    }
  | {
      status: 'unknown'
      /** Number of retries made so far with the same key. */
      attempts?: number
      /** When the next automatic retry runs. */
      nextRetryAt?: Instant
    }

interface SaveStatusProps {
  state: SaveState
  /** Retry now with the same key and payload (status unknown only). */
  onRetry?: () => void
  className?: string
  /** False when a focused element already reads this outcome out: shown, but not announced twice. */
  announce?: boolean
}

/**
 * States a save outcome in words: "Saved", "Not saved: …" or "Save status
 * unknown" with retry wording. The text sits in a polite live region that is
 * always in the DOM, so every change is announced.
 */
export function SaveStatus({ state, onRetry, className, announce = true }: SaveStatusProps) {
  return (
    <div data-slot="save-status" className={cn('flex flex-col gap-2', className)}>
      <div role="status" aria-live={announce ? 'polite' : 'off'} aria-atomic="true">
        <SaveStatusMessage state={state} />
      </div>
      {/* Outside the live region: seen where the person is looking, announced once, above. */}
      {state.status === 'checking' ? (
        <p data-slot="save-checking" className="text-sm text-muted">
          {state.text}
        </p>
      ) : null}
      {state.status === 'unknown' && onRetry ? (
        <div>
          <Button type="button" variant="secondary" onClick={onRetry}>
            Retry now
          </Button>
        </div>
      ) : null}
    </div>
  )
}

function SaveStatusMessage({ state }: { state: SaveState }) {
  switch (state.status) {
    case 'idle':
    case 'checking':
      return null
    case 'saving':
      return <p className="text-sm text-muted">Saving…</p>
    case 'saved':
      return (
        <p className="flex items-center gap-1 text-sm font-semibold text-success">
          <CircleCheck aria-hidden="true" className="size-4 shrink-0" />
          {savedText(state.savedAt, state.subject)}
        </p>
      )
    case 'not-saved':
      return (
        <p className="flex items-start gap-1 text-sm font-semibold text-error">
          <CircleAlert aria-hidden="true" className="mt-0.5 size-4 shrink-0" />
          <span>
            {state.subject ? `Not saved (${state.subject}): ` : 'Not saved: '}
            {state.reason}
          </span>
        </p>
      )
    case 'unknown':
      return (
        <div className="flex gap-2 rounded-md border border-warning bg-warning-bg px-4 py-3 text-sm text-text">
          <TriangleAlert aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-warning" />
          <div className="flex flex-col gap-1">
            <p className="font-semibold">Save status unknown</p>
            <p>
              We could not confirm whether this was saved. Do not enter it again. The form stays
              locked and we keep retrying automatically.
            </p>
            {state.attempts !== undefined || state.nextRetryAt !== undefined ? (
              <p className="text-muted">{retryProgress(state.attempts, state.nextRetryAt)}</p>
            ) : null}
            <p>If this does not resolve, contact the system administrator.</p>
          </div>
        </div>
      )
  }
}

function savedText(savedAt?: Instant, subject?: string): string {
  const at = savedAt ? ` at ${formatTime(savedAt)}` : ''
  return subject ? `Saved${at}: ${subject}.` : `Saved${at}.`
}

function retryProgress(attempts?: number, nextRetryAt?: Instant): string {
  const parts: string[] = []
  if (attempts !== undefined) {
    parts.push(attempts === 1 ? 'Retried 1 time.' : `Retried ${attempts} times.`)
  }
  if (nextRetryAt !== undefined) parts.push(`Next retry at ${formatTime(nextRetryAt)}.`)
  return parts.join(' ')
}
