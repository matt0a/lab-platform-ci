import { afterEach, describe, expect, it, vi } from 'vitest'

import {
  jsonResponse,
  problem,
  resetSession,
  sentRequests,
  signIn,
  stubFetch,
} from '@/test/fakeApi'

import {
  downloadExport,
  exportFailure,
  fileNameFromContentDisposition,
  holdsRows,
  isExportBusy,
  isTooManyRows,
  STATISTICS_PREPARING_TITLE,
  type ExportFormat,
} from './exports'
import { ApiError, NetworkError } from './problem'

/* The export's file name comes from Content-Disposition (plan S3.2). */
describe('fileNameFromContentDisposition', () => {
  it.each([
    [
      'attachment; filename="haem-chem-2026-08-24-2026-11-21.xlsx"',
      'haem-chem-2026-08-24-2026-11-21.xlsx',
    ],
    [
      'attachment; filename=serology-2026-10-01-2026-10-31.csv',
      'serology-2026-10-01-2026-10-31.csv',
    ],
    ['attachment;filename="a.csv"; size=12', 'a.csv'],
    ['ATTACHMENT; FILENAME="b.xlsx"', 'b.xlsx'],
    ['attachment; filename="q\\"uote.csv"', 'q"uote.csv'],
    // filename* (RFC 5987) wins over filename.
    [
      'attachment; filename="plain.csv"; filename*=UTF-8\'\'haem-chem%20export.csv',
      'haem-chem export.csv',
    ],
    // Only the last path segment: a name never points into a folder.
    ['attachment; filename="../../etc/passwd"', 'passwd'],
    // A quoted backslash (RFC 6266 quoted-pair) is a backslash, so a Windows path keeps its last part.
    ['attachment; filename="C:\\\\temp\\\\x.csv"', 'x.csv'],
    // Microbiology's two forms (S3b.12).
    [
      'attachment; filename="micro-all-facilities-2026-08-24-2026-11-21.xlsx"',
      'micro-all-facilities-2026-08-24-2026-11-21.xlsx',
    ],
    [
      'attachment; filename="micro-DEMO-B-2026-08-24-2026-11-21.csv"',
      'micro-DEMO-B-2026-08-24-2026-11-21.csv',
    ],
    // The PDF summary's three forms (S3.10).
    [
      'attachment; filename="haem-chem-2026-08-24-2026-11-21.pdf"',
      'haem-chem-2026-08-24-2026-11-21.pdf',
    ],
    [
      'attachment; filename="micro-all-facilities-2026-08-24-2026-11-21.pdf"',
      'micro-all-facilities-2026-08-24-2026-11-21.pdf',
    ],
    [
      'attachment; filename="micro-DEMO-B-2026-08-24-2026-11-21.pdf"',
      'micro-DEMO-B-2026-08-24-2026-11-21.pdf',
    ],
  ])('%s → %s', (header, expected) => {
    expect(fileNameFromContentDisposition(header)).toBe(expected)
  })

  it.each([null, '', 'attachment', 'attachment; filename=""', 'attachment; filename=".."'])(
    'no usable name in %s',
    (header) => {
      expect(fileNameFromContentDisposition(header)).toBeNull()
    },
  )

  it('falls back to filename when filename* cannot be decoded', () => {
    expect(
      fileNameFromContentDisposition('attachment; filename="ok.csv"; filename*=UTF-8\'\'%E0%A4%A'),
    ).toBe('ok.csv')
  })
})

/* Why an export was refused, as the dialog tells it apart (S3.1, S3b.12). */
describe('exportFailure', () => {
  const facilityNotFound = new ApiError(
    404,
    problem(404, 'Not Found', { detail: 'Facility not found.' }),
    null,
  )

  it.each<[string, unknown, ReturnType<typeof exportFailure>]>([
    [
      '422',
      new ApiError(422, problem(422, 'Too many rows', { maxRows: 100000 }), null),
      'too-many-rows',
    ],
    ['503', new ApiError(503, problem(503, 'Exports are busy'), 5), 'busy'],
    // The PDF summary's figures while the rollups are built (S3.10): told apart by the title.
    [
      '503 "Statistics are being prepared"',
      new ApiError(503, problem(503, 'Statistics are being prepared'), 10),
      'preparing',
    ],
    ['503 without a body', new ApiError(503, null, null), 'busy'],
    [
      '503 with a title in other words',
      new ApiError(503, problem(503, 'statistics are being prepared'), 10),
      'busy',
    ],
    ['404 "Facility not found."', facilityNotFound, 'facility-not-found'],
    // Any other 404 (an unknown department or format) is the generic failure.
    [
      '404 "Department not found."',
      new ApiError(404, problem(404, 'Not Found', { detail: 'Department not found.' }), null),
      'failed',
    ],
    ['404 without a body', new ApiError(404, null, null), 'failed'],
    // A facility field error (400) is not "not on the list": it never comes from a listed code.
    [
      '400 on the facility',
      new ApiError(
        400,
        problem(400, 'Bad Request', {
          errors: [{ field: 'facility', message: 'is only available for Microbiology exports' }],
        }),
        null,
      ),
      'failed',
    ],
    ['403', new ApiError(403, problem(403, 'Forbidden'), null), 'failed'],
    ['500', new ApiError(500, problem(500, 'The export could not be created'), null), 'failed'],
    ['a network failure', new NetworkError(), 'failed'],
    ['anything else', new Error('boom'), 'failed'],
  ])('%s → %s', (_, error, expected) => {
    expect(exportFailure(error)).toBe(expected)
  })

  it('keeps isTooManyRows and isExportBusy to their own statuses', () => {
    expect(isTooManyRows(facilityNotFound)).toBe(false)
    expect(isExportBusy(facilityNotFound)).toBe(false)
    expect(isTooManyRows(new ApiError(422, null, null))).toBe(true)
    expect(isExportBusy(new ApiError(503, null, null))).toBe(true)
    // Statistics being prepared is not "another export is running".
    expect(isExportBusy(new ApiError(503, problem(503, STATISTICS_PREPARING_TITLE), 10))).toBe(
      false,
    )
  })
})

/* Only the formats with rows are held by the row limit (S3.10). */
describe('holdsRows', () => {
  it.each<[ExportFormat, boolean]>([
    ['xlsx', true],
    ['csv', true],
    ['pdf', false],
  ])('%s → %s', (format, expected) => {
    expect(holdsRows(format)).toBe(expected)
  })
})

/* The facility travels as a query parameter only when one is chosen (S3b.12). */
describe('downloadExport', () => {
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
  })

  function stubFile() {
    signIn('test-token', new Date(Date.now() + 8 * 3_600_000).toISOString())
    return stubFetch(
      () =>
        new Response('Row', {
          status: 200,
          headers: { 'Content-Disposition': 'attachment; filename="micro-x.csv"' },
        }),
    )
  }

  const queryOf = (fetch: ReturnType<typeof stubFetch>) =>
    sentRequests(fetch).map((request) => Object.fromEntries(new URL(request.url).searchParams))

  it('sends the facility code when one is chosen', async () => {
    const fetch = stubFile()
    const file = await downloadExport({
      department: 'micro',
      format: 'csv',
      period: { range: '90d' },
      facility: 'DEMO-B',
    })
    expect(file.fileName).toBe('micro-x.csv')
    expect(queryOf(fetch)).toEqual([{ department: 'micro', range: '90d', facility: 'DEMO-B' }])
  })

  it.each([
    ['absent', undefined],
    ['blank', ''],
  ])('sends no facility when it is %s', async (_, facility) => {
    const fetch = stubFile()
    await downloadExport({
      department: 'micro',
      format: 'xlsx',
      period: { from: '2026-10-01', to: '2026-10-31' },
      facility,
    })
    expect(queryOf(fetch)).toEqual([{ department: 'micro', from: '2026-10-01', to: '2026-10-31' }])
  })

  it('asks for the PDF summary with format pdf and the facility, and keeps the server’s name (S3.10)', async () => {
    signIn('test-token', new Date(Date.now() + 8 * 3_600_000).toISOString())
    const fetch = stubFetch(
      () =>
        new Response('%PDF-1.7\n%%EOF\n', {
          status: 200,
          headers: {
            'Content-Type': 'application/pdf',
            'Content-Disposition': 'attachment; filename="micro-DEMO-B-2026-08-21-2026-11-18.pdf"',
          },
        }),
    )
    const file = await downloadExport({
      department: 'micro',
      format: 'pdf',
      period: { range: '90d' },
      facility: 'DEMO-B',
    })
    expect(file.fileName).toBe('micro-DEMO-B-2026-08-21-2026-11-18.pdf')
    expect(file.blob.type).toBe('application/pdf')
    expect(await file.blob.text()).toMatch(/^%PDF-/)
    const sent = sentRequests(fetch)
    expect(sent.map((request) => new URL(request.url).pathname)).toEqual(['/api/v1/exports/pdf'])
    expect(queryOf(fetch)).toEqual([{ department: 'micro', range: '90d', facility: 'DEMO-B' }])
    // No word joiner in the request (S3b.12, S3.10).
    expect(decodeURIComponent(sent[0]!.url)).not.toContain('\u2060')
  })

  it('names a PDF without Content-Disposition after the department', async () => {
    signIn('test-token', new Date(Date.now() + 8 * 3_600_000).toISOString())
    stubFetch(() => new Response('%PDF-1.7\n%%EOF\n', { status: 200 }))
    const file = await downloadExport({
      department: 'haem-chem',
      format: 'pdf',
      period: { range: '30d' },
    })
    expect(file.fileName).toBe('haem-chem-export.pdf')
  })

  it('throws the API’s 503 "Statistics are being prepared" as preparing, not busy (S3.10)', async () => {
    signIn('test-token', new Date(Date.now() + 8 * 3_600_000).toISOString())
    stubFetch(() =>
      jsonResponse(503, problem(503, 'Statistics are being prepared'), { 'Retry-After': '10' }),
    )
    const failure = await downloadExport({
      department: 'serology',
      format: 'pdf',
      period: { range: '30d' },
    }).catch((error: unknown) => error)
    expect(exportFailure(failure)).toBe('preparing')
    expect(isExportBusy(failure)).toBe(false)
  })

  it('throws the API’s 404 so the dialog can name the facility as not found', async () => {
    signIn('test-token', new Date(Date.now() + 8 * 3_600_000).toISOString())
    stubFetch(() => jsonResponse(404, problem(404, 'Not Found', { detail: 'Facility not found.' })))
    const failure = await downloadExport({
      department: 'micro',
      format: 'csv',
      period: { range: '30d' },
      facility: 'NARH',
    }).catch((error: unknown) => error)
    expect(exportFailure(failure)).toBe('facility-not-found')
  })
})
