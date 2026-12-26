const INTERNAL_BASE = 'http://nphrl.internal'
const MAX_LENGTH = 2000

/**
 * The return path after sign-in, or null when it is not safe to follow.
 * Accepted: relative paths inside this app (`/d/serology/results?range=30d`),
 * returned normalised as path + query. The `#hash` is dropped.
 * Rejected: absolute URLs, protocol-relative `//host`, backslashes (browsers
 * treat `/\host` like `//host`), control characters, anything that resolves to
 * another origin, the sign-in page itself (no loops), and anything that only
 * becomes `//host` after normalisation (`/.//host`, `/%2e//host`, `/a/..//host`).
 */
export function safeRedirect(value: unknown): string | null {
  if (typeof value !== 'string') return null
  if (value.length === 0 || value.length > MAX_LENGTH) return null
  if (!value.startsWith('/') || value.startsWith('//')) return null
  // eslint-disable-next-line no-control-regex -- rejecting control characters is the point
  if (/[\\\u0000-\u001f\u007f]/.test(value)) return null
  let url: URL
  try {
    url = new URL(value, INTERNAL_BASE)
  } catch {
    return null
  }
  if (url.origin !== INTERNAL_BASE) return null
  const path = `${url.pathname}${url.search}`
  // Check the normalised result, not only the input: dot segments can collapse to `//host`.
  if (!path.startsWith('/') || /^\/[\\/]/.test(path)) return null
  if (url.pathname === '/login' || url.pathname.startsWith('/login/')) return null
  return path
}
