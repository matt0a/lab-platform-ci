import path from 'node:path'

import { type Browser, type Locator, type Page } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { findBannedRenderedStyles } from './support/bannedStyles.ts'
import { expectFacilityRow } from './support/facilityRow.ts'
import { IDENTIFIER_PATTERNS } from './support/identifiers.ts'
import { requireRealFacilityWrites } from './support/realFacilityWrites.ts'

/*
 * The CRE alert (plan S3b.11), on the seeded backend. This journey writes:
 * `haemchem.entry` first enters a rejected glucose QC run (a 1-3s on level 1)
 * through the QC run form, so the Director's list later holds a QC alert
 * beside the CRE one; then `micro.entry` registers a blood sample at a real
 * facility and saves a culture with two CRE isolates (Klebsiella pneumoniae
 * and Escherichia coli). The backend raises one CRE alert for every
 * Microbiology lab head and the Director (D52, D63). Pages already open must
 * show it within one refresh of the header count (60 s polling), with no
 * reload; `haemchem.head` gets nothing, `micro.entry` has no alerts at all.
 * The alert's link opens the culture's result page, addressed by the result's
 * internal id only (D37), whose Sample section names the facility that sent
 * the sample (S3b.14), for `micro.head` and the Director. The Director
 * acknowledges it; `micro.head`'s stays open.
 *
 * Alerts are found by the ids the server gave (the row's data-result-id and
 * data-run-id), never by their time. The counts are exact deltas from this
 * spec's own sign-ins; a CRE alert of an earlier run delivered late by the
 * event recovery (minutes) would show as a failure, not a false pass (README).
 *
 * File order (one worker, sorted by name): after `amr-stories.spec.ts`, which
 * asserts no CRE at any real facility on a fresh seed and must run first;
 * before `culture-form.spec.ts` and `micro-entry.spec.ts`, the other writers.
 * Never against the demo or rehearsal database (D66). Needs the backend seeded
 * up to today (E2E_SEED_ANCHOR unset or today in Guyana), like alerts.spec.ts.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the CRE alert journey in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the seeded backend to run the CRE alert journey.')
// Every test here writes, or opens, a resistant culture at a real facility (D66).
requireRealFacilityWrites()

const GUYANA_TODAY = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Guyana' }).format(
  new Date(),
)
const SEED_ANCHOR = process.env.E2E_SEED_ANCHOR
if (SEED_ANCHOR && SEED_ANCHOR !== GUYANA_TODAY) {
  throw new Error(
    `cre-alert.spec.ts needs a backend seeded up to today (${GUYANA_TODAY}); E2E_SEED_ANCHOR is ${SEED_ANCHOR}.`,
  )
}
// Alerts pages only, which show no facility (D66: no screenshot of CRE at a real hospital).
const SCREENSHOTS = path.resolve(import.meta.dirname, '../../.verification/stage3b-s3b.11')

/** QC results may still be prepared just after a start (503); the pages ask again by themselves. */
const QC_TIMEOUT = 60_000
/** One refresh of the header count (S3.4: every 60 s), with room for the alert to be raised. */
const ONE_REFRESH = 75_000
/** 5.62 against 5.0 ± 0.15 mmol/L: +4.13 SD, a 1-3s (and a 1-2s, which raises nothing). */
const HIGH_LEVEL_1 = '5.62'
const REJECT_RULES = new Set(['1-3s', '2-2s', 'R-4s', '4-1s', '10x'])
/** This spec's QC run moment: minutes before now that no other spec uses (alerts.spec 3-6, qc.spec 2, 3 and 10 on). */
const RUN_MINUTES_AGO = 7
/** A real facility from facilities.json that no other writing spec uses. */
const FACILITY = { code: 'WDRH', name: 'West Demerara Regional Hospital', region: '3' }
const CRE_MEANING =
  'An isolate in this culture was recorded with CRE (carbapenemase or carbapenem resistance).'

function watchConsole(page: Page) {
  const problems: string[] = []
  page.on('console', (message) => {
    if (message.type() === 'error' || message.type() === 'warning') problems.push(message.text())
  })
  page.on('pageerror', (error) => problems.push(error.message))
  return problems
}

/**
 * Every address the page asks for or shows, from the moment it is called
 * (micro-entry.spec.ts). The app puts internal ids in addresses, never a
 * patient code or an accession number (D37).
 */
function watchAddresses(page: Page) {
  const addresses: string[] = []
  page.on('request', (request) => addresses.push(request.url()))
  page.on('framenavigated', (frame) => {
    if (frame === page.mainFrame()) addresses.push(frame.url())
  })
  return addresses
}

function identifiersIn(addresses: readonly string[], known: readonly string[]) {
  const patterns = IDENTIFIER_PATTERNS.filter(([name]) =>
    ['patient code', 'accession number'].includes(name),
  )
  return addresses.flatMap((address) => {
    // A form-encoded value has "+" for a space (S3b.14 privacy check): read it as one.
    const text = decodeURIComponent(address.replaceAll('+', ' '))
    return [
      ...patterns.flatMap(([name, pattern]) => (pattern.test(text) ? [`${name}: ${address}`] : [])),
      ...known.filter((value) => value && text.includes(value)).map((v) => `${v}: ${address}`),
    ]
  })
}

interface Session {
  page: Page
  consoleProblems: string[]
  addresses: string[]
  close: () => Promise<void>
}

/** A new browser context signed in as `login`, at 1366×768 unless said otherwise. */
async function open(
  browser: Browser,
  login: string,
  viewport = { width: 1366, height: 768 },
): Promise<Session> {
  const context = await browser.newContext({ viewport })
  const page = await context.newPage()
  const consoleProblems = watchConsole(page)
  const addresses = watchAddresses(page)
  await page.goto('/login')
  await page.getByLabel('Username').fill(login)
  await page.getByLabel('Password').fill(PASSWORD)
  await page.getByRole('button', { name: 'Sign in' }).click()
  // Generous: the backend and the preview server may still be cold.
  await expect(page.getByRole('banner').getByRole('button', { name: 'Sign out' })).toBeVisible({
    timeout: 30_000,
  })
  return { page, consoleProblems, addresses, close: () => context.close() }
}

async function expectNoBannedStyles(page: Page) {
  await page.evaluate(() => document.fonts.ready)
  expect(await findBannedRenderedStyles(page)).toEqual([])
}

const alertsLink = (page: Page) => page.getByRole('banner').getByRole('link', { name: /^Alerts/ })

/**
 * The header's open count, once it is known, from the link's name ("Alerts,
 * 2 open" → 2, "Alerts, none open" → 0); its visible text must agree
 * (alerts.spec.ts). Name and text are read in one go.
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
const resultRows = (page: Page, resultId: string) =>
  alertsTable(page).locator(`tr[data-result-id="${resultId}"]`)

/** Formatted dates carry no-break spaces (formatDate); the rows are compared with plain ones. */
const NO_BREAK_SPACE = String.fromCharCode(0xa0)

/** Text as read, with the formatted dates' no-break spaces made plain. */
const plain = (text: string | null) => (text ?? '').replaceAll(NO_BREAK_SPACE, ' ').trim()

/**
 * A CRE alert's name (S3b.11 UI review), from its row: "Culture result with
 * CRE raised <the row's raised time>", the same in its link and its button.
 */
async function creAlertName(row: Locator): Promise<string> {
  const raised = plain(await row.getByRole('rowheader').textContent())
  expect(raised).toMatch(/^\d{1,2} [A-Z][a-z]{2} \d{4}, \d{2}:\d{2}$/)
  const name = `Culture result with CRE raised ${raised}`
  expect(plain(await row.getByRole('link').getAttribute('aria-label'))).toBe(`View result: ${name}`)
  expect(plain(await row.getByRole('button').getAttribute('aria-label'))).toBe(
    `Acknowledge: ${name}`,
  )
  return name
}

/** The signed-in tab's bearer token, for a direct API read (micro-entry.spec.ts). */
async function bearer(page: Page) {
  const token = await page.evaluate(
    () =>
      (JSON.parse(window.sessionStorage.getItem('nphrl.session')!) as { accessToken: string })
        .accessToken,
  )
  return { Authorization: `Bearer ${token}` }
}

/** The header's column names. */
const columnHeaders = async (page: Page) =>
  (await alertsTable(page).getByRole('columnheader').allTextContents()).map(plain)

/** The row's cells as read: department, test, rule, QC run time, status, actions. */
async function rowCells(row: Locator): Promise<string[]> {
  return (await row.getByRole('cell').allTextContents()).map((text) =>
    text.replaceAll(NO_BREAK_SPACE, ' ').trim(),
  )
}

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
 * `page`'s user (alerts.spec.ts); returns the run's id and the reject rules it
 * broke, from the server's answer, never assumed.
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
  await expect(page.getByRole('group', { name: 'Saved QC run' })).toBeVisible({ timeout: 30_000 })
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

interface SavedCulture {
  resultId: string
  accession: string
  patientCode: string
}

/**
 * As `micro.entry`: register a blood sample at FACILITY and save a culture
 * with two CRE isolates (Klebsiella pneumoniae and Escherichia coli), through
 * the forms. Returns the ids from the server's answers.
 */
async function saveCreCulture(page: Page): Promise<SavedCulture> {
  const nav = page.getByRole('navigation', { name: 'Main navigation' })
  await nav.getByRole('link', { name: 'Register sample' }).click()
  await expect(page).toHaveURL(/\/d\/micro\/samples\/new$/)
  await expect(page.getByRole('textbox', { name: 'Patient code' })).toBeEnabled()
  await page.getByRole('radio', { name: 'Male', exact: true }).check()
  await page.getByRole('combobox', { name: 'Age band' }).selectOption('35-44')
  await page.getByRole('combobox', { name: 'Region' }).selectOption(FACILITY.region)
  await page.getByRole('combobox', { name: 'Facility' }).selectOption(FACILITY.code)
  // Received now (the form's default, Guyana time); one minute back keeps it out of the future.
  const time = page.getByRole('textbox', { name: 'Time received (24-hour, Guyana time)' })
  const [hours, minutes] = (await time.inputValue()).split(':').map(Number)
  const total = Math.max(0, hours! * 60 + minutes! - 1)
  await time.fill(
    `${String(Math.floor(total / 60)).padStart(2, '0')}:${String(total % 60).padStart(2, '0')}`,
  )
  await expectNoBannedStyles(page)
  const registered = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' && response.url().endsWith('/api/v1/samples'),
  )
  await page.getByRole('button', { name: 'Register sample' }).click()
  const sampleResponse = await registered
  expect(sampleResponse.status()).toBe(201)
  const sample = (await sampleResponse.json()) as {
    accessionNo: string
    patientCode: string
    facility: { code: string; name: string } | null
  }
  expect(sample.facility).toEqual({ code: FACILITY.code, name: FACILITY.name })

  await page.getByRole('link', { name: `Enter a result for ${sample.accessionNo}` }).click()
  await expect(page).toHaveURL(/\/d\/micro\/results\/new/)
  await page.getByRole('combobox', { name: 'Test' }).selectOption('culture')
  await expect(page.getByRole('group', { name: 'Sample found' })).toContainText(sample.accessionNo)
  await page.getByRole('radio', { name: 'Blood' }).check()
  await page.getByRole('radio', { name: 'Organism isolated' }).check()
  const isolates = page.getByRole('region', { name: 'Isolates' })
  const isolate = (n: number) => isolates.getByRole('group', { name: `Isolate ${n}` })
  const fill = async (n: number, organism: string) => {
    await isolate(n).getByRole('combobox', { name: 'Organism' }).selectOption(organism)
    await isolate(n).getByRole('checkbox', { name: 'Resistance screen complete' }).check()
    await isolate(n)
      .getByRole('group', { name: 'Resistance phenotypes detected' })
      .getByRole('checkbox', { name: /^CRE/ })
      .check()
  }
  await fill(1, 'KLEBSIELLA_PNEUMONIAE')
  await page.getByRole('button', { name: 'Add isolate' }).click()
  await fill(2, 'ESCHERICHIA_COLI')
  await expectNoBannedStyles(page)

  const created = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' && response.url().endsWith('/api/v1/results'),
  )
  await page.getByRole('button', { name: 'Save result' }).click()
  const saved = await created
  expect(saved.status()).toBe(201)
  const result = (await saved.json()) as { id: string; attributes: { isolates?: unknown[] } }
  expect(result.attributes.isolates).toEqual([
    { organism: 'KLEBSIELLA_PNEUMONIAE', screen_complete: true, phenotypes: ['CRE'] },
    { organism: 'ESCHERICHIA_COLI', screen_complete: true, phenotypes: ['CRE'] },
  ])
  await expect(page.getByText(`Result saved: Culture for ${sample.accessionNo}`)).toBeVisible()
  await expectNoBannedStyles(page)
  return { resultId: result.id, accession: sample.accessionNo, patientCode: sample.patientCode }
}

/**
 * The table fits the main column with no horizontal scroll (the page's or the
 * table's own), and every Acknowledge button starts at the same x, within 1 px
 * (S3b.11, "Table fit").
 */
async function expectTableFitsAndButtonsLineUp(page: Page) {
  const sizes = await alertsTable(page).evaluate((table) => {
    const main = table.closest('main')!
    const container = table.parentElement!
    return {
      table: table.getBoundingClientRect().right,
      main: main.getBoundingClientRect().right,
      containerScroll: container.scrollWidth,
      containerClient: container.clientWidth,
      pageScroll: document.documentElement.scrollWidth,
      pageClient: document.documentElement.clientWidth,
    }
  })
  expect(sizes.table, JSON.stringify(sizes)).toBeLessThanOrEqual(sizes.main + 0.5)
  expect(sizes.containerScroll, JSON.stringify(sizes)).toBeLessThanOrEqual(sizes.containerClient)
  expect(sizes.pageScroll, JSON.stringify(sizes)).toBeLessThanOrEqual(sizes.pageClient)
  const lefts = await alertsTable(page)
    .getByRole('button', { name: /^Acknowledge: / })
    .evaluateAll((buttons) => buttons.map((button) => button.getBoundingClientRect().x))
  expect(lefts.length).toBeGreaterThan(1)
  expect(Math.max(...lefts) - Math.min(...lefts), JSON.stringify(lefts)).toBeLessThanOrEqual(1)
}

async function shoot(page: Page, name: string) {
  if (!process.env.E2E_SCREENSHOTS) return
  for (const viewport of [
    { width: 1366, height: 768 },
    { width: 1920, height: 1080 },
  ]) {
    await page.setViewportSize(viewport)
    await page.evaluate(() => document.fonts.ready)
    await page.screenshot({
      path: path.join(SCREENSHOTS, `${name}-${viewport.width}x${viewport.height}.png`),
      fullPage: true,
      animations: 'disabled',
    })
  }
  await page.setViewportSize({ width: 1366, height: 768 })
}

test.describe('CRE alert (S3b.11)', () => {
  test.describe.configure({ timeout: 400_000 })

  test('a culture with CRE saved by micro.entry reaches micro.head and the Director within one refresh, links to its result page, and acknowledging is per user', async ({
    browser,
  }) => {
    // A QC alert first, so the Director's list later holds a QC row beside the CRE row.
    const haemEntry = await open(browser, 'haemchem.entry')
    const qcRun = await enterRejectedGlucoseRun(haemEntry.page, RUN_MINUTES_AGO)
    await expectNoBannedStyles(haemEntry.page)
    expect(haemEntry.consoleProblems).toEqual([])
    await haemEntry.close()

    // The Director: wait until the run's alerts are in their list, then stay on the hub.
    const director = await open(browser, 'director')
    await director.page.goto('/alerts')
    await expect(async () => {
      await director.page.reload()
      await expect(runRows(director.page, qcRun.id)).toHaveCount(qcRun.rejectRules.length, {
        timeout: 2_000,
      })
    }).toPass({ timeout: ONE_REFRESH })
    await director.page.goto('/hub')
    await expect(
      director.page.getByRole('heading', { level: 1, name: 'Director hub' }),
    ).toBeVisible()
    const directorBefore = await openCount(director.page)

    // Two micro.head sessions (S3b.11 UI review): `head` has /alerts open shortly before the save and
    // returns to it a few seconds after (within the app's 30 s stale time: the list is asked for
    // again on every visit); `firstVisit` stays on its results and opens /alerts only after the
    // save. Both header counts are cached from before the save; each must follow the list at once.
    // haemchem.head anywhere. Their counts now.
    const toResults = async (page: Page) => {
      await page
        .getByRole('navigation', { name: 'Main navigation' })
        .getByRole('link', { name: 'Results' })
        .click()
      await expect(page.getByRole('heading', { level: 1, name: 'Results' })).toBeVisible()
    }
    const head = await open(browser, 'micro.head')
    const firstVisit = await open(browser, 'micro.head')
    await toResults(firstVisit.page)
    const haemHead = await open(browser, 'haemchem.head')
    const haemHeadBefore = await openCount(haemHead.page)
    const entry = await open(browser, 'micro.entry')
    // Microbiology data entry: no Alerts link.
    await expect(alertsLink(entry.page)).toHaveCount(0)

    // `head` reads its alerts, then moves on to its results just before the save.
    await alertsLink(head.page).click()
    await expect(head.page).toHaveURL('/alerts')
    await expect(head.page.getByRole('heading', { level: 1, name: 'Alerts' })).toBeVisible()
    await expect(
      head.page.getByText(
        'Cultures with CRE saved in Microbiology. Acknowledge an alert once you have looked at it.',
      ),
    ).toBeVisible()
    await expect(
      alertsTable(head.page).or(
        head.page.getByRole('heading', { level: 2, name: 'No open alerts.' }),
      ),
    ).toBeVisible()
    const headBefore = await openCount(head.page)
    expect(await openCount(firstVisit.page)).toBe(headBefore)
    await toResults(head.page)
    const leftAlerts = Date.now()

    // micro.entry saves the culture.
    const culture = await saveCreCulture(entry.page)
    const identifiers = [culture.accession, culture.patientCode]
    // No address carries these either, now that the result page names the facility (S3b.14).
    const inNoAddress = [...identifiers, FACILITY.code, FACILITY.name]
    expect(identifiersIn(entry.addresses, inNoAddress)).toEqual([])
    expect(entry.consoleProblems).toEqual([])
    await entry.close()

    // The alert is raised just after the save: the API says when micro.head has it.
    const headers = await bearer(head.page)
    await expect
      .poll(
        async () => {
          const answer = await head.page.request.get('/api/v1/notifications/summary', { headers })
          return ((await answer.json()) as { open: number }).open
        },
        { timeout: 30_000 },
      )
      .toBe(headBefore + 1)
    /*
     * What this run proved, as annotations in the report (S3b.11 code review, round 2), never as
     * failures (a slow runner must not fail the spec): whether the returning session came back
     * within the 30 s stale time, and whether each header had already counted the alert by its
     * own 60 s poll before /alerts was opened (then the count check proves less for that session).
     */
    const STALE_TIME_MS = 30_000
    const note = (description: string) =>
      test.info().annotations.push({ type: 'note', description })
    const noteCounted = async (session: Session, who: string) => {
      const counted = (await openCount(session.page)) !== headBefore
      note(
        `${who}: header had already counted the alert before /alerts was opened: ${counted ? 'yes' : 'no'}`,
      )
    }

    // `head` returns to /alerts a few seconds after leaving it: the new row and the count, both
    // well before the 60 s poll.
    await noteCounted(head, 'returning session')
    const away = Date.now() - leftAlerts
    await alertsLink(head.page).click()
    note(
      `returning session: back on /alerts ${Math.round(away / 1000)} s after leaving it; within the 30 s stale time: ${away < STALE_TIME_MS ? 'yes' : 'no'}`,
    )
    await expect(head.page).toHaveURL('/alerts')
    await expect(resultRows(head.page, culture.resultId)).toHaveCount(1, { timeout: 10_000 })
    await expect.poll(() => openCount(head.page), { timeout: 10_000 }).toBe(headBefore + 1)

    // `firstVisit` opens /alerts for the first time: the same.
    await noteCounted(firstVisit, 'first-visit session')
    await alertsLink(firstVisit.page).click()
    await expect(firstVisit.page).toHaveURL('/alerts')
    await expect(resultRows(firstVisit.page, culture.resultId)).toHaveCount(1, { timeout: 10_000 })
    await expect.poll(() => openCount(firstVisit.page), { timeout: 10_000 }).toBe(headBefore + 1)
    await expectNoBannedStyles(firstVisit.page)
    expect(identifiersIn(firstVisit.addresses, inNoAddress)).toEqual([])
    expect(firstVisit.consoleProblems).toEqual([])
    await firstVisit.close()

    const row = resultRows(head.page, culture.resultId)
    await expect(row).toHaveCount(1)
    expect(await rowCells(row)).toEqual([
      'Microbiology',
      'Culture',
      'CRE',
      'Open',
      'View resultAcknowledge',
    ])
    expect(await columnHeaders(head.page)).toEqual([
      'Raised (Guyana time)',
      'Department',
      'Test',
      'Finding',
      'Status',
      'Actions',
    ])
    const creName = await creAlertName(row)
    await expect(row.getByText('Open', { exact: true })).toHaveAttribute('data-variant', 'error')
    await expect(head.page.getByRole('region', { name: 'What the findings mean' })).toContainText(
      `CRE${CRE_MEANING}`,
    )
    // The row and the page name no accession number, patient code or facility.
    const rowText = (await row.textContent()) ?? ''
    for (const value of [...identifiers, FACILITY.name, FACILITY.code]) {
      expect(rowText).not.toContain(value)
    }
    const pageText = (await head.page.locator('body').textContent()) ?? ''
    for (const value of [...identifiers, FACILITY.name]) expect(pageText).not.toContain(value)
    await expectNoBannedStyles(head.page)
    await shoot(head.page, 'alerts-cre-micro-head')

    // The Director's hub, open all along: the count rises by exactly 1 by itself.
    await expect
      .poll(() => openCount(director.page), { timeout: ONE_REFRESH })
      .toBe(directorBefore + 1)

    // haemchem.head: nothing new, also after a reload.
    await haemHead.page.reload()
    await expect(
      haemHead.page.getByRole('banner').getByRole('button', { name: 'Sign out' }),
    ).toBeVisible()
    expect(await openCount(haemHead.page)).toBe(haemHeadBefore)
    expect(haemHead.consoleProblems).toEqual([])
    await haemHead.close()

    // The link opens the culture's result page (its internal id only), with both CRE isolates.
    await row.getByRole('link', { name: /^View result: Culture result with CRE raised / }).click()
    await expect(head.page).toHaveURL(new RegExp(`/d/micro/results/${culture.resultId}$`))
    await expect(head.page.getByRole('heading', { level: 1, name: 'Culture result' })).toBeVisible()
    const isolates = head.page.getByRole('table', { name: 'Isolates' })
    await expect(isolates.getByRole('rowheader')).toHaveText(['1', '2'])
    await expect(isolates.getByRole('cell')).toHaveText([
      'Klebsiella pneumoniae',
      'Yes',
      'CRE',
      'Escherichia coli',
      'Yes',
      'CRE',
    ])
    // The facility that sent the sample, in the Sample section (S3b.14, D85).
    await expectFacilityRow(head.page, `${FACILITY.code} – ${FACILITY.name}`)
    await expectNoBannedStyles(head.page)
    await head.page.goBack()
    await expect(resultRows(head.page, culture.resultId)).toHaveCount(1)

    // The Director's alerts at 1366×768: the QC rows and the CRE row together, fitting.
    await alertsLink(director.page).click()
    await expect(director.page).toHaveURL('/alerts')
    const creRow = resultRows(director.page, culture.resultId)
    await expect(creRow).toHaveCount(1, { timeout: QC_TIMEOUT })
    await expect(runRows(director.page, qcRun.id)).toHaveCount(qcRun.rejectRules.length)
    expect((await rowCells(creRow)).slice(0, 5)).toEqual([
      'Microbiology',
      'Culture',
      'CRE',
      '–None',
      'Open',
    ])
    // Rules and findings for a reader of both; the same name for the alert as micro.head's.
    expect(await columnHeaders(director.page)).toContain('Rule or finding')
    expect(await creAlertName(creRow)).toBe(creName)
    await expect(
      creRow.getByRole('link', { name: /^View result: Culture result with CRE raised / }),
    ).toHaveAttribute('href', `/d/micro/results/${culture.resultId}`)
    // The QC row names its level once the Haem/Chem lots are in.
    const qcRow = runRows(director.page, qcRun.id).filter({ hasText: '1-3s' })
    await expect(qcRow.getByRole('cell').nth(1)).toHaveText('Glucose (level 1)')
    await expect(qcRow.getByRole('link', { name: /^View chart: / })).toBeVisible()
    const meanings = director.page.getByRole('region', {
      name: 'What the rules and findings mean',
    })
    await expect(meanings).toContainText('1-3sOne reading more than 3 SD from the mean.')
    await expect(meanings).toContainText(`CRE${CRE_MEANING}`)
    await expectTableFitsAndButtonsLineUp(director.page)
    await expectNoBannedStyles(director.page)
    await shoot(director.page, 'alerts-qc-and-cre-director')

    // The Director follows the CRE row to the culture: the same Facility row (S3b.14); then back.
    await creRow
      .getByRole('link', { name: /^View result: Culture result with CRE raised / })
      .click()
    await expect(director.page).toHaveURL(new RegExp(`/d/micro/results/${culture.resultId}$`))
    await expect(
      director.page.getByRole('heading', { level: 1, name: 'Culture result' }),
    ).toBeVisible()
    await expectFacilityRow(director.page, `${FACILITY.code} – ${FACILITY.name}`)
    await expectNoBannedStyles(director.page)
    await director.page.goBack()
    await expect(director.page).toHaveURL('/alerts')
    await expect(creRow).toHaveCount(1, { timeout: QC_TIMEOUT })

    // The Director acknowledges the CRE alert: their count drops by 1.
    await creRow
      .getByRole('button', { name: /^Acknowledge: Culture result with CRE raised / })
      .click()
    const outcome = director.page.locator('[data-slot="acknowledge-outcome"]')
    await expect(outcome).toBeFocused({ timeout: 15_000 })
    // The notice says which alert.
    expect(plain(await outcome.textContent())).toBe(`Alert acknowledged: ${creName}.`)
    await expect.poll(() => openCount(director.page), { timeout: 30_000 }).toBe(directorBefore)
    await expect(resultRows(director.page, culture.resultId)).toHaveCount(0)
    await expectNoBannedStyles(director.page)

    // micro.head's alert stays open, also after a reload.
    await head.page.reload()
    const stillOpen = resultRows(head.page, culture.resultId)
    await expect(stillOpen).toHaveCount(1, { timeout: QC_TIMEOUT })
    await expect(stillOpen.getByText('Open', { exact: true })).toBeVisible()
    await expect(
      stillOpen.getByRole('button', { name: /^Acknowledge: Culture result with CRE raised / }),
    ).toBeEnabled()
    expect(await creAlertName(stillOpen)).toBe(creName)
    expect(await openCount(head.page)).toBe(headBefore + 1)

    // The watch saw the result page, addressed by the result's internal id …
    expect(
      head.addresses.filter((address) => address.includes(`/d/micro/results/${culture.resultId}`)),
    ).not.toEqual([])
    // … and no address visited by anyone carried the accession number, the patient code or the
    // facility (S3b.14).
    for (const session of [head, director]) {
      expect(identifiersIn(session.addresses, inNoAddress)).toEqual([])
    }
    expect(head.consoleProblems).toEqual([])
    expect(director.consoleProblems).toEqual([])
    await head.close()
    await director.close()
  })
})
