/**
 * The signed-in session: the access token and when it expires (plan §2.5).
 *
 * Kept in memory and mirrored to `sessionStorage`, so it survives a reload but
 * belongs to one browser tab and ends when the tab closes. Never `localStorage`.
 * The token is never logged, and nothing here writes it anywhere else.
 *
 * The session ends on sign-out, on a 401 from the API, and when `expiresAt`
 * passes (a timer, plus a check on every read). Listeners hear why it ended.
 */

/** Why a session ended. `signed-out` is the user's choice; the others are not. */
export type SessionEndReason = 'signed-out' | 'expired' | 'unauthorized'

export interface SessionStart {
  accessToken: string
  /** ISO-8601 instant from the login response. */
  expiresAt: string
}

type Listener = (reason: SessionEndReason) => void

interface StoredSession {
  accessToken: string
  /** Epoch milliseconds. */
  expiresAt: number
}

/** The subset of the Web Storage API the store needs (tests pass their own). */
export type SessionStorageLike = Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>

export interface SessionStoreOptions {
  /** Defaults to `window.sessionStorage` when available; memory only otherwise. */
  storage?: SessionStorageLike | null
  now?: () => number
}

export const SESSION_STORAGE_KEY = 'nphrl.session'

/** setTimeout fires immediately for delays above 2^31 - 1 ms; re-arm in steps. */
const MAX_TIMER_MS = 2_147_483_647

function defaultStorage(): SessionStorageLike | null {
  try {
    return typeof window !== 'undefined' ? window.sessionStorage : null
  } catch {
    // Storage can be blocked by browser settings: the session then lives in memory only.
    return null
  }
}

function parseStored(raw: string | null): StoredSession | null {
  if (!raw) return null
  try {
    const value: unknown = JSON.parse(raw)
    if (
      typeof value === 'object' &&
      value !== null &&
      'accessToken' in value &&
      'expiresAt' in value &&
      typeof value.accessToken === 'string' &&
      value.accessToken !== '' &&
      typeof value.expiresAt === 'number' &&
      Number.isFinite(value.expiresAt)
    ) {
      return { accessToken: value.accessToken, expiresAt: value.expiresAt }
    }
  } catch {
    // Unreadable entry: treated as no session (and removed by the caller).
  }
  return null
}

export function createSessionStore(options: SessionStoreOptions = {}) {
  const storage = options.storage === undefined ? defaultStorage() : options.storage
  const now = options.now ?? Date.now
  const listeners = new Set<Listener>()

  let loaded = false
  let current: StoredSession | null = null
  let timer: ReturnType<typeof setTimeout> | undefined
  let endReason: SessionEndReason | null = null

  function writeStorage(session: StoredSession | null) {
    if (!storage) return
    try {
      if (session) storage.setItem(SESSION_STORAGE_KEY, JSON.stringify(session))
      else storage.removeItem(SESSION_STORAGE_KEY)
    } catch {
      // Quota or privacy settings: the in-memory copy still works for this page.
    }
  }

  function readStorage(): string | null {
    try {
      return storage?.getItem(SESSION_STORAGE_KEY) ?? null
    } catch {
      return null
    }
  }

  function clearTimer() {
    if (timer !== undefined) clearTimeout(timer)
    timer = undefined
  }

  function armTimer() {
    clearTimer()
    if (!current) return
    const remaining = current.expiresAt - now()
    timer = setTimeout(
      () => {
        timer = undefined
        if (current && current.expiresAt <= now()) end('expired')
        else armTimer()
      },
      Math.max(0, Math.min(remaining, MAX_TIMER_MS)),
    )
  }

  /** Clear the session; tell listeners only when there was one to end. */
  function end(reason: SessionEndReason) {
    const hadSession = current !== null
    clearTimer()
    current = null
    writeStorage(null)
    if (!hadSession) return
    endReason = reason
    for (const listener of [...listeners]) listener(reason)
  }

  function ensureLoaded() {
    if (loaded) return
    loaded = true
    const raw = readStorage()
    const stored = parseStored(raw)
    if (!stored) {
      if (raw !== null) writeStorage(null)
      return
    }
    if (stored.expiresAt <= now()) {
      // Expired while the page was closed: nobody is listening yet, so just record why.
      writeStorage(null)
      endReason = 'expired'
      return
    }
    current = stored
    armTimer()
  }

  return {
    /** The bearer token, or null when there is no live session. Ends an expired one. */
    getAccessToken(): string | null {
      ensureLoaded()
      if (!current) return null
      if (current.expiresAt <= now()) {
        end('expired')
        return null
      }
      return current.accessToken
    },

    hasSession(): boolean {
      return this.getAccessToken() !== null
    },

    /** Start a session from a login response. Throws if the expiry is unusable or past. */
    start({ accessToken, expiresAt }: SessionStart) {
      ensureLoaded()
      const expires = Date.parse(expiresAt)
      if (accessToken === '' || !Number.isFinite(expires) || expires <= now()) {
        throw new Error('The sign-in response had no usable session.')
      }
      current = { accessToken, expiresAt: expires }
      endReason = null
      writeStorage(current)
      armTimer()
    },

    /** End the session (sign-out, 401 or expiry). Does nothing if there is none. */
    end(reason: SessionEndReason) {
      ensureLoaded()
      end(reason)
    },

    /**
     * Why the last session ended, once: the sign-in page uses it to explain an
     * unexpected end ("Your session has ended"). Cleared by reading and on start.
     */
    takeEndReason(): SessionEndReason | null {
      ensureLoaded()
      const reason = endReason
      endReason = null
      return reason
    },

    /** Subscribe to session ends; returns the unsubscribe function. */
    onEnd(listener: Listener): () => void {
      listeners.add(listener)
      return () => {
        listeners.delete(listener)
      }
    },
  }
}

export type SessionStore = ReturnType<typeof createSessionStore>

/** The app's one session store. */
export const sessionStore = createSessionStore()
