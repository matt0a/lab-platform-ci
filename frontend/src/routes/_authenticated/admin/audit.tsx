import { useCallback, useMemo } from 'react'
import { createFileRoute, notFound } from '@tanstack/react-router'

import { canReadAudit } from '@/features/auth/access'
import { AuditPage } from '@/features/audit/AuditPage'
import { auditSearchSchema, type AuditSearch } from '@/features/audit/auditSearch'
import { NotFoundContent } from '@/features/shell/NotFoundContent'

// The audit log (plan S3.5, D55): Admin, Director and, from main-application
// plan M3.4b, Quality assurance (D324) (AUDIT_READ from an all-departments
// grant). For anyone else the address looks like one that does
// not exist, inside the shell, before anything is asked of the API (the API
// answers 403 as well). Filters and page live in the URL.
export const Route = createFileRoute('/_authenticated/admin/audit')({
  validateSearch: auditSearchSchema,
  beforeLoad: ({ context }) => {
    if (!canReadAudit(context.me)) throw notFound()
  },
  component: AuditRoute,
  notFoundComponent: NotFoundContent,
})

function AuditRoute() {
  const { me } = Route.useRouteContext()
  // Names for the department filter before the audit log answers (never a bare code).
  const knownDepartments = useMemo(
    () => me.departments.map(({ code, name }) => ({ code, name })),
    [me.departments],
  )
  const search = Route.useSearch()
  const navigate = Route.useNavigate()
  const onSearchChange = useCallback(
    (next: AuditSearch, options?: { replace?: boolean }) =>
      void navigate({ search: next, replace: options?.replace }),
    [navigate],
  )
  return (
    <AuditPage
      search={search}
      onSearchChange={onSearchChange}
      knownDepartments={knownDepartments}
    />
  )
}
