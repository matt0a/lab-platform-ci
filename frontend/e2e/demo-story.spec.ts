import { readFile } from 'node:fs/promises'

import {
  type Browser,
  type BrowserContext,
  type Download,
  type Locator,
  type Page,
  type Response,
} from '@playwright/test'
import { expectDemoFacility } from './support/d88.ts'
import { expect, test } from './support/test.ts'

import {
  apiAntibiogram,
  apiAntibioticNames,
  expectAntibiogram,
  expectNamesOnlyInSlots,
  mostlyTooFew,
  type Antibiogram,
} from './support/antibiogram.ts'
import { findBannedRenderedStyles } from './support/bannedStyles.ts'
import { allCursorPages, type CursorPage } from './support/cursorPages.ts'
import { findIdentifiers, findInvisible, WORD_JOINER } from './support/identifiers.ts'
import { mainNavigation } from './support/navigation.ts'
import {
  describePdf,
  PDF_MAX_BYTES,
  PDF_MIN_BYTES,
  pdfPageTexts,
  pdfScanTexts,
  summaryDate,
  pdfTableCell,
} from './support/pdf.ts'
import { excelDay, readWorkbook, type CellValue } from './support/spreadsheets.ts'

/*
 * The live demo's story, end to end (plan S3.7, "The demo story, in order"; D88, D109, D111).
 * One test, one step per story step, tagged @story: it runs alone on a freshly seeded throwaway
 * stack, never in the shared suite, as it asserts an untouched seed (e2e/README.md, CI's story
 * phase). Every login of the story is signed in first, each in its own context at 1366×768 (as
 * the presenter's browsers are signed in before the audience arrives; signing in writes
 * nothing), and every entry is made through the screen. Reads go through `page.request.get(...)` only.
 *
 *  1. Opening: the synthetic-data banner; nothing from the story yet (no notification, no
 *     acknowledgement, no corrective action, no export by a login).
 *  2. haemchem.entry registers a sample with a new made-up patient code and enters a glucose
 *     result: a value outside the plausible range is refused in the browser, then a high value is
 *     saved with its flag.
 *  3. haemchem.entry enters a glucose QC run whose level 1 breaks 1-3s on the current lot (the
 *     lot's target mean plus 3.5 target SD at the test's display decimals, worked out from the API).
 *  4. Its Levey-Jennings chart shows the reading with the rule name.
 *  5. haemchem.head: the header count and /alerts show the run's alerts; the corrective action is
 *     recorded from the QC runs list; then the alerts are acknowledged.
 *  6. haemchem.head's dashboard: the period with "today so far", the tests completed up by one,
 *     the turnaround figure.
 *  7. serology.entry registers a sample and enters a positive Dengue IgM ELISA result.
 *  8. serology.head's dashboard, open since sign-in, refreshed by clicking its own "Dashboard"
 *     link (no reload): dengue IgM count up by one, positivity by week, 30 → 90 days →
 *     this quarter, the comparison with the previous period, the HIV Ag/Ab ELISA bar in
 *     "Positivity by test" (made up, D117); the HIV ELISA runs and one kit limit chart, the second
 *     planted invalid run still open.
 *  9. serology.head exports the 90-day view: the Excel file (its Summary sheet against the
 *     dashboard) and the PDF summary, both opened.
 * 10. micro.entry registers a blood sample at Demo Hospital B (DEMO-B, made up; asserted with
 *     `expectDemoFacility` before the save, D88) and saves a culture with a CRE-positive
 *     Klebsiella pneumoniae.
 * 11. micro.head: the CRE alert, then /d/micro on all facilities and on DEMO-B in the page's
 *     order (cultures, positivity and contamination, priority resistance by month and facility),
 *     the antibiogram last: all facilities over 180 days, then DEMO-B, against `amr.antibiogram`.
 * 12. director: the hub, open since sign-in, refreshed by its "Director hub" link; both results
 *     panels side by side and the Microbiology panel below,
 *     the header count holding the QC and CRE alerts, a drill-in keeping the range.
 * 13. Closing: every story entry listed exactly once, and the audit log holds exactly the story's
 *     own actions by a login.
 *
 * Story rows are told from seeded rows by the ids of what the spec created (from the create
 * responses), never by `is_synthetic`. The case comes from E2E_SEED_ANCHOR: today in Guyana (or
 * unset) is the normal case, yesterday the early case (S3.7 "Data on the day"); anything else is
 * refused. In the early case the spec also checks that the newest seeded results and QC runs are
 * yesterday's and that today holds only the story's entries.
 *
 * Never run against the demo or rehearsal database: it writes (plan S3.7, check 6). It never
 * needs E2E_ALLOW_REAL_FACILITY_WRITES: its only culture is at a made-up facility. The figures the
 * presenter will see are printed as `[demo-figures]` lines (counts and shares only, never an
 * identifier).
 *
 * Optional additions for Matthias (D116), not built: S, I and R letters on the step-10 culture
 * would go in `saveCreCulture` before its save, after `expectDemoFacility` (already called there);
 * the Microbiology PDF in step 11 would follow the antibiogram with the dialog's PDF summary,
 * checked with `microPdfProblems` from `support/pdf.ts`.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the demo story in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start a freshly seeded backend to run the demo story.')

/** A Guyana calendar day, `yyyy-MM-dd`. */
const guyanaDay = (at: string | number) =>
  new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Guyana' }).format(new Date(at))

/** `yyyy-MM-dd` plus whole days. */
function addDays(day: string, days: number): string {
  const at = new Date(`${day}T12:00:00Z`)
  at.setUTCDate(at.getUTCDate() + days)
  return at.toISOString().slice(0, 10)
}

const GUYANA_TODAY = guyanaDay(Date.now())
const GUYANA_YESTERDAY = addDays(GUYANA_TODAY, -1)
/** The seed's last day: today (normal case) or yesterday (early case), S3.7 "Data on the day". */
const ANCHOR = process.env.E2E_SEED_ANCHOR || GUYANA_TODAY
if (ANCHOR !== GUYANA_TODAY && ANCHOR !== GUYANA_YESTERDAY) {
  throw new Error(
    `demo-story.spec.ts needs a stack seeded up to today (${GUYANA_TODAY}, the normal case) or yesterday (${GUYANA_YESTERDAY}, the early case) in Guyana; E2E_SEED_ANCHOR is ${ANCHOR}.`,
  )
}
const EARLY = ANCHOR === GUYANA_YESTERDAY

/** The demo laptop's screen. */
const VIEWPORT = { width: 1366, height: 768 }
/** Statistics and QC results may still be prepared just after a start (503). */
const FIGURES_TIMEOUT = 60_000
/** One refresh of the header count (every 60 s), with room for the alert to be raised. */
const ONE_REFRESH = 75_000
/** A live entry reaches the figures through the event projection: seconds, rarely more. */
const PROJECTION_TIMEOUT = 60_000
const EXPORT_TIMEOUT = 60_000
const REJECT_RULES = new Set(['1-3s', '2-2s', 'R-4s', '4-1s', '10x'])
/** The step-10 culture's made-up facility (D66, D88). */
const DEMO_FACILITY = 'DEMO-B'
const CORRECTIVE_ACTION =
  'Recalibrated the analyser and re-ran both levels; within limits (synthetic).'
const COUNTS_INCLUDE_TODAY = 'Counts include today, which is not over yet, so they may still go up.'

const count = (value: number) => new Intl.NumberFormat('en-GB').format(value)
const oneDecimal = (value: number) =>
  new Intl.NumberFormat('en-GB', { minimumFractionDigits: 1, maximumFractionDigits: 1 }).format(
    value,
  )
/** A share as the page writes it: 1 decimal, "31.4%". */
const percent = (share: number) => `${oneDecimal(Number((share * 100).toPrecision(15)))}%`
/** Formatted dates and the facility names carry no-break spaces; read as plain ones. */
const NO_BREAK_SPACE = String.fromCharCode(0xa0)
const escapeRegExp = (text: string) => text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
/** The page keeps "(made-up)" whole with a word joiner (U+2060); read without it. */
const withoutJoiner = (text: string) =>
  text.split(WORD_JOINER).join('').split(NO_BREAK_SPACE).join(' ')
/** A name on the page as a pattern, the word joiner after a hyphen allowed (amr-stories.spec.ts). */
const named = (text: string) =>
  new RegExp(`^${escapeRegExp(text).replace(/(\p{L})-(?=\p{L})/gu, `$1-${WORD_JOINER}?`)}$`, 'u')

/** The presenter's figures, printed for the demo script: counts and shares, never an identifier. */
function figure(step: string, text: string) {
  console.log(`[demo-figures] ${step}: ${text}`)
  test.info().annotations.push({ type: 'demo-figure', description: `${step}: ${text}` })
}

/* ---------------------------------------------------------------------------------------------
 * Sessions, the console and API reads.
 */

interface Session {
  login: string
  context: BrowserContext
  page: Page
  problems: string[]
}

/**
 * Console errors and warnings. Just after a start the statistics and QC results may answer 503
 * "being prepared" and the page asks again by itself; the browser logs each such answer, which
 * is expected. Anything else counts.
 */
function watchConsole(page: Page) {
  const problems: string[] = []
  page.on('console', (message) => {
    if (message.type() !== 'error' && message.type() !== 'warning') return
    const source = message.location().url
    const preparing =
      /status of 503/.test(message.text()) &&
      /\/api\/v1\/(?:departments\/[^/]+\/dashboard|metrics\/|qc\/|hub)/.test(source)
    if (!preparing) problems.push(`${message.text()} (${source})`)
  })
  page.on('pageerror', (error) => problems.push(error.message))
  return problems
}

/** The banner on every page (S1.12): all data on screen is synthetic. */
async function expectSyntheticBanner(page: Page) {
  await expect(page.getByRole('note', { name: 'Environment' })).toHaveText(
    'Synthetic data, not for clinical use.',
  )
}

async function expectNoBannedStyles(page: Page) {
  await page.evaluate(() => document.fonts.ready)
  expect(await findBannedRenderedStyles(page)).toEqual([])
}

/** A new browser context at the demo laptop's size, signed in as `login` (in the test body). */
async function signedIn(browser: Browser, login: string): Promise<Session> {
  const context = await browser.newContext({ viewport: VIEWPORT })
  const page = await context.newPage()
  const problems = watchConsole(page)
  await page.goto('/login')
  await expectSyntheticBanner(page)
  await page.getByLabel('Username').fill(login)
  await page.getByLabel('Password').fill(PASSWORD)
  await page.getByRole('button', { name: 'Sign in' }).click()
  // Generous: the backend and the preview server may still be cold.
  await expect(page.getByRole('banner').getByRole('button', { name: 'Sign out' })).toBeVisible({
    timeout: 30_000,
  })
  return { login, context, page, problems }
}

/** The signed-in tab's bearer token, for the direct API reads. */
async function bearer(page: Page) {
  const token = await page.evaluate(
    () =>
      (JSON.parse(window.sessionStorage.getItem('nphrl.session')!) as { accessToken: string })
        .accessToken,
  )
  return { Authorization: `Bearer ${token}` }
}

/**
 * A read through the API as the page's user; the address is rooted and names no identifier. A
 * failure is named by `label`, the address unless the caller gives one without a cursor.
 */
async function apiGet<T>(page: Page, address: string, label = address): Promise<T> {
  const response = await page.request.get(address, { headers: await bearer(page) })
  expect(response.status(), label).toBe(200)
  return (await response.json()) as T
}

/* ---------------------------------------------------------------------------------------------
 * API shapes (the fields read here).
 */

interface Rate {
  numerator: number
  denominator: number
  rate: number | null
  lower: number | null
  upper: number | null
  lowConfidence?: boolean
}

interface MetricValue {
  count: number | null
  rate: Rate | null
  duration: { minutes: number | null } | null
}

interface Metric {
  range: { firstDay: string; lastDay: string }
  value: MetricValue
  previous: MetricValue | null
  series: { key: string; label: string | null; value: MetricValue }[] | null
}

interface Phenotype {
  phenotype: string
  resistant: number
  screened: number
  notScreened: number
  tooFewIsolates: boolean
  share: number | null
  lower?: number | null
  upper?: number | null
}

interface AmrValue {
  count: number | null
  rate: Rate | null
  phenotypes: Phenotype[] | null
  /** amr.cultures: received cultures by category (REJECTED: not cultured). */
  categories?: { category: string; count: number }[] | null
}

interface Dashboard {
  range: { firstDay: string; lastDay: string }
  previousRange: { firstDay: string; lastDay: string } | null
  kpis: {
    metric: string
    label: string
    test: string | null
    specimen: string | null
    result: Metric | null
    amr: { facility: string | null; value: AmrValue } | null
  }[]
  charts: { title: string; result: Metric | null }[]
}

interface AmrSeries {
  facility: string | null
  range: { firstDay: string; lastDay: string }
  value: AmrValue
  series: {
    key: string
    label: string | null
    firstDay: string | null
    lastDay: string | null
    value: AmrValue
  }[]
}

interface Hub {
  range: { firstDay: string; lastDay: string }
  departments: {
    department: string
    departmentName: string
    kind: 'RESULTS' | 'AMR'
    volume: { value: { count: number | null }; previous: { count: number | null } | null } | null
    positivity: { label: string; result: Metric } | null
    turnaroundMedian: Metric | null
    qc: {
      available: boolean
      openRejectedRuns: number | null
      runs: { runs: number; warning: number; rejected: number; reviewOpen: number } | null
    }
    amrKpis: { metric: string; specimen: string | null; amr: { value: AmrValue } | null }[] | null
  }[]
}

interface QcLot {
  id: string
  test: string
  controlType: string
  level: number | null
  lotNo: string
  targetMean: number | null
  targetSd: number | null
  displayDecimals: number | null
  validFrom: string
  validTo: string | null
}

interface QcRun {
  id: string
  test: string
  runAt: string
  status: string
  reviewState: string
  readings: {
    lotId: string
    controlType: string
    level: number | null
    zScore: number | null
    violations: string[]
  }[]
}

interface Sample {
  id: string
  accessionNo: string
  patientCode: string
  facility: { code: string; name: string } | null
}

interface Result {
  id: string
  accessionNo: string
  test: string
  flags: string[]
  interpretation: string | null
  receivedAt: string
  attributes: { isolates?: unknown[] }
}

interface Notification {
  id: string
  state: 'OPEN' | 'ACKNOWLEDGED'
  subject: { type: string; runId: string | null; resultId: string | null }
}

/**
 * An audit row as this story reads it. Here `actor !== null` means "a user acted": true for the story, whose seed has
 * no sealed department, so no row is `WITHHELD` (main-application plan M3.7a; the API's `actorKind` tells the three
 * kinds apart elsewhere).
 */
interface AuditRow {
  actor: string | null
  action: string
}

/**
 * Every page of a list endpoint (`items`, `nextCursor`), at most `limit` pages: the first page at
 * `address` (rooted, with its query), then each `nextCursor` sent back as `cursor` with the same
 * query (M1.17, `support/cursorPages.ts`). A failed read is named by `address`, never by a cursor.
 */
function allPages<T>(page: Page, address: string, limit = 40): Promise<T[]> {
  const pageAt = (cursor: string | undefined) =>
    cursor === undefined ? address : `${address}&cursor=${encodeURIComponent(cursor)}`
  return allCursorPages((cursor) => apiGet<CursorPage<T>>(page, pageAt(cursor), address), limit)
}

/** The audit log's rows of one action (the Director reads every department, D55). */
const auditRows = (director: Page, action: string) =>
  allPages<AuditRow>(director, `/api/v1/audit-events?action=${action}`)

/** A user's own notifications, open and acknowledged. */
const notifications = (page: Page) =>
  allPages<Notification>(page, '/api/v1/notifications?state=all')

const openNotifications = async (page: Page) =>
  (await apiGet<{ open: number }>(page, '/api/v1/notifications/summary')).open

/** The department's results whose sample was received on a Guyana day (the API's filter). */
function resultsReceivedOn(page: Page, department: string, day: string) {
  const query = new URLSearchParams({
    department,
    from: `${day}T00:00:00-04:00`,
    to: `${addDays(day, 1)}T00:00:00-04:00`,
    size: '200',
  })
  return allPages<Result>(page, `/api/v1/results?${query}`)
}

/** The department's newest result by received time. */
async function newestResult(page: Page, department: string): Promise<Result | undefined> {
  const query = new URLSearchParams({ department, size: '1', sort: 'receivedAt,desc' })
  return (await apiGet<{ items: Result[] }>(page, `/api/v1/results?${query}`)).items[0]
}

/** The department's QC runs, newest first (one page of 200: the newest days are what is read). */
async function newestQcRuns(page: Page, department: string, test?: string): Promise<QcRun[]> {
  const query = new URLSearchParams({ department, size: '200' })
  if (test) query.set('test', test)
  return (await apiGet<{ items: QcRun[] }>(page, `/api/v1/qc/runs?${query}`)).items
}

/** A department dashboard as the API answers it (a preset or a custom range, maybe a facility). */
function apiDashboard(page: Page, code: string, query: Record<string, string>) {
  return apiGet<Dashboard>(
    page,
    `/api/v1/departments/${code}/dashboard?${new URLSearchParams(query)}`,
  )
}

/** The KPI with this label (and test); fails on none. */
function kpiOf(dashboard: Dashboard, label: string) {
  const kpi = dashboard.kpis.find((entry) => entry.label === label)
  expect(kpi, `the "${label}" KPI`).toBeDefined()
  return kpi!
}

const countOf = (dashboard: Dashboard, label: string) => {
  const value = kpiOf(dashboard, label).result?.value.count
  expect(value, `the "${label}" count`).not.toBeNull()
  return value!
}

/** An AMR KPI by metric and specimen (null: every specimen). */
function amrKpi(dashboard: Dashboard, metric: string, specimen: string | null = null) {
  const found = dashboard.kpis.filter(
    (entry) => entry.metric === metric && (entry.specimen ?? null) === specimen,
  )
  expect(found, `${metric} ${specimen ?? 'all specimens'}`).toHaveLength(1)
  return found[0]!.amr!.value
}

/** CRE among Enterobacterales in a Microbiology dashboard answer: resistant and screened. */
function creCounts(dashboard: Dashboard) {
  const cre = amrKpi(dashboard, 'amr.priority_resistance').phenotypes!.find(
    (entry) => entry.phenotype === 'CRE',
  )!
  return { resistant: cre.resistant, screened: cre.screened }
}

/** A Microbiology metric over a window, as the API answers it. */
function amrMetric(
  page: Page,
  name: string,
  range: { firstDay: string; lastDay: string },
  groupBy: string,
  facility?: string,
) {
  const query = new URLSearchParams({
    department: 'micro',
    from: range.firstDay,
    to: range.lastDay,
    groupBy,
  })
  if (facility) query.set('facility', facility)
  return apiGet<AmrSeries>(page, `/api/v1/metrics/${name}?${query}`)
}

/* ---------------------------------------------------------------------------------------------
 * Screens.
 */

const tile = (page: Page | Locator, label: string) =>
  page.getByRole('group', { name: label, exact: true })

/**
 * A tile's headline, exactly as shown: the value with its unit ("2,069", "3.6 hours", "9.8%"),
 * or the sentence in its place ("Too few isolates"). The second element of a KPI card (`Kpi`,
 * `AmrKpi`), or the first line of a phenotype tile's body; never the supporting lines.
 */
const headline = (box: Locator) =>
  box.locator(':scope > p:nth-child(2), :scope > [data-slot="phenotype-body"] > p:first-child')

/** The tile's headline reads exactly `text` (whitespace normalised). */
async function expectHeadline(box: Locator, text: string, timeout?: number) {
  await expect(headline(box)).toHaveCount(1)
  await expect(headline(box)).toHaveText(text, timeout ? { timeout } : {})
}

/** A turnaround headline as the page writes it, from minutes: "3.6 hours". */
const hoursText = (minutes: number) => `${oneDecimal(minutes / 60)} hours`

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']

/**
 * The previous period as a tile names it after "vs": "29 Sep – 28 Oct", each day with its year
 * where the app adds one. A pattern for the end of the change line.
 */
function previousPeriod(previous: { firstDay: string; lastDay: string }): string {
  const day = (date: string) =>
    `${Number(date.slice(8, 10))}\\s${MONTHS[Number(date.slice(5, 7)) - 1]}(\\s${date.slice(0, 4)})?`
  return `vs ${day(previous.firstDay)}\\s–\\s${day(previous.lastDay)}$`
}

/**
 * The change line of one of the two tiles the story points at, from the API's figures, whatever
 * the seed gives on the day (Kpi.tsx, kpiText.ts `describeChange`): a rate is compared only when
 * both periods rest on at least 30 results, else "Too few results to compare."; a count whose
 * previous figure is under 30 changes "from" it; a change that rounds to 0.0 is "no change";
 * otherwise the direction and size. Always followed by the previous period's dates. The unit
 * tests hold the wording's hand-checked cases and the 29/30 boundary
 * (`src/components/charts/Kpi.test.tsx`, its `describeChange` cases; `kpiTile.test.tsx`).
 */
function changeText(
  kind: 'rate' | 'count',
  current: { value: number; n: number },
  previous: { value: number; n: number },
  period: { firstDay: string; lastDay: string },
): RegExp {
  const vs = previousPeriod(period)
  if (kind === 'rate' && Math.min(current.n, previous.n) < 30) {
    return /^Too few results to compare\.$/
  }
  if (kind === 'count' && previous.value < 30) {
    if (current.value === previous.value) return new RegExp(`^no change ${vs}`)
    return new RegExp(
      `^${current.value > previous.value ? 'up' : 'down'} from ${escapeRegExp(count(previous.value))} ${vs}`,
    )
  }
  const change =
    kind === 'rate'
      ? (current.value - previous.value) * 100
      : ((current.value - previous.value) / previous.value) * 100
  const size = oneDecimal(Math.abs(change))
  if (size === '0.0') return new RegExp(`^no change ${vs}`)
  const unit = kind === 'rate' ? ' pts' : '%'
  return new RegExp(`^${change > 0 ? 'up' : 'down'} ${escapeRegExp(size + unit)} ${vs}`)
}

/** The tile's change line: the one comparing with the previous period, or saying it cannot. */
const changeLine = (box: Locator) =>
  box.locator(':scope > p').filter({ hasText: /( vs |^Too few results to compare\.$)/ })

/**
 * A count tile's headline (Kpi.tsx): the count, or "No tests" for a count of 0 with nothing
 * before it to compare (a period that holds no test yet, as on a quarter's first morning).
 */
const countHeadline = (value: number, previous: number | null | undefined) =>
  value === 0 && !previous ? 'No tests' : count(value)

/** A count KPI's headline from a dashboard answer: its count and previous count (countHeadline). */
const countKpiHeadline = (dashboard: Dashboard, label: string) =>
  countHeadline(countOf(dashboard, label), kpiOf(dashboard, label).result!.previous?.count)

/** A turnaround headline (Kpi.tsx, dashboardView.ts): hours, or "No results released". */
const turnaroundHeadline = (minutes: number | null | undefined) =>
  minutes == null ? 'No results released' : hoursText(minutes)

const dashboardUpdated = (page: Page) => page.locator('[data-slot="dashboard-updated"]')
const saveStatus = (page: Page) => page.locator('[data-slot="save-status"] [role="status"]')
const runsTable = (page: Page) => page.getByRole('table', { name: /^QC runs in / })
const runsSummary = (page: Page) => page.locator('[data-slot="qc-summary"]')
const alertsLink = (page: Page) => page.getByRole('banner').getByRole('link', { name: /^Alerts/ })
const alertsTable = (page: Page) =>
  page.getByRole('table', {
    name: /^(Your open alerts|All your alerts, open and acknowledged), newest first\.$/,
  })
const exportDialog = (page: Page) => page.getByRole('dialog', { name: 'Export results' })

/** The dashboard's figures are in (after any "being prepared" wait). */
async function figuresShown(page: Page) {
  await expect(dashboardUpdated(page)).toHaveText(/^Figures for /, { timeout: FIGURES_TIMEOUT })
}

/** The QC runs list has loaded. */
async function runsShown(page: Page) {
  await expect(runsSummary(page)).toHaveText(/^Showing /, { timeout: FIGURES_TIMEOUT })
  await expect(runsSummary(page)).not.toContainText('Updating')
}

/** The page-ready marker on the main content (S2.11): every figure of the view is in. */
async function pageReady(page: Page) {
  await expect(page.locator('#main-content')).toHaveAttribute('data-ready', 'true', {
    timeout: FIGURES_TIMEOUT,
  })
}

/**
 * The header's open count from the Alerts link's name ("Alerts, 2 open" → 2, "Alerts, none
 * open" → 0); its visible text must agree (alerts.spec.ts). Name and text are read in one go.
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

/** A row's cells as read, the formatted dates' no-break spaces made plain. */
async function rowCells(row: Locator): Promise<string[]> {
  return (await row.getByRole('cell').allTextContents()).map((text) =>
    text.replaceAll(NO_BREAK_SPACE, ' ').trim(),
  )
}

/** Received now (the form's default, Guyana time); one minute back keeps it out of the future. */
async function receivedOneMinuteAgo(page: Page) {
  const time = page.getByRole('textbox', { name: 'Time received (24-hour, Guyana time)' })
  const [hours, minutes] = (await time.inputValue()).split(':').map(Number)
  const total = Math.max(0, hours! * 60 + minutes! - 1)
  await time.fill(
    `${String(Math.floor(total / 60)).padStart(2, '0')}:${String(total % 60).padStart(2, '0')}`,
  )
}

/** Open the sample form from the navigation, ready to fill. */
async function openSampleForm(page: Page, department: string) {
  await mainNavigation(page).getByRole('link', { name: 'Register sample' }).click()
  await expect(page).toHaveURL(new RegExp(`/d/${department}/samples/new$`))
  await expect(page.getByRole('heading', { level: 1, name: 'Register sample' })).toBeVisible()
  await expect(page.getByRole('textbox', { name: 'Patient code' })).toBeEnabled()
  await expectSyntheticBanner(page)
}

/** Press Register sample; the server's answer (201), and the notice naming its accession number. */
async function registerSample(page: Page): Promise<Sample> {
  const response = page.waitForResponse(
    (r) => r.request().method() === 'POST' && new URL(r.url()).pathname === '/api/v1/samples',
  )
  await page.getByRole('button', { name: 'Register sample' }).click()
  const answer = await response
  expect(answer.status()).toBe(201)
  const sample = (await answer.json()) as Sample
  await expect(page.getByText(`Sample registered: ${sample.accessionNo}`)).toBeVisible()
  await expect(saveStatus(page)).toContainText('Saved at')
  return sample
}

/** From the registered-sample notice to the result form for that sample and test. */
async function enterResultFor(page: Page, sample: Sample, test: string) {
  await page.getByRole('link', { name: `Enter a result for ${sample.accessionNo}` }).click()
  await expect(page.getByRole('heading', { level: 1, name: 'Enter result' })).toBeVisible()
  await page.getByRole('combobox', { name: 'Test' }).selectOption(test)
  await expect(page.getByRole('group', { name: 'Sample found' })).toContainText(sample.accessionNo)
  // The accession number never reaches the address.
  expect(page.url()).not.toContain(sample.accessionNo)
}

const isResultSave = (response: Response) =>
  response.request().method() === 'POST' && new URL(response.url()).pathname === '/api/v1/results'

/** Open a chart's data table, read its rows (header row first), and close it again. */
async function chartTable(page: Page, title: string): Promise<string[][]> {
  await page.getByRole('button', { name: named(`Show data table: ${title}`) }).click()
  const region = page.getByRole('region', { name: named(`Data table: ${title}`) })
  await expect(region).toBeVisible()
  const rows: string[][] = []
  for (const row of await region.getByRole('row').all()) {
    rows.push(
      (await row.locator('th, td').allInnerTexts()).map((text) => withoutJoiner(text).trim()),
    )
  }
  await page.getByRole('button', { name: named(`Hide data table: ${title}`) }).click()
  return rows
}

/** True when a month point covers its whole calendar month. */
function wholeMonth(firstDay: string, lastDay: string) {
  const [year, month] = firstDay.split('-').map(Number)
  const last = new Date(Date.UTC(year!, month!, 0)).getUTCDate()
  return firstDay.endsWith('-01') && Number(lastDay.slice(8)) === last
}

/** A share in a resistance chart's table: the API's, or "Too few isolates" where it gives none. */
const shareCell = (entry: Phenotype | undefined) =>
  entry && !entry.tooFewIsolates && entry.share != null ? percent(entry.share) : 'Too few isolates'

/** A resistance chart's data table equals the API's series for the phenotype, row by row. */
async function expectResistanceTable(page: Page, title: string, api: AmrSeries, phenotype: string) {
  const rows = await chartTable(page, title)
  expect(rows, title).toHaveLength(api.series.length + 1)
  api.series.forEach((point, index) => {
    const row = rows[index + 1]!
    const entry = point.value.phenotypes?.find((candidate) => candidate.phenotype === phenotype)
    expect(row.slice(1, 5), `${title}, row ${index + 1}`).toEqual([
      count(entry?.screened ?? 0),
      count(entry?.resistant ?? 0),
      count(entry?.notScreened ?? 0),
      shareCell(entry),
    ])
    if (point.firstDay && point.lastDay) {
      expect(row[0]!.endsWith('(part month)'), `${title}, row ${index + 1}`).toBe(
        !wholeMonth(point.firstDay, point.lastDay),
      )
    } else {
      expect(row[0], `${title}, row ${index + 1}`).toBe(point.label)
    }
  })
}

const PHENOTYPE_TILES: Record<string, string> = {
  ESBL: 'ESBL among Enterobacterales',
  CRE: 'CRE among Enterobacterales',
  MRSA: 'MRSA among Staphylococcus aureus',
}

/** "95% confidence interval 27.0% to 35.9%." (kpiText.ts intervalText). */
const intervalLine = (lower: number, upper: number) =>
  `95% confidence interval ${percent(lower)} to ${percent(upper)}.`

/** "Choose another time range." (or "… or facility." with a facility chosen): amrView.ts emptyHint. */
const emptyHint = (facilityChosen: boolean) =>
  facilityChosen ? 'Choose another time range or facility.' : 'Choose another time range.'

/** "Low confidence: based on 18 blood cultures." under 30 (kpiText.ts lowConfidenceNote). */
function lowConfidence(n: number, noun: string): string | null {
  if (n <= 0 || n >= 30) return null
  return `Low confidence: based on ${count(n)} ${n === 1 ? noun.slice(0, -1) : noun}.`
}

/** Where a Microbiology tile stands: on the dashboard or the hub, for one facility or all. */
interface AmrScope {
  scope: Page | Locator
  /** A facility is chosen (the advice then says "or facility"). */
  facility: boolean
  /** The all-facilities contamination over the same window, for a facility's tile (S3b.9d). */
  reference?: Rate | null
}

/** Every paragraph of a box, its whitespace normalised. */
async function paragraphs(box: Locator): Promise<string[]> {
  return (await box.allTextContents()).map((text) => text.replace(/\s+/g, ' ').trim())
}

/**
 * The lines of a tile after its label, read once: the expected lines must be exactly these, an
 * interval line being allowed only where `interval` gives the expected text for it (whether a
 * tile shows its interval is configuration, `ci`; when it does, it must be the API's).
 */
async function expectTileLines(lines: Locator, expected: string[], interval: string | null) {
  const shown = await paragraphs(lines)
  const withInterval = shown.some((line) => line.startsWith('95% confidence interval '))
  if (withInterval) expect(interval, 'an interval the API gives').not.toBeNull()
  const wanted = withInterval
    ? [expected[0]!, expected[1]!, interval!, ...expected.slice(2)]
    : expected
  expect(shown).toEqual(wanted.filter((line) => line !== ''))
}

/**
 * A phenotype tile, every state of amrView.ts `amrKpiTiles` and AmrKpi.tsx: with a share, the
 * share, its count line, the interval where shown and the not-screened line; without one, "Too
 * few isolates", its count line ("No screened isolates." when none was screened), the
 * not-screened line and the advice; with nothing screened or unscreened, "No isolates" and the
 * advice only. Never a percentage without a share.
 */
async function expectPhenotypeTile(where: AmrScope, entry: Phenotype) {
  const box = tile(where.scope, PHENOTYPE_TILES[entry.phenotype]!)
  const lines = box.locator('[data-slot="phenotype-body"] > p')
  const none = entry.screened === 0 && entry.notScreened === 0
  const suppressed = entry.tooFewIsolates || entry.share == null
  const countLine =
    entry.screened === 0
      ? 'No screened isolates.'
      : `${entry.phenotype} in ${count(entry.resistant)} of ${count(entry.screened)} screened ${entry.screened === 1 ? 'isolate' : 'isolates'}.`
  const notScreened = `${count(entry.notScreened)} not screened.`
  if (suppressed) {
    await expect(box).not.toContainText('%')
    await expectTileLines(
      lines,
      none
        ? ['No isolates', emptyHint(where.facility)]
        : ['Too few isolates', countLine, notScreened, emptyHint(where.facility)],
      null,
    )
    return
  }
  await expectTileLines(
    lines,
    [percent(entry.share!), countLine, notScreened],
    entry.lower != null && entry.upper != null ? intervalLine(entry.lower, entry.upper) : null,
  )
}

/**
 * A Microbiology rate tile, every state of amrView.ts and AmrKpi.tsx: with performed cultures and
 * a rate, the share, the count line ("12 of 40 performed blood cultures grew an organism."), the
 * interval where shown, the low-confidence note under 30, and on a facility's contamination tile
 * the all-facilities line; with none, "No … performed" and the advice, and no percentage.
 */
async function expectRateTile(
  where: AmrScope,
  label: string,
  rate: Rate | null,
  noun: 'cultures' | 'blood cultures',
) {
  const box = tile(where.scope, label)
  await expect(box).toBeVisible()
  const lines = box.locator(':scope > p:not(:first-child)')
  const denominator = rate?.denominator ?? 0
  if (denominator === 0 || rate?.rate == null) {
    await expect(box).not.toContainText('%')
    await expectTileLines(lines, [`No ${noun} performed`, emptyHint(where.facility)], null)
    return
  }
  const contamination = label === 'Blood cultures possibly contaminated'
  const performed =
    denominator === 1 ? `performed ${noun.replace('cultures', 'culture')}` : `performed ${noun}`
  const reference = where.reference
  const referenceLine =
    contamination &&
    where.facility &&
    reference &&
    reference.denominator > 0 &&
    reference.rate != null
      ? `All facilities: ${percent(reference.rate)} (${count(reference.numerator)} of ${count(reference.denominator)} ${reference.denominator === 1 ? 'blood culture' : 'blood cultures'}).${reference.denominator < 30 ? ' Low confidence.' : ''}`
      : ''
  await expectTileLines(
    lines,
    [
      percent(rate.rate),
      `${count(rate.numerator)} of ${count(denominator)} ${performed} ${contamination ? 'recorded as possible contamination.' : 'grew an organism.'}`,
      lowConfidence(denominator, noun) ?? '',
      referenceLine,
    ],
    rate.lower != null && rate.upper != null ? intervalLine(rate.lower, rate.upper) : null,
  )
}

/**
 * The cultures tile (amrView.ts, AmrKpi.tsx): the received count, then exactly the performed
 * (received less the REJECTED category) and rejected counts; with none received, "No cultures
 * received" and the advice.
 */
async function expectCulturesTile(where: AmrScope, value: AmrValue) {
  const box = tile(where.scope, 'Cultures received')
  const lines = box.locator(':scope > p:not(:first-child)')
  const received = value.count ?? 0
  if (received === 0) {
    await expectTileLines(lines, ['No cultures received', emptyHint(where.facility)], null)
    return
  }
  const rejected = value.categories?.find((entry) => entry.category === 'REJECTED')?.count ?? 0
  await expectTileLines(
    lines,
    [count(received), `${count(received - rejected)} performed, ${count(rejected)} rejected.`],
    null,
  )
}

/** A chart table's empty cell (chartSpec.ts NO_VALUE). */
const NO_VALUE = '–'

/** The Microbiology page's h2 headings in order (S3b.15, amr.spec.ts PAGE_ORDER). */
const MICRO_PAGE_ORDER = (where: string) => [
  'Cultures',
  'Priority resistance',
  `Culture positivity by specimen, ${where}`,
  `Top organisms, ${where}`,
  'Organisms over time',
  'Priority resistance by month and facility',
  'Antibiogram',
]

/**
 * /d/micro for the window on screen, nationally or at the facility, checked against the API in
 * the page's order: the culture tiles, positivity and contamination, priority resistance (the
 * tiles, then ESBL, CRE and MRSA by month and by facility, each tab's tables).
 */
async function expectMicroDashboard(
  page: Page,
  dashboard: Dashboard,
  where: string,
  facility?: string,
  reference?: Rate | null,
) {
  const scope: AmrScope = { scope: page, facility: facility != null, reference }
  const headings = (
    await page.getByRole('main').getByRole('heading', { level: 2 }).allTextContents()
  )
    .map(withoutJoiner)
    .map((text) => text.trim())
  expect(headings).toEqual(MICRO_PAGE_ORDER(where))

  const cultures = amrKpi(dashboard, 'amr.cultures').count!
  await expectCulturesTile(scope, amrKpi(dashboard, 'amr.cultures'))
  const positive = amrKpi(dashboard, 'amr.positivity').rate
  await expectRateTile(scope, 'Cultures positive', positive, 'cultures')
  const blood = dashboard.kpis.find(
    (entry) => entry.metric === 'amr.positivity' && entry.specimen != null,
  )
  expect(blood, 'the blood-culture positivity KPI').toBeDefined()
  await expectRateTile(scope, 'Blood cultures positive', blood!.amr!.value.rate, 'blood cultures')
  await expectRateTile(
    scope,
    'Blood cultures possibly contaminated',
    amrKpi(dashboard, 'amr.contamination').rate,
    'blood cultures',
  )
  const phenotypes = amrKpi(dashboard, 'amr.priority_resistance').phenotypes!
  for (const entry of phenotypes) await expectPhenotypeTile(scope, entry)

  // Positivity by specimen: the chart's table is the API's own series.
  const positivity = await amrMetric(page, 'amr.positivity', dashboard.range, 'specimen', facility)
  const rows = await chartTable(page, `Culture positivity by specimen, ${where}`)
  // Label, performed, positive and the share of each specimen ("–" where none was performed).
  expect(rows.slice(1).map((row) => row.slice(0, 4))).toEqual(
    positivity.series.map((point) => {
      const rate = point.value.rate
      const some = (rate?.denominator ?? 0) > 0
      return [
        point.label,
        count(rate?.denominator ?? 0),
        some ? count(rate!.numerator) : NO_VALUE,
        some && rate!.rate != null ? percent(rate!.rate) : NO_VALUE,
      ]
    }),
  )

  // Priority resistance by month and by facility, tab by tab.
  const byMonth = await amrMetric(
    page,
    'amr.priority_resistance',
    dashboard.range,
    'month',
    facility,
  )
  const byFacility = await amrMetric(
    page,
    'amr.priority_resistance',
    dashboard.range,
    'facility',
    facility,
  )
  const tabs = page.getByRole('tablist', { name: 'Resistance shown' })
  for (const phenotype of ['ESBL', 'CRE', 'MRSA']) {
    const tab = tabs.getByRole('tab', { name: phenotype, exact: true })
    await tab.click()
    await expect(tab).toHaveAttribute('aria-selected', 'true')
    await expectResistanceTable(page, `${phenotype} by month, ${where}`, byMonth, phenotype)
    await expectResistanceTable(page, `${phenotype} by facility, ${where}`, byFacility, phenotype)
  }
  await tabs.getByRole('tab', { name: 'ESBL', exact: true }).click()
  return { cultures, phenotypes, positive, byFacility }
}

/** Choose a custom range through the picker (Custom, From, To, Apply range). */
async function chooseCustomRange(page: Page, from: string, to: string) {
  await page.getByRole('button', { name: 'Custom' }).click()
  const form = page.getByRole('form', { name: 'Custom time range' })
  await form.getByLabel('From', { exact: true }).fill(from)
  await form.getByLabel('To (inclusive)', { exact: true }).fill(to)
  await form.getByRole('button', { name: 'Apply range' }).click()
  await expect(page).toHaveURL(new RegExp(`[?&]from=${from}(&|$)`))
  await expect(page).toHaveURL(new RegExp(`[?&]to=${to}(&|$)`))
}

/** The antibiogram request the page sends for a window and facility (null: all facilities). */
function antibiogramAnswer(from: string, to: string, facility: string | null) {
  return (response: Response) => {
    const url = new URL(response.url())
    return (
      url.pathname === '/api/v1/metrics/amr.antibiogram' &&
      url.searchParams.get('from') === from &&
      url.searchParams.get('to') === to &&
      url.searchParams.get('facility') === facility &&
      response.status() === 200
    )
  }
}

/** Click the export dialog's button for a format; the download and its saved file. */
async function exportAs(page: Page, label: string, action: string) {
  const dialog = exportDialog(page)
  await dialog.getByRole('radio', { name: label }).check()
  const [download, response] = await Promise.all([
    page.waitForEvent('download', { timeout: EXPORT_TIMEOUT }),
    page.waitForResponse(
      (answer) => new URL(answer.url()).pathname.startsWith('/api/v1/exports/'),
      { timeout: EXPORT_TIMEOUT },
    ),
    dialog.getByRole('button', { name: action }).click(),
  ])
  await expect(dialog.locator('[data-slot="export-status"]')).toContainText('File downloaded')
  return {
    download,
    contentType: (response.headers()['content-type'] ?? '').split(';')[0]!.trim(),
    request: new URL(response.url()),
    file: await saved(download),
  }
}

async function saved(download: Download): Promise<Buffer> {
  expect(await download.failure()).toBeNull()
  return readFile(await download.path())
}

const asText = (value: CellValue) => (value === null ? '' : String(value))

/** A new made-up patient code in the `P-` form (the alphabet without 0, 1, I, L or O). */
function newPatientCode(): string {
  const alphabet = '23456789ABCDEFGHJKMNPQRSTUVWXYZ'
  let code = 'P-'
  for (let n = 0; n < 6; n += 1) code += alphabet[Math.floor(Math.random() * alphabet.length)]
  return code
}

/* ---------------------------------------------------------------------------------------------
 * The story.
 */

// Tagged @story: it runs alone on a fresh seed, never in the shared suite (README; CI's story phase).
test.describe('the demo story (S3.7)', { tag: '@story' }, () => {
  test(`the demo story, steps 1 to 13, ${EARLY ? 'early case' : 'normal case'}`, async ({
    browser,
  }) => {
    test.setTimeout(30 * 60_000)

    // What the story creates, by id (from the create responses), never by is_synthetic.
    const story = {
      samples: new Map<string, string>(), // sample id → accession number
      results: new Set<string>(),
      qcRuns: new Set<string>(),
      correctiveActions: new Set<string>(),
    }

    // Every login of the story is signed in before the audience arrives (S3.7 (d)).
    const haemEntry = await signedIn(browser, 'haemchem.entry')
    const haemHead = await signedIn(browser, 'haemchem.head')
    const serologyEntry = await signedIn(browser, 'serology.entry')
    const serologyHead = await signedIn(browser, 'serology.head')
    const microEntry = await signedIn(browser, 'micro.entry')
    const microHead = await signedIn(browser, 'micro.head')
    const director = await signedIn(browser, 'director')
    const sessions = [
      haemEntry,
      haemHead,
      serologyEntry,
      serologyHead,
      microEntry,
      microHead,
      director,
    ]
    const readers = [haemHead, serologyHead, microHead, director]

    // Figures before the story, to see each entry counted once.
    const before = {
      haemChem: 0,
      serologyAll: 0,
      dengueIgm: 0,
      microNational: 0,
      microDemo: 0,
      correctiveActions: 0,
      // The 30-day Dengue IgM positivity's counts, and the CRE counts nationally and at DEMO-B.
      denguePositive: 0,
      dengueCounted: 0,
      creNational: { resistant: 0, screened: 0 },
      creDemo: { resistant: 0, screened: 0 },
    }

    await test.step('1. opening: the banner, and nothing from the story yet', async () => {
      for (const session of sessions) await expectSyntheticBanner(session.page)
      // No notification and no acknowledgement for anyone who gets alerts.
      for (const reader of readers) {
        expect(await notifications(reader.page), `${reader.login}: notifications`).toEqual([])
        expect(await openNotifications(reader.page), `${reader.login}: open count`).toBe(0)
      }
      // The audit log: nothing done by a login yet. The seeded corrective actions are the
      // backfill's own (no actor); the story's will be the only one by a login.
      for (const action of [
        'SAMPLE_REGISTERED',
        'RESULT_RECORDED',
        'QC_CORRECTIVE_ACTION_RECORDED',
        'NOTIFICATION_ACKNOWLEDGED',
        'EXPORT_CREATED',
      ]) {
        const rows = await auditRows(director.page, action)
        expect(
          rows.filter((row) => row.actor !== null),
          `${action} by a login`,
        ).toEqual([])
        if (action === 'QC_CORRECTIVE_ACTION_RECORDED') before.correctiveActions = rows.length
        if (action === 'NOTIFICATION_ACKNOWLEDGED' || action === 'EXPORT_CREATED') {
          expect(rows, action).toEqual([])
        }
      }
      figure('1', `seeded corrective actions in the audit log: ${before.correctiveActions}`)

      if (EARLY) {
        // The early case: today holds no seeded result or QC run, and the newest are yesterday's.
        for (const department of ['haem-chem', 'serology', 'micro']) {
          expect(
            await resultsReceivedOn(director.page, department, GUYANA_TODAY),
            `${department}: results received today before the story`,
          ).toEqual([])
          const newest = await newestResult(director.page, department)
          expect(newest, `${department}: a seeded result`).toBeDefined()
          expect(guyanaDay(newest!.receivedAt), `${department}: the newest seeded result`).toBe(
            GUYANA_YESTERDAY,
          )
        }
        for (const department of ['haem-chem', 'serology']) {
          const runs = await newestQcRuns(director.page, department)
          expect(runs.length, `${department}: seeded QC runs`).toBeGreaterThan(0)
          expect(guyanaDay(runs[0]!.runAt), `${department}: the newest seeded QC run`).toBe(
            GUYANA_YESTERDAY,
          )
        }
      }

      before.haemChem = countOf(
        await apiDashboard(haemHead.page, 'haem-chem', { range: '30d' }),
        'Tests completed',
      )
      const serology30 = await apiDashboard(serologyHead.page, 'serology', { range: '30d' })
      before.serologyAll = countOf(serology30, 'Tests completed')
      before.dengueIgm = countOf(serology30, 'Dengue IgM tests')
      const dengue30 = kpiOf(serology30, 'Dengue IgM positivity').result!.value.rate!
      before.denguePositive = dengue30.numerator
      before.dengueCounted = dengue30.denominator
      const micro30 = await apiDashboard(microHead.page, 'micro', { range: '30d' })
      const microDemo30 = await apiDashboard(microHead.page, 'micro', {
        range: '30d',
        facility: DEMO_FACILITY,
      })
      before.microNational = amrKpi(micro30, 'amr.cultures').count!
      before.microDemo = amrKpi(microDemo30, 'amr.cultures').count!
      before.creNational = creCounts(micro30)
      before.creDemo = creCounts(microDemo30)
    })

    // ---- 2. Haem/Chem entry ----
    let haemSample: Sample | undefined
    await test.step('2. haemchem.entry: a sample with a new patient code; a glucose result refused out of range, then saved high', async () => {
      const page = haemEntry.page
      await openSampleForm(page, 'haem-chem')
      // A new made-up patient code in the P- form (the crib sheet's).
      const patientCode = newPatientCode()
      await page.getByRole('textbox', { name: 'Patient code' }).fill(patientCode)
      await page.getByRole('radio', { name: 'Female', exact: true }).check()
      await page.getByRole('combobox', { name: 'Age band' }).selectOption('25-34')
      await page.getByRole('combobox', { name: 'Region' }).selectOption('4')
      await receivedOneMinuteAgo(page)
      haemSample = await registerSample(page)
      expect(haemSample.patientCode).toBe(patientCode)
      story.samples.set(haemSample.id, haemSample.accessionNo)
      await expectNoBannedStyles(page)

      await enterResultFor(page, haemSample, 'glucose')
      await expect(page.getByText('Reference range 3.9 to 6.1 mmol/L')).toBeVisible()
      const saves: string[] = []
      page.on('request', (request) => {
        if (request.method() === 'POST' && new URL(request.url()).pathname === '/api/v1/results') {
          saves.push(request.url())
        }
      })
      // A value outside the plausible range (0.5 to 60.0 mmol/L) is refused, nothing sent.
      const glucose = page.getByRole('textbox', { name: 'Glucose (mmol/L)' })
      await glucose.fill('75')
      await page.getByRole('button', { name: 'Save result' }).click()
      const problems = page.getByRole('region', { name: 'There is a problem' })
      await expect(problems).toBeFocused()
      await expect(problems.getByRole('link')).toHaveText([
        'Enter a glucose value between 0.5 and 60.0 mmol/L.',
      ])
      await expect(glucose).toHaveAttribute('aria-invalid', 'true')
      await expect(saveStatus(page)).toContainText('Not saved')
      expect(saves).toEqual([])
      await expectNoBannedStyles(page)

      // A high value is saved, with its flag.
      await glucose.fill('7.2')
      await expect(page.getByText('Above reference range')).toBeVisible()
      const response = page.waitForResponse(isResultSave)
      await page.getByRole('button', { name: 'Save result' }).click()
      const answer = await response
      expect(answer.status()).toBe(201)
      const result = (await answer.json()) as Result
      expect(result).toMatchObject({
        test: 'glucose',
        accessionNo: haemSample.accessionNo,
        flags: ['HIGH'],
      })
      // The value saved is the value typed.
      expect((result.attributes as { value?: unknown }).value).toBe(7.2)
      expect(saves).toHaveLength(1)
      story.results.add(result.id)
      await expect(
        page.getByText(`Result saved: Glucose for ${haemSample.accessionNo}`),
      ).toBeVisible()
      await expect(page.locator('[data-slot="badge"]', { hasText: 'High' })).toBeVisible()
      await expectSyntheticBanner(page)
      figure(
        '2',
        'glucose 75 refused (plausible range 0.5 to 60.0 mmol/L); 7.2 mmol/L saved, flagged High',
      )
    })

    // ---- 3. QC reading that breaks 1-3s ----
    let run: QcRun | undefined
    let rejectRules: string[] = []
    let level1Lot: QcLot | undefined
    await test.step('3. haemchem.entry: a glucose QC run whose level 1 breaks 1-3s on the current lot', async () => {
      const page = haemEntry.page
      // The lot's own targets, for this stack's anchor: mean plus 3.5 SD at the form's decimals
      // (the test's display decimals, as the crib sheet writes the value).
      const lots = await apiGet<QcLot[]>(page, '/api/v1/qc/lots?department=haem-chem&test=glucose')
      const tests = await apiGet<{ code: string; displayDecimals: number }[]>(
        page,
        '/api/v1/departments/haem-chem/tests',
      )
      const decimals = tests.find((entry) => entry.code === 'glucose')!.displayDecimals
      const now = Date.now()
      const current = (level: number) => {
        const found = lots.filter(
          (lot) =>
            lot.controlType === 'numeric' &&
            lot.level === level &&
            Date.parse(lot.validFrom) <= now &&
            (lot.validTo == null || Date.parse(lot.validTo) > now),
        )
        expect(found, `the current glucose level ${level} lot`).toHaveLength(1)
        return found[0]!
      }
      level1Lot = current(1)
      const level2Lot = current(2)
      const level1 = (level1Lot.targetMean! + 3.5 * level1Lot.targetSd!).toFixed(decimals)
      const z = (Number(level1) - level1Lot.targetMean!) / level1Lot.targetSd!
      expect(z, 'the typed value is still beyond 3 SD at the form’s decimals').toBeGreaterThan(3)
      // Level 2 at its target mean: z = 0, which breaks no rule and ends any run of one side.
      const level2 = level2Lot.targetMean!.toFixed(decimals)

      await mainNavigation(page).getByRole('link', { name: 'Quality control' }).click()
      await runsShown(page)
      await page.getByRole('link', { name: 'Enter QC run' }).click()
      await expect(page.getByRole('heading', { level: 1, name: 'Enter QC run' })).toBeVisible({
        timeout: FIGURES_TIMEOUT,
      })
      const testList = page.getByRole('combobox', { name: 'Test' })
      await expect(testList).toBeEnabled()
      await testList.selectOption('glucose')
      // The run is now: the form's own date and time, as the presenter leaves them.
      await expect(page.getByLabel(/^Date of the run/)).toHaveValue(GUYANA_TODAY)
      const field1 = page.getByRole('textbox', { name: 'Level 1 (mmol/L)' })
      await field1.fill(level1)
      await expect(field1).toHaveAccessibleDescription(
        new RegExp(
          `^Lot ${escapeRegExp(level1Lot.lotNo)}: target mean .*\\. This value is \\+\\d+\\.\\d{2} SD from the target mean, beyond 3 SD\\.$`,
        ),
      )
      await page.getByRole('textbox', { name: 'Level 2 (mmol/L)' }).fill(level2)
      const created = page.waitForResponse(
        (response) =>
          response.request().method() === 'POST' &&
          new URL(response.url()).pathname === '/api/v1/qc/runs',
      )
      await page.getByRole('button', { name: 'Save QC run' }).click()
      const answer = await created
      expect(answer.status()).toBe(201)
      run = (await answer.json()) as QcRun
      story.qcRuns.add(run.id)
      expect(run).toMatchObject({ test: 'glucose', status: 'REJECTED', reviewState: 'OPEN' })
      expect(guyanaDay(run.runAt)).toBe(GUYANA_TODAY)
      const reading1 = run.readings.find((reading) => reading.level === 1)!
      expect(reading1.violations).toContain('1-3s')
      rejectRules = [
        ...new Set(
          run.readings.flatMap((reading) =>
            reading.violations.filter((rule) => REJECT_RULES.has(rule)),
          ),
        ),
      ]

      // The verdict at once, on the entry page: rejected, review open, the rules on level 1.
      const outcome = page.getByRole('group', { name: 'Saved QC run' })
      await expect(outcome).toBeVisible({ timeout: 30_000 })
      await expect(outcome.getByText('Rejected', { exact: true })).toBeVisible()
      await expect(outcome.getByText('Open', { exact: true })).toBeVisible()
      const level1Line = outcome.getByRole('listitem').filter({ hasText: /^Level 1:/ })
      await expect(level1Line).toContainText('Rules broken: ')
      for (const rule of reading1.violations) await expect(level1Line).toContainText(rule)
      await expect(outcome.getByRole('listitem').filter({ hasText: /^Level 2:/ })).toContainText(
        'No rules broken.',
      )
      await expectSyntheticBanner(page)
      await expectNoBannedStyles(page)
      figure(
        '3',
        `glucose level 1 typed ${level1} mmol/L (lot target ${level1Lot.targetMean} ± ${level1Lot.targetSd}, z ${z.toFixed(2)}); level 2 ${level2}; rules on level 1: ${reading1.violations.join(', ')}; reject rules raising alerts: ${rejectRules.join(', ')}`,
      )
    })

    await test.step('4. the Levey-Jennings chart flags the reading with the rule name', async () => {
      const page = haemEntry.page
      await page.getByRole('link', { name: 'Show the glucose QC runs' }).click()
      await expect(page).toHaveURL('/d/haem-chem/qc?test=glucose')
      await runsShown(page)
      const row = runsTable(page).locator(`tr[data-run-id="${run!.id}"]`)
      await expect(row).toHaveCount(1)
      // The newest glucose run on the list: filed after every seeded run (the 11:30 rule).
      await expect(runsTable(page).locator('tr[data-slot="qc-run"]').first()).toHaveAttribute(
        'data-run-id',
        run!.id,
      )
      await expect(row.getByText('Rejected', { exact: true })).toBeVisible()
      await row.getByRole('link', { name: /^Level 1 chart: Glucose, run / }).click()
      await expect(page).toHaveURL(new RegExp(`/d/haem-chem/qc/${level1Lot!.id}(\\?|$)`))
      const chartFigure = page.getByRole('figure', {
        name: 'Glucose level 1 control readings',
        exact: true,
      })
      await expect(chartFigure.locator('[data-ready="true"]')).toBeVisible({
        timeout: FIGURES_TIMEOUT,
      })
      // The rule's label is drawn on the chart, and the newest reading's row names it.
      expect(
        await chartFigure.locator('[data-slot="chart-area"] svg text').allTextContents(),
      ).toContain('1-3s')
      const newest = page
        .getByRole('table', { name: /readings, .*newest first/ })
        .locator('[data-slot="lj-reading"]')
        .first()
      await expect(newest).toContainText('1-3s')
      await expect(newest.getByText('Rejected', { exact: true })).toBeVisible()
      await expect(newest.getByText('Open', { exact: true })).toBeVisible()
      await expectSyntheticBanner(page)
      await expectNoBannedStyles(page)
    })

    // ---- 5. Lab head: alert, corrective action, acknowledgement ----
    await test.step('5. haemchem.head: the alert in the header and on /alerts; the corrective action; the alert acknowledged', async () => {
      const page = haemHead.page
      // The page open since sign-in counts the new alerts by itself (one per reject rule).
      await expect.poll(() => openCount(page), { timeout: ONE_REFRESH }).toBe(rejectRules.length)
      expect(await openNotifications(page)).toBe(rejectRules.length)
      await alertsLink(page).click()
      await expect(page).toHaveURL('/alerts')
      await expect(page.getByRole('heading', { level: 1, name: 'Alerts' })).toBeVisible()
      const runRows = alertsTable(page).locator(`tr[data-run-id="${run!.id}"]`)
      await expect(runRows).toHaveCount(rejectRules.length, { timeout: FIGURES_TIMEOUT })
      const row = runRows.filter({ hasText: '1-3s' })
      // The level comes from the department's QC lots, read after the list (alerts.spec.ts).
      await expect(row.getByRole('cell').nth(1)).toHaveText('Glucose (level 1)')
      const cells = await rowCells(row)
      expect(cells.slice(0, 3)).toEqual(['Haematology/Chemistry', 'Glucose (level 1)', '1-3s'])
      expect(cells[3]).toMatch(/^\d{1,2} [A-Z][a-z]{2} \d{4}, \d{2}:\d{2}$/)
      await expect(row.getByText('Open', { exact: true })).toBeVisible()
      await expect(page.getByRole('region', { name: 'What the rules mean' })).toContainText(
        '1-3sOne reading more than 3 SD from the mean.',
      )
      await expectSyntheticBanner(page)
      await expectNoBannedStyles(page)

      // The corrective action, recorded on the run from the QC runs list.
      await mainNavigation(page).getByRole('link', { name: 'Quality control' }).click()
      await expect(page).toHaveURL(/\/d\/haem-chem\/qc(\?|$)/)
      await runsShown(page)
      const runRow = runsTable(page).locator(`tr[data-run-id="${run!.id}"]`)
      await expect(runRow).toHaveCount(1)
      await runRow
        .getByRole('button', { name: /^Record corrective action: glucose run of / })
        .click()
      const dialog = page.getByRole('dialog', { name: 'Record corrective action' })
      await expect(dialog).toBeVisible()
      await dialog
        .getByRole('textbox', { name: 'What was done (up to 1,000 characters)' })
        .fill(CORRECTIVE_ACTION)
      const recorded = page.waitForResponse(
        (response) =>
          response.request().method() === 'POST' &&
          new URL(response.url()).pathname === `/api/v1/qc/runs/${run!.id}/corrective-actions`,
      )
      await dialog.getByRole('button', { name: 'Record corrective action' }).click()
      const answer = await recorded
      expect(answer.status()).toBe(201)
      const action = (await answer.json()) as { id: string; runId: string; action: string }
      expect(action).toMatchObject({ runId: run!.id, action: CORRECTIVE_ACTION })
      story.correctiveActions.add(action.id)
      await expect(dialog).toHaveCount(0, { timeout: 30_000 })
      await expect(page.locator('[data-outcome="corrective-action"]')).toContainText(
        /^Corrective action recorded: glucose run of /,
      )
      await expect(runRow.getByText('Closed', { exact: true })).toBeVisible({
        timeout: FIGURES_TIMEOUT,
      })
      await expect(runRow.getByRole('button')).toHaveCount(0)
      const closed = await apiGet<QcRun>(page, `/api/v1/qc/runs/${run!.id}`)
      expect(closed.reviewState).toBe('CLOSED')

      // Then the alert is acknowledged (each of the run's alerts), and the count clears.
      await alertsLink(page).click()
      await expect(page).toHaveURL('/alerts')
      await expect(runRows).toHaveCount(rejectRules.length, { timeout: FIGURES_TIMEOUT })
      for (let left = rejectRules.length; left > 0; left -= 1) {
        await runRows
          .first()
          .getByRole('button', { name: /^Acknowledge: / })
          .click()
        await expect(page.locator('[data-slot="acknowledge-outcome"]')).toBeFocused({
          timeout: 15_000,
        })
        await expect(
          page.locator('[data-slot="acknowledge-outcome"]').getByText(/^Alert acknowledged: /),
        ).toBeVisible()
        await expect(runRows).toHaveCount(left - 1)
      }
      await expect(page.getByRole('heading', { level: 2, name: 'No open alerts.' })).toBeVisible()
      await expect(alertsLink(page)).toHaveAccessibleName('Alerts, none open')
      await expect(alertsLink(page)).toHaveText('Alerts (0)')
      const own = await notifications(page)
      expect(own.map((entry) => [entry.state, entry.subject.runId])).toEqual(
        rejectRules.map(() => ['ACKNOWLEDGED', run!.id]),
      )
      figure(
        '5',
        `alerts for haemchem.head: ${rejectRules.length} (one per reject rule), all acknowledged`,
      )
    })

    await test.step('6. haemchem.head: the dashboard with today so far, the test counted once, the turnaround', async () => {
      const page = haemHead.page
      // The new result is counted once (through the event projection).
      let dashboard: Dashboard | undefined
      await expect
        .poll(
          async () => {
            dashboard = await apiDashboard(page, 'haem-chem', { range: '30d' })
            return countOf(dashboard, 'Tests completed')
          },
          { timeout: PROJECTION_TIMEOUT },
        )
        .toBe(before.haemChem + 1)
      await mainNavigation(page).getByRole('link', { name: 'Dashboard' }).click()
      await expect(page).toHaveURL('/d/haem-chem')
      await expect(
        page.getByRole('heading', { level: 1, name: 'Haematology/Chemistry dashboard' }),
      ).toBeVisible()
      await figuresShown(page)
      // The default period ends today, "today so far", said once under the figures.
      await expect(dashboardUpdated(page)).toHaveText(/^Figures for .+, today so far\./)
      await expect(page.getByText(COUNTS_INCLUDE_TODAY, { exact: true })).toHaveCount(1)
      expect(dashboard!.range.lastDay).toBe(GUYANA_TODAY)
      await expectHeadline(tile(page, 'Tests completed'), count(before.haemChem + 1))
      // Talking point (c) at the first turnaround figure: the median, in hours.
      const median = kpiOf(dashboard!, 'Median turnaround time').result!.value.duration!.minutes!
      await expectHeadline(tile(page, 'Median turnaround time'), turnaroundHeadline(median))
      await expectSyntheticBanner(page)
      await expectNoBannedStyles(page)
      figure(
        '6',
        `Haem/Chem 30 days (${dashboard!.range.firstDay} to ${dashboard!.range.lastDay}): tests completed ${before.haemChem} → ${before.haemChem + 1}; median turnaround ${oneDecimal(median / 60)} hours`,
      )
    })

    // ---- 7. Serology entry ----
    await test.step('7. serology.entry: a sample and a positive Dengue IgM ELISA result on the generated form', async () => {
      const page = serologyEntry.page
      await openSampleForm(page, 'serology')
      await page.getByRole('radio', { name: 'Male', exact: true }).check()
      await page.getByRole('combobox', { name: 'Age band' }).selectOption('25-34')
      await page.getByRole('combobox', { name: 'Region' }).selectOption('4')
      await receivedOneMinuteAgo(page)
      const sample = await registerSample(page)
      story.samples.set(sample.id, sample.accessionNo)

      await enterResultFor(page, sample, 'dengue_igm')
      // The form generated from configuration: positive or negative, the OD, the kit lot.
      const resultGroup = page.getByRole('group', { name: 'Result (required)' })
      await expect(resultGroup.getByRole('radio')).toHaveCount(2)
      await resultGroup.getByRole('radio', { name: 'Positive' }).check()
      await page.getByRole('textbox', { name: 'Optical density (OD)' }).fill('1.25')
      await page.getByRole('textbox', { name: 'Kit lot number' }).fill('IGM-2611-A')
      const response = page.waitForResponse(isResultSave)
      await page.getByRole('button', { name: 'Save result' }).click()
      const answer = await response
      expect(answer.status()).toBe(201)
      const result = (await answer.json()) as Result
      expect(result).toMatchObject({ test: 'dengue_igm', interpretation: 'POSITIVE' })
      story.results.add(result.id)
      await expect(
        page.getByText(`Result saved: Dengue IgM ELISA for ${sample.accessionNo}`),
      ).toBeVisible()
      await expectSyntheticBanner(page)
      await expectNoBannedStyles(page)
    })

    // ---- 8. Serology dashboard and QC ----
    let serology90: Dashboard | undefined
    await test.step('8. serology.head: the dengue IgM count up by one, 30 → 90 days → this quarter, the ELISA bar, the HIV ELISA runs', async () => {
      const page = serologyHead.page
      let dashboard: Dashboard | undefined
      await expect
        .poll(
          async () => {
            dashboard = await apiDashboard(page, 'serology', { range: '30d' })
            return [countOf(dashboard, 'Dengue IgM tests'), countOf(dashboard, 'Tests completed')]
          },
          { timeout: PROJECTION_TIMEOUT },
        )
        .toEqual([before.dengueIgm + 1, before.serologyAll + 1])
      // This browser has shown the dashboard since sign-in, before the entry. The presenter
      // clicks the page's own link in the navigation, which asks for the figures again (S3.6,
      // branch s3.6-nav-refetch): no reload and no typed address. The new count must appear.
      await expect(page).toHaveURL('/d/serology')
      await mainNavigation(page).getByRole('link', { name: 'Dashboard' }).click()
      await expect(page).toHaveURL('/d/serology')
      await figuresShown(page)
      await expectHeadline(
        tile(page, 'Dengue IgM tests'),
        count(before.dengueIgm + 1),
        FIGURES_TIMEOUT,
      )
      await expectHeadline(tile(page, 'Tests completed'), count(before.serologyAll + 1))
      // Counted once in the positivity too: one more positive among one more counted.
      const positivity = kpiOf(dashboard!, 'Dengue IgM positivity').result!
      const rate = positivity.value.rate!
      expect([rate.numerator, rate.denominator]).toEqual([
        before.denguePositive + 1,
        before.dengueCounted + 1,
      ])
      // The comparison with the previous period of the same length: direction and size.
      const previous = positivity.previous!.rate!
      expect(previous.rate).not.toBeNull()
      const period = dashboard!.previousRange!
      const positivityTile = tile(page, 'Dengue IgM positivity')
      await expectHeadline(positivityTile, percent(rate.rate!))
      // The interval line, where the tile shows one, is the API's (whether it shows is `ci`).
      const shownInterval = positivityTile
        .locator(':scope > p')
        .filter({ hasText: /^95% confidence interval / })
      if ((await shownInterval.count()) > 0) {
        await expect(shownInterval).toHaveText(intervalLine(rate.lower!, rate.upper!))
      }
      await expect(changeLine(positivityTile)).toHaveText(
        changeText(
          'rate',
          { value: rate.rate!, n: rate.denominator },
          { value: previous.rate!, n: previous.denominator },
          period,
        ),
      )
      const igm = kpiOf(dashboard!, 'Dengue IgM tests').result!
      await expect(changeLine(tile(page, 'Dengue IgM tests'))).toHaveText(
        changeText(
          'count',
          { value: igm.value.count!, n: igm.value.count! },
          { value: igm.previous!.count!, n: igm.previous!.count! },
          period,
        ),
      )
      // The weekly chart's data table is the API's series, week by week.
      const weekly = dashboard!.charts.find(
        (chart) => chart.title === 'Dengue IgM positivity by week',
      )!.result!.series!
      const byWeek = page.getByRole('figure', { name: 'Dengue IgM positivity by week' })
      await expect(byWeek.locator('[data-ready="true"]')).toBeVisible({
        timeout: FIGURES_TIMEOUT,
      })
      const weekRows = (await chartTable(page, 'Dengue IgM positivity by week')).slice(1)
      expect(weekRows.map((row) => row.slice(1, 4))).toEqual(
        weekly.map((point) => {
          const week = point.value.rate
          const some = (week?.denominator ?? 0) > 0
          return [
            count(week?.denominator ?? 0),
            some ? count(week!.numerator) : NO_VALUE,
            some && week!.rate != null ? percent(week!.rate) : NO_VALUE,
          ]
        }),
      )
      figure(
        '8',
        `Serology 30 days: dengue IgM tests ${before.dengueIgm} → ${before.dengueIgm + 1}; dengue IgM positivity ${percent(rate.rate!)} (${before.denguePositive} of ${before.dengueCounted} → ${rate.numerator} of ${rate.denominator}), previous period ${percent(previous.rate!)}`,
      )

      // 90 days: the figures are the API's, and Positivity by test has the HIV Ag/Ab ELISA bar.
      const answer90 = page.waitForResponse(
        (r) =>
          new URL(r.url()).pathname === '/api/v1/departments/serology/dashboard' &&
          new URL(r.url()).searchParams.get('range') === '90d' &&
          r.status() === 200,
        { timeout: FIGURES_TIMEOUT },
      )
      await page.getByRole('button', { name: '90 days' }).click()
      await expect(page).toHaveURL('/d/serology?range=90d')
      serology90 = (await (await answer90).json()) as Dashboard
      await figuresShown(page)
      await expectHeadline(
        tile(page, 'Tests completed'),
        countKpiHeadline(serology90, 'Tests completed'),
      )
      await expectHeadline(
        tile(page, 'Dengue IgM tests'),
        countKpiHeadline(serology90, 'Dengue IgM tests'),
      )
      await expectHeadline(
        tile(page, 'Dengue IgM positivity'),
        percent(kpiOf(serology90, 'Dengue IgM positivity').result!.value.rate!.rate!),
      )
      const byTest = serology90.charts.find((chart) => chart.title === 'Positivity by test')
      const elisaPoint = byTest?.result?.series?.find((point) => point.key === 'hiv_elisa')
      expect(elisaPoint, 'the HIV Ag/Ab ELISA in Positivity by test (90 days)').toBeDefined()
      const elisa = elisaPoint!.value.rate!
      expect(elisa.denominator).toBeGreaterThan(0)
      const rows = await chartTable(page, 'Positivity by test')
      const elisaRow = rows.find(([name]) => name === 'HIV Ag/Ab ELISA')
      expect(elisaRow, 'the HIV Ag/Ab ELISA row').toBeDefined()
      expect(elisaRow!.slice(1, 3)).toEqual([count(elisa.denominator), count(elisa.numerator)])
      expect(elisaRow![3]).toBe(percent(elisa.rate!))
      const dengue90 = kpiOf(serology90, 'Dengue IgM positivity').result!.value.rate!
      figure(
        '8',
        `Serology 90 days (${serology90.range.firstDay} to ${serology90.range.lastDay}): tests completed ${countOf(serology90, 'Tests completed')}; dengue IgM tests ${countOf(serology90, 'Dengue IgM tests')}; dengue IgM positivity ${percent(dengue90.rate!)}; HIV Ag/Ab ELISA bar (made up, D117) ${percent(elisa.rate!)} (${elisa.numerator} of ${elisa.denominator})`,
      )

      // This quarter, by name in the URL.
      const quarter = await apiDashboard(page, 'serology', { range: 'quarter' })
      await page.getByRole('button', { name: 'This quarter' }).click()
      await expect(page).toHaveURL('/d/serology?range=quarter')
      await figuresShown(page)
      await expectHeadline(
        tile(page, 'Tests completed'),
        countKpiHeadline(quarter, 'Tests completed'),
      )
      figure(
        '8',
        `Serology this quarter (${quarter.range.firstDay} to ${quarter.range.lastDay}): tests completed ${countOf(quarter, 'Tests completed')}`,
      )
      await expectSyntheticBanner(page)
      await expectNoBannedStyles(page)

      // The HIV ELISA runs (S3.13 option A): the two planted rejected runs, the second still open.
      await mainNavigation(page).getByRole('link', { name: 'Quality control' }).click()
      await runsShown(page)
      await page.goto('/d/serology/qc?test=hiv_elisa&status=rejected')
      await runsShown(page)
      const rejected = runsTable(page).locator('tr[data-slot="qc-run"]')
      await expect(rejected).toHaveCount(2)
      const open = rejected.filter({ hasText: 'Negative control mean: outside kit limit' })
      await expect(open).toHaveCount(1)
      await expect(open.getByText('Open', { exact: true })).toBeVisible()
      const closedRun = rejected.filter({
        hasText: 'Antigen positive control: outside kit limit',
      })
      await expect(closedRun.getByText('Closed', { exact: true })).toBeVisible()
      // One control chart against the kit's limit.
      await open
        .getByRole('link', { name: /^Negative control mean chart: HIV Ag\/Ab ELISA, run / })
        .click()
      const heading = 'HIV Ag/Ab ELISA negative control mean'
      await expect(page.getByRole('heading', { level: 1, name: heading })).toBeVisible()
      const limitChart = page.getByRole('figure', { name: `${heading} readings`, exact: true })
      await expect(limitChart.locator('[data-ready="true"]')).toBeVisible({
        timeout: FIGURES_TIMEOUT,
      })
      expect(
        await limitChart.locator('[data-slot="chart-area"] svg text').allTextContents(),
      ).toContain('Kit limit (valid below 0.150 OD)')
      await expectSyntheticBanner(page)
      await expectNoBannedStyles(page)
    })

    // ---- 9. Exports ----
    await test.step('9. serology.head: the 90-day view as Excel (its Summary sheet against the dashboard) and as the PDF summary', async () => {
      const page = serologyHead.page
      // Back to the dashboard from the QC chart by the navigation, then 90 days again.
      await mainNavigation(page).getByRole('link', { name: 'Dashboard' }).click()
      await expect(page).toHaveURL('/d/serology')
      await page.getByRole('button', { name: '90 days' }).click()
      await expect(page).toHaveURL('/d/serology?range=90d')
      await figuresShown(page)
      const dashboard = await apiDashboard(page, 'serology', { range: '90d' })
      await expectHeadline(
        tile(page, 'Tests completed'),
        countKpiHeadline(dashboard, 'Tests completed'),
      )
      const { firstDay, lastDay } = dashboard.range
      expect(lastDay).toBe(GUYANA_TODAY)
      const shownAccessions = (
        await page
          .getByRole('region', { name: 'Latest results' })
          .getByRole('table')
          .getByRole('link')
          .allTextContents()
      ).map((text) => text.trim())
      const identifiers = [...story.samples.values(), ...shownAccessions]

      await page.getByRole('button', { name: 'Export', exact: true }).click()
      const dialog = exportDialog(page)
      await expect(dialog).toBeVisible()
      await expect(dialog.locator('[data-slot="export-period"]')).toHaveText(
        /\(90 days, Guyana time\)$/,
      )

      // Excel, opened: its Summary sheet says what the dashboard says for the same 90 days.
      const excel = await exportAs(page, 'Excel (.xlsx)', 'Export to Excel')
      expect(excel.download.suggestedFilename()).toBe(`serology-${firstDay}-${lastDay}.xlsx`)
      expect(Object.fromEntries(excel.request.searchParams)).toEqual({
        department: 'serology',
        range: '90d',
      })
      const workbook = readWorkbook(excel.file)
      expect([...workbook.keys()]).toEqual(['Summary', 'Data', 'Columns'])
      const summary = new Map(
        workbook
          .get('Summary')!
          .rows.filter((row) => typeof row[0] === 'string')
          .map((row) => [row[0] as string, row[1] ?? null]),
      )
      const dataRows = workbook.get('Data')!.rows.slice(1)
      expect(summary.get('Department code')).toBe('serology')
      expect(excelDay(summary.get('First day (Guyana)') as number)).toBe(firstDay)
      expect(excelDay(summary.get('Last day (Guyana)') as number)).toBe(lastDay)
      expect(summary.get('Days')).toBe(90)
      expect(summary.get('Rows')).toBe(dataRows.length)
      expect(summary.get('Tests completed')).toBe(countOf(dashboard, 'Tests completed'))
      const dengue = kpiOf(dashboard, 'Dengue IgM positivity').result!.value.rate!
      expect(summary.get('Positivity, Dengue IgM ELISA') as number).toBeCloseTo(dengue.rate!, 10)
      expect(summary.get('Positivity, Dengue IgM ELISA, positive results')).toBe(dengue.numerator)
      expect(summary.get('Positivity, Dengue IgM ELISA, results counted')).toBe(dengue.denominator)
      const elisa = dashboard.charts
        .find((chart) => chart.title === 'Positivity by test')!
        .result!.series!.find((point) => point.key === 'hiv_elisa')!.value.rate!
      expect(summary.get('Positivity, HIV Ag/Ab ELISA') as number).toBeCloseTo(elisa.rate!, 10)
      expect(summary.get('Positivity, HIV Ag/Ab ELISA, results counted')).toBe(elisa.denominator)
      expect(
        findIdentifiers(
          [...workbook.values()].flatMap((sheet) => sheet.rows.flat().map(asText)),
          identifiers,
        ),
        'the Excel file holds identifiers',
      ).toEqual([])
      figure(
        '9',
        `Serology Excel, 90 days: ${dataRows.length} rows; tests completed ${String(summary.get('Tests completed'))}; dengue IgM positivity ${percent(dengue.rate!)}`,
      )

      // The PDF summary of the same period, opened.
      const pdf = await exportAs(page, 'PDF summary (.pdf)', 'Export PDF summary')
      const pdfName = pdf.download.suggestedFilename()
      expect(pdfName).toBe(`serology-${firstDay}-${lastDay}.pdf`)
      expect(pdf.contentType).toBe('application/pdf')
      expect(pdf.file.length).toBeGreaterThanOrEqual(PDF_MIN_BYTES)
      expect(pdf.file.length).toBeLessThanOrEqual(PDF_MAX_BYTES)
      expect(describePdf(pdf.file)).toEqual({
        headerAndTrailer: true,
        pages: 2,
        title: `Serology summary, ${summaryDate(firstDay)} to ${summaryDate(lastDay)}`,
      })
      // The pages themselves, read back: no identifier or invisible character in any text the
      // reader sees (each run, each line, the drawing order), and the principal figures are the
      // dashboard's for the same 90 days.
      const pages = pdfPageTexts(pdf.file)
      expect(pages).toHaveLength(2)
      const pdfTexts = [
        pdfName,
        describePdf(pdf.file).title ?? '',
        ...pages.flatMap((runs) => pdfScanTexts(runs)),
      ]
      expect(findIdentifiers(pdfTexts, identifiers), 'the PDF summary holds identifiers').toEqual(
        [],
      )
      expect(findInvisible(pdfTexts)).toEqual([])
      // The key figures on page 1, each in its own row's "This period" cell: the dashboard's.
      for (const [label, value] of [
        ['Tests completed', countKpiHeadline(dashboard, 'Tests completed')],
        ['Dengue IgM tests', countKpiHeadline(dashboard, 'Dengue IgM tests')],
        ['Dengue IgM positivity', percent(dengue.rate!)],
      ] as const) {
        expect(
          pdfTableCell(pages[0]!, { heading: 'Key figures', column: 'This period', row: label }),
          `"${label}" this period in the PDF`,
        ).toBe(value)
      }
      await page.keyboard.press('Escape')
      await expect(dialog).toBeHidden()
      await expectSyntheticBanner(page)
    })

    // ---- 10. Microbiology entry at a made-up facility ----
    let culture: Result | undefined
    let demoFacility: { code: string; name: string } | undefined
    await test.step('10. micro.entry: a blood sample from Demo Hospital B and a culture with a CRE-positive Klebsiella pneumoniae', async () => {
      const page = microEntry.page
      await openSampleForm(page, 'micro')
      const facilities = page.getByRole('combobox', { name: 'Facility' })
      // The seed's made-up facility must be offered: the story needs it (D66).
      await expect(facilities.locator(`option[value="${DEMO_FACILITY}"]`)).toHaveCount(1)
      await page.getByRole('radio', { name: 'Female', exact: true }).check()
      await page.getByRole('combobox', { name: 'Age band' }).selectOption('35-44')
      await page.getByRole('combobox', { name: 'Region' }).selectOption('6')
      await facilities.selectOption(DEMO_FACILITY)
      await receivedOneMinuteAgo(page)
      const sample = await registerSample(page)
      const listed = (
        await apiGet<{ code: string; name: string }[]>(page, '/api/v1/facilities')
      ).find((entry) => entry.code === DEMO_FACILITY)
      expect(listed, 'the made-up facility in the facility list').toBeDefined()
      expect(sample.facility).toEqual({ code: DEMO_FACILITY, name: listed!.name })
      expect(listed!.name).toMatch(/\(made-up\)$/)
      demoFacility = sample.facility!
      story.samples.set(sample.id, sample.accessionNo)
      culture = await saveCreCulture(page, sample)
      story.results.add(culture.id)
      await expectSyntheticBanner(page)
      await expectNoBannedStyles(page)
    })

    // ---- 11. Microbiology head ----
    await test.step('11. micro.head: the CRE alert; /d/micro on all facilities and on DEMO-B in page order; the antibiogram last', async () => {
      const page = microHead.page
      await expect.poll(() => openCount(page), { timeout: ONE_REFRESH }).toBe(1)
      await alertsLink(page).click()
      await expect(page).toHaveURL('/alerts')
      const creRow = alertsTable(page).locator(`tr[data-result-id="${culture!.id}"]`)
      await expect(creRow).toHaveCount(1, { timeout: FIGURES_TIMEOUT })
      expect(await rowCells(creRow)).toEqual([
        'Microbiology',
        'Culture',
        'CRE',
        'Open',
        'View resultAcknowledge',
      ])
      // No accession number, patient code or facility (its code or its name, as the API gives
      // them) anywhere on the alerts page, with or without the word joiners.
      const raw = (await page.locator('body').textContent()) ?? ''
      for (const pageText of [raw, withoutJoiner(raw)]) {
        expect(findIdentifiers([pageText], [...story.samples.values()])).toEqual([])
        expect(pageText).not.toContain(demoFacility!.code)
        expect(pageText).not.toContain(demoFacility!.name)
      }
      await expectSyntheticBanner(page)
      await expectNoBannedStyles(page)

      // All facilities, the default 30 days: the culture is counted once.
      let national: Dashboard | undefined
      await expect
        .poll(
          async () => {
            national = await apiDashboard(page, 'micro', { range: '30d' })
            return amrKpi(national, 'amr.cultures').count
          },
          { timeout: PROJECTION_TIMEOUT },
        )
        .toBe(before.microNational + 1)
      await mainNavigation(page).getByRole('link', { name: 'Dashboard' }).click()
      await expect(page).toHaveURL(/\/d\/micro$/)
      await expect(
        page.getByRole('heading', { level: 1, name: 'Microbiology dashboard' }),
      ).toBeVisible()
      await pageReady(page)
      const facilitySelect = page.getByRole('combobox', { name: 'Facility' })
      await expect(facilitySelect.locator('option:checked')).toHaveText('All facilities')
      await expect(page.getByText(/^Figures for .*, all facilities\. Updated /)).toBeVisible()
      const all = await expectMicroDashboard(page, national!, 'all facilities')
      const creAll = all.phenotypes.find((entry) => entry.phenotype === 'CRE')!
      // The story's isolate: one more CRE among one more screened Enterobacterales.
      expect({ resistant: creAll.resistant, screened: creAll.screened }).toEqual({
        resistant: before.creNational.resistant + 1,
        screened: before.creNational.screened + 1,
      })
      figure(
        '11',
        `Microbiology 30 days, all facilities (${national!.range.firstDay} to ${national!.range.lastDay}): cultures received ${before.microNational} → ${all.cultures}; cultures positive ${all.positive?.rate != null ? percent(all.positive.rate) : 'none'}; CRE ${creAll.resistant} of ${creAll.screened} screened`,
      )

      // DEMO-B, by the facility list: the culture is counted there too.
      const demo = await apiDashboard(page, 'micro', { range: '30d', facility: DEMO_FACILITY })
      expect(amrKpi(demo, 'amr.cultures').count).toBe(before.microDemo + 1)
      await facilitySelect.selectOption(DEMO_FACILITY)
      await expect(page).toHaveURL(new RegExp(`[?&]facility=${DEMO_FACILITY}(&|$)`))
      await pageReady(page)
      const facilities = await apiGet<{ code: string; name: string }[]>(page, '/api/v1/facilities')
      const demoEntry = facilities.find((entry) => entry.code === DEMO_FACILITY)!
      const where = `${demoEntry.code} – ${demoEntry.name}`
      await expect(
        page.getByText(
          new RegExp(`^Figures for .*, ${named(DEMO_FACILITY).source.slice(1, -1)} – `, 'u'),
        ),
      ).toBeVisible()
      const atDemo = await expectMicroDashboard(
        page,
        demo,
        where,
        DEMO_FACILITY,
        amrKpi(national!, 'amr.contamination').rate,
      )
      expect(atDemo.byFacility.series.map((point) => point.key)).toEqual([DEMO_FACILITY])
      const creDemo = atDemo.phenotypes.find((entry) => entry.phenotype === 'CRE')!
      expect({ resistant: creDemo.resistant, screened: creDemo.screened }).toEqual({
        resistant: before.creDemo.resistant + 1,
        screened: before.creDemo.screened + 1,
      })
      figure(
        '11',
        `Microbiology 30 days, ${DEMO_FACILITY}: cultures received ${before.microDemo} → ${atDemo.cultures}; CRE ${creDemo.resistant} of ${creDemo.screened} screened${creDemo.share != null ? ` (${percent(creDemo.share)})` : ' (too few isolates)'}`,
      )
      await expectSyntheticBanner(page)
      await expectNoBannedStyles(page)

      // The antibiogram last: all facilities over 180 days, then DEMO-B, as the API answers.
      const from = addDays(GUYANA_TODAY, -179)
      const headers = await bearer(page)
      const national180 = page.waitForResponse(antibiogramAnswer(from, GUYANA_TODAY, null), {
        timeout: FIGURES_TIMEOUT,
      })
      await facilitySelect.selectOption('')
      await chooseCustomRange(page, from, GUYANA_TODAY)
      await national180
      await pageReady(page)
      const apiAll: Antibiogram = await apiAntibiogram(page, headers, {
        from,
        to: GUYANA_TODAY,
      })
      expect(apiAll.illustrativePanel, 'the panel is marked illustrative').toBe(true)
      await expectAntibiogram(page, apiAll, 'all facilities')
      await expect(
        page
          .getByRole('region', { name: 'Antibiogram', exact: true })
          .locator('[data-slot="illustrative-panel"]'),
      ).toContainText('Illustrative antibiotic panel: made up')
      await expectNamesOnlyInSlots(page, await apiAntibioticNames(page, headers))

      const demo180 = page.waitForResponse(antibiogramAnswer(from, GUYANA_TODAY, DEMO_FACILITY), {
        timeout: FIGURES_TIMEOUT,
      })
      await facilitySelect.selectOption(DEMO_FACILITY)
      await demo180
      await pageReady(page)
      const apiDemo: Antibiogram = await apiAntibiogram(page, headers, {
        from,
        to: GUYANA_TODAY,
        facility: DEMO_FACILITY,
      })
      await expectAntibiogram(page, apiDemo, where)
      // At the made-up facility most cells read "Too few": the presenter shows the 30-isolate
      // rule here, so the page's own words for it must be there.
      expect(mostlyTooFew(apiDemo), 'DEMO-B over 180 days is mostly "Too few"').toBe(true)
      const antibiogram = page.getByRole('region', { name: 'Antibiogram', exact: true })
      await expect(antibiogram.locator('[data-slot="antibiogram-short-range"]')).toHaveText(
        'Most cells have fewer than 30 tested first isolates. Choose a longer custom range (up to 366 days).',
      )
      await expect(
        antibiogram
          .locator('[data-state="TOO_FEW_ISOLATES"] [data-slot="antibiogram-cell-value"]')
          .first(),
      ).toHaveText('Too few')
      await expectSyntheticBanner(page)
      await expectNoBannedStyles(page)
      // Over 30 days most cells read "Too few" (the range is confirmed at rehearsal 1).
      const all30 = await apiAntibiogram(page, headers, { range: '30d' })
      const shares = (api: Antibiogram) =>
        api.panels.flatMap((panel) =>
          panel.organisms.flatMap((organism) =>
            organism.cells.filter((cell) => cell.state === 'PERCENT'),
          ),
        ).length
      figure(
        '11',
        `antibiogram 180 days (${from} to ${GUYANA_TODAY}): all facilities ${shares(apiAll)} cells with a share, mostly "Too few": ${mostlyTooFew(apiAll)}; ${DEMO_FACILITY} ${shares(apiDemo)} cells with a share, mostly "Too few": ${mostlyTooFew(apiDemo)}; 30 days all facilities mostly "Too few": ${mostlyTooFew(all30)}`,
      )
    })

    // ---- 12. Director ----
    await test.step('12. director: the hub, the QC and CRE alerts in the header count, a drill-in keeping the range', async () => {
      const page = director.page
      // The Director's browser has shown the hub since sign-in, before every entry. The presenter
      // clicks "Director hub" in the navigation, which asks for the figures again (S3.6, branch
      // s3.6-nav-refetch): no reload and no typed address.
      await expect(page).toHaveURL('/hub')
      const answer = page.waitForResponse(
        (r) =>
          new URL(r.url()).pathname === '/api/v1/hub' &&
          (new URL(r.url()).searchParams.get('range') ?? '30d') === '30d' &&
          r.status() === 200,
        { timeout: FIGURES_TIMEOUT },
      )
      await mainNavigation(page).getByRole('link', { name: 'Director hub' }).click()
      await expect(page.getByRole('heading', { level: 1, name: 'Director hub' })).toBeVisible()
      const hub = (await (await answer).json()) as Hub
      await expect(page.locator('[data-slot="hub-updated"]')).toHaveText(/^Figures for /, {
        timeout: FIGURES_TIMEOUT,
      })
      // The QC alerts (one per reject rule) and the CRE alert, none acknowledged by the Director.
      await expect.poll(() => openCount(page), { timeout: 30_000 }).toBe(rejectRules.length + 1)
      const own = await notifications(page)
      expect(own.filter((entry) => entry.state === 'OPEN')).toHaveLength(rejectRules.length + 1)
      expect(
        own.filter(
          (entry) => entry.subject.runId !== run!.id && entry.subject.resultId !== culture!.id,
        ),
        'only the story’s alerts',
      ).toEqual([])

      // Haem/Chem and Serology side by side; the Microbiology panel below both, its figures below
      // the fold at 1366×768 (D80, D81): the presenter scrolls to it.
      expect(hub.departments.map((entry) => entry.department)).toEqual([
        'haem-chem',
        'micro',
        'serology',
      ])
      const panel = (name: string) => page.getByRole('region', { name, exact: true })
      // The Microbiology panel's exact top depends on the day's data: the first tile row of the
      // results panels is as tall as its tallest tile, and a change line ("down 0.1 hours vs
      // 29 Sep – 28 Oct") fits on one line or wraps with the figures, the comparison dates and the
      // fonts. One line moves the panel by 20 px: 774 px in the normal case of 27 Nov 2026 (a
      // change line wrapped), 754 px in the early case of 30 Nov 2026 ("vs 2 Oct – 31 Oct", none
      // wrapped on CI), the edge of its heading then in view. So the spec asserts what the demo
      // needs in every data state: both results panels whole, side by side at the top (their QC
      // tiles are read before scrolling), and the Microbiology panel below them with none of its
      // tiles in view until the presenter scrolls.
      // Measured once the refreshed figures and the fonts are in, at the top of the page, and
      // asked again until the layout has settled.
      await expectHeadline(
        tile(panel('Haematology/Chemistry'), 'Tests completed'),
        count(
          hub.departments.find((entry) => entry.department === 'haem-chem')!.volume!.value.count!,
        ),
      )
      await page.evaluate(() => document.fonts.ready)
      let microTop = 0
      let microTilesTop = 0
      const microTiles = tile(panel('Microbiology'), 'Cultures received')
      await expect(async () => {
        await page.evaluate(() => document.getElementById('main-content')?.scrollTo(0, 0))
        const haemBox = (await panel('Haematology/Chemistry').boundingBox())!
        const serologyBox = (await panel('Serology').boundingBox())!
        const microBox = (await panel('Microbiology').boundingBox())!
        // The first of the panel's four tiles, which share one row.
        const microTilesBox = (await microTiles.boundingBox())!
        // A collapsed box would sit anywhere and prove nothing: each measured box has a size.
        for (const box of [haemBox, serologyBox, microBox, microTilesBox]) {
          expect(box.width).toBeGreaterThan(0)
          expect(box.height).toBeGreaterThan(0)
        }
        expect(haemBox.y).toBeGreaterThanOrEqual(0)
        expect(Math.abs(haemBox.y - serologyBox.y)).toBeLessThanOrEqual(1)
        expect(haemBox.x).toBeLessThan(serologyBox.x)
        const resultsBottom = Math.max(
          haemBox.y + haemBox.height,
          serologyBox.y + serologyBox.height,
        )
        expect(resultsBottom, 'both results panels are whole on screen').toBeLessThanOrEqual(
          VIEWPORT.height,
        )
        expect(microBox.y).toBeGreaterThanOrEqual(resultsBottom)
        expect(
          microTilesBox.y,
          'the Microbiology figures start below the fold',
        ).toBeGreaterThanOrEqual(VIEWPORT.height)
        microTop = microBox.y
        microTilesTop = microTilesBox.y
      }).toPass({ timeout: 15_000 })
      await expect(microTiles).not.toBeInViewport()

      // Every figure of the two results panels, as the hub's API answers it.
      for (const entry of hub.departments.filter((candidate) => candidate.kind === 'RESULTS')) {
        const box = panel(entry.departmentName)
        await expectHeadline(
          tile(box, 'Tests completed'),
          countHeadline(entry.volume!.value.count!, entry.volume!.previous?.count),
        )
        await expectHeadline(
          tile(box, 'Median turnaround time'),
          turnaroundHeadline(entry.turnaroundMedian!.value.duration?.minutes),
        )
        if (entry.positivity) {
          await expectHeadline(
            tile(box, entry.positivity.label),
            percent(entry.positivity.result.value.rate!.rate!),
          )
        }
        expect(entry.qc.available, `${entry.department}: QC figures`).toBe(true)
        const runs = entry.qc.runs!
        expect(entry.qc.openRejectedRuns).toBe(runs.reviewOpen)
        // QcKpi.tsx: with runs, the rejected count with its badge (Reject, Warning or Pass), the
        // runs and warnings, and the open reviews; with none, "No QC runs".
        const qcTile = tile(box, 'QC status')
        if (runs.runs === 0) {
          await expect(qcTile.locator(':scope > p:nth-child(2)')).toHaveText('No QC runs')
          continue
        }
        await expect(qcTile.locator(':scope > p:nth-child(2) > span').first()).toHaveText(
          `${count(runs.rejected)} rejected`,
        )
        await expect(qcTile.locator(':scope > p:nth-child(2) [data-slot="badge"]')).toHaveText(
          runs.rejected > 0 ? 'Reject' : runs.warning > 0 ? 'Warning' : 'Pass',
        )
        await expect(qcTile.locator(':scope > p:nth-child(3)')).toHaveText(
          `of ${count(runs.runs)} ${runs.runs === 1 ? 'run' : 'runs'}, ${count(runs.warning)} with warnings.`,
        )
        await expect(qcTile.locator(':scope > p:nth-child(4)')).toHaveText(
          runs.reviewOpen === 0
            ? 'None awaiting corrective action.'
            : `${count(runs.reviewOpen)} awaiting corrective action.`,
        )
      }
      const haemHub = hub.departments.find((entry) => entry.department === 'haem-chem')!
      const haemVolume = haemHub.volume!.value.count!
      expect(haemVolume).toBe(before.haemChem + 1)
      // The story's rejected run is closed: it is counted, and awaits no corrective action.
      expect(haemHub.qc.runs!.rejected).toBeGreaterThan(0)

      // The Microbiology panel, scrolled to: every figure as the API answers it.
      const microHub = hub.departments.find((entry) => entry.department === 'micro')!
      const amr = (metric: string, specimen: string | null = null) =>
        microHub.amrKpis!.find(
          (kpi) => kpi.metric === metric && (kpi.specimen ?? null) === specimen,
        )!.amr!.value
      const cultures = amr('amr.cultures').count!
      expect(cultures).toBe(before.microNational + 1)
      await panel('Microbiology').scrollIntoViewIfNeeded()
      await expect(panel('Microbiology')).toBeInViewport()
      // The tile that was below the fold is on screen once the presenter has scrolled.
      await microTiles.scrollIntoViewIfNeeded()
      await expect(microTiles).toBeVisible()
      await expect(microTiles).toBeInViewport()
      const microPanel = panel('Microbiology')
      const hubScope: AmrScope = { scope: microPanel, facility: false }
      await expectCulturesTile(hubScope, amr('amr.cultures'))
      await expectRateTile(
        hubScope,
        'Blood cultures positive',
        amr('amr.positivity', 'BLOOD').rate,
        'blood cultures',
      )
      await expectRateTile(
        hubScope,
        'Blood cultures possibly contaminated',
        amr('amr.contamination').rate,
        'blood cultures',
      )
      const resistance = microPanel.getByRole('group', {
        name: 'Priority resistance, share of screened isolates',
        exact: true,
      })
      // Each phenotype as the hub writes it (HubResistanceTile): the share, or with none "Too few
      // isolates" ("No isolates" when nothing was screened or left unscreened) and no percentage.
      for (const entry of amr('amr.priority_resistance').phenotypes!) {
        const block = resistance.locator(`[data-phenotype="${entry.phenotype}"]`)
        const suppressed = entry.tooFewIsolates || entry.share == null
        const none = entry.screened === 0 && entry.notScreened === 0
        await expect(block.locator('dd').first()).toHaveText(
          !suppressed ? percent(entry.share!) : none ? 'No isolates' : 'Too few isolates',
        )
        if (suppressed) await expect(block).not.toContainText('%')
        // Its counts (hubView.ts phenotypeCountLines), none when nothing was screened or not.
        const countLines = block.locator('dd').nth(1).locator('span')
        if (none) {
          await expect(block.locator('dd')).toHaveCount(1)
        } else {
          await expect(countLines).toHaveText([
            entry.screened === 0
              ? 'No screened isolates.'
              : `${count(entry.resistant)} of ${count(entry.screened)} screened ${entry.screened === 1 ? 'isolate' : 'isolates'}.`,
            `${count(entry.notScreened)} not screened.`,
          ])
        }
      }
      await expectSyntheticBanner(page)
      await expectNoBannedStyles(page)
      const serologyHub = hub.departments.find((entry) => entry.department === 'serology')!
      figure(
        '12',
        `hub 30 days: Haem/Chem tests completed ${haemVolume}, median turnaround ${hoursText(haemHub.turnaroundMedian!.value.duration!.minutes!)}, QC ${haemHub.qc.runs!.rejected} rejected of ${haemHub.qc.runs!.runs} runs (${haemHub.qc.runs!.reviewOpen} awaiting action); Serology tests completed ${serologyHub.volume!.value.count}, dengue IgM positivity ${percent(serologyHub.positivity!.result.value.rate!.rate!)}, QC ${serologyHub.qc.runs!.rejected} rejected of ${serologyHub.qc.runs!.runs} runs; Microbiology cultures received ${cultures}; Director's header "Alerts (${rejectRules.length + 1})"; Microbiology panel top at ${Math.round(microTop)} px, its tiles at ${Math.round(microTilesTop)} px (fold at ${VIEWPORT.height})`,
      )

      // A drill-in keeps the range.
      await page.getByRole('button', { name: '90 days' }).click()
      await expect(page).toHaveURL('/hub?range=90d')
      await expect(page.locator('[data-slot="hub-updated"]')).toHaveText(/^Figures for /, {
        timeout: FIGURES_TIMEOUT,
      })
      await panel('Serology').getByRole('link', { name: 'View Serology dashboard' }).click()
      await expect(page).toHaveURL('/d/serology?range=90d')
      await expect(
        page.getByRole('heading', { level: 1, name: 'Serology dashboard' }),
      ).toBeVisible()
      await expect(page.getByRole('button', { name: '90 days' })).toHaveAttribute(
        'aria-pressed',
        'true',
      )
      await figuresShown(page)
      await expectHeadline(
        tile(page, 'Tests completed'),
        countKpiHeadline(serology90!, 'Tests completed'),
      )
      await expectSyntheticBanner(page)
    })

    await test.step('13. closing: every story entry listed once; the audit log holds only the story’s own actions', async () => {
      const page = director.page
      // Each story result is listed once, among the results received today.
      const today = new Map<string, Result[]>()
      for (const department of ['haem-chem', 'serology', 'micro']) {
        today.set(department, await resultsReceivedOn(page, department, GUYANA_TODAY))
      }
      const listed = [...today.values()].flat()
      for (const id of story.results) {
        expect(
          listed.filter((result) => result.id === id),
          'a story result listed once',
        ).toHaveLength(1)
      }
      const glucoseRuns = await newestQcRuns(page, 'haem-chem', 'glucose')
      expect(glucoseRuns.filter((candidate) => story.qcRuns.has(candidate.id))).toHaveLength(1)
      expect(glucoseRuns[0]!.id, 'the story’s run is the newest glucose run').toBe(run!.id)

      if (EARLY) {
        // Today holds only the story's entries: no seeded result or QC run.
        const accessions = new Set(story.samples.values())
        expect(
          listed.filter((result) => !story.results.has(result.id)),
          'results received today that the story did not create',
        ).toEqual([])
        expect(listed.every((result) => accessions.has(result.accessionNo))).toBe(true)
        for (const department of ['haem-chem', 'serology']) {
          const runsToday = (await newestQcRuns(page, department)).filter(
            (candidate) => guyanaDay(candidate.runAt) === GUYANA_TODAY,
          )
          expect(
            runsToday.filter((candidate) => !story.qcRuns.has(candidate.id)),
            `${department}: QC runs today that the story did not enter`,
          ).toEqual([])
        }
      }

      // The audit log: exactly the story's own actions by a login.
      const byLogin = async (action: string) =>
        (await auditRows(page, action))
          .filter((row) => row.actor !== null)
          .map((row) => row.actor)
          .sort()
      expect(await byLogin('QC_CORRECTIVE_ACTION_RECORDED')).toEqual(['haemchem.head'])
      expect((await auditRows(page, 'QC_CORRECTIVE_ACTION_RECORDED')).length).toBe(
        before.correctiveActions + 1,
      )
      expect(await byLogin('NOTIFICATION_ACKNOWLEDGED')).toEqual(
        rejectRules.map(() => 'haemchem.head'),
      )
      expect(await byLogin('EXPORT_CREATED')).toEqual(['serology.head', 'serology.head'])
      // The corrective action is the story's, as recorded.
      for (const id of story.correctiveActions) {
        const action = await apiGet<{ runId: string; action: string }>(
          page,
          `/api/v1/qc/corrective-actions/${id}`,
        )
        expect(action).toEqual(
          expect.objectContaining({ runId: run!.id, action: CORRECTIVE_ACTION }),
        )
      }
      // Open alerts at the end: the Director's QC and CRE alerts, micro.head's CRE alert.
      expect(await openNotifications(haemHead.page)).toBe(0)
      expect(await openNotifications(serologyHead.page)).toBe(0)
      expect(await openNotifications(microHead.page)).toBe(1)
      expect(await openNotifications(director.page)).toBe(rejectRules.length + 1)

      for (const session of sessions) {
        expect(session.problems, `${session.login}: console`).toEqual([])
      }
      for (const session of sessions) await session.context.close()
    })
  })
})

/**
 * As `micro.entry`, from the registered-sample notice: a blood culture with one isolate, a
 * Klebsiella pneumoniae with its resistance screen complete and CRE ticked. No susceptibility
 * letters (D116: not in the story). D88: the sample's facility is asserted to be a made-up one
 * before the save; an optional S, I and R step (D116) would be added here, after that check.
 */
async function saveCreCulture(page: Page, sample: Sample): Promise<Result> {
  await enterResultFor(page, sample, 'culture')
  await page.getByRole('radio', { name: 'Blood' }).check()
  await page.getByRole('radio', { name: 'Organism isolated' }).check()
  const isolate = page.getByRole('region', { name: 'Isolates' }).getByRole('group', {
    name: 'Isolate 1',
  })
  await isolate.getByRole('combobox', { name: 'Organism' }).selectOption('KLEBSIELLA_PNEUMONIAE')
  await isolate.getByRole('checkbox', { name: 'Resistance screen complete' }).check()
  await isolate
    .getByRole('group', { name: 'Resistance phenotypes detected' })
    .getByRole('checkbox', { name: /^CRE/ })
    .check()
  await expectNoBannedStyles(page)
  // D88: never a real facility.
  await expectDemoFacility(page, sample.accessionNo)
  const response = page.waitForResponse(isResultSave)
  await page.getByRole('button', { name: 'Save result' }).click()
  const answer = await response
  expect(answer.status()).toBe(201)
  const result = (await answer.json()) as Result
  expect(result.attributes.isolates).toEqual([
    { organism: 'KLEBSIELLA_PNEUMONIAE', screen_complete: true, phenotypes: ['CRE'] },
  ])
  await expect(page.getByText(`Result saved: Culture for ${sample.accessionNo}`)).toBeVisible()
  return result
}
