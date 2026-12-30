import { createRootRouteWithContext, Outlet } from '@tanstack/react-router'

import { SessionWatcher } from '@/features/auth/SessionWatcher'
import { NotFoundPage } from '@/features/shell/NotFoundPage'
import { RouteFocus } from '@/features/shell/RouteFocus'
import { StandalonePageError } from '@/features/shell/StandalonePageError'
import type { RouterContext } from '@/router'

export const Route = createRootRouteWithContext<RouterContext>()({
  component: Root,
  notFoundComponent: NotFoundPage,
  errorComponent: StandalonePageError,
})

function Root() {
  return (
    <>
      <SessionWatcher />
      <RouteFocus />
      <Outlet />
    </>
  )
}
