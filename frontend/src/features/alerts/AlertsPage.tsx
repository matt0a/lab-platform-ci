import { useEffect, useMemo, useRef, useState, type MouseEvent, type ReactNode } from 'react'
import { useQueries, useQuery, useQueryClient, type QueryKey } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'

import type { Me } from '@/api/auth'
import {
  notificationKeys,
  notificationsQueryOptions,
  refreshNotifications,
  requireSession,
  useAcknowledgeNotification,
  useNotificationsEnabled,
  AcknowledgeFailed,
  type Notification,
  type NotificationState,
  type NotificationSummary,
} from '@/api/notifications'
import { describeApiError, isApiError } from '@/api/problem'
import { qcDepartmentLotsQueryOptions, type QcLot } from '@/api/qc'
import { sessionStore } from '@/api/session'
import { EmptyState } from '@/components/layout/EmptyState'
import { PageHeader } from '@/components/layout/PageHeader'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs'
import { canInDepartment } from '@/features/auth/access'
import { usePageReady } from '@/features/shell/pageReady'
import { chartName } from '@/features/qc/qcDisplay'
import { chartSearchForRun, chartState } from '@/features/qc/qcSearch'
import { CursorPagination } from '@/features/results/CursorPagination'
import { answerOf, cursorSummary, isCursorRefusal } from '@/features/results/cursorPlace'
import { isSameTabClick, pagingLinkProps } from '@/features/results/inertLink'
import { useAnswerFocus } from '@/features/results/useAnswerFocus'
import { kindOf, listOf, useCursorView } from '@/features/results/useCursorView'
import { formatTime } from '@/lib/format'

import { AlertsTable } from './AlertsTable'
import {
  alertName,
  alertsDescription,
  alertSourcesFor,
  compareAlerts,
  controlLabel,
  meaningsHeading,
  ruleColumnHeading,
  sortedRuleCodes,
  subjectName,
  whatRaisesAlerts,
} from './alertText'
import { stateOf, withPlace, withState, type AlertsSearch } from './alertsSearch'
import { RuleMeanings } from './RuleMeanings'
import { useAnnouncedStatus } from './useAnnouncedStatus'

interface AlertsPageProps {
  me: Me
  /** The URL search params, parsed by `alertsSearchSchema`. */
  search: AlertsSearch
  /** Write new search params to the URL (a new history entry, unless `replace`). */
  onSearchChange: (next: AlertsSearch, options?: { replace?: boolean }) => void
  /** The current time; injectable for tests. */
  now?: Date
}

/** What happened to the last "Acknowledge" pressed. */
type Outcome =
  { kind: 'acknowledged'; text: string } | { kind: 'failed'; title: string; message: string }

const quietLink = 'text-sm text-primary underline underline-offset-2 hover:no-underline'

/** "Try again" while its request runs: still focusable (aria-disabled), so focus never drops to the page. */
const retryingButton = 'aria-disabled:cursor-not-allowed aria-disabled:opacity-50'

const NO_LOTS: readonly QcLot[] = []

/**
 * `/alerts` (plan S3.4): the user's own alerts, newest first, in two tabs
 * (Open and All) with the tab and page (by cursor, M1.16) in the URL. Each row names the
 * department, test (with the control level), rule and the QC run's time,
 * links to what it is about (a numeric lot's Levey-Jennings chart; the test's
 * QC runs for a kit control; a result's detail page, for result alerts such
 * as a culture with CRE, S3b.11) and,
 * while open, offers "Acknowledge". The list and the header's count are asked
 * for again every minute and after acknowledging; the page states when it
 * was last updated (no live indicator), and says so when an update fails
 * rather than present old rows as current. Only alert recipients reach it
 * (D63: not Admin).
 */
export function AlertsPage({ me, search, onSearchChange, now }: AlertsPageProps) {
  const at = now ?? new Date()
  const queryClient = useQueryClient()
  const active = useNotificationsEnabled()
  const state = stateOf(search)
  const listOptions = notificationsQueryOptions(state, search.cursor)
  // Asked for again every time the page is opened or returned to, even within the 30 s stale time
  // (S3b.11: an alert raised since the last visit shows at once, not at the next 60 s poll). The
  // cached rows stay on screen meanwhile: no loading line, no empty state in between.
  const listQuery = useQuery({ ...listOptions, enabled: active, refetchOnMount: 'always' })
  // The list on screen now (tab and page), for refreshes that end after the user moved on.
  const displayedKey = useRef<QueryKey | undefined>(listOptions.queryKey)
  useEffect(() => {
    displayedKey.current = listOptions.queryKey
  })
  const acknowledge = useAcknowledgeNotification(() => displayedKey.current)
  const [outcome, setOutcome] = useState<Outcome | null>(null)
  const page = listQuery.data
  // The rows on screen are another tab's or page's until the new ones arrive.
  const updating = listQuery.isPlaceholderData
  // The rows are from an earlier answer: the last update failed.
  const stale = listQuery.isError && page !== undefined

  /*
   * A cursor the API refuses (malformed or out of date, M1.16): back to the tab's first page,
   * replacing the address so Back does not return to it. Without a cursor the answer cannot be
   * this refusal, so this runs once, never in a loop of redirects.
   */
  const cursorRefused = search.cursor !== undefined && isCursorRefusal(listQuery.error)
  useEffect(() => {
    if (cursorRefused) onSearchChange(withPlace(search, {}), { replace: true })
  }, [cursorRefused, search, onSearchChange])

  /*
   * The rows on screen and where they were asked for (Amendment 5), also while the next answer
   * loads. A list is its tab; two pages of one tab differ only by their cursors. The list is asked
   * for again every minute: a new alert (newer than every row) or an acknowledged one changes the
   * answer of the same request, and the summary follows that answer, with the position kept from
   * the address while it fits its total (an estimate; it is never corrected).
   */
  const settledNow = page !== undefined && !updating
  const view = useCursorView(
    page,
    settledNow,
    { cursor: search.cursor, row: search.row },
    listOf({ state }),
    { state },
  )
  const { shownPlace } = view
  /*
   * Amendment 12, Change 2: while another page of the same tab loads, an earlier answer with no
   * rows stays as what it was (the tab's empty state, or "No more records."), marked as updating;
   * its link stays, temporarily unavailable, so focus stays on it. Another tab's wait reads as it
   * always has (S3.6 review): the loading line.
   */
  const lastKind = view.last ? kindOf(view.last.data.items, view.last.place) : null
  const keptEmpty =
    updating && view.last !== null && view.last.meta?.state === state && lastKind !== 'rows'
      ? view.last
      : null

  // The header's count never lags the list (S3b.11 UI review): when the Open list answers with an
  // open total other than the cached count, and that count is older than the list's request and
  // not already being asked for, the count is asked for again, once per list answer. A count as
  // new as the list, or one on its way (a poll, a refresh after acknowledging), is left alone.
  const openListAnswer =
    state === 'open' && page && !updating && listQuery.isSuccess ? page : undefined
  useEffect(() => {
    if (!openListAnswer || !active) return
    const key = notificationKeys.summary()
    const count = queryClient.getQueryState<NotificationSummary>(key)
    if (!count?.data || count.fetchStatus === 'fetching') return
    if (count.dataUpdatedAt >= openListAnswer.requestedAt) return
    if (count.data.open === openListAnswer.totalItems) return
    void queryClient.invalidateQueries({ queryKey: key, exact: true })
  }, [openListAnswer, active, queryClient])

  // The control lots of the departments of the QC alerts on the page, for each alert's level and
  // chart. Result alerts (a CRE culture) have no lot: they never ask for a department's lots
  // (S3b.11: Microbiology has no QC).
  const departments = useMemo(
    () =>
      [
        ...new Set(
          (page?.items ?? [])
            .filter((alert) => alert.subject.type === 'QC_RUN')
            .map((alert) => alert.department.code),
        ),
      ].filter((code) => canInDepartment(me, code, 'QC_READ')),
    [page, me],
  )
  const sources = useMemo(() => alertSourcesFor(me), [me])
  const lotQueries = useQueries({
    queries: departments.map((code) => {
      const options = qcDepartmentLotsQueryOptions(code)
      const fetchLots = options.queryFn!
      return {
        ...options,
        // Never asked, nor asked again after a failure, once the session has ended (S3.4 review).
        queryFn: (context: Parameters<typeof fetchLots>[0]) => {
          requireSession()
          return fetchLots(context)
        },
        enabled: active,
      }
    }),
  })
  // When the session ends, the lots requests and any retry waiting to run stop at once
  // (the notification queries stop in useNotificationsEnabled).
  useEffect(
    () =>
      sessionStore.onEnd(() => {
        void queryClient.cancelQueries({
          predicate: (query) => query.queryKey.includes('department-lots'),
        })
      }),
    [queryClient],
  )
  const lots = useMemo(() => {
    const byId = new Map<string, QcLot>()
    for (const query of lotQueries) for (const lot of query.data ?? NO_LOTS) byId.set(lot.id, lot)
    return byId
  }, [lotQueries])
  const lotsSettled = (code: string) => {
    const index = departments.indexOf(code)
    const query = index < 0 ? undefined : lotQueries[index]
    return query === undefined || query.isSuccess || query.isError
  }

  // After acknowledging, the button is gone (or replaced): focus moves to the outcome.
  const outcomeRef = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (outcome) outcomeRef.current?.focus()
  }, [outcome])

  /*
   * After a page link or a successful "Try again", focus (and the view) moves to the row count, to
   * "No more records.", or, for a first page with no alerts (every open alert acknowledged), to
   * its empty state's heading (Amendment 10, Change 5); never the page body. A page is told by its
   * request (the tab and the cursor), not by the answer's page number: every cursor page reports
   * page 0 (M1.16).
   */
  const summaryRef = useRef<HTMLParagraphElement>(null)
  const noMoreRef = useRef<HTMLHeadingElement>(null)
  const emptyRef = useRef<HTMLHeadingElement>(null)
  const focusSummary = useRef(false)
  const shownRequest =
    updating || page === undefined ? undefined : JSON.stringify([state, search.cursor ?? null])
  /*
   * A page link waits for the request it leads to (the tab and the cursor), so a step superseded
   * by a tab, a refresh or the history moves nothing (M1-U6 Codex round 2); the answer drawn is
   * enough, as on the other screens.
   */
  const focusPageAnswer = useAnswerFocus(
    JSON.stringify([state, search.cursor ?? null]),
    settledNow,
    () => summaryRef.current ?? noMoreRef.current ?? emptyRef.current,
  )
  const focusNextAnswer = (target: { cursor?: string }) => (event: MouseEvent) => {
    // A same-tab click only: a modified click leaves this page where it is (Codex round 3).
    if (isSameTabClick(event)) focusPageAnswer(JSON.stringify([state, target.cursor ?? null]))
    setOutcome(null)
  }
  useEffect(() => {
    if (!focusSummary.current || shownRequest === undefined) return
    // Wait for the answer; a failed one moves nothing (its notice says what happened).
    if (listQuery.isFetching || listQuery.isError) return
    focusSummary.current = false
    const target = summaryRef.current ?? noMoreRef.current ?? emptyRef.current
    target?.focus()
  }, [shownRequest, listQuery.isFetching, listQuery.isError, listQuery.dataUpdatedAt])

  const change = (next: AlertsSearch) => {
    setOutcome(null)
    setRetryStatus('')
    onSearchChange(next)
  }

  // "Try again" asks for the list and the header's count again. While it runs the button stays
  // focusable (aria-disabled; repeat presses are ignored), so a failed retry leaves focus on it;
  // once the list is back, focus moves to the row count. A list that never loaded goes back to
  // "pending" while it is asked for again: the error it showed stays on screen until the list has
  // settled (whatever the count does meanwhile), so the button and its focus stay too. A hidden
  // live region says what is happening and how it ended.
  const [retrying, setRetrying] = useState<{ error: unknown } | null>(null)
  const [retryStatus, setRetryStatus] = useState('')
  const tryAgain = async () => {
    if (retrying) return
    setRetrying({ error: listQuery.error })
    setRetryStatus('Trying again…')
    focusSummary.current = true
    const refreshed = await refreshNotifications(queryClient, () => displayedKey.current)
    setRetrying(null)
    setRetryStatus(refreshed ? 'Alerts updated.' : 'Still could not load the alerts.')
    if (!refreshed) focusSummary.current = false
  }
  // A refused cursor is not shown as an error: the address goes back to the tab's first page.
  const listError = cursorRefused ? null : listQuery.error
  const loadError = listError ?? (retrying && !page ? retrying.error : null)
  const tryAgainButton = (
    <Button
      type="button"
      variant="secondary"
      className={retryingButton}
      aria-disabled={retrying ? true : undefined}
      onClick={() => void tryAgain()}
    >
      Try again
    </Button>
  )

  const onAcknowledge = (alert: Notification) => {
    setOutcome(null)
    acknowledge.mutate(alert, {
      onSuccess: () =>
        setOutcome({ kind: 'acknowledged', text: `Alert acknowledged: ${alertName(alert)}.` }),
      onError: (failure) => {
        // Whether the lists on screen were then read again from the server, whichever tab is open.
        const refreshed = failure instanceof AcknowledgeFailed && failure.refreshed
        const error = failure instanceof AcknowledgeFailed ? failure.cause : failure
        setOutcome({
          kind: 'failed',
          title: `The alert could not be acknowledged: ${alertName(alert)}.`,
          message:
            isApiError(error) && error.status === 404
              ? `It is not one of your open alerts any more.${refreshed ? ' The list has been updated.' : ''}`
              : (describeApiError(error).errors[0]?.message ?? ''),
        })
      },
    })
  }

  const renderSubjectLink = (alert: Notification): ReactNode => {
    const { subject, department } = alert
    if (subject.type === 'QC_RUN' && canInDepartment(me, department.code, 'QC_READ')) {
      const lot = subject.lotId ? lots.get(subject.lotId) : undefined
      const chart = lot ? chartName(lot.controlType) : null
      if (lot && chart && subject.runAt) {
        return (
          <Link
            to="/d/$dept/qc/$lot"
            params={{ dept: department.code, lot: lot.id }}
            search={chartSearchForRun(subject.runAt, at)}
            // The chart's back link returns to this tab (S3.6).
            state={chartState(state === 'all' ? 'all-alerts' : 'alerts')}
            className={quietLink}
            // Starts with the visible words (WCAG 2.5.3) and says which run it is.
            aria-label={`View chart: ${chart} for the ${subjectName(alert)}`}
          >
            View chart
          </Link>
        )
      }
      // Which kind of lot it is decides the link: wait for the lots rather than guess.
      if (!lot && subject.lotId && !lotsSettled(department.code)) return null
      // A kit control has no chart (and an unknown lot may not): the test's QC runs instead.
      return (
        <Link
          to="/d/$dept/qc"
          params={{ dept: department.code }}
          // The rejected runs of the test (S3.4 UI review): the run this alert is about is among them.
          search={
            subject.test
              ? { test: subject.test.code, status: 'rejected' as const }
              : { status: 'rejected' as const }
          }
          className={quietLink}
          aria-label={`View QC runs: rejected ${subject.test?.name ?? 'QC'} runs in ${department.name}`}
        >
          View QC runs
        </Link>
      )
    }
    if (
      subject.type === 'RESULT' &&
      subject.resultId &&
      canInDepartment(me, department.code, 'RESULT_READ')
    ) {
      return (
        <Link
          to="/d/$dept/results/$resultId"
          params={{ dept: department.code, resultId: subject.resultId }}
          // The result's back link returns to this tab, as the chart's does (S3.6).
          state={chartState(state === 'all' ? 'all-alerts' : 'alerts')}
          className={quietLink}
          aria-label={`View result: ${subjectName(alert)}`}
        >
          View result
        </Link>
      )
    }
    return null
  }

  // While an acknowledgement runs, the page's hidden polite status (`acknowledge-status`) says
  // which alert it is; empty otherwise. How it ended is said by the outcome notice instead.
  const acknowledgeStatus =
    acknowledge.isPending && acknowledge.variables
      ? `Acknowledging: ${alertName(acknowledge.variables)}…`
      : ''

  const renderAcknowledge = (alert: Notification): ReactNode => (
    <Button
      type="button"
      variant="secondary"
      disabled={acknowledge.isPending}
      onClick={() => onAcknowledge(alert)}
      aria-label={`Acknowledge: ${alertName(alert)}`}
    >
      {/*
       * The same word and width while it runs (every button is disabled then). The name keeps the
       * visible word too (WCAG 2.5.3, label in name), so it does not change while it runs; which
       * alert is being acknowledged is announced by the hidden `acknowledge-status` instead.
       */}
      Acknowledge
    </Button>
  )

  const noun =
    state === 'open'
      ? { one: 'open alert', other: 'open alerts', after: ', newest first' }
      : { one: 'alert', other: 'alerts', after: ', newest first' }

  /*
   * The wait for a tab's list reads the same whether or not the tab before had rows (S3.6
   * review), and it is announced once, by the page's one polite live region below
   * (`list-status`), which stays mounted across tab changes and is empty when it first mounts:
   * the line follows only after the empty region has been drawn, and only for a wait that has not
   * ended by then (`useAnnouncedStatus`). The visible line is hidden
   * from assistive technology so it is not read twice; the count line that replaces it is not
   * live.
   */
  const loadingLine = state === 'open' ? 'Loading your open alerts…' : 'Loading all your alerts…'
  let listStatus = ''
  let body: ReactNode
  if (loadError && !page) {
    body = (
      <div className="flex max-w-(--form-max-width) flex-col items-start gap-4">
        <Alert variant="error" role="alert" title="Alerts could not be loaded.">
          {describeApiError(loadError).errors[0]?.message}
        </Alert>
        {tryAgainButton}
      </div>
    )
  } else if (
    !page ||
    cursorRefused ||
    (updating && page.items.length === 0 && keptEmpty === null)
  ) {
    // Also while another tab's empty answer is all there is to show: a row count from it would
    // read "Showing 1 to 0 of 0" (S3.6). Rows from before stay on screen while updating.
    listStatus = loadingLine
    body = (
      <p aria-hidden="true" className="text-sm text-muted" data-slot="alerts-loading">
        {loadingLine}
      </p>
    )
  } else if (keptEmpty !== null || (!updating && page.items.length === 0)) {
    const shown = keptEmpty ?? { data: page, place: { cursor: search.cursor, row: search.row } }
    if (kindOf(shown.data.items, shown.place) === 'empty') {
      // Only on the first page: a cursor whose answer has no rows is "No more records." below.
      const description =
        state === 'open'
          ? `${whatRaisesAlerts(sources)} Alerts you have acknowledged are under All.`
          : whatRaisesAlerts(sources)
      body = (
        <EmptyState
          title={state === 'open' ? 'No open alerts.' : 'No alerts yet.'}
          titleRef={emptyRef}
          description={description}
          updating={updating ? 'Updating…' : undefined}
        />
      )
    } else {
      // A cursor with no rows after it (an old link, or alerts acknowledged since): "No more records."
      body = (
        <CursorPagination
          place={keptEmpty ? keptEmpty.place : shownPlace}
          answer={answerOf(shown.data)}
          emptyTitleRef={noMoreRef}
          updating={updating}
          renderLink={(target, label, className, disabled) => (
            <Link
              to="/alerts"
              // While a request is pending: no address, not current, temporarily unavailable (Amendment 12).
              search={withPlace(search, target)}
              className={className}
              // The link goes with "No more records.": focus to the first page's row count, or to its empty
              // state's heading when it has no rows (Amendment 10, Change 5).
              onClick={disabled ? undefined : focusNextAnswer(target)}
              {...pagingLinkProps(disabled)}
            >
              {label}
            </Link>
          )}
        />
      )
    }
  } else {
    const answer = answerOf(page)
    const rows = [...page.items].sort(compareAlerts)
    /*
     * The rows on screen belong to the tab they were read for (S3.6 review): while another tab
     * loads, its rows stay, the table is named after their own tab, and no row count or page
     * links stand for the tab being loaded. Another page of the same tab keeps its count.
     */
    const rowsTab = page.state
    const otherTab = updating && rowsTab !== state
    if (otherTab) listStatus = loadingLine
    body = (
      <div className="flex flex-col gap-3" aria-busy={updating || undefined}>
        <div className="flex flex-wrap items-baseline justify-between gap-x-6 gap-y-1">
          <p
            ref={summaryRef}
            tabIndex={-1}
            className="text-sm text-text focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus"
            data-slot="alerts-summary"
          >
            {otherTab ? (
              <span aria-hidden="true" className="text-muted">
                {loadingLine}
              </span>
            ) : (
              <>
                {cursorSummary(shownPlace, answer, noun)}
                {updating ? <span className="text-muted"> Updating…</span> : null}
              </>
            )}
          </p>
          {/* The time of an answer on screen; a kept answer's is not this list's. */}
          {updating ? null : (
            <p className="text-sm text-muted" data-slot="alerts-updated">
              Updated {formatTime(listQuery.dataUpdatedAt)}
            </p>
          )}
        </div>
        <AlertsTable
          alerts={rows}
          caption={
            rowsTab === 'open'
              ? 'Your open alerts, newest first.'
              : 'All your alerts, open and acknowledged, newest first.'
          }
          controlOf={(alert) =>
            controlLabel(alert, alert.subject.lotId ? lots.get(alert.subject.lotId) : undefined)
          }
          renderSubjectLink={renderSubjectLink}
          renderAcknowledge={renderAcknowledge}
          ruleHeading={ruleColumnHeading(sources)}
          showRunColumn={sources.qc}
        />
        {(answer.nextCursor !== null || answer.previousCursor !== null) && !otherTab ? (
          <CursorPagination
            place={shownPlace}
            answer={answer}
            updating={updating}
            renderLink={(target, label, className, disabled) => (
              <Link
                to="/alerts"
                // While a request is pending: no address, not current, temporarily unavailable (Amendment 12).
                search={withPlace(search, target)}
                className={className}
                onClick={disabled ? undefined : focusNextAnswer(target)}
                {...pagingLinkProps(disabled)}
              >
                {label}
              </Link>
            )}
          />
        ) : null}
        <RuleMeanings
          codes={sortedRuleCodes(rows.map((alert) => alert.ruleCode))}
          heading={meaningsHeading(sources)}
        />
      </div>
    )
  }

  const announcedStatus = useAnnouncedStatus(listStatus)

  // The page-ready marker (S2.11; S3.7 check 3): this tab's and page's own list is on screen, the
  // empty states included (a fresh seed raises no alerts). Never while a "Loading …" line shows
  // (no answer yet, or another tab's or page's rows kept meanwhile), never on an error, and never
  // when the last update failed (older rows under a notice). The announcement's timing plays no
  // part: by the time the list is shown there is nothing left to announce.
  usePageReady(page !== undefined && !updating && !listQuery.isError)

  return (
    <>
      <title>Alerts – NPHRL Lab Data Platform</title>
      <PageHeader title="Alerts" description={alertsDescription(sources)} />
      <p role="status" className="sr-only" data-slot="retry-status">
        {retryStatus}
      </p>
      <p role="status" className="sr-only" data-slot="list-status">
        {announcedStatus}
      </p>
      <p role="status" className="sr-only" data-slot="acknowledge-status">
        {acknowledgeStatus}
      </p>
      <div className="flex flex-col gap-4">
        {outcome ? (
          <div
            ref={outcomeRef}
            tabIndex={-1}
            className="max-w-(--form-max-width) focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus"
            data-slot="acknowledge-outcome"
          >
            {outcome.kind === 'acknowledged' ? (
              <Alert variant="success" role="status" title={outcome.text} />
            ) : (
              <Alert variant="error" role="alert" title={outcome.title}>
                {outcome.message}
              </Alert>
            )}
          </div>
        ) : null}
        {stale ? (
          <div
            className="flex max-w-(--form-max-width) flex-col items-start gap-3"
            data-slot="alerts-stale"
          >
            <Alert variant="warning" role="status" title="The alerts could not be updated.">
              {`The list below is from ${formatTime(listQuery.dataUpdatedAt)} and may be out of date. `}
              {describeApiError(listQuery.error).errors[0]?.message}
            </Alert>
            {tryAgainButton}
          </div>
        ) : null}
        <Tabs
          value={state}
          onValueChange={(value) => change(withState(value as NotificationState))}
        >
          <TabsList aria-label="Which alerts">
            <TabsTrigger value="open">Open</TabsTrigger>
            <TabsTrigger value="all">All</TabsTrigger>
          </TabsList>
          <TabsContent value="open">{state === 'open' ? body : null}</TabsContent>
          <TabsContent value="all">{state === 'all' ? body : null}</TabsContent>
        </Tabs>
      </div>
    </>
  )
}
