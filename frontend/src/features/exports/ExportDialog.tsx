import { useEffect, useRef, useState, type MouseEvent } from 'react'

import type { DepartmentSummary } from '@/api/auth'
import { periodQuery, type PeriodQuery } from '@/api/dashboard'
import { exportFailure, holdsRows, useExportDownload, type ExportFormat } from '@/api/exports'
import { describeApiError } from '@/api/problem'
import { Field } from '@/components/form/Field'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  DialogTrigger,
} from '@/components/ui/dialog'
import { RadioGroup, RadioGroupItem } from '@/components/ui/radio-group'
import { facilityText } from '@/features/samples/facilities'
import { formatNumber } from '@/lib/format'
import { resolveTimeRange, type TimeRangeSearch } from '@/lib/timeRange'

/**
 * The facility a Microbiology export is for (plan S3b.12): its code, which is
 * all the request carries, and its name from `GET /facilities` (null until or
 * unless the list has loaded: the dialog then names the code alone).
 */
export interface ExportFacility {
  code: string
  name: string | null
}

interface CommonProps {
  department: Pick<DepartmentSummary, 'code' | 'name'>
  /** The dashboard's time range (from the URL); the export uses exactly this range. */
  search: TimeRangeSearch
  /** The current time; injectable for tests. */
  now?: Date
}

interface ResultsExportProps extends CommonProps {
  /** One row per result (S3.1, S3.2): every department but Microbiology. The default. */
  variant?: 'results'
}

interface CulturesExportProps extends CommonProps {
  /** One row per culture with up to three isolates (Microbiology, S3b.12). */
  variant: 'cultures'
  /** The dashboard's facility (from the URL); null for all facilities. */
  facility: ExportFacility | null
  /**
   * The page shows "Facility not found" for the URL's facility (text that is
   * not a code, or the API's 404): nothing can be exported until another
   * facility, or all facilities, is chosen.
   */
  facilityNotFound?: boolean
}

type ExportDialogProps = ResultsExportProps | CulturesExportProps

interface FormatOption {
  value: ExportFormat
  label: string
  hint: string
  action: string
}

/** The texts of each kind of export: what the file holds, in the dialog's words. */
const VARIANTS = {
  results: {
    title: 'Export results',
    description:
      'Every result received in the period, released or not. Patient codes and accession numbers are left out.',
    /** The introduction while the PDF summary is chosen: it holds no rows (S3.6). */
    pdfDescription:
      'A summary of the dashboard for this period. It lists no individual results, patient codes or accession numbers.',
    hint: 'To export another period, change the dashboard’s time range first.',
    xlsxHint:
      'A summary with the number of rows and the period’s figures, the data, and what each column means.',
    csvHint: 'The data only, one row per result.',
    /** The with-charts text (plan S3.10, cut line table; switched by U2). */
    pdfHint:
      'The period’s key figures and two charts, with the tables behind them, on two pages, without the rows.',
    /** What the row limit counts (422). */
    rows: 'results',
  },
  cultures: {
    title: 'Export cultures',
    description:
      'Every culture received in the period, one row per culture with up to three isolates. Patient codes and accession numbers are left out.',
    pdfDescription:
      'A summary of the dashboard for this period and facility. It lists no individual cultures, patient codes or accession numbers.',
    hint: 'To export another period or facility, change the dashboard’s time range or facility first.',
    xlsxHint:
      'A summary with the number of rows and the dashboard’s figures, the data, and what each column means.',
    csvHint: 'The data only, one row per culture.',
    /**
     * The with-charts text (plan S3.10, cut line table; switched by U2), naming the antibiogram
     * (S3b.13 U6d). No page count: the file's pages are computed from the layout (D118).
     */
    pdfHint:
      'The dashboard’s key figures and two charts for this period and facility, with the tables behind them and the antibiogram, without the rows.',
    rows: 'cultures',
  },
} as const

/** Excel first (the default), then CSV, then the PDF summary (plan S3.10). */
function formatsOf(variant: keyof typeof VARIANTS): readonly FormatOption[] {
  const texts = VARIANTS[variant]
  return [
    { value: 'xlsx', label: 'Excel (.xlsx)', hint: texts.xlsxHint, action: 'Export to Excel' },
    { value: 'csv', label: 'CSV (.csv)', hint: texts.csvHint, action: 'Export to CSV' },
    {
      value: 'pdf',
      label: 'PDF summary (.pdf)',
      hint: texts.pdfHint,
      action: 'Export PDF summary',
    },
  ]
}

const EXPORT_MESSAGES = {
  tooManyRows: 'Choose a shorter time range.',
  busyTitle: 'Another export is running.',
  busy: 'Try again in a few seconds.',
  preparingTitle: 'The figures are being updated.',
  preparing: 'Try again in a few seconds.',
  failedTitle: 'The file could not be created.',
  facilityNotFoundTitle: 'Facility not found',
  facilityNotFound:
    'The facility in the address is not on the list. Choose a facility, or all facilities, before exporting.',
} as const

/** "All facilities", "DEMO-B – Demo Hospital B (made-up)", or the code alone without its name. */
function facilityLine(facility: ExportFacility | null, notFound: boolean): string {
  if (facility == null) return 'All facilities'
  if (notFound) return `${facility.code} – not found`
  return facility.name ? facilityText({ code: facility.code, name: facility.name }) : facility.code
}

function isAbort(error: unknown): boolean {
  return error instanceof DOMException && error.name === 'AbortError'
}

/**
 * Which department, period and facility an export is for. CSV and Excel share
 * the row limit, so the format is not part of it; the PDF summary has no rows
 * and is never held by it (plan S3.10). A different facility is a different
 * export, exactly as a different range is.
 */
function exportKey(department: string, period: PeriodQuery, facility: string | null): string {
  return JSON.stringify([
    department,
    period.range ?? null,
    period.from ?? null,
    period.to ?? null,
    facility,
  ])
}

function maxRowsOf(error: unknown): number | null {
  const problem = (error as { problem?: unknown } | null)?.problem
  const value = (problem as { maxRows?: unknown } | null)?.maxRows
  return typeof value === 'number' && Number.isFinite(value) && value > 0 ? value : null
}

/**
 * "Export" on a department dashboard (plan S3.2): a secondary button that
 * opens a dialog with the format choice and the dashboard's current range in
 * dates. The file comes through the generated client as a blob (bearer token
 * in the header, never in a URL) and is saved under the server's file name.
 * No preview count: the Excel summary states the number of rows. Shown only
 * to users with EXPORT in the department (the caller checks); the API checks
 * again.
 *
 * The `cultures` variant (Microbiology, plan S3b.12) also names and sends the
 * dashboard's facility; facility names come from the API (never with the
 * on-screen word joiner of the dashboard's titles), and only the code is sent.
 */
export function ExportDialog(props: ExportDialogProps) {
  const { department, search, now } = props
  const variant = props.variant ?? 'results'
  const facility = props.variant === 'cultures' ? props.facility : null
  const facilityNotFound = props.variant === 'cultures' && props.facilityNotFound === true
  const texts = VARIANTS[variant]
  const formats = formatsOf(variant)

  const [open, setOpen] = useState(false)
  const [format, setFormat] = useState<ExportFormat>('xlsx')
  const download = useExportDownload()
  const controller = useRef<AbortController | null>(null)
  /*
   * The department, period and facility a 422 refused: more rows than one
   * export may hold. Exporting that again as Excel or CSV would be refused
   * again, so those two stay unavailable for it (also after the dialog is
   * closed and opened again) until the dashboard's range or facility changes.
   * The PDF summary holds no rows: it stays available for the same period,
   * and the refusal is not shown while it is chosen (plan S3.10).
   */
  const [rejected, setRejected] = useState<{ key: string; maxRows: number | null } | null>(null)
  /*
   * The export, period and facility the export's own 404 "Facility not found."
   * answered (the page still listed the facility). The Facility row then says
   * "not found", as on the page, so it never contradicts the alert (browser
   * review, S3b.12). It is cleared when the dialog is closed, when a new
   * attempt starts, and on any change of period or facility (also a change
   * back to the same facility, e.g. with browser Back): each starts clean. A
   * format change keeps it.
   */
  const [goneKey, setGoneKey] = useState<string | null>(null)

  // Leaving the page (another department, signing out) cancels a download on its way.
  useEffect(() => () => controller.current?.abort(), [])

  const resolved = resolveTimeRange(search, now ?? new Date())
  const period = periodQuery(search)
  const facilityCode = facility?.code ?? null
  const periodKey = exportKey(department.code, period, facilityCode)
  const chosen = formats.find((option) => option.value === format) ?? formats[0]!

  // A new range or facility with the dialog open: the file on its way is for
  // the old one, so it is cancelled, and the old outcome is forgotten, the
  // export's own "not found" included (code review round 3, S3b.12).
  const { reset } = download
  const shownKey = useRef(periodKey)
  useEffect(() => {
    if (shownKey.current === periodKey) return
    shownKey.current = periodKey
    controller.current?.abort()
    controller.current = null
    reset()
    setGoneKey(null)
  }, [periodKey, reset])

  /*
   * The mutation's state belongs to the department, period and facility it
   * was started for. When they change with the dialog open (browser Back, a
   * link), an earlier download, refusal or failure says nothing about the new
   * ones, so it is not shown and does not block (S3.2 review round 2).
   */
  const submitted = download.variables
  const current =
    submitted !== undefined &&
    exportKey(submitted.department, submitted.period, submitted.facility ?? null) === periodKey
  const pending = current && download.isPending
  const downloaded = current && download.isSuccess ? download.data : null
  const error = current && download.isError && !isAbort(download.error) ? download.error : null
  const failure = error ? exportFailure(error) : null
  const tooManyRows = !holdsRows(format)
    ? null
    : rejected?.key === periodKey
      ? rejected
      : error && failure === 'too-many-rows' && submitted && holdsRows(submitted.format)
        ? { key: periodKey, maxRows: maxRowsOf(error) }
        : null
  // The export's own 404 for the facility: no file; another facility can be tried.
  const facilityGone = goneKey === periodKey || failure === 'facility-not-found'
  const blocked = pending || tooManyRows !== null || facilityNotFound
  const retryable = error !== null && tooManyRows === null && !facilityGone

  function cancelRunning() {
    controller.current?.abort()
    controller.current = null
  }

  function onOpenChange(next: boolean) {
    if (!next) {
      cancelRunning()
      download.reset()
      setGoneKey(null)
    }
    setOpen(next)
  }

  /*
   * A click or press outside the dialog (S3.6, the corrective-action dialog's rule): while the
   * file is being prepared the dialog stays open and focus stays where it was, so a stray click
   * never cancels the download; otherwise it closes, which discards nothing (the chosen format
   * is kept for the next time). Escape and Cancel still close it and cancel the download.
   */
  const keepOpenAndFocus = (event: Event) => {
    if (!pending) return
    event.preventDefault()
    const focused = document.activeElement
    if (focused instanceof HTMLElement) setTimeout(() => focused.focus(), 0)
  }
  /** A press on the backdrop while preparing: stopped before the browser moves focus. */
  const keepFocusOnPress = (event: MouseEvent<HTMLDivElement>) => {
    if (pending) event.preventDefault()
  }

  function onFormatChange(next: ExportFormat) {
    setFormat(next)
    download.reset()
  }

  function start() {
    if (blocked) return
    cancelRunning()
    setGoneKey(null)
    const running = new AbortController()
    controller.current = running
    download.mutate(
      {
        department: department.code,
        format,
        period,
        ...(facilityCode != null ? { facility: facilityCode } : {}),
        signal: running.signal,
      },
      {
        onError: (failed, sent) => {
          if (exportFailure(failed) === 'too-many-rows' && holdsRows(sent.format)) {
            setRejected({ key: periodKey, maxRows: maxRowsOf(failed) })
          } else if (exportFailure(failed) === 'facility-not-found') {
            setGoneKey(periodKey)
          }
        },
        onSettled: () => {
          if (controller.current === running) controller.current = null
        },
      },
    )
  }

  // Polite outcomes go in the status region; the export's facility 404 is urgent (role="alert").
  let notice = null
  let urgent = null
  let blockedBy: string | undefined
  if (facilityNotFound) {
    blockedBy = 'export-facility-not-found'
    notice = (
      <Alert
        id="export-facility-not-found"
        variant="error"
        title={EXPORT_MESSAGES.facilityNotFoundTitle}
      >
        {EXPORT_MESSAGES.facilityNotFound}
      </Alert>
    )
  } else if (pending) {
    notice = (
      <p className="text-sm text-muted">
        Preparing the file. A long period can take a few seconds.
      </p>
    )
  } else if (tooManyRows) {
    blockedBy = 'export-too-many-rows'
    notice = (
      <Alert
        id="export-too-many-rows"
        variant="error"
        title={`Too many ${texts.rows} for one export.`}
      >
        {tooManyRows.maxRows !== null
          ? `An export holds at most ${formatNumber(tooManyRows.maxRows)} ${texts.rows}. ${EXPORT_MESSAGES.tooManyRows}`
          : EXPORT_MESSAGES.tooManyRows}
      </Alert>
    )
  } else if (downloaded) {
    notice = (
      <Alert variant="success" title="File downloaded">
        <span className="break-all">{downloaded.fileName}</span>
      </Alert>
    )
  } else if (facilityGone) {
    urgent = (
      <Alert role="alert" variant="error" title={EXPORT_MESSAGES.facilityNotFoundTitle}>
        {EXPORT_MESSAGES.facilityNotFound}
      </Alert>
    )
  } else if (failure === 'preparing') {
    notice = (
      <Alert variant="info" title={EXPORT_MESSAGES.preparingTitle}>
        {EXPORT_MESSAGES.preparing}
      </Alert>
    )
  } else if (failure === 'busy') {
    notice = (
      <Alert variant="info" title={EXPORT_MESSAGES.busyTitle}>
        {EXPORT_MESSAGES.busy}
      </Alert>
    )
  } else if (error) {
    notice = (
      <Alert variant="error" title={EXPORT_MESSAGES.failedTitle}>
        {describeApiError(error).errors[0]?.message}
      </Alert>
    )
  }

  const action = pending ? 'Preparing the file…' : retryable ? 'Try again' : chosen.action

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogTrigger asChild>
        <Button type="button" variant="secondary">
          Export
        </Button>
      </DialogTrigger>
      {/* Radix joins this with the description's id: in the page's not-found state the
          dialog is announced with its reason on open, not only once focus reaches the action. */}
      <DialogContent
        aria-busy={pending || undefined}
        aria-describedby={facilityNotFound ? 'export-facility-not-found' : undefined}
        showCloseButton={false}
        onInteractOutside={keepOpenAndFocus}
        onOverlayMouseDown={keepFocusOnPress}
      >
        <DialogHeader>
          <DialogTitle>{texts.title}</DialogTitle>
          <DialogDescription className="text-pretty">
            {format === 'pdf' ? texts.pdfDescription : texts.description}
          </DialogDescription>
        </DialogHeader>
        <dl className="grid grid-cols-[max-content_1fr] gap-x-4 gap-y-1 text-sm">
          <dt className="font-semibold text-text">Department</dt>
          <dd className="m-0 text-text">{department.name}</dd>
          {variant === 'cultures' ? (
            <>
              <dt className="font-semibold text-text">Facility</dt>
              <dd className="m-0 break-words text-text" data-slot="export-facility">
                {facilityLine(facility, facilityNotFound || facilityGone)}
              </dd>
            </>
          ) : null}
          <dt className="font-semibold text-text">Period</dt>
          <dd className="m-0 text-text tabular-nums" data-slot="export-period">
            {resolved.label} ({resolved.days} {resolved.days === 1 ? 'day' : 'days'}, Guyana time)
          </dd>
        </dl>
        <p className="text-sm text-muted">{texts.hint}</p>
        <Field id="export-format" label="Format" group>
          {() => (
            <RadioGroup>
              {formats.map((option) => {
                const id =
                  option.value === 'xlsx' ? 'export-format' : `export-format-${option.value}`
                return (
                  <div key={option.value} className="flex flex-col gap-1">
                    <RadioGroupItem
                      id={id}
                      name="export-format"
                      value={option.value}
                      checked={format === option.value}
                      // Roving tabindex (S3.6): Tab, the focus trap's wrap and the dialog's
                      // first focus all land on the checked option; arrow keys move between them.
                      tabIndex={format === option.value ? 0 : -1}
                      disabled={pending}
                      onChange={() => onFormatChange(option.value)}
                      aria-describedby={`${id}-hint`}
                      label={option.label}
                    />
                    <p id={`${id}-hint`} className="pl-7 text-sm text-pretty text-muted">
                      {option.hint}
                    </p>
                  </div>
                )
              })}
            </RadioGroup>
          )}
        </Field>
        {/* One polite live region for the outcomes: preparing, downloaded, refused. */}
        <div role="status" data-slot="export-status">
          {notice}
        </div>
        {urgent}
        <DialogFooter>
          <Button type="button" variant="secondary" onClick={() => onOpenChange(false)}>
            {downloaded ? 'Close' : 'Cancel'}
          </Button>
          {/* aria-disabled, not disabled: focus stays on the button while the file is
              prepared, and a refused period's button stays reachable with its reason. */}
          <Button
            type="button"
            onClick={start}
            aria-disabled={blocked || undefined}
            aria-describedby={blockedBy}
            className="aria-disabled:cursor-not-allowed aria-disabled:opacity-50"
          >
            {action}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}
