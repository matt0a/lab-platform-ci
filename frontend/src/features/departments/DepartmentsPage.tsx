import { Link } from '@tanstack/react-router'

import type { Me } from '@/api/auth'
import { EmptyState } from '@/components/layout/EmptyState'
import { PageHeader } from '@/components/layout/PageHeader'
import { canInDepartment } from '@/features/auth/access'

/**
 * `/departments`: a plain index of the departments the user can access, each
 * linking to its dashboard (with DASHBOARD_READ there) and its results (with
 * RESULT_READ there: a Viewer, main-application plan M3.4, reads dashboards
 * only) (stage 1 landing page for Director and Admin; kept as a plain index
 * once they land on the hub, S2.10b).
 */
const link = 'text-primary underline underline-offset-2 hover:no-underline'

export function DepartmentsPage({ me }: { me: Me }) {
  return (
    <>
      <title>Departments – NPHRL Lab Data Platform</title>
      <PageHeader
        title="Departments"
        description="Departments you can access. Choose one to see its dashboard."
      />
      {me.departments.length === 0 ? (
        <EmptyState
          title="Your account has no departments"
          description="Ask an administrator to give your account access to a department."
        />
      ) : (
        <ul className="m-0 flex max-w-(--form-max-width) list-none flex-col border-t border-border p-0">
          {me.departments.map((department) => {
            const dashboard = canInDepartment(me, department.code, 'DASHBOARD_READ')
            const results = canInDepartment(me, department.code, 'RESULT_READ')
            const dashboardLink = (
              <Link
                to="/d/$dept"
                params={{ dept: department.code }}
                className={link}
                aria-label={`Dashboard, ${department.name}`}
              >
                Dashboard
              </Link>
            )
            const resultsLink = (label: string) => (
              <Link
                to="/d/$dept/results"
                params={{ dept: department.code }}
                className={link}
                aria-label={`Results, ${department.name}`}
              >
                {label}
              </Link>
            )
            return (
              <li key={department.code} className="border-b border-border py-3">
                <h2 className="text-base font-semibold text-text">{department.name}</h2>
                {/* One sentence per row (S2.8a UI review): each link only with its permission there. */}
                <p className="mt-1 text-sm text-text">
                  {dashboard && results ? (
                    <>
                      {dashboardLink} and {resultsLink('results')} for {department.name}.
                    </>
                  ) : dashboard ? (
                    <>
                      {dashboardLink} for {department.name}.
                    </>
                  ) : results ? (
                    <>
                      {resultsLink('Results')} for {department.name}.
                    </>
                  ) : (
                    <>No dashboard or results of {department.name} are open to your account.</>
                  )}
                </p>
              </li>
            )
          })}
        </ul>
      )}
    </>
  )
}
