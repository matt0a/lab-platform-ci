import type { QueryClient } from '@tanstack/react-query'
import { createFileRoute, notFound, Outlet } from '@tanstack/react-router'

import { departmentListQueryOptions } from '@/api/entry'
import { canInDepartment } from '@/features/auth/access'
import { departmentsWithoutQc } from '@/features/shell/departmentsWithoutQc'
import { NotFoundContent } from '@/features/shell/NotFoundContent'

/**
 * Whether the departments list (`GET /departments`, the query the navigation reads in
 * SignedInLayout) says this department has no QC configured, by the navigation's own rule
 * (`departmentsWithoutQc`). The list is read first if nothing is kept yet; a kept list is used as
 * it is, stale or not, but only while its last read succeeded: after a failed refresh, or while it
 * cannot be read at all, it says nothing (false) and QC_READ alone decides, as in the navigation.
 */
async function qcNotConfigured(queryClient: QueryClient, code: string): Promise<boolean> {
  const options = departmentListQueryOptions()
  try {
    await queryClient.ensureQueryData(options)
  } catch {
    // Unreadable: the state below is an error, and the rule says nothing.
  }
  return departmentsWithoutQc(queryClient.getQueryState(options.queryKey)).has(code)
}

// The QC pages (plan S2.9a) exist for users with QC_READ in this department
// (its own permissions in /me): department members and the Director. Without
// it the address gives the same "Page not found" as an unknown one, before
// anything is asked of the API. The backend refuses those reads too. A
// department with no QC configured (Microbiology, S3.6a) has no QC link in the
// navigation, and its QC addresses give "Page not found" too (M1.7, C7), from
// the same departments list and the same rule, before any QC read.
export const Route = createFileRoute('/_authenticated/d/$dept/qc')({
  beforeLoad: async ({ context, params }) => {
    if (!canInDepartment(context.me, params.dept, 'QC_READ')) throw notFound()
    if (await qcNotConfigured(context.queryClient, params.dept)) throw notFound()
  },
  component: Outlet,
  notFoundComponent: NotFoundContent,
})
