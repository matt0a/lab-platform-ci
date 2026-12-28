import { act, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import type { Me } from '@/api/auth'
import { registrationKeys } from '@/api/entry'
import { MICRO_HEAD } from '@/test/amrBackend'
import { configuredDepartments } from '@/test/entryBackend'
import { jsonResponse, problem, resetSession, sentRequests, signIn } from '@/test/fakeApi'
import { ME_FIXTURES } from '@/test/meFixtures'
import { stubQcBackend } from '@/test/qcBackend'
import { renderRoute } from '@/test/renderRoute'

/*
 * The QC pages by address (M1.7, C7): a department with no QC configured
 * (Microbiology, S3.6a) gives "Page not found" at its QC addresses, read from
 * the same departments list (`GET /departments`) the navigation uses, so the
 * address and the navigation agree. Haem/Chem and Serology QC are unchanged.
 * While that list cannot be read, QC_READ alone decides, as in the navigation.
 */

const HOUR = 3_600_000
/** 18 Nov 2026, 12:00 in Guyana: the QC fake's last day. */
const NOW = new Date('2026-11-18T16:00:00Z')

/** A QC backend that also answers `GET /departments` as the API does (or as `departments` says). */
function asMe(
  me: Me,
  departments: () => Response = () => jsonResponse(200, configuredDepartments(me)),
) {
  const backend = stubQcBackend({
    me,
    answer: (request) =>
      new URL(request.url).pathname === '/api/v1/departments' ? departments() : undefined,
  })
  signIn(`test-token-${me.username}`, new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString())
  return backend
}

const qcRequests = (backend: ReturnType<typeof stubQcBackend>) =>
  sentRequests(backend).filter((request) => new URL(request.url).pathname.startsWith('/api/v1/qc/'))

const departmentListRequests = (backend: ReturnType<typeof stubQcBackend>) =>
  sentRequests(backend).filter((request) => new URL(request.url).pathname === '/api/v1/departments')

const notFoundHeading = () =>
  screen.findByRole('heading', { level: 1, name: 'Page not found' }, { timeout: 5_000 })

describe('QC addresses of a department with no QC configured (M1.7)', () => {
  beforeAll(async () => {
    await import('./QcRunsPage')
    await import('./QcRunEntryPage')
  }, 60_000)

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(NOW)
    resetSession()
  })
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  it.each([
    ['/d/micro/qc', 'the runs list'],
    ['/d/micro/qc/new', 'the QC run form'],
    ['/d/micro/qc/0190a5b2-0000-7000-8000-000000000001', 'a lot’s chart'],
  ])('%s (%s) shows "Page not found" for micro.head and asks nothing of QC', async (path) => {
    const backend = asMe(MICRO_HEAD)
    renderRoute(path)
    await notFoundHeading()
    expect(screen.getByRole('link', { name: 'Go to the home page' })).toBeVisible()
    expect(screen.queryByRole('heading', { level: 1, name: 'Quality control' })).toBeNull()
    expect(screen.queryByRole('heading', { level: 1, name: 'Enter QC run' })).toBeNull()
    // Inside the shell: the department's navigation is there, with no QC link (S3.6a).
    expect(screen.getByRole('link', { name: 'Dashboard' })).toBeVisible()
    expect(screen.queryByRole('link', { name: 'Quality control' })).toBeNull()
    expect(departmentListRequests(backend).length).toBeGreaterThan(0)
    expect(qcRequests(backend)).toEqual([])
  })

  it.each([
    ['haemchem.head', '/d/haem-chem/qc', 'Quality control'],
    ['serology.head', '/d/serology/qc', 'Quality control'],
    ['haemchem.entry', '/d/haem-chem/qc/new', 'Enter QC run'],
    ['serology.entry', '/d/serology/qc/new', 'Enter QC run'],
  ] as const)(
    '%s at %s: unchanged, the page opens with the departments list read',
    async (login, path, heading) => {
      const backend = asMe(ME_FIXTURES[login])
      renderRoute(path)
      await screen.findByRole('heading', { level: 1, name: heading }, { timeout: 5_000 })
      expect(screen.queryByRole('heading', { level: 1, name: 'Page not found' })).toBeNull()
      expect(departmentListRequests(backend).length).toBeGreaterThan(0)
    },
  )

  it('while the departments list cannot be read, QC_READ alone decides, as in the navigation', async () => {
    asMe(MICRO_HEAD, () => jsonResponse(403, problem(403, 'Forbidden')))
    renderRoute('/d/micro/qc')
    await screen.findByRole('heading', { level: 1, name: 'Quality control' }, { timeout: 5_000 })
    expect(screen.queryByRole('heading', { level: 1, name: 'Page not found' })).toBeNull()
  })
})

/*
 * After a failed refresh of the departments list (M1-U3 review round 1): the query keeps the
 * list read before (Microbiology without QC) but is in error. The navigation then no longer
 * trusts that list and offers "Quality control" by QC_READ alone; the guard must answer the same,
 * so the link it offers opens. Once a refresh succeeds again, both use the list once more.
 */
describe('QC addresses after a failed refresh of the departments list (M1-U3 review)', () => {
  beforeAll(async () => {
    await import('./QcRunsPage')
    await import('./QcRunEntryPage')
    await import('./LeveyJenningsPage')
  }, 60_000)

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(NOW)
    resetSession()
  })
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  /** Another QC address of Microbiology, where each case starts (not one of the targets). */
  const START = '/d/micro/qc/0190a5b2-0000-7000-8000-000000000002'
  const qcLink = () => screen.queryByRole('link', { name: 'Quality control' })

  /**
   * micro.head at START with the departments list read successfully (Microbiology without QC),
   * then one refresh of that list failing: the query in error, the old list still kept.
   */
  async function afterAFailedRefresh() {
    let listReadable = true
    const backend = asMe(MICRO_HEAD, () =>
      listReadable
        ? jsonResponse(200, configuredDepartments(MICRO_HEAD))
        : jsonResponse(500, problem(500, 'Internal Server Error')),
    )
    const view = renderRoute(START)
    await notFoundHeading()
    expect(qcLink()).toBeNull()
    expect(qcRequests(backend)).toEqual([])

    listReadable = false
    await act(() => view.queryClient.refetchQueries({ queryKey: registrationKeys.departments }))
    const state = view.queryClient.getQueryState(registrationKeys.departments)
    expect(state?.status).toBe('error')
    expect(state?.data).toEqual([expect.objectContaining({ code: 'micro', qcConfigured: false })])

    return {
      ...view,
      backend,
      user: userEvent.setup(),
      listReadableAgain: async () => {
        listReadable = true
        await act(() => view.queryClient.refetchQueries({ queryKey: registrationKeys.departments }))
        expect(view.queryClient.getQueryState(registrationKeys.departments)?.status).toBe('success')
      },
    }
  }

  it('the navigation offers "Quality control" and the link opens the runs list by QC_READ alone', async () => {
    const { backend, user } = await afterAFailedRefresh()
    // The navigation and the guard in one case: the offered link is the one that opens.
    const link = await screen.findByRole('link', { name: 'Quality control' }, { timeout: 5_000 })
    await user.click(link)
    await screen.findByRole('heading', { level: 1, name: 'Quality control' }, { timeout: 5_000 })
    expect(screen.queryByRole('heading', { level: 1, name: 'Page not found' })).toBeNull()
    expect(qcLink()).toBeVisible()
    await waitFor(() => expect(qcRequests(backend).length).toBeGreaterThan(0))
  }, 20_000)

  it.each([
    ['/d/micro/qc/new', 'the QC run form', 'Enter QC run'],
    ['/d/micro/qc/0190a5b2-0000-7000-8000-000000000001', 'a lot’s chart', null],
  ] as const)(
    '%s (%s) is reached by QC_READ alone too, with the link offered',
    async (path, _, heading) => {
      const { backend, router } = await afterAFailedRefresh()
      expect(await screen.findByRole('link', { name: 'Quality control' })).toBeVisible()
      act(() => router.history.push(path))
      // Past the guard: the page itself asks QC (a chart of an unknown lot then says not found itself).
      await waitFor(() => expect(qcRequests(backend).length).toBeGreaterThan(0), {
        timeout: 5_000,
      })
      if (heading !== null) {
        await screen.findByRole('heading', { level: 1, name: heading }, { timeout: 5_000 })
      }
      expect(qcLink()).toBeVisible()
    },
    20_000,
  )

  it('after a later successful refresh the link is gone and the QC addresses are not found again', async () => {
    const { backend, router, user, listReadableAgain } = await afterAFailedRefresh()
    await user.click(await screen.findByRole('link', { name: 'Quality control' }))
    await screen.findByRole('heading', { level: 1, name: 'Quality control' }, { timeout: 5_000 })

    await listReadableAgain()
    await waitFor(() => expect(qcLink()).toBeNull())
    // Let the runs list's own requests end, then count what QC was asked.
    await act(() => new Promise((resolve) => setTimeout(resolve, 300)))
    const asked = qcRequests(backend).length

    for (const path of ['/d/micro/qc/new', START]) {
      act(() => router.history.push(path))
      await waitFor(() => expect(router.state.location.pathname).toBe(path))
      await notFoundHeading()
      expect(screen.queryByRole('heading', { level: 1, name: 'Quality control' })).toBeNull()
      expect(screen.queryByRole('heading', { level: 1, name: 'Enter QC run' })).toBeNull()
      expect(qcLink()).toBeNull()
    }
    // Nothing more is asked of QC at the not-found addresses.
    await act(() => new Promise((resolve) => setTimeout(resolve, 300)))
    expect(qcRequests(backend)).toHaveLength(asked)
  }, 20_000)
})
