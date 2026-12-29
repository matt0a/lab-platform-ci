import path from 'node:path'

import { type Locator, type Page } from '@playwright/test'
import { expect, test } from './support/test.ts'

import {
  apiAntibiogram,
  apiAntibioticNames,
  expectAntibiogram,
  expectAntibiogramFits,
  expectNamesOnlyInSlots,
  routeWidestAntibiogram,
} from './support/antibiogram.ts'
import { findBannedRenderedStyles } from './support/bannedStyles.ts'
import {
  realFacilityWritesAllowed,
  REAL_FACILITY_WRITES_FLAG,
  requireRealFacilityWrites,
} from './support/realFacilityWrites.ts'

/*
 * The Microbiology (AMR) dashboard (plan S3b.9b, S3b.9c), against a running
 * backend with the seeded role logins (see e2e/README.md). The seed writes
 * Microbiology data from S3b.8, with its planted stories at three made-up
 * facilities (D66); this spec does not depend on it: `micro.head` first enters
 * two blood cultures itself, at two real facilities, the way
 * micro-entry.spec.ts does. It then opens /d/micro: "All facilities" by
 * default, the figures equal to the API's; the charts (priority resistance by
 * month and by facility, positivity by specimen, top organisms) drawn, their
 * data tables equal to the API's own series; choosing a facility puts it in
 * the URL and changes the figures and the charts; the ESBL tile and chart
 * shares show the share or "Too few isolates" exactly as the API decides (the
 * data here grows with every run and with the seed, so the fixed below-30 and
 * at-30 cases are Vitest's); a newly saved CRE culture appears in the CRE
 * charts; an unknown facility in the URL is "not found" with a way back. The
 * Admin and a Haem/Chem user get "Page not found", and the antibiogram API refuses them.
 * The antibiogram (S3b.13), read-only: equal to the API with names only in their slots, and a
 * routed answer of 11 columns of the widest figures fits at 1366 and 1920 wide. Serial: the dashboard
 * journey reads the cultures the first test saves.
 *
 * It WRITES resistant cultures at real facilities: never run it against the
 * demo or rehearsal database (S3b.8, D66). The planted stories are
 * amr-stories.spec.ts, which only reads and runs first on a fresh seed.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the AMR dashboard journey in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the backend to run the AMR dashboard journey.')
// The two tests that enter cultures at real facilities call requireRealFacilityWrites() first
// (D66); the outsiders' "Page not found" only read and run without it. The Director's view only
// reads too, but reads the cultures those two saved, so it skips with them (S3.6).
test.describe.configure({ mode: 'serial' })

const SCREENSHOTS = path.resolve(import.meta.dirname, '../../.verification/stage3b-s3b.9c')
/** The antibiogram's screenshots (S3b.13, row 40). */
const SCREENSHOTS_ANTIBIOGRAM = path.resolve(
  import.meta.dirname,
  '../../.verification/stage3b-s3b.13',
)

/** The facility the dashboard is filtered to, and the second one that makes the national figure larger. */
const FACILITY = { code: 'LRH', name: 'Lethem Regional Hospital', region: '9' }
const OTHER_FACILITY = { code: 'MDRH', name: 'Mahdia Regional Hospital', region: '8' }

/** Console errors and warnings, from the moment it is called. */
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

/** The signed-in tab's bearer token, for the direct API reads. */
async function bearer(page: Page) {
  const token = await page.evaluate(
    () =>
      (JSON.parse(window.sessionStorage.getItem('nphrl.session')!) as { accessToken: string })
        .accessToken,
  )
  return { Authorization: `Bearer ${token}` }
}

async function expectNoBannedStyles(page: Page) {
  await page.evaluate(() => document.fonts.ready)
  expect(await findBannedRenderedStyles(page)).toEqual([])
}

/**
 * Screenshots at 1366×768 and 1920×1080. The app shell scrolls inside main,
 * so a part further down is first scrolled into view (`scrollTo`).
 */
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
      fullPage: true,
    })
  }
  await page.setViewportSize({ width: 1366, height: 768 })
}

const nav = (page: Page) => page.getByRole('navigation', { name: 'Main navigation' })
const isPost = (suffix: string) => (response: { url(): string; request(): { method(): string } }) =>
  response.request().method() === 'POST' && response.url().endsWith(suffix)
const kpi = (page: Page, name: string) => page.getByRole('group', { name, exact: true })
const count = (value: number) => new Intl.NumberFormat('en-GB').format(value)

interface Culture {
  facility: typeof FACILITY
  category: 'Organism isolated' | 'No growth'
  /** The isolate of an "Organism isolated" culture (default: an ESBL Escherichia coli). */
  isolate?: { organism: string; phenotype: 'ESBL' | 'CRE' }
}

/** Register a blood sample from the facility and save its culture, as the forms do. */
async function enterCulture(
  page: Page,
  { facility, category, isolate = { organism: 'ESCHERICHIA_COLI', phenotype: 'ESBL' } }: Culture,
) {
  await nav(page).getByRole('link', { name: 'Register sample' }).click()
  await expect(page).toHaveURL(/\/d\/micro\/samples\/new$/)
  await expect(page.getByRole('textbox', { name: 'Patient code' })).toBeEnabled()
  await page.getByRole('radio', { name: 'Male', exact: true }).check()
  await page.getByRole('combobox', { name: 'Age band' }).selectOption('25-34')
  await page.getByRole('combobox', { name: 'Region' }).selectOption(facility.region)
  await page.getByRole('combobox', { name: 'Facility' }).selectOption(facility.code)
  // Received now (the form's default, Guyana time); one minute back keeps it out of the future.
  const time = page.getByRole('textbox', { name: 'Time received (24-hour, Guyana time)' })
  const [hours, minutes] = (await time.inputValue()).split(':').map(Number)
  const total = Math.max(0, hours! * 60 + minutes! - 1)
  await time.fill(
    `${String(Math.floor(total / 60)).padStart(2, '0')}:${String(total % 60).padStart(2, '0')}`,
  )
  const registered = page.waitForResponse(isPost('/api/v1/samples'))
  await page.getByRole('button', { name: 'Register sample' }).click()
  const sample = await registered
  expect(sample.status()).toBe(201)
  const { accessionNo } = (await sample.json()) as { accessionNo: string }

  await page.getByRole('link', { name: `Enter a result for ${accessionNo}` }).click()
  await expect(page).toHaveURL(/\/d\/micro\/results\/new/)
  await page.getByRole('combobox', { name: 'Test' }).selectOption('culture')
  await expect(page.getByRole('group', { name: 'Sample found' })).toContainText(accessionNo)
  await page.getByRole('radio', { name: 'Blood' }).check()
  await page.getByRole('radio', { name: category }).check()
  if (category === 'Organism isolated') {
    const first = page
      .getByRole('region', { name: 'Isolates' })
      .getByRole('group', { name: 'Isolate 1' })
    await first.getByRole('combobox', { name: 'Organism' }).selectOption(isolate.organism)
    await first.getByRole('checkbox', { name: 'Resistance screen complete' }).check()
    await first
      .getByRole('group', { name: 'Resistance phenotypes detected' })
      .getByRole('checkbox', { name: new RegExp(`^${isolate.phenotype}`) })
      .check()
  }
  const saved = page.waitForResponse(isPost('/api/v1/results'))
  await page.getByRole('button', { name: 'Save result' }).click()
  expect((await saved).status()).toBe(201)
}

interface AmrKpi {
  metric: string
  /** BLOOD for the blood-culture KPIs; null for all specimens ("Cultures positive", S3b.15). */
  specimen: string | null
  amr: {
    facility: string | null
    value: {
      count: number | null
      rate: { numerator: number; denominator: number; rate: number | null } | null
      phenotypes:
        | {
            phenotype: string
            resistant: number
            screened: number
            notScreened: number
            tooFewIsolates: boolean
            share: number | null
          }[]
        | null
    }
  }
}

/** The dashboard's KPIs as the API gives them for the last 7 days, nationally or for a facility. */
async function apiKpis(page: Page, facility?: string) {
  const query = facility ? `range=7d&facility=${facility}` : 'range=7d'
  const response = await page.request.get(`/api/v1/departments/micro/dashboard?${query}`, {
    headers: await bearer(page),
  })
  expect(response.status()).toBe(200)
  return ((await response.json()) as { kpis: AmrKpi[] }).kpis
}

const culturesOf = (kpis: AmrKpi[]) =>
  kpis.find((entry) => entry.metric === 'amr.cultures')!.amr.value.count!

/** The one KPI with this metric and specimen (null: every specimen); fails on none or two. */
function kpiOf(kpis: AmrKpi[], metric: string, specimen: string | null) {
  const found = kpis.filter((entry) => entry.metric === metric && entry.specimen === specimen)
  expect(found, `${metric} ${specimen ?? 'all specimens'}`).toHaveLength(1)
  return found[0]!
}

/**
 * The "Cultures positive" tile (S3b.15) says the API's all-specimens positivity: its rate and
 * its count line, or "No cultures performed".
 */
async function expectCulturesPositive(page: Page, kpis: AmrKpi[]) {
  const rate = kpiOf(kpis, 'amr.positivity', null).amr.value.rate
  const tile = kpi(page, 'Cultures positive')
  if (!rate || rate.denominator === 0 || rate.rate == null) {
    await expect(tile).toContainText('No cultures performed')
    return
  }
  const noun = rate.denominator === 1 ? 'culture' : 'cultures'
  await expect(tile).toContainText(percent(rate.rate))
  await expect(tile).toContainText(
    `${count(rate.numerator)} of ${count(rate.denominator)} performed ${noun} grew an organism.`,
  )
}
const esblOf = (kpis: AmrKpi[]) =>
  kpis
    .find((entry) => entry.metric === 'amr.priority_resistance')!
    .amr.value.phenotypes!.find((entry) => entry.phenotype === 'ESBL')!

/** A share as the page writes it: 1 decimal, "31.4%". */
const percent = (share: number) =>
  `${new Intl.NumberFormat('en-GB', { minimumFractionDigits: 1, maximumFractionDigits: 1 }).format(Number((share * 100).toPrecision(15)))}%`

interface ApiPhenotype {
  phenotype: string
  resistant: number
  screened: number
  notScreened: number
  tooFewIsolates: boolean
  share: number | null
}

interface ApiSeries {
  facility: string | null
  value: {
    count: number | null
    phenotypes: ApiPhenotype[] | null
    rate: { numerator: number; denominator: number; rate: number | null } | null
  }
  series: {
    key: string
    label: string | null
    firstDay: string | null
    lastDay: string | null
    value: ApiSeries['value']
  }[]
}

/** A chart's series as the API gives it (the last 7 days by default), nationally or for a facility. */
async function apiChart(
  page: Page,
  metric: string,
  groupBy: string,
  facility?: string,
  range = '7d',
) {
  const query = new URLSearchParams({ department: 'micro', range, groupBy })
  if (facility) query.set('facility', facility)
  const response = await page.request.get(`/api/v1/metrics/${metric}?${query}`, {
    headers: await bearer(page),
  })
  expect(response.status()).toBe(200)
  return (await response.json()) as ApiSeries
}

/** The rows of a chart's data table (header row first), opened with "Show data table". */
async function chartTable(page: Page, title: string) {
  await page.getByRole('button', { name: `Show data table: ${title}` }).click()
  const region = page.getByRole('region', { name: `Data table: ${title}` })
  await expect(region).toBeVisible()
  const rows: string[][] = []
  for (const row of await region.getByRole('row').all()) {
    rows.push((await row.locator('th, td').allInnerTexts()).map((text) => text.trim()))
  }
  await page.getByRole('button', { name: `Hide data table: ${title}` }).click()
  return rows
}

/** A share in a chart's table: the API's, or "Too few isolates" where it gives none. */
const shareCell = (entry: ApiPhenotype | undefined) =>
  entry && !entry.tooFewIsolates && entry.share != null ? percent(entry.share) : 'Too few isolates'

/** True when a month point covers its whole calendar month. */
function wholeMonth(firstDay: string, lastDay: string) {
  const [year, month] = firstDay.split('-').map(Number)
  const last = new Date(Date.UTC(year!, month!, 0)).getUTCDate()
  return firstDay.endsWith('-01') && Number(lastDay.slice(8)) === last
}

/**
 * A resistance chart's table equals the API's series for the phenotype: one
 * row per month or facility, its counts, and the share only where the API
 * gives one. Part months say so.
 */
async function expectResistanceTable(page: Page, title: string, api: ApiSeries, phenotype: string) {
  const rows = await chartTable(page, title)
  expect(rows).toHaveLength(api.series.length + 1)
  api.series.forEach((point, index) => {
    const row = rows[index + 1]!
    const entry = point.value.phenotypes?.find((candidate) => candidate.phenotype === phenotype)
    expect(row.slice(1, 5)).toEqual([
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
}

interface ApiSpecimenCounts {
  all: number
  blood: number
  urine: number
  other: number
}

/** `GET /metrics/amr.organisms` (plan S3b.15). */
interface ApiOrganisms {
  facility: string | null
  total: ApiSpecimenCounts
  months: { key: string; firstDay: string; lastDay: string; total: ApiSpecimenCounts }[]
  organisms: {
    code: string
    name: string
    total: ApiSpecimenCounts
    byMonth: ApiSpecimenCounts[]
  }[]
  topFive: { all: string[]; blood: string[]; urine: string[] }
}

type Specimen = keyof ApiOrganisms['topFive']

/** The organisms by specimen and by month as the API gives them, nationally or for a facility. */
async function apiOrganisms(page: Page, range: string, facility?: string) {
  const query = new URLSearchParams({ department: 'micro', range })
  if (facility) query.set('facility', facility)
  const response = await page.request.get(`/api/v1/metrics/amr.organisms?${query}`, {
    headers: await bearer(page),
  })
  expect(response.status()).toBe(200)
  return (await response.json()) as ApiOrganisms
}

/**
 * The top organisms table (S3b.15) equals the API's organisms with a count under all
 * specimens, blood or urine, in its order, with its three counts; and "All specimens" equals
 * `amr.top_organisms` for the same range and facility (an organism missing there counts 0).
 */
async function expectTopOrganisms(page: Page, title: string, api: ApiOrganisms, top: ApiSeries) {
  const table = page.getByRole('table', { name: new RegExp(`^${escapeRegExp(title)}`) })
  await expect(table).toBeVisible()
  const listed = api.organisms.filter(
    (organism) => organism.total.all > 0 || organism.total.blood > 0 || organism.total.urine > 0,
  )
  const rows = table.getByRole('row')
  await expect(rows).toHaveCount(listed.length + 1)
  const cells = async (index: number) =>
    (await rows.nth(index).locator('th, td').allInnerTexts()).map((text) => text.trim())
  expect(await cells(0)).toEqual(['Organism', 'All specimens', 'Blood', 'Urine'])
  for (const [index, organism] of listed.entries()) {
    expect(await cells(index + 1)).toEqual([
      organism.name,
      count(organism.total.all),
      count(organism.total.blood),
      count(organism.total.urine),
    ])
  }
  expect(top.value.count ?? 0).toBe(api.total.all)
  for (const point of top.series) {
    expect(api.organisms.find((organism) => organism.code === point.key)?.total.all).toBe(
      point.value.count,
    )
  }
  for (const organism of api.organisms) {
    const point = top.series.find((entry) => entry.key === organism.code)
    expect(point?.value.count ?? 0).toBe(organism.total.all)
  }
}

/** The organisms-over-time section (S3b.15). */
const trendSection = (page: Page) => page.getByRole('region', { name: 'Organisms over time' })

/**
 * The organisms chart's tab equals the API's top five for the specimen, by month: its data
 * table has a "Month" column, then one per organism in rank order with its month counts, and
 * names part months. With no organism for the tab, the tab says so instead.
 */
async function expectTrend(page: Page, title: string, api: ApiOrganisms, specimen: Specimen) {
  const top = api.topFive[specimen].map((code) =>
    api.organisms.find((organism) => organism.code === code)!,
  )
  if (top.length === 0) {
    await expect(trendSection(page).getByRole('region', { name: title })).toContainText(
      /No (first isolates|organism)/,
    )
    return
  }
  await expect(chartImage(page, title)).toHaveAttribute('data-ready', 'true')
  // The data table fits the page at 1366x768 with no sideways scroll: its headers wrap
  // (S3b.15 UI review, blocking 1).
  await page.getByRole('button', { name: `Show data table: ${title}` }).click()
  const region = page.getByRole('region', { name: `Data table: ${title}` })
  await expect(region).toBeVisible()
  expect(page.viewportSize()).toEqual({ width: 1366, height: 768 })
  const width = await region.evaluate((element) => ({
    scroll: element.scrollWidth,
    client: element.clientWidth,
  }))
  expect(width.scroll).toBeLessThanOrEqual(width.client)
  await page.getByRole('button', { name: `Hide data table: ${title}` }).click()
  const rows = await chartTable(page, title)
  expect(rows[0]).toEqual(['Month', ...top.map((organism) => organism.name)])
  expect(rows).toHaveLength(api.months.length + 1)
  api.months.forEach((month, index) => {
    const row = rows[index + 1]!
    expect(row.slice(1)).toEqual(top.map((organism) => count(organism.byMonth[index]![specimen])))
    expect(row[0]!.endsWith('(part month)')).toBe(!wholeMonth(month.firstDay, month.lastDay))
  })
}

/** The page's h2 headings, top to bottom (S3b.15; the antibiogram last, S3b.13). */
const PAGE_ORDER = (where: string) => [
  'Cultures',
  'Priority resistance',
  `Culture positivity by specimen, ${where}`,
  `Top organisms, ${where}`,
  'Organisms over time',
  'Priority resistance by month and facility',
  'Antibiogram',
]

/** Text as a literal inside a regular expression. */
const escapeRegExp = (text: string) => text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')

/** The charts below the KPI row, by title. */
const chartImage = (page: Page, title: string) =>
  page.getByRole('img', { name: new RegExp(`^${escapeRegExp(title)}, `) })

/**
 * The ESBL tile says what the API decided: its share with the counts, or,
 * below 30 screened isolates, "Too few isolates" with the counts and no
 * percentage. Never a fixed verdict: every run adds an isolate.
 */
async function expectEsblTile(page: Page, esbl: ReturnType<typeof esblOf>) {
  const tile = kpi(page, 'ESBL among Enterobacterales')
  const screened = `ESBL in ${count(esbl.resistant)} of ${count(esbl.screened)} screened ${esbl.screened === 1 ? 'isolate' : 'isolates'}.`
  await expect(tile).toContainText(`${count(esbl.notScreened)} not screened.`)
  if (esbl.tooFewIsolates || esbl.share == null) {
    await expect(tile).toContainText('Too few isolates')
    if (esbl.screened > 0) await expect(tile).toContainText(screened)
    await expect(tile).not.toContainText('%')
  } else {
    await expect(tile).toContainText(percent(esbl.share))
    await expect(tile).toContainText(screened)
    await expect(tile).not.toContainText('Too few isolates')
  }
}

test.describe('AMR dashboard', () => {
  test('micro.head opens /d/micro, switches facility, and the URL and figures change', async ({
    page,
  }) => {
    requireRealFacilityWrites()
    await signIn(page, 'micro.head')

    await test.step('enter two blood cultures at two facilities', async () => {
      await enterCulture(page, { facility: FACILITY, category: 'Organism isolated' })
      await enterCulture(page, { facility: OTHER_FACILITY, category: 'No growth' })
    })

    const consoleProblems = watchConsole(page)
    await test.step('the dashboard opens on all facilities, with the API’s figures', async () => {
      await nav(page).getByRole('link', { name: 'Dashboard' }).click()
      await expect(page).toHaveURL(/\/d\/micro$/)
      await expect(
        page.getByRole('heading', { level: 1, name: 'Microbiology dashboard' }),
      ).toBeVisible()
      await page.getByRole('button', { name: '7 days' }).click()
      await expect(page).toHaveURL(/\/d\/micro\?range=7d$/)
      const facility = page.getByRole('combobox', { name: 'Facility' })
      await expect(facility).toHaveValue('')
      // Keyboard order: the facility comes straight after the time range.
      await page.getByRole('button', { name: 'Custom' }).focus()
      await page.keyboard.press('Tab')
      await expect(facility).toBeFocused()
      await expect(facility.locator('option:checked')).toHaveText('All facilities')
      await expect(page.getByText(/^Figures for .*, all facilities\. Updated /)).toBeVisible()

      const kpis = await apiKpis(page)
      const national = culturesOf(kpis)
      await expect(kpi(page, 'Cultures received')).toContainText(count(national))
      for (const name of [
        'Cultures positive',
        'Blood cultures positive',
        'Blood cultures possibly contaminated',
        'ESBL among Enterobacterales',
        'CRE among Enterobacterales',
        'MRSA among Staphylococcus aureus',
      ]) {
        await expect(kpi(page, name)).toBeVisible()
      }
      // The culture row's four tiles in order, "Cultures positive" (all specimens, S3b.15) second.
      const cultures = page.getByRole('region', { name: 'Cultures', exact: true })
      expect(
        await cultures
          .getByRole('group')
          .evaluateAll((groups) => groups.map((group) => group.querySelector('p')?.textContent)),
      ).toEqual([
        'Cultures received',
        'Cultures positive',
        'Blood cultures positive',
        'Blood cultures possibly contaminated',
      ])
      await expectCulturesPositive(page, kpis)
      // Key figures first, then positivity and organisms, the trend, and resistance last.
      await expect(
        page.getByText('Cultures, organisms and priority resistance, for all facilities or one.'),
      ).toBeVisible()
      await expect(page.getByRole('main').getByRole('heading', { level: 2 })).toHaveText(
        PAGE_ORDER('all facilities'),
      )
      // Seven days touch at most two calendar months: no trend, and the text says why.
      await expect(trendSection(page)).toContainText(
        'A trend needs at least three calendar months. Choose 90 days or longer.',
      )
      await expectNoBannedStyles(page)
      await shoot(page, 'amr-dashboard-national')
    })

    await test.step('the charts are drawn from the API’s own series', async () => {
      const where = 'all facilities'
      for (const title of [
        `ESBL by month, ${where}`,
        `ESBL by facility, ${where}`,
        `Culture positivity by specimen, ${where}`,
      ]) {
        await expect(chartImage(page, title)).toHaveAttribute('data-ready', 'true')
      }
      await expectResistanceTable(
        page,
        `ESBL by month, ${where}`,
        await apiChart(page, 'amr.priority_resistance', 'month'),
        'ESBL',
      )
      const byFacility = await apiChart(page, 'amr.priority_resistance', 'facility')
      // Every active facility, the one with the culture entered above among them.
      expect(byFacility.series.map((point) => point.key)).toContain(FACILITY.code)
      await expectResistanceTable(page, `ESBL by facility, ${where}`, byFacility, 'ESBL')

      const positivity = await apiChart(page, 'amr.positivity', 'specimen')
      const rows = await chartTable(page, `Culture positivity by specimen, ${where}`)
      expect(rows.slice(1).map((row) => [row[0], row[1]])).toEqual(
        positivity.series.map((point) => [point.label, count(point.value.rate?.denominator ?? 0)]),
      )
      await expectTopOrganisms(
        page,
        `Top organisms, ${where}`,
        await apiOrganisms(page, '7d'),
        await apiChart(page, 'amr.top_organisms', 'organism'),
      )
      // Figures only: no antibiotic is named or recommended (D51).
      await expect(page.getByRole('main')).not.toContainText(/recommend|first[- ]choice/i)
      await expectNoBannedStyles(page)
      const resistance = page.getByRole('heading', {
        level: 2,
        name: 'Priority resistance by month and facility',
      })
      await shoot(page, 'amr-dashboard-national-resistance', resistance)
      await shoot(
        page,
        'amr-dashboard-national-by-facility',
        page.getByRole('figure', { name: `ESBL by facility, ${where}` }),
      )
      await shoot(
        page,
        'amr-dashboard-national-positivity',
        page.getByRole('figure', { name: `Culture positivity by specimen, ${where}` }),
      )
    })

    await test.step('choosing a facility changes the URL and the figures', async () => {
      const national = culturesOf(await apiKpis(page))
      await page.getByRole('combobox', { name: 'Facility' }).selectOption(FACILITY.code)
      await expect(page).toHaveURL(new RegExp(`[?&]facility=${FACILITY.code}(&|$)`))
      await expect(page).toHaveURL(/[?&]range=7d(&|$)/)
      await expect(
        page.getByText(
          new RegExp(`^Figures for .*, ${FACILITY.code} – ${FACILITY.name}\\. Updated `),
        ),
      ).toBeVisible()

      const kpis = await apiKpis(page, FACILITY.code)
      const atFacility = culturesOf(kpis)
      expect(atFacility).toBeGreaterThan(0)
      // The other facility's culture is in the national figure only.
      expect(atFacility).toBeLessThan(national)
      await expect(kpi(page, 'Cultures received')).toContainText(count(atFacility))
      await expect(kpi(page, 'Cultures received')).not.toContainText(count(national))

      // The isolate entered above is screened, so the facility has at least one.
      const esbl = esblOf(kpis)
      expect(esbl.screened).toBeGreaterThan(0)
      await expectEsblTile(page, esbl)

      // The charts follow: titled for the facility, drawn from its own series.
      const where = `${FACILITY.code} – ${FACILITY.name}`
      await expect(chartImage(page, `ESBL by month, ${where}`)).toHaveAttribute(
        'data-ready',
        'true',
      )
      const byFacility = await apiChart(page, 'amr.priority_resistance', 'facility', FACILITY.code)
      expect(byFacility.series.map((point) => point.key)).toEqual([FACILITY.code])
      await expectResistanceTable(page, `ESBL by facility, ${where}`, byFacility, 'ESBL')
      await expectResistanceTable(
        page,
        `ESBL by month, ${where}`,
        await apiChart(page, 'amr.priority_resistance', 'month', FACILITY.code),
        'ESBL',
      )
      await expectTopOrganisms(
        page,
        `Top organisms, ${where}`,
        await apiOrganisms(page, '7d', FACILITY.code),
        await apiChart(page, 'amr.top_organisms', 'organism', FACILITY.code),
      )
      await expectCulturesPositive(page, kpis)
      await expect(page.getByRole('main').getByRole('heading', { level: 2 })).toHaveText(
        PAGE_ORDER(where),
      )
      await expect(page.getByRole('img', { name: /, all facilities, / })).toHaveCount(0)
      await expectNoBannedStyles(page)
      await shoot(page, 'amr-dashboard-facility')
      await shoot(
        page,
        'amr-dashboard-facility-resistance',
        page.getByRole('heading', { level: 2, name: 'Priority resistance by month and facility' }),
      )
    })

    await test.step('organisms by specimen and over time follow the API (S3b.15)', async () => {
      // From the facility at 7 days: 90 days is a new history entry; the tab replaces it.
      await page.getByRole('button', { name: '90 days' }).click()
      await expect(page).toHaveURL(/[?&]range=90d(&|$)/)
      const where = `${FACILITY.code} – ${FACILITY.name}`
      const atFacility = await apiOrganisms(page, '90d', FACILITY.code)
      await expectTopOrganisms(
        page,
        `Top organisms, ${where}`,
        atFacility,
        await apiChart(page, 'amr.top_organisms', 'organism', FACILITY.code, '90d'),
      )
      // Every amr.organisms request the page sends from here (the tabs must send none).
      const organismsAsked: string[] = []
      page.on('request', (request) => {
        if (request.url().includes('/api/v1/metrics/amr.organisms')) {
          organismsAsked.push(request.url())
        }
      })
      await expectTrend(page, `Organisms by month, all specimens, ${where}`, atFacility, 'all')
      const tabs = trendSection(page).getByRole('tablist', { name: 'Specimen shown' })
      await tabs.getByRole('tab', { name: 'Blood' }).click()
      await expect(page).toHaveURL(/[?&]specimen=blood(&|$)/)
      await expect(page).toHaveURL(new RegExp(`[?&]facility=${FACILITY.code}(&|$)`))
      // The blood culture entered above: the facility has a blood organism to draw.
      expect(atFacility.topFive.blood.length).toBeGreaterThan(0)
      await expectTrend(page, `Organisms by month, blood, ${where}`, atFacility, 'blood')
      // Keyboard: from the Blood tab (the data table's toggle had focus), the arrow key moves to
      // Urine, with a visible focus ring.
      await tabs.getByRole('tab', { name: 'Blood' }).focus()
      await page.keyboard.press('ArrowRight')
      const urine = tabs.getByRole('tab', { name: 'Urine' })
      await expect(urine).toBeFocused()
      await expect(urine).toHaveAttribute('aria-selected', 'true')
      expect(await urine.evaluate((element) => getComputedStyle(element).outlineStyle)).not.toBe(
        'none',
      )
      await expect(page).toHaveURL(/[?&]specimen=urine(&|$)/)
      await expectTrend(page, `Organisms by month, urine, ${where}`, atFacility, 'urine')
      // Changing the tab asked for nothing.
      expect(organismsAsked).toEqual([])

      // Back goes to the entry before the tab changes (7 days, no tab); Forward restores it.
      await page.goBack()
      await expect(page).toHaveURL(/[?&]range=7d(&|$)/)
      await expect(page).not.toHaveURL(/specimen=/)
      await page.goForward()
      await expect(page).toHaveURL(/[?&]range=90d(&|$)/)
      await expect(page).toHaveURL(/[?&]specimen=urine(&|$)/)
      await expect(tabs.getByRole('tab', { name: 'Urine' })).toHaveAttribute(
        'aria-selected',
        'true',
      )

      // Nationally: the facility filter cleared, the tab kept.
      await page.getByRole('combobox', { name: 'Facility' }).selectOption('')
      await expect(page).not.toHaveURL(/facility=/)
      await expect(page).toHaveURL(/[?&]specimen=urine(&|$)/)
      const national = await apiOrganisms(page, '90d')
      await expectTopOrganisms(
        page,
        'Top organisms, all facilities',
        national,
        await apiChart(page, 'amr.top_organisms', 'organism', undefined, '90d'),
      )
      await expectTrend(page, 'Organisms by month, urine, all facilities', national, 'urine')
      await tabs.getByRole('tab', { name: 'Blood' }).click()
      await expectTrend(page, 'Organisms by month, blood, all facilities', national, 'blood')
      await expect(page.getByRole('main')).not.toContainText(/recommend|first[- ]choice/i)
      await expectNoBannedStyles(page)
      await shoot(page, 'amr-dashboard-national-organisms', trendSection(page))
    })

    await test.step('an unknown facility in the URL is not found, with a way back', async () => {
      await page.goto('/d/micro?range=7d&facility=NOPE')
      await expect(
        page.getByRole('heading', { level: 2, name: 'Facility not found' }),
      ).toBeVisible()
      await expect(
        page.getByRole('combobox', { name: 'Facility' }).locator('option:checked'),
      ).toHaveText('NOPE – not found')
      await expectNoBannedStyles(page)
      await shoot(page, 'amr-dashboard-facility-not-found')
      await page.getByRole('link', { name: 'Show all facilities' }).click()
      await expect(page).toHaveURL(/\/d\/micro\?range=7d$/)
      await expect(page.getByText(/^Figures for .*, all facilities\. Updated /)).toBeVisible()
    })

    // The unknown facility's 404 is the browser's own console line for a failed request.
    expect(consoleProblems.filter((text) => !/status of 404/.test(text))).toEqual([])
  })

  test('a newly saved CRE culture appears in the CRE charts', async ({ page }) => {
    requireRealFacilityWrites()
    await signIn(page, 'micro.head')
    const resistantAt = (series: ApiSeries) =>
      series.series
        .find((point) => point.key === FACILITY.code)!
        .value.phenotypes!.find((entry) => entry.phenotype === 'CRE')!.resistant
    const before = resistantAt(
      await apiChart(page, 'amr.priority_resistance', 'facility', FACILITY.code),
    )

    await enterCulture(page, {
      facility: FACILITY,
      category: 'Organism isolated',
      isolate: { organism: 'KLEBSIELLA_PNEUMONIAE', phenotype: 'CRE' },
    })

    const consoleProblems = watchConsole(page)
    await page.goto(`/d/micro?range=7d&facility=${FACILITY.code}`)
    await expect(
      page.getByRole('heading', { level: 1, name: 'Microbiology dashboard' }),
    ).toBeVisible()
    const tabs = page.getByRole('tablist', { name: 'Resistance shown' })
    await tabs.getByRole('tab', { name: 'CRE' }).click()
    await expect(tabs.getByRole('tab', { name: 'CRE' })).toHaveAttribute('aria-selected', 'true')
    // The tab is in the URL beside the range and facility, and a reload keeps it.
    await expect(page).toHaveURL(/[?&]resistance=cre(&|$)/)
    await expect(page).toHaveURL(new RegExp(`[?&]facility=${FACILITY.code}(&|$)`))
    await page.reload()
    await expect(
      page.getByRole('tablist', { name: 'Resistance shown' }).getByRole('tab', { name: 'CRE' }),
    ).toHaveAttribute('aria-selected', 'true')
    const where = `${FACILITY.code} – ${FACILITY.name}`
    await expect(chartImage(page, `CRE by facility, ${where}`)).toHaveAttribute(
      'data-ready',
      'true',
    )

    // A new patient's first Klebsiella pneumoniae: one more CRE isolate, by the API's own answer.
    const after = await apiChart(page, 'amr.priority_resistance', 'facility', FACILITY.code)
    expect(resistantAt(after)).toBe(before + 1)
    await expectResistanceTable(page, `CRE by facility, ${where}`, after, 'CRE')
    const byMonth = await apiChart(page, 'amr.priority_resistance', 'month', FACILITY.code)
    await expectResistanceTable(page, `CRE by month, ${where}`, byMonth, 'CRE')
    // Saved today: the last month holds it.
    const lastMonth = byMonth.series.at(-1)!.value.phenotypes!.find((e) => e.phenotype === 'CRE')!
    expect(lastMonth.resistant).toBeGreaterThan(0)
    await expect(page.getByRole('main')).not.toContainText(/recommend|first[- ]choice/i)
    await expectNoBannedStyles(page)
    await shoot(
      page,
      'amr-dashboard-facility-cre',
      page.getByRole('heading', { level: 2, name: 'Priority resistance by month and facility' }),
    )
    expect(consoleProblems).toEqual([])
  })

  test('the Director sees the same dashboard for the facility', async ({ page }) => {
    // Reads the cultures the two writing tests above saved: skipped with them, never failed.
    test.skip(
      !realFacilityWritesAllowed,
      `Reads the cultures the tests that write at a real facility save: set ${REAL_FACILITY_WRITES_FLAG}=1 to run them, only against a throwaway stack.`,
    )
    await signIn(page, 'director')
    const consoleProblems = watchConsole(page)
    await page.goto(`/d/micro?range=7d&facility=${FACILITY.code}`)
    await expect(
      page.getByRole('heading', { level: 1, name: 'Microbiology dashboard' }),
    ).toBeVisible()
    await expect(page.getByRole('combobox', { name: 'Facility' })).toHaveValue(FACILITY.code)
    const kpis = await apiKpis(page, FACILITY.code)
    await expect(kpi(page, 'Cultures received')).toContainText(count(culturesOf(kpis)))
    await expectEsblTile(page, esblOf(kpis))
    const where = `${FACILITY.code} – ${FACILITY.name}`
    const byFacility = await apiChart(page, 'amr.priority_resistance', 'facility', FACILITY.code)
    await expectResistanceTable(page, `ESBL by facility, ${where}`, byFacility, 'ESBL')
    await expectNoBannedStyles(page)
    await shoot(page, 'amr-dashboard-facility-director')

    // A link to the CRE view opens on CRE.
    await page.goto(`/d/micro?range=7d&facility=${FACILITY.code}&resistance=cre`)
    await expect(
      page.getByRole('tablist', { name: 'Resistance shown' }).getByRole('tab', { name: 'CRE' }),
    ).toHaveAttribute('aria-selected', 'true')
    await expectResistanceTable(page, `CRE by facility, ${where}`, byFacility, 'CRE')
    expect(consoleProblems).toEqual([])
  })

  test('the antibiogram holds 11 columns of the widest figures at 1366×768 and 1920×1080 (S3b.13, row 30)', async ({
    page,
  }) => {
    // Read-only: every amr.antibiogram answer is the real one with its first panel widened.
    await signIn(page, 'micro.head')
    const headers = await bearer(page)
    await routeWidestAntibiogram(page, headers)
    const consoleProblems = watchConsole(page)
    for (const viewport of [
      { width: 1366, height: 768 },
      { width: 1920, height: 1080 },
    ]) {
      await page.setViewportSize(viewport)
      await page.goto('/d/micro?range=90d')
      await expect(page.locator('#main-content')).toHaveAttribute('data-ready', 'true', {
        timeout: 60_000,
      })
      const table = page.getByRole('table', { name: 'Enterobacterales', exact: true })
      await expect(table.getByRole('columnheader')).toHaveCount(13)
      await expect(table.getByRole('rowheader')).toHaveCount(10)
      await expect(table.locator('[data-slot="antibiogram-cell-value"]').first()).toHaveText(
        '100.0%',
      )
      await expect(table.locator('[data-slot="antibiogram-cell-count"]').first()).toHaveText(
        '9,999',
      )
      // 160 + 64 + 11 × 72 px (antibiogramView: 63.5rem; U5 browser review).
      const width = await table.evaluate((element) => element.getBoundingClientRect().width)
      expect(Math.round(width)).toBe(1016)
      const measured = await expectAntibiogramFits(page)
      expect(measured.figures.length).toBeGreaterThanOrEqual(2 * 10 * 11)
      await page.evaluate(() => document.fonts.ready)
      await table.scrollIntoViewIfNeeded()
      if (process.env.E2E_SCREENSHOTS) {
        await page.screenshot({
          path: path.join(
            SCREENSHOTS_ANTIBIOGRAM,
            `antibiogram-widest-${viewport.width}x${viewport.height}.png`,
          ),
        })
      }
    }
    await page.setViewportSize({ width: 1366, height: 768 })
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('micro.head sees the antibiogram equal to the API, names only in their slots (S3b.13)', async ({
    page,
  }) => {
    // Read-only, on whatever the stack holds (the seed, and the cultures entered above).
    await signIn(page, 'micro.head')
    const headers = await bearer(page)
    const names = await apiAntibioticNames(page, headers)
    const consoleProblems = watchConsole(page)
    await page.goto('/d/micro?range=90d')
    await expect(page.locator('#main-content')).toHaveAttribute('data-ready', 'true', {
      timeout: 60_000,
    })
    await expect(page.getByRole('main').getByRole('heading', { level: 2 })).toHaveText(
      PAGE_ORDER('all facilities'),
    )
    await expectAntibiogram(
      page,
      await apiAntibiogram(page, headers, { range: '90d' }),
      'all facilities',
    )
    await expectNamesOnlyInSlots(page, names)
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  for (const [login, status] of [
    ['admin', 403],
    ['haemchem.head', 404],
  ] as const) {
    test(`${login} gets "Page not found" at /d/micro`, async ({ page }) => {
      await signIn(page, login)
      await page.goto('/d/micro')
      await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
      await expect(page.getByRole('combobox', { name: 'Facility' })).toHaveCount(0)
      await expect(nav(page)).not.toContainText('Microbiology')
      await expect(page.getByRole('region', { name: 'Antibiogram' })).toHaveCount(0)
      // The antibiogram's API refuses too (S3b.13, rows 16 and 17): the Admin 403, other
      // departments 404; a facility code is never checked before access (the Admin's NOPE: 403).
      const headers = await bearer(page)
      for (const query of ['department=micro&range=30d', 'department=micro&facility=NOPE']) {
        const response = await page.request.get(`/api/v1/metrics/amr.antibiogram?${query}`, {
          headers,
        })
        expect(response.status(), `${login}: amr.antibiogram?${query}`).toBe(status)
        expect(await response.text()).not.toMatch(/"panels"/)
      }
    })
  }
})
