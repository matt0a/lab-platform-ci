import { useCallback } from 'react'
import { createFileRoute, notFound } from '@tanstack/react-router'

import { canReadHub } from '@/features/auth/access'
import {
  dashboardSearchSchema,
  timeRangeOf,
  toDashboardSearch,
} from '@/features/dashboard/dashboardSearch'
import { HubPage } from '@/features/hub/HubPage'
import { NotFoundContent } from '@/features/shell/NotFoundContent'
import type { TimeRangeSearch } from '@/lib/timeRange'

// The Director hub (plan S2.10b, §2.9): Director and Admin (HUB_READ). For
// anyone else the address looks like one that does not exist, inside the
// shell, before anything is asked of the API (the API answers 403 as well).
// The time range lives in the URL with the dashboard's presets and bounds.
export const Route = createFileRoute('/_authenticated/hub')({
  validateSearch: dashboardSearchSchema,
  beforeLoad: ({ context }) => {
    if (!canReadHub(context.me)) throw notFound()
  },
  component: HubRoute,
  notFoundComponent: NotFoundContent,
})

function HubRoute() {
  const search = Route.useSearch()
  const navigate = Route.useNavigate()
  const onSearchChange = useCallback(
    (next: TimeRangeSearch) => void navigate({ search: toDashboardSearch(next) }),
    [navigate],
  )
  return <HubPage search={timeRangeOf(search)} onSearchChange={onSearchChange} />
}
