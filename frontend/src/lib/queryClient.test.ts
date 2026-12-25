import { describe, expect, it } from 'vitest'

import { ApiError, NetworkError } from '@/api/problem'

import { createQueryClient, shouldRetry } from './queryClient'

const api = (status: number) => new ApiError(status, null, null)

describe('shouldRetry (queries)', () => {
  it.each([400, 401, 403, 404, 409, 429])('never retries a %d answer', (status) => {
    expect(shouldRetry(0, api(status))).toBe(false)
  })

  it.each([
    ['a 500 answer', api(500)],
    ['a 503 answer', api(503)],
    ['no answer at all', new NetworkError()],
    ['an error that is not from the API', new Error('unexpected')],
  ])('retries %s exactly once', (_label, error) => {
    expect(shouldRetry(0, error)).toBe(true)
    expect(shouldRetry(1, error)).toBe(false)
  })
})

describe('createQueryClient', () => {
  it('uses shouldRetry for queries and never retries mutations', () => {
    const defaults = createQueryClient().getDefaultOptions()
    expect(defaults.queries?.retry).toBe(shouldRetry)
    expect(defaults.mutations?.retry).toBe(false)
  })

  it('gives every app and test its own cache', () => {
    expect(createQueryClient()).not.toBe(createQueryClient())
  })
})
