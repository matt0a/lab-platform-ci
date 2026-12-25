import { useMutation } from '@tanstack/react-query'

import { api } from './client'
import type { PeriodQuery } from './dashboard'
import { isApiError, toApiError } from './problem'

/**
 * The export formats of `GET /exports/{format}`: the rows as CSV or Excel
 * (plan S3.1), or the period's key figures as a two-page PDF summary with no
 * rows (plan S3.10).
 */
export type ExportFormat = 'csv' | 'xlsx' | 'pdf'

/**
 * The formats that hold one row per result or culture, so the API's row limit
 * (422) applies to them; the PDF summary holds no rows and is never refused
 * for its size (plan S3.10).
 */
export const ROW_FORMATS: readonly ExportFormat[] = ['xlsx', 'csv']

/** Whether a format holds rows, so a 422 for the period applies to it. */
export function holdsRows(format: ExportFormat): boolean {
  return ROW_FORMATS.includes(format)
}

/** A downloaded export: the file and the name the server gave it. */
export interface ExportFile {
  blob: Blob
  fileName: string
}

export interface ExportRequest {
  department: string
  format: ExportFormat
  period: PeriodQuery
  /**
   * One facility's cultures only (Microbiology, plan S3b.12): its code, sent
   * as `facility`. Absent: every facility (and every other department).
   */
  facility?: string
  /** Cancels the download (the dialog closed while the file was being prepared). */
  signal?: AbortSignal
}

/** The detail of the exports API's 404 for an unknown or inactive facility (S3b.12). */
export const FACILITY_NOT_FOUND_DETAIL = 'Facility not found.'

/**
 * The title of the 503 a PDF summary of Haem/Chem or Serology gets while the
 * daily rollups behind its figures are being built (plan S3.10, S2.4a).
 */
export const STATISTICS_PREPARING_TITLE = 'Statistics are being prepared'

/**
 * Why an export was refused or failed, as the dialog tells it apart:
 *  - `too-many-rows`: 422, more rows than one export may hold (S3.1; CSV
 *    and Excel only);
 *  - `preparing`: 503 "Statistics are being prepared", the figures of a PDF
 *    summary are being brought up to date; try again shortly (S3.10);
 *  - `busy`: any other 503, every export slot is taken (or a PDF reached its
 *    time limit); try again shortly (S3.1);
 *  - `facility-not-found`: 404 "Facility not found.", the facility asked
 *    for is unknown or no longer active (S3b.12);
 *  - `failed`: anything else (server error, network, another refusal).
 */
export type ExportFailure = 'too-many-rows' | 'preparing' | 'busy' | 'facility-not-found' | 'failed'

export function exportFailure(error: unknown): ExportFailure {
  if (!isApiError(error)) return 'failed'
  if (error.status === 422) return 'too-many-rows'
  if (error.status === 503) {
    const title = (error.problem as { title?: unknown } | null)?.title
    return title === STATISTICS_PREPARING_TITLE ? 'preparing' : 'busy'
  }
  if (
    error.status === 404 &&
    (error.problem as { detail?: unknown } | null)?.detail === FACILITY_NOT_FOUND_DETAIL
  ) {
    return 'facility-not-found'
  }
  return 'failed'
}

/** 422 from the exports API: more rows than one export may hold (S3.1). */
export function isTooManyRows(error: unknown): boolean {
  return exportFailure(error) === 'too-many-rows'
}

/**
 * 503 from the exports API other than "Statistics are being prepared": every
 * export slot is taken; try again shortly (S3.1).
 */
export function isExportBusy(error: unknown): boolean {
  return exportFailure(error) === 'busy'
}

/**
 * The file name from a `Content-Disposition` header (RFC 6266): `filename*`
 * (RFC 5987, UTF-8) when present, else `filename`, quoted or not. Only the
 * last path segment is kept, so a name can never point into a folder. Null
 * when the header has no usable name.
 */
export function fileNameFromContentDisposition(header: string | null): string | null {
  if (!header) return null
  let name: string | null = null
  const extended = /filename\*\s*=\s*([^']*)'[^']*'([^;]+)/i.exec(header)
  if (extended) {
    try {
      name = decodeURIComponent(extended[2]!.trim().replace(/^"(.*)"$/, '$1'))
    } catch {
      name = null
    }
  }
  if (!name) {
    const plain = /(?:^|;)\s*filename\s*=\s*(?:"((?:\\.|[^"\\])*)"|([^;]+))/i.exec(header)
    if (plain) name = plain[1] !== undefined ? plain[1].replace(/\\(.)/g, '$1') : plain[2]!.trim()
  }
  if (!name) return null
  const lastSegment = name.split(/[\\/]/).pop()?.trim() ?? ''
  return lastSegment === '' || lastSegment === '.' || lastSegment === '..' ? null : lastSegment
}

/**
 * `GET /exports/{format}?department=&range=` (or `from`/`to`, and for
 * Microbiology `facility` when one is chosen): the file as a blob, through
 * the generated client, so the bearer token travels in the Authorization
 * header and never in a URL. The file name comes from `Content-Disposition`;
 * without one, `<department>-export.<format>`.
 */
export async function downloadExport({
  department,
  format,
  period,
  facility,
  signal,
}: ExportRequest): Promise<ExportFile> {
  // A blank facility means every facility, as the API reads it: then it is not sent at all.
  const query = facility ? { department, ...period, facility } : { department, ...period }
  const { data, error, response } = await api.GET('/api/v1/exports/{format}', {
    params: { path: { format }, query },
    parseAs: 'blob',
    signal,
  })
  if (error !== undefined || data === undefined) throw toApiError(response, error)
  const fileName =
    fileNameFromContentDisposition(response.headers.get('Content-Disposition')) ??
    `${department}-export.${format}`
  return { blob: data, fileName }
}

/**
 * Hand a downloaded file to the browser as a download: a temporary object URL
 * on a link with `download`, revoked once the click has been handled.
 */
export function saveFile({ blob, fileName }: ExportFile): void {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = fileName
  link.rel = 'noopener'
  link.style.display = 'none'
  document.body.append(link)
  try {
    link.click()
  } finally {
    link.remove()
    // Some browsers read the URL after click() returns; revoke on the next task.
    setTimeout(() => URL.revokeObjectURL(url), 0)
  }
}

/** Download an export and save it (a mutation: nothing is cached, nothing to invalidate). */
export function useExportDownload() {
  return useMutation({
    mutationFn: async (request: ExportRequest): Promise<ExportFile> => {
      const file = await downloadExport(request)
      // Closed while the file was on its way: nothing is saved.
      if (request.signal?.aborted) throw new DOMException('The export was cancelled', 'AbortError')
      saveFile(file)
      return file
    },
  })
}
