import { useCallback } from 'react'
import { createFileRoute } from '@tanstack/react-router'

import { canInDepartment } from '@/features/auth/access'
import { CorrectiveActions } from '@/features/qc/CorrectiveActions'
import { QcRunsPage } from '@/features/qc/QcRunsPage'
import { qcRunsSearchSchema, type QcRunsSearch } from '@/features/qc/qcSearch'

// The QC runs list (plan S2.9a). Filters and page live in the URL; anything
// unusable falls back to its default. Users with QC_ENTER there are offered
// "Enter QC run"; those with QC_CORRECTIVE_ACTION (lab heads) a corrective
// action on each run whose review is open (S2.9b).
export const Route = createFileRoute('/_authenticated/d/$dept/qc/')({
  validateSearch: qcRunsSearchSchema,
  component: QcRunsRoute,
})

function QcRunsRoute() {
  const { department, me } = Route.useRouteContext()
  const search = Route.useSearch()
  const navigate = Route.useNavigate()
  const onSearchChange = useCallback(
    (next: QcRunsSearch, options?: { replace?: boolean }) =>
      void navigate({ search: next, replace: options?.replace }),
    [navigate],
  )
  const canEnter = canInDepartment(me, department.code, 'QC_ENTER')
  if (!canInDepartment(me, department.code, 'QC_CORRECTIVE_ACTION')) {
    return (
      <QcRunsPage
        key={department.code}
        department={department}
        search={search}
        onSearchChange={onSearchChange}
        canEnter={canEnter}
      />
    )
  }
  return (
    <CorrectiveActions key={department.code} department={department} me={me}>
      {(corrective) => (
        <QcRunsPage
          department={department}
          search={search}
          onSearchChange={onSearchChange}
          canEnter={canEnter}
          corrective={corrective}
        />
      )}
    </CorrectiveActions>
  )
}
