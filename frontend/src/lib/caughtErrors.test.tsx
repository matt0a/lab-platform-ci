import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryHistory, RouterProvider } from '@tanstack/react-router'
import { render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'

import { ApiError, NetworkError } from '@/api/problem'
import { createQueryClient } from '@/lib/queryClient'
import { createAppRouter } from '@/router'
import { jsonResponse, problem, resetSession, signIn, stubFetch } from '@/test/fakeApi'

import { onCaughtError } from './caughtErrors'

/*
 * The root's `onCaughtError` (M1.7, C9). Where the console line came from: with React's own
 * default (no `onCaughtError`), a failing `/api/v1/me` puts the `ApiError` into `console.error`
 * through React's caught-error report ("The above error occurred in the <MatchInnerImpl>
 * component", naming the router's CatchBoundary); the router itself only warns, in development
 * builds ("Warning: Error in route match"). With the app's handler the error page shows and no
 * `ApiError` reaches the console; any other caught error is still logged.
 */

const apiError = new ApiError(500, problem(500, 'Internal Server Error'), null)

/** Every argument of every `console.error` call that is an ApiError. */
const loggedApiErrors = (calls: unknown[][]) =>
  calls.flat().filter((argument) => argument instanceof ApiError)

describe('onCaughtError (M1.7)', () => {
  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('does not log an ApiError a boundary caught', () => {
    const error = vi.spyOn(console, 'error').mockImplementation(() => {})
    onCaughtError(apiError, { componentStack: '\n    at MatchInnerImpl' })
    onCaughtError(apiError, {})
    expect(error).not.toHaveBeenCalled()
  })

  it.each([200, 204])(
    'logs an unusable answer (ApiError with status %i) as one fixed line with its status only',
    (status) => {
      const error = vi.spyOn(console, 'error').mockImplementation(() => {})
      const unusable = new ApiError(status, problem(500, 'Internal Server Error'), null)
      onCaughtError(unusable, { componentStack: '\n    at MatchInnerImpl' })
      onCaughtError(unusable, {})
      expect(error.mock.calls).toEqual([
        ['API answer unusable', status],
        ['API answer unusable', status],
      ])
      // Never the error itself, its problem body or anything that holds them.
      for (const argument of error.mock.calls.flat()) {
        expect(argument).not.toBe(unusable)
        expect(argument).not.toBe(unusable.problem)
        expect(typeof argument === 'string' || typeof argument === 'number').toBe(true)
      }
    },
  )

  it.each([400, 401, 403, 404, 409, 500])(
    'does not log an ApiError with status %i a boundary caught',
    (status) => {
      const error = vi.spyOn(console, 'error').mockImplementation(() => {})
      const refused = new ApiError(status, problem(status, 'Refused'), null)
      onCaughtError(refused, { componentStack: '\n    at MatchInnerImpl' })
      onCaughtError(refused, {})
      expect(error).not.toHaveBeenCalled()
    },
  )

  it.each([
    ['a TypeError (a fault in the code)', new TypeError('x is undefined')],
    ['a NetworkError', new NetworkError()],
    ['a thrown string', 'not an error object'],
  ])('logs %s, with the component stack when React gives one', (_, thrown) => {
    const error = vi.spyOn(console, 'error').mockImplementation(() => {})
    onCaughtError(thrown, { componentStack: '\n    at Broken\n    at CatchBoundary' })
    expect(error).toHaveBeenCalledTimes(1)
    expect(error.mock.calls[0]![0]).toBe(thrown)
    expect(String(error.mock.calls[0]![1])).toContain('at Broken')
    onCaughtError(thrown, {})
    expect(error).toHaveBeenCalledTimes(2)
    expect(error.mock.calls[1]).toEqual([thrown])
  })
})

describe('a failing /api/v1/me on the real route tree (M1.7, C9)', () => {
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  /** The app's root as `main.tsx` makes it, at `/hub`, with `/api/v1/me` answering 500. */
  async function openWithFailingMe(options: { onCaughtError?: typeof onCaughtError }) {
    const error = vi.spyOn(console, 'error').mockImplementation(() => {})
    vi.spyOn(console, 'warn').mockImplementation(() => {})
    stubFetch((request) =>
      new URL(request.url).pathname === '/api/v1/me'
        ? jsonResponse(500, problem(500, 'Internal Server Error'))
        : jsonResponse(404, problem(404, 'Not Found')),
    )
    signIn()
    const queryClient = createQueryClient()
    const router = createAppRouter({
      queryClient,
      history: createMemoryHistory({ initialEntries: ['/hub'] }),
    })
    render(
      <QueryClientProvider client={queryClient}>
        <RouterProvider router={router} />
      </QueryClientProvider>,
      options,
    )
    await screen.findByRole(
      'heading',
      { level: 1, name: 'This page could not be loaded' },
      { timeout: 5_000 },
    )
    expect(screen.getByRole('button', { name: 'Try again' })).toBeVisible()
    return error
  }

  it('React’s default report is where the ApiError line comes from (the evidence)', async () => {
    const error = await openWithFailingMe({})
    expect(loggedApiErrors(error.mock.calls)).toHaveLength(1)
    const reported = error.mock.calls.find((call) => call.some((arg) => arg instanceof ApiError))!
    expect(reported.join(' ')).toMatch(/The above error occurred in the <MatchInnerImpl> component/)
  })

  it('with the app’s handler the error page shows and no ApiError reaches the console', async () => {
    const error = await openWithFailingMe({ onCaughtError })
    expect(loggedApiErrors(error.mock.calls)).toEqual([])
  })
})
