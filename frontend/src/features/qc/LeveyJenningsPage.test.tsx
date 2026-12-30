import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import type { Me } from '@/api/auth'
import { QC_PREPARING_TEXT } from '@/features/dashboard/QcKpi'
import { jsonResponse, problem, resetSession, sentRequests, signIn } from '@/test/fakeApi'
import { ME_FIXTURES, type SeededLogin } from '@/test/meFixtures'
import {
  ELISA_LOTS,
  LOTS,
  stubQcBackend,
  type QcBackendOptions,
  type QcBackendState,
  type QcVerdicts,
} from '@/test/qcBackend'
import { renderRoute } from '@/test/renderRoute'
import { asRead } from '@/test/text'

/**
 * The whole text, anchored, as an accessible name or description may hold
 * it: dates carry no-break spaces (`formatDate`), so every space here matches
 * an ordinary or a no-break space.
 */
function spaced(text: string): RegExp {
  const escaped = text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  return new RegExp(`^${escaped.replace(/ /g, '[ \\u00a0]')}$`)
}

/*
 * The Levey-Jennings page (plan S2.9a) on the real route tree against a fake
 * backend: the chart drawn with its rule labels, reopened runs, lot changes
 * (the neighbouring lot charted with its own targets), the readings table
 * with review states and corrective actions, the time range in the URL, the
 * empty and "being prepared" (503) states, and isolation.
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

/** The Levey-Jennings requests sent so far: lot, from, to. */
function allLjRequests(backend: ReturnType<typeof stubQcBackend>) {
  return sentRequests(backend)
    .map((request) => new URL(request.url))
    .filter((url) => url.pathname === '/api/v1/qc/levey-jennings')
    .map((url) => Object.fromEntries(url.searchParams))
}

/** Chart data requests: one lot over the period shown. */
const ljRequests = (backend: ReturnType<typeof stubQcBackend>) =>
  allLjRequests(backend).filter((query) => 'from' in query)

/** Whole-lot requests (no period): every reading of a lot, for its precision (round 4). */
const wholeLotRequests = (backend: ReturnType<typeof stubQcBackend>) =>
  allLjRequests(backend).filter((query) => !('from' in query))

const qcRequests = (backend: ReturnType<typeof stubQcBackend>) =>
  sentRequests(backend).filter((request) => new URL(request.url).pathname.startsWith('/api/v1/qc/'))

async function openChart(path: string, heading: RegExp | string = /level \d$/) {
  const view = renderRoute(path)
  await screen.findByRole('heading', { level: 1, name: heading }, { timeout: 5_000 })
  return { ...view, user: userEvent.setup() }
}

/** The drawn chart: its image once ECharts has rendered it. */
async function drawnChart(title: string) {
  const image = await screen.findByRole(
    'img',
    { name: new RegExp(`^${title}, `) },
    { timeout: 10_000 },
  )
  // Only Date is faked (and frozen), so ECharts never reports "finished"; wait for its text instead.
  await waitFor(() => expect(image.textContent).toContain('Mean '), { timeout: 10_000 })
  return image
}

const readingsTable = () => screen.getByRole('table', { name: /readings, .*newest first/ })

async function readingRow(dateTime: string) {
  const header = await screen.findByRole(
    'rowheader',
    { name: (name) => asRead(name) === dateTime },
    { timeout: 5_000 },
  )
  return header.closest('tr') as HTMLElement
}

// Drawing a chart of up to 90 readings in jsdom takes a few seconds per test.
describe('/d/$dept/qc/$lot Levey-Jennings chart', { timeout: 30_000 }, () => {
  beforeAll(async () => {
    await import('@/components/charts/EChart')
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

  it('draws the current lot over 30 days with the shift and the 1-3s labelled by rule', async () => {
    const backend = asUser('haemchem.head')
    await openChart(`/d/haem-chem/qc/${LOTS.glucoseL2.id}`)
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Glucose level 2')
    expect(document.title).toBe(
      'Glucose level 2 – Quality control – Haematology/Chemistry – NPHRL Lab Data Platform',
    )
    expect(screen.getByText(/control lot GLU-L2-2611.*In use since 20 Aug 2026\./)).toBeVisible()

    const chart = await drawnChart('Glucose level 2 control readings')
    expect(chart).toHaveAccessibleName(
      spaced('Glucose level 2 control readings, 20 Oct – 18 Nov 2026'),
    )
    const text = chart.textContent ?? ''
    // The limits, labelled on the right with their values (mean 15.0, SD 0.4).
    for (const label of ['Mean 15.0', '+1 SD 15.4', '+2 SD 15.8', '+3 SD 16.2', '−3 SD 13.8']) {
      expect(text).toContain(label)
    }
    // Reject rule markers named by rule; the reopened run says so.
    expect(text).toContain('4-1s')
    expect(text).toContain('4-1s, 10x')
    // Only the reject rule on the chart (D57); the 1-2s it also broke is in the table.
    expect(text).toContain('1-3s (reopened)')
    expect(text).not.toContain('1-3s, 1-2s (reopened)')
    // The legend explains the markers.
    for (const entry of ['Reject rule', 'Warning rule (1-2s)', 'Reopened review (ring)']) {
      expect(text).toContain(entry)
    }

    // One request: the 30 days start after the lot did, so no other lot is charted.
    expect(ljRequests(backend)).toEqual([
      {
        lot: LOTS.glucoseL2.id,
        from: '2026-10-20T04:00:00.000Z',
        to: '2026-11-19T04:00:00.000Z',
      },
    ])
    // And the whole lot once, for the precision its values are shown with.
    expect(wholeLotRequests(backend)).toEqual([{ lot: LOTS.glucoseL2.id }])
  })

  it('lists the readings under the chart with run status, review and corrective actions', async () => {
    asUser('director')
    await openChart(`/d/haem-chem/qc/${LOTS.glucoseL2.id}`)
    await drawnChart('Glucose level 2 control readings')
    expect(readingsTable()).toBeVisible()
    const rows = within(readingsTable()).getAllByRole('row').slice(1)
    expect(rows).toHaveLength(30)
    expect(within(rows[0]!).getByRole('rowheader')).toHaveTextContent('18 Nov 2026, 07:30')

    const reopened = await readingRow('10 Nov 2026, 07:30')
    expect(reopened).toHaveTextContent('1-3s, 1-2s')
    expect(reopened).toHaveTextContent('+3.40')
    expect(within(reopened).getByText('Rejected')).toHaveAttribute('data-variant', 'error')
    expect(within(reopened).getByText('Reopened')).toHaveAttribute('data-slot', 'badge')
    // The earlier action stays in the run's history, with when it was recorded.
    expect(reopened).toHaveTextContent(
      'Re-ran the controls with a fresh vial; within limits (synthetic).Recorded 9 Nov 2026',
    )
    const shift = await readingRow('30 Oct 2026, 07:30')
    expect(shift).toHaveTextContent('4-1s, 10x')
    expect(within(shift).getByText('Open')).toHaveAttribute('data-variant', 'error')

    // The Readings table is the chart's full alternative; the chart has no second table (UI
    // review 5) and is described by a short summary pointing to it (UI review, round 2).
    const headers = within(readingsTable())
      .getAllByRole('columnheader')
      .map((header) => header.textContent)
    expect(headers[0]).toBe('Measured (Guyana time)')
    expect(headers).toContain('Rules broken (this level)')
    expect(screen.queryByRole('button', { name: /Show data table/ })).not.toBeInTheDocument()
    const image = screen.getByRole('img', { name: /^Glucose level 2 control readings, / })
    expect(image).toHaveAccessibleDescription(
      spaced(
        'Glucose level 2: 30 control readings, 20 Oct 2026 to 18 Nov 2026. ' +
          'Targets: lot GLU-L2-2611 mean 15.0 mmol/L, SD 0.40 mmol/L. ' +
          'Runs of rule breaks: 4-1s, 10x: 24 Oct – 5 Nov. ' +
          'Other rule breaks: 1-3s, 1-2s on 10 Nov 2026. ' +
          'Every reading is in the Readings table below.',
      ),
    )
  })

  it('says when a run was flagged by its other level, rather than "none" (UI review 8)', async () => {
    asUser('haemchem.head')
    await openChart(`/d/haem-chem/qc/${LOTS.glucoseL1.id}`)
    await drawnChart('Glucose level 1 control readings')
    // 30 Oct: level 2 broke 4-1s and 10x; level 1's reading broke nothing.
    const row = await readingRow('30 Oct 2026, 07:30')
    expect(row).toHaveTextContent('None here; another level of the run')
    expect(within(row).getByText('Rejected')).toBeVisible()
    // An accepted run still shows a plain dash.
    expect(await readingRow('18 Nov 2026, 07:30')).toHaveTextContent('None')
  })

  it('switches level and keeps the time range', async () => {
    asUser('haemchem.entry')
    const { user, router } = await openChart(`/d/haem-chem/qc/${LOTS.glucoseL2.id}?range=7d`)
    const levels = await screen.findByRole(
      'navigation',
      { name: 'Control level' },
      { timeout: 5_000 },
    )
    expect(within(levels).getByRole('link', { name: 'Level 2' })).toHaveAttribute(
      'aria-current',
      'page',
    )
    await user.click(within(levels).getByRole('link', { name: 'Level 1' }))
    await waitFor(() =>
      expect(router.state.location.pathname).toBe(`/d/haem-chem/qc/${LOTS.glucoseL1.id}`),
    )
    expect(router.state.location.search).toMatchObject({ range: '7d' })
    expect(await screen.findByRole('heading', { level: 1, name: 'Glucose level 1' })).toBeVisible()
  })

  it('keeps the range in the URL and asks for the new period', async () => {
    const backend = asUser('haemchem.head')
    const { user, router } = await openChart(`/d/haem-chem/qc/${LOTS.glucoseL2.id}`)
    await drawnChart('Glucose level 2 control readings')
    await user.click(screen.getByRole('button', { name: '7 days' }))
    await waitFor(() => expect(router.state.location.search).toMatchObject({ range: '7d' }))
    await waitFor(() =>
      expect(ljRequests(backend).at(-1)).toEqual({
        lot: LOTS.glucoseL2.id,
        from: '2026-11-12T04:00:00.000Z',
        to: '2026-11-19T04:00:00.000Z',
      }),
    )
    await drawnChart('Glucose level 2 control readings')
    await waitFor(() => expect(within(readingsTable()).getAllByRole('row')).toHaveLength(8))
  })

  it('this quarter and this year ask for the period from 1 Oct and from 1 Jan, Guyana time (S2.15)', async () => {
    const backend = asUser('haemchem.head')
    const { user, router } = await openChart(`/d/haem-chem/qc/${LOTS.glucoseL2.id}`)
    await drawnChart('Glucose level 2 control readings')
    await user.click(screen.getByRole('button', { name: 'This quarter' }))
    await waitFor(() => expect(router.state.location.search).toMatchObject({ range: 'quarter' }))
    await waitFor(() =>
      expect(ljRequests(backend).at(-1)).toEqual({
        lot: LOTS.glucoseL2.id,
        from: '2026-10-01T04:00:00.000Z',
        to: '2026-11-19T04:00:00.000Z',
      }),
    )
    await user.click(screen.getByRole('button', { name: 'This year' }))
    await waitFor(() => expect(router.state.location.search).toMatchObject({ range: 'year' }))
    // The year runs past the lot change (20 Aug): the earlier lot of the level is asked for too.
    await waitFor(() =>
      expect(ljRequests(backend)).toContainEqual({
        lot: LOTS.glucoseL2.id,
        from: '2026-01-01T04:00:00.000Z',
        to: '2026-11-19T04:00:00.000Z',
      }),
    )
  })

  describe('a period that starts before the first reading (S2.16)', () => {
    /** The notes over the chart, as read. */
    const chartNotes = (chart: HTMLElement) =>
      within(chart.closest('figure')!)
        .queryAllByRole('listitem')
        .map((item) => asRead(item.textContent ?? ''))

    it('says on screen when the readings start, since the x-axis starts at the first reading', async () => {
      asUser('haemchem.head')
      // The fake's readings begin on 23 May 2026; the period starts on 1 May.
      await openChart(
        `/d/haem-chem/qc/${LOTS.glucoseL1Old.id}?range=custom&from=2026-05-01&to=2026-06-15`,
      )
      const chart = await drawnChart('Glucose level 1 control readings')
      expect(chartNotes(chart)).toContain('Readings start 23 May 2026.')
      const note = within(chart.closest('figure')!).getByText(
        (_, element) =>
          element?.tagName === 'LI' &&
          asRead(element.textContent ?? '') === 'Readings start 23 May 2026.',
      )
      expect(note).toBeVisible()
    })

    it('says nothing when the readings start on the period’s first day', async () => {
      asUser('haemchem.head')
      await openChart(`/d/haem-chem/qc/${LOTS.glucoseL2.id}`)
      const chart = await drawnChart('Glucose level 2 control readings')
      expect(chartNotes(chart).join(' ')).not.toMatch(/Readings start/)
    })
  })

  describe('lot changes', () => {
    it('charts the next lot with its own targets when the period runs past the lot’s end', async () => {
      const backend = asUser('haemchem.head')
      await openChart(
        `/d/haem-chem/qc/${LOTS.glucoseL1Old.id}?range=custom&from=2026-07-25&to=2026-08-24`,
      )
      const chart = await drawnChart('Glucose level 1 control readings')
      expect(ljRequests(backend).map((query) => query.lot)).toEqual([
        LOTS.glucoseL1Old.id,
        LOTS.glucoseL1.id,
      ])
      expect(
        wholeLotRequests(backend)
          .map((query) => query.lot)
          .sort(),
      ).toEqual([LOTS.glucoseL1Old.id, LOTS.glucoseL1.id].sort())
      const text = chart.textContent ?? ''
      expect(text).toContain('Lot GLU-L1-2608')
      expect(text).toContain('Lot GLU-L1-2611')
      expect(text).toContain('Lot change')
      // The 2-2s pair on the old lot, labelled with the reject rule only (D57).
      expect(text).toContain('2-2s')
      expect(text).not.toContain('2-2s, 1-2s')
      expect(
        screen.getByText(/^Lot GLU-L1-2611 replaced lot GLU-L1-2608 on 20 Aug 2026\./),
      ).toBeVisible()
      expect(screen.getByRole('link', { name: 'Open lot GLU-L1-2611' })).toHaveAttribute(
        'href',
        expect.stringContaining(`/d/haem-chem/qc/${LOTS.glucoseL1.id}?`),
      )

      // The table holds both lots' readings; the closed review with its action.
      expect(within(readingsTable()).getAllByRole('row')).toHaveLength(32)
      const closed = await readingRow('2 Aug 2026, 07:30')
      expect(within(closed).getByText('Closed')).toHaveAttribute('data-variant', 'neutral')
      expect(closed).toHaveTextContent('GLU-L1-2608')
      expect(closed).toHaveTextContent('Re-ran the controls with a fresh vial')
      expect(await readingRow('24 Aug 2026, 07:30')).toHaveTextContent('GLU-L1-2611')
    })

    it('says when a lot has no readings in the period and offers its whole period of use', async () => {
      asUser('haemchem.head')
      const { user, router } = await openChart(`/d/haem-chem/qc/${LOTS.glucoseL2Old.id}`)
      expect(
        await screen.findByRole(
          'heading',
          {
            name: (name) =>
              asRead(name) === 'No QC readings for lot GLU-L2-2608 in 20 Oct – 18 Nov 2026.',
          },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      expect(screen.queryByRole('table')).not.toBeInTheDocument()
      await user.click(screen.getByRole('link', { name: 'Show the whole period' }))
      await waitFor(() =>
        expect(router.state.location.search).toEqual({
          range: 'custom',
          from: '2026-05-23',
          to: '2026-08-19',
        }),
      )
      await drawnChart('Glucose level 2 control readings')
      expect(within(readingsTable()).getAllByRole('row')).toHaveLength(90)
      expect(screen.queryByRole('link', { name: /whole period/ })).not.toBeInTheDocument()
    })
  })

  describe('the back link (S3.6)', () => {
    const backLink = () => screen.getByRole('link', { name: /^Back to / })

    /** Opens a chart as a link from an alert does: the origin in the history state, not the address. */
    async function openFromAlert(
      lotId: string,
      search: Record<string, string>,
      chartBack: unknown,
      heading: RegExp | string = /level \d$/,
    ) {
      const view = renderRoute('/d/haem-chem/qc')
      await screen.findByRole('heading', { level: 1, name: 'Quality control' }, { timeout: 5_000 })
      await view.router.navigate({
        to: '/d/$dept/qc/$lot',
        params: { dept: 'haem-chem', lot: lotId },
        search,
        // An unknown value as a stale or tampered history entry may hold.
        state: { chartBack } as { chartBack?: 'alerts' },
      })
      await screen.findByRole('heading', { level: 1, name: heading }, { timeout: 5_000 })
      return { ...view, user: userEvent.setup() }
    }

    it('goes back to the QC runs when the chart was not opened from an alert', async () => {
      asUser('haemchem.head')
      await openChart(`/d/haem-chem/qc/${LOTS.glucoseL2.id}?range=7d`)
      expect(backLink()).toHaveAccessibleName('Back to QC runs')
      expect(backLink()).toHaveAttribute('href', '/d/haem-chem/qc')
    })

    it('goes back to the alerts page when opened from an alert, and keeps that through range, level and lot changes', async () => {
      asUser('haemchem.head')
      const { user, router } = await openFromAlert(
        LOTS.glucoseL1Old.id,
        { range: 'custom', from: '2026-07-25', to: '2026-08-24' },
        'alerts',
      )
      expect(backLink()).toHaveAccessibleName('Back to alerts')
      expect(backLink()).toHaveAttribute('href', '/alerts')
      // Nothing about where it came from is added to the address.
      expect(router.state.location.href).not.toMatch(/alert|back/i)
      await drawnChart('Glucose level 1 control readings')

      await user.click(screen.getByRole('button', { name: '7 days' }))
      await waitFor(() => expect(router.state.location.search).toEqual({ range: '7d' }))
      expect(backLink()).toHaveAccessibleName('Back to alerts')

      const levels = await screen.findByRole(
        'navigation',
        { name: 'Control level' },
        { timeout: 5_000 },
      )
      await user.click(within(levels).getByRole('link', { name: 'Level 2' }))
      await waitFor(() =>
        expect(router.state.location.pathname).toBe(`/d/haem-chem/qc/${LOTS.glucoseL2Old.id}`),
      )
      expect(
        await screen.findByRole('heading', { level: 1, name: 'Glucose level 2' }),
      ).toBeVisible()
      expect(backLink()).toHaveAccessibleName('Back to alerts')

      // The whole period of this lot keeps it too.
      await user.click(
        await screen.findByRole('link', { name: 'Show the whole period' }, { timeout: 5_000 }),
      )
      await waitFor(() => expect(router.state.location.search).toMatchObject({ range: 'custom' }))
      expect(backLink()).toHaveAccessibleName('Back to alerts')

      await user.click(backLink())
      await waitFor(() => expect(router.state.location.pathname).toBe('/alerts'))
      expect(router.state.location.search).toEqual({})
    })

    it('the other lot of a lot change keeps it', async () => {
      asUser('haemchem.head')
      const { user, router } = await openFromAlert(
        LOTS.glucoseL1Old.id,
        { range: 'custom', from: '2026-07-25', to: '2026-08-24' },
        'alerts',
      )
      await drawnChart('Glucose level 1 control readings')
      await user.click(screen.getByRole('link', { name: 'Open lot GLU-L1-2611' }))
      await waitFor(() =>
        expect(router.state.location.pathname).toBe(`/d/haem-chem/qc/${LOTS.glucoseL1.id}`),
      )
      expect(backLink()).toHaveAccessibleName('Back to alerts')
    })

    it('goes back to the All tab when opened from it', async () => {
      asUser('director')
      await openFromAlert(LOTS.glucoseL2.id, {}, 'all-alerts')
      expect(backLink()).toHaveAccessibleName('Back to alerts')
      expect(backLink()).toHaveAttribute('href', '/alerts?state=all')
    })

    it('offers no way back to alerts to someone who has no alerts page', async () => {
      asUser('haemchem.entry')
      await openFromAlert(LOTS.glucoseL2.id, {}, 'alerts')
      expect(backLink()).toHaveAccessibleName('Back to QC runs')
      expect(backLink()).toHaveAttribute('href', '/d/haem-chem/qc')
    })

    it('ignores an origin it does not know', async () => {
      asUser('haemchem.head')
      await openFromAlert(LOTS.glucoseL2.id, {}, 'results')
      expect(backLink()).toHaveAccessibleName('Back to QC runs')
    })
  })

  describe('while QC results are being prepared (503)', () => {
    it('says so calmly with no chart or readings, and draws them once ready', async () => {
      let state: QcBackendState = 'PREPARING'
      asUser('haemchem.head', { state: () => state })
      const { user } = await openChart(
        `/d/haem-chem/qc/${LOTS.glucoseL2.id}`,
        'Levey-Jennings chart',
      )
      expect(
        await screen.findByText(QC_PREPARING_TEXT, undefined, { timeout: 5_000 }),
      ).toBeVisible()
      expect(screen.getByText(/This page tries again in 7 seconds\./)).toBeVisible()
      expect(screen.queryByRole('img')).not.toBeInTheDocument()
      expect(screen.queryByRole('table')).not.toBeInTheDocument()
      expect(screen.queryByRole('alert')).not.toBeInTheDocument()

      state = 'READY'
      await user.click(screen.getByRole('button', { name: 'Check again now' }))
      await drawnChart('Glucose level 2 control readings')
      expect(screen.queryByText(QC_PREPARING_TEXT)).not.toBeInTheDocument()
    })

    it('drops the chart on screen when a new period answers 503', async () => {
      let state: QcBackendState = 'READY'
      asUser('haemchem.head', { state: () => state })
      const { user } = await openChart(`/d/haem-chem/qc/${LOTS.glucoseL2.id}`)
      await drawnChart('Glucose level 2 control readings')
      state = 'PREPARING'
      await user.click(screen.getByRole('button', { name: '90 days' }))
      expect(
        await screen.findByText(QC_PREPARING_TEXT, undefined, { timeout: 5_000 }),
      ).toBeVisible()
      expect(screen.queryByRole('img')).not.toBeInTheDocument()
      expect(screen.queryByRole('table')).not.toBeInTheDocument()
    })
  })

  /*
   * Codex S2.9a review, round 1, finding 1: after any QC 503 the page shows
   * nothing until the whole set it draws (the lot's chart data, the
   * neighbouring lot's, the lots) has been read again after that 503. A
   * response from before it may hold verdicts the backfill has since changed.
   */
  describe('recovering from "being prepared" (503)', () => {
    /** The readings row of a run, in the Readings table. */
    const readingCells = async (dateTime: string) => (await readingRow(dateTime)).textContent ?? ''

    it('a 503 on the lots only: the chart data read before it is read again, with the new verdicts', async () => {
      let lots: QcBackendState = 'PREPARING'
      let verdicts: QcVerdicts = 'seeded'
      const backend = asUser('haemchem.head', {
        state: ({ path }) => (path === '/api/v1/qc/lots' ? lots : 'READY'),
        verdicts: () => verdicts,
      })
      const { user } = await openChart(
        `/d/haem-chem/qc/${LOTS.glucoseL2.id}`,
        'Levey-Jennings chart',
      )
      expect(
        await screen.findByText(QC_PREPARING_TEXT, undefined, { timeout: 5_000 }),
      ).toBeVisible()
      // The chart data was read (with the old verdicts) before the lots answered 503.
      expect(ljRequests(backend)).toHaveLength(1)
      expect(screen.queryByRole('table')).not.toBeInTheDocument()

      // While QC was being prepared, the backfill cleared the 1-3s of 10 Nov (its 1-2s warning stays).
      verdicts = 'cleared'
      lots = 'READY'
      await user.click(screen.getByRole('button', { name: 'Check again now' }))
      await drawnChart('Glucose level 2 control readings')
      expect(ljRequests(backend)).toHaveLength(2)
      // The whole lot (read before the 503 too) is read again as well.
      expect(wholeLotRequests(backend)).toHaveLength(2)
      const row = await readingCells('10 Nov 2026, 07:30')
      expect(row).toContain('Warning')
      expect(row).not.toContain('1-3s')
      expect(row).not.toContain('Rejected')
    })

    it('a 503 on the neighbouring lot only: the lot’s own chart data is read again too', async () => {
      let neighbour: QcBackendState = 'PREPARING'
      let verdicts: QcVerdicts = 'seeded'
      const backend = asUser('haemchem.head', {
        state: ({ lot }) => (lot === LOTS.glucoseL1.id ? neighbour : 'READY'),
        verdicts: () => verdicts,
      })
      const { user } = await openChart(
        `/d/haem-chem/qc/${LOTS.glucoseL1Old.id}?range=custom&from=2026-07-25&to=2026-08-24`,
        'Levey-Jennings chart',
      )
      expect(
        await screen.findByText(QC_PREPARING_TEXT, undefined, { timeout: 5_000 }),
      ).toBeVisible()
      expect(screen.queryByRole('table')).not.toBeInTheDocument()

      // The backfill cleared the 2-2s of 2 Aug on the old lot.
      verdicts = 'cleared'
      neighbour = 'READY'
      await user.click(screen.getByRole('button', { name: 'Check again now' }))
      await drawnChart('Glucose level 1 control readings')
      const oldLot = ljRequests(backend).filter((query) => query.lot === LOTS.glucoseL1Old.id)
      expect(oldLot).toHaveLength(2)
      const row = await readingCells('2 Aug 2026, 07:30')
      expect(row).toContain('Warning')
      expect(row).not.toContain('2-2s')
    })

    it('shows nothing until the last of the re-reads has answered, whatever order they finish in', async () => {
      let lots: QcBackendState = 'PREPARING'
      let verdicts: QcVerdicts = 'seeded'
      const held: (() => void)[] = []
      let holding = false
      const backend = asUser('haemchem.head', {
        state: ({ path }) => (path === '/api/v1/qc/lots' ? lots : 'READY'),
        verdicts: () => verdicts,
        // Once recovery starts, the chart data's re-reads (period and whole lot) are held: the
        // lots answer first.
        hold: (request) => {
          const url = new URL(request.url)
          if (!holding || url.pathname !== '/api/v1/qc/levey-jennings') return undefined
          return new Promise<void>((resolve) => {
            held.push(resolve)
          })
        },
      })
      const { user } = await openChart(
        `/d/haem-chem/qc/${LOTS.glucoseL2.id}`,
        'Levey-Jennings chart',
      )
      await screen.findByText(QC_PREPARING_TEXT, undefined, { timeout: 5_000 })

      verdicts = 'cleared'
      lots = 'READY'
      holding = true
      await user.click(screen.getByRole('button', { name: 'Check again now' }))
      // The lots are back; the chart data's re-read is still on its way.
      await waitFor(() => expect(ljRequests(backend)).toHaveLength(2))
      await waitFor(() => expect(screen.queryByText(QC_PREPARING_TEXT)).not.toBeInTheDocument())
      expect(screen.getByText('Loading the chart…')).toBeVisible()
      expect(screen.queryByRole('img')).not.toBeInTheDocument()
      expect(screen.queryByRole('table')).not.toBeInTheDocument()

      expect(wholeLotRequests(backend)).toHaveLength(2)
      holding = false
      for (const release of held) release()
      await drawnChart('Glucose level 2 control readings')
      expect(await readingCells('10 Nov 2026, 07:30')).toContain('Warning')
    })

    it('never shows a chart drawn before a 503 once that 503 clears', async () => {
      let state: QcBackendState = 'READY'
      let verdicts: QcVerdicts = 'seeded'
      const backend = asUser('haemchem.head', {
        state: ({ path }) => (path === '/api/v1/qc/levey-jennings' ? state : 'READY'),
        verdicts: () => verdicts,
      })
      const { user, router } = await openChart(`/d/haem-chem/qc/${LOTS.glucoseL2.id}`)
      await drawnChart('Glucose level 2 control readings')
      expect(await readingCells('10 Nov 2026, 07:30')).toContain('Rejected')

      // A new period answers 503; when QC is ready, Back returns to the old period.
      state = 'PREPARING'
      await user.click(screen.getByRole('button', { name: '90 days' }))
      await screen.findByText(QC_PREPARING_TEXT, undefined, { timeout: 5_000 })
      verdicts = 'cleared'
      state = 'READY'
      const before = ljRequests(backend).length
      router.history.back()
      // The 30 days were cached from before the 503: they are read again, not shown as they were.
      await waitFor(() => expect(ljRequests(backend).length).toBeGreaterThan(before))
      await drawnChart('Glucose level 2 control readings')
      const row = await readingCells('10 Nov 2026, 07:30')
      expect(row).toContain('Warning')
      expect(row).not.toContain('Rejected')
    })

    /*
     * Codex S2.9a review, round 2: the rule must outlive the page. Answers
     * from before a 503 stay unusable after leaving the page and coming back
     * (within the cache's 30 s freshness, which would otherwise serve them).
     */
    it('leaving the page and coming back after a 503: the cached period is read again (round 2, 1)', async () => {
      let state: QcBackendState = 'READY'
      let verdicts: QcVerdicts = 'seeded'
      const backend = asUser('haemchem.head', {
        state: ({ path }) => (path === '/api/v1/qc/levey-jennings' ? state : 'READY'),
        verdicts: () => verdicts,
      })
      const { user, router } = await openChart(`/d/haem-chem/qc/${LOTS.glucoseL2.id}`)
      await drawnChart('Glucose level 2 control readings')
      expect(await readingCells('10 Nov 2026, 07:30')).toContain('Rejected')

      state = 'PREPARING'
      await user.click(screen.getByRole('button', { name: '90 days' }))
      await screen.findByText(QC_PREPARING_TEXT, undefined, { timeout: 5_000 })
      // Off to the runs list; QC is ready again, with new verdicts.
      await user.click(screen.getByRole('link', { name: 'Back to QC runs' }))
      await screen.findByRole('heading', { level: 1, name: 'Quality control' })
      verdicts = 'cleared'
      state = 'READY'
      const thirtyDays = () =>
        ljRequests(backend).filter((query) => query.from === '2026-10-20T04:00:00.000Z')
      const before = thirtyDays().length
      await router.navigate({
        to: '/d/$dept/qc/$lot',
        params: { dept: 'haem-chem', lot: LOTS.glucoseL2.id },
        search: {},
      })
      await waitFor(() => expect(thirtyDays().length).toBeGreaterThan(before))
      await drawnChart('Glucose level 2 control readings')
      const row = await readingCells('10 Nov 2026, 07:30')
      expect(row).toContain('Warning')
      expect(row).not.toContain('Rejected')
    })

    it('the runs list cached before a 503 elsewhere is read again before it is shown (round 2, 1)', async () => {
      let state: QcBackendState = 'READY'
      let verdicts: QcVerdicts = 'seeded'
      const backend = asUser('haemchem.head', {
        state: ({ path }) => (path === '/api/v1/qc/levey-jennings' ? state : 'READY'),
        verdicts: () => verdicts,
      })
      const { user } = await openChart('/d/haem-chem/qc', 'Quality control')
      const listed = await screen.findByRole(
        'rowheader',
        { name: (name) => asRead(name) === '10 Nov 2026, 07:30' },
        { timeout: 5_000 },
      )
      expect(listed.closest('tr')).toHaveTextContent('Rejected')
      const listRequests = () =>
        sentRequests(backend).filter(
          (request) => new URL(request.url).pathname === '/api/v1/qc/runs',
        )
      const before = listRequests().length

      // A chart answers 503; meanwhile the verdicts change; back to the list once ready.
      state = 'PREPARING'
      await user.click(
        within(listed.closest('tr')!).getByRole('link', { name: /^Level 2 chart: / }),
      )
      await screen.findByText(QC_PREPARING_TEXT, undefined, { timeout: 5_000 })
      verdicts = 'cleared'
      state = 'READY'
      await user.click(screen.getByRole('link', { name: 'Back to QC runs' }))
      await waitFor(() => expect(listRequests().length).toBeGreaterThan(before))
      const again = await screen.findByRole(
        'rowheader',
        { name: (name) => asRead(name) === '10 Nov 2026, 07:30' },
        { timeout: 5_000 },
      )
      await waitFor(() => expect(again.closest('tr')).toHaveTextContent('Warning'))
      expect(again.closest('tr')).not.toHaveTextContent('Rejected')
    })

    it('a lots re-read that fails after recovery shows the error, never the earlier lots; a retry recovers (round 2, 2)', async () => {
      let state: QcBackendState = 'READY'
      let verdicts: QcVerdicts = 'seeded'
      let lotsFail = false
      const backend = asUser('haemchem.head', {
        state: ({ path }) => (path === '/api/v1/qc/levey-jennings' ? state : 'READY'),
        verdicts: () => verdicts,
        answer: (request) =>
          lotsFail && new URL(request.url).pathname === '/api/v1/qc/lots'
            ? jsonResponse(500, problem(500, 'Internal Server Error'))
            : undefined,
      })
      const { user } = await openChart(`/d/haem-chem/qc/${LOTS.glucoseL2.id}`)
      await drawnChart('Glucose level 2 control readings')

      // The chart answers 503; it recovers, but the lots, read before the 503, fail when read again.
      state = 'PREPARING'
      await user.click(screen.getByRole('button', { name: '90 days' }))
      await screen.findByText(QC_PREPARING_TEXT, undefined, { timeout: 5_000 })
      verdicts = 'cleared'
      state = 'READY'
      lotsFail = true
      const lotsRequests = () =>
        sentRequests(backend).filter(
          (request) => new URL(request.url).pathname === '/api/v1/qc/lots',
        )
      const before = lotsRequests().length
      await user.click(screen.getByRole('button', { name: 'Check again now' }))
      await waitFor(() => expect(lotsRequests().length).toBeGreaterThan(before))
      expect(await screen.findByRole('alert', undefined, { timeout: 5_000 })).toHaveTextContent(
        'The chart could not be loaded.',
      )
      expect(screen.queryByRole('img')).not.toBeInTheDocument()
      expect(screen.queryByRole('table')).not.toBeInTheDocument()
      expect(screen.queryByRole('navigation', { name: 'Control level' })).not.toBeInTheDocument()

      lotsFail = false
      await user.click(screen.getByRole('button', { name: 'Try again' }))
      await drawnChart('Glucose level 2 control readings')
      expect(screen.getByRole('navigation', { name: 'Control level' })).toBeVisible()
      const row = await readingCells('10 Nov 2026, 07:30')
      expect(row).toContain('Warning')
    })
  })

  describe('kit limit chart of a limit control (HIV Ag/Ab ELISA, S3.13 U4b2)', () => {
    /** The drawn kit limit chart: its image once ECharts has rendered it. */
    async function drawnKitChart(title: string, limitLabel = 'Kit limit 0.900') {
      const image = await screen.findByRole(
        'img',
        { name: new RegExp(`^${title}, `) },
        { timeout: 10_000 },
      )
      await waitFor(() => expect(image.textContent).toContain(limitLabel), {
        timeout: 10_000,
      })
      return image
    }

    it('says when the readings start under a range that begins before them, and not otherwise (S3.6, pins S3.13 U4b2)', async () => {
      const notes = (chart: HTMLElement) =>
        within(chart.closest('figure')!)
          .queryAllByRole('listitem')
          .map((item) => asRead(item.textContent ?? ''))
      asUser('serology.head', { elisa: true })
      const { user } = await openChart(
        `/d/serology/qc/${ELISA_LOTS.antigenPositive.id}?range=year`,
        'HIV Ag/Ab ELISA antigen positive control',
      )
      // The year starts on 1 Jan; the kit's first plate was read on Monday 25 May 2026.
      const chart = await drawnKitChart('HIV Ag/Ab ELISA antigen positive control readings')
      expect(notes(chart)).toContain('Readings start 25 May 2026.')
      expect(
        within(chart.closest('figure')!).getByText(
          (_, element) =>
            element?.tagName === 'LI' &&
            asRead(element.textContent ?? '') === 'Readings start 25 May 2026.',
        ),
      ).toBeVisible()

      await user.click(screen.getByRole('button', { name: '90 days' }))
      const later = await drawnKitChart('HIV Ag/Ab ELISA antigen positive control readings')
      await waitFor(() =>
        expect(later).toHaveAccessibleName(
          spaced('HIV Ag/Ab ELISA antigen positive control readings, 21 Aug – 18 Nov 2026'),
        ),
      )
      expect(notes(later).join(' ')).not.toMatch(/Readings start/)
    })

    it('draws the antigen positive control against its kit limit over 90 days, with no mean, SD or z', async () => {
      const backend = asUser('serology.head', { elisa: true })
      await openChart(
        `/d/serology/qc/${ELISA_LOTS.antigenPositive.id}?range=90d`,
        'HIV Ag/Ab ELISA antigen positive control',
      )
      expect(document.title).toBe(
        'HIV Ag/Ab ELISA antigen positive control – Quality control – Serology – NPHRL Lab Data Platform',
      )
      expect(
        screen.getByText(
          spaced(
            "Control chart of lot HIVE-2611 against the kit's limit (valid above 0.900 OD). In use since 23 May 2026.",
          ),
        ),
      ).toBeVisible()

      const chart = await drawnKitChart('HIV Ag/Ab ELISA antigen positive control readings')
      expect(chart).toHaveAccessibleName(
        spaced('HIV Ag/Ab ELISA antigen positive control readings, 21 Aug – 18 Nov 2026'),
      )
      const text = chart.textContent ?? ''
      // One labelled limit line, its legend entry, and the marker of the 1 Sep failure.
      for (const label of [
        'Kit limit 0.900',
        'Kit limit (valid above 0.900 OD)',
        'Outside kit limit',
        'Control readings',
        'Optical density (OD)',
      ]) {
        expect(text).toContain(label)
      }
      expect(text).toMatch(/Kit limit(?! \d| \(valid)/)
      // No Westgard furniture.
      for (const absent of ['Mean', 'SD', 'Reject rule', 'Warning rule', 'z ']) {
        expect(text).not.toContain(absent)
      }
      expect(chart).toHaveAccessibleDescription(
        spaced(
          'HIV Ag/Ab ELISA antigen positive control: 64 control readings, 21 Aug 2026 to 18 Nov 2026. ' +
            'Valid above 0.900 OD (kit limit). ' +
            'Outside the kit limit: 0.840 OD on 1 Sep 2026. ' +
            'Every reading is in the Readings table below.',
        ),
      )
      // Only the lot's own chart data and whole lot, and the lots of the switch.
      expect(ljRequests(backend).map((query) => query.lot)).toEqual([ELISA_LOTS.antigenPositive.id])
    })

    it('lists the readings with the kit limit instead of the z-score, and the corrective action', async () => {
      asUser('serology.head', { elisa: true })
      await openChart(
        `/d/serology/qc/${ELISA_LOTS.antigenPositive.id}?range=90d`,
        'HIV Ag/Ab ELISA antigen positive control',
      )
      await drawnKitChart('HIV Ag/Ab ELISA antigen positive control readings')
      const headers = within(readingsTable())
        .getAllByRole('columnheader')
        .map((header) => header.textContent)
      expect(headers).toEqual([
        'Measured (Guyana time)',
        'Lot',
        'Optical density (OD)',
        'Kit limit',
        'Rules broken (this control)',
        'Run status',
        'Review',
        'Corrective action',
      ])
      const failed = await readingRow('1 Sep 2026, 10:00')
      const cells = within(failed)
        .getAllByRole('cell')
        .map((cell) => cell.textContent)
      // The rule starts its cell, so it starts with a capital (browser review).
      expect(cells.slice(0, 4)).toEqual(['HIVE-2611', '0.840', 'Outside', 'Outside kit limit'])
      expect(failed).toHaveTextContent(
        "Repeated the plate with a fresh antigen positive control; within the kit's limits (synthetic).",
      )
      expect(within(failed).getByText('Closed')).toBeVisible()
      // A run that failed on its negative controls: this control within, the run rejected.
      const other = await readingRow('5 Oct 2026, 10:00')
      expect(within(other).getAllByRole('cell')[2]).toHaveTextContent('Within')
      expect(other).toHaveTextContent('None here; another control of the run')
      expect(within(other).getByText('Open')).toBeVisible()
    })

    it('switches between the four controls by name and keeps the time range', async () => {
      asUser('serology.head', { elisa: true })
      const { user, router } = await openChart(
        `/d/serology/qc/${ELISA_LOTS.antigenPositive.id}?range=90d`,
        'HIV Ag/Ab ELISA antigen positive control',
      )
      const controls = await screen.findByRole(
        'navigation',
        { name: 'Control' },
        { timeout: 5_000 },
      )
      expect(
        within(controls)
          .getAllByRole('link')
          .map((link) => link.textContent),
      ).toEqual([
        'Negative control mean',
        'Highest negative control',
        'Antibody positive control',
        'Antigen positive control',
      ])
      expect(
        within(controls).getByRole('link', { name: 'Antigen positive control' }),
      ).toHaveAttribute('aria-current', 'page')
      await user.click(within(controls).getByRole('link', { name: 'Highest negative control' }))
      await waitFor(() =>
        expect(router.state.location.pathname).toBe(
          `/d/serology/qc/${ELISA_LOTS.highestNegative.id}`,
        ),
      )
      expect(router.state.location.search).toMatchObject({ range: '90d' })
      expect(
        await screen.findByRole(
          'heading',
          { level: 1, name: 'HIV Ag/Ab ELISA highest negative control' },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      const chart = await drawnKitChart(
        'HIV Ag/Ab ELISA highest negative control readings',
        'Kit limit 0.170',
      )
      expect(chart.textContent).toContain('Kit limit 0.170')
      expect(chart.textContent).toContain('Kit limit (valid below 0.170 OD)')
      expect(
        screen.getByText(
          spaced(
            "Control chart of lot HIVE-2611 against the kit's limit (valid below 0.170 OD). In use since 23 May 2026.",
          ),
        ),
      ).toBeVisible()
    })
  })

  describe('isolation', () => {
    it('gives another department’s lot "Page not found"', async () => {
      asUser('serology.head')
      renderRoute(`/d/serology/qc/${LOTS.glucoseL2.id}`)
      expect(
        await screen.findByRole(
          'heading',
          { level: 1, name: 'Page not found' },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      expect(screen.queryByText(/GLU-/)).not.toBeInTheDocument()
    })

    it('never shows a Haem/Chem lot under Serology, even to the Director who can read both', async () => {
      asUser('director')
      renderRoute(`/d/serology/qc/${LOTS.glucoseL2.id}`)
      expect(
        await screen.findByRole(
          'heading',
          { level: 1, name: 'Page not found' },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      expect(screen.queryByText(/GLU-/)).not.toBeInTheDocument()
    })

    it('has no chart for a kit control and no page for an address that is not a lot id', async () => {
      const backend = asUser('serology.head')
      renderRoute(`/d/serology/qc/${LOTS.denguePositive.id}`)
      expect(
        await screen.findByRole(
          'heading',
          { level: 1, name: 'Page not found' },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      resetSession()
      vi.unstubAllGlobals()
      const second = asUser('serology.head')
      renderRoute('/d/serology/qc/not-a-lot')
      expect(
        await screen.findByRole(
          'heading',
          { level: 1, name: 'Page not found' },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      expect(qcRequests(second)).toEqual([])
      void backend
    })

    it('gives a limit lot answered without its kit limit "Page not found", with no error and no chart (S3.13 U4b1a row 34; U4b2)', async () => {
      const elisaLotId = '00000000-0000-7000-a000-000000000099'
      // A limit lot's answer without its one line (kitLimit null, as limits is): never drawn as either chart.
      const limitChart = {
        department: 'serology',
        test: 'hiv_elisa',
        lot: {
          id: elisaLotId,
          department: 'serology',
          test: 'hiv_elisa',
          controlType: 'limit',
          controlName: 'Antigen positive control',
          expectedValue: null,
          level: 4,
          lotNo: 'HIVE-2611',
          targetMean: null,
          targetSd: null,
          limitSide: 'above',
          limitValue: 0.9,
          unit: 'OD',
          displayDecimals: 3,
          validFrom: '2026-05-23T04:00:00Z',
          validTo: null,
        },
        from: '2026-10-20T04:00:00Z',
        to: '2026-11-19T04:00:00Z',
        limits: null,
        kitLimit: null,
        points: [
          {
            readingId: '00000000-0000-7000-b000-000000000099',
            runId: '00000000-0000-7000-c000-000000000099',
            measuredAt: '2026-11-02T14:00:00Z',
            value: 0.84,
            zScore: null,
            violations: ['KIT_LIMIT'],
            runStatus: 'REJECTED',
            reviewState: 'OPEN',
            reopened: false,
            correctiveActions: [],
          },
        ],
        boundaries: [
          { kind: 'STARTED', at: '2026-05-23T04:00:00Z', otherLotId: null, otherLotNo: null },
        ],
      }
      const errors = vi.spyOn(console, 'error').mockImplementation(() => {})
      try {
        const backend = asUser('serology.head', {
          answer: (request) => {
            const url = new URL(request.url)
            return url.pathname === '/api/v1/qc/levey-jennings' &&
              url.searchParams.get('lot') === elisaLotId
              ? jsonResponse(200, limitChart)
              : undefined
          },
        })
        renderRoute(`/d/serology/qc/${elisaLotId}`)
        expect(
          await screen.findByRole(
            'heading',
            { level: 1, name: 'Page not found' },
            { timeout: 5_000 },
          ),
        ).toBeVisible()
        expect(screen.queryByRole('img')).not.toBeInTheDocument()
        expect(screen.queryByText(/HIVE-2611|Levey-Jennings/)).not.toBeInTheDocument()
        expect(screen.queryByRole('table')).not.toBeInTheDocument()
        // Only the lot's own chart data was asked for: no neighbours, whole lots or level switch.
        expect(qcRequests(backend).map((request) => new URL(request.url).pathname)).toEqual([
          '/api/v1/qc/levey-jennings',
        ])
        expect(errors).not.toHaveBeenCalled()
      } finally {
        errors.mockRestore()
      }
    })

    it('gives a department user another department’s address "Page not found" before any QC request', async () => {
      const backend = asUser('haemchem.entry')
      renderRoute(`/d/serology/qc/${LOTS.denguePositive.id}`)
      expect(
        await screen.findByRole(
          'heading',
          { level: 1, name: 'Page not found' },
          { timeout: 5_000 },
        ),
      ).toBeVisible()
      expect(qcRequests(backend)).toEqual([])
    })
  })
})
