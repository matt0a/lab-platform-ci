import { screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'

import { renderRoute } from '@/test/renderRoute'

describe('/dev/components in a production build', () => {
  afterEach(() => {
    vi.unstubAllEnvs()
    vi.restoreAllMocks()
  })

  it('is not found', async () => {
    vi.stubEnv('DEV', false)
    const warn = vi.spyOn(console, 'warn')
    const error = vi.spyOn(console, 'error')
    const { router } = renderRoute('/dev/components')
    await vi.waitFor(() => expect(router.state.status).toBe('idle'))
    expect(router.state.matches.some((match) => match.status === 'notFound')).toBe(true)
    expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    expect(
      screen.queryByRole('heading', { name: 'Component examples, development only' }),
    ).not.toBeInTheDocument()
    expect(warn).not.toHaveBeenCalled()
    expect(error).not.toHaveBeenCalled()
  })
})
