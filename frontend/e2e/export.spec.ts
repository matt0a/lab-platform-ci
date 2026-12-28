import { readFile } from 'node:fs/promises'
import path from 'node:path'

import { type Download, type Page, type Request } from '@playwright/test'
import { expect, test } from './support/test.ts'

import { findBannedRenderedStyles } from './support/bannedStyles.ts'
import { findIdentifiers, findInvisible } from './support/identifiers.ts'
import { describePdf, PDF_MAX_BYTES, PDF_MIN_BYTES, summaryDate } from './support/pdf.ts'
import { excelDay, readCsv, readWorkbook, type CellValue } from './support/spreadsheets.ts'

/*
 * Export from the dashboard (plan S3.2): haemchem.head downloads the 90-day
 * Haem/Chem export as Excel and as CSV through the page, both are parsed,
 * their header is the documented column list, neither holds an identifier
 * (patient code, accession number, login or UUID), the Excel row count equals
 * its summary, and the CSV has as many records as the Excel export of the
 * same range. The PDF summary of the same period (plan S3.10): its name,
 * media type, header and trailer, size, two pages and Title with the dialog's
 * dates (its page text is compressed and is checked in the backend tests). A
 * 422 for Excel or CSV does not block the PDF. Data entry sees no Export.
 * Needs the seeded backend (see e2e/README.md), seeded up to today in Guyana
 * like dashboard.spec.ts: the presets end on the server's today. Read-only
 * (each export writes one audit row, nothing else).
 */
const PASSWORD = process.env.E2E_PASSWORD ?? ''
if (process.env.CI && !PASSWORD) {
  throw new Error('E2E_PASSWORD must be set for the export journeys in CI.')
}
test.skip(!PASSWORD, 'Set E2E_PASSWORD and start the seeded backend to run the export journeys.')

/** Today in Guyana, `yyyy-MM-dd`. */
const GUYANA_TODAY = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Guyana' }).format(
  new Date(),
)
const SEED_ANCHOR = process.env.E2E_SEED_ANCHOR
if (SEED_ANCHOR && SEED_ANCHOR !== GUYANA_TODAY) {
  throw new Error(
    `export.spec.ts needs a backend seeded up to today (${GUYANA_TODAY}); E2E_SEED_ANCHOR is ${SEED_ANCHOR}.`,
  )
}

const SCREENSHOTS = path.resolve(import.meta.dirname, '../../.verification/stage3-s3.2')
const shots = process.env.E2E_SCREENSHOTS === '1'

/** Statistics may still be prepared just after a start (503); the page asks again by itself. */
const FIGURES_TIMEOUT = 30_000
/** A 90-day export is made while the request waits (S3.1: under 5 s for 180 days locally). */
const EXPORT_TIMEOUT = 60_000

function addDays(day: string, days: number): string {
  const [y, m, d] = day.split('-').map(Number)
  return new Date(Date.UTC(y!, m! - 1, d!) + days * 86_400_000).toISOString().slice(0, 10)
}

const FIRST_DAY = addDays(GUYANA_TODAY, -89)

/** The Data sheet's and the CSV's columns, in order (S3.1, ExportColumn). */
const COLUMNS = [
  'Row',
  'Test code',
  'Test',
  'Value',
  'Unit',
  'Interpretation',
  'Flags',
  'Priority',
  'Collected',
  'Received',
  'Released',
  'Turnaround (hours)',
  'Region',
  'Sex',
  'Age band',
  'Synthetic',
]
const RECEIVED = COLUMNS.indexOf('Received')
const SYNTHETIC = COLUMNS.indexOf('Synthetic')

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
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
}

async function expectNoBannedStyles(page: Page) {
  await page.evaluate(() => document.fonts.ready)
  expect(await findBannedRenderedStyles(page)).toEqual([])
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
const exportDialog = (page: Page) => page.getByRole('dialog', { name: 'Export results' })

type Format = 'csv' | 'xlsx' | 'pdf'

/** Each format's radio and action in the dialog (S3.2; the PDF summary, S3.10). */
const FORMATS: Record<Format, { label: string; action: string }> = {
  xlsx: { label: 'Excel (.xlsx)', action: 'Export to Excel' },
  csv: { label: 'CSV (.csv)', action: 'Export to CSV' },
  pdf: { label: 'PDF summary (.pdf)', action: 'Export PDF summary' },
}

function isExportRequest(format: Format) {
  return (request: Request) => new URL(request.url()).pathname === `/api/v1/exports/${format}`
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

async function saved(download: Download): Promise<Buffer> {
  const failure = await download.failure()
  expect(failure).toBeNull()
  return readFile(await download.path())
}

/** The request carried the bearer token in its header, never in the address (D37). */
async function expectTokenInHeaderOnly(request: Request) {
  const url = new URL(request.url())
  expect(Object.fromEntries(url.searchParams)).toEqual({ department: 'haem-chem', range: '90d' })
  expect(url.href).not.toMatch(/token|bearer|jwt|eyJ/i)
  expect((await request.allHeaders()).authorization).toMatch(/^Bearer \S+$/)
}

/**
 * Every cell (or the whole file) scanned for patient codes, accession numbers,
 * logins and UUIDs (`support/identifiers.ts`, proven by export-scan.spec.ts);
 * one assertion listing what was found.
 */
function expectNoIdentifiers(where: string, texts: string[], accessions: string[]) {
  expect(texts.length).toBeGreaterThan(0)
  expect(findIdentifiers(texts, accessions), `${where} holds identifiers`).toEqual([])
}

const asText = (value: CellValue) => (value === null ? '' : String(value))

test.describe('export from the dashboard (S3.2)', () => {
  test('haemchem.head: Excel and CSV for 90 days, parsed, de-identified and consistent, and the PDF summary', async ({
    page,
  }) => {
    test.setTimeout(180_000)
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.head')
    await expect(page).toHaveURL('/d/haem-chem')
    await page.getByRole('button', { name: '90 days' }).click()
    await expect(page).toHaveURL(/range=90d/)
    await expect(updated(page)).toHaveText(/^Figures for /, { timeout: FIGURES_TIMEOUT })
    const period = /^Figures for (.+?)(?:, today so far)?\./.exec(
      (await updated(page).textContent()) ?? '',
    )?.[1]
    expect(period).toBeTruthy()

    // Accession numbers the page shows: none of them may be in a file.
    const latest = page.getByRole('region', { name: 'Latest results' })
    await expect(latest.getByRole('table')).toBeVisible()
    const accessions = (await latest.getByRole('table').getByRole('link').allTextContents()).map(
      (text) => text.trim(),
    )
    expect(accessions.length).toBeGreaterThan(0)
    for (const accession of accessions) expect(accession).toMatch(/^NPHRL-\d{6}-\d{4}$/)

    // Export is a secondary action; the header keeps one primary action.
    const exportButton = page.getByRole('button', { name: 'Export', exact: true })
    await expect(exportButton).toHaveAttribute('data-variant', 'secondary')
    await expect(
      page.locator('[data-slot="page-header"]').locator('.bg-primary, [data-variant="primary"]'),
    ).toHaveCount(1)
    // The page at rest (an open dialog has the overlay shadow, which overlays may have).
    await expectNoBannedStyles(page)

    await exportButton.click()
    const dialog = exportDialog(page)
    await expect(dialog).toBeVisible()
    // The dashboard's range in dates, with no preview count.
    await expect(dialog.locator('[data-slot="export-period"]')).toHaveText(
      `${period} (90 days, Guyana time)`,
    )
    await expect(dialog.getByRole('radio', { name: 'Excel (.xlsx)' })).toBeChecked()
    await shoot(page, 'export-dialog-haemchem-head-90d')

    // Excel.
    const excel = await exportAs(page, 'xlsx')
    expect(excel.download.suggestedFilename()).toBe(`haem-chem-${FIRST_DAY}-${GUYANA_TODAY}.xlsx`)
    await expectTokenInHeaderOnly(excel.request)
    await shoot(page, 'export-dialog-haemchem-head-downloaded')

    const workbook = readWorkbook(excel.file)
    expect([...workbook.keys()]).toEqual(['Summary', 'Data', 'Columns'])
    const summary = new Map(
      workbook
        .get('Summary')!
        .rows.filter((row) => typeof row[0] === 'string')
        .map((row) => [row[0] as string, row[1] ?? null]),
    )
    const data = workbook.get('Data')!.rows
    expect(data[0]).toEqual(COLUMNS)
    const dataRows = data.slice(1)
    expect(dataRows.length).toBeGreaterThan(0)
    // The summary's row count is the Data sheet's, and every result is counted once.
    expect(summary.get('Rows')).toBe(dataRows.length)
    expect(summary.get('Tests completed')).toBe(dataRows.length)
    expect(summary.get('Department code')).toBe('haem-chem')
    expect(excelDay(summary.get('First day (Guyana)') as number)).toBe(FIRST_DAY)
    expect(excelDay(summary.get('Last day (Guyana)') as number)).toBe(GUYANA_TODAY)
    expect(summary.get('Days')).toBe(90)
    expect(dataRows.map((row) => row[0])).toEqual(dataRows.map((_, index) => index + 1))
    // Every row synthetic, received (a date cell) within the range; one assertion for all rows.
    const badRows = dataRows.filter((row) => {
      const received = row[RECEIVED]
      if (row[SYNTHETIC] !== true || typeof received !== 'number') return true
      const day = excelDay(Math.floor(received))
      return day < FIRST_DAY || day > GUYANA_TODAY
    })
    expect(badRows).toEqual([])
    expect(
      workbook
        .get('Columns')!
        .rows.slice(1)
        .map((row) => row[0]),
    ).toEqual(COLUMNS)
    expectNoIdentifiers(
      'the Excel export',
      [...workbook.values()].flatMap((sheet) => sheet.rows.flat().map(asText)),
      accessions,
    )

    // CSV of the same range.
    const csv = await exportAs(page, 'csv')
    expect(csv.download.suggestedFilename()).toBe(`haem-chem-${FIRST_DAY}-${GUYANA_TODAY}.csv`)
    await expectTokenInHeaderOnly(csv.request)
    const records = readCsv(csv.file)
    expect(records[0]).toEqual(COLUMNS)
    const csvRows = records.slice(1)
    expect(csvRows).toHaveLength(dataRows.length)
    // Every record complete and synthetic, received as ISO 8601 with the Guyana offset, within the range.
    const badRecords = csvRows.filter((record) => {
      const received = record[RECEIVED] ?? ''
      const day = received.slice(0, 10)
      return (
        record.length !== COLUMNS.length ||
        record[SYNTHETIC] !== 'true' ||
        !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}-04:00$/.test(received) ||
        day < FIRST_DAY ||
        day > GUYANA_TODAY
      )
    })
    expect(badRecords).toEqual([])
    expectNoIdentifiers('the CSV export', [csv.file.toString('utf8')], accessions)

    // The PDF summary of the same period (S3.10): two pages, its Title with the dialog's dates.
    const pdf = await exportAs(page, 'pdf')
    const pdfName = pdf.download.suggestedFilename()
    expect(pdfName).toBe(`haem-chem-${FIRST_DAY}-${GUYANA_TODAY}.pdf`)
    await expectTokenInHeaderOnly(pdf.request)
    expect(pdf.contentType).toBe('application/pdf')
    expect(pdf.file.length).toBeGreaterThanOrEqual(PDF_MIN_BYTES)
    expect(pdf.file.length).toBeLessThanOrEqual(PDF_MAX_BYTES)
    const first = summaryDate(FIRST_DAY)
    const last = summaryDate(GUYANA_TODAY)
    expect(describePdf(pdf.file)).toEqual({
      headerAndTrailer: true,
      pages: 2,
      title: `Haematology/Chemistry summary, ${first} to ${last}`,
    })
    // The dialog named the same two days ("24 Aug – 21 Nov 2026", or with both years; the page
    // writes its dates with no-break spaces, read here as plain spaces).
    const dialogPeriod = (
      (await dialog.locator('[data-slot="export-period"]').textContent()) ?? ''
    ).replace(/\s/g, ' ')
    expect(dialogPeriod.startsWith(first.split(' ').slice(0, 2).join(' '))).toBe(true)
    expect(dialogPeriod).toContain(`${last} (90 days, Guyana time)`)
    const pdfTexts = [pdfName, describePdf(pdf.file).title ?? '']
    expectNoIdentifiers('the PDF summary’s name and title', pdfTexts, accessions)
    expect(findInvisible(pdfTexts)).toEqual([])
    await shoot(page, 'export-dialog-haemchem-head-pdf-downloaded')

    // Closing returns focus to Export.
    await page.keyboard.press('Escape')
    await expect(dialog).toBeHidden()
    await expect(exportButton).toBeFocused()
    expect(consoleProblems).toEqual([])
  })

  test('serology.head: this quarter as CSV, asked for by its name, the tests in use only (S2.15)', async ({
    page,
  }) => {
    test.setTimeout(180_000)
    const consoleProblems = watchConsole(page)
    await signIn(page, 'serology.head')
    await expect(page).toHaveURL('/d/serology')
    await page.getByRole('button', { name: 'This quarter' }).click()
    await expect(page).toHaveURL('/d/serology?range=quarter')
    await expect(updated(page)).toHaveText(/^Figures for /, { timeout: FIGURES_TIMEOUT })
    const month = Number(GUYANA_TODAY.slice(5, 7))
    const quarterStart = `${GUYANA_TODAY.slice(0, 4)}-${String(Math.floor((month - 1) / 3) * 3 + 1).padStart(2, '0')}-01`
    const days = Math.round((Date.parse(GUYANA_TODAY) - Date.parse(quarterStart)) / 86_400_000) + 1

    await page.getByRole('button', { name: 'Export', exact: true }).click()
    const dialog = exportDialog(page)
    await expect(dialog.locator('[data-slot="export-period"]')).toHaveText(
      new RegExp(`\\(${days} days, Guyana time\\)$`),
    )
    const csv = await exportAs(page, 'csv')
    expect(Object.fromEntries(new URL(csv.request.url()).searchParams)).toEqual({
      department: 'serology',
      range: 'quarter',
    })
    expect(csv.download.suggestedFilename()).toBe(`serology-${quarterStart}-${GUYANA_TODAY}.csv`)
    const records = readCsv(csv.file)
    expect(records[0]).toEqual(COLUMNS)
    const rows = records.slice(1)
    expect(rows.length).toBeGreaterThan(0)
    // The seed has only the tests in use (D60, D61, D117), received within the quarter. The HIV
    // Ag/Ab ELISA is optional here: it runs on working days only, so a quarter that opens on a
    // weekend has none yet, and even after a working day its 1 to 3 results may all be entered
    // after the cutoff (a result is kept only once entered) and so be absent. No rule based on
    // the date can require it (plan S3.14, review round 2); the 90-day export below proves that
    // ELISA results are exported, and the seed's cutoff test pins which ones are kept.
    const testCodes = new Set(rows.map((record) => record[COLUMNS.indexOf('Test code')]))
    expect([...testCodes]).toEqual(
      expect.arrayContaining(['dengue_igm', 'hiv_rapid', 'syphilis_rpr']),
    )
    expect(
      [...testCodes].filter(
        (code) => !['dengue_igm', 'hiv_elisa', 'hiv_rapid', 'syphilis_rpr'].includes(code ?? ''),
      ),
    ).toEqual([])
    const outside = rows.filter((record) => {
      const day = (record[RECEIVED] ?? '').slice(0, 10)
      return day < quarterStart || day > GUYANA_TODAY
    })
    expect(outside).toEqual([])
    const interpretations = new Set(rows.map((record) => record[COLUMNS.indexOf('Interpretation')]))
    for (const code of interpretations) {
      expect(code).toMatch(/^(POSITIVE|NEGATIVE|REACTIVE|NON_REACTIVE)$/)
    }
    expectNoIdentifiers('the Serology CSV export', [csv.file.toString('utf8')], [])
    expect(consoleProblems).toEqual([])
  })

  test('serology.head: 90 days as CSV holds HIV Ag/Ab ELISA results, de-identified (S3.14)', async ({
    page,
  }) => {
    test.setTimeout(180_000)
    const consoleProblems = watchConsole(page)
    await signIn(page, 'serology.head')
    await expect(page).toHaveURL('/d/serology')
    await page.getByRole('button', { name: '90 days' }).click()
    await expect(page).toHaveURL(/range=90d/)
    await expect(updated(page)).toHaveText(/^Figures for /, { timeout: FIGURES_TIMEOUT })

    // Accession numbers the page shows: none of them may be in the file.
    const latest = page.getByRole('region', { name: 'Latest results' })
    await expect(latest.getByRole('table')).toBeVisible()
    const accessions = (await latest.getByRole('table').getByRole('link').allTextContents()).map(
      (text) => text.trim(),
    )
    expect(accessions.length).toBeGreaterThan(0)
    for (const accession of accessions) expect(accession).toMatch(/^NPHRL-\d{6}-\d{4}$/)

    await page.getByRole('button', { name: 'Export', exact: true }).click()
    const dialog = exportDialog(page)
    await expect(dialog.locator('[data-slot="export-period"]')).toHaveText(
      /\(90 days, Guyana time\)$/,
    )
    const csv = await exportAs(page, 'csv')
    expect(Object.fromEntries(new URL(csv.request.url()).searchParams)).toEqual({
      department: 'serology',
      range: '90d',
    })
    expect(new URL(csv.request.url()).href).not.toMatch(/token|bearer|jwt|eyJ/i)
    expect(csv.download.suggestedFilename()).toBe(`serology-${FIRST_DAY}-${GUYANA_TODAY}.csv`)
    const records = readCsv(csv.file)
    expect(records[0]).toEqual(COLUMNS)
    const rows = records.slice(1)
    expect(rows.length).toBeGreaterThan(0)

    // 90 days always hold working days, and every working day has 1 to 3 ELISA results (D117).
    const testCode = COLUMNS.indexOf('Test code')
    const testCodes = new Set(rows.map((record) => record[testCode]))
    expect([...testCodes].sort()).toEqual(['dengue_igm', 'hiv_elisa', 'hiv_rapid', 'syphilis_rpr'])
    const elisa = rows.filter((record) => record[testCode] === 'hiv_elisa')
    expect(elisa.length).toBeGreaterThan(0)
    // At most 3 a day over the 90 days (none at weekends, so fewer in practice).
    expect(elisa.length).toBeLessThanOrEqual(3 * 90)
    // Each ELISA row: its name, positive or negative, and the OD on the side of the cut-off its
    // result says (negatives 0.030 to 0.180, positives 0.600 to 3.900; never equivocal).
    const value = COLUMNS.indexOf('Value')
    const interpretation = COLUMNS.indexOf('Interpretation')
    const badElisa = elisa.filter((record) => {
      const od = Number(record[value])
      const result = record[interpretation]
      return (
        record[COLUMNS.indexOf('Test')] !== 'HIV Ag/Ab ELISA' ||
        !/^\d\.\d+$/.test(record[value] ?? '') ||
        !(
          (result === 'NEGATIVE' && od >= 0.03 && od <= 0.18) ||
          (result === 'POSITIVE' && od >= 0.6 && od <= 3.9)
        )
      )
    })
    expect(badElisa).toEqual([])

    // Every record complete and synthetic, received as ISO 8601 with the Guyana offset, within the range.
    const badRecords = rows.filter((record) => {
      const received = record[RECEIVED] ?? ''
      const day = received.slice(0, 10)
      return (
        record.length !== COLUMNS.length ||
        record[SYNTHETIC] !== 'true' ||
        !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}-04:00$/.test(received) ||
        day < FIRST_DAY ||
        day > GUYANA_TODAY
      )
    })
    expect(badRecords).toEqual([])
    const interpretations = new Set(rows.map((record) => record[interpretation]))
    for (const code of interpretations) {
      expect(code).toMatch(/^(POSITIVE|NEGATIVE|REACTIVE|NON_REACTIVE)$/)
    }
    // No patient code, accession number (pattern and those the page shows), login or UUID, and
    // nothing of the ELISA beyond the documented columns (its kit lot never leaves the database).
    expectNoIdentifiers('the Serology 90-day CSV export', [csv.file.toString('utf8')], accessions)
    expect(csv.file.toString('utf8')).not.toContain('HIVE-')
    expect(consoleProblems).toEqual([])
  })

  test('a period with too many rows (422) cannot be exported again as Excel or CSV until the range changes; the PDF summary is not blocked', async ({
    page,
  }) => {
    // The seeded data is under the limit, so the API's 422 for 90 days is played by route
    // interception, for Excel and CSV only as the API answers it (S3.10: never for the PDF
    // summary); other periods and the PDF go to the backend.
    let exportCalls = 0
    await page.route('**/api/v1/exports/**', async (route) => {
      exportCalls++
      const url = new URL(route.request().url())
      if (url.searchParams.get('range') !== '90d' || url.pathname === '/api/v1/exports/pdf') {
        await route.continue()
        return
      }
      await route.fulfill({
        status: 422,
        contentType: 'application/problem+json',
        body: JSON.stringify({
          status: 422,
          title: 'Too many rows',
          detail: 'Choose a shorter time range.',
          maxRows: 100000,
        }),
      })
    })
    await signIn(page, 'haemchem.head')
    await expect(page).toHaveURL('/d/haem-chem')
    await page.getByRole('button', { name: '90 days' }).click()
    await expect(page).toHaveURL(/range=90d/)
    await expect(updated(page)).toHaveText(/^Figures for /, { timeout: FIGURES_TIMEOUT })
    await page.getByRole('button', { name: 'Export', exact: true }).click()
    const dialog = exportDialog(page)
    await dialog.getByRole('button', { name: 'Export to Excel' }).click()
    const status = dialog.locator('[data-slot="export-status"]')
    await expect(status).toContainText('Choose a shorter time range.')
    await shoot(page, 'export-dialog-haemchem-head-too-many-rows')

    const excel = dialog.getByRole('button', { name: 'Export to Excel' })
    await expect(excel).toHaveAttribute('aria-disabled', 'true')
    // Playwright treats aria-disabled as disabled; force the click to prove it does nothing.
    await excel.click({ force: true })
    await excel.press('Enter')
    await dialog.getByRole('radio', { name: 'CSV (.csv)' }).check()
    await dialog.getByRole('button', { name: 'Export to CSV' }).click({ force: true })
    await expect(status).toContainText('Choose a shorter time range.')
    expect(exportCalls).toBe(1)

    // The PDF summary of the same period holds no rows: not blocked, and the refusal is not
    // shown while it is chosen (S3.10).
    await dialog.getByRole('radio', { name: 'PDF summary (.pdf)' }).check()
    await expect(status).not.toContainText('Choose a shorter time range.')
    const pdf = dialog.getByRole('button', { name: 'Export PDF summary' })
    await expect(pdf).not.toHaveAttribute('aria-disabled')
    await shoot(page, 'export-dialog-haemchem-head-too-many-rows-pdf-chosen')
    const [pdfDownload] = await Promise.all([
      page.waitForEvent('download', { timeout: EXPORT_TIMEOUT }),
      pdf.click(),
    ])
    expect(pdfDownload.suggestedFilename()).toBe(`haem-chem-${FIRST_DAY}-${GUYANA_TODAY}.pdf`)
    expect(describePdf(await saved(pdfDownload))).toMatchObject({
      headerAndTrailer: true,
      pages: 2,
    })
    expect(exportCalls).toBe(2)
    // CSV again: still refused for this period, nothing sent.
    await dialog.getByRole('radio', { name: 'CSV (.csv)' }).check()
    await expect(status).toContainText('Choose a shorter time range.')
    await expect(dialog.getByRole('button', { name: 'Export to CSV' })).toHaveAttribute(
      'aria-disabled',
      'true',
    )
    expect(exportCalls).toBe(2)

    // Browser Back to 30 days with the dialog still open: that range is not blocked (review round 2).
    await page.goBack()
    await expect(page).not.toHaveURL(/range=90d/)
    await expect(dialog).toBeVisible()
    await expect(dialog.locator('[data-slot="export-period"]')).toHaveText(
      /\(30 days, Guyana time\)$/,
    )
    await expect(status).not.toContainText('Choose a shorter time range.')
    const csv = dialog.getByRole('button', { name: 'Export to CSV' })
    await expect(csv).not.toHaveAttribute('aria-disabled')
    const [download] = await Promise.all([
      page.waitForEvent('download', { timeout: EXPORT_TIMEOUT }),
      csv.click(),
    ])
    expect(download.suggestedFilename()).toBe(
      `haem-chem-${addDays(GUYANA_TODAY, -29)}-${GUYANA_TODAY}.csv`,
    )
    expect(readCsv(await saved(download))[0]).toEqual(COLUMNS)
    expect(exportCalls).toBe(3)
  })

  test('haemchem.entry has no Export', async ({ page }) => {
    const consoleProblems = watchConsole(page)
    await signIn(page, 'haemchem.entry')
    await expect(page).toHaveURL('/d/haem-chem')
    await expect(updated(page)).toHaveText(/^Figures for /, { timeout: FIGURES_TIMEOUT })
    await expect(page.getByRole('button', { name: 'Export', exact: true })).toHaveCount(0)
    await expectNoBannedStyles(page)
    await shoot(page, 'dashboard-haemchem-entry-no-export')
    expect(consoleProblems).toEqual([])
  })
})
