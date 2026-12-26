import { createFileRoute, redirect } from '@tanstack/react-router'

import { homePathFor, seesDepartmentsIndex } from '@/features/auth/access'
import { DepartmentsPage } from '@/features/departments/DepartmentsPage'

// The index is for Director, Admin and anyone with several departments. A
// single-department user goes straight to their department's results.
export const Route = createFileRoute('/_authenticated/departments')({
  beforeLoad: ({ context }) => {
    if (seesDepartmentsIndex(context.me)) return
    const home = homePathFor(context.me)
    if (home) throw redirect({ href: home, replace: true })
  },
  component: DepartmentsRoute,
})

function DepartmentsRoute() {
  const { me } = Route.useRouteContext()
  return <DepartmentsPage me={me} />
}
