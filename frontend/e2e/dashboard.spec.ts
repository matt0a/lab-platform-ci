import path from 'node:path'

import { type Page, type Response } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { findBannedRenderedStyles } from './support/bannedStyles.ts'
import { navGroupButton, openNavGroup } from './support/navigation.ts'

/*
 * The department dashboard, part 1 (plan S2.8a): the Haem/Chem and Serology
 * dashboards for their own users and the Director, the time range in the URL
 * (7 → 90 days updates the URL and the numbers), the volume chart, department
 * isolation and a clean console. Needs a running backend with the seeded role
 * logins and the 180 days of synthetic data (see e2e/README.md). Read-only.
 *
 * The dashboard's periods are the server's (presets end on the server's
 * today), so the browser clock is never held here, and the backend must be
 * seeded up to today: the seed anchor is today in Guyana (CI computes it for
 * each run, S2.8a review). Then the 7 and 90 day presets both cover seeded
 * days, so the journey always proves a drawn chart and changing figures; the
 * empty period has a test of its own.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the dashboard journeys in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the seeded backend to run the dashboard journeys.')

/** Today in Guyana, `yyyy-MM-dd`. */
const GUYANA_TODAY = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Guyana' }).format(
  new Date(),
)
const SEED_ANCHOR = process.env.E2E_SEED_ANCHOR
if (SEED_ANCHOR && SEED_ANCHOR !== GUYANA_TODAY) {
  throw new Error(
    `dashboard.spec.ts needs a backend seeded up to today (${GUYANA_TODAY}); E2E_SEED_ANCHOR is ${SEED_ANCHOR}.`,
  )
}
const SCREENSHOTS = path.resolve(import.meta.dirname, '../../.verification/stage2-s2.8b')

/** Statistics may still be prepared just after a start (503); the page asks again by itself. */
const FIGURES_TIMEOUT = 30_000

const QC_PREPARING = 'Quality-control results are being prepared'

interface DashboardBody {
  range: { days: number; firstDay: string; lastDay: string; preset: string | null }
  previousRange: { days: number; firstDay: string; lastDay: string } | null
  kpis: { label: string; metric: string; result: { value: { count: number | null } } | null }[]
}

/** Console errors and warnings. */
function watchConsole(page: Page) {
  const problems: string[] = []
  page.on('console', (message) => {
    if (message.type() === 'error' || message.type() === 'warning') problems.push(message.text())
  })
  page.on('pageerror', (error) => problems.push(error.message))
  return problems
}

async function signIn(page: Page, login: string, landing: 'Dashboard' | 'Director hub') {
  await page.goto('/login')
  await page.getByLabel('Username').fill(login)
  await page.getByLabel('Password').fill(PASSWORD)
  await page.getByRole('button', { name: 'Sign in' }).click()
  await expect(
    page.getByRole('heading', {
      level: 1,
      name: landing === 'Dashboard' ? / dashboard$/ : 'Director hub',
    }),
  ).toBeVisible()
}

async function expectNoBannedStyles(page: Page) {
  await page.evaluate(() => document.fonts.ready)
  expect(await findBannedRenderedStyles(page)).toEqual([])
}

const navigation = (page: Page) => page.getByRole('navigation', { name: 'Main navigation' })
const tile = (page: Page, label: string) => page.getByRole('group', { name: label, exact: true })
const updated = (page: Page) => page.locator('[data-slot="dashboard-updated"]')

/** A successful dashboard answer for this department and preset. */
function dashboardAnswer(code: string, range: string) {
  return (response: Response) => {
    const url = new URL(response.url())
    return (
      url.pathname === `/api/v1/departments/${code}/dashboard` &&
      url.searchParams.get('range') === range &&
      response.status() === 200
    )
  }
}

/** The "Tests completed" count of a dashboard answer, as the page formats it. */
function testsCompleted(body: DashboardBody): number {
  const kpi = body.kpis.find((entry) => entry.label === 'Tests completed')
  const count = kpi?.result?.value.count
  if (count == null) throw new Error('No "Tests completed" KPI in the dashboard answer')
  return count
}

const formatCount = (count: number) => new Intl.NumberFormat('en-GB').format(count)

/** Figures settled: no "Updating the figures…", the KPI row drawn. */
async function figuresShown(page: Page) {
  await expect(updated(page)).toHaveText(/^Figures for /, { timeout: FIGURES_TIMEOUT })
}

/** The QC tile is either the run counts or the "being prepared" text, never a count while preparing. */
async function expectQcTile(page: Page) {
  const qc = tile(page, 'QC status')
  await expect(qc).toBeVisible()
  const text = (await qc.textContent()) ?? ''
  if (text.includes(QC_PREPARING)) {
    expect(text).not.toMatch(/\d/)
  } else {
    expect(text).toMatch(/\d+ rejected(Reject|Warning|Pass)of [\d,]+ runs?, |No QC runs/)
  }
}

/** The volume chart is drawn by ECharts (the wrapper sets data-ready once rendered). */
async function expectVolumeChart(page: Page, title: string | RegExp) {
  const figure = page.getByRole('figure', { name: title })
  await expect(figure.locator('[data-ready="true"]')).toBeVisible()
  await expect(figure.locator('svg').first()).toBeVisible()
}

test.describe('department dashboard (S2.8a)', () => {
  test('haemchem.head: KPIs, volume chart, and 7 → 90 days updates the URL and the numbers', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    const first = page.waitForResponse(dashboardAnswer('haem-chem', '30d'), {
      timeout: FIGURES_TIMEOUT,
    })
    await signIn(page, 'haemchem.head', 'Dashboard')
    await expect(page).toHaveURL('/d/haem-chem')
    await expect(navigation(page).getByRole('link', { name: 'Dashboard' })).toHaveAttribute(
      'aria-current',
      'page',
    )
    const body30 = (await (await first).json()) as DashboardBody
    await figuresShown(page)
    for (const label of [
      'Tests completed',
      'Abnormal results',
      'Median turnaround time',
      '90th percentile turnaround time',
    ]) {
      await expect(tile(page, label)).toBeVisible()
    }
    await expect(tile(page, 'Tests completed')).toContainText(formatCount(testsCompleted(body30)))
    await expectQcTile(page)
    await expectVolumeChart(page, 'Tests completed per day')
    await expectNoBannedStyles(page)

    // 7 days
    const answer7 = page.waitForResponse(dashboardAnswer('haem-chem', '7d'))
    await page.getByRole('button', { name: '7 days' }).click()
    await expect(page).toHaveURL('/d/haem-chem?range=7d')
    const body7 = (await (await answer7).json()) as DashboardBody
    expect(body7.range.days).toBe(7)
    await figuresShown(page)
    await expect(tile(page, 'Tests completed')).toContainText(formatCount(testsCompleted(body7)))
    await expectVolumeChart(page, 'Tests completed per day')

    // 90 days: the volume chart switches to whole weeks.
    const answer90 = page.waitForResponse(dashboardAnswer('haem-chem', '90d'))
    await page.getByRole('button', { name: '90 days' }).click()
    await expect(page).toHaveURL('/d/haem-chem?range=90d')
    const body90 = (await (await answer90).json()) as DashboardBody
    expect(body90.range.days).toBe(90)
    await figuresShown(page)
    await expect(tile(page, 'Tests completed')).toContainText(formatCount(testsCompleted(body90)))
    await expectVolumeChart(page, 'Tests completed per week')
    // Seeded data in both windows: the figures really change.
    expect(testsCompleted(body7)).toBeGreaterThan(0)
    expect(testsCompleted(body90)).toBeGreaterThan(testsCompleted(body7))

    // Back returns to 7 days, from the URL.
    await page.goBack()
    await expect(page).toHaveURL('/d/haem-chem?range=7d')
    await expect(page.getByRole('button', { name: '7 days' })).toHaveAttribute(
      'aria-pressed',
      'true',
    )
    await expect(tile(page, 'Tests completed')).toContainText(formatCount(testsCompleted(body7)))

    // A reload keeps the range.
    await page.reload()
    await figuresShown(page)
    await expect(tile(page, 'Tests completed')).toContainText(formatCount(testsCompleted(body7)))
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('haemchem.head: this quarter and this year, by name in the URL, with as many days before to compare (S2.15)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head', 'Dashboard')
    await figuresShown(page)
    const month = Number(GUYANA_TODAY.slice(5, 7))
    const quarterStart = `${GUYANA_TODAY.slice(0, 4)}-${String(Math.floor((month - 1) / 3) * 3 + 1).padStart(2, '0')}-01`
    const yearStart = `${GUYANA_TODAY.slice(0, 4)}-01-01`
    const shots = process.env.E2E_SCREENSHOTS
      ? path.resolve(import.meta.dirname, '../../.verification/stage2-s2.15b')
      : null

    for (const [label, preset, firstDay] of [
      ['This quarter', 'quarter', quarterStart],
      ['This year', 'year', yearStart],
    ] as const) {
      const answer = page.waitForResponse(dashboardAnswer('haem-chem', preset), {
        timeout: FIGURES_TIMEOUT,
      })
      await page.getByRole('button', { name: label }).click()
      await expect(page).toHaveURL(`/d/haem-chem?range=${preset}`)
      const body = (await (await answer).json()) as DashboardBody
      expect(body.range).toMatchObject({ preset, firstDay, lastDay: GUYANA_TODAY })
      // The dates on the page, with the browser's own clock (results.spec.ts holds it, which shifts
      // labels a day; here it runs freely): "1 Oct – 21 Nov 2026 (52 days)".
      await expect(page.locator('[data-slot="time-range-resolved"]')).toHaveText(
        new RegExp(
          `^${dayMonth(firstDay)}\\s–\\s${dayMonth(GUYANA_TODAY)}\\s${GUYANA_TODAY.slice(0, 4)} \\(${body.range.days} days\\)$`,
        ),
      )
      expect(body.range.days).toBe(
        Math.round((Date.parse(GUYANA_TODAY) - Date.parse(firstDay)) / 86_400_000) + 1,
      )
      // Compared with the same number of days immediately before.
      expect(body.previousRange?.days).toBe(body.range.days)
      expect(body.previousRange?.lastDay).toBe(addDays(firstDay, -1))
      await figuresShown(page)
      await expect(page.getByRole('button', { name: label })).toHaveAttribute(
        'aria-pressed',
        'true',
      )
      await expect(tile(page, 'Tests completed')).toContainText(formatCount(testsCompleted(body)))
      expect(testsCompleted(body)).toBeGreaterThan(0)
      await expectVolumeChart(
        page,
        body.range.days > 31 ? 'Tests completed per week' : 'Tests completed per day',
      )
      if (preset === 'year') {
        // The seed's 180 days start inside this year, and nothing was seeded the year before: no
        // dashed line at 0 and no zero weeks before the data, said in words (S2.15b UI review).
        const figure = page.getByRole('figure', { name: 'Tests completed per week' })
        const notes = figure.locator('[data-slot="chart-notes"]')
        await expect(notes).toContainText(/Data starts \d{1,2}\s[A-Z][a-z]{2}\s\d{4}\./)
        await expect(notes).toContainText(/No data for .+ to compare\./)
        await expect(figure.locator('svg').first()).not.toContainText('weeks earlier')
      }
      await expectNoBannedStyles(page)
      if (shots) {
        for (const [width, height] of [
          [1366, 768],
          [1920, 1080],
        ] as const) {
          await page.setViewportSize({ width, height })
          await expectVolumeChart(page, /^Tests completed per (day|week)$/)
          await page.screenshot({
            path: path.join(shots, `dashboard-haem-chem-${preset}-${width}x${height}.png`),
            fullPage: true,
          })
        }
        await page.setViewportSize({ width: 1366, height: 768 })
      }
    }

    // A reload keeps this year, by name.
    await page.reload()
    await figuresShown(page)
    await expect(page.getByRole('button', { name: 'This year' })).toHaveAttribute(
      'aria-pressed',
      'true',
    )
    expect(consoleProblems).toEqual([])
  })

  test('the chart keeps its height while the period changes (S2.8a UI review)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head', 'Dashboard')
    await page.goto('/d/haem-chem?range=7d')
    await figuresShown(page)
    await expectVolumeChart(page, 'Tests completed per day')
    const chart = page.locator('[data-slot="chart"]').first()
    const before = (await chart.boundingBox())!.height
    // The chart's own date line (the caption also holds "Updating the chart…" while busy).
    const chartDates = chart.locator('figcaption > div').first().locator('p')
    const label7 = (await chartDates.textContent()) ?? ''

    // Sample the chart's height on every frame while 7 days become 30.
    await page.evaluate(() => {
      const samples: number[] = []
      ;(window as unknown as { chartHeights: number[] }).chartHeights = samples
      const sample = () => {
        const element = document.querySelector('[data-slot="chart"]')
        samples.push(element ? element.getBoundingClientRect().height : 0)
        if (samples.length < 600) requestAnimationFrame(sample)
      }
      requestAnimationFrame(sample)
    })
    const answer = page.waitForResponse(dashboardAnswer('haem-chem', '30d'))
    await page.getByRole('button', { name: '30 days' }).click()
    await answer
    // The chart is redrawn for the new period (its own date line changes).
    await expect(chartDates).not.toHaveText(label7)
    await figuresShown(page)
    await expectVolumeChart(page, 'Tests completed per day')
    const after = (await chart.boundingBox())!.height
    const samples = await page.evaluate(
      () => (window as unknown as { chartHeights: number[] }).chartHeights,
    )
    // Never removed, never shrunk below both the old and the new chart: no jump.
    expect(samples.length).toBeGreaterThan(10)
    expect(Math.min(...samples)).toBeGreaterThanOrEqual(Math.min(before, after) - 1)
    // 7 and 30 days are both daily charts with the same rows: the same height.
    expect(Math.abs(after - before)).toBeLessThanOrEqual(1)
    expect(consoleProblems).toEqual([])
  })

  test('a period without tests says so and draws no chart', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head', 'Dashboard')
    await page.goto('/d/haem-chem?range=custom&from=2025-01-01&to=2025-01-31')
    await figuresShown(page)
    // No tests in either period: said in words (S2.8a UI review), not "0, no change".
    await expect(tile(page, 'Tests completed')).toContainText('No tests')
    await expect(tile(page, 'Tests completed')).not.toContainText('no change')
    await expect(tile(page, 'Abnormal results')).toContainText('No tests')
    await expect(
      page.getByText('No tests in 1 Jan – 31 Jan 2025. Choose another time range.'),
    ).toBeVisible()
    await expect(page.getByRole('figure')).toHaveCount(0)
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('serology.entry: own dashboard, Haem/Chem not found', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'serology.entry', 'Dashboard')
    await expect(page).toHaveURL('/d/serology')
    await figuresShown(page)
    for (const label of [
      'Tests completed',
      'Dengue IgM tests',
      'Dengue IgM positivity',
      'Median turnaround time',
    ]) {
      await expect(tile(page, label)).toBeVisible()
    }
    await expectQcTile(page)
    await expectVolumeChart(page, 'Dengue IgM tests by region')
    await expect(navigation(page).getByRole('heading')).toHaveText(['Serology'])
    await expectNoBannedStyles(page)

    const requests: string[] = []
    page.on('request', (request) => {
      if (request.url().includes('/api/v1/departments/haem-chem/')) requests.push(request.url())
    })
    await page.goto('/d/haem-chem')
    await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    await expect(page.getByText(/Haematology|Chemistry/)).toHaveCount(0)
    expect(requests).toEqual([])
    await page.goto('/d/haem-chem?range=90d')
    await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('director: both dashboards from the departments index and the navigation', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'director', 'Director hub')
    // The Director lands on the hub (S2.10b); the departments index is in the navigation.
    await navigation(page).getByRole('link', { name: 'Departments' }).click()
    await expect(page.getByRole('heading', { level: 1, name: 'Departments' })).toBeVisible()
    await page
      .getByRole('main')
      .getByRole('link', { name: 'Dashboard, Haematology/Chemistry' })
      .click()
    await expect(page).toHaveURL('/d/haem-chem')
    await expect(page.getByRole('heading', { level: 1, name: / dashboard$/ })).toBeVisible()
    await figuresShown(page)
    await expect(tile(page, 'Abnormal results')).toBeVisible()
    await expectVolumeChart(page, 'Tests completed per day')
    // The Director has no entry action.
    await expect(page.getByRole('main').getByRole('link', { name: 'Enter result' })).toHaveCount(0)

    // S3.6a: on /d/haem-chem only its own group is open; Serology is opened first.
    await expect(navGroupButton(page, 'Haematology/Chemistry')).toHaveAttribute(
      'aria-expanded',
      'true',
    )
    await expect(navGroupButton(page, 'Serology')).toHaveAttribute('aria-expanded', 'false')
    const serology = (await openNavGroup(page, 'Serology')).getByRole('link', {
      name: 'Dashboard',
    })
    await serology.click()
    await expect(page).toHaveURL('/d/serology')
    await figuresShown(page)
    await expect(tile(page, 'Dengue IgM positivity')).toBeVisible()
    await expectVolumeChart(page, 'Dengue IgM tests by region')
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })
})

/** `2026-10-01` → "1\\sOct" as a pattern (the house format's day and month, any space between). */
function dayMonth(day: string): string {
  const months = [
    'Jan',
    'Feb',
    'Mar',
    'Apr',
    'May',
    'Jun',
    'Jul',
    'Aug',
    'Sep',
    'Oct',
    'Nov',
    'Dec',
  ]
  return `${Number(day.slice(8, 10))}\\s${months[Number(day.slice(5, 7)) - 1]}`
}

/** `yyyy-MM-dd` plus whole days. */
function addDays(date: string, days: number): string {
  const at = new Date(`${date}T12:00:00Z`)
  at.setUTCDate(at.getUTCDate() + days)
  return at.toISOString().slice(0, 10)
}

/** The seeded period: the 180 days ending today in Guyana (the seed anchor). */
const SEEDED_FROM = addDays(GUYANA_TODAY, -179)

/** Open a drawn chart's data table and read its body rows as text cells (row header first). */
async function chartTableRows(page: Page, title: string | RegExp) {
  const figure = page.getByRole('figure', { name: title })
  await expect(figure.locator('[data-ready="true"]')).toBeVisible({ timeout: FIGURES_TIMEOUT })
  await figure.getByRole('button', { name: /^Show data table: / }).click()
  const rows = figure.getByRole('table').getByRole('row')
  const count = await rows.count()
  const body: string[][] = []
  for (let index = 1; index < count; index += 1) {
    body.push(await rows.nth(index).locator('th, td').allTextContents())
  }
  return { figure, rows: body }
}

const percentOf = (text: string) => Number(text.replace('%', ''))

test.describe('department dashboard part 2 (S2.8b)', () => {
  test('serology.head: dengue positivity shows the seasonal rise with its 95% band', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'serology.head', 'Dashboard')
    // The whole seeded period, by week: a seasonal peak and the low between peaks.
    await page.goto(`/d/serology?range=custom&from=${SEEDED_FROM}&to=${GUYANA_TODAY}`)
    await figuresShown(page)
    const { figure, rows } = await chartTableRows(page, 'Dengue IgM positivity by week')
    // The band is drawn and named: a legend entry in the chart, a column in the table.
    await expect(figure.locator('svg').first()).toContainText('95% confidence interval')
    await expect(
      figure.getByRole('columnheader', { name: '95% confidence interval (%)' }),
    ).toBeVisible()
    // Weeks with enough eligible results to read (n >= 30), with their interval.
    const weeks = rows
      .map(([week = '', eligible = '', , rate = '', interval = '']) => ({
        week,
        n: Number(eligible.replace(/,/g, '')),
        rate,
        interval,
      }))
      .filter((week) => week.n >= 30 && week.rate.endsWith('%'))
      .map((week) => {
        const [lower = '', upper = ''] = week.interval.split(' to ')
        return {
          ...week,
          value: percentOf(week.rate),
          lower: percentOf(lower),
          upper: percentOf(upper),
        }
      })
    expect(weeks.length).toBeGreaterThan(15)
    for (const week of weeks) {
      expect(week.lower).toBeLessThanOrEqual(week.value)
      expect(week.upper).toBeGreaterThanOrEqual(week.value)
    }
    const highest = weeks.reduce((a, b) => (b.value > a.value ? b : a))
    const lowest = weeks.reduce((a, b) => (b.value < a.value ? b : a))
    // The rise is real, not noise: at least 8 points, and the two intervals do not overlap.
    expect(highest.value - lowest.value).toBeGreaterThanOrEqual(8)
    expect(highest.lower).toBeGreaterThan(lowest.upper)
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('serology.head: Positivity by test includes the HIV Ag/Ab ELISA with results over 90 days; the dengue IgM tiles are unchanged (S3.14)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'serology.head', 'Dashboard')
    await page.goto('/d/serology?range=90d')
    await figuresShown(page)
    // The dengue IgM tiles stay the dashboard's headline (serology.json is unchanged, D117).
    await expect(tile(page, 'Dengue IgM tests')).toBeVisible()
    await expect(tile(page, 'Dengue IgM positivity')).toBeVisible()
    // Columns (rateBarChart): test, eligible results, positive, positivity (%), 95% interval, note.
    const { rows } = await chartTableRows(page, 'Positivity by test')
    const elisa = rows.filter(([test]) => test === 'HIV Ag/Ab ELISA')
    expect(elisa).toHaveLength(1)
    const [, eligible = '', positive = '', rate = ''] = elisa[0]!
    const n = Number(eligible.replace(/,/g, ''))
    expect(n).toBeGreaterThan(0)
    // 1 to 3 a working day, none at weekends: at most 3 a day over the 90 days.
    expect(n).toBeLessThanOrEqual(3 * 90)
    expect(Number(positive.replace(/,/g, ''))).toBeLessThanOrEqual(n)
    expect(rate).toMatch(/^\d+(\.\d)?%$/)
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('haemchem.head: turnaround median and P90, rates by test, and the latest results', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head', 'Dashboard')
    await figuresShown(page)
    const turnaround = await chartTableRows(
      page,
      'Turnaround time by week (median and 90th percentile)',
    )
    await expect(turnaround.figure.locator('svg').first()).toContainText('Median')
    await expect(turnaround.figure.locator('svg').first()).toContainText('90th percentile (P90)')
    // Whole weeks: the P90 is never below the median.
    for (const [, released = '', median = '', p90 = ''] of turnaround.rows) {
      if (Number(released.replace(/,/g, '')) === 0) continue
      expect(Number(p90)).toBeGreaterThanOrEqual(Number(median))
    }
    const abnormal = await chartTableRows(page, 'Abnormal results by test')
    expect(abnormal.rows.map(([test]) => test)).toContain('Glucose')

    // Every configured chart is drawn: QC rule violations by test, or its "being prepared" state.
    const qcPanel = page
      .locator('section, figure')
      .filter({ has: page.getByRole('heading', { level: 2, name: 'QC rule violations by test' }) })
    await expect(
      qcPanel.locator('[data-ready="true"]').or(qcPanel.getByText(QC_PREPARING)),
    ).toBeVisible({ timeout: FIGURES_TIMEOUT })
    if (await qcPanel.getByText(QC_PREPARING).isVisible()) {
      await expect(qcPanel.getByRole('img')).toHaveCount(0)
    } else {
      const qc = await chartTableRows(page, 'QC rule violations by test')
      await expect(qc.figure.locator('svg').first()).toContainText('Reject-rule violations')
      // Seeded QC: glucose has readings, and every count is a whole number.
      const glucose = qc.rows.find(([test]) => test === 'Glucose')
      expect(Number(glucose?.[1]?.replace(/,/g, ''))).toBeGreaterThan(0)
      for (const [, readings = '', rejections = '', warnings = ''] of qc.rows) {
        for (const cell of [readings, rejections, warnings]) expect(cell).toMatch(/^([\d,]+|–)$/)
      }
    }

    const latest = page.getByRole('region', { name: 'Latest results' })
    await expect(latest.getByRole('table')).toBeVisible()
    await expect(latest.getByRole('table').getByRole('row')).toHaveCount(11)
    // What the Results page shows, and no more: accession numbers, never patient codes.
    await expect(latest).not.toContainText(/P-[0-9A-Z]{6}/)
    await latest.getByRole('table').getByRole('link').first().click()
    await expect(page).toHaveURL(/\/d\/haem-chem\/results\/[0-9a-f-]{36}/)
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })
})

/*
 * Screenshots for verify-ui (1366×768 and 1920×1080), only when asked for:
 * E2E_SCREENSHOTS=1. Written to .verification/stage2-s2.8b/ (gitignored).
 */
test.describe('screenshots', () => {
  test.skip(!process.env.E2E_SCREENSHOTS, 'Set E2E_SCREENSHOTS=1 to capture screenshots.')

  for (const viewport of [
    { width: 1366, height: 768 },
    { width: 1920, height: 1080 },
  ]) {
    const size = `${viewport.width}x${viewport.height}`

    test(`dashboards at ${size}`, async ({ browser }) => {
      const shoot = async (page: Page, name: string) => {
        await page.evaluate(() => document.fonts.ready)
        await page.screenshot({
          path: path.join(SCREENSHOTS, `${name}-${size}.png`),
          fullPage: true,
        })
      }
      /** The page scrolled to its first chart (the app shell scrolls inside main). */
      const shootChart = async (page: Page, name: string) => {
        await page.getByRole('figure').first().scrollIntoViewIfNeeded()
        await shoot(page, name)
      }
      const open = async (login: string, landing: 'Dashboard' | 'Director hub') => {
        const context = await browser.newContext({ viewport })
        const page = await context.newPage()
        await signIn(page, login, landing)
        return { context, page }
      }

      const haemChem = await open('haemchem.head', 'Dashboard')
      await figuresShown(haemChem.page)
      await expectVolumeChart(haemChem.page, 'Tests completed per day')
      await shoot(haemChem.page, 'dashboard-haem-chem-haemchem-head-30d')
      await shootChart(haemChem.page, 'dashboard-haem-chem-haemchem-head-30d-chart')
      await haemChem.page
        .getByRole('heading', {
          level: 2,
          name: 'Turnaround time by week (median and 90th percentile)',
        })
        .scrollIntoViewIfNeeded()
      await shoot(haemChem.page, 'dashboard-haem-chem-haemchem-head-30d-turnaround')
      await haemChem.page
        .getByRole('heading', { level: 2, name: 'QC rule violations by test' })
        .scrollIntoViewIfNeeded()
      await shoot(haemChem.page, 'dashboard-haem-chem-haemchem-head-30d-qc')
      await haemChem.page.getByRole('button', { name: '90 days' }).click()
      await expectVolumeChart(haemChem.page, 'Tests completed per week')
      await figuresShown(haemChem.page)
      await shoot(haemChem.page, 'dashboard-haem-chem-haemchem-head-90d')
      await shootChart(haemChem.page, 'dashboard-haem-chem-haemchem-head-90d-chart')
      await haemChem.page.goto('/d/haem-chem?range=custom&from=2025-01-01&to=2025-01-31')
      await expect(haemChem.page.getByText(/^No tests in /)).toBeVisible({
        timeout: FIGURES_TIMEOUT,
      })
      await shoot(haemChem.page, 'dashboard-haem-chem-empty-range')
      await haemChem.context.close()

      const serology = await open('serology.entry', 'Dashboard')
      await figuresShown(serology.page)
      await expectVolumeChart(serology.page, 'Dengue IgM tests by region')
      await shoot(serology.page, 'dashboard-serology-serology-entry-30d')
      await shootChart(serology.page, 'dashboard-serology-serology-entry-30d-chart')
      await serology.page.getByRole('button', { name: '90 days' }).click()
      await figuresShown(serology.page)
      await expectVolumeChart(serology.page, 'Dengue IgM positivity by week')
      await expectVolumeChart(serology.page, 'Turnaround time by week (median and 90th percentile)')
      await shoot(serology.page, 'dashboard-serology-serology-entry-90d')
      await serology.page.goto(`/d/serology?range=custom&from=${SEEDED_FROM}&to=${GUYANA_TODAY}`)
      await figuresShown(serology.page)
      await expectVolumeChart(serology.page, 'Dengue IgM positivity by week')
      await shootChart(serology.page, 'dashboard-serology-serology-entry-180d-positivity')
      await serology.page.getByRole('region', { name: 'Latest results' }).scrollIntoViewIfNeeded()
      await shoot(serology.page, 'dashboard-serology-serology-entry-180d-latest')
      await serology.page.goto('/d/haem-chem')
      await expect(
        serology.page.getByRole('heading', { level: 1, name: 'Page not found' }),
      ).toBeVisible()
      await shoot(serology.page, 'dashboard-haem-chem-serology-entry-not-found')
      await serology.context.close()

      const director = await open('director', 'Director hub')
      for (const code of ['haem-chem', 'serology']) {
        await director.page.goto(`/d/${code}`)
        await figuresShown(director.page)
        await shoot(director.page, `dashboard-${code}-director-30d`)
        await expect(
          director.page.getByRole('figure').first().locator('[data-ready="true"]'),
        ).toBeVisible()
        await shootChart(director.page, `dashboard-${code}-director-30d-chart`)
      }
      await director.context.close()
    })
  }
})
