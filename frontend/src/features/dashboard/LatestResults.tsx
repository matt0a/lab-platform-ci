import { useId } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'

import type { MetricRange } from '@/api/dashboard'
import { useDepartmentTests, type Result, type TestDefinition } from '@/api/entry'
import { describeApiError } from '@/api/problem'
import { LATEST_RESULTS, latestResultsQueryOptions } from '@/api/results'
import { Button } from '@/components/ui/button'
import { ResultsTable } from '@/features/results/ResultsTable'
import { useResultForms } from '@/features/results/useFormModels'
import { formatNumber, inPeriod } from '@/lib/format'
import type { TimeRangeSearch } from '@/lib/timeRange'

import { rangeLabel } from './dashboardView'
import { toDashboardSearch } from './dashboardSearch'

interface LatestResultsProps {
  department: string
  /** The period of the figures on screen (the server's). */
  range: MetricRange
  /** The range in the URL, for the link to the Results page. */
  search: TimeRangeSearch
}

const NO_TESTS: readonly TestDefinition[] = []
const NO_RESULTS: readonly Result[] = []

const quietLink = 'text-sm text-primary underline underline-offset-2 hover:no-underline'

const panel = 'm-0 flex min-w-0 flex-col gap-3 rounded-md border border-border bg-surface p-4'

/**
 * The newest results received in the period (plan S2.8b), from the same
 * `GET /results` as the Results page and in the same table, so the
 * dashboard shows no identifier that page does not show to the same user:
 * the accession number (the link to the result), never a patient code.
 *
 * One period per panel (S2.8a review): the heading names the period of the
 * rows shown. While the next period's rows load, the previous rows stay,
 * named as such, and the panel is marked busy.
 */
export function LatestResults({ department, range, search }: LatestResultsProps) {
  const headingId = useId()
  const testsQuery = useDepartmentTests(department)
  const tests = testsQuery.data ?? NO_TESTS
  const query = useQuery(
    latestResultsQueryOptions(department, {
      firstDay: range.firstDay,
      lastDay: range.lastDay,
      from: range.from,
      to: range.to,
    }),
  )

  const shown = query.data
  // The rows on screen are another period's while this one loads.
  const updating = query.isPlaceholderData
  const dateRange = rangeLabel(shown?.period ?? range)
  // "on 20 Nov 2026" for one day, "in 21 Oct – 19 Nov 2026" for longer (S2.16 browser review).
  const period = inPeriod(dateRange)
  const items = shown?.page.items ?? NO_RESULTS
  // The coded values in words, also those of a retired test (S2.15).
  const forms = useResultForms(department, tests, items)
  const testsByCode = forms.tests
  const columns = {
    interpretation: tests.some((test) => test.resultType === 'qualitative'),
    flags: tests.some((test) => test.resultType === 'numeric'),
  }

  let body
  if (query.isError && !shown) {
    body = (
      <div className="flex flex-col items-start gap-2">
        <p role="alert" className="text-sm text-text">
          The latest results could not be loaded. {describeApiError(query.error).errors[0]?.message}
        </p>
        <Button type="button" variant="secondary" onClick={() => void query.refetch()}>
          Try again
        </Button>
      </div>
    )
  } else if (!shown || !testsQuery.isSuccess || forms.pending) {
    body = (
      <p role="status" className="text-sm text-muted">
        Loading the latest results…
      </p>
    )
  } else if (items.length === 0) {
    body = (
      <p className="text-sm text-text">No results received {period}. Choose another time range.</p>
    )
  } else {
    const total = shown.page.totalItems
    body = (
      <ResultsTable
        results={items}
        tests={testsByCode}
        models={forms.byTest}
        stickToPage={false}
        caption={`The ${formatNumber(items.length)} most recently received of ${formatNumber(total)} ${total === 1 ? 'result' : 'results'} ${period}, newest first.`}
        columns={columns}
        valueUnit={null}
        renderDetailLink={(result) => (
          <Link
            to="/d/$dept/results/$resultId"
            params={{ dept: department, resultId: result.id }}
            search={toDashboardSearch(search)}
            className={quietLink}
            // Several results can share a sample: the test tells the links apart.
            aria-label={`${result.accessionNo}, ${result.testName}`}
          >
            {result.accessionNo}
          </Link>
        )}
      />
    )
  }

  return (
    <section
      aria-labelledby={headingId}
      aria-busy={updating || undefined}
      className={panel}
      data-slot="latest-results"
    >
      <div className="flex items-start justify-between gap-4">
        <div className="min-w-0">
          <h2 id={headingId} className="text-lg text-text">
            Latest results
          </h2>
          <p className="text-sm text-muted">{dateRange}</p>
        </div>
        <div className="flex shrink-0 items-center gap-4">
          {updating ? (
            <p role="status" className="text-sm text-muted">
              Updating the table…
            </p>
          ) : null}
          <Link
            to="/d/$dept/results"
            params={{ dept: department }}
            search={toDashboardSearch(search)}
            className={quietLink}
          >
            View all results
          </Link>
        </div>
      </div>
      {body}
      {items.length > 0 ? (
        <p className="sr-only">Up to {LATEST_RESULTS} results are listed here.</p>
      ) : null}
    </section>
  )
}
