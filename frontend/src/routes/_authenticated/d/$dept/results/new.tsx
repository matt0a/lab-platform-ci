import { useCallback } from 'react'
import { createFileRoute, notFound } from '@tanstack/react-router'
import { z } from 'zod'

import { canInDepartment } from '@/features/auth/access'
import { ResultEntryPage } from '@/features/results/ResultEntryPage'
import { NotFoundContent } from '@/features/shell/NotFoundContent'

/** `?test=glucose`: the chosen test. A malformed value is dropped, never an error page. */
const searchSchema = z.object({
  test: z
    .string()
    .regex(/^[a-z][a-z0-9_-]{0,63}$/)
    .optional()
    .catch(undefined),
})

// Without RESULT_ENTER in this department (its own permissions in /me) the
// page does not exist for the user: the same "Page not found" as an unknown
// address. The backend refuses it too.
export const Route = createFileRoute('/_authenticated/d/$dept/results/new')({
  validateSearch: searchSchema,
  beforeLoad: ({ context, params }) => {
    if (!canInDepartment(context.me, params.dept, 'RESULT_ENTER')) throw notFound()
  },
  component: EnterResultRoute,
  notFoundComponent: NotFoundContent,
})

function EnterResultRoute() {
  const { department, me } = Route.useRouteContext()
  const { test } = Route.useSearch()
  const navigate = Route.useNavigate()
  const onTestChange = useCallback(
    (next: string | undefined) =>
      void navigate({ search: next ? { test: next } : {}, replace: true }),
    [navigate],
  )
  return (
    <ResultEntryPage
      key={department.code}
      department={department}
      me={me}
      test={test}
      onTestChange={onTestChange}
    />
  )
}
