import path from 'node:path'

import { type Browser, type Locator, type Page } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { answerRecipientAlerts } from './support/alertPages.ts'
import { findBannedRenderedStyles } from './support/bannedStyles.ts'
import {
  expectAvailableStep,
  expectUnavailableStep,
  holdList,
  horizontal,
  pagerLineOf,
  pressHeldAtSamePoint,
  stepBoxes,
  stepOf,
} from './support/pager.ts'

/*
 * Alerts screen and header count (plan S3.4), on the seeded backend. These
 * journeys write: `haemchem.entry` enters a glucose QC run whose level 1 is
 * far above its target (a 1-3s, so the run is rejected) through the QC run
 * form (S2.9b), at a moment of its own a few minutes before now. The backend
 * raises an alert per reject rule (S3.3, D52) for every Haem/Chem lab head
 * and the Director. Pages already open must show it within one refresh of
 * the header count (60 s polling), with no reload. Acknowledging clears the
 * count for the user who acknowledges, and only for that user.
 *
 * The run is found by the id the server gave it (the row's data-run-id),
 * never by its time, so other runs never meet it. Needs the backend seeded
 * up to today (E2E_SEED_ANCHOR unset or today in Guyana), like qc.spec.ts.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the alerts journeys in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the seeded backend to run the alerts journeys.')

const GUYANA_TODAY = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Guyana' }).format(
  new Date(),
)
const SEED_ANCHOR = process.env.E2E_SEED_ANCHOR
if (SEED_ANCHOR && SEED_ANCHOR !== GUYANA_TODAY) {
  throw new Error(
    `alerts.spec.ts needs a backend seeded up to today (${GUYANA_TODAY}); E2E_SEED_ANCHOR is ${SEED_ANCHOR}.`,
  )
}
const SCREENSHOTS = path.resolve(import.meta.dirname, '../../.verification/stage3-s3.4')

/** QC results may still be prepared just after a start (503); the pages ask again by themselves. */
const QC_TIMEOUT = 60_000
/** One refresh of the header count (S3.4: every 60 s), with room for the alert to be raised. */
const ONE_REFRESH = 75_000
/** 5.62 against 5.0 ± 0.15 mmol/L: +4.13 SD, a 1-3s (and a 1-2s, which raises nothing). */
const HIGH_LEVEL_1 = '5.62'
const REJECT_RULES = new Set(['1-3s', '2-2s', 'R-4s', '4-1s', '10x'])

function watchConsole(page: Page) {
  const problems: string[] = []
  page.on('console', (message) => {
    if (message.type() === 'error' || message.type() === 'warning') problems.push(message.text())
  })
  page.on('pageerror', (error) => problems.push(error.message))
  return problems
}

async function signIn(page: Page, login: string, landing: RegExp | string) {
  await page.goto('/login')
  await page.getByLabel('Username').fill(login)
  await page.getByLabel('Password').fill(PASSWORD)
  await page.getByRole('button', { name: 'Sign in' }).click()
  // Generous: when this spec runs first, the backend and the preview server are still cold.
  await expect(page.getByRole('heading', { level: 1, name: landing })).toBeVisible({
    timeout: 30_000,
  })
}

async function open(
  browser: Browser,
  login: string,
  landing: RegExp | string,
  viewport?: { width: number; height: number },
) {
  const context = await browser.newContext(viewport ? { viewport } : {})
  const page = await context.newPage()
  const consoleProblems = watchConsole(page)
  await signIn(page, login, landing)
  return { context, page, consoleProblems }
}

/**
 * The alerts table fits inside its bordered card at the page's size: the
 * table no wider than the card, and nothing in any cell wider than the cell
 * (a cut-off Acknowledge button, a date running into the next column).
 * S3.4 UI review, rounds 1 and 2.
 */
async function expectTableFitsCard(page: Page) {
  const sizes = await alertsTable(page).evaluate((element) => ({
    table: Math.ceil(element.getBoundingClientRect().width),
    card: Math.floor(element.parentElement!.getBoundingClientRect().width),
    scroll: element.parentElement!.scrollWidth,
    client: element.parentElement!.clientWidth,
    spilling: Array.from(element.querySelectorAll('th, td'))
      .filter((cell) => cell.scrollWidth > cell.clientWidth + 1)
      .map(
        (cell) => `${(cell.textContent ?? '').trim()} (${cell.scrollWidth} > ${cell.clientWidth})`,
      ),
  }))
  expect(sizes.table, JSON.stringify(sizes)).toBeLessThanOrEqual(sizes.card)
  expect(sizes.scroll, JSON.stringify(sizes)).toBeLessThanOrEqual(sizes.client)
  expect(sizes.spilling).toEqual([])
}

async function expectNoBannedStyles(page: Page) {
  await page.evaluate(() => document.fonts.ready)
  expect(await findBannedRenderedStyles(page)).toEqual([])
}

const alertsLink = (page: Page) => page.getByRole('banner').getByRole('link', { name: /^Alerts/ })

/**
 * Synthetic open alerts of one recipient (M1.16): one per entry of `minutesAgo`, raised that many
 * minutes before now, on a rejected Haem/Chem run of `test`; ids under `prefix`, so two
 * recipients' alerts never share one. Synthetic records only.
 */
function syntheticAlerts(minutesAgo: readonly number[], prefix: string, test: string) {
  const now = Date.now()
  return minutesAgo.map((minutes, index) => ({
    id: `00000000-0000-7000-${prefix}-${String(index + 1).padStart(12, '0')}`,
    createdAt: new Date(now - minutes * 60_000).toISOString(),
    department: { code: 'haem-chem', name: 'Haematology/Chemistry' },
    message: `${test} QC run rejected by rule 1-3s`,
    ruleCode: '1-3s',
    state: 'OPEN',
    acknowledgedAt: null,
    subject: {
      type: 'QC_RUN',
      runId: `00000000-0000-7000-c${prefix.slice(1)}-${String(index + 1).padStart(12, '0')}`,
      lotId: '00000000-0000-7000-a000-000000000001',
      runAt: new Date(now - (minutes + 1) * 60_000).toISOString(),
      test: { code: test.toLowerCase(), name: test },
    },
  }))
}

/**
 * The header's open count, once it is known, from the link's name ("Alerts,
 * 2 open" → 2, "Alerts, none open" → 0); its visible text must agree
 * ("Alerts (2)", "Alerts (0)"). Waits while it is still just "Alerts" (not
 * yet loaded). Name and text are read in one go, so a poll landing between
 * two reads cannot make them disagree.
 */
async function openCount(page: Page): Promise<number> {
  const link = alertsLink(page)
  await expect(link).toHaveAccessibleName(/^Alerts, (none|[\d,]+) open$/, { timeout: 30_000 })
  const { name, text } = await link.evaluate((element) => ({
    name: element.getAttribute('aria-label') ?? '',
    text: (element.textContent ?? '').trim(),
  }))
  const match = /^Alerts, ([\d,]+) open$/.exec(name)
  expect(name).toMatch(/^Alerts, (none|[\d,]+) open$/)
  expect(text).toBe(`Alerts (${match ? match[1] : '0'})`)
  return match ? Number(match[1]!.replace(/,/g, '')) : 0
}

const alertsTable = (page: Page) =>
  page.getByRole('table', {
    name: /^(Your open alerts|All your alerts, open and acknowledged), newest first\.$/,
  })
const runRows = (page: Page, runId: string) =>
  alertsTable(page).locator(`tr[data-run-id="${runId}"]`)

/** The Guyana calendar date and 24-hour time of the moment `minutes` before now, together. */
function runMoment(minutes: number): { date: string; time: string } {
  const moment = new Date(Date.now() - minutes * 60_000)
  const date = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Guyana' }).format(moment)
  const time = new Intl.DateTimeFormat('en-GB', {
    timeZone: 'America/Guyana',
    hour: '2-digit',
    minute: '2-digit',
    hourCycle: 'h23',
  }).format(moment)
  return { date, time }
}

/**
 * Enter a rejected glucose run (1-3s on level 1) through the QC run form as
 * `page`'s user; returns the run's id and the reject rules it broke, from the
 * server's answer.
 */
async function enterRejectedGlucoseRun(
  page: Page,
  minutesAgo: number,
): Promise<{ id: string; rejectRules: string[] }> {
  const moment = runMoment(minutesAgo)
  await page.goto('/d/haem-chem/qc/new')
  await expect(page.getByRole('heading', { level: 1, name: 'Enter QC run' })).toBeVisible({
    timeout: QC_TIMEOUT,
  })
  const test = page.getByRole('combobox', { name: 'Test' })
  await expect(test).toBeEnabled()
  await test.selectOption('glucose')
  await page.getByLabel(/^Date of the run/).fill(moment.date)
  await page
    .getByRole('textbox', { name: 'Time of the run (24-hour, Guyana time)' })
    .fill(moment.time)
  await page.getByRole('textbox', { name: 'Level 1 (mmol/L)' }).fill(HIGH_LEVEL_1)
  await page.getByRole('textbox', { name: 'Level 2 (mmol/L)' }).fill('15.0')
  const created = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      new URL(response.url()).pathname === '/api/v1/qc/runs' &&
      response.status() === 201,
  )
  await page.getByRole('button', { name: 'Save QC run' }).click()
  const run = (await (await created).json()) as {
    id: string
    status: string
    readings: { violations: string[] }[]
  }
  expect(run.status).toBe('REJECTED')
  const saved = page.getByRole('group', { name: 'Saved QC run' })
  await expect(saved).toBeVisible({ timeout: 30_000 })
  await expect(saved.getByText('Rejected', { exact: true })).toBeVisible()
  const rejectRules = [
    ...new Set(
      run.readings.flatMap((reading) =>
        reading.violations.filter((rule) => REJECT_RULES.has(rule)),
      ),
    ),
  ]
  expect(rejectRules).toContain('1-3s')
  return { id: run.id, rejectRules }
}

/**
 * Enter a Dengue IgM kit-control run whose negative control reads Positive
 * (a kit control mismatch, so the run is rejected) as `page`'s user
 * (`serology.entry`); returns the run's id. The negative control, not the
 * positive one: qc.spec.ts counts the seeded positive-control mismatch, and
 * this spec runs before it on the same backend.
 */
async function enterRejectedKitRun(page: Page, minutesAgo: number): Promise<string> {
  const moment = runMoment(minutesAgo)
  await page.goto('/d/serology/qc/new')
  await expect(page.getByRole('heading', { level: 1, name: 'Enter QC run' })).toBeVisible({
    timeout: QC_TIMEOUT,
  })
  const test = page.getByRole('combobox', { name: 'Test' })
  await expect(test).toBeEnabled()
  await test.selectOption('dengue_igm')
  await page.getByLabel(/^Date of the run/).fill(moment.date)
  await page
    .getByRole('textbox', { name: 'Time of the run (24-hour, Guyana time)' })
    .fill(moment.time)
  await page
    .getByRole('group', { name: /^Negative control/ })
    .getByRole('radio', { name: 'Positive', exact: true })
    .check()
  await page
    .getByRole('group', { name: /^Positive control/ })
    .getByRole('radio', { name: 'Positive', exact: true })
    .check()
  const created = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      new URL(response.url()).pathname === '/api/v1/qc/runs' &&
      response.status() === 201,
  )
  await page.getByRole('button', { name: 'Save QC run' }).click()
  const run = (await (await created).json()) as { id: string; status: string }
  expect(run.status).toBe('REJECTED')
  await expect(page.getByRole('group', { name: 'Saved QC run' })).toBeVisible({ timeout: 30_000 })
  return run.id
}

/** Acknowledge every open alert on the Open tab, one by one, until it is empty. */
async function acknowledgeAll(page: Page) {
  for (let round = 0; round < 500; round += 1) {
    const button = alertsTable(page)
      .getByRole('button', { name: /^Acknowledge: / })
      .first()
    if ((await page.getByRole('heading', { level: 2, name: 'No open alerts.' }).count()) > 0) return
    await button.click()
    await expect(page.locator('[data-slot="acknowledge-outcome"]')).toBeFocused({
      timeout: 15_000,
    })
    await expect(
      page.locator('[data-slot="acknowledge-outcome"]').getByText(/^Alert acknowledged: /),
    ).toBeVisible()
  }
  throw new Error('Too many open alerts to acknowledge.')
}

/** Formatted dates carry no-break spaces (formatDate); the rows are compared with plain ones. */
const NO_BREAK_SPACE = String.fromCharCode(0xa0)

/** The row's cells as read: department, test, rule, QC run time, status, actions. */
async function rowCells(row: Locator): Promise<string[]> {
  return (await row.getByRole('cell').allTextContents()).map((text) =>
    text.replaceAll(NO_BREAK_SPACE, ' ').trim(),
  )
}

test.describe('alerts (S3.4)', () => {
  test.describe.configure({ timeout: 300_000 })

  test('a rejected run entered by haemchem.entry reaches haemchem.head and the Director within one refresh; acknowledging clears the count for that user only', async ({
    browser,
  }) => {
    // Lab head and Director first, each on a page that stays open (no reload).
    const head = await open(browser, 'haemchem.head', / dashboard$/)
    await alertsLink(head.page).click()
    await expect(head.page).toHaveURL('/alerts')
    await expect(head.page.getByRole('heading', { level: 1, name: 'Alerts' })).toBeVisible()
    await expect(alertsLink(head.page)).toHaveAttribute('aria-current', 'page')
    const headBefore = await openCount(head.page)

    const director = await open(browser, 'director', 'Director hub')
    const directorBefore = await openCount(director.page)

    // Data entry: no Alerts in the header, and the page does not exist for them.
    const entry = await open(browser, 'haemchem.entry', / dashboard$/)
    await expect(entry.page.getByRole('banner').getByRole('link', { name: /^Alerts/ })).toHaveCount(
      0,
    )
    const { id: runId, rejectRules } = await enterRejectedGlucoseRun(entry.page, 3)
    await entry.page.goto('/alerts')
    await expect(
      entry.page.getByRole('heading', { level: 1, name: 'Page not found' }),
    ).toBeVisible()
    expect(entry.consoleProblems).toEqual([])

    // The lab head's open page shows the run's alerts (one per reject rule) by itself.
    await expect(runRows(head.page, runId)).toHaveCount(rejectRules.length, {
      timeout: ONE_REFRESH,
    })
    await expect
      .poll(() => openCount(head.page), { timeout: ONE_REFRESH })
      .toBe(headBefore + rejectRules.length)
    const row = runRows(head.page, runId).filter({ hasText: '1-3s' })
    // The level comes from the department's QC lots: the 1-3s is on level 1.
    await expect(row.getByRole('cell').nth(1)).toHaveText('Glucose (level 1)')
    const cells = await rowCells(row)
    expect(cells.slice(0, 3)).toEqual(['Haematology/Chemistry', 'Glucose (level 1)', '1-3s'])
    expect(cells[3]).toMatch(/^\d{1,2} [A-Z][a-z]{2} \d{4}, \d{2}:\d{2}$/)
    // The rule in plain words under the table.
    await expect(head.page.getByRole('region', { name: 'What the rules mean' })).toContainText(
      '1-3sOne reading more than 3 SD from the mean.',
    )
    await expect(row.getByText('Open', { exact: true })).toHaveAttribute('data-variant', 'error')
    await expectTableFitsCard(head.page)
    await expectNoBannedStyles(head.page)

    // The Director's hub, open all along: the header count rises by itself too.
    await expect
      .poll(() => openCount(director.page), { timeout: ONE_REFRESH })
      .toBe(directorBefore + rejectRules.length)

    // The link opens the run's Levey-Jennings chart (S2.9a), and back.
    await row
      .getByRole('link', { name: /^View chart: Levey-Jennings chart for the Glucose QC run of / })
      .click()
    await expect(head.page).toHaveURL(/\/d\/haem-chem\/qc\/[0-9a-f-]{36}$/)
    await expect(
      head.page.getByRole('figure', { name: 'Glucose level 1 control readings', exact: true }),
    ).toBeVisible({ timeout: QC_TIMEOUT })
    await head.page.goBack()
    await expect(runRows(head.page, runId)).toHaveCount(rejectRules.length)

    // The lab head acknowledges every open alert: the count clears for them.
    await acknowledgeAll(head.page)
    await expect(alertsLink(head.page)).toHaveAccessibleName('Alerts, none open')
    await expect(alertsLink(head.page)).toHaveText('Alerts (0)')
    // In All, the run's alerts read Acknowledged.
    await head.page.getByRole('tab', { name: 'All' }).click()
    await expect(head.page).toHaveURL('/alerts?state=all')
    await expect(runRows(head.page, runId)).toHaveCount(rejectRules.length)
    for (const acknowledged of await runRows(head.page, runId).all()) {
      await expect(acknowledged.getByText('Acknowledged', { exact: true })).toBeVisible()
      await expect(acknowledged.getByRole('button')).toHaveCount(0)
    }
    await expectTableFitsCard(head.page)
    await expectNoBannedStyles(head.page)
    expect(head.consoleProblems).toEqual([])

    // The Director's count is unchanged, also after a reload, and their alerts are still open.
    await director.page.reload()
    await expect(
      director.page.getByRole('heading', { level: 1, name: 'Director hub' }),
    ).toBeVisible()
    expect(await openCount(director.page)).toBe(directorBefore + rejectRules.length)
    await alertsLink(director.page).click()
    // A page load (the route's code and the list): as generous as the spec's other page loads.
    await expect(runRows(director.page, runId)).toHaveCount(rejectRules.length, {
      timeout: QC_TIMEOUT,
    })
    for (const open of await runRows(director.page, runId).all()) {
      await expect(open.getByRole('button', { name: /^Acknowledge: / })).toBeEnabled()
    }
    expect(director.consoleProblems).toEqual([])

    for (const context of [head.context, director.context, entry.context]) await context.close()
  })

  test('admin (D63, S3.4b): no Alerts link, /alerts not found, and no notification is asked for', async ({
    browser,
  }) => {
    const context = await browser.newContext()
    const page = await context.newPage()
    const consoleProblems = watchConsole(page)
    const asked: string[] = []
    page.on('request', (request) => {
      if (new URL(request.url()).pathname.startsWith('/api/v1/notifications'))
        asked.push(request.url())
    })
    await signIn(page, 'admin', 'Director hub')
    // The header has the user area and Sign out, but no Alerts link.
    await expect(page.getByRole('banner').getByRole('button', { name: 'Sign out' })).toBeVisible()
    await expect(page.getByRole('banner').getByRole('link', { name: /^Alerts/ })).toHaveCount(0)
    await page.goto('/alerts')
    await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    await page.goto('/alerts?state=all')
    await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    await expect(page.getByRole('banner').getByRole('link', { name: /^Alerts/ })).toHaveCount(0)
    expect(asked).toEqual([])
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
    await context.close()
  })

  test("the Director's widest rows (a Serology kit control beside Haem/Chem) fit the card at 1366×768 in both tabs, buttons lined up", async ({
    browser,
  }) => {
    // A kit-control mismatch in Serology and a 1-3s in Haem/Chem: the Director gets both.
    const serology = await open(browser, 'serology.entry', / dashboard$/)
    const kitRun = await enterRejectedKitRun(serology.page, 5)
    await serology.context.close()
    const haemChem = await open(browser, 'haemchem.entry', / dashboard$/)
    const glucose = await enterRejectedGlucoseRun(haemChem.page, 4)
    await haemChem.context.close()

    const director = await open(browser, 'director', 'Director hub')
    const page = director.page
    await page.goto('/alerts')
    // The alerts are raised just after the saves: ask again until both are there.
    await expect(async () => {
      await page.reload()
      await expect(runRows(page, kitRun)).toHaveCount(1, { timeout: 2_000 })
      await expect(runRows(page, glucose.id)).not.toHaveCount(0, { timeout: 2_000 })
    }).toPass({ timeout: 30_000 })

    // The kit control is named as the hub names it; its link goes to the test's rejected runs.
    const kit = runRows(page, kitRun)
    await expect(kit.getByRole('cell').nth(1)).toHaveText(/^Dengue IgM ELISA \(negative control\)$/)
    expect((await rowCells(kit)).slice(0, 3)).toEqual([
      'Serology',
      expect.stringMatching(/^Dengue IgM ELISA/),
      'Kit control mismatch',
    ])
    await expect(kit.getByRole('link', { name: /^View QC runs: / })).toHaveAttribute(
      'href',
      '/d/serology/qc?test=dengue_igm&status=rejected',
    )
    await expectTableFitsCard(page)
    // Every Acknowledge button starts at the same x, whatever the link before it.
    const lefts = await alertsTable(page)
      .getByRole('button', { name: /^Acknowledge: / })
      .evaluateAll((buttons) =>
        buttons.map((button) => Math.round(button.getBoundingClientRect().x)),
      )
    expect(lefts.length).toBeGreaterThan(1)
    expect(new Set(lefts).size).toBe(1)
    // Link and button of a row on one line.
    const link = await kit.getByRole('link', { name: /^View QC runs: / }).boundingBox()
    const button = await kit.getByRole('button', { name: /^Acknowledge: / }).boundingBox()
    expect(Math.abs(link!.y + link!.height / 2 - (button!.y + button!.height / 2))).toBeLessThan(2)
    const widthsOpen = await alertsTable(page)
      .getByRole('columnheader')
      .evaluateAll((headers) =>
        headers.map((header) => Math.round(header.getBoundingClientRect().width)),
      )

    // Acknowledged (with its time) beside open rows: All still fits, and no column moves.
    await kit.getByRole('button', { name: /^Acknowledge: / }).click()
    await expect(page.locator('[data-slot="acknowledge-outcome"]')).toBeFocused()
    await page.getByRole('tab', { name: 'All' }).click()
    await expect(page).toHaveURL('/alerts?state=all')
    await expect(kit.getByText('Acknowledged', { exact: true })).toBeVisible()
    await expect(kit.getByRole('cell').nth(4)).toContainText(/\d{2}:\d{2}$/)
    await expect(
      runRows(page, glucose.id)
        .first()
        .getByRole('button', { name: /^Acknowledge: / }),
    ).toBeVisible()
    await expectTableFitsCard(page)
    const widthsAll = await alertsTable(page)
      .getByRole('columnheader')
      .evaluateAll((headers) =>
        headers.map((header) => Math.round(header.getBoundingClientRect().width)),
      )
    expect(widthsAll).toEqual(widthsOpen)
    expect(director.consoleProblems).toEqual([])
    await director.context.close()
  })

  /*
   * Paging by cursor (M1.16), unconditional: a fresh seed raises no alerts, and raising more than
   * 50 through the application would change the QC lists other journeys read. So each recipient's
   * list (and header count) is answered in their browser context from synthetic alerts, paged by
   * cursor as the API pages it (support/alertPages.ts: the rule of NotificationService.scroll);
   * GETs only, nothing reaches the server. The API's own cursor paging is proven by the backend's
   * NotificationsApiIT (M1.13).
   */
  test('the Director pages the alerts by cursor: each alert once, the summary and short line of each page, First page, Back and Forward, a changed row on the last page (M1.16, M1.16a)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    const items = syntheticAlerts(
      Array.from({ length: 120 }, (_, index) => index + 1),
      'b000',
      'Glucose',
    )
    const asked = await answerRecipientAlerts(page, items)
    await signIn(page, 'director', 'Director hub')
    const summary = page.locator('[data-slot="alerts-summary"]')
    const pages = page.getByRole('navigation', { name: 'Pages' })
    const rows = () => alertsTable(page).locator('tbody tr').allTextContents()
    const step = async (name: 'Next page' | 'Previous page', text: string) => {
      await pages.getByRole('link', { name, exact: true }).click()
      await expect(summary).toHaveText(text)
    }

    // The list's answers can be held in the browser (Amendment 12), before the synthetic answers.
    const hold = await holdList(page, (url) => url.pathname === '/api/v1/notifications')
    await page.goto('/alerts')
    await expect(summary).toHaveText('Showing 1 to 50 of 120 open alerts, newest first.')
    // The pager's short line between its steps (Amendment 10); First page and Previous page unavailable.
    await expect(pagerLineOf(page)).toHaveText('1 to 50 of 120')
    await expectUnavailableStep(page, 'First page')
    await expectUnavailableStep(page, 'Previous page')
    // The steps' places (Amendment 12, Change 1): the same horizontal position and width on pages
    // 1, 2 and 3, whether a step is available or not and as the short line's digits grow.
    const stepsOnPageOne = horizontal(await stepBoxes(page))
    const pageOne = await rows()
    await step('Next page', 'Showing 51 to 100 of 120 open alerts, newest first.')
    await expect(summary).toBeFocused()
    await expect(pagerLineOf(page)).toHaveText('51 to 100 of 120')
    expect(horizontal(await stepBoxes(page))).toEqual(stepsOnPageOne)
    const pageTwo = await rows()
    const second = new URL(page.url())
    expect(second.searchParams.get('row')).toBe('51')
    await step('Next page', 'Showing 101 to 120 of 120 open alerts, newest first.')
    await expect(pagerLineOf(page)).toHaveText('101 to 120 of 120')
    expect(horizontal(await stepBoxes(page))).toEqual(stepsOnPageOne)
    const pageThree = await rows()
    const three = new URL(page.url())
    await expectUnavailableStep(page, 'Next page')
    // Each alert once over the three pages.
    const all = [...pageOne, ...pageTwo, ...pageThree]
    expect(all).toHaveLength(120)
    expect(new Set(all).size).toBe(120)
    // The list is asked for by cursor and tab only: never a page number, never the row.
    for (const query of asked) {
      expect(Object.keys(query).sort()).toEqual(query.cursor ? ['cursor', 'state'] : ['state'])
    }

    // "First page" from the third page (Amendment 10): the tab's first page, no cursor or row;
    // focus on the row count. Back: the third page again; Forward: the first page.
    // The third page is opened afresh, so the first page's answer is not cached and can be held:
    // the steps stay put, and a second press at the same point opens nothing more (Amendment 12).
    await page.goto(three.toString())
    await expect(summary).toHaveText('Showing 101 to 120 of 120 open alerts, newest first.')
    await expectAvailableStep(page, 'First page')
    expect(new URL(await pressHeldAtSamePoint(page, hold, 'First page')).search).toBe('')
    await expect(summary).toHaveText('Showing 1 to 50 of 120 open alerts, newest first.')
    await expect(summary).toBeFocused()
    expect(new URL(page.url()).search).toBe('')
    await expect(pagerLineOf(page)).toHaveText('1 to 50 of 120')
    expect(await rows()).toEqual(pageOne)
    await page.goBack()
    await expect(summary).toHaveText('Showing 101 to 120 of 120 open alerts, newest first.')
    expect(page.url()).toBe(three.toString())
    expect(await rows()).toEqual(pageThree)
    await expect(pagerLineOf(page)).toHaveText('101 to 120 of 120')
    await page.goForward()
    await expect(summary).toHaveText('Showing 1 to 50 of 120 open alerts, newest first.')
    expect(new URL(page.url()).search).toBe('')
    expect(await rows()).toEqual(pageOne)
    await expect(pagerLineOf(page)).toHaveText('1 to 50 of 120')
    await page.goBack()
    await expect(summary).toHaveText('Showing 101 to 120 of 120 open alerts, newest first.')

    await step('Previous page', 'Showing 51 to 100 of 120 open alerts, newest first.')
    expect(await rows()).toEqual(pageTwo)
    await page.goBack()
    await expect(summary).toHaveText('Showing 101 to 120 of 120 open alerts, newest first.')
    expect(await rows()).toEqual(pageThree)
    await page.goBack()
    await expect(summary).toHaveText('Showing 51 to 100 of 120 open alerts, newest first.')
    await page.goForward()
    await expect(summary).toHaveText('Showing 101 to 120 of 120 open alerts, newest first.')

    // The third page's address without its row: the same alerts, the line without positions.
    const withoutRow = new URL(three)
    withoutRow.search = new URLSearchParams(
      [...withoutRow.searchParams].filter(([key]) => key !== 'row'),
    ).toString()
    await page.goto(withoutRow.toString())
    await expect(summary).toHaveText('Showing 20 of 120 open alerts, newest first.')
    expect(await rows()).toEqual(pageThree)
    // Only the row changed on a middle page: the same alerts; row 7 cannot be contradicted there
    // (a page before it and a page after it), so the line follows the row, never used for data.
    const otherRow = new URL(second)
    otherRow.searchParams.set('row', '7')
    await page.goto(otherRow.toString())
    await expect(summary).toHaveText('Showing 7 to 56 of 120 open alerts, newest first.')
    expect(await rows()).toEqual(pageTwo)

    // The last page's address with the row changed, as typed (Amendment 10): the same alerts; the
    // last page would end at row 26, not 120, so neither the sentence nor the short line gives
    // positions; the address stays as typed.
    const typed = three.toString().replace('row=101', 'row=7')
    expect(typed).not.toBe(three.toString())
    await page.goto(typed)
    await expect(summary).toHaveText('Showing 20 of 120 open alerts, newest first.')
    await expect(pagerLineOf(page)).toHaveText('20 shown of 120')
    expect(await rows()).toEqual(pageThree)
    expect(page.url()).toBe(typed)
    // From there Previous page writes an address without a row: the position is not known.
    await stepOf(page, 'Previous page').click()
    await expect(page).not.toHaveURL(/[?&]row=/)
    await expect(page).toHaveURL(/[?&]cursor=[A-Za-z0-9_-]+/)
    await expect(summary).toHaveText('Showing 50 of 120 open alerts, newest first.')
    await expect(pagerLineOf(page)).toHaveText('50 shown of 120')
    expect(await rows()).toEqual(pageTwo)

    // A total with another number of digits (Amendment 12, Change 1), by data: 1,050 synthetic
    // alerts answered in this browser instead of 120; the steps keep their horizontal places.
    await answerRecipientAlerts(
      page,
      syntheticAlerts(
        Array.from({ length: 1050 }, (_, index) => index + 1),
        'b001',
        'Glucose',
      ),
    )
    await page.goto('/alerts')
    await expect(summary).toHaveText('Showing 1 to 50 of 1,050 open alerts, newest first.')
    expect(horizontal(await stepBoxes(page))).toEqual(stepsOnPageOne)
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test("a later page's link copied from the Director and opened by haemchem.head shows only their own alerts, the summary by the rule, and no error (M1.16)", async ({
    browser,
  }) => {
    // The Director's 120 Glucose alerts, a minute apart; haemchem.head's own six Creatinine
    // alerts, two newer and four older than the Director's 50th (the cursor of the second page).
    const directorAlerts = syntheticAlerts(
      Array.from({ length: 120 }, (_, index) => index + 1),
      'b000',
      'Glucose',
    )
    const headAlerts = syntheticAlerts([5, 20, 55, 70, 90, 200], 'e000', 'Creatinine')

    const director = await open(browser, 'director', 'Director hub')
    await answerRecipientAlerts(director.page, directorAlerts)
    await director.page.goto('/alerts')
    const directorSummary = director.page.locator('[data-slot="alerts-summary"]')
    await expect(directorSummary).toHaveText('Showing 1 to 50 of 120 open alerts, newest first.')
    await director.page
      .getByRole('navigation', { name: 'Pages' })
      .getByRole('link', { name: 'Next page', exact: true })
      .click()
    await expect(directorSummary).toHaveText('Showing 51 to 100 of 120 open alerts, newest first.')
    const copied = new URL(director.page.url())
    expect(copied.searchParams.get('cursor')).not.toBeNull()
    expect(copied.searchParams.get('row')).toBe('51')
    expect(director.consoleProblems).toEqual([])
    await director.context.close()

    // Opened by another recipient: the same address, their own rows only.
    const head = await open(browser, 'haemchem.head', / dashboard$/)
    const asked = await answerRecipientAlerts(head.page, headAlerts)
    await head.page.goto(`${copied.pathname}${copied.search}`)
    const summary = head.page.locator('[data-slot="alerts-summary"]')
    // Their four alerts older than the copied position; row 51 cannot be right for 6 in all,
    // so the line has no positions.
    await expect(summary).toHaveText('Showing 4 of 6 open alerts, newest first.')
    const rows = alertsTable(head.page).locator('tbody tr')
    await expect(rows).toHaveCount(4)
    for (const text of await rows.allTextContents()) {
      expect(text).toContain('Creatinine')
      expect(text).not.toContain('Glucose')
    }
    // The page asked for this cursor once, with the tab, and nothing else.
    expect(asked.filter((query) => query.cursor === copied.searchParams.get('cursor'))).toEqual([
      { state: 'open', cursor: copied.searchParams.get('cursor') },
    ])
    await expect(head.page.getByRole('main').getByRole('alert')).toHaveCount(0)
    await expectNoBannedStyles(head.page)
    expect(head.consoleProblems).toEqual([])
    await head.context.close()
  })
})

test.describe('screenshots', () => {
  test.skip(!process.env.E2E_SCREENSHOTS, 'Set E2E_SCREENSHOTS=1 to capture screenshots.')
  test.describe.configure({ timeout: 300_000 })

  for (const viewport of [
    { width: 1366, height: 768 },
    { width: 1920, height: 1080 },
  ]) {
    const size = `${viewport.width}x${viewport.height}`

    test(`alerts pages at ${size}`, async ({ browser }) => {
      const shoot = async (page: Page, name: string) => {
        await page.evaluate(() => document.fonts.ready)
        await page.screenshot({
          path: path.join(SCREENSHOTS, `${name}-${size}.png`),
          fullPage: true,
          // The tabs' 150 ms colour change is finished, not caught half-way.
          animations: 'disabled',
        })
      }

      // Two rejected runs, so the lists have something in them.
      const entry = await open(browser, 'haemchem.entry', / dashboard$/, viewport)
      const first = await enterRejectedGlucoseRun(entry.page, 6)
      const second = await enterRejectedGlucoseRun(entry.page, 4)
      await entry.page.goto('/alerts')
      await expect(
        entry.page.getByRole('heading', { level: 1, name: 'Page not found' }),
      ).toBeVisible()
      await shoot(entry.page, 'alerts-not-found-haemchem-entry')
      await entry.context.close()

      const head = await open(browser, 'haemchem.head', / dashboard$/, viewport)
      await head.page.goto('/alerts')
      // The alerts are raised just after the save: ask again until they are there.
      await expect(async () => {
        await head.page.reload()
        await expect(runRows(head.page, second.id)).not.toHaveCount(0, { timeout: 2_000 })
      }).toPass({ timeout: 30_000 })
      await shoot(head.page, 'alerts-open-haemchem-head')
      await runRows(head.page, first.id)
        .first()
        .getByRole('button', { name: /^Acknowledge: / })
        .click()
      await expect(head.page.locator('[data-slot="acknowledge-outcome"]')).toBeFocused()
      await shoot(head.page, 'alerts-acknowledged-haemchem-head')
      await head.page.getByRole('tab', { name: 'All' }).click()
      await expect(head.page).toHaveURL('/alerts?state=all')
      await expect(runRows(head.page, first.id).first()).toBeVisible()
      await shoot(head.page, 'alerts-all-haemchem-head')
      await acknowledgeAllFromOpen(head.page)
      await shoot(head.page, 'alerts-none-open-haemchem-head')
      await head.context.close()

      const director = await open(browser, 'director', 'Director hub', viewport)
      await openCount(director.page)
      // The hub's figures, not its loading line (statistics may still be prepared after a start).
      await expect(director.page.getByText('Loading the figures…')).toHaveCount(0, {
        timeout: QC_TIMEOUT,
      })
      await shoot(director.page, 'alerts-header-director-hub')
      await alertsLink(director.page).click()
      await expect(runRows(director.page, second.id).first()).toBeVisible()
      await shoot(director.page, 'alerts-open-director')
      await director.context.close()
    })
  }
})

/** Back to the Open tab, then acknowledge everything there. */
async function acknowledgeAllFromOpen(page: Page) {
  await page.getByRole('tab', { name: 'Open' }).click()
  await expect(page).toHaveURL('/alerts')
  await expect(
    page.getByRole('heading', { level: 2, name: 'No open alerts.' }).or(alertsTable(page)),
  ).toBeVisible()
  await acknowledgeAll(page)
}
