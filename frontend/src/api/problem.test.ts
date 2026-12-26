import { describe, expect, it } from 'vitest'

import {
  ApiError,
  describeApiError,
  isApiError,
  isNetworkError,
  MESSAGES,
  NetworkError,
  parseRetryAfter,
  toApiError,
  tryAgainIn,
  withFieldLabels,
} from './problem'

const messages = (error: unknown, login = false) =>
  describeApiError(error, { login }).errors.map((e) => e.message)

describe('parseRetryAfter', () => {
  const now = Date.parse('2026-11-17T12:00:00Z')

  it.each([
    ['60', 60],
    [' 5 ', 5],
    ['0', 1],
    ['Tue, 17 Nov 2026 12:01:30 GMT', 90],
    ['Tue, 17 Nov 2026 11:00:00 GMT', 1],
  ])('reads %j as %d seconds', (value, seconds) => {
    expect(parseRetryAfter(value, now)).toBe(seconds)
  })

  it.each([null, '', 'soon', '-5', '1.5'])('returns null for %j', (value) => {
    expect(parseRetryAfter(value, now)).toBeNull()
  })
})

describe('tryAgainIn', () => {
  it.each([
    [1, 'Try again in 1 second.'],
    [60, 'Try again in 60 seconds.'],
    [120, 'Try again in 120 seconds.'],
    [121, 'Try again in 3 minutes.'],
    [600, 'Try again in 10 minutes.'],
  ])('%d → %s', (seconds, text) => {
    expect(tryAgainIn(seconds)).toBe(text)
  })
})

describe('toApiError', () => {
  it('keeps the status, the body and Retry-After', () => {
    const body = { status: 429, title: 'Too many sign-in attempts' }
    const error = toApiError(
      new Response(null, { status: 429, headers: { 'Retry-After': '42' } }),
      body,
    )
    expect(isApiError(error)).toBe(true)
    expect(error).toMatchObject({ status: 429, problem: body, retryAfterSeconds: 42 })
  })
})

describe('describeApiError', () => {
  it('maps 400 errors to their fields', () => {
    const error = new ApiError(
      400,
      {
        status: 400,
        title: 'Invalid sign-in request',
        detail: 'Check the highlighted fields.',
        errors: [
          { field: 'username', message: 'is required' },
          { field: 'password', message: 'is too long (at most 1024 characters)' },
          { field: 'username', message: 'is required' },
          { message: 'no field given' },
          { field: 'x' },
        ],
      },
      null,
    )
    expect(describeApiError(error).errors).toEqual([
      { field: 'username', message: 'is required' },
      { field: 'password', message: 'is too long (at most 1024 characters)' },
      { field: null, message: 'no field given' },
    ])
  })

  it('gives a plain message for a 400 without field errors (never the technical detail)', () => {
    const error = new ApiError(
      400,
      {
        status: 400,
        title: 'Invalid',
        detail: 'The request body must be a JSON object',
        errors: [],
      },
      null,
    )
    expect(messages(error)).toEqual([MESSAGES.badRequest])
  })

  it('gives one generic message for a login 401, never which part was wrong', () => {
    const error = new ApiError(
      401,
      { status: 401, detail: 'The username or password is incorrect.' },
      null,
    )
    expect(messages(error, true)).toEqual([
      'The username or password is incorrect. Check both and try again.',
    ])
  })

  it('says the session ended for a 401 elsewhere', () => {
    expect(messages(new ApiError(401, null, null))).toEqual([
      'Your session has ended. Sign in again.',
    ])
  })

  it('uses Retry-After for 429', () => {
    expect(messages(new ApiError(429, null, 60))).toEqual([
      'Too many attempts. Try again in 60 seconds.',
    ])
    expect(messages(new ApiError(429, null, null))).toEqual([
      'Too many attempts. Wait a minute and try again.',
    ])
  })

  it('uses Retry-After for 503', () => {
    expect(messages(new ApiError(503, null, 1))).toEqual([
      'The service is busy. Try again in 1 second.',
    ])
    expect(messages(new ApiError(503, null, null))).toEqual([
      'The service is busy. Try again in a minute.',
    ])
  })

  it.each([
    [403, MESSAGES.forbidden],
    [404, MESSAGES.notFound],
    [409, MESSAGES.badRequest],
    [500, MESSAGES.serverError],
    [502, MESSAGES.serverError],
  ])('maps %d to a plain message', (status, message) => {
    expect(messages(new ApiError(status, null, null))).toEqual([message])
  })

  it('says the server could not be reached only when no answer arrived', () => {
    expect(isNetworkError(new NetworkError())).toBe(true)
    expect(messages(new NetworkError())).toEqual([
      'The server could not be reached. Check the connection and try again.',
    ])
  })

  it.each([
    ['a TypeError from code', new TypeError('x is not a function')],
    ['a plain Error', new Error('The sign-in response had no usable session.')],
    ['a string', 'boom'],
    ['undefined', undefined],
  ])('gives the generic message for %s', (_label, error) => {
    expect(messages(error)).toEqual(['Something went wrong. Reload the page and try again.'])
  })

  it('gives the generic message for a 2xx answer without a usable body', () => {
    expect(messages(new ApiError(200, undefined, null))).toEqual([MESSAGES.unexpected])
  })

  it('never uses an exclamation mark', () => {
    for (const message of Object.values(MESSAGES)) expect(message).not.toContain('!')
  })
})

describe('withFieldLabels', () => {
  it('turns fragments into sentences with the field label', () => {
    expect(
      withFieldLabels(
        [
          { field: 'username', message: 'is required' },
          { field: 'password', message: 'must not be blank.' },
          { field: 'username', message: 'Already a sentence.' },
          { field: 'other', message: 'is odd' },
          { field: null, message: 'form level' },
        ],
        { username: 'Username', password: 'Password' },
      ),
    ).toEqual([
      { field: 'username', message: 'Username is required.' },
      { field: 'password', message: 'Password must not be blank.' },
      { field: 'username', message: 'Already a sentence.' },
      { field: 'other', message: 'is odd' },
      { field: null, message: 'form level' },
    ])
  })
})
