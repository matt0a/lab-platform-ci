import { createFileRoute, redirect } from '@tanstack/react-router'

import { homePathFor } from '@/features/auth/access'
import { NoDepartmentsPage } from '@/features/shell/NoDepartmentsPage'

// Plan §2.9, stage 2: Director and Admin → /hub (S2.10b); department users →
// their department's dashboard (S2.8a); other multi-department users → /departments.
export const Route = createFileRoute('/_authenticated/')({
  beforeLoad: ({ context }) => {
    const home = homePathFor(context.me)
    if (home) throw redirect({ href: home, replace: true })
  },
  component: NoDepartmentsPage,
})
