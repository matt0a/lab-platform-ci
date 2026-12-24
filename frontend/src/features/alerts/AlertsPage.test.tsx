import { StrictMode, useState } from 'react'
import { act, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import type { Me } from '@/api/auth'
import { api } from '@/api/client'
import type { Notification } from '@/api/notifications'
import {
  creAlert,
  DIRECTOR_WITH_MICRO,
  LOTS,
  MICRO_HEAD,
  PAGE_SIZE,
  qcAlert,
  SEROLOGY_DEPT,
  stubAlertsBackend,
} from '@/test/alertsBackend'
import { jsonResponse, problem, resetSession, signIn } from '@/test/fakeApi'
import { encodeFakeCursor, OFFSET_PAGE_REFUSED } from '@/test/fakeCursor'
import { ME_FIXTURES, type SeededLogin } from '@/test/meFixtures'
import {
  expectAvailableStep,
  expectHeldLink,
  expectNoCurrentPage,
  expectUnavailableStep,
  liveTexts,
  pagerLine,
  watchPagerLine,
} from '@/test/pagerSteps'
import { renderRoute } from '@/test/renderRoute'
import { asRead } from '@/test/text'
import { chartSearchForRun } from '@/features/qc/qcSearch'
import { formatDateTime } from '@/lib/format'

import { ANNOUNCE_DELAY_MS, useAnnouncedStatus } from './useAnnouncedStatus'

/*
 * The alerts page and the header count (plan S3.4) on the real route tree:
 * the list states (loading, open, all, empty, error, a page past the end,
 * an update that failed), each row's department, test with its control
 * level, rule, run time, status and links, acknowledging (the row leaves
 * the Open tab, the header count drops, focus moves to the outcome; a
 * confirmed acknowledgement stays shown when the refresh after it fails;
 * failures say so and change nothing), and who sees alerts at all.
 */

const LOT = LOTS[0]!.id
const KIT_LOT = LOTS[2]!.id

function as(
  login: SeededLogin,
  alerts = [qcAlert(1), qcAlert(2)],
  intercept?: Parameters<typeof stubAlertsBackend>[0]['intercept'],
) {
  const backend = stubAlertsBackend({ me: ME_FIXTURES[login], alerts, intercept })
  signIn(`test-token-${login}`)
  return backend
}

/** As `as`, for a `/me` that is not one of the six seeded fixtures (`micro.head`, the Director with Microbiology). */
function asMe(me: Me, alerts: Notification[]) {
  const backend = stubAlertsBackend({ me, alerts })
  signIn(`test-token-${me.username}`)
  return backend
}

/** The department-lots requests made, by department code. */
const lotRequests = (backend: ReturnType<typeof stubAlertsBackend>) =>
  backend
    .requests('/api/v1/qc/lots')
    .map((request) => new URL(request.url).searchParams.get('department'))

/** A switch that makes the notification reads fail (500) while it is on. */
function failingReads() {
  const control = { on: false }
  const intercept = (request: Request) =>
    control.on &&
    request.method === 'GET' &&
    new URL(request.url).pathname.startsWith('/api/v1/notifications')
      ? jsonResponse(500, problem(500, 'Internal Server Error'))
      : undefined
  return { control, intercept }
}

const alertsLink = () => screen.getByRole('link', { name: /^Alerts/ })
const shownCount = () => alertsLink().textContent?.trim()
const table = () => screen.getByRole('table', { name: /newest first\.$/ })
const rows = () => within(table()).getAllByRole('row').slice(1)
const cellsOf = (row: HTMLElement) =>
  within(row)
    .getAllByRole('cell')
    .map((cell) => asRead(cell.textContent ?? ''))
const staleNotice = () => document.querySelector('[data-slot="alerts-stale"]')
/**
 * The live regions (role status or alert, or aria-live other than off) whose words include
 * `text`: where assistive technology would announce it from, outside anything aria-hidden.
 */
const announcedIn = (text: string) =>
  [...document.querySelectorAll('[role="status"], [role="alert"], [aria-live]')]
    .filter((region) => region.getAttribute('aria-live') !== 'off')
    .filter((region) => !region.closest('[aria-hidden="true"]'))
    .filter((region) => asRead(region.textContent ?? '').includes(text))
/** The wait for a tab's list, on screen and announced (S3.6 review). */
const LOADING_OPEN = 'Loading your open alerts…'
const LOADING_ALL = 'Loading all your alerts…'
/** The page's one live region for the list's state. */
const listStatus = () => document.querySelector('[data-slot="list-status"]')
/** The visible loading line where no rows are shown (hidden from assistive technology). */
const loadingLine = () => document.querySelector('[data-slot="alerts-loading"]')

/**
 * Every text the list's live region holds, in order, from before the page mounts: the first is
 * its text when it was inserted (read when the DOM change is reported, before the page's own
 * deferred update runs), then each change. Repeats are left out.
 */
function watchListStatus() {
  const seen: string[] = []
  let region: Element | null = null
  const note = (text: string) => {
    if (seen.at(-1) !== text) seen.push(text)
  }
  const observer = new MutationObserver((records) => {
    for (const record of records) {
      for (const node of record.addedNodes) {
        if (region || !(node instanceof Element)) continue
        region = node.matches('[data-slot="list-status"]')
          ? node
          : node.querySelector('[data-slot="list-status"]')
        if (region) seen.push(asRead(region.textContent ?? ''))
      }
      if (region && region.contains(record.target)) note(asRead(region.textContent ?? ''))
    }
  })
  observer.observe(document.body, { childList: true, subtree: true, characterData: true })
  return { seen, stop: () => observer.disconnect() }
}

async function shown() {
  return screen.findByRole('table', { name: /newest first\.$/ })
}

describe('alerts page (S3.4)', () => {
  beforeAll(async () => {
    await import('./AlertsPage')
  }, 60_000)
  beforeEach(() => resetSession())
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('shows the open count in the header and the open alerts, newest first, with time, department, test and level, rule, run time and status', async () => {
    const kit = qcAlert(1, {
      department: SEROLOGY_DEPT,
      ruleCode: 'KIT_CONTROL_MISMATCH',
      subject: {
        type: 'QC_RUN',
        runId: 'x',
        lotId: KIT_LOT,
        runAt: '2026-11-18T13:00:00Z',
        test: { code: 'dengue_ns1', name: 'Dengue NS1' },
      },
    })
    as('director', [kit, qcAlert(2)])
    renderRoute('/alerts')

    expect(await screen.findByRole('heading', { level: 1, name: 'Alerts' })).toBeVisible()
    expect(screen.getByText(/^Rejected QC runs in your departments\./)).toBeVisible()
    await shown()
    await waitFor(() => expect(shownCount()).toBe('Alerts (2)'))
    expect(alertsLink()).toHaveAccessibleName('Alerts, 2 open')
    expect(alertsLink()).toHaveAttribute('aria-current', 'page')
    expect(alertsLink()).toHaveAttribute('href', '/alerts')

    expect(screen.getByRole('tab', { name: 'Open' })).toHaveAttribute('aria-selected', 'true')
    expect(screen.getByText('Showing 1 to 2 of 2 open alerts, newest first.')).toBeVisible()
    expect(screen.getByText(/^Updated \d{2}:\d{2}$/)).toBeVisible()
    // The caption is for screen readers; the row count says the same to the eye.
    expect(table().querySelector('caption')).toHaveClass('sr-only')
    const headers = within(table())
      .getAllByRole('columnheader')
      .map((header) => header.textContent)
    expect(headers).toEqual([
      'Raised (Guyana time)',
      'Department',
      'Test',
      'Rule',
      'QC run (Guyana time)',
      'Status',
      'Actions',
    ])
    expect(
      within(table()).getByRole('columnheader', { name: 'Raised (Guyana time)' }),
    ).toHaveAttribute('aria-sort', 'descending')

    const newestAlert = qcAlert(2)
    // The control level comes from the department's lots, once they have loaded.
    await waitFor(() => expect(cellsOf(rows()[0]!)[1]).toBe('Glucose (level 1)'))
    const [newest, oldest] = rows()
    expect(within(newest!).getByRole('rowheader')).toHaveTextContent(
      asRead(formatDateTime(newestAlert.createdAt)),
    )
    expect(cellsOf(newest!).slice(0, 5)).toEqual([
      'Haematology/Chemistry',
      'Glucose (level 1)',
      '1-3s',
      asRead(formatDateTime(newestAlert.subject.runAt!)),
      'Open',
    ])
    expect(within(newest!).getByText('Open')).toHaveAttribute('data-variant', 'error')
    // A kit control: named as the hub names it, the rule in words, and its test's rejected
    // QC runs (a kit control has no chart).
    expect(cellsOf(oldest!).slice(0, 4)).toEqual([
      'Serology',
      'Dengue NS1 (positive control)',
      'Kit control mismatch',
      asRead(formatDateTime('2026-11-18T13:00:00Z')),
    ])
    const runs = within(oldest!).getByRole('link', { name: /^View QC runs: / })
    expect(runs).toHaveAccessibleName('View QC runs: rejected Dengue NS1 runs in Serology')
    expect(runs).toHaveAttribute('href', '/d/serology/qc?test=dengue_ns1&status=rejected')
    // A department name may break after its slash rather than widen the table.
    expect(within(newest!).getAllByRole('cell')[0]!.querySelector('wbr')).not.toBeNull()

    // The rules on the page, in plain words.
    const meanings = screen.getByRole('region', { name: 'What the rules mean' })
    expect(
      within(meanings)
        .getAllByRole('term')
        .map((term) => term.textContent),
    ).toEqual(['1-3s', 'Kit control mismatch'])
    expect(meanings).toHaveTextContent('1-3sOne reading more than 3 SD from the mean.')
  })

  it("links a numeric control's alert to its Levey-Jennings chart over a period that contains the run", async () => {
    // A run 3 days ago, inside the default 30 days; one 100 days ago (level 2), outside them.
    const recent = qcAlert(2, { runAt: new Date(Date.now() - 3 * 86_400_000).toISOString() })
    const oldRunAt = new Date(Date.now() - 100 * 86_400_000).toISOString()
    const old = qcAlert(1, { runAt: oldRunAt, lotId: LOTS[1]!.id })
    as('haemchem.head', [old, recent])
    const { router } = renderRoute('/alerts')
    await shown()

    const recentLink = await within(rows()[0]!).findByRole('link', { name: /^View chart: / })
    expect(recentLink).toHaveTextContent('View chart')
    expect(recentLink).toHaveAccessibleName(
      `View chart: Levey-Jennings chart for the Glucose QC run of ${formatDateTime(recent.subject.runAt!)}`,
    )
    // Inside the default 30 days: no range in the address.
    expect(recentLink).toHaveAttribute('href', `/d/haem-chem/qc/${LOT}`)
    // Outside them: the 30 days around the run (chartSearchForRun, tested in qcSearch.test.ts).
    const around = chartSearchForRun(oldRunAt, new Date())
    expect(around.range).toBe('custom')
    const second = rows()[1]!
    expect(cellsOf(second)[1]).toBe('Glucose (level 2)')
    expect(within(second).getByRole('link', { name: /^View chart: / })).toHaveAttribute(
      'href',
      `/d/haem-chem/qc/${LOTS[1]!.id}?range=custom&from=${around.from}&to=${around.to}`,
    )
    expect(around.from! < oldRunAt.slice(0, 10) && oldRunAt.slice(0, 10) < around.to!).toBe(true)
    // Link and button on one line, in that order.
    const actions = within(rows()[0]!).getAllByRole('cell')[5]!
    expect(actions.firstElementChild).toHaveClass('whitespace-nowrap')
    expect(
      Array.from(actions.querySelectorAll('a, button')).map((control) => control.textContent),
    ).toEqual(['View chart', 'Acknowledge'])

    // The chart is told it was opened from the Open tab (its back link returns there, S3.6),
    // in the history state: the address stays the chart's own.
    await userEvent.setup().click(recentLink)
    await waitFor(() => expect(router.state.location.pathname).toBe(`/d/haem-chem/qc/${LOT}`))
    expect(router.state.location.state).toMatchObject({ chartBack: 'alerts' })
    expect(router.state.location.searchStr).toBe('')
  })

  it("names a limit control's KIT_LIMIT alert by the control and links it to its kit limit chart (S3.13 U4b2)", async () => {
    // The HIV Ag/Ab ELISA's antigen positive control, as GET /qc/lots answers it (U4a5).
    const limitLot = {
      ...LOTS[2]!,
      id: '00000000-0000-7000-a000-000000000014',
      test: 'hiv_elisa',
      controlType: 'limit' as const,
      controlName: 'Antigen positive control',
      expectedValue: null,
      level: 4,
      lotNo: 'HIVE-2611',
      limitSide: 'above' as const,
      limitValue: 0.9,
      unit: 'OD',
      displayDecimals: 3,
    }
    const runAt = new Date(Date.now() - 3 * 86_400_000).toISOString()
    const alert = qcAlert(1, {
      department: SEROLOGY_DEPT,
      ruleCode: 'KIT_LIMIT',
      message: 'HIV Ag/Ab ELISA QC run rejected by rule KIT_LIMIT',
      subject: {
        type: 'QC_RUN',
        runId: '00000000-0000-7000-c000-000000000901',
        lotId: limitLot.id,
        runAt,
        test: { code: 'hiv_elisa', name: 'HIV Ag/Ab ELISA' },
      },
    })
    as('serology.head', [alert], (request) => {
      const url = new URL(request.url)
      return url.pathname === '/api/v1/qc/lots' && url.searchParams.get('department') === 'serology'
        ? jsonResponse(200, [limitLot])
        : undefined
    })
    renderRoute('/alerts')
    await shown()

    const row = rows()[0]!
    expect(cellsOf(row)[1]).toBe('HIV Ag/Ab ELISA (antigen positive control)')
    expect(within(row).getByText('Outside kit limit')).toBeVisible()
    const link = await within(row).findByRole('link', { name: /^View chart: / })
    expect(link).toHaveAccessibleName(
      `View chart: control chart for the HIV Ag/Ab ELISA QC run of ${formatDateTime(runAt)}`,
    )
    expect(link).toHaveAttribute('href', `/d/serology/qc/${limitLot.id}`)
    // The rule explained under the table, in plain words.
    expect(
      screen.getByText(
        "A control's optical density was outside the kit's limit, so the run is not valid.",
      ),
    ).toBeVisible()
  })

  it("links a result's alert to the result's detail page", async () => {
    const resultId = '00000000-0000-7000-d000-000000000009'
    as('haemchem.head', [
      qcAlert(1, {
        ruleCode: 'CRITICAL',
        message: 'Potassium result outside the critical range',
        subject: { type: 'RESULT', resultId, test: { code: 'potassium', name: 'Potassium' } },
      }),
    ])
    renderRoute('/alerts')
    await shown()
    const [row] = rows()
    // No QC run: a dash, read as "None".
    expect(cellsOf(row!).slice(1, 4)).toEqual(['Potassium', 'CRITICAL', '–None'])
    // A result alert is named by its finding and when it was raised (S3b.11 UI review).
    expect(
      within(row!).getByRole('link', {
        name: `View result: Potassium result with CRITICAL raised ${formatDateTime(qcAlert(1).createdAt)}`,
      }),
    ).toHaveAttribute('href', `/d/haem-chem/results/${resultId}`)
  })

  it('the header count follows the list at once when the list knows more than the cached count, asking for it again once', async () => {
    // The count is read while the user is elsewhere (0: the alert is not there yet); then /alerts.
    let firstCount = true
    const backend = as('director', [qcAlert(1)], (request) => {
      if (new URL(request.url).pathname !== '/api/v1/notifications/summary' || !firstCount)
        return undefined
      firstCount = false
      return jsonResponse(200, { open: 0 })
    })
    const { router } = renderRoute('/departments')
    await screen.findByRole('heading', { level: 1, name: 'Departments' })
    await waitFor(() => expect(shownCount()).toBe('Alerts (0)'))
    expect(backend.requests('/api/v1/notifications/summary')).toHaveLength(1)

    await router.navigate({ to: '/alerts' })
    await shown()
    expect(rows()).toHaveLength(1)
    // Not after the 60 s poll: as soon as the list has answered.
    await waitFor(() => expect(shownCount()).toBe('Alerts (1)'))
    expect(backend.requests('/api/v1/notifications/summary')).toHaveLength(2)
    // Agreeing now, nothing is asked again.
    await new Promise((resolve) => setTimeout(resolve, 300))
    expect(backend.requests('/api/v1/notifications/summary')).toHaveLength(2)
    expect(backend.requests('/api/v1/notifications')).toHaveLength(1)
  })

  it('a list that agrees with the count asks for nothing more', async () => {
    const backend = as('director', [qcAlert(1), qcAlert(2)])
    renderRoute('/alerts')
    await shown()
    await waitFor(() => expect(shownCount()).toBe('Alerts (2)'))
    await new Promise((resolve) => setTimeout(resolve, 300))
    expect(backend.requests('/api/v1/notifications/summary')).toHaveLength(1)
    expect(backend.requests('/api/v1/notifications')).toHaveLength(1)
  })

  /**
   * A backend whose first list and count answers come from `before`; later answers from the
   * store (`alerts`). The second list request waits for `release`.
   */
  function returningVisit(before: Notification[], alerts: Notification[]) {
    let lists = 0
    let counts = 0
    let release: () => void = () => {}
    const held = new Promise<void>((resolve) => {
      release = resolve
    })
    const backend = as('director', alerts, async (request) => {
      const url = new URL(request.url)
      if (url.pathname === '/api/v1/notifications/summary' && counts++ === 0) {
        return jsonResponse(200, { open: before.length })
      }
      if (url.pathname !== '/api/v1/notifications') return undefined
      lists += 1
      if (lists === 1) {
        return jsonResponse(200, {
          items: before,
          size: PAGE_SIZE,
          totalItems: before.length,
          nextCursor: null,
          previousCursor: null,
        })
      }
      if (lists === 2) await held
      return undefined
    })
    return { backend, release }
  }

  it('returning within the stale time asks for the list again: the new row appears, the cached list stays meanwhile, and the count follows (S3b.11)', async () => {
    const { backend, release } = returningVisit([], [qcAlert(1)])
    const { router } = renderRoute('/alerts')
    expect(await screen.findByRole('heading', { level: 2, name: 'No open alerts.' })).toBeVisible()
    await waitFor(() => expect(shownCount()).toBe('Alerts (0)'))
    expect(backend.requests('/api/v1/notifications')).toHaveLength(1)

    // Elsewhere, then back a moment later (well within the 30 s stale time).
    await router.navigate({ to: '/departments' })
    await screen.findByRole('heading', { level: 1, name: 'Departments' })
    await router.navigate({ to: '/alerts' })
    // Asked again at once; while it runs, the list from before stays (no loading line).
    await waitFor(() => expect(backend.requests('/api/v1/notifications')).toHaveLength(2))
    expect(screen.getByRole('heading', { level: 2, name: 'No open alerts.' })).toBeVisible()
    expect(screen.queryByText(/^Loading /)).not.toBeInTheDocument()
    expect(announcedIn('Loading')).toHaveLength(0)

    release()
    await shown()
    expect(rows()).toHaveLength(1)
    expect(rows()[0]).toHaveAttribute('data-alert-id', qcAlert(1).id)
    await waitFor(() => expect(shownCount()).toBe('Alerts (1)'))
    expect(backend.requests('/api/v1/notifications')).toHaveLength(2)
    expect(backend.requests('/api/v1/notifications/summary')).toHaveLength(2)
  })

  it('returning to a list with rows keeps them on screen until the new answer (no empty state, no loading line)', async () => {
    const { backend, release } = returningVisit([qcAlert(1)], [qcAlert(1), qcAlert(2)])
    const { router } = renderRoute('/alerts')
    await shown()
    expect(rows()).toHaveLength(1)
    await router.navigate({ to: '/departments' })
    await screen.findByRole('heading', { level: 1, name: 'Departments' })
    await router.navigate({ to: '/alerts' })
    await waitFor(() => expect(backend.requests('/api/v1/notifications')).toHaveLength(2))
    expect(rows()).toHaveLength(1)
    expect(screen.queryByText(/^Loading /)).not.toBeInTheDocument()
    expect(announcedIn('Loading')).toHaveLength(0)
    expect(screen.queryByRole('heading', { level: 2, name: 'No open alerts.' })).toBeNull()

    release()
    await waitFor(() => expect(rows()).toHaveLength(2))
    await waitFor(() => expect(shownCount()).toBe('Alerts (2)'))
  })

  it('acknowledging removes the alert from the Open tab, lowers the header count to (0) and moves focus to the outcome', async () => {
    const backend = as('haemchem.head')
    renderRoute('/alerts')
    await shown()
    await waitFor(() => expect(shownCount()).toBe('Alerts (2)'))
    const user = userEvent.setup()

    const newest = qcAlert(2)
    const button = within(rows()[0]!).getByRole('button', { name: /^Acknowledge: / })
    expect(button).toHaveAccessibleName(
      `Acknowledge: Glucose QC run of ${formatDateTime(newest.subject.runAt!)}, rule 1-3s`,
    )
    await user.click(button)

    const notice = await screen.findByText(
      asRead(
        `Alert acknowledged: Glucose QC run of ${formatDateTime(newest.subject.runAt!)}, rule 1-3s.`,
      ),
    )
    expect(notice.closest('[data-slot="acknowledge-outcome"]')).toHaveFocus()
    expect(backend.requests(`/api/v1/notifications/${newest.id}/acknowledge`, 'POST')).toHaveLength(
      1,
    )
    await waitFor(() => expect(rows()).toHaveLength(1))
    expect(rows()[0]).toHaveAttribute('data-alert-id', qcAlert(1).id)
    expect(screen.getByText('Showing 1 to 1 of 1 open alert, newest first.')).toBeVisible()
    await waitFor(() => expect(shownCount()).toBe('Alerts (1)'))
    expect(staleNotice()).toBeNull()

    // The last one: the empty Open tab, and a count of zero in the header.
    await user.click(within(rows()[0]!).getByRole('button', { name: /^Acknowledge: / }))
    expect(await screen.findByRole('heading', { level: 2, name: 'No open alerts.' })).toBeVisible()
    await waitFor(() => expect(shownCount()).toBe('Alerts (0)'))
    expect(alertsLink()).toHaveAccessibleName('Alerts, none open')
  })

  it('while an acknowledgement runs: the pressed button keeps its name (label in name), every button is disabled, and a hidden status says which alert (M1.3)', async () => {
    let release: () => void = () => {}
    const held = new Promise<void>((resolve) => {
      release = resolve
    })
    as('haemchem.head', [qcAlert(1), qcAlert(2)], async (request) => {
      if (request.method === 'POST') await held
      return undefined
    })
    renderRoute('/alerts')
    await shown()
    await waitFor(() => expect(shownCount()).toBe('Alerts (2)'))
    const acknowledgeStatus = () => document.querySelector('[data-slot="acknowledge-status"]')
    const name = `Glucose QC run of ${formatDateTime(qcAlert(2).subject.runAt!)}, rule 1-3s`
    const pressed = within(rows()[0]!).getByRole('button', { name: `Acknowledge: ${name}` })
    await userEvent.setup().click(pressed)

    // While it runs: every Acknowledge button disabled, the pressed one still named after its
    // visible word (WCAG 2.5.3), and no button named after the running state.
    const buttons = () => screen.getAllByRole('button', { name: /^Acknowledge: / })
    await waitFor(() => expect(buttons().every((each) => each.hasAttribute('disabled'))).toBe(true))
    expect(buttons()).toHaveLength(2)
    expect(pressed).toHaveAccessibleName(`Acknowledge: ${name}`)
    expect(pressed).toHaveTextContent(/^Acknowledge$/)
    expect(screen.queryAllByRole('button', { name: /^Acknowledging/ })).toEqual([])
    // Which alert is being acknowledged is said by one hidden polite status, and only there.
    const status = acknowledgeStatus()
    expect(status).toHaveAttribute('role', 'status')
    expect(status).toHaveClass('sr-only')
    expect(asRead(status?.textContent ?? '')).toBe(asRead(`Acknowledging: ${name}…`))
    expect(announcedIn('Acknowledging:')).toEqual([status])

    release()
    // Once it settles: the status is empty and the outcome is said as before, with focus on it.
    const notice = await screen.findByText(asRead(`Alert acknowledged: ${name}.`))
    expect(notice.closest('[data-slot="acknowledge-outcome"]')).toHaveFocus()
    expect(acknowledgeStatus()).toBe(status)
    expect(status).toHaveTextContent(/^$/)
    expect(announcedIn('Acknowledging')).toHaveLength(0)
  })

  it('a confirmed acknowledgement stays shown when the refresh after it fails, which the page says, and Try again recovers', async () => {
    const reads = failingReads()
    const backend = as('haemchem.head', [qcAlert(1), qcAlert(2)], (request) => {
      const answer = reads.intercept(request)
      // The acknowledgement goes through; from then on the reads fail.
      if (request.method === 'POST') reads.control.on = true
      return answer
    })
    renderRoute('/alerts')
    await shown()
    await waitFor(() => expect(shownCount()).toBe('Alerts (2)'))
    const user = userEvent.setup()

    const newest = qcAlert(2)
    await user.click(within(rows()[0]!).getByRole('button', { name: /^Acknowledge: / }))
    expect(await screen.findByText(/^Alert acknowledged: /)).toBeVisible()
    expect(backend.store.find((alert) => alert.id === newest.id)!.state).toBe('ACKNOWLEDGED')

    // The row reads Acknowledged, with no button, though the list could not be read again.
    const row = table().querySelector(`tr[data-alert-id="${newest.id}"]`) as HTMLElement
    expect(within(row).getByText('Acknowledged')).toHaveAttribute('data-slot', 'badge')
    expect(within(row).queryByRole('button')).not.toBeInTheDocument()
    expect(within(rows()[1]!).getByRole('button', { name: /^Acknowledge: / })).toBeEnabled()
    // The page and the header say the figures are not current; nothing claims the list was updated.
    await waitFor(() => expect(staleNotice()).not.toBeNull())
    expect(staleNotice()).toHaveTextContent(
      /^The alerts could not be updated\.The list below is from \d{2}:\d{2} and may be out of date\. Something went wrong on the server\./,
    )
    await waitFor(() => expect(shownCount()).toBe('Alerts (count not loaded)'))
    expect(alertsLink()).toHaveAccessibleName('Alerts, open count could not be loaded')

    // Try again, now that the server answers: current rows, and focus on the row count.
    reads.control.on = false
    await user.click(
      within(staleNotice() as HTMLElement).getByRole('button', { name: 'Try again' }),
    )
    await waitFor(() => expect(staleNotice()).toBeNull())
    expect(rows()).toHaveLength(1)
    await waitFor(() =>
      expect(screen.getByText('Showing 1 to 1 of 1 open alert, newest first.')).toHaveFocus(),
    )
  })

  it('the All tab keeps acknowledged alerts, labelled with the time they were acknowledged, in the URL', async () => {
    const acknowledged = qcAlert(1, {
      state: 'ACKNOWLEDGED',
      acknowledgedAt: '2026-11-18T15:30:00Z',
    })
    as('director', [acknowledged, qcAlert(2)])
    const { router } = renderRoute('/alerts')
    await shown()
    expect(rows()).toHaveLength(1)

    const user = userEvent.setup()
    await user.click(screen.getByRole('tab', { name: 'All' }))
    await waitFor(() => expect(router.state.location.search).toEqual({ state: 'all' }))
    await waitFor(() => expect(rows()).toHaveLength(2))
    expect(screen.getByRole('tab', { name: 'All' })).toHaveAttribute('aria-selected', 'true')
    expect(screen.getByText('Showing 1 to 2 of 2 alerts, newest first.')).toBeVisible()
    const old = rows()[1]!
    expect(within(old).getByText('Acknowledged')).toHaveAttribute('data-slot', 'badge')
    expect(cellsOf(old)[4]).toBe(asRead(`Acknowledged${formatDateTime('2026-11-18T15:30:00Z')}`))
    expect(within(old).queryByRole('button')).not.toBeInTheDocument()
    // Still a link to the chart.
    expect(await within(old).findByRole('link', { name: /^View chart: / })).toBeVisible()

    // An acknowledged alert in All: the button gives way to the badge.
    await user.click(within(rows()[0]!).getByRole('button', { name: /^Acknowledge: / }))
    await waitFor(() =>
      expect(within(rows()[0]!).getByText('Acknowledged')).toHaveAttribute('data-slot', 'badge'),
    )
    expect(rows()).toHaveLength(2)

    // From the All tab, the chart's back link returns to the All tab (S3.6).
    await user.click(within(rows()[1]!).getByRole('link', { name: /^View chart: / }))
    await waitFor(() => expect(router.state.location.pathname).toMatch(/^\/d\/haem-chem\/qc\//))
    expect(router.state.location.state).toMatchObject({ chartBack: 'all-alerts' })
  })

  it('moving from an empty Open tab to All never shows a range that ends before it starts (S3.6)', async () => {
    const acknowledged = qcAlert(1, {
      state: 'ACKNOWLEDGED',
      acknowledgedAt: '2026-11-18T15:30:00Z',
    })
    let holdAll = false
    let releaseAll: () => void = () => {}
    const allHeld = new Promise<void>((resolve) => {
      releaseAll = resolve
    })
    as('director', [acknowledged], async (request) => {
      const url = new URL(request.url)
      if (url.pathname === '/api/v1/notifications' && url.searchParams.get('state') === 'all') {
        if (holdAll) await allHeld
      }
      return undefined
    })
    renderRoute('/alerts')
    expect(await screen.findByRole('heading', { level: 2, name: 'No open alerts.' })).toBeVisible()

    holdAll = true
    const user = userEvent.setup()
    await user.click(screen.getByRole('tab', { name: 'All' }))
    // While All is on its way, Open's empty answer is the one in hand: no count line from it,
    // and the wait reads as it does when Open had rows (S3.6 review).
    await waitFor(() => expect(loadingLine()).toHaveTextContent(LOADING_ALL))
    expect(loadingLine()).toBeVisible()
    expect(screen.queryByText(/^Showing /)).toBeNull()
    expect(screen.queryByRole('heading', { level: 2, name: 'No open alerts.' })).toBeNull()

    releaseAll()
    expect(await screen.findByText('Showing 1 to 1 of 1 alert, newest first.')).toBeVisible()
    expect(rows()).toHaveLength(1)
    expect(loadingLine()).toBeNull()
    expect(screen.queryByText(LOADING_ALL)).toBeNull()
  })

  /** A backend whose list for `held` waits for `release` once `hold.on` is set. */
  function heldTab(alerts: Notification[], held: 'open' | 'all') {
    const hold = { on: false }
    let release: () => void = () => {}
    const waiting = new Promise<void>((resolve) => {
      release = resolve
    })
    as('director', alerts, async (request) => {
      const url = new URL(request.url)
      if (
        hold.on &&
        url.pathname === '/api/v1/notifications' &&
        url.searchParams.get('state') === held
      ) {
        await waiting
      }
      return undefined
    })
    return { hold, release: () => release() }
  }

  /** Every text on the page that could claim to describe the list: the row count, the table's name, the "Updated" time. */
  const claims = () => ({
    summary: asRead(document.querySelector('[data-slot="alerts-summary"]')?.textContent ?? ''),
    caption: asRead(document.querySelector('table caption')?.textContent ?? ''),
    updated: document.querySelector('[data-slot="alerts-updated"]'),
  })

  it('from All to Open while Open loads: All’s rows stay, but no count or caption claims they are the open alerts (S3.6 review)', async () => {
    const acknowledged = qcAlert(1, {
      state: 'ACKNOWLEDGED',
      acknowledgedAt: '2026-11-18T15:30:00Z',
    })
    const { hold, release } = heldTab([acknowledged], 'open')
    renderRoute('/alerts?state=all')
    await shown()
    expect(screen.getByText('Showing 1 to 1 of 1 alert, newest first.')).toBeVisible()

    hold.on = true
    await userEvent.setup().click(screen.getByRole('tab', { name: 'Open' }))
    await waitFor(() => expect(claims().summary).toBe('Loading your open alerts…'))
    // The rows on screen are All's, and the table says so; nothing counts them as open alerts.
    expect(rows()).toHaveLength(1)
    expect(claims().caption).toBe('All your alerts, open and acknowledged, newest first.')
    expect(screen.queryByText(/\d+ open alerts?\b/)).toBeNull()
    expect(screen.queryByText(/^Showing /)).toBeNull()
    expect(claims().updated).toBeNull()

    release()
    expect(await screen.findByRole('heading', { level: 2, name: 'No open alerts.' })).toBeVisible()
  })

  it('from Open to All while All loads: Open’s rows stay, labelled as the open alerts, with no count (S3.6 review)', async () => {
    const acknowledged = qcAlert(1, {
      state: 'ACKNOWLEDGED',
      acknowledgedAt: '2026-11-18T15:30:00Z',
    })
    const { hold, release } = heldTab([acknowledged, qcAlert(2)], 'all')
    renderRoute('/alerts')
    await shown()
    expect(screen.getByText('Showing 1 to 1 of 1 open alert, newest first.')).toBeVisible()

    hold.on = true
    await userEvent.setup().click(screen.getByRole('tab', { name: 'All' }))
    await waitFor(() => expect(claims().summary).toBe('Loading all your alerts…'))
    expect(rows()).toHaveLength(1)
    expect(claims().caption).toBe('Your open alerts, newest first.')
    expect(screen.queryByText(/^Showing /)).toBeNull()
    expect(claims().updated).toBeNull()

    release()
    await waitFor(() => expect(claims().summary).toBe('Showing 1 to 2 of 2 alerts, newest first.'))
    expect(claims().caption).toBe('All your alerts, open and acknowledged, newest first.')
    expect(rows()).toHaveLength(2)
    expect(claims().updated).not.toBeNull()
  })

  it('from an empty All to Open while Open loads: the same wording as when All had rows, announced once (S3.6 review)', async () => {
    const { hold, release } = heldTab([], 'open')
    renderRoute('/alerts?state=all')
    expect(await screen.findByRole('heading', { level: 2, name: 'No alerts yet.' })).toBeVisible()
    // The live region is on the page before the wait starts, so its words are announced.
    const region = listStatus()
    expect(region).toHaveAttribute('role', 'status')
    expect(region).toHaveTextContent(/^$/)

    hold.on = true
    await userEvent.setup().click(screen.getByRole('tab', { name: 'Open' }))
    await waitFor(() => expect(loadingLine()).toHaveTextContent(LOADING_OPEN))
    expect(screen.queryByText('Loading alerts…')).toBeNull()
    // Announced by that same region only; the line on screen is not read a second time.
    expect(listStatus()).toBe(region)
    // The words follow the region's first render (useAnnouncedStatus), so wait for them.
    await waitFor(() => expect(announcedIn(LOADING_OPEN)).toEqual([region]))
    expect(loadingLine()).toHaveAttribute('aria-hidden', 'true')

    release()
    expect(await screen.findByRole('heading', { level: 2, name: 'No open alerts.' })).toBeVisible()
    expect(region).toHaveTextContent(/^$/)
    expect(announcedIn('Loading')).toHaveLength(0)
  })

  it('announces the wait for a tab once while the other tab’s rows stay, and not the count that follows (S3.6 review)', async () => {
    const acknowledged = qcAlert(1, {
      state: 'ACKNOWLEDGED',
      acknowledgedAt: '2026-11-18T15:30:00Z',
    })
    const { hold, release } = heldTab([acknowledged, qcAlert(2)], 'all')
    renderRoute('/alerts')
    await shown()
    const region = listStatus()
    expect(region).toHaveAttribute('role', 'status')
    expect(region).toHaveTextContent(/^$/)
    expect(announcedIn('Showing')).toHaveLength(0)

    hold.on = true
    await userEvent.setup().click(screen.getByRole('tab', { name: 'All' }))
    await waitFor(() => expect(claims().summary).toBe(LOADING_ALL))
    // The same region and words as when the tab before had no rows; the count line is not live,
    // and its loading words are hidden from assistive technology so they are not read twice.
    expect(listStatus()).toBe(region)
    await waitFor(() => expect(announcedIn(LOADING_ALL)).toEqual([region]))
    const summary = document.querySelector('[data-slot="alerts-summary"]')!
    expect(summary).not.toHaveAttribute('role')
    expect(summary).not.toHaveAttribute('aria-live')
    expect(within(summary as HTMLElement).getByText(LOADING_ALL)).toHaveAttribute(
      'aria-hidden',
      'true',
    )
    // The list keeps saying it is busy.
    expect(document.querySelector('[aria-busy="true"]')).toContainElement(table())

    release()
    await waitFor(() => expect(claims().summary).toBe('Showing 1 to 2 of 2 alerts, newest first.'))
    // The region empties (nothing to announce) and the count line that replaces the wait is not
    // announced: no live region carries it.
    expect(region).toHaveTextContent(/^$/)
    expect(announcedIn('Loading')).toHaveLength(0)
    expect(announcedIn('Showing')).toHaveLength(0)
    expect(document.querySelector('[aria-busy="true"]')).toBeNull()
  })

  it('a failed acknowledgement says so, keeps the alert open and keeps the count', async () => {
    const backend = as('haemchem.head', [qcAlert(1)], (request) =>
      request.method === 'POST'
        ? jsonResponse(500, problem(500, 'Internal Server Error'))
        : undefined,
    )
    renderRoute('/alerts')
    await shown()
    await waitFor(() => expect(shownCount()).toBe('Alerts (1)'))
    await userEvent.setup().click(screen.getByRole('button', { name: /^Acknowledge: / }))

    const alert = await screen.findByRole('alert')
    expect(alert).toHaveTextContent(/^The alert could not be acknowledged: Glucose QC run of /)
    expect(alert).toHaveTextContent(
      'Something went wrong on the server. Try again in a few minutes.',
    )
    expect(alert.closest('[data-slot="acknowledge-outcome"]')).toHaveFocus()
    expect(backend.store[0]!.state).toBe('OPEN')
    expect(rows()).toHaveLength(1)
    expect(screen.getByRole('button', { name: /^Acknowledge: / })).toBeEnabled()
    expect(shownCount()).toBe('Alerts (1)')
  })

  it("an alert that is not the user's any more (404) is explained, and the list said to be updated once it was", async () => {
    const backend = as('haemchem.head', [qcAlert(1), qcAlert(2)], (request) =>
      request.method === 'POST'
        ? jsonResponse(404, problem(404, 'Notification not found.'))
        : undefined,
    )
    renderRoute('/alerts')
    await shown()
    const before = backend.requests('/api/v1/notifications').length
    await userEvent
      .setup()
      .click(within(rows()[0]!).getByRole('button', { name: /^Acknowledge: / }))
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'It is not one of your open alerts any more. The list has been updated.',
    )
    expect(backend.requests('/api/v1/notifications').length).toBeGreaterThan(before)
    expect(staleNotice()).toBeNull()
  })

  it('a 404 followed by a failed refresh drops the alert but does not claim the list was updated', async () => {
    const reads = failingReads()
    as('haemchem.head', [qcAlert(1), qcAlert(2)], (request) => {
      if (request.method === 'POST') {
        reads.control.on = true
        return jsonResponse(404, problem(404, 'Notification not found.'))
      }
      return reads.intercept(request)
    })
    renderRoute('/alerts')
    await shown()
    const gone = qcAlert(2).id
    await userEvent
      .setup()
      .click(within(rows()[0]!).getByRole('button', { name: /^Acknowledge: / }))

    const alert = await screen.findByRole('alert', {}, { timeout: 4000 })
    expect(alert).toHaveTextContent(
      /^The alert could not be acknowledged: .*It is not one of your open alerts any more\.$/,
    )
    expect(alert).not.toHaveTextContent('updated')
    expect(table().querySelector(`tr[data-alert-id="${gone}"]`)).toBeNull()
    expect(rows()).toHaveLength(1)
    await waitFor(() => expect(staleNotice()).not.toBeNull())
  })

  it('says when there are no alerts at all', async () => {
    as('serology.head', [])
    renderRoute('/alerts?state=all')
    expect(await screen.findByRole('heading', { level: 2, name: 'No alerts yet.' })).toBeVisible()
    expect(
      screen.getByText(
        'An alert appears here when a QC run in one of your departments is rejected.',
      ),
    ).toBeVisible()
    await waitFor(() => expect(alertsLink()).toHaveAccessibleName('Alerts, none open'))
    expect(shownCount()).toBe('Alerts (0)')
  })

  it('names no single level for R-4s, which compares the levels of one run', async () => {
    as('haemchem.head', [qcAlert(1, { ruleCode: 'R-4s' }), qcAlert(2, { ruleCode: '1-3s' })])
    renderRoute('/alerts')
    await shown()
    // Once the lots are known (the chart links appear), the 1-3s names its level and the R-4s none.
    await within(rows()[1]!).findByRole('link', { name: /^View chart: / })
    expect(cellsOf(rows()[0]!).slice(1, 3)).toEqual(['Glucose (level 1)', '1-3s'])
    expect(cellsOf(rows()[1]!).slice(1, 3)).toEqual(['Glucose', 'R-4s'])
  })

  it('a tab change while acknowledging, then a 404 and a failed refresh, never claims the list was updated', async () => {
    const reads = failingReads()
    let answer: (response: Response) => void = () => {}
    const held = new Promise<Response>((resolve) => {
      answer = resolve
    })
    as('haemchem.head', [qcAlert(1), qcAlert(2)], (request) =>
      request.method === 'POST' ? held : reads.intercept(request),
    )
    const { router } = renderRoute('/alerts')
    await shown()
    const user = userEvent.setup()
    await user.click(within(rows()[0]!).getByRole('button', { name: /^Acknowledge: / }))
    // Open is left for All while the acknowledgement is still on its way.
    await user.click(screen.getByRole('tab', { name: 'All' }))
    await waitFor(() => expect(router.state.location.search).toEqual({ state: 'all' }))
    await waitFor(() => expect(screen.getByText(/^Showing 1 to 2 of 2 alerts,/)).toBeVisible())
    // Then: not the user's any more, and every read after it fails.
    reads.control.on = true
    answer(jsonResponse(404, problem(404, 'Notification not found.')))

    const alert = await screen.findByRole('alert', {}, { timeout: 4000 })
    expect(alert).toHaveTextContent(/It is not one of your open alerts any more\.$/)
    expect(alert).not.toHaveTextContent('updated')
    await waitFor(() => expect(staleNotice()).not.toBeNull())
  })

  it('a Try again that fails again keeps focus on its button; one that works brings back the list and the count', async () => {
    const reads = failingReads()
    reads.control.on = true
    const backend = as('director', [qcAlert(1)], reads.intercept)
    renderRoute('/alerts')
    // One retry with back-off first (shouldRetry), so allow a few seconds.
    expect(await screen.findByRole('alert', {}, { timeout: 4000 })).toHaveTextContent(
      'Alerts could not be loaded.',
    )
    await waitFor(() => expect(shownCount()).toBe('Alerts (count not loaded)'))
    const user = userEvent.setup()
    const button = screen.getByRole('button', { name: 'Try again' })

    // While it runs the button stays focusable (aria-disabled), and a second press does nothing.
    const before = backend.requests('/api/v1/notifications').length
    await user.click(button)
    expect(button).toHaveAttribute('aria-disabled', 'true')
    expect(button).toHaveFocus()
    await user.click(button)
    await waitFor(() => expect(button).not.toHaveAttribute('aria-disabled'), { timeout: 4000 })
    // Failed again (one request and its one retry): the same button, still focused, never the page.
    expect(backend.requests('/api/v1/notifications').length - before).toBe(2)
    expect(button).toBeInTheDocument()
    expect(button).toHaveFocus()
    expect(document.activeElement).not.toBe(document.body)

    // The server answers again: the list, the count in the header, and focus on the row count.
    reads.control.on = false
    await user.click(button)
    await shown()
    await waitFor(() => expect(shownCount()).toBe('Alerts (1)'))
    await waitFor(() =>
      expect(screen.getByText('Showing 1 to 1 of 1 open alert, newest first.')).toHaveFocus(),
    )
  }, 15_000)

  it('a first visit: the status region is in the page and empty before the loading line is put in it, and empties when the list arrives (S3.6 review)', async () => {
    let release: () => void = () => {}
    const held = new Promise<void>((resolve) => {
      release = resolve
    })
    as('director', [qcAlert(1)], async (request) => {
      if (new URL(request.url).pathname === '/api/v1/notifications') await held
      return undefined
    })
    const watch = watchListStatus()
    try {
      renderRoute('/alerts')
      await waitFor(() => expect(listStatus()).toHaveTextContent(LOADING_OPEN))
      // Inserted empty, then the line: never inserted with its message already in it (ARIA22).
      expect(watch.seen).toEqual(['', LOADING_OPEN])
      expect(loadingLine()).toHaveAttribute('aria-hidden', 'true')

      release()
      await shown()
      await waitFor(() => expect(listStatus()).toHaveTextContent(/^$/))
      // Nothing more is put in it: the count line that replaces the wait is not announced.
      expect(watch.seen).toEqual(['', LOADING_OPEN, ''])
      expect(announcedIn('Showing')).toHaveLength(0)
    } finally {
      watch.stop()
    }
  })

  it('says it is loading, then shows an error with a retry that recovers and focuses the row count', async () => {
    let fail = true
    let release: () => void = () => {}
    const held = new Promise<void>((resolve) => {
      release = resolve
    })
    as('director', [qcAlert(1)], async (request) => {
      if (new URL(request.url).pathname !== '/api/v1/notifications') return undefined
      await held
      return fail ? jsonResponse(500, problem(500, 'Internal Server Error')) : undefined
    })
    renderRoute('/alerts')
    // The Open tab's wait, announced once by the page's polite live region.
    await waitFor(() => expect(loadingLine()).toHaveTextContent(LOADING_OPEN))
    await waitFor(() => expect(announcedIn(LOADING_OPEN)).toEqual([listStatus()]))
    expect(listStatus()).toHaveAttribute('role', 'status')
    release()
    // One retry with back-off first (shouldRetry), so allow a few seconds.
    const alert = await screen.findByRole('alert', {}, { timeout: 4000 })
    expect(alert).toHaveTextContent('Alerts could not be loaded.')
    fail = false
    await userEvent.setup().click(screen.getByRole('button', { name: 'Try again' }))
    await shown()
    expect(rows()).toHaveLength(1)
    await waitFor(() =>
      expect(screen.getByText('Showing 1 to 1 of 1 open alert, newest first.')).toHaveFocus(),
    )
  }, 10_000)

  it('a tab change during the refresh after a 404 leaves the refresh unconfirmed when the new tab fails', async () => {
    // On All; the acknowledgement answers 404 at once; the refresh of All that follows is held.
    let holdAll = false
    let releaseAll: () => void = () => {}
    const allHeld = new Promise<void>((resolve) => {
      releaseAll = resolve
    })
    let failOpen = false
    const backend = as('haemchem.head', [qcAlert(1), qcAlert(2)], async (request) => {
      const url = new URL(request.url)
      if (request.method === 'POST')
        return jsonResponse(404, problem(404, 'Notification not found.'))
      if (url.pathname !== '/api/v1/notifications') return undefined
      const state = url.searchParams.get('state')
      if (state === 'all' && holdAll) {
        await allHeld
        return undefined
      }
      if (state === 'open' && failOpen)
        return jsonResponse(500, problem(500, 'Internal Server Error'))
      return undefined
    })
    const allRequests = () =>
      backend
        .requests('/api/v1/notifications')
        .filter((request) => new URL(request.url).searchParams.get('state') === 'all').length
    renderRoute('/alerts?state=all')
    await shown()
    await waitFor(() => expect(shownCount()).toBe('Alerts (2)'))
    const user = userEvent.setup()

    holdAll = true
    const before = allRequests()
    await user.click(within(rows()[0]!).getByRole('button', { name: /^Acknowledge: / }))
    // The 404 is in and All is being asked for again (held): now the user goes to Open, which fails.
    await waitFor(() => expect(allRequests()).toBe(before + 1))
    failOpen = true
    await user.click(screen.getByRole('tab', { name: 'Open' }))

    // The outcome (Open's own "could not be loaded" is the other alert on the page).
    const title = await screen.findByText(/^The alert could not be acknowledged: /, undefined, {
      timeout: 4000,
    })
    const outcome = title.closest('[data-slot="acknowledge-outcome"]') as HTMLElement
    expect(within(outcome).getByRole('alert')).toHaveTextContent(
      /It is not one of your open alerts any more\.$/,
    )
    expect(outcome).not.toHaveTextContent('updated')
    expect(screen.getByText('Alerts could not be loaded.')).toBeVisible()
    releaseAll()
  })

  it('repeated tab changes: a list left during the wait never confirms the refresh while another is still loading', async () => {
    // Codex round 4: on All, the acknowledgement answers 404 and the refresh's count is held.
    // Meanwhile Open loads, the user returns to All, then revisits Open once it is stale (its
    // refetch held); the count is let go, and during the wait for Open the user switches to All,
    // which is stale too and still loading. Open's cancelled refetch puts back its answer from
    // during the refresh; that must not count: the list on screen (All) has not answered.
    const gate = () => {
      let open: () => void = () => {}
      const held = new Promise<void>((resolve) => {
        open = resolve
      })
      return { held, open: () => open() }
    }
    const count = gate()
    const openRefetch = gate()
    const allRefetch = gate()
    let holdCount = false
    let holdOpen = false
    let holdAll = false
    const backend = as('haemchem.head', [qcAlert(1), qcAlert(2)], async (request) => {
      const url = new URL(request.url)
      if (request.method === 'POST')
        return jsonResponse(404, problem(404, 'Notification not found.'))
      if (url.pathname === '/api/v1/notifications/summary' && holdCount) {
        await count.held
        return jsonResponse(200, { open: 1 })
      }
      if (url.pathname !== '/api/v1/notifications') return undefined
      const state = url.searchParams.get('state')
      if (state === 'open' && holdOpen) await openRefetch.held
      if (state === 'all' && holdAll) await allRefetch.held
      return undefined
    })
    const listRequests = (state: string) =>
      backend
        .requests('/api/v1/notifications')
        .filter((request) => new URL(request.url).searchParams.get('state') === state).length
    const { queryClient } = renderRoute('/alerts?state=all')
    await shown()
    await waitFor(() => expect(shownCount()).toBe('Alerts (2)'))
    const user = userEvent.setup()
    const tab = (name: 'Open' | 'All') => user.click(screen.getByRole('tab', { name }))
    // The row count of the tab on screen, once its own rows (not the other tab's) are shown.
    const showing = (pattern: RegExp) =>
      waitFor(() =>
        expect(document.querySelector('[data-slot="alerts-summary"]')).toHaveTextContent(pattern),
      )

    // The 404, and the refresh: All answers, the count is held.
    holdCount = true
    const counts = backend.requests('/api/v1/notifications/summary').length
    await user.click(within(rows()[0]!).getByRole('button', { name: /^Acknowledge: / }))
    await waitFor(() =>
      expect(backend.requests('/api/v1/notifications/summary').length).toBe(counts + 1),
    )
    // Open loads (an answer from during the refresh), back to All.
    await tab('Open')
    await showing(/ of \d+ open alerts?, newest first\.$/)
    await tab('All')
    await showing(/ of \d+ alerts?, newest first\.$/)
    // Both lists go stale (as after the 30 s stale time); Open is revisited and its refetch held.
    for (const state of ['open', 'all'] as const) {
      await queryClient.invalidateQueries({
        queryKey: ['notifications', 'list', state, 0],
        refetchType: 'none',
      })
    }
    holdOpen = true
    const opens = listRequests('open')
    await tab('Open')
    await waitFor(() => expect(listRequests('open')).toBe(opens + 1))
    // The count answers (the header shows it); the refresh now waits for Open. Then All, held too.
    holdAll = true
    count.open()
    await waitFor(() => expect(shownCount()).toBe('Alerts (1)'))
    const alls = listRequests('all')
    await tab('All')
    await waitFor(() => expect(listRequests('all')).toBe(alls + 1))

    const title = await screen.findByText(/^The alert could not be acknowledged: /, undefined, {
      timeout: 4000,
    })
    const outcome = title.closest('[data-slot="acknowledge-outcome"]') as HTMLElement
    expect(outcome).toHaveTextContent(/It is not one of your open alerts any more\.$/)
    expect(outcome).not.toHaveTextContent('updated')
    openRefetch.open()
    allRefetch.open()
  })

  describe('Try again when the count fails before the list answers', () => {
    /**
     * The list failed on its first load. On Try again the count fails at once (and its one retry)
     * while the list is held; `answer` then decides how the list ends.
     */
    async function heldRetry(answer: 'fails' | 'loads') {
      let listFails = true
      let countFails = false
      let holdList = false
      let releaseList: () => void = () => {}
      const listHeld = new Promise<void>((resolve) => {
        releaseList = resolve
      })
      const backend = as('director', [qcAlert(1)], async (request) => {
        const path = new URL(request.url).pathname
        if (path === '/api/v1/notifications/summary' && countFails) {
          return jsonResponse(500, problem(500, 'Internal Server Error'))
        }
        if (path !== '/api/v1/notifications') return undefined
        if (holdList) await listHeld
        return listFails ? jsonResponse(500, problem(500, 'Internal Server Error')) : undefined
      })
      renderRoute('/alerts')
      expect(await screen.findByRole('alert', {}, { timeout: 4000 })).toHaveTextContent(
        'Alerts could not be loaded.',
      )
      const user = userEvent.setup()
      const button = screen.getByRole('button', { name: 'Try again' })
      const status = () => document.querySelector('[data-slot="retry-status"]')
      expect(status()).toHaveTextContent(/^$/)

      countFails = true
      holdList = true
      const counts = backend.requests('/api/v1/notifications/summary').length
      await user.click(button)
      expect(status()).toHaveTextContent('Trying again…')
      // The count fails, and fails again on its retry, while the list is still held.
      await waitFor(
        () => expect(backend.requests('/api/v1/notifications/summary').length).toBe(counts + 2),
        { timeout: 4000 },
      )
      // The error and its button stay, still focused and still marked as busy.
      expect(screen.getByRole('alert')).toHaveTextContent('Alerts could not be loaded.')
      expect(button).toBeInTheDocument()
      expect(button).toHaveFocus()
      expect(button).toHaveAttribute('aria-disabled', 'true')
      expect(status()).toHaveTextContent('Trying again…')

      listFails = answer === 'fails'
      releaseList()
      return { button, status }
    }

    it('then the list fails too: focus stays on Try again, and the live region says so', async () => {
      const { button, status } = await heldRetry('fails')
      await waitFor(() => expect(button).not.toHaveAttribute('aria-disabled'), { timeout: 4000 })
      expect(button).toBeInTheDocument()
      expect(button).toHaveFocus()
      expect(document.activeElement).not.toBe(document.body)
      expect(screen.getByRole('alert')).toHaveTextContent('Alerts could not be loaded.')
      expect(status()).toHaveTextContent('Still could not load the alerts.')
    }, 15_000)

    it('then the list loads: the rows, focus on the row count, and the live region says so', async () => {
      const { status } = await heldRetry('loads')
      await shown()
      expect(rows()).toHaveLength(1)
      await waitFor(() =>
        expect(screen.getByText('Showing 1 to 1 of 1 open alert, newest first.')).toHaveFocus(),
      )
      expect(status()).toHaveTextContent('Alerts updated.')
    }, 15_000)
  })

  describe('paging by cursor (M1.16, Amendment 5)', () => {
    /** 53 open alerts: two pages of the fixed 50. */
    const many = () => Array.from({ length: PAGE_SIZE + 3 }, (_, index) => qcAlert(index + 1))
    const pager = () => screen.getByRole('navigation', { name: 'Pages' })
    const summary = () => screen.getByText(/^Showing /)
    const listRequests = (backend: ReturnType<typeof stubAlertsBackend>) =>
      backend.requests('/api/v1/notifications').map((request) => {
        const query = Object.fromEntries(new URL(request.url).searchParams)
        return query
      })
    const cursorOf = (link: HTMLElement) =>
      new URL(link.getAttribute('href') ?? '', 'http://localhost').searchParams.get('cursor')

    it('pages 50 at a time by cursor, the row count of each page, focus on it after a page link', async () => {
      const backend = as('director', many())
      const { router } = renderRoute('/alerts')
      await shown()
      expect(rows()).toHaveLength(PAGE_SIZE)
      expect(summary()).toHaveTextContent('Showing 1 to 50 of 53 open alerts, newest first.')
      // The API's page size is fixed: no page-size choice.
      expect(screen.queryByRole('combobox')).not.toBeInTheDocument()
      // Nowhere to go back to: an unavailable step (Amendment 10: the link role, disabled).
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'Previous page' }))
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'First page' }))
      expect(pagerLine()).toHaveTextContent('1 to 50 of 53')

      const user = userEvent.setup()
      const next = within(pager()).getByRole('link', { name: 'Next page' })
      const cursor = cursorOf(next)
      await user.click(next)
      await waitFor(() => expect(router.state.location.search).toEqual({ cursor, row: 51 }))
      await waitFor(() =>
        expect(screen.getByText('Showing 51 to 53 of 53 open alerts, newest first.')).toHaveFocus(),
      )
      // The page is the cursor alone, with the tab: no page number, and the row never leaves the browser.
      expect(listRequests(backend).at(-1)).toEqual({ state: 'open', cursor })
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'Next page' }))
      expect(pagerLine()).toHaveTextContent('51 to 53 of 53')

      // Back: focus moves again, though every cursor page reports page 0.
      // (The selected tab: focusing the other one would choose it.)
      screen.getByRole('tab', { name: 'Open' }).focus()
      await user.click(within(pager()).getByRole('link', { name: 'Previous page' }))
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 1 to 50 of 53 open alerts, newest first.'),
      )
      await waitFor(() => expect(summary()).toHaveFocus())
    })

    it('a tab change goes to the other tab’s first page, without cursor and row (round trip)', async () => {
      const backend = as('director', many())
      const { router } = renderRoute('/alerts')
      await shown()
      const user = userEvent.setup()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 53 of 53'))
      await user.click(screen.getByRole('tab', { name: 'All' }))
      await waitFor(() => expect(router.state.location.search).toEqual({ state: 'all' }))
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 1 to 50 of 53 alerts, newest first.'),
      )
      expect(listRequests(backend).at(-1)).toEqual({ state: 'all' })
      // And the All tab pages on its own.
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() =>
        expect(router.state.location.search).toMatchObject({ state: 'all', row: 51 }),
      )
      await user.click(screen.getByRole('tab', { name: 'Open' }))
      await waitFor(() => expect(router.state.location.search).toEqual({}))
    })

    /** 130 open alerts: three pages of the fixed 50. */
    const three = () => Array.from({ length: 130 }, (_, index) => qcAlert(index + 1))

    it('"First page": unavailable on the first page; from page 3 it leads to the tab’s first page, the tab kept, focus on the count line; Back and Forward walk it (Amendment 10)', async () => {
      as('director', three())
      const { router } = renderRoute('/alerts?state=all')
      await shown()
      const user = userEvent.setup()
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'First page' }))
      for (const text of ['Showing 51 to 100 of 130 alerts', 'Showing 101 to 130 of 130 alerts']) {
        await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
        await waitFor(() => expect(summary()).toHaveTextContent(text))
      }
      const third = router.state.location.href
      const thirdRows = rows().map((row) => row.textContent)
      expect(pagerLine()).toHaveTextContent('101 to 130 of 130')

      const first = within(pager()).getByRole('link', { name: 'First page' })
      expectAvailableStep(first)
      await user.click(first)
      await waitFor(() => expect(router.state.location.search).toEqual({ state: 'all' }))
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 1 to 50 of 130 alerts, newest first.'),
      )
      await waitFor(() => expect(summary()).toHaveFocus())
      expect(pagerLine()).toHaveTextContent('1 to 50 of 130')

      router.history.back()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 101 to 130 of 130 alerts'))
      expect(router.state.location.href).toBe(third)
      expect(rows().map((row) => row.textContent)).toEqual(thirdRows)
      expect(pagerLine()).toHaveTextContent('101 to 130 of 130')
      router.history.forward()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 130 alerts'))
      expect(router.state.location.search).toEqual({ state: 'all' })
      expect(pagerLine()).toHaveTextContent('1 to 50 of 130')
    })

    it('the pager’s short line: known, unknown, and none without rows (Amendment 10)', async () => {
      as('director', three())
      const { router } = renderRoute('/alerts')
      await shown()
      const user = userEvent.setup()
      const cursor = cursorOf(within(pager()).getByRole('link', { name: 'Next page' }))!
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 130'))
      expect(pagerLine()).toHaveTextContent(/^51 to 100 of 130$/)
      expect(pagerLine()!.closest('[role="status"], [role="alert"], [aria-live]')).toBeNull()
      expect(pagerLine()).not.toHaveFocus()
      await router.navigate({ href: `/alerts?cursor=${cursor}` })
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 50 of 130 open alerts'))
      expect(pagerLine()).toHaveTextContent(/^50 shown of 130$/)
      const past = encodeFakeCursor({
        dir: 'after',
        at: '2000-01-01T00:00:00Z',
        id: '00000000-0000-7000-8000-000000000000',
      })
      await router.navigate({ href: `/alerts?cursor=${past}` })
      expect(
        await screen.findByRole('heading', { level: 2, name: 'No more records.' }),
      ).toBeVisible()
      expect(pagerLine()).toBeNull()
    })

    it('the drift: an alert raised while page 2 is open withdraws the positions it would contradict; the URLs stay as the steps wrote them (Amendment 10)', async () => {
      const backend = as('director', three())
      const { router } = renderRoute('/alerts')
      await shown()
      const user = userEvent.setup()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 51 to 100 of 130 open alerts, newest first.'),
      )

      // A new alert is raised: the newest of the list.
      backend.store.push(qcAlert(500))
      await user.click(within(pager()).getByRole('link', { name: 'Previous page' }))
      // The page before has a page before it: row 1 cannot be right, so no positions.
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 50 of 131 open alerts, newest first.'),
      )
      expect(pagerLine()).toHaveTextContent(/^50 shown of 131$/)
      // The URL is what the step wrote (row 1), not rewritten by the withdrawal.
      expect(router.state.location.search).toMatchObject({ row: 1 })
      expectAvailableStep(within(pager()).getByRole('link', { name: 'Previous page' }))
      expectAvailableStep(within(pager()).getByRole('link', { name: 'First page' }))

      await user.click(within(pager()).getByRole('link', { name: 'Previous page' }))
      // The short first page: the new alert alone, no positions, nowhere back.
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 1 of 131 open alerts, newest first.'),
      )
      expect(rows()).toHaveLength(1)
      expect(pagerLine()).toHaveTextContent(/^1 shown of 131$/)
      // From an unknown position the step wrote no row.
      expect(router.state.location.search).toEqual({ cursor: expect.any(String) })
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'Previous page' }))
      expectUnavailableStep(within(pager()).getByRole('link', { name: 'First page' }))
    })

    describe('focus after "Go to the first page" (Amendment 10, Change 5)', () => {
      const past = () =>
        encodeFakeCursor({
          dir: 'after',
          at: '2000-01-01T00:00:00Z',
          id: '00000000-0000-7000-8000-000000000000',
        })

      /** First-page answers (no cursor) wait while on. */
      function heldFirstPages() {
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
          intercept: async (request: Request) => {
            const url = new URL(request.url)
            if (on && url.pathname === '/api/v1/notifications' && !url.searchParams.has('cursor')) {
              await gate
            }
            return undefined
          },
        }
      }

      it('a first page with alerts, delayed: the count line, never the body', async () => {
        const held = heldFirstPages()
        const backend = as('director', many(), held.intercept)
        const { router } = renderRoute(`/alerts?cursor=${past()}&row=51`)
        await screen.findByRole('heading', { level: 2, name: 'No more records.' })
        held.start()
        const user = userEvent.setup()
        const link = screen.getByRole('link', { name: 'Go to the first page' })
        await user.click(link)
        await waitFor(() => expect(listRequests(backend).at(-1)).toEqual({ state: 'open' }))
        // Until the first page answers: the same link, focused, temporarily unavailable; the old
        // state kept, marked as updating; no loading line (Amendment 12, Change 2).
        await expectHeldLink(link, user, () => listRequests(backend).length, router)
        expect(screen.getByRole('heading', { level: 2, name: 'No more records.' })).toBeVisible()
        expect(document.querySelector('[data-slot="empty-state-updating"]')).toHaveTextContent(
          'Updating…',
        )
        expect(screen.queryByText(/^Showing /)).toBeNull()
        expect(document.querySelector('[data-slot="alerts-loading"]')).toBeNull()
        expect(liveTexts().filter((text) => /Loading|Showing/.test(text))).toEqual([])
        held.release()
        await waitFor(() =>
          expect(summary()).toHaveTextContent('Showing 1 to 50 of 53 open alerts, newest first.'),
        )
        await waitFor(() => expect(summary()).toHaveFocus())
        expect(document.activeElement).not.toBe(document.body)
      })

      it('a first page with alerts, from the cache: the count line at once', async () => {
        const backend = as('director', many())
        const { router } = renderRoute('/alerts')
        await shown()
        await router.navigate({ href: `/alerts?cursor=${past()}&row=51` })
        await screen.findByRole('heading', { level: 2, name: 'No more records.' })
        const sent = listRequests(backend).length
        await userEvent.setup().click(screen.getByRole('link', { name: 'Go to the first page' }))
        await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 53'))
        await waitFor(() => expect(summary()).toHaveFocus())
        expect(document.activeElement).not.toBe(document.body)
        expect(listRequests(backend)).toHaveLength(sent)
      })

      it('a first page with no open alerts (every one acknowledged), delayed: the empty state’s heading', async () => {
        const held = heldFirstPages()
        const backend = as('director', [qcAlert(1, { state: 'ACKNOWLEDGED' })], held.intercept)
        const { router } = renderRoute(`/alerts?cursor=${past()}&row=51`)
        await screen.findByRole('heading', { level: 2, name: 'No more records.' })
        held.start()
        const user = userEvent.setup()
        const link = screen.getByRole('link', { name: 'Go to the first page' })
        await user.click(link)
        await waitFor(() => expect(listRequests(backend).at(-1)).toEqual({ state: 'open' }))
        await expectHeldLink(link, user, () => listRequests(backend).length, router)
        expect(screen.getByRole('heading', { level: 2, name: 'No more records.' })).toBeVisible()
        expect(screen.queryByRole('heading', { name: 'No open alerts.' })).toBeNull()
        expect(document.querySelector('[data-slot="alerts-loading"]')).toBeNull()
        expect(liveTexts().filter((text) => /Loading|Showing/.test(text))).toEqual([])
        held.release()
        const heading = await screen.findByRole('heading', { level: 2, name: 'No open alerts.' })
        expect(heading).toHaveAttribute('tabindex', '-1')
        await waitFor(() => expect(heading).toHaveFocus())
        expect(document.activeElement).not.toBe(document.body)
      })

      it('a first page with no open alerts, from the cache: the empty state’s heading', async () => {
        as('director', [qcAlert(1, { state: 'ACKNOWLEDGED' })])
        const { router } = renderRoute('/alerts')
        await screen.findByRole('heading', { level: 2, name: 'No open alerts.' })
        await router.navigate({ href: `/alerts?cursor=${past()}&row=51` })
        await screen.findByRole('heading', { level: 2, name: 'No more records.' })
        await userEvent.setup().click(screen.getByRole('link', { name: 'Go to the first page' }))
        const heading = await screen.findByRole('heading', { level: 2, name: 'No open alerts.' })
        await waitFor(() => expect(heading).toHaveFocus())
        expect(document.activeElement).not.toBe(document.body)
      })
    })

    /** The page's list answers held while `on`: those with a cursor, or all of them. */
    function heldList(cursorOnly: boolean) {
      const hold = { on: false }
      let open: () => void = () => undefined
      let gate = Promise.resolve()
      return {
        start() {
          gate = new Promise<void>((resolve) => {
            open = resolve
          })
          hold.on = true
        },
        release() {
          hold.on = false
          open()
        },
        intercept: async (request: Request) => {
          const url = new URL(request.url)
          if (
            hold.on &&
            url.pathname === '/api/v1/notifications' &&
            (!cursorOnly || url.searchParams.has('cursor'))
          ) {
            await gate
          }
          return undefined
        },
      }
    }

    it('while Previous page loads: the same anchor, focused and temporarily unavailable; a second click, Enter, a Ctrl-click and a middle click start nothing (Amendment 12)', async () => {
      const held = heldList(true)
      const backend = as('director', three(), held.intercept)
      const { router } = renderRoute('/alerts')
      await shown()
      const user = userEvent.setup()
      // Page 2 by Next page; Previous page from there asks for a cursor not cached: held.
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 130'))
      held.start()
      const previous = within(pager()).getByRole('link', { name: 'Previous page' })
      await user.click(previous)
      await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
      expect(within(pager()).getByRole('link', { name: 'Previous page' })).toBe(previous)
      await expectHeldLink(previous, user, () => listRequests(backend).length, router)
      held.release()
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 1 to 50 of 130 open alerts, newest first.'),
      )
      await waitFor(() => expect(summary()).toHaveFocus())
    })

    it('from a settled empty first page to a held uncached cursor: the empty state stays, marked as updating, and "No more records." only once that cursor has answered empty (Amendment 12)', async () => {
      const held = heldList(true)
      as('director', [qcAlert(1, { state: 'ACKNOWLEDGED' })], held.intercept)
      const { router } = renderRoute('/alerts')
      await screen.findByRole('heading', { level: 2, name: 'No open alerts.' })
      held.start()
      const past = encodeFakeCursor({
        dir: 'after',
        at: '2000-01-01T00:00:00Z',
        id: '00000000-0000-7000-8000-000000000000',
      })
      void router.navigate({ href: `/alerts?cursor=${past}&row=51` })
      await waitFor(() =>
        expect(document.querySelector('[data-slot="empty-state-updating"]')).toHaveTextContent(
          'Updating…',
        ),
      )
      expect(screen.getByRole('heading', { level: 2, name: 'No open alerts.' })).toBeVisible()
      expect(screen.queryByRole('heading', { name: 'No more records.' })).toBeNull()
      expect(document.querySelector('[data-slot="alerts-loading"]')).toBeNull()
      expect(document.querySelector('[data-slot="empty-state"]')).toHaveAttribute(
        'aria-busy',
        'true',
      )
      held.release()
      expect(
        await screen.findByRole('heading', { level: 2, name: 'No more records.' }),
      ).toBeVisible()
      expect(document.querySelector('[data-slot="empty-state-updating"]')).toBeNull()
    })

    it('a modified click on Next leaves no focus request behind: pages 1 and 2, Back, Ctrl-click Next, Forward: focus stays where the user put it (M1-U6 Codex round 3)', async () => {
      as('director', three())
      const { router } = renderRoute('/alerts')
      await shown()
      const user = userEvent.setup()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 130'))
      router.history.back()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 130'))
      await user.keyboard('{Control>}')
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await user.keyboard('{/Control}')
      expect(router.state.location.search).toEqual({})
      // The selected tab (focusing the other one would choose it).
      const open = screen.getByRole('tab', { name: 'Open' })
      open.focus()
      router.history.forward()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 130'))
      await new Promise((resolve) => setTimeout(resolve, 50))
      expect(open).toHaveFocus()
      expect(summary()).not.toHaveFocus()
    })

    it('no paging control is marked as the current page, settled or while a middle page’s request is held (M1-U6 Codex round 3)', async () => {
      const held = heldList(true)
      as('director', three(), held.intercept)
      renderRoute('/alerts')
      await shown()
      const user = userEvent.setup()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 100 of 130'))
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
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 101 to 130 of 130'))
      expectNoCurrentPage()
    })

    it('a new alert while a later page is open: the same rows, the total follows, and the position it contradicts is withdrawn (Amendment 10)', async () => {
      const backend = as('director', many())
      const { queryClient } = renderRoute('/alerts')
      await shown()
      const user = userEvent.setup()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 51 to 53 of 53 open alerts, newest first.'),
      )
      const before = rows().map((row) => row.textContent)

      // A new alert is raised (newer than every row); the list is asked for again, as its poll does.
      backend.store.push(qcAlert(100))
      await act(() => queryClient.refetchQueries({ queryKey: ['notifications'] }))
      // The last page ends at row 53 of 54: a position that cannot be right is not shown.
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 3 of 54 open alerts, newest first.'),
      )
      expect(pagerLine()).toHaveTextContent(/^3 shown of 54$/)
      // The page reads after its cursor: the newer alert is on the first page, not here.
      expect(rows().map((row) => row.textContent)).toEqual(before)
      // Back to the first page, the new alert is the newest row.
      await user.click(within(pager()).getByRole('link', { name: 'Previous page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('of 54 open alerts'))
    })

    it('the row cannot affect data: any row, or none, gives the same request, the same rows and no redirect', async () => {
      const backend = as('director', many())
      const { router } = renderRoute('/alerts')
      await shown()
      const user = userEvent.setup()
      const cursor = cursorOf(within(pager()).getByRole('link', { name: 'Next page' }))!
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 53 of 53'))
      const first = rows().map((row) => row.textContent)
      const sent = listRequests(backend).length

      for (const [row, text] of [
        // Row 7 on the last page: its last row would be 9, not the total (Amendment 10, (d)).
        ['7', 'Showing 3 of 53 open alerts'],
        ['52', 'Showing 3 of 53 open alerts'],
        [null, 'Showing 3 of 53 open alerts'],
      ] as const) {
        await router.navigate({
          href: `/alerts?cursor=${cursor}${row === null ? '' : `&row=${row}`}`,
        })
        await waitFor(() => expect(summary()).toHaveTextContent(text))
        expect(rows().map((tableRow) => tableRow.textContent)).toEqual(first)
        expect(router.state.location.search).toEqual(
          row === null ? { cursor } : { cursor, row: Number(row) },
        )
      }
      expect(listRequests(backend)).toHaveLength(sent)
    })

    it('a cursor with no alerts after it says "No more records.", with a way to the tab’s first page', async () => {
      as('director', [qcAlert(1)])
      const past = encodeFakeCursor({
        dir: 'after',
        at: '2000-01-01T00:00:00Z',
        id: '00000000-0000-7000-8000-000000000000',
      })
      const { router } = renderRoute(`/alerts?state=all&cursor=${past}&row=51`)
      expect(
        await screen.findByRole('heading', { level: 2, name: 'No more records.' }),
      ).toBeVisible()
      expect(screen.queryByText(/^Showing /)).toBeNull()
      const firstPage = screen.getByRole('link', { name: 'Go to the first page' })
      expect(firstPage).toHaveAttribute('href', '/alerts?state=all')
      await userEvent.setup().click(firstPage)
      await waitFor(() => expect(router.state.location.search).toEqual({ state: 'all' }))
      await shown()
      // The link went with the empty state: focus is on the first page's row count, never the body.
      await waitFor(() =>
        expect(screen.getByText('Showing 1 to 1 of 1 alert, newest first.')).toHaveFocus(),
      )
      expect(document.activeElement).not.toBe(document.body)
    })

    /** haemchem.head's own two open alerts, older than the Director's fourth. */
    const own = () => [
      qcAlert(1, { id: '00000000-0000-7000-8000-0000000ee001' }),
      qcAlert(2, { id: '00000000-0000-7000-8000-0000000ee002' }),
    ]

    it('a link copied by another recipient shows only this user’s own alerts after its position', async () => {
      // The Director's link (a cursor at the Director's fourth alert), opened by haemchem.head.
      const directorCursor = encodeFakeCursor({
        dir: 'after',
        at: qcAlert(4).createdAt,
        id: qcAlert(4).id,
      })
      const backend = as('haemchem.head', own())
      renderRoute(`/alerts?cursor=${directorCursor}&row=51`)
      await shown()
      // Only this user's own alerts after that position: both of theirs, at an unknown position.
      expect(rows()).toHaveLength(2)
      expect(summary()).toHaveTextContent('Showing 2 of 2 open alerts, newest first.')
      for (const request of backend.requests('/api/v1/notifications')) {
        expect(request.headers.get('Authorization')).toBe('Bearer test-token-haemchem.head')
      }
    })

    it('a link copied by another recipient past this user’s own alerts says "No more records."', async () => {
      const [oldest] = own()
      const later = encodeFakeCursor({ dir: 'after', at: oldest!.createdAt, id: oldest!.id })
      as('haemchem.head', own())
      renderRoute(`/alerts?cursor=${later}&row=51`)
      expect(
        await screen.findByRole('heading', { level: 2, name: 'No more records.' }),
      ).toBeVisible()
      expect(screen.queryByRole('table')).toBeNull()
    })

    /** Every summary text shown, in order, watched on the main region (the line may be replaced). */
    function watchSummary() {
      const main = screen.getByRole('main')
      const current = () => main.querySelector('[data-slot="alerts-summary"]')?.textContent ?? null
      const texts: string[] = [current()!]
      const observer = new MutationObserver(() => {
        const text = current()
        if (text !== null && texts.at(-1) !== text) texts.push(text)
      })
      observer.observe(main, { childList: true, subtree: true, characterData: true })
      return { texts, stop: () => observer.disconnect() }
    }

    it('a page step still loading, superseded by the other tab: neither answer takes focus (M1-U6 Codex round 2)', async () => {
      let holding = false
      let release: () => void = () => undefined
      let gate = Promise.resolve()
      as('director', many(), async (request) => {
        const url = new URL(request.url)
        if (holding && url.pathname === '/api/v1/notifications' && url.searchParams.has('cursor')) {
          await gate
        }
        return undefined
      })
      const { router } = renderRoute('/alerts')
      await shown()
      const user = userEvent.setup()
      gate = new Promise<void>((resolve) => {
        release = resolve
      })
      holding = true
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
      // The other tab, chosen while the step's page is held: focus stays on the tab.
      const all = screen.getByRole('tab', { name: 'All' })
      await user.click(all)
      await waitFor(() => expect(router.state.location.search).toEqual({ state: 'all' }))
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 1 to 50 of 53 alerts, newest first.'),
      )
      expect(all).toHaveFocus()
      holding = false
      release()
      await new Promise((resolve) => setTimeout(resolve, 50))
      expect(all).toHaveFocus()
      expect(summary()).not.toHaveFocus()
    })

    it('while the next page is on its way: the rows’ own summary, focus where it was, nothing announced; then the summary changes once and focus moves', async () => {
      let holding = false
      let release: () => void = () => undefined
      let gate = Promise.resolve()
      const backend = as('director', many(), async (request) => {
        const url = new URL(request.url)
        if (holding && url.pathname === '/api/v1/notifications' && url.searchParams.has('cursor')) {
          await gate
        }
        return undefined
      })
      const { router } = renderRoute('/alerts')
      await shown()
      const watched = watchSummary()

      gate = new Promise<void>((resolve) => {
        release = resolve
      })
      holding = true
      const pagerTexts = watchPagerLine()
      const user = userEvent.setup()
      const next = within(pager()).getByRole('link', { name: 'Next page' })
      await user.click(next)
      await waitFor(() => expect(summary()).toHaveTextContent('Updating'))
      // The rows on screen keep their own summary; no new position, no announcement.
      expect(summary()).toHaveTextContent(
        'Showing 1 to 50 of 53 open alerts, newest first. Updating…',
      )
      expect(rows()).toHaveLength(PAGE_SIZE)
      expect(summary()).not.toHaveFocus()
      expect(next).toHaveFocus()
      expect(announcedIn('Showing')).toEqual([])
      expect(listStatus()?.textContent).toBe('')
      // The pager's short line keeps the old position with "Updating…" (Amendment 10).
      expect(pagerLine()).toHaveTextContent(/^1 to 50 of 53 Updating…$/)
      // The same Next page, focused and temporarily unavailable: a second press starts nothing
      // (Amendment 12, Change 2).
      expect(within(pager()).getByRole('link', { name: 'Next page' })).toBe(next)
      await expectHeldLink(next, user, () => listRequests(backend).length, router)

      holding = false
      release()
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 51 to 53 of 53 open alerts, newest first.'),
      )
      await waitFor(() => expect(summary()).toHaveFocus())
      watched.stop()
      expect(watched.texts).toEqual([
        'Showing 1 to 50 of 53 open alerts, newest first.',
        'Showing 1 to 50 of 53 open alerts, newest first. Updating…',
        'Showing 51 to 53 of 53 open alerts, newest first.',
      ])
      // The short line changed once too: old position, "Updating…", new position (Amendment 10).
      pagerTexts.stop()
      expect(pagerTexts.texts).toEqual([
        '1 to 50 of 53',
        '1 to 50 of 53 Updating…',
        '51 to 53 of 53',
      ])
      expect(pagerLine()).toHaveTextContent(/^51 to 53 of 53$/)
      expect(pagerLine()).not.toHaveFocus()
      // The row count is not a live region: nothing announced it.
      expect(announcedIn('Showing')).toEqual([])
      expect(listStatus()?.textContent).toBe('')
    })

    it('a page served from the cache is a new page too: the summary changes at once, focus moves, nothing announced', async () => {
      const backend = as('director', many())
      const { router } = renderRoute('/alerts')
      await shown()
      const user = userEvent.setup()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 51 to 53 of 53'))
      router.history.back()
      await waitFor(() => expect(summary()).toHaveTextContent('Showing 1 to 50 of 53'))
      const sent = listRequests(backend).length

      const watched = watchSummary()
      // (The selected tab: focusing the other one would choose it.)
      screen.getByRole('tab', { name: 'Open' }).focus()
      await user.click(within(pager()).getByRole('link', { name: 'Next page' }))
      await waitFor(() =>
        expect(summary()).toHaveTextContent('Showing 51 to 53 of 53 open alerts, newest first.'),
      )
      await waitFor(() => expect(summary()).toHaveFocus())
      watched.stop()
      // From the cache: no request, never "Updating…", one change of the summary.
      expect(listRequests(backend)).toHaveLength(sent)
      expect(watched.texts).toEqual([
        'Showing 1 to 50 of 53 open alerts, newest first.',
        'Showing 51 to 53 of 53 open alerts, newest first.',
      ])
      // The pager's short line changed at once too, without "Updating…" (Amendment 10).
      expect(pagerLine()).toHaveTextContent(/^51 to 53 of 53$/)
      expect(announcedIn('Showing')).toEqual([])
      expect(listStatus()?.textContent).toBe('')
    })

    it('Next page leading to no alerts (some were removed) shows "No more records." and moves focus to it', async () => {
      const backend = as('director', many())
      renderRoute('/alerts')
      await shown()
      // The three oldest alerts go before the next page is asked for.
      backend.store.splice(0, 3)
      await userEvent.setup().click(within(pager()).getByRole('link', { name: 'Next page' }))
      const heading = await screen.findByRole('heading', { level: 2, name: 'No more records.' })
      await waitFor(() => expect(heading).toHaveFocus())
      expect(screen.getByRole('link', { name: 'Go to the first page' })).toHaveAttribute(
        'href',
        '/alerts',
      )
      expect(screen.queryByText(/^Showing /)).toBeNull()
      expect(screen.queryByRole('alert')).toBeNull()
      expect(listStatus()?.textContent).toBe('')
    })

    it('a cursor the API refuses drops back to the tab’s first page, without an error or a loop', async () => {
      const backend = as('director', many())
      const { router } = renderRoute('/alerts?state=all&cursor=bm90LWEtY3Vyc29y&row=51')
      await waitFor(() => expect(router.state.location.search).toEqual({ state: 'all' }))
      await shown()
      expect(screen.queryByRole('alert')).toBeNull()
      expect(router.history.length).toBe(1)
      const queries = listRequests(backend)
      expect(queries[0]).toEqual({ state: 'all', cursor: 'bm90LWEtY3Vyc29y' })
      expect(queries.at(-1)).toEqual({ state: 'all' })
      expect(queries.filter((query) => query.cursor)).toHaveLength(1)
    })

    // M1.20 (Amendment 17): a paging request written in a form no pattern of the source scan sees
    // (a query built in a variable, the name taken from the refusal) fails here as on the API,
    // before a test's interceptor.
    it.each([
      ['a page number', '2'],
      ['an empty value', ''],
    ])(
      'the fake refuses a page number sent through the API client, %s: a 400 on that field with the API’s text',
      async (_, nextPage) => {
        let interceptAsked = false
        const backend = as('director', many(), () => {
          interceptAsked = true
          return undefined
        })
        const query = { state: 'all' as const, [OFFSET_PAGE_REFUSED.field]: nextPage }
        const { data, error, response } = await api.GET('/api/v1/notifications', {
          params: { query },
        })
        // The parameter left the client, with its value.
        expect(listRequests(backend)).toEqual([query])
        expect(response.status).toBe(400)
        expect(data).toBeUndefined()
        expect(error).toEqual({
          type: 'about:blank',
          title: 'Invalid request',
          status: 400,
          detail: 'Check the highlighted fields.',
          errors: [{ field: 'page', message: OFFSET_PAGE_REFUSED.message }],
        })
        expect(interceptAsked).toBe(false)
      },
    )
  })

  it('drops an unusable tab or page from the address', async () => {
    as('director')
    const { router } = renderRoute('/alerts?state=closed&page=-1&cursor=no%20cursor&row=51')
    await shown()
    expect(router.state.location.search).toEqual({})
    expect(screen.getByRole('tab', { name: 'Open' })).toHaveAttribute('aria-selected', 'true')
  })
})

describe('the list’s live region (useAnnouncedStatus, S3.6 review; timing in S3.7)', () => {
  const OPEN = 'Loading your open alerts…'
  const ALL = 'Loading all your alerts…'

  /*
   * With the hook's real timing: animation frames and time-outs are faked together (a frame comes
   * every 16 ms), so each step can be taken on its own. The message must wait for a frame (the
   * region empty in it), and then for ANNOUNCE_DELAY_MS from that frame.
   */
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['requestAnimationFrame', 'cancelAnimationFrame', 'setTimeout', 'clearTimeout'],
    })
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  /** A region showing the hook's words for a message the test sets; every render is logged. */
  function host(initial = '', { strict = false } = {}) {
    const renders: { message: string; shown: string }[] = []
    let setMessage: (message: string) => void = () => {}
    function Region({ message }: { message: string }) {
      const shown = useAnnouncedStatus(message)
      renders.push({ message, shown })
      return (
        <p role="status" data-slot="probe">
          {shown}
        </p>
      )
    }
    function Host() {
      const [message, set] = useState(initial)
      setMessage = set
      return <Region message={message} />
    }
    // Strict Mode renders twice and mounts the effects, cleans them up and mounts them again.
    const view = render(
      strict ? (
        <StrictMode>
          <Host />
        </StrictMode>
      ) : (
        <Host />
      ),
    )
    const region = () => view.container.querySelector('[data-slot="probe"]')!
    /** No render shows anything but its own message, or nothing. */
    const neverStale = () =>
      renders.every(({ message, shown }) => shown === '' || shown === message)
    /** How many times `text` went into the region (each is one announcement). */
    const handedOver = (text: string) =>
      renders.filter((entry, index) => entry.shown === text && renders[index - 1]?.shown !== text)
        .length
    return {
      renders,
      region,
      neverStale,
      handedOver,
      set: (message: string) => act(() => setMessage(message)),
      unmount: view.unmount,
    }
  }
  const nextFrame = () => act(() => vi.advanceTimersToNextFrame())
  const wait = (ms: number) => act(() => vi.advanceTimersByTime(ms))

  it('a first visit: the region is inserted empty and the message follows only after a frame and the delay', () => {
    const { region, renders, neverStale } = host(OPEN)
    // Inserted with the wait already on: empty, and nothing but a frame request pending.
    expect(region()).toHaveTextContent(/^$/)
    expect(renders[0]).toEqual({ message: OPEN, shown: '' })
    expect(vi.getTimerCount()).toBe(1)

    // The frame comes: the region is still empty in it; the hand-over is only now timed.
    nextFrame()
    expect(region()).toHaveTextContent(/^$/)
    wait(ANNOUNCE_DELAY_MS - 1)
    expect(region()).toHaveTextContent(/^$/)
    wait(1)
    expect(region()).toHaveTextContent(OPEN)
    expect(vi.getTimerCount()).toBe(0)
    expect(neverStale()).toBe(true)
  })

  it('the delay counts from the frame, never from the start of the wait', () => {
    const { region, set } = host()
    set(OPEN)
    expect(region()).toHaveTextContent(/^$/)
    // As long as the delay from the start: the frame came within it, so its time-out has not run.
    wait(ANNOUNCE_DELAY_MS)
    expect(region()).toHaveTextContent(/^$/)
    wait(16)
    expect(region()).toHaveTextContent(OPEN)
  })

  it('a wait that ends before the hand-over is never announced (before the frame, or after it)', () => {
    const { region, renders, neverStale, set } = host()
    set(OPEN)
    set('')
    expect(vi.getTimerCount()).toBe(0)

    set(OPEN)
    nextFrame()
    wait(ANNOUNCE_DELAY_MS - 1)
    set('')
    expect(vi.getTimerCount()).toBe(0)
    wait(1_000)
    expect(region()).toHaveTextContent(/^$/)
    expect(renders.some((entry) => entry.shown === OPEN)).toBe(false)
    expect(neverStale()).toBe(true)
  })

  it('the wait is over: the region empties at once, and the line is never put back', () => {
    const { region, neverStale, handedOver, set } = host()
    set(OPEN)
    nextFrame()
    wait(ANNOUNCE_DELAY_MS)
    expect(region()).toHaveTextContent(OPEN)
    set('')
    expect(region()).toHaveTextContent(/^$/)
    wait(1_000)
    expect(region()).toHaveTextContent(/^$/)
    expect(handedOver(OPEN)).toBe(1)
    expect(neverStale()).toBe(true)
  })

  it('another tab while a hand-over is pending: only the wait for the tab now shown appears, after its own frame and delay', () => {
    const { region, renders, neverStale, set } = host()
    set(OPEN)
    nextFrame()
    set(ALL)
    // Open's pending time-out is gone; All's frame request is the only thing waiting.
    expect(vi.getTimerCount()).toBe(1)
    wait(ANNOUNCE_DELAY_MS)
    expect(region()).toHaveTextContent(/^$/)
    wait(16)
    expect(region()).toHaveTextContent(ALL)
    expect(renders.some((entry) => entry.shown === OPEN)).toBe(false)

    // Back to Open while All's wait is shown: All's line goes at once and Open's waits its turn.
    set(OPEN)
    expect(region()).toHaveTextContent(/^$/)
    nextFrame()
    wait(ANNOUNCE_DELAY_MS)
    expect(region()).toHaveTextContent(OPEN)
    const leftAll = renders.findLastIndex((entry) => entry.message === ALL) + 1
    expect(renders.slice(leftAll).some((entry) => entry.shown === ALL)).toBe(false)
    expect(neverStale()).toBe(true)
  })

  it('a message that comes back is handed over afresh, never shown at once, and once per wait', () => {
    const { region, renders, neverStale, handedOver, set } = host()
    set(OPEN)
    nextFrame()
    wait(ANNOUNCE_DELAY_MS)
    set('')
    const before = renders.length
    set(OPEN)
    // The same words as before, but a new wait: the render that starts it shows nothing.
    expect(renders[before]).toEqual({ message: OPEN, shown: '' })
    expect(region()).toHaveTextContent(/^$/)
    nextFrame()
    wait(ANNOUNCE_DELAY_MS)
    expect(region()).toHaveTextContent(OPEN)
    // Further renders of the same wait schedule nothing and change nothing.
    set(OPEN)
    expect(vi.getTimerCount()).toBe(0)
    expect(handedOver(OPEN)).toBe(2)
    expect(neverStale()).toBe(true)
  })

  it('unmounting while a hand-over is pending cancels it (before the frame, and after it)', () => {
    const early = host(OPEN)
    expect(vi.getTimerCount()).toBe(1)
    early.unmount()
    expect(vi.getTimerCount()).toBe(0)

    const late = host(OPEN)
    nextFrame()
    expect(vi.getTimerCount()).toBe(1)
    late.unmount()
    expect(vi.getTimerCount()).toBe(0)
    wait(1_000)
    expect(late.renders.some((entry) => entry.shown === OPEN)).toBe(false)
  })

  it('under Strict Mode: the replayed effect leaves one pending hand-over, the message goes in once, and unmounting cancels it', async () => {
    const { region } = host(OPEN, { strict: true })
    // Mounted, cleaned up and mounted again: the first frame request is cancelled, one is left.
    expect(vi.getTimerCount()).toBe(1)
    expect(region()).toHaveTextContent(/^$/)
    // Every text the region takes from here on (observer callbacks run as microtasks).
    const texts: string[] = []
    const observer = new MutationObserver(() => texts.push(region().textContent ?? ''))
    observer.observe(region(), { childList: true, characterData: true, subtree: true })
    const observed = () => act(async () => {})
    try {
      nextFrame()
      // In the frame: still empty, and only the one time-out waiting.
      expect(vi.getTimerCount()).toBe(1)
      expect(region()).toHaveTextContent(/^$/)
      wait(ANNOUNCE_DELAY_MS)
      await observed()
      expect(region()).toHaveTextContent(OPEN)
      expect(vi.getTimerCount()).toBe(0)
      // Nothing more is scheduled or inserted later.
      wait(1_000)
      nextFrame()
      await observed()
      expect(texts).toEqual([OPEN])
    } finally {
      observer.disconnect()
    }

    // Unmounting while the hand-over waits cancels it, before the frame and after it.
    const early = host(OPEN, { strict: true })
    expect(vi.getTimerCount()).toBe(1)
    early.unmount()
    expect(vi.getTimerCount()).toBe(0)
    const late = host(OPEN, { strict: true })
    nextFrame()
    expect(vi.getTimerCount()).toBe(1)
    late.unmount()
    expect(vi.getTimerCount()).toBe(0)
    wait(1_000)
    expect(late.renders.some((entry) => entry.shown === OPEN)).toBe(false)
  })
})

describe('CRE alerts (S3b.11)', () => {
  beforeAll(async () => {
    await import('./AlertsPage')
  }, 60_000)
  beforeEach(() => resetSession())
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  const CRE_MEANING =
    'An isolate in this culture was recorded with CRE (carbapenemase or carbapenem resistance).'

  it("micro.head: each culture's row named apart (raised in different minutes), no QC run column, findings in the heading and help, and no QC lots asked for", async () => {
    const older = creAlert(1)
    const newer = creAlert(2)
    const backend = asMe(MICRO_HEAD, [older, newer])
    renderRoute('/alerts')
    await shown()
    expect(
      screen.getByText(
        'Cultures with CRE saved in Microbiology. Acknowledge an alert once you have looked at it.',
      ),
    ).toBeVisible()
    await waitFor(() => expect(shownCount()).toBe('Alerts (2)'))

    // A reader who can get no QC alert has no QC run column; the rule column is the finding.
    const headers = () =>
      within(table())
        .getAllByRole('columnheader')
        .map((header) => header.textContent)
    const microHeaders = [
      'Raised (Guyana time)',
      'Department',
      'Test',
      'Finding',
      'Status',
      'Actions',
    ]
    expect(headers()).toEqual(microHeaders)

    const [first, second] = rows()
    const resultId = newer.subject.resultId!
    expect(first).toHaveAttribute('data-result-id', resultId)
    expect(first).not.toHaveAttribute('data-run-id')
    expect(within(first!).getByRole('rowheader')).toHaveTextContent(
      asRead(formatDateTime(newer.createdAt)),
    )
    expect(cellsOf(first!).slice(0, 4)).toEqual(['Microbiology', 'Culture', 'CRE', 'Open'])
    // Each culture's alert has a name of its own: its finding and the time it was raised.
    const name = (alert: Notification) =>
      `Culture result with CRE raised ${formatDateTime(alert.createdAt)}`
    expect(name(newer)).not.toBe(name(older))
    const link = within(first!).getByRole('link', { name: `View result: ${name(newer)}` })
    expect(link).toHaveTextContent('View result')
    // The address holds the result's internal id only (D37).
    expect(link).toHaveAttribute('href', `/d/micro/results/${resultId}`)
    expect(
      within(second!).getByRole('link', { name: `View result: ${name(older)}` }),
    ).toHaveAttribute('href', `/d/micro/results/${older.subject.resultId}`)

    const meanings = screen.getByRole('region', { name: 'What the findings mean' })
    expect(
      within(meanings)
        .getAllByRole('term')
        .map((term) => term.textContent),
    ).toEqual(['CRE'])
    expect(within(meanings).getByRole('definition')).toHaveTextContent(CRE_MEANING)
    expect(screen.queryByRole('region', { name: 'What the rules mean' })).not.toBeInTheDocument()

    // Acknowledging says which one.
    const user = userEvent.setup()
    await user.click(within(first!).getByRole('button', { name: `Acknowledge: ${name(newer)}` }))
    const notice = await screen.findByText(asRead(`Alert acknowledged: ${name(newer)}.`))
    expect(notice.closest('[data-slot="acknowledge-outcome"]')).toHaveFocus()
    await waitFor(() => expect(rows()).toHaveLength(1))

    // The All tab has the same columns: nothing moves between the tabs.
    await user.click(screen.getByRole('tab', { name: 'All' }))
    await waitFor(() => expect(rows()).toHaveLength(2))
    expect(headers()).toEqual(microHeaders)

    // Microbiology has no QC: a page with only CRE alerts asks for no control lots.
    expect(lotRequests(backend)).toEqual([])
  })

  it('the Director: a Haem/Chem QC alert and a CRE alert raised together, the QC one first, rules and findings named, lots for Haem/Chem only', async () => {
    const qc = qcAlert(1)
    // Raised at the same moment; the API lists the CRE one first (higher id).
    const cre = creAlert(2, { createdAt: qc.createdAt })
    const backend = asMe(DIRECTOR_WITH_MICRO, [qc, cre])
    renderRoute('/alerts')
    await shown()
    expect(
      screen.getByText(
        'Rejected QC runs in your departments and cultures with CRE saved in Microbiology. Acknowledge an alert once you have looked at it.',
      ),
    ).toBeVisible()
    expect(
      within(table())
        .getAllByRole('columnheader')
        .map((header) => header.textContent),
    ).toEqual([
      'Raised (Guyana time)',
      'Department',
      'Test',
      'Rule or finding',
      'QC run (Guyana time)',
      'Status',
      'Actions',
    ])
    // The QC alert's level and chart link come from Haem/Chem's lots.
    await within(rows()[0]!).findByRole('link', { name: /^View chart: / })
    const [first, second] = rows()
    expect(first).toHaveAttribute('data-run-id', qc.subject.runId!)
    expect(first).not.toHaveAttribute('data-result-id')
    expect(cellsOf(first!).slice(0, 3)).toEqual([
      'Haematology/Chemistry',
      'Glucose (level 1)',
      '1-3s',
    ])
    expect(second).toHaveAttribute('data-result-id', cre.subject.resultId!)
    // No QC run: a dash, read as "None".
    expect(cellsOf(second!).slice(0, 5)).toEqual([
      'Microbiology',
      'Culture',
      'CRE',
      '–None',
      'Open',
    ])
    const name = `Culture result with CRE raised ${formatDateTime(cre.createdAt)}`
    expect(within(second!).getByRole('link', { name: `View result: ${name}` })).toHaveAttribute(
      'href',
      `/d/micro/results/${cre.subject.resultId}`,
    )
    expect(within(second!).getByRole('button', { name: `Acknowledge: ${name}` })).toBeEnabled()
    // Each row: its link, then Acknowledge.
    for (const row of [first!, second!]) {
      const actions = within(row).getAllByRole('cell')[5]!
      expect(
        Array.from(actions.querySelectorAll('a, button')).map((control) => control.textContent),
      ).toEqual([row === first ? 'View chart' : 'View result', 'Acknowledge'])
    }
    // The rules and findings on the page: the Westgard rule first, then CRE.
    const meanings = screen.getByRole('region', { name: 'What the rules and findings mean' })
    expect(
      within(meanings)
        .getAllByRole('term')
        .map((term) => term.textContent),
    ).toEqual(['1-3s', 'CRE'])
    expect(meanings).toHaveTextContent(`CRE${CRE_MEANING}`)
    // Control lots for the QC alert's department only, never for Microbiology.
    expect(new Set(lotRequests(backend))).toEqual(new Set(['haem-chem']))
  })

  it('no link to the result without RESULT_READ in Microbiology (the API then sends no test)', async () => {
    const withoutResults: Me = {
      ...MICRO_HEAD,
      departments: MICRO_HEAD.departments.map((department) => ({
        ...department,
        permissions: department.permissions.filter((permission) => permission !== 'RESULT_READ'),
      })),
    }
    const alert = creAlert(1)
    asMe(withoutResults, [
      { ...alert, subject: { type: 'RESULT', resultId: alert.subject.resultId } },
    ])
    renderRoute('/alerts')
    await shown()
    const [row] = rows()
    expect(cellsOf(row!).slice(0, 3)).toEqual(['Microbiology', '–None', 'CRE'])
    expect(within(row!).queryByRole('link')).not.toBeInTheDocument()
    expect(
      within(row!).getByRole('button', {
        name: `Acknowledge: Result with CRE raised ${formatDateTime(alert.createdAt)}`,
      }),
    ).toBeEnabled()
  })

  it.each([
    [
      'micro.head',
      MICRO_HEAD,
      'An alert appears here when a culture with CRE is saved in Microbiology.',
    ],
    [
      'haemchem.head',
      ME_FIXTURES['haemchem.head'],
      'An alert appears here when a QC run in one of your departments is rejected.',
    ],
    [
      'the Director',
      DIRECTOR_WITH_MICRO,
      'An alert appears here when a QC run in one of your departments is rejected, or when a culture with CRE is saved in Microbiology.',
    ],
  ])('%s: the empty lists say what can raise an alert', async (_who, me, sentence) => {
    asMe(me, [])
    const { router } = renderRoute('/alerts')
    expect(await screen.findByRole('heading', { level: 2, name: 'No open alerts.' })).toBeVisible()
    expect(
      screen.getByText(`${sentence} Alerts you have acknowledged are under All.`),
    ).toBeVisible()
    await router.navigate({ to: '/alerts', search: { state: 'all' } })
    expect(await screen.findByRole('heading', { level: 2, name: 'No alerts yet.' })).toBeVisible()
    expect(screen.getByText(sentence, { exact: true })).toBeVisible()
  })
})

describe('who sees alerts (S3.4)', () => {
  beforeEach(() => resetSession())
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
  })

  it.each(['director', 'haemchem.head', 'serology.head'] as const)(
    '%s has the Alerts link with the open count in the header',
    async (login) => {
      const backend = as(login, [qcAlert(1)])
      renderRoute('/alerts?state=all')
      await waitFor(() => expect(shownCount()).toBe('Alerts (1)'))
      expect(alertsLink()).toHaveAttribute('aria-current', 'page')
      expect(backend.requests('/api/v1/notifications/summary')).toHaveLength(1)
    },
  )

  it('the Alerts link is not marked current on other pages', async () => {
    as('director', [qcAlert(1)])
    renderRoute('/departments')
    await screen.findByRole('heading', { level: 1, name: 'Departments' })
    await waitFor(() => expect(shownCount()).toBe('Alerts (1)'))
    expect(alertsLink()).not.toHaveAttribute('aria-current')
  })

  // D63 (S3.4b): Admin holds ALERT_READ but is never sent an alert, so it is treated like data entry.
  it.each(['admin', 'haemchem.entry', 'serology.entry'] as const)(
    '%s has no Alerts link, never asks, and /alerts is not found',
    async (login) => {
      const backend = as(login)
      renderRoute('/alerts')
      expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
      expect(screen.queryByRole('link', { name: /^Alerts/ })).not.toBeInTheDocument()
      expect(
        backend.fetch.mock.calls.filter(([input]) =>
          new URL((input as Request).url).pathname.startsWith('/api/v1/notifications'),
        ),
      ).toEqual([])
    },
  )

  it('a header count that cannot be read says so, and never looks like zero', async () => {
    const backend = as('haemchem.head', [qcAlert(1)], (request) =>
      new URL(request.url).pathname === '/api/v1/notifications/summary'
        ? jsonResponse(500, problem(500, 'Internal Server Error'))
        : undefined,
    )
    renderRoute('/alerts?state=all')
    await shown()
    // Asked, and asked once more (one retry), both refused.
    await waitFor(() => expect(backend.requests('/api/v1/notifications/summary')).toHaveLength(2), {
      timeout: 4000,
    })
    await waitFor(() => expect(shownCount()).toBe('Alerts (count not loaded)'))
    expect(alertsLink()).toHaveAccessibleName('Alerts, open count could not be loaded')
  })
})

describe('a result opened from an alert knows where it came from (S3.6)', () => {
  beforeAll(async () => {
    await import('./AlertsPage')
  }, 60_000)
  beforeEach(() => resetSession())
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('"View result" puts the tab in the history state, not the address', async () => {
    const alert = creAlert(1)
    asMe(MICRO_HEAD, [alert])
    const { router } = renderRoute('/alerts?state=all')
    await shown()
    await waitFor(() => expect(rows()).toHaveLength(1))
    const user = userEvent.setup()
    await user.click(within(rows()[0]!).getByRole('link', { name: /^View result: / }))
    await waitFor(() =>
      expect(router.state.location.pathname).toBe(`/d/micro/results/${alert.subject.resultId}`),
    )
    expect(router.state.location.state).toMatchObject({ chartBack: 'all-alerts' })
    expect(router.state.location.searchStr).toBe('')
  })
})
