import { problemFieldErrors, type FieldError } from '@/components/form/fieldErrors'

/**
 * A non-2xx answer from the API: the HTTP status, the Problem Details body
 * (RFC 9457) and the `Retry-After` wait in seconds when the server sent one.
 * Messages for users come from `describeApiError`, never from `message`.
 */
export class ApiError extends Error {
  readonly status: number
  readonly problem: unknown
  readonly retryAfterSeconds: number | null

  constructor(status: number, problem: unknown, retryAfterSeconds: number | null) {
    super(`API request failed with status ${status}`)
    this.name = 'ApiError'
    this.status = status
    this.problem = problem
    this.retryAfterSeconds = retryAfterSeconds
  }
}

export function isApiError(error: unknown): error is ApiError {
  return error instanceof ApiError
}

/**
 * The request never got an answer: `fetch` itself failed (offline, server
 * down, proxy refused). The API client's middleware turns fetch's TypeError
 * into this, so other TypeErrors (bugs) are never mistaken for it.
 */
export class NetworkError extends Error {
  constructor() {
    super('The API could not be reached')
    this.name = 'NetworkError'
  }
}

export function isNetworkError(error: unknown): error is NetworkError {
  return error instanceof NetworkError
}

/**
 * `Retry-After` as whole seconds (at least 1): either delay-seconds or an
 * HTTP date (RFC 9110 §10.2.3). Null when absent or unreadable.
 */
export function parseRetryAfter(value: string | null, now: number = Date.now()): number | null {
  if (value === null) return null
  const trimmed = value.trim()
  if (/^\d+$/.test(trimmed)) return Math.max(1, Number(trimmed))
  // HTTP dates look like "Tue, 17 Nov 2026 12:00:00 GMT"; Date.parse would also read "-5" as a year.
  if (!/^[A-Za-z]{3}, \d{2} [A-Za-z]{3} \d{4} \d{2}:\d{2}:\d{2} GMT$/.test(trimmed)) return null
  const date = Date.parse(trimmed)
  if (!Number.isFinite(date)) return null
  return Math.max(1, Math.ceil((date - now) / 1000))
}

/** Build an ApiError from an openapi-fetch result. */
export function toApiError(response: Response, body: unknown): ApiError {
  return new ApiError(response.status, body, parseRetryAfter(response.headers.get('Retry-After')))
}

/** "Try again in 60 seconds." Seconds up to two minutes, then whole minutes (rounded up). */
export function tryAgainIn(seconds: number): string {
  if (seconds <= 120) return `Try again in ${seconds} ${seconds === 1 ? 'second' : 'seconds'}.`
  const minutes = Math.ceil(seconds / 60)
  return `Try again in ${minutes} minutes.`
}

export const MESSAGES = {
  signInFailed: 'The username or password is incorrect. Check both and try again.',
  sessionEnded: 'Your session has ended. Sign in again.',
  tooManyAttempts: 'Too many attempts.',
  tooManyAttemptsNoWait: 'Too many attempts. Wait a minute and try again.',
  busy: 'The service is busy.',
  busyNoWait: 'The service is busy. Try again in a minute.',
  forbidden: 'You do not have permission to do this.',
  notFound: 'The page or record was not found.',
  badRequest: 'The request could not be read. Reload the page and try again.',
  serverError: 'Something went wrong on the server. Try again in a few minutes.',
  unreachable: 'The server could not be reached. Check the connection and try again.',
  unexpected: 'Something went wrong. Reload the page and try again.',
} as const

export interface DescribedError {
  /** Errors to list in the ErrorSummary; field errors also go next to their inputs. */
  errors: FieldError[]
}

export interface DescribeOptions {
  /**
   * The login call: a 401 means the username or password was wrong (one
   * generic message that never says which), not that a session ended.
   */
  login?: boolean
}

function formError(message: string): DescribedError {
  return { errors: [{ field: null, message }] }
}

/**
 * Turn any error from an API call into plain messages for the user.
 * 400 → the server's field errors; 401/429/503 → fixed plain messages, with
 * the `Retry-After` wait where given; no answer at all → "could not be
 * reached"; anything else (a bug, an unusable answer) → a generic message.
 */
export function describeApiError(error: unknown, options: DescribeOptions = {}): DescribedError {
  if (isNetworkError(error)) return formError(MESSAGES.unreachable)
  if (!isApiError(error)) return formError(MESSAGES.unexpected)
  const wait = error.retryAfterSeconds
  switch (error.status) {
    case 400: {
      const list = Array.isArray((error.problem as { errors?: unknown } | null)?.errors)
        ? problemFieldErrors({ errors: (error.problem as { errors: unknown }).errors })
        : []
      return list.length > 0 ? { errors: list } : formError(MESSAGES.badRequest)
    }
    case 401:
      return formError(options.login ? MESSAGES.signInFailed : MESSAGES.sessionEnded)
    case 403:
      return formError(MESSAGES.forbidden)
    case 404:
      return formError(MESSAGES.notFound)
    case 429:
      return formError(
        wait === null
          ? MESSAGES.tooManyAttemptsNoWait
          : `${MESSAGES.tooManyAttempts} ${tryAgainIn(wait)}`,
      )
    case 503:
      return formError(wait === null ? MESSAGES.busyNoWait : `${MESSAGES.busy} ${tryAgainIn(wait)}`)
    default:
      if (error.status >= 500) return formError(MESSAGES.serverError)
      // A 2xx without a usable body, or a status the API does not use.
      return formError(error.status >= 400 ? MESSAGES.badRequest : MESSAGES.unexpected)
  }
}

/**
 * The server's field messages are fragments ("is required"); put the field's
 * label in front so they read as sentences: "Username is required."
 */
export function withFieldLabels(
  errors: readonly FieldError[],
  labels: Readonly<Record<string, string>>,
): FieldError[] {
  return errors.map((error) => {
    const label = error.field ? labels[error.field] : undefined
    if (!label || !/^[a-z]/.test(error.message)) return error
    const sentence = `${label} ${error.message}`
    return { ...error, message: /[.?]$/.test(sentence) ? sentence : `${sentence}.` }
  })
}
