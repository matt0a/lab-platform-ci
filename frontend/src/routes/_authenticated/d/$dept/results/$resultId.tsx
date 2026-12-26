import { useSuspenseQuery } from '@tanstack/react-query'
import { createFileRoute, notFound, useLocation } from '@tanstack/react-router'

import { meQueryOptions } from '@/api/auth'
import { canInDepartment, canReadAlerts } from '@/features/auth/access'
import { chartOriginOf } from '@/features/qc/qcSearch'
import { ResultDetailPage } from '@/features/results/ResultDetailPage'
import { resultsSearchSchema } from '@/features/results/resultsSearch'
import { NotFoundContent } from '@/features/shell/NotFoundContent'

/** Internal result ids are UUIDs; anything else is not an address of this app. */
const RESULT_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

// The only identifier in the address is the result's internal id. The table's
// search params come along so "Back to results" returns to the same view. A
// result opened from an alert offers "Back to alerts" instead, the origin kept
// in the history state as the QC chart keeps it (S3.6). Without RESULT_READ in
// the department (a Viewer, main-application plan M3.4) the address gives
// "Page not found", as an unknown one does, before anything is asked of the API.
export const Route = createFileRoute('/_authenticated/d/$dept/results/$resultId')({
  validateSearch: resultsSearchSchema,
  beforeLoad: ({ context, params }) => {
    if (!canInDepartment(context.me, params.dept, 'RESULT_READ')) throw notFound()
    if (!RESULT_ID.test(params.resultId)) throw notFound()
  },
  component: ResultDetailRoute,
  notFoundComponent: NotFoundContent,
})

function ResultDetailRoute() {
  const { department } = Route.useRouteContext()
  const { resultId } = Route.useParams()
  const search = Route.useSearch()
  const { data: me } = useSuspenseQuery(meQueryOptions())
  const origin = useLocation({ select: (location) => chartOriginOf(location.state) })
  return (
    <ResultDetailPage
      key={`${department.code}/${resultId}`}
      department={department}
      resultId={resultId}
      search={search}
      // Back to the alerts page only for someone who has one.
      back={canReadAlerts(me) ? origin : undefined}
    />
  )
}
