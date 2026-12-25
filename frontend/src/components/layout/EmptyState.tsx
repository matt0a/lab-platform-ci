import type { ReactNode, Ref } from 'react'

import { cn } from '@/lib/utils'

interface EmptyStateProps {
  /** What is missing: "No QC readings for this lot in the last 30 days." */
  title: ReactNode
  /** What to do: "Record a reading or choose a longer range." */
  description: ReactNode
  /** Optional action (a button or link) that does what the description says. */
  action?: ReactNode
  /** Heading level within the page outline (default 2). */
  headingLevel?: 2 | 3
  /**
   * The heading, for a screen that moves focus to it (a list's "No more
   * records." after a page change, M1.14); given, the heading takes focus from
   * script only (`tabIndex` -1) and shows the focus ring.
   */
  titleRef?: Ref<HTMLHeadingElement>
  /**
   * The state is an earlier answer kept on screen while the next one loads
   * (main-application plan Amendment 12, Change 2): marked busy, with this
   * line under the description ("Updating…"). Plain text, never announced.
   */
  updating?: ReactNode
  className?: string
}

/**
 * Empty state: text and an action, left-aligned, no illustration
 * (ui-standards "Copy rules").
 */
export function EmptyState({
  title,
  description,
  action,
  headingLevel = 2,
  titleRef,
  updating,
  className,
}: EmptyStateProps) {
  const Heading = headingLevel === 3 ? 'h3' : 'h2'
  return (
    <div
      data-slot="empty-state"
      aria-busy={updating ? true : undefined}
      className={cn(
        'flex flex-col items-start gap-2 rounded-md border border-border bg-surface p-6',
        className,
      )}
    >
      <Heading
        ref={titleRef}
        tabIndex={titleRef ? -1 : undefined}
        // The focus ring shows only when the heading can take focus (with `titleRef`).
        className="text-base font-semibold text-text focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus"
      >
        {title}
      </Heading>
      <p className="text-sm text-muted">{description}</p>
      {/* A slot of its own, so the heading and the action keep their elements (and focus). */}
      {updating ? (
        <p className="text-sm text-muted" data-slot="empty-state-updating">
          {updating}
        </p>
      ) : null}
      {action ? <div className="pt-2">{action}</div> : null}
    </div>
  )
}
