import { useEffect, useRef, useState, type MouseEvent, type ReactNode } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'

import { auditEventsQueryOptions, type AuditDepartment } from '@/api/audit'
import { describeApiError, isApiError } from '@/api/problem'
import { EmptyState } from '@/components/layout/EmptyState'
import { PageHeader } from '@/components/layout/PageHeader'
import { Alert } from '@/components/ui/alert'
import { Button, buttonVariants } from '@/components/ui/button'
import { CursorPagination } from '@/features/results/CursorPagination'
import {
  answerOf,
  cursorPosition,
  cursorSummary,
  isCursorRefusal,
  type CursorPlace,
} from '@/features/results/cursorPlace'
import { pagingLinkProps } from '@/features/results/inertLink'
import { EXACT_ONLY } from '@/features/results/resultsSearch'
import { kindOf, listOf, useCursorView } from '@/features/results/useCursorView'
import { usePageReady } from '@/features/shell/pageReady'
import { cn } from '@/lib/utils'

import { AuditFilters, type AuditFilterValues } from './AuditFilters'
import { AuditTable } from './AuditTable'
import {
  isFiltered,
  toAuditQuery,
  withAuditFilters,
  withAuditPlace,
  type AuditSearch,
} from './auditSearch'

interface AuditPageProps {
  /** The URL search params, parsed by `auditSearchSchema`. */
  search: AuditSearch
  /** Write new search params to the URL (a new history entry, or `replace` the current one). */
  onSearchChange: (next: AuditSearch, options?: { replace?: boolean }) => void
  /**
   * The departments the client already knows (from `/me`), code and name, for the filter
   * until the audit log's own list (every department, restricted ones included) arrives.
   */
  knownDepartments: readonly AuditDepartment[]
}

/** The query parameters the API refused as unknown, if that is all it refused. */
function refusedFilters(error: unknown): ('department' | 'action')[] | null {
  if (!isApiError(error) || error.status !== 400) return null
  const fields = describeApiError(error).errors.map((e) => e.field)
  if (fields.length === 0) return null
  return fields.every((field) => field === 'department' || field === 'action')
    ? (fields as ('department' | 'action')[])
    : null
}

const RECORD_NOUN = { one: 'record', other: 'records', after: ', newest first' } as const

/** The answer (row count, empty state, error) takes focus after the user asks for something new. */
const FOCUSABLE =
  'focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus'

/** The query a search asks for, as one string: what a focus request waits for. */
const queryKeyOf = (search: AuditSearch) => JSON.stringify(toAuditQuery(search))

/**
 * A click that navigates in this tab: the main button without a modifier. Ctrl, Cmd, Shift and
 * Alt clicks (new tab, new window, download) leave this page where it is, so they ask for no focus.
 */
const isSameTabClick = (event: MouseEvent) =>
  event.button === 0 &&
  !event.ctrlKey &&
  !event.metaKey &&
  !event.shiftKey &&
  !event.altKey &&
  !event.defaultPrevented

/**
 * A pending request to focus the answer for the query `key` (the destination of the click) once
 * it is on screen. `from` is the query on screen when it was asked: while the address is still
 * there the navigation is pending; any other address (back, another link), or leaving `key` once
 * reached, voids the request. `afterFetch`: only the answer of the fetch started with the request
 * counts (Try again asks the same query again); `fetched` turns true when that fetch has ended.
 */
interface FocusRequest {
  key: string
  from: string
  reached: boolean
  afterFetch: boolean
  fetched: boolean
}

const sameFilters = (search: AuditSearch, filters: AuditFilterValues) =>
  (search.department ?? '') === (filters.department ?? '') &&
  (search.action ?? '') === (filters.action ?? '') &&
  (search.from ?? '') === (filters.from ?? '') &&
  (search.to ?? '') === (filters.to ?? '')

/**
 * `/admin/audit` (plan S3.5, D55): the audit log for the Admin and the
 * Director, newest first, 50 per page, filtered by department, action and
 * Guyana calendar days, with every setting in the URL. Metadata only: who,
 * what, when and where; never values or patient details.
 *
 * Paged by cursor (main-application plan M1.15), so every record can be
 * reached page by page. After the user asks for something new (filters, a
 * page, show every record, try again), focus moves to what answers it: the
 * row count, the empty state or the error.
 */
export function AuditPage({ search, onSearchChange, knownDepartments }: AuditPageProps) {
  const query = toAuditQuery(search)
  const auditQuery = useQuery(auditEventsQueryOptions(query))
  const page = auditQuery.data
  const filtered = isFiltered(search)

  // Every department for the filter: the answer's list, the client's own before it arrives.
  const departments = page?.departments ?? knownDepartments

  // A department or action from an old link that the API does not know: drop it from the address.
  const refused = refusedFilters(auditQuery.error)
  const refusedKey = refused?.join(',') ?? ''
  useEffect(() => {
    if (refusedKey === '') return
    const next: AuditSearch = { ...search, cursor: undefined, row: undefined }
    for (const field of refusedKey.split(',')) next[field as 'department' | 'action'] = undefined
    onSearchChange(next, { replace: true })
  }, [refusedKey, search, onSearchChange])

  /*
   * A cursor the API refuses (malformed or out of date): back to the first page, replacing the
   * address so Back does not return to it. Without a cursor the answer cannot be this refusal,
   * so this runs once, never in a loop of redirects.
   */
  const cursorRefused = search.cursor !== undefined && isCursorRefusal(auditQuery.error)
  useEffect(() => {
    if (cursorRefused) onSearchChange(withAuditPlace(search, {}), { replace: true })
  }, [cursorRefused, search, onSearchChange])

  /*
   * The answer on screen and where it was asked for (Amendment 5). While a request is pending the
   * last settled answer stays, drawn as it was (Amendment 12, Change 2): its records, the first
   * page's empty state for the filters it was answered under, or its "No more records.", marked
   * as updating.
   */
  const rowsAreCurrent = page !== undefined && !auditQuery.isPlaceholderData
  const here: CursorPlace = { cursor: search.cursor, row: search.row }
  const emptyMeta = { filtered }
  const view = useCursorView(page, rowsAreCurrent, here, listOf(query), emptyMeta)
  const shown = rowsAreCurrent
    ? { data: page, place: here, meta: emptyMeta }
    : auditQuery.isPlaceholderData && page !== undefined && view.last
      ? view.last
      : auditQuery.isPlaceholderData && page !== undefined && page.items.length > 0
        ? { data: page, place: view.shownPlace, meta: undefined }
        : null
  const pending = !rowsAreCurrent
  const kind = shown ? kindOf(shown.data.items, shown.place) : null
  const shownPlace = shown?.place ?? null

  // Focus moves to the answer once it is on screen (not while the old rows are still shown), and
  // only for the destination the user asked for in this tab (Codex round 3).
  const answerRef = useRef<HTMLElement | null>(null)
  const setAnswer = (element: HTMLElement | null) => {
    answerRef.current = element
  }
  const focusRequest = useRef<FocusRequest | null>(null)
  const currentKey = queryKeyOf(search)
  // Bumped when a retry's fetch ends, so the request is checked again after that render.
  const [retries, setRetries] = useState(0)
  const settled =
    !auditQuery.isPlaceholderData && auditQuery.fetchStatus === 'idle' && refusedKey === ''
  useEffect(() => {
    const request = focusRequest.current
    if (!request) return
    if (request.key !== currentKey) {
      // Still where it was asked from (navigation pending), or moved on elsewhere: void then.
      if (request.reached || currentKey !== request.from) focusRequest.current = null
      return
    }
    request.reached = true
    if (!settled || (request.afterFetch && !request.fetched)) return
    focusRequest.current = null
    answerRef.current?.focus()
  }, [currentKey, settled, retries])
  /** Focus the answer for `target` once it arrives (after a same-tab click, a submit or a retry). */
  const focusAnswerFor = (target: AuditSearch, afterFetch = false) => {
    focusRequest.current = {
      key: queryKeyOf(target),
      from: currentKey,
      reached: false,
      afterFetch,
      fetched: false,
    }
  }

  // The page-ready marker (S2.11; S3.8 timing): the answer for these filters and this page is on
  // screen, the empty states and "There is no page N." included. Never while "Loading the audit
  // log…" shows (no answer yet, or a refused filter being dropped from the address), never while
  // another page's or filter's rows are kept under "Updating…", and never on an error (which also
  // covers a failed update: the error replaces the older rows).
  usePageReady(
    page !== undefined && !auditQuery.isPlaceholderData && !auditQuery.isError && refused === null,
  )

  let body: ReactNode
  if (auditQuery.error && !refused && !cursorRefused) {
    body = (
      <div
        ref={setAnswer}
        tabIndex={-1}
        className={cn('flex max-w-(--form-max-width) flex-col items-start gap-4', FOCUSABLE)}
      >
        <Alert variant="error" role="alert" title="The audit log could not be loaded.">
          {describeApiError(auditQuery.error).errors[0]?.message}
        </Alert>
        <Button
          type="button"
          variant="secondary"
          onClick={() => {
            // The answer to wait for is a newer one for the same query.
            focusAnswerFor(search, true)
            const request = focusRequest.current
            void auditQuery.refetch().finally(() => {
              if (request) request.fetched = true
              setRetries((count) => count + 1)
            })
          }}
        >
          Try again
        </Button>
      </div>
    )
  } else if (!shown || refused || cursorRefused) {
    body = (
      <p role="status" className="text-sm text-muted">
        Loading the audit log…
      </p>
    )
  } else if (kind === 'empty') {
    // Only on the first page: a cursor whose answer has no rows is "No more records." below.
    // The empty state's heading is the answer that takes focus (Amendment 10, Change 5).
    const updating = pending ? 'Updating…' : undefined
    body = shown.meta?.filtered ? (
      <EmptyState
        title="No audit records match these filters."
        titleRef={setAnswer}
        description="Choose another department, action or days, or show every record."
        updating={updating}
        action={
          <Link
            to="/admin/audit"
            search={{}}
            activeOptions={EXACT_ONLY}
            className={buttonVariants({ variant: 'secondary' })}
            onClick={(event) => {
              if (isSameTabClick(event)) focusAnswerFor({})
            }}
          >
            Show all records
          </Link>
        }
      />
    ) : (
      <EmptyState
        title="No audit records yet."
        titleRef={setAnswer}
        description="Registered samples, entered results, QC readings, corrective actions and exports will appear here."
        updating={updating}
      />
    )
  } else if (kind === 'no-more') {
    // A cursor with no rows after it (an old link, or fewer records since): "No more records."
    body = (
      <CursorPagination
        place={shownPlace}
        answer={answerOf(shown.data)}
        // Its heading is the answer that takes focus, as on the other screens.
        emptyTitleRef={setAnswer}
        updating={pending}
        renderLink={(target, label, className, disabled) => (
          <Link
            to="/admin/audit"
            // While a request is pending: no address, not current, temporarily unavailable (Amendment 12).
            search={withAuditPlace(search, target)}
            className={className}
            onClick={(event) => {
              if (!disabled && isSameTabClick(event)) focusAnswerFor(withAuditPlace(search, target))
            }}
            {...pagingLinkProps(disabled)}
          >
            {label}
          </Link>
        )}
      />
    )
  } else {
    const answer = answerOf(shown.data)
    body = (
      <div className="flex flex-col gap-3" aria-busy={pending || undefined}>
        <p
          ref={setAnswer}
          tabIndex={-1}
          role="status"
          className={cn('text-sm text-text', FOCUSABLE)}
          data-slot="audit-summary"
        >
          {cursorSummary(shownPlace, answer, RECORD_NOUN)}
          {pending ? <span className="text-muted"> Updating…</span> : null}
        </p>
        <AuditTable
          events={shown.data.items}
          // Keys only: the known position of the first row, or 1 where it is not known.
          first={cursorPosition(shownPlace, answer) ?? 1}
          caption={
            filtered
              ? 'Audit records matching the filters, newest first.'
              : 'Audit records of every department, newest first.'
          }
        />
        <CursorPagination
          place={shownPlace}
          answer={answer}
          updating={pending}
          renderLink={(target, label, className, disabled) => (
            <Link
              to="/admin/audit"
              // While a request is pending: no address, not current, temporarily unavailable (Amendment 12).
              search={withAuditPlace(search, target)}
              className={className}
              onClick={(event) => {
                if (!disabled && isSameTabClick(event))
                  focusAnswerFor(withAuditPlace(search, target))
              }}
              {...pagingLinkProps(disabled)}
            >
              {label}
            </Link>
          )}
        />
      </div>
    )
  }

  return (
    <>
      <title>Audit log – NPHRL Lab Data Platform</title>
      <PageHeader
        title="Audit log"
        description="Who did what, when and in which department. Values and patient details are never shown. Records within the same minute are listed newest first."
      />
      <div className="flex flex-col gap-6">
        <section aria-label="Filters">
          <AuditFilters
            value={search}
            departments={departments}
            onApply={(filters) => {
              if (sameFilters(search, filters) && !search.cursor) {
                // Nothing new to ask for: the answer on screen already is the one asked for.
                answerRef.current?.focus()
                return
              }
              const next = withAuditFilters(search, filters)
              focusAnswerFor(next)
              onSearchChange(next)
            }}
          />
        </section>
        {body}
      </div>
    </>
  )
}
