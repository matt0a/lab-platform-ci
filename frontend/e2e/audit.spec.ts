import path from 'node:path'

import { type Page } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { alertsPageOf } from './support/alertPages.ts'
import { findBannedRenderedStyles } from './support/bannedStyles.ts'
import { refuseOffsetPage } from './support/offsetPage.ts'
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
 * The audit log (plan S3.5, D55): the Director and the Admin open it from the
 * navigation and read every department's records, newest first, metadata
 * only; filters go into the URL and the query, and the table matches the API's
 * answer; department users have no link, get "Page not found" at the address
 * and 403 from the API. Needs a running backend with the seeded role logins
 * (see e2e/README.md); the seed's QC backfill and the other journeys write the
 * records it reads. Read-only, except that the paging test (M1.15) makes small
 * CSV exports as the Director until the log has a second page (each export
 * writes one audit record, nothing else). With E2E_SCREENSHOTS=1 it saves
 * screenshots to .verification/stage3-s3.5/.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the audit log journeys in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the seeded backend to run the audit log journeys.')

const SCREENSHOTS = path.resolve(import.meta.dirname, '../../.verification/stage3-s3.5')

/** Synthetic identifiers that must never appear on this page (metadata only). */
const PATIENT_CODE = /P-[2-9A-HJKMNP-Z]{6}/
const ACCESSION = /NPHRL-\d{6}-\d{4}/

interface AuditPageBody {
  items: {
    occurredAt: string
    actor: string | null
    /** Who acted (M3.7a): `actor` is set only for USER. */
    actorKind: 'USER' | 'WITHHELD' | 'SYSTEM'
    action: string
    entityType: string
    department: { code: string; name: string } | null
  }[]
  size: number
  totalItems: number
  /** The keyset cursors (M1.12): the page after and before this one, null at each end. */
  nextCursor: string | null
  previousCursor: string | null
  departments: { code: string; name: string }[]
}

function watchConsole(page: Page) {
  const problems: string[] = []
  page.on('console', (message) => {
    if (message.type() === 'error' || message.type() === 'warning') problems.push(message.text())
  })
  page.on('pageerror', (error) => problems.push(error.message))
  return problems
}

/** Sign in and return the access token the backend issued (for the direct API checks only). */
async function signIn(page: Page, login: string, landing: RegExp | string): Promise<string> {
  const response = page.waitForResponse(
    (r) => r.url().endsWith('/api/v1/auth/login') && r.request().method() === 'POST',
  )
  await page.goto('/login')
  await page.getByLabel('Username').fill(login)
  await page.getByLabel('Password').fill(PASSWORD)
  await page.getByRole('button', { name: 'Sign in' }).click()
  const body = (await (await response).json()) as { accessToken: string }
  await expect(page.getByRole('heading', { level: 1, name: landing })).toBeVisible()
  return body.accessToken
}

async function expectNoBannedStyles(page: Page) {
  await page.evaluate(() => document.fonts.ready)
  expect(await findBannedRenderedStyles(page)).toEqual([])
}

const navigation = (page: Page) => page.getByRole('navigation', { name: 'Main navigation' })
const summary = (page: Page) => page.locator('[data-slot="audit-summary"]')
const rows = (page: Page) => page.locator('[data-slot="audit-event"]')

/** The API's answer for this query string, with the user's token. */
async function apiPage(page: Page, token: string, query: string): Promise<AuditPageBody> {
  const response = await page.request.get(`/api/v1/audit-events${query}`, {
    headers: { Authorization: `Bearer ${token}` },
  })
  expect(response.status()).toBe(200)
  return (await response.json()) as AuditPageBody
}

/** "Showing 1 to 50 of 1,284 records" for this answer, read at position `first` (1: the first page). */
function summaryFor(body: AuditPageBody, first = 1): RegExp {
  const total = body.totalItems.toLocaleString('en-GB')
  const last = first + body.items.length - 1
  const noun = body.totalItems === 1 ? 'record' : 'records'
  return new RegExp(`^Showing ${first} to ${last} of ${total} ${noun}, newest first\\.`)
}

/** The pager's short line for this answer at position `first` ("51 to 100 of 1,284"; Amendment 10). */
function shortLineFor(body: AuditPageBody, first = 1): string {
  const total = body.totalItems.toLocaleString('en-GB')
  return `${first.toLocaleString('en-GB')} to ${(first + body.items.length - 1).toLocaleString('en-GB')} of ${total}`
}

/** Rows per audit page (fixed by the API). */
const AUDIT_PAGE = 50

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']

/** An instant as the audit table shows it: "8 Dec 2026, 08:15", Guyana time (UTC−4, no daylight saving). */
function guyanaDateTime(instant: string): string {
  const at = new Date(Date.parse(instant) - 4 * 3_600_000)
  const two = (value: number) => String(value).padStart(2, '0')
  const day = `${at.getUTCDate()} ${MONTHS[at.getUTCMonth()]} ${at.getUTCFullYear()}`
  return `${day}, ${two(at.getUTCHours())}:${two(at.getUTCMinutes())}`
}

/** What each row of the table shows (time, user, department), in order, from the page. */
async function shownRecords(page: Page): Promise<string[]> {
  return rows(page).evaluateAll((trs) =>
    trs.map((tr) => {
      const cells = Array.from(tr.querySelectorAll('th, td')).map((cell) =>
        (cell.textContent ?? '').replace(/\s+/g, ' ').trim(),
      )
      // Time, user and department; a record of no department shows a dash and "No department".
      return [cells[0], cells[1], cells[4]].join(' | ')
    }),
  )
}

/** The same for the API's answer: what the table must show for it, row by row. */
function expectedRecords(body: AuditPageBody): string[] {
  return body.items.map((item) =>
    [
      guyanaDateTime(item.occurredAt),
      // Chosen by the actor kind, never by a missing login (M3.7a).
      item.actorKind === 'USER'
        ? item.actor
        : item.actorKind === 'WITHHELD'
          ? 'User not shown'
          : 'System',
      item.department?.name ?? '–No department',
    ].join(' | '),
  )
}

/**
 * At least `count` audit records on the stack: each missing one is written by a 7-day Haem/Chem
 * CSV export by the signed-in user (an export is always audited; one at a time, as the API caps
 * exports running at once). Only on a throwaway stack, like every spec here.
 */
async function topUpAuditRecords(page: Page, token: string, count: number) {
  const { totalItems } = await apiPage(page, token, '')
  for (let made = totalItems; made < count; made++) {
    const response = await page.request.get('/api/v1/exports/csv', {
      params: { department: 'haem-chem', range: '7d' },
      headers: { Authorization: `Bearer ${token}` },
    })
    expect(response.status()).toBe(200)
  }
  // Every export's record is in the log before the test reads its totals.
  await expect
    .poll(async () => (await apiPage(page, token, '')).totalItems)
    .toBeGreaterThanOrEqual(count)
}

test.describe('audit log', () => {
  for (const login of ['director', 'admin'] as const) {
    test(`${login} reads every department's records from the navigation, metadata only`, async ({
      page,
    }) => {
      const consoleProblems = watchConsole(page)
      const token = await signIn(page, login, 'Director hub')
      const link = navigation(page).getByRole('link', { name: 'Audit log' })
      await expect(link).toBeVisible()
      await link.click()
      await expect(page).toHaveURL('/admin/audit')
      await expect(page.getByRole('heading', { level: 1, name: 'Audit log' })).toBeVisible()
      await expect(link).toHaveAttribute('aria-current', 'page')

      // The first page, as the screen asks for it: no cursor, no page number.
      const body = await apiPage(page, token, '')
      expect(body.totalItems).toBeGreaterThan(0)
      await expect(summary(page)).toHaveText(summaryFor(body))
      await expect(rows(page)).toHaveCount(body.items.length)
      // The pager offers the next page exactly when the API has one.
      await expect(
        page.getByRole('navigation', { name: 'Pages' }).getByRole('link', { name: 'Next page' }),
      ).toHaveCount(body.nextCursor ? 1 : 0)
      // Every department is offered for the filter, by name.
      const options = await page.getByLabel('Department').locator('option').allTextContents()
      expect(options).toEqual(['All departments', ...body.departments.map((d) => d.name)])

      const text = (await page.locator('main').textContent()) ?? ''
      expect(text).not.toMatch(PATIENT_CODE)
      expect(text).not.toMatch(ACCESSION)
      await expectNoBannedStyles(page)
      expect(consoleProblems).toEqual([])
    })
  }

  test('filters by department and action into the URL and the query, and back keeps them', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    const token = await signIn(page, 'director', 'Director hub')
    await page.goto('/admin/audit')
    await expect(summary(page)).toBeVisible()

    const filters = page.getByRole('form', { name: 'Audit log filters' })
    await filters.getByLabel('Department').selectOption('haem-chem')
    await filters.getByLabel('Action').selectOption('QC_RUN_REJECT_RULES_ADDED')
    await filters.getByRole('button', { name: 'Apply filters' }).click()
    await expect(page).toHaveURL(
      '/admin/audit?department=haem-chem&action=QC_RUN_REJECT_RULES_ADDED',
    )

    const body = await apiPage(
      page,
      token,
      '?department=haem-chem&action=QC_RUN_REJECT_RULES_ADDED',
    )
    // The seed's QC backfill audits the planted Haem/Chem rejections (system actions).
    expect(body.totalItems).toBeGreaterThan(0)
    await expect(summary(page)).toHaveText(summaryFor(body))
    // Focus moves to the row count, never to the page body (design round 1).
    await expect(summary(page)).toBeFocused()
    await expect(rows(page)).toHaveCount(body.items.length)
    for (const row of await rows(page).all()) {
      await expect(row).toContainText('Haematology/Chemistry')
      await expect(row).toContainText('QC run rejected by a rule')
    }

    // Days: one far-past day has no records; the URL keeps the filters and back restores them.
    await filters.getByLabel('From').fill('2001-01-01')
    await filters.getByLabel('To', { exact: true }).fill('2001-01-01')
    await filters.getByRole('button', { name: 'Apply filters' }).click()
    await expect(page).toHaveURL(
      '/admin/audit?department=haem-chem&action=QC_RUN_REJECT_RULES_ADDED&from=2001-01-01&to=2001-01-01',
    )
    await expect(
      page.getByRole('heading', {
        name: 'No audit records match these filters.',
      }),
    ).toBeVisible()
    await page.goBack()
    await expect(page).toHaveURL(
      '/admin/audit?department=haem-chem&action=QC_RUN_REJECT_RULES_ADDED',
    )
    await expect(filters.getByLabel('From')).toHaveValue('')

    await expect(filters.getByLabel('Department')).toHaveValue('haem-chem')
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  /*
   * A half-typed date ("11/20/yyyy") lives only in the browser: the input's value is '' and
   * validity.badInput is true. Leaving the field says so at once; when the URL's filters change
   * (Show all records, Back), the input is cleared too (Codex round 3, design round 2).
   */
  test('a half-typed date is named on leaving the field and cleared by Show all records and by Back', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'director', 'Director hub')
    const filters = page.getByRole('form', { name: 'Audit log filters' })
    const from = filters.getByLabel('From')
    const partial = () => from.evaluate((input) => (input as HTMLInputElement).validity.badInput)
    const halfType = async () => {
      await from.click()
      await page.keyboard.type('1120') // month and day, no year
      // Leave the field (Tab would only move to its year part): focus the Department filter.
      await filters.getByLabel('Department').focus()
      expect(await partial()).toBe(true)
      await expect(filters).toContainText('Not a complete date')
    }

    // Show all records, from a filtered empty answer.
    await page.goto('/admin/audit?action=NOTIFICATION_ACKNOWLEDGED&from=2001-01-01&to=2001-01-01')
    await expect(
      page.getByRole('heading', {
        name: 'No audit records match these filters.',
      }),
    ).toBeVisible()
    await from.fill('')
    await halfType()
    await page.getByRole('link', { name: 'Show all records' }).click()
    await expect(page).toHaveURL('/admin/audit')
    await expect(summary(page)).toBeFocused()
    expect(await partial()).toBe(false)
    await expect(from).toHaveValue('')
    await expect(filters).toContainText('Any day')
    await expect(filters).not.toContainText('Not a complete date')

    // Back, after applying a filter.
    await filters.getByLabel('Action').selectOption('QC_RUN_REJECT_RULES_ADDED')
    await filters.getByRole('button', { name: 'Apply filters' }).click()
    await expect(page).toHaveURL('/admin/audit?action=QC_RUN_REJECT_RULES_ADDED')
    await halfType()
    await page.goBack()
    await expect(page).toHaveURL('/admin/audit')
    await expect(filters.getByLabel('Action')).toHaveValue('')
    expect(await partial()).toBe(false)
    await expect(filters).toContainText('Any day')
    expect(consoleProblems).toEqual([])
  })

  /*
   * The audit records this test writes (CSV exports by the Director, one record each) are read by
   * no other spec's totals: audit.spec's other tests compare the screen with the API's answer of
   * the moment, and only demo-story.spec counts audit records exactly, on its own fresh seed and
   * never in the shared run.
   */
  test('pages forward and back by cursor over three pages: each page the API’s records, the summary and short line of each page, First page, Back and Forward, a changed row on the last page (M1.15, M1.16a)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    const token = await signIn(page, 'director', 'Director hub')
    // Three pages at least, whatever ran before: a fresh seed holds about 30 records (its QC
    // backfill), so the test writes what is missing itself, through the application.
    await topUpAuditRecords(page, token, 2 * AUDIT_PAGE + 1)
    const first = await apiPage(page, token, '')
    expect(first.totalItems).toBeGreaterThan(2 * AUDIT_PAGE)
    expect(first.nextCursor, 'the audit log has a second page').not.toBeNull()
    const pages = page.getByRole('navigation', { name: 'Pages' })
    /** The API's answer for the cursor in the page's address. */
    const apiFor = (url: string) =>
      apiPage(page, token, `?cursor=${new URL(url).searchParams.get('cursor')}`)

    // The list's answers can be held in the browser (Amendment 12); nothing is answered here.
    const hold = await holdList(page, (url) => url.pathname === '/api/v1/audit-events')
    await page.goto('/admin/audit')
    await expect(summary(page)).toHaveText(summaryFor(first))
    expect(await shownRecords(page)).toEqual(expectedRecords(first))
    expect(new URL(page.url()).searchParams.get('cursor')).toBeNull()
    // The pager's short line between its steps (Amendment 10); First page and Previous page unavailable.
    await expect(pagerLineOf(page)).toHaveText(shortLineFor(first))
    await expectUnavailableStep(page, 'First page')
    await expectUnavailableStep(page, 'Previous page')
    // The steps' places (Amendment 12, Change 1): the same horizontal position and width on pages
    // 1, 2 and 3, whether a step is available or not and as the short line's digits grow.
    const stepsOnPageOne = horizontal(await stepBoxes(page))

    await pages.getByRole('link', { name: 'Next page', exact: true }).click()
    await expect(page).toHaveURL(/[?&]row=51(&|$)/)
    await expect(page).not.toHaveURL(/[?&]page=/)
    const secondUrl = page.url()
    const second = await apiFor(secondUrl)
    await expect(summary(page)).toHaveText(summaryFor(second, 51))
    await expect(summary(page)).toBeFocused()
    await expect(pagerLineOf(page)).toHaveText(shortLineFor(second, 51))
    expect(horizontal(await stepBoxes(page))).toEqual(stepsOnPageOne)
    expect(await shownRecords(page)).toEqual(expectedRecords(second))
    expect(second.nextCursor, 'the audit log has a third page').not.toBeNull()

    await pages.getByRole('link', { name: 'Next page', exact: true }).click()
    await expect(page).toHaveURL(/[?&]row=101(&|$)/)
    const thirdUrl = page.url()
    const third = await apiFor(thirdUrl)
    await expect(summary(page)).toHaveText(summaryFor(third, 101))
    await expect(pagerLineOf(page)).toHaveText(shortLineFor(third, 101))
    expect(horizontal(await stepBoxes(page))).toEqual(stepsOnPageOne)
    expect(await shownRecords(page)).toEqual(expectedRecords(third))

    // "First page" from the third page (Amendment 10): no cursor or row; focus on the row count.
    // Back: the third page again; Forward: the first page.
    // The third page is opened afresh, so the first page's answer is not cached and can be held:
    // the steps stay put, and a second press at the same point opens nothing more (Amendment 12).
    await page.goto(thirdUrl)
    await expect(summary(page)).toHaveText(summaryFor(third, 101))
    await expectAvailableStep(page, 'First page')
    expect(new URL(await pressHeldAtSamePoint(page, hold, 'First page')).search).toBe('')
    await expect(summary(page)).toHaveText(summaryFor(first))
    await expect(summary(page)).toBeFocused()
    expect(new URL(page.url()).search).toBe('')
    await expect(pagerLineOf(page)).toHaveText(shortLineFor(first))
    expect(await shownRecords(page)).toEqual(expectedRecords(first))
    await page.goBack()
    await expect(summary(page)).toHaveText(summaryFor(third, 101))
    expect(page.url()).toBe(thirdUrl)
    expect(await shownRecords(page)).toEqual(expectedRecords(third))
    await expect(pagerLineOf(page)).toHaveText(shortLineFor(third, 101))
    await page.goForward()
    await expect(summary(page)).toHaveText(summaryFor(first))
    expect(new URL(page.url()).search).toBe('')
    expect(await shownRecords(page)).toEqual(expectedRecords(first))
    await expect(pagerLineOf(page)).toHaveText(shortLineFor(first))
    await page.goBack()
    await expect(summary(page)).toHaveText(summaryFor(third, 101))

    // Back with the pager: the second page's records again, at its position.
    await pages.getByRole('link', { name: 'Previous page', exact: true }).click()
    await expect(summary(page)).toHaveText(summaryFor(second, 51))
    expect(await shownRecords(page)).toEqual(expectedRecords(second))

    // The browser's Back and Forward restore each address with its records and summary.
    await page.goBack()
    await expect(summary(page)).toHaveText(summaryFor(third, 101))
    expect(await shownRecords(page)).toEqual(expectedRecords(third))
    await page.goBack()
    await expect(summary(page)).toHaveText(summaryFor(second, 51))
    expect(await shownRecords(page)).toEqual(expectedRecords(second))
    await page.goBack()
    await expect(summary(page)).toHaveText(summaryFor(first))
    expect(await shownRecords(page)).toEqual(expectedRecords(first))
    await page.goForward()
    await expect(summary(page)).toHaveText(summaryFor(second, 51))
    expect(page.url()).toBe(secondUrl)

    // The second page's address without its row: the same records, the line without positions.
    const withoutRow = new URL(secondUrl)
    // Every parameter but the row (written out: the D88 scan reads a call named delete as a request).
    withoutRow.search = new URLSearchParams(
      [...withoutRow.searchParams].filter(([key]) => key !== 'row'),
    ).toString()
    await page.goto(withoutRow.toString())
    await expect(summary(page)).toHaveText(
      new RegExp(`^Showing ${second.items.length} of [\\d,]+ records, newest first\\.`),
    )
    expect(await shownRecords(page)).toEqual(expectedRecords(second))
    // Only the row changed on a middle page: the same records; row 7 cannot be contradicted there
    // (a page before it and a page after it), so the line follows the row, never used for data.
    withoutRow.searchParams.set('row', '7')
    await page.goto(withoutRow.toString())
    await expect(summary(page)).toHaveText(summaryFor(second, 7))
    expect(await shownRecords(page)).toEqual(expectedRecords(second))

    // The last page (Amendment 10), by Next page to the end, compared with the API's answer.
    await page.goto('/admin/audit')
    await expect(summary(page)).toHaveText(summaryFor(first))
    let start = 1
    while ((await stepOf(page, 'Next page').getAttribute('aria-disabled')) !== 'true') {
      expect(start).toBeLessThan(10_000)
      start += AUDIT_PAGE
      await stepOf(page, 'Next page').click()
      await expect(page).toHaveURL(new RegExp(`[?&]row=${start}(&|$)`))
      await expect(summary(page)).toHaveText(
        new RegExp(`^Showing ${start.toLocaleString('en-GB')} to `),
      )
      await expect(summary(page)).not.toContainText('Updating')
    }
    const lastUrl = page.url()
    const last = await apiFor(lastUrl)
    expect(last.nextCursor).toBeNull()
    await expect(summary(page)).toHaveText(summaryFor(last, start))
    await expect(pagerLineOf(page)).toHaveText(shortLineFor(last, start))
    expect(await shownRecords(page)).toEqual(expectedRecords(last))
    await expectUnavailableStep(page, 'Next page')
    // Its address with the row changed, as typed: the same records; the last page would end
    // before the total, so neither the sentence nor the short line gives positions; the address stays.
    const typed = lastUrl.replace(`row=${start}`, 'row=7')
    expect(typed).not.toBe(lastUrl)
    await page.goto(typed)
    const totalText = last.totalItems.toLocaleString('en-GB')
    await expect(summary(page)).toHaveText(
      new RegExp(`^Showing ${last.items.length} of ${totalText} records?, newest first\\.`),
    )
    await expect(pagerLineOf(page)).toHaveText(`${last.items.length} shown of ${totalText}`)
    expect(await shownRecords(page)).toEqual(expectedRecords(last))
    expect(page.url()).toBe(typed)
    // From there Previous page writes an address without a row: the position is not known.
    await stepOf(page, 'Previous page').click()
    await expect(page).not.toHaveURL(/[?&]row=/)
    await expect(page).toHaveURL(/[?&]cursor=[A-Za-z0-9_-]+/)
    await expect(summary(page)).toHaveText(
      new RegExp(`^Showing ${AUDIT_PAGE} of ${totalText} records, newest first\\.`),
    )
    await expect(summary(page)).not.toContainText('Updating')
    await expect(pagerLineOf(page)).toHaveText(`${AUDIT_PAGE} shown of ${totalText}`)
    expect(await shownRecords(page)).toEqual(expectedRecords(await apiFor(page.url())))

    // A total with another number of digits (Amendment 12, Change 1), by data: the audit log
    // answered in this browser with 1,050 synthetic records (no patient, no identifier); the
    // steps keep their horizontal places.
    expect(String(first.totalItems).length).not.toBe(String(1050).length)
    const synthetic = Array.from({ length: 1050 }, (_, index) => {
      const at = new Date(Date.now() - (index + 1) * 60_000).toISOString()
      return {
        id: `00000000-0000-7000-d000-${String(index + 1).padStart(12, '0')}`,
        createdAt: at,
        occurredAt: at,
        actor: 'haemchem.entry',
        actorKind: 'USER',
        action: 'RESULT_RECORDED',
        entityType: 'RESULT',
        department: { code: 'haem-chem', name: 'Haematology/Chemistry' },
      }
    })
    await page.route(
      (url) => url.pathname === '/api/v1/audit-events',
      (route) => {
        const refused = refuseOffsetPage(route)
        if (refused) return refused
        return route.request().method() === 'GET'
          ? route.fulfill({
              json: {
                ...alertsPageOf(synthetic, new URL(route.request().url()).searchParams),
                departments: [{ code: 'haem-chem', name: 'Haematology/Chemistry' }],
              },
            })
          : route.fallback()
      },
    )
    await page.goto('/admin/audit')
    await expect(summary(page)).toHaveText(/^Showing 1 to 50 of 1,050 records, newest first\./)
    expect(horizontal(await stepBoxes(page))).toEqual(stepsOnPageOne)
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('a day range before the first day is refused on the page', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'admin', 'Director hub')
    await page.goto('/admin/audit')
    await expect(summary(page)).toBeVisible()
    const filters = page.getByRole('form', { name: 'Audit log filters' })
    await filters.getByLabel('From').fill('2026-11-16')
    await filters.getByLabel('To', { exact: true }).fill('2026-11-01')
    await filters.getByRole('button', { name: 'Apply filters' }).click()
    const problem = page.getByRole('region', { name: 'There is a problem' })
    await expect(problem).toBeFocused()
    await expect(problem).toContainText('The last day must be the same as or after the first day.')
    await expect(page).toHaveURL('/admin/audit')
    expect(consoleProblems).toEqual([])
  })

  test('department users cannot reach the audit log', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    const auditRequests: string[] = []
    page.on('request', (request) => {
      if (new URL(request.url()).pathname === '/api/v1/audit-events')
        auditRequests.push(request.url())
    })
    const token = await signIn(page, 'haemchem.head', / dashboard$/)
    await expect(navigation(page).getByRole('link', { name: 'Audit log' })).toHaveCount(0)
    await expect(navigation(page).getByRole('heading', { name: 'Administration' })).toHaveCount(0)

    await page.goto('/admin/audit')
    await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    expect(auditRequests).toEqual([])

    // The API refuses it too.
    const direct = await page.request.get('/api/v1/audit-events', {
      headers: { Authorization: `Bearer ${token}` },
    })
    expect(direct.status()).toBe(403)
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })
})

/*
 * Screenshots for verify-ui (1366×768 and 1920×1080), only when asked for:
 * E2E_SCREENSHOTS=1. Written to .verification/stage3-s3.5/ (gitignored).
 */
test.describe('screenshots', () => {
  test.skip(!process.env.E2E_SCREENSHOTS, 'Set E2E_SCREENSHOTS=1 to capture screenshots.')

  for (const viewport of [
    { width: 1366, height: 768 },
    { width: 1920, height: 1080 },
  ]) {
    const size = `${viewport.width}x${viewport.height}`

    test(`audit log at ${size}`, async ({ browser }) => {
      const context = await browser.newContext({ viewport })
      const page = await context.newPage()
      const shoot = async (name: string, fullPage = true) => {
        await page.evaluate(() => document.fonts.ready)
        await page.screenshot({
          path: path.join(SCREENSHOTS, `${name}-${size}.png`),
          fullPage,
        })
      }

      await signIn(page, 'director', 'Director hub')
      await page.goto('/admin/audit')
      await expect(summary(page)).toBeVisible()
      await shoot('audit-director', false)
      await shoot('audit-director-full')

      await page.goto('/admin/audit?department=haem-chem&action=QC_RUN_REJECT_RULES_ADDED')
      await expect(
        summary(page).or(page.getByRole('heading', { name: /No audit records/ })),
      ).toBeVisible()
      await shoot('audit-director-filtered', false)

      await page.goto('/admin/audit?from=2001-01-01&to=2001-01-01')
      await expect(
        page.getByRole('heading', {
          name: 'No audit records match these filters.',
        }),
      ).toBeVisible()
      await shoot('audit-director-empty', false)

      const filters = page.getByRole('form', { name: 'Audit log filters' })
      await filters.getByLabel('From').fill('2026-11-16')
      await filters.getByLabel('To', { exact: true }).fill('2026-11-01')
      await filters.getByRole('button', { name: 'Apply filters' }).click()
      await expect(page.getByRole('region', { name: 'There is a problem' })).toBeFocused()
      await shoot('audit-director-invalid-days', false)

      // The error state: the API refuses for a moment (route interception only), whatever the
      // number of records: the first page is asked for again with the refusal in place.
      await page.goto('/admin/audit')
      await expect(summary(page)).toBeVisible()
      await page.route('**/api/v1/audit-events**', (route) => {
        const refused = refuseOffsetPage(route)
        if (refused) return refused
        return route.fulfill({
          status: 500,
          contentType: 'application/problem+json',
          body: JSON.stringify({ status: 500, title: 'Internal Server Error' }),
        })
      })
      await page.reload()
      await expect(page.getByRole('alert').filter({ hasText: 'could not be loaded' })).toBeVisible()
      await shoot('audit-director-error', false)
      await page.unroute('**/api/v1/audit-events**')
      await context.close()

      const head = await browser.newContext({ viewport })
      const headPage = await head.newPage()
      await signIn(headPage, 'haemchem.head', / dashboard$/)
      await headPage.goto('/admin/audit')
      await expect(
        headPage.getByRole('heading', { level: 1, name: 'Page not found' }),
      ).toBeVisible()
      await headPage.evaluate(() => document.fonts.ready)
      await headPage.screenshot({
        path: path.join(SCREENSHOTS, `audit-haemchem-head-not-found-${size}.png`),
      })
      await head.close()
    })
  }
})
