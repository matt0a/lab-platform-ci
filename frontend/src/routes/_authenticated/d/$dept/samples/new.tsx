import { createFileRoute, notFound } from '@tanstack/react-router'

import { canInDepartment } from '@/features/auth/access'
import { SampleRegistrationPage } from '@/features/samples/SampleRegistrationPage'
import { NotFoundContent } from '@/features/shell/NotFoundContent'

// Without SAMPLE_REGISTER in the department the page does not exist for the
// user (same "Page not found" as an unknown address); the backend refuses it too.
export const Route = createFileRoute('/_authenticated/d/$dept/samples/new')({
  beforeLoad: ({ context, params }) => {
    if (!canInDepartment(context.me, params.dept, 'SAMPLE_REGISTER')) throw notFound()
  },
  component: RegisterSampleRoute,
  notFoundComponent: NotFoundContent,
})

function RegisterSampleRoute() {
  const { department, me } = Route.useRouteContext()
  return <SampleRegistrationPage key={department.code} department={department} me={me} />
}
