import { readFile } from 'node:fs/promises'
import path from 'node:path'

import { type Download, type Page, type Request } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { D51_BANNED, TREATMENT_WORDS } from '../src/test/d51.ts'
import { findBannedRenderedStyles } from './support/bannedStyles.ts'
import { findIdentifiers, findInvisible } from './support/identifiers.ts'
import { apiAntibiogram, type Antibiogram } from './support/antibiogram.ts'
import {
  describePdf,
  FIRST_ANTIBIOGRAM_PAGE,
  microPdfProblems,
  PDF_MAX_BYTES,
  PDF_MIN_BYTES,
  pdfPageTexts,
  pdfScanTexts,
  summaryDate,
} from './support/pdf.ts'
import { excelDay, readCsv, readWorkbook, type CellValue } from './support/spreadsheets.ts'

/*
 * The Microbiology culture export (plan S3b.12), on the seeded stack,
 * read-only: it writes no culture, only one audit row per export, like
 * export.spec.ts. `micro.head` opens the dashboard for the last 90 days at the
 * seed's made-up facility DEMO-B, exports Excel and CSV through the dialog,
 * and both files are parsed and held against the dashboard API for the same
 * range and facility: the documented columns, every row from DEMO-B, the
 * summary's rows and figures, the rows' CRE isolates, no identifier, no
 * invisible word joiner (U+2060), and figures only (D51, with the one word
 * list both sides read: src/test/d51.ts). The PDF summary of the same range
 * and facility follows (plan S3.10): its name, media type, header and trailer,
 * size and Title with the facility and the period; at least three pages, the
 * count computed from the layout (plan S3b.13, D118: the antibiogram from page
 * 3, over as many pages as its tables need), and its pages' text read back
 * (support/pdf.ts, which refuses any content the backend's writer does not
 * emit, and reads each line as displayed): "Page N of M" footers that agree
 * with that count, the "Antibiogram" and "Antibiogram, continued" headings,
 * reference names only as the key draws them (the key held against the API's
 * antibiogram), D51 over every page, and no identifier. The backend tests check the text in
 * full (PdfSummaryIT, ExportSeededIT). The national export
 * follows with the same checks. The Director sees Export and downloads the
 * national PDF summary; `micro.entry` sees no Export.
 *
 * Needs the seeded backend (see e2e/README.md), seeded up to today in Guyana
 * like export.spec.ts: the presets end on the server's today. Skipped when
 * the seed's made-up facilities (DEMO-A, DEMO-B, DEMO-C) are not listed.
 * It compares with the API at run time, so writing specs that ran earlier do
 * not break it; it never runs against the demo or rehearsal database (its
 * audit rows would show on the audit page during the demo).
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the Microbiology export journeys in CI.')
}
test.skip(
  !PASSWORD,
  'Set E2E_PASSWORD and start the seeded backend to run the Microbiology export journeys.',
)

/** Today in Guyana, `yyyy-MM-dd`. */
const GUYANA_TODAY = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Guyana' }).format(
  new Date(),
)
const SEED_ANCHOR = process.env.E2E_SEED_ANCHOR
if (SEED_ANCHOR && SEED_ANCHOR !== GUYANA_TODAY) {
  throw new Error(
    `micro-export.spec.ts needs a backend seeded up to today (${GUYANA_TODAY}); E2E_SEED_ANCHOR is ${SEED_ANCHOR}.`,
  )
}

const SCREENSHOTS = path.resolve(import.meta.dirname, '../../.verification/stage3b-s3b.12')
const shots = process.env.E2E_SCREENSHOTS === '1'

/** Statistics may still be prepared just after a start (503); the page asks again by itself. */
const FIGURES_TIMEOUT = 30_000
/** A 90-day export is made while the request waits. */
const EXPORT_TIMEOUT = 60_000

function addDays(day: string, days: number): string {
  const [y, m, d] = day.split('-').map(Number)
  return new Date(Date.UTC(y!, m! - 1, d!) + days * 86_400_000).toISOString().slice(0, 10)
}

const FIRST_DAY = addDays(GUYANA_TODAY, -89)
const MADE_UP = ['DEMO-A', 'DEMO-B', 'DEMO-C']
const FACILITY = 'DEMO-B'
const FACILITY_TEXT = 'DEMO-B – Demo Hospital B (made-up)'

/** The Data sheet's and the CSV's columns, in order (S3b.12, CultureColumn). */
const COLUMNS = [
  'Row',
  'Facility code',
  'Facility',
  'Specimen',
  'Culture result',
  'Received',
  'Entered',
  'Sex',
  'Isolate 1 organism',
  'Isolate 1 screen complete',
  'Isolate 1 phenotypes',
  'Isolate 2 organism',
  'Isolate 2 screen complete',
  'Isolate 2 phenotypes',
  'Isolate 3 organism',
  'Isolate 3 screen complete',
  'Isolate 3 phenotypes',
  'Synthetic',
]
const column = (name: string) => COLUMNS.indexOf(name)
const PHENOTYPE_COLUMNS = [1, 2, 3].map((position) => column(`Isolate ${position} phenotypes`))
const TIME_COLUMNS = [column('Received'), column('Entered')]
const BOOLEAN_COLUMNS = [
  ...[1, 2, 3].map((position) => column(`Isolate ${position} screen complete`)),
  column('Synthetic'),
]

/** The six phenotype meaning cells of the Columns sheet, pinned verbatim (D51, plan S3b.12). */
const PHENOTYPE_MEANINGS = [
  'ESBL: extended-spectrum beta-lactamase',
  'CRE: carbapenemase or carbapenem resistance (carbapenem-resistant Enterobacterales)',
  'MBL: metallo-beta-lactamase',
  'MRSA: methicillin-resistant Staphylococcus aureus',
  'VRE: vancomycin-resistant enterococcus',
  'ICR: inducible clindamycin resistance',
]

/** The dashboard's priority phenotypes and their summary labels. */
const PHENOTYPE_LABELS = {
  ESBL: 'ESBL among Enterobacterales',
  CRE: 'CRE among Enterobacterales',
  MRSA: 'MRSA among Staphylococcus aureus',
} as const

/**
 * Console errors and warnings. Just after the backend starts, the dashboard's
 * figures may answer 503 "Statistics are being prepared" and the page asks
 * again by itself; the browser logs each such answer, which is expected. Any
 * other failed load (an export's included) still counts.
 */
function watchConsole(page: Page) {
  const problems: string[] = []
  page.on('console', (message) => {
    if (message.type() !== 'error' && message.type() !== 'warning') return
    const source = message.location().url
    const preparing =
      /status of 503/.test(message.text()) &&
      /\/api\/v1\/(?:departments\/[^/]+\/dashboard|metrics\/)/.test(source)
    if (!preparing) problems.push(`${message.text()} (${source})`)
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

async function facilities(page: Page) {
  const response = await page.request.get('/api/v1/facilities', { headers: await bearer(page) })
  expect(response.status()).toBe(200)
  return (await response.json()) as { code: string; name: string }[]
}

interface Rate {
  numerator: number
  denominator: number
  rate: number | null
  lower: number | null
  upper: number | null
}

interface Phenotype {
  phenotype: string
  resistant: number
  screened: number
  notScreened: number
  share: number | null
  lower: number | null
  upper: number | null
  tooFewIsolates: boolean
}

interface AmrKpi {
  metric: string
  specimen: string | null
  amr: {
    value: {
      count: number | null
      categories: { category: string; count: number }[] | null
      rate: Rate | null
      phenotypes: Phenotype[] | null
    }
  }
}

/** `GET /departments/micro/dashboard` for the export's range and facility; asks again while being prepared. */
async function dashboard(page: Page, facility: string | null) {
  const query = facility == null ? 'range=90d' : `range=90d&facility=${facility}`
  const headers = await bearer(page)
  let body: { kpis: AmrKpi[] } | null = null
  await expect
    .poll(
      async () => {
        const response = await page.request.get(`/api/v1/departments/micro/dashboard?${query}`, {
          headers,
        })
        if (response.status() === 200) body = (await response.json()) as { kpis: AmrKpi[] }
        return response.status()
      },
      { timeout: FIGURES_TIMEOUT },
    )
    .toBe(200)
  const kpis = body!.kpis
  // Exactly one KPI per metric and specimen (as AmrKpiLookup on the backend): micro.json lists
  // amr.positivity twice since S3b.15 (every specimen, then blood), so a first match could read the wrong one.
  const kpi = (metric: string, specimen: string | null = null) => {
    const found = kpis.filter(
      (entry) => entry.metric === metric && (entry.specimen ?? null) === specimen,
    )
    expect(
      found,
      `exactly one ${metric}${specimen == null ? '' : `/${specimen}`} on the dashboard`,
    ).toHaveLength(1)
    return found[0]!.amr.value
  }
  return {
    cultures: kpi('amr.cultures'),
    allPositive: kpi('amr.positivity').rate!,
    positive: kpi('amr.positivity', 'BLOOD').rate!,
    contaminated: kpi('amr.contamination').rate!,
    phenotypes: kpi('amr.priority_resistance').phenotypes!,
  }
}

async function shoot(page: Page, name: string) {
  if (!shots) return
  for (const [width, height] of [
    [1366, 768],
    [1920, 1080],
  ] as const) {
    await page.setViewportSize({ width, height })
    await page.screenshot({ path: path.join(SCREENSHOTS, `${name}-${width}.png`), fullPage: true })
  }
  await page.setViewportSize({ width: 1366, height: 768 })
}

const updated = (page: Page) => page.locator('[data-slot="dashboard-updated"]')
const exportDialog = (page: Page) => page.getByRole('dialog', { name: 'Export cultures' })
const exportButton = (page: Page) => page.getByRole('button', { name: 'Export', exact: true })

async function openDashboard(page: Page, facility: string | null) {
  await page.goto(
    facility == null ? '/d/micro?range=90d' : `/d/micro?range=90d&facility=${facility}`,
  )
  await expect(updated(page)).toHaveText(/^Figures for /, { timeout: FIGURES_TIMEOUT })
}

type Format = 'csv' | 'xlsx' | 'pdf'

/** Each format's radio and action in the dialog (S3b.12; the PDF summary, S3.10). */
const FORMATS: Record<Format, { label: string; action: string }> = {
  xlsx: { label: 'Excel (.xlsx)', action: 'Export to Excel' },
  csv: { label: 'CSV (.csv)', action: 'Export to CSV' },
  pdf: { label: 'PDF summary (.pdf)', action: 'Export PDF summary' },
}

function isExportRequest(format: Format) {
  return (request: Request) => new URL(request.url()).pathname === `/api/v1/exports/${format}`
}

async function saved(download: Download): Promise<Buffer> {
  expect(await download.failure()).toBeNull()
  return readFile(await download.path())
}

/** Click the dialog's export button; the download, its request, the answer's media type and the saved file. */
async function exportAs(page: Page, format: Format) {
  const { label, action } = FORMATS[format]
  const dialog = exportDialog(page)
  await dialog.getByRole('radio', { name: label }).check()
  const [download, request, response] = await Promise.all([
    page.waitForEvent('download', { timeout: EXPORT_TIMEOUT }),
    page.waitForRequest(isExportRequest(format)),
    page.waitForResponse((answer) => isExportRequest(format)(answer.request()), {
      timeout: EXPORT_TIMEOUT,
    }),
    dialog.getByRole('button', { name: action }).click(),
  ])
  await expect(dialog.locator('[data-slot="export-status"]')).toContainText('File downloaded')
  await expect(dialog.locator('[data-slot="export-status"]')).toContainText(
    download.suggestedFilename(),
  )
  const contentType = (response.headers()['content-type'] ?? '').split(';')[0]!.trim()
  return { download, request, contentType, file: await saved(download) }
}

/** The cultures PDF hint (ExportDialog; S3b.13 U6d): it names the antibiogram and no page count (D118). */
const CULTURES_PDF_HINT =
  'The dashboard’s key figures and two charts for this period and facility, with the tables behind them and the antibiogram, without the rows.'

/** The reference list (`GET /config/antibiotics`), every entry, in its fixed order. */
async function antibiotics(page: Page): Promise<{ code: string; name: string }[]> {
  const response = await page.request.get('/api/v1/config/antibiotics', {
    headers: await bearer(page),
  })
  expect(response.status()).toBe(200)
  const body = (await response.json()) as { antibiotics: { code: string; name: string }[] }
  expect(body.antibiotics.length).toBeGreaterThan(0)
  return body.antibiotics
}

/**
 * The PDF key's names as the backend draws them (CultureSummaryContent.key), from the API's
 * answer for the same range and facility: each antibiotic of any panel once, in the reference
 * list's order (a code the list lacks after them, in panel order); none when no panel has an
 * organism, as then the page has no table and no key.
 */
function keyNames(answer: Antibiogram, reference: { code: string; name: string }[]): string[] {
  if (answer.panels.every((panel) => panel.organisms.length === 0)) return []
  const inTables = new Map<string, string>()
  for (const panel of answer.panels) {
    for (const antibiotic of panel.antibiotics) {
      if (!inTables.has(antibiotic.code)) inTables.set(antibiotic.code, antibiotic.name)
    }
  }
  const listed = reference.filter((entry) => inTables.has(entry.code)).map((entry) => entry.code)
  const rest = [...inTables.keys()].filter((code) => !listed.includes(code))
  return [...listed, ...rest].map((code) => inTables.get(code)!)
}

/**
 * The PDF summary of the dashboard's range and facility (plan S3.10): the
 * request, the name, the media type, the size and the Title with the facility
 * (its code, or "all facilities") and the period; no identifier and no word
 * joiner in the name or the Title. Its pages (plan S3b.13, D118): at least
 * three, the count computed from the layout, so no fixed number is expected;
 * the page texts read back hold the footers, the antibiogram headings, the
 * key's names and D51 as `microPdfProblems` checks them, and no identifier.
 */
async function exportPdfAndCheck(page: Page, facility: string | null) {
  const scope = facility ?? 'all-facilities'
  // The dialog says what the file holds, without a page count.
  await expect(
    exportDialog(page).getByRole('radio', { name: FORMATS.pdf.label }),
  ).toHaveAccessibleDescription(CULTURES_PDF_HINT)
  const pdf = await exportAs(page, 'pdf')
  const name = pdf.download.suggestedFilename()
  expect(name).toBe(`micro-${scope}-${FIRST_DAY}-${GUYANA_TODAY}.pdf`)
  const url = new URL(pdf.request.url())
  expect(Object.fromEntries(url.searchParams)).toEqual(
    facility == null
      ? { department: 'micro', range: '90d' }
      : { department: 'micro', range: '90d', facility },
  )
  expect(url.href).not.toMatch(/token|bearer|jwt|eyJ/i)
  expect((await pdf.request.allHeaders()).authorization).toMatch(/^Bearer \S+$/)
  expect(pdf.contentType).toBe('application/pdf')
  expect(pdf.file.length).toBeGreaterThanOrEqual(PDF_MIN_BYTES)
  expect(pdf.file.length).toBeLessThanOrEqual(PDF_MAX_BYTES)
  const described = describePdf(pdf.file)
  expect(described).toEqual({
    headerAndTrailer: true,
    pages: expect.any(Number),
    title: `Microbiology summary, ${facility ?? 'all facilities'}, ${summaryDate(FIRST_DAY)} to ${summaryDate(GUYANA_TODAY)}`,
  })
  // At least three pages, as many as the layout needs (D118); never a fixed count.
  expect(described.pages).toBeGreaterThanOrEqual(FIRST_ANTIBIOGRAM_PAGE)
  expectClean('the PDF summary’s name and title', [name, described.title ?? ''])

  // The pages' text: one page per page tree entry, footers, headings, the key and D51.
  const pages = pdfPageTexts(pdf.file)
  expect(pages).toHaveLength(described.pages!)
  const headers = await bearer(page)
  const answer = await apiAntibiogram(page, headers, {
    range: '90d',
    ...(facility == null ? {} : { facility }),
  })
  expect(answer.range).toEqual(
    expect.objectContaining({ firstDay: FIRST_DAY, lastDay: GUYANA_TODAY }),
  )
  expect(answer.facility).toBe(facility)
  const reference = await antibiotics(page)
  expect(
    microPdfProblems(pages, {
      names: reference.map((entry) => entry.name),
      key: keyNames(answer, reference),
    }),
  ).toEqual([])
  // No patient code, accession number or other identifier, and no word joiner, on any page:
  // in each string, in each line as displayed (strings that touch read as one) and in drawing
  // order (microPdfProblems applies the same scan; this names the texts if it fails).
  expectClean(
    'the PDF summary’s pages',
    pages.flatMap((runs) => pdfScanTexts(runs)),
  )
}

const asText = (value: CellValue) => (value === null || value === undefined ? '' : String(value))

/** No identifier and no word joiner in any text (cells, the file name). */
function expectClean(where: string, texts: string[]) {
  expect(texts.length).toBeGreaterThan(0)
  expect(findIdentifiers(texts), `${where} holds identifiers`).toEqual([])
  expect(findInvisible(texts), `${where} holds a word joiner`).toEqual([])
}

/**
 * D51 on a workbook: each pinned phenotype meaning appears exactly once, in
 * the Columns sheet's meaning column; leaving those six cells out, no cell
 * names an antibiotic as a choice, ranks antibiotics or gives treatment advice.
 */
function expectFiguresOnly(workbook: Map<string, { rows: CellValue[][] }>) {
  const cells: { sheet: string; column: number; text: string }[] = []
  for (const [sheet, { rows }] of workbook) {
    for (const row of rows) {
      row.forEach((value, index) => cells.push({ sheet, column: index, text: asText(value) }))
    }
  }
  for (const meaning of PHENOTYPE_MEANINGS) {
    const where = cells.filter((cell) => cell.text.includes(meaning))
    expect(where, meaning).toEqual([{ sheet: 'Columns', column: 2, text: meaning }])
  }
  const others = cells.filter((cell) => !PHENOTYPE_MEANINGS.includes(cell.text))
  expect(others.filter((cell) => D51_BANNED.test(cell.text))).toEqual([])
  expect(others.filter((cell) => TREATMENT_WORDS.test(cell.text))).toEqual([])
}

/** Exports the dashboard's range (and facility) as Excel and CSV, and checks both files. */
async function exportAndCheck(page: Page, facility: string | null) {
  const scope = facility ?? 'all-facilities'
  const expectedQuery =
    facility == null
      ? { department: 'micro', range: '90d' }
      : { department: 'micro', range: '90d', facility }
  const api = await dashboard(page, facility)

  // Excel.
  const excel = await exportAs(page, 'xlsx')
  const excelName = excel.download.suggestedFilename()
  expect(excelName).toBe(`micro-${scope}-${FIRST_DAY}-${GUYANA_TODAY}.xlsx`)
  const excelUrl = new URL(excel.request.url())
  expect(Object.fromEntries(excelUrl.searchParams)).toEqual(expectedQuery)
  expect(excelUrl.href).not.toMatch(/token|bearer|jwt|eyJ/i)
  expect((await excel.request.allHeaders()).authorization).toMatch(/^Bearer \S+$/)

  const workbook = readWorkbook(excel.file)
  expect([...workbook.keys()]).toEqual(['Summary', 'Data', 'Columns'])
  const summarySheet = workbook.get('Summary')!.rows
  expect(summarySheet[0]?.[0]).toBe('Microbiology cultures export')
  expect(summarySheet[1]?.[0]).toBe('Synthetic data, not for clinical use.')
  const summary = new Map(
    summarySheet
      .filter((row) => typeof row[0] === 'string')
      .map((row) => [row[0] as string, row[1] ?? null]),
  )
  const data = workbook.get('Data')!.rows
  expect(data[0]).toEqual(COLUMNS)
  const rows = data.slice(1).map((row) => COLUMNS.map((_, index) => row[index] ?? null))
  expect(rows.length).toBeGreaterThan(0)

  // What was exported.
  expect(summary.get('Department')).toBe('Microbiology')
  expect(summary.get('Department code')).toBe('micro')
  expect(summary.get('Facility')).toBe(facility == null ? 'All facilities' : FACILITY_TEXT)
  expect(excelDay(summary.get('First day (Guyana)') as number)).toBe(FIRST_DAY)
  expect(excelDay(summary.get('Last day (Guyana)') as number)).toBe(GUYANA_TODAY)
  expect(summary.get('Days')).toBe(90)

  // Rows = "Cultures received" = the dashboard's amr.cultures, every culture counted once.
  expect(summary.get('Rows')).toBe(rows.length)
  expect(summary.get('Cultures received')).toBe(rows.length)
  expect(api.cultures.count).toBe(rows.length)
  const rejected =
    api.cultures.categories?.find((category) => category.category === 'REJECTED')?.count ?? 0
  expect(summary.get('Cultures rejected (not cultured)')).toBe(rejected)
  expect(summary.get('Cultures performed')).toBe(rows.length - rejected)
  expect(rows.map((row) => row[0])).toEqual(rows.map((_, index) => index + 1))

  // Every row synthetic, received (a date cell, Guyana time) within the range, and from the facility.
  const badRows = rows.filter((row) => {
    const received = row[column('Received')]
    if (row[column('Synthetic')] !== true || typeof received !== 'number') return true
    const day = excelDay(Math.floor(received))
    return day < FIRST_DAY || day > GUYANA_TODAY
  })
  expect(badRows).toEqual([])
  if (facility != null) {
    expect(rows.filter((row) => row[column('Facility code')] !== facility)).toEqual([])
  }

  // The rates as the dashboard gives them: culture positivity over every specimen (S3b.15), then the
  // blood-culture rates.
  for (const [label, numeratorLabel, noun, rate] of [
    ['Cultures positive', 'number positive', 'cultures', api.allPositive],
    ['Blood cultures positive', 'number positive', 'blood cultures', api.positive],
    [
      'Blood cultures possibly contaminated',
      'number possibly contaminated',
      'blood cultures',
      api.contaminated,
    ],
  ] as const) {
    expect(summary.get(`${label}, ${numeratorLabel}`), label).toBe(rate.numerator)
    expect(summary.get(`${label}, ${noun} performed`), label).toBe(rate.denominator)
    if (rate.denominator === 0) {
      expect(summary.get(label), label).toBe('No cultures')
    } else {
      expect(summary.get(label) as number, label).toBeCloseTo(rate.rate!, 9)
      expect(summary.get(`${label}, 95% interval, lower`) as number).toBeCloseTo(rate.lower!, 9)
      expect(summary.get(`${label}, 95% interval, upper`) as number).toBeCloseTo(rate.upper!, 9)
    }
  }

  // Priority resistance: the dashboard's counts, shares and states.
  for (const [code, label] of Object.entries(PHENOTYPE_LABELS)) {
    const share = api.phenotypes.find((entry) => entry.phenotype === code)
    expect(share, code).toBeDefined()
    expect(summary.get(`${label}, resistant`), label).toBe(share!.resistant)
    expect(summary.get(`${label}, screened`), label).toBe(share!.screened)
    expect(summary.get(`${label}, not screened`), label).toBe(share!.notScreened)
    if (share!.screened === 0 && share!.notScreened === 0) {
      expect(summary.get(label), label).toBe('No isolates')
    } else if (share!.tooFewIsolates) {
      expect(summary.get(label), label).toBe('Too few isolates')
    } else {
      expect(summary.get(label) as number, label).toBeCloseTo(share!.share!, 9)
      expect(summary.get(`${label}, 95% interval, lower`) as number).toBeCloseTo(share!.lower!, 9)
      expect(summary.get(`${label}, 95% interval, upper`) as number).toBeCloseTo(share!.upper!, 9)
    }
  }

  // The rows list every culture; the figures count each patient's first isolate of an organism once.
  const creInRows = rows
    .flatMap((row) => PHENOTYPE_COLUMNS.map((index) => asText(row[index])))
    .filter((cell) => cell.split(';').includes('CRE')).length
  const cre = api.phenotypes.find((entry) => entry.phenotype === 'CRE')!
  expect(creInRows).toBeGreaterThanOrEqual(cre.resistant)

  // The Columns sheet lists the columns in order.
  const columnsSheet = workbook.get('Columns')!.rows
  expect(columnsSheet.slice(1, 1 + COLUMNS.length).map((row) => row[0])).toEqual(COLUMNS)

  const workbookTexts = [...workbook.values()].flatMap((sheet) => sheet.rows.flat().map(asText))
  expectClean('the Excel export', [...workbookTexts, excelName])
  expectFiguresOnly(workbook)

  // CSV of the same range and facility: the same rows.
  const csv = await exportAs(page, 'csv')
  const csvName = csv.download.suggestedFilename()
  expect(csvName).toBe(`micro-${scope}-${FIRST_DAY}-${GUYANA_TODAY}.csv`)
  expect(Object.fromEntries(new URL(csv.request.url()).searchParams)).toEqual(expectedQuery)
  const records = readCsv(csv.file)
  expect(records[0]).toEqual(COLUMNS)
  const csvRows = records.slice(1)
  expect(csvRows).toHaveLength(rows.length)
  const mismatches: string[] = []
  csvRows.forEach((record, index) => {
    const row = rows[index]!
    if (record.length !== COLUMNS.length) {
      mismatches.push(`record ${index + 1}: ${record.length} fields`)
      return
    }
    COLUMNS.forEach((name, at) => {
      const cell = record[at]!
      const value = row[at] ?? null
      if (TIME_COLUMNS.includes(at)) {
        // ISO 8601 with the Guyana offset, on the Excel cell's Guyana day.
        const ok =
          /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}-04:00$/.test(cell) &&
          typeof value === 'number' &&
          cell.slice(0, 10) === excelDay(Math.floor(value))
        if (!ok) mismatches.push(`record ${index + 1}, ${name}: ${cell} vs ${asText(value)}`)
      } else if (BOOLEAN_COLUMNS.includes(at)) {
        if (cell !== asText(value)) mismatches.push(`record ${index + 1}, ${name}`)
      } else if (cell !== asText(value)) {
        mismatches.push(`record ${index + 1}, ${name}: ${cell} vs ${asText(value)}`)
      }
    })
  })
  expect(mismatches).toEqual([])
  const csvText = csv.file.toString('utf8')
  expectClean('the CSV export', [csvText, csvName])
  expect(D51_BANNED.test(csvText)).toBe(false)
  expect(TREATMENT_WORDS.test(csvText)).toBe(false)

  // The PDF summary of the same range and facility (S3.10).
  await exportPdfAndCheck(page, facility)
}

test.describe('Microbiology culture export (S3b.12, seeded, read-only)', () => {
  test.beforeEach(async ({ page }) => {
    test.setTimeout(240_000)
    await signIn(page, 'micro.head')
    const codes = (await facilities(page)).map((facility) => facility.code)
    test.skip(
      !MADE_UP.every((code) => codes.includes(code)),
      'Needs the seeded Microbiology data (S3b.8): the made-up facilities DEMO-A, DEMO-B and DEMO-C are not listed.',
    )
  })

  test('micro.head: DEMO-B and then all facilities, Excel and CSV held against the dashboard, and the PDF summary', async ({
    page,
  }) => {
    const consoleProblems = watchConsole(page)
    const listed = (await facilities(page)).find((entry) => entry.code === FACILITY)!
    expect(`${listed.code} – ${listed.name}`).toBe(FACILITY_TEXT)

    await openDashboard(page, FACILITY)
    // Export first in the header, a secondary action; the header keeps one primary action.
    await expect(exportButton(page)).toHaveAttribute('data-variant', 'secondary')
    await expect(page.locator('[data-slot="page-header"]').locator('a, button').first()).toHaveText(
      'Export',
    )
    await expect(
      page.locator('[data-slot="page-header"]').locator('.bg-primary, [data-variant="primary"]'),
    ).toHaveCount(1)
    // The page at rest (an open dialog has the overlay shadow, which overlays may have).
    await page.evaluate(() => document.fonts.ready)
    expect(await findBannedRenderedStyles(page)).toEqual([])

    await exportButton(page).click()
    const dialog = exportDialog(page)
    await expect(dialog).toBeVisible()
    await expect(dialog.locator('dd').first()).toHaveText('Microbiology')
    await expect(dialog.locator('[data-slot="export-facility"]')).toHaveText(FACILITY_TEXT)
    await expect(dialog.locator('[data-slot="export-period"]')).toHaveText(
      /\(90 days, Guyana time\)$/,
    )
    await expect(dialog.getByRole('radio', { name: 'Excel (.xlsx)' })).toBeChecked()
    expect(findInvisible([(await dialog.textContent()) ?? ''])).toEqual([])
    await shoot(page, 'export-dialog-micro-head-demo-b')

    await exportAndCheck(page, FACILITY)
    await page.keyboard.press('Escape')
    await expect(dialog).toBeHidden()
    await expect(exportButton(page)).toBeFocused()

    // All facilities: no facility in the request, the national file name.
    await openDashboard(page, null)
    await exportButton(page).click()
    await expect(dialog.locator('[data-slot="export-facility"]')).toHaveText('All facilities')
    await shoot(page, 'export-dialog-micro-head-all-facilities')
    await exportAndCheck(page, null)
    await page.keyboard.press('Escape')
    expect(consoleProblems).toEqual([])
  })

  test('a facility not on the list: the dialog says so and sends nothing', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    let exportCalls = 0
    page.on('request', (request) => {
      if (new URL(request.url()).pathname.startsWith('/api/v1/exports/')) exportCalls++
    })
    await page.goto('/d/micro?range=90d&facility=NOPE')
    await expect(page.getByRole('heading', { level: 2, name: 'Facility not found' })).toBeVisible({
      timeout: FIGURES_TIMEOUT,
    })
    await exportButton(page).click()
    const dialog = exportDialog(page)
    await expect(dialog.locator('[data-slot="export-facility"]')).toHaveText('NOPE – not found')
    await expect(dialog.locator('[data-slot="export-status"]')).toContainText(
      'The facility in the address is not on the list. Choose a facility, or all facilities, before exporting.',
    )
    const excel = dialog.getByRole('button', { name: 'Export to Excel' })
    await expect(excel).toHaveAttribute('aria-disabled', 'true')
    await shoot(page, 'export-dialog-micro-head-facility-not-found')
    // Playwright treats aria-disabled as disabled; force the click to prove it does nothing.
    await excel.click({ force: true })
    await excel.press('Enter')
    expect(exportCalls).toBe(0)
    // The page's own 404 for NOPE is expected in the console; nothing else.
    expect(
      consoleProblems.filter(
        (problem) =>
          !/status of 404/.test(problem) || !/\/api\/v1\/(departments|metrics)\//.test(problem),
      ),
    ).toEqual([])
  })
})

test.describe('who sees the Microbiology export (S3b.12)', () => {
  test('the Director sees Export and downloads the PDF summary; micro.entry has no Export', async ({
    page,
  }) => {
    test.setTimeout(180_000)
    const consoleProblems = watchConsole(page)
    await signIn(page, 'director')
    await openDashboard(page, null)
    await expect(exportButton(page)).toBeVisible()
    await exportButton(page).click()
    await expect(exportDialog(page)).toBeVisible()
    await expect(exportDialog(page).locator('[data-slot="export-facility"]')).toHaveText(
      'All facilities',
    )
    // The national PDF summary (S3.10): read-only, one audit row.
    await exportPdfAndCheck(page, null)
    await page.keyboard.press('Escape')

    await page.getByRole('button', { name: 'Sign out' }).click()
    await signIn(page, 'micro.entry')
    await openDashboard(page, null)
    await expect(exportButton(page)).toHaveCount(0)
    await page.evaluate(() => document.fonts.ready)
    expect(await findBannedRenderedStyles(page)).toEqual([])
    await shoot(page, 'dashboard-micro-entry-no-export')
    expect(consoleProblems).toEqual([])
  })
})
