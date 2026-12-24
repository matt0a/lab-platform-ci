import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { createSessionStore, SESSION_STORAGE_KEY, type SessionStorageLike } from './session'

const T0 = Date.parse('2026-11-17T12:00:00Z')
const iso = (ms: number) => new Date(ms).toISOString()
const HOUR = 3_600_000

function memoryStorage(): SessionStorageLike & { data: Map<string, string> } {
  const data = new Map<string, string>()
  return {
    data,
    getItem: (key) => data.get(key) ?? null,
    setItem: (key, value) => void data.set(key, value),
    removeItem: (key) => void data.delete(key),
  }
}

describe('session store', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.setSystemTime(T0)
    window.sessionStorage.clear()
    window.localStorage.clear()
  })

  afterEach(() => {
    vi.useRealTimers()
    vi.restoreAllMocks()
  })

  it('has no session until one starts', () => {
    const store = createSessionStore({ storage: memoryStorage() })
    expect(store.getAccessToken()).toBeNull()
    expect(store.hasSession()).toBe(false)
  })

  it('keeps the token in memory and sessionStorage, never localStorage', () => {
    const localSet = vi.spyOn(Storage.prototype, 'setItem')
    const store = createSessionStore()
    store.start({ accessToken: 'token-a', expiresAt: iso(T0 + 8 * HOUR) })

    expect(store.getAccessToken()).toBe('token-a')
    expect(JSON.parse(window.sessionStorage.getItem(SESSION_STORAGE_KEY)!)).toEqual({
      accessToken: 'token-a',
      expiresAt: T0 + 8 * HOUR,
    })
    expect(window.localStorage.length).toBe(0)
    // Every write went to sessionStorage.
    for (const call of localSet.mock.instances) expect(call).toBe(window.sessionStorage)
  })

  it('restores a live session after a reload of the tab', () => {
    const storage = memoryStorage()
    createSessionStore({ storage }).start({
      accessToken: 'token-a',
      expiresAt: iso(T0 + HOUR),
    })
    const reloaded = createSessionStore({ storage })
    expect(reloaded.getAccessToken()).toBe('token-a')
  })

  it('drops a stored session that expired while the tab was closed, and says why once', () => {
    const storage = memoryStorage()
    storage.setItem(SESSION_STORAGE_KEY, JSON.stringify({ accessToken: 'old', expiresAt: T0 - 1 }))
    const store = createSessionStore({ storage })
    expect(store.getAccessToken()).toBeNull()
    expect(storage.data.has(SESSION_STORAGE_KEY)).toBe(false)
    expect(store.takeEndReason()).toBe('expired')
    expect(store.takeEndReason()).toBeNull()
  })

  it.each([
    ['not JSON', '{nope'],
    ['missing token', JSON.stringify({ expiresAt: T0 + HOUR })],
    ['empty token', JSON.stringify({ accessToken: '', expiresAt: T0 + HOUR })],
    ['text expiry', JSON.stringify({ accessToken: 'x', expiresAt: 'later' })],
  ])('ignores and removes a malformed stored entry (%s)', (_label, raw) => {
    const storage = memoryStorage()
    storage.setItem(SESSION_STORAGE_KEY, raw)
    const store = createSessionStore({ storage })
    expect(store.getAccessToken()).toBeNull()
    expect(storage.data.has(SESSION_STORAGE_KEY)).toBe(false)
  })

  it('ends the session when expiresAt passes (timer), and tells listeners', () => {
    const storage = memoryStorage()
    const store = createSessionStore({ storage })
    const listener = vi.fn()
    store.onEnd(listener)
    store.start({ accessToken: 'token-a', expiresAt: iso(T0 + 8 * HOUR) })

    vi.advanceTimersByTime(8 * HOUR - 1)
    expect(store.getAccessToken()).toBe('token-a')
    expect(listener).not.toHaveBeenCalled()

    vi.advanceTimersByTime(1)
    expect(listener).toHaveBeenCalledExactlyOnceWith('expired')
    expect(store.getAccessToken()).toBeNull()
    expect(storage.data.has(SESSION_STORAGE_KEY)).toBe(false)
  })

  it('treats a token as gone the moment it expires, even before the timer runs', () => {
    const store = createSessionStore({ storage: memoryStorage() })
    const listener = vi.fn()
    store.onEnd(listener)
    store.start({ accessToken: 'token-a', expiresAt: iso(T0 + HOUR) })
    // Move the clock without running timers (e.g. a sleeping laptop).
    vi.setSystemTime(T0 + HOUR)
    expect(store.getAccessToken()).toBeNull()
    expect(listener).toHaveBeenCalledExactlyOnceWith('expired')
  })

  it('re-arms long timers in steps instead of firing early', () => {
    const store = createSessionStore({ storage: memoryStorage() })
    const listener = vi.fn()
    store.onEnd(listener)
    const thirtyDays = 30 * 24 * HOUR
    store.start({ accessToken: 'token-a', expiresAt: iso(T0 + thirtyDays) })
    vi.advanceTimersByTime(2_147_483_647)
    expect(listener).not.toHaveBeenCalled()
    vi.advanceTimersByTime(thirtyDays)
    expect(listener).toHaveBeenCalledExactlyOnceWith('expired')
  })

  it.each(['signed-out', 'unauthorized'] as const)(
    'clears memory, storage and the timer on end(%s)',
    (reason) => {
      const storage = memoryStorage()
      const store = createSessionStore({ storage })
      const listener = vi.fn()
      store.onEnd(listener)
      store.start({ accessToken: 'token-a', expiresAt: iso(T0 + HOUR) })

      store.end(reason)
      expect(store.getAccessToken()).toBeNull()
      expect(storage.data.size).toBe(0)
      expect(listener).toHaveBeenCalledExactlyOnceWith(reason)
      expect(store.takeEndReason()).toBe(reason)

      vi.advanceTimersByTime(2 * HOUR)
      expect(listener).toHaveBeenCalledTimes(1)
    },
  )

  it('does not notify when there was no session to end', () => {
    const store = createSessionStore({ storage: memoryStorage() })
    const listener = vi.fn()
    store.onEnd(listener)
    store.end('unauthorized')
    expect(listener).not.toHaveBeenCalled()
    expect(store.takeEndReason()).toBeNull()
  })

  it('stops notifying after unsubscribe', () => {
    const store = createSessionStore({ storage: memoryStorage() })
    const listener = vi.fn()
    const unsubscribe = store.onEnd(listener)
    unsubscribe()
    store.start({ accessToken: 'token-a', expiresAt: iso(T0 + HOUR) })
    store.end('signed-out')
    expect(listener).not.toHaveBeenCalled()
  })

  it.each([
    ['an expiry in the past', 'token-a', iso(T0 - 1)],
    ['an expiry that is now', 'token-a', iso(T0)],
    ['an unreadable expiry', 'token-a', 'tomorrow'],
    ['an empty token', '', iso(T0 + HOUR)],
  ])('refuses to start with %s', (_label, accessToken, expiresAt) => {
    const store = createSessionStore({ storage: memoryStorage() })
    expect(() => store.start({ accessToken, expiresAt })).toThrow()
    expect(store.getAccessToken()).toBeNull()
  })

  it('a new sign-in clears the reason the previous session ended', () => {
    const store = createSessionStore({ storage: memoryStorage() })
    store.start({ accessToken: 'token-a', expiresAt: iso(T0 + HOUR) })
    store.end('unauthorized')
    store.start({ accessToken: 'token-b', expiresAt: iso(T0 + HOUR) })
    expect(store.takeEndReason()).toBeNull()
  })

  it('works in memory when storage is blocked', () => {
    const blocked: SessionStorageLike = {
      getItem: () => {
        throw new Error('blocked')
      },
      setItem: () => {
        throw new Error('blocked')
      },
      removeItem: () => {
        throw new Error('blocked')
      },
    }
    const store = createSessionStore({ storage: blocked })
    store.start({ accessToken: 'token-a', expiresAt: iso(T0 + HOUR) })
    expect(store.getAccessToken()).toBe('token-a')
    store.end('signed-out')
    expect(store.getAccessToken()).toBeNull()
  })

  it('never logs the token', () => {
    const spies = (['log', 'info', 'warn', 'error', 'debug'] as const).map((method) =>
      vi.spyOn(console, method),
    )
    const store = createSessionStore({ storage: memoryStorage() })
    store.start({ accessToken: 'secret-token-value', expiresAt: iso(T0 + HOUR) })
    store.getAccessToken()
    vi.advanceTimersByTime(HOUR)
    for (const spy of spies) expect(spy).not.toHaveBeenCalled()
  })
})
