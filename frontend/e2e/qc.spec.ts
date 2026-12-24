import path from 'node:path'

import { type Locator, type Page } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { findBannedRenderedStyles } from './support/bannedStyles.ts'
import { refuseOffsetPage } from './support/offsetPage.ts'
import {
  expectAvailableStep,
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
 * QC screens, part 1 (plan S2.9a): the runs list with status and review
 * badges and its filters in the URL, and the Levey-Jennings chart, on the
 * seeded data. The planted problems (synthetic-data skill, S1.10 seed) must
 * show up and be labelled: the glucose level 2 shift (4-1s and 10x, open),
 * the creatinine 1-3s and the haemoglobin 2-2s (both closed by the seeded
 * corrective actions), and a lot change; since S3.13 the HIV Ag/Ab ELISA's
 * two rejected runs (one closed, one open) on their kit limit charts. Also the calm "being prepared"
 * state (a 503 from the QC API, simulated here), isolation and a clean
 * console. Read-only. Part 2 (S2.9b) adds QC entry and corrective actions.
 *
 * Needs the backend seeded up to today (E2E_SEED_ANCHOR unset or today in
 * Guyana): the shift is 14 to 29 days back, inside the default 30 days.
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the QC journeys in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the seeded backend to run the QC journeys.')

const GUYANA_TODAY = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Guyana' }).format(
  new Date(),
)
const SEED_ANCHOR = process.env.E2E_SEED_ANCHOR
if (SEED_ANCHOR && SEED_ANCHOR !== GUYANA_TODAY) {
  throw new Error(
    `qc.spec.ts needs a backend seeded up to today (${GUYANA_TODAY}); E2E_SEED_ANCHOR is ${SEED_ANCHOR}.`,
  )
}
const SCREENSHOTS = path.resolve(import.meta.dirname, '../../.verification/stage2-s2.9a')

/** QC results may still be prepared just after a start (503); the pages ask again by themselves. */
const QC_TIMEOUT = 60_000
const QC_PREPARING = 'Quality-control results are being prepared'
const SEEDED_ACTION = 'Re-ran the controls with a fresh vial; within limits (synthetic).'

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
  // Generous: when this spec runs first, the backend and the preview server are still cold.
  await expect(page.getByRole('heading', { level: 1, name: landing })).toBeVisible({
    timeout: 30_000,
  })
}

async function expectNoBannedStyles(page: Page) {
  await page.evaluate(() => document.fonts.ready)
  expect(await findBannedRenderedStyles(page)).toEqual([])
}

const navigation = (page: Page) => page.getByRole('navigation', { name: 'Main navigation' })
const runsTable = (page: Page) => page.getByRole('table', { name: /^QC runs in / })
const readingsTable = (page: Page) => page.getByRole('table', { name: /readings, .*newest first/ })
const summary = (page: Page) => page.locator('[data-slot="qc-summary"]')

/** The table fits inside its bordered card: nothing spills past it (S2.9a UI review, item 3). */
async function expectFitsCard(table: Locator) {
  const sizes = await table.evaluate((element) => ({
    table: Math.ceil(element.getBoundingClientRect().width),
    card: Math.floor(element.parentElement!.getBoundingClientRect().width),
    scroll: element.parentElement!.scrollWidth,
    client: element.parentElement!.clientWidth,
  }))
  expect(sizes.table, JSON.stringify(sizes)).toBeLessThanOrEqual(sizes.card)
  expect(sizes.scroll, JSON.stringify(sizes)).toBeLessThanOrEqual(sizes.client)
}

/** The runs list has loaded (after any "being prepared" wait). */
async function runsShown(page: Page) {
  await expect(summary(page)).toHaveText(/^Showing /, { timeout: QC_TIMEOUT })
  await expect(summary(page)).not.toContainText('Updating')
}

/** The Levey-Jennings chart is drawn (the wrapper sets data-ready once ECharts has rendered). */
async function drawnChart(page: Page, title: string): Promise<Locator> {
  // The figure is named by its title; the date range is the text under it.
  const figure = page.getByRole('figure', { name: title, exact: true })
  await expect(figure.locator('[data-ready="true"]')).toBeVisible({ timeout: QC_TIMEOUT })
  return figure.locator('[data-slot="chart-area"]')
}

/** Every text ECharts drew in the chart (limit labels, rule labels, legend, lot changes). */
async function chartTexts(chart: Locator): Promise<string[]> {
  return chart.locator('svg text').allTextContents()
}

/**
 * What the S2.9a UI review (round 3) asked to be impossible, measured with
 * the browser's own boxes: any text over another text; a rule label on (or
 * within 1 px of) an SD or mean line of any lot crossing its span; a rule
 * label over a marker. Also counts what it saw, so a check can't pass on
 * an empty chart.
 */
async function chartProblems(chart: Locator): Promise<{
  problems: string[]
  labels: number
  rejectLabels: string[]
  lines: number
  markers: number
  leaders: number
}> {
  return chart.evaluate((element) => {
    const lineColours = ['#1b1f23', '#8c959f', '#8a5c00', '#b42318']
    const markerColours = ['#0072b2', '#b42318', '#8a5c00']
    const RULE = /^(1-2s|1-3s|2-2s|R-4s|4-1s|10x|Reopened)/
    const shown = (node: Element) =>
      getComputedStyle(node).visibility !== 'hidden' &&
      node.getAttribute('opacity') !== '0' &&
      node.getAttribute('fill-opacity') !== '0'
    const at = (r: DOMRect) =>
      `(${Math.round(r.x)},${Math.round(r.y)} ${Math.round(r.width)}×${Math.round(r.height)})`
    const meet = (a: DOMRect, b: DOMRect, slack: number) =>
      a.left < b.right - slack &&
      b.left < a.right - slack &&
      a.top < b.bottom - slack &&
      b.top < a.bottom - slack

    const texts = Array.from(element.querySelectorAll('svg text'))
      .filter((node) => (node.textContent ?? '').trim() !== '' && shown(node))
      .map((node) => ({ text: node.textContent ?? '', rect: node.getBoundingClientRect() }))
      .filter(({ rect }) => rect.width > 0 && rect.height > 0)
    // Rule labels at markers: not the stretch label ("4-1s, 10x: …"), not legend entries.
    const rules = texts.filter(
      ({ text }) => RULE.test(text) && !text.includes(': ') && !/rule|review/.test(text),
    )
    const paths = Array.from(element.querySelectorAll('svg path'))
      .filter(shown)
      .map((path) => ({
        rect: path.getBoundingClientRect(),
        stroke: path.getAttribute('stroke') ?? '',
        fill: path.getAttribute('fill') ?? '',
      }))
    const lines = paths.filter(
      (path) =>
        lineColours.includes(path.stroke) &&
        (path.fill === 'none' || path.fill === '') &&
        path.rect.height < 1.5 &&
        path.rect.width > 30,
    )
    const markers = paths.filter(
      (path) =>
        (markerColours.includes(path.fill) || markerColours.includes(path.stroke)) &&
        path.rect.width >= 3 &&
        path.rect.width <= 26 &&
        path.rect.height >= 3 &&
        path.rect.height <= 26,
    )

    const problems: string[] = []
    texts.forEach((a, i) => {
      for (const b of texts.slice(i + 1)) {
        if (meet(a.rect, b.rect, 1))
          problems.push(`${a.text} ${at(a.rect)} × ${b.text} ${at(b.rect)}`)
      }
    })
    // Leader lines (round 4): short two-point strokes in a rule colour, from a marker to its
    // label. None may cross any text (its own label's box edge aside: 2 px of slack).
    const segments = Array.from(element.querySelectorAll('svg path'))
      .filter(shown)
      .filter(
        (path) =>
          ['#8a5c00', '#b42318'].includes(path.getAttribute('stroke') ?? '') &&
          ['none', ''].includes(path.getAttribute('fill') ?? ''),
      )
      .flatMap((path) => {
        const numbers = (path.getAttribute('d') ?? '').match(/-?\d+(?:\.\d+)?(?:e-?\d+)?/g)
        const matrix = (path as SVGGraphicsElement).getScreenCTM()
        if (numbers?.length !== 4 || !matrix) return []
        const [x1, y1, x2, y2] = numbers.map(Number) as [number, number, number, number]
        const a = new DOMPoint(x1, y1).matrixTransform(matrix)
        const b = new DOMPoint(x2, y2).matrixTransform(matrix)
        const horizontal = Math.abs(a.y - b.y) < 0.5
        const length = Math.hypot(a.x - b.x, a.y - b.y)
        return horizontal && length >= 60 ? [] : [{ a, b }]
      })
    const crosses = (r: DOMRect, { a, b }: { a: DOMPoint; b: DOMPoint }) => {
      const box = { left: r.left + 2, right: r.right - 2, top: r.top + 2, bottom: r.bottom - 2 }
      let t0 = 0
      let t1 = 1
      const dx = b.x - a.x
      const dy = b.y - a.y
      for (const [p, q] of [
        [-dx, a.x - box.left],
        [dx, box.right - a.x],
        [-dy, a.y - box.top],
        [dy, box.bottom - a.y],
      ] as const) {
        if (p === 0) {
          if (q < 0) return false
        } else if (p < 0) t0 = Math.max(t0, q / p)
        else t1 = Math.min(t1, q / p)
      }
      return t0 <= t1
    }
    for (const segment of segments) {
      for (const text of texts) {
        if (crosses(text.rect, segment)) {
          problems.push(
            `a leader line at (${Math.round(segment.a.x)},${Math.round(segment.a.y)}) crosses ${text.text} ${at(text.rect)}`,
          )
        }
      }
    }
    for (const label of rules) {
      for (const line of lines) {
        const y = line.rect.top + line.rect.height / 2
        const spans = line.rect.left < label.rect.right && label.rect.left < line.rect.right
        if (spans && y > label.rect.top - 1 && y < label.rect.bottom + 1) {
          problems.push(`${label.text} ${at(label.rect)} on a line at ${Math.round(y)}`)
        }
      }
      for (const marker of markers) {
        if (meet(label.rect, marker.rect, 0.5)) {
          problems.push(`${label.text} ${at(label.rect)} over a marker ${at(marker.rect)}`)
        }
      }
    }
    return {
      problems,
      labels: rules.length,
      // Reject and reopened labels: the reject rules only, never with the 1-2s (D57).
      // Reopened labels too, "1-2s (reopened)" included (Codex S2.9a, round 5).
      rejectLabels: rules.map(({ text }) => text).filter((text) => text !== '1-2s'),
      lines: lines.length,
      markers: markers.length,
      leaders: segments.length,
    }
  })
}

/**
 * The HIV Ag/Ab ELISA's four limit controls (plan S3.13, D107), levels 1 to 4: the side of the
 * kit's limit a valid reading lies on, and the seeded readings outside it (S3.13 U4a4b): the
 * antigen positive control at 0.840 OD (run closed with the seeded action) and, in a later run,
 * the negative control mean at 0.163 and the highest negative control at 0.188 (left open).
 */
const ELISA_CONTROLS = [
  { name: 'Negative control mean', limit: 'below 0.150', outside: '0.163', review: 'Open' },
  { name: 'Highest negative control', limit: 'below 0.170', outside: '0.188', review: 'Open' },
  { name: 'Antibody positive control', limit: 'above 0.900', outside: null, review: null },
  { name: 'Antigen positive control', limit: 'above 0.900', outside: '0.840', review: 'Closed' },
] as const
const ELISA_ACTION =
  "Repeated the plate with a fresh antigen positive control; within the kit's limits (synthetic)."

/** "Antigen positive control" in mid-sentence: "antigen positive control". */
const inSentence = (name: string) => name.charAt(0).toLowerCase() + name.slice(1)
/** A literal string inside a RegExp. */
const literal = (text: string) => text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')

/** The list row of a test's run with this rule text ("Level 1: 2-2s, 1-2s"). */
function runRow(page: Page, test: string, rules: string) {
  return runsTable(page)
    .getByRole('row')
    .filter({ has: page.getByRole('cell', { name: test, exact: true }) })
    .filter({ hasText: rules })
}

test.describe('QC screens, part 1 (S2.9a)', () => {
  // Room for one "being prepared" wait (QC_TIMEOUT) just after the backend starts.
  test.describe.configure({ timeout: 120_000 })

  test('haemchem.head: closed reviews from the seed, then the 2-2s and the 1-3s on their charts', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head', / dashboard$/)
    await navigation(page).getByRole('link', { name: 'Quality control' }).click()
    await expect(page).toHaveURL('/d/haem-chem/qc')
    await expect(page.getByRole('heading', { level: 1, name: 'Quality control' })).toBeVisible()
    await runsShown(page)
    await expectNoBannedStyles(page)

    // The seeded corrective actions closed the 2-2s and 1-3s runs.
    await page.getByLabel('Review').selectOption('closed')
    await expect(page).toHaveURL('/d/haem-chem/qc?review=closed')
    await runsShown(page)
    const pair = runRow(page, 'Haemoglobin', 'Level 1: 2-2s, 1-2s')
    const outlier = runRow(page, 'Creatinine', 'Level 1: 1-3s, 1-2s')
    for (const row of [pair, outlier]) {
      await expect(row).toHaveCount(1)
      await expect(row.getByText('Rejected', { exact: true })).toHaveAttribute(
        'data-variant',
        'error',
      )
      await expect(row.getByText('Closed', { exact: true })).toHaveAttribute('data-slot', 'badge')
    }

    // The haemoglobin pair on its chart: labelled 2-2s, review closed with the seeded action.
    await pair.getByRole('link', { name: /^Level 1 chart: Haemoglobin, run / }).click()
    await expect(page.getByRole('heading', { level: 1, name: 'Haemoglobin level 1' })).toBeVisible()
    let chart = await drawnChart(page, 'Haemoglobin level 1 control readings')
    // On the chart only the reject rule (D57); the table and summary keep the 1-2s too.
    expect(await chartTexts(chart)).toContain('2-2s')
    expect((await chartTexts(chart)).join(' | ')).not.toContain('2-2s, 1-2s')
    let row = readingsTable(page).getByRole('row').filter({ hasText: '2-2s, 1-2s' })
    await expect(row).toHaveCount(1)
    await expect(row.getByText('Closed', { exact: true })).toBeVisible()
    await expect(row).toContainText(SEEDED_ACTION)
    await expect(row).toContainText(/Recorded \d{1,2}\s[A-Z][a-z]{2}\s\d{4}/)
    // With a corrective action shown, the readings still fit their card at 1366×768.
    await expectFitsCard(readingsTable(page))
    // No second "Show data table" (UI review 5); the chart is described by a short summary
    // that names the 2-2s and points to the Readings table (UI review, round 2).
    await expect(page.getByRole('button', { name: /Show data table/ })).toHaveCount(0)
    await expect(chart).toHaveAccessibleDescription(
      /^Haemoglobin level 1: \d+ control readings, .*Other rule breaks: .*2-2s, 1-2s on .*Every reading is in the Readings table below\.$/,
    )
    // The first of the pair is a 1-2s warning, drawn in its own colour and labelled.
    await expect(
      readingsTable(page)
        .getByRole('row')
        .filter({ has: page.getByRole('cell', { name: '1-2s', exact: true }) })
        .filter({ has: page.getByRole('cell', { name: 'Warning', exact: true }) }),
    ).not.toHaveCount(0)
    await expectNoBannedStyles(page)

    // Back to the closed runs, then the creatinine outlier.
    await page.goBack()
    await runsShown(page)
    await outlier.getByRole('link', { name: /^Level 1 chart: Creatinine, run / }).click()
    chart = await drawnChart(page, 'Creatinine level 1 control readings')
    expect(await chartTexts(chart)).toContain('1-3s')
    expect((await chartTexts(chart)).join(' | ')).not.toContain('1-3s, 1-2s')
    row = readingsTable(page).getByRole('row').filter({ hasText: '1-3s, 1-2s' })
    await expect(row).toHaveCount(1)
    await expect(row.getByText('Closed', { exact: true })).toBeVisible()
    await expect(row).toContainText(SEEDED_ACTION)
    expect(consoleProblems).toEqual([])
  })

  test('director: the glucose level 2 shift is labelled 4-1s and 10x and left open', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'director', 'Director hub')
    await page.goto('/d/haem-chem/qc?test=glucose&status=rejected&review=open')
    await runsShown(page)
    await expect(page.getByLabel('Test')).toHaveValue('glucose')
    await expect(page.getByLabel('Status')).toHaveValue('rejected')
    await expect(page.getByLabel('Review')).toHaveValue('open')
    const shift = runsTable(page).getByRole('row').filter({ hasText: 'Level 2: 4-1s, 10x' })
    await expect(shift.first()).toBeVisible()
    await expect(shift.first().getByText('Open', { exact: true })).toHaveAttribute(
      'data-variant',
      'error',
    )
    // Earlier in the shift, before the 10th day: 4-1s alone.
    await expect(
      runsTable(page).getByRole('cell', { name: 'Level 2: 4-1s', exact: true }),
    ).not.toHaveCount(0)

    await shift
      .first()
      .getByRole('link', { name: /^Level 2 chart: Glucose, run / })
      .click()
    await expect(page.getByRole('heading', { level: 1, name: 'Glucose level 2' })).toBeVisible()
    // The newest shift run is within the default 30 days: no range in the address.
    await expect(page).toHaveURL(/\/d\/haem-chem\/qc\/[0-9a-f-]{36}$/)
    const chart = await drawnChart(page, 'Glucose level 2 control readings')
    const texts = await chartTexts(chart)
    // The shift is labelled once, horizontally, with its rules and dates; no per-marker labels.
    const stretch = texts.filter((text) => /^4-1s, 10x: \d{1,2}\s[A-Z][a-z]{2}\s–\s/.test(text))
    expect(stretch, texts.join(' | ')).toHaveLength(1)
    expect(texts.filter((text) => text === '4-1s' || text === '4-1s, 10x')).toEqual([])
    const stretchLabel = chart.locator('svg text', { hasText: /^4-1s, 10x: / })
    expect((await stretchLabel.getAttribute('transform')) ?? '').not.toMatch(/matrix|rotate/)
    expect(await stretchLabel.getAttribute('stroke')).toBe('#ffffff')
    // Limits labelled on the right, and the legend explains the markers.
    for (const label of ['Mean 15.0', '+2 SD 15.8', '+3 SD 16.2', '−2 SD 14.2']) {
      expect(texts).toContain(label)
    }
    for (const entry of ['Control readings', 'Reject rule', 'Warning rule (1-2s)', 'Lot change']) {
      expect(texts).toContain(entry)
    }
    // Every rule is in the table, whatever the chart had room for.
    await expect(
      readingsTable(page).getByRole('row').filter({ hasText: '4-1s, 10x' }),
    ).not.toHaveCount(0)
    await expect(
      readingsTable(page)
        .getByRole('row')
        .filter({ hasText: '4-1s, 10x' })
        .first()
        .getByText('Open', {
          exact: true,
        }),
    ).toBeVisible()

    // The switch to level 1 keeps the range; 7 days puts it in the URL.
    await page.getByRole('button', { name: '7 days' }).click()
    await expect(page).toHaveURL(/\?range=7d$/)
    await page
      .getByRole('navigation', { name: 'Control level' })
      .getByRole('link', { name: 'Level 1' })
      .click()
    await expect(page.getByRole('heading', { level: 1, name: 'Glucose level 1' })).toBeVisible()
    await expect(page).toHaveURL(/\?range=7d$/)
    await drawnChart(page, 'Glucose level 1 control readings')
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('haemchem.entry: the lot change is marked, each lot against its own targets', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.entry', / dashboard$/)
    await page.goto('/d/haem-chem/qc?test=glucose')
    await runsShown(page)
    await runsTable(page)
      .getByRole('link', { name: /^Level 2 chart: Glucose, run / })
      .first()
      .click()
    await drawnChart(page, 'Glucose level 2 control readings')
    const change = page.getByText(/^Lot GLU-L2-2611 replaced lot GLU-L2-2608 on /)
    await expect(change).toBeVisible()
    await page.getByRole('link', { name: 'Open lot GLU-L2-2608' }).click()
    await expect(page).toHaveURL(/range=custom/)
    const chart = await drawnChart(page, 'Glucose level 2 control readings')
    const texts = await chartTexts(chart)
    expect(texts).toContain('Lot GLU-L2-2608')
    expect(texts).toContain('Lot GLU-L2-2611')
    // The current lot's limits are labelled on the right; the older lot's are drawn at its own targets.
    expect(texts).toContain('Mean 15.0')
    const lots = await readingsTable(page)
      .getByRole('row')
      .locator('td:nth-child(2)')
      .allTextContents()
    expect(new Set(lots)).toEqual(new Set(['GLU-L2-2608', 'GLU-L2-2611']))
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('every Haem/Chem lot over 180 days, and glucose level 2 at 30, 60 and 90 days: rule labels clear of text, SD lines and markers; no reject label left off', async ({
    page,
  }) => {
    test.setTimeout(240_000)
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head', / dashboard$/)
    // The current lot of each level of each test, from the newest run in the list:
    // haemoglobin and WBC at three levels, biochemistry at two (S2.15, D61).
    const lots: string[] = []
    for (const [code, levels] of [
      ['haemoglobin', [1, 2, 3]],
      ['wbc', [1, 2, 3]],
      ['glucose', [1, 2]],
      ['creatinine', [1, 2]],
    ] as const) {
      await page.goto(`/d/haem-chem/qc?test=${code}`)
      await runsShown(page)
      const row = runsTable(page).getByRole('row').nth(1)
      await expect(row.getByRole('link', { name: /^Level \d chart: / })).toHaveCount(levels.length)
      for (const level of levels) {
        const href = await row
          .getByRole('link', { name: new RegExp(`^Level ${level} chart: `) })
          .getAttribute('href')
        lots.push(new URL(href!, page.url()).pathname)
      }
    }
    expect(lots).toHaveLength(10)
    const glucoseL2 = lots[7]!
    // The seed's 180 days end today (Guyana): both lots, with the lot change in between.
    const day = (offset: number) => {
      const [y, m, d] = GUYANA_TODAY.split('-').map(Number)
      return new Date(Date.UTC(y, m - 1, d + offset)).toISOString().slice(0, 10)
    }
    const whole = `?range=custom&from=${day(-179)}&to=${day(0)}`
    const views = [
      ...lots.map((lot) => `${lot}${whole}`),
      `${glucoseL2}?range=30d`,
      `${glucoseL2}?range=60d`,
      `${glucoseL2}?range=90d`,
    ]
    const problems: string[] = []
    let labelsDrawn = 0
    let leadersDrawn = 0
    for (const viewport of [
      { width: 1366, height: 768 },
      { width: 1920, height: 1080 },
    ]) {
      await page.setViewportSize(viewport)
      for (const view of views) {
        await page.goto(view)
        // The page's own heading ("Glucose level 2"), once the chart data is in.
        const title = page.getByRole('heading', { level: 1 })
        await expect(title).toHaveText(/ level \d$/, { timeout: QC_TIMEOUT })
        const heading = (await title.textContent()) ?? ''
        const chart = await drawnChart(page, `${heading} control readings`)
        // The page never scrolls sideways, the readings table with its longest header included
        // ("White blood cell count (×10⁹/L)", S2.15b UI review).
        await expect(readingsTable(page)).toBeVisible()
        const sideways = await page.evaluate(() =>
          [document.documentElement, document.getElementById('main-content')].map((element) =>
            element ? element.scrollWidth - element.clientWidth : 0,
          ),
        )
        expect(sideways, `${view} ${viewport.width}: scrolls sideways`).toEqual([0, 0])
        const found = await chartProblems(chart)
        labelsDrawn += found.labels
        leadersDrawn += found.leaders
        // No reject or reopened label is ever left off (round 4, D57): every one placed is drawn,
        // with its reject rules only. A warning left off is counted in the note.
        // The placement's counts, written on the chart itself (the drawing's element).
        await expect(chart, view).toHaveAttribute('data-reject-labels-left-off', '0')
        expect(found.rejectLabels, `${view} ${viewport.width}`).toHaveLength(
          Number(await chart.getAttribute('data-reject-labels')),
        )
        for (const text of found.rejectLabels)
          expect(text, view).not.toMatch(/(1-3s|2-2s|R-4s).*1-2s/)
        const leftOff = Number(await chart.getAttribute('data-labels-left-off'))
        const note = page.getByText(/rule labels? (is|are) left off where/)
        if (leftOff === 0) await expect(note).toHaveCount(0)
        else await expect(note).toHaveText(new RegExp(`^${leftOff} rule labels? (is|are) left off`))
        if (view === `${lots[0]}${whole}`) {
          // Haemoglobin level 1 over 180 days: the 2-2s pair of the seed is labelled "2-2s".
          expect(heading).toBe('Haemoglobin level 1')
          expect(found.rejectLabels, `haemoglobin L1 ${viewport.width}`).toContain('2-2s')
        }
        // The detectors see the chart: the limit lines and the markers.
        expect(found.lines, `${view} lines`).toBeGreaterThanOrEqual(7)
        expect(found.markers, `${view} markers`).toBeGreaterThanOrEqual(20)
        problems.push(
          ...found.problems.map((problem) => `${heading} ${view} ${viewport.width}: ${problem}`),
        )
        if (process.env.E2E_SCREENSHOTS && view === `${glucoseL2}${whole}`) {
          await page.getByRole('figure').first().scrollIntoViewIfNeeded()
          await page.screenshot({
            path: path.join(
              SCREENSHOTS,
              `qc-lj-glucose-l2-180d-${viewport.width}x${viewport.height}.png`,
            ),
          })
        }
      }
    }
    expect(problems).toEqual([])
    // Labels are drawn where there is room (some may be left off, with the note).
    expect(labelsDrawn).toBeGreaterThan(0)
    // Recorded for the report: how many labels needed a leader line.
    test.info().annotations.push({ type: 'leader lines', description: String(leadersDrawn) })
    expect(consoleProblems).toEqual([])
  })

  test('the creatinine runs list shows level 1 values as recorded, with the decimals lined up', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head', / dashboard$/)
    await page.goto('/d/haem-chem/qc?test=creatinine')
    await runsShown(page)
    const cells = await runsTable(page)
      .getByRole('row')
      .locator('td:nth-child(3)')
      .allTextContents()
    const values = cells
      .map((text) => /Level 1\s*(\d[\d,]*(?:\.(\d+))?) mg\/dL/.exec(text))
      .filter((match): match is RegExpExecArray => match !== null)
    expect(values.length).toBeGreaterThan(10)
    // One lot on the page: every value has the same decimals, the most any was recorded with
    // (creatinine displays two decimals elsewhere; QC values keep their recorded precision, four).
    const decimals = new Set(values.map((match) => (match[2] ?? '').length))
    expect([...decimals]).toHaveLength(1)
    expect([...decimals][0]).toBeGreaterThan(0)
    expect(consoleProblems).toEqual([])
  })

  test('haemchem.entry: haemoglobin and WBC at three control levels in the runs list, the chart and the form (S2.15)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.entry', / dashboard$/)
    for (const [code, name] of [
      ['haemoglobin', 'Haemoglobin'],
      ['wbc', 'White blood cell count'],
    ] as const) {
      await page.goto(`/d/haem-chem/qc?test=${code}`)
      await runsShown(page)
      const newest = runsTable(page).getByRole('row').nth(1)
      await expect(newest.getByRole('link', { name: /^Level \d chart: / })).toHaveText(
        ['Level 1', 'Level 2', 'Level 3'].map((level) => new RegExp(`^${level}`)),
      )
      await newest.getByRole('link', { name: new RegExp(`^Level 3 chart: ${name}, run `) }).click()
      await drawnChart(page, `${name} level 3 control readings`)
      const levels = page.getByRole('navigation', { name: 'Control level' })
      await expect(levels.getByRole('link')).toHaveText(['Level 1', 'Level 2', 'Level 3'])
      await expect(levels.getByRole('link', { name: 'Level 3' })).toHaveAttribute(
        'aria-current',
        'page',
      )
      await expectNoBannedStyles(page)
    }

    // The form asks for all three levels, each with its unit; biochemistry stays at two.
    await page.goto('/d/haem-chem/qc/new?test=haemoglobin')
    for (const level of [1, 2, 3]) {
      await expect(page.getByRole('textbox', { name: `Level ${level} (g/dL)` })).toBeVisible({
        timeout: QC_TIMEOUT,
      })
    }
    await page.goto('/d/haem-chem/qc/new?test=glucose')
    await expect(page.getByRole('textbox', { name: 'Level 2 (mmol/L)' })).toBeVisible({
      timeout: QC_TIMEOUT,
    })
    await expect(page.getByRole('textbox', { name: /^Level 3/ })).toHaveCount(0)
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('serology.entry: kit controls in words, Haem/Chem QC not found', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'serology.entry', / dashboard$/)
    await navigation(page).getByRole('link', { name: 'Quality control' }).click()
    await runsShown(page)
    await page.getByLabel('Status').selectOption('rejected')
    await runsShown(page)
    const failed = runsTable(page)
      .getByRole('row')
      .filter({ hasText: 'Positive control: kit control mismatch' })
    await expect(failed).toHaveCount(1)
    // The planted mismatch is on the Dengue IgM kit (S2.15, D60).
    await expect(failed).toContainText('Dengue IgM ELISA')
    // Coded readings in words, from the test's form.
    await expect(failed).toContainText('Negative (expected Positive)')
    await expect(failed).not.toContainText(/POSITIVE|NEGATIVE/)
    // Kit controls have no Levey-Jennings chart.
    await expect(failed.getByRole('link')).toHaveCount(0)
    // Kit-control copy, and the list fits its card at 1366×768 (UI review, items 3 and 4).
    await expect(
      page.getByText('QC runs in Serology with their kit control results and reviews.'),
    ).toBeVisible()
    // The rejected runs include the seeded HIV Ag/Ab ELISA runs (S3.13), whose limit controls
    // open their charts: the caption names controls only (no level here), never Westgard.
    await expect(runsTable(page)).toHaveAccessibleName(
      'QC runs in Serology, newest first. Select a control to open its chart.',
    )
    await expect(page.getByText(/Westgard|Levey-Jennings/)).toHaveCount(0)
    await expectFitsCard(runsTable(page))

    const requests: string[] = []
    page.on('request', (request) => {
      if (request.url().includes('/api/v1/qc/')) requests.push(request.url())
    })
    await page.goto('/d/haem-chem/qc')
    await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    await page.goto('/d/haem-chem/qc/00000000-0000-7000-8000-000000000000')
    await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    expect(requests).toEqual([])
    expect(consoleProblems).toEqual([])
  })

  test('serology.head: two rejected HIV Ag/Ab ELISA runs, one closed and one open, and each control on its kit limit chart over 90 days (S3.13)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'serology.head', / dashboard$/)
    await page.goto('/d/serology/qc?test=hiv_elisa&status=rejected')
    await runsShown(page)
    // On a fresh seed exactly the two planted runs (part 2 below enters a third), newest first.
    const rows = runsTable(page).locator('tr[data-slot="qc-run"]')
    await expect(rows).toHaveCount(2)
    await expect(summary(page)).toHaveText(/^Showing 1 to 2 of 2 runs, newest first\./)
    const open = runRow(page, 'HIV Ag/Ab ELISA', 'Negative control mean: outside kit limit')
    const closed = runRow(page, 'HIV Ag/Ab ELISA', 'Antigen positive control: outside kit limit')
    await expect(rows.first()).toContainText('Negative control mean: outside kit limit')
    for (const row of [open, closed]) {
      await expect(row).toHaveCount(1)
      await expect(row.getByText('Rejected', { exact: true })).toHaveAttribute(
        'data-variant',
        'error',
      )
      // Optical densities at the lot's three decimals; a limit control has no z-score.
      await expect(row).not.toContainText(/SD\)|Level \d/)
    }
    // The open run failed on both negative controls, its positive controls within their limits.
    await expect(open).toContainText('Highest negative control: outside kit limit')
    await expect(open).not.toContainText('positive control: outside kit limit')
    await expect(open).toContainText('0.163 OD')
    await expect(open).toContainText('0.188 OD')
    await expect(open.getByText('Open', { exact: true })).toHaveAttribute('data-variant', 'error')
    await expect(
      open.getByRole('button', { name: /^Record corrective action: HIV Ag\/Ab ELISA run of / }),
    ).toBeVisible()
    // The closed run failed on its antigen positive control only, closed by the seeded action.
    await expect(closed).not.toContainText('negative control: outside kit limit')
    await expect(closed).not.toContainText('Negative control mean: outside kit limit')
    await expect(closed).toContainText('0.840 OD')
    await expect(closed.getByText('Closed', { exact: true })).toHaveAttribute('data-slot', 'badge')
    await expect(closed.getByRole('button')).toHaveCount(0)
    // Each of the four controls links to its chart.
    await expect(closed.getByRole('link', { name: / chart: HIV Ag\/Ab ELISA, run / })).toHaveText(
      ELISA_CONTROLS.map((control) => control.name),
    )
    await expectFitsCard(runsTable(page))
    await expectNoBannedStyles(page)

    // The closed run's antigen positive control, then every control by name, over 90 days.
    await closed
      .getByRole('link', { name: /^Antigen positive control chart: HIV Ag\/Ab ELISA, run / })
      .click()
    await drawnChart(page, 'HIV Ag/Ab ELISA antigen positive control readings')
    await page.getByRole('button', { name: '90 days' }).click()
    await expect(page).toHaveURL(/[?&]range=90d/)
    const controls = page.getByRole('navigation', { name: 'Control', exact: true })
    await expect(controls.getByRole('link')).toHaveText(
      ELISA_CONTROLS.map((control) => control.name),
    )
    for (const control of ELISA_CONTROLS) {
      const link = controls.getByRole('link', { name: control.name, exact: true })
      await link.click()
      await expect(link).toHaveAttribute('aria-current', 'page')
      await expect(page).toHaveURL(/[?&]range=90d/)
      const heading = `HIV Ag/Ab ELISA ${inSentence(control.name)}`
      await expect(page.getByRole('heading', { level: 1, name: heading })).toBeVisible()
      await expect(page.getByText('Updating the chart…')).toHaveCount(0)
      const chart = await drawnChart(page, `${heading} readings`)
      const limitValue = control.limit.split(' ')[1]!
      const texts = await chartTexts(chart)
      // The kit's limit as one labelled line with its legend entry; no mean, SD lines or z.
      expect(texts).toContain(`Kit limit ${limitValue}`)
      expect(texts).toContain(`Kit limit (valid ${control.limit} OD)`)
      expect(texts.filter((text) => /\bSD\b|\bMean\b|z-score/.test(text))).toEqual([])
      // One "Kit limit" marker per seeded reading outside the limit in the last 90 days.
      expect(texts.filter((text) => text === 'Kit limit')).toHaveLength(control.outside ? 1 : 0)
      expect((await chartProblems(chart)).problems).toEqual([])
      await expect(chart).toHaveAccessibleDescription(
        new RegExp(
          `^${literal(heading)}: \\d+ control readings, .+ to .+\\. ` +
            `Valid ${literal(control.limit)} OD \\(kit limit\\)\\. ` +
            (control.outside
              ? `Outside the kit limit: ${literal(control.outside)} OD on \\d{1,2}\\s[A-Z][a-z]{2}\\s\\d{4}\\. `
              : 'Every reading is within the kit limit\\. ') +
            'Every reading is in the Readings table below\\.$',
        ),
      )

      // The Readings table: "Kit limit" (Within or Outside) instead of the z-score.
      const table = readingsTable(page)
      await expect(
        table.getByRole('columnheader', { name: 'Kit limit', exact: true }),
      ).toBeVisible()
      await expect(table.getByRole('columnheader', { name: /z-score/ })).toHaveCount(0)
      // One ELISA run per working day: about 64 in 90 days (the seed's own day may have none yet).
      const readings = await table.locator('[data-slot="lj-reading"]').count()
      expect(readings).toBeGreaterThanOrEqual(60)
      expect(readings).toBeLessThanOrEqual(66)
      const outside = table
        .getByRole('row')
        .filter({ has: page.getByRole('cell', { name: 'Outside', exact: true }) })
      await expect(outside).toHaveCount(control.outside ? 1 : 0)
      if (control.outside) {
        // Lot, value, kit limit, rule (the rule starts its cell in sentence case).
        await expect(outside.getByRole('cell')).toHaveText([
          'HIVE-2611',
          control.outside,
          'Outside',
          'Outside kit limit',
          /^Rejected/,
          /^(Open|Closed)/,
          /./,
        ])
        await expect(outside.getByText(control.review!, { exact: true })).toBeVisible()
        if (control.review === 'Closed') await expect(outside).toContainText(ELISA_ACTION)
      }
      await expectNoBannedStyles(page)
    }
    expect(consoleProblems).toEqual([])
  })

  test('haemchem.head pages the runs list by cursor: each run once, the summary and short line of each page, First page, Back and Forward, a changed row on the last page (M1.15, M1.16a)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head', / dashboard$/)
    // The list's answers can be held in the browser (Amendment 12); nothing is answered here.
    const hold = await holdList(page, (url) => url.pathname === '/api/v1/qc/runs')
    await page.goto('/d/haem-chem/qc?size=25')
    await runsShown(page)
    await expect(summary(page)).toHaveText(/^Showing 1 to 25 of [\d,]+ runs, newest first\./)
    const total = Number(
      /of ([\d,]+) runs/.exec((await summary(page).textContent()) ?? '')![1]!.replace(/,/g, ''),
    )
    expect(total).toBeGreaterThan(75)
    const of = total.toLocaleString('en-GB')
    const pages = page.getByRole('navigation', { name: 'Pages' })
    const rows = runsTable(page).locator('tr[data-slot="qc-run"]')
    const step = async (name: 'Next page' | 'Previous page', text: RegExp) => {
      await pages.getByRole('link', { name, exact: true }).click()
      await expect(summary(page)).toHaveText(text)
      await expect(summary(page)).not.toContainText('Updating')
    }
    const pageOne = await rows.allTextContents()
    expect(new URL(page.url()).searchParams.get('cursor')).toBeNull()
    // The pager's short line between its steps (Amendment 10); First page and Previous page unavailable.
    await expect(pagerLineOf(page)).toHaveText(`1 to 25 of ${of}`)
    await expectUnavailableStep(page, 'First page')
    await expectUnavailableStep(page, 'Previous page')
    // The steps' places (Amendment 12, Change 1): the same horizontal position and width on pages
    // 1, 2 and 3, whether a step is available or not and as the short line's digits grow.
    const stepsOnPageOne = horizontal(await stepBoxes(page))

    await step('Next page', /^Showing 26 to 50 of [\d,]+ runs, newest first\./)
    await expect(summary(page)).toBeFocused()
    await expect(pagerLineOf(page)).toHaveText(`26 to 50 of ${of}`)
    expect(horizontal(await stepBoxes(page))).toEqual(stepsOnPageOne)
    const pageTwo = await rows.allTextContents()
    expect(new URL(page.url()).searchParams.get('row')).toBe('26')
    await step('Next page', /^Showing 51 to 75 of [\d,]+ runs, newest first\./)
    await expect(pagerLineOf(page)).toHaveText(`51 to 75 of ${of}`)
    expect(horizontal(await stepBoxes(page))).toEqual(stepsOnPageOne)
    const pageThree = await rows.allTextContents()
    const three = new URL(page.url())
    expect(three.searchParams.get('row')).toBe('51')
    expect(three.searchParams.has('page')).toBe(false)
    // Each run once over the three pages (a run is its time, test and readings).
    const all = [...pageOne, ...pageTwo, ...pageThree]
    expect(all).toHaveLength(75)
    expect(new Set(all).size).toBe(75)

    // "First page" from the third page (Amendment 10): the page size kept, no cursor or row;
    // focus on the row count. Back: the third page again; Forward: the first page.
    // The third page is opened afresh, so the first page's answer is not cached and can be held:
    // the steps stay put, and a second press at the same point opens nothing more (Amendment 12).
    await page.goto(three.toString())
    await runsShown(page)
    await expect(summary(page)).toHaveText(new RegExp(`^Showing 51 to 75 of ${of} runs`))
    await expectAvailableStep(page, 'First page')
    expect(new URL(await pressHeldAtSamePoint(page, hold, 'First page')).search).toBe('?size=25')
    await expect(summary(page)).toHaveText(
      new RegExp(`^Showing 1 to 25 of ${of} runs, newest first\\.`),
    )
    await expect(summary(page)).toBeFocused()
    expect(new URL(page.url()).search).toBe('?size=25')
    await expect(pagerLineOf(page)).toHaveText(`1 to 25 of ${of}`)
    expect(await rows.allTextContents()).toEqual(pageOne)
    await page.goBack()
    await expect(summary(page)).toHaveText(new RegExp(`^Showing 51 to 75 of ${of} runs`))
    expect(page.url()).toBe(three.toString())
    expect(await rows.allTextContents()).toEqual(pageThree)
    await expect(pagerLineOf(page)).toHaveText(`51 to 75 of ${of}`)
    await page.goForward()
    await expect(summary(page)).toHaveText(new RegExp(`^Showing 1 to 25 of ${of} runs`))
    expect(new URL(page.url()).search).toBe('?size=25')
    expect(await rows.allTextContents()).toEqual(pageOne)
    await expect(pagerLineOf(page)).toHaveText(`1 to 25 of ${of}`)
    await page.goBack()
    await expect(summary(page)).toHaveText(/^Showing 51 to 75 of /)

    await step('Previous page', /^Showing 26 to 50 of /)
    expect(await rows.allTextContents()).toEqual(pageTwo)
    await step('Previous page', /^Showing 1 to 25 of /)
    expect(await rows.allTextContents()).toEqual(pageOne)
    await expectUnavailableStep(page, 'Previous page')

    // Back and Forward restore each address with its runs and summary.
    await page.goBack()
    await expect(summary(page)).toHaveText(/^Showing 26 to 50 of /)
    expect(await rows.allTextContents()).toEqual(pageTwo)
    await page.goBack()
    await expect(summary(page)).toHaveText(/^Showing 51 to 75 of /)
    expect(await rows.allTextContents()).toEqual(pageThree)
    await page.goForward()
    await expect(summary(page)).toHaveText(/^Showing 26 to 50 of /)

    // The third page's address without its row: the same runs, the line without positions.
    const withoutRow = new URL(three)
    // Every parameter but the row (written out: the D88 scan reads a call named delete as a request).
    withoutRow.search = new URLSearchParams(
      [...withoutRow.searchParams].filter(([key]) => key !== 'row'),
    ).toString()
    await page.goto(withoutRow.toString())
    await runsShown(page)
    await expect(summary(page)).toHaveText(
      new RegExp(`^Showing 25 of ${total.toLocaleString('en-GB')} runs, newest first\\.`),
    )
    expect(await rows.allTextContents()).toEqual(pageThree)
    // Only the row changed on a middle page: the same runs; row 7 cannot be contradicted there
    // (a page before it and a page after it), so the line follows the row, never used for data.
    withoutRow.searchParams.set('row', '7')
    await page.goto(withoutRow.toString())
    await runsShown(page)
    await expect(summary(page)).toHaveText(/^Showing 7 to 31 of /)
    expect(await rows.allTextContents()).toEqual(pageThree)

    // The last page (Amendment 10): the glucose runs, 100 a page, by Next page to the end.
    await page.goto('/d/haem-chem/qc?test=glucose&size=100')
    await runsShown(page)
    await expect(summary(page)).toHaveText(/^Showing 1 to 100 of [\d,]+ runs, newest first\./)
    const glucose = Number(
      /of ([\d,]+) runs/.exec((await summary(page).textContent()) ?? '')![1]!.replace(/,/g, ''),
    )
    expect(glucose).toBeGreaterThan(100)
    const glucoseOf = glucose.toLocaleString('en-GB')
    let start = 1
    while ((await stepOf(page, 'Next page').getAttribute('aria-disabled')) !== 'true') {
      expect(start).toBeLessThan(5_000)
      start += 100
      await step(
        'Next page',
        new RegExp(`^Showing ${start.toLocaleString('en-GB')} to [\\d,]+ of ${glucoseOf} runs`),
      )
    }
    const lastCount = glucose - start + 1
    await expect(pagerLineOf(page)).toHaveText(
      `${start.toLocaleString('en-GB')} to ${glucoseOf} of ${glucoseOf}`,
    )
    await expectUnavailableStep(page, 'Next page')
    const lastRuns = await rows.allTextContents()
    expect(new URL(page.url()).searchParams.get('row')).toBe(String(start))
    // Its address with the row changed, as typed: the same runs; the last page would end before
    // the total, so neither the sentence nor the short line gives positions; the address stays.
    const typed = page.url().replace(`row=${start}`, 'row=7')
    expect(typed).not.toBe(page.url())
    await page.goto(typed)
    await runsShown(page)
    await expect(summary(page)).toHaveText(
      new RegExp(
        `^Showing ${lastCount.toLocaleString('en-GB')} of ${glucoseOf} runs, newest first\\.`,
      ),
    )
    await expect(pagerLineOf(page)).toHaveText(
      `${lastCount.toLocaleString('en-GB')} shown of ${glucoseOf}`,
    )
    expect(await rows.allTextContents()).toEqual(lastRuns)
    expect(page.url()).toBe(typed)
    // From there Previous page writes an address without a row: the position is not known.
    await stepOf(page, 'Previous page').click()
    await expect(page).not.toHaveURL(/[?&]row=/)
    await expect(page).toHaveURL(/[?&]cursor=[A-Za-z0-9_-]+/)
    await expect(summary(page)).toHaveText(new RegExp(`^Showing 100 of ${glucoseOf} runs`))
    await expect(summary(page)).not.toContainText('Updating')
    expect(await rows.allTextContents()).not.toEqual(lastRuns)
    await expect(pagerLineOf(page)).toHaveText(`100 shown of ${glucoseOf}`)
    // A total with another number of digits than the whole list's (Amendment 12, Change 1), by a
    // filter (the warnings, two digits on the seed): the steps keep their horizontal places.
    await page.goto('/d/haem-chem/qc?status=warning&size=25')
    await runsShown(page)
    await expect(summary(page)).toHaveText(/^Showing 1 to 25 of [\d,]+ runs, newest first\./)
    const warnings = Number(
      /of ([\d,]+) runs/.exec((await summary(page).textContent()) ?? '')![1]!.replace(/,/g, ''),
    )
    expect(String(warnings).length).not.toBe(String(total).length)
    expect(horizontal(await stepBoxes(page))).toEqual(stepsOnPageOne)

    // A container narrow enough to wrap the pager under the page-size select: the steps still do
    // not move while a request is held (Amendment 12, Change 1). On a first page opened afresh, so
    // the page after it is not cached and its answer can be held.
    await page.goto('/d/haem-chem/qc?size=25')
    await runsShown(page)
    await expect(summary(page)).toHaveText(/^Showing 1 to 25 of /)
    await narrowPagination(page)
    await pressHeldAtSamePoint(page, hold, 'Next page')
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])
  })

  test('while QC results are being prepared the list says so, shows no runs, and recovers', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head', / dashboard$/)
    // The backend is ready; the 503 it answers while preparing is simulated here.
    await page.route('**/api/v1/qc/runs?**', (route) => {
      const refused = refuseOffsetPage(route)
      if (refused) return refused
      return route.fulfill({
        status: 503,
        contentType: 'application/problem+json',
        headers: { 'Retry-After': '30' },
        body: JSON.stringify({ status: 503, title: 'QC results are being prepared' }),
      })
    })
    await page.goto('/d/haem-chem/qc')
    await expect(page.getByText(QC_PREPARING)).toBeVisible()
    await expect(page.getByText(/This page tries again in 30 seconds\./)).toBeVisible()
    await expect(page.getByRole('table')).toHaveCount(0)
    await expect(page.getByRole('alert')).toHaveCount(0)
    await expectNoBannedStyles(page)
    if (process.env.E2E_SCREENSHOTS) {
      await page.screenshot({ path: path.join(SCREENSHOTS, 'qc-list-preparing-1366x768.png') })
    }
    await page.unroute('**/api/v1/qc/runs?**')
    await page.getByRole('button', { name: 'Check again now' }).click()
    await runsShown(page)
    await expect(page.getByText(QC_PREPARING)).toHaveCount(0)
    // The simulated 503 is the only failed request the browser reports.
    expect(consoleProblems.filter((problem) => !problem.includes('503'))).toEqual([])
  })
})

/*
 * Screenshots for verify-ui (1366×768 and 1920×1080), only when asked for:
 * E2E_SCREENSHOTS=1. Written to .verification/stage2-s2.9a/ (gitignored).
 */
test.describe('screenshots', () => {
  test.skip(!process.env.E2E_SCREENSHOTS, 'Set E2E_SCREENSHOTS=1 to capture screenshots.')
  test.describe.configure({ timeout: 180_000 })

  for (const viewport of [
    { width: 1366, height: 768 },
    { width: 1920, height: 1080 },
  ]) {
    const size = `${viewport.width}x${viewport.height}`

    test(`QC pages at ${size}`, async ({ browser }) => {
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

      const head = await open('haemchem.head', / dashboard$/)
      await head.page.goto('/d/haem-chem/qc')
      await runsShown(head.page)
      await shoot(head.page, 'qc-list-haemchem-head')
      await head.page.goto('/d/haem-chem/qc?review=closed')
      await runsShown(head.page)
      await shoot(head.page, 'qc-list-closed-haemchem-head')
      await head.page.goto('/d/haem-chem/qc?test=glucose&status=rejected&review=open')
      await runsShown(head.page)
      await shoot(head.page, 'qc-list-glucose-open-haemchem-head')
      await runsTable(head.page)
        .getByRole('link', { name: /^Level 2 chart: Glucose, run / })
        .first()
        .click()
      await drawnChart(head.page, 'Glucose level 2 control readings')
      await shoot(head.page, 'qc-lj-glucose-l2-30d-haemchem-head')
      // The app shell scrolls inside main: bring the chart, then the readings table, into view.
      await head.page.getByRole('figure').first().scrollIntoViewIfNeeded()
      await shoot(head.page, 'qc-lj-glucose-l2-30d-chart-haemchem-head')
      await head.page
        .getByRole('heading', { level: 2, name: 'Readings', exact: true })
        .scrollIntoViewIfNeeded()
      await shoot(head.page, 'qc-lj-glucose-l2-30d-readings-haemchem-head')
      await head.page.getByRole('button', { name: '90 days' }).click()
      await expect(head.page).toHaveURL(/range=90d/)
      await expect(head.page.getByText('Updating the chart…')).toHaveCount(0)
      await expect(readingsTable(head.page).getByRole('row')).toHaveCount(91)
      await drawnChart(head.page, 'Glucose level 2 control readings')
      await shoot(head.page, 'qc-lj-glucose-l2-90d-haemchem-head')
      await head.page.getByRole('link', { name: 'Open lot GLU-L2-2608' }).click()
      await drawnChart(head.page, 'Glucose level 2 control readings')
      await shoot(head.page, 'qc-lj-glucose-l2-lot-change-haemchem-head')
      await head.page.goto('/d/haem-chem/qc?review=closed')
      await runsShown(head.page)
      await runRow(head.page, 'Haemoglobin', 'Level 1: 2-2s, 1-2s')
        .getByRole('link', { name: /^Level 1 chart: / })
        .click()
      await drawnChart(head.page, 'Haemoglobin level 1 control readings')
      await shoot(head.page, 'qc-lj-haemoglobin-l1-2-2s-haemchem-head')
      await head.context.close()

      const director = await open('director', 'Director hub')
      await director.page.goto('/d/serology/qc')
      await runsShown(director.page)
      await shoot(director.page, 'qc-list-serology-director')
      await director.context.close()

      const serology = await open('serology.entry', / dashboard$/)
      await serology.page.goto('/d/haem-chem/qc')
      await expect(
        serology.page.getByRole('heading', { level: 1, name: 'Page not found' }),
      ).toBeVisible()
      await shoot(serology.page, 'qc-list-haem-chem-serology-entry-not-found')
      await serology.context.close()
    })
  }
})

/*
 * Part 2 comes after the part 1 screenshots: those count the seeded
 * glucose readings, and part 2 adds a run.
 */
/*
 * QC screens, part 2 (plan S2.9b): the new QC run form and corrective
 * actions. These journeys write: each enters one glucose run whose level 1
 * is far above its target (1-3s), at a moment of its own a few minutes
 * before now (date and time both from that moment, so it is never in the
 * future, even just after Guyana midnight), and a lab head closes its review.
 * Level 2 is on target. The journeys find their run by the id the server
 * gave it (the row's data-run-id), never by its time or as "the newest", so
 * two runs in the same minute never meet (Codex S2.9b round 1).
 * S3.13: `serology.entry` also enters one rejected HIV Ag/Ab ELISA run (its
 * antigen positive control on the kit's limit), which alerts `serology.head`
 * and the Director and stays open, and has one more refused by the server
 * (nothing saved). Like every journey here that writes, a throwaway stack
 * only, never the demo or rehearsal database; and part 1's count of two
 * rejected ELISA runs holds only on a fresh seed, before this part has run.
 */
const SCREENSHOTS_9B = path.resolve(import.meta.dirname, '../../.verification/stage2-s2.9b')
const PERSONAL_DATA_HINT =
  'QC information only. Do not enter patient names, contact details, patient codes or accession numbers.'
/** 5.62 against 5.0 ± 0.15 mmol/L: +4.13 SD, a 1-3s (and a 1-2s). */
const HIGH_LEVEL_1 = '5.62'

/** The Guyana calendar date and 24-hour time of the moment `minutes` before `now`, together. */
function runMoment(minutes: number, now: Date = new Date()): { date: string; time: string } {
  const moment = new Date(now.getTime() - minutes * 60_000)
  const date = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Guyana' }).format(moment)
  const time = new Intl.DateTimeFormat('en-GB', {
    timeZone: 'America/Guyana',
    hour: '2-digit',
    minute: '2-digit',
    hourCycle: 'h23',
  }).format(moment)
  return { date, time }
}

/**
 * Enter a glucose run with a 1-3s on level 1 as `page`'s user at `moment`;
 * returns the id the server gave the run, and its level 1 value as the verdict shows it.
 */
async function enterRejectedGlucoseRun(
  page: Page,
  moment: { date: string; time: string },
): Promise<{ id: string; level1: string }> {
  await page.goto('/d/haem-chem/qc/new')
  await expect(page.getByRole('heading', { level: 1, name: 'Enter QC run' })).toBeVisible({
    timeout: QC_TIMEOUT,
  })
  const test = page.getByRole('combobox', { name: 'Test' })
  await expect(test).toBeEnabled()
  await test.selectOption('glucose')
  await page.getByLabel(/^Date of the run/).fill(moment.date)
  await page
    .getByRole('textbox', { name: 'Time of the run (24-hour, Guyana time)' })
    .fill(moment.time)
  const level1 = page.getByRole('textbox', { name: 'Level 1 (mmol/L)' })
  await level1.fill(HIGH_LEVEL_1)
  // Shown while typing: how far the value is from the lot's target; and the plausible range of
  // the test's current form (S2.16).
  await expect(level1).toHaveAccessibleDescription(
    /^Lot GLU-L1-\d{4}: target mean 5\.0 mmol\/L, SD 0\.15 mmol\/L\. Plausible range 0\.5 to 60\.0 mmol\/L\. This value is \+4\.13 SD from the target mean, beyond 3 SD\.$/,
  )
  await page.getByRole('textbox', { name: 'Level 2 (mmol/L)' }).fill('15.0')
  const created = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      new URL(response.url()).pathname === '/api/v1/qc/runs' &&
      response.status() === 201,
  )
  await page.getByRole('button', { name: 'Save QC run' }).click()
  const run = (await (await created).json()) as { id: string; runAt: string }

  // The verdict at once, on the entry page.
  const saved = page.getByRole('group', { name: 'Saved QC run' })
  await expect(saved).toBeVisible({ timeout: 30_000 })
  await expect(saved).toBeFocused()
  await expect(saved.getByText('Rejected', { exact: true })).toHaveAttribute(
    'data-variant',
    'error',
  )
  await expect(saved.getByText('Open', { exact: true })).toHaveAttribute('data-slot', 'badge')
  await expect(saved).toContainText(
    // 1-3s first (reject rules before the warning), 1-2s last. On a backend where earlier
    // journeys left high level 1 readings just before, rules across runs (2-2s, 4-1s) may come
    // in between; a fresh seed gives exactly "1-3s, 1-2s".
    new RegExp(
      `Level 1: ${HIGH_LEVEL_1.replace('.', '\\.')}\\d* mmol/L \\(\\+4\\.13 SD\\)\\. Rules broken: 1-3s, ([^.]+, )?1-2s\\.`,
    ),
  )
  // The run is at the moment entered (Guyana time, UTC−4 all year).
  expect(Date.parse(run.runAt)).toBe(Date.parse(`${moment.date}T${moment.time}:00-04:00`))
  await expect(saved.locator('[data-slot="alert-title"]')).toHaveText(
    new RegExp(`^Saved: the glucose QC run of .*, ${moment.time}$`),
  )
  await expect(page.locator('[data-slot="save-status"]')).toContainText(/^Saved at \d{2}:\d{2}: /)
  const shown = /Level 1: ([\d.]+) mmol\/L/.exec((await saved.textContent()) ?? '')![1]!
  return { id: run.id, level1: shown }
}

/** The list row of the run with this id. */
function enteredRow(page: Page, runId: string) {
  return runsTable(page).locator(`tr[data-run-id="${runId}"]`)
}

/** An HIV Ag/Ab ELISA run with every control within its kit limit (optical densities). */
const ELISA_VALUES: Readonly<Record<(typeof ELISA_CONTROLS)[number]['name'], string>> = {
  'Negative control mean': '0.071',
  'Highest negative control': '0.094',
  'Antibody positive control': '2.120',
  'Antigen positive control': '1.850',
}
/** The antigen positive control exactly on its limit: outside it (valid only above 0.900). */
const ON_THE_LIMIT = '0.900'

/**
 * Open the QC run form as `page`'s user (`serology.entry`), choose the HIV Ag/Ab ELISA and fill
 * its run at `moment` with `values`, after checking its four OD fields: labelled with the unit,
 * the kit's limit as the hint, and in Tab order (plan S3.13, row 24). Nothing is saved.
 */
async function fillElisaRun(
  page: Page,
  moment: { date: string; time: string },
  values: Readonly<Record<(typeof ELISA_CONTROLS)[number]['name'], string>>,
) {
  await page.goto('/d/serology/qc/new')
  await expect(page.getByRole('heading', { level: 1, name: 'Enter QC run' })).toBeVisible({
    timeout: QC_TIMEOUT,
  })
  const test = page.getByRole('combobox', { name: 'Test' })
  await expect(test).toBeEnabled()
  await test.selectOption('hiv_elisa')
  await page.getByLabel(/^Date of the run/).fill(moment.date)
  await page
    .getByRole('textbox', { name: 'Time of the run (24-hour, Guyana time)' })
    .fill(moment.time)
  const field = (name: string) => page.getByRole('textbox', { name: `${name} (OD)` })
  for (const control of ELISA_CONTROLS) {
    await expect(field(control.name)).toHaveAccessibleDescription(
      `Valid ${control.limit} OD (kit limit).`,
    )
  }
  // No target mean, SD or distance from it: a limit control has none.
  await expect(page.getByText(/target mean|SD from the target/)).toHaveCount(0)
  await field(ELISA_CONTROLS[0].name).focus()
  for (const control of ELISA_CONTROLS.slice(1)) {
    await page.keyboard.press('Tab')
    await expect(field(control.name)).toBeFocused()
  }
  for (const control of ELISA_CONTROLS) await field(control.name).fill(values[control.name])
}

test('the run moment keeps its Guyana date and time together, also across midnight', () => {
  // 00:02 in Guyana on 21 Nov (04:02 UTC): 3 minutes earlier is 20 Nov, 23:59.
  expect(runMoment(3, new Date('2026-11-21T04:02:00Z'))).toEqual({
    date: '2026-11-20',
    time: '23:59',
  })
  expect(runMoment(3, new Date('2026-11-21T16:00:00Z'))).toEqual({
    date: '2026-11-21',
    time: '11:57',
  })
})

test.describe('QC screens, part 2 (S2.9b)', () => {
  test.describe.configure({ timeout: 180_000 })

  test('haemchem.entry enters a 1-3s run and sees it at once; only the lab head can close it, and recording the action closes it in the list', async ({
    browser,
  }) => {
    const entryContext = await browser.newContext()
    const entry = await entryContext.newPage()
    const entryConsole = watchConsole(entry)
    await signIn(entry, 'haemchem.entry', / dashboard$/)
    // From the runs list: "Enter QC run" is the page's action.
    await navigation(entry).getByRole('link', { name: 'Quality control' }).click()
    await runsShown(entry)
    await expect(entry.getByRole('link', { name: 'Enter QC run' })).toHaveAttribute(
      'href',
      '/d/haem-chem/qc/new',
    )
    const { id: runId, level1 } = await enterRejectedGlucoseRun(entry, runMoment(3))
    await expectNoBannedStyles(entry)
    // Save again with nothing changed (UI review, round 2): no second run and no "Not saved";
    // the verdict of the run just saved stays and takes focus again.
    const posts: string[] = []
    entry.on('request', (request) => {
      if (request.method() === 'POST' && request.url().includes('/api/v1/qc/runs')) {
        posts.push(request.url())
      }
    })
    await entry.getByRole('button', { name: 'Save QC run' }).click()
    await expect(entry.getByRole('group', { name: 'Saved QC run' })).toBeFocused()
    await expect(entry.getByRole('region', { name: 'There is a problem' })).toHaveCount(0)
    await expect(entry.locator('[data-slot="save-status"]')).not.toContainText('Not saved')
    expect(posts).toEqual([])

    // In the list for data entry: rejected, review open, and no corrective-action control.
    await entry.getByRole('link', { name: 'Show the glucose QC runs' }).click()
    await expect(entry).toHaveURL('/d/haem-chem/qc?test=glucose')
    await runsShown(entry)
    const forEntry = enteredRow(entry, runId)
    await expect(forEntry).toHaveCount(1)
    // The value reads as on the entry page (the lot's precision; UI review).
    await expect(forEntry.locator('td').nth(1)).toContainText(`${level1} mmol/L`)
    await expect(forEntry.getByText('Open', { exact: true })).toHaveAttribute(
      'data-variant',
      'error',
    )
    await expect(entry.getByRole('button', { name: /Record corrective action/ })).toHaveCount(0)
    expect(entryConsole).toEqual([])

    // The lab head: the control on the open run, the dialog with its hint, then the action.
    const headContext = await browser.newContext()
    const head = await headContext.newPage()
    const headConsole = watchConsole(head)
    await signIn(head, 'haemchem.head', / dashboard$/)
    await head.goto('/d/haem-chem/qc?test=glucose')
    await runsShown(head)
    const row = enteredRow(head, runId)
    await expect(row).toHaveCount(1)
    const button = row.getByRole('button', { name: /^Record corrective action: glucose run of / })
    await expect(button).toBeVisible()
    // With the buttons the list still fits its card at 1366×768.
    await expectFitsCard(runsTable(head))
    await expectNoBannedStyles(head)

    // Escape closes the dialog and returns focus to the button.
    await button.click()
    let dialog = head.getByRole('dialog', { name: 'Record corrective action' })
    await expect(dialog).toBeVisible()
    await head.keyboard.press('Escape')
    await expect(dialog).toHaveCount(0)
    await expect(button).toBeFocused()

    await button.click()
    dialog = head.getByRole('dialog', { name: 'Record corrective action' })
    const text = dialog.getByRole('textbox', { name: 'What was done (up to 1,000 characters)' })
    // The hint, then the running count of the characters left.
    await expect(text).toHaveAccessibleDescription(`${PERSONAL_DATA_HINT} 1,000 characters left.`)
    await expect(dialog.getByText(PERSONAL_DATA_HINT, { exact: true })).toBeVisible()
    await expect(dialog).toContainText(/rejected \(Level 1: 1-3s, ([^.]+, )?1-2s\)/)
    // The page-at-rest check allows no shadow; a dialog is an overlay and has the overlay
    // shadow (ui-standards). Everything else of it is checked: no blur, no image, small radius.
    const look = await dialog.evaluate((element) => {
      const style = getComputedStyle(element)
      return {
        radius: parseFloat(style.borderTopLeftRadius),
        image: style.backgroundImage,
        backdrop: style.backdropFilter || 'none',
        filter: style.filter,
      }
    })
    expect(look.radius).toBeLessThanOrEqual(4)
    expect(look).toMatchObject({ image: 'none', backdrop: 'none', filter: 'none' })
    // Nothing typed: the problem is listed, the dialog stays.
    await dialog.getByRole('button', { name: 'Record corrective action' }).click()
    await expect(dialog.getByRole('region', { name: 'There is a problem' })).toContainText(
      'Describe what was done about the rejected run.',
    )
    await text.fill('Recalibrated the analyser and re-ran both levels; within limits (synthetic).')
    // The save is held on its way (S2.16, UI review S2.9b round 3): a real mouse click on the
    // dimmed backdrop leaves the dialog open and the focus on its button, never on the page.
    let releaseAction: () => void = () => {}
    const actionHeld = new Promise<void>((resolve) => {
      releaseAction = resolve
    })
    const actionPath = '**/api/v1/qc/runs/*/corrective-actions'
    await head.route(actionPath, async (route) => {
      await actionHeld
      await route.continue()
    })
    const isAction = (request: { method(): string; url(): string }) =>
      request.method() === 'POST' && request.url().endsWith('/corrective-actions')
    const actionSent = head.waitForRequest(isAction)
    const actionAnswered = head.waitForResponse((response) => isAction(response.request()))
    const record = dialog.getByRole('button', { name: 'Record corrective action' })
    await record.click()
    await actionSent
    await expect(record).toBeFocused()
    await head.mouse.click(8, 8)
    await expect(dialog).toBeVisible()
    await expect(record).toBeFocused()
    releaseAction()
    expect((await actionAnswered).status()).toBe(201)
    await head.unroute(actionPath)

    await expect(dialog).toHaveCount(0, { timeout: 30_000 })
    const recorded = head.locator('[data-outcome="corrective-action"]')
    await expect(recorded).toContainText(/^Corrective action recorded: glucose run of /)
    // The run is closed in the list, and its control is gone.
    await expect(row.getByText('Closed', { exact: true })).toHaveAttribute('data-slot', 'badge', {
      timeout: QC_TIMEOUT,
    })
    await expect(row.getByRole('button')).toHaveCount(0)
    await expect(row.getByText('Rejected', { exact: true })).toBeVisible()
    await expectNoBannedStyles(head)
    expect(headConsole).toEqual([])

    // The Director reads it as closed too, with no control and no "Enter QC run".
    const directorContext = await browser.newContext()
    const director = await directorContext.newPage()
    const directorConsole = watchConsole(director)
    await signIn(director, 'director', 'Director hub')
    await director.goto('/d/haem-chem/qc?test=glucose')
    await runsShown(director)
    await expect(enteredRow(director, runId).getByText('Closed', { exact: true })).toBeVisible()
    await expect(director.getByRole('button', { name: /Record corrective action/ })).toHaveCount(0)
    await expect(director.getByRole('link', { name: 'Enter QC run' })).toHaveCount(0)
    await director.goto('/d/haem-chem/qc/new')
    await expect(director.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    expect(directorConsole).toEqual([])

    for (const context of [entryContext, headContext, directorContext]) await context.close()
  })

  test('haemchem.entry: an impossible reading is refused with the API’s message, in the browser and by the server (S2.16)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.entry', / dashboard$/)
    const runPosts: string[] = []
    page.on('request', (request) => {
      if (request.method() === 'POST' && new URL(request.url()).pathname === '/api/v1/qc/runs') {
        runPosts.push(request.url())
      }
    })
    const message = 'Enter a glucose value between 0.5 and 60.0 mmol/L.'
    const fillRun = async (level1: string) => {
      await page.goto('/d/haem-chem/qc/new')
      await expect(page.getByRole('heading', { level: 1, name: 'Enter QC run' })).toBeVisible({
        timeout: QC_TIMEOUT,
      })
      const testList = page.getByRole('combobox', { name: 'Test' })
      await expect(testList).toBeEnabled()
      await testList.selectOption('glucose')
      const moment = runMoment(2)
      await page.getByLabel(/^Date of the run/).fill(moment.date)
      await page
        .getByRole('textbox', { name: 'Time of the run (24-hour, Guyana time)' })
        .fill(moment.time)
      await page.getByRole('textbox', { name: 'Level 1 (mmol/L)' }).fill(level1)
      await page.getByRole('textbox', { name: 'Level 2 (mmol/L)' }).fill('15.0')
    }

    // In the browser: the range of the glucose form is the hint, and 99999 is refused there.
    await fillRun('99999')

    // The date field keeps the 2px ring in the focus colour at every Tab stop inside it, the
    // browser's calendar button included (S2.16, UI review S2.9b round 3). The shared control
    // style has `transition-colors` (150 ms, outline-color included), so at each stop the
    // computed outline is read until it has settled, then compared exactly.
    const runDate = page.getByLabel(/^Date of the run/)
    const ring = () =>
      runDate.evaluate((input) => {
        const probe = document.createElement('span')
        probe.style.color = 'var(--focus)'
        document.body.append(probe)
        const focus = getComputedStyle(probe).color
        probe.remove()
        const style = getComputedStyle(input)
        return {
          inside: document.activeElement === input,
          width: style.outlineWidth,
          style: style.outlineStyle,
          color: style.outlineColor,
          focus,
        }
      })
    await runDate.focus()
    let stops = 0
    for (let press = 0; press < 8; press++) {
      const first = await ring()
      if (!first.inside) break
      stops += 1
      await expect
        .poll(async () => {
          const now = await ring()
          return { inside: now.inside, width: now.width, style: now.style, color: now.color }
        })
        .toEqual({ inside: true, width: '2px', style: 'solid', color: first.focus })
      await page.keyboard.press('Tab')
    }
    // The date's parts and the calendar button: more than one stop inside the field.
    expect(stops).toBeGreaterThanOrEqual(2)

    const level1 = page.getByRole('textbox', { name: 'Level 1 (mmol/L)' })
    await expect(level1).toHaveAccessibleDescription(/Plausible range 0\.5 to 60\.0 mmol\/L\.$/)
    await page.getByRole('button', { name: 'Save QC run' }).click()
    const summary = page.getByRole('region', { name: 'There is a problem' })
    await expect(summary).toBeFocused()
    // In the summary, after the control's name; next to the field, word for word.
    await expect(summary.getByRole('link')).toHaveText([`Level 1: ${message}`])
    await expect(level1).toHaveAccessibleDescription(
      new RegExp(`^Error: ${message.replace(/\./g, '\\.')}`),
    )
    expect(runPosts).toEqual([])
    await expectNoBannedStyles(page)

    // By the server: with a form whose range is wider (as if it changed since the page opened),
    // the browser lets it through and the API's own field message is shown in the summary.
    const formPath = (url: URL) =>
      url.pathname === '/api/v1/departments/haem-chem/form-schema' &&
      url.searchParams.get('test') === 'glucose'
    await page.route(formPath, async (route) => {
      const response = await route.fetch()
      const form = (await response.json()) as {
        schema: { properties: { value: { maximum: number } } }
      }
      form.schema.properties.value.maximum = 100_000
      await route.fulfill({ response, json: form })
    })
    const refused = page.waitForResponse(
      (response) =>
        response.request().method() === 'POST' &&
        new URL(response.url()).pathname === '/api/v1/qc/runs',
    )
    // The refused save's key is abandoned, then the outcome acknowledged once shown (S1.13b).
    const acknowledged = page.waitForResponse(
      (response) =>
        response.request().method() === 'POST' &&
        /^\/api\/v1\/operations\/[^/]+\/ack$/.test(new URL(response.url()).pathname),
    )
    await fillRun('99999')
    // Inside the widened range, so the distance from the target follows the range.
    await expect(level1).toHaveAccessibleDescription(
      /Plausible range 0\.5 to 100000\.0 mmol\/L\. This value is \+/,
    )
    await page.getByRole('button', { name: 'Save QC run' }).click()
    const answer = await refused
    expect(answer.status()).toBe(400)
    expect(await answer.json()).toMatchObject({
      errors: [{ field: 'readings[0].value', message }],
    })
    await expect(summary).toBeFocused()
    await expect(summary.getByRole('link')).toHaveText([`Level 1: ${message}`])
    await expect(level1).toHaveAccessibleDescription(
      new RegExp(`^Error: ${message.replace(/\./g, '\\.')}`),
    )
    await expect(page.locator('[data-slot="save-status"]')).toContainText(
      'Not saved (the glucose QC run of',
    )
    // Settled before the test ends: nothing left unresolved for this login.
    expect((await acknowledged).ok()).toBe(true)
    await expect(page.getByRole('button', { name: 'Save QC run' })).toBeEnabled()
    await page.unroute(formPath)
    // The browser reports the refused request; nothing else.
    expect(consoleProblems.filter((text) => !/status of 400/.test(text))).toEqual([])
  })

  test('serology.entry: problems listed at the top, kit controls in words, no Haem/Chem form', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'serology.entry', / dashboard$/)
    await page.goto('/d/serology/qc/new')
    await expect(page.getByRole('heading', { level: 1, name: 'Enter QC run' })).toBeVisible({
      timeout: QC_TIMEOUT,
    })
    const test = page.getByRole('combobox', { name: 'Test' })
    await expect(test).toBeEnabled()
    await expect(test).toBeFocused()
    // Kits of the tests in use only (S2.15): never the retired Dengue NS1 or HIV screen; the HIV
    // Ag/Ab ELISA with its limit controls since S3.13.
    await expect(test.getByRole('option')).toHaveText([
      'Choose the test',
      'Dengue IgM ELISA',
      'HIV Ag/Ab ELISA',
      'HIV rapid test',
      'Syphilis RPR',
    ])
    await test.selectOption('dengue_igm')
    // Nothing chosen: one problem per kit control, at the top, focused, in page order (the
    // API's: kit controls by name, as in the runs list).
    await page.getByRole('button', { name: 'Save QC run' }).click()
    const summary = page.getByRole('region', { name: 'There is a problem' })
    await expect(summary).toBeFocused()
    await expect(summary.getByRole('link')).toHaveText([
      'Choose the reading of the negative control.',
      'Choose the reading of the positive control.',
    ])
    await expect(page.getByRole('group', { name: /control/ })).toHaveText([
      /^Negative control/,
      /^Positive control/,
    ])
    const positive = page.getByRole('group', { name: /^Positive control/ })
    await expect(positive).toContainText(/Expected reading: Positive\./)
    await expect(positive.getByRole('radio', { name: 'Positive' })).toBeVisible()
    await expectNoBannedStyles(page)
    expect(consoleProblems).toEqual([])

    // Another department's form: "Page not found", and nothing is asked of the QC API.
    const requests: string[] = []
    page.on('request', (request) => {
      if (request.url().includes('/api/v1/qc/')) requests.push(request.url())
    })
    await page.goto('/d/haem-chem/qc/new')
    await expect(page.getByRole('heading', { level: 1, name: 'Page not found' })).toBeVisible()
    expect(requests).toEqual([])
  })

  test('serology.entry enters an HIV Ag/Ab ELISA run with the antigen positive control on its limit: rejected at once, outside kit limit; serology.head and the Director get one alert naming the control (S3.13)', async ({
    browser,
  }) => {
    const entryContext = await browser.newContext()
    const entry = await entryContext.newPage()
    const entryConsole = watchConsole(entry)
    await signIn(entry, 'serology.entry', / dashboard$/)
    await fillElisaRun(entry, runMoment(6), {
      ...ELISA_VALUES,
      'Antigen positive control': ON_THE_LIMIT,
    })
    const created = entry.waitForResponse(
      (response) =>
        response.request().method() === 'POST' &&
        new URL(response.url()).pathname === '/api/v1/qc/runs' &&
        response.status() === 201,
    )
    // The save's outcome is acknowledged once shown (S1.13b); it may finish after the verdict
    // appears, so the test waits for it before closing the context.
    const acknowledged = entry.waitForResponse(
      (response) =>
        response.request().method() === 'POST' &&
        /^\/api\/v1\/operations\/[^/]+\/ack$/.test(new URL(response.url()).pathname),
    )
    await entry.getByRole('button', { name: 'Save QC run' }).click()
    const run = (await (await created).json()) as {
      id: string
      status: string
      reviewState: string
      readings: {
        level: number | null
        controlName: string | null
        controlType: string
        violations: string[]
      }[]
    }
    // On the limit is outside it (the kit says "above 0.9"): rejected, review open, KIT_LIMIT on
    // level 4 only; every reading is a limit control, named.
    expect(run.status).toBe('REJECTED')
    expect(run.reviewState).toBe('OPEN')
    expect(
      [...run.readings]
        .sort((a, b) => (a.level ?? 0) - (b.level ?? 0))
        .map(({ level, controlName, controlType, violations }) => ({
          level,
          controlName,
          controlType,
          violations,
        })),
    ).toEqual(
      ELISA_CONTROLS.map((control, index) => ({
        level: index + 1,
        controlName: control.name,
        controlType: 'limit',
        violations: index === 3 ? ['KIT_LIMIT'] : [],
      })),
    )

    // The verdict at once, each control by name in OD, no level and no z-score.
    const saved = entry.getByRole('group', { name: 'Saved QC run' })
    await expect(saved).toBeFocused({ timeout: 30_000 })
    await expect(saved.getByText('Rejected', { exact: true })).toHaveAttribute(
      'data-variant',
      'error',
    )
    await expect(saved.getByText('Open', { exact: true })).toHaveAttribute('data-slot', 'badge')
    await expect(saved).toContainText(
      'Antigen positive control: 0.900 OD. Rules broken: outside kit limit.',
    )
    await expect(saved).toContainText('Negative control mean: 0.071 OD. No rules broken.')
    await expect(saved).toContainText('Antibody positive control: 2.120 OD. No rules broken.')
    await expect(saved).not.toContainText(/SD\)|Level \d/)
    // Settled before the context closes: nothing left unresolved for this login.
    expect((await acknowledged).ok()).toBe(true)
    await expect(entry.getByRole('button', { name: 'Save QC run' })).toBeEnabled()
    await expectNoBannedStyles(entry)
    expect(entryConsole).toEqual([])
    await entryContext.close()

    // The lab head and the Director: exactly one alert for the run (one rule), the control named.
    for (const [login, landing] of [
      ['serology.head', / dashboard$/],
      ['director', 'Director hub'],
    ] as const) {
      const context = await browser.newContext()
      const page = await context.newPage()
      const consoleProblems = watchConsole(page)
      await signIn(page, login, landing)
      await page.goto('/alerts')
      const alerts = page
        .getByRole('table', {
          name: /^(Your open alerts|All your alerts, open and acknowledged), newest first\.$/,
        })
        .locator(`tr[data-run-id="${run.id}"]`)
      // The alert is raised just after the save: ask again until it is there.
      await expect(async () => {
        await page.reload()
        await expect(alerts).toHaveCount(1, { timeout: 2_000 })
      }).toPass({ timeout: 60_000 })
      const cells = (await alerts.getByRole('cell').allTextContents()).map((text) =>
        text.replaceAll(String.fromCharCode(0xa0), ' ').trim(),
      )
      expect(cells.slice(0, 3), login).toEqual([
        'Serology',
        'HIV Ag/Ab ELISA (antigen positive control)',
        'Outside kit limit',
      ])
      await expect(alerts.getByText('Open', { exact: true })).toHaveAttribute(
        'data-variant',
        'error',
      )
      // The rule in plain words under the table.
      await expect(page.getByRole('region', { name: /^What the rules/ })).toContainText(
        "Outside kit limitA control's optical density was outside the kit's limit, so the run is not valid.",
      )
      // The link opens the control's chart, where the reading on the limit reads "Outside".
      await alerts
        .getByRole('link', {
          name: /^View chart: control chart for the HIV Ag\/Ab ELISA QC run of /,
        })
        .click()
      await expect(page).toHaveURL(/\/d\/serology\/qc\/[0-9a-f-]{36}/)
      await drawnChart(page, 'HIV Ag/Ab ELISA antigen positive control readings')
      await expect(
        readingsTable(page)
          .getByRole('row')
          .filter({ has: page.getByRole('cell', { name: 'Outside', exact: true }) })
          .filter({ has: page.getByRole('cell', { name: '0.900', exact: true }) }),
      ).toHaveCount(1)
      await expectNoBannedStyles(page)
      expect(consoleProblems, login).toEqual([])
      await context.close()
    }
  })

  test('serology.entry: an HIV Ag/Ab ELISA value above 4.000 OD is sent, refused by the server and shown at its field (S3.13)', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'serology.entry', / dashboard$/)
    const message = 'Enter an HIV Ag/Ab ELISA value between 0.000 and 4.000 OD.'
    await fillElisaRun(page, runMoment(5), {
      ...ELISA_VALUES,
      'Antigen positive control': '4.001',
    })
    const refused = page.waitForResponse(
      (response) =>
        response.request().method() === 'POST' &&
        new URL(response.url()).pathname === '/api/v1/qc/runs',
    )
    // The refused save's key is abandoned, then the outcome acknowledged once shown (S1.13b).
    const acknowledged = page.waitForResponse(
      (response) =>
        response.request().method() === 'POST' &&
        /^\/api\/v1\/operations\/[^/]+\/ack$/.test(new URL(response.url()).pathname),
    )
    await page.getByRole('button', { name: 'Save QC run' }).click()
    // No browser check of a limit control's range: the request goes, and the server refuses it.
    const answer = await refused
    expect(answer.status()).toBe(400)
    expect(await answer.json()).toMatchObject({
      errors: [{ field: 'readings[3].value', message }],
    })
    const summary = page.getByRole('region', { name: 'There is a problem' })
    await expect(summary).toBeFocused()
    await expect(summary.getByRole('link')).toHaveText([`Antigen positive control: ${message}`])
    const field = page.getByRole('textbox', { name: 'Antigen positive control (OD)' })
    await expect(field).toHaveAccessibleDescription(
      `Error: ${message} Valid above 0.900 OD (kit limit).`,
    )
    await expect(field).toHaveAttribute('aria-invalid', 'true')
    await expect(field).toHaveValue('4.001')
    await expect(page.locator('[data-slot="save-status"]')).toContainText(
      'Not saved (the HIV Ag/Ab ELISA QC run of',
    )
    // Settled before the test ends: nothing left unresolved for this login.
    expect((await acknowledged).ok()).toBe(true)
    await expect(page.getByRole('button', { name: 'Save QC run' })).toBeEnabled()
    await expectNoBannedStyles(page)
    // The browser reports the refused request; nothing else.
    expect(consoleProblems.filter((text) => !/status of 400/.test(text))).toEqual([])
  })
})

/*
 * Screenshots of part 2 (S2.9b) for verify-ui, only with E2E_SCREENSHOTS=1:
 * written to .verification/stage2-s2.9b/ (gitignored). Each size enters one
 * more 1-3s glucose run and closes it.
 */
test.describe('screenshots, part 2', () => {
  test.skip(!process.env.E2E_SCREENSHOTS, 'Set E2E_SCREENSHOTS=1 to capture screenshots.')
  test.describe.configure({ timeout: 180_000 })

  for (const [index, viewport] of [
    { width: 1366, height: 768 },
    { width: 1920, height: 1080 },
  ].entries()) {
    const size = `${viewport.width}x${viewport.height}`

    test(`QC entry and corrective actions at ${size}`, async ({ browser }) => {
      const shoot = async (page: Page, name: string, fullPage = true) => {
        await page.evaluate(() => document.fonts.ready)
        await page.screenshot({ path: path.join(SCREENSHOTS_9B, `${name}-${size}.png`), fullPage })
      }
      const open = async (login: string, landing: RegExp | string) => {
        const context = await browser.newContext({ viewport })
        const page = await context.newPage()
        await signIn(page, login, landing)
        return { context, page }
      }

      const entry = await open('haemchem.entry', / dashboard$/)
      await entry.page.goto('/d/haem-chem/qc')
      await runsShown(entry.page)
      await shoot(entry.page, 'qc-list-haemchem-entry')
      await entry.page.goto('/d/haem-chem/qc/new')
      const testSelect = entry.page.getByRole('combobox', { name: 'Test' })
      await expect(testSelect).toBeEnabled({ timeout: QC_TIMEOUT })
      await shoot(entry.page, 'qc-new-empty-haemchem-entry')
      await entry.page.getByRole('button', { name: 'Save QC run' }).click()
      await expect(entry.page.getByRole('region', { name: 'There is a problem' })).toBeFocused()
      await shoot(entry.page, 'qc-new-problems-haemchem-entry')
      await testSelect.selectOption('glucose')
      const moment = runMoment(10 + index)
      await entry.page.getByLabel(/^Date of the run/).fill(moment.date)
      await entry.page
        .getByRole('textbox', { name: 'Time of the run (24-hour, Guyana time)' })
        .fill(moment.time)
      await entry.page.getByRole('textbox', { name: 'Level 1 (mmol/L)' }).fill(HIGH_LEVEL_1)
      await entry.page.getByRole('textbox', { name: 'Level 2 (mmol/L)' }).fill('15.0')
      await shoot(entry.page, 'qc-new-filled-haemchem-entry')
      const created = entry.page.waitForResponse(
        (response) =>
          response.request().method() === 'POST' &&
          new URL(response.url()).pathname === '/api/v1/qc/runs' &&
          response.status() === 201,
      )
      await entry.page.getByRole('button', { name: 'Save QC run' }).click()
      const { id: runId } = (await (await created).json()) as { id: string }
      await expect(entry.page.getByRole('group', { name: 'Saved QC run' })).toBeFocused({
        timeout: 30_000,
      })
      // As the user sees it after saving: the verdict at the top, in the viewport.
      await shoot(entry.page, 'qc-new-saved-rejected-haemchem-entry', false)
      await entry.context.close()

      const serology = await open('serology.entry', / dashboard$/)
      await serology.page.goto('/d/serology/qc/new?test=dengue_igm')
      await expect(serology.page.getByRole('group', { name: /^Positive control/ })).toBeVisible({
        timeout: QC_TIMEOUT,
      })
      await shoot(serology.page, 'qc-new-kit-controls-serology-entry')
      await serology.context.close()

      const head = await open('haemchem.head', / dashboard$/)
      await head.page.goto('/d/haem-chem/qc?test=glucose&review=open')
      await runsShown(head.page)
      await shoot(head.page, 'qc-list-open-haemchem-head')
      const button = enteredRow(head.page, runId).getByRole('button', {
        name: /^Record corrective action: /,
      })
      await button.click()
      const dialog = head.page.getByRole('dialog', { name: 'Record corrective action' })
      await expect(dialog).toBeVisible()
      await shoot(head.page, 'qc-dialog-haemchem-head', false)
      await dialog.getByRole('button', { name: 'Record corrective action' }).click()
      await expect(dialog.getByRole('region', { name: 'There is a problem' })).toBeVisible()
      await shoot(head.page, 'qc-dialog-problem-haemchem-head', false)
      await dialog
        .getByRole('textbox')
        .fill('Recalibrated the analyser and re-ran both levels; within limits (synthetic).')
      await shoot(head.page, 'qc-dialog-filled-haemchem-head', false)
      await dialog.getByRole('button', { name: 'Record corrective action' }).click()
      await expect(dialog).toHaveCount(0, { timeout: 30_000 })
      await expect(head.page.locator('[data-outcome="corrective-action"]')).toBeVisible()
      await runsShown(head.page)
      await shoot(head.page, 'qc-list-recorded-haemchem-head', false)
      await head.context.close()
    })
  }
})
