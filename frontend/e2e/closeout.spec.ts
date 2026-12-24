import { type Page, type Response } from '@playwright/test'
import { expect, test } from './support/test.ts'

/*
 * Stage 2 close-out, charts and dashboards (plan S2.16, unit b2), on the
 * seeded stack: where the data starts comes from the API's `dataFrom` (the
 * test-count tile and the weekly volume chart), the "counts include today"
 * line on the dashboard and the hub, the Released and Status column help on
 * the results list, and the Levey-Jennings "Readings start" note. Each state
 * still reaches the page-ready marker (S2.11). Read-only.
 *
 * Needs the backend seeded up to today (E2E_SEED_ANCHOR unset or today in
 * Guyana): the seed's 180 days end today, so a range reaching further back
 * starts before the data.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the close-out journeys in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the seeded backend to run the close-out journeys.')

const GUYANA_TODAY = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Guyana' }).format(
  new Date(),
)
const SEED_ANCHOR = process.env.E2E_SEED_ANCHOR
if (SEED_ANCHOR && SEED_ANCHOR !== GUYANA_TODAY) {
  throw new Error(
    `closeout.spec.ts needs a backend seeded up to today (${GUYANA_TODAY}); E2E_SEED_ANCHOR is ${SEED_ANCHOR}.`,
  )
}

/** Statistics and QC results may still be prepared just after a start (503). */
const FIGURES_TIMEOUT = 60_000
const TODAY_NOTE = 'Counts include today, which is not over yet, so they may still go up.'

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']

/** `yyyy-MM-dd` plus whole days. */
function addDays(date: string, days: number): string {
  const at = new Date(`${date}T12:00:00Z`)
  at.setUTCDate(at.getUTCDate() + days)
  return at.toISOString().slice(0, 10)
}

/** `2026-05-26` → a pattern for "26 May 2026" (any space between, as the page uses no-break ones). */
function datePattern(day: string): string {
  return `${Number(day.slice(8, 10))}\\s${MONTHS[Number(day.slice(5, 7)) - 1]}\\s${day.slice(0, 4)}`
}

/** The seeded period: the 180 days ending today in Guyana. */
const SEEDED_FROM = addDays(GUYANA_TODAY, -179)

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
  await expect(page.getByRole('heading', { level: 1, name: landing })).toBeVisible({
    timeout: 30_000,
  })
}

const tile = (page: Page, label: string) => page.getByRole('group', { name: label, exact: true })
const pageReady = (page: Page) =>
  expect(page.locator('#main-content')).toHaveAttribute('data-ready', 'true', {
    timeout: FIGURES_TIMEOUT,
  })

interface DashboardBody {
  range: { firstDay: string; lastDay: string }
  kpis: { label: string; metric: string; result: { dataFrom: string | null } | null }[]
}

/** A successful dashboard answer for this custom period. */
function customAnswer(code: string, from: string, to: string) {
  return (response: Response) => {
    const url = new URL(response.url())
    return (
      url.pathname === `/api/v1/departments/${code}/dashboard` &&
      url.searchParams.get('from') === from &&
      url.searchParams.get('to') === to &&
      response.status() === 200
    )
  }
}

/** The "Tests completed" KPI's dataFrom in a dashboard answer. */
function volumeDataFrom(body: DashboardBody): string {
  const kpi = body.kpis.find((entry) => entry.label === 'Tests completed')
  const dataFrom = kpi?.result?.dataFrom
  if (!dataFrom) throw new Error('No dataFrom on the "Tests completed" KPI')
  return dataFrom
}

async function openCustom(page: Page, code: string, from: string, to: string) {
  const answer = page.waitForResponse(customAnswer(code, from, to), { timeout: FIGURES_TIMEOUT })
  await page.goto(`/d/${code}?range=custom&from=${from}&to=${to}`)
  const body = (await (await answer).json()) as DashboardBody
  await expect(page.locator('[data-slot="dashboard-updated"]')).toHaveText(/^Figures for /, {
    timeout: FIGURES_TIMEOUT,
  })
  return body
}

test.describe('Stage 2 close-out: charts and dashboards (S2.16)', () => {
  test.describe.configure({ timeout: 180_000 })

  test('haemchem.head: the test count and the weekly chart start where the data does; today’s counts may still go up', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head', / dashboard$/)

    // The default 30 days end today: one line under the KPI row, on no tile.
    await expect(page.locator('[data-slot="dashboard-updated"]')).toHaveText(/^Figures for /, {
      timeout: FIGURES_TIMEOUT,
    })
    const todayLine = page.getByText(TODAY_NOTE, { exact: true })
    await expect(todayLine).toHaveCount(1)
    await expect(todayLine).toBeVisible()
    await expect(page.locator('[data-slot="kpi"]').filter({ hasText: TODAY_NOTE })).toHaveCount(0)
    await pageReady(page)

    // A period reaching back three weeks before the seed: the data starts inside it.
    const body = await openCustom(page, 'haem-chem', addDays(SEEDED_FROM, -21), GUYANA_TODAY)
    const dataFrom = volumeDataFrom(body)
    expect(dataFrom > body.range.firstDay).toBe(true)
    const starts = new RegExp(`Data starts ${datePattern(dataFrom)}\\.`)
    // The tile: the count and where the data starts, no comparison.
    const volume = tile(page, 'Tests completed')
    await expect(volume).toContainText(starts)
    await expect(volume).not.toContainText(/ vs |No data for/)
    // The weekly chart: the same day, from the API, and the weeks before it marked.
    const figure = page.getByRole('figure', { name: 'Tests completed per week' })
    await expect(figure.locator('[data-ready="true"]')).toBeVisible({ timeout: FIGURES_TIMEOUT })
    await expect(figure.locator('[data-slot="chart-notes"]')).toContainText(starts)
    await figure.getByRole('button', { name: /^Show data table: / }).click()
    await expect(figure.getByRole('table')).toContainText('(before the data starts)')
    await pageReady(page)

    // The comparison window straddles the start: no comparison, and why.
    await openCustom(page, 'haem-chem', addDays(dataFrom, 3), addDays(dataFrom, 9))
    await expect(tile(page, 'Tests completed')).toContainText(
      new RegExp(
        `Data starts ${datePattern(dataFrom)}, so there is no full earlier period to compare\\.`,
      ),
    )
    // That period ended long before today: no "counts include today" line.
    await expect(page.getByText(TODAY_NOTE, { exact: true })).toHaveCount(0)
    await pageReady(page)

    // 90 days compared with 13 whole weeks before: the chart says why its dates differ.
    await page.goto('/d/haem-chem?range=90d')
    const weekly = page.getByRole('figure', { name: 'Tests completed per week' })
    await expect(weekly.locator('[data-ready="true"]')).toBeVisible({ timeout: FIGURES_TIMEOUT })
    await expect(weekly.locator('[data-slot="chart-notes"]')).toContainText(
      'The chart compares whole weeks, so its dates differ from the figures above.',
    )
    expect(consoleProblems).toEqual([])
  })

  test('director: the hub says once, after its status line, that today’s counts may still go up', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'director', 'Director hub')
    const status = page.locator('[data-slot="hub-updated"]')
    await expect(status).toHaveText(/^Figures for /, { timeout: FIGURES_TIMEOUT })
    const line = page.getByText(TODAY_NOTE, { exact: true })
    await expect(line).toHaveCount(1)
    await expect(line).toBeVisible()
    // Its own paragraph right after the status line, never inside it or a panel.
    await expect(status).not.toContainText(TODAY_NOTE)
    expect(
      await status.evaluate(
        (element, note) => element.nextElementSibling?.textContent === note,
        TODAY_NOTE,
      ),
    ).toBe(true)
    await expect(
      page.locator('[data-slot="hub-panel"]').filter({ hasText: TODAY_NOTE }),
    ).toHaveCount(0)
    await pageReady(page)

    // A period ending yesterday: no line.
    const yesterday = addDays(GUYANA_TODAY, -1)
    await page.goto(`/hub?range=custom&from=${addDays(yesterday, -29)}&to=${yesterday}`)
    await expect(status).toHaveText(/^Figures for /, { timeout: FIGURES_TIMEOUT })
    await expect(page.getByText(TODAY_NOTE, { exact: true })).toHaveCount(0)
    expect(consoleProblems).toEqual([])
  })

  test('haemchem.head: the results list explains its Released and Status columns', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head', / dashboard$/)
    await page.goto('/d/haem-chem/results')
    const table = page.getByRole('table', { name: /^Results received / })
    await expect(table).toBeVisible({ timeout: FIGURES_TIMEOUT })
    const released =
      'When the result was released. Not released: the result has not been released yet.'
    const status =
      'Entered: the result has been entered. In this version, entering a result also releases it, unless Released says Not released.'
    const help = table.locator('caption [data-slot="results-column-help"]')
    await expect(help).toBeVisible()
    await expect(help).toContainText(released)
    await expect(help).toContainText(status)
    await expect(
      table.getByRole('columnheader', { name: 'Released', exact: true }),
    ).toHaveAccessibleDescription(released)
    await expect(
      table.getByRole('columnheader', { name: 'Status', exact: true }),
    ).toHaveAccessibleDescription(status)
    // The status filter offers only what the MVP uses (no Verified, D8).
    await expect(page.getByRole('combobox', { name: 'Status' }).locator('option')).toHaveText([
      'All statuses',
      'Entered',
    ])
    // At 1366×768 the page never scrolls sideways, the help line included.
    await page.setViewportSize({ width: 1366, height: 768 })
    await expect(help).toBeVisible()
    const sideways = await page.evaluate(() =>
      [document.documentElement, document.getElementById('main-content')].map((element) =>
        element ? element.scrollWidth - element.clientWidth : 0,
      ),
    )
    expect(sideways).toEqual([0, 0])
    await pageReady(page)
    expect(consoleProblems).toEqual([])
  })

  test('haemchem.head: a Levey-Jennings period starting before the first reading says when the readings start', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head', / dashboard$/)
    await page.goto('/d/haem-chem/qc?test=glucose')
    const runs = page.getByRole('table', { name: /^QC runs in / })
    await expect(runs).toBeVisible({ timeout: FIGURES_TIMEOUT })
    const href = await runs
      .getByRole('row')
      .nth(1)
      .getByRole('link', { name: /^Level 2 chart: / })
      .getAttribute('href')
    const lot = new URL(href!, page.url()).pathname
    // Three weeks before the seed: the x-axis starts at the first reading, so the page says so.
    await page.goto(`${lot}?range=custom&from=${addDays(SEEDED_FROM, -21)}&to=${GUYANA_TODAY}`)
    const figure = page.getByRole('figure', {
      name: 'Glucose level 2 control readings',
      exact: true,
    })
    await expect(figure.locator('[data-ready="true"]')).toBeVisible({ timeout: FIGURES_TIMEOUT })
    const note = figure
      .locator('[data-slot="chart-notes"] li')
      .filter({ hasText: /^Readings start / })
    await expect(note).toHaveCount(1)
    await expect(note).toBeVisible()
    await expect(note).toHaveText(/^Readings start \d{1,2}\s[A-Z][a-z]{2}\s\d{4}\.$/)
    await pageReady(page)
    expect(consoleProblems).toEqual([])
  })
})
