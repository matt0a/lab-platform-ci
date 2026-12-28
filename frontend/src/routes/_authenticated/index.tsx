import { createFileRoute, redirect } from '@tanstack/react-router'

import { homePathFor } from '@/features/auth/access'
import { NoDepartmentsPage } from '@/features/shell/NoDepartmentsPage'

// Plan §2.9, stage 2: Director and Admin → /hub (S2.10b); department users →
// their department's dashboard (S2.8a); other multi-department users → /departments;
// an account with no department that reads the audit log (Quality assurance,
// main-application plan M3.4b) → /admin/audit; any other account with no
// department sees the "no departments" page.
export const Route = createFileRoute('/_authenticated/')({
  beforeLoad: ({ context }) => {
    const home = homePathFor(context.me)
    if (home) throw redirect({ href: home, replace: true })
  },
  component: NoDepartmentsPage,
})
