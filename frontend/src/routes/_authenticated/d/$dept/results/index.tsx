import { useCallback } from 'react'
import { createFileRoute } from '@tanstack/react-router'

import { ResultsPage } from '@/features/results/ResultsPage'
import { resultsSearchSchema, type ResultsSearch } from '@/features/results/resultsSearch'

// Filters, range, sort and page live in the URL; anything unusable falls back to its default.
export const Route = createFileRoute('/_authenticated/d/$dept/results/')({
  validateSearch: resultsSearchSchema,
  component: ResultsRoute,
})

function ResultsRoute() {
  const { department, me } = Route.useRouteContext()
  const search = Route.useSearch()
  const navigate = Route.useNavigate()
  const onSearchChange = useCallback(
    (next: ResultsSearch, options?: { replace?: boolean }) =>
      void navigate({ search: next, replace: options?.replace }),
    [navigate],
  )
  return (
    <ResultsPage
      key={department.code}
      department={department}
      me={me}
      search={search}
      onSearchChange={onSearchChange}
    />
  )
}
