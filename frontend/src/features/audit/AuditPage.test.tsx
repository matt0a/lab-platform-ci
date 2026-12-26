import { onlineManager } from '@tanstack/react-query'
import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import type { AuditEvent, AuditEventPage } from '@/api/audit'
import type { Me } from '@/api/auth'
import { api } from '@/api/client'
import {
  jsonResponse,
  problem,
  resetSession,
  sentRequests,
  signIn,
  stubFetch,
} from '@/test/fakeApi'
import {
  CURSOR_REFUSAL,
  decodeFakeCursor,
  encodeFakeCursor,
  invalidRequest,
  OFFSET_PAGE_REFUSED,
  readWindow,
  refusedOffsetPage,
} from '@/test/fakeCursor'
import { ME_FIXTURES, type SeededLogin } from '@/test/meFixtures'
import {
  expectAvailableStep,
  expectHeldLink,
  expectNoCurrentPage,
  expectPendingLink,
  expectUnavailableStep,
  liveTexts,
  pagerLine,
  watchPagerLine,
} from '@/test/pagerSteps'
import { renderRoute } from '@/test/renderRoute'
import { asRead } from '@/test/text'

/*
 * The audit log page (plan S3.5, D55) on the real route tree against a fake
 * backend: who may see it, the rows in words (metadata only), the filters in
 * the URL and in the API query, pages, and the loading, empty and error
 * states. Synthetic only: role logins, no patient codes or values.
 */

const HOUR = 3_600_000
/** 18 Nov 2026, 12:00 in Guyana. */
const NOW = new Date('2026-11-18T16:00:00Z')

const DEPARTMENTS = [
  { code: 'haem-chem', name: 'Haematology/Chemistry' },
  { code: 'micro', name: 'Microbiology' },
  { code: 'serology', name: 'Serology' },
]

const ROWS: AuditEvent[] = [
  {
    occurredAt: '2026-11-18T15:10:00Z',
    actor: 'serology.entry',
    actorKind: 'USER',
    action: 'RESULT_RECORDED',
    entityType: 'RESULT',
    department: { code: 'serology', name: 'Serology' },
  },
  {
    occurredAt: '2026-11-18T14:00:00Z',
    actor: null,
    actorKind: 'SYSTEM',
    action: 'QC_RUN_REJECT_RULES_ADDED',
    entityType: 'QC_RUN',
    department: { code: 'micro', name: 'Microbiology' },
  },
  {
    occurredAt: '2026-11-17T13:05:00Z',
    actor: 'admin',
    actorKind: 'USER',
    action: 'USER_DISABLED',
    entityType: 'USER',
    department: null,
  },
]

type AuditHandler = (query: Record<string, string>) => Response | Promise<Response> | undefined

interface Options {
  /** Answers `GET /audit-events`; `undefined` falls back to the default page. */
  audit?: AuditHandler
}

function auditPage(
  items: AuditEvent[],
  total = items.length,
  cursors: { nextCursor?: string | null; previousCursor?: string | null } = {},
): AuditEventPage {
  return {
    items,
    size: 50,
    totalItems: total,
    departments: DEPARTMENTS,
    nextCursor: cursors.nextCursor ?? null,
    previousCursor: cursors.previousCursor ?? null,
  }
}

/** `count` synthetic records, a minute apart, newest first. */
const recordsOf = (count: number): AuditEvent[] =>
  Array.from({ length: count }, (_, index) => ({
    occurredAt: new Date(NOW.getTime() - (index + 1) * 60_000).toISOString(),
    actor: 'serology.entry',
    actorKind: 'USER' as const,
    action: 'RESULT_RECORDED',
    entityType: 'RESULT',
    department: { code: 'serology', name: 'Serology' },
  }))
/** 52 synthetic records: two pages of 50 (M1.15). */
const MANY: AuditEvent[] = recordsOf(52)
/** 120 synthetic records: three pages of 50 (M1.16a). */
const MANY_THREE: AuditEvent[] = recordsOf(120)
/** Each record's id for the fake's keyset (the API keys on time and audit row id). */
const IDS = new Map(
  [...MANY, ...MANY_THREE].map((event, index) => [
    event,
    `0193a1b2-0000-7000-8000-${String(index + 1).padStart(12, '0')}`,
  ]),
)

/**
 * `GET /audit-events` paged by cursor as the API pages it (M1.12): newest first, 50 a page,
 * filtered by department and action; a malformed cursor is a 400 on `cursor`.
 */
function pagedAudit(rows: AuditEvent[]): (query: Record<string, string>) => Response {
  return (query) => {
    const matching = rows.filter(
      (event) =>
        (!query.action || event.action === query.action) &&
        (!query.department || event.department?.code === query.department),
    )
    const cursor = query.cursor ? decodeFakeCursor(query.cursor) : null
    if (query.cursor && !cursor) return jsonResponse(400, CURSOR_REFUSAL)
    const window = readWindow(
      matching,
      (event) => ({ at: event.occurredAt, id: IDS.get(event) ?? '' }),
      false,
      50,
      cursor ? { cursor } : { offset: 0 },
    )
    return jsonResponse(200, auditPage(window.items, matching.length, window))
  }
}

/** A synthetic position after every record (1 Jan 2000): its page has no rows. */
const PAST_THE_END = encodeFakeCursor({
  dir: 'after',
  at: '2000-01-01T00:00:00Z',
  id: '00000000-0000-7000-8000-000000000000',
})

/** The pager's navigation. */
const pager = () => screen.getByRole('navigation', { name: 'Pages' })

/** The `cursor` a pager link leads to. */
const cursorOf = (link: HTMLElement) =>
  new URL(link.getAttribute('href') ?? '', 'http://localhost').searchParams.get('cursor')

/**
 * The API's 400 for a page number on `GET /audit-events` (M1.19), given first by both stubs below,
 * before a test's own answer or a held one (Amendment 17); null otherwise. The API answers 401,
 * then 403, then this; neither stub has a sign-in or permission check of its own.
 */
function refusedAuditPage(request: Request): Response | null {
  const url = new URL(request.url)
  const refused = refusedOffsetPage(url.searchParams)
  if (!refused || url.pathname !== '/api/v1/audit-events' || request.method !== 'GET') return null
  return jsonResponse(400, invalidRequest([refused]))
}

function asMe(me: Me, options: Options = {}) {
  const backend = stubFetch((request) => {
    const refused = refusedAuditPage(request)
    if (refused) return refused
    const url = new URL(request.url)
    if (url.pathname === '/api/v1/me') return jsonResponse(200, me)
    if (url.pathname === '/api/v1/audit-events') {
      const query = Object.fromEntries(url.searchParams)
      return options.audit?.(query) ?? jsonResponse(200, auditPage(ROWS))
    }
    return jsonResponse(404, problem(404, 'Not Found'))
  })
  signIn(`test-token-${me.username}`, new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString())
  return backend
}

const asUser = (login: SeededLogin, options: Options = {}) => asMe(ME_FIXTURES[login], options)

function auditRequests(backend: ReturnType<typeof stubFetch>) {
  return sentRequests(backend)
    .map((request) => new URL(request.url))
    .filter((url) => url.pathname === '/api/v1/audit-events')
    .map((url) => Object.fromEntries(url.searchParams))
}

/** A backend whose audit answers wait until released (the loading state). */
function heldBackend(me: Me) {
  let release: (response: Response) => void = () => undefined
  const held = new Promise<Response>((resolve) => {
    release = resolve
  })
  signIn(`test-token-${me.username}`, new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString())
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: RequestInfo | URL) => {
      const request = input instanceof Request ? input : new Request(input)
      const refused = refusedAuditPage(request)
      if (refused) return refused
      const path = new URL(request.url).pathname
      if (path === '/api/v1/me') return jsonResponse(200, me)
      if (path === '/api/v1/audit-events') return held
      return jsonResponse(404, problem(404, 'Not Found'))
    }),
  )
  return { release: (response: Response) => release(response) }
}

/** The texts of a select's options. */
const optionTexts = (select: HTMLElement) =>
  within(select)
    .getAllByRole('option')
    .map((option) => option.textContent)

async function openAudit(path = '/admin/audit') {
  const view = renderRoute(path)
  await screen.findByRole('heading', { level: 1, name: 'Audit log' }, { timeout: 5_000 })
  return { ...view, user: userEvent.setup() }
}

const table = () => screen.findByRole('table', {}, { timeout: 5_000 })

describe('/admin/audit audit log', () => {
  beforeAll(async () => {
    await import('./AuditPage')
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

  describe('rows', () => {
    it.each(['director', 'admin'] as const)(
      '%s sees every department’s records in words, newest first, metadata only',
      async (login) => {
        const backend = asUser(login)
        await openAudit()
        expect(document.title).toBe('Audit log – NPHRL Lab Data Platform')
        const grid = await table()
        expect(screen.getByText(/^Showing 1 to 3 of 3 records, newest first\./)).toBeVisible()
        // The first page: no cursor and no page number.
        expect(auditRequests(backend)).toEqual([{}])

        const headers = within(grid)
          .getAllByRole('columnheader')
          .map((cell) => cell.textContent)
        expect(headers).toEqual(['Time (Guyana)', 'User', 'Action', 'Record type', 'Department'])
        const rows = within(grid).getAllByRole('row').slice(1)
        expect(rows).toHaveLength(3)

        // 15:10 UTC is 11:10 in Guyana.
        expect(asRead(within(rows[0]!).getByRole('rowheader').textContent ?? '')).toBe(
          '18 Nov 2026, 11:10',
        )
        expect(rows[0]).toHaveTextContent('serology.entry')
        expect(rows[0]).toHaveTextContent('Result entered')
        expect(rows[0]).toHaveTextContent('Result')
        expect(rows[0]).toHaveTextContent('Serology')

        // A system action (no user) in a restricted department.
        expect(within(rows[1]!).getByText('System')).toBeVisible()
        expect(rows[1]).toHaveTextContent('QC run rejected by a rule')
        expect(rows[1]).toHaveTextContent('QC run')
        expect(rows[1]).toHaveTextContent('Microbiology')

        // An action and record kind this screen does not know yet, outside any department.
        expect(rows[2]).toHaveTextContent('User disabled')
        expect(within(rows[2]!).getByText('No department')).toHaveClass('sr-only')
      },
    )

    it('names the user column by the row’s actor kind: a withheld user is never shown as "System" (M3.7a)', async () => {
      const rows: AuditEvent[] = [
        {
          occurredAt: '2026-11-18T15:30:00Z',
          actor: null,
          // WITHHELD appears only on a row with a visible department: a row of no department whose actor is
          // withheld is never listed (unit M3-U3, review 1, point 1).
          actorKind: 'WITHHELD',
          action: 'QC_RUN_REOPENED',
          entityType: 'QC_RUN',
          department: { code: 'haem-chem', name: 'Haematology/Chemistry' },
        },
        {
          occurredAt: '2026-11-18T15:20:00Z',
          actor: null,
          actorKind: 'SYSTEM',
          action: 'QC_RUN_REOPENED',
          entityType: 'QC_RUN',
          department: null,
        },
        {
          occurredAt: '2026-11-18T15:10:00Z',
          actor: 'serology.entry',
          actorKind: 'USER',
          action: 'RESULT_RECORDED',
          entityType: 'RESULT',
          department: { code: 'serology', name: 'Serology' },
        },
      ]
      asUser('director', { audit: () => jsonResponse(200, auditPage(rows)) })
      await openAudit()
      const grid = await table()
      const [withheld, system, user] = within(grid).getAllByRole('row').slice(1)
      const userCell = (row: HTMLElement) => within(row).getAllByRole('cell')[0]!

      expect(userCell(withheld!)).toHaveTextContent(/^User not shown$/)
      expect(within(withheld!).queryByText('System')).toBeNull()
      expect(userCell(system!)).toHaveTextContent(/^System$/)
      expect(within(system!).queryByText('User not shown')).toBeNull()
      expect(userCell(user!)).toHaveTextContent(/^serology\.entry$/)
    })

    it('shows a reference list loaded at start-up as a system record of no department (main-application plan M6.1c)', async () => {
      asUser('director', {
        audit: () =>
          jsonResponse(
            200,
            auditPage([
              {
                occurredAt: '2026-11-18T11:00:00Z',
                actor: null,
                // M3.7a (merged with unit M3-U3): a row with no user is answered as SYSTEM.
                actorKind: 'SYSTEM',
                action: 'REFERENCE_RELEASE_LOADED',
                entityType: 'REFERENCE_RELEASE',
                department: null,
              },
            ]),
          ),
      })
      await openAudit()
      const grid = await table()
      const rows = within(grid).getAllByRole('row').slice(1)
      expect(rows).toHaveLength(1)
      const cells = within(rows[0]!).getAllByRole('cell')
      expect(cells[1]).toHaveTextContent(/^Reference list loaded$/)
      // The record type in the same words as the action (UI review of unit M3-U3, finding 2).
      expect(cells[2]).toHaveTextContent(/^Reference list$/)
      expect(within(rows[0]!).getByText('System')).toBeVisible()
      expect(within(rows[0]!).getByText('No department')).toHaveClass('sr-only')
    })

    it('pages through the records by cursor, and focuses the row count after a page link', async () => {
      const backend = asUser('director', { audit: pagedAudit(MANY) })
      const { router, user } = await openAudit()
      await table()
      expect(screen.getByText(/^Showing 1 to 50 of 52 records/)).toBeVisible()
      expect(screen.queryByLabelText(/per page/)).toBeNull()
      // Nowhere to go back to: an unavailable step (Amendment 10: the link role, disabled).
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'Previous page' }))
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'First page' }))
      expect(pagerLine()).toHaveTextContent('1 to 50 of 52')

      const next = within(pager()).getByRole('link', { name: 'Next page' })
      const cursor = cursorOf(next)
      await user.click(next)
      await waitFor(() => expect(router.state.location.search).toEqual({ cursor, row: 51 }))
      const summary = await screen.findByText(/^Showing 51 to 52 of 52 records, newest first\./)
      await waitFor(() => expect(summary).toHaveFocus())
      // The page is the cursor alone: no page number, and the row never leaves the browser.
      expect(auditRequests(backend).at(-1)).toEqual({ cursor })
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'Next page' }))
      expect(pagerLine()).toHaveTextContent('51 to 52 of 52')

      // And back: focus moves again, though every cursor page reports page 0.
      screen.getByLabelText('Action').focus()
      await user.click(within(pager()).getByRole('link', { name: 'Previous page' }))
      const first = await screen.findByText(/^Showing 1 to 50 of 52 records/)
      await waitFor(() => expect(first).toHaveFocus())
    })

    it.each([
      ['Ctrl', { ctrlKey: true }],
      ['Cmd', { metaKey: true }],
      ['Shift', { shiftKey: true }],
    ] as const)(
      'a %s-click on a page link (a new tab) asks for no focus: a later refetch leaves focus where it is (Codex round 3)',
      async (_name, modifier) => {
        const backend = asUser('director', { audit: pagedAudit(MANY) })
        const { router, queryClient } = await openAudit()
        await table()
        const next = within(pager()).getByRole('link', { name: 'Next page' })
        // jsdom cannot open a new tab: stop the link's default action after the app has seen the click.
        const stay = (event: Event) => event.preventDefault()
        window.addEventListener('click', stay)
        try {
          fireEvent.click(next, modifier)
        } finally {
          window.removeEventListener('click', stay)
        }
        expect(router.state.location.search).toEqual({})

        const action = screen.getByLabelText('Action')
        action.focus()
        const before = auditRequests(backend).length
        await queryClient.refetchQueries({ queryKey: ['audit-events'] })
        await waitFor(() => expect(auditRequests(backend).length).toBeGreaterThan(before))
        await table()
        expect(action).toHaveFocus()
      },
    )

    it('drops the focus request when the address moves back before the answer arrives', async () => {
      // Answers for the second page wait until released.
      let release: () => void = () => undefined
      const gate = new Promise<void>((resolve) => {
        release = resolve
      })
      const paged = pagedAudit(MANY)
      const backend = asUser('director', {
        audit: (query) => (query.cursor ? gate.then(() => paged(query)) : paged(query)),
      })
      const { router, user, queryClient } = await openAudit()
      await table()
      const next = within(pager()).getByRole('link', { name: 'Next page' })
      const cursor = cursorOf(next)
      await user.click(next)
      await waitFor(() => expect(router.state.location.search).toEqual({ cursor, row: 51 }))
      router.history.back()
      await waitFor(() => expect(router.state.location.search).toEqual({}))
      const action = screen.getByLabelText('Action')
      action.focus()

      // The held answer arrives (into the cache) and the first page is fetched again in the background.
      release()
      const before = auditRequests(backend).length
      await queryClient.refetchQueries({ queryKey: ['audit-events'] })
      await waitFor(() => expect(auditRequests(backend).length).toBeGreaterThan(before))
      expect(action).toHaveFocus()

      // Going to the second page again later, by the browser's forward button, asks for no focus either.
      router.history.forward()
      await screen.findByText(/^Showing 51 to 52 of 52 records/)
      expect(action).toHaveFocus()
    })

    it('says "No more records." for a cursor with no rows after it, with a link to the first page that takes focus there', async () => {
      asUser('director', { audit: pagedAudit(MANY) })
      const { router, user } = await openAudit(`/admin/audit?cursor=${PAST_THE_END}&row=51`)
      expect(
        await screen.findByRole('heading', { name: 'No more records.' }, { timeout: 5_000 }),
      ).toBeVisible()
      expect(screen.queryByText(/^Showing /)).toBeNull()
      const first = screen.getByRole('link', { name: 'Go to the first page' })
      expect(first).toHaveAttribute('href', '/admin/audit')
      await user.click(first)
      await waitFor(() => expect(router.state.location.search).toEqual({}))
      const summary = await screen.findByText(/^Showing 1 to 50 of 52 records/)
      await waitFor(() => expect(summary).toHaveFocus())
      expect(document.activeElement).not.toBe(document.body)
    })

    it('a cursor under filters that now match nothing is "No more records.", not the filters’ empty state', async () => {
      asUser('director', { audit: pagedAudit(MANY) })
      const { router, user } = await openAudit(
        `/admin/audit?action=EXPORT_CREATED&cursor=${PAST_THE_END}&row=51`,
      )
      expect(
        await screen.findByRole('heading', { name: 'No more records.' }, { timeout: 5_000 }),
      ).toBeVisible()
      expect(screen.queryByText('No audit records match these filters.')).toBeNull()
      await user.click(screen.getByRole('link', { name: 'Go to the first page' }))
      await waitFor(() =>
        expect(router.state.location.search).toEqual({ action: 'EXPORT_CREATED' }),
      )
      expect(
        await screen.findByRole('heading', { name: 'No audit records match these filters.' }),
      ).toBeVisible()
    })

    it('Next page leading to no records (the list shrank) moves focus to "No more records."', async () => {
      const rows = [...MANY]
      asUser('director', { audit: (query) => pagedAudit(rows)(query) })
      const { user } = await openAudit()
      await table()
      // The two oldest records go before the next page is asked for.
      rows.splice(50)
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      const heading = await screen.findByRole(
        'heading',
        { name: 'No more records.' },
        { timeout: 5_000 },
      )
      // Focus goes to the answer, as for every other page change (its focusable wrapper).
      await waitFor(() => expect(heading.closest('[tabindex="-1"]')).toHaveFocus())
    })

    it('a cursor the API refuses drops back to the first page, keeping the filters, without an error or a loop', async () => {
      const backend = asUser('director', { audit: pagedAudit(MANY) })
      const { router } = await openAudit(
        '/admin/audit?department=serology&cursor=bm90LWEtY3Vyc29y&row=51',
      )
      await waitFor(() => expect(router.state.location.search).toEqual({ department: 'serology' }))
      await table()
      expect(screen.queryByRole('alert')).toBeNull()
      expect(router.history.length).toBe(1)
      const queries = auditRequests(backend)
      expect(queries).toHaveLength(2)
      expect(queries[0]).toMatchObject({ cursor: 'bm90LWEtY3Vyc29y' })
      expect(queries[1]).toEqual({ department: 'serology' })
    })

    it('keeps the summary of the records on screen while the next page loads, then changes it once', async () => {
      let release: () => void = () => undefined
      const gate = new Promise<void>((resolve) => {
        release = resolve
      })
      const paged = pagedAudit(MANY)
      const backend = asUser('director', {
        audit: (query) => (query.cursor ? gate.then(() => paged(query)) : paged(query)),
      })
      const { router, user } = await openAudit()
      await table()
      const line = screen.getByText(/^Showing /)
      const texts: string[] = [line.textContent ?? '']
      const observer = new MutationObserver(() => {
        if (texts.at(-1) !== line.textContent) texts.push(line.textContent ?? '')
      })
      observer.observe(line, { childList: true, subtree: true, characterData: true })

      const pagerTexts = watchPagerLine()
      const next = within(pager()).getByRole('link', { name: 'Next page' })
      await user.click(next)
      await waitFor(() => expect(line).toHaveTextContent('Updating'))
      expect(line).toHaveTextContent('Showing 1 to 50 of 52 records, newest first. Updating…')
      // Focus stays where it was until the new page is on screen (M1-U6 review round 1).
      expect(next).toHaveFocus()
      expect(line).not.toHaveFocus()
      // The pager's short line keeps the old position with "Updating…" (Amendment 10).
      expect(pagerLine()).toHaveTextContent(/^1 to 50 of 52 Updating…$/)
      // The same Next page, focused and temporarily unavailable: a second press starts nothing.
      expect(within(pager()).getByRole('link', { name: 'Next page' })).toBe(next)
      await expectHeldLink(next, user, () => auditRequests(backend).length, router)
      release()
      await waitFor(() =>
        expect(line).toHaveTextContent('Showing 51 to 52 of 52 records, newest first.'),
      )
      observer.disconnect()
      expect(texts).toEqual([
        'Showing 1 to 50 of 52 records, newest first.',
        'Showing 1 to 50 of 52 records, newest first. Updating…',
        'Showing 51 to 52 of 52 records, newest first.',
      ])
      // The short line changed once too: old position, "Updating…", new position (Amendment 10).
      pagerTexts.stop()
      expect(pagerTexts.texts).toEqual([
        '1 to 50 of 52',
        '1 to 50 of 52 Updating…',
        '51 to 52 of 52',
      ])
      expect(pagerLine()).toHaveTextContent(/^51 to 52 of 52$/)
      // Then focus moves to the row count above the new records.
      await waitFor(() => expect(line).toHaveFocus())
      expect(pagerLine()).not.toHaveFocus()
    })

    it('a page served from the cache is a new page too: the summary changes at once and focus moves', async () => {
      const backend = asUser('director', { audit: pagedAudit(MANY) })
      const { router, user } = await openAudit()
      await table()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await screen.findByText(/^Showing 51 to 52 of 52 records/)
      router.history.back()
      await screen.findByText(/^Showing 1 to 50 of 52 records/)
      const sent = auditRequests(backend).length

      screen.getByLabelText('Action').focus()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      const summary = await screen.findByText(/^Showing 51 to 52 of 52 records/)
      expect(summary).not.toHaveTextContent('Updating')
      // The pager's short line changed at once too, without "Updating…" (Amendment 10).
      expect(pagerLine()).toHaveTextContent(/^51 to 52 of 52$/)
      await waitFor(() => expect(summary).toHaveFocus())
      expect(auditRequests(backend)).toHaveLength(sent)
    })

    it('the row cannot affect data: any row, or none, gives the same request, the same records and no redirect', async () => {
      const backend = asUser('director', { audit: pagedAudit(MANY) })
      const { router, user } = await openAudit()
      await table()
      const cursor = cursorOf(within(pager()).getByRole('link', { name: 'Next page' }))!
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await screen.findByText(/^Showing 51 to 52 of 52 records/)
      const rows = () =>
        screen
          .getAllByRole('row')
          .slice(1)
          .map((tableRow) => tableRow.textContent)
      const first = rows()
      const sent = auditRequests(backend).length

      for (const [row, text] of [
        // Row 3 on the last page: its last row would be 4, not the total (Amendment 10, (d)).
        ['3', 'Showing 2 of 52 records'],
        ['52', 'Showing 2 of 52 records'],
        ['500', 'Showing 2 of 52 records'],
        [null, 'Showing 2 of 52 records'],
      ] as const) {
        await router.navigate({
          href: `/admin/audit?cursor=${cursor}${row === null ? '' : `&row=${row}`}`,
        })
        await waitFor(() => expect(screen.getByText(/^Showing /)).toHaveTextContent(text))
        expect(rows()).toEqual(first)
        expect(router.state.location.search).toEqual(
          row === null ? { cursor } : { cursor, row: Number(row) },
        )
      }
      expect(auditRequests(backend)).toHaveLength(sent)
    })

    it('while the filters change and the old records are still shown, the steps go nowhere', async () => {
      let release: () => void = () => undefined
      const gate = new Promise<void>((resolve) => {
        release = resolve
      })
      const paged = pagedAudit(MANY)
      asUser('director', {
        audit: (query) => (query.action ? gate.then(() => paged(query)) : paged(query)),
      })
      const { router, user } = await openAudit()
      await table()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await screen.findByText(/^Showing 51 to 52 of 52 records/)

      await act(() =>
        router.navigate({ to: '/admin/audit', search: { action: 'RESULT_RECORDED' } }),
      )
      await waitFor(() => expect(screen.getByText(/^Showing /)).toHaveTextContent('Updating'))
      // The old last page's steps: First page and Previous page temporarily unavailable (the same
      // anchors, aria-disabled, addressed to the address being loaded; Amendment 12, Change 2);
      // Next page at the end of the list, a span (Amendment 10, Change 4).
      const steps = within(pager()).getAllByRole('link')
      expect(steps.map((step) => step.textContent)).toEqual([
        'First page',
        'Previous page',
        'Next page',
      ])
      expectPendingLink(steps[0]!)
      expectPendingLink(steps[1]!)
      expectUnavailableStep(steps[2]!)
      expect(screen.getByRole('main').querySelectorAll('a[href*="cursor="]')).toHaveLength(0)

      release()
      await waitFor(() =>
        expect(screen.getByText(/^Showing /)).toHaveTextContent(
          'Showing 1 to 50 of 52 records, newest first.',
        ),
      )
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'Previous page' }))
      expect(
        within(pager()).getByRole('link', { name: 'Next page' }).getAttribute('href'),
      ).toContain('action=RESULT_RECORDED')
    })

    it('"First page": unavailable on the first page; from page 3 it leads to the first page with the filters kept, focus on the count line; Back and Forward walk it (Amendment 10)', async () => {
      asUser('director', { audit: pagedAudit(MANY_THREE) })
      const { router, user } = await openAudit('/admin/audit?action=RESULT_RECORDED')
      await table()
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'First page' }))
      for (const text of [
        'Showing 51 to 100 of 120 records',
        'Showing 101 to 120 of 120 records',
      ]) {
        await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
        await screen.findByText(new RegExp(`^${text}`))
      }
      const third = router.state.location.href
      const thirdRows = screen
        .getAllByRole('row')
        .slice(1)
        .map((tableRow) => tableRow.textContent)
      expect(pagerLine()).toHaveTextContent('101 to 120 of 120')

      const first = within(pager()).getByRole('link', { name: 'First page' })
      expectAvailableStep(first)
      await user.click(first)
      await waitFor(() =>
        expect(router.state.location.search).toEqual({ action: 'RESULT_RECORDED' }),
      )
      const summary = await screen.findByText(/^Showing 1 to 50 of 120 records, newest first\./)
      await waitFor(() => expect(summary).toHaveFocus())
      expect(pagerLine()).toHaveTextContent('1 to 50 of 120')

      router.history.back()
      await screen.findByText(/^Showing 101 to 120 of 120 records/)
      expect(router.state.location.href).toBe(third)
      expect(
        screen
          .getAllByRole('row')
          .slice(1)
          .map((tableRow) => tableRow.textContent),
      ).toEqual(thirdRows)
      expect(pagerLine()).toHaveTextContent('101 to 120 of 120')
      router.history.forward()
      await screen.findByText(/^Showing 1 to 50 of 120 records/)
      expect(router.state.location.search).toEqual({ action: 'RESULT_RECORDED' })
      expect(pagerLine()).toHaveTextContent('1 to 50 of 120')
    })

    it('the pager’s short line: known, unknown, and none without rows (Amendment 10)', async () => {
      asUser('director', { audit: pagedAudit(MANY_THREE) })
      const { router, user } = await openAudit()
      await table()
      const cursor = cursorOf(within(pager()).getByRole('link', { name: 'Next page' }))!
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await screen.findByText(/^Showing 51 to 100 of 120 records/)
      expect(pagerLine()).toHaveTextContent(/^51 to 100 of 120$/)
      expect(pagerLine()!.closest('[role="status"], [role="alert"], [aria-live]')).toBeNull()
      expect(pagerLine()).not.toHaveFocus()
      await router.navigate({ href: `/admin/audit?cursor=${cursor}` })
      await screen.findByText(/^Showing 50 of 120 records/)
      expect(pagerLine()).toHaveTextContent(/^50 shown of 120$/)
      await router.navigate({ href: `/admin/audit?cursor=${PAST_THE_END}` })
      expect(
        await screen.findByRole('heading', { name: 'No more records.' }, { timeout: 5_000 }),
      ).toBeVisible()
      expect(pagerLine()).toBeNull()
    })

    describe('focus after "Go to the first page" (Amendment 10, Change 5)', () => {
      /** Answers asked for without a cursor wait until released. */
      function heldFirstPages(rows: AuditEvent[]) {
        let on = false
        let open: () => void = () => undefined
        let gate = Promise.resolve()
        const paged = pagedAudit(rows)
        return {
          start() {
            gate = new Promise<void>((resolve) => {
              open = resolve
            })
            on = true
          },
          release() {
            on = false
            open()
          },
          audit: (query: Record<string, string>) =>
            on && !query.cursor ? gate.then(() => paged(query)) : paged(query),
        }
      }

      it('a first page with records, delayed: the count line, never the body', async () => {
        const held = heldFirstPages(MANY)
        const backend = asUser('director', { audit: held.audit })
        const { router, user } = await openAudit(`/admin/audit?cursor=${PAST_THE_END}&row=51`)
        await screen.findByRole('heading', { name: 'No more records.' }, { timeout: 5_000 })
        held.start()
        const link = screen.getByRole('link', { name: 'Go to the first page' })
        await user.click(link)
        await waitFor(() => expect(auditRequests(backend).at(-1)).toEqual({}))
        // Until the first page answers: the same link, focused, temporarily unavailable; the old
        // state kept, marked as updating (Amendment 12, Change 2).
        await expectHeldLink(link, user, () => auditRequests(backend).length, router)
        expect(screen.getByRole('heading', { name: 'No more records.' })).toBeVisible()
        expect(document.querySelector('[data-slot="empty-state-updating"]')).toHaveTextContent(
          'Updating…',
        )
        expect(screen.queryByText(/^Showing 1 to 50/)).toBeNull()
        expect(screen.queryByText('Loading the audit log…')).toBeNull()
        expect(liveTexts().filter((text) => /Loading|Showing/.test(text))).toEqual([])
        held.release()
        const summary = await screen.findByText(/^Showing 1 to 50 of 52 records/)
        await waitFor(() => expect(summary).toHaveFocus())
        expect(document.activeElement).not.toBe(document.body)
      })

      it('a first page with records, from the cache: the count line at once', async () => {
        const backend = asUser('director', { audit: pagedAudit(MANY) })
        const { router, user } = await openAudit()
        await table()
        await router.navigate({ href: `/admin/audit?cursor=${PAST_THE_END}&row=51` })
        await screen.findByRole('heading', { name: 'No more records.' }, { timeout: 5_000 })
        const sent = auditRequests(backend).length
        await user.click(screen.getByRole('link', { name: 'Go to the first page' }))
        const summary = await screen.findByText(/^Showing 1 to 50 of 52 records/)
        await waitFor(() => expect(summary).toHaveFocus())
        expect(document.activeElement).not.toBe(document.body)
        expect(auditRequests(backend)).toHaveLength(sent)
      })

      it('a first page with no records (the filters now match nothing), delayed: the empty state’s heading', async () => {
        const held = heldFirstPages(MANY)
        const backend = asUser('director', { audit: held.audit })
        const { router, user } = await openAudit(
          `/admin/audit?action=EXPORT_CREATED&cursor=${PAST_THE_END}&row=51`,
        )
        await screen.findByRole('heading', { name: 'No more records.' }, { timeout: 5_000 })
        held.start()
        const link = screen.getByRole('link', { name: 'Go to the first page' })
        await user.click(link)
        await waitFor(() =>
          expect(auditRequests(backend).at(-1)).toEqual({ action: 'EXPORT_CREATED' }),
        )
        await expectHeldLink(link, user, () => auditRequests(backend).length, router)
        expect(screen.getByRole('heading', { name: 'No more records.' })).toBeVisible()
        expect(screen.queryByText('No audit records match these filters.')).toBeNull()
        expect(liveTexts().filter((text) => /Loading|Showing/.test(text))).toEqual([])
        held.release()
        const heading = await screen.findByRole(
          'heading',
          { name: 'No audit records match these filters.' },
          { timeout: 5_000 },
        )
        expect(heading).toHaveAttribute('tabindex', '-1')
        await waitFor(() => expect(heading).toHaveFocus())
        expect(document.activeElement).not.toBe(document.body)
      })

      it('a first page with no records, from the cache: the empty state’s heading', async () => {
        asUser('director', { audit: pagedAudit(MANY) })
        const { router, user } = await openAudit('/admin/audit?action=EXPORT_CREATED')
        await screen.findByRole(
          'heading',
          { name: 'No audit records match these filters.' },
          { timeout: 5_000 },
        )
        await router.navigate({
          href: `/admin/audit?action=EXPORT_CREATED&cursor=${PAST_THE_END}&row=51`,
        })
        // "No more records." only once the cursor has answered (Amendment 12): never a table.
        expect(screen.queryByRole('table')).toBeNull()
        await screen.findByRole('heading', { name: 'No more records.' }, { timeout: 5_000 })
        await user.click(screen.getByRole('link', { name: 'Go to the first page' }))
        const heading = await screen.findByRole(
          'heading',
          { name: 'No audit records match these filters.' },
          { timeout: 5_000 },
        )
        await waitFor(() => expect(heading).toHaveFocus())
        expect(document.activeElement).not.toBe(document.body)
      })
    })

    it.each([
      ['an uncached cursor', 'cursor'],
      ['a filter change', 'filter'],
    ] as const)(
      'from a settled empty first page to %s: the empty state stays, marked as updating, and "No more records." only once the cursor has answered empty (Amendment 12)',
      async (_, move) => {
        let release: () => void = () => undefined
        let held = false
        const gate = new Promise<void>((resolve) => {
          release = resolve
        })
        const paged = pagedAudit(MANY)
        asUser('director', {
          audit: (query) => (held ? gate.then(() => paged(query)) : paged(query)),
        })
        const { router } = await openAudit('/admin/audit?action=EXPORT_CREATED')
        await screen.findByRole(
          'heading',
          { name: 'No audit records match these filters.' },
          { timeout: 5_000 },
        )
        held = true
        await act(() =>
          move === 'cursor'
            ? router.navigate({
                href: `/admin/audit?action=EXPORT_CREATED&cursor=${PAST_THE_END}&row=51`,
              })
            : router.navigate({
                to: '/admin/audit',
                search: { action: 'EXPORT_CREATED', department: 'serology' },
              }),
        )
        await waitFor(() =>
          expect(document.querySelector('[data-slot="empty-state-updating"]')).toHaveTextContent(
            'Updating…',
          ),
        )
        expect(
          screen.getByRole('heading', { name: 'No audit records match these filters.' }),
        ).toBeVisible()
        expect(screen.queryByRole('heading', { name: 'No more records.' })).toBeNull()
        expect(screen.queryByRole('table')).toBeNull()
        expect(document.querySelector('[data-slot="empty-state"]')).toHaveAttribute(
          'aria-busy',
          'true',
        )
        held = false
        release()
        if (move === 'cursor') {
          expect(
            await screen.findByRole('heading', { name: 'No more records.' }, { timeout: 5_000 }),
          ).toBeVisible()
        } else {
          await waitFor(() =>
            expect(document.querySelector('[data-slot="empty-state-updating"]')).toBeNull(),
          )
        }
        expect(document.querySelector('[data-slot="empty-state-updating"]')).toBeNull()
      },
    )

    it('a page step still loading, superseded by new filters: the filters’ answer takes focus as Apply filters always does, never as the step asked (M1-U6 Codex round 2)', async () => {
      let release: () => void = () => undefined
      const gate = new Promise<void>((resolve) => {
        release = resolve
      })
      const paged = pagedAudit(MANY)
      asUser('director', {
        audit: (query) => (query.cursor ? gate.then(() => paged(query)) : paged(query)),
      })
      const { user } = await openAudit()
      await table()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(screen.getByText(/^Showing /)).toHaveTextContent('Updating'))
      const form = screen.getByRole('form', { name: 'Audit log filters' })
      await user.selectOptions(within(form).getByLabelText('Action'), 'RESULT_RECORDED')
      await user.click(within(form).getByRole('button', { name: 'Apply filters' }))
      // The filters' first page answers (not held); focus goes to it, as after any Apply.
      const answer = await screen.findByText(/^Showing 1 to 50 of 52 records/)
      await waitFor(() => expect(answer).toHaveFocus())
      // The step's page answers later: it takes nothing.
      release()
      await new Promise((resolve) => setTimeout(resolve, 50))
      expect(screen.getByText(/^Showing 1 to 50 of 52 records/)).toHaveFocus()
    })

    it('while Previous page loads: the same anchor, focused and temporarily unavailable; a second click, Enter, a Ctrl-click and a middle click start nothing (Amendment 12)', async () => {
      let release: () => void = () => undefined
      let holding = false
      const gate = new Promise<void>((resolve) => {
        release = resolve
      })
      const paged = pagedAudit(MANY_THREE)
      const backend = asUser('director', {
        audit: (query) => (holding && query.cursor ? gate.then(() => paged(query)) : paged(query)),
      })
      const { router, user } = await openAudit()
      await table()
      // Page 2 by Next page; Previous page from there asks for a cursor not cached: held.
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await screen.findByText(/^Showing 51 to 100 of 120 records/)
      holding = true
      const previous = within(pager()).getByRole('link', { name: 'Previous page' })
      await user.click(previous)
      await waitFor(() => expect(screen.getByText(/^Showing /)).toHaveTextContent('Updating'))
      expect(within(pager()).getByRole('link', { name: 'Previous page' })).toBe(previous)
      await expectHeldLink(previous, user, () => auditRequests(backend).length, router)
      holding = false
      release()
      const summary = await screen.findByText(/^Showing 1 to 50 of 120 records, newest first\.$/)
      await waitFor(() => expect(summary).toHaveFocus())
    })

    it('no paging control is marked as the current page, settled or while a middle page’s request is held (M1-U6 Codex round 3)', async () => {
      let release: () => void = () => undefined
      let holding = false
      const gate = new Promise<void>((resolve) => {
        release = resolve
      })
      const paged = pagedAudit(MANY_THREE)
      asUser('director', {
        audit: (query) => (holding && query.cursor ? gate.then(() => paged(query)) : paged(query)),
      })
      const { user } = await openAudit()
      await table()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await screen.findByText(/^Showing 51 to 100 of 120 records/)
      expectNoCurrentPage()
      holding = true
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(screen.getByText(/^Showing /)).toHaveTextContent('Updating'))
      const steps = within(pager()).getAllByRole('link')
      expect(steps.map((step) => step.textContent)).toEqual([
        'First page',
        'Previous page',
        'Next page',
      ])
      for (const step of steps) expect(step).not.toHaveAttribute('aria-current')
      expectNoCurrentPage()
      holding = false
      release()
      await screen.findByText(/^Showing 101 to 120 of 120 records/)
      expectNoCurrentPage()
    })

    it('has no page limit: a total beyond the old 100,050 shows no note and keeps Next page (M1.15)', async () => {
      const TOTAL = 100_051
      asUser('director', {
        audit: () => jsonResponse(200, auditPage(ROWS, TOTAL, { nextCursor: 'deeper' })),
      })
      await openAudit()
      await table()
      expect(screen.getByText(/^Showing /)).toHaveTextContent(
        /^Showing 1 to 3 of 100,051 records, newest first\.$/,
      )
      expect(screen.queryByText(/Paging stops/)).toBeNull()
      const next = within(pager()).getByRole('link', { name: 'Next page' })
      expect(cursorOf(next)).toBe('deeper')
      expect(
        new URL(next.getAttribute('href') ?? '', 'http://localhost').searchParams.get('row'),
      ).toBe('4')
    })
  })

  describe('filters', () => {
    it('lists every action in words, the reads before the purge of old records (M4.2, M4.5, M6.1c)', async () => {
      asUser('admin')
      await openAudit()
      await table()
      const form = screen.getByRole('form', { name: 'Audit log filters' })
      expect(optionTexts(within(form).getByLabelText('Action'))).toEqual([
        'All actions',
        'Sample registered',
        'Result entered',
        'QC reading entered',
        'QC run rejected by a rule',
        'QC run rejection cleared',
        'QC run reopened',
        'Corrective action recorded',
        'Alert acknowledged',
        'Export created',
        // Main-application plan M3.10: the session store's two actions.
        'Signed in',
        'Session ended',
        // M3.11b: a refused sign-in of a known account.
        'Sign-in refused',
        'Reference list loaded',
        // S5.10h: the files loaded, just before the reads (E101).
        'File uploaded',
        'Sample viewed',
        'Sample looked up',
        'Results listed',
        'Result viewed',
        'Old audit records removed',
        // M4.16a: the retention job's purges.
        'Old working records removed',
      ])
    })

    it('applies department, action and days together, in the URL and the query, from the first page', async () => {
      const backend = asUser('admin')
      // From a cursor page: new filters drop its cursor and row.
      const { router, user } = await openAudit('/admin/audit?cursor=abc&row=51')
      await table()
      const form = screen.getByRole('form', { name: 'Audit log filters' })
      const department = within(form).getByLabelText('Department')
      // Every department of the answer, a restricted one included (the Admin's /me does not list it).
      expect(
        within(department)
          .getAllByRole('option')
          .map((option) => option.textContent),
      ).toEqual(['All departments', 'Haematology/Chemistry', 'Microbiology', 'Serology'])

      await user.selectOptions(department, 'micro')
      await user.selectOptions(within(form).getByLabelText('Action'), 'EXPORT_CREATED')
      fireEvent.change(within(form).getByLabelText('From'), { target: { value: '2026-11-01' } })
      fireEvent.change(within(form).getByLabelText('To'), {
        target: { value: '2026-11-16' },
      })
      await user.click(within(form).getByRole('button', { name: 'Apply filters' }))

      await waitFor(() =>
        expect(router.state.location.search).toEqual({
          department: 'micro',
          action: 'EXPORT_CREATED',
          from: '2026-11-01',
          to: '2026-11-16',
        }),
      )
      await waitFor(() =>
        expect(auditRequests(backend).at(-1)).toEqual({
          department: 'micro',
          action: 'EXPORT_CREATED',
          from: '2026-11-01',
          to: '2026-11-16',
        }),
      )
      expect(screen.getByText(/Audit records matching the filters/)).toBeInTheDocument()
      // The form was not remounted, and focus moved to the answer (design round 1).
      expect(form.isConnected).toBe(true)
      await waitFor(() => expect(screen.getByText(/^Showing 1 to 3 of 3 records/)).toHaveFocus())
    })

    it('a held Apply filters moves focus to the answer once it settles, as it always has (Amendment 12: its own contract)', async () => {
      let release: () => void = () => undefined
      const gate = new Promise<void>((resolve) => {
        release = resolve
      })
      const paged = pagedAudit(MANY)
      asUser('director', {
        audit: (query) => (query.action ? gate.then(() => paged(query)) : paged(query)),
      })
      const { user } = await openAudit()
      await table()
      const form = screen.getByRole('form', { name: 'Audit log filters' })
      await user.selectOptions(within(form).getByLabelText('Action'), 'RESULT_RECORDED')
      const apply = within(form).getByRole('button', { name: 'Apply filters' })
      await user.click(apply)
      await waitFor(() => expect(screen.getByText(/^Showing /)).toHaveTextContent('Updating'))
      // While held, focus stays on the button pressed.
      expect(apply).toHaveFocus()
      release()
      const answer = await screen.findByText(/^Showing 1 to 50 of 52 records, newest first\.$/)
      await waitFor(() => expect(answer).toHaveFocus())
    })

    it('moves focus to the answer after Show all records', async () => {
      asUser('director', {
        audit: (query) => jsonResponse(200, auditPage(query.action ? [] : ROWS)),
      })
      const { user } = await openAudit('/admin/audit?action=NOTIFICATION_ACKNOWLEDGED')
      await user.click(
        await screen.findByRole('link', { name: 'Show all records' }, { timeout: 5_000 }),
      )
      await table()
      await waitFor(() => expect(screen.getByText(/^Showing 1 to 3 of 3 records/)).toHaveFocus())
      expect(screen.getByLabelText('Action')).toHaveValue('')
    })

    it.each([
      ['From', 'Any day'],
      ['To', 'Includes this day'],
    ])(
      'says a half-typed %s date is incomplete as soon as the field is left',
      async (label, empty) => {
        asUser('director')
        await openAudit()
        await table()
        const form = screen.getByRole('form', { name: 'Audit log filters' })
        const input = within(form).getByLabelText(label) as HTMLInputElement
        expect(form).toHaveTextContent(empty)
        Object.defineProperty(input, 'validity', {
          configurable: true,
          value: { ...input.validity, badInput: true, valid: false },
        })
        fireEvent.blur(input)
        expect(await within(form).findByText('Not a complete date')).toBeVisible()
        expect(form).not.toHaveTextContent(empty)
      },
    )

    it.each(['From', 'To'])(
      'refuses a half-typed %s date (the browser reports it empty but bad) and sends nothing',
      async (label) => {
        const backend = asUser('director')
        const { user } = await openAudit()
        await table()
        const before = auditRequests(backend).length
        const form = screen.getByRole('form', { name: 'Audit log filters' })
        const input = within(form).getByLabelText(label) as HTMLInputElement
        // What Chrome reports for "11/20/yyyy": an empty value and validity.badInput.
        Object.defineProperty(input, 'validity', {
          configurable: true,
          value: { ...input.validity, badInput: true, valid: false },
        })
        await user.click(within(form).getByRole('button', { name: 'Apply filters' }))

        const summary = await screen.findByRole('region', { name: 'There is a problem' })
        expect(summary).toHaveTextContent(
          label === 'From'
            ? 'Enter a complete first day, for example 16 Nov 2026, or clear it.'
            : 'Enter a complete last day, for example 16 Nov 2026, or clear it.',
        )
        await waitFor(() => expect(summary).toHaveFocus())
        expect(input).toHaveAttribute('aria-invalid', 'true')
        expect(form).toHaveTextContent('Not a complete date')
        expect(auditRequests(backend)).toHaveLength(before)
      },
    )

    it('refuses a last day before the first with an error summary that takes focus, and sends nothing', async () => {
      const backend = asUser('director')
      const { router, user } = await openAudit()
      await table()
      const before = auditRequests(backend).length
      const form = screen.getByRole('form', { name: 'Audit log filters' })
      fireEvent.change(within(form).getByLabelText('From'), { target: { value: '2026-11-16' } })
      fireEvent.change(within(form).getByLabelText('To'), {
        target: { value: '2026-11-01' },
      })
      await user.click(within(form).getByRole('button', { name: 'Apply filters' }))

      const summary = await screen.findByRole('region', { name: 'There is a problem' })
      expect(summary).toHaveTextContent('There is a problem')
      expect(summary).toHaveTextContent('The last day must be the same as or after the first day.')
      await waitFor(() => expect(summary).toHaveFocus())
      expect(within(form).getByLabelText('To')).toHaveAttribute('aria-invalid', 'true')
      expect(router.state.location.searchStr).toBe('')
      expect(auditRequests(backend)).toHaveLength(before)
    })

    it('starts the form from the URL and shows the dates in house format', async () => {
      asUser('director')
      await openAudit(
        '/admin/audit?department=serology&action=RESULT_RECORDED&from=2026-11-01&to=2026-11-16',
      )
      await table()
      const form = screen.getByRole('form', { name: 'Audit log filters' })
      expect(within(form).getByLabelText('Department')).toHaveValue('serology')
      expect(within(form).getByLabelText('Action')).toHaveValue('RESULT_RECORDED')
      expect(within(form).getByLabelText('From')).toHaveValue('2026-11-01')
      expect(asRead(form.textContent ?? '')).toContain('1 Nov 2026')
      expect(asRead(form.textContent ?? '')).toContain('16 Nov 2026')
    })

    it('drops a department the API does not know from the address, and shows every record', async () => {
      const backend = asUser('director', {
        audit: (query) =>
          query.department
            ? jsonResponse(
                400,
                problem(400, 'Invalid request', {
                  errors: [{ field: 'department', message: 'is not a known department code' }],
                }),
              )
            : undefined,
      })
      const { router } = await openAudit('/admin/audit?department=retired-dept&cursor=abc&row=51')
      await table()
      await waitFor(() => expect(router.state.location.search).toEqual({}))
      expect(auditRequests(backend).at(-1)).toEqual({})
      expect(screen.queryByRole('alert')).toBeNull()
    })
  })

  describe('states', () => {
    it('says it is loading until the answer arrives', async () => {
      const backend = heldBackend(ME_FIXTURES.director)
      await openAudit()
      expect(await screen.findByText('Loading the audit log…')).toBeVisible()
      backend.release(jsonResponse(200, auditPage(ROWS)))
      await table()
    })

    it('names departments from /me while loading, and never shows a code (design round 1)', async () => {
      // The Admin's /me leaves the restricted department out; the address names it by code.
      const backend = heldBackend(ME_FIXTURES.admin)
      await openAudit('/admin/audit?department=micro')
      await screen.findByText('Loading the audit log…')
      const department = screen.getByLabelText('Department')
      expect(department).toHaveValue('micro')
      expect(optionTexts(department)).toEqual([
        'All departments',
        'Haematology/Chemistry',
        'Serology',
        'Department not found',
      ])
      expect(screen.getByRole('main')).not.toHaveTextContent('micro')

      // Once the audit log answers, its own list names it.
      backend.release(jsonResponse(200, auditPage(ROWS)))
      await table()
      expect(optionTexts(screen.getByLabelText('Department'))).toEqual([
        'All departments',
        'Haematology/Chemistry',
        'Microbiology',
        'Serology',
      ])
    })

    it.each([
      ['an unknown code', 'no-such-dept'],
      ['the restricted department, which the Admin’s /me leaves out (D55)', 'micro'],
    ])(
      'says "Department not found" for %s when the audit log cannot name it, never the code or a restricted name (M1.7, C26)',
      async (_, code) => {
        // The audit log fails, so only /me names departments.
        asUser('admin', { audit: () => jsonResponse(500, problem(500, 'Internal Server Error')) })
        await openAudit(`/admin/audit?department=${code}`)
        await screen.findByRole('alert', {}, { timeout: 5_000 })
        const department = screen.getByLabelText('Department') as HTMLSelectElement
        expect(department).toHaveValue(code)
        expect(optionTexts(department)).toEqual([
          'All departments',
          'Haematology/Chemistry',
          'Serology',
          'Department not found',
        ])
        expect(department.selectedOptions[0]).toHaveTextContent('Department not found')
        const main = screen.getByRole('main')
        expect(main).not.toHaveTextContent(code)
        expect(main).not.toHaveTextContent('Microbiology')
        expect(main).not.toHaveTextContent('Selected department')
      },
    )

    it('names a department from /me in the error state', async () => {
      asUser('director', { audit: () => jsonResponse(500, problem(500, 'Internal Server Error')) })
      await openAudit('/admin/audit?department=serology')
      await screen.findByRole('alert', {}, { timeout: 5_000 })
      const department = screen.getByLabelText('Department')
      expect(department).toHaveValue('serology')
      expect(optionTexts(department)).toEqual([
        'All departments',
        'Haematology/Chemistry',
        'Serology',
      ])
    })

    it('says when there are no records yet', async () => {
      asUser('director', { audit: () => jsonResponse(200, auditPage([])) })
      await openAudit()
      expect(
        await screen.findByRole('heading', { name: 'No audit records yet.' }, { timeout: 5_000 }),
      ).toBeVisible()
      expect(screen.queryByRole('table')).toBeNull()
    })

    it('says when nothing matches the filters, with a way to show every record', async () => {
      asUser('director', { audit: () => jsonResponse(200, auditPage([])) })
      await openAudit('/admin/audit?action=NOTIFICATION_ACKNOWLEDGED')
      expect(
        await screen.findByRole(
          'heading',
          { name: 'No audit records match these filters.' },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      expect(screen.getByRole('link', { name: 'Show all records' })).toHaveAttribute(
        'href',
        '/admin/audit',
      )
    })

    it('shows an error with a way to try again', async () => {
      let failing = true
      asUser('director', {
        audit: () =>
          failing ? jsonResponse(500, problem(500, 'Internal Server Error')) : undefined,
      })
      const { user } = await openAudit()
      const alert = await screen.findByRole('alert', {}, { timeout: 5_000 })
      expect(alert).toHaveTextContent('The audit log could not be loaded.')
      expect(alert).toHaveTextContent(
        'Something went wrong on the server. Try again in a few minutes.',
      )
      failing = false
      await user.click(screen.getByRole('button', { name: 'Try again' }))
      await table()
      // Focus moves to the answer, never back to the page body (design round 1).
      await waitFor(() => expect(screen.getByText(/^Showing 1 to 3 of 3 records/)).toHaveFocus())
    })

    // M1.20 (Amendment 17): a paging request written in a form no pattern of the source scan sees
    // (a query built in a variable, the name taken from the refusal) fails in both stubs of this
    // file as on the API, before a test's own answer and before a held one.
    describe.each([
      ['a page number', '2'],
      ['an empty value', ''],
    ])('the stubs refuse a page number sent through the API client, %s', (_, nextPage) => {
      const expectRefused = async (sent: () => Record<string, string>[]) => {
        const query = { department: 'serology', [OFFSET_PAGE_REFUSED.field]: nextPage }
        const { data, error, response } = await api.GET('/api/v1/audit-events', {
          params: { query },
        })
        // The parameter left the client, with its value.
        expect(sent()).toEqual([query])
        expect(response.status).toBe(400)
        expect(data).toBeUndefined()
        expect(error).toEqual({
          type: 'about:blank',
          title: 'Invalid request',
          status: 400,
          detail: 'Check the highlighted fields.',
          errors: [{ field: 'page', message: OFFSET_PAGE_REFUSED.message }],
        })
      }

      it('the answering stub: a 400 on that field with the API’s text, its own answer not asked', async () => {
        let ownAnswerAsked = false
        const backend = asUser('director', {
          audit: () => {
            ownAnswerAsked = true
            return undefined
          },
        })
        await expectRefused(() => auditRequests(backend))
        expect(ownAnswerAsked).toBe(false)
      })

      it('the holding stub: a 400 on that field with the API’s text, never released', async () => {
        heldBackend(ME_FIXTURES.director)
        const fetchMock = vi.mocked(globalThis.fetch)
        await expectRefused(() =>
          fetchMock.mock.calls
            .map(([input]) => new URL((input as Request).url))
            .filter((url) => url.pathname === '/api/v1/audit-events')
            .map((url) => Object.fromEntries(url.searchParams)),
        )
      })
    })
  })

  /*
   * The page-ready marker (S2.11; timed by e2e/perf.spec.ts for S3.8): ready once the answer for
   * these filters and this page is on screen, the empty state included; never while "Loading the
   * audit log…" shows, on an error, or while another page's or filter's answer loads over the rows
   * kept on screen. For the kept rows the network is taken offline, so the request waits as
   * "paused" (nothing fetching) and the fetch alone cannot keep the marker off.
   */
  describe('page-ready marker', () => {
    afterEach(() => onlineManager.setOnline(true))

    const main = () => document.getElementById('main-content')!
    const isReady = () => main().getAttribute('data-ready') === 'true'
    const summary = () => main().querySelector('[data-slot="audit-summary"]')

    /** The marker stays off: checked now and again after the page had time to settle. */
    async function expectNeverReady() {
      expect(isReady()).toBe(false)
      await act(() => new Promise((resolve) => setTimeout(resolve, 300)))
      expect(isReady()).toBe(false)
    }

    it('is ready once the rows are on screen', async () => {
      asUser('admin')
      await openAudit()
      await table()
      await waitFor(() => expect(isReady()).toBe(true))
      expect(summary()).toHaveTextContent('Showing 1 to 3 of 3 records, newest first.')
    })

    it('is ready on the empty state', async () => {
      asUser('admin', { audit: () => jsonResponse(200, auditPage([])) })
      await openAudit()
      await screen.findByRole('heading', { name: 'No audit records yet.' }, { timeout: 5_000 })
      await waitFor(() => expect(isReady()).toBe(true))
    })

    it('is not ready while the audit log loads', async () => {
      heldBackend(ME_FIXTURES.admin)
      await openAudit()
      await screen.findByText('Loading the audit log…')
      await expectNeverReady()
    })

    it('is not ready while "Loading the audit log…" shows with nothing fetching or busy (offline)', async () => {
      asUser('admin')
      const view = renderRoute('/no-such-page')
      await screen.findByRole('heading', { level: 1, name: 'Page not found' }, { timeout: 5_000 })
      act(() => onlineManager.setOnline(false))
      await act(() => view.router.navigate({ to: '/admin/audit' }))
      await screen.findByText('Loading the audit log…', undefined, { timeout: 5_000 })
      // Only the page's own rule can keep the marker off here.
      expect(main().querySelector('[aria-busy="true"]')).toBeNull()
      expect(main().querySelector('[role="alert"]')).toBeNull()
      await expectNeverReady()

      act(() => onlineManager.setOnline(true))
      await table()
      await waitFor(() => expect(isReady()).toBe(true))
    })

    it('is not ready on an error', async () => {
      asUser('admin', { audit: () => jsonResponse(500, problem(500, 'Internal Server Error')) })
      await openAudit()
      // After the one retry.
      expect(await screen.findByRole('alert', {}, { timeout: 5_000 })).toHaveTextContent(
        'The audit log could not be loaded.',
      )
      await expectNeverReady()
    })

    it('goes off while another page loads over the rows kept on screen, and on again once it is shown', async () => {
      asUser('admin', { audit: pagedAudit(MANY) })
      const { user } = await openAudit()
      await table()
      await waitFor(() => expect(isReady()).toBe(true))

      act(() => onlineManager.setOnline(false))
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() =>
        expect(summary()).toHaveTextContent(/^Showing 1 to 50 of 52 .*Updating…$/),
      )
      await expectNeverReady()

      act(() => onlineManager.setOnline(true))
      await waitFor(() => expect(summary()).toHaveTextContent(/^Showing 51 to 52 of 52 records/))
      await waitFor(() => expect(isReady()).toBe(true))
    })

    it('goes off while another filter loads over the rows kept on screen', async () => {
      asUser('admin')
      const { router } = await openAudit()
      await table()
      await waitFor(() => expect(isReady()).toBe(true))

      act(() => onlineManager.setOnline(false))
      await act(() => router.navigate({ to: '/admin/audit', search: { action: 'EXPORT_CREATED' } }))
      await waitFor(() => expect(summary()).toHaveTextContent('Updating…'))
      await expectNeverReady()
    })
  })

  describe('access', () => {
    it.each(['haemchem.head', 'haemchem.entry', 'serology.head', 'serology.entry'] as const)(
      '%s gets Page not found inside the shell, without asking the API, and no audit link',
      async (login) => {
        const backend = asUser(login)
        renderRoute('/admin/audit')
        expect(
          await screen.findByRole(
            'heading',
            { level: 1, name: 'Page not found' },
            { timeout: 5_000 },
          ),
        ).toBeVisible()
        const nav = screen.getByRole('navigation', { name: 'Main navigation' })
        expect(within(nav).queryByRole('link', { name: 'Audit log' })).toBeNull()
        expect(auditRequests(backend)).toEqual([])
      },
    )

    it.each(['director', 'admin'] as const)(
      '%s finds the audit log under Administration, current on the page',
      async (login) => {
        asUser(login)
        await openAudit()
        const nav = screen.getByRole('navigation', { name: 'Main navigation' })
        const link = within(nav).getByRole('link', { name: 'Audit log' })
        expect(link).toHaveAttribute('href', '/admin/audit')
        expect(link).toHaveAttribute('aria-current', 'page')
      },
    )
  })
})
