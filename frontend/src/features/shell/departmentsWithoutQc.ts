import type { QueryStatus } from '@tanstack/react-query'

import type { Department } from '@/api/entry'

/**
 * The departments list's query (`GET /departments`), as `useQuery` returns it or as
 * `QueryClient.getQueryState` reads it: undefined while nothing has asked for it.
 */
export interface DepartmentListState {
  status: QueryStatus
  data: Department[] | undefined
}

/**
 * The departments the list says have no QC configured (Microbiology, S3.6a), as the app trusts the
 * list now. One rule for the navigation's "Quality control" link (SignedInLayout) and the QC
 * addresses' guard (`d/$dept/qc/route.tsx`), so the two cannot disagree (M1-U3 review round 1).
 * Only a list whose last read succeeded is used, stale or not, also while a new read is on its way.
 * A failed refresh keeps the old data but puts the query in error: that kept data is not used, and
 * QC_READ alone decides until a read succeeds again (likewise while the first read is pending).
 */
export function departmentsWithoutQc(list: DepartmentListState | undefined): ReadonlySet<string> {
  if (list?.status !== 'success' || list.data === undefined) return new Set()
  return new Set(
    list.data.filter((department) => !department.qcConfigured).map((department) => department.code),
  )
}
