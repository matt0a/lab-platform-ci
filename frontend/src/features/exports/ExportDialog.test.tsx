import { readdirSync, readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import type { Me } from '@/api/auth'
import type { Facility } from '@/api/entry'
import { sessionStore } from '@/api/session'
import {
  CULTURE_EXPORT_HEADER,
  DIRECTOR_WITH_MICRO,
  MICRO_HEAD,
  stubAmrBackend,
  type AmrBackendOptions,
} from '@/test/amrBackend'
import { D51_BANNED, TREATMENT_WORDS } from '@/test/d51'
import { stubDashboardBackend, type DashboardBackendOptions } from '@/test/dashboardBackend'
import { configuredFacilities } from '@/test/entryBackend'
import { jsonResponse, problem, resetSession, sentRequests, signIn } from '@/test/fakeApi'
import { ME_FIXTURES, type SeededLogin } from '@/test/meFixtures'
import { renderRoute } from '@/test/renderRoute'

/*
 * Export from the dashboard (plan S3.2) on the real route tree against a fake
 * backend: who sees "Export", the dashboard's range (preset and custom) in the
 * dialog and in the request, the download through the client (bearer token in
 * the header, never in the URL) saved under the server's file name, and the
 * 422, 503 and other refusals. Synthetic data only.
 */

const HOUR = 3_600_000

/** 18 Nov 2026, 12:00 in Guyana; only Date is faked. */
const NOW = new Date('2026-11-18T16:00:00Z')

type Backend = ReturnType<typeof stubDashboardBackend>

function asMe(me: Me, options: Partial<DashboardBackendOptions> = {}): Backend {
  const backend = stubDashboardBackend({ me, now: NOW, ...options })
  signIn(`test-token-${me.username}`, new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString())
  return backend
}

const asUser = (login: SeededLogin, options: Partial<DashboardBackendOptions> = {}) =>
  asMe(ME_FIXTURES[login], options)

/** The export requests sent so far. */
function exportRequests(backend: Backend) {
  return sentRequests(backend).filter((request) =>
    new URL(request.url).pathname.startsWith('/api/v1/exports/'),
  )
}

function described(request: Request) {
  const url = new URL(request.url)
  return { path: url.pathname, query: Object.fromEntries(url.searchParams) }
}

/** Files handed to the browser as downloads: the link's `download` name and its blob. */
let saved: { fileName: string; blob: Blob }[] = []

async function openDashboard(path: string) {
  const { router } = renderRoute(path)
  await screen.findByRole('heading', { level: 1, name: / dashboard$/ }, { timeout: 5_000 })
  return { user: userEvent.setup(), router }
}

async function openExport(path: string) {
  const { user, router } = await openDashboard(path)
  await user.click(screen.getByRole('button', { name: 'Export' }))
  const dialog = await screen.findByRole('dialog', { name: 'Export results' })
  return { user, dialog, router }
}

const status = (dialog: HTMLElement) =>
  dialog.querySelector('[data-slot="export-status"]') as HTMLElement

/** The ids in the dialog's `aria-describedby`, in order. */
const describedBy = (dialog: HTMLElement) =>
  (dialog.getAttribute('aria-describedby') ?? '').split(/\s+/).filter(Boolean)

/** The id of the dialog's description (Radix gives it one). */
function descriptionId(dialog: HTMLElement): string {
  const description = dialog.querySelector('[data-slot="dialog-description"]')
  expect(description?.id).toBeTruthy()
  return description!.id
}

describe('export from the dashboard (S3.2)', () => {
  beforeAll(async () => {
    await import('@/components/charts/EChart')
    await import('@/features/dashboard/DashboardPage')
  }, 60_000)

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(NOW)
    resetSession()
    saved = []
    const blobs = new Map<string, Blob>()
    let next = 0
    vi.spyOn(URL, 'createObjectURL').mockImplementation((blob) => {
      const url = `blob:http://localhost/export-${next++}`
      blobs.set(url, blob as Blob)
      return url
    })
    vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {})
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
      this: HTMLAnchorElement,
    ) {
      saved.push({ fileName: this.download, blob: blobs.get(this.href)! })
    })
  })
  afterEach(() => {
    resetSession()
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  describe('visibility by permission', () => {
    it.each(['haemchem.head', 'director', 'admin'] as const)(
      '%s sees Export as a secondary action; the page keeps one primary action',
      async (login) => {
        asUser(login)
        await openDashboard('/d/haem-chem')
        const exportButton = screen.getByRole('button', { name: 'Export' })
        expect(exportButton).toHaveAttribute('data-variant', 'secondary')
        const header = exportButton.closest('[data-slot="page-header"]') as HTMLElement
        const primaries = header.querySelectorAll(
          '[data-variant="primary"], a[class*="bg-primary"]',
        )
        expect(primaries.length).toBeLessThanOrEqual(1)
      },
    )

    it.each(['haemchem.entry', 'serology.entry'] as const)(
      '%s (no EXPORT) has no Export',
      async (login) => {
        asUser(login)
        await openDashboard(login === 'haemchem.entry' ? '/d/haem-chem' : '/d/serology')
        expect(screen.queryByRole('button', { name: 'Export' })).not.toBeInTheDocument()
      },
    )

    it('is hidden in a department without EXPORT even when another department grants it', async () => {
      const mixed: Me = {
        username: 'mixed.reader',
        displayName: 'Mixed grants',
        role: 'LAB_HEAD',
        permissions: ME_FIXTURES['serology.head'].permissions,
        allDepartments: false,
        departments: [
          {
            code: 'haem-chem',
            name: 'Haematology/Chemistry',
            permissions: ['RESULT_READ', 'DASHBOARD_READ'],
          },
          {
            code: 'serology',
            name: 'Serology',
            permissions: ME_FIXTURES['serology.head'].permissions,
          },
        ],
      }
      asMe(mixed)
      await openDashboard('/d/haem-chem')
      expect(screen.queryByRole('button', { name: 'Export' })).not.toBeInTheDocument()
    })
  })

  describe('range and download', () => {
    it('exports a preset range as Excel through the client and saves it under the server’s file name', async () => {
      const backend = asUser('haemchem.head')
      const { user, dialog } = await openExport('/d/haem-chem?range=90d')

      // The dashboard's range in dates: 90 Guyana days ending today.
      expect(
        within(dialog).getByText(/^21 Aug\s–\s18 Nov 2026 \(90 days, Guyana time\)$/),
      ).toBeVisible()
      expect(within(dialog).getByText('Haematology/Chemistry')).toBeVisible()
      // Excel is the default; no preview count anywhere.
      expect(within(dialog).getByRole('radio', { name: 'Excel (.xlsx)' })).toBeChecked()
      expect(within(dialog).getByRole('radio', { name: 'CSV (.csv)' })).not.toBeChecked()
      expect(dialog).not.toHaveTextContent(/\d+ (rows|results) will/)

      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))

      await waitFor(() => expect(saved).toHaveLength(1))
      expect(saved[0]!.fileName).toBe('haem-chem-2026-08-21-2026-11-18.xlsx')
      expect(saved[0]!.blob.type).toBe(
        'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
      )
      expect(await saved[0]!.blob.text()).toContain('Row,Test code')
      expect(status(dialog)).toHaveTextContent('File downloaded')
      expect(status(dialog)).toHaveTextContent('haem-chem-2026-08-21-2026-11-18.xlsx')
      expect(within(dialog).getByRole('button', { name: 'Close' })).toBeVisible()
      // The temporary object URL is given back once the click has been handled.
      await waitFor(() =>
        expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:http://localhost/export-0'),
      )

      const requests = exportRequests(backend)
      expect(requests.map(described)).toEqual([
        { path: '/api/v1/exports/xlsx', query: { department: 'haem-chem', range: '90d' } },
      ])
      // Bearer token in the header, never in the URL.
      expect(requests[0]!.headers.get('Authorization')).toBe('Bearer test-token-haemchem.head')
      expect(requests[0]!.url).not.toContain('token')
    })

    it('exports this year by its name, with its dates shown (S2.15)', async () => {
      const backend = asUser('haemchem.head')
      const { user, dialog } = await openExport('/d/haem-chem?range=year')
      expect(
        within(dialog).getByText(/^1 Jan\s–\s18 Nov 2026 \(322 days, Guyana time\)$/),
      ).toBeVisible()
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await waitFor(() => expect(saved).toHaveLength(1))
      expect(exportRequests(backend).map(described)).toEqual([
        { path: '/api/v1/exports/xlsx', query: { department: 'haem-chem', range: 'year' } },
      ])
    })

    it('exports a custom range as CSV with its from and to', async () => {
      const backend = asUser('director')
      const { user, dialog } = await openExport(
        '/d/serology?range=custom&from=2026-10-01&to=2026-10-31',
      )
      expect(
        within(dialog).getByText(/^1 Oct\s–\s31 Oct 2026 \(31 days, Guyana time\)$/),
      ).toBeVisible()

      await user.click(within(dialog).getByRole('radio', { name: 'CSV (.csv)' }))
      await user.click(within(dialog).getByRole('button', { name: 'Export to CSV' }))

      await waitFor(() => expect(saved).toHaveLength(1))
      expect(saved[0]!.fileName).toBe('serology-2026-10-01-2026-10-31.csv')
      expect(exportRequests(backend).map(described)).toEqual([
        {
          path: '/api/v1/exports/csv',
          query: { department: 'serology', from: '2026-10-01', to: '2026-10-31' },
        },
      ])
    })

    it('follows the dashboard when its range changes', async () => {
      const backend = asUser('haemchem.head')
      const { user } = await openDashboard('/d/haem-chem')
      await user.click(screen.getByRole('button', { name: '7 days' }))
      await user.click(screen.getByRole('button', { name: 'Export' }))
      const dialog = await screen.findByRole('dialog', { name: 'Export results' })
      expect(
        within(dialog).getByText(/^12 Nov\s–\s18 Nov 2026 \(7 days, Guyana time\)$/),
      ).toBeVisible()
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await waitFor(() => expect(saved).toHaveLength(1))
      expect(exportRequests(backend).map(described)).toEqual([
        { path: '/api/v1/exports/xlsx', query: { department: 'haem-chem', range: '7d' } },
      ])
    })
  })

  describe('refusals', () => {
    it('422: says to choose a shorter time range and saves nothing', async () => {
      const backend = asUser('haemchem.head', {
        exports: () =>
          jsonResponse(
            422,
            problem(422, 'Too many rows', {
              detail: 'Choose a shorter time range.',
              maxRows: 100000,
            }),
          ),
      })
      const { user, dialog } = await openExport('/d/haem-chem?range=90d')
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))

      await waitFor(() => expect(status(dialog)).toHaveTextContent('Choose a shorter time range.'))
      expect(status(dialog)).toHaveTextContent('Too many results for one export.')
      expect(status(dialog)).toHaveTextContent('An export holds at most 100,000 results.')
      // Asking again would not help: no "Try again".
      expect(within(dialog).queryByRole('button', { name: 'Try again' })).not.toBeInTheDocument()
      expect(saved).toEqual([])
      expect(exportRequests(backend)).toHaveLength(1)
    })

    it('422: the refused period cannot be exported again, in either format, until the range changes', async () => {
      // Only the 90-day period has too many rows.
      const backend = asUser('haemchem.head', {
        exports: (request) =>
          new URL(request.url).searchParams.get('range') === '90d'
            ? jsonResponse(422, problem(422, 'Too many rows', { maxRows: 100000 }))
            : undefined,
      })
      const { user, dialog } = await openExport('/d/haem-chem?range=90d')
      const excel = within(dialog).getByRole('button', { name: 'Export to Excel' })
      await user.click(excel)
      await waitFor(() => expect(status(dialog)).toHaveTextContent('Choose a shorter time range.'))

      // The action is unavailable, says why, and does nothing by mouse or keyboard.
      expect(excel).toHaveAttribute('aria-disabled', 'true')
      expect(excel).toHaveAccessibleDescription(/Choose a shorter time range\./)
      await user.click(excel)
      excel.focus()
      await user.keyboard('{Enter}')
      await user.keyboard(' ')

      // Another format of the same period: still refused, nothing sent.
      await user.click(within(dialog).getByRole('radio', { name: 'CSV (.csv)' }))
      expect(status(dialog)).toHaveTextContent('Choose a shorter time range.')
      const csv = within(dialog).getByRole('button', { name: 'Export to CSV' })
      expect(csv).toHaveAttribute('aria-disabled', 'true')
      await user.click(csv)
      expect(exportRequests(backend)).toHaveLength(1)

      // Closing and opening the dialog again for the same period changes nothing.
      await user.keyboard('{Escape}')
      await user.click(screen.getByRole('button', { name: 'Export' }))
      const again = await screen.findByRole('dialog', { name: 'Export results' })
      expect(status(again)).toHaveTextContent('Choose a shorter time range.')
      const blocked = within(again).getByRole('button', { name: /^Export to / })
      expect(blocked).toHaveAttribute('aria-disabled', 'true')
      await user.click(blocked)
      expect(exportRequests(backend)).toHaveLength(1)
      expect(saved).toEqual([])

      // A shorter range on the dashboard: the export is available again.
      await user.keyboard('{Escape}')
      await user.click(screen.getByRole('button', { name: '30 days' }))
      await user.click(screen.getByRole('button', { name: 'Export' }))
      const shorter = await screen.findByRole('dialog', { name: 'Export results' })
      expect(status(shorter)).not.toHaveTextContent('Choose a shorter time range.')
      const enabled = within(shorter).getByRole('button', { name: /^Export to / })
      expect(enabled).not.toHaveAttribute('aria-disabled')
      await user.click(enabled)
      await waitFor(() => expect(saved).toHaveLength(1))
      expect(exportRequests(backend).map(described)).toEqual([
        { path: '/api/v1/exports/xlsx', query: { department: 'haem-chem', range: '90d' } },
        { path: '/api/v1/exports/csv', query: { department: 'haem-chem', range: '30d' } },
      ])
    })

    it('503: says another export is running and tries again on request', async () => {
      let calls = 0
      const backend = asUser('haemchem.head', {
        exports: () =>
          ++calls === 1
            ? jsonResponse(503, problem(503, 'Exports are busy'), { 'Retry-After': '5' })
            : undefined,
      })
      const { user, dialog } = await openExport('/d/haem-chem?range=30d')
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))

      await waitFor(() =>
        expect(status(dialog)).toHaveTextContent(
          'Another export is running.Try again in a few seconds.',
        ),
      )
      expect(saved).toEqual([])

      await user.click(within(dialog).getByRole('button', { name: 'Try again' }))
      await waitFor(() => expect(saved).toHaveLength(1))
      expect(saved[0]!.fileName).toBe('haem-chem-2026-10-20-2026-11-18.xlsx')
      expect(status(dialog)).not.toHaveTextContent('Another export is running.')
      expect(exportRequests(backend)).toHaveLength(2)
    })

    it('other errors: says the file could not be created and offers a retry', async () => {
      let calls = 0
      asUser('haemchem.head', {
        exports: () =>
          ++calls === 1
            ? jsonResponse(500, problem(500, 'The export could not be created'))
            : undefined,
      })
      const { user, dialog } = await openExport('/d/haem-chem')
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))

      await waitFor(() =>
        expect(status(dialog)).toHaveTextContent('The file could not be created.'),
      )
      expect(status(dialog)).toHaveTextContent(
        'Something went wrong on the server. Try again in a few minutes.',
      )
      await user.click(within(dialog).getByRole('button', { name: 'Try again' }))
      await waitFor(() => expect(saved).toHaveLength(1))
    })

    it('a network failure offers a retry', async () => {
      let calls = 0
      asUser('haemchem.head', {
        exports: () => {
          if (++calls === 1) throw new TypeError('Failed to fetch')
          return undefined
        },
      })
      const { user, dialog } = await openExport('/d/haem-chem')
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await waitFor(() =>
        expect(status(dialog)).toHaveTextContent('The server could not be reached.'),
      )
      expect(within(dialog).getByRole('button', { name: 'Try again' })).toBeVisible()
    })
  })

  describe('when the range, department or session changes with the dialog open (review round 2)', () => {
    /** A backend that refuses (422) the 90-day period only. */
    const refuse90 = (request: Request) =>
      new URL(request.url).searchParams.get('range') === '90d'
        ? jsonResponse(422, problem(422, 'Too many rows', { maxRows: 100000 }))
        : undefined

    it('a 422 for 90 days does not block the range browser Back returns to', async () => {
      const backend = asUser('haemchem.head', { exports: refuse90 })
      const { user, router } = await openDashboard('/d/haem-chem')
      await user.click(screen.getByRole('button', { name: '90 days' }))
      await waitFor(() => expect(router.state.location.search).toMatchObject({ range: '90d' }))
      await user.click(screen.getByRole('button', { name: 'Export' }))
      const dialog = await screen.findByRole('dialog', { name: 'Export results' })
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await waitFor(() => expect(status(dialog)).toHaveTextContent('Choose a shorter time range.'))

      // Back to 30 days, the dialog still open.
      act(() => router.history.back())
      await waitFor(() =>
        expect(dialog.querySelector('[data-slot="export-period"]')).toHaveTextContent(
          /^20 Oct\s–\s18 Nov 2026 \(30 days, Guyana time\)$/,
        ),
      )
      expect(screen.getByRole('dialog', { name: 'Export results' })).toBe(dialog)
      expect(status(dialog)).not.toHaveTextContent('Choose a shorter time range.')
      const excel = within(dialog).getByRole('button', { name: 'Export to Excel' })
      expect(excel).not.toHaveAttribute('aria-disabled')
      expect(excel).not.toHaveAccessibleDescription()
      await user.click(excel)
      await waitFor(() => expect(saved).toHaveLength(1))
      expect(saved[0]!.fileName).toBe('haem-chem-2026-10-20-2026-11-18.xlsx')

      // Forward to 90 days again: still refused, without asking the server.
      act(() => router.history.forward())
      await waitFor(() => expect(status(dialog)).toHaveTextContent('Choose a shorter time range.'))
      expect(within(dialog).getByRole('button', { name: 'Export to Excel' })).toHaveAttribute(
        'aria-disabled',
        'true',
      )
      expect(exportRequests(backend).map(described)).toEqual([
        { path: '/api/v1/exports/xlsx', query: { department: 'haem-chem', range: '90d' } },
        { path: '/api/v1/exports/xlsx', query: { department: 'haem-chem', range: '30d' } },
      ])
    })

    it('a 422 for one custom range does not block another custom range', async () => {
      const backend = asUser('haemchem.head', {
        exports: (request) =>
          new URL(request.url).searchParams.get('from') === '2026-01-01'
            ? jsonResponse(422, problem(422, 'Too many rows', { maxRows: 100000 }))
            : undefined,
      })
      const { user, dialog, router } = await openExport(
        '/d/haem-chem?range=custom&from=2026-01-01&to=2026-10-31',
      )
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await waitFor(() => expect(status(dialog)).toHaveTextContent('Choose a shorter time range.'))

      act(() => {
        void router.navigate({
          to: '/d/$dept',
          params: { dept: 'haem-chem' },
          search: { range: 'custom', from: '2026-10-01', to: '2026-10-31' },
        })
      })
      await waitFor(() =>
        expect(dialog.querySelector('[data-slot="export-period"]')).toHaveTextContent(
          /^1 Oct\s–\s31 Oct 2026 \(31 days, Guyana time\)$/,
        ),
      )
      expect(status(dialog)).not.toHaveTextContent('Choose a shorter time range.')
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await waitFor(() => expect(saved).toHaveLength(1))
      expect(saved[0]!.fileName).toBe('haem-chem-2026-10-01-2026-10-31.xlsx')
      expect(exportRequests(backend).map(described)).toEqual([
        {
          path: '/api/v1/exports/xlsx',
          query: { department: 'haem-chem', from: '2026-01-01', to: '2026-10-31' },
        },
        {
          path: '/api/v1/exports/xlsx',
          query: { department: 'haem-chem', from: '2026-10-01', to: '2026-10-31' },
        },
      ])
    })

    it('a range change cancels the old range’s file on its way and shows the new range ready', async () => {
      let release: (() => void) | undefined
      const held = new Promise<void>((resolve) => {
        release = resolve
      })
      let first: AbortSignal | undefined
      asUser('haemchem.head', {
        exports: (request) => {
          if (new URL(request.url).searchParams.get('range') !== '90d') return undefined
          first = request.signal
          return held.then(
            () =>
              new Response('Row', {
                status: 200,
                headers: { 'Content-Disposition': 'attachment; filename="old-range.xlsx"' },
              }),
          )
        },
      })
      const { user, router } = await openDashboard('/d/haem-chem')
      await user.click(screen.getByRole('button', { name: '90 days' }))
      await waitFor(() => expect(router.state.location.search).toMatchObject({ range: '90d' }))
      await user.click(screen.getByRole('button', { name: 'Export' }))
      const dialog = await screen.findByRole('dialog', { name: 'Export results' })
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await within(dialog).findByRole('button', { name: 'Preparing the file…' })

      act(() => router.history.back())
      const ready = await within(dialog).findByRole('button', { name: 'Export to Excel' })
      expect(ready).not.toHaveAttribute('aria-disabled')
      expect(status(dialog)).not.toHaveTextContent('Preparing the file.')
      await waitFor(() => expect(first?.aborted).toBe(true))
      release?.()
      await new Promise((resolve) => setTimeout(resolve, 50))
      expect(saved).toEqual([])
    })

    it('another department starts clean: a Haem/Chem refusal does not block Serology', async () => {
      const backend = asUser('director', { exports: refuse90 })
      const { user, dialog, router } = await openExport('/d/haem-chem?range=90d')
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await waitFor(() => expect(status(dialog)).toHaveTextContent('Choose a shorter time range.'))

      act(() => {
        void router.navigate({
          to: '/d/$dept',
          params: { dept: 'serology' },
          search: { range: '30d' },
        })
      })
      await screen.findByRole('heading', { level: 1, name: 'Serology dashboard' })
      expect(screen.queryByRole('dialog', { name: 'Export results' })).not.toBeInTheDocument()
      await user.click(screen.getByRole('button', { name: 'Export' }))
      const serology = await screen.findByRole('dialog', { name: 'Export results' })
      expect(within(serology).getByText('Serology')).toBeVisible()
      expect(status(serology)).not.toHaveTextContent('Choose a shorter time range.')
      await user.click(within(serology).getByRole('button', { name: 'Export to Excel' }))
      await waitFor(() => expect(saved).toHaveLength(1))
      expect(saved[0]!.fileName).toBe('serology-2026-10-20-2026-11-18.xlsx')
      expect(exportRequests(backend).map(described)).toEqual([
        { path: '/api/v1/exports/xlsx', query: { department: 'haem-chem', range: '90d' } },
        { path: '/api/v1/exports/xlsx', query: { department: 'serology', range: '30d' } },
      ])
    })

    it('signing out cancels a file on its way; nothing is saved', async () => {
      let release: (() => void) | undefined
      const held = new Promise<void>((resolve) => {
        release = resolve
      })
      let sent: AbortSignal | undefined
      asUser('haemchem.head', {
        exports: async (request) => {
          sent = request.signal
          await held
          return new Response('Row', {
            status: 200,
            headers: { 'Content-Disposition': 'attachment; filename="after-sign-out.xlsx"' },
          })
        },
      })
      const { user, dialog } = await openExport('/d/haem-chem')
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await within(dialog).findByRole('button', { name: 'Preparing the file…' })

      act(() => sessionStore.end('signed-out'))
      await screen.findByRole('button', { name: 'Sign in' }, { timeout: 5_000 })
      expect(screen.queryByRole('dialog', { name: 'Export results' })).not.toBeInTheDocument()
      await waitFor(() => expect(sent?.aborted).toBe(true))
      release?.()
      await new Promise((resolve) => setTimeout(resolve, 50))
      expect(saved).toEqual([])
    })
  })

  describe('while the file is prepared', () => {
    it('keeps focus on the button, then closing the dialog cancels the download', async () => {
      let release: (() => void) | undefined
      let sentSignal: AbortSignal | undefined
      const held = new Promise<void>((resolve) => {
        release = resolve
      })
      asUser('haemchem.head', {
        exports: async (request) => {
          sentSignal = request.signal
          await held
          // The fake answers even after the abort, so the page's own guard is what saves nothing.
          return new Response('Row', {
            status: 200,
            headers: { 'Content-Disposition': 'attachment; filename="late.xlsx"' },
          })
        },
      })
      const { user, dialog } = await openExport('/d/haem-chem')
      const button = within(dialog).getByRole('button', { name: 'Export to Excel' })
      await user.click(button)

      const preparing = await within(dialog).findByRole('button', { name: 'Preparing the file…' })
      expect(preparing).toHaveAttribute('aria-disabled', 'true')
      expect(preparing).toHaveFocus()
      expect(status(dialog)).toHaveTextContent('Preparing the file.')
      expect(within(dialog).getByRole('radio', { name: 'CSV (.csv)' })).toBeDisabled()

      // A second click while preparing sends nothing more.
      await user.click(preparing)

      await user.keyboard('{Escape}')
      await waitFor(() =>
        expect(screen.queryByRole('dialog', { name: 'Export results' })).not.toBeInTheDocument(),
      )
      // Focus goes back to Export.
      expect(screen.getByRole('button', { name: 'Export' })).toHaveFocus()
      expect(sentSignal?.aborted).toBe(true)
      release?.()
      await new Promise((resolve) => setTimeout(resolve, 50))
      expect(saved).toEqual([])
    })
  })

  describe('which file the dialog describes (S3b.12)', () => {
    it('keeps the results copy by default, with no facility (Haem/Chem unchanged)', async () => {
      asUser('haemchem.head')
      const { dialog } = await openExport('/d/haem-chem?range=90d')
      expect(within(dialog).getByRole('heading', { name: 'Export results' })).toBeVisible()
      expect(dialog).toHaveAccessibleDescription(
        'Every result received in the period, released or not. Patient codes and accession numbers are left out.',
      )
      expect(
        within(dialog).getByText(
          'To export another period, change the dashboard’s time range first.',
        ),
      ).toBeVisible()
      expect(
        within(dialog).getByRole('radio', { name: 'Excel (.xlsx)' }),
      ).toHaveAccessibleDescription(
        'A summary with the number of rows and the period’s figures, the data, and what each column means.',
      )
      expect(within(dialog).getByRole('radio', { name: 'CSV (.csv)' })).toHaveAccessibleDescription(
        'The data only, one row per result.',
      )
      expect(within(dialog).queryByText('Facility')).toBeNull()
      expect(dialog.querySelector('[data-slot="export-facility"]')).toBeNull()
      // Described by its description alone (browser review, S3b.12: unchanged for Haem/Chem).
      expect(describedBy(dialog)).toEqual([descriptionId(dialog)])
    })
  })

  describe('the PDF summary (S3.10 U3)', () => {
    /** The with-charts hint (plan S3.10, cut line table; switched by U2, U2-8). */
    const RESULTS_PDF_HINT =
      'The period’s key figures and two charts, with the tables behind them, on two pages, without the rows.'

    /** A backend that refuses (422) Excel and CSV for 90 days, as the API does; never the PDF. */
    const refuseRows90 = (request: Request) => {
      const url = new URL(request.url)
      return url.searchParams.get('range') === '90d' && !url.pathname.endsWith('/pdf')
        ? jsonResponse(422, problem(422, 'Too many rows', { maxRows: 100000 }))
        : undefined
    }

    it('offers "PDF summary (.pdf)" after CSV, with its pinned hint and action; Excel stays the default', async () => {
      asUser('haemchem.head')
      const { user, dialog } = await openExport('/d/haem-chem?range=90d')
      // Three options in order; the existing ids unchanged.
      expect(
        within(dialog)
          .getAllByRole('radio')
          .map((radio) => radio.id),
      ).toEqual(['export-format', 'export-format-csv', 'export-format-pdf'])
      const pdf = within(dialog).getByRole('radio', { name: 'PDF summary (.pdf)' })
      expect(pdf).toHaveAttribute('id', 'export-format-pdf')
      expect(pdf).not.toBeChecked()
      expect(pdf).toHaveAccessibleDescription(RESULTS_PDF_HINT)
      expect(within(dialog).getByRole('radio', { name: 'Excel (.xlsx)' })).toBeChecked()
      expect(within(dialog).getByRole('button', { name: 'Export to Excel' })).toBeVisible()
      // The Excel and CSV copy is unchanged.
      expect(
        within(dialog).getByRole('radio', { name: 'Excel (.xlsx)' }),
      ).toHaveAccessibleDescription(
        'A summary with the number of rows and the period’s figures, the data, and what each column means.',
      )
      expect(within(dialog).getByRole('radio', { name: 'CSV (.csv)' })).toHaveAccessibleDescription(
        'The data only, one row per result.',
      )

      await user.click(pdf)
      expect(pdf).toBeChecked()
      expect(within(dialog).getByRole('button', { name: 'Export PDF summary' })).toBeVisible()
      expect(
        within(dialog).queryByRole('button', { name: 'Export to Excel' }),
      ).not.toBeInTheDocument()
    })

    it('sends format pdf for the dashboard’s range and saves the file under the server’s name', async () => {
      const backend = asUser('haemchem.head')
      const { user, dialog } = await openExport('/d/haem-chem?range=90d')
      await user.click(within(dialog).getByRole('radio', { name: 'PDF summary (.pdf)' }))
      await user.click(within(dialog).getByRole('button', { name: 'Export PDF summary' }))

      await waitFor(() => expect(saved).toHaveLength(1))
      expect(saved[0]!.fileName).toBe('haem-chem-2026-08-21-2026-11-18.pdf')
      expect(saved[0]!.blob.type).toBe('application/pdf')
      expect(await saved[0]!.blob.text()).toMatch(/^%PDF-/)
      expect(status(dialog)).toHaveTextContent('File downloaded')
      expect(status(dialog)).toHaveTextContent('haem-chem-2026-08-21-2026-11-18.pdf')
      const requests = exportRequests(backend)
      expect(requests.map(described)).toEqual([
        { path: '/api/v1/exports/pdf', query: { department: 'haem-chem', range: '90d' } },
      ])
      expect(requests[0]!.headers.get('Authorization')).toBe('Bearer test-token-haemchem.head')
      expect(requests[0]!.url).not.toContain('token')
    })

    it('sends a custom range’s from and to for the PDF', async () => {
      const backend = asUser('director')
      const { user, dialog } = await openExport(
        '/d/serology?range=custom&from=2026-10-01&to=2026-10-31',
      )
      await user.click(within(dialog).getByRole('radio', { name: 'PDF summary (.pdf)' }))
      await user.click(within(dialog).getByRole('button', { name: 'Export PDF summary' }))
      await waitFor(() => expect(saved).toHaveLength(1))
      expect(saved[0]!.fileName).toBe('serology-2026-10-01-2026-10-31.pdf')
      expect(exportRequests(backend).map(described)).toEqual([
        {
          path: '/api/v1/exports/pdf',
          query: { department: 'serology', from: '2026-10-01', to: '2026-10-31' },
        },
      ])
    })

    it('a 422 for Excel does not block the PDF of the same period, and its alert is not shown while PDF is chosen', async () => {
      const backend = asUser('haemchem.head', { exports: refuseRows90 })
      const { user, dialog } = await openExport('/d/haem-chem?range=90d')
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await waitFor(() => expect(status(dialog)).toHaveTextContent('Choose a shorter time range.'))

      // PDF chosen: no refusal shown, the action available with no reason attached.
      await user.click(within(dialog).getByRole('radio', { name: 'PDF summary (.pdf)' }))
      expect(status(dialog)).not.toHaveTextContent('Too many results for one export.')
      expect(status(dialog)).not.toHaveTextContent('Choose a shorter time range.')
      expect(dialog.querySelector('#export-too-many-rows')).toBeNull()
      const pdf = within(dialog).getByRole('button', { name: 'Export PDF summary' })
      expect(pdf).not.toHaveAttribute('aria-disabled')
      expect(pdf).not.toHaveAccessibleDescription()
      await user.click(pdf)
      await waitFor(() => expect(saved).toHaveLength(1))
      expect(saved[0]!.fileName).toBe('haem-chem-2026-08-21-2026-11-18.pdf')

      // Back to CSV: the refusal of the same period holds again, and nothing is sent.
      await user.click(within(dialog).getByRole('radio', { name: 'CSV (.csv)' }))
      expect(status(dialog)).toHaveTextContent('Too many results for one export.')
      const csv = within(dialog).getByRole('button', { name: 'Export to CSV' })
      expect(csv).toHaveAttribute('aria-disabled', 'true')
      expect(csv).toHaveAccessibleDescription(/Choose a shorter time range\./)
      await user.click(csv)

      // Closed and opened again: Excel still refused, the PDF still available.
      await user.keyboard('{Escape}')
      await user.click(screen.getByRole('button', { name: 'Export' }))
      const again = await screen.findByRole('dialog', { name: 'Export results' })
      expect(status(again)).toHaveTextContent('Choose a shorter time range.')
      await user.click(within(again).getByRole('radio', { name: 'PDF summary (.pdf)' }))
      expect(status(again)).not.toHaveTextContent('Choose a shorter time range.')
      expect(within(again).getByRole('button', { name: 'Export PDF summary' })).not.toHaveAttribute(
        'aria-disabled',
      )

      expect(exportRequests(backend).map(described)).toEqual([
        { path: '/api/v1/exports/xlsx', query: { department: 'haem-chem', range: '90d' } },
        { path: '/api/v1/exports/pdf', query: { department: 'haem-chem', range: '90d' } },
      ])
    })

    it('a 422 for the PDF does not block CSV or Excel of the same period, and no row-limit alert appears', async () => {
      // The API never answers a PDF with 422; if it did, the PDF holds no rows, so it says nothing about them.
      const backend = asUser('haemchem.head', {
        exports: (request: Request) =>
          new URL(request.url).pathname.endsWith('/pdf')
            ? jsonResponse(422, problem(422, 'Too many rows', { maxRows: 100000 }))
            : undefined,
      })
      const { user, dialog } = await openExport('/d/haem-chem?range=90d')
      await user.click(within(dialog).getByRole('radio', { name: 'PDF summary (.pdf)' }))
      await user.click(within(dialog).getByRole('button', { name: 'Export PDF summary' }))
      await waitFor(() => expect(exportRequests(backend)).toHaveLength(1))
      expect(saved).toEqual([])

      for (const [radio, action, extension] of [
        ['CSV (.csv)', 'Export to CSV', '.csv'],
        ['Excel (.xlsx)', 'Export to Excel', '.xlsx'],
      ] as const) {
        await user.click(within(dialog).getByRole('radio', { name: radio }))
        expect(status(dialog)).not.toHaveTextContent('Too many results for one export.')
        expect(status(dialog)).not.toHaveTextContent('Choose a shorter time range.')
        expect(dialog.querySelector('#export-too-many-rows')).toBeNull()
        const button = within(dialog).getByRole('button', { name: action })
        expect(button).not.toHaveAttribute('aria-disabled')
        expect(button).not.toHaveAccessibleDescription()
        const before = saved.length
        await user.click(button)
        await waitFor(() => expect(saved).toHaveLength(before + 1))
        expect(saved[before]!.fileName).toBe(`haem-chem-2026-08-21-2026-11-18${extension}`)
      }

      // Closed and opened again: Excel still available, no row-limit alert.
      await user.keyboard('{Escape}')
      await user.click(screen.getByRole('button', { name: 'Export' }))
      const again = await screen.findByRole('dialog', { name: 'Export results' })
      expect(status(again)).not.toHaveTextContent('Choose a shorter time range.')
      expect(again.querySelector('#export-too-many-rows')).toBeNull()
      expect(within(again).getByRole('button', { name: 'Export to Excel' })).not.toHaveAttribute(
        'aria-disabled',
      )

      expect(exportRequests(backend).map(described)).toEqual([
        { path: '/api/v1/exports/pdf', query: { department: 'haem-chem', range: '90d' } },
        { path: '/api/v1/exports/csv', query: { department: 'haem-chem', range: '90d' } },
        { path: '/api/v1/exports/xlsx', query: { department: 'haem-chem', range: '90d' } },
      ])
    })

    it.each([
      [
        '503 "Statistics are being prepared": the figures are being updated',
        () =>
          jsonResponse(503, problem(503, 'Statistics are being prepared'), {
            'Retry-After': '10',
          }),
        'The figures are being updated.Try again in a few seconds.',
        'Another export is running.',
      ],
      [
        '503 "Exports are busy": another export is running',
        () => jsonResponse(503, problem(503, 'Exports are busy'), { 'Retry-After': '5' }),
        'Another export is running.Try again in a few seconds.',
        'The figures are being updated.',
      ],
      [
        '500: the file could not be created',
        () => jsonResponse(500, problem(500, 'The export could not be created')),
        'The file could not be created.Something went wrong on the server. Try again in a few minutes.',
        'Try again in a few seconds.',
      ],
    ])('PDF, %s, and "Try again" fetches it', async (_, answer, shown, notShown) => {
      let calls = 0
      const backend = asUser('serology.head', {
        exports: () => (++calls === 1 ? answer() : undefined),
      })
      const { user, dialog } = await openExport('/d/serology?range=30d')
      await user.click(within(dialog).getByRole('radio', { name: 'PDF summary (.pdf)' }))
      await user.click(within(dialog).getByRole('button', { name: 'Export PDF summary' }))

      await waitFor(() => expect(status(dialog)).toHaveTextContent(shown))
      expect(status(dialog)).not.toHaveTextContent(notShown)
      expect(saved).toEqual([])
      await user.click(within(dialog).getByRole('button', { name: 'Try again' }))
      await waitFor(() => expect(saved).toHaveLength(1))
      expect(saved[0]!.fileName).toBe('serology-2026-10-20-2026-11-18.pdf')
      expect(status(dialog)).not.toHaveTextContent(shown)
      expect(exportRequests(backend).map(described)).toEqual([
        { path: '/api/v1/exports/pdf', query: { department: 'serology', range: '30d' } },
        { path: '/api/v1/exports/pdf', query: { department: 'serology', range: '30d' } },
      ])
    })
  })

  describe('Microbiology cultures (S3b.12)', () => {
    /** "Demo Hospital B (made-up)": the dashboard's titles keep it whole with U+2060; exports never. */
    const DEMO_B: Facility = {
      code: 'DEMO-B',
      name: 'Demo Hospital B (made-up)',
      region: 4,
      active: true,
    }
    const WORD_JOINER = '\u2060'

    beforeAll(async () => {
      await import('@/features/amr/AmrDashboardPage')
    }, 60_000)

    function asMicro(me: Me = MICRO_HEAD, options: Partial<AmrBackendOptions> = {}) {
      const backend = stubAmrBackend({
        me,
        now: NOW,
        facilities: [...configuredFacilities(), DEMO_B],
        ...options,
      })
      signIn(`test-token-${me.username}`, new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString())
      return backend
    }

    async function openCultures(path: string) {
      const { router } = renderRoute(path)
      await screen.findByRole(
        'heading',
        { level: 1, name: 'Microbiology dashboard' },
        { timeout: 5_000 },
      )
      const user = userEvent.setup()
      await user.click(screen.getByRole('button', { name: 'Export' }))
      const dialog = await screen.findByRole('dialog', { name: 'Export cultures' })
      return { user, dialog, router }
    }

    /** Move the dashboard to another facility (null: all) with the dialog open, as a link would. */
    function goToFacility(
      router: ReturnType<typeof renderRoute>['router'],
      facility: string | null,
    ) {
      act(() => {
        router.history.push(
          facility == null ? '/d/micro?range=90d' : `/d/micro?range=90d&facility=${facility}`,
        )
      })
    }

    const FACILITY_NOT_FOUND_LINE =
      'The facility in the address is not on the list. Choose a facility, or all facilities, before exporting.'

    const facilityRow = (dialog: HTMLElement) =>
      dialog.querySelector('[data-slot="export-facility"]') as HTMLElement

    /** No word joiner in what the dialog says, nor in the request it sent. */
    function expectNoWordJoiner(dialog: HTMLElement, requests: Request[]) {
      expect(dialog.textContent).not.toContain(WORD_JOINER)
      for (const request of requests) {
        expect(decodeURIComponent(request.url)).not.toContain(WORD_JOINER)
      }
    }

    it('says what the culture file holds, in the Microbiology copy', async () => {
      asMicro()
      const { dialog } = await openCultures('/d/micro?range=90d')
      expect(within(dialog).getByRole('heading', { name: 'Export cultures' })).toBeVisible()
      expect(dialog).toHaveAccessibleDescription(
        'Every culture received in the period, one row per culture with up to three isolates. Patient codes and accession numbers are left out.',
      )
      expect(within(dialog).getByText('Microbiology')).toBeVisible()
      expect(facilityRow(dialog)).toHaveTextContent(/^All facilities$/)
      expect(
        within(dialog).getByText(/^21 Aug\s–\s18 Nov 2026 \(90 days, Guyana time\)$/),
      ).toBeVisible()
      expect(
        within(dialog).getByText(
          'To export another period or facility, change the dashboard’s time range or facility first.',
        ),
      ).toBeVisible()
      expect(
        within(dialog).getByRole('radio', { name: 'Excel (.xlsx)' }),
      ).toHaveAccessibleDescription(
        'A summary with the number of rows and the dashboard’s figures, the data, and what each column means.',
      )
      expect(within(dialog).getByRole('radio', { name: 'CSV (.csv)' })).toHaveAccessibleDescription(
        'The data only, one row per culture.',
      )
      // The rows in order: Department, Facility, Period.
      expect([...dialog.querySelectorAll('dt')].map((term) => term.textContent)).toEqual([
        'Department',
        'Facility',
        'Period',
      ])
      // Figures only (D51): the shared lists, read from the backend's test resources.
      expect(dialog.textContent).not.toMatch(D51_BANNED)
      expect(dialog.textContent).not.toMatch(TREATMENT_WORDS)
    })

    it('exports all facilities without a facility in the request, under the national file name', async () => {
      const backend = asMicro()
      const { user, dialog } = await openCultures('/d/micro?range=90d')
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await waitFor(() => expect(saved).toHaveLength(1))
      expect(saved[0]!.fileName).toBe('micro-all-facilities-2026-08-21-2026-11-18.xlsx')
      expect(await saved[0]!.blob.text()).toContain(CULTURE_EXPORT_HEADER)
      expect(status(dialog)).toHaveTextContent('micro-all-facilities-2026-08-21-2026-11-18.xlsx')
      const requests = exportRequests(backend)
      expect(requests.map(described)).toEqual([
        { path: '/api/v1/exports/xlsx', query: { department: 'micro', range: '90d' } },
      ])
      expect(requests[0]!.headers.get('Authorization')).toBe('Bearer test-token-micro.head')
      expectNoWordJoiner(dialog, requests)
    })

    it('names the URL’s facility by its code and listed name, and sends only the code', async () => {
      const backend = asMicro(DIRECTOR_WITH_MICRO)
      const { user, dialog } = await openCultures('/d/micro?range=90d&facility=DEMO-B')
      await waitFor(() =>
        expect(facilityRow(dialog)).toHaveTextContent(/^DEMO-B – Demo Hospital B \(made-up\)$/),
      )
      // Only the page's not-found state adds the alert to the dialog's description.
      expect(describedBy(dialog)).toEqual([descriptionId(dialog)])
      await user.click(within(dialog).getByRole('radio', { name: 'CSV (.csv)' }))
      await user.click(within(dialog).getByRole('button', { name: 'Export to CSV' }))
      await waitFor(() => expect(saved).toHaveLength(1))
      expect(saved[0]!.fileName).toBe('micro-DEMO-B-2026-08-21-2026-11-18.csv')
      const requests = exportRequests(backend)
      expect(requests.map(described)).toEqual([
        {
          path: '/api/v1/exports/csv',
          query: { department: 'micro', range: '90d', facility: 'DEMO-B' },
        },
      ])
      expectNoWordJoiner(dialog, requests)
    })

    it('names the code alone while the facility list has not loaded, and sends the same', async () => {
      const backend = asMicro(MICRO_HEAD, {
        // The list never answers.
        facilityList: () => new Promise<Response>(() => {}),
      })
      const { user, dialog } = await openCultures(
        '/d/micro?range=custom&from=2026-10-01&to=2026-10-31&facility=DEMO-B',
      )
      expect(facilityRow(dialog)).toHaveTextContent(/^DEMO-B$/)
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await waitFor(() => expect(saved).toHaveLength(1))
      expect(saved[0]!.fileName).toBe('micro-DEMO-B-2026-10-01-2026-10-31.xlsx')
      const requests = exportRequests(backend)
      expect(requests.map(described)).toEqual([
        {
          path: '/api/v1/exports/xlsx',
          query: { department: 'micro', from: '2026-10-01', to: '2026-10-31', facility: 'DEMO-B' },
        },
      ])
      expectNoWordJoiner(dialog, requests)
    })

    it('names the code alone when the facility list failed', async () => {
      const backend = asMicro(MICRO_HEAD, {
        facilityList: () => jsonResponse(500, problem(500, 'Internal Server Error')),
      })
      renderRoute('/d/micro?range=90d&facility=DEMO-B')
      expect(
        await screen.findByText(
          'The facility list could not be loaded. Reload the page to try again.',
          {},
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      const user = userEvent.setup()
      await user.click(screen.getByRole('button', { name: 'Export' }))
      const dialog = await screen.findByRole('dialog', { name: 'Export cultures' })
      expect(facilityRow(dialog)).toHaveTextContent(/^DEMO-B$/)
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await waitFor(() => expect(saved).toHaveLength(1))
      expectNoWordJoiner(dialog, exportRequests(backend))
    })

    it('a facility change with the dialog open forgets the outcome and follows the new facility', async () => {
      const backend = asMicro()
      const { user, dialog, router } = await openCultures('/d/micro?range=90d&facility=NARH')
      await waitFor(() =>
        expect(facilityRow(dialog)).toHaveTextContent('NARH – New Amsterdam Regional Hospital'),
      )
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await waitFor(() => expect(status(dialog)).toHaveTextContent('File downloaded'))

      goToFacility(router, 'GPH')
      await waitFor(() =>
        expect(facilityRow(dialog)).toHaveTextContent('GPH – Georgetown Public Hospital'),
      )
      expect(screen.getByRole('dialog', { name: 'Export cultures' })).toBe(dialog)
      expect(status(dialog)).not.toHaveTextContent('File downloaded')
      expect(within(dialog).getByRole('button', { name: 'Cancel' })).toBeVisible()

      // All facilities, the dialog still open: the facility is no longer sent.
      goToFacility(router, null)
      await waitFor(() => expect(facilityRow(dialog)).toHaveTextContent(/^All facilities$/))
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await waitFor(() => expect(saved).toHaveLength(2))
      expect(saved.map((file) => file.fileName)).toEqual([
        'micro-NARH-2026-08-21-2026-11-18.xlsx',
        'micro-all-facilities-2026-08-21-2026-11-18.xlsx',
      ])
      expect(exportRequests(backend).map(described)).toEqual([
        {
          path: '/api/v1/exports/xlsx',
          query: { department: 'micro', range: '90d', facility: 'NARH' },
        },
        { path: '/api/v1/exports/xlsx', query: { department: 'micro', range: '90d' } },
      ])
    })

    it('a 422 for one facility does not block another facility over the same range', async () => {
      const backend = asMicro(MICRO_HEAD, {
        exports: (request) =>
          new URL(request.url).searchParams.get('facility') == null
            ? jsonResponse(422, problem(422, 'Too many rows', { maxRows: 100000 }))
            : undefined,
      })
      const { user, dialog, router } = await openCultures('/d/micro?range=90d')
      const excel = within(dialog).getByRole('button', { name: 'Export to Excel' })
      await user.click(excel)
      await waitFor(() => expect(status(dialog)).toHaveTextContent('Choose a shorter time range.'))
      expect(status(dialog)).toHaveTextContent('Too many cultures for one export.')
      expect(status(dialog)).toHaveTextContent('An export holds at most 100,000 cultures.')
      expect(excel).toHaveAttribute('aria-disabled', 'true')

      goToFacility(router, 'NARH')
      await waitFor(() =>
        expect(facilityRow(dialog)).toHaveTextContent('NARH – New Amsterdam Regional Hospital'),
      )
      expect(status(dialog)).not.toHaveTextContent('Choose a shorter time range.')
      const ready = within(dialog).getByRole('button', { name: 'Export to Excel' })
      expect(ready).not.toHaveAttribute('aria-disabled')
      await user.click(ready)
      await waitFor(() => expect(saved).toHaveLength(1))
      expect(saved[0]!.fileName).toBe('micro-NARH-2026-08-21-2026-11-18.xlsx')

      // Back to all facilities: still refused, without asking the server.
      goToFacility(router, null)
      await waitFor(() => expect(status(dialog)).toHaveTextContent('Choose a shorter time range.'))
      expect(exportRequests(backend)).toHaveLength(2)
    })

    it.each([
      ['an unknown code (the API’s 404)', 'XYZ', 'XYZ – not found'],
      ['text that is not a code', 'gph', 'gph – not found'],
    ])(
      'blocks the export for %s, as the page shows "Facility not found", and sends nothing',
      async (_, facility, shown) => {
        const backend = asMicro()
        renderRoute(`/d/micro?range=90d&facility=${facility}`)
        expect(
          await screen.findByRole(
            'heading',
            { level: 2, name: 'Facility not found' },
            { timeout: 5_000 },
          ),
        ).toBeVisible()
        const user = userEvent.setup()
        await user.click(screen.getByRole('button', { name: 'Export' }))
        const dialog = await screen.findByRole('dialog', { name: 'Export cultures' })
        // The same layout, the action unavailable with its reason.
        expect(facilityRow(dialog)).toHaveTextContent(shown)
        expect(status(dialog)).toHaveTextContent(FACILITY_NOT_FOUND_LINE)
        expect(within(dialog).getByRole('radio', { name: 'Excel (.xlsx)' })).toBeVisible()
        const excel = within(dialog).getByRole('button', { name: 'Export to Excel' })
        expect(excel).toHaveAttribute('aria-disabled', 'true')
        expect(excel).toHaveAccessibleDescription(new RegExp(FACILITY_NOT_FOUND_LINE))
        // Announced with the dialog on open, not only when focus reaches the action
        // (browser review, S3b.12): the alert beside the description.
        expect(describedBy(dialog).sort()).toEqual(
          ['export-facility-not-found', descriptionId(dialog)].sort(),
        )
        expect(dialog).toHaveAccessibleDescription(new RegExp(FACILITY_NOT_FOUND_LINE))
        expect(dialog).toHaveAccessibleDescription(
          /Every culture received in the period, one row per culture/,
        )
        await user.click(excel)
        excel.focus()
        await user.keyboard('{Enter}')
        await user.click(within(dialog).getByRole('radio', { name: 'CSV (.csv)' }))
        await user.click(within(dialog).getByRole('button', { name: 'Export to CSV' }))
        expect(exportRequests(backend)).toEqual([])
        expect(saved).toEqual([])
      },
    )

    it('a 404 "Facility not found." from the export itself: says so, saves nothing, and another facility can be exported', async () => {
      // NARH was listed when the page loaded; by the time of the export it is not.
      const backend = asMicro(MICRO_HEAD, {
        exports: (request) =>
          new URL(request.url).searchParams.get('facility') === 'NARH'
            ? jsonResponse(404, problem(404, 'Not Found', { detail: 'Facility not found.' }))
            : undefined,
      })
      const opened = await openCultures('/d/micro?range=90d&facility=NARH')
      const { user, router } = opened
      let { dialog } = opened
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      const alert = await within(dialog).findByRole('alert')
      expect(alert).toHaveTextContent(`Facility not found${FACILITY_NOT_FOUND_LINE}`)
      // Not the generic failure, and no file.
      expect(dialog).not.toHaveTextContent('The file could not be created.')
      expect(within(dialog).queryByRole('button', { name: 'Try again' })).toBeNull()
      expect(saved).toEqual([])
      // The action stays available.
      expect(within(dialog).getByRole('button', { name: 'Export to Excel' })).not.toHaveAttribute(
        'aria-disabled',
      )
      // The Facility row agrees with the alert, as in the page's not-found state (browser
      // review, S3b.12); a format change keeps both. The dialog's description is unchanged.
      expect(facilityRow(dialog)).toHaveTextContent(/^NARH – not found$/)
      expect(describedBy(dialog)).toEqual([descriptionId(dialog)])
      await user.click(within(dialog).getByRole('radio', { name: 'CSV (.csv)' }))
      expect(facilityRow(dialog)).toHaveTextContent(/^NARH – not found$/)
      expect(within(dialog).getByRole('alert')).toHaveTextContent(FACILITY_NOT_FOUND_LINE)
      const csv = within(dialog).getByRole('button', { name: 'Export to CSV' })
      expect(csv).not.toHaveAttribute('aria-disabled')

      // Closed and opened again: the row names the facility again, with no alert.
      await user.keyboard('{Escape}')
      await waitFor(() =>
        expect(screen.queryByRole('dialog', { name: 'Export cultures' })).toBeNull(),
      )
      await user.click(screen.getByRole('button', { name: 'Export' }))
      dialog = await screen.findByRole('dialog', { name: 'Export cultures' })
      expect(facilityRow(dialog)).toHaveTextContent(/^NARH – New Amsterdam Regional Hospital$/)
      expect(within(dialog).queryByRole('alert')).toBeNull()

      // A second try (the format chosen stays CSV) gets the same answer; then another facility
      // in the address clears it.
      await user.click(within(dialog).getByRole('button', { name: 'Export to CSV' }))
      await within(dialog).findByRole('alert')
      expect(facilityRow(dialog)).toHaveTextContent(/^NARH – not found$/)

      goToFacility(router, 'GPH')
      await waitFor(() =>
        expect(facilityRow(dialog)).toHaveTextContent('GPH – Georgetown Public Hospital'),
      )
      expect(within(dialog).queryByRole('alert')).toBeNull()
      await user.click(within(dialog).getByRole('radio', { name: 'Excel (.xlsx)' }))
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await waitFor(() => expect(saved).toHaveLength(1))
      expect(saved[0]!.fileName).toBe('micro-GPH-2026-08-21-2026-11-18.xlsx')
      expect(exportRequests(backend).map(described)).toEqual([
        {
          path: '/api/v1/exports/xlsx',
          query: { department: 'micro', range: '90d', facility: 'NARH' },
        },
        {
          path: '/api/v1/exports/csv',
          query: { department: 'micro', range: '90d', facility: 'NARH' },
        },
        {
          path: '/api/v1/exports/xlsx',
          query: { department: 'micro', range: '90d', facility: 'GPH' },
        },
      ])
    })

    it('after the export’s own 404, any change of facility or period starts clean, also a change back to the same facility (code review round 3)', async () => {
      asMicro(MICRO_HEAD, {
        exports: (request) =>
          new URL(request.url).searchParams.get('facility') === 'NARH'
            ? jsonResponse(404, problem(404, 'Not Found', { detail: 'Facility not found.' }))
            : undefined,
      })
      const { user, dialog, router } = await openCultures('/d/micro?range=90d&facility=NARH')
      const NARH = /^NARH – New Amsterdam Regional Hospital$/
      await waitFor(() => expect(facilityRow(dialog)).toHaveTextContent(NARH))
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await within(dialog).findByRole('alert')
      expect(facilityRow(dialog)).toHaveTextContent(/^NARH – not found$/)

      // NARH, then GPH, then NARH again (as browser Back would), the dialog open throughout.
      goToFacility(router, 'GPH')
      await waitFor(() =>
        expect(facilityRow(dialog)).toHaveTextContent('GPH – Georgetown Public Hospital'),
      )
      goToFacility(router, 'NARH')
      await waitFor(() => expect(facilityRow(dialog)).toHaveTextContent(NARH))
      expect(screen.getByRole('dialog', { name: 'Export cultures' })).toBe(dialog)
      expect(within(dialog).queryByRole('alert')).toBeNull()
      const excel = within(dialog).getByRole('button', { name: 'Export to Excel' })
      expect(excel).not.toHaveAttribute('aria-disabled')

      // The 404 again, then a range change for the same facility: clean as well.
      await user.click(excel)
      await within(dialog).findByRole('alert')
      expect(facilityRow(dialog)).toHaveTextContent(/^NARH – not found$/)
      act(() => {
        router.history.push('/d/micro?range=30d&facility=NARH')
      })
      await waitFor(() =>
        expect(dialog.querySelector('[data-slot="export-period"]')).toHaveTextContent(
          /^20 Oct\s–\s18 Nov 2026 \(30 days, Guyana time\)$/,
        ),
      )
      expect(facilityRow(dialog)).toHaveTextContent(NARH)
      expect(within(dialog).queryByRole('alert')).toBeNull()
      expect(within(dialog).getByRole('button', { name: 'Export to Excel' })).not.toHaveAttribute(
        'aria-disabled',
      )
    })

    /**
     * The with-charts hint for cultures (plan S3.10, cut line table; switched by U2, U2-8),
     * naming the antibiogram (S3b.13 U6d). No page count: the Microbiology file's pages are
     * computed from the layout (D118), at least three.
     */
    const CULTURES_PDF_HINT =
      'The dashboard’s key figures and two charts for this period and facility, with the tables behind them and the antibiogram, without the rows.'

    it('offers the PDF summary for cultures with its pinned hint, after CSV, Excel staying the default (S3.10)', async () => {
      asMicro()
      const { user, dialog } = await openCultures('/d/micro?range=90d')
      expect(
        within(dialog)
          .getAllByRole('radio')
          .map((radio) => radio.id),
      ).toEqual(['export-format', 'export-format-csv', 'export-format-pdf'])
      expect(within(dialog).getByRole('radio', { name: 'Excel (.xlsx)' })).toBeChecked()
      const pdf = within(dialog).getByRole('radio', { name: 'PDF summary (.pdf)' })
      expect(pdf).toHaveAccessibleDescription(CULTURES_PDF_HINT)
      // The page count depends on the layout (D118), so the hint never states one.
      expect(CULTURES_PDF_HINT).not.toMatch(/\bpages?\b/i)
      // No single-word last line (S3.10 U2 browser review, deferred to S3.6): the hint and the
      // description wrap with text-wrap: pretty.
      expect(dialog.querySelector('#export-format-pdf-hint')).toHaveClass('text-pretty')
      expect(dialog.querySelector('[data-slot="dialog-description"]')).toHaveClass('text-pretty')
      await user.click(pdf)
      expect(within(dialog).getByRole('button', { name: 'Export PDF summary' })).toBeVisible()
      // Figures only (D51), the new hint included.
      expect(dialog.textContent).not.toMatch(D51_BANNED)
      expect(dialog.textContent).not.toMatch(TREATMENT_WORDS)
    })

    it('exports the PDF summary for DEMO-B with the facility code, then for all facilities without it (S3.10)', async () => {
      const backend = asMicro(DIRECTOR_WITH_MICRO)
      const { user, dialog, router } = await openCultures('/d/micro?range=90d&facility=DEMO-B')
      await waitFor(() =>
        expect(facilityRow(dialog)).toHaveTextContent(/^DEMO-B – Demo Hospital B \(made-up\)$/),
      )
      await user.click(within(dialog).getByRole('radio', { name: 'PDF summary (.pdf)' }))
      await user.click(within(dialog).getByRole('button', { name: 'Export PDF summary' }))
      await waitFor(() => expect(saved).toHaveLength(1))
      expect(saved[0]!.fileName).toBe('micro-DEMO-B-2026-08-21-2026-11-18.pdf')
      expect(saved[0]!.blob.type).toBe('application/pdf')
      expect(status(dialog)).toHaveTextContent('micro-DEMO-B-2026-08-21-2026-11-18.pdf')

      // All facilities, the dialog still open and PDF still chosen.
      goToFacility(router, null)
      await waitFor(() => expect(facilityRow(dialog)).toHaveTextContent(/^All facilities$/))
      expect(within(dialog).getByRole('radio', { name: 'PDF summary (.pdf)' })).toBeChecked()
      await user.click(within(dialog).getByRole('button', { name: 'Export PDF summary' }))
      await waitFor(() => expect(saved).toHaveLength(2))
      expect(saved[1]!.fileName).toBe('micro-all-facilities-2026-08-21-2026-11-18.pdf')

      const requests = exportRequests(backend)
      expect(requests.map(described)).toEqual([
        {
          path: '/api/v1/exports/pdf',
          query: { department: 'micro', range: '90d', facility: 'DEMO-B' },
        },
        { path: '/api/v1/exports/pdf', query: { department: 'micro', range: '90d' } },
      ])
      expectNoWordJoiner(dialog, requests)
    })

    it('a 422 for culture rows does not block the PDF summary of the same period and facility (S3.10)', async () => {
      const backend = asMicro(MICRO_HEAD, {
        exports: (request) =>
          new URL(request.url).pathname.endsWith('/pdf')
            ? undefined
            : jsonResponse(422, problem(422, 'Too many rows', { maxRows: 100000 })),
      })
      const { user, dialog } = await openCultures('/d/micro?range=90d')
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      await waitFor(() =>
        expect(status(dialog)).toHaveTextContent('Too many cultures for one export.'),
      )
      await user.click(within(dialog).getByRole('radio', { name: 'PDF summary (.pdf)' }))
      expect(status(dialog)).not.toHaveTextContent('Too many cultures for one export.')
      const pdf = within(dialog).getByRole('button', { name: 'Export PDF summary' })
      expect(pdf).not.toHaveAttribute('aria-disabled')
      await user.click(pdf)
      await waitFor(() => expect(saved).toHaveLength(1))
      expect(saved[0]!.fileName).toBe('micro-all-facilities-2026-08-21-2026-11-18.pdf')
      await user.click(within(dialog).getByRole('radio', { name: 'Excel (.xlsx)' }))
      expect(status(dialog)).toHaveTextContent('Too many cultures for one export.')
      expect(within(dialog).getByRole('button', { name: 'Export to Excel' })).toHaveAttribute(
        'aria-disabled',
        'true',
      )
      expect(exportRequests(backend).map((request) => described(request).path)).toEqual([
        '/api/v1/exports/xlsx',
        '/api/v1/exports/pdf',
      ])
    })

    it('a facility the page does not find blocks the PDF summary too, and sends nothing (S3.10)', async () => {
      const backend = asMicro()
      renderRoute('/d/micro?range=90d&facility=XYZ')
      expect(
        await screen.findByRole(
          'heading',
          { level: 2, name: 'Facility not found' },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      const user = userEvent.setup()
      await user.click(screen.getByRole('button', { name: 'Export' }))
      const dialog = await screen.findByRole('dialog', { name: 'Export cultures' })
      await user.click(within(dialog).getByRole('radio', { name: 'PDF summary (.pdf)' }))
      const pdf = within(dialog).getByRole('button', { name: 'Export PDF summary' })
      expect(pdf).toHaveAttribute('aria-disabled', 'true')
      expect(pdf).toHaveAccessibleDescription(new RegExp(FACILITY_NOT_FOUND_LINE))
      await user.click(pdf)
      expect(exportRequests(backend)).toEqual([])
      expect(saved).toEqual([])
    })

    it('never takes a facility name from the dashboard’s on-screen helpers (source check)', () => {
      const folder = dirname(fileURLToPath(import.meta.url))
      const sources = readdirSync(folder).filter(
        (name) => /\.(ts|tsx)$/.test(name) && !/\.test\.(ts|tsx)$/.test(name),
      )
      expect(sources).toContain('ExportDialog.tsx')
      for (const name of sources) {
        const source = readFileSync(join(folder, name), 'utf8')
        expect(source, name).not.toMatch(/\b(facilityPhrase|unbrokenName)\b/)
        expect(source, name).not.toMatch(/from '[^']*amrView'/)
        expect(source, name).not.toContain(WORD_JOINER)
      }
    })

    it('no export source or test holds a literal word joiner (source check)', () => {
      // Built from its code, so this file never holds the character itself.
      const joiner = String.fromCharCode(0x2060)
      const folder = dirname(fileURLToPath(import.meta.url))
      const api = join(folder, '..', '..', 'api')
      const files = [
        ...readdirSync(folder)
          .filter((name) => /\.(ts|tsx)$/.test(name))
          .map((name) => join(folder, name)),
        join(api, 'exports.ts'),
        join(api, 'exports.test.ts'),
      ]
      expect(files.map((file) => file.replace(/\\/g, '/'))).toEqual(
        expect.arrayContaining([
          expect.stringMatching(/features\/exports\/ExportDialog\.tsx$/),
          expect.stringMatching(/features\/exports\/ExportDialog\.test\.tsx$/),
          expect.stringMatching(/api\/exports\.ts$/),
          expect.stringMatching(/api\/exports\.test\.ts$/),
        ]),
      )
      for (const file of files) {
        expect(readFileSync(file, 'utf8').includes(joiner), file).toBe(false)
      }
    })
  })

  describe('outside clicks, focus and the introduction for each format (S3.6)', () => {
    const RESULTS_INTRO =
      'Every result received in the period, released or not. Patient codes and accession numbers are left out.'
    const RESULTS_PDF_INTRO =
      'A summary of the dashboard for this period. It lists no individual results, patient codes or accession numbers.'
    const overlay = () => document.querySelector<HTMLElement>('[data-slot="dialog-overlay"]')!
    /** A real click on the dimmed backdrop (the page behind has pointer events off while open). */
    const clickOutside = () => userEvent.setup({ pointerEventsCheck: 0 }).click(overlay())

    it('a click outside while the file is prepared keeps the dialog, the focus and the download', async () => {
      let release: (() => void) | undefined
      let sentSignal: AbortSignal | undefined
      const held = new Promise<void>((resolve) => {
        release = resolve
      })
      asUser('haemchem.head', {
        exports: async (request) => {
          sentSignal = request.signal
          await held
          return new Response('Row', {
            status: 200,
            headers: { 'Content-Disposition': 'attachment; filename="kept.xlsx"' },
          })
        },
      })
      const { user, dialog } = await openExport('/d/haem-chem')
      await user.click(within(dialog).getByRole('button', { name: 'Export to Excel' }))
      const preparing = await within(dialog).findByRole('button', { name: 'Preparing the file…' })
      expect(preparing).toHaveFocus()

      // The press on the backdrop is stopped before the browser moves focus...
      expect(fireEvent.mouseDown(overlay())).toBe(false)
      // ...and a whole click on it does not close the dialog.
      await clickOutside()
      await new Promise((resolve) => setTimeout(resolve, 20))
      expect(screen.getByRole('dialog', { name: 'Export results' })).toBe(dialog)
      expect(preparing).toHaveFocus()
      expect(sentSignal?.aborted).toBe(false)

      release?.()
      await waitFor(() => expect(saved.map((file) => file.fileName)).toEqual(['kept.xlsx']))
      await waitFor(() => expect(status(dialog)).toHaveTextContent('File downloaded'))
    })

    it('a click outside when nothing is on its way closes the dialog, and the chosen format is kept', async () => {
      asUser('haemchem.head')
      const { user, dialog } = await openExport('/d/haem-chem')
      await user.click(within(dialog).getByRole('radio', { name: 'CSV (.csv)' }))
      expect(fireEvent.mouseDown(overlay())).toBe(true)
      await clickOutside()
      await waitFor(() =>
        expect(screen.queryByRole('dialog', { name: 'Export results' })).not.toBeInTheDocument(),
      )
      await user.click(screen.getByRole('button', { name: 'Export' }))
      const reopened = await screen.findByRole('dialog', { name: 'Export results' })
      expect(within(reopened).getByRole('radio', { name: 'CSV (.csv)' })).toBeChecked()
    })

    it('focus enters the format group on the checked option, on open, on reopening and when Tab wraps', async () => {
      asUser('haemchem.head')
      const { user, dialog } = await openExport('/d/haem-chem')
      const radio = (name: string) => within(dialog).getByRole('radio', { name })
      // Only the checked option is in the Tab order.
      expect(radio('Excel (.xlsx)')).toHaveAttribute('tabindex', '0')
      expect(radio('CSV (.csv)')).toHaveAttribute('tabindex', '-1')
      expect(radio('PDF summary (.pdf)')).toHaveAttribute('tabindex', '-1')
      await waitFor(() => expect(radio('Excel (.xlsx)')).toHaveFocus())

      await user.click(radio('PDF summary (.pdf)'))
      expect(radio('PDF summary (.pdf)')).toHaveAttribute('tabindex', '0')
      expect(radio('Excel (.xlsx)')).toHaveAttribute('tabindex', '-1')
      // Tab: Cancel, then the action, then back round to the checked option, not to Excel.
      await user.tab()
      expect(within(dialog).getByRole('button', { name: 'Cancel' })).toHaveFocus()
      await user.tab()
      expect(within(dialog).getByRole('button', { name: 'Export PDF summary' })).toHaveFocus()
      await user.tab()
      expect(radio('PDF summary (.pdf)')).toHaveFocus()
      // Shift+Tab from the group leaves it, round to the action.
      await user.tab({ shift: true })
      expect(within(dialog).getByRole('button', { name: 'Export PDF summary' })).toHaveFocus()

      // Reopened: focus starts on the option still chosen.
      await user.click(within(dialog).getByRole('button', { name: 'Cancel' }))
      await user.click(screen.getByRole('button', { name: 'Export' }))
      const reopened = await screen.findByRole('dialog', { name: 'Export results' })
      await waitFor(() =>
        expect(within(reopened).getByRole('radio', { name: 'PDF summary (.pdf)' })).toHaveFocus(),
      )
    })

    it('the introduction fits the format: the PDF summary is not described by its rows', async () => {
      asUser('haemchem.head')
      const { user, dialog } = await openExport('/d/haem-chem')
      expect(dialog).toHaveAccessibleDescription(RESULTS_INTRO)
      await user.click(within(dialog).getByRole('radio', { name: 'PDF summary (.pdf)' }))
      expect(dialog).toHaveAccessibleDescription(RESULTS_PDF_INTRO)
      expect(dialog.querySelector('[data-slot="dialog-description"]')!.textContent).not.toMatch(
        /\brows?\b/,
      )
      await user.click(within(dialog).getByRole('radio', { name: 'CSV (.csv)' }))
      expect(dialog).toHaveAccessibleDescription(RESULTS_INTRO)
    })

    it('the cultures introduction fits the PDF summary too', async () => {
      stubAmrBackend({ me: MICRO_HEAD, now: NOW })
      signIn(
        `test-token-${MICRO_HEAD.username}`,
        new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString(),
      )
      await import('@/features/amr/AmrDashboardPage')
      renderRoute('/d/micro?range=90d')
      await screen.findByRole(
        'heading',
        { level: 1, name: 'Microbiology dashboard' },
        { timeout: 5_000 },
      )
      const user = userEvent.setup()
      await user.click(screen.getByRole('button', { name: 'Export' }))
      const dialog = await screen.findByRole('dialog', { name: 'Export cultures' })
      await user.click(within(dialog).getByRole('radio', { name: 'PDF summary (.pdf)' }))
      expect(dialog).toHaveAccessibleDescription(
        'A summary of the dashboard for this period and facility. It lists no individual cultures, patient codes or accession numbers.',
      )
    })
  })
})
