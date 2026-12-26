import path from 'node:path'

import { type Locator, type Page } from '@playwright/test'
import { expect, test } from './support/test.ts'

import {
  apiAntibiogram,
  apiAntibioticNames,
  expectAntibiogram,
  expectAntibiogramFits,
  expectNamesOnlyInSlots,
  type Antibiogram,
} from './support/antibiogram.ts'
import { findBannedRenderedStyles } from './support/bannedStyles.ts'

/*
 * The planted Microbiology stories on the AMR dashboard (plan S3b.9c, S3b.8,
 * D66), READ-ONLY, against a seeded backend; the windows count back from the
 * seed's last day, E2E_SEED_ANCHOR, else today in Guyana (an anchor after
 * today is refused). The seed's 180 days hold three stories, each at one of
 * its made-up facilities (DEMO-A, DEMO-B, DEMO-C), never at a real hospital:
 *
 * 1. ESBL rise at Demo Hospital A: ESBL first isolates in the last 60 days at
 *    least twice those in the 60 days before; each complete month inside the
 *    last 60 days above the mean of the earlier complete months; the ESBL share
 *    over the last 90 days above that of the 90 days before, with at least 30
 *    screened in both; more Klebsiella pneumoniae over the same windows, and
 *    (S3b.15) in "Organisms by month, all specimens, …" over the 180 days each
 *    whole month in the last 60 days above the mean of the earlier whole months
 *    (October 2026 against June to August at the golden anchor 2026-11-16).
 * 2. CRE cluster at Demo Hospital B: at least 4 CRE first isolates over 90 days
 *    and over the cluster's 21 days (seed days 135-155), at most 1 at any other
 *    facility, none at a real facility.
 * 3. Contamination at Demo Health Centre C: over 180 days at least twice the
 *    national rate, with at least 60 performed blood cultures; at every real
 *    facility the 95% lower bound at or below the national rate, and from 60
 *    blood cultures the rate below twice it. The facility's tile ends with the
 *    all-facilities figure for the same 180 days (S3b.9d), as the dashboard
 *    endpoint answers it without a facility; "All facilities" has no such line.
 *
 * Each figure is the API's own answer (the same numbers as the backend's
 * MicroStoryAssertions), and the page is checked to show exactly those figures:
 * the month and facility tables, the tiles and the organisms table. Also the
 * 30 rule as the page shows it, and that no real facility's ESBL or MRSA share
 * stands out (the backend's check, run here at today's anchor).
 *
 * It only reads. Its checks on the real facilities fail on a database where a
 * writing spec (amr.spec.ts, micro-entry.spec.ts, culture-form.spec.ts) has
 * saved cultures at a real facility, so run it first on a fresh seed; its file
 * name sorts before theirs. Without the made-up facilities (no seed) it is
 * skipped.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the seeded backend to run the planted stories.')
test.describe.configure({ mode: 'serial' })

const GUYANA_TODAY = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Guyana' }).format(
  new Date(),
)
/**
 * The seed's last day: `E2E_SEED_ANCHOR`, else today in Guyana. Every window
 * is a custom range counted back from it, so a run that crosses midnight, or
 * a stack seeded on an earlier day, still reads the seeded days. A later
 * anchor is refused: the API never answers for days after today.
 */
const ANCHOR = process.env.E2E_SEED_ANCHOR || GUYANA_TODAY
if (!/^\d{4}-\d{2}-\d{2}$/.test(ANCHOR) || ANCHOR > GUYANA_TODAY) {
  throw new Error(
    `amr-stories.spec.ts needs E2E_SEED_ANCHOR on or before today (${GUYANA_TODAY}), as yyyy-MM-dd; it is ${ANCHOR}.`,
  )
}

const SCREENSHOTS = path.resolve(import.meta.dirname, '../../.verification/stage3b-s3b.9c')

/** The made-up facilities of the stories (MicroSeedGenerator.ESBL_FACILITY, CRE_FACILITY, CONTAMINATION_FACILITY). */
const ESBL_STORY = 'DEMO-A'
const CRE_STORY = 'DEMO-B'
const CONTAMINATION_STORY = 'DEMO-C'
const MADE_UP = [ESBL_STORY, CRE_STORY, CONTAMINATION_STORY]

/** The CRE cluster's seed days (MicroSeedGenerator.CRE_FIRST_DAY, CRE_LAST_DAY). */
const CLUSTER = [135, 155] as const

/** Statistics may still be prepared just after a start (503). */
const FIGURES_TIMEOUT = 60_000

/** `yyyy-MM-dd` plus whole days. */
function addDays(date: string, days: number): string {
  const at = new Date(`${date}T12:00:00Z`)
  at.setUTCDate(at.getUTCDate() + days)
  return at.toISOString().slice(0, 10)
}

/** The calendar date of seed day `day` (0 = first of the 180 days, 179 = the anchor). */
const seedDay = (day: number) => addDays(ANCHOR, day - 179)

interface Span {
  from: string
  to: string
}
const span = (first: number, last: number): Span => ({
  from: seedDay(first),
  to: seedDay(last),
})

const WHOLE = span(0, 179)
const LAST_60 = span(120, 179)
const LAST_30 = span(150, 179)
const PREVIOUS_60 = span(60, 119)
const LAST_90 = span(90, 179)
const PREVIOUS_90 = span(0, 89)
const CLUSTER_WEEKS = span(CLUSTER[0], CLUSTER[1])

const count = (value: number) => new Intl.NumberFormat('en-GB').format(value)

/** A share as the page writes it: 1 decimal, "31.4%". */
const percent = (share: number) =>
  `${new Intl.NumberFormat('en-GB', { minimumFractionDigits: 1, maximumFractionDigits: 1 }).format(Number((share * 100).toPrecision(15)))}%`

/** Text as a literal inside a regular expression. */
const escapeRegExp = (text: string) => text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')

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
  await expect(page.getByRole('button', { name: 'Sign out' })).toBeVisible()
}

async function bearer(page: Page) {
  const token = await page.evaluate(
    () =>
      (JSON.parse(window.sessionStorage.getItem('nphrl.session')!) as { accessToken: string })
        .accessToken,
  )
  return { Authorization: `Bearer ${token}` }
}

interface Phenotype {
  phenotype: string
  resistant: number
  screened: number
  notScreened: number
  tooFewIsolates: boolean
  share: number | null
  lower: number | null
}

interface Rate {
  numerator: number
  denominator: number
  rate: number | null
  lower: number | null
}

interface Value {
  count: number | null
  phenotypes: Phenotype[] | null
  rate: Rate | null
}

interface Series {
  facility: string | null
  range: { firstDay: string; lastDay: string }
  value: Value
  series: {
    key: string
    label: string | null
    firstDay: string | null
    lastDay: string | null
    value: Value
  }[]
}

/** `GET /metrics/amr.<name>` over a window, as the API answers it. */
async function metric(
  page: Page,
  name: string,
  over: Span,
  options: { groupBy?: string; facility?: string } = {},
): Promise<Series> {
  const query = new URLSearchParams({ department: 'micro', from: over.from, to: over.to })
  if (options.groupBy) query.set('groupBy', options.groupBy)
  if (options.facility) query.set('facility', options.facility)
  const response = await page.request.get(`/api/v1/metrics/${name}?${query}`, {
    headers: await bearer(page),
  })
  expect(response.status(), `${name} ${query}`).toBe(200)
  const body = (await response.json()) as Series
  expect(body.range).toEqual(expect.objectContaining({ firstDay: over.from, lastDay: over.to }))
  return body
}

/**
 * The contamination KPI of `GET /departments/micro/dashboard` over a window
 * for all facilities: the answer the all-facilities line on a facility's
 * contamination tile reads (S3b.9d), not the metrics endpoint.
 */
async function allFacilitiesContamination(page: Page, over: Span): Promise<Rate> {
  const query = new URLSearchParams({ from: over.from, to: over.to })
  const response = await page.request.get(`/api/v1/departments/micro/dashboard?${query}`, {
    headers: await bearer(page),
  })
  expect(response.status(), `dashboard ${query}`).toBe(200)
  const body = (await response.json()) as {
    range: { firstDay: string; lastDay: string }
    kpis: { amr: { metric: string; facility: string | null; value: Value } | null }[]
  }
  expect(body.range).toEqual(expect.objectContaining({ firstDay: over.from, lastDay: over.to }))
  const kpi = body.kpis.find((entry) => entry.amr?.metric === 'amr.contamination')
  expect(kpi, 'the contamination KPI').toBeDefined()
  expect(kpi!.amr!.facility).toBeNull()
  return kpi!.amr!.value.rate!
}

/** The all-facilities line as the page writes it (S3b.9d): "Low confidence." below 30 (D64). */
function allFacilitiesLine(rate: Rate) {
  const noun = rate.denominator === 1 ? 'blood culture' : 'blood cultures'
  const line = `All facilities: ${percent(rate.rate!)} (${count(rate.numerator)} of ${count(rate.denominator)} ${noun}).`
  return rate.denominator < 30 ? `${line} Low confidence.` : line
}

const phenotypeOf = (value: Value, name: string) =>
  value.phenotypes!.find((entry) => entry.phenotype === name)!

const pointOf = (series: Series, key: string) => {
  const point = series.series.find((entry) => entry.key === key)
  expect(point, `${key} in the series`).toBeDefined()
  return point!
}

/** True when a month point covers its whole calendar month. */
function wholeMonth(firstDay: string, lastDay: string) {
  const [year, month] = firstDay.split('-').map(Number)
  const last = new Date(Date.UTC(year!, month!, 0)).getUTCDate()
  return firstDay.endsWith('-01') && Number(lastDay.slice(8)) === last
}

/** The active facilities (`GET /facilities`): the real ones and the seed's made-up ones. */
async function facilities(page: Page) {
  const response = await page.request.get('/api/v1/facilities', { headers: await bearer(page) })
  expect(response.status()).toBe(200)
  return (await response.json()) as { code: string; name: string }[]
}

/** The real facilities: every active one but the seed's made-up ones (`DEMO-`). */
async function realFacilities(page: Page) {
  return (await facilities(page))
    .map((facility) => facility.code)
    .filter((code) => !code.startsWith('DEMO-'))
}

/** "DEMO-A – Demo Hospital A (made-up)", as the page names a facility. */
async function facilityPhrase(page: Page, code: string) {
  const entry = (await facilities(page)).find((facility) => facility.code === code)!
  return `${entry.code} – ${entry.name}`
}

/**
 * A name on the page, as a pattern: the page keeps "(made-up)" whole with a
 * word joiner (U+2060) after the hyphen (browser review, S3b.9c), which the
 * accessible name may or may not keep.
 */
const named = (text: string, whole = true) =>
  new RegExp(
    `^${escapeRegExp(text).replace(/(\p{L})-(?=\p{L})/gu, '$1-\u2060?')}${whole ? '$' : ''}`,
    'u',
  )

/** Open /d/micro on a custom window, for a facility and a resistance tab, once its figures are ready. */
async function openDashboard(
  page: Page,
  over: Span,
  options: { facility?: string; resistance?: 'cre' | 'mrsa' } = {},
) {
  const query = new URLSearchParams({ range: 'custom', from: over.from, to: over.to })
  if (options.facility) query.set('facility', options.facility)
  if (options.resistance) query.set('resistance', options.resistance)
  await page.goto(`/d/micro?${query}`)
  await expect(
    page.getByRole('heading', { level: 1, name: 'Microbiology dashboard' }),
  ).toBeVisible()
  // The page-ready marker (S2.11): tiles, every chart and the organisms table of this window in.
  await expect(page.locator('#main-content')).toHaveAttribute('data-ready', 'true', {
    timeout: FIGURES_TIMEOUT,
  })
}

/** The rows of a chart's data table (header row first), opened with "Show data table". */
async function chartTable(page: Page, title: string) {
  await page.getByRole('button', { name: named(`Show data table: ${title}`) }).click()
  const region = page.getByRole('region', { name: named(`Data table: ${title}`) })
  await expect(region).toBeVisible()
  const rows: string[][] = []
  for (const row of await region.getByRole('row').all()) {
    rows.push((await row.locator('th, td').allInnerTexts()).map((text) => text.trim()))
  }
  await page.getByRole('button', { name: named(`Hide data table: ${title}`) }).click()
  return rows
}

/** A share in a chart's table: the API's, or "Too few isolates" where it gives none. */
const shareCell = (entry: Phenotype | undefined) =>
  entry && !entry.tooFewIsolates && entry.share != null ? percent(entry.share) : 'Too few isolates'

/** A resistance chart's table equals the API's series for the phenotype, row by row. */
async function expectResistanceTable(page: Page, title: string, api: Series, phenotype: string) {
  const rows = await chartTable(page, title)
  expect(rows).toHaveLength(api.series.length + 1)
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
      expect(row[0]!.endsWith('(part month)')).toBe(!wholeMonth(point.firstDay, point.lastDay))
    } else {
      expect(row[0]).toBe(point.label)
    }
  })
  return rows
}

const tile = (page: Page, name: string) => page.getByRole('group', { name, exact: true })

const TILE_OF: Record<string, string> = {
  ESBL: 'ESBL among Enterobacterales',
  CRE: 'CRE among Enterobacterales',
  MRSA: 'MRSA among Staphylococcus aureus',
}

/** A phenotype tile reads exactly as the API decides: the share and its counts, or "Too few isolates". */
async function expectPhenotypeTile(page: Page, entry: Phenotype) {
  const box = tile(page, TILE_OF[entry.phenotype]!)
  const counts = `${entry.phenotype} in ${count(entry.resistant)} of ${count(entry.screened)} screened ${entry.screened === 1 ? 'isolate' : 'isolates'}.`
  if (entry.screened > 0) await expect(box).toContainText(counts)
  if (entry.tooFewIsolates || entry.share == null) {
    await expect(box).toContainText('Too few isolates')
    await expect(box).not.toContainText('%')
  } else {
    await expect(box).toContainText(percent(entry.share))
  }
}

interface SpecimenCounts {
  all: number
  blood: number
  urine: number
  other: number
}

/** `GET /metrics/amr.organisms` (plan S3b.15), the fields read here. */
interface Organisms {
  facility: string | null
  range: { firstDay: string; lastDay: string }
  total: SpecimenCounts
  months: { key: string; firstDay: string; lastDay: string; total: SpecimenCounts }[]
  organisms: { code: string; name: string; total: SpecimenCounts; byMonth: SpecimenCounts[] }[]
  topFive: { all: string[]; blood: string[]; urine: string[] }
}

/** First isolates per organism by specimen and by month over a window (`amr.organisms`). */
async function organisms(page: Page, over: Span, facility: string): Promise<Organisms> {
  const query = new URLSearchParams({ department: 'micro', from: over.from, to: over.to, facility })
  const response = await page.request.get(`/api/v1/metrics/amr.organisms?${query}`, {
    headers: await bearer(page),
  })
  expect(response.status(), `amr.organisms ${query}`).toBe(200)
  const body = (await response.json()) as Organisms
  expect(body.range).toEqual(expect.objectContaining({ firstDay: over.from, lastDay: over.to }))
  expect(body.facility).toBe(facility)
  return body
}

/**
 * The organisms table's row for an organism (S3b.15: "All specimens", "Blood" and "Urine"
 * columns): its "All specimens" cell, found by its column header, is exactly the API's count of
 * first isolates (`amr.top_organisms`), and the row's other cells are `amr.organisms`' blood and
 * urine counts for the same window and facility. An organism with no first isolate under all
 * specimens, blood or urine in the window has no row.
 */
async function expectOrganismRow(
  page: Page,
  title: string,
  name: string,
  first: number,
  api: Organisms,
) {
  const table = page.getByRole('table', { name: named(title, false) })
  await expect(table).toBeVisible()
  const headers = (await table.getByRole('columnheader').allInnerTexts()).map((text) => text.trim())
  const column = (label: string) => {
    const index = headers.indexOf(label)
    expect(index, `the "${label}" column of ${title} (${headers.join(' | ')})`).toBeGreaterThan(0)
    expect(headers.lastIndexOf(label), `one "${label}" column`).toBe(index)
    return index
  }
  const all = column('All specimens')
  const blood = column('Blood')
  const urine = column('Urine')
  const row = table
    .getByRole('row')
    .filter({ has: page.getByRole('rowheader', { name, exact: true }) })
  const listed = api.organisms.find((organism) => organism.name === name)
  expect(listed?.total.all ?? 0, `amr.organisms and amr.top_organisms agree on ${name}`).toBe(first)
  if (!listed || (listed.total.all === 0 && listed.total.blood === 0 && listed.total.urine === 0)) {
    await expect(row).toHaveCount(0)
    return
  }
  await expect(row).toHaveCount(1)
  const cells = row.locator('th, td')
  await expect(cells).toHaveCount(headers.length)
  await expect(cells.nth(0)).toHaveText(new RegExp(`^${escapeRegExp(name)}$`))
  await expect(cells.nth(all)).toHaveText(new RegExp(`^${escapeRegExp(count(first))}$`))
  await expect(cells.nth(blood)).toHaveText(
    new RegExp(`^${escapeRegExp(count(listed.total.blood))}$`),
  )
  await expect(cells.nth(urine)).toHaveText(
    new RegExp(`^${escapeRegExp(count(listed.total.urine))}$`),
  )
}

/** The golden anchor (SyntheticSeedIT.ANCHOR): 180 days from 21 May to 16 Nov 2026. */
const GOLDEN_ANCHOR = '2026-11-16'

/**
 * Klebsiella pneumoniae rising at a facility in "Organisms by month, all specimens, …" (plan
 * S3b.15, row 28; the e2e side of MicroSeedIT's check): over the 180 days the chart's data table
 * equals `amr.organisms`' top five for all specimens, month by month, and in the page's own
 * Klebsiella pneumoniae column each complete month inside the last 60 days (the planted ESBL
 * rise) is above the mean of the complete months before them. At the golden anchor those are
 * October 2026 against June, July and August 2026, as the plan and MicroSeedIT state.
 */
async function expectKlebsiellaRise(page: Page, title: string, api: Organisms) {
  const name = 'Klebsiella pneumoniae'
  const top = api.topFive.all.map((code) => {
    const organism = api.organisms.find((entry) => entry.code === code)
    expect(organism, `${code} of topFive.all in organisms`).toBeDefined()
    return organism!
  })
  const kp = top.findIndex((organism) => organism.code === 'KLEBSIELLA_PNEUMONIAE')
  expect(kp, `${name} among the five organisms the chart draws`).toBeGreaterThanOrEqual(0)

  await expect(page.getByRole('img', { name: named(`${title}, `, false) })).toHaveAttribute(
    'data-ready',
    'true',
  )
  const rows = await chartTable(page, title)
  expect(rows[0]).toEqual(['Month', ...top.map((organism) => organism.name)])
  expect(rows).toHaveLength(api.months.length + 1)
  api.months.forEach((month, index) => {
    const row = rows[index + 1]!
    expect(row.slice(1), `${title}, ${month.key}`).toEqual(
      top.map((organism) => count(organism.byMonth[index]!.all)),
    )
    expect(row[0]!.endsWith('(part month)'), `${month.key} part month`).toBe(
      !wholeMonth(month.firstDay, month.lastDay),
    )
  })

  // The rise, from the page's own figures.
  const inside: { key: string; value: number }[] = []
  const earlier: { key: string; value: number }[] = []
  const shown: string[] = []
  api.months.forEach((month, index) => {
    const value = Number(rows[index + 1]![kp + 1]!.replace(/,/g, ''))
    expect(Number.isInteger(value), `${name} in ${month.key}: ${rows[index + 1]![kp + 1]}`).toBe(
      true,
    )
    shown.push(`${rows[index + 1]![0]} ${value}`)
    if (!wholeMonth(month.firstDay, month.lastDay)) return
    if (month.firstDay >= LAST_60.from) inside.push({ key: month.key, value })
    else if (month.lastDay < LAST_60.from) earlier.push({ key: month.key, value })
  })
  const line = `${name} by month on the page, ${title}: ${shown.join('; ')}`
  test.info().annotations.push({ type: 'figures', description: line })
  console.log(line)
  if (ANCHOR === GOLDEN_ANCHOR) {
    expect(inside.map((month) => month.key)).toEqual(['2026-10'])
    expect(earlier.map((month) => month.key)).toEqual(['2026-06', '2026-07', '2026-08'])
  }
  expect(inside.length).toBeGreaterThan(0)
  expect(earlier.length).toBeGreaterThan(0)
  const sum = earlier.reduce((total, month) => total + month.value, 0)
  for (const month of inside) {
    // month > sum / earlier.length, in whole numbers.
    expect(
      month.value * earlier.length,
      `${name} in ${month.key} (${month.value}) above the mean of ${earlier
        .map((entry) => `${entry.key} (${entry.value})`)
        .join(', ')}`,
    ).toBeGreaterThan(sum)
  }
}

/** First isolates of Klebsiella pneumoniae at a facility over a window (`amr.top_organisms`). */
async function klebsiella(page: Page, over: Span, facility: string) {
  const top = await metric(page, 'amr.top_organisms', over, { groupBy: 'organism', facility })
  return top.series.find((point) => point.key === 'KLEBSIELLA_PNEUMONIAE')?.value.count ?? 0
}

async function expectNoBannedStyles(page: Page) {
  await page.evaluate(() => document.fonts.ready)
  expect(await findBannedRenderedStyles(page)).toEqual([])
}

/** Screenshots at 1366×768 and 1920×1080, scrolled to a part of the page (the shell scrolls inside main). */
async function shoot(page: Page, name: string, scrollTo?: Locator) {
  if (!process.env.E2E_SCREENSHOTS) return
  for (const viewport of [
    { width: 1366, height: 768 },
    { width: 1920, height: 1080 },
  ]) {
    await page.setViewportSize(viewport)
    await page.evaluate(() => document.fonts.ready)
    if (scrollTo) await scrollTo.scrollIntoViewIfNeeded()
    await page.screenshot({
      path: path.join(SCREENSHOTS, `${name}-${viewport.width}x${viewport.height}.png`),
    })
  }
  await page.setViewportSize({ width: 1366, height: 768 })
}

const resistanceHeading = (page: Page) =>
  page.getByRole('heading', { level: 2, name: 'Priority resistance by month and facility' })

test.describe('planted Microbiology stories (seeded, read-only)', () => {
  test.beforeEach(async ({ page }) => {
    test.setTimeout(180_000)
    await signIn(page, 'micro.head')
    const codes = (await facilities(page)).map((facility) => facility.code)
    test.skip(
      !MADE_UP.every((code) => codes.includes(code)),
      'Needs the seeded Microbiology data (S3b.8): the made-up facilities DEMO-A, DEMO-B and DEMO-C are not listed.',
    )
  })

  test('the ESBL rise at Demo Hospital A', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    const where = await facilityPhrase(page, ESBL_STORY)

    // Counts: the last 60 days at least twice the 60 before.
    const last60 = phenotypeOf(
      (await metric(page, 'amr.priority_resistance', LAST_60, { facility: ESBL_STORY })).value,
      'ESBL',
    )
    const previous60 = phenotypeOf(
      (await metric(page, 'amr.priority_resistance', PREVIOUS_60, { facility: ESBL_STORY })).value,
      'ESBL',
    )
    expect(last60.resistant).toBeGreaterThanOrEqual(2 * previous60.resistant)

    // By month over the 180 days: each complete month inside the last 60 days above the mean of
    // the earlier complete months; the page's month table shows exactly these counts.
    const byMonth = await metric(page, 'amr.priority_resistance', WHOLE, {
      groupBy: 'month',
      facility: ESBL_STORY,
    })
    const inside: number[] = []
    const earlier: number[] = []
    for (const point of byMonth.series) {
      if (!wholeMonth(point.firstDay!, point.lastDay!)) continue
      const resistant = phenotypeOf(point.value, 'ESBL').resistant
      if (point.firstDay! >= LAST_60.from) inside.push(resistant)
      else if (point.lastDay! < LAST_60.from) earlier.push(resistant)
    }
    expect(inside.length).toBeGreaterThan(0)
    expect(earlier.length).toBeGreaterThan(0)
    const earlierMean = earlier.reduce((sum, value) => sum + value, 0) / earlier.length
    for (const resistant of inside) expect(resistant).toBeGreaterThan(earlierMean)

    await openDashboard(page, WHOLE, { facility: ESBL_STORY })
    await expectResistanceTable(page, `ESBL by month, ${where}`, byMonth, 'ESBL')
    // The rise shows in the organisms chart too (S3b.15): Klebsiella pneumoniae by month.
    await expectKlebsiellaRise(
      page,
      `Organisms by month, all specimens, ${where}`,
      await organisms(page, WHOLE, ESBL_STORY),
    )
    // The shared D51 lists (src/test/d51.ts, read from the backend's test resources; S3b.12), over
    // the text outside the antibiogram's name slots (S3b.13): names only there, from the API.
    await expectNamesOnlyInSlots(page, await apiAntibioticNames(page, await bearer(page)))
    await expectNoBannedStyles(page)
    await shoot(page, 'stories-esbl-demo-a-180d-by-month', resistanceHeading(page))

    // Shares: the last 90 days above the 90 before, at least 30 screened in both; the tile shows each.
    const last90 = phenotypeOf(
      (await metric(page, 'amr.priority_resistance', LAST_90, { facility: ESBL_STORY })).value,
      'ESBL',
    )
    const previous90 = phenotypeOf(
      (await metric(page, 'amr.priority_resistance', PREVIOUS_90, { facility: ESBL_STORY })).value,
      'ESBL',
    )
    for (const share of [last90, previous90]) {
      expect(share.screened).toBeGreaterThanOrEqual(30)
      expect(share.tooFewIsolates).toBe(false)
      expect(share.share).not.toBeNull()
    }
    expect(last90.share!).toBeGreaterThan(previous90.share!)
    await openDashboard(page, PREVIOUS_90, { facility: ESBL_STORY })
    await expectPhenotypeTile(page, previous90)
    await openDashboard(page, LAST_90, { facility: ESBL_STORY })
    await expectPhenotypeTile(page, last90)
    await shoot(page, 'stories-esbl-demo-a-last-90d')

    // Klebsiella pneumoniae: more first isolates over the last 60 and the last 90 days; the
    // organisms table shows each count.
    const kpLast60 = await klebsiella(page, LAST_60, ESBL_STORY)
    const kpPrevious60 = await klebsiella(page, PREVIOUS_60, ESBL_STORY)
    expect(kpLast60).toBeGreaterThan(kpPrevious60)
    expect(await klebsiella(page, LAST_90, ESBL_STORY)).toBeGreaterThan(
      await klebsiella(page, PREVIOUS_90, ESBL_STORY),
    )
    await openDashboard(page, LAST_60, { facility: ESBL_STORY })
    await expectOrganismRow(
      page,
      `Top organisms, ${where}`,
      'Klebsiella pneumoniae',
      kpLast60,
      await organisms(page, LAST_60, ESBL_STORY),
    )
    await openDashboard(page, PREVIOUS_60, { facility: ESBL_STORY })
    await expectOrganismRow(
      page,
      `Top organisms, ${where}`,
      'Klebsiella pneumoniae',
      kpPrevious60,
      await organisms(page, PREVIOUS_60, ESBL_STORY),
    )
    expect(consoleProblems).toEqual([])
  })

  test('the CRE cluster at Demo Hospital B, and no CRE at a real facility', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    const where = await facilityPhrase(page, CRE_STORY)

    for (const [over, name] of [
      [LAST_90, '90 days'],
      [WHOLE, '180 days'],
    ] as const) {
      const byFacility = await metric(page, 'amr.priority_resistance', over, {
        groupBy: 'facility',
      })
      expect(byFacility.series.map((point) => point.key)).toContain(CRE_STORY)
      for (const point of byFacility.series) {
        const cre = phenotypeOf(point.value, 'CRE').resistant
        if (!point.key.startsWith('DEMO-')) expect(cre, `CRE at ${point.key}, ${name}`).toBe(0)
        if (point.key === CRE_STORY)
          expect(cre, `CRE at ${CRE_STORY}, ${name}`).toBeGreaterThanOrEqual(4)
        else expect(cre, `CRE at ${point.key}, ${name}`).toBeLessThanOrEqual(1)
      }
      // The page's CRE facility table shows exactly these counts: the cluster, and 0 at every real hospital.
      await openDashboard(page, over, { resistance: 'cre' })
      await expect(
        page.getByRole('tablist', { name: 'Resistance shown' }).getByRole('tab', { name: 'CRE' }),
      ).toHaveAttribute('aria-selected', 'true')
      await expectResistanceTable(page, 'CRE by facility, all facilities', byFacility, 'CRE')
      if (over === LAST_90) {
        await expectNoBannedStyles(page)
        await shoot(
          page,
          'stories-cre-90d-by-facility',
          page.getByRole('figure', { name: 'CRE by facility, all facilities' }),
        )
      }
    }

    // The cluster's own 21 days, for the cluster facility: at least 4, on the tile and in the month table.
    const weeks = await metric(page, 'amr.priority_resistance', CLUSTER_WEEKS, {
      facility: CRE_STORY,
    })
    const cre = phenotypeOf(weeks.value, 'CRE')
    expect(cre.resistant).toBeGreaterThanOrEqual(4)
    await openDashboard(page, CLUSTER_WEEKS, { facility: CRE_STORY, resistance: 'cre' })
    await expectPhenotypeTile(page, cre)
    await expectResistanceTable(
      page,
      `CRE by month, ${where}`,
      await metric(page, 'amr.priority_resistance', CLUSTER_WEEKS, {
        groupBy: 'month',
        facility: CRE_STORY,
      }),
      'CRE',
    )
    await shoot(page, 'stories-cre-demo-b-cluster-weeks', resistanceHeading(page))
    expect(consoleProblems).toEqual([])
  })

  test('the contamination at Demo Health Centre C, and none standing out at a real facility', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    const byFacility = await metric(page, 'amr.contamination', WHOLE, { groupBy: 'facility' })
    const national = byFacility.value.rate!
    expect(national.rate).not.toBeNull()
    const story = pointOf(byFacility, CONTAMINATION_STORY).value.rate!
    expect(story.denominator).toBeGreaterThanOrEqual(60)
    expect(story.rate!).toBeGreaterThanOrEqual(2 * national.rate!)

    const realCodes = await realFacilities(page)
    let real = 0
    for (const point of byFacility.series) {
      if (point.key.startsWith('DEMO-')) continue
      real++
      const rate = point.value.rate!
      if (rate.denominator === 0) continue
      expect(rate.lower!, `95% lower bound at ${point.key}`).toBeLessThanOrEqual(national.rate!)
      if (rate.denominator >= 60) {
        expect(rate.rate!, `contamination at ${point.key}`).toBeLessThan(2 * national.rate!)
      }
    }
    // Every real facility (`GET /facilities` without the made-up ones) is in the series.
    expect(real).toBe(realCodes.length)
    expect(
      byFacility.series.map((point) => point.key).filter((key) => !key.startsWith('DEMO-')),
    ).toEqual(expect.arrayContaining(realCodes))

    // The tiles show the API's rates: the story facility's, and the national one.
    const contaminated = 'Blood cultures possibly contaminated'
    await openDashboard(page, WHOLE, { facility: CONTAMINATION_STORY })
    await expect(tile(page, contaminated)).toContainText(percent(story.rate!))
    await expect(tile(page, contaminated)).toContainText(
      `${count(story.numerator)} of ${count(story.denominator)} performed blood cultures recorded as possible contamination.`,
    )
    // And, last in the tile, the all-facilities figure for the same 180 days (S3b.9d), exactly as
    // the dashboard endpoint answers it without a facility.
    const allFacilities = await allFacilitiesContamination(page, WHOLE)
    expect(allFacilities.denominator).toBeGreaterThan(0)
    expect(allFacilities.rate).not.toBeNull()
    const reference = tile(page, contaminated).getByText(/^All facilities:/)
    await expect(reference).toHaveText(allFacilitiesLine(allFacilities))
    await expect(tile(page, contaminated).locator(':scope > :last-child')).toHaveText(
      allFacilitiesLine(allFacilities),
    )
    await expectNoBannedStyles(page)
    await shoot(page, 'stories-contamination-demo-c-180d')
    await openDashboard(page, WHOLE)
    await expect(tile(page, contaminated)).toContainText(percent(national.rate!))
    // "All facilities" chosen: no all-facilities line.
    await expect(tile(page, contaminated).getByText(/^All facilities:/)).toHaveCount(0)
    expect(consoleProblems).toEqual([])
  })

  test('the 30 rule on the page, and no real facility’s ESBL or MRSA share standing out', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)

    // Nationally over the 180 days, the ESBL share is given for the whole period and every
    // complete month, and the page's month table prints each.
    const national = await metric(page, 'amr.priority_resistance', WHOLE, { groupBy: 'month' })
    const whole = phenotypeOf(national.value, 'ESBL')
    expect(whole.tooFewIsolates).toBe(false)
    expect(whole.share).not.toBeNull()
    let complete = 0
    for (const point of national.series) {
      if (!wholeMonth(point.firstDay!, point.lastDay!)) continue
      complete++
      expect(
        phenotypeOf(point.value, 'ESBL').share,
        `national ESBL share in ${point.key}`,
      ).not.toBeNull()
    }
    expect(complete).toBeGreaterThanOrEqual(4)
    await openDashboard(page, WHOLE)
    await expectPhenotypeTile(page, whole)
    await expectResistanceTable(page, 'ESBL by month, all facilities', national, 'ESBL')

    // A small real hospital's months: "Too few isolates" with its counts, never a share.
    let shown = false
    for (const code of ['MDRH', 'LRH', 'MRH', 'BRH', 'FWH', 'SRH', 'LHC']) {
      const byMonth = await metric(page, 'amr.priority_resistance', WHOLE, {
        groupBy: 'month',
        facility: code,
      })
      const index = byMonth.series.findIndex((point) => {
        const esbl = phenotypeOf(point.value, 'ESBL')
        return esbl.tooFewIsolates && esbl.screened > 0
      })
      if (index < 0) continue
      await openDashboard(page, WHOLE, { facility: code })
      const rows = await expectResistanceTable(
        page,
        `ESBL by month, ${await facilityPhrase(page, code)}`,
        byMonth,
        'ESBL',
      )
      expect(rows[index + 1]![4]).toBe('Too few isolates')
      await shoot(page, `stories-30-rule-${code.toLowerCase()}-180d`, resistanceHeading(page))
      shown = true
      break
    }
    expect(shown).toBe(true)

    // No real facility's ESBL or MRSA share stands out (privacy review, D66): from 30 screened
    // isolates over the 180 days, its 95% lower bound is at or below the national share.
    const byFacility = await metric(page, 'amr.priority_resistance', WHOLE, { groupBy: 'facility' })
    let esblChecked = 0
    for (const name of ['ESBL', 'MRSA']) {
      const nationalShare = phenotypeOf(byFacility.value, name).share
      expect(nationalShare).not.toBeNull()
      for (const point of byFacility.series) {
        const entry = phenotypeOf(point.value, name)
        if (point.key.startsWith('DEMO-') || entry.screened < 30) continue
        if (name === 'ESBL') esblChecked++
        expect(
          entry.lower!,
          `${name} share at the real facility ${point.key} stands out (95% lower bound ${entry.lower} above the national ${nationalShare}). ` +
            'This is a finding about the synthetic seed at this anchor, to report under D66 (no story may sit at a real hospital), not a bug in the page.',
        ).toBeLessThanOrEqual(nationalShare!)
      }
    }
    expect(esblChecked).toBeGreaterThanOrEqual(1)
    expect(consoleProblems).toEqual([])
  })
})

/*
 * The antibiogram (plan S3b.13, U5d; rows 28, 30 and 31, e2e halves), read-only on the seed:
 * nationally and at DEMO-A, over the last 30 and the 180 days, for micro.head and the Director.
 * Every expectation comes from the API's own answers (no seeded figure is pinned): the section
 * equals `amr.antibiogram` by the page's rules, each organism's first isolates equal
 * `amr.top_organisms` and the organisms table's "All specimens" cell, and antibiotic names appear
 * only in their slots.
 */

const SCREENSHOTS_ANTIBIOGRAM = path.resolve(
  import.meta.dirname,
  '../../.verification/stage3b-s3b.13',
)

/** The section at 1366×768 and 1920×1080, scrolled into view (row 40). */
async function shootAntibiogram(page: Page, name: string) {
  if (!process.env.E2E_SCREENSHOTS) return
  const section = page.getByRole('region', { name: 'Antibiogram', exact: true })
  for (const viewport of [
    { width: 1366, height: 768 },
    { width: 1920, height: 1080 },
  ]) {
    await page.setViewportSize(viewport)
    await page.evaluate(() => document.fonts.ready)
    await section.scrollIntoViewIfNeeded()
    await page.screenshot({
      path: path.join(SCREENSHOTS_ANTIBIOGRAM, `${name}-${viewport.width}x${viewport.height}.png`),
    })
  }
  await page.setViewportSize({ width: 1366, height: 768 })
}

/** The organisms table's "All specimens" cell per organism name, read in one browser call. */
async function allSpecimensCells(page: Page, title: string): Promise<Record<string, string>> {
  const table = page.getByRole('table', { name: named(title, false) })
  await expect(table).toBeVisible()
  return table.evaluate((element) => {
    const headers = Array.from(element.querySelectorAll('thead th')).map(
      (th) => th.textContent?.trim() ?? '',
    )
    const all = headers.indexOf('All specimens')
    return Object.fromEntries(
      Array.from(element.querySelectorAll('tbody tr')).map((row) => {
        const cells = Array.from(row.querySelectorAll('th, td'))
        return [cells[0]!.textContent!.trim(), cells[all]!.textContent!.trim()]
      }),
    )
  })
}

/**
 * Opens the window (and facility) and checks the antibiogram against the API: the section by
 * the page's rules, first isolates against `amr.top_organisms` and the organisms table, and
 * names only in their slots. Returns the API's answer.
 */
async function expectAntibiogramWindow(page: Page, over: Span, facility?: string) {
  const headers = await bearer(page)
  const api: Antibiogram = await apiAntibiogram(page, headers, {
    from: over.from,
    to: over.to,
    ...(facility ? { facility } : {}),
  })
  expect(api.range).toEqual(expect.objectContaining({ firstDay: over.from, lastDay: over.to }))
  expect(api.facility).toBe(facility ?? null)
  await openDashboard(page, over, facility ? { facility } : {})
  const where = facility ? await facilityPhrase(page, facility) : 'all facilities'
  await expectAntibiogram(page, api, where)

  // Row 31: each listed organism's first isolates are the top organisms' count, as the
  // organisms table's "All specimens" cell shows it.
  const top = await metric(page, 'amr.top_organisms', over, {
    groupBy: 'organism',
    ...(facility ? { facility } : {}),
  })
  const allCells = await allSpecimensCells(page, `Top organisms, ${where}`)
  for (const panel of api.panels) {
    for (const organism of panel.organisms) {
      const fromTop = top.series.find((point) => point.key === organism.code)?.value.count ?? 0
      expect(organism.firstIsolates, `${organism.name}: amr.top_organisms`).toBe(fromTop)
      expect(allCells[organism.name], `${organism.name}: "All specimens" on the page`).toBe(
        count(organism.firstIsolates),
      )
    }
  }
  await expectNamesOnlyInSlots(page, await apiAntibioticNames(page, headers))
  await expectNoBannedStyles(page)
  return api
}

const cellsOf = (api: Antibiogram) =>
  api.panels.flatMap((panel) => panel.organisms.flatMap((organism) => organism.cells))

test.describe('the antibiogram on the seed (S3b.13, read-only)', () => {
  test.beforeEach(async ({ page }) => {
    test.setTimeout(180_000)
    await signIn(page, 'micro.head')
    const codes = (await facilities(page)).map((facility) => facility.code)
    test.skip(
      !MADE_UP.every((code) => codes.includes(code)),
      'Needs the seeded Microbiology data (S3b.8): the made-up facilities DEMO-A, DEMO-B and DEMO-C are not listed.',
    )
  })

  test('micro.head: nationally and at Demo Hospital A, over 30 and 180 days, as the API answers', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    const national180 = await expectAntibiogramWindow(page, WHOLE)
    // The seeded letters are there: some cell has a share over the 180 days (row 24's rule, not
    // a figure).
    expect(cellsOf(national180).some((cell) => cell.state === 'PERCENT')).toBe(true)
    await shootAntibiogram(page, 'antibiogram-national-180d')

    const demoA180 = await expectAntibiogramWindow(page, WHOLE, ESBL_STORY)
    await shootAntibiogram(page, 'antibiogram-demo-a-180d')

    const national30 = await expectAntibiogramWindow(page, LAST_30)
    await shootAntibiogram(page, 'antibiogram-national-30d')
    const demoA30 = await expectAntibiogramWindow(page, LAST_30, ESBL_STORY)
    await shootAntibiogram(page, 'antibiogram-demo-a-30d')

    // Over 30 days some cell is under the minimum (row 24's rule).
    expect(
      [...cellsOf(national30), ...cellsOf(demoA30)].some(
        (cell) => cell.state === 'TOO_FEW_ISOLATES',
      ),
    ).toBe(true)
    // The API gives no share under its minimum, in any window.
    for (const api of [national180, demoA180, national30, demoA30]) {
      for (const cell of cellsOf(api)) {
        if (cell.tested < api.minimumTested) expect(cell.susceptibleShare).toBeNull()
      }
    }
    expect(consoleProblems).toEqual([])
  })

  test('the seeded tables fit at 1366×768 and 1920×1080 (row 30)', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    for (const viewport of [
      { width: 1366, height: 768 },
      { width: 1920, height: 1080 },
    ]) {
      await page.setViewportSize(viewport)
      await openDashboard(page, WHOLE)
      const measured = await expectAntibiogramFits(page)
      // The seeded panel's widest table, Enterobacterales, is among them.
      expect(measured.tables.map((table) => table.caption)).toContain('Enterobacterales')
    }
    await page.setViewportSize({ width: 1366, height: 768 })
    expect(consoleProblems).toEqual([])
  })
})

test.describe('the antibiogram for the Director (S3b.13, read-only)', () => {
  test.beforeEach(async ({ page }) => {
    test.setTimeout(180_000)
    await signIn(page, 'director')
    const codes = (await facilities(page)).map((facility) => facility.code)
    test.skip(
      !MADE_UP.every((code) => codes.includes(code)),
      'Needs the seeded Microbiology data (S3b.8): the made-up facilities DEMO-A, DEMO-B and DEMO-C are not listed.',
    )
  })

  test('the Director sees the same antibiogram, nationally over 180 days and at Demo Hospital A over 30', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await expectAntibiogramWindow(page, WHOLE)
    await shootAntibiogram(page, 'antibiogram-national-180d-director')
    await expectAntibiogramWindow(page, LAST_30, ESBL_STORY)
    await shootAntibiogram(page, 'antibiogram-demo-a-30d-director')
    expect(consoleProblems).toEqual([])
  })

  /*
   * S3.7 check 6 (D88), its antibiogram line, as the Director through the API on a fresh seed:
   * at every facility whose code does not start with DEMO-, every Enterobacterales row of
   * `amr.antibiogram` reads IPM `susceptible` equal to `tested`. The seed records carbapenem
   * I or R only with its planted CRE at the made-up facilities (D66), so a failure here is a
   * finding about the seed; on the walk-through's database it means a test wrote there.
   */
  test('check 6: at every real facility, IPM susceptible equals tested in each Enterobacterales row', async ({
    page,
  }) => {
    const headers = await bearer(page)
    const real = await realFacilities(page)
    expect(real.length, 'real facilities listed').toBeGreaterThan(0)
    let ipmTested = 0
    for (const facility of real) {
      const api = await apiAntibiogram(page, headers, { from: WHOLE.from, to: WHOLE.to, facility })
      expect(api.facility).toBe(facility)
      const panel = api.panels.find((entry) => entry.group === 'ENTEROBACTERALES')
      expect(panel, `the Enterobacterales panel at ${facility}`).toBeDefined()
      expect(panel!.antibiotics.map((antibiotic) => antibiotic.code)).toContain('IPM')
      for (const organism of panel!.organisms) {
        const ipm = organism.cells.find((cell) => cell.antibiotic === 'IPM')
        expect(ipm, `${organism.name} at ${facility}: an IPM cell`).toBeDefined()
        expect(ipm!.susceptible, `${organism.name} at ${facility}: IPM susceptible`).toBe(
          ipm!.tested,
        )
        ipmTested += ipm!.tested
      }
    }
    // The check reads letters, not empty rows: the seed records IPM at the real facilities.
    expect(ipmTested).toBeGreaterThan(0)
  })
})
