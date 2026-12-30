import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { meQueryKey, type Me } from '@/api/auth'
import { sessionStore } from '@/api/session'
import {
  hoursFromNow,
  jsonResponse,
  problem,
  resetSession,
  sentRequests,
  signIn,
  stubBackend,
} from '@/test/fakeApi'
import { DIRECTOR_WITH_MICRO, MICRO_HEAD } from '@/test/amrBackend'
import { stubEntryBackend, type EntryBackendOptions } from '@/test/entryBackend'
import { ME_FIXTURES, QUALITY_ASSURANCE_HOLDER, type SeededLogin } from '@/test/meFixtures'
import { navGroupButton, navigation, openAllNavGroups, openNavGroup } from '@/test/navigation'
import { renderRoute } from '@/test/renderRoute'

function asUser(login: SeededLogin) {
  stubBackend({ me: ME_FIXTURES[login] })
  signIn(`test-token-${login}`)
}

async function settled(router: ReturnType<typeof renderRoute>['router']) {
  await waitFor(() => expect(router.state.status).toBe('idle'))
}

describe('signed-in area', () => {
  beforeEach(() => resetSession())
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  describe('auth guard', () => {
    it.each([
      ['/d/serology/results', '/d/serology/results'],
      ['/departments', '/departments'],
      ['/d/serology/results?range=90d', '/d/serology/results?range=90d'],
    ])(
      'sends a visitor without a session from %s to sign in, keeping the path',
      async (path, kept) => {
        const fetch = stubBackend()
        const { router } = renderRoute(path)

        await screen.findByRole('heading', { level: 1, name: 'Sign in' })
        expect(router.state.location.pathname).toBe('/login')
        expect(router.state.location.search).toEqual({ redirect: kept })
        expect(screen.queryByText(/session has ended/)).not.toBeInTheDocument()
        // No API call is made without a session.
        expect(fetch).not.toHaveBeenCalled()
      },
    )

    it('adds no return path for the home page', async () => {
      stubBackend()
      const { router } = renderRoute('/')
      await screen.findByRole('heading', { level: 1, name: 'Sign in' })
      expect(router.state.location.search).toEqual({})
    })

    it('sends the user to sign in with a message when /me answers 401', async () => {
      stubBackend({ me: () => jsonResponse(401, problem(401, 'Unauthorized')) })
      signIn()
      const { router } = renderRoute('/d/serology/results')

      expect(await screen.findByText('Your session has ended. Sign in again.')).toBeVisible()
      expect(router.state.location.pathname).toBe('/login')
      expect(router.state.location.search).toEqual({
        redirect: '/d/serology/results',
        reason: 'session-ended',
      })
      expect(sessionStore.hasSession()).toBe(false)
      expect(window.sessionStorage.length).toBe(0)
    })

    it('shows a plain error page with a retry when /me fails', async () => {
      let fail = true
      stubBackend({
        me: () =>
          fail
            ? jsonResponse(500, problem(500, 'Internal Server Error'))
            : jsonResponse(200, ME_FIXTURES['serology.entry']),
      })
      signIn()
      renderRoute('/d/serology/results')

      expect(
        // One retry with back-off first (shouldRetry), so allow a few seconds.
        await screen.findByRole(
          'heading',
          { level: 1, name: 'This page could not be loaded' },
          { timeout: 4000 },
        ),
      ).toBeVisible()
      expect(screen.getByRole('alert')).toHaveTextContent(
        'Something went wrong on the server. Try again in a few minutes.',
      )
      expect(screen.getByRole('note', { name: 'Environment' })).toBeVisible()

      fail = false
      await userEvent.setup().click(screen.getByRole('button', { name: 'Try again' }))
      expect(await screen.findByRole('heading', { level: 1, name: 'Results' })).toBeVisible()
    })
  })

  it('shows the banner and a loading frame at once while /me is slow', async () => {
    stubBackend({ me: () => new Promise<Response>(() => {}) })
    signIn()
    renderRoute('/d/serology/results')
    // Well inside the router's default 1 s pending delay: no blank screen.
    expect(await screen.findByRole('status', {}, { timeout: 300 })).toHaveTextContent('Loading…')
    expect(screen.getByRole('note', { name: 'Environment' })).toBeVisible()
    expect(screen.getByText('NPHRL Lab Data Platform')).toBeVisible()
  })

  it('keeps the shell on screen when navigating inside it', async () => {
    asUser('director')
    renderRoute('/departments')
    const nav = await screen.findByRole('navigation', { name: 'Main navigation' })
    const shown: string[] = []
    const observer = new MutationObserver(() => {
      if (screen.queryByText('Loading…')) shown.push('loading')
      if (!document.body.contains(nav)) shown.push('shell replaced')
    })
    observer.observe(document.body, { childList: true, subtree: true })
    const user = userEvent.setup()
    // S3.6a: the Director's department groups start closed on /departments.
    const haemChem = await openNavGroup(user, 'Haematology/Chemistry')
    await user.click(within(haemChem).getByRole('link', { name: 'Results' }))
    await screen.findByText('Results entered in Haematology/Chemistry.')
    observer.disconnect()
    expect(shown).toEqual([])
    expect(navGroupButton('Haematology/Chemistry')).toHaveAttribute('aria-expanded', 'true')
  })

  describe('home redirect (plan §2.9: department users to their dashboard from stage 2)', () => {
    it.each([
      ['admin', '/hub', ['Overview', 'Haematology/Chemistry', 'Serology', 'Administration']],
      ['director', '/hub', ['Overview', 'Haematology/Chemistry', 'Serology', 'Administration']],
      ['haemchem.head', '/d/haem-chem', ['Haematology/Chemistry']],
      ['haemchem.entry', '/d/haem-chem', ['Haematology/Chemistry']],
      ['serology.head', '/d/serology', ['Serology']],
      ['serology.entry', '/d/serology', ['Serology']],
    ] as const)('%s goes to %s and the nav lists only %j', async (login, path, groups) => {
      asUser(login)
      const { router } = renderRoute('/')

      await waitFor(() => expect(router.state.location.pathname).toBe(path))
      const nav = await screen.findByRole('navigation', { name: 'Main navigation' })
      expect(
        within(nav)
          .getAllByRole('heading')
          .map((heading) => heading.textContent),
      ).toEqual(groups)
    })

    it('explains when an account has no departments', async () => {
      stubBackend({
        me: { ...ME_FIXTURES['serology.entry'], role: null, permissions: [], departments: [] },
      })
      signIn()
      renderRoute('/')
      expect(await screen.findByText('Your account has no departments')).toBeVisible()
    })
  })

  describe('shell', () => {
    it('shows the role login, role and department in the user area', async () => {
      asUser('haemchem.entry')
      renderRoute('/d/haem-chem/results')
      const user = await screen.findByRole('group', { name: 'Signed in as' })
      expect(user).toHaveTextContent('haemchem.entry')
      expect(user).toHaveTextContent('Data entry, Haematology/Chemistry')
    })

    it('shows "all departments" for the Director', async () => {
      asUser('director')
      renderRoute('/departments')
      expect(await screen.findByRole('group', { name: 'Signed in as' })).toHaveTextContent(
        'Director, all departments',
      )
    })

    it('shows "audit log only" for a quality assurance account, which has no department', async () => {
      stubBackend({ me: QUALITY_ASSURANCE_HOLDER })
      signIn('test-token-quality-assurance')
      // A page the account may not open: the shell is shown without asking the audit log's data.
      renderRoute('/hub')
      await screen.findByRole('heading', { level: 1, name: 'Page not found' })
      expect(screen.getByRole('group', { name: 'Signed in as' })).toHaveTextContent(
        'Quality assurance, audit log only',
      )
    })

    it('marks the current page in the navigation', async () => {
      asUser('director')
      renderRoute('/d/serology/results')
      await screen.findByRole('heading', { level: 1, name: 'Results' })
      const nav = navigation()
      const current = within(nav).getAllByRole('link', { current: 'page' })
      expect(current).toHaveLength(1)
      expect(current[0]).toHaveAttribute('href', '/d/serology/results')
      expect(within(nav).getByRole('link', { name: 'Departments' })).not.toHaveAttribute(
        'aria-current',
      )
      expect(screen.getByRole('link', { name: 'NPHRL Lab Data Platform' })).not.toHaveAttribute(
        'aria-current',
      )
      // S3.6a: only the group holding the current page opens by itself.
      expect(navGroupButton('Haematology/Chemistry')).toHaveAttribute('aria-expanded', 'false')
    })

    it('navigates with the nav links', async () => {
      asUser('director')
      const { router } = renderRoute('/departments')
      const user = userEvent.setup()
      const serology = await openNavGroup(user, 'Serology')
      await user.click(within(serology).getByRole('link', { name: 'Results' }))
      await waitFor(() => expect(router.state.location.pathname).toBe('/d/serology/results'))
      expect(await screen.findByText('Results entered in Serology.')).toBeVisible()
    })
  })

  describe('pages', () => {
    it('lists the Director’s departments on /departments with links to dashboards and results', async () => {
      asUser('director')
      renderRoute('/departments')
      expect(await screen.findByRole('heading', { level: 1, name: 'Departments' })).toBeVisible()
      const main = screen.getByRole('main')
      expect(
        within(main).getByRole('link', { name: 'Dashboard, Haematology/Chemistry' }),
      ).toHaveAttribute('href', '/d/haem-chem')
      expect(within(main).getByRole('link', { name: 'Dashboard, Serology' })).toHaveAttribute(
        'href',
        '/d/serology',
      )
      // Each row is a sentence (S2.8a UI review).
      expect(
        within(main)
          .getAllByRole('listitem')
          .map((item) => item.textContent),
      ).toEqual([
        'Haematology/ChemistryDashboard and results for Haematology/Chemistry.',
        'SerologyDashboard and results for Serology.',
      ])
      expect(
        within(main).getByRole('link', { name: 'Results, Haematology/Chemistry' }),
      ).toHaveAttribute('href', '/d/haem-chem/results')
      expect(within(main).getByRole('link', { name: 'Results, Serology' })).toHaveAttribute(
        'href',
        '/d/serology/results',
      )
      expect(document.title).toBe('Departments – NPHRL Lab Data Platform')
    })

    it.each([
      ['haemchem.head', '/d/haem-chem'],
      ['haemchem.entry', '/d/haem-chem'],
      ['serology.head', '/d/serology'],
      ['serology.entry', '/d/serology'],
    ] as const)('sends single-department user %s from /departments to %s', async (login, path) => {
      asUser(login)
      const { router } = renderRoute('/departments')
      await waitFor(() => expect(router.state.location.pathname).toBe(path))
      expect(
        await screen.findByRole('heading', { level: 1, name: / dashboard$/ }, { timeout: 5_000 }),
      ).toBeVisible()
    })

    it('keeps /departments for a user with several departments', async () => {
      stubBackend({
        me: { ...ME_FIXTURES['serology.head'], departments: ME_FIXTURES.director.departments },
      })
      signIn()
      const { router } = renderRoute('/departments')
      expect(await screen.findByRole('heading', { level: 1, name: 'Departments' })).toBeVisible()
      expect(router.state.location.pathname).toBe('/departments')
    })

    it('shows the empty state on /departments for an account without departments', async () => {
      stubBackend({
        me: { ...ME_FIXTURES['serology.entry'], role: null, permissions: [], departments: [] },
      })
      signIn()
      renderRoute('/departments')
      expect(await screen.findByRole('heading', { level: 1, name: 'Departments' })).toBeVisible()
      expect(screen.getByText('Your account has no departments')).toBeVisible()
    })

    it('frames the results page with a header', async () => {
      asUser('haemchem.entry')
      renderRoute('/d/haem-chem/results')
      expect(await screen.findByRole('heading', { level: 1, name: 'Results' })).toBeVisible()
      expect(screen.getByText('Results entered in Haematology/Chemistry.')).toBeVisible()
      // The table, its empty states and errors: ResultsPage.test.tsx (S1.14).
      expect(document.title).toBe('Results – Haematology/Chemistry – NPHRL Lab Data Platform')
    })

    it('shows the department dashboard at /d/$dept (S2.8a)', async () => {
      asUser('serology.entry')
      const { router } = renderRoute('/d/serology')
      expect(
        await screen.findByRole('heading', { level: 1, name: / dashboard$/ }, { timeout: 5_000 }),
      ).toBeVisible()
      expect(router.state.location.pathname).toBe('/d/serology')
      expect(document.title).toBe('Dashboard – Serology – NPHRL Lab Data Platform')
    })
  })

  describe('department isolation', () => {
    async function notFoundText(path: string) {
      asUser('serology.entry')
      const { router, unmount } = renderRoute(path)
      await settled(router)
      await screen.findByRole('heading', { level: 1, name: 'Page not found' })
      const text = screen.getByRole('main').textContent
      unmount()
      return text
    }

    it('shows not-found inside the shell for a department the user cannot access', async () => {
      asUser('serology.entry')
      renderRoute('/d/haem-chem/results')
      const heading = await screen.findByRole('heading', { level: 1, name: 'Page not found' })
      expect(screen.getByRole('main')).toContainElement(heading)
      expect(navigation()).toBeVisible()
      expect(document.body.textContent).not.toMatch(/Haematology|Chemistry|haem-chem results/i)
      expect(within(navigation()).queryByRole('link', { name: /haem/i })).not.toBeInTheDocument()
    })

    it('looks exactly like a department that does not exist', async () => {
      const forbidden = await notFoundText('/d/haem-chem/results')
      const missing = await notFoundText('/d/no-such-dept/results')
      expect(forbidden).toBe(missing)
    })

    it('shows not-found for unknown pages under a department', async () => {
      expect(await notFoundText('/d/serology/nothing-here')).toContain('Page not found')
    })

    it('keeps the shell for unknown addresses while signed in', async () => {
      asUser('serology.entry')
      renderRoute('/no/such/page')
      expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
      expect(screen.getByRole('note', { name: 'Environment' })).toBeVisible()
      expect(navigation()).toBeVisible()
      expect(screen.getByRole('button', { name: 'Sign out' })).toBeVisible()
    })

    it('sends a signed-out visitor at an unknown address to sign in', async () => {
      const fetch = stubBackend()
      const { router } = renderRoute('/no/such/page')
      await screen.findByRole('heading', { level: 1, name: 'Sign in' })
      expect(router.state.location.search).toEqual({ redirect: '/no/such/page' })
      expect(fetch).not.toHaveBeenCalled()
    })

    it('shows the same not-found for a forbidden department and an unknown address', async () => {
      const forbidden = await notFoundText('/d/haem-chem/results')
      const unknown = await notFoundText('/no/such/page')
      expect(forbidden).toBe(unknown)
    })
  })

  describe('focus on page change', () => {
    it('leaves focus alone on the first page load', async () => {
      asUser('director')
      renderRoute('/departments')
      await screen.findByRole('heading', { level: 1, name: 'Departments' })
      expect(document.activeElement).toBe(document.body)
    })

    it('moves focus to the main content after following a nav link', async () => {
      asUser('director')
      renderRoute('/departments')
      const user = userEvent.setup()
      const serology = await openNavGroup(user, 'Serology')
      await user.click(within(serology).getByRole('link', { name: 'Results' }))
      await screen.findByText('Results entered in Serology.')
      await waitFor(() => expect(screen.getByRole('main')).toHaveFocus())
      expect(screen.getByRole('main')).toHaveAttribute('id', 'main-content')
    })

    it('moves focus to the sign-in page content after sign-out', async () => {
      asUser('serology.entry')
      renderRoute('/d/serology/results')
      await screen.findByRole('heading', { level: 1, name: 'Results' })
      await userEvent.setup().click(screen.getByRole('button', { name: 'Sign out' }))
      await screen.findByRole('heading', { level: 1, name: 'Sign in' })
      await waitFor(() => expect(screen.getByRole('main')).toHaveFocus())
    })

    it('announces the session-ended notice', async () => {
      stubBackend({ me: () => jsonResponse(401, problem(401, 'Unauthorized')) })
      signIn()
      renderRoute('/d/serology/results')
      const text = await screen.findByText('Your session has ended. Sign in again.')
      expect(text.closest('[role="status"]')).not.toBeNull()
    })
  })

  describe('session end', () => {
    it('signs out: clears the session and cached data and shows the sign-in page', async () => {
      asUser('serology.entry')
      const { router, queryClient } = renderRoute('/d/serology/results')
      await screen.findByRole('heading', { level: 1, name: 'Results' })
      expect(queryClient.getQueryData(meQueryKey)).toBeDefined()

      await userEvent.setup().click(screen.getByRole('button', { name: 'Sign out' }))

      expect(await screen.findByRole('heading', { level: 1, name: 'Sign in' })).toBeVisible()
      expect(router.state.location.pathname).toBe('/login')
      expect(router.state.location.search).toEqual({})
      expect(screen.queryByText(/session has ended/)).not.toBeInTheDocument()
      expect(sessionStore.hasSession()).toBe(false)
      expect(window.sessionStorage.length).toBe(0)
      await waitFor(() => expect(queryClient.getQueryData(meQueryKey)).toBeUndefined())
    })

    it('returns to sign-in with a message when the token expires', async () => {
      stubBackend({ me: ME_FIXTURES['serology.entry'] })
      sessionStore.start({
        accessToken: 'short-lived-test-token',
        expiresAt: new Date(Date.now() + 400).toISOString(),
      })
      const { router, queryClient } = renderRoute('/d/serology/results')
      await screen.findByRole('heading', { level: 1, name: 'Results' })

      expect(
        await screen.findByText('Your session has ended. Sign in again.', {}, { timeout: 3000 }),
      ).toBeVisible()
      expect(router.state.location.search).toEqual({
        redirect: '/d/serology/results',
        reason: 'session-ended',
      })
      expect(window.sessionStorage.length).toBe(0)
      await waitFor(() => expect(queryClient.getQueryData(meQueryKey)).toBeUndefined())
    })

    it('returns to sign-in with a message when a later call answers 401', async () => {
      let accepted = true
      stubBackend({
        me: () =>
          accepted
            ? jsonResponse(200, ME_FIXTURES['serology.entry'])
            : jsonResponse(401, problem(401, 'Unauthorized')),
      })
      signIn()
      const { router, queryClient } = renderRoute('/d/serology/results')
      await screen.findByRole('heading', { level: 1, name: 'Results' })

      accepted = false
      await queryClient.refetchQueries({ queryKey: meQueryKey }).catch(() => undefined)

      expect(await screen.findByText('Your session has ended. Sign in again.')).toBeVisible()
      expect(router.state.location.pathname).toBe('/login')
      expect(sessionStore.hasSession()).toBe(false)
    })

    it('after signing in again, follows the kept path', async () => {
      stubBackend({
        me: ME_FIXTURES['serology.entry'],
        login: () =>
          jsonResponse(200, {
            accessToken: 'test-token-2',
            expiresAt: hoursFromNow(8),
            user: { username: 'serology.entry', displayName: 'Serology data entry' },
          }),
      })
      const { router } = renderRoute('/d/serology/results?range=90d')
      await screen.findByRole('heading', { level: 1, name: 'Sign in' })
      const user = userEvent.setup()
      await user.type(screen.getByLabelText('Username'), 'serology.entry')
      await user.type(screen.getByLabelText('Password'), 'fake-test-password{Enter}')
      await waitFor(() => expect(router.state.location.pathname).toBe('/d/serology/results'))
      expect(router.state.location.search).toEqual({ range: '90d' })
    })
  })
})

describe('department groups in the navigation (S3.6a, D90)', () => {
  beforeEach(() => resetSession())
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  const DEPARTMENTS = ['Haematology/Chemistry', 'Microbiology', 'Serology'] as const

  /** The real fake backend for `/me`, `/departments` and the results pages. */
  function asMe(me: Me, options: Partial<EntryBackendOptions> = {}) {
    const backend = stubEntryBackend({ me, ...options })
    signIn(`test-token-${me.username}`)
    return backend
  }

  function expanded(): Record<string, string | null> {
    return Object.fromEntries(
      DEPARTMENTS.map((name) => [name, navGroupButton(name).getAttribute('aria-expanded')]),
    )
  }

  function linksOf(department: string): string[] {
    return within(within(navigation()).getByRole('list', { name: department }))
      .getAllByRole('link')
      .map((link) => link.textContent ?? '')
  }

  function departmentRequests(backend: ReturnType<typeof stubEntryBackend>): number {
    return sentRequests(backend.fetch).filter(
      (request) => new URL(request.url).pathname === '/api/v1/departments',
    ).length
  }

  it('starts with every department closed on /departments, and opens the one a page link leads to', async () => {
    asMe(DIRECTOR_WITH_MICRO)
    const { router } = renderRoute('/departments')
    await screen.findByRole('heading', { level: 1, name: 'Departments' })
    const nav = navigation()
    expect(expanded()).toEqual({
      'Haematology/Chemistry': 'false',
      Microbiology: 'false',
      Serology: 'false',
    })
    for (const name of ['Director hub', 'Departments', 'Audit log']) {
      expect(within(nav).getByRole('link', { name })).toBeVisible()
    }

    await userEvent
      .setup()
      .click(within(screen.getByRole('main')).getByRole('link', { name: 'Results, Serology' }))
    await waitFor(() => expect(router.state.location.pathname).toBe('/d/serology/results'))
    await screen.findByText('Results entered in Serology.')
    expect(expanded()).toEqual({
      'Haematology/Chemistry': 'false',
      Microbiology: 'false',
      Serology: 'true',
    })
    const serology = within(nav).getByRole('list', { name: 'Serology' })
    expect(within(serology).getByRole('link', { name: 'Results' })).toHaveAttribute(
      'aria-current',
      'page',
    )
    // The same shell: the navigation was never replaced.
    expect(document.body.contains(nav)).toBe(true)
    expect(navigation()).toBe(nav)
  })

  it('opens a group closed on a page again when Back returns to that page', async () => {
    asMe(DIRECTOR_WITH_MICRO)
    const { router } = renderRoute('/d/serology/results')
    await screen.findByText('Results entered in Serology.')
    const user = userEvent.setup()
    await user.click(navGroupButton('Serology'))
    expect(navGroupButton('Serology')).toHaveAttribute('aria-expanded', 'false')

    await user.click(within(navigation()).getByRole('link', { name: 'Departments' }))
    await screen.findByRole('heading', { level: 1, name: 'Departments' })
    expect(navGroupButton('Serology')).toHaveAttribute('aria-expanded', 'false')

    router.history.back()
    await waitFor(() => expect(router.state.location.pathname).toBe('/d/serology/results'))
    await screen.findByText('Results entered in Serology.')
    expect(navGroupButton('Serology')).toHaveAttribute('aria-expanded', 'true')
  })

  it('keeps open groups in memory only: only the session entry is in browser storage', async () => {
    asMe(DIRECTOR_WITH_MICRO)
    renderRoute('/departments')
    const user = userEvent.setup()
    await openNavGroup(user, 'Microbiology')
    await openNavGroup(user, 'Serology')
    await user.click(navGroupButton('Serology'))
    const keys = (storage: Storage) =>
      Array.from({ length: storage.length }, (_, index) => storage.key(index))
    expect(keys(window.sessionStorage)).toEqual(['nphrl.session'])
    expect(keys(window.localStorage)).toEqual([])
  })

  it('lists no Quality control under Microbiology, which has no QC, once the list has answered', async () => {
    const backend = asMe(DIRECTOR_WITH_MICRO)
    renderRoute('/departments')
    await screen.findByRole('heading', { level: 1, name: 'Departments' })
    const user = userEvent.setup()
    await openNavGroup(user, 'Microbiology')
    await waitFor(() => expect(linksOf('Microbiology')).toEqual(['Dashboard', 'Results']))
    expect(departmentRequests(backend)).toBe(1)
    await openNavGroup(user, 'Haematology/Chemistry')
    await openNavGroup(user, 'Serology')
    expect(linksOf('Haematology/Chemistry')).toEqual(['Dashboard', 'Results', 'Quality control'])
    expect(linksOf('Serology')).toEqual(['Dashboard', 'Results', 'Quality control'])
  })

  it('follows QC_READ alone while the departments list is on its way', async () => {
    const backend = asMe(DIRECTOR_WITH_MICRO)
    backend.network.departments.push('hold')
    renderRoute('/departments')
    await screen.findByRole('heading', { level: 1, name: 'Departments' })
    await openNavGroup(userEvent.setup(), 'Microbiology')
    await waitFor(() => expect(departmentRequests(backend)).toBe(1))
    expect(linksOf('Microbiology')).toEqual(['Dashboard', 'Results', 'Quality control'])

    backend.release()
    await waitFor(() => expect(linksOf('Microbiology')).toEqual(['Dashboard', 'Results']))
  })

  it('follows QC_READ alone when the departments list is refused', async () => {
    const backend = asMe(DIRECTOR_WITH_MICRO)
    let refused = 0
    vi.stubGlobal('fetch', async (input: RequestInfo | URL) => {
      const request = input instanceof Request ? input : new Request(input)
      if (new URL(request.url).pathname === '/api/v1/departments') {
        refused += 1
        return jsonResponse(403, problem(403, 'Forbidden'))
      }
      return backend.fetch(request)
    })
    renderRoute('/departments')
    await screen.findByRole('heading', { level: 1, name: 'Departments' })
    await waitFor(() => expect(refused).toBe(1))
    const user = userEvent.setup()
    for (const name of DEPARTMENTS) {
      await openNavGroup(user, name)
      expect(linksOf(name)).toEqual(['Dashboard', 'Results', 'Quality control'])
    }
    expect(refused).toBe(1)
  })

  it('gives the Admin no Microbiology, not even with both department groups open', async () => {
    asMe(ME_FIXTURES.admin)
    renderRoute('/departments')
    await screen.findByRole('heading', { level: 1, name: 'Departments' })
    const nav = navigation()
    expect(
      within(nav)
        .getAllByRole('heading')
        .map((heading) => heading.textContent),
    ).toEqual(['Overview', 'Haematology/Chemistry', 'Serology', 'Administration'])
    await openAllNavGroups(userEvent.setup())
    expect(within(nav).getAllByRole('button', { expanded: true })).toHaveLength(2)
    expect(within(nav).queryByRole('button', { name: 'Microbiology' })).toBeNull()
    expect(within(nav).queryByRole('heading', { name: 'Microbiology' })).toBeNull()
    expect(nav).not.toHaveTextContent('Microbiology')
    expect(
      within(nav)
        .getAllByRole('link')
        .filter((link) => link.getAttribute('href')?.startsWith('/d/micro')),
    ).toEqual([])
  })

  it.each([
    ['haemchem.head', ME_FIXTURES['haemchem.head'], 'haem-chem', 'Haematology/Chemistry'],
    ['haemchem.entry', ME_FIXTURES['haemchem.entry'], 'haem-chem', 'Haematology/Chemistry'],
    ['serology.head', ME_FIXTURES['serology.head'], 'serology', 'Serology'],
    ['serology.entry', ME_FIXTURES['serology.entry'], 'serology', 'Serology'],
    ['micro.head', MICRO_HEAD, 'micro', 'Microbiology'],
  ] as const)(
    'shows %s its one department as before: heading and links, no button',
    async (_login, me, code, name) => {
      const backend = asMe(me)
      // The departments list is held, so the link is checked before and after its answer.
      backend.network.departments.push('hold')
      const { queryClient } = renderRoute(`/d/${code}/results`)
      const nav = await screen.findByRole('navigation', { name: 'Main navigation' })
      await waitFor(() => expect(departmentRequests(backend)).toBe(1))
      expect(within(nav).queryAllByRole('button')).toEqual([])
      expect(within(nav).getByRole('heading', { level: 2, name })).toBeVisible()
      const list = within(nav).getByRole('list', { name })
      expect(list).toBeVisible()
      // While the list is on its way, QC_READ alone decides.
      expect(within(list).getByRole('link', { name: 'Quality control' })).toBeVisible()

      backend.release()
      await waitFor(() =>
        expect(queryClient.getQueryState(['department-list'])?.status).toBe('success'),
      )
      // Let the layout render with the answer before looking again.
      await act(() => new Promise((resolve) => setTimeout(resolve, 50)))
      await screen.findByText(`Results entered in ${name}.`)
      expect(within(list).getByRole('link', { current: 'page' })).toHaveAttribute(
        'href',
        `/d/${code}/results`,
      )
      if (code === 'micro') {
        expect(within(list).queryByRole('link', { name: 'Quality control' })).toBeNull()
      } else {
        // A department with QC keeps its link once the list has answered.
        expect(within(list).getByRole('link', { name: 'Quality control' })).toBeVisible()
      }
      expect(departmentRequests(backend)).toBe(1)
    },
  )
})
