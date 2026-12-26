import { createFileRoute, notFound } from '@tanstack/react-router'
import { z } from 'zod'

import { canInDepartment } from '@/features/auth/access'
import { QcRunEntryPage } from '@/features/qc/QcRunEntryPage'
import { TEST_CODE } from '@/features/results/resultsSearch'
import { NotFoundContent } from '@/features/shell/NotFoundContent'

/** `?test=glucose` starts the form on that test; anything else is dropped. */
const searchSchema = z
  .object({ test: z.string().regex(TEST_CODE).optional().catch(undefined) })
  .catch({})

// Entering a QC run (plan S2.9b) needs QC_ENTER in the department (its own
// permissions in /me): data entry and lab heads, not the Director or the
// Admin. Without it the address gives "Page not found", as an unknown one
// does; the backend refuses the save too.
export const Route = createFileRoute('/_authenticated/d/$dept/qc/new')({
  validateSearch: searchSchema,
  beforeLoad: ({ context, params }) => {
    if (!canInDepartment(context.me, params.dept, 'QC_ENTER')) throw notFound()
  },
  component: EnterQcRunRoute,
  notFoundComponent: NotFoundContent,
})

function EnterQcRunRoute() {
  const { department, me } = Route.useRouteContext()
  const { test } = Route.useSearch()
  return <QcRunEntryPage key={department.code} department={department} me={me} initialTest={test} />
}
