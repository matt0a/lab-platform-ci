import createClient, { type Middleware } from 'openapi-fetch'

import { NetworkError } from './problem'
import type { paths } from './schema'
import { sessionStore, type SessionStore } from './session'

/** The one call that must never carry a token or end a session on 401. */
export const LOGIN_PATH = '/api/v1/auth/login'

/**
 * Adds `Authorization: Bearer <token>` from the session store to every call
 * except login. A 401 on any other call ends the session (reason
 * `unauthorized`); the SessionWatcher then sends the user to the sign-in page
 * with "Your session has ended. Sign in again." A late 401 for an older token
 * never ends a newer session. A request that gets no answer at all fails
 * with a NetworkError ("The server could not be reached").
 */
export function createAuthMiddleware(store: SessionStore): Middleware {
  return {
    onRequest({ request, schemaPath }) {
      if (schemaPath === LOGIN_PATH) {
        request.headers.delete('Authorization')
        return request
      }
      const token = store.getAccessToken()
      if (token) request.headers.set('Authorization', `Bearer ${token}`)
      else request.headers.delete('Authorization')
      return request
    },
    onError({ error }) {
      // A cancelled request (navigation, unmount) stays an AbortError.
      if (error instanceof DOMException && error.name === 'AbortError') return undefined
      // fetch rejects with a TypeError when no answer arrives at all.
      if (error instanceof TypeError) return new NetworkError()
      return undefined
    },
    onResponse({ request, response, schemaPath }) {
      if (response.status !== 401 || schemaPath === LOGIN_PATH) return undefined
      const sent = request.headers.get('Authorization')
      const token = store.getAccessToken()
      if (token && sent === `Bearer ${token}`) store.end('unauthorized')
      return undefined
    },
  }
}

/**
 * The spec's paths already start with `/api/v1`, so the client talks to the
 * page's own origin: every request goes to `/api/...`, which Vite (dev and
 * preview) proxies to the backend. Absolute URL so it also works under jsdom.
 */
function apiBaseUrl(): string {
  return typeof window !== 'undefined' ? window.location.origin : 'http://localhost'
}

export function createApiClient(store: SessionStore = sessionStore) {
  const client = createClient<paths>({
    baseUrl: apiBaseUrl(),
    // Resolve fetch per call so tests can stub globalThis.fetch.
    fetch: (request) => globalThis.fetch(request),
  })
  client.use(createAuthMiddleware(store))
  return client
}

/** The app's typed API client (generated types from `src/api/schema.d.ts`). */
export const api = createApiClient()
