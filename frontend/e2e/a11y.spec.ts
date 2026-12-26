import AxeBuilder from '@axe-core/playwright'
import { type Locator, type Page, type Route } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { alertsPageOf } from './support/alertPages.ts'
import { IDENTIFIER_PATTERNS } from './support/identifiers.ts'
import { openAllNavGroups } from './support/navigation.ts'
import { refuseOffsetPage } from './support/offsetPage.ts'
import { focusWhileHeld, holdList } from './support/pager.ts'

/*
 * The automated accessibility check on every route (plan S3.6, required): each
 * page, signed in as a role that can reach it, is checked with axe-core
 * (`@axe-core/playwright`) against WCAG 2.0 and 2.1, levels A and AA, once it
 * has finished loading; any violation of impact "serious" or "critical" fails.
 * Every page is also checked for the synthetic-data banner. No rule and no
 * element is left out.
 *
 * Covered: the sign-in page, the not-found page in the shell (an unknown
 * address, and a page the user may not open, which looks the same), the error
 * page outside the shell, a page-level error inside it, and every route of the
 * router for a role that reaches it: Director hub, departments, alerts (empty,
 * and with rows), audit log, the three dashboards (with the export dialog
 * open), results lists and result pages (a culture too), result entry (a
 * culture with an isolate, its phenotypes and its susceptibility rows shown),
 * sample registration and QC entry (numeric levels, kit controls and limit
 * controls), the QC runs list (with the corrective-action dialog) and the
 * Levey-Jennings and kit limit charts. Every error summary of the app is opened
 * and checked: sign-in, the custom time range, the audit log's filters, result
 * entry (Haem/Chem, Serology, a culture), sample registration (with and without
 * a facility), QC entry (the three kinds of control) and the corrective action.
 * Result entry, sample registration and QC entry are also checked while locked
 * (M1.1, D125, D126): a save on its way, and the check for earlier saves; and by
 * keyboard, the main content is reached by Tab and scrolled while a save is held.
 * Also (M1.2, D124): result entry for a department with no tests set up (its list
 * answered empty in the browser), QC entry with no test chosen, and a corrective
 * action whose save is unknown (the create failed in the browser), in its dialog
 * and on the runs list. And (M1.3, D124): the alerts page while "Try again" runs,
 * while an acknowledgement runs and while another page loads ("Updating…"), and
 * the AMR organisms table and antibiogram keeping their old figures while new
 * ones load. And (M1.5e, D158, D159): result entry and the QC runs list waiting
 * for an earlier save that its window is still sending, with "Cancel the earlier
 * save" reached by Tab while the form is locked and pressed by keyboard (the
 * earlier save, both abandons and the acknowledgement answered in the browser).
 * Every state of the app reachable without a write is scanned. And (M1.7):
 * Microbiology's QC addresses, which have no QC configured, scanned as "Page not found" with
 * nothing asked of QC; and the error page outside the shell when /me fails, with no `ApiError`
 * in the console. And (M1.6f, Amendment 8): the check before a save that follows an earlier save
 * that was not made, on sample registration (its checking line, the choices, the list that could
 * not be read, the earlier save not available, and the notice after a discard) and in the
 * corrective-action dialog (the choices, and the notice above the list after a discard), with the
 * recently cancelled save, what was saved since and its record answered in the browser.
 * `/dev/components` is a development-only page the production build does not serve.
 *
 * Before each check the page must be the one meant: its address (path and the
 * search parameters that matter), its level-1 heading, its data in (the
 * page-ready marker where the page has one, else nothing loading or busy), and
 * for an entry form the check for earlier saves finished, the form unlocked and
 * its submit button enabled (`arrive`). A state that is not the loaded one (a
 * loading line, an update, a save on its way) is asserted by its own text or
 * marker before its scan (`inState`), and again after it.
 *
 * Read-only: nothing is saved. The error summaries come from the browser's own
 * checks, which send nothing. Every request to the API with a method other than
 * GET is stopped in the browser before it leaves (except signing in and looking
 * a sample up), and the test fails naming the method and path; the API request
 * context of the page refuses anything but GET. States the seed does not hold
 * are answered in the browser instead (`page.route`): GETs held, failed (500),
 * "being prepared" (503) or given synthetic rows (the alerts list, the seed
 * raising no alert; an empty list of tests; the /me and results failures behind
 * the error pages); and saves, exports and acknowledgements answered there with
 * a synthetic outcome (held, refused, failed as a network failure or confirmed).
 * A held request is released only by a synthetic answer, or, for a GET only, by
 * sending it on; no other method is ever sent on to the server. Each test ends
 * by asserting the guard refused no write. The synthetic rows name no patient,
 * sample or facility. No susceptibility letter is chosen (D88).
 *
 * What a failure prints: the rule id, the impact and the element's selector with
 * every attribute value removed, never page text (patient codes and accession
 * numbers must not reach the logs).
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the accessibility check in CI.')
}
test.skip(
  !PASSWORD,
  'Set E2E_PASSWORD and start the seeded backend to run the accessibility check.',
)

/** WCAG 2.0 and 2.1, levels A and AA (axe-core's tags). */
const WCAG_TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']
const BLOCKING = new Set(['serious', 'critical'])
/** Statistics and QC results may still be prepared just after a start; pages ask again by themselves. */
const PAGE_TIMEOUT = 60_000
/** Writes that are not writes: signing in, and looking a sample up by its accession number. */
const ALLOWED_POSTS = new Set(['/api/v1/auth/login', '/api/v1/samples/lookup'])
const UUID = '[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}'
/**
 * A keyset cursor in the API's text form (M1.14) for a synthetic position after every row of a list
 * sorted newest first: 1 Jan 2000 (registration refuses anything earlier, so it is before every
 * row; a year before 1582 would meet the driver's calendar conversion) and a zero id.
 * The API answers it with no rows. Only a position: no filter, no department, no identifier.
 */
const PAST_THE_END = Buffer.from(
  JSON.stringify({
    v: 1,
    dir: 'after',
    at: '2000-01-01T00:00:00Z',
    id: '00000000-0000-7000-8000-000000000000',
  }),
).toString('base64url')

/** A Guyana calendar date `days` before today (yyyy-MM-dd). */
function guyanaDaysAgo(days: number): string {
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Guyana' }).format(
    new Date(Date.now() - days * 86_400_000),
  )
}

/** An axe selector made safe to print: attribute values and anything shaped like an identifier removed. */
function safeSelector(target: unknown): string {
  const parts = Array.isArray(target) ? target.map(String) : [String(target)]
  let selector = parts.join(' >>> ')
  selector = selector.replace(/\[([\w:-]+)[~|^$*]?=(?:"(?:[^"\\]|\\.)*"|'[^']*'|[^\]]*)\]/g, '[$1]')
  for (const [name, pattern] of IDENTIFIER_PATTERNS) {
    selector = selector.replace(new RegExp(pattern.source, `${pattern.flags}g`), `<${name}>`)
  }
  return selector
}

/** Runs axe on the page as it is now; records every serious or critical violation (soft). */
async function expectAccessible(page: Page, where: string) {
  // The settled look: no colour transition (150 ms, ui-standards) half-way when the colours are read.
  await page.waitForFunction(() =>
    document.getAnimations().every((animation) => animation.playState !== 'running'),
  )
  const results = await new AxeBuilder({ page }).withTags(WCAG_TAGS).analyze()
  // Never vacuous: the rules were run and passed somewhere on the page.
  expect(results.passes.length, `${where}: axe ran its rules`).toBeGreaterThan(0)
  // Moderate and minor findings do not fail the check; their rule ids are noted for review.
  const minor = results.violations.filter((violation) => !BLOCKING.has(violation.impact ?? ''))
  if (minor.length > 0) {
    test.info().annotations.push({
      type: 'axe moderate or minor',
      description: `${where}: ${minor.map((violation) => `${violation.id} (${violation.impact})`).join(', ')}`,
    })
  }
  const found = results.violations.flatMap((violation) =>
    violation.nodes
      .filter((node) => BLOCKING.has(node.impact ?? violation.impact ?? ''))
      .map(
        (node) =>
          `${violation.id} (${node.impact ?? violation.impact}): ${safeSelector(node.target)}`,
      ),
  )
  expect.soft(found, `${where}: serious or critical accessibility violations`).toEqual([])
}

/**
 * The synthetic-data banner (ui-standards: on every page, sign-in and errors included), on
 * screen. Found by its attributes, not its role: an open modal dialog rightly hides the page
 * behind it from assistive technology, banner included, while the banner stays in view.
 */
async function expectBanner(page: Page, where: string) {
  const banner = page.locator('[role="note"][aria-label="Environment"]')
  await expect.soft(banner, `${where}: the synthetic-data banner`).toBeVisible()
  await expect
    .soft(banner, `${where}: the synthetic-data banner`)
    .toHaveText('Synthetic data, not for clinical use.')
}

/** Both checks, under the page's name. */
async function check(page: Page, where: string) {
  await test.step(where, async () => {
    await expectBanner(page, where)
    await expectAccessible(page, where)
  })
}

/**
 * Read-only, enforced before anything reaches the shared stack. In the browser, every API
 * request with a method other than GET is aborted (signing in and the sample lookup excepted)
 * and recorded by method and path only; the test asserts the record is empty at its end. The
 * page's API request context (`page.request`) is not used: every method of it throws, so a
 * direct call cannot go round the browser's guard (the one direct read, `readGlucoseLots`, goes
 * through the page). Install first in each test: routes added later (the GET answers below)
 * run before it.
 */
async function guardWrites(page: Page): Promise<string[]> {
  const refused: string[] = []
  await page.route(
    (url) => url.pathname.startsWith('/api/'),
    (route) => {
      const request = route.request()
      const method = request.method()
      const path = new URL(request.url()).pathname
      if (method === 'GET' || (method === 'POST' && ALLOWED_POSTS.has(path))) {
        return route.fallback()
      }
      refused.push(`${method} ${path}`)
      return route.abort('blockedbyclient')
    },
  )
  const refuse = (method: string) => () => {
    throw new Error(`a11y.spec.ts is read-only: ${method} through page.request is refused.`)
  }
  Object.assign(page.request, {
    get: refuse('GET'),
    post: refuse('POST'),
    put: refuse('PUT'),
    patch: refuse('PATCH'),
    delete: refuse('DELETE'),
    head: refuse('HEAD'),
    fetch: refuse('fetch'),
  })
  return refused
}

async function signIn(page: Page, login: string, landing: Target) {
  await page.goto('/login')
  await page.getByLabel('Username').fill(login)
  await page.getByLabel('Password').fill(PASSWORD)
  await page.getByRole('button', { name: 'Sign in' }).click()
  await arrive(page, landing)
}

const main = (page: Page) => page.locator('#main-content')

/** Where a check is meant to happen: the address and the page's identity. */
interface Place {
  /** The address's path, exactly, or a pattern for one with an id in it. */
  path: string | RegExp
  /** Search parameters that must hold exactly these values (others may be present). */
  search?: Record<string, string>
  /** The page's level-1 heading: a string matches exactly. */
  heading: string | RegExp
}

/**
 * A page that shows data (or a fixed message). It must name what proves it has loaded: the
 * page-ready marker (S2.11) on pages that set it, or an element shown only in the loaded state
 * (its table's row count, its empty state, its error alert). The type requires one of them, so a
 * target that names neither does not compile.
 */
interface DataPage extends Place {
  kind: 'page'
  loaded: 'marker' | Locator
  /**
   * The state is an error, and `loaded` is its alert. Only then may the main content hold an
   * element with role "alert"; on every other page an alert means the page did not load as meant
   * (a failed request beside a message that stays, for example), and `arrive()` refuses it.
   */
  error?: true
}

/**
 * An entry form. Loaded when the check for earlier saves is over and the form is unlocked: no
 * "Checking for earlier saves…", no disabled locking fieldset, and every control named here (at
 * least one: the Test selector where the form has one, whether or not a test is chosen, and the
 * submit button where it is shown) visible and enabled.
 */
interface EntryForm extends Place {
  kind: 'form'
  controls: readonly [Locator, ...Locator[]]
  /** A message only this state of the form shows (a retired or unknown test), when it has one. */
  state?: Locator
}

/** The page a check is meant for. */
type Target = DataPage | EntryForm

function atTarget(url: URL, target: Place): boolean {
  const path =
    typeof target.path === 'string' ? url.pathname === target.path : target.path.test(url.pathname)
  return (
    path &&
    Object.entries(target.search ?? {}).every(([key, value]) => url.searchParams.get(key) === value)
  )
}

/**
 * Wait until the page is the one meant and has finished loading:
 * 1. the address: the path, and the search parameters named;
 * 2. the identity: the level-1 heading;
 * 3. loaded, by kind:
 *    - a data page: the page-ready marker, or its loaded-state element visible;
 *    - an entry form: "Checking for earlier saves…" gone, no `form > fieldset[disabled]`, and
 *      every named control visible, enabled and not `aria-disabled`;
 * 4. for every page, nothing in the main content reads "Loading…" or is busy (`aria-busy`);
 * 5. the address once more, so a late redirect is caught.
 */
async function arrive(page: Page, target: Target, timeout = PAGE_TIMEOUT) {
  const where = `${String(target.path)} ${JSON.stringify(target.search ?? {})}`
  await expect(page, `the address is ${where}`).toHaveURL((url) => atTarget(url, target), {
    timeout,
  })
  await expect(
    page.getByRole('heading', {
      level: 1,
      name: target.heading,
      exact: typeof target.heading === 'string',
    }),
  ).toBeVisible({ timeout })
  if (target.kind === 'page') {
    if (target.loaded === 'marker') {
      await expect(main(page)).toHaveAttribute('data-ready', 'true', { timeout })
    } else {
      await expect(target.loaded).toBeVisible({ timeout })
    }
    // The marker already excludes an alert; a loaded-state element does not by itself.
    if (!target.error) await expect(main(page).getByRole('alert')).toHaveCount(0, { timeout })
  } else {
    await formUnlocked(page, target, timeout)
  }
  await expect(main(page).getByText(/^Loading/)).toHaveCount(0, { timeout })
  await expect(main(page).locator('[aria-busy="true"]')).toHaveCount(0, { timeout })
  expect(atTarget(new URL(page.url()), target), `still at ${where}`).toBe(true)
  arrived.set(page, target)
}

/** The page each tab last arrived at, for the checks after an interaction on it. */
const arrived = new WeakMap<Page, Target>()

/** An entry form unlocked: the check for earlier saves over, its controls (and state) shown and enabled. */
async function formUnlocked(page: Page, target: EntryForm, timeout = PAGE_TIMEOUT) {
  await expect(main(page).getByText(/^Checking for earlier saves/)).toHaveCount(0, { timeout })
  await expect(main(page).locator('form > fieldset[disabled]')).toHaveCount(0, { timeout })
  for (const control of target.controls) {
    await expect(control).toBeVisible({ timeout })
    await expect(control).toBeEnabled({ timeout })
    await expect(control).not.toHaveAttribute('aria-disabled', 'true', { timeout })
  }
  if (target.state) await expect(target.state).toBeVisible({ timeout })
}

/**
 * After an interaction on the page `arrive()` last reached: what it opened is shown, and the page
 * is settled again: still at that address and heading, nothing in the main content loading or
 * busy, and for an entry form the form unlocked again (`formUnlocked`). The page-ready marker is
 * not asked for: an opened error summary or outcome is not the page's data, and may lift it.
 */
async function afterAction(page: Page, opened: Locator, timeout = PAGE_TIMEOUT) {
  await expect(opened).toBeVisible({ timeout })
  const target = arrived.get(page)
  expect(target, 'arrive() reached the page before this interaction').toBeDefined()
  expect(atTarget(new URL(page.url()), target!), 'still at the page interacted with').toBe(true)
  // By the element, not its role: an open modal dialog hides the page behind it, heading included,
  // from assistive technology, while it stays on screen.
  await expect(page.locator('h1').first()).toHaveText(target!.heading, { timeout })
  await expect(main(page).getByText(/^Loading/)).toHaveCount(0, { timeout })
  await expect(main(page).locator('[aria-busy="true"]')).toHaveCount(0, { timeout })
  if (target!.kind === 'form') await formUnlocked(page, target!, timeout)
}

/** A dialog settled: `opened` shown inside it, and the dialog not busy. */
async function dialogSettled(dialog: Locator, opened: Locator, timeout = PAGE_TIMEOUT) {
  await expect(dialog).toBeVisible({ timeout })
  await expect(opened).toBeVisible({ timeout })
  await expect(dialog).not.toHaveAttribute('aria-busy', 'true', { timeout })
}

/** Open `url` and wait until it is the target page, loaded. */
async function visit(page: Page, url: string, target: Target) {
  await page.goto(url)
  await arrive(page, target)
}

/** Press a form's submit button with the form incomplete: the browser lists the problems. */
async function pressIncomplete(page: Page, button: string, scope: Page | Locator = page) {
  await scope.getByRole('button', { name: button, exact: true }).click()
  const summary = scope.getByRole('region', { name: 'There is a problem' })
  await expect(summary).toBeFocused()
  await afterAction(page, summary)
}

/** The first link of a table's body. */
const firstBodyLink = (table: Locator) => table.locator('tbody').getByRole('link').first()

/** A problem answer, as the API gives one. */
function problemAnswer(route: Route, status: number, title: string) {
  return route.fulfill({
    status,
    contentType: 'application/problem+json',
    body: JSON.stringify({ type: 'about:blank', title, status }),
  })
}

/** A custom range whose last day is before its first: the picker's error summary. */
async function openCustomRangeError(page: Page) {
  await page.getByRole('button', { name: 'Custom', exact: true }).click()
  const form = page.getByRole('form', { name: 'Custom time range' })
  await form.getByLabel('From', { exact: true }).fill(guyanaDaysAgo(2))
  await form.getByLabel('To (inclusive)', { exact: true }).fill(guyanaDaysAgo(10))
  await pressIncomplete(page, 'Apply range', form)
}

/**
 * Charts with a data table, per page, at the default 30 days (EChart's "Show data table"). Asserted,
 * so a chart that loses its table, or a page that loses its charts, cannot pass unseen. The
 * Levey-Jennings and kit limit charts have none: their Readings table is always on the page.
 */
const DATA_TABLES = {
  hub: 0,
  haemChemDashboard: 4,
  serologyDashboard: 4,
  amrDashboard: 3,
  controlChart: 0,
} as const

/**
 * Open every chart's data table on the page, check the number of charts that have one, and that
 * each table's region is shown. The scan that follows sees the tables expanded.
 */
async function openDataTables(page: Page, expected: number, where: string) {
  const show = main(page).getByRole('button', { name: /^Show data table: / })
  await expect.soft(show, `${where}: charts with a data table`).toHaveCount(expected)
  const count = await show.count()
  for (let opened = 0; opened < count; opened += 1) await show.first().click()
  await expect(show).toHaveCount(0)
  await expect(main(page).getByRole('button', { name: /^Hide data table: / })).toHaveCount(count)
  const regions = main(page).getByRole('region', { name: /^Data table: / })
  await expect(regions).toHaveCount(count)
  for (const region of await regions.all()) await expect(region).toBeVisible()
  await afterAction(page, count > 0 ? regions.last() : main(page))
}

/**
 * Hover the first chart until ECharts shows its tooltip (a positioned div inside the chart area),
 * for a scan with the tooltip on screen. Fails if no position over the drawing shows one.
 */
async function showChartTooltip(page: Page) {
  const area = main(page).locator('[data-slot="chart-area"]').first()
  await area.scrollIntoViewIfNeeded()
  const box = await area.boundingBox()
  expect(box, 'the first chart is drawn').not.toBeNull()
  const tooltip = area.locator('div[style*="9999999"]')
  for (const across of [0.5, 0.35, 0.65, 0.2, 0.8, 0.45, 0.55, 0.3, 0.7]) {
    for (const down of [0.5, 0.35, 0.65, 0.25, 0.75]) {
      await page.mouse.move(box!.x + box!.width * across, box!.y + box!.height * down)
      const shown = await expect(tooltip)
        .toBeVisible({ timeout: 300 })
        .then(
          () => true,
          () => false,
        )
      if (shown) {
        await afterAction(page, tooltip)
        return
      }
    }
  }
  throw new Error('No chart tooltip appeared over the first chart.')
}

/** Each format of an open export dialog (Excel is the default, already checked). */
async function checkExportFormats(page: Page, dialog: Locator, where: string) {
  for (const [format, action] of [
    ['CSV (.csv)', 'Export to CSV'],
    ['PDF summary (.pdf)', 'Export PDF summary'],
  ] as const) {
    const radio = dialog.getByRole('radio', { name: format, exact: true })
    await radio.check()
    await expect(radio).toBeChecked()
    await dialogSettled(dialog, dialog.getByRole('button', { name: action, exact: true }))
    await check(page, `${where}, ${format}`)
  }
}

/**
 * An export dialog's outcomes, with the file request (GET /exports/{format}) answered in the
 * browser, so nothing reaches the server (a real export writes an audit row): preparing (held),
 * failed (500), too many rows (422), every slot busy (503) and downloaded (a synthetic file).
 */
async function checkExportOutcomes(page: Page, dialog: Locator, where: string) {
  let release!: () => void
  const held = new Promise<void>((resolve) => (release = resolve))
  let answer: 'held' | 'too-many' | 'busy' | 'preparing' | 'file' = 'held'
  const isExport = (url: URL) => url.pathname.startsWith('/api/v1/exports/')
  const problem = (route: Route, status: number, title: string) =>
    route.fulfill({
      status,
      contentType: 'application/problem+json',
      headers: status === 503 ? { 'Retry-After': '5' } : {},
      body: JSON.stringify({ type: 'about:blank', title, status }),
    })
  const handler = async (route: Route) => {
    if (route.request().method() !== 'GET') return route.fallback()
    if (answer === 'held') {
      await held
      return problem(route, 500, 'Internal Server Error')
    }
    if (answer === 'too-many') return problem(route, 422, 'Too many rows')
    if (answer === 'busy') return problem(route, 503, 'Every export slot is taken')
    if (answer === 'preparing') return problem(route, 503, 'Statistics are being prepared')
    return route.fulfill({
      status: 200,
      contentType: 'application/pdf',
      headers: { 'Content-Disposition': 'attachment; filename="a11y-check.pdf"' },
      body: '%PDF-1.4 synthetic',
    })
  }
  await page.route(isExport, handler)
  const status = dialog.locator('[data-slot="export-status"]')
  const choose = async (format: string) => {
    const radio = dialog.getByRole('radio', { name: format, exact: true })
    await radio.check()
    await expect(radio).toBeChecked()
  }
  // The primary button: the format's action, or Try again after a failure it can retry.
  const start = (action: string) =>
    dialog
      .getByRole('button', { name: new RegExp('^(' + action + '|Try again)$') })
      .click({ timeout: 15_000 })

  try {
    await choose('CSV (.csv)')
    await start('Export to CSV')
    await expect(status).not.toBeEmpty()
    await expect(dialog).toHaveAttribute('aria-busy', 'true')
    await expect(
      dialog.getByRole('button', { name: 'Preparing the file…', exact: true }),
    ).toBeVisible()
    await check(page, `${where}, file being prepared`)
  } finally {
    release()
  }
  await dialogSettled(dialog, dialog.getByText('The file could not be created.').first())
  await expect(dialog.getByRole('button', { name: 'Try again', exact: true })).toBeEnabled()
  await check(page, `${where}, file not created`)

  answer = 'too-many'
  await start('Export to CSV')
  await dialogSettled(dialog, dialog.getByText('Choose a shorter time range.').first())
  await check(page, `${where}, too many rows`)

  answer = 'busy'
  await choose('PDF summary (.pdf)')
  await start('Export PDF summary')
  await dialogSettled(dialog, dialog.getByText('Another export is running.').first())
  await check(page, `${where}, every export slot busy`)

  answer = 'preparing'
  await start('Export PDF summary')
  await dialogSettled(dialog, dialog.getByText('The figures are being updated.').first())
  await check(page, `${where}, statistics being prepared`)

  answer = 'file'
  await start('Export PDF summary')
  await dialogSettled(dialog, dialog.getByText('File downloaded', { exact: true }))
  await expect(dialog.getByRole('button', { name: 'Close', exact: true })).toBeEnabled()
  await check(page, `${where}, file downloaded`)
  await page.unroute(isExport, handler)
}

/** A Guyana date (yyyy-MM-dd) and 24-hour time a few minutes ago, for a QC run's time. */
function guyanaMoment(minutesAgo: number): { date: string; time: string } {
  const moment = new Date(Date.now() - minutesAgo * 60_000)
  return {
    date: new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Guyana' }).format(moment),
    time: new Intl.DateTimeFormat('en-GB', {
      timeZone: 'America/Guyana',
      hour: '2-digit',
      minute: '2-digit',
      hourCycle: 'h23',
    }).format(moment),
  }
}

/**
 * Answer one entry form's save in the browser, so its outcome can be checked without writing:
 * the operation key (POST /operations), the create (`isCreate`) refused with a 409 and `detail`
 * ("Not saved"), never answered ("Save status unknown"), or held unanswered ("Saving…") until
 * `release()` and then refused with the same 409; and the key's own read, heartbeat (204, M1.5c),
 * abandon and acknowledgement. Nothing of it reaches the server: a held create is only ever
 * fulfilled. The list of earlier saves (GET /operations) still goes to the server. Returns a
 * function that removes the answers.
 */
async function answerSaveInBrowser(
  page: Page,
  isCreate: (path: string) => boolean,
  answer: 'refused' | 'lost' | 'held',
  detail: string,
  title = 'Conflict',
) {
  const key = '0193b000-0000-7000-8000-00000000a110'
  let operation: Record<string, unknown> | null = null
  let acknowledged = false
  let createAsked = false
  let release!: () => void
  const released = new Promise<void>((resolve) => (release = resolve))
  const matches = (url: URL) =>
    url.pathname.startsWith('/api/v1/operations') || isCreate(url.pathname)
  const handler = async (route: Route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    const method = request.method()
    const now = new Date().toISOString()
    if (path === '/api/v1/operations' && method === 'POST') {
      const { kind, department } = request.postDataJSON() as { kind: string; department: string }
      operation = {
        key,
        kind,
        department,
        status: 'ISSUED',
        issuedAt: now,
        resolvedAt: null,
        acknowledgedAt: null,
        statusCode: null,
        resource: null,
        // M1.5c: issued with its lease running, as the server answers.
        active: true,
      }
      return route.fulfill({ status: 201, json: operation })
    }
    // M1.5c: the window's heartbeats for the synthetic key, answered here (204, no body).
    if (operation && path === `/api/v1/operations/${key}/heartbeat` && method === 'POST') {
      return route.fulfill({ status: 204 })
    }
    if (operation && path === `/api/v1/operations/${key}/abandon` && method === 'POST') {
      operation = { ...operation, status: 'ABANDONED', resolvedAt: now, active: false }
      return route.fulfill({ json: operation })
    }
    if (operation && path === `/api/v1/operations/${key}/ack` && method === 'POST') {
      operation = { ...operation, acknowledgedAt: now }
      acknowledged = true
      return route.fulfill({ json: operation })
    }
    if (operation && path === `/api/v1/operations/${key}` && method === 'GET') {
      return route.fulfill({ json: operation })
    }
    if (isCreate(path) && method === 'POST') {
      createAsked = true
      if (answer === 'lost') return route.abort('failed')
      if (answer === 'held') await released
      return route.fulfill({
        status: 409,
        contentType: 'application/problem+json',
        body: JSON.stringify({ type: 'about:blank', title, status: 409, detail }),
      })
    }
    return route.fallback()
  }
  await page.route(matches, handler)
  return {
    /**
     * Release a held create (refused), wait until the page has acknowledged the refused save,
     * then remove the answers.
     */
    async stop() {
      release()
      if (answer !== 'lost')
        await expect.poll(() => acknowledged, { timeout: PAGE_TIMEOUT }).toBe(true)
      await page.unroute(matches, handler)
    },
    /** Whether the page acknowledged the save (the form unlocks after it). */
    acknowledged: () => acknowledged,
    /** Whether the page has sent the create (held ones included). */
    createAsked: () => createAsked,
    /** Answer a held create with the refusal. */
    release,
  }
}

/**
 * An earlier save of `kind` in `department` that its window is still sending (M1.5d, M1.5e,
 * D158), answered in the browser so the form waits for it: the list of earlier saves
 * (GET /operations) holds it ISSUED and active; its read (GET /operations/{key}) and the
 * conditional abandon (`?ifInactive=true`) answer it the same, so the form keeps waiting; the
 * unconditional abandon ("Cancel the earlier save", or the 45 s cap) answers it ABANDONED; its
 * acknowledgement is confirmed, after which the list is empty. Nothing of it reaches the server;
 * any other write falls through to the guard. Returns its counters and a function that removes
 * the answers.
 */
async function answerWaitingInBrowser(page: Page, kind: string, department: string) {
  const key = '0193b000-0000-7000-8000-00000000a120'
  let operation = {
    key,
    kind,
    department,
    status: 'ISSUED',
    issuedAt: new Date(Date.now() - 60_000).toISOString(),
    resolvedAt: null as string | null,
    acknowledgedAt: null as string | null,
    statusCode: null,
    resource: null,
    active: true,
  }
  let conditional = 0
  let unconditional = 0
  const matches = (url: URL) =>
    url.pathname === '/api/v1/operations' || url.pathname.startsWith(`/api/v1/operations/${key}`)
  const handler = async (route: Route) => {
    const request = route.request()
    const url = new URL(request.url())
    const method = request.method()
    const now = new Date().toISOString()
    if (url.pathname === '/api/v1/operations' && method === 'GET') {
      const listed =
        operation.acknowledgedAt === null && url.searchParams.get('department') === department
      return route.fulfill({ json: listed ? [operation] : [] })
    }
    if (url.pathname === `/api/v1/operations/${key}` && method === 'GET') {
      return route.fulfill({ json: operation })
    }
    if (url.pathname === `/api/v1/operations/${key}/abandon` && method === 'POST') {
      if (url.searchParams.get('ifInactive') === 'true') {
        conditional++
        return route.fulfill({ json: operation })
      }
      unconditional++
      if (operation.status === 'ISSUED') {
        operation = { ...operation, status: 'ABANDONED', resolvedAt: now, active: false }
      }
      return route.fulfill({ json: operation })
    }
    if (url.pathname === `/api/v1/operations/${key}/ack` && method === 'POST') {
      operation = { ...operation, acknowledgedAt: now }
      return route.fulfill({ json: operation })
    }
    return route.fallback()
  }
  await page.route(matches, handler)
  return {
    /** Conditional abandons answered (still being sent). */
    conditional: () => conditional,
    /** Unconditional abandons answered. */
    unconditional: () => unconditional,
    /** Whether the page acknowledged the outcome. */
    acknowledged: () => operation.acknowledgedAt !== null,
    async stop() {
      await page.unroute(matches, handler)
    },
  }
}

/**
 * No recently cancelled save of this user (M1.6f, Amendment 8): the list a form reads when it
 * opens (`GET /operations?recentlyAbandoned=true`) is answered empty in the browser, so a press of
 * Save in a test that is not about the check goes straight to its (browser-answered) save, on any
 * stack. The shared `test` already answers it with the test's own cancellations only; this makes
 * the locking states independent of that too.
 */
async function answerNoRecentCancellations(page: Page) {
  await page.route(
    (url) =>
      url.pathname === '/api/v1/operations' && url.searchParams.get('recentlyAbandoned') === 'true',
    (route) =>
      route.request().method() === 'GET' ? route.fulfill({ json: [] }) : route.fallback(),
  )
}

/** One save the check lists (M1.6f): when it was made, and its record at its own address, or none. */
interface SyntheticLaterSave {
  savedAt: string
  record: { id: string; href: string; json: unknown } | null
}

/**
 * The check before a save that follows an earlier save that was not made (M1.6f, Amendment 8,
 * D166), answered in the browser for `kind` in `department`. The list of recently cancelled saves
 * (`GET /operations?recentlyAbandoned=true`) holds one synthetic cancelled save, so the form
 * opens armed; that save's later saves (`GET /operations/{key}/later-saves`) are `saves`, each
 * with its record answered at its own address (the record GETs) or without one (shown without
 * details), and `more` says there were more than five. The later saves can be held (the checking
 * line), failed (500: "Could not check …") or answered 404 ("Cannot show …"). Only these GETs
 * are answered; everything else goes on as before: the list of unresolved saves to the server,
 * any write to the guard. Nothing here writes. Returns its counters and controls.
 */
async function answerCheckInBrowser(page: Page, kind: string, department: string) {
  const key = '0193b000-0000-7000-8000-00000000a130'
  const cancelledAt = new Date(Date.now() - 9 * 60_000).toISOString()
  const anchor = {
    key,
    kind,
    department,
    status: 'ABANDONED',
    issuedAt: new Date(Date.now() - 10 * 60_000).toISOString(),
    resolvedAt: cancelledAt,
    acknowledgedAt: cancelledAt,
    statusCode: null,
    resource: null,
    active: false,
  }
  const later = `/api/v1/operations/${key}/later-saves`
  const saves: SyntheticLaterSave[] = []
  let more = false
  let mode: 'answer' | 'held' | 'failed' | 'missing' = 'answer'
  let releaseHeld = () => {}
  let held = Promise.resolve()
  let recentAsked = 0
  let laterAsked = 0
  const recordAt = (path: string) => saves.find((save) => save.record?.href === path)?.record
  const matches = (url: URL) =>
    (url.pathname === '/api/v1/operations' &&
      url.searchParams.get('recentlyAbandoned') === 'true') ||
    url.pathname === later ||
    recordAt(url.pathname) !== undefined
  const handler = async (route: Route) => {
    const request = route.request()
    if (request.method() !== 'GET') return route.fallback()
    const url = new URL(request.url())
    if (url.pathname === '/api/v1/operations') {
      recentAsked++
      const listed =
        url.searchParams.get('kind') === kind && url.searchParams.get('department') === department
      return route.fulfill({ json: listed ? [anchor] : [] })
    }
    if (url.pathname === later) {
      laterAsked++
      if (mode === 'held') await held
      if (mode === 'failed') return problemAnswer(route, 500, 'Internal Server Error')
      if (mode === 'missing') return problemAnswer(route, 404, 'Not Found')
      return route.fulfill({
        json: {
          saves: saves.map(({ savedAt, record }) => ({
            savedAt,
            resource: record ? { kind, id: record.id, href: record.href } : null,
          })),
          more,
        },
      })
    }
    const record = recordAt(url.pathname)
    return record ? route.fulfill({ json: record.json }) : route.fallback()
  }
  await page.route(matches, handler)
  return {
    /** The saves the next answers list; push to them before the press. */
    saves,
    setMore(value: boolean) {
      more = value
    },
    /** The next request for the later saves waits until `release()`, then is answered. */
    hold() {
      held = new Promise<void>((resolve) => (releaseHeld = resolve))
      mode = 'held'
    },
    release() {
      mode = 'answer'
      releaseHeld()
    },
    /** The next requests for the later saves fail (500). */
    fail() {
      mode = 'failed'
    },
    /** The next requests for the later saves are answered 404: the earlier save is not available. */
    missing() {
      mode = 'missing'
    },
    /** Requests for the recently cancelled saves answered. */
    recentAsked: () => recentAsked,
    /** Requests for the later saves answered (held ones included). */
    laterAsked: () => laterAsked,
    async stop() {
      mode = 'answer'
      releaseHeld()
      await page.unroute(matches, handler)
    },
  }
}

/** The waiting line of a form waiting for an earlier save (M1.5d). */
const WAITING_TEXT =
  /^An earlier save of yours, started at \d{2}:\d{2}, is still being sent\. Waiting for it…$/
/** The line under "Cancel the earlier save" (D159). */
const CANCEL_NOTE =
  'Cancelling stops the earlier save unless it has already gone through. You will be told here what happened to it.'

/** From the page start (the skip link), Tab until `target` has focus; at most 60 presses. */
async function tabTo(page: Page, target: Locator) {
  const skip = page.getByRole('link', { name: 'Skip to main content', exact: true })
  await skip.focus()
  await expect(skip).toBeFocused()
  let presses = 0
  while (presses < 60 && !(await target.evaluate((element) => element.matches(':focus')))) {
    await page.keyboard.press('Tab')
    presses++
  }
  await expect(target, 'Tab reaches it').toBeFocused()
  expect(await target.evaluate((element) => element.matches(':focus-visible'))).toBe(true)
}

/**
 * Answer every GET the predicate matches in the browser: held until released (a loading state),
 * failed (500), "Statistics are being prepared" (503), or a given JSON body. Nothing is sent to the
 * server for a failed, preparing or JSON answer; a held one goes on once released.
 */
async function answerGet(
  page: Page,
  match: (url: URL) => boolean,
  answer: 'held' | 'failed' | 'preparing' | { json: unknown },
) {
  let release!: () => void
  const held = new Promise<void>((resolve) => (release = resolve))
  const handler = async (route: Route) => {
    if (route.request().method() !== 'GET') return route.fallback()
    if (answer === 'held') {
      await held
      return route.fallback()
    }
    if (answer === 'failed') return problemAnswer(route, 500, 'Internal Server Error')
    if (answer === 'preparing') {
      return route.fulfill({
        status: 503,
        headers: { 'Retry-After': '30' },
        contentType: 'application/problem+json',
        body: JSON.stringify({
          type: 'about:blank',
          title: 'Statistics are being prepared',
          status: 503,
        }),
      })
    }
    return route.fulfill({ json: answer.json })
  }
  await page.route(match, handler)
  return {
    release,
    async stop() {
      release()
      await page.unroute(match, handler)
    },
  }
}

/** Synthetic open alerts of rejected glucose runs on a real lot, newest first; no patient, sample or facility. */
function syntheticQcAlerts(lotId: string, count: number) {
  const now = Date.now()
  return Array.from({ length: count }, (_, index) => ({
    id: `00000000-0000-7000-b000-${String(index + 1).padStart(12, '0')}`,
    createdAt: new Date(now - (index + 1) * 60_000).toISOString(),
    department: { code: 'haem-chem', name: 'Haematology/Chemistry' },
    message: 'Glucose QC run rejected by rule 1-3s',
    ruleCode: '1-3s',
    state: 'OPEN',
    acknowledgedAt: null as string | null,
    subject: {
      type: 'QC_RUN',
      runId: `00000000-0000-7000-c000-${String(index + 1).padStart(12, '0')}`,
      lotId,
      runAt: new Date(now - (index + 2) * 60_000).toISOString(),
      test: { code: 'glucose', name: 'Glucose' },
    },
  }))
}

/**
 * The alerts list (`GET /notifications`, 50 a page) and the header count answered in the browser
 * from `items` (GETs only; nothing reaches the server): answered, failed (500), or held until
 * `release()` for the requests `held` matches, then answered.
 */
async function answerAlertsInBrowser(page: Page, items: ReturnType<typeof syntheticQcAlerts>) {
  let mode: 'answer' | 'failed' | 'held' = 'answer'
  let holds: (query: URLSearchParams) => boolean = () => true
  let release: () => void = () => {}
  let held = Promise.resolve()
  let heldAsked = false
  await page.route(
    (url) => url.pathname === '/api/v1/notifications/summary',
    (route) =>
      route.request().method() === 'GET'
        ? route.fulfill({ json: { open: items.filter((item) => item.state === 'OPEN').length } })
        : route.fallback(),
  )
  await page.route(
    (url) => url.pathname === '/api/v1/notifications',
    async (route) => {
      const refused = refuseOffsetPage(route)
      if (refused) return refused
      if (route.request().method() !== 'GET') return route.fallback()
      const query = new URL(route.request().url()).searchParams
      if (mode === 'failed') return problemAnswer(route, 500, 'Internal Server Error')
      if (mode === 'held' && holds(query)) {
        heldAsked = true
        await held
      }
      const state = query.get('state') ?? 'open'
      const listed = items.filter((item) => state === 'all' || item.state === 'OPEN')
      return route.fulfill({ json: alertsPageOf(listed, query) })
    },
  )
  return {
    /** Every list request fails (500) from now on. */
    fail() {
      mode = 'failed'
    },
    /** The list requests `match` names are held from now on, until `release()`. */
    hold(match: (query: URLSearchParams) => boolean = () => true) {
      held = new Promise<void>((resolve) => (release = resolve))
      heldAsked = false
      holds = match
      mode = 'held'
    },
    /** Whether a held request has arrived since `hold()`. */
    heldAsked: () => heldAsked,
    /** Answer the held requests, and every later one. */
    release() {
      mode = 'answer'
      release()
    },
  }
}

/**
 * A state that is not the page's loaded state (a loading line, an update in progress): the address
 * and heading of `place`, and `shown`, the element only that state shows.
 */
async function inState(page: Page, place: Place, shown: Locator, timeout = PAGE_TIMEOUT) {
  await expect(page).toHaveURL((url) => atTarget(url, place), { timeout })
  await expect(page.locator('h1').first()).toHaveText(place.heading, { timeout })
  await expect(shown).toBeVisible({ timeout })
}

/** Every susceptibility row of the isolates left on "Not tested": no letter chosen (D88). */
async function expectNoLetters(isolates: Locator) {
  const rows = isolates
    .getByRole('group', { name: 'Susceptibility results' })
    .getByRole('radiogroup')
  const count = await rows.count()
  await expect(isolates.getByRole('radiogroup').getByRole('radio', { checked: true })).toHaveCount(
    count,
  )
  await expect(
    isolates.getByRole('radiogroup').getByRole('radio', { checked: true, name: 'Not tested' }),
  ).toHaveCount(count)
}

/** The landing pages. */
const HUB: DataPage = { kind: 'page', path: '/hub', heading: 'Director hub', loaded: 'marker' }
const dashboard = (code: string, name: string): DataPage => ({
  path: `/d/${code}`,
  heading: `${name} dashboard`,
  kind: 'page',
  loaded: 'marker',
})
const HAEM_CHEM_DASHBOARD = dashboard('haem-chem', 'Haematology/Chemistry')
const SEROLOGY_DASHBOARD = dashboard('serology', 'Serology')
const MICRO_DASHBOARD = dashboard('micro', 'Microbiology')
const results = (code: string): Target => ({
  path: `/d/${code}/results`,
  heading: 'Results',
  kind: 'page',
  loaded: 'marker',
})
/** A result page, loaded once its Result and Sample sections are shown (and nothing "Loading…"). */
const resultPage = (page: Page, code: string): Target => ({
  kind: 'page',
  path: new RegExp(`^/d/${code}/results/${UUID}$`),
  heading: / result$/,
  loaded: main(page).getByRole('region', { name: 'Sample', exact: true }),
})
/** "Page not found" in the shell: its way home is its loaded state. */
const NOT_FOUND = (page: Page, path: string): Target => ({
  kind: 'page',
  path,
  heading: 'Page not found',
  loaded: main(page).getByRole('link', { name: 'Go to the home page', exact: true }),
})

/** A button of the main content, by its exact name. */
const button = (page: Page, name: string) => main(page).getByRole('button', { name, exact: true })
/** The entry forms' test selector. */
const testList = (page: Page) => main(page).getByRole('combobox', { name: 'Test', exact: true })

/** Result entry: the test selector always (chosen or not), and Save result once a test is. */
const resultEntry = (page: Page, code: string, test?: string): EntryForm => ({
  kind: 'form',
  path: `/d/${code}/results/new`,
  ...(test ? { search: { test } } : {}),
  heading: 'Enter result',
  controls: test ? [testList(page), button(page, 'Save result')] : [testList(page)],
})
/** QC entry: the test selector, the first control of the test's form, and Save QC run. */
const qcEntry = (page: Page, code: string, test: string, firstControl: Locator): Target => ({
  kind: 'form',
  path: `/d/${code}/qc/new`,
  search: { test },
  heading: 'Enter QC run',
  controls: [testList(page), firstControl, button(page, 'Save QC run')],
})
/** Sample registration (no test selector): its first field and Register sample. */
const sampleRegistration = (page: Page, code: string): EntryForm => ({
  kind: 'form',
  path: `/d/${code}/samples/new`,
  heading: 'Register sample',
  controls: [
    main(page).getByRole('textbox', { name: 'Accession number', exact: true }),
    button(page, 'Register sample'),
  ],
})
/**
 * A synthetic Haem/Chem sample for the result form's lookup, answered in the browser (the lookup
 * never reaches the server). Returns a function that removes the answer.
 */
async function answerLookupInBrowser(page: Page) {
  const isLookup = (url: URL) => url.pathname === '/api/v1/samples/lookup'
  await page.route(isLookup, (route) => {
    const received = new Date(Date.now() - 2 * 3_600_000).toISOString()
    return route.fulfill({
      json: {
        id: '0193a1b2-0000-7000-8000-00000000a111',
        accessionNo: 'NPHRL-261118-0001',
        department: 'haem-chem',
        patientCode: 'P-7F3K9Q',
        sex: 'F',
        ageBand: '25-34',
        region: 4,
        priority: 'ROUTINE',
        receivedAt: received,
        collectedAt: null,
        facility: null,
        createdAt: received,
      },
    })
  })
  return () => page.unroute(isLookup)
}

/**
 * The three entry forms that lock while a save is on its way and while the check for earlier
 * saves runs (D125, D126), as `haemchem.entry` sees them: where each is, its submit button, its
 * create request and a refusal for it, and how to fill it so it can be sent (returns a function
 * that removes anything the filling answered in the browser).
 */
function lockingForms(page: Page) {
  return [
    {
      name: 'result entry, glucose',
      url: '/d/haem-chem/results/new?test=glucose',
      target: resultEntry(page, 'haem-chem', 'glucose'),
      submit: 'Save result',
      isCreate: (path: string) => path === '/api/v1/results',
      refusal: 'This result could not be saved. Check the sample and try again.',
      async fill() {
        const stopLookup = await answerLookupInBrowser(page)
        await main(page)
          .getByRole('textbox', { name: 'Accession number' })
          .fill('NPHRL-261118-0001')
        await button(page, 'Find sample').click()
        await afterAction(page, main(page).getByRole('group', { name: 'Sample found' }))
        await main(page).getByRole('textbox', { name: 'Glucose (mmol/L)' }).fill('5.5')
        return stopLookup
      },
    },
    {
      name: 'sample registration',
      url: '/d/haem-chem/samples/new',
      target: sampleRegistration(page, 'haem-chem'),
      submit: 'Register sample',
      isCreate: (path: string) => path === '/api/v1/samples',
      refusal:
        'This accession number is already registered. Check the number, or leave it empty to have one generated.',
      async fill() {
        await fillSampleRegistration(page)
        return async () => {}
      },
    },
    {
      name: 'QC entry, glucose',
      url: '/d/haem-chem/qc/new?test=glucose',
      target: qcEntry(
        page,
        'haem-chem',
        'glucose',
        main(page).getByRole('textbox', { name: 'Level 1 (mmol/L)' }),
      ),
      submit: 'Save QC run',
      isCreate: (path: string) => path === '/api/v1/qc/runs',
      refusal: 'This test is no longer in use. Choose another test.',
      async fill() {
        const moment = guyanaMoment(5)
        await main(page)
          .getByLabel(/^Date of the run/)
          .fill(moment.date)
        await main(page)
          .getByRole('textbox', { name: 'Time of the run (24-hour, Guyana time)' })
          .fill(moment.time)
        await main(page).getByRole('textbox', { name: 'Level 1 (mmol/L)' }).fill('5.00')
        await main(page).getByRole('textbox', { name: 'Level 2 (mmol/L)' }).fill('15.0')
        return async () => {}
      },
    },
  ] as const
}

/** Haem/Chem sample registration filled so it can be sent (accession number left to be generated). */
async function fillSampleRegistration(page: Page) {
  await main(page).getByRole('radio', { name: 'Female', exact: true }).check()
  await main(page).getByRole('combobox', { name: 'Age band' }).selectOption('25-34')
  await main(page).getByRole('combobox', { name: 'Region' }).selectOption('4')
}

/** The entry form's locking fieldset, disabled: nothing in the form can take focus. */
const lockedFieldset = (page: Page) => main(page).locator('form > fieldset[disabled]')

/** From the page start (the skip link is the first tab stop), Tab until the main content has focus. */
async function tabToMain(page: Page) {
  const skip = page.getByRole('link', { name: 'Skip to main content', exact: true })
  await skip.focus()
  await expect(skip).toBeFocused()
  let presses = 0
  while (presses < 30 && !(await main(page).evaluate((element) => element.matches(':focus')))) {
    await page.keyboard.press('Tab')
    presses++
  }
  await expect(main(page), 'Tab reaches #main-content').toBeFocused()
}

/** The focus token (--focus, #1F6FEB) as a screenshot pixel. */
const FOCUS_COLOUR = 'rgb(31, 111, 235)'

/**
 * The colour actually painted on screen at points along the main content's four edges, on both
 * pixel rows (or columns) of a 2px ring drawn inside the edge: at 2%, 25%, 50%, 75% and 98% of
 * each edge. Read from a screenshot of the window, so whatever is painted on top counts (a
 * sticky bar, a table header, a chart), unlike a style or a hit test. The screenshot is decoded
 * on a blank page of the same browser, which sends no request.
 */
async function ringPixels(page: Page) {
  const box = (await main(page).boundingBox())!
  const scale = await page.evaluate(() => window.devicePixelRatio)
  const left = Math.round(box.x * scale)
  const top = Math.round(box.y * scale)
  const right = Math.round((box.x + box.width) * scale)
  const bottom = Math.round((box.y + box.height) * scale)
  const along = (from: number, to: number) =>
    [0.02, 0.25, 0.5, 0.75, 0.98].map((fraction) => Math.round(from + (to - from) * fraction))
  const points: { edge: string; x: number; y: number }[] = []
  for (const inside of [0, 1]) {
    for (const x of along(left, right)) {
      points.push({ edge: 'top', x, y: top + inside })
      points.push({ edge: 'bottom', x, y: bottom - 1 - inside })
    }
    for (const y of along(top, bottom)) {
      points.push({ edge: 'left', x: left + inside, y })
      points.push({ edge: 'right', x: right - 1 - inside, y })
    }
  }
  const png = (await page.screenshot({ animations: 'disabled', caret: 'hide' })).toString('base64')
  const reader = await page.context().newPage()
  try {
    return await reader.evaluate(
      async ({ png, points }) => {
        const image = new Image()
        image.src = `data:image/png;base64,${png}`
        await image.decode()
        const canvas = document.createElement('canvas')
        canvas.width = image.width
        canvas.height = image.height
        const context = canvas.getContext('2d')!
        context.drawImage(image, 0, 0)
        return points.map((point) => {
          const [r, g, b] = context.getImageData(point.x, point.y, 1, 1).data
          return { ...point, colour: `rgb(${r}, ${g}, ${b})` }
        })
      },
      { png, points },
    )
  } finally {
    await reader.close()
  }
}

/**
 * Microbiology's QC addresses (M1.7, C7): no QC is configured there, so each gives "Page not
 * found" in the shell, as the navigation (which has no QC link there) already implies.
 */
const MICRO_QC_ADDRESSES = ['/d/micro/qc', '/d/micro/qc/new'] as const

/** Haem/Chem's QC runs list: loaded when its row count is shown. */
const haemChemQc = (page: Page): Target => ({
  kind: 'page',
  path: '/d/haem-chem/qc',
  heading: 'Quality control',
  loaded: main(page).getByText(/^Showing /),
})

test.describe('accessibility on every route (S3.6)', () => {
  test.describe.configure({ timeout: 300_000 })

  test('signed out: sign-in page and its error summary; the readiness check refuses a wrong page', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    const signInPage: Target = {
      kind: 'form',
      path: '/login',
      heading: 'Sign in',
      controls: [
        page.getByLabel('Username', { exact: true }),
        page.getByRole('button', { name: 'Sign in', exact: true }),
      ],
    }
    await visit(page, '/login', signInPage)
    // The helper's own check: another address, or another heading, is not the page meant.
    await expect(arrive(page, { ...signInPage, path: '/hub' }, 1_000)).rejects.toThrow()
    await expect(
      arrive(page, { ...signInPage, search: { redirect: '/hub' } }, 1_000),
    ).rejects.toThrow()
    await expect(arrive(page, { ...signInPage, heading: 'Sign' }, 1_000)).rejects.toThrow()
    // The guard's own check: a write from the page is stopped before it leaves, named by
    // method and path; page.request refuses one at once.
    const outcome = await page.evaluate(() =>
      fetch('/api/v1/a11y-guard-check', { method: 'POST' }).then(
        () => 'sent',
        () => 'stopped',
      ),
    )
    expect(outcome).toBe('stopped')
    expect(refused.splice(0)).toEqual(['POST /api/v1/a11y-guard-check'])
    expect(() => page.request.post('/api/v1/a11y-guard-check')).toThrow(/read-only/)
    await check(page, 'sign-in')
    await pressIncomplete(page, 'Sign in')
    await check(page, 'sign-in, error summary')
    await visit(page, '/login?reason=session-ended', {
      ...signInPage,
      search: { reason: 'session-ended' },
    })
    await expect(main(page).getByText('Your session has ended. Sign in again.')).toBeVisible()
    await check(page, 'sign-in, session ended')
    expect(refused).toEqual([])
  })

  test('readiness self-tests: a held check for earlier saves never passes', async ({ page }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'micro.entry', MICRO_DASHBOARD)

    // The check for earlier saves (GET /operations) held: an entry form is not ready, with no
    // test chosen and with one, until the answer arrives.
    const isRecovery = (url: URL) => url.pathname === '/api/v1/operations'
    for (const [url, target] of [
      ['/d/micro/results/new', resultEntry(page, 'micro')],
      ['/d/micro/results/new?test=culture', resultEntry(page, 'micro', 'culture')],
    ] as const) {
      let release!: () => void
      const held = new Promise<void>((resolve) => (release = resolve))
      let asked = false
      await page.route(isRecovery, async (route) => {
        if (route.request().method() === 'GET') {
          asked = true
          await held
        }
        return route.fallback()
      })
      await page.goto(url)
      await expect.poll(() => asked, { timeout: PAGE_TIMEOUT }).toBe(true)
      await expect(arrive(page, target, 3_000), `${url} while the check is held`).rejects.toThrow()
      release()
      await arrive(page, target)
      await page.unroute(isRecovery)
    }
    expect(refused).toEqual([])
  })

  // Until M1.7 this half ran on Microbiology's QC address, whose loaded state was its empty list;
  // that address is "Page not found" now (C7), so it runs on Haem/Chem's QC runs list instead,
  // with the same three checks: being prepared and failing never pass, loaded passes.
  test('readiness self-tests: QC being prepared or failing never passes (Haem/Chem QC runs, M1.7)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'haemchem.entry', HAEM_CHEM_DASHBOARD)

    // QC "being prepared" (503) and failing (500): neither is its loaded state.
    const isRuns = (url: URL) => url.pathname === '/api/v1/qc/runs'
    await page.route(isRuns, (route) => {
      const refused = refuseOffsetPage(route)
      if (refused) return refused
      return route.request().method() === 'GET'
        ? route.fulfill({
            status: 503,
            headers: { 'Retry-After': '30' },
            contentType: 'application/problem+json',
            body: JSON.stringify({
              type: 'https://nphrl.moh.gov.gy/problems/qc-preparing',
              title: 'QC results are being prepared',
              status: 503,
            }),
          })
        : route.fallback()
    })
    await page.goto('/d/haem-chem/qc')
    await expect(
      main(page)
        .getByText(/being prepared/)
        .first(),
    ).toBeVisible({
      timeout: PAGE_TIMEOUT,
    })
    await expect(arrive(page, haemChemQc(page), 3_000), 'QC being prepared').rejects.toThrow()
    await page.unroute(isRuns)

    await page.route(isRuns, (route) => {
      const refused = refuseOffsetPage(route)
      if (refused) return refused
      return route.request().method() === 'GET'
        ? problemAnswer(route, 500, 'Internal Server Error')
        : route.fallback()
    })
    await page.goto('/d/haem-chem/qc')
    await expect(main(page).getByRole('alert')).toContainText('QC runs could not be loaded.', {
      timeout: PAGE_TIMEOUT,
    })
    await expect(arrive(page, haemChemQc(page), 3_000), 'QC failing').rejects.toThrow()
    await page.unroute(isRuns)

    await page.goto('/d/haem-chem/qc')
    await arrive(page, haemChemQc(page))
    expect(refused).toEqual([])
  })

  test('Director: hub, departments, alerts, audit log and its error summary, dashboards, results and QC of every department', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'director', HUB)
    await openDataTables(page, DATA_TABLES.hub, 'Director hub')
    await check(page, 'Director hub')

    await visit(page, '/departments', {
      kind: 'page',
      path: '/departments',
      heading: 'Departments',
      loaded: main(page).getByRole('heading', { level: 2, name: 'Microbiology', exact: true }),
    })
    await check(page, 'departments')
    // The department groups of the navigation start closed here; every one opened.
    await openAllNavGroups(page)
    await afterAction(page, page.getByRole('navigation', { name: 'Main navigation' }))
    await check(page, 'departments, every navigation group open')

    await visit(page, '/alerts', {
      path: '/alerts',
      heading: 'Alerts',
      kind: 'page',
      loaded: 'marker',
    })
    await check(page, 'alerts (as seeded)')

    const audit: Target = {
      path: '/admin/audit',
      heading: 'Audit log',
      kind: 'page',
      loaded: page.getByText(/^Showing /),
    }
    await visit(page, '/admin/audit', audit)
    await check(page, 'audit log')
    const filters = page.getByRole('form', { name: 'Audit log filters' })
    await filters.getByLabel('From', { exact: true }).fill(guyanaDaysAgo(2))
    await filters.getByLabel('To', { exact: true }).fill(guyanaDaysAgo(10))
    await pressIncomplete(page, 'Apply filters', filters)
    await check(page, 'audit log, filters error summary')

    await visit(page, '/d/serology', SEROLOGY_DASHBOARD)
    await check(page, 'Serology dashboard (Director)')

    await visit(page, '/d/micro', MICRO_DASHBOARD)
    await check(page, 'Microbiology dashboard (Director)')

    await visit(page, '/d/micro/results', results('micro'))
    await check(page, 'Microbiology results (Director)')

    await visit(page, '/d/haem-chem/qc', {
      path: '/d/haem-chem/qc',
      heading: 'Quality control',
      kind: 'page',
      loaded: page.getByText(/^Showing /),
    })
    await check(page, 'Haem/Chem QC runs (Director)')
    expect(refused).toEqual([])
  })

  test('Director: the alerts list with rows (answered in the browser)', async ({ page }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'director', HUB)
    // A real glucose level 1 lot, so the row names its level and links to a real chart.
    const lots = (await readGlucoseLots(page)) as { id: string; level: number | null }[]
    const lot = lots.find((candidate) => candidate.level === 1)
    expect(lot, 'a glucose level 1 lot').toBeDefined()
    const now = Date.now()
    const at = (minutes: number) => new Date(now - minutes * 60_000).toISOString()
    const id = (n: number) => `00000000-0000-7000-b000-${String(n).padStart(12, '0')}`
    const items = [
      {
        id: id(1),
        createdAt: at(2),
        department: { code: 'micro', name: 'Microbiology' },
        message: 'CRE detected in a culture',
        ruleCode: 'CRE',
        state: 'OPEN',
        acknowledgedAt: null,
        subject: {
          type: 'RESULT',
          resultId: id(11),
          test: { code: 'culture', name: 'Culture' },
        },
      },
      {
        id: id(2),
        createdAt: at(5),
        department: { code: 'haem-chem', name: 'Haematology/Chemistry' },
        message: 'Glucose QC run rejected by rule 1-3s',
        ruleCode: '1-3s',
        state: 'OPEN',
        acknowledgedAt: null,
        subject: {
          type: 'QC_RUN',
          runId: id(12),
          lotId: lot!.id,
          runAt: at(7),
          test: { code: 'glucose', name: 'Glucose' },
        },
      },
      {
        id: id(3),
        createdAt: at(90),
        department: { code: 'haem-chem', name: 'Haematology/Chemistry' },
        message: 'Glucose QC run rejected by rule 2-2s',
        ruleCode: '2-2s',
        state: 'ACKNOWLEDGED',
        acknowledgedAt: at(60),
        subject: {
          type: 'QC_RUN',
          runId: id(13),
          lotId: lot!.id,
          runAt: at(92),
          test: { code: 'glucose', name: 'Glucose' },
        },
      },
    ]
    await page.route(
      (url) => url.pathname === '/api/v1/notifications/summary',
      (route) =>
        route.request().method() === 'GET'
          ? route.fulfill({ json: { open: items.filter((item) => item.state === 'OPEN').length } })
          : route.fallback(),
    )
    await page.route(
      (url) => url.pathname === '/api/v1/notifications',
      (route) => {
        const refused = refuseOffsetPage(route)
        if (refused) return refused
        if (route.request().method() !== 'GET') return route.fallback()
        const state = new URL(route.request().url()).searchParams.get('state') ?? 'open'
        const listed = items.filter((item) => state === 'all' || item.state === 'OPEN')
        return route.fulfill({
          json: {
            items: listed,
            size: 50,
            totalItems: listed.length,
            nextCursor: null,
            previousCursor: null,
          },
        })
      },
    )
    await visit(page, '/alerts', {
      path: '/alerts',
      heading: 'Alerts',
      kind: 'page',
      loaded: 'marker',
    })
    await expect(main(page).locator('tbody tr')).toHaveCount(2)
    await check(page, 'alerts, open, with rows')
    await visit(page, '/alerts?state=all', {
      path: '/alerts',
      search: { state: 'all' },
      heading: 'Alerts',
      kind: 'page',
      loaded: 'marker',
    })
    await expect(main(page).locator('tbody tr')).toHaveCount(3)
    await check(page, 'alerts, all, with rows')

    // Acknowledging an open alert, answered in the browser: refused once, then confirmed.
    let acknowledgeFails = true
    const isAcknowledge = (url: URL) =>
      /^\/api\/v1\/notifications\/[^/]+\/acknowledge$/.test(url.pathname)
    await page.route(isAcknowledge, (route) => {
      if (route.request().method() !== 'POST') return route.fallback()
      if (acknowledgeFails) return problemAnswer(route, 500, 'Internal Server Error')
      const id = new URL(route.request().url()).pathname.split('/')[4]
      const item = items.find((candidate) => candidate.id === id)!
      Object.assign(item, { state: 'ACKNOWLEDGED', acknowledgedAt: new Date().toISOString() })
      return route.fulfill({ json: item })
    })
    await visit(page, '/alerts', {
      path: '/alerts',
      heading: 'Alerts',
      kind: 'page',
      loaded: 'marker',
    })
    await main(page)
      .getByRole('button', { name: /^Acknowledge: / })
      .first()
      .click()
    // The refusal shown, the list as it was (no refresh), nothing loading or busy.
    await afterAction(
      page,
      main(page)
        .getByText(/^The alert could not be acknowledged: /)
        .first(),
    )
    await check(page, 'alerts, acknowledgement refused')
    acknowledgeFails = false
    await main(page)
      .getByRole('button', { name: /^Acknowledge: / })
      .first()
      .click()
    // The confirmation shown and the list read again (no longer busy).
    await afterAction(
      page,
      main(page)
        .locator('[data-slot="acknowledge-outcome"]')
        .getByText(/^Alert acknowledged: /),
    )
    await check(page, 'alerts, acknowledged')
    await page.unroute(isAcknowledge)
    expect(refused).toEqual([])
  })

  test('Admin: hub, and a department the Admin may not open', async ({ page }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'admin', HUB)
    await check(page, 'Director hub (Admin)')
    // Microbiology is restricted (D54): for the Admin its address looks like an unknown one.
    await visit(page, '/d/micro', NOT_FOUND(page, '/d/micro'))
    await check(page, 'forbidden department (Admin)')
    expect(refused).toEqual([])
  })

  test('haemchem.head: dashboard with the export dialog and the custom range error summary, results, result page, QC runs and chart, alerts', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'haemchem.head', HAEM_CHEM_DASHBOARD)
    await check(page, 'Haem/Chem dashboard')
    await openDataTables(page, DATA_TABLES.haemChemDashboard, 'Haem/Chem dashboard')
    await check(page, 'Haem/Chem dashboard, data tables open')
    await showChartTooltip(page)
    await check(page, 'Haem/Chem dashboard, chart tooltip shown')
    await page.mouse.move(0, 0)

    await page.getByRole('button', { name: 'Export', exact: true }).click()
    const exportDialog = page.getByRole('dialog', { name: 'Export results' })
    await dialogSettled(exportDialog, exportDialog.getByRole('button', { name: 'Export to Excel' }))
    await check(page, 'Haem/Chem dashboard, export dialog')
    await checkExportFormats(page, exportDialog, 'Haem/Chem dashboard, export dialog')
    await checkExportOutcomes(page, exportDialog, 'Haem/Chem dashboard, export dialog')
    await page.keyboard.press('Escape')
    await expect(exportDialog).toBeHidden()

    await openCustomRangeError(page)
    expect(atTarget(new URL(page.url()), HAEM_CHEM_DASHBOARD)).toBe(true)
    await check(page, 'Haem/Chem dashboard, custom range error summary')

    await visit(page, '/d/haem-chem/results', results('haem-chem'))
    await check(page, 'Haem/Chem results')
    await openCustomRangeError(page)
    await check(page, 'Haem/Chem results, custom range error summary')
    await visit(page, '/d/haem-chem/results', results('haem-chem'))
    await firstBodyLink(main(page).getByRole('table')).click()
    await arrive(page, resultPage(page, 'haem-chem'))
    await check(page, 'Haem/Chem result page')

    await visit(page, '/d/haem-chem/qc?test=glucose', {
      path: '/d/haem-chem/qc',
      search: { test: 'glucose' },
      heading: 'Quality control',
      kind: 'page',
      loaded: page.getByText(/^Showing /),
    })
    await check(page, 'Haem/Chem QC runs')
    await main(page)
      .getByRole('link', { name: /^Level 2 chart: Glucose, run / })
      .first()
      .click()
    await arrive(page, {
      path: new RegExp(`^/d/haem-chem/qc/${UUID}$`),
      heading: 'Glucose level 2',
      kind: 'page',
      loaded: 'marker',
    })
    await openDataTables(page, DATA_TABLES.controlChart, 'Levey-Jennings chart')
    await expect(main(page).getByRole('table').first()).toBeVisible()
    await check(page, 'Levey-Jennings chart')

    await visit(page, '/alerts', {
      path: '/alerts',
      heading: 'Alerts',
      kind: 'page',
      loaded: 'marker',
    })
    await check(page, 'alerts (lab head, as seeded)')
    expect(refused).toEqual([])
  })

  test('haemchem.entry: result entry, sample registration and QC entry with their error summaries; pages it may not open', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await answerNoRecentCancellations(page)
    await signIn(page, 'haemchem.entry', HAEM_CHEM_DASHBOARD)
    await expect(page.getByRole('button', { name: 'Export', exact: true })).toHaveCount(0)
    await check(page, 'Haem/Chem dashboard (data entry: entry actions, no export)')

    await visit(page, '/d/haem-chem/results/new', resultEntry(page, 'haem-chem'))
    await check(page, 'result entry, no test chosen')
    await visit(
      page,
      '/d/haem-chem/results/new?test=glucose',
      resultEntry(page, 'haem-chem', 'glucose'),
    )
    await check(page, 'result entry, glucose')
    await pressIncomplete(page, 'Save result')
    await check(page, 'result entry, glucose, error summary')
    // A synthetic sample found and a save refused, both answered in the browser.
    const isLookup = (url: URL) => url.pathname === '/api/v1/samples/lookup'
    await page.route(isLookup, (route) => {
      const received = new Date(Date.now() - 2 * 3_600_000).toISOString()
      return route.fulfill({
        json: {
          id: '0193a1b2-0000-7000-8000-00000000a111',
          accessionNo: 'NPHRL-261118-0001',
          department: 'haem-chem',
          patientCode: 'P-7F3K9Q',
          sex: 'F',
          ageBand: '25-34',
          region: 4,
          priority: 'ROUTINE',
          receivedAt: received,
          collectedAt: null,
          facility: null,
          createdAt: received,
        },
      })
    })
    const resultAnswers = await answerSaveInBrowser(
      page,
      (path) => path === '/api/v1/results',
      'refused',
      'This result could not be saved. Check the sample and try again.',
    )
    await main(page).getByRole('textbox', { name: 'Accession number' }).fill('NPHRL-261118-0001')
    await button(page, 'Find sample').click()
    await afterAction(page, main(page).getByRole('group', { name: 'Sample found' }))
    const glucose = main(page).getByRole('textbox', { name: 'Glucose (mmol/L)' })
    await glucose.fill('7.2')
    await afterAction(page, main(page).getByText('Above reference range', { exact: true }))
    await check(page, 'result entry, a value above the reference range')
    await glucose.fill('30')
    await afterAction(page, main(page).getByText('Above critical limit', { exact: true }))
    await check(page, 'result entry, a value above the critical limit')
    await glucose.fill('5.5')
    await button(page, 'Save result').click()
    await expect(
      main(page)
        .getByText(/^Not saved/)
        .first(),
    ).toBeVisible()
    await expect.poll(resultAnswers.acknowledged, { timeout: PAGE_TIMEOUT }).toBe(true)
    await arrive(page, resultEntry(page, 'haem-chem', 'glucose'))
    await check(page, 'result entry, glucose, not saved')
    await resultAnswers.stop()
    await page.unroute(isLookup)

    await visit(page, '/d/haem-chem/samples/new', sampleRegistration(page, 'haem-chem'))
    await check(page, 'sample registration')
    await pressIncomplete(page, 'Register sample')
    await check(page, 'sample registration, error summary')
    const isSampleCreate = (path: string) => path === '/api/v1/samples'
    const sampleAnswers = await answerSaveInBrowser(
      page,
      isSampleCreate,
      'refused',
      'This accession number is already registered. Check the number, or leave it empty to have one generated.',
    )
    await main(page).getByRole('radio', { name: 'Female', exact: true }).check()
    await main(page).getByRole('combobox', { name: 'Age band' }).selectOption('25-34')
    await main(page).getByRole('combobox', { name: 'Region' }).selectOption('4')
    await button(page, 'Register sample').click()
    await expect(
      main(page)
        .getByText(/^Not saved/)
        .first(),
    ).toBeVisible()
    await expect.poll(sampleAnswers.acknowledged, { timeout: PAGE_TIMEOUT }).toBe(true)
    await arrive(page, sampleRegistration(page, 'haem-chem'))
    await check(page, 'sample registration, not saved')
    await sampleAnswers.stop()

    await visit(
      page,
      '/d/haem-chem/qc/new?test=glucose',
      qcEntry(
        page,
        'haem-chem',
        'glucose',
        main(page).getByRole('textbox', { name: 'Level 1 (mmol/L)' }),
      ),
    )
    await check(page, 'QC entry, glucose')
    await pressIncomplete(page, 'Save QC run')
    await check(page, 'QC entry, glucose, error summary')
    const runAnswers = await answerSaveInBrowser(
      page,
      (path) => path === '/api/v1/qc/runs',
      'refused',
      'This test is no longer in use. Choose another test.',
    )
    const moment = guyanaMoment(5)
    await main(page)
      .getByLabel(/^Date of the run/)
      .fill(moment.date)
    await main(page)
      .getByRole('textbox', { name: 'Time of the run (24-hour, Guyana time)' })
      .fill(moment.time)
    await main(page).getByRole('textbox', { name: 'Level 1 (mmol/L)' }).fill('5.00')
    await main(page).getByRole('textbox', { name: 'Level 2 (mmol/L)' }).fill('15.0')
    await button(page, 'Save QC run').click()
    await expect(
      main(page)
        .getByText(/^Not saved/)
        .first(),
    ).toBeVisible()
    await expect.poll(runAnswers.acknowledged, { timeout: PAGE_TIMEOUT }).toBe(true)
    await arrive(
      page,
      qcEntry(
        page,
        'haem-chem',
        'glucose',
        main(page).getByRole('textbox', { name: 'Level 1 (mmol/L)' }),
      ),
    )
    await check(page, 'QC entry, glucose, not saved')
    await runAnswers.stop()

    // A registration whose answer never comes: "Save status unknown" (retried by the page, never
    // answered; the answers stay until the test ends).
    await visit(page, '/d/haem-chem/samples/new', sampleRegistration(page, 'haem-chem'))
    await answerSaveInBrowser(page, (path) => path === '/api/v1/samples', 'lost', '')
    await main(page).getByRole('radio', { name: 'Female', exact: true }).check()
    await main(page).getByRole('combobox', { name: 'Age band' }).selectOption('25-34')
    await main(page).getByRole('combobox', { name: 'Region' }).selectOption('4')
    await button(page, 'Register sample').click()
    // The form stays locked by design while the outcome is unknown: the panel, its retry, and
    // nothing else still loading.
    const unknown = main(page).getByRole('region', { name: 'Save status unknown' })
    await expect(unknown).toBeVisible({ timeout: PAGE_TIMEOUT })
    await expect(unknown.getByRole('button')).toBeEnabled()
    await expect(main(page).getByText(/^Loading/)).toHaveCount(0)
    await check(page, 'sample registration, save status unknown')

    // Alerts are for lab heads and the Director: the address looks like an unknown one.
    await visit(page, '/alerts', NOT_FOUND(page, '/alerts'))
    await check(page, 'forbidden page (alerts for data entry)')
    await visit(page, '/no-such-page', NOT_FOUND(page, '/no-such-page'))
    await check(page, 'unknown address (signed in)')
    expect(refused).toEqual([])
  })

  test('serology.head: dashboard, results, result page, QC runs, corrective-action dialog and its error summary, kit limit chart', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'serology.head', SEROLOGY_DASHBOARD)
    await check(page, 'Serology dashboard')
    await openDataTables(page, DATA_TABLES.serologyDashboard, 'Serology dashboard')
    await check(page, 'Serology dashboard, data tables open')

    await visit(page, '/d/serology/results', results('serology'))
    await check(page, 'Serology results')
    await firstBodyLink(main(page).getByRole('table')).click()
    await arrive(page, resultPage(page, 'serology'))
    await check(page, 'Serology result page')

    // The seeded HIV Ag/Ab ELISA run whose review is open (qc.spec.ts).
    await visit(page, '/d/serology/qc?test=hiv_elisa&review=open', {
      path: '/d/serology/qc',
      search: { test: 'hiv_elisa', review: 'open' },
      heading: 'Quality control',
      kind: 'page',
      loaded: page.getByText(/^Showing /),
    })
    await check(page, 'Serology QC runs, review open')
    await main(page)
      .getByRole('button', { name: /^Record corrective action: / })
      .first()
      .click()
    const dialog = page.getByRole('dialog', { name: 'Record corrective action' })
    await dialogSettled(dialog, dialog.getByRole('textbox'))
    const recordButton = dialog.getByRole('button', {
      name: 'Record corrective action',
      exact: true,
    })
    await expect(recordButton).toBeEnabled()
    await expect(recordButton).not.toHaveAttribute('aria-disabled', 'true')
    await check(page, 'corrective-action dialog')
    await pressIncomplete(page, 'Record corrective action', dialog)
    await check(page, 'corrective-action dialog, error summary')
    const isAction = (path: string) => /^\/api\/v1\/qc\/runs\/[^/]+\/corrective-actions$/.test(path)
    const record = () =>
      dialog.getByRole('button', { name: 'Record corrective action', exact: true })
    const closeButton = dialog.getByRole('button', { name: /^(Cancel|Close)$/ })
    // Refused for another reason: "Not saved", the form editable again, both buttons active.
    const refusedAction = await answerSaveInBrowser(
      page,
      isAction,
      'refused',
      'This action could not be recorded. Try again.',
    )
    await dialog
      .getByRole('textbox')
      .fill('Recalibrated the analyser and repeated the run; within limits (synthetic).')
    await record().click()
    await expect(dialog.getByText(/^Not saved/).first()).toBeVisible()
    await expect.poll(refusedAction.acknowledged, { timeout: PAGE_TIMEOUT }).toBe(true)
    await expect(dialog.getByRole('textbox')).toBeEditable()
    await expect(record()).not.toHaveAttribute('aria-disabled', 'true')
    await expect(closeButton).not.toHaveAttribute('aria-disabled', 'true')
    await dialogSettled(dialog, record())
    await check(page, 'corrective-action dialog, not saved')
    await refusedAction.stop()
    // Refused because the review was closed meanwhile: what to do instead, no Record button.
    const closedReview = await answerSaveInBrowser(
      page,
      isAction,
      'refused',
      'Only a rejected run with an open review can be closed.',
      'Review not open',
    )
    await record().click()
    await expect(
      dialog
        .getByText(
          'This run’s review has already been closed. Close this window to see the updated list.',
        )
        .first(),
    ).toBeVisible()
    await expect.poll(closedReview.acknowledged, { timeout: PAGE_TIMEOUT }).toBe(true)
    await expect(record()).toHaveCount(0)
    await expect(closeButton).toBeEnabled()
    await expect(closeButton).not.toHaveAttribute('aria-disabled', 'true')
    await dialogSettled(dialog, closeButton)
    await check(page, 'corrective-action dialog, review closed meanwhile')
    await closedReview.stop()
    await page.keyboard.press('Escape')
    await expect(dialog).toBeHidden()

    await main(page)
      .getByRole('link', { name: / chart: HIV Ag\/Ab ELISA, run / })
      .first()
      .click()
    await arrive(page, {
      path: new RegExp(`^/d/serology/qc/${UUID}$`),
      heading: /^HIV Ag\/Ab ELISA /,
      kind: 'page',
      loaded: 'marker',
    })
    await openDataTables(page, DATA_TABLES.controlChart, 'kit limit chart')
    await expect(main(page).getByRole('table').first()).toBeVisible()
    await check(page, 'kit limit chart')
    expect(refused).toEqual([])
  })

  test('serology.entry: QC entry with kit and limit controls, and result entry, each with its error summary', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'serology.entry', SEROLOGY_DASHBOARD)
    await visit(
      page,
      '/d/serology/qc/new?test=dengue_igm',
      qcEntry(
        page,
        'serology',
        'dengue_igm',
        // The control's fieldset: disabled while the form is locked.
        main(page).getByRole('group', { name: /^Positive control/ }),
      ),
    )
    await check(page, 'QC entry, kit controls')
    await pressIncomplete(page, 'Save QC run')
    await check(page, 'QC entry, kit controls, error summary')

    await visit(
      page,
      '/d/serology/qc/new?test=hiv_elisa',
      qcEntry(
        page,
        'serology',
        'hiv_elisa',
        main(page).getByRole('textbox', { name: /OD/ }).first(),
      ),
    )
    await check(page, 'QC entry, limit controls')
    await pressIncomplete(page, 'Save QC run')
    await check(page, 'QC entry, limit controls, error summary')

    await visit(
      page,
      '/d/serology/results/new?test=dengue_igm',
      resultEntry(page, 'serology', 'dengue_igm'),
    )
    await check(page, 'result entry, Dengue IgM ELISA')
    await pressIncomplete(page, 'Save result')
    await check(page, 'result entry, Dengue IgM ELISA, error summary')
    expect(refused).toEqual([])
  })

  test('micro.head: AMR dashboard and cultures export dialog, results, culture page, QC addresses not found (M1.7)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'micro.head', MICRO_DASHBOARD)
    await check(page, 'Microbiology dashboard')
    await openDataTables(page, DATA_TABLES.amrDashboard, 'Microbiology dashboard')
    await check(page, 'Microbiology dashboard, data tables open')
    // The other tabs of its two tab sets, each with its tables open (the tabs live in the address).
    const tabs: Record<string, string>[] = [
      { resistance: 'cre' },
      { resistance: 'mrsa' },
      { specimen: 'blood' },
      { specimen: 'urine' },
    ]
    for (const search of tabs) {
      const query = new URLSearchParams(search).toString()
      await visit(page, `/d/micro?${query}`, { ...MICRO_DASHBOARD, search })
      await openDataTables(page, DATA_TABLES.amrDashboard, `Microbiology dashboard, ${query}`)
      await check(page, `Microbiology dashboard, ${query}, data tables open`)
    }
    await visit(page, '/d/micro', MICRO_DASHBOARD)

    await page.getByRole('button', { name: 'Export', exact: true }).click()
    const exportDialog = page.getByRole('dialog', { name: 'Export cultures' })
    await dialogSettled(exportDialog, exportDialog.getByRole('button', { name: 'Export to Excel' }))
    await check(page, 'Microbiology dashboard, export dialog')
    await checkExportFormats(page, exportDialog, 'Microbiology dashboard, export dialog')
    await page.keyboard.press('Escape')
    await expect(exportDialog).toBeHidden()

    await visit(page, '/d/micro/results', results('micro'))
    await check(page, 'Microbiology results')
    await firstBodyLink(main(page).getByRole('table')).click()
    await arrive(page, resultPage(page, 'micro'))
    await check(page, 'culture result page')

    // No QC configured: not in the navigation, and by address "Page not found" in the shell (M1.7),
    // with nothing asked of QC.
    const qcReads: string[] = []
    const isQc = (url: URL) => url.pathname.startsWith('/api/v1/qc/')
    await page.route(isQc, (route) => {
      qcReads.push(new URL(route.request().url()).pathname)
      return route.fallback()
    })
    for (const path of MICRO_QC_ADDRESSES) {
      await visit(page, path, NOT_FOUND(page, path))
      await expect(
        main(page).getByText('Check the web address, or go to the home page.'),
      ).toBeVisible()
      await check(page, `Microbiology QC address ${path}, not found`)
    }
    await page.unroute(isQc)
    expect(qcReads).toEqual([])
    expect(refused).toEqual([])
  })

  test('micro.entry: culture entry with an isolate shown, and sample registration with a facility, each with its error summary', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'micro.entry', MICRO_DASHBOARD)
    const culture = resultEntry(page, 'micro', 'culture')
    await visit(page, '/d/micro/results/new?test=culture', culture)
    await check(page, 'culture entry')
    await pressIncomplete(page, 'Save result')
    await check(page, 'culture entry, error summary')

    // An isolate: its organism, the screen, its phenotypes and its susceptibility rows. No sample
    // is found and no letter is chosen, so nothing names a facility and nothing can be saved (D88).
    await page.getByRole('radio', { name: 'Organism isolated', exact: true }).check()
    const isolates = page.getByRole('region', { name: 'Isolates' })
    const first = isolates.getByRole('group', { name: 'Isolate 1' })
    await first.getByRole('combobox', { name: 'Organism' }).selectOption('ESCHERICHIA_COLI')
    await first.getByRole('checkbox', { name: 'Resistance screen complete' }).check()
    await expect(
      first.getByRole('group', { name: 'Resistance phenotypes detected' }).getByRole('checkbox'),
    ).not.toHaveCount(0)
    const rows = first
      .getByRole('group', { name: 'Susceptibility results' })
      .getByRole('radiogroup')
    await expect(rows).not.toHaveCount(0)
    // Every row stays on its default, "Not tested": no letter is chosen.
    const rowCount = await rows.count()
    await expect(first.getByRole('radio', { checked: true })).toHaveCount(rowCount)
    await expect(first.getByRole('radio', { checked: true, name: 'Not tested' })).toHaveCount(
      rowCount,
    )
    await page.getByRole('button', { name: 'Add isolate', exact: true }).click()
    await afterAction(page, isolates.getByRole('group', { name: 'Isolate 2' }))
    await check(page, 'culture entry, isolates with phenotypes and susceptibility rows')
    await pressIncomplete(page, 'Save result')
    await check(page, 'culture entry, isolates, error summary')

    // Isolate 2 before its organism: the screen ticked, nothing to list yet.
    const second = isolates.getByRole('group', { name: 'Isolate 2' })
    await second.getByRole('checkbox', { name: 'Resistance screen complete' }).check()
    await afterAction(page, second.getByText('Choose the organism first.').first())
    await expectNoLetters(isolates)
    await check(page, 'culture entry, an isolate without its organism')

    // Each other organism group: its phenotype checkboxes and its antibiotic panel (or none).
    for (const [organism, label] of [
      ['PSEUDOMONAS_AERUGINOSA', 'Pseudomonas aeruginosa'],
      ['ACINETOBACTER_BAUMANNII', 'Acinetobacter baumannii complex'],
      ['STAPHYLOCOCCUS_AUREUS', 'Staphylococcus aureus'],
      ['ENTEROCOCCUS_FAECALIS', 'Enterococcus faecalis'],
    ] as const) {
      await second.getByRole('combobox', { name: 'Organism' }).selectOption(organism)
      await afterAction(
        page,
        second
          .getByRole('group', { name: 'Resistance phenotypes detected' })
          .getByRole('checkbox')
          .first(),
      )
      await expect(
        second
          .getByRole('group', { name: 'Susceptibility results' })
          .getByRole('radiogroup')
          .first(),
      ).toBeVisible()
      await expectNoLetters(isolates)
      await check(page, `culture entry, ${label}: phenotypes and panel`)
    }
    // An organism with no phenotype and no panel.
    await second.getByRole('combobox', { name: 'Organism' }).selectOption('CANDIDA_ALBICANS')
    await afterAction(page, second.getByText('None of these apply to Candida albicans.'))
    await expect(second.locator('[data-slot="susceptibility-empty"]')).toBeVisible()
    await expectNoLetters(isolates)
    await check(page, 'culture entry, Candida albicans: no phenotype, no panel')

    // A ticked phenotype that stops applying when the organism changes: kept, with a note.
    await first.getByRole('checkbox', { name: /^ESBL/ }).check()
    await first.getByRole('combobox', { name: 'Organism' }).selectOption('STAPHYLOCOCCUS_AUREUS')
    await afterAction(page, first.locator('[data-slot="kept-note"]'))
    await expect(first.locator('[data-slot="kept-note"]')).not.toBeEmpty()
    await expectNoLetters(isolates)
    await check(page, 'culture entry, a phenotype kept after an organism change')

    // Three isolates: the limit, and the note in place of Add isolate.
    await page.getByRole('button', { name: 'Add isolate', exact: true }).click()
    await afterAction(page, isolates.locator('[data-slot="group-full"]'))
    await expect(page.getByRole('button', { name: 'Add isolate', exact: true })).toHaveCount(0)
    await expectNoLetters(isolates)
    await check(page, 'culture entry, three isolates (the limit)')

    // Another culture result: the isolates switched off but kept, with the note that says so.
    await page.getByRole('radio', { name: 'No growth', exact: true }).check()
    const kept = page.locator('[data-slot="group-status"]')
    await afterAction(page, kept)
    await expect(kept).not.toBeEmpty()
    await expect(isolates.getByRole('group', { name: 'Isolate 1' })).toHaveCount(0)
    await check(page, 'culture entry, isolates switched off and kept')

    // Another specimen: the field for which one, switched on.
    await page.getByRole('radio', { name: 'Other', exact: true }).check()
    await afterAction(page, page.getByRole('radio', { name: 'Other', exact: true }))
    await check(page, 'culture entry, another specimen')

    await visit(page, '/d/micro/samples/new', sampleRegistration(page, 'micro'))
    await check(page, 'sample registration with a facility')
    await pressIncomplete(page, 'Register sample')
    await check(page, 'sample registration with a facility, error summary')
    expect(refused).toEqual([])
  })

  test('states reached only through an address, Serology: a test the department never had, a retired test', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'serology.entry', SEROLOGY_DASHBOARD)

    // The results list asked for a code Serology never had: all tests, said so, the code dropped.
    // The notice stays when the results fail too, so it is no proof of loaded: the marker is
    // (the rows of all tests on screen), and the notice is asserted beside it.
    const unknownTest: Target = {
      kind: 'page',
      path: '/d/serology/results',
      heading: 'Results',
      loaded: 'marker',
    }
    const unknownTestNotice = main(page).getByText('No test with that code. Showing all tests.', {
      exact: true,
    })
    // Self-test: the notice with the results failing is not the loaded page.
    const isResults = (url: URL) => url.pathname === '/api/v1/results'
    await page.route(isResults, (route) => {
      const refused = refuseOffsetPage(route)
      if (refused) return refused
      return route.request().method() === 'GET'
        ? problemAnswer(route, 500, 'Internal Server Error')
        : route.fallback()
    })
    await page.goto('/d/serology/results?test=glucose')
    await expect(main(page).getByRole('alert')).toContainText('Results could not be loaded.', {
      timeout: PAGE_TIMEOUT,
    })
    await expect(unknownTestNotice).toBeVisible()
    await expect(arrive(page, unknownTest, 3_000), 'the notice beside a failure').rejects.toThrow()
    await expect(
      arrive(page, { ...unknownTest, loaded: unknownTestNotice }, 3_000),
      'the notice as the proof, beside a failure',
    ).rejects.toThrow()
    await page.unroute(isResults)

    await visit(page, '/d/serology/results?test=glucose', unknownTest)
    await expect(unknownTestNotice).toBeVisible()
    expect(new URL(page.url()).searchParams.has('test')).toBe(false)
    await check(page, 'results, no test with that code')

    // A retired test in the address: offered in the list as "(no longer offered)". The seed
    // enters none (S2.15), so the page shows its empty state for the filter.
    await visit(page, '/d/serology/results?test=dengue_ns1&range=year', {
      kind: 'page',
      path: '/d/serology/results',
      search: { test: 'dengue_ns1', range: 'year' },
      heading: 'Results',
      loaded: main(page).getByRole('heading', {
        level: 2,
        name: 'No results match these filters.',
        exact: true,
      }),
    })
    await expect(main(page).getByRole('combobox', { name: 'Test', exact: true })).toHaveValue(
      'dengue_ns1',
    )
    await check(page, 'results of a retired test')

    // Result entry for a retired test: no form, a way back to the tests in use.
    await visit(page, '/d/serology/results/new?test=dengue_ns1', {
      ...resultEntry(page, 'serology'),
      search: { test: 'dengue_ns1' },
      state: main(page).getByText('This test is no longer offered.', { exact: true }),
    })
    await expect(button(page, 'Save result')).toHaveCount(0)
    await check(page, 'result entry, a retired test')

    // Result entry for a code Serology never had.
    await visit(page, '/d/serology/results/new?test=glucose', {
      ...resultEntry(page, 'serology'),
      search: { test: 'glucose' },
      state: main(page).getByText(
        'Serology has no test with that code. Choose a test from the list.',
        { exact: true },
      ),
    })
    await check(page, 'result entry, no test with that code')
    expect(refused).toEqual([])
  })

  test('states reached only through an address: a page past the end of the results, the QC runs and the audit log', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'director', HUB)
    // Each list by cursor (M1.14, M1.15): a synthetic position after the oldest row, answered with no rows.
    const summarySlot: Record<string, string> = {
      '/d/haem-chem/results': 'results-summary',
      '/d/haem-chem/qc': 'qc-summary',
      '/admin/audit': 'audit-summary',
    }
    const apiPath: Record<string, string> = {
      '/d/haem-chem/results': '/api/v1/results',
      '/d/haem-chem/qc': '/api/v1/qc/runs',
      '/admin/audit': '/api/v1/audit-events',
    }
    for (const [path, heading] of [
      ['/d/haem-chem/results', 'Results'],
      ['/d/haem-chem/qc', 'Quality control'],
      ['/admin/audit', 'Audit log'],
    ] as const) {
      await visit(page, `${path}?cursor=${PAST_THE_END}&row=51`, {
        kind: 'page',
        path,
        search: { cursor: PAST_THE_END },
        heading,
        loaded: main(page).getByRole('heading', {
          level: 2,
          name: 'No more records.',
          exact: true,
        }),
      })
      await expect(
        main(page).getByRole('link', { name: 'Go to the first page', exact: true }),
      ).toBeVisible()
      await check(page, `${path}, a cursor past the end`)
      // The link goes with the empty state: keyboard focus moves to the first page's row count,
      // never the page body (M1-U6 browser review). With the first page held for two seconds, the
      // focused element read every 250 ms is never the body (Amendment 12, Change 2).
      const hold = await holdList(
        page,
        (url) => url.pathname === apiPath[path] && !url.searchParams.has('cursor'),
      )
      const readings = await focusWhileHeld(
        page,
        hold,
        main(page).getByRole('link', { name: 'Go to the first page', exact: true }),
      )
      expect(readings).toHaveLength(9)
      expect(readings).not.toContain('body')
      expect(new Set(readings)).toEqual(new Set(['A:Go to the first page']))
      await expect(main(page).locator(`[data-slot="${summarySlot[path]}"]`)).toBeFocused()
    }
    expect(refused).toEqual([])
  })

  test('the pager: the first, a middle and the last page of the results, the QC runs, the audit log and the alerts (M1.16a)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'director', HUB)
    const lots = (await readGlucoseLots(page)) as { id: string; level: number | null }[]
    const lotId = lots.find((candidate) => candidate.level === 1)!.id
    const now = Date.now()
    // The audit log and the alerts are answered in the browser: 120 synthetic records each, a
    // minute apart, paged by cursor as the API pages them (support/alertPages.ts). Results and QC
    // runs come from the seed. No patient, sample or facility in any of them.
    const minuteAgo = (index: number) => new Date(now - (index + 1) * 60_000).toISOString()
    const auditRecords = Array.from({ length: 120 }, (_, index) => ({
      id: `00000000-0000-7000-d000-${String(index + 1).padStart(12, '0')}`,
      createdAt: minuteAgo(index),
      occurredAt: minuteAgo(index),
      actor: 'haemchem.entry',
      actorKind: 'USER',
      action: 'RESULT_RECORDED',
      entityType: 'RESULT',
      department: { code: 'haem-chem', name: 'Haematology/Chemistry' },
    }))
    const alerts = Array.from({ length: 120 }, (_, index) => ({
      id: `00000000-0000-7000-b000-${String(index + 1).padStart(12, '0')}`,
      createdAt: minuteAgo(index),
      department: { code: 'haem-chem', name: 'Haematology/Chemistry' },
      message: 'Glucose QC run rejected by rule 1-3s',
      ruleCode: '1-3s',
      state: 'OPEN',
      acknowledgedAt: null,
      subject: {
        type: 'QC_RUN',
        runId: `00000000-0000-7000-c000-${String(index + 1).padStart(12, '0')}`,
        lotId,
        runAt: minuteAgo(index + 1),
        test: { code: 'glucose', name: 'Glucose' },
      },
    }))
    await page.route(
      (url) => url.pathname === '/api/v1/audit-events',
      (route) => {
        const refused = refuseOffsetPage(route)
        if (refused) return refused
        return route.request().method() === 'GET'
          ? route.fulfill({
              json: {
                ...alertsPageOf(auditRecords, new URL(route.request().url()).searchParams),
                departments: [{ code: 'haem-chem', name: 'Haematology/Chemistry' }],
              },
            })
          : route.fallback()
      },
    )
    await page.route(
      (url) => url.pathname === '/api/v1/notifications/summary',
      (route) =>
        route.request().method() === 'GET'
          ? route.fulfill({ json: { open: alerts.length } })
          : route.fallback(),
    )
    await page.route(
      (url) => url.pathname === '/api/v1/notifications',
      (route) => {
        const refused = refuseOffsetPage(route)
        if (refused) return refused
        return route.request().method() === 'GET'
          ? route.fulfill({
              json: alertsPageOf(alerts, new URL(route.request().url()).searchParams),
            })
          : route.fallback()
      },
    )

    for (const screen of [
      {
        path: '/d/haem-chem/results',
        search: '?test=glucose&range=30d&size=50',
        heading: 'Results',
        slot: 'results-summary',
      },
      {
        path: '/d/haem-chem/qc',
        search: '?test=glucose&size=50',
        heading: 'Quality control',
        slot: 'qc-summary',
      },
      { path: '/admin/audit', search: '', heading: 'Audit log', slot: 'audit-summary' },
      { path: '/alerts', search: '', heading: 'Alerts', slot: 'alerts-summary' },
    ] as const) {
      const summary = main(page).locator(`[data-slot="${screen.slot}"]`)
      const target: DataPage = {
        kind: 'page',
        path: screen.path,
        heading: screen.heading,
        loaded: summary,
      }
      const next = main(page)
        .getByRole('navigation', { name: 'Pages' })
        .getByRole('link', { name: 'Next page', exact: true })
      /** Press Next page and wait for the page after this one: its row in the address, loaded. */
      const stepOn = async () => {
        const shown = /^Showing [\d,]+ to ([\d,]+) of /.exec((await summary.textContent()) ?? '')
        expect(shown, `${screen.path}: a summary with positions`).not.toBeNull()
        const start = Number(shown![1]!.replace(/,/g, '')) + 1
        await next.click()
        await arrive(page, { ...target, search: { row: String(start) } })
        await expect(summary).toHaveText(
          new RegExp(`^Showing ${start.toLocaleString('en-GB')} to `),
        )
      }

      await visit(page, `${screen.path}${screen.search}`, target)
      await expect(summary).toHaveText(/^Showing 1 to /)
      await check(page, `${screen.path}, the first of several pages`)
      await stepOn()
      // A middle page: a page before it and a page after it.
      await expect(next).not.toHaveAttribute('aria-disabled', 'true')
      await check(page, `${screen.path}, a middle page`)
      for (let steps = 0; (await next.getAttribute('aria-disabled')) !== 'true'; steps += 1) {
        expect(steps, `${screen.path}: the last page within 60 steps`).toBeLessThan(60)
        await stepOn()
      }
      await check(page, `${screen.path}, the last page`)
    }
    expect(refused).toEqual([])
  })

  test('"Go to the first page" to a first page with no rows: focus on its empty state’s heading, on each screen (M1.16a)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'director', HUB)
    // Every list answered in the browser with no rows, with a cursor or without: the cursor page
    // says "No more records."; the first page has no rows either.
    const none = {
      items: [],
      size: 50,
      totalItems: 0,
      nextCursor: null,
      previousCursor: null,
    }
    for (const path of [
      '/api/v1/results',
      '/api/v1/qc/runs',
      '/api/v1/audit-events',
      '/api/v1/notifications',
    ]) {
      await page.route(
        (url) => url.pathname === path,
        (route) => {
          const refused = refuseOffsetPage(route)
          if (refused) return refused
          return route.request().method() === 'GET'
            ? route.fulfill({
                // The audit log's answer also lists the departments for its filter.
                json: path === '/api/v1/audit-events' ? { ...none, departments: [] } : none,
              })
            : route.fallback()
        },
      )
    }
    await page.route(
      (url) => url.pathname === '/api/v1/notifications/summary',
      (route) =>
        route.request().method() === 'GET'
          ? route.fulfill({ json: { open: 0 } })
          : route.fallback(),
    )
    for (const [path, heading, empty] of [
      ['/d/haem-chem/results', 'Results', /^No results in .+ yet\.$/],
      ['/d/haem-chem/qc', 'Quality control', /^No QC runs in .+ yet\.$/],
      ['/admin/audit', 'Audit log', /^No audit records yet\.$/],
      ['/alerts', 'Alerts', /^No open alerts\.$/],
    ] as const) {
      await visit(page, `${path}?cursor=${PAST_THE_END}&row=51`, {
        kind: 'page',
        path,
        search: { cursor: PAST_THE_END },
        heading,
        loaded: main(page).getByRole('heading', {
          level: 2,
          name: 'No more records.',
          exact: true,
        }),
      })
      await main(page).getByRole('link', { name: 'Go to the first page', exact: true }).click()
      const title = main(page).getByRole('heading', { level: 2, name: empty })
      await arrive(page, { kind: 'page', path, heading, loaded: title })
      await expect(page).not.toHaveURL(/[?&](cursor|row)=/)
      // The link went with "No more records."; focus is on the heading in its place, never the body.
      await expect(title).toBeFocused()
      await expect(title).toHaveAttribute('tabindex', '-1')
      expect(await page.evaluate(() => document.activeElement === document.body)).toBe(false)
      await check(page, `${path}, the first page with no rows after "Go to the first page"`)
    }
    expect(refused).toEqual([])
  })

  test('states reached only through an address, Microbiology: an unknown facility, and an export refused for its facility', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'micro.head', MICRO_DASHBOARD)

    // A facility code that is not on the list.
    await visit(page, '/d/micro?facility=XYZ', {
      kind: 'page',
      path: '/d/micro',
      search: { facility: 'XYZ' },
      heading: 'Microbiology dashboard',
      loaded: main(page).getByRole('heading', {
        level: 2,
        name: 'Facility not found',
        exact: true,
      }),
    })
    await check(page, 'Microbiology dashboard, unknown facility')
    await page.getByRole('button', { name: 'Export', exact: true }).click()
    const blockedDialog = page.getByRole('dialog', { name: 'Export cultures' })
    await dialogSettled(blockedDialog, blockedDialog.getByText('Facility not found').first())
    await expect(
      blockedDialog.getByRole('button', { name: 'Export to Excel', exact: true }),
    ).toHaveAttribute('aria-disabled', 'true')
    await check(page, 'cultures export dialog on a page whose facility is not found')
    await page.keyboard.press('Escape')
    await expect(blockedDialog).toBeHidden()

    // A listed facility whose export the server answers "Facility not found." (answered in the
    // browser: the facility was removed after the page loaded).
    await visit(page, '/d/micro?facility=NARH', {
      ...MICRO_DASHBOARD,
      search: { facility: 'NARH' },
    })
    const isExport = (url: URL) => url.pathname.startsWith('/api/v1/exports/')
    await page.route(isExport, (route) =>
      route.request().method() === 'GET'
        ? route.fulfill({
            status: 404,
            contentType: 'application/problem+json',
            body: JSON.stringify({
              type: 'about:blank',
              title: 'Not Found',
              status: 404,
              detail: 'Facility not found.',
            }),
          })
        : route.fallback(),
    )
    await page.getByRole('button', { name: 'Export', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: 'Export cultures' })
    await expect(dialog).toBeVisible()
    await dialog
      .getByRole('button', { name: 'Export to Excel', exact: true })
      .click({ timeout: 15_000 })
    await expect(dialog.getByText('Facility not found').first()).toBeVisible()
    await check(page, 'cultures export dialog, facility not found')
    await page.unroute(isExport)
    expect(refused).toEqual([])
  })

  test('states answered in the browser: the Haem/Chem dashboard and its charts', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    // Chart code that cannot be loaded, before the browser has it (a fresh context).
    const isChartCode = (url: URL) => /\/assets\/EChart-[^/]+\.js$/.test(url.pathname)
    await page.route(isChartCode, (route) => route.abort('failed'))
    await signIn(page, 'haemchem.head', {
      ...HAEM_CHEM_DASHBOARD,
      loaded: main(page).getByText('The chart could not be loaded.', { exact: true }).first(),
    })
    await expect(button(page, 'Reload the page').first()).toBeVisible()
    await check(page, 'Haem/Chem dashboard, chart code not loaded')
    await page.unroute(isChartCode)

    const dashboardApi = (url: URL) => url.pathname === '/api/v1/departments/haem-chem/dashboard'
    let answer = await answerGet(page, dashboardApi, 'preparing')
    await visit(page, '/d/haem-chem', {
      ...HAEM_CHEM_DASHBOARD,
      loaded: main(page).getByText('Statistics are being prepared', { exact: true }),
    })
    await check(page, 'Haem/Chem dashboard, statistics being prepared')
    await answer.stop()

    answer = await answerGet(page, dashboardApi, 'failed')
    await visit(page, '/d/haem-chem', {
      ...HAEM_CHEM_DASHBOARD,
      loaded: main(page)
        .getByRole('alert')
        .filter({ hasText: 'The dashboard could not be loaded.' }),
      error: true,
    })
    await check(page, 'Haem/Chem dashboard, not loaded')
    await answer.stop()

    answer = await answerGet(page, dashboardApi, 'held')
    await page.goto('/d/haem-chem')
    await inState(page, HAEM_CHEM_DASHBOARD, main(page).getByText('Loading the dashboard…'))
    await check(page, 'Haem/Chem dashboard, loading')
    await answer.stop()
    await arrive(page, HAEM_CHEM_DASHBOARD)

    // The next range on its way: the figures on screen kept, busy, and named as the old ones.
    answer = await answerGet(page, dashboardApi, 'held')
    await page.getByRole('button', { name: '90 days', exact: true }).click()
    await inState(
      page,
      { ...HAEM_CHEM_DASHBOARD, search: { range: '90d' } },
      main(page).locator('[data-slot="dashboard-figures"][data-updating="true"]'),
    )
    await check(page, 'Haem/Chem dashboard, updating to another range')
    await answer.stop()
    await arrive(page, { ...HAEM_CHEM_DASHBOARD, search: { range: '90d' } })

    // The charts' second requests (comparison, 90th percentile): on their way, then failed.
    const metricsApi = (url: URL) => url.pathname.startsWith('/api/v1/metrics/')
    answer = await answerGet(page, metricsApi, 'held')
    await page.goto('/d/haem-chem')
    await inState(page, HAEM_CHEM_DASHBOARD, main(page).getByText('Loading the chart…').first())
    await check(page, 'Haem/Chem dashboard, charts loading')
    await answer.stop()
    answer = await answerGet(page, metricsApi, 'failed')
    await visit(page, '/d/haem-chem', {
      ...HAEM_CHEM_DASHBOARD,
      loaded: main(page).getByText(
        'The 90th percentile could not be loaded, so only the median is shown.',
        { exact: true },
      ),
    })
    await expect(
      main(page).getByText(
        'The comparison period could not be loaded, so only this period is shown.',
        { exact: true },
      ),
    ).toBeVisible()
    await check(page, 'Haem/Chem dashboard, second requests failed')
    await answer.stop()

    // Ranges whose figures read differently: 7 days (weekly charts in words), this year (part
    // weeks), and a month before any data (every empty state).
    const ranges: Record<string, string>[] = [
      { range: '7d' },
      { range: 'year' },
      { range: 'custom', from: '2001-01-01', to: '2001-01-31' },
    ]
    for (const search of ranges) {
      const query = new URLSearchParams(search).toString()
      await visit(page, `/d/haem-chem?${query}`, { ...HAEM_CHEM_DASHBOARD, search })
      await check(page, `Haem/Chem dashboard, ${query}`)
    }
    expect(refused).toEqual([])
  })

  test('states answered in the browser: the Microbiology dashboard', async ({ page }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'micro.head', MICRO_DASHBOARD)
    const dashboardApi = (url: URL) => url.pathname === '/api/v1/departments/micro/dashboard'
    let answer = await answerGet(page, dashboardApi, 'preparing')
    await visit(page, '/d/micro', {
      ...MICRO_DASHBOARD,
      loaded: main(page).getByText('Statistics are being prepared', { exact: true }),
    })
    await check(page, 'Microbiology dashboard, statistics being prepared')
    await answer.stop()

    answer = await answerGet(page, dashboardApi, 'failed')
    await visit(page, '/d/micro', {
      ...MICRO_DASHBOARD,
      loaded: main(page)
        .getByRole('alert')
        .filter({ hasText: 'The dashboard could not be loaded.' }),
      error: true,
    })
    await check(page, 'Microbiology dashboard, not loaded')
    await answer.stop()

    answer = await answerGet(page, dashboardApi, 'held')
    await page.goto('/d/micro')
    await inState(page, MICRO_DASHBOARD, main(page).getByText('Loading the dashboard…'))
    await check(page, 'Microbiology dashboard, loading')
    await answer.stop()
    await arrive(page, MICRO_DASHBOARD)

    answer = await answerGet(page, dashboardApi, 'held')
    await page.getByRole('button', { name: '90 days', exact: true }).click()
    await inState(
      page,
      { ...MICRO_DASHBOARD, search: { range: '90d' } },
      main(page).locator('[aria-busy="true"]').first(),
    )
    await check(page, 'Microbiology dashboard, updating to another range')
    await answer.stop()
    await arrive(page, { ...MICRO_DASHBOARD, search: { range: '90d' } })

    // Its charts, tables and antibiogram: on their way, then failed (each with Try again).
    const amrMetrics = (url: URL) => url.pathname.startsWith('/api/v1/metrics/amr.')
    answer = await answerGet(page, amrMetrics, 'held')
    await page.goto('/d/micro')
    await inState(page, MICRO_DASHBOARD, main(page).getByText('Loading the tables…'))
    await expect(main(page).getByText('Loading the chart…').first()).toBeVisible()
    await expect(main(page).getByText('Loading the table…').first()).toBeVisible()
    await check(page, 'Microbiology dashboard, charts and tables loading')
    await answer.stop()
    answer = await answerGet(page, amrMetrics, 'failed')
    await visit(page, '/d/micro', {
      ...MICRO_DASHBOARD,
      loaded: main(page)
        .getByRole('button', { name: /^Try again: / })
        .first(),
    })
    await expect(
      main(page)
        .getByText(/^The (chart|table|tables) could not be loaded\.$/)
        .first(),
    ).toBeVisible()
    await check(page, 'Microbiology dashboard, charts and tables not loaded')
    await answer.stop()

    // The facility list not loaded: every facility is still offered, and the filter says so.
    answer = await answerGet(page, (url) => url.pathname === '/api/v1/facilities', 'failed')
    await visit(page, '/d/micro', {
      ...MICRO_DASHBOARD,
      loaded: main(page).getByText(
        'The facility list could not be loaded. Reload the page to try again.',
        { exact: true },
      ),
    })
    await check(page, 'Microbiology dashboard, facility list not loaded')
    await answer.stop()

    // A facility chosen (its contamination tile with the all-facilities figure), 7 days, and a
    // month before any data.
    const ranges: Record<string, string>[] = [
      { facility: 'NARH' },
      { range: '7d' },
      { range: 'custom', from: '2001-01-01', to: '2001-01-31' },
    ]
    for (const search of ranges) {
      const query = new URLSearchParams(search).toString()
      await visit(page, `/d/micro?${query}`, { ...MICRO_DASHBOARD, search })
      await check(page, `Microbiology dashboard, ${query}`)
    }
    expect(refused).toEqual([])
  })

  test('states answered in the browser: the Director hub', async ({ page }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'director', HUB)
    const hubApi = (url: URL) => url.pathname === '/api/v1/hub'
    let answer = await answerGet(page, hubApi, 'preparing')
    await visit(page, '/hub', {
      ...HUB,
      loaded: main(page).getByText('Statistics are being prepared', { exact: true }),
    })
    await check(page, 'Director hub, statistics being prepared')
    await answer.stop()

    answer = await answerGet(page, hubApi, 'failed')
    await visit(page, '/hub', {
      ...HUB,
      loaded: main(page).getByRole('alert').filter({ hasText: 'The figures could not be loaded.' }),
      error: true,
    })
    await check(page, 'Director hub, not loaded')
    await answer.stop()

    answer = await answerGet(page, hubApi, 'held')
    await page.goto('/hub')
    await inState(page, HUB, main(page).getByText('Loading the figures…'))
    await check(page, 'Director hub, loading')
    await answer.stop()
    await arrive(page, HUB)

    answer = await answerGet(page, hubApi, 'held')
    await page.getByRole('button', { name: '90 days', exact: true }).click()
    await inState(
      page,
      { ...HUB, search: { range: '90d' } },
      main(page).locator('[aria-busy="true"]').first(),
    )
    await check(page, 'Director hub, updating to another range')
    await answer.stop()
    await arrive(page, { ...HUB, search: { range: '90d' } })

    const ranges: Record<string, string>[] = [
      { range: '7d' },
      { range: 'custom', from: '2001-01-01', to: '2001-01-31' },
    ]
    for (const search of ranges) {
      const query = new URLSearchParams(search).toString()
      await visit(page, `/hub?${query}`, { ...HUB, search })
      await check(page, `Director hub, ${query}`)
    }
    expect(refused).toEqual([])
  })

  test('states answered in the browser: the alerts page', async ({ page }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'director', HUB)
    const lots = (await readGlucoseLots(page)) as { id: string; level: number | null }[]
    const lotId = lots.find((candidate) => candidate.level === 1)!.id
    const now = Date.now()
    /** Synthetic rejected glucose runs' alerts, newest first; no patient, sample or facility. */
    const alertsOf = (count: number) =>
      Array.from({ length: count }, (_, index) => ({
        id: `00000000-0000-7000-b000-${String(index + 1).padStart(12, '0')}`,
        createdAt: new Date(now - (index + 1) * 60_000).toISOString(),
        department: { code: 'haem-chem', name: 'Haematology/Chemistry' },
        message: 'Glucose QC run rejected by rule 1-3s',
        ruleCode: '1-3s',
        state: 'OPEN',
        acknowledgedAt: null as string | null,
        subject: {
          type: 'QC_RUN',
          runId: `00000000-0000-7000-c000-${String(index + 1).padStart(12, '0')}`,
          lotId,
          runAt: new Date(now - (index + 2) * 60_000).toISOString(),
          test: { code: 'glucose', name: 'Glucose' },
        },
      }))
    let items = alertsOf(52)
    let list: 'answer' | 'failed' | 'held-all' = 'answer'
    let summaryFails = false
    let releaseAll: () => void = () => {}
    let allHeld = Promise.resolve()
    /** Hold the next All lists until releaseAll(). */
    const holdAll = () => {
      allHeld = new Promise<void>((resolve) => (releaseAll = resolve))
    }
    await page.route(
      (url) => url.pathname === '/api/v1/notifications/summary',
      (route) => {
        if (route.request().method() !== 'GET') return route.fallback()
        if (summaryFails) return problemAnswer(route, 500, 'Internal Server Error')
        return route.fulfill({
          json: { open: items.filter((item) => item.state === 'OPEN').length },
        })
      },
    )
    await page.route(
      (url) => url.pathname === '/api/v1/notifications',
      async (route) => {
        const refused = refuseOffsetPage(route)
        if (refused) return refused
        if (route.request().method() !== 'GET') return route.fallback()
        const query = new URL(route.request().url()).searchParams
        const state = query.get('state') ?? 'open'
        if (list === 'failed') return problemAnswer(route, 500, 'Internal Server Error')
        if (list === 'held-all' && state === 'all') await allHeld
        const listed = items.filter((item) => state === 'all' || item.state === 'OPEN')
        return route.fulfill({ json: alertsPageOf(listed, query) })
      },
    )
    const alertsPage: Target = {
      kind: 'page',
      path: '/alerts',
      heading: 'Alerts',
      loaded: 'marker',
    }

    // Two pages of alerts: the pager.
    await visit(page, '/alerts', alertsPage)
    await expect(main(page).getByRole('navigation', { name: 'Pages' })).toBeVisible()
    await check(page, 'alerts, two pages')

    // A cursor with no alerts after it (M1.16): "No more records." and the way to the first page.
    await visit(page, `/alerts?cursor=${PAST_THE_END}&row=51`, {
      ...alertsPage,
      search: { cursor: PAST_THE_END },
    })
    await expect(
      main(page).getByRole('heading', { level: 2, name: 'No more records.', exact: true }),
    ).toBeVisible()
    await expect(
      main(page).getByRole('link', { name: 'Go to the first page', exact: true }),
    ).toBeVisible()
    await check(page, 'alerts, a cursor past the end')
    // The link goes with the empty state: keyboard focus moves to the first page's row count. With
    // the first page held for two seconds, the focused element read every 250 ms is never the body
    // (Amendment 12, Change 2).
    const firstPageHold = await holdList(
      page,
      (url) => url.pathname === '/api/v1/notifications' && !url.searchParams.has('cursor'),
    )
    const readings = await focusWhileHeld(
      page,
      firstPageHold,
      main(page).getByRole('link', { name: 'Go to the first page', exact: true }),
    )
    expect(readings).toHaveLength(9)
    expect(readings).not.toContain('body')
    expect(new Set(readings)).toEqual(new Set(['A:Go to the first page']))
    await expect(main(page).locator('[data-slot="alerts-summary"]')).toBeFocused()

    // Another tab on its way: the rows of Open kept, busy, with the loading line.
    holdAll()
    list = 'held-all'
    await visit(page, '/alerts', alertsPage)
    await page.getByRole('tab', { name: 'All', exact: true }).click()
    await inState(
      page,
      { ...alertsPage, search: { state: 'all' } },
      main(page)
        .locator('[data-slot="alerts-summary"]')
        .getByText(/^Loading all your alerts/),
    )
    await check(page, 'alerts, another tab loading over the rows shown')
    releaseAll()
    list = 'answer'
    await arrive(page, { ...alertsPage, search: { state: 'all' } })

    // The list could not be read again after an acknowledgement: the rows kept, under a notice.
    await visit(page, '/alerts', alertsPage)
    await page.route(
      (url) => /^\/api\/v1\/notifications\/[^/]+\/acknowledge$/.test(url.pathname),
      (route) => {
        if (route.request().method() !== 'POST') return route.fallback()
        const id = new URL(route.request().url()).pathname.split('/')[4]
        const item = items.find((candidate) => candidate.id === id)!
        Object.assign(item, { state: 'ACKNOWLEDGED', acknowledgedAt: new Date().toISOString() })
        list = 'failed'
        return route.fulfill({ json: item })
      },
    )
    await main(page)
      .getByRole('button', { name: /^Acknowledge: / })
      .first()
      .click()
    await afterAction(page, main(page).locator('[data-slot="alerts-stale"]'), PAGE_TIMEOUT)
    await check(page, 'alerts, list not updated after an acknowledgement')

    // The list not loaded at all; then the header count not loaded.
    await visit(page, '/alerts', {
      ...alertsPage,
      loaded: main(page).getByRole('alert').filter({ hasText: 'Alerts could not be loaded.' }),
      error: true,
    })
    await check(page, 'alerts, not loaded')
    list = 'answer'
    summaryFails = true
    await visit(page, '/alerts', alertsPage)
    await expect(
      page.getByRole('link', { name: 'Alerts, open count could not be loaded' }),
    ).toBeVisible({
      timeout: PAGE_TIMEOUT,
    })
    await check(page, 'alerts, header count not loaded')
    summaryFails = false

    // None at all, in each tab; and the list on its way.
    items = []
    await visit(page, '/alerts?state=all', { ...alertsPage, search: { state: 'all' } })
    await expect(
      main(page).getByRole('heading', { level: 2, name: 'No alerts yet.' }),
    ).toBeVisible()
    await check(page, 'alerts, none at all (All)')
    holdAll()
    list = 'held-all'
    await page.goto('/alerts?state=all')
    await inState(
      page,
      { ...alertsPage, search: { state: 'all' } },
      main(page).locator('[data-slot="alerts-loading"]'),
    )
    await check(page, 'alerts, loading')
    releaseAll()
    expect(refused).toEqual([])
  })

  test('states answered in the browser: entry forms', async ({ page }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'haemchem.entry', HAEM_CHEM_DASHBOARD)
    const entryPlace: Place = { path: '/d/haem-chem/results/new', heading: 'Enter result' }

    // Result entry: the list of tests on its way, and not loaded; a test's form not loaded.
    const testsApi = (url: URL) => url.pathname === '/api/v1/departments/haem-chem/tests'
    let answer = await answerGet(page, testsApi, 'held')
    await page.goto('/d/haem-chem/results/new')
    await inState(page, entryPlace, main(page).getByText('Loading…', { exact: true }))
    await check(page, 'result entry, tests loading')
    await answer.stop()
    answer = await answerGet(page, testsApi, 'failed')
    await visit(page, '/d/haem-chem/results/new', {
      kind: 'page',
      ...entryPlace,
      loaded: main(page)
        .getByRole('alert')
        .filter({ hasText: 'The list of tests could not be loaded.' }),
      error: true,
    })
    await check(page, 'result entry, tests not loaded')
    await answer.stop()
    answer = await answerGet(
      page,
      (url) => url.pathname === '/api/v1/departments/haem-chem/form-schema',
      'failed',
    )
    await visit(page, '/d/haem-chem/results/new?test=glucose', {
      kind: 'page',
      ...entryPlace,
      search: { test: 'glucose' },
      loaded: main(page)
        .getByRole('alert')
        .filter({ hasText: 'The Glucose form could not be loaded.' }),
      error: true,
    })
    await check(page, 'result entry, form not loaded')
    await answer.stop()

    // A sample that is not in the department (the real lookup's answer: none found).
    await visit(
      page,
      '/d/haem-chem/results/new?test=glucose',
      resultEntry(page, 'haem-chem', 'glucose'),
    )
    await main(page).getByRole('textbox', { name: 'Accession number' }).fill('NPHRL-010101-0001')
    await button(page, 'Find sample').click()
    await afterAction(
      page,
      main(page)
        .getByText('No sample with that accession number in Haematology/Chemistry.')
        .first(),
    )
    await check(page, 'result entry, no such sample')

    // Sample registration: on its way, and its facility list not loaded (optional here).
    const registerPlace: Place = { path: '/d/haem-chem/samples/new', heading: 'Register sample' }
    const facilitiesApi = (url: URL) => url.pathname === '/api/v1/facilities'
    answer = await answerGet(page, facilitiesApi, 'held')
    await page.goto('/d/haem-chem/samples/new')
    await inState(page, registerPlace, main(page).getByText('Loading the registration form…'))
    await check(page, 'sample registration, loading')
    await answer.stop()
    answer = await answerGet(page, facilitiesApi, 'failed')
    await visit(page, '/d/haem-chem/samples/new', {
      ...sampleRegistration(page, 'haem-chem'),
      state: main(page).getByText(/^Optional\. The facility list could not be loaded\./),
    })
    await check(page, 'sample registration, facility list not loaded (optional)')
    await answer.stop()

    // QC entry: being prepared, not loaded, on its way, and no control lots.
    const qcPlace: Place = {
      path: '/d/haem-chem/qc/new',
      search: { test: 'glucose' },
      heading: 'Enter QC run',
    }
    const lotsApi = (url: URL) => url.pathname === '/api/v1/qc/lots'
    answer = await answerGet(page, lotsApi, 'preparing')
    await visit(page, '/d/haem-chem/qc/new?test=glucose', {
      kind: 'page',
      ...qcPlace,
      loaded: main(page).getByText('Quality-control results are being prepared', { exact: true }),
    })
    await check(page, 'QC entry, being prepared')
    await answer.stop()
    answer = await answerGet(page, lotsApi, 'failed')
    await visit(page, '/d/haem-chem/qc/new?test=glucose', {
      kind: 'page',
      ...qcPlace,
      loaded: main(page)
        .getByRole('alert')
        .filter({ hasText: 'The QC run form could not be loaded.' }),
      error: true,
    })
    await check(page, 'QC entry, not loaded')
    await answer.stop()
    answer = await answerGet(page, lotsApi, 'held')
    await page.goto('/d/haem-chem/qc/new?test=glucose')
    await inState(page, qcPlace, main(page).getByText('Loading the QC run form…'))
    await check(page, 'QC entry, loading')
    await answer.stop()
    answer = await answerGet(page, lotsApi, { json: [] })
    await visit(page, '/d/haem-chem/qc/new?test=glucose', {
      kind: 'page',
      ...qcPlace,
      loaded: main(page).getByRole('heading', {
        level: 2,
        name: 'No control lots are set up in Haematology/Chemistry.',
      }),
    })
    await check(page, 'QC entry, no control lots')
    await answer.stop()
    expect(refused).toEqual([])
  })

  test('states answered in the browser: entry forms while a save is on its way (M1.1, D125, D126)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await answerNoRecentCancellations(page)
    await signIn(page, 'haemchem.entry', HAEM_CHEM_DASHBOARD)
    for (const form of lockingForms(page)) {
      await visit(page, form.url, form.target)
      // The key and the create are answered in the browser; the create is held unanswered
      // during the scan, then refused. Nothing reaches the server.
      const answers = await answerSaveInBrowser(page, form.isCreate, 'held', form.refusal)
      const stopFilling = await form.fill()
      await button(page, form.submit).click()
      await expect.poll(answers.createAsked, { timeout: PAGE_TIMEOUT }).toBe(true)
      const saving = main(page).getByText('Saving…', { exact: true })
      await inState(page, form.target, saving)
      await expect(lockedFieldset(page)).toHaveCount(1)
      await check(page, `${form.name}, saving`)
      // Still the state meant once the scan is over: the create unanswered, the form locked.
      await expect(saving).toBeVisible()
      await expect(lockedFieldset(page)).toHaveCount(1)
      expect(answers.acknowledged()).toBe(false)
      await answers.stop()
      await expect(
        main(page)
          .getByText(/^Not saved/)
          .first(),
      ).toBeVisible()
      await arrive(page, form.target)
      await stopFilling()
    }
    expect(refused).toEqual([])
  })

  test('states answered in the browser: entry forms while the check for earlier saves runs (M1.1, D124, D126)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'haemchem.entry', HAEM_CHEM_DASHBOARD)
    const isRecovery = (url: URL) => url.pathname === '/api/v1/operations'
    for (const form of lockingForms(page)) {
      // The list of earlier saves (a GET) is held during the scan, then sent on to the server.
      const answer = await answerGet(page, isRecovery, 'held')
      await page.goto(form.url)
      const checking = main(page).getByText('Checking for earlier saves in this department…', {
        exact: true,
      })
      await inState(page, form.target, checking)
      await expect(lockedFieldset(page)).toHaveCount(1)
      await check(page, `${form.name}, checking for earlier saves`)
      await expect(checking).toBeVisible()
      await expect(lockedFieldset(page)).toHaveCount(1)
      await answer.stop()
      await arrive(page, form.target)
    }
    expect(refused).toEqual([])
  })

  test('keyboard: with a save on its way, Tab reaches the main content and PageDown scrolls it (M1.1, D125)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await answerNoRecentCancellations(page)
    await signIn(page, 'haemchem.entry', HAEM_CHEM_DASHBOARD)
    const form = sampleRegistration(page, 'haem-chem')
    await visit(page, '/d/haem-chem/samples/new', form)
    const answers = await answerSaveInBrowser(
      page,
      (path) => path === '/api/v1/samples',
      'held',
      'This accession number is already registered. Check the number, or leave it empty to have one generated.',
    )
    await fillSampleRegistration(page)
    await button(page, 'Register sample').click()
    await expect.poll(answers.createAsked, { timeout: PAGE_TIMEOUT }).toBe(true)
    const saving = main(page).getByText('Saving…', { exact: true })
    await inState(page, form, saving)
    await expect(lockedFieldset(page)).toHaveCount(1)

    // The form is taller than the window, so there is something to scroll; start at the top.
    const scrolling = () =>
      main(page).evaluate((element) => ({
        top: element.scrollTop,
        room: element.scrollHeight - element.clientHeight,
      }))
    expect((await scrolling()).room, 'the main content can scroll').toBeGreaterThan(0)
    await main(page).evaluate((element) => element.scrollTo(0, 0))
    expect((await scrolling()).top).toBe(0)

    // From the page start (the skip link is the first tab stop), Tab reaches the main content.
    const skip = page.getByRole('link', { name: 'Skip to main content', exact: true })
    await skip.focus()
    await expect(skip).toBeFocused()
    let presses = 0
    while (presses < 30 && !(await main(page).evaluate((element) => element.matches(':focus')))) {
      await page.keyboard.press('Tab')
      presses++
    }
    await expect(main(page), 'Tab reaches #main-content').toBeFocused()
    // With the focus ring: 2px in the focus colour (--focus, #1F6FEB), drawn since the browser
    // review of M1-U1 by the overlay after main (main draws no outline of its own); its whole
    // painting on screen is checked by the next test.
    expect(
      await main(page).evaluate((element) => {
        const ring = element.nextElementSibling as HTMLElement
        const style = getComputedStyle(ring)
        return {
          visible: element.matches(':focus-visible'),
          ring: ring.dataset.slot,
          display: style.display,
          style: style.borderTopStyle,
          width: style.borderTopWidth,
          colour: style.borderTopColor,
          outline: getComputedStyle(element).outlineStyle,
        }
      }),
    ).toEqual({
      visible: true,
      ring: 'main-focus-ring',
      display: 'block',
      style: 'solid',
      width: '2px',
      colour: 'rgb(31, 111, 235)',
      outline: 'none',
    })

    await page.keyboard.press('PageDown')
    await expect
      .poll(async () => (await scrolling()).top, { message: 'PageDown scrolls the main content' })
      .toBeGreaterThan(0)
    await expect(main(page)).toBeFocused()

    // All of it while the save was on its way.
    await expect(saving).toBeVisible()
    expect(answers.acknowledged()).toBe(false)
    await answers.stop()
    await expect(
      main(page)
        .getByText(/^Not saved/)
        .first(),
    ).toBeVisible()
    await arrive(page, form)
    expect(refused).toEqual([])
  })

  test('keyboard: the main content’s focus ring shows whole on all four edges, above sticky bars, headers and charts (M1.1, browser review)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'haemchem.entry', HAEM_CHEM_DASHBOARD)
    const places: { name: string; target: Target; pageDown?: boolean }[] = [
      // The sticky actions bar lies along the bottom edge.
      { name: 'Register sample at rest', target: sampleRegistration(page, 'haem-chem') },
      // A chart reaches the bottom edge.
      { name: 'the Haem/Chem dashboard', target: HAEM_CHEM_DASHBOARD },
      // After one PageDown the sticky table header lies along the top edge.
      { name: 'the results list after PageDown', target: results('haem-chem'), pageDown: true },
    ]
    for (const size of [
      { width: 1366, height: 768 },
      { width: 1920, height: 1080 },
    ]) {
      await page.setViewportSize(size)
      for (const place of places) {
        const where = `${place.name} at ${size.width}x${size.height}`
        await visit(page, place.target.path as string, place.target)
        await tabToMain(page)
        if (place.pageDown) {
          await main(page).evaluate((element) => element.scrollTo(0, 0))
          await page.keyboard.press('PageDown')
          await expect
            .poll(() => main(page).evaluate((element) => element.scrollTop), {
              message: `PageDown scrolls ${where}`,
            })
            .toBeGreaterThan(0)
          // The sticky header is in place along the top edge.
          await expect(main(page).locator('thead').first()).toBeVisible()
        }
        await expect(main(page)).toBeFocused()
        expect(await main(page).evaluate((element) => element.matches(':focus-visible'))).toBe(true)
        const covered = (await ringPixels(page)).filter((pixel) => pixel.colour !== FOCUS_COLOUR)
        // Soft: every place and size is checked and reported, then the test fails if any failed.
        expect.soft(covered, `the whole ring is painted on ${where}`).toEqual([])
      }
    }

    // Focus by the mouse shows no ring (the house rule: the ring is for keyboard focus).
    await page.setViewportSize({ width: 1366, height: 768 })
    await visit(page, '/d/haem-chem/samples/new', places[0]!.target)
    const box = (await main(page).boundingBox())!
    await page.mouse.click(box.x + 8, box.y + 8)
    await expect(main(page)).toBeFocused()
    expect(await main(page).evaluate((element) => element.matches(':focus-visible'))).toBe(false)
    expect(
      (await ringPixels(page)).filter((pixel) => pixel.colour === FOCUS_COLOUR),
      'no ring for mouse focus',
    ).toEqual([])
    expect(refused).toEqual([])
  })

  test('states answered in the browser: result entry for a department with no tests set up (M1.2, D124)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'haemchem.entry', HAEM_CHEM_DASHBOARD)
    // Every seeded department has tests, so the department's list (a GET) is answered empty in
    // the browser.
    const testsApi = (url: URL) => url.pathname === '/api/v1/departments/haem-chem/tests'
    const answer = await answerGet(page, testsApi, { json: [] })
    const noTests = main(page).getByText('Haematology/Chemistry has no tests set up yet.', {
      exact: true,
    })
    await visit(page, '/d/haem-chem/results/new', {
      kind: 'page',
      path: '/d/haem-chem/results/new',
      heading: 'Enter result',
      loaded: noTests,
    })
    // The state meant: its notice, no test to choose, and the check for earlier saves over.
    await expect(noTests).toBeVisible()
    await expect(
      main(page).getByText('Results can be entered once its tests are configured.', {
        exact: true,
      }),
    ).toBeVisible()
    await expect(testList(page)).toHaveCount(0)
    await expect(main(page).getByText(/^Checking for earlier saves/)).toHaveCount(0)
    await check(page, 'result entry, a department with no tests set up')
    await answer.stop()
    expect(refused).toEqual([])
  })

  test('QC entry with no test chosen: its controls not shown yet (M1.2, D124)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'haemchem.entry', HAEM_CHEM_DASHBOARD)
    // Reached by opening the form without a test in the address; nothing is answered in the browser.
    const noTestChosen = main(page).getByText('Choose the test to see its controls.', {
      exact: true,
    })
    await visit(page, '/d/haem-chem/qc/new', {
      kind: 'form',
      path: '/d/haem-chem/qc/new',
      heading: 'Enter QC run',
      controls: [testList(page), button(page, 'Save QC run')],
      state: noTestChosen,
    })
    // The state meant: no test in the address or the selector, its line, and no control shown.
    expect(new URL(page.url()).searchParams.has('test')).toBe(false)
    await expect(testList(page)).toHaveValue('')
    await expect(noTestChosen).toBeVisible()
    await expect(main(page).getByRole('textbox', { name: /^Level 1/ })).toHaveCount(0)
    await check(page, 'QC entry, no test chosen')
    expect(refused).toEqual([])
  })

  test('states answered in the browser: a corrective action whose save is unknown, in its dialog and on the runs list (M1.2, D124)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'serology.head', SEROLOGY_DASHBOARD)
    // The seeded HIV Ag/Ab ELISA run whose review is open (qc.spec.ts).
    await visit(page, '/d/serology/qc?test=hiv_elisa&review=open', {
      path: '/d/serology/qc',
      search: { test: 'hiv_elisa', review: 'open' },
      heading: 'Quality control',
      kind: 'page',
      loaded: page.getByText(/^Showing /),
    })
    await main(page)
      .getByRole('button', { name: /^Record corrective action: / })
      .first()
      .click()
    const dialog = page.getByRole('dialog', { name: 'Record corrective action' })
    await dialogSettled(dialog, dialog.getByRole('textbox'))
    // The operation key and its read (ISSUED) are answered in the browser and the create fails as
    // a network failure (route.abort), each retry too; nothing reaches the server. The answers stay
    // until the test ends.
    await answerSaveInBrowser(
      page,
      (path) => /^\/api\/v1\/qc\/runs\/[^/]+\/corrective-actions$/.test(path),
      'lost',
      '',
    )
    await dialog
      .getByRole('textbox')
      .fill('Recalibrated the analyser and repeated the run; within limits (synthetic).')
    const record = dialog.getByRole('button', { name: 'Record corrective action', exact: true })
    await record.click()

    // In the dialog: "Save status unknown", the note that closing does not stop the save, the
    // text read-only and the Record button inactive, while Close stays active.
    const closeNote = dialog.getByText('Closing this window does not stop the save.', {
      exact: true,
    })
    await expect(closeNote).toBeVisible({ timeout: PAGE_TIMEOUT })
    await expect(dialog.getByRole('region', { name: 'Save status unknown' })).toBeVisible()
    await expect(dialog.getByRole('textbox')).not.toBeEditable()
    await expect(record).toHaveAttribute('aria-disabled', 'true')
    const closeButton = dialog.getByRole('button', { name: 'Close', exact: true })
    await expect(closeButton).not.toHaveAttribute('aria-disabled', 'true')
    await dialogSettled(dialog, closeNote)
    await check(page, 'corrective-action dialog, save status unknown')
    // Still the state meant once the scan is over.
    await expect(closeNote).toBeVisible()

    // The window closed: the list's notice of the action still being checked.
    await closeButton.click()
    await expect(dialog).toBeHidden()
    const otherRuns = main(page).getByText('Other runs can be recorded once it is saved.', {
      exact: true,
    })
    await afterAction(page, otherRuns)
    await expect(main(page).getByRole('region', { name: 'Save status unknown' })).toBeVisible()
    await check(page, 'QC runs, a corrective action whose save is unknown')
    await expect(otherRuns).toBeVisible()
    expect(refused).toEqual([])
  })

  test('states answered in the browser: result entry waiting for an earlier save still being sent; Tab reaches "Cancel the earlier save" while the form is locked (M1.5e, D158, D159)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'haemchem.entry', HAEM_CHEM_DASHBOARD)
    const form = resultEntry(page, 'haem-chem', 'glucose')
    // The earlier result save, its reads, both abandons and the acknowledgement are answered in
    // the browser; nothing reaches the server.
    const answers = await answerWaitingInBrowser(page, 'result', 'haem-chem')
    await page.goto('/d/haem-chem/results/new?test=glucose')
    const waiting = main(page).getByText(WAITING_TEXT)
    const cancel = button(page, 'Cancel the earlier save')
    await inState(page, form, waiting)
    // The state meant: the line, the button and its note, the form locked, still waiting.
    await expect(cancel).toBeEnabled()
    await expect(main(page).getByText(CANCEL_NOTE, { exact: true })).toBeVisible()
    await expect(cancel).toHaveAccessibleDescription(CANCEL_NOTE)
    await expect(lockedFieldset(page)).toHaveCount(1)
    expect(answers.conditional()).toBeGreaterThan(0)
    await check(page, 'result entry, waiting for an earlier save')
    await expect(waiting).toBeVisible()
    await expect(lockedFieldset(page)).toHaveCount(1)
    expect(answers.unconditional()).toBe(0)

    // Keyboard: from the page start, Tab reaches the button while the form is locked, and Enter
    // cancels the earlier save.
    await tabTo(page, cancel)
    await expect(lockedFieldset(page)).toHaveCount(1)
    await expect(waiting).toBeVisible()
    expect(answers.unconditional()).toBe(0)
    await page.keyboard.press('Enter')
    await expect(
      main(page).getByText(
        // Cancelled by the button: it points at the window that may still show it (UI review of
        // 8 Dec, blocking 1).
        /^Your result save started at \d{2}:\d{2} was cancelled, so it was not saved\. If another window still shows it, save it there\. Otherwise enter it again\.$/,
      ),
    ).toBeVisible()
    expect(answers.unconditional()).toBe(1)
    await arrive(page, form)
    expect(answers.acknowledged()).toBe(true)
    await answers.stop()
    expect(refused).toEqual([])
  })

  test('states answered in the browser: the QC runs list waiting for an earlier corrective action still being sent, cancelled by keyboard (M1.5e, D158, D159)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'serology.head', SEROLOGY_DASHBOARD)
    const runs: DataPage = {
      path: '/d/serology/qc',
      search: { test: 'hiv_elisa', review: 'open' },
      heading: 'Quality control',
      kind: 'page',
      loaded: page.getByText(/^Showing /),
    }
    // The earlier corrective action, its reads, both abandons and the acknowledgement are
    // answered in the browser; nothing reaches the server.
    const answers = await answerWaitingInBrowser(page, 'qc_corrective_action', 'serology')
    await page.goto('/d/serology/qc?test=hiv_elisa&review=open')
    const waiting = main(page).getByText(WAITING_TEXT)
    const cancel = button(page, 'Cancel the earlier save')
    await inState(page, runs, waiting)
    // The runs list loaded beside it, nothing busy, no error.
    await expect(runs.loaded as Locator).toBeVisible({ timeout: PAGE_TIMEOUT })
    await expect(main(page).getByText(/^Loading/)).toHaveCount(0, { timeout: PAGE_TIMEOUT })
    await expect(main(page).locator('[aria-busy="true"]')).toHaveCount(0, {
      timeout: PAGE_TIMEOUT,
    })
    await expect(main(page).getByRole('alert')).toHaveCount(0)
    await expect(cancel).toBeEnabled()
    await expect(main(page).getByText(CANCEL_NOTE, { exact: true })).toBeVisible()
    expect(answers.conditional()).toBeGreaterThan(0)
    await check(page, 'QC runs, waiting for an earlier corrective action')
    await expect(waiting).toBeVisible()
    expect(answers.unconditional()).toBe(0)

    // Keyboard: Tab reaches the button, and Space cancels the earlier save.
    await tabTo(page, cancel)
    await expect(waiting).toBeVisible()
    expect(answers.unconditional()).toBe(0)
    await page.keyboard.press('Space')
    await expect(
      main(page).getByText(
        /^Your corrective action started at \d{2}:\d{2} was cancelled, so it was not saved\. If another window still shows it, record it there\. Otherwise record it again\.$/,
      ),
    ).toBeVisible()
    expect(answers.unconditional()).toBe(1)
    await expect.poll(answers.acknowledged, { timeout: PAGE_TIMEOUT }).toBe(true)
    await expect(waiting).toHaveCount(0)
    await arrive(page, runs)
    await answers.stop()
    expect(refused).toEqual([])
  })

  test('states answered in the browser: sample registration asking what was registered since a registration that was not saved, its two failures and the discard (M1.6f, Amendment 8)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'haemchem.entry', HAEM_CHEM_DASHBOARD)
    const form = sampleRegistration(page, 'haem-chem')
    // A registration of this user cancelled ten minutes ago, what was registered since (one
    // sample with its record, one without) and that sample's record are answered in the
    // browser; nothing is asked of the server about them, and nothing is sent to it.
    const answers = await answerCheckInBrowser(page, 'sample', 'haem-chem')
    const sampleId = '0193a1b2-0000-7000-8000-00000000a131'
    const received = new Date(Date.now() - 30 * 60_000).toISOString()
    answers.saves.push(
      {
        savedAt: new Date(Date.now() - 6 * 60_000).toISOString(),
        record: {
          id: sampleId,
          href: `/api/v1/samples/${sampleId}`,
          json: {
            id: sampleId,
            accessionNo: 'NPHRL-261208-0012',
            department: 'haem-chem',
            patientCode: 'P-7F3K9Q',
            sex: 'F',
            ageBand: '25-34',
            region: 4,
            priority: 'ROUTINE',
            receivedAt: received,
            collectedAt: null,
            facility: null,
            createdAt: received,
          },
        },
      },
      { savedAt: new Date(Date.now() - 3 * 60_000).toISOString(), record: null },
    )
    answers.setMore(true)
    await visit(page, '/d/haem-chem/samples/new', form)
    expect(answers.recentAsked()).toBeGreaterThan(0)
    await fillSampleRegistration(page)
    const register = button(page, 'Register sample')

    // While the list is read: one announced status line, the same words beside the Register
    // button (M1-U2d browser review), the form locked.
    const checkingText = 'Checking what you registered since the save that was not made…'
    answers.hold()
    await register.click()
    // The announced line above the form (the only live one). `toBeVisible()` proves it is
    // rendered with a size and not hidden, not that it is on screen: it may be scrolled out of view.
    const checking = main(page)
      .getByRole('status')
      .filter({ hasText: checkingText })
      .and(main(page).locator('[data-slot="save-checkpoint-checking"]'))
    // The copy beside the button, in the save status area, outside its live region: what the
    // person sees where they pressed, so it must be in view.
    const checkingBeside = main(page).locator(
      '[data-slot="save-status"] [data-slot="save-checking"]',
    )
    await inState(page, form, checking)
    await expect(checking).toHaveText(checkingText)
    await expect(checking).toHaveAttribute('role', 'status')
    await expect(checkingBeside).toHaveText(checkingText)
    await expect(checkingBeside).toBeInViewport()
    await expect(lockedFieldset(page)).toHaveCount(1)
    // The request is the one held (the flow gives it 10 s before it counts as failed).
    await expect.poll(answers.laterAsked, { timeout: PAGE_TIMEOUT }).toBe(1)
    await check(page, 'sample registration, checking what was registered since')
    await expect(checking).toBeVisible()
    await expect(checkingBeside).toBeVisible()
    await expect(lockedFieldset(page)).toHaveCount(1)

    // The choices: the panel's text first, then the scan.
    answers.release()
    const choices = main(page).getByRole('region', {
      name: 'Was this sample already registered?',
      exact: true,
    })
    await inState(page, form, choices)
    await expect(
      choices.getByText(
        /^Your sample registration started at \d{2}:\d{2} was not saved\. Since then you registered these samples in Haematology\/Chemistry\. Compare them with the one in the form\.$/,
      ),
    ).toBeVisible()
    const items = choices.getByRole('listitem')
    await expect(items).toHaveCount(2)
    await expect(items.nth(0)).toHaveText(
      /^NPHRL-261208-0012: patient P-7F3K9Q, received \d{1,2}\s\w{3}\s\d{4}, \d{2}:\d{2}\. Registered at \d{2}:\d{2}\.$/,
    )
    await expect(items.nth(1)).toHaveText(/^A sample you registered at \d{2}:\d{2}\.$/)
    await expect(
      choices.getByText(
        'You registered more samples since then. Only the first 5 are shown; the one you are looking for may not be among them.',
        { exact: true },
      ),
    ).toBeVisible()
    await expect(choices.getByRole('button')).toHaveText([
      'Back to the form',
      'This is a different sample, register it',
      'Already registered, discard this one',
    ])
    const back = (region: Locator) =>
      region.getByRole('button', { name: 'Back to the form', exact: true })
    await expect(back(choices)).toBeFocused()
    await expect(lockedFieldset(page)).toHaveCount(1)
    await check(page, 'sample registration, what was registered since')
    await expect(choices).toBeVisible()
    await expect(back(choices)).toBeFocused()

    // "Back to the form": nothing sent, the form unlocked, Register sample focused.
    await back(choices).click()
    await expect(choices).toHaveCount(0)
    await arrive(page, form)
    await expect(register).toBeFocused()

    // The list could not be read (500): "Try again" offered, and what registering would do.
    const failedBody =
      'Look in the other window first. If this sample is already registered there, registering it here makes a second copy.'
    answers.fail()
    await register.click()
    const failed = main(page).getByRole('region', {
      name: 'Could not check what you registered since then',
      exact: true,
    })
    await inState(page, form, failed)
    await expect(failed.getByText(failedBody, { exact: true })).toBeVisible()
    await expect(failed.getByRole('button')).toHaveText([
      'Back to the form',
      'Try again',
      'Already registered, discard this one',
      'Register it anyway',
    ])
    await expect(back(failed)).toBeFocused()
    await expect(lockedFieldset(page)).toHaveCount(1)
    await check(page, 'sample registration, what was registered since could not be read')
    await expect(failed).toBeVisible()
    await back(failed).click()
    await expect(failed).toHaveCount(0)
    await arrive(page, form)

    // The earlier registration is not available (404): no "Try again".
    answers.missing()
    await register.click()
    const unavailable = main(page).getByRole('region', {
      name: 'Cannot show what you registered since then',
      exact: true,
    })
    await inState(page, form, unavailable)
    await expect(unavailable.getByText(failedBody, { exact: true })).toBeVisible()
    await expect(unavailable.getByRole('button')).toHaveText([
      'Back to the form',
      'Already registered, discard this one',
      'Register it anyway',
    ])
    await expect(back(unavailable)).toBeFocused()
    await check(page, 'sample registration, the earlier registration not available')
    await expect(unavailable).toBeVisible()

    // "Already registered, discard this one": nothing sent, the form emptied, the notice focused.
    await unavailable
      .getByRole('button', { name: 'Already registered, discard this one', exact: true })
      .click()
    const discarded = main(page).locator('[data-slot="save-discarded"]')
    await afterAction(page, discarded)
    await expect(discarded).toHaveText(
      'Not registered again. Nothing was saved, and the form is empty for the next sample.',
    )
    await expect(discarded).toHaveAttribute('role', 'status')
    await expect(discarded).toBeFocused()
    await expect(main(page).getByRole('combobox', { name: 'Region' })).toHaveValue('')
    await check(page, 'sample registration, after discarding an entry already registered')
    await expect(discarded).toBeVisible()
    expect(answers.laterAsked()).toBe(3)
    await answers.stop()
    expect(refused).toEqual([])
  })

  test('states answered in the browser: the corrective-action dialog asking what was recorded since an action that was not saved, and the discard (M1.6f, Amendment 8)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'serology.head', SEROLOGY_DASHBOARD)
    const runs: DataPage = {
      path: '/d/serology/qc',
      search: { test: 'hiv_elisa', review: 'open' },
      heading: 'Quality control',
      kind: 'page',
      loaded: page.getByText(/^Showing /),
    }
    // A corrective action of this user cancelled ten minutes ago, and one recorded since for the
    // same run, are answered in the browser; nothing is asked of the server about them, and
    // nothing is sent to it. The recorded action's text must never be shown.
    const answers = await answerCheckInBrowser(page, 'qc_corrective_action', 'serology')
    await visit(page, '/d/serology/qc?test=hiv_elisa&review=open', runs)
    expect(answers.recentAsked()).toBeGreaterThan(0)
    // The seeded HIV Ag/Ab ELISA run whose review is open (qc.spec.ts).
    const opener = main(page)
      .getByRole('button', { name: /^Record corrective action: / })
      .first()
    const runId = await opener.getAttribute('data-action-run')
    expect(runId).toMatch(new RegExp(`^${UUID}$`))
    const actionId = '0193a1b2-0000-7000-8000-00000000a132'
    const recordedAt = new Date(Date.now() - 6 * 60_000).toISOString()
    const actionText = 'Replaced the conjugate and repeated the run; within limits (synthetic).'
    answers.saves.push({
      savedAt: recordedAt,
      record: {
        id: actionId,
        href: `/api/v1/qc/corrective-actions/${actionId}`,
        json: {
          id: actionId,
          action: actionText,
          department: 'serology',
          recordedAt,
          runId,
          test: 'hiv_elisa',
        },
      },
    })
    await opener.click()
    const dialog = page.getByRole('dialog', { name: 'Record corrective action' })
    await dialogSettled(dialog, dialog.getByRole('textbox'))
    await dialog
      .getByRole('textbox')
      .fill('Recalibrated the analyser and repeated the run; within limits (synthetic).')
    const record = dialog.getByRole('button', { name: 'Record corrective action', exact: true })
    await record.click()

    // The choices in the dialog: the panel's text first, then the scan.
    const choices = dialog.getByRole('region', {
      name: 'Was this corrective action already recorded?',
      exact: true,
    })
    await dialogSettled(dialog, choices)
    await inState(page, runs, choices)
    await expect(
      choices.getByText(
        /^Your corrective action started at \d{2}:\d{2} was not saved\. Since then you recorded these actions in Serology\. Compare them with this one\.$/,
      ),
    ).toBeVisible()
    const items = choices.getByRole('listitem')
    await expect(items).toHaveCount(1)
    await expect(items.first()).toContainText(
      /^For an? HIV Ag\/Ab ELISA run, recorded \d{1,2}\s\w{3}\s\d{4}, \d{2}:\d{2}\./,
    )
    await expect(
      items.first().getByText('For the same run as this action.', { exact: true }),
    ).toBeVisible()
    // Never the action's text (Amendment 8, "Texts").
    await expect(page.getByText(actionText)).toHaveCount(0)
    await expect(choices.getByRole('button')).toHaveText([
      'Back to the action',
      'This is a different action, record it',
      'Already recorded, discard this one',
    ])
    const backToAction = choices.getByRole('button', { name: 'Back to the action', exact: true })
    await expect(backToAction).toBeFocused()
    // While the choices are shown the dialog cannot be closed.
    const closeButton = dialog.getByRole('button', { name: /^(Cancel|Close)$/ })
    await expect(closeButton).toHaveAttribute('aria-disabled', 'true')
    expect(answers.laterAsked()).toBe(1)
    await check(page, 'corrective-action dialog, what was recorded since')
    await expect(choices).toBeVisible()
    await expect(backToAction).toBeFocused()

    // "Back to the action": nothing sent, the text box editable and focused, the dialog closable.
    await backToAction.click()
    await expect(choices).toHaveCount(0)
    await expect(dialog.getByRole('textbox')).toBeFocused()
    await expect(dialog.getByRole('textbox')).toBeEditable()
    await expect(closeButton).not.toHaveAttribute('aria-disabled', 'true')

    // Asked again, and discarded: the dialog closes and the notice above the list has the focus.
    await record.click()
    await expect(choices).toBeVisible({ timeout: PAGE_TIMEOUT })
    await choices
      .getByRole('button', { name: 'Already recorded, discard this one', exact: true })
      .click()
    await expect(dialog).toBeHidden()
    const discarded = main(page).locator('[data-slot="save-discarded"]')
    await afterAction(page, discarded)
    await expect(discarded).toHaveText('Not recorded again. Nothing was saved.')
    await expect(discarded).toHaveAttribute('role', 'status')
    await expect(discarded).toBeFocused()
    await check(page, 'QC runs, after discarding a corrective action already recorded')
    await expect(discarded).toBeVisible()
    expect(answers.laterAsked()).toBe(2)
    await answers.stop()
    expect(refused).toEqual([])
  })

  test('states answered in the browser: the alerts page while "Try again" runs (M1.3, D124)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'director', HUB)
    const lots = (await readGlucoseLots(page)) as { id: string; level: number | null }[]
    const lotId = lots.find((candidate) => candidate.level === 1)!.id
    const alerts = await answerAlertsInBrowser(page, syntheticQcAlerts(lotId, 2))
    const alertsPage: DataPage = {
      kind: 'page',
      path: '/alerts',
      heading: 'Alerts',
      loaded: 'marker',
    }

    // First the list fails (a synthetic 500): its error, with Try again active.
    alerts.fail()
    const notLoaded = main(page)
      .getByRole('alert')
      .filter({ hasText: 'Alerts could not be loaded.' })
    await visit(page, '/alerts', { ...alertsPage, loaded: notLoaded, error: true })
    const tryAgain = button(page, 'Try again')
    await expect(tryAgain).not.toHaveAttribute('aria-disabled', 'true')

    // Then Try again, with the list held during the retry: the error kept, the button inactive
    // (aria-disabled, still focusable) and the hidden status "Trying again…".
    alerts.hold()
    await tryAgain.click()
    await expect.poll(alerts.heldAsked, { timeout: PAGE_TIMEOUT }).toBe(true)
    const retryStatus = main(page).locator('[data-slot="retry-status"]')
    await inState(page, alertsPage, tryAgain)
    await expect(tryAgain).toHaveAttribute('aria-disabled', 'true')
    await expect(retryStatus).toHaveText('Trying again…')
    await expect(notLoaded).toBeVisible()
    await check(page, 'alerts, Try again running')
    // Still the state meant once the scan is over.
    await expect(tryAgain).toHaveAttribute('aria-disabled', 'true')
    await expect(retryStatus).toHaveText('Trying again…')
    alerts.release()
    await expect(retryStatus).toHaveText('Alerts updated.', { timeout: PAGE_TIMEOUT })
    await arrive(page, alertsPage)
    expect(refused).toEqual([])
  })

  test('states answered in the browser: the alerts page while an acknowledgement runs (M1.3, D124)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'director', HUB)
    const lots = (await readGlucoseLots(page)) as { id: string; level: number | null }[]
    const lotId = lots.find((candidate) => candidate.level === 1)!.id
    const items = syntheticQcAlerts(lotId, 3)
    await answerAlertsInBrowser(page, items)
    // The acknowledgement (a POST) is held in the browser, then answered there with a synthetic
    // success; it is never sent on to the server.
    let releaseAcknowledge!: () => void
    const acknowledgeHeld = new Promise<void>((resolve) => (releaseAcknowledge = resolve))
    let acknowledgeAsked = false
    const isAcknowledge = (url: URL) =>
      /^\/api\/v1\/notifications\/[^/]+\/acknowledge$/.test(url.pathname)
    await page.route(isAcknowledge, async (route) => {
      if (route.request().method() !== 'POST') return route.fallback()
      acknowledgeAsked = true
      await acknowledgeHeld
      const id = new URL(route.request().url()).pathname.split('/')[4]
      const item = items.find((candidate) => candidate.id === id)!
      Object.assign(item, { state: 'ACKNOWLEDGED', acknowledgedAt: new Date().toISOString() })
      return route.fulfill({ json: item })
    })
    const alertsPage: DataPage = {
      kind: 'page',
      path: '/alerts',
      heading: 'Alerts',
      loaded: 'marker',
    }
    await visit(page, '/alerts', alertsPage)
    await expect(main(page).locator('tbody tr')).toHaveCount(3)
    await main(page)
      .getByRole('button', { name: /^Acknowledge: / })
      .first()
      .click()
    await expect.poll(() => acknowledgeAsked, { timeout: PAGE_TIMEOUT }).toBe(true)

    // The hidden status "Acknowledging: …", and every Acknowledge button disabled.
    const acknowledging = main(page)
      .locator('[data-slot="acknowledge-status"]')
      .filter({ hasText: /^Acknowledging: .+…$/ })
    await inState(page, alertsPage, acknowledging)
    await expect(acknowledging).toHaveCount(1)
    const everyButton = main(page).getByRole('button', { name: /^Acknowledge: / })
    await expect(everyButton).toHaveCount(3)
    for (const each of await everyButton.all()) await expect(each).toBeDisabled()
    await check(page, 'alerts, an acknowledgement running')
    // Still the state meant once the scan is over.
    await expect(acknowledging).toHaveCount(1)
    for (const each of await everyButton.all()) await expect(each).toBeDisabled()

    releaseAcknowledge()
    await afterAction(
      page,
      main(page)
        .locator('[data-slot="acknowledge-outcome"]')
        .getByText(/^Alert acknowledged: /),
    )
    await expect(main(page).locator('tbody tr')).toHaveCount(2)
    await page.unroute(isAcknowledge)
    expect(refused).toEqual([])
  })

  test('states answered in the browser: the alerts page while another page loads (M1.3, D124)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'director', HUB)
    const lots = (await readGlucoseLots(page)) as { id: string; level: number | null }[]
    const lotId = lots.find((candidate) => candidate.level === 1)!.id
    // Two pages of open alerts; the second page's list (a GET) is held while it loads.
    const alerts = await answerAlertsInBrowser(page, syntheticQcAlerts(lotId, 52))
    const alertsPage: DataPage = {
      kind: 'page',
      path: '/alerts',
      heading: 'Alerts',
      loaded: 'marker',
    }
    await visit(page, '/alerts', alertsPage)
    const summary = main(page).locator('[data-slot="alerts-summary"]')
    await expect(summary).toHaveText('Showing 1 to 50 of 52 open alerts, newest first.')
    alerts.hold((query) => query.has('cursor'))
    await main(page)
      .getByRole('navigation', { name: 'Pages' })
      .getByRole('link', { name: 'Next page', exact: true })
      .click()
    await expect.poll(alerts.heldAsked, { timeout: PAGE_TIMEOUT }).toBe(true)

    // The rows of page 1 kept, busy, with "Updating…" in the row count.
    const secondPage: Place = { ...alertsPage, search: { row: '51' } }
    const updating = summary.getByText('Updating…', { exact: true })
    await inState(page, secondPage, updating)
    await expect(summary).toHaveText('Showing 1 to 50 of 52 open alerts, newest first. Updating…')
    await expect(main(page).locator('[aria-busy="true"]')).toHaveCount(1)
    await expect(main(page).locator('tbody tr')).toHaveCount(50)
    await check(page, 'alerts, another page loading')
    // Still the state meant once the scan is over.
    await expect(updating).toBeVisible()

    alerts.release()
    await arrive(page, { ...alertsPage, search: { row: '51' } })
    await expect(summary).toHaveText('Showing 51 to 52 of 52 open alerts, newest first.')
    expect(refused).toEqual([])
  })

  test('states answered in the browser: the AMR organisms table and antibiogram keeping their figures while new ones load (M1.3, D124)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'micro.head', MICRO_DASHBOARD)
    const organisms = main(page).locator('[data-slot="amr-top-organisms"]')
    const antibiogram = main(page).locator('[data-slot="amr-antibiogram"]')
    const scope = antibiogram.locator('[data-slot="antibiogram-scope"]')
    // The figures of the default 30 days on screen first.
    await expect(organisms.locator('tbody tr').first()).toBeVisible()
    const organismRows = await organisms.locator('tbody tr').count()
    const scopeBefore = ((await scope.textContent()) ?? '').trim()
    expect(scopeBefore).not.toBe('')

    // Another range: the two tables' own requests (GETs) held, so their old figures stay, named.
    const tablesApi = (url: URL) =>
      url.pathname === '/api/v1/metrics/amr.organisms' ||
      url.pathname === '/api/v1/metrics/amr.antibiogram'
    const answer = await answerGet(page, tablesApi, 'held')
    await page.getByRole('button', { name: '90 days', exact: true }).click()
    const ninetyDays = { ...MICRO_DASHBOARD, search: { range: '90d' } }
    const tableUpdating = organisms.getByText('Updating the table…', { exact: true })
    const tablesUpdating = antibiogram.getByText('Updating the tables…', { exact: true })
    await inState(page, ninetyDays, tableUpdating)
    await expect(tablesUpdating).toBeVisible()
    await expect(organisms).toHaveAttribute('aria-busy', 'true')
    await expect(antibiogram).toHaveAttribute('aria-busy', 'true')
    await expect(organisms.locator('tbody tr')).toHaveCount(organismRows)
    await expect(scope).toHaveText(scopeBefore)
    await check(page, 'Microbiology dashboard, organisms table and antibiogram updating')
    // Still the state meant once the scan is over.
    await expect(tableUpdating).toBeVisible()
    await expect(tablesUpdating).toBeVisible()

    await answer.stop()
    await arrive(page, ninetyDays)
    await expect(scope).not.toHaveText(scopeBefore)
    expect(refused).toEqual([])
  })

  test('states of the Serology result form and of Microbiology registration', async ({ page }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'serology.entry', SEROLOGY_DASHBOARD)
    // A field switched off by another answer: the titre for a non-reactive RPR, with its note.
    await visit(
      page,
      '/d/serology/results/new?test=syphilis_rpr',
      resultEntry(page, 'serology', 'syphilis_rpr'),
    )
    const titre = main(page).getByRole('combobox', { name: 'Titre (1:n)' })
    await main(page).getByRole('radio', { name: 'Reactive', exact: true }).check()
    await afterAction(page, titre)
    await expect(titre).toBeEnabled()
    await check(page, 'result entry, Syphilis RPR reactive (titre on)')
    await main(page).getByRole('radio', { name: 'Non-reactive', exact: true }).check()
    await expect(titre).toBeDisabled()
    await afterAction(page, titre)
    await check(page, 'result entry, Syphilis RPR non-reactive (titre off, with why)')
    expect(refused).toEqual([])
  })

  test('Microbiology registration with its facility list not loaded', async ({ page }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'micro.entry', MICRO_DASHBOARD)
    const answer = await answerGet(page, (url) => url.pathname === '/api/v1/facilities', 'failed')
    await visit(page, '/d/micro/samples/new', {
      kind: 'page',
      path: '/d/micro/samples/new',
      heading: 'Register sample',
      loaded: main(page).getByRole('alert').filter({
        hasText: 'The registration form could not be loaded.',
      }),
      error: true,
    })
    await expect(button(page, 'Try again')).toBeVisible()
    await check(page, 'sample registration, facility list required and not loaded')
    await answer.stop()
    expect(refused).toEqual([])
  })

  test('error pages: outside the shell (/me fails) and inside it (results fail)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'haemchem.entry', HAEM_CHEM_DASHBOARD)

    const isResults = (url: URL) => url.pathname === '/api/v1/results'
    await page.route(isResults, (route) => {
      const refused = refuseOffsetPage(route)
      if (refused) return refused
      return route.request().method() === 'GET'
        ? problemAnswer(route, 500, 'Internal Server Error')
        : route.fallback()
    })
    await page.goto('/d/haem-chem/results')
    await arrive(page, {
      kind: 'page',
      path: '/d/haem-chem/results',
      heading: 'Results',
      loaded: main(page).getByRole('alert').filter({ hasText: 'Results could not be loaded.' }),
      error: true,
    })
    await check(page, 'page-level error in the shell')
    await page.unroute(isResults)

    const isMe = (url: URL) => url.pathname === '/api/v1/me'
    await page.route(isMe, (route) =>
      route.request().method() === 'GET'
        ? problemAnswer(route, 500, 'Internal Server Error')
        : route.fallback(),
    )
    await page.goto('/d/haem-chem/results')
    await arrive(page, {
      kind: 'page',
      path: '/d/haem-chem/results',
      heading: 'This page could not be loaded',
      loaded: button(page, 'Try again'),
      error: true,
    })
    await check(page, 'error page outside the shell')
    await page.unroute(isMe)
    expect(refused).toEqual([])
  })

  test('the error page outside the shell logs no ApiError when /me fails (M1.7, C9)', async ({
    page,
  }) => {
    const refused = await guardWrites(page)
    await signIn(page, 'haemchem.entry', HAEM_CHEM_DASHBOARD)

    // Every console line and uncaught error from here on, as text only (method and status, no
    // page data: the error page shows none).
    const consoleErrors: string[] = []
    const uncaught: string[] = []
    page.on('console', (message) => {
      if (message.type() === 'error') consoleErrors.push(message.text())
    })
    page.on('pageerror', (error) => uncaught.push(error.message))

    const isMe = (url: URL) => url.pathname === '/api/v1/me'
    await page.route(isMe, (route) =>
      route.request().method() === 'GET'
        ? problemAnswer(route, 500, 'Internal Server Error')
        : route.fallback(),
    )
    await page.goto('/d/haem-chem/results')
    await arrive(page, {
      kind: 'page',
      path: '/d/haem-chem/results',
      heading: 'This page could not be loaded',
      loaded: button(page, 'Try again'),
      error: true,
    })
    await expect(main(page).getByRole('alert')).toContainText(
      'Something went wrong on the server. Try again in a few minutes.',
    )
    await page.unroute(isMe)

    // Not vacuous: the listener hears the browser's own line for the failed /me answer.
    expect(consoleErrors.some((line) => /status of 500/.test(line))).toBe(true)
    // React's report of the error the router's boundary caught (its default `onCaughtError`) is
    // gone; the browser's network lines are all that is left.
    expect(consoleErrors.filter((line) => /ApiError|API request failed/.test(line))).toEqual([])
    expect(consoleErrors.filter((line) => !/status of 500/.test(line))).toEqual([])
    expect(uncaught).toEqual([])
    expect(refused).toEqual([])
  })
})

/**
 * Haem/Chem's glucose control lots, read by the signed-in page itself with its bearer token, so
 * the read passes the browser's guard like every other request (a GET).
 */
async function readGlucoseLots(page: Page): Promise<unknown> {
  const answer = await page.evaluate(async () => {
    const { accessToken } = JSON.parse(window.sessionStorage.getItem('nphrl.session')!) as {
      accessToken: string
    }
    const response = await fetch('/api/v1/qc/lots?department=haem-chem&test=glucose', {
      headers: { Authorization: `Bearer ${accessToken}` },
    })
    return { status: response.status, body: (await response.json()) as unknown }
  })
  expect(answer.status).toBe(200)
  return answer.body
}
