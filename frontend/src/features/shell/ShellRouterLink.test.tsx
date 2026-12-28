import { onlineManager } from '@tanstack/react-query'
import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import type { Me } from '@/api/auth'
import { notificationSummaryQueryOptions } from '@/api/notifications'
import { qcAlert, stubAlertsBackend } from '@/test/alertsBackend'
import { stubDashboardBackend } from '@/test/dashboardBackend'
import { jsonResponse, resetSession, sentRequests, signIn } from '@/test/fakeApi'
import { clearEntryMemory } from '@/features/forms/entryMemory'
import {
  configuredDepartments,
  resultFixture,
  sampleFixture,
  stubEntryBackend,
} from '@/test/entryBackend'
import { ME_FIXTURES } from '@/test/meFixtures'
import { navigation, openNavGroup } from '@/test/navigation'
import { renderRoute } from '@/test/renderRoute'

import { isCurrentPage, isEntryFormPage } from './currentPage'

/*
 * A navigation link to the page already shown asks for the page's data again
 * (S3.6, found in S3.7): without navigating, so the URL, scroll, focus and any
 * typed values stay; never on an entry form.
 */

const HOUR = 60 * 60_000

/** A glucose result received an hour ago, inside the default 30 days. */
function recentResult(id: string, accessionNo: string) {
  const received = new Date(Date.now() - HOUR)
  return resultFixture({
    id: `0193a1b2-0000-7000-8000-${id.padStart(12, '0')}`,
    accessionNo,
    receivedAt: received.toISOString(),
    enteredAt: received.toISOString(),
    releasedAt: received.toISOString(),
  })
}

function asMe(me: Me, results = [recentResult('1', 'NPHRL-261127-0001')]) {
  const backend = stubEntryBackend({ me, results, samples: [sampleFixture()] })
  signIn(`test-token-${me.username}`)
  return backend
}

/** GET requests sent to one API path so far. */
function requestsTo(backend: ReturnType<typeof stubEntryBackend>, path: string | RegExp): number {
  return sentRequests(backend.fetch).filter((request) => {
    const pathname = new URL(request.url).pathname
    return (
      request.method === 'GET' &&
      (typeof path === 'string' ? pathname === path : path.test(pathname))
    )
  }).length
}

/** Let any request a click might have started leave (and answer). */
async function quiet() {
  await act(() => new Promise((resolve) => setTimeout(resolve, 100)))
}

function currentLink(): HTMLElement {
  return within(navigation()).getByRole('link', { current: 'page' })
}

/** The header's link to the alerts page ("Alerts, 2 open"). */
function headerAlertsLink(): HTMLElement {
  return within(screen.getByRole('banner')).getByRole('link', { name: /^Alerts/ })
}

describe('a navigation link to the page already shown', () => {
  beforeEach(() => {
    resetSession()
    clearEntryMemory()
  })
  afterEach(() => {
    resetSession()
    clearEntryMemory()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('asks for the page’s data again on each click, keeping the URL and the rows on screen', async () => {
    const backend = asMe(ME_FIXTURES['haemchem.entry'])
    const { router } = renderRoute('/d/haem-chem/results?range=90d&size=25')
    expect(await screen.findByText('NPHRL-261127-0001')).toBeVisible()
    await quiet()
    expect(requestsTo(backend, '/api/v1/results')).toBe(1)
    const user = userEvent.setup()
    const link = currentLink()
    expect(link).toHaveAccessibleName('Results')
    expect(link).toHaveAttribute('href', '/d/haem-chem/results')

    // Another user saves a result meanwhile; the answer is held so the screen can be checked.
    backend.results.push(recentResult('2', 'NPHRL-261127-0002'))
    backend.network.results.push('hold')
    await user.click(link)
    await waitFor(() => expect(requestsTo(backend, '/api/v1/results')).toBe(2))
    // The rows already shown stay until the answer arrives: no blank, no loading frame.
    expect(screen.getByText('NPHRL-261127-0001')).toBeVisible()
    expect(screen.queryByText('Loading…')).not.toBeInTheDocument()
    expect(screen.queryByText('NPHRL-261127-0002')).not.toBeInTheDocument()

    backend.release()
    expect(await screen.findByText('NPHRL-261127-0002')).toBeVisible()
    await quiet()
    // Once per click, and the page's URL is the same (range and page size kept).
    expect(requestsTo(backend, '/api/v1/results')).toBe(2)
    expect(router.state.location.pathname).toBe('/d/haem-chem/results')
    expect(router.state.location.search).toEqual({ range: '90d', size: 25 })
    // The link stays a link, still marked as the current page.
    expect(currentLink()).toBe(link)
    expect(link).toHaveAttribute('aria-current', 'page')

    await user.click(link)
    await waitFor(() => expect(requestsTo(backend, '/api/v1/results')).toBe(3))
    await quiet()
    expect(requestsTo(backend, '/api/v1/results')).toBe(3)
    expect(router.state.location.search).toEqual({ range: '90d', size: 25 })
    // The request asked for the same range and page size as the page shows.
    const last = sentRequests(backend.fetch)
      .filter((request) => new URL(request.url).pathname === '/api/v1/results')
      .at(-1)!
    expect(new URL(last.url).searchParams.get('size')).toBe('25')
  })

  it('does the same from the keyboard, and the focus stays on the link', async () => {
    const backend = asMe(ME_FIXTURES['haemchem.entry'])
    renderRoute('/d/haem-chem/results')
    await screen.findByText('NPHRL-261127-0001')
    await quiet()
    expect(requestsTo(backend, '/api/v1/results')).toBe(1)
    const user = userEvent.setup()
    const link = currentLink()
    link.focus()

    await user.keyboard('{Enter}')
    await waitFor(() => expect(requestsTo(backend, '/api/v1/results')).toBe(2))
    await quiet()
    expect(requestsTo(backend, '/api/v1/results')).toBe(2)
    expect(link).toHaveFocus()
  })

  it('asks for nothing extra when the link leads to another page', async () => {
    const backend = asMe(ME_FIXTURES.director)
    const { router } = renderRoute('/departments')
    await screen.findByRole('heading', { level: 1, name: 'Departments' })
    await quiet()
    const me = requestsTo(backend, '/api/v1/me')
    const departments = requestsTo(backend, '/api/v1/departments')
    expect(departments).toBe(1)
    const user = userEvent.setup()

    const haemChem = await openNavGroup(user, 'Haematology/Chemistry')
    await user.click(within(haemChem).getByRole('link', { name: 'Results' }))
    await waitFor(() => expect(router.state.location.pathname).toBe('/d/haem-chem/results'))
    await screen.findByText('NPHRL-261127-0001')
    await quiet()
    // The shell's own queries, still within their 30 s, are not asked for again.
    expect(requestsTo(backend, '/api/v1/me')).toBe(me)
    expect(requestsTo(backend, '/api/v1/departments')).toBe(departments)
    expect(requestsTo(backend, '/api/v1/results')).toBe(1)

    // The same link again, now to the page shown: the active queries are asked for once more.
    await user.click(within(haemChem).getByRole('link', { name: 'Results' }))
    await waitFor(() => expect(requestsTo(backend, '/api/v1/results')).toBe(2))
    await quiet()
    expect(requestsTo(backend, '/api/v1/departments')).toBe(departments + 1)
  })

  it('leaves an entry form as it is: typed values, URL and its data untouched', async () => {
    const backend = asMe(ME_FIXTURES['haemchem.entry'])
    const { router } = renderRoute('/d/haem-chem/results/new?test=glucose')
    await screen.findByRole('heading', { level: 1, name: 'Enter result' })
    const glucose = await screen.findByRole('textbox', { name: 'Glucose (mmol/L)' })
    await waitFor(() => expect(glucose).toBeEnabled())
    const user = userEvent.setup()
    await user.type(screen.getByRole('textbox', { name: 'Accession number' }), 'NPHRL-261118-0001')
    await user.type(glucose, '7.2')
    await quiet()
    const before = {
      tests: requestsTo(backend, /\/tests$/),
      schema: requestsTo(backend, /\/form-schema$/),
      departments: requestsTo(backend, '/api/v1/departments'),
      me: requestsTo(backend, '/api/v1/me'),
    }
    const link = currentLink()
    expect(link).toHaveAccessibleName('Enter result')

    await user.click(link)
    await quiet()
    link.focus()
    await user.keyboard('{Enter}')
    await quiet()

    expect(router.state.location.pathname).toBe('/d/haem-chem/results/new')
    expect(router.state.location.search).toEqual({ test: 'glucose' })
    expect(screen.getByRole('textbox', { name: 'Accession number' })).toHaveValue(
      'NPHRL-261118-0001',
    )
    expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toBe(glucose)
    expect(glucose).toHaveValue('7.2')
    expect({
      tests: requestsTo(backend, /\/tests$/),
      schema: requestsTo(backend, /\/form-schema$/),
      departments: requestsTo(backend, '/api/v1/departments'),
      me: requestsTo(backend, '/api/v1/me'),
    }).toEqual(before)
    // Nothing was sent to be saved.
    expect(backend.creates).toEqual([])
  })
})

/*
 * M1.4 (C17): the refresh is announced through the shell's polite live region
 * ("Page refreshed"), once its answers are back; a click with Ctrl or Shift
 * keeps the browser's behaviour; the header's Alerts link does the same as the
 * navigation's; rapid clicks keep one refresh in flight.
 */

const REFRESHED = 'Page refreshed'

/** The shell's polite live region: always in the page, inside the header, outside `<main>`. */
function shellAnnouncer(): HTMLElement {
  const region = document.querySelector<HTMLElement>('[data-slot="shell-announcement"]')
  expect(region, 'the shell has a polite live region').not.toBeNull()
  return region!
}

/**
 * Every node added to the shell's live region that reads "Page refreshed". A screen reader
 * announces what is added to a polite region, so each announcement must be a new node: the
 * same text left in place, or a text node changed to the same words, would not be read again.
 */
function watchAnnouncements() {
  const region = shellAnnouncer()
  const made: Node[] = []
  const observer = new MutationObserver((records) => {
    for (const record of records) {
      for (const node of record.addedNodes) {
        if (node.textContent === REFRESHED) made.push(node)
      }
    }
  })
  observer.observe(region, { childList: true, subtree: true })
  return { made, stop: () => observer.disconnect() }
}

/** Whether the default of each click on a link was prevented (the browser's own action kept or not). */
function watchClickDefaults() {
  const prevented: boolean[] = []
  // On the document, after React's own handlers (on the root) have run. jsdom cannot open a new
  // tab or window, so the browser's action is stopped here once it has been recorded.
  const listener = (event: MouseEvent) => {
    if (!(event.target instanceof Element) || !event.target.closest('a')) return
    prevented.push(event.defaultPrevented)
    event.preventDefault()
  }
  document.addEventListener('click', listener)
  return { prevented, stop: () => document.removeEventListener('click', listener) }
}

describe('the announcement of a same-page refresh, and the navigation edge cases (M1.4)', () => {
  beforeEach(() => {
    resetSession()
    clearEntryMemory()
  })
  afterEach(() => {
    resetSession()
    clearEntryMemory()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('says “Page refreshed” once the answers are back, again on the next refresh, and leaves the focus on the link', async () => {
    const backend = asMe(ME_FIXTURES['haemchem.entry'])
    renderRoute('/d/haem-chem/results?range=90d')
    await screen.findByText('NPHRL-261127-0001')
    await quiet()
    const region = shellAnnouncer()
    // A polite region of its own, in the header, never inside the page's content.
    expect(region).toHaveAttribute('aria-live', 'polite')
    expect(region).toHaveAttribute('aria-atomic', 'true')
    expect(region).toHaveClass('sr-only')
    expect(screen.getByRole('banner')).toContainElement(region)
    expect(document.getElementById('main-content')).not.toContainElement(region)
    expect(region).toHaveTextContent('')
    const announcements = watchAnnouncements()
    const user = userEvent.setup()
    const link = currentLink()

    // Not at the click: only once the page's answers are back.
    backend.network.results.push('hold')
    await user.click(link)
    await waitFor(() => expect(requestsTo(backend, '/api/v1/results')).toBe(2))
    await quiet()
    expect(region).toHaveTextContent('')
    expect(announcements.made).toHaveLength(0)

    backend.release()
    await waitFor(() => expect(region).toHaveTextContent(REFRESHED))
    expect(announcements.made).toHaveLength(1)
    // The announcement moves nothing: the focus stays on the link, not on <main>.
    expect(link).toHaveFocus()

    // The same words again, from the keyboard: a new node, so it is read out again.
    await user.keyboard('{Enter}')
    await waitFor(() => expect(requestsTo(backend, '/api/v1/results')).toBe(3))
    await waitFor(() => expect(announcements.made).toHaveLength(2))
    expect(announcements.made[1]).not.toBe(announcements.made[0])
    expect(region.textContent).toBe(REFRESHED)
    expect(link).toHaveFocus()
    announcements.stop()
  })

  it('says nothing on a navigation to another page or on an entry form, and is cleared when the page changes', async () => {
    const backend = asMe(ME_FIXTURES['haemchem.entry'])
    const { router } = renderRoute('/d/haem-chem/results')
    await screen.findByText('NPHRL-261127-0001')
    await quiet()
    const region = shellAnnouncer()
    const user = userEvent.setup()

    await user.click(currentLink())
    await waitFor(() => expect(region).toHaveTextContent(REFRESHED))
    const announcements = watchAnnouncements()

    // An ordinary navigation: the old words leave the region, and nothing new is said.
    await user.click(within(navigation()).getByRole('link', { name: 'Enter result' }))
    await waitFor(() => expect(router.state.location.pathname).toBe('/d/haem-chem/results/new'))
    await screen.findByRole('heading', { level: 1, name: 'Enter result' })
    await quiet()
    expect(region).toHaveTextContent('')

    // The current link on an entry form refreshes nothing, so it says nothing.
    await user.click(currentLink())
    await quiet()
    expect(region).toHaveTextContent('')

    // Back to the results page by its link: a navigation, so the earlier words do not come back.
    const before = requestsTo(backend, '/api/v1/results')
    await user.click(within(navigation()).getByRole('link', { name: 'Results' }))
    await waitFor(() => expect(router.state.location.pathname).toBe('/d/haem-chem/results'))
    await screen.findByText('NPHRL-261127-0001')
    await quiet()
    expect(requestsTo(backend, '/api/v1/results')).toBeGreaterThanOrEqual(before)
    expect(region).toHaveTextContent('')
    expect(announcements.made).toHaveLength(0)
    announcements.stop()
  })

  it('keeps the browser’s behaviour for a Ctrl or Shift click: no refresh, no announcement', async () => {
    const backend = asMe(ME_FIXTURES['haemchem.entry'])
    const { router } = renderRoute('/d/haem-chem/results?range=90d&size=25')
    await screen.findByText('NPHRL-261127-0001')
    await quiet()
    const region = shellAnnouncer()
    const announcements = watchAnnouncements()
    const defaults = watchClickDefaults()
    const user = userEvent.setup()
    const requests = sentRequests(backend.fetch).length

    for (const key of ['Control', 'Shift']) {
      // The link to the page shown, and a link to another page.
      for (const link of [
        currentLink(),
        within(navigation()).getByRole('link', { name: 'Enter result' }),
      ]) {
        await user.keyboard(`{${key}>}`)
        await user.click(link)
        await user.keyboard(`{/${key}}`)
        await quiet()
      }
    }

    // Each click left its default alone: the browser opens the link in a new tab or window.
    expect(defaults.prevented).toEqual([false, false, false, false])
    // This page stays as it was: nothing asked for, no navigation, nothing said.
    expect(sentRequests(backend.fetch)).toHaveLength(requests)
    expect(router.state.location.pathname).toBe('/d/haem-chem/results')
    expect(router.state.location.search).toEqual({ range: '90d', size: 25 })
    expect(region).toHaveTextContent('')
    expect(announcements.made).toHaveLength(0)
    defaults.stop()
    announcements.stop()
  })

  it('the header’s Alerts link: a navigation from another page, a refresh with the announcement on the alerts page', async () => {
    const backend = stubAlertsBackend({
      me: ME_FIXTURES.director,
      alerts: [qcAlert(1), qcAlert(2)],
      // The departments list the shell and the Departments page read (the alerts fake has none).
      intercept: (request) =>
        new URL(request.url).pathname === '/api/v1/departments' && request.method === 'GET'
          ? jsonResponse(200, configuredDepartments(ME_FIXTURES.director))
          : undefined,
    })
    signIn('test-token-director')
    const { router } = renderRoute('/departments')
    await screen.findByRole('heading', { level: 1, name: 'Departments' })
    await waitFor(() => expect(headerAlertsLink()).toHaveTextContent('Alerts (2)'))
    await quiet()
    const region = shellAnnouncer()
    const announcements = watchAnnouncements()
    const user = userEvent.setup()
    expect(headerAlertsLink()).not.toHaveAttribute('aria-current')

    // From another page: an ordinary navigation, nothing said.
    await user.click(headerAlertsLink())
    await waitFor(() => expect(router.state.location.pathname).toBe('/alerts'))
    await screen.findByRole('table', { name: /newest first\.$/ })
    await quiet()
    expect(region).toHaveTextContent('')
    expect(backend.requests('/api/v1/notifications')).toHaveLength(1)
    const search = router.state.location.search
    const link = headerAlertsLink()
    expect(link).toHaveAttribute('aria-current', 'page')

    // On the alerts page: the list and the count are asked for again, the URL stays, and it is said.
    const counts = backend.requests('/api/v1/notifications/summary').length
    await user.click(link)
    await waitFor(() => expect(backend.requests('/api/v1/notifications')).toHaveLength(2))
    await waitFor(() => expect(region).toHaveTextContent(REFRESHED))
    expect(backend.requests('/api/v1/notifications/summary').length).toBeGreaterThan(counts)
    expect(router.state.location.pathname).toBe('/alerts')
    expect(router.state.location.search).toEqual(search)
    expect(link).toHaveAttribute('aria-current', 'page')
    expect(link).toHaveFocus()
    expect(announcements.made).toHaveLength(1)
    announcements.stop()
  })

  it('keeps one refresh in flight however fast the link is clicked, and says it once', async () => {
    const backend = asMe(ME_FIXTURES['haemchem.entry'])
    renderRoute('/d/haem-chem/results')
    await screen.findByText('NPHRL-261127-0001')
    await quiet()
    const region = shellAnnouncer()
    const announcements = watchAnnouncements()
    const user = userEvent.setup()
    const link = currentLink()

    backend.network.results.push('hold')
    await user.click(link)
    await user.click(link)
    await user.click(link)
    link.focus()
    await user.keyboard('{Enter}')
    await waitFor(() => expect(requestsTo(backend, '/api/v1/results')).toBe(2))
    await quiet()
    // The first refresh is neither cancelled nor started again: one request, still held.
    expect(requestsTo(backend, '/api/v1/results')).toBe(2)
    expect(region).toHaveTextContent('')

    backend.release()
    await waitFor(() => expect(region).toHaveTextContent(REFRESHED))
    await quiet()
    expect(requestsTo(backend, '/api/v1/results')).toBe(2)
    expect(announcements.made).toHaveLength(1)

    // Once it is back, the next click refreshes again.
    await user.click(link)
    await waitFor(() => expect(requestsTo(backend, '/api/v1/results')).toBe(3))
    await waitFor(() => expect(announcements.made).toHaveLength(2))
    announcements.stop()
  })

  it('says nothing when the refresh fails: the page’s own notice speaks for it', async () => {
    const backend = asMe(ME_FIXTURES['haemchem.entry'])
    renderRoute('/d/haem-chem/results')
    await screen.findByText('NPHRL-261127-0001')
    await quiet()
    const region = shellAnnouncer()
    const announcements = watchAnnouncements()
    const user = userEvent.setup()

    // The request and its one retry both fail.
    backend.network.results.push('lose-request', 'lose-request')
    await user.click(currentLink())
    await waitFor(() => expect(requestsTo(backend, '/api/v1/results')).toBe(3), { timeout: 4000 })
    // The page says so itself, in its own alert.
    expect(await screen.findByRole('alert')).toHaveTextContent('Results could not be loaded.')
    await quiet()
    expect(region).toHaveTextContent('')
    expect(announcements.made).toHaveLength(0)
    announcements.stop()
  })
})

/*
 * M1.4, review round 1: "Page refreshed" only after a real refresh of what is on screen. Not
 * offline (paused requests), not after a cancelled refresh that put the old data back, not
 * when the range, the tab or the navigation changed before the answers came, and never from
 * a request that was already on its way before the click.
 */

/**
 * A dashboard for `me` whose `GET /departments/{code}/dashboard` can be held (`hold.dashboard`
 * requests from now on), with the departments list the shell reads (the dashboard fake has none).
 */
function dashboardWithHolds(me: Me) {
  const backend = stubDashboardBackend({ me, now: new Date() })
  const held: (() => void)[] = []
  const hold = { dashboard: 0 }
  /** The search of every dashboard request, in the order sent. */
  const dashboards: string[] = []
  const fetch = vi.fn(async (input: RequestInfo | URL) => {
    const request = input instanceof Request ? input : new Request(input)
    const url = new URL(request.url)
    if (url.pathname === '/api/v1/departments' && request.method === 'GET') {
      return jsonResponse(200, configuredDepartments(me))
    }
    if (url.pathname.endsWith('/dashboard')) {
      dashboards.push(url.search)
      if (hold.dashboard > 0) {
        hold.dashboard -= 1
        await new Promise<void>((resolve) => held.push(resolve))
      }
    }
    return backend(request)
  })
  vi.stubGlobal('fetch', fetch)
  signIn(`test-token-${me.username}`)
  return { dashboards, hold, release: () => held.shift()?.() }
}

describe('"Page refreshed" only after a real refresh of what is on screen (M1.4, review round 1)', () => {
  beforeAll(async () => {
    // The dashboard and the chart wrapper load on first use; once here, not within a test's timeout.
    await import('@/components/charts/EChart')
    await import('@/features/dashboard/DashboardPage')
  }, 60_000)
  beforeEach(() => {
    resetSession()
    clearEntryMemory()
  })
  afterEach(() => {
    onlineManager.setOnline(true)
    resetSession()
    clearEntryMemory()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('says nothing offline: no answer came back', async () => {
    const backend = asMe(ME_FIXTURES['haemchem.entry'])
    renderRoute('/d/haem-chem/results')
    await screen.findByText('NPHRL-261127-0001')
    await quiet()
    const region = shellAnnouncer()
    const announcements = watchAnnouncements()
    const user = userEvent.setup()
    const requests = sentRequests(backend.fetch).length

    act(() => onlineManager.setOnline(false))
    await user.click(currentLink())
    await quiet()
    await quiet()
    await quiet()
    // The refresh waits for the network: nothing was sent, so nothing can be said.
    expect(sentRequests(backend.fetch)).toHaveLength(requests)
    expect(region).toHaveTextContent('')
    expect(announcements.made).toHaveLength(0)
    expect(screen.getByText('NPHRL-261127-0001')).toBeVisible()
    announcements.stop()
  })

  it('says nothing when the refresh is cancelled part-way and the old data is put back', async () => {
    const backend = asMe(ME_FIXTURES['haemchem.entry'])
    const { queryClient } = renderRoute('/d/haem-chem/results')
    await screen.findByText('NPHRL-261127-0001')
    await quiet()
    const region = shellAnnouncer()
    const announcements = watchAnnouncements()
    const user = userEvent.setup()

    backend.network.results.push('hold')
    await user.click(currentLink())
    await waitFor(() => expect(requestsTo(backend, '/api/v1/results')).toBe(2))
    await quiet()
    // Cancelled with the library's default (revert): the results keep their earlier answer.
    await act(() => queryClient.cancelQueries())
    await quiet()
    backend.release()
    await quiet()
    expect(screen.getByText('NPHRL-261127-0001')).toBeVisible()
    expect(region).toHaveTextContent('')
    expect(announcements.made).toHaveLength(0)
    announcements.stop()
  })

  it('a held refresh on a dashboard, then another range: the old words go and nothing is said for the first refresh', async () => {
    const backend = dashboardWithHolds(ME_FIXTURES['haemchem.entry'])
    const { router } = renderRoute('/d/haem-chem?range=30d')
    await screen.findByRole('heading', { level: 1, name: / dashboard$/ }, { timeout: 5_000 })
    await waitFor(() => expect(backend.dashboards).toHaveLength(1))
    await quiet()
    await quiet()
    const region = shellAnnouncer()
    const user = userEvent.setup()
    const link = currentLink()

    // A first refresh, completed: said.
    await user.click(link)
    await waitFor(() => expect(region).toHaveTextContent(REFRESHED))
    const announcements = watchAnnouncements()

    // A second refresh, held; then the 7-day range before its answer arrives.
    backend.hold.dashboard = 1
    const before = backend.dashboards.length
    await user.click(link)
    await waitFor(() => expect(backend.dashboards).toHaveLength(before + 1))
    await user.click(screen.getByRole('button', { name: '7 days' }))
    await waitFor(() => expect(router.state.location.search).toMatchObject({ range: '7d' }))
    // The earlier "Page refreshed" belonged to the 30-day figures: gone at once.
    expect(region).toHaveTextContent('')
    await waitFor(() => expect(backend.dashboards).toHaveLength(before + 2))
    await quiet()

    // The first refresh's answer arrives last: it describes figures no longer shown.
    backend.release()
    await quiet()
    await quiet()
    expect(region).toHaveTextContent('')
    expect(announcements.made).toHaveLength(0)
    announcements.stop()
  })

  it('a held refresh on the alerts page, then the other tab: the old words go and nothing is said for the first refresh', async () => {
    const control = { hold: false }
    const held: (() => void)[] = []
    const backend = stubAlertsBackend({
      me: ME_FIXTURES.director,
      alerts: [qcAlert(1), qcAlert(2)],
      intercept: async (request) => {
        const url = new URL(request.url)
        if (url.pathname === '/api/v1/departments' && request.method === 'GET') {
          return jsonResponse(200, configuredDepartments(ME_FIXTURES.director))
        }
        if (url.pathname === '/api/v1/notifications' && control.hold) {
          control.hold = false
          await new Promise<void>((resolve) => held.push(resolve))
        }
        return undefined
      },
    })
    signIn('test-token-director')
    const { router } = renderRoute('/alerts')
    await screen.findByRole('table', { name: /newest first\.$/ })
    await quiet()
    const region = shellAnnouncer()
    const user = userEvent.setup()
    const link = headerAlertsLink()

    await user.click(link)
    await waitFor(() => expect(region).toHaveTextContent(REFRESHED))
    const announcements = watchAnnouncements()

    control.hold = true
    const before = backend.requests('/api/v1/notifications').length
    await user.click(link)
    await waitFor(() => expect(backend.requests('/api/v1/notifications')).toHaveLength(before + 1))
    await user.click(screen.getByRole('tab', { name: 'All' }))
    await waitFor(() => expect(router.state.location.search).toMatchObject({ state: 'all' }))
    // The earlier "Page refreshed" belonged to the Open tab: gone at once.
    expect(region).toHaveTextContent('')
    await waitFor(() =>
      expect(screen.getByRole('tab', { name: 'All' })).toHaveAttribute('aria-selected', 'true'),
    )
    await quiet()

    held.shift()?.()
    await quiet()
    await quiet()
    expect(region).toHaveTextContent('')
    expect(announcements.made).toHaveLength(0)
    announcements.stop()
  })

  it('a held refresh, then away and back to the same address before it ends: nothing is said for it', async () => {
    const backend = asMe(ME_FIXTURES['haemchem.entry'])
    const { router } = renderRoute('/d/haem-chem/results')
    await screen.findByText('NPHRL-261127-0001')
    await quiet()
    const region = shellAnnouncer()
    const announcements = watchAnnouncements()
    const user = userEvent.setup()
    const href = router.state.location.href

    // The shell's departments list is held: the shell stays on screen, so leaving the results
    // page does not cancel this request (a page's own request is cancelled when it unmounts).
    const departments = requestsTo(backend, '/api/v1/departments')
    backend.network.departments.push('hold')
    await user.click(currentLink())
    await waitFor(() => expect(requestsTo(backend, '/api/v1/departments')).toBe(departments + 1))
    await waitFor(() => expect(requestsTo(backend, '/api/v1/results')).toBe(2))
    await user.click(within(navigation()).getByRole('link', { name: 'Enter result' }))
    await screen.findByRole('heading', { level: 1, name: 'Enter result' })
    await user.click(within(navigation()).getByRole('link', { name: 'Results' }))
    await waitFor(() => expect(router.state.location.pathname).toBe('/d/haem-chem/results'))
    // The same address as when the refresh began.
    expect(router.state.location.href).toBe(href)
    await quiet()

    backend.release()
    await screen.findByText('NPHRL-261127-0001')
    await quiet()
    await quiet()
    expect(region).toHaveTextContent('')
    expect(announcements.made).toHaveLength(0)

    // A refresh made on this visit is said as usual.
    await user.click(currentLink())
    await waitFor(() => expect(announcements.made).toHaveLength(1))
    announcements.stop()
  })

  it('a request already on its way before the click is not reused: a new one is sent, and the newer figures are on screen when it is said', async () => {
    const backend = asMe(ME_FIXTURES['haemchem.entry'])
    const { queryClient } = renderRoute('/d/haem-chem/results')
    await screen.findByText('NPHRL-261127-0001')
    await quiet()
    const region = shellAnnouncer()
    const user = userEvent.setup()
    // At the moment the announcement is added, whether the newer row is on screen.
    const newerShownWhenSaid: boolean[] = []
    const observer = new MutationObserver((records) => {
      for (const record of records) {
        for (const node of record.addedNodes) {
          if (node.textContent === REFRESHED) {
            newerShownWhenSaid.push(screen.queryByText('NPHRL-261127-0002') !== null)
          }
        }
      }
    })
    observer.observe(region, { childList: true, subtree: true })

    // A background refetch (as a poll would) leaves and is held, its answer read before the save.
    backend.network.results.push('hold')
    void queryClient.refetchQueries({ type: 'active' })
    await waitFor(() => expect(requestsTo(backend, '/api/v1/results')).toBe(2))
    await quiet()
    // Another user saves a result meanwhile.
    backend.results.push(recentResult('2', 'NPHRL-261127-0002'))

    await user.click(currentLink())
    // The click sends its own request, which reads the new result.
    await waitFor(() => expect(requestsTo(backend, '/api/v1/results')).toBe(3))
    expect(await screen.findByText('NPHRL-261127-0002')).toBeVisible()
    await waitFor(() => expect(region).toHaveTextContent(REFRESHED))
    expect(newerShownWhenSaid).toEqual([true])

    // The old request's late answer changes nothing.
    backend.release()
    await quiet()
    expect(screen.getByText('NPHRL-261127-0002')).toBeVisible()
    expect(newerShownWhenSaid).toEqual([true])
    observer.disconnect()
  })
})

/*
 * M1.4, review round 2: a refresh can itself enable or mount queries (the results page asks for
 * its rows only once the test list has loaded). "Page refreshed" waits until everything the
 * screen then needs has answered, says nothing if any of it fails, and a query that polls can
 * neither hold it up for ever nor say it again by itself.
 */

/**
 * How many of the query cache's listeners are a refresh's wait (`watchUntilSettled` listens
 * with its function `restartQuiet`). Others listen too (the page-ready marker), so the wait's
 * own listener is counted: present while it waits, gone once it ends.
 */
function cacheListeners(queryClient: ReturnType<typeof renderRoute>['queryClient']): number {
  const { listeners } = queryClient.getQueryCache() as unknown as { listeners: Set<() => void> }
  return [...listeners].filter((listener) => listener.name === 'restartQuiet').length
}

/**
 * Records, for each "Page refreshed" added to the shell's region, whether `text` was on screen
 * at that moment and whether "Loading results…" was.
 */
function watchWhatWasShown(text: string) {
  const said: { shown: boolean; loading: boolean }[] = []
  const observer = new MutationObserver((records) => {
    for (const record of records) {
      for (const node of record.addedNodes) {
        if (node.textContent === REFRESHED) {
          said.push({
            shown: screen.queryByText(text) !== null,
            loading: screen.queryByText('Loading results…') !== null,
          })
        }
      }
    }
  })
  observer.observe(shellAnnouncer(), { childList: true, subtree: true })
  return { said, stop: () => observer.disconnect() }
}

/** The results page opened with its test list failed (the request and its one retry lost). */
async function resultsWithTestsFailed() {
  const backend = asMe(ME_FIXTURES['haemchem.entry'])
  backend.network.tests.push('lose-request', 'lose-request')
  const view = renderRoute('/d/haem-chem/results')
  expect(await screen.findByRole('alert', {}, { timeout: 5_000 })).toHaveTextContent(
    'Results could not be loaded.',
  )
  await quiet()
  // No rows were asked for: the results wait for the test list.
  expect(requestsTo(backend, '/api/v1/results')).toBe(0)
  return { backend, ...view }
}

describe('"Page refreshed" waits for what the refresh itself starts (M1.4, review round 2)', () => {
  beforeEach(() => {
    resetSession()
    clearEntryMemory()
  })
  afterEach(() => {
    resetSession()
    clearEntryMemory()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('a refresh that brings back the test list waits for the rows it then asks for, and says it once they are shown', async () => {
    const { backend, queryClient } = await resultsWithTestsFailed()
    const region = shellAnnouncer()
    const shown = watchWhatWasShown('NPHRL-261127-0001')
    const user = userEvent.setup()
    const listeners = cacheListeners(queryClient)

    // The refresh brings back the test list; the rows it then asks for are held.
    backend.network.results.push('hold')
    await user.click(currentLink())
    await waitFor(() => expect(requestsTo(backend, '/api/v1/results')).toBe(1))
    expect(await screen.findByText('Loading results…')).toBeVisible()
    await quiet()
    await quiet()
    await quiet()
    // Still loading: nothing said.
    expect(screen.getByText('Loading results…')).toBeVisible()
    expect(region).toHaveTextContent('')
    expect(shown.said).toEqual([])
    // The wait for the screen is listening while the rows are held.
    expect(cacheListeners(queryClient)).toBe(listeners + 1)

    backend.release()
    expect(await screen.findByText('NPHRL-261127-0001')).toBeVisible()
    await waitFor(() => expect(region).toHaveTextContent(REFRESHED))
    await quiet()
    await quiet()
    // Once, with the rows on screen and nothing loading.
    expect(shown.said).toEqual([{ shown: true, loading: false }])
    // Nothing of the refresh is left listening to the cache.
    expect(cacheListeners(queryClient)).toBe(listeners)
    shown.stop()
  })

  it('says nothing when the rows the refresh then asks for fail: the page’s own error shows', async () => {
    const { backend, queryClient } = await resultsWithTestsFailed()
    const region = shellAnnouncer()
    const announcements = watchAnnouncements()
    const user = userEvent.setup()
    const listeners = cacheListeners(queryClient)

    // The test list comes back; the rows it then asks for fail (the request and its one retry).
    backend.network.results.push('lose-request', 'lose-request')
    await user.click(currentLink())
    await waitFor(() => expect(requestsTo(backend, '/api/v1/results')).toBe(2), {
      timeout: 5_000,
    })
    expect(await screen.findByRole('alert')).toHaveTextContent('Results could not be loaded.')
    await quiet()
    await quiet()
    await quiet()
    expect(region).toHaveTextContent('')
    expect(announcements.made).toHaveLength(0)
    expect(cacheListeners(queryClient)).toBe(listeners)
    announcements.stop()
  })

  it('with the header’s alert count polling: a refresh is said once, and a later poll says nothing', async () => {
    stubAlertsBackend({
      me: ME_FIXTURES.director,
      alerts: [qcAlert(1), qcAlert(2)],
      intercept: (request) =>
        new URL(request.url).pathname === '/api/v1/departments' && request.method === 'GET'
          ? jsonResponse(200, configuredDepartments(ME_FIXTURES.director))
          : undefined,
    })
    signIn('test-token-director')
    const { queryClient } = renderRoute('/alerts')
    await screen.findByRole('table', { name: /newest first\.$/ })
    await quiet()
    const region = shellAnnouncer()
    const announcements = watchAnnouncements()
    const user = userEvent.setup()
    const listeners = cacheListeners(queryClient)

    await user.click(headerAlertsLink())
    await waitFor(() => expect(region).toHaveTextContent(REFRESHED))
    await quiet()
    expect(announcements.made).toHaveLength(1)
    expect(cacheListeners(queryClient)).toBe(listeners)

    // The count's own poll (every minute; run here at once), twice: nothing more is said.
    for (let poll = 0; poll < 2; poll++) {
      await act(() =>
        queryClient.refetchQueries({ queryKey: notificationSummaryQueryOptions().queryKey }),
      )
      await quiet()
      await quiet()
    }
    expect(announcements.made).toHaveLength(1)
    announcements.stop()
  })

  it('a second click while the rows’ first load is on its way sends a new request; it is said only with the newer row (M1.4, review round 3)', async () => {
    const { backend } = await resultsWithTestsFailed()
    const region = shellAnnouncer()
    const shown = watchWhatWasShown('NPHRL-261127-0002')
    const user = userEvent.setup()

    // The first click brings back the test list; the rows' first load is held.
    backend.network.results.push('hold')
    await user.click(currentLink())
    await waitFor(() => expect(requestsTo(backend, '/api/v1/results')).toBe(1))
    expect(await screen.findByText('Loading results…')).toBeVisible()
    await quiet()

    // Another user saves a result; the held request was sent before it.
    backend.results.push(recentResult('2', 'NPHRL-261127-0002'))
    // From the second click on, any error notice on the page is noted (none may flash).
    const alerts: string[] = []
    const flashes = new MutationObserver(() => {
      for (const alert of screen.queryAllByRole('alert')) alerts.push(alert.textContent ?? '')
    })
    flashes.observe(document.body, { childList: true, subtree: true, characterData: true })
    await user.click(currentLink())
    // The second click sends its own request for the rows, which reads the new result.
    await waitFor(() => expect(requestsTo(backend, '/api/v1/results')).toBe(2))
    expect(await screen.findByText('NPHRL-261127-0002')).toBeVisible()
    await waitFor(() => expect(region).toHaveTextContent(REFRESHED))

    // The first request's late answer changes nothing.
    backend.release()
    await quiet()
    await quiet()
    expect(screen.getByText('NPHRL-261127-0002')).toBeVisible()
    // Said once, with the newer row on screen and nothing loading; no error notice at any time.
    expect(shown.said).toEqual([{ shown: true, loading: false }])
    expect(alerts).toEqual([])
    flashes.disconnect()
    shown.stop()
  })
})

describe('isCurrentPage and isEntryFormPage', () => {
  it.each([
    ['/d/serology', '/d/serology', true],
    ['/d/serology', '/d/serology/', true],
    ['/d/serology', '/d/serology/results', false],
    ['/d/serology/results', '/d/serology/results/0193a1b2-0000-7000-8000-0000000000aa', false],
    ['/alerts', '/alerts', true],
    ['/hub', '/departments', false],
  ])('link %s on %s: %s', (href, pathname, expected) => {
    expect(isCurrentPage(href, pathname)).toBe(expected)
  })

  it.each([
    ['/d/haem-chem/results/new', true],
    ['/d/serology/samples/new', true],
    ['/d/micro/results/new/', true],
    ['/d/haem-chem/qc/new', true],
    ['/d/haem-chem/results', false],
    ['/d/haem-chem/qc', false],
    ['/d/haem-chem/qc/GLU-L1-2611', false],
    ['/d/serology', false],
    ['/alerts', false],
    ['/hub', false],
  ])('%s is an entry form: %s', (pathname, expected) => {
    expect(isEntryFormPage(pathname)).toBe(expected)
  })
})
