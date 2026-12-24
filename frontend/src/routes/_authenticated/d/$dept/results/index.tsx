import { useCallback } from 'react'
import { createFileRoute, notFound } from '@tanstack/react-router'

import { canInDepartment } from '@/features/auth/access'
import { ResultsPage } from '@/features/results/ResultsPage'
import { resultsSearchSchema, type ResultsSearch } from '@/features/results/resultsSearch'
import { NotFoundContent } from '@/features/shell/NotFoundContent'

// Filters, range, sort and page live in the URL; anything unusable falls back to its default.
// The Results page needs RESULT_READ in the department (its own permissions in /me): without it
// (a Viewer, main-application plan M3.4) the address gives "Page not found", as an unknown one
// does, before anything is asked of the API, the same rule as the QC pages. The backend refuses
// the reads too.
export const Route = createFileRoute('/_authenticated/d/$dept/results/')({
  validateSearch: resultsSearchSchema,
  beforeLoad: ({ context, params }) => {
    if (!canInDepartment(context.me, params.dept, 'RESULT_READ')) throw notFound()
  },
  component: ResultsRoute,
  notFoundComponent: NotFoundContent,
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
