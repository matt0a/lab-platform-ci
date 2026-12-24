import { useEffect, useMemo, useRef, type MouseEvent, type ReactNode } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'

import type { DepartmentSummary } from '@/api/auth'
import { isPreparing } from '@/api/dashboard'
import { useDepartmentTests, type TestDefinition } from '@/api/entry'
import { describeApiError } from '@/api/problem'
import { qcRunsQueryOptions, type QcLot, type QcReading } from '@/api/qc'
import { EmptyState } from '@/components/layout/EmptyState'
import { PageHeader } from '@/components/layout/PageHeader'
import { Alert } from '@/components/ui/alert'
import { Button, buttonVariants } from '@/components/ui/button'
import { CursorPagination } from '@/features/results/CursorPagination'
import {
  answerOf,
  cursorSummary,
  isCursorRefusal,
  type CursorPlace,
} from '@/features/results/cursorPlace'
import { isSameTabClick, pagingLinkProps } from '@/features/results/inertLink'
import { optionLabel } from '@/features/results/resultDisplay'
import { EXACT_ONLY } from '@/features/results/resultsSearch'
import { useAnswerFocus } from '@/features/results/useAnswerFocus'
import { kindOf, listOf, useCursorView } from '@/features/results/useCursorView'
import { useFormModels } from '@/features/results/useFormModels'
import { formatDateTime } from '@/lib/format'

import type { CorrectiveActionControl } from './CorrectiveActions'
import { runsCaption, unknownControlType } from './qcDisplay'
import { QcPreparingNotice } from './QcPreparingNotice'
import { QcRunsFilters } from './QcRunsFilters'
import { QcRunsTable } from './QcRunsTable'
import { useFreshAfterPreparing } from './useFreshAfterPreparing'
import { useWholeLots, wholeLotDecimals } from './useWholeLots'
import {
  chartSearchForRun,
  toRunsQuery,
  withRunsFilter,
  withRunsPlace,
  type QcRunsSearch,
} from './qcSearch'

interface QcRunsPageProps {
  department: DepartmentSummary
  /** The URL search params, parsed by `qcRunsSearchSchema`. */
  search: QcRunsSearch
  /** Write new search params to the URL (a new history entry, or `replace` the current one). */
  onSearchChange: (next: QcRunsSearch, options?: { replace?: boolean }) => void
  /** The current time; injectable for tests. */
  now?: Date
  /** The user may enter QC runs here (QC_ENTER): the page offers "Enter QC run". */
  canEnter?: boolean
  /** Corrective actions, for users who may record them here (lab heads, S2.9b). */
  corrective?: CorrectiveActionControl
}

const NO_TESTS: readonly TestDefinition[] = []

/** Whether a reading is coded, so its words come from the test's form: a kit control only (S3.13 U4b1b). */
function readsCode(reading: QcReading): boolean {
  switch (reading.controlType) {
    case 'categorical':
      return true
    case 'numeric':
    case 'limit':
      return false
    default:
      return unknownControlType(reading.controlType)
  }
}

const quietLink = 'text-sm text-primary underline underline-offset-2 hover:no-underline'

const RUN_NOUN = { one: 'run', other: 'runs', after: ', newest first' } as const

/**
 * `/d/$dept/qc` (plan S2.9a): the department's QC runs, newest first, with
 * each run's control readings, the Westgard rules broken, and its status and
 * review as labelled badges; filtered by test, status and review state, paged
 * by cursor (M1.15), with every setting in the URL. Each numeric level links to its
 * Levey-Jennings chart, each limit control to its kit limit chart (S3.13).
 * While QC results are being prepared (503), the page says so and asks
 * again; it never shows runs from an earlier answer.
 * S2.9b: users with QC_ENTER are offered "Enter QC run" (with the test
 * filter); lab heads get a corrective-action control on each open run.
 */
export function QcRunsPage({
  department,
  search,
  onSearchChange,
  now,
  canEnter = false,
  corrective,
}: QcRunsPageProps) {
  const at = now ?? new Date()
  const code = department.code
  const testsQuery = useDepartmentTests(code)
  const tests = testsQuery.data ?? NO_TESTS

  const testCodes = tests.map((test) => test.code)
  const query = toRunsQuery(code, search, testCodes)
  const runsOptions = qcRunsQueryOptions(query)
  const runsQuery = useQuery({ ...runsOptions, enabled: testsQuery.isSuccess })
  /*
   * A cursor the API refuses (malformed or out of date): back to the first page, replacing the
   * address so Back does not return to it. Without a cursor the answer cannot be this refusal,
   * so this runs once, never in a loop of redirects.
   */
  const cursorRefused = search.cursor !== undefined && isCursorRefusal(runsQuery.error)
  useEffect(() => {
    if (cursorRefused) onSearchChange(withRunsPlace(search, {}), { replace: true })
  }, [cursorRefused, search, onSearchChange])

  // Kit controls read coded values ("NON_REACTIVE"); their words come from the test's form,
  // also for a stored run of a retired test (S2.15), whose form still names it.
  const runs = runsQuery.data?.items
  const qualitative = useMemo(() => {
    const codes = new Set(
      tests.filter((test) => test.resultType === 'qualitative').map((test) => test.code),
    )
    for (const run of runs ?? []) {
      if (run.readings.some(readsCode)) codes.add(run.test)
    }
    return [...codes].sort()
  }, [tests, runs])
  const forms = useFormModels(code, qualitative)
  const codeText = (test: string, value: string) =>
    optionLabel(forms.byTest.get(test) ?? null, value) ?? value
  const testsByCode = useMemo(() => {
    const byCode = new Map(forms.definitions)
    for (const test of tests) byCode.set(test.code, test)
    return byCode
  }, [tests, forms.definitions])
  // Runs answered before the department's latest QC 503 (on any QC page) are read again
  // before they are shown, also as the placeholder while new filters load (S2.9a review).
  // Every reading of the numeric lots on the page, for each lot's precision (S2.9a UI review,
  // round 4): the rows wait for them, so a value never changes its decimals in front of the user.
  const wholeLots = useWholeLots(
    code,
    (runsQuery.data?.items ?? []).flatMap((run) =>
      run.readings.flatMap((reading) => (reading.valueNumeric == null ? [] : [reading.lotId])),
    ),
  )
  const { isFresh, preparing } = useFreshAfterPreparing(code, [
    { key: runsOptions.queryKey, query: runsQuery },
    ...wholeLots.watched,
  ])
  const lotsReady = wholeLots.queries.every((lot) => lot.isSuccess && isFresh(lot.data))
  // A limit control's decimals come from its lot (3 for the ELISA's optical densities, S3.13).
  const lotDecimals = lotsReady
    ? new Map(
        wholeLots.queries.map((lot, index) => [
          wholeLots.ids[index]!,
          wholeLotDecimals(
            lot.data!,
            lot.data!.lot.displayDecimals ?? testsByCode.get(lot.data!.test)?.displayDecimals ?? 0,
          ),
        ]),
      )
    : undefined
  const readingLots: ReadonlyMap<string, QcLot> | undefined = lotsReady
    ? new Map(wholeLots.queries.map((lot) => [lot.data!.lot.id, lot.data!.lot]))
    : undefined
  const page = runsQuery.data && isFresh(runsQuery.data) && lotDecimals ? runsQuery.data : undefined
  const filtered =
    query.test !== undefined || query.status !== undefined || query.review !== undefined

  /*
   * The answer on screen and where it was asked for (Amendment 5). While a request is pending the
   * last settled answer stays, drawn as it was (Amendment 12, Change 2): its rows (the placeholder
   * kept while the next runs load), the first page's empty state for the filters it was answered
   * under, or its "No more records.", marked as updating, also while older lots are read.
   */
  const settledNow = page !== undefined && !runsQuery.isPlaceholderData
  const here: CursorPlace = { cursor: search.cursor, row: search.row }
  const emptyMeta = { filtered }
  const view = useCursorView(page, settledNow, here, listOf(query), emptyMeta)
  const lastKind = view.last ? kindOf(view.last.data.items, view.last.place) : null
  const shown = settledNow
    ? { data: page, place: here, meta: emptyMeta }
    : view.last && lastKind !== 'rows'
      ? view.last
      : runsQuery.isPlaceholderData && page !== undefined && page.items.length > 0
        ? { data: page, place: view.shownPlace, meta: undefined }
        : null
  const pending = !settledNow
  const kind = shown ? kindOf(shown.data.items, shown.place) : null
  const shownPlace = shown?.place ?? null

  /*
   * After a page link, move focus (and the view) to what the requested answer shows, once it is
   * on screen: the row count above the new rows; "No more records."; or, for a first page with
   * none (the filters now match nothing), its empty state's heading (Amendment 10, Change 5).
   * Never the page body: until then the answer on screen, and the link pressed, stay
   * (Amendment 12). Only for the request the link leads to: a step superseded by a filter, the
   * page size or the history moves nothing (M1-U6 Codex round 2).
   */
  const summaryRef = useRef<HTMLParagraphElement>(null)
  const noMoreRef = useRef<HTMLHeadingElement>(null)
  const emptyRef = useRef<HTMLHeadingElement>(null)
  const focusAnswerFor = useAnswerFocus(
    JSON.stringify(query),
    settledNow,
    () => summaryRef.current ?? noMoreRef.current ?? emptyRef.current,
  )
  /** Ask for focus on the answer of the page a link leads to. */
  const focusNextAnswer = (target: CursorPlace) => (event: MouseEvent) => {
    // A same-tab click only: a modified click leaves this page where it is (Codex round 3).
    if (isSameTabClick(event))
      focusAnswerFor(JSON.stringify(toRunsQuery(code, withRunsPlace(search, target), testCodes)))
  }

  const change = (next: Parameters<typeof withRunsFilter>[1]) =>
    onSearchChange(withRunsFilter(search, next))

  // A test in the URL that is not one of the department's is dropped from it, as an unknown
  // status is (S2.9a UI review); the list already shows every test meanwhile.
  const unknownTest = testsQuery.isSuccess && search.test !== undefined && query.test === undefined
  useEffect(() => {
    if (unknownTest) onSearchChange(withRunsFilter(search, { test: undefined }), { replace: true })
  }, [unknownTest, search, onSearchChange])

  // Copy that fits what the department's QC is: Westgard levels, kit controls, or both.
  const numeric = tests.some((test) => test.resultType === 'numeric')
  const kits = tests.some((test) => test.resultType === 'qualitative')
  const results =
    numeric && kits
      ? 'Westgard rule and kit control results'
      : numeric
        ? 'Westgard rule results'
        : kits
          ? 'kit control results'
          : null
  const description = results
    ? `QC runs in ${department.name} with their ${results} and reviews.`
    : `QC runs in ${department.name} and their reviews.`
  // A page with limit controls (the HIV Ag/Ab ELISA, S3.13 U4b2) links them to their charts too.
  const caption = runsCaption(department.name, shown?.data.items ?? [], numeric)

  let body: ReactNode
  const qcQueries = [runsQuery, ...wholeLots.queries]
  // A refused cursor is not shown as an error: the address goes back to the first page.
  const error =
    testsQuery.error ??
    qcQueries.find(
      (query) =>
        query.error && !isPreparing(query.error) && !(cursorRefused && query === runsQuery),
    )?.error ??
    null
  if (preparing) {
    body = (
      <QcPreparingNotice
        error={preparing.query.error}
        checking={qcQueries.some((query) => query.isFetching)}
        onRetry={() => {
          for (const query of qcQueries) if (query.isError) void query.refetch()
        }}
      />
    )
  } else if (error) {
    body = (
      <div className="flex max-w-(--form-max-width) flex-col items-start gap-4">
        <Alert variant="error" role="alert" title="QC runs could not be loaded.">
          {describeApiError(error).errors[0]?.message}
        </Alert>
        <Button
          type="button"
          variant="secondary"
          onClick={() => {
            if (testsQuery.isError) void testsQuery.refetch()
            for (const query of qcQueries) if (query.isError) void query.refetch()
          }}
        >
          Try again
        </Button>
      </div>
    )
  } else if (!testsQuery.isSuccess || !shown || (kind === 'rows' && (forms.pending || !page))) {
    body = (
      <p role="status" className="text-sm text-muted">
        Loading QC runs…
      </p>
    )
  } else if (kind === 'empty') {
    // Only on the first page: a cursor whose answer has no rows is "No more records." below.
    const updating = pending ? 'Updating…' : undefined
    body = shown.meta?.filtered ? (
      <EmptyState
        title="No QC runs match these filters."
        titleRef={emptyRef}
        description="Choose another test, status or review state, or show every run."
        updating={updating}
        action={
          <Link
            to="/d/$dept/qc"
            params={{ dept: code }}
            search={withRunsFilter(search, {
              test: undefined,
              status: undefined,
              review: undefined,
            })}
            activeOptions={EXACT_ONLY}
            className={buttonVariants({ variant: 'secondary' })}
          >
            Show all runs
          </Link>
        }
      />
    ) : (
      <EmptyState
        title={`No QC runs in ${department.name} yet.`}
        titleRef={emptyRef}
        description={`QC runs recorded in ${department.name} will appear here.`}
        updating={updating}
      />
    )
  } else if (kind === 'no-more') {
    // A cursor with no rows after it (an old link, or runs changed since): "No more records."
    body = (
      <CursorPagination
        place={shownPlace}
        answer={answerOf(shown.data)}
        emptyTitleRef={noMoreRef}
        updating={pending}
        renderLink={(target, label, className, disabled) => (
          <Link
            to="/d/$dept/qc"
            params={{ dept: code }}
            // While a request is pending: no address, not current, temporarily unavailable (Amendment 12).
            search={withRunsPlace(search, target)}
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
  } else {
    const answer = answerOf(shown.data)
    body = (
      <div className="flex flex-col gap-3" aria-busy={pending || undefined}>
        <p
          ref={summaryRef}
          tabIndex={-1}
          role="status"
          className="text-sm text-text focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus"
          data-slot="qc-summary"
        >
          {cursorSummary(shownPlace, answer, RUN_NOUN)}
          {pending ? <span className="text-muted"> Updating…</span> : null}
        </p>
        <QcRunsTable
          runs={shown.data.items}
          tests={testsByCode}
          caption={caption}
          codeText={codeText}
          problemsTitle={numeric ? 'Rules broken' : 'Problems found'}
          lotDecimals={lotDecimals}
          lots={readingLots}
          renderReviewAction={corrective?.renderAction}
          renderChartLink={(run, reading, text) => (
            <Link
              to="/d/$dept/qc/$lot"
              params={{ dept: code, lot: reading.lotId }}
              search={chartSearchForRun(run.runAt, at)}
              className={quietLink}
              // Starts with the visible words (WCAG 2.5.3) and says which run it is.
              aria-label={`${text} chart: ${testsByCode.get(run.test)?.name ?? run.test}, run ${formatDateTime(run.runAt)}`}
            >
              {text}
            </Link>
          )}
        />
        <CursorPagination
          place={shownPlace}
          answer={answer}
          size={query.size as NonNullable<QcRunsSearch['size']>}
          sizeLabel="Runs per page"
          onSizeChange={(size) => change({ size })}
          updating={pending}
          renderLink={(target, label, className, disabled) => (
            <Link
              to="/d/$dept/qc"
              params={{ dept: code }}
              // While a request is pending: no address, not current, temporarily unavailable (Amendment 12).
              search={withRunsPlace(search, target)}
              className={className}
              onClick={disabled ? undefined : focusNextAnswer(target)}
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
      <title>{`Quality control – ${department.name} – NPHRL Lab Data Platform`}</title>
      <PageHeader
        title="Quality control"
        description={description}
        actions={
          canEnter ? (
            <Link
              to="/d/$dept/qc/new"
              params={{ dept: code }}
              search={query.test ? { test: query.test } : {}}
              className={buttonVariants({ variant: 'primary' })}
            >
              Enter QC run
            </Link>
          ) : null
        }
      />
      <div className="flex flex-col gap-6">
        {corrective ? (
          <div className="flex max-w-(--form-max-width) flex-col gap-3 empty:hidden">
            {corrective.notices}
          </div>
        ) : null}
        <section aria-label="Filters" className="flex flex-col gap-4">
          <QcRunsFilters
            tests={tests}
            test={query.test}
            status={search.status}
            review={search.review}
            onTestChange={(next) => change({ test: next })}
            onStatusChange={(next) => change({ status: next })}
            onReviewChange={(next) => change({ review: next })}
          />
        </section>
        {body}
      </div>
    </>
  )
}
