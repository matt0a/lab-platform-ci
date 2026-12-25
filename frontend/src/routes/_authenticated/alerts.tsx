import { useCallback } from 'react'
import { createFileRoute, notFound } from '@tanstack/react-router'

import { AlertsPage } from '@/features/alerts/AlertsPage'
import { alertsSearchSchema, type AlertsSearch } from '@/features/alerts/alertsSearch'
import { canReadAlerts } from '@/features/auth/access'
import { NotFoundContent } from '@/features/shell/NotFoundContent'

// The user's alerts (plan S3.4): alert recipients only, Lab head and Director
// (canReadAlerts: ALERT_READ and a recipient role, D63). For anyone else (Admin,
// Data entry) the address looks like one that does not
// exist, inside the shell, before anything is asked of the API (the API
// answers 403 to users without ALERT_READ; Admin keeps ALERT_READ there but
// is not shown the page). The tab and page (cursor and row, M1.16) live in the URL.
export const Route = createFileRoute('/_authenticated/alerts')({
  validateSearch: alertsSearchSchema,
  beforeLoad: ({ context }) => {
    if (!canReadAlerts(context.me)) throw notFound()
  },
  component: AlertsRoute,
  notFoundComponent: NotFoundContent,
})

function AlertsRoute() {
  const { me } = Route.useRouteContext()
  const search = Route.useSearch()
  const navigate = Route.useNavigate()
  const onSearchChange = useCallback(
    (next: AlertsSearch, options?: { replace?: boolean }) =>
      void navigate({ search: next, replace: options?.replace }),
    [navigate],
  )
  return <AlertsPage me={me} search={search} onSearchChange={onSearchChange} />
}
