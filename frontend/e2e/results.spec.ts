import path from 'node:path'

import { type Page } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { findBannedRenderedStyles } from './support/bannedStyles.ts'
import { facilityRow } from './support/facilityRow.ts'
import {
  expectAvailableStep,
  expectPagerOnOneLine,
  expectUnavailableStep,
  holdList,
  horizontal,
  narrowPagination,
  pagerLineOf,
  pressHeldAtSamePoint,
  stepBoxes,
  stepOf,
} from './support/pager.ts'

/*
 * The results table (plan S1.14) against a running backend with the seeded
 * role logins AND the 180 days of synthetic data (profile ci,
 * --labplatform.seed.enabled=true, see e2e/README.md). Read-only: these
 * journeys never create anything. The password is never in the repo:
 * E2E_PASSWORD holds the fake, test-only value.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the results journeys in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the seeded backend to run the results journeys.')
// One journey at a time, so the timed load is not competing with this file's other journeys.
test.describe.configure({ mode: 'serial' })

const SCREENSHOTS = path.resolve(import.meta.dirname, '../../.verification/stage1-s1.14')

/** The 90-day view must be usable within this time (ui-standards checklist E3). */
const BUDGET_MS = 2_000

/*
 * CI seeds a fixed 180 days (E2E_SEED_ANCHOR, plan S1.15), while "last 7 days"
 * counts back from the browser's today. The browser's clock is therefore held
 * at noon, Guyana time, on the seed's last day, so these journeys see the same
 * data on any later run date. It also keeps rows other specs enter today out
 * of the counts compared here. Without the variable (a backend seeded up to
 * today, see e2e/README.md) the real clock is used.
 *
 * When the anchor is today, the clock is held at the real time instead if
 * that is earlier than noon. The backend signs the session for 8 hours from
 * the real time, and the app treats a session past its expiry by the browser's
 * clock as ended: held at noon, a run between midnight and 04:00 Guyana time
 * would sign in and at once be signed out. The earlier of the two is still on
 * the anchor day, and never past the session's expiry.
 */
const SEED_ANCHOR = process.env.E2E_SEED_ANCHOR
const FROZEN_NOW = SEED_ANCHOR
  ? new Date(Math.min(Date.parse(`${SEED_ANCHOR}T12:00:00-04:00`), Date.now()))
  : null

/** Console errors and warnings. */
function watchConsole(page: Page) {
  const problems: string[] = []
  page.on('console', (message) => {
    if (message.type() === 'error' || message.type() === 'warning') problems.push(message.text())
  })
  page.on('pageerror', (error) => problems.push(error.message))
  return problems
}

async function signIn(page: Page, login: string) {
  await page.goto('/login')
  await page.getByLabel('Username').fill(login)
  await page.getByLabel('Password').fill(PASSWORD)
  await page.getByRole('button', { name: 'Sign in' }).click()
  // Department users land on their dashboard (S2.8a); the table is one nav link away,
  // followed inside the app so the held clock stays in force.
  await expect(page.getByRole('heading', { level: 1, name: / dashboard$/ })).toBeVisible()
  await page
    .getByRole('navigation', { name: 'Main navigation' })
    .getByRole('link', { name: 'Results', exact: true })
    .click()
  await expect(page.getByRole('heading', { level: 1, name: 'Results' })).toBeVisible()
}

async function expectNoBannedStyles(page: Page) {
  await page.evaluate(() => document.fonts.ready)
  expect(await findBannedRenderedStyles(page)).toEqual([])
}

const summary = (page: Page) => page.locator('[data-slot="results-summary"]')
const resultsTable = (page: Page) => page.getByRole('table')
const bodyRows = (page: Page) => resultsTable(page).locator('tbody tr')
const pages = (page: Page) => page.getByRole('navigation', { name: 'Pages' })

/**
 * A keyset cursor in the API's text form (M1.14) for a synthetic position after every row of a list
 * sorted newest first: 1 Jan 2000 (registration refuses anything earlier, so it is before every
 * row; a year before 1582 would meet the driver's calendar conversion) and a zero id.
 * The API answers it with no rows ("No more records."). Only a position: no filter, no department, no identifier.
 */
const PAST_THE_END = Buffer.from(
  JSON.stringify({
    v: 1,
    dir: 'after',
    at: '2000-01-01T00:00:00Z',
    id: '00000000-0000-7000-8000-000000000000',
  }),
).toString('base64url')

/** The page's `cursor` and `row` in the address. */
function placeOf(page: Page): { cursor: string | null; row: string | null } {
  const url = new URL(page.url())
  return { cursor: url.searchParams.get('cursor'), row: url.searchParams.get('row') }
}

/** Press "Next page" or "Previous page" and wait for the summary of the page it reaches. */
async function step(page: Page, name: 'Next page' | 'Previous page', summaryText: RegExp) {
  await pages(page).getByRole('link', { name, exact: true }).click()
  await expect(summary(page)).toHaveText(summaryText)
  await expect(summary(page)).not.toContainText('Updating')
}

/** `yyyy-MM-dd` of an instant in Guyana (UTC−4, no daylight saving). */
function guyanaDay(at: Date): string {
  return new Date(at.getTime() - 4 * 3_600_000).toISOString().slice(0, 10)
}

/** Whole days from `from` to `to`, inclusive. */
function daysBetween(from: string, to: string): number {
  return Math.round((Date.parse(to) - Date.parse(from)) / 86_400_000) + 1
}

/** "Showing 1 to 50 of 1,284 results." (or "Showing 50 of 1,284 results.") → 1284. */
async function totalShown(page: Page): Promise<number> {
  const text = (await summary(page).textContent()) ?? ''
  const match = /of ([\d,]+) results?\./.exec(text)
  if (!match) throw new Error(`No row count in "${text}"`)
  return Number(match[1]!.replace(/,/g, ''))
}

/** Each row as "accession number / test". */
async function rowKeys(page: Page): Promise<string[]> {
  return bodyRows(page).evaluateAll((rows) =>
    rows.map(
      (row) =>
        `${row.querySelector('th')?.textContent ?? ''} / ${row.querySelector('td')?.textContent ?? ''}`,
    ),
  )
}

/** The received time of each row, as shown ("16 Nov 2026, 14:32"), parsed as Guyana time. */
async function receivedTimes(page: Page): Promise<number[]> {
  // Haem/Chem columns after the accession number: test, value, flags, received.
  const texts = await bodyRows(page).locator('td:nth-of-type(4)').allTextContents()
  return texts.map((text) => {
    const date = new Date(`${text.replace(',', '')} GMT-0400`)
    expect(Number.isNaN(date.getTime()), text).toBe(false)
    return date.getTime()
  })
}

test.describe('results table', () => {
  test.beforeEach(async ({ page }) => {
    if (FROZEN_NOW) await page.clock.setFixedTime(FROZEN_NOW)
  })

  test('the 90-day view shows the first 50 of the seeded results', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head')
    await expect(summary(page)).toBeVisible()

    const listed = page.waitForResponse(
      (response) =>
        new URL(response.url()).pathname === '/api/v1/results' &&
        new URL(response.url()).searchParams.get('size') === '50',
    )
    await page.goto('/d/haem-chem/results?range=90d')
    expect((await listed).status()).toBe(200)
    await expect(summary(page)).toHaveText(/^Showing 1 to 50 of [\d,]+ results\./)
    await expect(bodyRows(page)).toHaveCount(50)

    expect(await totalShown(page)).toBeGreaterThan(50)
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  // Local only (D26): shared CI runners give unreliable timings, so CI excludes @perf.
  test(
    'the 90-day view loads within 2 s on 180 days of seed data',
    { tag: '@perf' },
    async ({ page }) => {
      await signIn(page, 'haemchem.head')
      await expect(summary(page)).toBeVisible()

      /*
       * Full page loads (new document, /me, tests, forms, results), each timed
       * to the 50 rows on screen. The median of three, so one slow load does
       * not decide the result; every load is reported.
       */
      const times: number[] = []
      for (let load = 0; load < 3; load++) {
        const started = Date.now()
        const listed = page.waitForResponse(
          (response) =>
            new URL(response.url()).pathname === '/api/v1/results' &&
            new URL(response.url()).searchParams.get('size') === '50',
        )
        await page.goto('/d/haem-chem/results?range=90d')
        expect((await listed).status()).toBe(200)
        await expect(summary(page)).toHaveText(/^Showing 1 to 50 of [\d,]+ results\./)
        await expect(bodyRows(page)).toHaveCount(50)
        times.push(Date.now() - started)
      }
      const median = [...times].sort((a, b) => a - b)[1]!
      const report = `90-day view: ${times.join(', ')} ms (median ${median} ms)`
      test.info().annotations.push({ type: 'measured', description: report })
      console.log(report)
      expect(median).toBeLessThan(BUDGET_MS)
    },
  )

  test('filters by test and range, with the settings in the URL', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head')
    await expect(summary(page)).toBeVisible()
    const all30 = await totalShown(page)

    await page.getByRole('combobox', { name: 'Test' }).selectOption({ label: 'Glucose (mmol/L)' })
    await expect(page).toHaveURL(/[?&]test=glucose/)
    await expect(summary(page)).not.toContainText('Updating')
    const glucose30 = await totalShown(page)
    expect(glucose30).toBeLessThan(all30)
    const tests = await bodyRows(page).locator('td:nth-of-type(1)').allTextContents()
    expect(new Set(tests)).toEqual(new Set(['Glucose']))
    // One numeric test: the unit in the header, bare numbers right-aligned.
    await expect(page.getByRole('columnheader', { name: 'Value (mmol/L)' })).toBeVisible()
    const value = bodyRows(page).first().locator('td:nth-of-type(2)')
    await expect(value).toHaveText(/^\d+\.\d$/)
    await expect(value).toHaveCSS('text-align', 'right')

    await page.getByRole('button', { name: '7 days' }).click()
    await expect(page).toHaveURL(/[?&]range=7d/)
    await expect(page).toHaveURL(/[?&]test=glucose/)
    await expect(summary(page)).not.toContainText('Updating')
    const glucose7 = await totalShown(page)
    expect(glucose7).toBeGreaterThan(0)
    expect(glucose7).toBeLessThan(glucose30)
    // Every row received within the last 7 Guyana calendar days.
    const weekAgo = (FROZEN_NOW?.getTime() ?? Date.now()) - 8 * 24 * 3_600_000
    for (const time of await receivedTimes(page)) expect(time).toBeGreaterThan(weekAgo)

    // Reloading the address shows the same view.
    await page.reload()
    await expect(page.getByRole('combobox', { name: 'Test' })).toHaveValue('glucose')
    await expect(page.getByRole('button', { name: '7 days' })).toHaveAttribute(
      'aria-pressed',
      'true',
    )
    expect(await totalShown(page)).toBe(glucose7)
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('sorts by received time and pages through the results', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head')
    await page.goto('/d/haem-chem/results?range=90d')
    await expect(summary(page)).toHaveText(/^Showing 1 to 50 of/)
    const received = page.getByRole('columnheader', { name: /Received/ })
    await expect(received).toHaveAttribute('aria-sort', 'descending')
    const newestFirst = await receivedTimes(page)
    expect(newestFirst).toEqual([...newestFirst].sort((a, b) => b - a))

    await received.getByRole('button', { name: 'Received' }).click()
    await expect(page).toHaveURL(/[?&]sort=received-asc/)
    await expect(received).toHaveAttribute('aria-sort', 'ascending')
    await expect(summary(page)).not.toContainText('Updating')
    const oldestFirst = await receivedTimes(page)
    expect(oldestFirst).toEqual([...oldestFirst].sort((a, b) => a - b))
    expect(oldestFirst[0]).toBeLessThan(newestFirst.at(-1)!)

    const firstPage = await rowKeys(page)
    await pages(page).getByRole('link', { name: 'Next page' }).click()
    // The second page by cursor (M1.14), its row number for the summary only.
    await expect(page).toHaveURL(/[?&]cursor=[A-Za-z0-9_-]+/)
    await expect(page).toHaveURL(/[?&]row=51(&|$)/)
    await expect(page).not.toHaveURL(/[?&]page=/)
    await expect(summary(page)).toHaveText(/^Showing 51 to 100 of/)
    await expect(summary(page)).toBeFocused()
    const secondPage = await rowKeys(page)
    // A sample can have several results (one per test): a row is its accession number and test.
    expect(secondPage.filter((key) => firstPage.includes(key))).toEqual([])
    await expectAvailableStep(page, 'Previous page')

    await page.getByRole('combobox', { name: 'Results per page' }).selectOption('100')
    await expect(page).not.toHaveURL(/[?&](page|cursor|row)=/)
    await expect(summary(page)).toHaveText(/^Showing 1 to 100 of/)
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  for (const viewport of [
    { width: 1366, height: 768 },
    { width: 1920, height: 1080 },
  ]) {
    test(`the sticky header never hides a focused row at ${viewport.width}x${viewport.height}`, async ({
      page,
    }) => {
      await page.setViewportSize(viewport)
      await signIn(page, 'haemchem.head')
      await page.goto('/d/haem-chem/results?range=90d')
      await expect(bodyRows(page)).toHaveCount(50)

      // From the bottom of the page, Shift+Tab up through every row link (WCAG 2.2 SC 2.4.11).
      await page.locator('#main-content').evaluate((main) => main.scrollTo(0, main.scrollHeight))
      await bodyRows(page).last().getByRole('link').focus()
      for (let row = 50; row >= 1; row--) {
        const check = await page.evaluate(() => {
          const main = document.getElementById('main-content')!.getBoundingClientRect()
          const header = document.querySelector('thead th')!.getBoundingClientRect()
          const focused = document.activeElement as HTMLElement
          const box = focused.getBoundingClientRect()
          const hit = document.elementFromPoint(box.left + box.width / 2, box.top + box.height / 2)
          const rowsAboveHeader = Array.from(document.querySelectorAll('tbody tr')).filter((tr) => {
            const rect = tr.getBoundingClientRect()
            return Math.max(rect.top, main.top) < Math.min(rect.bottom, header.top)
          }).length
          return {
            inRow: focused.closest('tbody') !== null,
            name: focused.textContent,
            clearOfHeader: box.top >= header.bottom,
            insideMain: box.bottom <= main.bottom,
            onTop: !!hit && focused.contains(hit),
            headerOffset: header.top - main.top,
            rowsAboveHeader,
          }
        })
        const where = `row ${row}: ${check.name}`
        expect(check.inRow, where).toBe(true)
        expect(check.clearOfHeader, `${where} is under the header`).toBe(true)
        expect(check.insideMain, `${where} is below the visible area`).toBe(true)
        expect(check.onTop, `${where} is covered`).toBe(true)
        expect(check.rowsAboveHeader, `${where}: a row shows above the header`).toBe(0)
        // Scrolled to the bottom, the header sits on the content area's top edge.
        if (row === 50) expect(Math.abs(check.headerOffset), where).toBeLessThan(1)
        if (row > 1) await page.keyboard.press('Shift+Tab')
      }
    })
  }

  test('marks no pager or back link as the current page', async ({ page }) => {
    await signIn(page, 'haemchem.head')
    await page.goto('/d/haem-chem/results?range=90d')
    await step(page, 'Next page', /^Showing 51 to 100 of/)
    await expect(page.getByRole('main').locator('[aria-current]')).toHaveCount(0)
    await bodyRows(page).first().getByRole('link').click()
    await expect(page.getByRole('link', { name: 'Back to results' })).toBeVisible()
    await expect(page.getByRole('main').locator('[aria-current]')).toHaveCount(0)
  })

  test('pages forward and back by cursor: each row once, the summary and short line of each page, First page, Back and Forward, a changed row on the last page (M1.14, M1.16a)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head')
    // The list's answers can be held in the browser (Amendment 12); nothing is answered here.
    const hold = await holdList(page, (url) => url.pathname === '/api/v1/results')
    await page.goto('/d/haem-chem/results?range=90d&size=25')
    await expect(summary(page)).toHaveText(/^Showing 1 to 25 of [\d,]+ results\./)
    const total = await totalShown(page)
    expect(total).toBeGreaterThan(75)
    const of = total.toLocaleString('en-US')
    const pageOne = await rowKeys(page)
    const times = [...(await receivedTimes(page))]
    expect(placeOf(page)).toEqual({ cursor: null, row: null })
    // The pager's short line between its steps (Amendment 10); First page and Previous page unavailable.
    await expect(pagerLineOf(page)).toHaveText(`1 to 25 of ${of}`)
    await expectUnavailableStep(page, 'First page')
    await expectUnavailableStep(page, 'Previous page')
    // The steps' places (Amendment 12, Change 1): the same horizontal position and width on pages
    // 1, 2 and 3, whether a step is available or not and as the short line's digits grow.
    const stepsOnPageOne = horizontal(await stepBoxes(page))

    await step(page, 'Next page', /^Showing 26 to 50 of [\d,]+ results\./)
    await expect(pagerLineOf(page)).toHaveText(`26 to 50 of ${of}`)
    expect(horizontal(await stepBoxes(page))).toEqual(stepsOnPageOne)
    const pageTwo = await rowKeys(page)
    times.push(...(await receivedTimes(page)))
    const two = placeOf(page)
    expect(two.row).toBe('26')
    await step(page, 'Next page', /^Showing 51 to 75 of [\d,]+ results\./)
    await expect(pagerLineOf(page)).toHaveText(`51 to 75 of ${of}`)
    expect(horizontal(await stepBoxes(page))).toEqual(stepsOnPageOne)
    const pageThree = await rowKeys(page)
    const pageThreeUrl = page.url()
    times.push(...(await receivedTimes(page)))
    const three = placeOf(page)
    expect(three.row).toBe('51')
    expect(three.cursor).not.toBe(two.cursor)
    // Each row once over the three pages; a row is its accession number and test.
    const all = [...pageOne, ...pageTwo, ...pageThree]
    expect(all).toHaveLength(75)
    expect(new Set(all).size).toBe(75)
    // And the order holds across the pages: newest first.
    expect(times).toEqual([...times].sort((a, b) => b - a))

    // "First page" from the third page (Amendment 10): the first page's address keeps the
    // range and the page size, drops the cursor and the row; focus on the row count. The third
    // page is opened afresh, so the first page is not in the browser's cache and its answer can
    // be held: the steps stay put, and a second press at the same point opens nothing more
    // (Amendment 12, Change 1).
    await page.goto(pageThreeUrl)
    await expect(summary(page)).toHaveText(new RegExp(`^Showing 51 to 75 of ${of} results\\.`))
    await expectAvailableStep(page, 'First page')
    const firstAddress = new URL(await pressHeldAtSamePoint(page, hold, 'First page'))
    expect(firstAddress.searchParams.get('cursor')).toBeNull()
    expect(firstAddress.searchParams.get('row')).toBeNull()
    await expect(summary(page)).toHaveText(new RegExp(`^Showing 1 to 25 of ${of} results\\.`))
    await expect(summary(page)).toBeFocused()
    expect(placeOf(page)).toEqual({ cursor: null, row: null })
    await expect(page).toHaveURL(/[?&]range=90d(&|$)/)
    await expect(page).toHaveURL(/[?&]size=25(&|$)/)
    await expect(pagerLineOf(page)).toHaveText(`1 to 25 of ${of}`)
    expect(await rowKeys(page)).toEqual(pageOne)
    // Back: the third page, its address, rows, sentence and short line; Forward: the first page.
    await page.goBack()
    await expect(summary(page)).toHaveText(new RegExp(`^Showing 51 to 75 of ${of} results\\.`))
    expect(page.url()).toBe(pageThreeUrl)
    expect(await rowKeys(page)).toEqual(pageThree)
    await expect(pagerLineOf(page)).toHaveText(`51 to 75 of ${of}`)
    await page.goForward()
    await expect(summary(page)).toHaveText(new RegExp(`^Showing 1 to 25 of ${of} results\\.`))
    expect(placeOf(page)).toEqual({ cursor: null, row: null })
    expect(await rowKeys(page)).toEqual(pageOne)
    await expect(pagerLineOf(page)).toHaveText(`1 to 25 of ${of}`)
    await page.goBack()
    await expect(summary(page)).toHaveText(/^Showing 51 to 75 of/)
    expect(await rowKeys(page)).toEqual(pageThree)

    // Back with the pager: the second page again, the same rows and position.
    await step(page, 'Previous page', /^Showing 26 to 50 of [\d,]+ results\./)
    expect(await rowKeys(page)).toEqual(pageTwo)
    await step(page, 'Previous page', /^Showing 1 to 25 of [\d,]+ results\./)
    expect(await rowKeys(page)).toEqual(pageOne)
    await expectUnavailableStep(page, 'Previous page')

    // The browser's Back and Forward restore each address with its rows and summary.
    await page.goBack()
    await expect(summary(page)).toHaveText(/^Showing 26 to 50 of/)
    expect(await rowKeys(page)).toEqual(pageTwo)
    await page.goBack()
    await expect(summary(page)).toHaveText(/^Showing 51 to 75 of/)
    expect(placeOf(page)).toEqual(three)
    expect(await rowKeys(page)).toEqual(pageThree)
    await page.goForward()
    await expect(summary(page)).toHaveText(/^Showing 26 to 50 of/)
    expect(await rowKeys(page)).toEqual(pageTwo)

    // The third page's address without its row: the same rows, the line without positions.
    const withoutRow = new URL(page.url())
    withoutRow.search = `?range=90d&size=25&cursor=${three.cursor}`
    await page.goto(withoutRow.toString())
    await expect(summary(page)).toHaveText(
      new RegExp(`^Showing 25 of ${total.toLocaleString('en-US')} results\\.`),
    )
    expect(await rowKeys(page)).toEqual(pageThree)
    // Only the row changed on a middle page: the same rows; row 7 cannot be contradicted there
    // (a page before it and a page after it), so the line follows the row, never used for data.
    withoutRow.search = `?range=90d&size=25&cursor=${three.cursor}&row=7`
    await page.goto(withoutRow.toString())
    await expect(summary(page)).toHaveText(/^Showing 7 to 31 of/)
    expect(await rowKeys(page)).toEqual(pageThree)
    await expect(page).toHaveURL(/[?&]row=7(&|$)/)

    // The last page (Amendment 10): glucose over 30 days, 100 a page, by Next page to the end.
    await page.goto('/d/haem-chem/results?test=glucose&range=30d&size=100')
    await expect(summary(page)).toHaveText(/^Showing 1 to 100 of [\d,]+ results\./)
    const glucose = await totalShown(page)
    expect(glucose).toBeGreaterThan(100)
    // A total with another number of digits than the 90-day list's (Amendment 12, Change 1), by a
    // filter: the steps keep their horizontal places.
    expect(String(glucose).length).not.toBe(String(total).length)
    expect(horizontal(await stepBoxes(page))).toEqual(stepsOnPageOne)
    const glucoseOf = glucose.toLocaleString('en-US')
    let start = 1
    while ((await stepOf(page, 'Next page').getAttribute('aria-disabled')) !== 'true') {
      expect(start).toBeLessThan(5_000)
      start += 100
      await step(
        page,
        'Next page',
        new RegExp(
          `^Showing ${start.toLocaleString('en-US')} to [\\d,]+ of ${glucoseOf} results\\.`,
        ),
      )
    }
    const lastCount = glucose - start + 1
    await expect(pagerLineOf(page)).toHaveText(
      `${start.toLocaleString('en-US')} to ${glucoseOf} of ${glucoseOf}`,
    )
    await expectUnavailableStep(page, 'Next page')
    const lastRows = await rowKeys(page)
    const lastPlace = placeOf(page)
    expect(lastPlace.row).toBe(String(start))
    // Its address with the row changed, as typed: the same rows; the last page would end before
    // the total, so neither the sentence nor the short line gives positions; the address stays.
    const typed = page.url().replace(`row=${start}`, 'row=7')
    expect(typed).not.toBe(page.url())
    await page.goto(typed)
    await expect(summary(page)).toHaveText(
      new RegExp(`^Showing ${lastCount.toLocaleString('en-US')} of ${glucoseOf} results\\.`),
    )
    await expect(pagerLineOf(page)).toHaveText(
      `${lastCount.toLocaleString('en-US')} shown of ${glucoseOf}`,
    )
    expect(await rowKeys(page)).toEqual(lastRows)
    expect(page.url()).toBe(typed)
    // From there Previous page writes an address without a row: the position is not known. At
    // 1366 wide, with the longest line (no position, "Updating…") beside the page-size select,
    // while its answer is held: one line, nothing cut off (Amendment 12, Change 1).
    await page.setViewportSize({ width: 1366, height: 768 })
    await stepOf(page, 'Previous page').scrollIntoViewIfNeeded()
    hold.start()
    await stepOf(page, 'Previous page').click()
    await expect(pagerLineOf(page)).toContainText('Updating…')
    await expectPagerOnOneLine(page)
    hold.release()
    await expect(page).not.toHaveURL(/[?&]row=/)
    await expect(page).toHaveURL(/[?&]cursor=[A-Za-z0-9_-]+/)
    await expect(summary(page)).toHaveText(new RegExp(`^Showing 100 of ${glucoseOf} results\\.`))
    await expect(summary(page)).not.toContainText('Updating')
    expect(await rowKeys(page)).not.toEqual(lastRows)
    await expect(pagerLineOf(page)).toHaveText(`100 shown of ${glucoseOf}`)
    // A container narrow enough to wrap the pager under the page-size select: the steps still do
    // not move while a request is held (Amendment 12, Change 1).
    await narrowPagination(page)
    await pressHeldAtSamePoint(page, hold, 'Previous page')
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('a cursor past the end says "No more records." and leads to the first page; a refused cursor drops to the first page (M1.14)', async ({
    page,
  }) => {
    await signIn(page, 'haemchem.head')
    await page.goto(`/d/haem-chem/results?range=90d&cursor=${PAST_THE_END}&row=51`)
    await expect(page.getByRole('heading', { level: 2, name: 'No more records.' })).toBeVisible()
    await expect(summary(page)).toHaveCount(0)
    await page.getByRole('link', { name: 'Go to the first page', exact: true }).click()
    await expect(summary(page)).toHaveText(/^Showing 1 to 50 of/)
    // The link went with the empty state: keyboard focus is on the first page's row count.
    await expect(summary(page)).toBeFocused()
    await expect(page).not.toHaveURL(/[?&](cursor|row)=/)
    await expect(page).toHaveURL(/[?&]range=90d/)

    // A cursor the API refuses (400 on cursor): back to the first page, no error, one refusal only.
    const refusals: number[] = []
    page.on('response', (response) => {
      const url = new URL(response.url())
      if (url.pathname === '/api/v1/results' && url.searchParams.has('cursor')) {
        refusals.push(response.status())
      }
    })
    await page.goto('/d/haem-chem/results?range=90d&cursor=bm90LWEtY3Vyc29y&row=51')
    await expect(page).not.toHaveURL(/[?&](cursor|row)=/)
    await expect(summary(page)).toHaveText(/^Showing 1 to 50 of/)
    await expect(page.getByRole('main').getByRole('alert')).toHaveCount(0)
    expect(refusals).toEqual([400])
    await expectNoBannedStyles(page)
  })

  test('opens a result and returns to the same view', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head')
    await page.goto('/d/haem-chem/results?test=glucose&range=7d')
    await expect(summary(page)).toBeVisible()
    const link = bodyRows(page).first().getByRole('link')
    // The link's name also says which test it opens (a sample can have several results).
    await expect(link).toHaveAccessibleName(/^NPHRL-\d{6}-\d{4}, Glucose$/)
    const accession = (await link.textContent())!
    expect(accession).toMatch(/^NPHRL-\d{6}-\d{4}$/)
    await link.click()

    await expect(page.getByRole('heading', { level: 1, name: 'Glucose result' })).toBeVisible()
    // Only the internal id in the address, never the accession number.
    expect(new URL(page.url()).pathname).toMatch(
      /^\/d\/haem-chem\/results\/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/,
    )
    expect(page.url()).not.toContain('NPHRL')
    await expect(page.getByText(`Accession number ${accession}`, { exact: false })).toBeVisible()
    const sample = page.getByRole('region', { name: 'Sample' })
    await expect(sample.getByText(/^P-[2-9A-HJKMNP-Z]{6}$/)).toBeVisible()
    // The seeded Haem/Chem samples name no facility, and Haem/Chem requires none: no row (S3b.14).
    await expect(facilityRow(page)).toHaveCount(0)
    await expect(page.getByRole('region', { name: 'Result' }).getByText(/ mmol\/L$/)).toBeVisible()
    await expectNoBannedStyles(page)

    await page.getByRole('link', { name: 'Back to results' }).click()
    await expect(page).toHaveURL(/\/d\/haem-chem\/results\?/)
    await expect(page).toHaveURL(/[?&]test=glucose/)
    await expect(page).toHaveURL(/[?&]range=7d/)
    await expect(summary(page)).toBeVisible()
    expect(consoleProblems).toEqual([])
  })

  test('Serology shows coded results in words', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'serology.head')
    await expect(summary(page)).toBeVisible()
    const interpretations = await bodyRows(page).locator('td:nth-of-type(3)').allTextContents()
    expect(interpretations.length).toBeGreaterThan(0)
    // The tests in use since S2.15 (D61): positive or negative, RPR reactive or non-reactive.
    for (const text of interpretations) {
      expect(text).toMatch(/^(Positive|Negative|Reactive|Non-reactive)$/)
    }
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('Serology: HIV Ag/Ab ELISA results, positive or negative with their OD (S3.14)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'serology.head')
    await expect(summary(page)).toBeVisible()
    await page.getByRole('combobox', { name: 'Test' }).selectOption('hiv_elisa')
    await expect(page).toHaveURL(/[?&]test=hiv_elisa/)
    await expect(summary(page)).not.toContainText('Updating')
    // The default 30 days hold working days, each with 1 to 3 seeded ELISA results (D117).
    expect(await totalShown(page)).toBeGreaterThan(0)
    await expect(bodyRows(page).first().locator('td').first()).toHaveText('HIV Ag/Ab ELISA')
    // Serology columns after the accession number: test, value, interpretation.
    const tests = await bodyRows(page).locator('td:nth-of-type(1)').allTextContents()
    const values = await bodyRows(page).locator('td:nth-of-type(2)').allTextContents()
    const interpretations = await bodyRows(page).locator('td:nth-of-type(3)').allTextContents()
    expect(tests.length).toBeGreaterThan(0)
    expect(new Set(tests)).toEqual(new Set(['HIV Ag/Ab ELISA']))
    expect(values).toHaveLength(tests.length)
    expect(values.filter((text) => !/^\d\.\d{3} OD$/.test(text))).toEqual([])
    expect(interpretations).toHaveLength(tests.length)
    expect(interpretations.filter((text) => !/^(Positive|Negative)$/.test(text))).toEqual([])
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('Serology filters offer the tests in use; this quarter and this year; an old address keeps a retired test (S2.15)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'serology.head')
    await expect(summary(page)).toBeVisible()
    const testFilter = page.getByRole('combobox', { name: 'Test' })
    await expect(testFilter.getByRole('option')).toHaveText([
      'All tests',
      'Dengue IgM ELISA',
      'HIV Ag/Ab ELISA',
      'HIV rapid test',
      'Syphilis RPR',
    ])
    await testFilter.selectOption('dengue_igm')
    await expect(page).toHaveURL(/[?&]test=dengue_igm/)
    await expect(summary(page)).not.toContainText('Updating')
    const days30 = await totalShown(page)
    expect(days30).toBeGreaterThan(0)
    const tests = await bodyRows(page).locator('td:nth-of-type(1)').allTextContents()
    expect(new Set(tests)).toEqual(new Set(['Dengue IgM ELISA']))
    // The OD value in each row, with its unit.
    await expect(bodyRows(page).first().locator('td:nth-of-type(2)')).toHaveText(/^\d\.\d{3} OD$/)

    // This quarter: from its first day (Guyana midnight), so at least the last 30 days once the
    // quarter is that long. The request is checked, not the dates on the page: with the browser's
    // clock held (FROZEN_NOW) the page's date labels read one day early, a test-clock effect.
    const today = guyanaDay(FROZEN_NOW ?? new Date())
    const quarterStart = `${today.slice(0, 4)}-${String(Math.floor((Number(today.slice(5, 7)) - 1) / 3) * 3 + 1).padStart(2, '0')}-01`
    const listedFrom = (day: string) =>
      page.waitForRequest((request) => {
        const url = new URL(request.url())
        return (
          url.pathname === '/api/v1/results' &&
          url.searchParams.get('test') === 'dengue_igm' &&
          url.searchParams.get('from') === `${day}T04:00:00.000Z`
        )
      })
    const quarterAsked = listedFrom(quarterStart)
    await page.getByRole('button', { name: 'This quarter' }).click()
    await quarterAsked
    await expect(page).toHaveURL(/[?&]range=quarter/)
    await expect(page).toHaveURL(/[?&]test=dengue_igm/)
    await expect(summary(page)).not.toContainText('Updating')
    const quarter = await totalShown(page)
    expect(quarter).toBeGreaterThan(0)
    if (daysBetween(quarterStart, today) >= 30) expect(quarter).toBeGreaterThanOrEqual(days30)

    const yearAsked = listedFrom(`${today.slice(0, 4)}-01-01`)
    await page.getByRole('button', { name: 'This year' }).click()
    await yearAsked
    await expect(page).toHaveURL(/[?&]range=year/)
    await expect(summary(page)).not.toContainText('Updating')
    expect(await totalShown(page)).toBeGreaterThanOrEqual(quarter)
    // Reloading keeps the preset by name.
    await page.reload()
    await expect(page.getByRole('button', { name: 'This year' })).toHaveAttribute(
      'aria-pressed',
      'true',
    )

    // An old address naming the retired Dengue NS1 keeps that filter; the seed has none of it.
    await page.goto('/d/serology/results?test=dengue_ns1')
    await expect(testFilter).toHaveValue('dengue_ns1')
    await expect(testFilter.locator('option:checked')).toHaveText(
      'Dengue NS1 antigen (no longer offered)',
    )
    await expect(page.getByText('No results match these filters.')).toBeVisible()
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('an unknown test code says so, shows all tests and leaves the address; its one 404 is the only console message (S2.15b)', async ({
    page,
  }) => {
    await signIn(page, 'serology.head')
    await expect(summary(page)).toBeVisible()
    // Each console message with the address it came from: the lookup's 404 is expected, nothing else.
    const messages: { type: string; text: string; url: string }[] = []
    page.on('console', (message) =>
      messages.push({ type: message.type(), text: message.text(), url: message.location().url }),
    )
    page.on('pageerror', (error) =>
      messages.push({ type: 'pageerror', text: error.message, url: '' }),
    )
    await page.goto('/d/serology/results?test=glucose&range=7d')
    await expect(page.getByText('No test with that code. Showing all tests.')).toBeVisible()
    await expect(page).toHaveURL(/\/d\/serology\/results\?range=7d$/)
    await expect(summary(page)).toBeVisible()
    await expect(page.getByRole('combobox', { name: 'Test' })).toHaveValue('')
    const problems = messages.filter((message) =>
      ['error', 'warning', 'pageerror'].includes(message.type),
    )
    expect(problems).toHaveLength(1)
    expect(problems[0]!.text).toMatch(/status of 404/)
    expect(new URL(problems[0]!.url).pathname).toBe('/api/v1/departments/serology/form-schema')
    expect(new URL(problems[0]!.url).searchParams.get('test')).toBe('glucose')
    await expectNoBannedStyles(page)
  })

  test('another department’s results are not found', async ({ page }) => {
    await signIn(page, 'serology.head')
    await page.goto('/d/haem-chem/results')
    await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
  })
})

/*
 * Screenshots for verify-ui (1366×768 and 1920×1080), only when asked for:
 * E2E_SCREENSHOTS=1. Written to .verification/stage1-s1.14/ (gitignored).
 */
test.describe('screenshots', () => {
  test.skip(!process.env.E2E_SCREENSHOTS, 'Set E2E_SCREENSHOTS=1 to capture screenshots.')

  for (const viewport of [
    { width: 1366, height: 768 },
    { width: 1920, height: 1080 },
  ]) {
    const size = `${viewport.width}x${viewport.height}`

    test(`results pages at ${size}`, async ({ browser }) => {
      const context = await browser.newContext({ viewport })
      const page = await context.newPage()
      const shot = async (name: string) => {
        await page.evaluate(() => document.fonts.ready)
        await page.screenshot({ path: path.join(SCREENSHOTS, `${name}-${size}.png`) })
      }

      await signIn(page, 'haemchem.head')
      await expect(summary(page)).toBeVisible()
      await shot('haemchem-results')
      // The bottom of the page: the last rows and the page links.
      await pages(page).scrollIntoViewIfNeeded()
      await shot('haemchem-results-pagination')
      await page.goto('/d/haem-chem/results?test=glucose&range=90d')
      await step(page, 'Next page', /^Showing 51 to 100/)
      await shot('haemchem-glucose-90d-page2')
      await page.getByRole('button', { name: 'Custom' }).click()
      await shot('haemchem-custom-range')
      await page.goto('/d/haem-chem/results?range=custom&from=2025-01-01&to=2025-01-31')
      await expect(page.getByRole('heading', { name: 'No results in this range.' })).toBeVisible()
      await shot('haemchem-empty-range')
      // The "no results match these filters" shot is taken in Serology below: with Verified no
      // longer offered (S2.16, D8) no Haem/Chem filter is empty on the seeded data.
      await page.goto(`/d/haem-chem/results?cursor=${PAST_THE_END}`)
      await expect(page.getByText('No more records.')).toBeVisible()
      await shot('haemchem-past-last-page')
      await page.goto('/d/haem-chem/results?test=glucose&range=7d')
      await bodyRows(page).first().getByRole('link').click()
      await expect(page.getByRole('heading', { level: 1, name: 'Glucose result' })).toBeVisible()
      await expect(page.getByRole('region', { name: 'Sample' }).getByText(/^P-/)).toBeVisible()
      await shot('haemchem-result-detail')
      await page.goto('/d/haem-chem/results/00000000-0000-7000-8000-000000000000')
      await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
      await shot('result-not-found')
      await context.close()

      const serology = await browser.newContext({ viewport })
      const serologyPage = await serology.newPage()
      await signIn(serologyPage, 'serology.head')
      await expect(summary(serologyPage)).toBeVisible()
      await serologyPage.evaluate(() => document.fonts.ready)
      await serologyPage.screenshot({
        path: path.join(SCREENSHOTS, `serology-results-${size}.png`),
      })
      await serologyPage.goto('/d/serology/results?test=syphilis_rpr&range=90d')
      await expect(summary(serologyPage)).toBeVisible()
      await serologyPage.screenshot({
        path: path.join(SCREENSHOTS, `serology-rpr-90d-${size}.png`),
      })
      // An old address naming the retired Dengue NS1: the seed has none of it, so the filter
      // matches nothing (the empty-filters state).
      await serologyPage.goto('/d/serology/results?test=dengue_ns1')
      await expect(
        serologyPage.getByRole('heading', { name: 'No results match these filters.' }),
      ).toBeVisible()
      await serologyPage.screenshot({
        path: path.join(SCREENSHOTS, `serology-empty-filters-${size}.png`),
      })
      await serology.close()

      const director = await browser.newContext({ viewport })
      const directorPage = await director.newPage()
      await directorPage.goto('/login')
      await directorPage.getByLabel('Username').fill('director')
      await directorPage.getByLabel('Password').fill(PASSWORD)
      await directorPage.getByRole('button', { name: 'Sign in' }).click()
      await expect(
        directorPage.getByRole('heading', { level: 1, name: 'Director hub' }),
      ).toBeVisible()
      await directorPage.goto('/d/serology/results')
      await expect(summary(directorPage)).toBeVisible()
      await directorPage.screenshot({
        path: path.join(SCREENSHOTS, `director-serology-results-${size}.png`),
      })
      await director.close()
    })
  }
})
