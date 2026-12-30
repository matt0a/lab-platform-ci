import { useCallback } from 'react'
import { useSuspenseQuery } from '@tanstack/react-query'
import { createFileRoute, notFound, useLocation } from '@tanstack/react-router'

import { meQueryOptions } from '@/api/auth'
import { canReadAlerts } from '@/features/auth/access'
import { timeRangeOf, toDashboardSearch } from '@/features/dashboard/dashboardSearch'
import { LeveyJenningsPage } from '@/features/qc/LeveyJenningsPage'
import { chartOriginOf, chartState, leveyJenningsSearchSchema } from '@/features/qc/qcSearch'
import { NotFoundContent } from '@/features/shell/NotFoundContent'
import type { TimeRangeSearch } from '@/lib/timeRange'

/** Control lot ids are UUIDs; anything else is not an address of this app. */
const LOT_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

// One control lot's Levey-Jennings chart (plan S2.9a). The time range lives in
// the URL (?range=7d, or ?range=custom&from=&to=; 30 days when absent). Where
// it was opened from, when that was an alert, is in the history state (S3.6).
export const Route = createFileRoute('/_authenticated/d/$dept/qc/$lot')({
  validateSearch: leveyJenningsSearchSchema,
  beforeLoad: ({ params }) => {
    if (!LOT_ID.test(params.lot)) throw notFound()
  },
  component: LeveyJenningsRoute,
  notFoundComponent: NotFoundContent,
})

function LeveyJenningsRoute() {
  const { department } = Route.useRouteContext()
  const { lot } = Route.useParams()
  const search = Route.useSearch()
  const navigate = Route.useNavigate()
  const { data: me } = useSuspenseQuery(meQueryOptions())
  const origin = useLocation({ select: (location) => chartOriginOf(location.state) })
  // Back to the alerts page only for someone who has one; anyone else goes back to the QC runs.
  const back = canReadAlerts(me) ? origin : undefined
  const onSearchChange = useCallback(
    (next: TimeRangeSearch) =>
      void navigate({ search: toDashboardSearch(next), state: chartState(back) }),
    [navigate, back],
  )
  return (
    <LeveyJenningsPage
      key={`${department.code}/${lot}`}
      department={department}
      lotId={lot}
      search={timeRangeOf(search)}
      onSearchChange={onSearchChange}
      back={back}
    />
  )
}
