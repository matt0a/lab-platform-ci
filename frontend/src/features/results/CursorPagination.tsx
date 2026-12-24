import { useId, type ReactNode, type Ref } from 'react'

import { EmptyState } from '@/components/layout/EmptyState'
import { buttonVariants } from '@/components/ui/button'
import { Select } from '@/components/ui/select'
import {
  cursorShortLine,
  nextPlace,
  previousPlace,
  type CursorAnswer,
  type CursorPlace,
} from '@/features/results/cursorPlace'
import { PAGE_SIZES, type PageSize } from '@/features/results/resultsSearch'
import { cn } from '@/lib/utils'

/*
 * The cursor pager (main-application plan M1.14, Amendment 5; Amendment 10),
 * the only pager of the four lists since the page-number pager was removed
 * (M1.20). Its positions and steps come from `cursorPlace.ts`.
 */

interface CursorPaginationProps {
  /** Where the answer on screen was asked for; null when that is not known. */
  place: CursorPlace | null
  /** The answer whose rows are on screen (also while the next one loads). */
  answer: CursorAnswer
  /**
   * The page size and its select; leave both out where the API fixes the size
   * (the audit log, the alerts).
   */
  size?: PageSize
  onSizeChange?: (size: PageSize) => void
  /** Label of the page-size select: "Results per page" (default), "Runs per page". */
  sizeLabel?: string
  /**
   * A link to `target` (`{}`: the first page, no cursor and no row) with
   * `label` as its text and the given classes. `disabled`: temporarily
   * unavailable (Amendment 12, Change 2): the answer it belongs to is kept on
   * screen while a request is pending, so the link stays the same anchor (one
   * with focus keeps it, and it stays in the tab order) but goes nowhere:
   * `aria-disabled`, every activation prevented, and best addressed to the
   * address being loaded rather than to `target`.
   */
  renderLink: (
    target: CursorPlace,
    label: string,
    className: string,
    disabled: boolean,
  ) => ReactNode
  /**
   * The answer on screen is kept while a request is pending: the short position
   * line is followed by "Updating…" (Amendment 10, Change 2), and every step
   * that leads somewhere from that answer is temporarily unavailable (the same
   * link, `disabled` in `renderLink`); for a cursor answered with no rows,
   * "No more records." stays, marked as updating, its link temporarily
   * unavailable, until the new answer settles (Amendment 12, Change 2).
   */
  updating?: boolean
  /** The "No more records." heading, so the screen can move focus to it after a page change. */
  emptyTitleRef?: Ref<HTMLHeadingElement>
}

const pageButton = cn(buttonVariants({ variant: 'secondary' }), 'px-3')

/**
 * "First page", "Previous page" and "Next page" as real links (each page has
 * its own address, so Back and Forward walk the pages visited), the position
 * in a short form before them ("51 to 100 of 2,047", or "50 shown of 2,047"
 * where the position is not known), and the page size. The steps are the
 * right-hand end of the right-aligned pager and keep their places: the short
 * line, with "Updating…" after it, grows to the left, away from them
 * (Amendment 12, Change 1); a step is as wide whether it leads anywhere or
 * not. A step at an end of the list is a `span` with the link role and
 * `aria-disabled`, not focusable, looking as on the old pager (Amendment 10,
 * Change 4); on a single page there are no steps and no navigation (S3.6). The
 * short line is plain text: not a live region and never focused; the list's
 * sentence above its rows carries the same and takes focus after a page
 * change. A cursor whose answer has no rows shows "No more records." and the
 * way to the first page instead. While a request is pending (`updating`), the
 * steps that lead somewhere stay links but are temporarily unavailable.
 */
export function CursorPagination({
  place,
  answer,
  size,
  onSizeChange,
  sizeLabel = 'Results per page',
  renderLink,
  updating = false,
  emptyTitleRef,
}: CursorPaginationProps) {
  const sizeId = useId()
  if (answer.itemCount === 0) {
    return (
      <EmptyState
        title="No more records."
        titleRef={emptyTitleRef}
        description="The list may have changed since this link was made."
        updating={updating ? 'Updating…' : undefined}
        action={renderLink(
          {},
          'Go to the first page',
          buttonVariants({ variant: 'secondary' }),
          updating,
        )}
      />
    )
  }
  const previous = previousPlace(place, answer)
  const next = nextPlace(place, answer)
  // The first page: no cursor and no row; offered whenever there is a page before this one.
  const first: CursorPlace | null = answer.previousCursor !== null ? {} : null
  const hasSteps = previous !== null || next !== null
  const sizeControl = size !== undefined && onSizeChange !== undefined
  // A step with somewhere to go is a link, temporarily unavailable while a request is pending;
  // one at an end of the list is a span that cannot take focus (Amendment 10, Change 4).
  const step = (target: CursorPlace | null, label: string) =>
    target ? (
      <li>
        {renderLink(
          target,
          label,
          updating ? cn(pageButton, 'cursor-default opacity-50') : pageButton,
          updating,
        )}
      </li>
    ) : (
      <li>
        <span
          role="link"
          aria-disabled="true"
          className={cn(pageButton, 'cursor-default opacity-50')}
        >
          {label}
        </span>
      </li>
    )
  return (
    <div
      data-slot="results-pagination"
      className="flex flex-wrap items-center justify-between gap-x-6 gap-y-3"
    >
      {sizeControl ? (
        <div className="flex items-center gap-2">
          <label htmlFor={sizeId} className="text-sm font-semibold whitespace-nowrap text-text">
            {sizeLabel}
          </label>
          <Select
            id={sizeId}
            className="w-24"
            value={String(size)}
            onChange={(event) => onSizeChange?.(Number(event.target.value) as PageSize)}
          >
            {PAGE_SIZES.map((option) => (
              <option key={option} value={option}>
                {option}
              </option>
            ))}
          </Select>
        </div>
      ) : null}
      {hasSteps ? (
        // Right-aligned always: without the page-size control, and on a line of its own when the
        // pager wraps under it, so the steps stay the right-hand end there too (Amendment 12).
        <nav aria-label="Pages" className="ml-auto flex flex-wrap items-center gap-3">
          <ul className="flex items-center gap-2">
            {/* First, so the steps after it keep their places as its text changes (Amendment 12). */}
            <li className="px-1 text-sm whitespace-nowrap text-text" data-slot="pager-position">
              {cursorShortLine(place, answer)}
              {updating ? <span className="text-muted"> Updating…</span> : null}
            </li>
            {step(first, 'First page')}
            {step(previous, 'Previous page')}
            {step(next, 'Next page')}
          </ul>
        </nav>
      ) : null}
    </div>
  )
}
