import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import type { Me } from '@/api/auth'
import { api } from '@/api/client'
import { QC_PREPARING_TEXT } from '@/features/dashboard/QcKpi'
import { jsonResponse, resetSession, sentRequests, signIn } from '@/test/fakeApi'
import { encodeFakeCursor, OFFSET_PAGE_REFUSED } from '@/test/fakeCursor'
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
import { ME_FIXTURES, type SeededLogin } from '@/test/meFixtures'
import {
  ELISA_LOTS,
  glucoseRun,
  LOTS,
  stubQcBackend,
  type QcBackendOptions,
  type QcBackendState,
} from '@/test/qcBackend'
import { openAllNavGroups, openNavGroup } from '@/test/navigation'
import { renderRoute } from '@/test/renderRoute'
import { asRead } from '@/test/text'

/*
 * The QC runs list (plan S2.9a) on the real route tree against a fake
 * backend: status and review badges in words, the filters in the URL and in
 * the API query, pages, the empty states, the calm "being prepared" state
 * (503), and who may see the page. Synthetic runs only.
 */

const HOUR = 3_600_000
/** 18 Nov 2026, 12:00 in Guyana: the fake's last day. */
const NOW = new Date('2026-11-18T16:00:00Z')

function asMe(me: Me, options: Partial<QcBackendOptions> = {}) {
  const backend = stubQcBackend({ me, ...options })
  const expiresAt = new Date(vi.getRealSystemTime() + 8 * HOUR).toISOString()
  signIn(`test-token-${me.username}`, expiresAt)
  return backend
}

const asUser = (login: SeededLogin, options: Partial<QcBackendOptions> = {}) =>
  asMe(ME_FIXTURES[login], options)

/** The `GET /qc/runs` queries sent so far. */
function runsRequests(backend: ReturnType<typeof stubQcBackend>) {
  return sentRequests(backend)
    .map((request) => new URL(request.url))
    .filter((url) => url.pathname === '/api/v1/qc/runs')
    .map((url) => Object.fromEntries(url.searchParams))
}

const qcRequests = (backend: ReturnType<typeof stubQcBackend>) =>
  sentRequests(backend).filter((request) => new URL(request.url).pathname.startsWith('/api/v1/qc/'))

async function openList(path: string) {
  const view = renderRoute(path)
  await screen.findByRole('heading', { level: 1, name: 'Quality control' }, { timeout: 5_000 })
  return { ...view, user: userEvent.setup() }
}

const table = () => screen.findByRole('table', { name: /^QC runs in / }, { timeout: 5_000 })

/** The row count above the runs. */
const summary = () => screen.getByText(/^Showing /)

/** The pager's navigation. */
const pager = () => screen.getByRole('navigation', { name: 'Pages' })

/** The `cursor` a pager link leads to. */
const cursorOf = (link: HTMLElement) =>
  new URL(link.getAttribute('href') ?? '', 'http://localhost').searchParams.get('cursor')

/** The row of the run at this Guyana date and time ("18 Nov 2026, 07:30"). */
async function row(dateTime: string) {
  const header = await screen.findByRole(
    'rowheader',
    { name: (name) => asRead(name) === dateTime },
    { timeout: 5_000 },
  )
  return header.closest('tr') as HTMLElement
}

describe('/d/$dept/qc runs list', () => {
  beforeAll(async () => {
    await import('./QcRunsPage')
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

  it('lists the newest runs first with their readings, rules, and status and review in words', async () => {
    const backend = asUser('haemchem.head')
    await openList('/d/haem-chem/qc')
    expect(document.title).toBe('Quality control – Haematology/Chemistry – NPHRL Lab Data Platform')
    await table()
    expect(screen.getByText(/^Showing 1 to 50 of 180 runs, newest first\./)).toBeVisible()
    // The first page: no cursor and no page number.
    expect(runsRequests(backend)).toEqual([{ department: 'haem-chem', size: '50' }])

    const rows = screen.getAllByRole('row').slice(1)
    expect(within(rows[0]!).getByRole('rowheader')).toHaveTextContent('18 Nov 2026, 07:30')

    // 10 Nov: a 1-3s on level 2, run rejected and its review open again.
    const rejected = await row('10 Nov 2026, 07:30')
    expect(rejected).toHaveTextContent('Level 2: 1-3s, 1-2s')
    const status = within(rejected).getByText('Rejected')
    expect(status).toHaveAttribute('data-slot', 'badge')
    expect(status).toHaveAttribute('data-variant', 'error')
    expect(within(rejected).getByText('Open')).toHaveAttribute('data-variant', 'error')
    // Values as recorded (16.36), padded to the lot's precision over all its readings (3).
    expect(rejected).toHaveTextContent(/Level 2\s*16\.360 mmol\/L/)

    // An accepted run: no rules, a review that is not needed (plain text, no badge).
    const accepted = await row('18 Nov 2026, 07:30')
    expect(within(accepted).getByText('Accepted')).toHaveAttribute('data-variant', 'success')
    expect(within(accepted).getByText('Not needed')).not.toHaveAttribute('data-slot', 'badge')
    expect(within(accepted).getByText('None')).toHaveClass('sr-only')
  })

  it('pads a value to its lot’s precision over all its readings, whatever the page shows (round 4)', async () => {
    // A page with one run whose level 1 reads 4.5: the lot records 3 decimals elsewhere, so it
    // reads 4.500 here as on every other page and filter (never 4.5 on one, 4.500 on another).
    const one = glucoseRun('2026-11-10')
    const run = {
      ...one,
      readings: one.readings.map((reading) =>
        reading.lotId === LOTS.glucoseL1.id ? { ...reading, valueNumeric: 4.5 } : reading,
      ),
    }
    const backend = asUser('haemchem.head', {
      answer: (request) =>
        new URL(request.url).pathname === '/api/v1/qc/runs'
          ? jsonResponse(200, {
              items: [run],
              size: 50,
              totalItems: 1,
              nextCursor: null,
              previousCursor: null,
            })
          : undefined,
    })
    await openList('/d/haem-chem/qc?review=open')
    const rejected = await row('10 Nov 2026, 07:30')
    expect(rejected).toHaveTextContent(/Level 1\s*4\.500 mmol\/L/)
    expect(rejected).toHaveTextContent(/Level 2\s*16\.360 mmol\/L/)
    // Each lot on the page read once in full.
    const wholeLots = sentRequests(backend)
      .map((request) => new URL(request.url))
      .filter((url) => url.pathname === '/api/v1/qc/levey-jennings')
      .map((url) => Object.fromEntries(url.searchParams))
    expect(wholeLots.map((query) => query.lot).sort()).toEqual(
      [LOTS.glucoseL1.id, LOTS.glucoseL2.id].sort(),
    )
  })

  it('shows a newer reading with more decimals than the cached whole lot as recorded (Codex round 5)', async () => {
    // First the list as seeded: the lots are read in full (3 decimals) and cached.
    let newer = false
    const one = glucoseRun('2026-11-10')
    const later = {
      ...one,
      readings: one.readings.map((reading) =>
        reading.lotId === LOTS.glucoseL1.id ? { ...reading, valueNumeric: 4.5678 } : reading,
      ),
    }
    const backend = asUser('haemchem.head', {
      answer: (request) =>
        newer && new URL(request.url).pathname === '/api/v1/qc/runs'
          ? jsonResponse(200, {
              items: [later],
              size: 50,
              totalItems: 1,
              nextCursor: null,
              previousCursor: null,
            })
          : undefined,
    })
    const { user } = await openList('/d/haem-chem/qc')
    await table()
    const wholeLotReads = () =>
      sentRequests(backend).filter(
        (request) => new URL(request.url).pathname === '/api/v1/qc/levey-jennings',
      ).length
    const before = wholeLotReads()
    expect(before).toBeGreaterThan(0)

    // Then a newer answer holds a reading recorded with 4 decimals, which the cached whole-lot
    // read does not know: it shows as recorded, never cut to the cached 3.
    newer = true
    await user.selectOptions(screen.getByLabelText('Status'), 'rejected')
    await screen.findByText(/^Showing 1 to 1 of 1 run/, undefined, { timeout: 5_000 })
    expect(await row('10 Nov 2026, 07:30')).toHaveTextContent(/Level 1\s*4\.5678 mmol\/L/)
    // The whole lots answered from the cache, not read again.
    expect(wholeLotReads()).toBe(before)
  })

  it('links each numeric level to its Levey-Jennings chart, opening on a period that shows the run', async () => {
    asUser('haemchem.entry')
    await openList('/d/haem-chem/qc')
    const recent = await row('10 Nov 2026, 07:30')
    const level2 = within(recent).getByRole('link', {
      name: (name) => asRead(name) === 'Level 2 chart: Glucose, run 10 Nov 2026, 07:30',
    })
    expect(level2).toHaveAttribute('href', `/d/haem-chem/qc/${LOTS.glucoseL2.id}`)
  })

  it('filters by status and review in the URL and the API query, back to the first page', async () => {
    const backend = asUser('haemchem.head')
    const { user, router } = await openList('/d/haem-chem/qc')
    await table()
    // On the second page first: a filter change drops its cursor and row.
    await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
    await screen.findByText(/^Showing 51 to 100 of 180 runs/, undefined, { timeout: 5_000 })
    expect(router.state.location.search).toMatchObject({ row: 51 })

    await user.selectOptions(screen.getByLabelText('Review'), 'closed')
    await waitFor(() => expect(router.state.location.search).toEqual({ review: 'closed' }))
    await screen.findByText(/^Showing 1 to 1 of 1 run, newest first\./, undefined, {
      timeout: 5_000,
    })
    // The seeded corrective action closed the run that completed the 2-2s pair.
    const closed = await row('2 Aug 2026, 07:30')
    expect(within(closed).getByText('Closed')).toHaveAttribute('data-variant', 'neutral')
    expect(closed).toHaveTextContent('Level 1: 2-2s, 1-2s')
    expect(runsRequests(backend).at(-1)).toEqual({
      department: 'haem-chem',
      review: 'CLOSED',
      size: '50',
    })

    await user.selectOptions(screen.getByLabelText('Review'), 'open')
    await user.selectOptions(screen.getByLabelText('Status'), 'rejected')
    await waitFor(() =>
      expect(runsRequests(backend).at(-1)).toEqual({
        department: 'haem-chem',
        status: 'REJECTED',
        review: 'OPEN',
        size: '50',
      }),
    )
    // The shift (4-1s from 24 Oct, 10x from 30 Oct) and the 1-3s on 10 Nov.
    await screen.findByText(/^Showing 1 to 14 of 14 runs/, undefined, { timeout: 5_000 })
    expect(await row('5 Nov 2026, 07:30')).toHaveTextContent('Level 2: 4-1s, 10x')
    expect(await row('24 Oct 2026, 07:30')).toHaveTextContent('Level 2: 4-1s')
  })

  it('reads the filters from the URL and drops what it cannot use', async () => {
    const backend = asUser('director')
    await openList('/d/haem-chem/qc?test=glucose&status=warning&review=bogus&size=7')
    await table()
    expect(screen.getByLabelText('Test')).toHaveValue('glucose')
    expect(screen.getByLabelText('Status')).toHaveValue('warning')
    expect(screen.getByLabelText('Review')).toHaveValue('')
    expect(runsRequests(backend)).toEqual([
      { department: 'haem-chem', test: 'glucose', status: 'WARNING', size: '50' },
    ])
    expect(await row('1 Aug 2026, 07:30')).toHaveTextContent('Level 1: 1-2s')
  })

  it('says when nothing matches and offers every run again', async () => {
    asUser('haemchem.head')
    const { user, router } = await openList('/d/haem-chem/qc?test=haemoglobin')
    expect(
      await screen.findByRole(
        'heading',
        { name: 'No QC runs match these filters.' },
        { timeout: 5_000 },
      ),
    ).toBeVisible()
    await user.click(screen.getByRole('link', { name: 'Show all runs' }))
    await table()
    expect(router.state.location.search).not.toHaveProperty('test', 'haemoglobin')
    expect(screen.getByLabelText('Test')).toHaveValue('')
  })

  describe('paging by cursor (M1.15, Amendment 5)', () => {
    const isRunsList = (request: Request) =>
      request.method === 'GET' && new URL(request.url).pathname === '/api/v1/qc/runs'

    /** Runs answers held while on, all released together (the answer is on its way). */
    function heldRuns() {
      let on = false
      let open: () => void = () => undefined
      let gate = Promise.resolve()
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
        hold: (request: Request) => (on && isRunsList(request) ? gate : undefined),
      }
    }

    it('pages with real links, the row count of each page, and focus on it after a page change', async () => {
      const backend = asUser('haemchem.head')
      const { user, router } = await openList('/d/haem-chem/qc')
      await table()
      expect(summary()).toHaveTextContent('Showing 1 to 50 of 180 runs, newest first.')
      // Nowhere to go back to: an unavailable step (Amendment 10: the link role, disabled).
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'Previous page' }))
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'First page' }))
      expect(pagerLine()).toHaveTextContent('1 to 50 of 180')

      const next = within(pager()).getByRole('link', { name: 'Next page' })
      const second = cursorOf(next)
      await user.click(next)
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 51 to 100 of 180 runs, newest first.'),
      )
      expect(router.state.location.search).toEqual({ cursor: second, row: 51 })
      // The page is the cursor alone: no page number, and the row never leaves the browser.
      expect(runsRequests(backend).at(-1)).toEqual({
        department: 'haem-chem',
        cursor: second,
        size: '50',
      })
      await waitFor(() => expect(summary()).toHaveFocus())

      for (const text of ['Showing 101 to 150 of 180 runs', 'Showing 151 to 180 of 180 runs']) {
        await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
        await waitFor(() => expect(summary()).toHaveTextContent(text))
      }
      expect(screen.getAllByRole('row').slice(1)).toHaveLength(30)
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'Next page' }))
      expect(pagerLine()).toHaveTextContent('151 to 180 of 180')
      // And back: focus moves again, though every cursor page reports page 0.
      screen.getByLabelText('Status').focus()
      await user.click(within(pager()).getByRole('link', { name: 'Previous page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 101 to 150 of 180 runs'))
      await waitFor(() => expect(summary()).toHaveFocus())
    })

    it('shows each run once over the pages, forward and back', async () => {
      asUser('haemchem.head')
      const { user } = await openList('/d/haem-chem/qc')
      await table()
      const shown = () =>
        screen
          .getAllByRole('row')
          .slice(1)
          .map((tableRow) => within(tableRow).getByRole('rowheader').textContent)
      const seen = [...shown()]
      for (const text of ['51 to 100', '101 to 150', '151 to 180']) {
        await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
        await waitFor(() => expect(summary()).toHaveTextContent(`Showing ${text} of 180`))
        seen.push(...shown())
      }
      expect(seen).toHaveLength(180)
      expect(new Set(seen).size).toBe(180)
      for (const text of ['101 to 150', '51 to 100', '1 to 50']) {
        await user.click(within(pager()).getByRole('link', { name: 'Previous page' }))
        await waitFor(() => expect(summary()).toHaveTextContent(`Showing ${text} of 180`))
      }
      expect(shown()).toEqual(seen.slice(0, 50))
    })

    it('keeps the summary of the runs on screen while the next page loads, then changes it once', async () => {
      const held = heldRuns()
      asUser('haemchem.head', { hold: held.hold })
      const { user } = await openList('/d/haem-chem/qc')
      await table()
      /*
       * Every summary text shown, in order. Watched on the main region, not on one element: the
       * second page brings older lots, so "Loading QC runs…" replaces the rows until their whole
       * lots are read (as before M1.15), and the summary is a new element then.
       */
      const main = screen.getByRole('main')
      const current = () => main.querySelector('[data-slot="qc-summary"]')?.textContent ?? null
      const texts: string[] = [current()!]
      const observer = new MutationObserver(() => {
        const text = current()
        if (text !== null && texts.at(-1) !== text) texts.push(text)
      })
      observer.observe(main, { childList: true, subtree: true, characterData: true })

      held.start()
      const pagerTexts = watchPagerLine()
      const next = within(pager()).getByRole('link', { name: 'Next page' })
      await user.click(next)
      await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
      // No new position is announced while the old runs are shown.
      expect(summary()).toHaveTextContent('Showing 1 to 50 of 180 runs, newest first. Updating…')
      // Focus stays where it was until the new page is on screen (M1-U6 review round 1).
      expect(next).toHaveFocus()
      expect(summary()).not.toHaveFocus()
      // The pager's short line keeps the old position with "Updating…" (Amendment 10).
      expect(pagerLine()).toHaveTextContent(/^1 to 50 of 180 Updating…$/)
      held.release()
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 51 to 100 of 180 runs, newest first.'),
      )
      observer.disconnect()
      expect(texts).toEqual([
        'Showing 1 to 50 of 180 runs, newest first.',
        'Showing 1 to 50 of 180 runs, newest first. Updating…',
        'Showing 51 to 100 of 180 runs, newest first.',
      ])
      // The short line changed once too: old position, "Updating…", new position (Amendment 10).
      pagerTexts.stop()
      expect(pagerTexts.texts).toEqual([
        '1 to 50 of 180',
        '1 to 50 of 180 Updating…',
        '51 to 100 of 180',
      ])
      expect(pagerLine()).toHaveTextContent(/^51 to 100 of 180$/)
      // Then focus moves to the row count above the new runs.
      await waitFor(() => expect(summary()).toHaveFocus())
      expect(pagerLine()).not.toHaveFocus()
    })

    it('a page served from the cache is a new page too: the summary changes at once and focus moves', async () => {
      const backend = asUser('haemchem.head')
      const { user, router } = await openList('/d/haem-chem/qc')
      await table()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 180 runs'))
      router.history.back()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 180 runs'))
      const sent = runsRequests(backend).length

      screen.getByLabelText('Status').focus()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 180 runs'))
      expect(summary()).not.toHaveTextContent('Updating')
      // The pager's short line changed at once too, without "Updating…" (Amendment 10).
      expect(pagerLine()).toHaveTextContent(/^51 to 100 of 180$/)
      await waitFor(() => expect(summary()).toHaveFocus())
      expect(runsRequests(backend)).toHaveLength(sent)
    })

    it('the row cannot affect data: any row, or none, gives the same request, the same runs and no redirect', async () => {
      const backend = asUser('haemchem.head')
      const { user, router } = await openList('/d/haem-chem/qc')
      await table()
      const cursor = cursorOf(within(pager()).getByRole('link', { name: 'Next page' }))!
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 180 runs'))
      const rows = () =>
        screen
          .getAllByRole('row')
          .slice(1)
          .map((tableRow) => tableRow.textContent)
      const first = rows()
      const sent = runsRequests(backend).length

      for (const [row, text] of [
        ['7', 'Showing 7 to 56 of 180 runs'],
        ['500', 'Showing 50 of 180 runs'],
        ['132', 'Showing 50 of 180 runs'],
        [null, 'Showing 50 of 180 runs'],
      ] as const) {
        await router.navigate({
          href: `/d/haem-chem/qc?cursor=${cursor}${row === null ? '' : `&row=${row}`}`,
        })
        await waitFor(() => expect(summary()).toHaveTextContent(text))
        expect(rows()).toEqual(first)
        expect(router.state.location.search).toEqual(
          row === null ? { cursor } : { cursor, row: Number(row) },
        )
      }
      // No new request: the same parameters and query key for every row.
      expect(runsRequests(backend)).toHaveLength(sent)
    })

    it('"First page": unavailable on the first page; from page 3 it leads to the first page with the filters kept, focus on the count line; Back and Forward walk it (Amendment 10)', async () => {
      asUser('haemchem.head')
      const { user, router } = await openList('/d/haem-chem/qc?test=glucose')
      await table()
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'First page' }))
      for (const text of ['Showing 51 to 100 of 180 runs', 'Showing 101 to 150 of 180 runs']) {
        await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
        await waitFor(() => expect(summary()).toHaveTextContent(text))
      }
      const third = router.state.location.href
      const thirdRows = screen
        .getAllByRole('row')
        .slice(1)
        .map((tableRow) => tableRow.textContent)
      expect(pagerLine()).toHaveTextContent('101 to 150 of 180')

      const first = within(pager()).getByRole('link', { name: 'First page' })
      expectAvailableStep(first)
      await user.click(first)
      await waitFor(() => expect(router.state.location.search).toEqual({ test: 'glucose' }))
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 1 to 50 of 180 runs, newest first.'),
      )
      await waitFor(() => expect(summary()).toHaveFocus())
      expect(pagerLine()).toHaveTextContent('1 to 50 of 180')

      router.history.back()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 101 to 150 of 180 runs'))
      expect(router.state.location.href).toBe(third)
      expect(
        screen
          .getAllByRole('row')
          .slice(1)
          .map((tableRow) => tableRow.textContent),
      ).toEqual(thirdRows)
      expect(pagerLine()).toHaveTextContent('101 to 150 of 180')
      router.history.forward()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 180 runs'))
      expect(router.state.location.search).toEqual({ test: 'glucose' })
      expect(pagerLine()).toHaveTextContent('1 to 50 of 180')
    })

    it('the pager’s short line: known, unknown, and none without rows (Amendment 10)', async () => {
      asUser('haemchem.head')
      const { user, router } = await openList('/d/haem-chem/qc')
      await table()
      const cursor = cursorOf(within(pager()).getByRole('link', { name: 'Next page' }))!
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 180 runs'))
      expect(pagerLine()).toHaveTextContent(/^51 to 100 of 180$/)
      expect(pagerLine()!.closest('[role="status"], [role="alert"], [aria-live]')).toBeNull()
      expect(pagerLine()).not.toHaveFocus()
      await router.navigate({ href: `/d/haem-chem/qc?cursor=${cursor}` })
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 50 of 180 runs'))
      expect(pagerLine()).toHaveTextContent(/^50 shown of 180$/)
      const past = encodeFakeCursor({
        dir: 'after',
        at: '2000-01-01T00:00:00Z',
        id: '00000000-0000-7000-8000-000000000000',
      })
      await router.navigate({ href: `/d/haem-chem/qc?cursor=${past}` })
      expect(
        await screen.findByRole(
          'heading',
          { level: 2, name: 'No more records.' },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      expect(pagerLine()).toBeNull()
    })

    describe('focus after "Go to the first page" (Amendment 10, Change 5)', () => {
      /** A synthetic position past every run (1 Jan 2000): its page has no rows. */
      const past = () =>
        encodeFakeCursor({
          dir: 'after',
          at: '2000-01-01T00:00:00Z',
          id: '00000000-0000-7000-8000-000000000000',
        })

      it('a first page with rows, delayed: the count line, never the body', async () => {
        const held = heldRuns()
        const backend = asUser('haemchem.head', { hold: held.hold })
        const { user, router } = await openList(`/d/haem-chem/qc?cursor=${past()}&row=51`)
        await screen.findByRole(
          'heading',
          { level: 2, name: 'No more records.' },
          { timeout: 5_000 },
        )
        held.start()
        const link = screen.getByRole('link', { name: 'Go to the first page' })
        await user.click(link)
        // The first page is asked for and held: "No more records." stays, its link focused and
        // temporarily unavailable (Amendment 12, Change 2).
        await waitFor(() => expect(runsRequests(backend).at(-1)).not.toHaveProperty('cursor'))
        await expectHeldLink(link, user, () => runsRequests(backend).length, router)
        expect(screen.getByRole('heading', { level: 2, name: 'No more records.' })).toBeVisible()
        expect(document.querySelector('[data-slot="empty-state-updating"]')).toHaveTextContent(
          'Updating…',
        )
        expect(screen.queryByText(/^Showing /)).toBeNull()
        expect(screen.queryByText('Loading QC runs…')).toBeNull()
        expect(liveTexts().filter((text) => /Loading|Showing/.test(text))).toEqual([])
        held.release()
        await waitFor(() =>
          expect(summary()).toHaveTextContent('Showing 1 to 50 of 180 runs, newest first.'),
        )
        await waitFor(() => expect(summary()).toHaveFocus())
        expect(document.activeElement).not.toBe(document.body)
      })

      it('a first page with rows, from the cache: the count line at once', async () => {
        const backend = asUser('haemchem.head')
        const { user, router } = await openList('/d/haem-chem/qc')
        await table()
        await router.navigate({ href: `/d/haem-chem/qc?cursor=${past()}&row=51` })
        await screen.findByRole(
          'heading',
          { level: 2, name: 'No more records.' },
          { timeout: 5_000 },
        )
        const sent = runsRequests(backend).length
        await user.click(screen.getByRole('link', { name: 'Go to the first page' }))
        await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 180 runs'))
        await waitFor(() => expect(summary()).toHaveFocus())
        expect(document.activeElement).not.toBe(document.body)
        expect(runsRequests(backend)).toHaveLength(sent)
      })

      it('a first page with no runs (the filters now match nothing), delayed: the empty state’s heading', async () => {
        const held = heldRuns()
        const backend = asUser('haemchem.head', { hold: held.hold })
        const { user, router } = await openList(
          `/d/haem-chem/qc?test=haemoglobin&cursor=${past()}&row=51`,
        )
        await screen.findByRole(
          'heading',
          { level: 2, name: 'No more records.' },
          { timeout: 5_000 },
        )
        held.start()
        const link = screen.getByRole('link', { name: 'Go to the first page' })
        await user.click(link)
        // The first page is asked for and held.
        await waitFor(() =>
          expect(runsRequests(backend).at(-1)).toEqual({
            department: 'haem-chem',
            test: 'haemoglobin',
            size: '50',
          }),
        )
        await expectHeldLink(link, user, () => runsRequests(backend).length, router)
        expect(screen.getByRole('heading', { level: 2, name: 'No more records.' })).toBeVisible()
        expect(screen.queryByText('No QC runs match these filters.')).toBeNull()
        expect(liveTexts().filter((text) => /Loading|Showing/.test(text))).toEqual([])
        held.release()
        const heading = await screen.findByRole(
          'heading',
          { level: 2, name: 'No QC runs match these filters.' },
          { timeout: 5_000 },
        )
        expect(heading).toHaveAttribute('tabindex', '-1')
        await waitFor(() => expect(heading).toHaveFocus())
        expect(document.activeElement).not.toBe(document.body)
      })

      it('a first page with no runs, from the cache: the empty state’s heading', async () => {
        asUser('haemchem.head')
        const { user, router } = await openList('/d/haem-chem/qc?test=haemoglobin')
        await screen.findByRole(
          'heading',
          { level: 2, name: 'No QC runs match these filters.' },
          { timeout: 5_000 },
        )
        await router.navigate({ href: `/d/haem-chem/qc?test=haemoglobin&cursor=${past()}&row=51` })
        // "No more records." only once the cursor has answered (Amendment 12): never a table.
        expect(screen.queryByRole('table')).toBeNull()
        await screen.findByRole(
          'heading',
          { level: 2, name: 'No more records.' },
          { timeout: 5_000 },
        )
        await user.click(screen.getByRole('link', { name: 'Go to the first page' }))
        const heading = await screen.findByRole(
          'heading',
          { level: 2, name: 'No QC runs match these filters.' },
          { timeout: 5_000 },
        )
        await waitFor(() => expect(heading).toHaveFocus())
        expect(document.activeElement).not.toBe(document.body)
      })
    })

    it('while the next page loads, Next page is the same anchor, focused and temporarily unavailable: a second click and Enter start nothing (Amendment 12)', async () => {
      const held = heldRuns()
      const backend = asUser('haemchem.head', { hold: held.hold })
      const { user, router } = await openList('/d/haem-chem/qc')
      await table()
      const next = within(pager()).getByRole('link', { name: 'Next page' })
      held.start()
      await user.click(next)
      await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
      expect(within(pager()).getByRole('link', { name: 'Next page' })).toBe(next)
      await expectHeldLink(next, user, () => runsRequests(backend).length, router)
      held.release()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 180 runs'))
      await waitFor(() => expect(summary()).toHaveFocus())
      // And back: Previous page, held, the same.
      const previous = within(pager()).getByRole('link', { name: 'Previous page' })
      held.start()
      await user.click(previous)
      await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
      await expectHeldLink(previous, user, () => runsRequests(backend).length, router)
      held.release()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 180 runs'))
      await waitFor(() => expect(summary()).toHaveFocus())
    })

    it.each([
      [
        'a filter',
        async (user: ReturnType<typeof userEvent.setup>) => {
          const filter = screen.getByLabelText('Status')
          await user.selectOptions(filter, 'accepted')
          return filter
        },
      ],
      [
        'the page size',
        async (user: ReturnType<typeof userEvent.setup>) => {
          const size = screen.getByLabelText('Runs per page')
          await user.selectOptions(size, '25')
          return size
        },
      ],
    ] as const)(
      'a page step still loading, superseded by %s: its answer never takes focus from the control the user is on (M1-U6 Codex round 2)',
      async (_, supersede) => {
        const held = heldRuns()
        asUser('haemchem.head', { hold: held.hold })
        const { user } = await openList('/d/haem-chem/qc')
        await table()
        held.start()
        await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
        await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
        const control = await supersede(user)
        expect(control).toHaveFocus()
        held.release()
        await waitFor(() => expect(summary()).not.toHaveTextContent('Updating'))
        await waitFor(() => expect(summary()).toHaveTextContent(/^Showing 1 to/))
        expect(control).toHaveFocus()
        expect(summary()).not.toHaveFocus()
      },
    )

    it('a page step still loading, superseded by Back: the answer Back shows takes no focus (M1-U6 Codex round 2)', async () => {
      const held = heldRuns()
      asUser('haemchem.head', { hold: held.hold })
      const { user, router } = await openList('/d/haem-chem/qc')
      await table()
      const filter = screen.getByLabelText('Status')
      held.start()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
      filter.focus()
      router.history.back()
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 1 to 50 of 180 runs, newest first.'),
      )
      held.release()
      await waitFor(() => expect(summary()).not.toHaveTextContent('Updating'))
      expect(filter).toHaveFocus()
      router.history.forward()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 180 runs'))
      expect(filter).toHaveFocus()
      expect(summary()).not.toHaveFocus()
    })

    it.each([
      ['an uncached cursor', 'cursor'],
      ['a filter change', 'filter'],
    ] as const)(
      'from a settled empty first page to %s: the empty state stays, marked as updating, and "No more records." only once the cursor has answered empty (Amendment 12)',
      async (_, move) => {
        const held = heldRuns()
        asUser('haemchem.head', { hold: held.hold })
        const { user, router } = await openList('/d/haem-chem/qc?test=haemoglobin')
        await screen.findByRole(
          'heading',
          { level: 2, name: 'No QC runs match these filters.' },
          { timeout: 5_000 },
        )
        held.start()
        if (move === 'cursor') {
          void router.navigate({
            href: `/d/haem-chem/qc?test=haemoglobin&cursor=${encodeFakeCursor({
              dir: 'after',
              at: '2000-01-01T00:00:00Z',
              id: '00000000-0000-7000-8000-000000000000',
            })}&row=51`,
          })
        } else {
          await user.selectOptions(screen.getByLabelText('Status'), 'accepted')
        }
        await waitFor(() =>
          expect(document.querySelector('[data-slot="empty-state-updating"]')).toHaveTextContent(
            'Updating…',
          ),
        )
        expect(
          screen.getByRole('heading', { level: 2, name: 'No QC runs match these filters.' }),
        ).toBeVisible()
        expect(screen.queryByRole('heading', { name: 'No more records.' })).toBeNull()
        expect(screen.queryByRole('table')).toBeNull()
        expect(document.querySelector('[data-slot="empty-state"]')).toHaveAttribute(
          'aria-busy',
          'true',
        )
        held.release()
        if (move === 'cursor') {
          expect(
            await screen.findByRole(
              'heading',
              { level: 2, name: 'No more records.' },
              { timeout: 5_000 },
            ),
          ).toBeVisible()
        } else {
          await waitFor(() =>
            expect(document.querySelector('[data-slot="empty-state-updating"]')).toBeNull(),
          )
        }
        expect(document.querySelector('[data-slot="empty-state-updating"]')).toBeNull()
      },
    )

    it('a modified click on Next leaves no focus request behind: pages 1 and 2, Back, Ctrl-click Next, a filter, Forward: focus stays on the filter (M1-U6 Codex round 3)', async () => {
      asUser('haemchem.head')
      const { user, router } = await openList('/d/haem-chem/qc')
      await table()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 180 runs'))
      router.history.back()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 180 runs'))
      await user.keyboard('{Control>}')
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await user.keyboard('{/Control}')
      expect(router.state.location.search).toEqual({})
      const filter = screen.getByLabelText('Status')
      filter.focus()
      router.history.forward()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 180 runs'))
      await new Promise((resolve) => setTimeout(resolve, 50))
      expect(filter).toHaveFocus()
      expect(summary()).not.toHaveFocus()
    })

    it('no paging control is marked as the current page, settled or while a middle page’s request is held (M1-U6 Codex round 3)', async () => {
      const held = heldRuns()
      asUser('haemchem.head', { hold: held.hold })
      const { user } = await openList('/d/haem-chem/qc')
      await table()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 180 runs'))
      expectNoCurrentPage()
      held.start()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
      const steps = within(pager()).getAllByRole('link')
      expect(steps.map((step) => step.textContent)).toEqual([
        'First page',
        'Previous page',
        'Next page',
      ])
      for (const step of steps) expect(step).not.toHaveAttribute('aria-current')
      expectNoCurrentPage()
      held.release()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 101 to 150 of 180 runs'))
      expectNoCurrentPage()
    })

    it('changes the page size and goes back to the first page, at position 1', async () => {
      const backend = asUser('haemchem.head')
      const { user, router } = await openList('/d/haem-chem/qc')
      await table()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 180 runs'))
      await user.selectOptions(screen.getByLabelText('Runs per page'), '100')
      await waitFor(() => expect(router.state.location.search).toEqual({ size: 100 }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 100 of 180 runs'))
      expect(runsRequests(backend).at(-1)).toEqual({ department: 'haem-chem', size: '100' })
    })

    it('while a filter changes and the old runs are still shown, the steps go nowhere', async () => {
      const held = heldRuns()
      asUser('haemchem.head', { hold: held.hold })
      const { user } = await openList('/d/haem-chem/qc')
      await table()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 180 runs'))

      held.start()
      await user.selectOptions(screen.getByLabelText('Status'), 'accepted')
      await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
      // Every step of the old answer is temporarily unavailable (Amendment 12, Change 2): the same
      // anchor, aria-disabled, still tabbable, addressed to the address being loaded.
      const steps = within(pager()).getAllByRole('link')
      expect(steps.map((step) => step.textContent)).toEqual([
        'First page',
        'Previous page',
        'Next page',
      ])
      for (const step of steps) expectPendingLink(step)
      expect(screen.getByRole('main').querySelectorAll('a[href*="cursor="]')).toHaveLength(0)
      // The filter keeps focus: an ordinary filter change asks for none (Amendment 12).
      expect(screen.getByLabelText('Status')).toHaveFocus()

      held.release()
      await waitFor(() => expect(summary()).not.toHaveTextContent('Updating'))
      expect(summary()).toHaveTextContent(/^Showing 1 to 50 of \d+ runs, newest first\.$/)
      // Still on the filter once the answer settles: a held ordinary filter change moves nothing.
      expect(screen.getByLabelText('Status')).toHaveFocus()
      expect(summary()).not.toHaveFocus()
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'Previous page' }))
      expect(
        within(pager()).getByRole('link', { name: 'Next page' }).getAttribute('href'),
      ).toContain('status=accepted')
    })

    it('a cursor under filters that now match nothing is "No more records.", not the filters’ empty state', async () => {
      const backend = asUser('haemchem.head')
      // A synthetic position, in the API's text form: Haem/Chem has no haemoglobin QC runs at all.
      const cursor = encodeFakeCursor({
        dir: 'after',
        at: '2026-11-10T11:30:00Z',
        id: '0193a1b2-0000-7000-8000-000000000051',
      })
      const { user, router } = await openList(
        `/d/haem-chem/qc?test=haemoglobin&cursor=${cursor}&row=51`,
      )
      expect(
        await screen.findByRole(
          'heading',
          { level: 2, name: 'No more records.' },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      expect(screen.queryByText('No QC runs match these filters.')).toBeNull()
      expect(runsRequests(backend).at(-1)).toMatchObject({ test: 'haemoglobin', cursor })
      await user.click(screen.getByRole('link', { name: 'Go to the first page' }))
      await waitFor(() => expect(router.state.location.search).toEqual({ test: 'haemoglobin' }))
      expect(
        await screen.findByRole(
          'heading',
          { name: 'No QC runs match these filters.' },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
    })

    it('a cursor the API refuses drops back to the first page, without an error or a loop', async () => {
      const backend = asUser('haemchem.head')
      const { router } = await openList(
        '/d/haem-chem/qc?status=rejected&cursor=bm90LWEtY3Vyc29y&row=51',
      )
      await waitFor(() => expect(router.state.location.search).toEqual({ status: 'rejected' }))
      await table()
      expect(screen.queryByRole('alert')).toBeNull()
      expect(router.history.length).toBe(1)
      const queries = runsRequests(backend)
      expect(queries).toHaveLength(2)
      expect(queries[0]).toMatchObject({ cursor: 'bm90LWEtY3Vyc29y' })
      expect(queries[1]).not.toHaveProperty('cursor')
    })

    it('Next page leading to no runs (the list shrank) shows "No more records." and moves focus to it', async () => {
      let shrunk = false
      asUser('haemchem.head', {
        answer: (request) =>
          shrunk && isRunsList(request) && new URL(request.url).searchParams.has('cursor')
            ? jsonResponse(200, {
                items: [],
                size: 50,
                totalItems: 50,
                nextCursor: null,
                previousCursor: null,
              })
            : undefined,
      })
      const { user } = await openList('/d/haem-chem/qc')
      await table()
      shrunk = true
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      const heading = await screen.findByRole(
        'heading',
        { level: 2, name: 'No more records.' },
        { timeout: 5_000 },
      )
      await waitFor(() => expect(heading).toHaveFocus())
      // "Go to the first page": the link goes with the empty state, so focus moves to the first
      // page's row count, never the body (M1-U6 browser review).
      await user.click(screen.getByRole('link', { name: 'Go to the first page' }))
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 1 to 50 of 180 runs, newest first.'),
      )
      await waitFor(() => expect(summary()).toHaveFocus())
      expect(document.activeElement).not.toBe(document.body)
    })

    // M1.20 (Amendment 17): a paging request written in a form no pattern of the source scan sees
    // (a query built in a variable, the name taken from the refusal) fails here as on the API,
    // before a test's own answer or a held one.
    it.each([
      ['a page number', '2'],
      ['an empty value', ''],
    ])(
      'the fake refuses a page number sent through the API client, %s: a 400 on that field with the API’s text',
      async (_, nextPage) => {
        let ownAnswerAsked = false
        let holdAsked = false
        const backend = asUser('haemchem.head', {
          answer: () => {
            ownAnswerAsked = true
            return undefined
          },
          hold: () => {
            holdAsked = true
            return undefined
          },
        })
        const query = { department: 'haem-chem', [OFFSET_PAGE_REFUSED.field]: nextPage }
        const { data, error, response } = await api.GET('/api/v1/qc/runs', { params: { query } })
        // The parameter left the client, with its value.
        expect(runsRequests(backend)).toEqual([query])
        expect(response.status).toBe(400)
        expect(data).toBeUndefined()
        expect(error).toEqual({
          type: 'about:blank',
          title: 'Invalid request',
          status: 400,
          detail: 'Check the highlighted fields.',
          errors: [{ field: 'page', message: OFFSET_PAGE_REFUSED.message }],
        })
        expect({ ownAnswerAsked, holdAsked }).toEqual({ ownAnswerAsked: false, holdAsked: false })
      },
    )
  })

  it('shows Serology kit controls in words with the expected reading and no chart link', async () => {
    asUser('serology.entry')
    await openList('/d/serology/qc')
    await table()
    // The fake's runs are at 13:00 UTC: 09:00 in Guyana.
    const failed = await row('9 Oct 2026, 09:00')
    expect(failed).toHaveTextContent('Positive control: kit control mismatch')
    // Coded readings ("NEGATIVE", "POSITIVE") in the words of the test's form.
    expect(failed).toHaveTextContent(/Positive control\s*Negative \(expected Positive\)/)
    expect(failed).toHaveTextContent(/Negative control\s*Negative \(expected Negative\)/)
    expect(failed).not.toHaveTextContent(/NEGATIVE|POSITIVE/)
    expect(within(failed).queryByRole('link')).not.toBeInTheDocument()
    expect(within(failed).getByText('Rejected')).toBeVisible()

    // Copy for kit controls, not Westgard levels: no chart to open (UI review 4).
    expect(
      screen.getByText('QC runs in Serology with their kit control results and reviews.'),
    ).toBeVisible()
    expect(screen.getByRole('table', { name: 'QC runs in Serology, newest first.' })).toBeVisible()
    expect(screen.queryByText(/Westgard|Levey-Jennings|Select a level/)).not.toBeInTheDocument()
    // Kit controls fail a check, not a Westgard rule (UI review, round 2).
    expect(screen.getByRole('columnheader', { name: 'Problems found' })).toBeVisible()
    expect(screen.queryByRole('columnheader', { name: 'Rules broken' })).not.toBeInTheDocument()
  })

  it('shows HIV Ag/Ab ELISA limit controls by name in OD with the rule in words (S3.13 U4b1b)', async () => {
    const backend = asUser('serology.head', { elisa: true })
    await openList('/d/serology/qc?test=hiv_elisa&status=rejected')
    await table()
    // The two planted failures only; the fake's ELISA runs are at 14:00 UTC, 10:00 in Guyana.
    expect(screen.getByText(/^Showing 1 to 2 of 2 runs, newest first\./)).toBeVisible()

    const closed = await row('1 Sep 2026, 10:00')
    expect(closed).toHaveTextContent(/Antigen positive control\s*0\.840 OD/)
    expect(closed).toHaveTextContent(/Antibody positive control\s*2\.\d{3} OD/)
    expect(closed).toHaveTextContent('Antigen positive control: outside kit limit')
    expect(closed).not.toHaveTextContent(/Level \d|KIT_LIMIT|SD/)
    expect(within(closed).getByText('Rejected')).toBeVisible()
    expect(within(closed).getByText('Closed')).toBeVisible()

    const open = await row('5 Oct 2026, 10:00')
    expect(open).toHaveTextContent(/Negative control mean\s*0\.163 OD/)
    expect(open).toHaveTextContent(/Highest negative control\s*0\.188 OD/)
    expect(open).toHaveTextContent('Negative control mean: outside kit limit')
    expect(open).toHaveTextContent('Highest negative control: outside kit limit')
    expect(within(open).getByText('Open')).toBeVisible()

    // Each control links to its kit limit chart (U4b2), on a period that shows the run.
    const chartLink = within(closed).getByRole('link', {
      name: (name) =>
        asRead(name) === 'Antigen positive control chart: HIV Ag/Ab ELISA, run 1 Sep 2026, 10:00',
    })
    expect(chartLink).toHaveTextContent(/^Antigen positive control$/)
    expect(chartLink.getAttribute('href')).toContain(
      `/d/serology/qc/${ELISA_LOTS.antigenPositive.id}`,
    )
    expect(
      within(closed).getAllByRole('link', { name: / chart: HIV Ag\/Ab ELISA, run / }),
    ).toHaveLength(4)
    // The caption says levels or controls open their charts.
    expect(
      screen.getByRole('table', {
        name: 'QC runs in Serology, newest first. Select a control to open its chart.',
      }),
    ).toBeVisible()
    // Each limit lot on the page read once in full, for its precision.
    const wholeLots = sentRequests(backend)
      .map((request) => new URL(request.url))
      .filter((url) => url.pathname === '/api/v1/qc/levey-jennings')
      .map((url) => url.searchParams.get('lot'))
    expect([...wholeLots].sort()).toEqual(
      Object.values(ELISA_LOTS)
        .map((lot) => lot.id)
        .sort(),
    )
  })

  it('shows a stored run of a retired test with its name and readings in words (S2.15)', async () => {
    const runAt = '2026-09-02T13:00:00Z'
    const reading = (n: number, controlName: string, value: string) => ({
      id: `00000000-0000-7000-e900-00000000000${n}`,
      lotId: `00000000-0000-7000-a900-00000000000${n}`,
      lotNo: `HIV-${n}-2605`,
      level: null,
      controlType: 'categorical' as const,
      controlName,
      expectedValue: value,
      measuredAt: runAt,
      valueNumeric: null,
      valueText: value,
      zScore: null,
      violations: [],
      evaluatedAt: runAt,
    })
    asUser('serology.head', {
      answer: (request) => {
        const url = new URL(request.url)
        if (url.pathname !== '/api/v1/qc/runs' || request.method !== 'GET') return undefined
        return jsonResponse(200, {
          items: [
            {
              id: '00000000-0000-7000-f900-000000000001',
              department: 'serology',
              test: 'hiv_screen',
              runAt,
              status: 'ACCEPTED',
              reviewState: 'NONE',
              readings: [
                reading(1, 'Reactive control', 'REACTIVE'),
                reading(2, 'Non-reactive control', 'NON_REACTIVE'),
              ],
            },
          ],
          size: 50,
          totalItems: 1,
          nextCursor: null,
          previousCursor: null,
        })
      },
    })
    await openList('/d/serology/qc')
    await table()
    const retired = await row('2 Sep 2026, 09:00')
    expect(retired).toHaveTextContent('HIV screen')
    expect(retired).toHaveTextContent(/Reactive control\s*Reactive/)
    expect(retired).toHaveTextContent(/Non-reactive control\s*Non-reactive/)
    expect(retired).not.toHaveTextContent(/NON_REACTIVE|REACTIVE|hiv_screen/)
  })

  it('describes Haem/Chem QC as Westgard rule results with charts to open', async () => {
    asUser('haemchem.head')
    await openList('/d/haem-chem/qc')
    await table()
    expect(
      screen.getByText(
        'QC runs in Haematology/Chemistry with their Westgard rule results and reviews.',
      ),
    ).toBeVisible()
    expect(
      screen.getByRole('table', {
        name: 'QC runs in Haematology/Chemistry, newest first. Select a level to open its Levey-Jennings chart.',
      }),
    ).toBeVisible()
    expect(screen.getByRole('columnheader', { name: 'Rules broken' })).toBeVisible()
  })

  it('drops a test that is not one of the department’s from the URL, as an unknown status (UI review 13)', async () => {
    const backend = asUser('haemchem.head')
    const { router } = await openList('/d/haem-chem/qc?test=nonsense&status=rejected')
    await table()
    await waitFor(() => expect(router.state.location.search).toEqual({ status: 'rejected' }))
    expect(screen.getByLabelText('Test')).toHaveValue('')
    // Never asked of the API, and Back does not return to the unusable address.
    expect(runsRequests(backend).every((query) => query.test === undefined)).toBe(true)
    expect(router.history.length).toBe(1)
  })

  describe('while QC results are being prepared (503)', () => {
    it('says so calmly, shows no runs, and shows them once they are ready', async () => {
      let state: QcBackendState = 'PREPARING'
      const backend = asUser('haemchem.head', { state: () => state })
      const { user } = await openList('/d/haem-chem/qc')
      expect(
        await screen.findByText(QC_PREPARING_TEXT, undefined, { timeout: 5_000 }),
      ).toBeVisible()
      expect(screen.getByText(/This page tries again in 7 seconds\./)).toBeVisible()
      expect(screen.queryByRole('table')).not.toBeInTheDocument()
      expect(screen.queryByRole('alert')).not.toBeInTheDocument()
      // One request: a 503 is not retried at once (the page waits for Retry-After).
      expect(runsRequests(backend)).toHaveLength(1)

      state = 'READY'
      await user.click(screen.getByRole('button', { name: 'Check again now' }))
      await table()
      expect(screen.queryByText(QC_PREPARING_TEXT)).not.toBeInTheDocument()
    })

    it('never keeps showing earlier runs when a new filter answers 503', async () => {
      let state: QcBackendState = 'READY'
      asUser('haemchem.head', { state: () => state })
      const { user } = await openList('/d/haem-chem/qc')
      await table()
      state = 'PREPARING'
      await user.selectOptions(screen.getByLabelText('Status'), 'rejected')
      expect(
        await screen.findByText(QC_PREPARING_TEXT, undefined, { timeout: 5_000 }),
      ).toBeVisible()
      expect(screen.queryByRole('table')).not.toBeInTheDocument()
    })
  })

  describe('who sees the page', () => {
    it('gives another department "Page not found" and asks the API nothing about QC', async () => {
      const backend = asUser('serology.entry')
      renderRoute('/d/haem-chem/qc')
      expect(
        await screen.findByRole(
          'heading',
          { level: 1, name: 'Page not found' },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      expect(qcRequests(backend)).toEqual([])
    })

    it('gives a user without QC_READ in the department "Page not found"', async () => {
      const backend = asMe({
        ...ME_FIXTURES['serology.entry'],
        departments: [
          { code: 'haem-chem', name: 'Haematology/Chemistry', permissions: ['RESULT_READ'] },
          ME_FIXTURES['serology.entry'].departments[0]!,
        ],
      })
      renderRoute('/d/haem-chem/qc')
      expect(
        await screen.findByRole(
          'heading',
          { level: 1, name: 'Page not found' },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      expect(qcRequests(backend)).toEqual([])
      // S3.6a: both department groups opened, so a closed group never hides a link.
      await openAllNavGroups(userEvent.setup())
      const nav = screen.getByRole('navigation', { name: 'Main navigation' })
      expect(
        within(nav)
          .getAllByRole('link', { name: 'Quality control' })
          .map((link) => link.getAttribute('href')),
      ).toEqual(['/d/serology/qc'])
    })

    it('lets the Director open both departments from the navigation', async () => {
      asUser('director')
      const { user } = await openList('/d/serology/qc')
      // S3.6a: the Haem/Chem group is closed on a Serology page until opened.
      await openNavGroup(user, 'Haematology/Chemistry')
      const nav = screen.getByRole('navigation', { name: 'Main navigation' })
      const links = within(nav).getAllByRole('link', { name: 'Quality control' })
      expect(links.map((link) => link.getAttribute('href'))).toEqual([
        '/d/haem-chem/qc',
        '/d/serology/qc',
      ])
      expect(links[1]).toHaveAttribute('aria-current', 'page')
      await user.click(links[0]!)
      await waitFor(() =>
        expect(
          screen.getByRole('table', { name: /^QC runs in Haematology\/Chemistry/ }),
        ).toBeVisible(),
      )
    })
  })

  it('serves the fake run used above', () => {
    expect(glucoseRun('2026-11-10').status).toBe('REJECTED')
  })
})
