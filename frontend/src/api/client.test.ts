import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { jsonResponse, problem, sentRequests, stubFetch } from '@/test/fakeApi'
import { ME_FIXTURES } from '@/test/meFixtures'

import { createApiClient } from './client'
import { NetworkError } from './problem'
import { createSessionStore, type SessionStore } from './session'

const inEightHours = () => new Date(Date.now() + 8 * 3_600_000).toISOString()

describe('API client auth middleware', () => {
  let store: SessionStore

  beforeEach(() => {
    store = createSessionStore({ storage: null })
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('adds the bearer token from the session store', async () => {
    const fetch = stubFetch(() => jsonResponse(200, ME_FIXTURES['haemchem.entry']))
    store.start({ accessToken: 'token-a', expiresAt: inEightHours() })

    const { data } = await createApiClient(store).GET('/api/v1/me')

    expect(data?.username).toBe('haemchem.entry')
    const [request] = sentRequests(fetch)
    expect(new URL(request!.url).pathname).toBe('/api/v1/me')
    expect(request!.headers.get('Authorization')).toBe('Bearer token-a')
  })

  it('sends no Authorization header without a session, or after it ends', async () => {
    const fetch = stubFetch(() => jsonResponse(401, problem(401, 'Unauthorized')))
    const client = createApiClient(store)

    await client.GET('/api/v1/me')
    store.start({ accessToken: 'token-a', expiresAt: inEightHours() })
    store.end('signed-out')
    await client.GET('/api/v1/me')

    for (const request of sentRequests(fetch)) {
      expect(request.headers.has('Authorization')).toBe(false)
    }
  })

  it('never sends the token with the login call', async () => {
    const fetch = stubFetch(() =>
      jsonResponse(200, {
        accessToken: 'token-b',
        expiresAt: inEightHours(),
        user: { username: 'director', displayName: 'Director' },
      }),
    )
    store.start({ accessToken: 'token-a', expiresAt: inEightHours() })

    await createApiClient(store).POST('/api/v1/auth/login', {
      body: { username: 'director', password: 'fake-test-password' },
    })

    expect(sentRequests(fetch)[0]!.headers.has('Authorization')).toBe(false)
  })

  it('ends the session on a 401 from any call except login', async () => {
    stubFetch(() => jsonResponse(401, problem(401, 'Unauthorized')))
    const listener = vi.fn()
    store.onEnd(listener)
    store.start({ accessToken: 'token-a', expiresAt: inEightHours() })

    const { error, response } = await createApiClient(store).GET('/api/v1/me')

    expect(response.status).toBe(401)
    expect(error).toMatchObject({ status: 401 })
    expect(store.getAccessToken()).toBeNull()
    expect(listener).toHaveBeenCalledExactlyOnceWith('unauthorized')
  })

  it('keeps the session when login itself answers 401', async () => {
    stubFetch(() => jsonResponse(401, problem(401, 'Sign-in failed')))
    store.start({ accessToken: 'token-a', expiresAt: inEightHours() })

    await createApiClient(store).POST('/api/v1/auth/login', {
      body: { username: 'director', password: 'wrong-fake-password' },
    })

    expect(store.getAccessToken()).toBe('token-a')
  })

  it('a late 401 for an older token does not end a newer session', async () => {
    let answer!: (response: Response) => void
    stubFetch(
      () =>
        new Promise<Response>((resolve) => {
          answer = resolve
        }),
    )
    store.start({ accessToken: 'token-old', expiresAt: inEightHours() })
    const pending = createApiClient(store).GET('/api/v1/me')
    await vi.waitFor(() => expect(answer).toBeTypeOf('function'))

    store.end('signed-out')
    store.start({ accessToken: 'token-new', expiresAt: inEightHours() })
    answer(jsonResponse(401, problem(401, 'Unauthorized')))
    await pending

    expect(store.getAccessToken()).toBe('token-new')
  })

  it('turns a failed fetch into a NetworkError', async () => {
    stubFetch(() => Promise.reject(new TypeError('Failed to fetch')))
    await expect(createApiClient(store).GET('/api/v1/me')).rejects.toBeInstanceOf(NetworkError)
  })

  it('keeps a cancelled request as an AbortError', async () => {
    stubFetch(() => Promise.reject(new DOMException('The operation was aborted.', 'AbortError')))
    await expect(createApiClient(store).GET('/api/v1/me')).rejects.toMatchObject({
      name: 'AbortError',
    })
  })

  it('passes any other fetch failure through unchanged', async () => {
    const odd = new RangeError('odd')
    stubFetch(() => Promise.reject(odd))
    await expect(createApiClient(store).GET('/api/v1/me')).rejects.toBe(odd)
  })

  it('does not end the session on other errors', async () => {
    stubFetch(() => jsonResponse(503, problem(503, 'Unavailable'), { 'Retry-After': '5' }))
    store.start({ accessToken: 'token-a', expiresAt: inEightHours() })

    await createApiClient(store).GET('/api/v1/me')

    expect(store.getAccessToken()).toBe('token-a')
  })

  it('never logs the token', async () => {
    const spies = (['log', 'info', 'warn', 'error', 'debug'] as const).map((method) =>
      vi.spyOn(console, method),
    )
    stubFetch(() => jsonResponse(401, problem(401, 'Unauthorized')))
    store.start({ accessToken: 'secret-token-value', expiresAt: inEightHours() })
    await createApiClient(store).GET('/api/v1/me')
    for (const spy of spies) expect(spy).not.toHaveBeenCalled()
  })
})
