import { useCallback } from 'react'
import { createFileRoute, redirect } from '@tanstack/react-router'

import { AmrDashboardPage } from '@/features/amr/AmrDashboardPage'
import {
  AMR_DEPARTMENT,
  DEFAULT_RESISTANCE,
  DEFAULT_SPECIMEN,
  departmentDashboardSearch,
  resistanceFromUrl,
  specimenFromUrl,
  type ResistanceValue,
  type SpecimenValue,
} from '@/features/amr/amrSearch'
import { canInDepartment } from '@/features/auth/access'
import { DashboardPage } from '@/features/dashboard/DashboardPage'
import { timeRangeOf, toDashboardSearch } from '@/features/dashboard/dashboardSearch'
import type { TimeRangeSearch } from '@/lib/timeRange'

// The department dashboard (plan S2.8a); the time range lives in the URL
// (?range=7d, or ?range=custom&from=&to=; 30 days when absent). Without
// DASHBOARD_READ in this department the address leads to its results, as the
// landing page does, before anything is asked of the API (S2.8a review).
// Microbiology's is the AMR dashboard (S3b.9b), with the facility in the URL
// too (?facility=GPH; every facility when absent), and its resistance charts'
// tab (?resistance=cre or mrsa; ESBL when absent, S3b.9c) and its organisms
// chart's specimen tab (?specimen=blood or urine; all specimens when absent,
// S3b.15); other departments ignore them.
export const Route = createFileRoute('/_authenticated/d/$dept/')({
  validateSearch: departmentDashboardSearch,
  beforeLoad: ({ context, params }) => {
    if (!canInDepartment(context.me, params.dept, 'DASHBOARD_READ')) {
      throw redirect({ to: '/d/$dept/results', params, replace: true })
    }
  },
  component: DashboardRoute,
})

function DashboardRoute() {
  const { department, me } = Route.useRouteContext()
  const search = Route.useSearch()
  const navigate = Route.useNavigate()
  const onSearchChange = useCallback(
    (next: TimeRangeSearch) => void navigate({ search: toDashboardSearch(next) }),
    [navigate],
  )
  // The AMR dashboard keeps the facility when the range changes, and the range when the facility does.
  const onAmrRangeChange = useCallback(
    (next: TimeRangeSearch) =>
      void navigate({ search: (prev) => ({ ...prev, ...toDashboardSearch(next) }) }),
    [navigate],
  )
  const onFacilityChange = useCallback(
    (facility: string | null, { replace }: { replace: boolean }) =>
      void navigate({
        search: (prev) => ({ ...prev, facility: facility ?? undefined }),
        replace,
      }),
    [navigate],
  )
  // The resistance tab replaces the history entry: switching tabs is not a new page (S3b.9c).
  const onResistanceChange = useCallback(
    (resistance: ResistanceValue) =>
      void navigate({
        search: (prev) => ({
          ...prev,
          resistance: resistanceFromUrl(resistance),
        }),
        replace: true,
      }),
    [navigate],
  )
  // The organisms chart's specimen tab replaces the history entry too (S3b.15).
  const onSpecimenChange = useCallback(
    (specimen: SpecimenValue) =>
      void navigate({
        search: (prev) => ({ ...prev, specimen: specimenFromUrl(specimen) }),
        replace: true,
      }),
    [navigate],
  )
  if (department.code === AMR_DEPARTMENT) {
    return (
      <AmrDashboardPage
        key={department.code}
        department={department}
        me={me}
        search={timeRangeOf(search)}
        facility={search.facility ?? null}
        resistance={search.resistance ?? DEFAULT_RESISTANCE}
        onSearchChange={onAmrRangeChange}
        onFacilityChange={onFacilityChange}
        onResistanceChange={onResistanceChange}
        specimen={specimenFromUrl(search.specimen) ?? DEFAULT_SPECIMEN}
        onSpecimenChange={onSpecimenChange}
      />
    )
  }
  return (
    <DashboardPage
      key={department.code}
      department={department}
      me={me}
      search={timeRangeOf(search)}
      onSearchChange={onSearchChange}
    />
  )
}
