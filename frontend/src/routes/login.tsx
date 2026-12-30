import { createFileRoute, redirect, useRouter } from '@tanstack/react-router'

import { sessionStore } from '@/api/session'
import { LoginPage } from '@/features/auth/LoginPage'
import { loginSearchSchema } from '@/features/auth/loginSearch'
import { safeRedirect } from '@/features/auth/safeRedirect'

export const Route = createFileRoute('/login')({
  validateSearch: loginSearchSchema,
  // Already signed in: go where the user was heading, or home.
  beforeLoad: ({ search }) => {
    if (sessionStore.hasSession()) {
      throw redirect({ href: safeRedirect(search.redirect) ?? '/', replace: true })
    }
  },
  component: LoginRoute,
})

function LoginRoute() {
  const search = Route.useSearch()
  const router = useRouter()
  return (
    <LoginPage
      sessionEnded={search.reason === 'session-ended'}
      onSignedIn={() =>
        router.navigate({ href: safeRedirect(search.redirect) ?? '/', replace: true })
      }
    />
  )
}
