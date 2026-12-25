import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import path from 'node:path'

import { type APIRequestContext, type Page } from '@playwright/test'
import { expect, test } from './support/test.ts'

/*
 * S2.11 browser timing (plan D26), local only: CI runs `--grep-invert @perf`.
 *
 * For the department dashboard, the results table, the QC (Levey-Jennings)
 * chart, the Director hub, the Microbiology dashboard (plan S3b.15), the
 * alerts list (plan S3.7, check 3) and the audit log (plan S3.8, D72): the time
 * from navigation start until the page
 * sets `data-ready="true"` on its main content (`#main-content`), which it does
 * only once its real data is on screen, every query has settled and every
 * chart is drawn (never on an error or a "being prepared" state).
 *
 * PERF_MODE=idle (default): three full page loads each, the median must be
 * under 2 s. PERF_MODE=load (during the k6 run): one load each, reported, not
 * gated. PERF_REPORT names a JSON file for the timings (page names and
 * milliseconds only). Needs the seeded stack and the production build
 * (perf/README.md).
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
const MODE = process.env.PERF_MODE === 'load' ? 'load' : 'idle'
const REPORT = process.env.PERF_REPORT
const BUDGET_MS = 2_000
const RUNS = MODE === 'idle' ? 3 : 1

test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the seeded stack to time the pages.')

interface Timing {
  page: string
  login: string
  runsMs: number[]
  medianMs: number
  budgetMs: number
  gated: boolean
  withinBudget: boolean
}

/**
 * Adds one page's timing to PERF_REPORT (read and written again each time, so a
 * failed page, which restarts the worker, never loses the others' timings).
 */
function report(timing: Timing) {
  if (!REPORT) return
  const earlier = existsSync(REPORT)
    ? (JSON.parse(readFileSync(REPORT, 'utf8')) as { timings: Timing[] }).timings
    : []
  mkdirSync(path.dirname(REPORT), { recursive: true })
  writeFileSync(
    REPORT,
    `${JSON.stringify({ step: 'S2.11', mode: MODE, measuredAt: new Date().toISOString(), timings: [...earlier, timing] }, null, 2)}\n`,
  )
}

/** Records, in the page, when #main-content first gets data-ready="true" (ms since navigation start). */
function recordReadiness(page: Page) {
  return page.addInitScript(() => {
    const target = window as unknown as { __perfReadyAt: number | null }
    target.__perfReadyAt = null
    const observer = new MutationObserver(() => {
      const main = document.getElementById('main-content')
      if (target.__perfReadyAt === null && main?.getAttribute('data-ready') === 'true') {
        target.__perfReadyAt = performance.now()
        observer.disconnect()
      }
    })
    observer.observe(document, {
      subtree: true,
      childList: true,
      attributes: true,
      attributeFilter: ['data-ready', 'data-slot'],
    })
  })
}

async function signIn(page: Page, login: string) {
  await page.goto('/login')
  await page.getByLabel('Username').fill(login)
  await page.getByLabel('Password').fill(PASSWORD)
  await page.getByRole('button', { name: 'Sign in' }).click()
  // Signed in: the shell's navigation (the sign-in page has a level-1 heading too).
  await expect(page.getByRole('navigation', { name: 'Main navigation' })).toBeVisible()
}

/** Full page loads of `url`, each timed from navigation start to the marker. */
async function time(page: Page, name: string, login: string, url: string) {
  await recordReadiness(page)
  await signIn(page, login)
  const runs: number[] = []
  for (let run = 0; run < RUNS; run++) {
    await page.goto(url)
    const main = page.locator('#main-content')
    await expect(main).toHaveAttribute('data-ready', 'true', { timeout: 30_000 })
    // A ready page shows no error and no "being prepared" notice.
    await expect(main.getByRole('alert')).toHaveCount(0)
    await expect(main.getByText(/being prepared/i)).toHaveCount(0)
    const readyAt = await page.evaluate(
      () => (window as unknown as { __perfReadyAt: number | null }).__perfReadyAt,
    )
    expect(readyAt, 'the marker was seen').not.toBeNull()
    runs.push(Math.round(readyAt!))
  }
  const sorted = [...runs].sort((a, b) => a - b)
  const median = sorted[Math.floor(sorted.length / 2)]!
  const timing: Timing = {
    page: name,
    login,
    runsMs: runs,
    medianMs: median,
    budgetMs: BUDGET_MS,
    gated: MODE === 'idle',
    withinBudget: median < BUDGET_MS,
  }
  report(timing)
  const line = `${name} (${MODE}): ${runs.join(', ')} ms, median ${median} ms`
  test.info().annotations.push({ type: 'measured', description: line })
  console.log(line)
  if (MODE === 'idle') expect(median, `${name}: median of ${RUNS} loads`).toBeLessThan(BUDGET_MS)
}

/** The glucose level 2 lot in use (the demo story's chart), found through the API. */
async function glucoseLevel2Lot(request: APIRequestContext): Promise<string> {
  const signedIn = await request.post('/api/v1/auth/login', {
    data: { username: 'haemchem.head', password: PASSWORD },
  })
  expect(signedIn.status()).toBe(200)
  const { accessToken } = (await signedIn.json()) as { accessToken: string }
  const lots = await request.get('/api/v1/qc/lots?department=haem-chem&test=glucose', {
    headers: { Authorization: `Bearer ${accessToken}` },
  })
  expect(lots.status()).toBe(200)
  const now = Date.now()
  const current = (
    (await lots.json()) as {
      id: string
      level: number | null
      validFrom: string
      validTo: string | null
    }[]
  ).find(
    (lot) =>
      lot.level === 2 &&
      Date.parse(lot.validFrom) <= now &&
      (lot.validTo === null || Date.parse(lot.validTo) > now),
  )
  expect(current, 'a glucose level 2 lot in use').toBeDefined()
  return current!.id
}

test.describe(`page timing (${MODE})`, () => {
  test('department dashboard', { tag: '@perf' }, async ({ page }) => {
    await time(page, 'department dashboard (Haem/Chem, 30 days)', 'haemchem.head', '/d/haem-chem')
  })

  test('results table', { tag: '@perf' }, async ({ page }) => {
    await time(
      page,
      'results table (Haem/Chem, 90 days)',
      'haemchem.head',
      '/d/haem-chem/results?range=90d',
    )
  })

  test('QC chart', { tag: '@perf' }, async ({ page, request }) => {
    const lot = await glucoseLevel2Lot(request)
    await time(
      page,
      'QC chart (glucose level 2, 30 days)',
      'haemchem.head',
      `/d/haem-chem/qc/${lot}`,
    )
  })

  test('Director hub', { tag: '@perf' }, async ({ page }) => {
    await time(page, 'Director hub (30 days)', 'director', '/hub')
  })

  // Its title contains no other title, and no other name in perf/run.sh's under-load list matches
  // it (the list is matched as a regular-expression substring).
  test('Microbiology dashboard', { tag: '@perf' }, async ({ page }) => {
    await time(page, 'Microbiology dashboard (all facilities, 30 days)', 'micro.head', '/d/micro')
  })

  // The Open tab of a Lab head's alerts (S3.7 check 3); a fresh seed raises none, so it times the
  // empty state. Same rule for its title as above.
  test('Alerts list', { tag: '@perf' }, async ({ page }) => {
    await time(page, 'alerts list (open tab)', 'haemchem.head', '/alerts')
  })

  // The audit log's first page, every department (S3.8's final run, D72), as the Admin. Same rule
  // for its title as above.
  test('Audit log', { tag: '@perf' }, async ({ page }) => {
    await time(page, 'audit log (every department, first page)', 'admin', '/admin/audit')
  })
})
