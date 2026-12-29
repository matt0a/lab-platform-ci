import { useEffect, useRef, useState, type MouseEvent, type ReactNode } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'

import type { DepartmentSummary, Me } from '@/api/auth'
import { useDepartmentTests, useFormSchema, type Result, type TestDefinition } from '@/api/entry'
import { describeApiError, isApiError } from '@/api/problem'
import { resultsListQueryOptions } from '@/api/results'
import { TimeRangePicker } from '@/components/charts/TimeRangePicker'
import { EmptyState } from '@/components/layout/EmptyState'
import { PageHeader } from '@/components/layout/PageHeader'
import { Alert } from '@/components/ui/alert'
import { Button, buttonVariants } from '@/components/ui/button'
import { canInDepartment } from '@/features/auth/access'
import { usePageReady } from '@/features/shell/pageReady'
import { CursorPagination } from '@/features/results/CursorPagination'
import {
  answerOf,
  cursorSummary,
  isCursorRefusal,
  type CursorPlace,
} from '@/features/results/cursorPlace'
import { ResultsFilters } from '@/features/results/ResultsFilters'
import { emptyRangeText } from '@/features/results/resultDisplay'
import {
  effectiveSearch,
  toListQuery,
  withFilter,
  EXACT_ONLY,
  timeRangeOf,
  withPlace,
  type ResultsSearch,
} from '@/features/results/resultsSearch'
import { ResultsTable } from '@/features/results/ResultsTable'
import { isSameTabClick, pagingLinkProps } from '@/features/results/inertLink'
import { useAnswerFocus } from '@/features/results/useAnswerFocus'
import { kindOf, listOf, useCursorView } from '@/features/results/useCursorView'
import { useResultForms } from '@/features/results/useFormModels'
import { inPeriod } from '@/lib/format'

interface ResultsPageProps {
  department: DepartmentSummary
  me: Me
  /** The URL search params, parsed by `resultsSearchSchema`. */
  search: ResultsSearch
  /** Write new search params to the URL (a new history entry, unless `replace`). */
  onSearchChange: (next: ResultsSearch, options?: { replace?: boolean }) => void
  /** The current time; injectable for tests. */
  now?: Date
}

const NO_TESTS: readonly TestDefinition[] = []
const NO_RESULTS: readonly Result[] = []

const quietLink = 'text-sm text-primary underline underline-offset-2 hover:no-underline'

const RESULT_NOUN = { one: 'result', other: 'results' } as const

/**
 * What a settled first page with no results says, kept with that answer so it is drawn as it was
 * while the next answer loads (Amendment 12, Change 2): the words were chosen for the filters it
 * was answered under, and whether the department had any results at all.
 */
interface EmptyWords {
  title: string
  description: string
  /** The filters can be cleared: "Show all tests and statuses". */
  showAll: boolean
}

/**
 * `/d/$dept/results` (plan S1.14): the department's results, filtered by
 * test, received date range (Guyana calendar days) and status, sorted by
 * received time and paged by cursor (M1.14), with every setting in the URL.
 * The entry actions the user may take in this department stay in the header.
 */
export function ResultsPage({ department, me, search, onSearchChange, now }: ResultsPageProps) {
  const at = now ?? new Date()
  const code = department.code
  const canRegister = canInDepartment(me, code, 'SAMPLE_REGISTER')

  const testsQuery = useDepartmentTests(code)
  const tests = testsQuery.data ?? NO_TESTS
  // No "Enter result" for a department with no tests set up yet (Microbiology before its
  // culture test, S3b.3 UI review); it appears by itself once a test is configured. Only a
  // list that loaded empty and is not in error counts: a failed refresh keeps the old data.
  const canEnter =
    canInDepartment(me, code, 'RESULT_ENTER') &&
    !(testsQuery.isSuccess && testsQuery.data.length === 0)

  const effective = effectiveSearch(search, at)
  /*
   * A test in the URL that is not in the department's list (S2.15): the list
   * leaves retired tests out, so ask for the test's form, which still names
   * it. Its results are then listed as before (an old link keeps working).
   * Only the API's 404 says the department never had the test: then the
   * address loses it, with a note. Any other failure is shown with a retry,
   * and no results are asked for until the test is known one way or the
   * other (Codex S2.15b round 1), so a failed lookup never shows every
   * test's rows as if they were the filtered ones.
   */
  const urlTest = effective.test
  const offered = !urlTest || !testsQuery.isSuccess || tests.some((t) => t.code === urlTest)
  const urlForm = useFormSchema(code, offered ? undefined : urlTest)
  const urlTestAbsent = !offered && isApiError(urlForm.error) && urlForm.error.status === 404
  const lookupError = !offered && urlForm.isError && !urlTestAbsent ? urlForm.error : null
  // Retired, or (with a list older than the form) a test in use after all.
  const urlDefinition = !offered && urlForm.isSuccess ? urlForm.data.test : undefined
  const urlTestSettled = offered || urlForm.isSuccess || urlTestAbsent

  // The note stays until the user changes a setting; the address no longer names the code.
  // Set during render ("adjust state when a prop changes"), guarded by the code noted.
  const [notedUnknown, setNotedUnknown] = useState<string | null>(null)
  if (urlTestAbsent && urlTest && notedUnknown !== urlTest) setNotedUnknown(urlTest)
  const unknownTestNote = notedUnknown !== null
  useEffect(() => {
    if (urlTestAbsent) {
      onSearchChange(
        { ...search, test: undefined, cursor: undefined, row: undefined },
        { replace: true },
      )
    }
  }, [urlTestAbsent, search, onSearchChange])

  const testCodes = [
    ...tests.map((test) => test.code),
    ...(urlDefinition ? [urlDefinition.code] : []),
  ]
  const query = toListQuery(code, search, at, testCodes)
  const resultsQuery = useQuery({
    ...resultsListQueryOptions(query),
    enabled: testsQuery.isSuccess && urlTestSettled && !lookupError,
  })
  /*
   * A cursor the API refuses (malformed or out of date, M1.14): back to the
   * first page, replacing the address so Back does not return to it. Without
   * a cursor the answer cannot be this refusal, so this runs once, never in a
   * loop of redirects.
   */
  const cursorRefused = search.cursor !== undefined && isCursorRefusal(resultsQuery.error)
  useEffect(() => {
    if (cursorRefused) onSearchChange(withPlace(search, {}), { replace: true })
  }, [cursorRefused, search, onSearchChange])
  /*
   * Only once the address's test is settled (Codex S2.15b round 2): until then
   * the query's key is the unfiltered one, and its cached rows must never show
   * under a filtered address. For a test found by its form, not the earlier
   * rows kept as a placeholder either: they were never that test's.
   */
  const page =
    urlTestSettled && !lookupError && (offered || !resultsQuery.isPlaceholderData)
      ? resultsQuery.data
      : undefined

  // The answer for the address is in (not an earlier one kept while it loads).
  const rowsAreCurrent = page !== undefined && !resultsQuery.isPlaceholderData
  // Only on the first page: a cursor whose answer has no rows is "No more records." (Amendment 5),
  // also when the filters now match nothing; its first-page link then leads here.
  const filteredEmpty = search.cursor === undefined && rowsAreCurrent && page.totalItems === 0
  // Only when nothing matches: does the department have any results at all?
  const anyQuery = useQuery({
    ...resultsListQueryOptions({ department: code, size: 1, sort: 'receivedAt,desc' }),
    enabled: filteredEmpty,
  })
  // Settled: the answer for the address, and for an empty first page also the department-wide
  // check, so its empty state can say which one it is (Amendment 12, Change 2).
  const settledNow = rowsAreCurrent && (!filteredEmpty || anyQuery.isSuccess)
  const filtered = query.test !== undefined || effective.status !== undefined
  let emptyWords: EmptyWords | undefined
  if (settledNow && filteredEmpty) {
    if (anyQuery.data?.totalItems === 0) {
      emptyWords = {
        title: `No results in ${department.name} yet.`,
        description: canEnter
          ? 'Use Enter result to add one.'
          : `Results entered in ${department.name} will appear here.`,
        showAll: false,
      }
    } else {
      // One day chosen: the heading agrees with the line under it ("on <day>", S3.6).
      const emptyRangeTitle =
        effective.range.days === 1 ? 'No results on this day.' : 'No results in this range.'
      emptyWords = {
        title: filtered ? 'No results match these filters.' : emptyRangeTitle,
        description: emptyRangeText(
          query.test
            ? (tests.find((t) => t.code === query.test) ?? urlDefinition)?.name
            : undefined,
          effective.status,
          effective.range.label,
        ),
        showAll: filtered,
      }
    }
  }

  /*
   * The answer on screen and where it was asked for (Amendment 5): while the next answer loads,
   * the last settled answer stays, drawn as it was (Amendment 12, Change 2): its rows with their
   * own summary and pager, its first page's empty state, or its "No more records.", marked as
   * updating. Kept while the list answer is a placeholder, and while an empty first page waits
   * for the department-wide check. Never while the address's test is being looked up (Codex
   * S2.15b round 2: earlier rows never show under a test found by its form).
   */
  const here: CursorPlace = { cursor: search.cursor, row: search.row }
  const view = useCursorView(page, settledNow, here, listOf(query), emptyWords)
  const keep =
    !settledNow &&
    view.last !== null &&
    ((resultsQuery.isPlaceholderData && page !== undefined) ||
      (filteredEmpty && !anyQuery.isSuccess && !anyQuery.isError))
  const shown = settledNow
    ? { data: page, place: here, meta: emptyWords }
    : keep
      ? view.last
      : // Rows of an answer that never settled here: drawn without a known place, never as empty.
        resultsQuery.isPlaceholderData && page !== undefined && page.items.length > 0
        ? { data: page, place: null, meta: undefined }
        : null
  const pending = !settledNow
  const kind = shown ? kindOf(shown.data.items, shown.place) : null
  const shownPlace = shown?.place ?? null
  // The coded values in words, also those of a retired test (in the URL or on the page).
  const forms = useResultForms(code, tests, shown?.data.items ?? NO_RESULTS, urlDefinition)
  const testsByCode = forms.tests

  /*
   * After a page link, focus (and the view) moves to what the requested answer shows, once it is
   * on screen: the row count above the new rows; "No more records." for a cursor with no rows;
   * or, for a first page with none (the filters now match nothing), the heading of its empty
   * state (Amendment 10, Change 5). Never the page body: until then the answer on screen, and
   * the link pressed, stay (Amendment 12). A link waits for the request it leads to, so a step
   * superseded by a filter, the page size or the history is dropped (M1-U6 Codex round 2).
   */
  const summaryRef = useRef<HTMLParagraphElement>(null)
  // A page with no rows (the list changed since its link was made): focus to "No more records.".
  const noMoreRef = useRef<HTMLHeadingElement>(null)
  // A first page with no rows: focus to its empty state's heading.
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
      focusAnswerFor(JSON.stringify(toListQuery(code, withPlace(search, target), at, testCodes)))
  }

  /*
   * The table is named after the rows on screen (S3.6, as the alerts page names its rows by
   * their own tab): while a new range or order loads, the old rows stay with their own
   * caption, under "Updating…", and the new caption comes with the new rows. Set during render
   * ("adjust state when a prop changes"), only from an answer for the address.
   */
  const caption = `Results received ${inPeriod(effective.range.label)}, ${effective.sort === 'received-desc' ? 'newest' : 'oldest'} first.`
  const [rowsCaption, setRowsCaption] = useState(caption)
  if (settledNow && rowsCaption !== caption) setRowsCaption(caption)
  const shownCaption = settledNow ? caption : rowsCaption

  const actions =
    canRegister || canEnter ? (
      <>
        {canRegister ? (
          <Link
            to="/d/$dept/samples/new"
            params={{ dept: code }}
            className={buttonVariants({ variant: 'secondary' })}
          >
            Register sample
          </Link>
        ) : null}
        {canEnter ? (
          <Link
            to="/d/$dept/results/new"
            params={{ dept: code }}
            className={buttonVariants({ variant: 'primary' })}
          >
            Enter result
          </Link>
        ) : null}
      </>
    ) : undefined

  const change = (next: Parameters<typeof withFilter>[1]) => {
    setNotedUnknown(null)
    onSearchChange(withFilter(search, next))
  }
  // A test in the URL that is not one of the department's: the filter shows all tests, as the query does.
  const test = query.test
  // Columns and the value header follow the tests in view (the chosen one, or all of the department's).
  const chosen = test ? testsByCode.get(test) : undefined
  const inView = chosen ? [chosen] : tests
  const columns = {
    interpretation: inView.some((definition) => definition.resultType === 'qualitative'),
    flags: inView.some((definition) => definition.resultType === 'numeric'),
  }
  const only = inView.length === 1 ? inView[0] : undefined
  const valueUnit = only?.resultType === 'numeric' ? only.unit : null

  let body: ReactNode
  let ready = false
  // The department-wide probe only matters while nothing matches: an old
  // failure of it must not hide results that a later filter found.
  const probeError = filteredEmpty ? anyQuery.error : null
  // A refused cursor is not shown as an error: the address goes back to the first page.
  const listError = cursorRefused ? null : resultsQuery.error
  const error = testsQuery.error ?? lookupError ?? listError ?? probeError
  if (error) {
    body = (
      <div className="flex max-w-(--form-max-width) flex-col items-start gap-4">
        <Alert variant="error" role="alert" title="Results could not be loaded.">
          {describeApiError(error).errors[0]?.message}
        </Alert>
        <Button
          type="button"
          variant="secondary"
          onClick={() => {
            if (testsQuery.isError) void testsQuery.refetch()
            if (lookupError) void urlForm.refetch()
            if (listError) void resultsQuery.refetch()
            if (probeError) void anyQuery.refetch()
          }}
        >
          Try again
        </Button>
      </div>
    )
  } else if (
    !testsQuery.isSuccess ||
    !shown ||
    (kind === 'rows' && forms.pending) ||
    (kind === 'empty' && !shown.meta)
  ) {
    body = (
      <p role="status" className="text-sm text-muted">
        Loading results…
      </p>
    )
  } else if (kind === 'empty' && shown.meta) {
    const words: EmptyWords = shown.meta
    body = (
      <EmptyState
        title={words.title}
        titleRef={emptyRef}
        description={words.description}
        updating={pending ? 'Updating…' : undefined}
        action={
          words.showAll ? (
            <Link
              to="/d/$dept/results"
              params={{ dept: code }}
              search={withFilter(search, { test: undefined, status: undefined })}
              activeOptions={EXACT_ONLY}
              className={buttonVariants({ variant: 'secondary' })}
            >
              Show all tests and statuses
            </Link>
          ) : undefined
        }
      />
    )
  } else if (kind === 'no-more') {
    // A cursor with no rows after it (an old link, or results removed since): "No more records."
    body = (
      <CursorPagination
        place={shownPlace}
        answer={answerOf(shown.data)}
        emptyTitleRef={noMoreRef}
        updating={pending}
        renderLink={(target, label, className, disabled) => (
          <Link
            to="/d/$dept/results"
            params={{ dept: code }}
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
  } else {
    // The page-ready marker (S2.11): rows of the filters in the address on screen.
    ready = !pending
    const answer = answerOf(shown.data)
    body = (
      // Busy while it shows the rows of the answer before (Amendment 10, Change 2).
      <div className="flex flex-col gap-3" aria-busy={pending || undefined}>
        <p
          ref={summaryRef}
          tabIndex={-1}
          role="status"
          className="text-sm text-text focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus"
          data-slot="results-summary"
        >
          {cursorSummary(shownPlace, answer, RESULT_NOUN)}
          {pending ? <span className="text-muted"> Updating…</span> : null}
        </p>
        <ResultsTable
          results={shown.data.items}
          tests={testsByCode}
          models={forms.byTest}
          sort={effective.sort}
          onSort={() =>
            change({ sort: effective.sort === 'received-desc' ? 'received-asc' : 'received-desc' })
          }
          caption={shownCaption}
          columns={columns}
          valueUnit={valueUnit}
          renderDetailLink={(result) => (
            <Link
              to="/d/$dept/results/$resultId"
              params={{ dept: code, resultId: result.id }}
              search={search}
              activeOptions={EXACT_ONLY}
              className={quietLink}
              // Several results can share a sample: the test tells the links apart.
              aria-label={`${result.accessionNo}, ${result.testName}`}
            >
              {result.accessionNo}
            </Link>
          )}
        />
        <CursorPagination
          place={shownPlace}
          answer={answer}
          size={effective.size}
          onSizeChange={(size) => change({ size })}
          updating={pending}
          renderLink={(target, label, className, disabled) => (
            <Link
              to="/d/$dept/results"
              params={{ dept: code }}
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
      </div>
    )
  }

  usePageReady(ready)

  return (
    <>
      <title>{`Results – ${department.name} – NPHRL Lab Data Platform`}</title>
      <PageHeader
        title="Results"
        description={`Results entered in ${department.name}.`}
        actions={actions}
      />
      <div className="flex flex-col gap-6">
        <section aria-label="Filters" className="flex flex-col gap-4">
          <TimeRangePicker
            value={timeRangeOf(search)}
            onChange={(next) => change(next)}
            now={now}
          />
          {unknownTestNote ? (
            <p role="status" className="text-sm text-text">
              No test with that code. Showing all tests.
            </p>
          ) : null}
          <ResultsFilters
            tests={urlDefinition ? [...tests, urlDefinition] : tests}
            test={test}
            status={effective.status}
            onTestChange={(next) => change({ test: next })}
            onStatusChange={(next) => change({ status: next })}
          />
        </section>
        {body}
      </div>
    </>
  )
}
