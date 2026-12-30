import path from 'node:path'

import { type Page, type Response, type Route } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { findBannedRenderedStyles } from './support/bannedStyles.ts'

/*
 * The Director hub (plan S2.10b): both departments side by side with their
 * figures, the time range in the URL (30 → 90 days updates the URL and the
 * numbers), the drill-in to each dashboard, the same figures as each
 * department dashboard for the same range, and no hub for department users
 * (not in their navigation, "Page not found" at the address, 403 from the
 * API). Since S3b.10 the Director's hub also has the Microbiology (AMR)
 * panel, equal to the Microbiology dashboard for every facility, lined up
 * with Haem/Chem; the Admin's has none. Needs a running backend with the
 * seeded role logins and the 180 days of synthetic data, seeded up to today
 * (see e2e/README.md). Read-only.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the hub journeys in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the seeded backend to run the hub journeys.')

/** Today in Guyana, `yyyy-MM-dd`. */
const GUYANA_TODAY = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Guyana' }).format(
  new Date(),
)
const SEED_ANCHOR = process.env.E2E_SEED_ANCHOR
if (SEED_ANCHOR && SEED_ANCHOR !== GUYANA_TODAY) {
  throw new Error(
    `hub.spec.ts needs a backend seeded up to today (${GUYANA_TODAY}); E2E_SEED_ANCHOR is ${SEED_ANCHOR}.`,
  )
}
const SCREENSHOTS = path.resolve(import.meta.dirname, '../../.verification/stage2-s2.10b')

/** Statistics may still be prepared just after a start (503); the page asks again by itself. */
const FIGURES_TIMEOUT = 30_000

const QC_PREPARING = 'Quality-control results are being prepared'
const HAEM_CHEM = 'Haematology/Chemistry'
const SEROLOGY = 'Serology'
const MICRO = 'Microbiology'
/** The Microbiology panel's tiles (S3b.10): the dashboard's culture tiles, then resistance. */
const CULTURE_LABELS = [
  'Cultures received',
  'Blood cultures positive',
  'Blood cultures possibly contaminated',
] as const
const RESISTANCE_LABEL = 'Priority resistance, share of screened isolates'
const SCREENSHOTS_S3B10 = path.resolve(import.meta.dirname, '../../.verification/stage3b-s3b.10')

/** One priority phenotype as the API gives it: a share only from 30 screened isolates. */
function phenotypeShare(
  phenotype: string,
  resistant: number,
  screened: number,
  notScreened: number,
) {
  const tooFewIsolates = screened < 30
  const share = tooFewIsolates ? null : resistant / screened
  return {
    phenotype,
    resistant,
    screened,
    notScreened,
    tooFewIsolates,
    share,
    lower: share == null ? null : Math.max(0, share - 0.02),
    upper: share == null ? null : Math.min(1, share + 0.02),
  }
}

/** A rate as the API gives it (approximate Wilson bounds), low confidence under 30. */
function rateOf(numerator: number, denominator: number) {
  const rate = denominator === 0 ? null : numerator / denominator
  return {
    numerator,
    denominator,
    rate,
    lower: rate == null ? null : Math.max(0, rate - 0.05),
    upper: rate == null ? null : Math.min(1, rate + 0.05),
    lowConfidence: denominator > 0 && denominator < 30,
  }
}

/*
 * The candidates for the Microbiology tiles' tallest states (S3b.10, D80),
 * written into the hub answer in the browser:
 * - `small`: blood-culture rates with two-digit numerators under 30
 *   performed (interval and low-confidence note), and every phenotype too
 *   few with two-digit counts (footnote);
 * - `large`: four-digit counts everywhere, two phenotype shares with
 *   four-digit counts and one too few (footnote).
 * `marker` (resistance tile) and `cultureMarker` ("Blood cultures positive")
 * are text only that state shows.
 */
const AMR_STATES = {
  small: {
    marker: '28 of 29 screened isolates.',
    cultureMarker: '12 of 29',
    cultures: { performed: 29, rejected: 3 },
    positivity: [12, 29],
    contamination: [11, 29],
    phenotypes: () => [
      phenotypeShare('ESBL', 28, 29, 88),
      phenotypeShare('CRE', 28, 29, 88),
      phenotypeShare('MRSA', 28, 29, 88),
    ],
  },
  large: {
    marker: '412 of 1,503 screened isolates.',
    cultureMarker: '1,203 of 4,790',
    cultures: { performed: 4790, rejected: 22 },
    positivity: [1203, 4790],
    contamination: [1016, 4790],
    phenotypes: () => [
      phenotypeShare('ESBL', 412, 1503, 37),
      phenotypeShare('CRE', 1046, 2987, 120),
      phenotypeShare('MRSA', 9, 29, 4),
    ],
  },
} as const
type AmrStateName = keyof typeof AMR_STATES

/**
 * The real answer behind a routed request, asked for again once if the
 * connection fails (code review round 2: a local stall gave ETIMEDOUT).
 */
async function fetchWithRetry(route: Route) {
  try {
    return await route.fetch()
  } catch (error) {
    if (!/ECONNREFUSED|ECONNRESET|ETIMEDOUT|socket hang up/i.test(String(error))) throw error
    return route.fetch()
  }
}

/**
 * Rewrites the Microbiology panel's KPIs in every hub answer to the state
 * named in the returned object (change it, then reload). The all-specimens
 * "Cultures positive" KPI (S3b.15) is left as it is: the hub does not show it.
 */
async function routeAmrState(page: Page) {
  const shown: { state: AmrStateName } = { state: 'small' }
  await page.route(
    (url) => url.pathname === '/api/v1/hub',
    async (route) => {
      const response = await fetchWithRetry(route)
      const body = (await response.json()) as HubBody
      const state = AMR_STATES[shown.state]
      for (const entry of body.departments) {
        for (const kpi of entry.amrKpis ?? []) {
          if (!kpi.amr) continue
          const value = kpi.amr.value
          if (kpi.metric === 'amr.cultures') {
            const { performed, rejected } = state.cultures
            value.count = performed + rejected
            value.categories = [
              { category: 'NO_GROWTH', count: performed },
              { category: 'NO_SIGNIFICANT_GROWTH', count: 0 },
              { category: 'MIXED_GROWTH', count: 0 },
              { category: 'CONTAMINATED', count: 0 },
              { category: 'ORGANISM_ISOLATED', count: 0 },
              { category: 'REJECTED', count: rejected },
            ]
          } else if (kpi.metric === 'amr.positivity' && kpi.specimen === 'BLOOD') {
            // The blood tile's state; the all-specimens KPI (S3b.15) is not on the hub.
            value.rate = rateOf(state.positivity[0], state.positivity[1])
          } else if (kpi.metric === 'amr.contamination') {
            value.rate = rateOf(state.contamination[0], state.contamination[1])
          } else if (kpi.metric === 'amr.priority_resistance') {
            value.phenotypes = state.phenotypes()
          }
        }
      }
      await route.fulfill({ response, json: body })
    },
  )
  return shown
}

/** The Microbiology row's four tiles, in order. */
const AMR_TILE_LABELS = [...CULTURE_LABELS, RESISTANCE_LABEL] as const

/**
 * The Microbiology row's four tiles and the row itself, read in one browser
 * call (code review round 3), so a re-render between reads cannot mix two
 * layouts; only once the hub's figures are no longer busy. Each tile: its
 * label, its box and its natural height: its top to its last child's
 * bottom, plus its bottom padding and border (the first build's
 * `measureResistanceTile` method).
 */
async function measureRow(page: Page) {
  await expect(page.getByRole('region', { name: 'Departments' })).not.toHaveAttribute(
    'aria-busy',
    'true',
  )
  const measured = await panel(page, MICRO).evaluate((section) => {
    const row = section.querySelector(':scope > [data-slot="hub-row"]')!
    const tiles = Array.from(row.querySelectorAll(':scope > [data-slot="kpi"]')).map((tile) => {
      const box = tile.getBoundingClientRect()
      const last = tile.lastElementChild!.getBoundingClientRect()
      const style = getComputedStyle(tile)
      return {
        label: tile.querySelector(':scope > p:first-child')?.textContent ?? '',
        natural:
          last.bottom -
          box.top +
          parseFloat(style.paddingBottom) +
          parseFloat(style.borderBottomWidth),
        top: box.top,
        bottom: box.bottom,
        left: box.left,
        width: box.width,
        height: box.height,
      }
    })
    const box = row.getBoundingClientRect()
    return { tiles, row: { top: box.top, width: box.width, height: box.height } }
  })
  // The four tiles, in order.
  expect(measured.tiles.map((tile) => tile.label)).toEqual([...AMR_TILE_LABELS])
  return measured
}

/**
 * The Microbiology row at `xl` (D83): its four tiles share a top and a
 * height, the row is as tall as the tallest tile's content (within 1 px: no
 * reserve is back), and no tile's content overflows it (natural height at
 * most its height plus 1 px). Returns the measurements for printing.
 */
async function expectRowFollowsContent(page: Page, what: string) {
  const { tiles, row } = await measureRow(page)
  const tallest = Math.max(...tiles.map((tile) => tile.natural))
  for (const tile of tiles) {
    expect(Math.abs(tile.top - tiles[0]!.top), `${what}: ${tile.label} top`).toBeLessThanOrEqual(1)
    expect(
      Math.abs(tile.height - tiles[0]!.height),
      `${what}: ${tile.label} height`,
    ).toBeLessThanOrEqual(1)
    expect(tile.natural, `${what}: ${tile.label} content overflows`).toBeLessThanOrEqual(
      tile.height + 1,
    )
  }
  expect(
    Math.abs(row.height - tallest),
    `${what}: row ${Math.round(row.height)} px against the tallest content ${Math.round(tallest)} px`,
  ).toBeLessThanOrEqual(1)
  return { tiles, rowHeight: row.height, tallest }
}

interface Duration {
  minutes: number | null
  n: number
}
interface Rate {
  numerator: number
  denominator: number
  rate: number | null
}
interface QcRuns {
  runs: number
  rejected: number
  warning: number
  reviewOpen: number
}
interface MetricBody {
  value: { count: number | null; duration: Duration | null; rate: Rate | null }
  previous: { count: number | null; duration: Duration | null; rate: Rate | null } | null
}
interface HubBody {
  range: { days: number; firstDay: string; lastDay: string }
  departments: {
    department: string
    departmentName: string
    /** RESULTS, or AMR for the Microbiology panel (S3b.10). */
    kind: 'RESULTS' | 'AMR'
    /** Null for an AMR panel. */
    volume: MetricBody | null
    /** Null for an AMR panel. */
    turnaroundMedian: MetricBody | null
    positivity: { label: string; result: MetricBody } | null
    qc: { available: boolean; state: string; openRejectedRuns: number | null; runs: QcRuns | null }
    /** The Microbiology dashboard's KPI row for an AMR panel; null for RESULTS. */
    amrKpis: AmrKpiBody[] | null
  }[]
}
interface AmrKpiBody {
  metric: string
  label: string
  /** BLOOD for the blood-culture KPIs; null for all specimens ("Cultures positive", S3b.15). */
  specimen: string | null
  amr: {
    value: {
      count: number | null
      categories: { category: string; count: number }[] | null
      rate: {
        numerator: number
        denominator: number
        rate: number | null
        lower: number | null
        upper: number | null
        lowConfidence: boolean
      } | null
      phenotypes:
        | {
            phenotype: string
            resistant: number
            screened: number
            notScreened: number
            tooFewIsolates: boolean
            share: number | null
            lower: number | null
            upper: number | null
          }[]
        | null
    }
  } | null
}
interface DashboardBody {
  range: { days: number; firstDay: string; lastDay: string }
  kpis: {
    label: string
    metric: string
    test: string | null
    result: MetricBody | null
    qc: { available: boolean; state: string; result: { value: { qcStatus: QcRuns } } | null } | null
  }[]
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

/** Sign in and return the access token the backend issued (for the direct API check only). */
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
const panel = (page: Page, name: string) => page.getByRole('region', { name, exact: true })
const tileIn = (page: Page, department: string, label: string) =>
  panel(page, department).getByRole('group', { name: label, exact: true })
const updated = (page: Page) => page.locator('[data-slot="hub-updated"]')
const dashboardUpdated = (page: Page) => page.locator('[data-slot="dashboard-updated"]')

/** A successful hub answer for this preset. */
function hubAnswer(range: string) {
  return (response: Response) => {
    const url = new URL(response.url())
    return (
      url.pathname === '/api/v1/hub' &&
      url.searchParams.get('range') === range &&
      response.status() === 200
    )
  }
}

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

const formatCount = (count: number) => new Intl.NumberFormat('en-GB').format(count)

function volumeOf(body: HubBody, code: string): number {
  const entry = body.departments.find((candidate) => candidate.department === code)
  if (entry?.kind === 'AMR') {
    throw new Error(`${code} is an AMR panel (S3b.10): it has no test volume; read its amrKpis`)
  }
  const count = entry?.volume?.value.count
  if (count == null) throw new Error(`No volume for ${code} in the hub answer`)
  return count
}

/** The results panels only (S3b.10): the Microbiology panel has no volume or turnaround. */
const resultsPanels = (body: HubBody) =>
  body.departments.filter((entry) => entry.kind === 'RESULTS')

/** The Microbiology panel's cultures (`amr.cultures`) in a hub answer. */
function culturesOf(body: HubBody): number {
  const micro = body.departments.find((entry) => entry.department === 'micro')
  const count = micro?.amrKpis?.find((kpi) => kpi.metric === 'amr.cultures')?.amr?.value.count
  if (count == null) throw new Error('No Microbiology cultures in the hub answer')
  return count
}

/** Figures settled: no "Showing … while … load", the panels drawn. */
async function figuresShown(page: Page) {
  await expect(updated(page)).toHaveText(/^Figures for /, { timeout: FIGURES_TIMEOUT })
}

/** The QC tile is either the run counts or the "being prepared" text, never a count while preparing. */
async function expectQcTile(page: Page, department: string) {
  const qc = tileIn(page, department, 'QC status')
  await expect(qc).toBeVisible()
  const text = (await qc.textContent()) ?? ''
  if (text.includes(QC_PREPARING)) {
    expect(text).not.toMatch(/\d/)
  } else {
    expect(text).toMatch(/\d+ rejected(Reject|Warning|Pass)of [\d,]+ runs?, |No QC runs/)
  }
}

test.describe('Director hub (S2.10b)', () => {
  test('director: both departments with figures, and 30 → 90 days updates the URL and the numbers', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    const first = page.waitForResponse(hubAnswer('30d'), { timeout: FIGURES_TIMEOUT })
    await signIn(page, 'director', 'Director hub')
    await expect(page).toHaveURL('/hub')
    // Overview first, with the hub as the current page.
    await expect(navigation(page).getByRole('heading').first()).toHaveText('Overview')
    await expect(navigation(page).getByRole('link', { name: 'Director hub' })).toHaveAttribute(
      'aria-current',
      'page',
    )
    const body30 = (await (await first).json()) as HubBody
    // By department code: Microbiology's AMR panel sits between the two (S3b.10).
    expect(body30.departments.map((entry) => entry.department)).toEqual([
      'haem-chem',
      'micro',
      'serology',
    ])
    await figuresShown(page)
    // The Microbiology panel: its four tiles, no QC tile, every facility.
    for (const label of [...CULTURE_LABELS, RESISTANCE_LABEL]) {
      await expect(tileIn(page, MICRO, label)).toBeVisible()
    }
    await expect(tileIn(page, MICRO, 'QC status')).toHaveCount(0)
    // The answer carries the all-specimens "Cultures positive" KPI (S3b.15); the hub leaves it out.
    const micro30 = body30.departments.find((entry) => entry.department === 'micro')!
    expect(
      micro30.amrKpis?.filter((kpi) => kpi.metric === 'amr.positivity' && kpi.specimen == null),
    ).toHaveLength(1)
    await expect(tileIn(page, MICRO, 'Cultures positive')).toHaveCount(0)
    await expect(panel(page, MICRO).getByText('Cultures positive', { exact: true })).toHaveCount(0)
    await expect(panel(page, MICRO).getByText('All facilities', { exact: true })).toBeVisible()
    expect(culturesOf(body30)).toBeGreaterThan(0)
    await expect(tileIn(page, MICRO, 'Cultures received')).toContainText(
      formatCount(culturesOf(body30)),
    )
    for (const department of [HAEM_CHEM, SEROLOGY]) {
      await expect(panel(page, department)).toBeVisible()
      await expect(tileIn(page, department, 'Tests completed')).toBeVisible()
      await expect(tileIn(page, department, 'Median turnaround time')).toBeVisible()
      await expectQcTile(page, department)
    }
    await expect(tileIn(page, SEROLOGY, 'Dengue IgM positivity')).toBeVisible()
    await expect(tileIn(page, HAEM_CHEM, 'Tests completed')).toContainText(
      formatCount(volumeOf(body30, 'haem-chem')),
    )
    await expect(tileIn(page, SEROLOGY, 'Tests completed')).toContainText(
      formatCount(volumeOf(body30, 'serology')),
    )
    await expectNoBannedStyles(page)

    const answer90 = page.waitForResponse(hubAnswer('90d'), { timeout: FIGURES_TIMEOUT })
    await page.getByRole('button', { name: '90 days' }).click()
    await expect(page).toHaveURL('/hub?range=90d')
    const body90 = (await (await answer90).json()) as HubBody
    expect(body90.range.days).toBe(90)
    await figuresShown(page)
    for (const code of ['haem-chem', 'serology']) {
      // Seeded data in both windows: the figures really change.
      expect(volumeOf(body30, code)).toBeGreaterThan(0)
      expect(volumeOf(body90, code)).toBeGreaterThan(volumeOf(body30, code))
    }
    await expect(tileIn(page, HAEM_CHEM, 'Tests completed')).toContainText(
      formatCount(volumeOf(body90, 'haem-chem')),
    )
    await expect(tileIn(page, SEROLOGY, 'Tests completed')).toContainText(
      formatCount(volumeOf(body90, 'serology')),
    )
    // Cultures received changes to the API's count for 90 days (S3b.10).
    expect(culturesOf(body90)).toBeGreaterThan(culturesOf(body30))
    await expect(tileIn(page, MICRO, 'Cultures received')).toContainText(
      formatCount(culturesOf(body90)),
    )

    // Back returns to 30 days, from the URL; a reload keeps the range.
    await page.goBack()
    await expect(page).toHaveURL('/hub')
    await expect(tileIn(page, HAEM_CHEM, 'Tests completed')).toContainText(
      formatCount(volumeOf(body30, 'haem-chem')),
    )
    await page.goForward()
    await page.reload()
    await figuresShown(page)
    await expect(page.getByRole('button', { name: '90 days' })).toHaveAttribute(
      'aria-pressed',
      'true',
    )
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('the hub shows the same figures as each department dashboard for the same range', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'director', 'Director hub')
    const hubResponse = page.waitForResponse(hubAnswer('90d'), { timeout: FIGURES_TIMEOUT })
    await page.goto('/hub?range=90d')
    const hub = (await (await hubResponse).json()) as HubBody
    await figuresShown(page)

    const labels = {
      'haem-chem': ['Tests completed', 'Median turnaround time'],
      serology: ['Tests completed', 'Median turnaround time', 'Dengue IgM positivity'],
    } as const
    const hubTexts: Record<string, string[]> = {}
    // The results panels; the Microbiology panel has its own comparison below (S3b.10).
    for (const entry of resultsPanels(hub)) {
      hubTexts[entry.department] = []
      for (const label of labels[entry.department as keyof typeof labels]) {
        hubTexts[entry.department]!.push(
          (await tileIn(page, entry.departmentName, label).textContent()) ?? '',
        )
      }
    }

    for (const entry of resultsPanels(hub)) {
      const code = entry.department
      const dashboardResponse = page.waitForResponse(dashboardAnswer(code, '90d'), {
        timeout: FIGURES_TIMEOUT,
      })
      await page.goto(`/d/${code}?range=90d`)
      const dashboard = (await (await dashboardResponse).json()) as DashboardBody
      await expect(dashboardUpdated(page)).toHaveText(/^Figures for /, {
        timeout: FIGURES_TIMEOUT,
      })
      expect(dashboard.range).toEqual(hub.range)

      // The numbers, from the two answers.
      const kpi = (metric: string, test: string | null = null) =>
        dashboard.kpis.find((item) => item.metric === metric && item.test === test)
      expect(kpi('results.volume')?.result?.value.count).toBe(entry.volume?.value.count)
      expect(kpi('results.volume')?.result?.previous?.count).toBe(entry.volume?.previous?.count)
      expect(kpi('results.tat_median')?.result?.value.duration).toEqual(
        entry.turnaroundMedian?.value.duration,
      )
      expect(kpi('results.tat_median')?.result?.previous?.duration).toEqual(
        entry.turnaroundMedian?.previous?.duration,
      )
      if (entry.positivity) {
        const positivity = dashboard.kpis.find(
          (item) =>
            item.metric === 'results.positivity_rate' && item.label === entry.positivity!.label,
        )
        expect(positivity?.result?.value.rate).toEqual(entry.positivity.result.value.rate)
        expect(positivity?.result?.previous?.rate).toEqual(entry.positivity.result.previous?.rate)
      }
      const qc = kpi('qc.status')?.qc
      if (qc?.available && entry.qc.available) {
        expect(qc.result?.value.qcStatus).toEqual(entry.qc.runs)
        expect(entry.qc.openRejectedRuns).toBe(qc.result?.value.qcStatus.reviewOpen)
      }

      // And as shown: each tile reads exactly as on the dashboard.
      const shown = labels[code as keyof typeof labels]
      for (const [index, label] of shown.entries()) {
        await expect(page.getByRole('group', { name: label, exact: true })).toHaveText(
          hubTexts[code]![index]!,
        )
      }
    }
    expect(consoleProblems).toEqual([])
  })

  test('drill-in opens each department dashboard for the same range', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'director', 'Director hub')
    await figuresShown(page)
    await panel(page, HAEM_CHEM)
      .getByRole('link', { name: 'View Haematology/Chemistry dashboard' })
      .click()
    await expect(page).toHaveURL('/d/haem-chem')
    await expect(
      page.getByRole('heading', { level: 1, name: 'Haematology/Chemistry dashboard' }),
    ).toBeVisible()
    await expect(dashboardUpdated(page)).toHaveText(/^Figures for /, { timeout: FIGURES_TIMEOUT })

    await navigation(page).getByRole('link', { name: 'Director hub' }).click()
    await expect(page).toHaveURL('/hub')
    await page.getByRole('button', { name: '90 days' }).click()
    await expect(page).toHaveURL('/hub?range=90d')
    await figuresShown(page)
    await panel(page, SEROLOGY).getByRole('link', { name: 'View Serology dashboard' }).click()
    await expect(page).toHaveURL('/d/serology?range=90d')
    await expect(page.getByRole('heading', { level: 1, name: 'Serology dashboard' })).toBeVisible()
    await expect(page.getByRole('button', { name: '90 days' })).toHaveAttribute(
      'aria-pressed',
      'true',
    )
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('director: this year on the hub, by name in the URL, and the drill-in keeps it (S2.15)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'director', 'Director hub')
    await figuresShown(page)
    const today = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Guyana' }).format(
      new Date(),
    )
    const answer = page.waitForResponse(hubAnswer('year'), { timeout: FIGURES_TIMEOUT })
    await page.getByRole('button', { name: 'This year' }).click()
    await expect(page).toHaveURL('/hub?range=year')
    const body = (await (await answer).json()) as HubBody
    expect(body.range).toMatchObject({ firstDay: `${today.slice(0, 4)}-01-01`, lastDay: today })
    await figuresShown(page)
    for (const [code, name] of [
      ['haem-chem', HAEM_CHEM],
      ['serology', SEROLOGY],
    ] as const) {
      expect(volumeOf(body, code)).toBeGreaterThan(0)
      await expect(tileIn(page, name, 'Tests completed')).toContainText(
        formatCount(volumeOf(body, code)),
      )
    }
    await expect(tileIn(page, SEROLOGY, 'Dengue IgM positivity')).toBeVisible()
    await expectNoBannedStyles(page)
    if (process.env.E2E_SCREENSHOTS) {
      const shots = path.resolve(import.meta.dirname, '../../.verification/stage2-s2.15b')
      for (const [width, height] of [
        [1366, 768],
        [1920, 1080],
      ] as const) {
        await page.setViewportSize({ width, height })
        await page.screenshot({
          path: path.join(shots, `hub-year-${width}x${height}.png`),
          fullPage: true,
        })
      }
      await page.setViewportSize({ width: 1366, height: 768 })
    }

    await panel(page, SEROLOGY).getByRole('link', { name: 'View Serology dashboard' }).click()
    await expect(page).toHaveURL('/d/serology?range=year')
    await expect(page.getByRole('button', { name: 'This year' })).toHaveAttribute(
      'aria-pressed',
      'true',
    )
    await expect(dashboardUpdated(page)).toHaveText(/^Figures for /, { timeout: FIGURES_TIMEOUT })
    expect(consoleProblems).toEqual([])
  })

  /*
   * D80 (acceptance (1) and (6)): the results panels are untouched by the
   * Microbiology panel. The S2.10b alignment loop, unchanged, for the Admin
   * (no Microbiology panel) and for the Director (with it): Haem/Chem and
   * Serology side by side, rows 1 and 2 lined up; and their tiles as tall on
   * the Director's hub as on the Admin's for the same range.
   */
  test('tile rows line up across the two results panels at 1366×768, at 7, 30 and 90 days, for admin and director alike (S2.10b UI review, D80)', async ({
    browser,
  }) => {
    test.slow()
    const RESULTS_TILES = [
      [HAEM_CHEM, 'Tests completed'],
      [HAEM_CHEM, 'Median turnaround time'],
      [HAEM_CHEM, 'QC status'],
      [SEROLOGY, 'Tests completed'],
      [SEROLOGY, 'Median turnaround time'],
      [SEROLOGY, 'Dengue IgM positivity'],
      [SEROLOGY, 'QC status'],
    ] as const
    const heights: Record<string, Record<string, number>> = {}
    for (const login of ['admin', 'director']) {
      const context = await browser.newContext({ viewport: { width: 1366, height: 768 } })
      const page = await context.newPage()
      const consoleProblems = watchConsole(page)
      await signIn(page, login, 'Director hub')
      const box = async (department: string, label: string) => {
        const found = await tileIn(page, department, label).boundingBox()
        if (!found) throw new Error(`No ${label} tile in ${department}`)
        return found
      }
      for (const range of ['7 days', '30 days', '90 days']) {
        await page.getByRole('button', { name: range }).click()
        await expect(page.getByRole('button', { name: range })).toHaveAttribute(
          'aria-pressed',
          'true',
        )
        await figuresShown(page)
        // Side by side at this size.
        const left = await panel(page, HAEM_CHEM).boundingBox()
        const right = await panel(page, SEROLOGY).boundingBox()
        expect(Math.abs(left!.y - right!.y)).toBeLessThanOrEqual(1)
        expect(right!.x).toBeGreaterThan(left!.x + left!.width)
        // Row 1: the same tiles, same top and height in both panels.
        for (const label of ['Tests completed', 'Median turnaround time']) {
          const a = await box(HAEM_CHEM, label)
          const b = await box(SEROLOGY, label)
          expect(Math.abs(a.y - b.y), `${login} ${range}: ${label} top`).toBeLessThanOrEqual(1)
          expect(
            Math.abs(a.height - b.height),
            `${login} ${range}: ${label} height`,
          ).toBeLessThanOrEqual(1)
        }
        // Row 2: the QC tiles (and the positivity) start together and end together.
        const qcLeft = await box(HAEM_CHEM, 'QC status')
        const qcRight = await box(SEROLOGY, 'QC status')
        const positivity = await box(SEROLOGY, 'Dengue IgM positivity')
        for (const other of [qcRight, positivity]) {
          expect(Math.abs(qcLeft.y - other.y), `${login} ${range}: row 2 top`).toBeLessThanOrEqual(
            1,
          )
          expect(
            Math.abs(qcLeft.height - other.height),
            `${login} ${range}: row 2 height`,
          ).toBeLessThanOrEqual(1)
        }
        for (const [department, label] of RESULTS_TILES) {
          const key = `${range} ${department} ${label}`
          heights[key] ??= {}
          heights[key][login] = (await box(department, label)).height
        }
      }
      expect(consoleProblems).toEqual([])
      await context.close()
    }
    // The Microbiology panel changes nothing in the results panels (acceptance (6)).
    for (const [key, byLogin] of Object.entries(heights)) {
      expect(
        Math.abs(byLogin.director! - byLogin.admin!),
        `${key}: director vs admin`,
      ).toBeLessThanOrEqual(1)
    }
  })

  test('the Microbiology panel comes below both results panels, across the hub’s full width, with two parts (D80)', async ({
    browser,
  }) => {
    const context = await browser.newContext({ viewport: { width: 1366, height: 768 } })
    const page = await context.newPage()
    const consoleProblems = watchConsole(page)
    await signIn(page, 'director', 'Director hub')
    await figuresShown(page)
    const micro = await panel(page, MICRO).boundingBox()
    const haemChem = await panel(page, HAEM_CHEM).boundingBox()
    const serology = await panel(page, SEROLOGY).boundingBox()
    const hub = await page.getByRole('region', { name: 'Departments' }).boundingBox()
    expect(micro!.y).toBeGreaterThan(haemChem!.y + haemChem!.height)
    expect(micro!.y).toBeGreaterThan(serology!.y + serology!.height)
    expect(Math.abs(micro!.x - haemChem!.x)).toBeLessThanOrEqual(1)
    expect(Math.abs(micro!.width - hub!.width)).toBeLessThanOrEqual(1)
    // The heading block and one tile row; the row holds the four tiles in order.
    await expect(panel(page, MICRO).locator(':scope > *')).toHaveCount(2)
    const row = panel(page, MICRO).locator(':scope > [data-slot="hub-row"]')
    await expect(row).toHaveCount(1)
    await expect(row.locator('[data-slot="kpi"] > p:first-child')).toHaveText([...AMR_TILE_LABELS])
    expect(consoleProblems).toEqual([])
    await context.close()
  })

  /*
   * D83 acceptance (3) and (5): at 1280×800 and 1366×768, for 7, 30 and 90
   * days, this year and an empty range, the four Microbiology tiles share a
   * top and a height, the row is as tall as the tallest tile's content, and
   * no tile's content overflows. Each tile's empty space (its height less its
   * content) is printed for the ui-reviewer as "[hub-amr-space] …"; it is not
   * a pass mark. The row's height follows the figures on screen (D83), so
   * the D80 checks "no range changes a tile's height" and "content within the
   * reserve" are gone: a decided change of behaviour, nothing is below the row.
   */
  test('the Microbiology tiles share a top and one height that follows the figures, at every range (D83)', async ({
    browser,
  }) => {
    test.slow()
    for (const viewport of [
      { width: 1280, height: 800 },
      { width: 1366, height: 768 },
    ]) {
      const size = `${viewport.width}x${viewport.height}`
      const context = await browser.newContext({ viewport })
      const page = await context.newPage()
      const consoleProblems = watchConsole(page)
      await signIn(page, 'director', 'Director hub')
      const ranges: [string, () => Promise<void>][] = [
        ['7 days', () => page.getByRole('button', { name: '7 days' }).click()],
        ['30 days', () => page.getByRole('button', { name: '30 days' }).click()],
        ['90 days', () => page.getByRole('button', { name: '90 days' }).click()],
        ['This year', () => page.getByRole('button', { name: 'This year' }).click()],
        [
          'empty range',
          async () => {
            await page.goto('/hub?range=custom&from=2025-01-01&to=2025-01-31')
          },
        ],
      ]
      for (const [range, choose] of ranges) {
        await choose()
        if (range !== 'empty range') {
          await expect(page.getByRole('button', { name: range })).toHaveAttribute(
            'aria-pressed',
            'true',
          )
        }
        await figuresShown(page)
        if (range === 'empty range') {
          await expect(tileIn(page, MICRO, 'Cultures received')).toContainText(
            'No cultures received',
          )
        }
        await page.evaluate(() => document.fonts.ready)
        const { tiles, rowHeight } = await expectRowFollowsContent(page, `${size} ${range}`)
        for (const tile of tiles) {
          console.log(
            `[hub-amr-space] ${size} ${range} ${tile.label}: height=${Math.round(tile.height)} content=${Math.round(tile.natural)} empty=${Math.round(tile.height - tile.natural)} row=${Math.round(rowHeight)}`,
          )
        }
      }
      expect(consoleProblems).toEqual([])
      await context.close()
    }
  })

  test('the Microbiology panel shows the same figures as the Microbiology dashboard, for 90 days and this year (S3b.10)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'director', 'Director hub')
    for (const range of ['90d', 'year']) {
      const hubResponse = page.waitForResponse(hubAnswer(range), { timeout: FIGURES_TIMEOUT })
      await page.goto(`/hub?range=${range}`)
      const hub = (await (await hubResponse).json()) as HubBody
      await figuresShown(page)
      const micro = hub.departments.find((entry) => entry.department === 'micro')
      expect(micro?.kind).toBe('AMR')
      const hubTexts: string[] = []
      for (const label of CULTURE_LABELS) {
        hubTexts.push((await tileIn(page, MICRO, label).textContent()) ?? '')
      }

      const dashboardResponse = page.waitForResponse(dashboardAnswer('micro', range), {
        timeout: FIGURES_TIMEOUT,
      })
      await page.goto(`/d/micro?range=${range}`)
      const dashboard = (await (await dashboardResponse).json()) as {
        range: HubBody['range']
        kpis: unknown[]
      }
      await expect(dashboardUpdated(page)).toHaveText(/^Figures for /, {
        timeout: FIGURES_TIMEOUT,
      })
      // The same period and, as JSON, the same KPI row (every facility).
      expect(dashboard.range).toEqual(hub.range)
      expect(micro?.amrKpis).toEqual(dashboard.kpis)
      // And as shown: each culture tile reads exactly as on the dashboard.
      for (const [index, label] of CULTURE_LABELS.entries()) {
        await expect(page.getByRole('group', { name: label, exact: true })).toHaveText(
          hubTexts[index]!,
        )
      }
    }
    expect(consoleProblems).toEqual([])
  })

  test('drill-in opens the Microbiology dashboard for the same range, every facility (S3b.10)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'director', 'Director hub')
    await figuresShown(page)
    await page.getByRole('button', { name: '90 days' }).click()
    await expect(page).toHaveURL('/hub?range=90d')
    await figuresShown(page)
    await panel(page, MICRO).getByRole('link', { name: 'View Microbiology dashboard' }).click()
    await expect(page).toHaveURL('/d/micro?range=90d')
    await expect(
      page.getByRole('heading', { level: 1, name: 'Microbiology dashboard' }),
    ).toBeVisible()
    await expect(page.getByRole('button', { name: '90 days' })).toHaveAttribute(
      'aria-pressed',
      'true',
    )
    await expect(
      page.getByRole('combobox', { name: 'Facility' }).locator('option:checked'),
    ).toHaveText('All facilities')
    await expect(dashboardUpdated(page)).toHaveText(/^Figures for .*, all facilities\. Updated /, {
      timeout: FIGURES_TIMEOUT,
    })
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  /*
   * D83: the Microbiology row in the fixture states written into the hub
   * answer (culture rates from under 30 with the low-confidence note, and
   * four-digit counts; every phenotype too few, and two shares with one too
   * few). At 1280×800 and 1366×768, each plain and with a 15 px gutter on
   * `html` (the model of a real browser's scrollbar, which headless Chromium
   * does not draw): the four tiles share a top and a height, the row is as
   * tall as the tallest tile's content (the guard against a returning
   * reserve), nothing overflows; in the gutter runs the panel is 15 px
   * narrower and no "Enterobacterales" breaks across lines. At 1265×800
   * (below `xl`, a real window size) the hub is one column: the culture tiles
   * share a row, the resistance tile has its own across the row. Natural
   * heights are printed as "[hub-amr-height] …".
   */
  test('the Microbiology row is as tall as its tallest tile in each fixture state at 1280×800 and 1366×768, and stacks at 1265×800 (D83)', async ({
    browser,
  }) => {
    test.slow()
    const VIEWPORTS = [
      { width: 1280, height: 800, gutter: 0 },
      { width: 1280, height: 800, gutter: 15 },
      { width: 1366, height: 768, gutter: 0 },
      { width: 1366, height: 768, gutter: 15 },
      { width: 1265, height: 800, gutter: 0 },
    ]
    /** The panel's width in the plain run, per size, for the gutter runs. */
    const plainWidth = new Map<string, number>()
    for (const viewport of VIEWPORTS) {
      const plain = `${viewport.width}x${viewport.height}`
      const size = `${plain}${viewport.gutter ? '+scrollbar' : ''}`
      const context = await browser.newContext({
        viewport: { width: viewport.width, height: viewport.height },
      })
      if (viewport.gutter) {
        await context.addInitScript((gutter) => {
          document.addEventListener('DOMContentLoaded', () => {
            const style = document.createElement('style')
            style.textContent = `html { padding-right: ${gutter}px; }`
            document.head.append(style)
          })
        }, viewport.gutter)
      }
      const page = await context.newPage()
      const consoleProblems = watchConsole(page)
      const shown = await routeAmrState(page)
      await signIn(page, 'director', 'Director hub')
      for (const state of Object.keys(AMR_STATES) as AmrStateName[]) {
        shown.state = state
        await page.reload()
        await figuresShown(page)
        // The state is on screen in the culture tiles and in the resistance tile.
        await expect(tileIn(page, MICRO, 'Blood cultures positive')).toContainText(
          AMR_STATES[state].cultureMarker,
        )
        await expect(tileIn(page, MICRO, RESISTANCE_LABEL)).toContainText(AMR_STATES[state].marker)
        await expect(tileIn(page, MICRO, RESISTANCE_LABEL)).toContainText(
          'A share is shown from 30 screened isolates.',
        )
        await page.evaluate(() => document.fonts.ready)
        const what = `${size} ${state}`
        const panelWidth = (await panel(page, MICRO).boundingBox())!.width

        if (viewport.width < 1280) {
          // Below xl: the panels in one column.
          const haemChem = (await panel(page, HAEM_CHEM).boundingBox())!
          const serology = (await panel(page, SEROLOGY).boundingBox())!
          expect(Math.abs(serology.x - haemChem.x), `${what}: one column`).toBeLessThanOrEqual(1)
          expect(serology.y, `${what}: Serology below Haem/Chem`).toBeGreaterThan(
            haemChem.y + haemChem.height,
          )
          const { tiles, row } = await measureRow(page)
          const cultures = tiles.slice(0, 3)
          const resistance = tiles[3]!
          for (const tile of cultures) {
            expect(
              Math.abs(tile.top - cultures[0]!.top),
              `${what}: ${tile.label} top`,
            ).toBeLessThanOrEqual(1)
            expect(
              Math.abs(tile.height - cultures[0]!.height),
              `${what}: ${tile.label} height`,
            ).toBeLessThanOrEqual(1)
          }
          expect(resistance.top, `${what}: resistance tile on its own row`).toBeGreaterThan(
            Math.max(...cultures.map((tile) => tile.bottom)),
          )
          expect(
            Math.abs(resistance.width - row.width),
            `${what}: resistance tile across the row`,
          ).toBeLessThanOrEqual(1)
          for (const tile of tiles) {
            expect(tile.natural, `${what}: ${tile.label} content overflows`).toBeLessThanOrEqual(
              tile.height + 1,
            )
            console.log(
              `[hub-amr-height] ${what} ${tile.label}: natural=${Math.round(tile.natural)} height=${Math.round(tile.height)}`,
            )
          }
        } else {
          const { tiles, rowHeight } = await expectRowFollowsContent(page, what)
          for (const tile of tiles) {
            console.log(
              `[hub-amr-height] ${what} ${tile.label}: natural=${Math.round(tile.natural)} row=${Math.round(rowHeight)}`,
            )
          }
          if (viewport.gutter) {
            // The gutter narrows the panel as a real scrollbar does.
            expect(
              Math.abs(plainWidth.get(plain)! - viewport.gutter - panelWidth),
              `${what}: panel ${panelWidth.toFixed(1)} px against ${plainWidth.get(plain)!.toFixed(1)} px plain`,
            ).toBeLessThanOrEqual(1)
            // No "Enterobacterales" broken across lines at a real browser's width.
            const organisms = tileIn(page, MICRO, RESISTANCE_LABEL)
              .locator('i[data-slot="organism"]')
              .filter({ hasText: 'Enterobacterales' })
            await expect(organisms).toHaveCount(2)
            for (const rects of await organisms.evaluateAll((elements) =>
              elements.map((element) => element.getClientRects().length),
            )) {
              expect(rects, `${what}: "Enterobacterales" on one line`).toBe(1)
            }
          } else {
            plainWidth.set(plain, panelWidth)
          }
        }
        console.log(`[hub-amr-height] ${what}: panel ${panelWidth.toFixed(1)} px wide`)
      }
      expect(consoleProblems).toEqual([])
      await context.close()
    }
  })

  /*
   * D83 acceptance (4): the Microbiology panel adds no more than its own
   * height to the page: at 1366×768 with 30 days, the Director's page is at
   * most the Admin's plus the grid's row gap (32 px), the panel's heading
   * block, the row gap inside the panel (16 px), its tile row and 2 px.
   */
  test('the Microbiology panel adds only its own height to the Director’s hub at 1366×768 (D80)', async ({
    browser,
  }) => {
    test.slow()
    const length = async (login: string) => {
      const context = await browser.newContext({ viewport: { width: 1366, height: 768 } })
      const page = await context.newPage()
      await signIn(page, login, 'Director hub')
      await figuresShown(page)
      await expect(page.getByRole('button', { name: '30 days' })).toHaveAttribute(
        'aria-pressed',
        'true',
      )
      await page.evaluate(() => document.fonts.ready)
      const scrollHeight = await page.locator('#main-content').evaluate((main) => main.scrollHeight)
      let heading = 0
      let row = 0
      if (login === 'director') {
        heading =
          (await panel(page, MICRO).locator(':scope > *').first().boundingBox())?.height ?? 0
        row =
          (await panel(page, MICRO).locator(':scope > [data-slot="hub-row"]').boundingBox())
            ?.height ?? 0
      }
      await context.close()
      return { scrollHeight, heading, row }
    }
    const admin = await length('admin')
    const director = await length('director')
    const limit = admin.scrollHeight + 32 + director.heading + 16 + director.row + 2
    console.log(
      `[hub-amr-length] 1366x768 30 days: admin=${admin.scrollHeight} director=${director.scrollHeight} limit=${Math.round(limit)} (heading ${Math.round(director.heading)}, row ${Math.round(director.row)})`,
    )
    expect(director.scrollHeight).toBeLessThanOrEqual(limit)
  })

  test('admin: no Microbiology panel, and no request for Microbiology figures (S3b.10)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    const requests: string[] = []
    page.on('request', (request) => requests.push(new URL(request.url()).pathname))
    const first = page.waitForResponse(hubAnswer('30d'), { timeout: FIGURES_TIMEOUT })
    await signIn(page, 'admin', 'Director hub')
    const response = await first
    const body = (await response.json()) as HubBody
    expect(body.departments.map((entry) => entry.department)).toEqual(['haem-chem', 'serology'])
    const raw = JSON.stringify(body)
    for (const word of ['micro', 'Microbiology', 'amr.', 'culture', 'ESBL']) {
      expect(raw, word).not.toContain(word)
    }
    await figuresShown(page)
    await expect(panel(page, HAEM_CHEM)).toBeVisible()
    await expect(page.locator('body')).not.toContainText(/Microbiology|culture|ESBL|isolate/i)
    expect(
      requests.filter((path) => /^\/api\/v1\/(departments\/micro(\/|$)|metrics\/amr\.)/.test(path)),
    ).toEqual([])
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('a department user cannot reach the hub', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    const hubRequests: string[] = []
    page.on('request', (request) => {
      if (new URL(request.url()).pathname === '/api/v1/hub') hubRequests.push(request.url())
    })
    const token = await signIn(page, 'serology.entry', / dashboard$/)
    await expect(navigation(page).getByRole('link', { name: 'Director hub' })).toHaveCount(0)
    await expect(navigation(page).getByRole('heading')).toHaveText(['Serology'])

    await page.goto('/hub')
    await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    await expect(navigation(page).getByRole('heading')).toHaveText(['Serology'])
    await page.goto('/hub?range=90d')
    await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    expect(hubRequests).toEqual([])

    // The API refuses it too.
    const direct = await page.request.get('/api/v1/hub', {
      headers: { Authorization: `Bearer ${token}` },
    })
    expect(direct.status()).toBe(403)
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })
})

/*
 * Screenshots for verify-ui (1366×768 and 1920×1080), only when asked for:
 * E2E_SCREENSHOTS=1. Written to .verification/stage2-s2.10b/ (gitignored).
 */
test.describe('screenshots', () => {
  test.skip(!process.env.E2E_SCREENSHOTS, 'Set E2E_SCREENSHOTS=1 to capture screenshots.')

  for (const viewport of [
    { width: 1366, height: 768 },
    { width: 1920, height: 1080 },
  ]) {
    const size = `${viewport.width}x${viewport.height}`

    test(`hub at ${size}`, async ({ browser }) => {
      const shoot = async (page: Page, name: string) => {
        await page.evaluate(() => document.fonts.ready)
        await page.screenshot({
          path: path.join(SCREENSHOTS, `${name}-${size}.png`),
          fullPage: true,
        })
      }
      const open = async (login: string, landing: RegExp | string) => {
        const context = await browser.newContext({ viewport })
        const page = await context.newPage()
        await signIn(page, login, landing)
        return { context, page }
      }

      const director = await open('director', 'Director hub')
      await figuresShown(director.page)
      await shoot(director.page, 'hub-director-30d')
      await panel(director.page, SEROLOGY).scrollIntoViewIfNeeded()
      await shoot(director.page, 'hub-director-30d-serology')
      await director.page.getByRole('button', { name: '90 days' }).click()
      await expect(director.page).toHaveURL('/hub?range=90d')
      await figuresShown(director.page)
      await shoot(director.page, 'hub-director-90d')
      await director.page.goto('/hub?range=custom&from=2025-01-01&to=2025-01-31')
      await figuresShown(director.page)
      await shoot(director.page, 'hub-director-empty-range')
      await director.context.close()

      const admin = await open('admin', 'Director hub')
      await figuresShown(admin.page)
      await shoot(admin.page, 'hub-admin-30d')
      await admin.context.close()

      const serology = await open('serology.entry', / dashboard$/)
      await serology.page.goto('/hub')
      await expect(
        serology.page.getByRole('heading', { level: 1, name: 'Page not found' }),
      ).toBeVisible()
      await shoot(serology.page, 'hub-serology-entry-not-found')
      await serology.context.close()
    })
  }
})

/*
 * Screenshots of the hub with the Microbiology panel for verify-ui (S3b.10),
 * only with E2E_SCREENSHOTS=1, into .verification/stage3b-s3b.10/
 * (gitignored), at 1366×768, 1920×1080 and 1280×800: the Director at 7, 30
 * and 90 days, this year, an empty custom range and while a new range
 * loads; the Admin; the drill-in. Then the tallest fixture states at 1280×800.
 */
test.describe('screenshots (S3b.10)', () => {
  test.skip(!process.env.E2E_SCREENSHOTS, 'Set E2E_SCREENSHOTS=1 to capture screenshots.')

  for (const viewport of [
    { width: 1366, height: 768 },
    { width: 1920, height: 1080 },
    { width: 1280, height: 800 },
  ]) {
    const size = `${viewport.width}x${viewport.height}`

    test(`hub with Microbiology at ${size}`, async ({ browser }) => {
      // The page scrolls inside the main content, so a second shot shows the Microbiology panel.
      const shoot = async (page: Page, name: string) => {
        await page.evaluate(() => document.fonts.ready)
        await page.screenshot({
          path: path.join(SCREENSHOTS_S3B10, `${name}-${size}.png`),
          fullPage: true,
        })
        if ((await panel(page, MICRO).count()) > 0) {
          await panel(page, MICRO).scrollIntoViewIfNeeded()
          await page.screenshot({
            path: path.join(SCREENSHOTS_S3B10, `${name}-micro-${size}.png`),
            fullPage: true,
          })
        }
      }
      const open = async (login: string) => {
        const context = await browser.newContext({ viewport })
        const page = await context.newPage()
        await signIn(page, login, 'Director hub')
        await figuresShown(page)
        return { context, page }
      }

      const director = await open('director')
      const { page } = director
      for (const [button, name] of [
        ['7 days', '7d'],
        ['30 days', '30d'],
        ['90 days', '90d'],
        ['This year', 'year'],
      ] as const) {
        await page.getByRole('button', { name: button }).click()
        await expect(page.getByRole('button', { name: button })).toHaveAttribute(
          'aria-pressed',
          'true',
        )
        await figuresShown(page)
        await shoot(page, `hub-micro-director-${name}`)
      }
      await page.goto('/hub?range=custom&from=2025-01-01&to=2025-01-31')
      await figuresShown(page)
      await shoot(page, 'hub-micro-director-empty-range')

      // While a new range loads: the old panels stay, named as such.
      await page.goto('/hub')
      await figuresShown(page)
      let release: (() => void) | undefined
      const held = new Promise<void>((resolve) => (release = resolve))
      await page.route(
        (url) => url.pathname === '/api/v1/hub' && url.searchParams.get('range') === '90d',
        async (route) => {
          await held
          await route.continue()
        },
      )
      await page.getByRole('button', { name: '90 days' }).click()
      await expect(updated(page)).toHaveText(/^Showing /)
      await shoot(page, 'hub-micro-director-loading')
      release?.()
      await figuresShown(page)

      await panel(page, MICRO).getByRole('link', { name: 'View Microbiology dashboard' }).click()
      await expect(page).toHaveURL('/d/micro?range=90d')
      await expect(dashboardUpdated(page)).toHaveText(/^Figures for /, {
        timeout: FIGURES_TIMEOUT,
      })
      await shoot(page, 'hub-micro-drill-in')
      await director.context.close()

      const admin = await open('admin')
      await shoot(admin.page, 'hub-micro-admin-30d')
      await admin.context.close()
    })
  }

  // The narrowest width at xl, with the Microbiology tiles in each candidate tallest state.
  test('hub with Microbiology at 1280x800, tiles in their tallest states', async ({ browser }) => {
    const context = await browser.newContext({ viewport: { width: 1280, height: 800 } })
    const page = await context.newPage()
    const shown = await routeAmrState(page)
    await signIn(page, 'director', 'Director hub')
    for (const state of Object.keys(AMR_STATES) as AmrStateName[]) {
      shown.state = state
      await page.reload()
      await figuresShown(page)
      await expect(tileIn(page, MICRO, RESISTANCE_LABEL)).toContainText(AMR_STATES[state].marker)
      await page.evaluate(() => document.fonts.ready)
      await panel(page, MICRO).scrollIntoViewIfNeeded()
      await page.screenshot({
        path: path.join(SCREENSHOTS_S3B10, `hub-micro-tiles-${state}-1280x800.png`),
        fullPage: true,
      })
    }
    await context.close()
  })
})
