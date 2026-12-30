import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { sessionStore } from '@/api/session'
import {
  hoursFromNow,
  jsonResponse,
  problem,
  resetSession,
  sentRequests,
  stubBackend,
} from '@/test/fakeApi'
import { ME_FIXTURES, type SeededLogin } from '@/test/meFixtures'
import { renderRoute } from '@/test/renderRoute'

const FAKE_PASSWORD = 'fake-test-password-2026'

function loginOk(login: SeededLogin) {
  return () =>
    jsonResponse(200, {
      accessToken: `test-token-${login}`,
      expiresAt: hoursFromNow(8),
      user: { username: login, displayName: ME_FIXTURES[login].displayName },
    })
}

async function fillAndSubmit(username: string, password: string) {
  const user = userEvent.setup()
  if (username) await user.type(await screen.findByLabelText('Username'), username)
  if (password) await user.type(screen.getByLabelText('Password'), password)
  await user.click(await screen.findByRole('button', { name: 'Sign in' }))
  return user
}

function errorSummary() {
  return screen.getByRole('region', { name: 'There is a problem' })
}

describe('sign-in page', () => {
  beforeEach(() => resetSession())
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('shows the banner, labelled fields and one primary button, without navigation', async () => {
    stubBackend()
    renderRoute('/login')

    expect(await screen.findByRole('heading', { level: 1, name: 'Sign in' })).toBeVisible()
    expect(screen.getByRole('note', { name: 'Environment' })).toHaveTextContent(
      'Synthetic data, not for clinical use.',
    )
    expect(screen.getByLabelText('Username')).toHaveAttribute('autocomplete', 'username')
    expect(screen.getByLabelText('Password')).toHaveAttribute('type', 'password')
    expect(screen.getAllByRole('button')).toHaveLength(1)
    expect(screen.queryByRole('navigation')).not.toBeInTheDocument()
    expect(document.title).toBe('Sign in – NPHRL Lab Data Platform')
  })

  it('validates both fields, lists the errors and moves focus to the summary', async () => {
    const fetch = stubBackend()
    renderRoute('/login')
    await fillAndSubmit('', '')

    const summary = errorSummary()
    expect(summary).toHaveFocus()
    expect(within(summary).getByRole('link', { name: 'Enter your username.' })).toHaveAttribute(
      'href',
      '#field-username',
    )
    expect(within(summary).getByRole('link', { name: 'Enter your password.' })).toBeVisible()
    expect(screen.getByLabelText('Username')).toHaveAttribute('aria-invalid', 'true')
    expect(screen.getByLabelText('Username')).toHaveAccessibleDescription(
      'Error: Enter your username.',
    )
    expect(fetch).not.toHaveBeenCalled()
  })

  it('treats a username of spaces as empty', async () => {
    stubBackend()
    renderRoute('/login')
    await fillAndSubmit('   ', FAKE_PASSWORD)
    expect(within(errorSummary()).getByText('Enter your username.')).toBeVisible()
  })

  it('moves focus from a summary link to its field', async () => {
    stubBackend()
    renderRoute('/login')
    const user = await fillAndSubmit('serology.entry', '')
    await user.click(within(errorSummary()).getByRole('link', { name: 'Enter your password.' }))
    expect(screen.getByLabelText('Password')).toHaveFocus()
  })

  it('shows one generic message for a wrong password, never which part was wrong', async () => {
    stubBackend({
      login: () =>
        jsonResponse(
          401,
          problem(401, 'Sign-in failed', { detail: 'The username or password is incorrect.' }),
        ),
    })
    renderRoute('/login')
    await fillAndSubmit('serology.entry', 'wrong-fake-password')

    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    expect(summary).toHaveFocus()
    expect(summary).toHaveTextContent(
      'The username or password is incorrect. Check both and try again.',
    )
    expect(within(summary).queryAllByRole('link')).toHaveLength(0)
    expect(screen.getByLabelText('Username')).not.toHaveAttribute('aria-invalid')
    expect(screen.getByLabelText('Password')).not.toHaveAttribute('aria-invalid')
    // The password is cleared; the username stays.
    expect(screen.getByLabelText('Password')).toHaveValue('')
    expect(screen.getByLabelText('Username')).toHaveValue('serology.entry')
    expect(sessionStore.hasSession()).toBe(false)
  })

  it.each([
    [
      '429 with Retry-After',
      429,
      { 'Retry-After': '60' },
      'Too many attempts. Try again in 60 seconds.',
    ],
    ['429 without Retry-After', 429, {}, 'Too many attempts. Wait a minute and try again.'],
    [
      '503 with Retry-After',
      503,
      { 'Retry-After': '1' },
      'The service is busy. Try again in 1 second.',
    ],
    ['500', 500, {}, 'Something went wrong on the server. Try again in a few minutes.'],
  ])('shows a plain message for %s', async (_label, status, headers, message) => {
    stubBackend({ login: () => jsonResponse(status, problem(status, 'Problem'), headers) })
    renderRoute('/login')
    await fillAndSubmit('serology.entry', FAKE_PASSWORD)
    expect(await screen.findByRole('region', { name: 'There is a problem' })).toHaveTextContent(
      message,
    )
  })

  it.each([
    ['503', () => jsonResponse(503, problem(503, 'Busy'), { 'Retry-After': '1' })],
    ['500', () => jsonResponse(500, problem(500, 'Internal Server Error'))],
    ['a network failure', () => Promise.reject(new TypeError('Failed to fetch'))],
  ])('sends exactly one sign-in request after %s (no automatic retry)', async (_label, answer) => {
    const fetch = stubBackend({ login: answer })
    renderRoute('/login')
    await fillAndSubmit('serology.entry', FAKE_PASSWORD)
    await screen.findByRole('region', { name: 'There is a problem' })
    // Give a retry (if any) time to happen.
    await new Promise((resolve) => setTimeout(resolve, 1500))
    const logins = sentRequests(fetch).filter((r) => r.url.endsWith('/api/v1/auth/login'))
    expect(logins).toHaveLength(1)
  })

  it('gives the generic message when the session cannot start after a successful answer', async () => {
    stubBackend({
      login: () =>
        jsonResponse(200, {
          accessToken: 'test-token',
          // Already expired: sessionStore.start refuses it.
          expiresAt: new Date(Date.now() - 1000).toISOString(),
          user: { username: 'serology.entry', displayName: 'Serology data entry' },
        }),
      me: ME_FIXTURES['serology.entry'],
    })
    const { router } = renderRoute('/login')
    await fillAndSubmit('serology.entry', FAKE_PASSWORD)
    expect(await screen.findByRole('region', { name: 'There is a problem' })).toHaveTextContent(
      'Something went wrong. Reload the page and try again.',
    )
    expect(sessionStore.hasSession()).toBe(false)
    expect(router.state.location.pathname).toBe('/login')
  })

  it('moves focus to the new page content after sign-in', async () => {
    stubBackend({ login: loginOk('serology.entry'), me: ME_FIXTURES['serology.entry'] })
    renderRoute('/login')
    await fillAndSubmit('serology.entry', FAKE_PASSWORD)
    await screen.findByRole('heading', { level: 1, name: / dashboard$/ }, { timeout: 5_000 })
    await waitFor(() => expect(screen.getByRole('main')).toHaveFocus())
  })

  it('says when the server cannot be reached', async () => {
    stubBackend({ login: () => Promise.reject(new TypeError('Failed to fetch')) })
    renderRoute('/login')
    await fillAndSubmit('serology.entry', FAKE_PASSWORD)
    expect(await screen.findByRole('region', { name: 'There is a problem' })).toHaveTextContent(
      'The server could not be reached. Check the connection and try again.',
    )
  })

  it('maps 400 field errors from the server to the fields', async () => {
    stubBackend({
      login: () =>
        jsonResponse(
          400,
          problem(400, 'Invalid sign-in request', {
            errors: [{ field: 'username', message: 'is too long (at most 100 characters)' }],
          }),
        ),
    })
    renderRoute('/login')
    await fillAndSubmit('serology.entry', FAKE_PASSWORD)

    const summary = await screen.findByRole('region', { name: 'There is a problem' })
    expect(
      within(summary).getByRole('link', {
        name: 'Username is too long (at most 100 characters).',
      }),
    ).toBeVisible()
    expect(screen.getByLabelText('Username')).toHaveAttribute('aria-invalid', 'true')
  })

  it('submits with Enter and disables the button while signing in', async () => {
    let answer!: (response: Response) => void
    const fetch = stubBackend({
      login: () =>
        new Promise<Response>((resolve) => {
          answer = resolve
        }),
      me: ME_FIXTURES['serology.entry'],
    })
    renderRoute('/login')
    const user = userEvent.setup()
    await user.type(await screen.findByLabelText('Username'), 'serology.entry')
    await user.type(screen.getByLabelText('Password'), `${FAKE_PASSWORD}{Enter}`)

    await waitFor(() => expect(screen.getByRole('button', { name: 'Sign in' })).toBeDisabled())
    expect(screen.getByRole('status')).toHaveTextContent('Signing in.')
    answer(loginOk('serology.entry')())

    expect(
      await screen.findByRole('heading', { level: 1, name: / dashboard$/ }, { timeout: 5_000 }),
    ).toBeVisible()
    const login = sentRequests(fetch).find((r) => r.url.endsWith('/api/v1/auth/login'))!
    expect(await login.clone().json()).toEqual({
      username: 'serology.entry',
      password: FAKE_PASSWORD,
    })
  })

  it.each([
    ['admin', '/hub'],
    ['director', '/hub'],
    ['haemchem.head', '/d/haem-chem'],
    ['haemchem.entry', '/d/haem-chem'],
    ['serology.head', '/d/serology'],
    ['serology.entry', '/d/serology'],
  ] as const)('signs %s in and lands on %s', async (login, path) => {
    stubBackend({ login: loginOk(login), me: ME_FIXTURES[login] })
    const { router } = renderRoute('/login')
    await fillAndSubmit(login, FAKE_PASSWORD)

    await waitFor(() => expect(router.state.location.pathname).toBe(path))
    expect(await screen.findByRole('group', { name: 'Signed in as' })).toHaveTextContent(login)
    expect(sessionStore.getAccessToken()).toBe(`test-token-${login}`)
    expect(window.sessionStorage.length).toBe(1)
    expect(window.localStorage.length).toBe(0)
  })

  it('returns to a safe internal path after sign-in', async () => {
    stubBackend({ login: loginOk('director'), me: ME_FIXTURES.director })
    const { router } = renderRoute('/login?redirect=%2Fd%2Fserology%2Fresults')
    await fillAndSubmit('director', FAKE_PASSWORD)
    await waitFor(() => expect(router.state.location.pathname).toBe('/d/serology/results'))
  })

  it.each(['https://example.org/', '//example.org/', '/\\example.org'])(
    'ignores the unsafe return path %j',
    async (target) => {
      stubBackend({ login: loginOk('director'), me: ME_FIXTURES.director })
      const { router } = renderRoute(`/login?redirect=${encodeURIComponent(target)}`)
      await fillAndSubmit('director', FAKE_PASSWORD)
      await waitFor(() => expect(router.state.location.pathname).toBe('/hub'))
      expect(router.state.location.href).not.toContain('example.org')
    },
  )

  it('explains that the session ended when sent back here', async () => {
    stubBackend()
    renderRoute('/login?reason=session-ended')
    expect(await screen.findByText('Your session has ended. Sign in again.')).toBeVisible()
  })

  it('ignores an unknown reason', async () => {
    stubBackend()
    renderRoute('/login?reason=whatever')
    await screen.findByRole('heading', { level: 1, name: 'Sign in' })
    expect(screen.queryByText(/session has ended/)).not.toBeInTheDocument()
  })

  it.each([
    '%2F.%2F%2Fexample.org',
    '%2F%252e%2F%2Fexample.org',
    '%2Fa%2F..%2F%2Fexample.org%2Fx',
    '%2F%252E%252E%2F%2Fevil.com',
  ])(
    'sends someone signed in with the unsafe return path %s to their home page',
    async (encoded) => {
      stubBackend({ me: ME_FIXTURES['haemchem.entry'] })
      sessionStore.start({ accessToken: 'test-token', expiresAt: hoursFromNow(1) })
      const { router } = renderRoute(`/login?redirect=${encoded}`)
      await waitFor(() => expect(router.state.location.pathname).toBe('/d/haem-chem'))
      expect(
        await screen.findByRole('heading', { level: 1, name: / dashboard$/ }, { timeout: 5_000 }),
      ).toBeVisible()
      expect(screen.queryByText('This page could not be loaded')).not.toBeInTheDocument()
    },
  )

  it('sends someone already signed in straight on', async () => {
    stubBackend({ me: ME_FIXTURES['haemchem.entry'] })
    sessionStore.start({ accessToken: 'test-token', expiresAt: hoursFromNow(1) })
    const { router } = renderRoute('/login')
    await waitFor(() => expect(router.state.location.pathname).toBe('/d/haem-chem'))
  })

  it('uses plain copy: no exclamation marks', async () => {
    stubBackend()
    const { container } = renderRoute('/login')
    await screen.findByRole('heading', { level: 1, name: 'Sign in' })
    expect(container.textContent).not.toContain('!')
  })
})
