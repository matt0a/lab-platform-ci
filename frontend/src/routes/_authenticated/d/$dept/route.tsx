import { createFileRoute, notFound, Outlet } from '@tanstack/react-router'

import { findDepartment } from '@/features/auth/access'
import { SaveRefreshProvider } from '@/features/dashboard/SaveRefreshProvider'
import { NotFoundContent } from '@/features/shell/NotFoundContent'

// A department the user cannot access looks exactly like one that does not
// exist: "Page not found", inside the shell. The backend enforces the same.
export const Route = createFileRoute('/_authenticated/d/$dept')({
  beforeLoad: ({ context, params }) => {
    const department = findDepartment(context.me, params.dept)
    if (!department) throw notFound()
    return { department }
  },
  component: DepartmentLayout,
  notFoundComponent: NotFoundContent,
})

/**
 * The department's pages share one follower of the user's own saves (plan
 * S2.4b, S2.8b): a result saved on the entry page refreshes the dashboard's
 * figures once they include it, while the user stays in the department.
 */
function DepartmentLayout() {
  const { department } = Route.useRouteContext()
  return (
    <SaveRefreshProvider key={department.code} department={department.code}>
      <Outlet />
    </SaveRefreshProvider>
  )
}
