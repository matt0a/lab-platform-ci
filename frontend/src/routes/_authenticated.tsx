import { createFileRoute } from '@tanstack/react-router'

import { requireSession } from '@/features/auth/requireSession'
import { NotFoundPage } from '@/features/shell/NotFoundPage'
import { SignedInLayout } from '@/features/shell/SignedInLayout'
import { StandalonePageLoading } from '@/features/shell/StandalonePageLoading'

// Every signed-in page sits under this pathless layout: the auth guard runs in
// beforeLoad and child routes receive `me` in their context.
export const Route = createFileRoute('/_authenticated')({
  beforeLoad: requireSession,
  component: SignedInLayout,
  // Show the banner and frame at once while /me loads (no blank screen), and
  // keep it up briefly so it does not flicker. Only a first load of this layout
  // is pending; navigation inside the shell keeps the shell on screen.
  pendingComponent: StandalonePageLoading,
  pendingMs: 0,
  pendingMinMs: 200,
  // Outside the shell (only reached if the shell itself cannot render), so with the banner.
  notFoundComponent: NotFoundPage,
})
