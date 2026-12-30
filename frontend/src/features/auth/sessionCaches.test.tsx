import type { QueryClient } from '@tanstack/react-query'
import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { meQueryKey } from '@/api/auth'
import { sessionStore } from '@/api/session'
import { hoursFromNow, jsonResponse, problem, resetSession, stubFetch } from '@/test/fakeApi'
import { ME_FIXTURES, type SeededLogin } from '@/test/meFixtures'
import { renderRoute } from '@/test/renderRoute'

/*
 * Credentials must not outlive the moment they are used (code review
 * stage1-s1.12 round 2): the login mutation holds the password (variables) and
 * the token (data). These tests sign in through the real form and `useLogin`.
 */

const ACCOUNTS = {
  'serology.entry': { password: 'fake-pass-serology-entry-2026', token: 'token-serology-entry' },
  'haemchem.entry': { password: 'fake-pass-haemchem-entry-2026', token: 'token-haemchem-entry' },
} as const

type Account = keyof typeof ACCOUNTS

/** A backend that knows both accounts; the token decides who `/me` is. */
function stubAccounts(expiresAt: () => string = () => hoursFromNow(8)) {
  return stubFetch(async (request) => {
    const path = new URL(request.url).pathname
    if (path === '/api/v1/auth/login') {
      const { username, password } = (await request.clone().json()) as {
        username: Account
        password: string
      }
      const account = ACCOUNTS[username]
      if (!account || account.password !== password) {
        return jsonResponse(401, problem(401, 'Sign-in failed'))
      }
      return jsonResponse(200, {
        accessToken: account.token,
        expiresAt: expiresAt(),
        user: { username, displayName: ME_FIXTURES[username].displayName },
      })
    }
    if (path === '/api/v1/me') {
      const auth = request.headers.get('Authorization')
      const login = (Object.keys(ACCOUNTS) as Account[]).find(
        (name) => auth === `Bearer ${ACCOUNTS[name].token}`,
      )
      return login
        ? jsonResponse(200, ME_FIXTURES[login as SeededLogin])
        : jsonResponse(401, problem(401, 'Unauthorized'))
    }
    return jsonResponse(404, problem(404, 'Not Found'))
  })
}

async function signInWithForm(login: Account) {
  const user = userEvent.setup()
  await user.type(await screen.findByLabelText('Username'), login)
  await user.type(screen.getByLabelText('Password'), ACCOUNTS[login].password)
  await user.click(screen.getByRole('button', { name: 'Sign in' }))
  await screen.findByRole('heading', { level: 1, name: / dashboard$/ }, { timeout: 5_000 })
}

/** Everything the caches hold, as text: mutation variables and data, query data. */
function cachedText(queryClient: QueryClient) {
  const mutations = queryClient
    .getMutationCache()
    .getAll()
    .map((mutation) => ({
      key: mutation.options.mutationKey,
      variables: mutation.state.variables,
      data: mutation.state.data,
    }))
  const queries = queryClient
    .getQueryCache()
    .getAll()
    .map((query) => ({ key: query.queryKey, data: query.state.data }))
  return { mutations: JSON.stringify(mutations), queries: JSON.stringify(queries) }
}

function expectNoCredentials(queryClient: QueryClient, login: Account) {
  const { mutations, queries } = cachedText(queryClient)
  for (const text of [mutations, queries]) {
    expect(text).not.toContain(ACCOUNTS[login].password)
    expect(text).not.toContain(ACCOUNTS[login].token)
  }
}

describe('credentials in the TanStack caches', () => {
  beforeEach(() => resetSession())
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('keeps neither the password nor the token once signed in', async () => {
    stubAccounts()
    const { queryClient } = renderRoute('/login')
    await signInWithForm('serology.entry')

    await waitFor(() => expect(queryClient.getMutationCache().getAll()).toHaveLength(0))
    expectNoCredentials(queryClient, 'serology.entry')
    // The form no longer holds the password either.
    expect(document.querySelector('input[type="password"]')).toBeNull()
  })

  it('clears the password while the sign-in request is running', async () => {
    let answer!: () => void
    const gate = new Promise<void>((resolve) => {
      answer = resolve
    })
    const backend = stubAccounts()
    const inner = backend.getMockImplementation()!
    backend.mockImplementation(async (input) => {
      await gate
      return inner(input)
    })
    renderRoute('/login')
    const user = userEvent.setup()
    await user.type(await screen.findByLabelText('Username'), 'serology.entry')
    await user.type(screen.getByLabelText('Password'), ACCOUNTS['serology.entry'].password)
    await user.click(screen.getByRole('button', { name: 'Sign in' }))

    await waitFor(() => expect(screen.getByRole('button', { name: 'Sign in' })).toBeDisabled())
    expect(screen.getByLabelText('Password')).toHaveValue('')
    // Enter while it runs does not submit again (or show "Enter your password.").
    await user.type(screen.getByLabelText('Username'), '{Enter}')
    expect(screen.queryByRole('region', { name: 'There is a problem' })).not.toBeInTheDocument()
    answer()
    await screen.findByRole('heading', { level: 1, name: / dashboard$/ }, { timeout: 5_000 })
  })

  it('keeps nothing after a failed sign-in', async () => {
    stubAccounts()
    const { queryClient } = renderRoute('/login')
    const user = userEvent.setup()
    await user.type(await screen.findByLabelText('Username'), 'serology.entry')
    await user.type(screen.getByLabelText('Password'), 'fake-wrong-password-2026')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    await screen.findByRole('region', { name: 'There is a problem' })

    await waitFor(() => expect(queryClient.getMutationCache().getAll()).toHaveLength(0))
    expect(cachedText(queryClient).mutations).not.toContain('fake-wrong-password-2026')
  })

  it('login then sign-out: no credentials and no /me left', async () => {
    stubAccounts()
    const { queryClient } = renderRoute('/login')
    await signInWithForm('serology.entry')

    await userEvent.setup().click(screen.getByRole('button', { name: 'Sign out' }))
    await screen.findByRole('heading', { level: 1, name: 'Sign in' })

    await waitFor(() => expect(queryClient.getQueryData(meQueryKey)).toBeUndefined())
    await waitFor(() => expect(queryClient.getMutationCache().getAll()).toHaveLength(0))
    expectNoCredentials(queryClient, 'serology.entry')
    expect(cachedText(queryClient).queries).not.toContain('serology.entry')
  })

  it('login then expiry: no credentials and no /me left', async () => {
    stubAccounts(() => new Date(Date.now() + 1500).toISOString())
    const { queryClient } = renderRoute('/login')
    await signInWithForm('serology.entry')

    expect(
      await screen.findByText('Your session has ended. Sign in again.', {}, { timeout: 4000 }),
    ).toBeVisible()
    expect(sessionStore.hasSession()).toBe(false)
    await waitFor(() => expect(queryClient.getQueryData(meQueryKey)).toBeUndefined())
    expect(queryClient.getMutationCache().getAll()).toHaveLength(0)
    expectNoCredentials(queryClient, 'serology.entry')
    expect(cachedText(queryClient).queries).not.toContain('serology.entry')
  })

  it('login as A, sign-out, login as B: nothing of A remains', async () => {
    stubAccounts()
    const { queryClient, router } = renderRoute('/login')
    await signInWithForm('serology.entry')
    await userEvent.setup().click(screen.getByRole('button', { name: 'Sign out' }))
    await screen.findByRole('heading', { level: 1, name: 'Sign in' })

    await signInWithForm('haemchem.entry')
    await waitFor(() => expect(router.state.location.pathname).toBe('/d/haem-chem'))
    await waitFor(() => expect(queryClient.getMutationCache().getAll()).toHaveLength(0))

    expectNoCredentials(queryClient, 'serology.entry')
    expectNoCredentials(queryClient, 'haemchem.entry')
    const { queries } = cachedText(queryClient)
    expect(queries).not.toContain('serology.entry')
    expect(queryClient.getQueryData(meQueryKey)).toMatchObject({ username: 'haemchem.entry' })
    expect(sessionStore.getAccessToken()).toBe(ACCOUNTS['haemchem.entry'].token)
  })
})
