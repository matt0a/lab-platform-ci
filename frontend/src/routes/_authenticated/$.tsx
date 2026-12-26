import { createFileRoute } from '@tanstack/react-router'

import { NotFoundContent } from '@/features/shell/NotFoundContent'

// Unknown addresses for a signed-in user: "Page not found" inside the shell, so
// the navigation and "Sign out" stay. Signed-out visitors meet the auth guard first.
export const Route = createFileRoute('/_authenticated/$')({
  component: NotFoundContent,
})
