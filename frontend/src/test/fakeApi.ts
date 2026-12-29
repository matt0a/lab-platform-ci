import { cleanup } from '@testing-library/react'
import { vi } from 'vitest'

import type { Me } from '@/api/auth'
import { sessionStore } from '@/api/session'

/** A JSON (or Problem Details) response. */
export function jsonResponse(status: number, body: unknown, headers: Record<string, string> = {}) {
  const contentType = status >= 400 ? 'application/problem+json' : 'application/json'
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': contentType, ...headers },
  })
}

/** A heartbeat's answer (M1.5c): 204 with no body, or the fake's Problem Details. */
export function heartbeatResponse(fake: { status: number; body: unknown }) {
  return fake.status === 204
    ? new Response(null, { status: 204 })
    : jsonResponse(fake.status, fake.body)
}

export function problem(status: number, title: string, extra: Record<string, unknown> = {}) {
  return { status, title, ...extra }
}

type Handler = (request: Request) => Response | Promise<Response>

/**
 * Replace `fetch` with a handler; returns the mock so tests can inspect the
 * Requests the client sent. Restore with `vi.unstubAllGlobals()`.
 */
export function stubFetch(handler: Handler) {
  const mock = vi.fn(async (input: RequestInfo | URL) => {
    const request = input instanceof Request ? input : new Request(input)
    return handler(request)
  })
  vi.stubGlobal('fetch', mock)
  return mock
}

/** The Requests sent so far, in order. */
export function sentRequests(mock: ReturnType<typeof stubFetch>): Request[] {
  return mock.mock.calls.map(([input]) => input as Request)
}

/** A backend with a working `/me` for `me` and a login that answers `login`. */
export function stubBackend(options: { me?: Me | Handler; login?: Handler } = {}) {
  return stubFetch((request) => {
    const path = new URL(request.url).pathname
    if (path === '/api/v1/me') {
      if (typeof options.me === 'function') return options.me(request)
      if (!options.me || !request.headers.get('Authorization')) {
        return jsonResponse(401, problem(401, 'Unauthorized'))
      }
      return jsonResponse(200, options.me)
    }
    if (path === '/api/v1/auth/login' && options.login) return options.login(request)
    return jsonResponse(404, problem(404, 'Not Found'))
  })
}

export function hoursFromNow(hours: number): string {
  return new Date(Date.now() + hours * 3_600_000).toISOString()
}

/** Start a session on the app's store, as a successful sign-in would. */
export function signIn(token = 'test-token-not-a-real-jwt', expiresAt = hoursFromNow(8)) {
  sessionStore.start({ accessToken: token, expiresAt })
}

/** Reset the app's session store and storage between tests. */
export function resetSession() {
  // Unmount first, so no SessionWatcher from this test reacts to the reset.
  cleanup()
  sessionStore.end('signed-out')
  sessionStore.takeEndReason()
  window.sessionStorage.clear()
  window.localStorage.clear()
}
