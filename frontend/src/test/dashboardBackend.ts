import type { Me } from '@/api/auth'
import type { Result } from '@/api/entry'
import type {
  DashboardChart,
  MetricPoint,
  DashboardKpi,
  DashboardQcSection,
  DepartmentDashboard,
  MetricRange,
  MetricResult,
  MetricValue,
} from '@/api/dashboard'
import type { Hub, HubDepartment, HubQcSection, HubQcViolation } from '@/api/hub'
import {
  addCalendarDays,
  inclusiveDays,
  resolveTimeRange,
  type RangeKey,
  type RangePreset,
} from '@/lib/timeRange'

// Functions and constants used only at call time: the import cycle with amrBackend is safe.
import { amrDashboardFixture, NATIONAL_FIGURES, type AmrFigures } from './amrBackend'
import { configuredForms } from './entryBackend'
import { jsonResponse, problem, stubFetch } from './fakeApi'
import { invalidRequest, readWindow, refusedOffsetPage } from './fakeCursor'

/*
 * A fake backend for the department dashboard (plan S2.8a): `/me`, the
 * department's tests (from the real config), `GET /departments/{code}/dashboard`
 * and `GET /metrics/results.volume`, and the Director hub `GET /hub` (S2.10a:
 * 403 without HUB_READ, panels built from the same dashboard fixtures),
 * answering like the API (S2.5): only the
 * caller's departments (else 404), periods in Guyana calendar days, every day
 * of a day series present. The figures are synthetic and depend on the
 * period's length, so a range change changes the numbers.
 */

type Preset = RangePreset

export interface PeriodParams {
  range?: Preset
  from?: string
  to?: string
}

export function metricRange(firstDay: string, lastDay: string, preset: string | null): MetricRange {
  const window = resolveTimeRange({ range: 'custom', from: firstDay, to: lastDay }, new Date())
  return {
    firstDay,
    lastDay,
    days: inclusiveDays(firstDay, lastDay),
    from: window.start,
    to: window.end,
    preset,
  }
}

/** The current and previous period for request parameters, resolved against `now`. */
export function periods(params: PeriodParams, now: Date) {
  const key: RangeKey = params.from && params.to ? 'custom' : (params.range ?? '30d')
  const resolved = resolveTimeRange(
    key === 'custom' ? { range: 'custom', from: params.from, to: params.to } : { range: key },
    now,
  )
  return {
    range: metricRange(resolved.from, resolved.to, key === 'custom' ? null : key),
    previousRange: metricRange(resolved.previous.from, resolved.previous.to, null),
  }
}

const emptyValue: MetricValue = {
  count: null,
  duration: null,
  qcPrecision: null,
  qcStatus: null,
  qcViolations: null,
  rate: null,
}

export const countValue = (count: number): MetricValue => ({ ...emptyValue, count })

export const rateValue = (numerator: number, denominator: number): MetricValue => {
  if (denominator === 0) {
    return {
      ...emptyValue,
      rate: { numerator, denominator, rate: null, lower: null, upper: null, lowConfidence: false },
    }
  }
  const rate = numerator / denominator
  return {
    ...emptyValue,
    rate: {
      numerator,
      denominator,
      rate,
      lower: Math.max(0, rate - 0.05),
      upper: Math.min(1, rate + 0.05),
      lowConfidence: denominator < 30,
    },
  }
}

export const minutesValue = (minutes: number | null, n: number): MetricValue => ({
  ...emptyValue,
  duration: { minutes, n, negative: 0, unreleased: 0 },
})

export interface QcCounts {
  runs: number
  accepted: number
  warning: number
  rejected: number
  reviewOpen: number
  reviewClosed: number
}

/** QC readings, reject-rule violations and 1-2s warnings: `qc.violations` (by rule too). */
export const qcViolationsValue = ([readings, rejections, warnings]: [
  number,
  number,
  number,
]): MetricValue => ({
  ...emptyValue,
  qcViolations: {
    readings,
    flagged: rejections + warnings,
    warnings,
    rejections,
    byRule: [
      { rule: '1-2s', count: warnings },
      { rule: '1-3s', count: rejections },
      { rule: '2-2s', count: 0 },
      { rule: 'R-4s', count: 0 },
      { rule: '4-1s', count: 0 },
      { rule: '10x', count: 0 },
      { rule: 'KIT_CONTROL_MISMATCH', count: 0 },
    ],
  },
})

export const qcStatusValue = (counts: QcCounts): MetricValue => ({
  ...emptyValue,
  qcStatus: counts,
})

/**
 * One point per Monday-to-Sunday week covering the range, as the API gives
 * it: keyed by its Monday, its first and last day clipped to the range.
 */
export function weekSeries(
  range: MetricRange,
  valueOf: (week: {
    firstDay: string
    lastDay: string
    days: number
    index: number
  }) => MetricValue,
): MetricPoint[] {
  const points: MetricPoint[] = []
  const weekday = new Date(`${range.firstDay}T12:00:00Z`).getUTCDay()
  let monday = addCalendarDays(range.firstDay, -((weekday + 6) % 7))
  for (let index = 0; monday <= range.lastDay; index += 1) {
    const sunday = addCalendarDays(monday, 6)
    const firstDay = monday < range.firstDay ? range.firstDay : monday
    const lastDay = sunday > range.lastDay ? range.lastDay : sunday
    const days = inclusiveDays(firstDay, lastDay)
    points.push({
      key: monday,
      label: null,
      firstDay,
      lastDay,
      value: valueOf({ firstDay, lastDay, days, index }),
    })
    monday = addCalendarDays(monday, 7)
  }
  return points
}

/** Positivity or abnormal results of one week: [numerator, denominator]. */
export type WeekRate = (week: { days: number; index: number }) => [number, number]

/** Default weekly rate: 8 results a day, a quarter positive; a short part week has under 30. */
export const defaultWeekRate: WeekRate = ({ days, index }) => [days * 2 + (index % 3), days * 8]

/** Default turnaround by week: the median and P90 rise 6 minutes a week; 38 released a day. */
export function weekTurnaround(percentile: 'median' | 'p90') {
  return ({ days, index }: { days: number; index: number }) =>
    minutesValue((percentile === 'median' ? 300 : 540) + index * 6, days * 38)
}

/** A daily count series: `perDay(date)` for each day of the range. */
export function daySeries(range: MetricRange, perDay: (date: string, index: number) => number) {
  return Array.from({ length: range.days }, (_, index) => {
    const date = addCalendarDays(range.firstDay, index)
    return {
      key: date,
      label: null,
      firstDay: date,
      lastDay: date,
      value: countValue(perDay(date, index)),
    }
  })
}

export function metricResult(
  metric: MetricResult['metric'],
  department: string,
  range: MetricRange,
  value: MetricValue,
  extra: Partial<MetricResult> = {},
): MetricResult {
  return {
    metric,
    department,
    test: null,
    range,
    previousRange: null,
    dataFrom: null,
    groupBy: null,
    value,
    previous: null,
    change: null,
    series: [],
    ...extra,
  }
}

export type QcState = DashboardQcSection['state']

/** A hub QC state (S3b.10): the dashboard's, plus NOT_CONFIGURED for a department without QC. */
export type HubQcStateName = HubQcSection['state']

export interface DashboardFigures {
  /** Tests in the current period (and the previous one). */
  volume: number
  previousVolume: number
  /** Abnormal (Haem/Chem) or Dengue IgM positive results, of `rateDenominator`. */
  rateNumerator: number
  rateDenominator: number
  previousRateNumerator: number
  previousRateDenominator: number
  /** Median and P90 turnaround in minutes (null: none released), and n. */
  tatMedian: number | null
  tatP90: number | null
  tatN: number
  previousTatMedian: number | null
  qc: QcCounts
  /** Rate charts by week (default `defaultWeekRate`). */
  weekRate?: WeekRate
  /**
   * QC violations by test: [readings, rejections, warnings] for a test code, or
   * `'total'` for the whole department (default: some on the first test).
   */
  qcViolations?: (test: string) => [number, number, number]
  /** Rate charts by test: [numerator, denominator] for the test (default: from its index). */
  testRate?: (test: string, index: number) => [number, number]
  /**
   * The API's `dataFrom` on results.* figures (S2.16): the first day with a
   * stored result for the department and the test (null: all tests); null
   * when nothing is stored. Default `FIXTURE_DATA_FROM`, before any range.
   */
  dataFrom?: (department: string, test: string | null) => string | null
}

/** Where the fixtures' stored results begin unless a test says otherwise: before any range. */
export const FIXTURE_DATA_FROM = '2000-01-01'

/** Figures that grow with the period, so 7 and 90 days differ. */
export function defaultFigures(days: number): DashboardFigures {
  return {
    volume: days * 40,
    previousVolume: days * 36,
    rateNumerator: days * 8,
    rateDenominator: days * 32,
    previousRateNumerator: days * 5,
    previousRateDenominator: days * 32,
    tatMedian: 312,
    tatP90: 540,
    tatN: days * 38,
    previousTatMedian: 336,
    qc: {
      runs: days * 2,
      accepted: days * 2 - 3,
      warning: 2,
      rejected: 1,
      reviewOpen: 1,
      reviewClosed: 0,
    },
  }
}

/** The dashboard as `haem-chem.json` or `serology.json` configures it, with figures. */
export function dashboardFixture(
  department: 'haem-chem' | 'serology',
  range: MetricRange,
  previousRange: MetricRange,
  figures: DashboardFigures,
  qcState: QcState = 'READY',
): DepartmentDashboard {
  const dataFromOf = (test: string | null) =>
    figures.dataFrom ? figures.dataFrom(department, test) : FIXTURE_DATA_FROM
  const compared = (
    metric: MetricResult['metric'],
    value: MetricValue,
    previous: MetricValue,
    test: string | null = null,
  ): MetricResult =>
    metricResult(metric, department, range, value, {
      previous,
      previousRange,
      test,
      dataFrom: dataFromOf(test),
    })
  const qc: DashboardQcSection =
    qcState === 'READY'
      ? {
          available: true,
          state: 'READY',
          result: metricResult('qc.status', department, range, qcStatusValue(figures.qc)),
        }
      : { available: false, state: qcState, result: null }
  const kpi = (
    metric: string,
    label: string,
    result: MetricResult | null,
    extra: Partial<DashboardKpi> = {},
  ): DashboardKpi => ({
    metric,
    label,
    test: null,
    compare: result !== null,
    ci: false,
    specimen: null,
    result,
    qc: null,
    amr: null,
    ...extra,
  })
  const volume = compared(
    'results.volume',
    countValue(figures.volume),
    countValue(figures.previousVolume),
  )
  const rate = (metric: MetricResult['metric'], test: string | null) =>
    compared(
      metric,
      rateValue(figures.rateNumerator, figures.rateDenominator),
      rateValue(figures.previousRateNumerator, figures.previousRateDenominator),
      test,
    )
  const tat = (metric: MetricResult['metric'], minutes: number | null) =>
    compared(
      metric,
      minutesValue(minutes, figures.tatN),
      minutesValue(figures.previousTatMedian, figures.tatN),
    )
  const qcKpi = kpi('qc.status', 'QC status', null, { qc })
  const perDay = (total: number) => (_date: string, index: number) =>
    Math.floor(total / range.days) + (index % 2)
  const weekRate = figures.weekRate ?? defaultWeekRate
  const testRate =
    figures.testRate ??
    ((_test: string, index: number): [number, number] => [
      range.days * (index + 1),
      range.days * 10,
    ])
  const chartOf = (
    metric: MetricResult['metric'],
    title: string,
    groupBy: string,
    value: MetricValue,
    series: MetricPoint[],
    extra: Partial<DashboardChart> = {},
  ): DashboardChart => ({
    type: groupBy === 'test' || groupBy === 'region' ? 'bar' : 'line',
    metric,
    title,
    test: null,
    groupBy,
    ci: false,
    qc: null,
    ...extra,
    result: metricResult(metric, department, range, value, {
      groupBy,
      test: extra.test ?? null,
      series,
      dataFrom: metric.startsWith('results.') ? dataFromOf(extra.test ?? null) : null,
    }),
  })
  const byTest = () =>
    configuredForms(department)
      .filter((form) => !form.test.retired)
      .map((form, index): MetricPoint => {
        const [numerator, denominator] = testRate(form.test.code, index)
        return {
          key: form.test.code,
          label: form.test.name,
          firstDay: null,
          lastDay: null,
          value: rateValue(numerator, denominator),
        }
      })
  const turnaroundChart = chartOf(
    'results.tat_median',
    'Turnaround time by week (median and 90th percentile)',
    'week',
    minutesValue(figures.tatMedian, figures.tatN),
    weekSeries(range, weekTurnaround('median')),
  )

  if (department === 'haem-chem') {
    const chart: DashboardChart = {
      type: 'line',
      metric: 'results.volume',
      title: 'Tests completed per day',
      test: null,
      groupBy: 'day',
      ci: false,
      qc: null,
      result: metricResult('results.volume', department, range, countValue(figures.volume), {
        groupBy: 'day',
        series: daySeries(range, perDay(figures.volume)),
        dataFrom: dataFromOf(null),
      }),
    }
    return {
      department,
      departmentName: 'Haematology/Chemistry',
      range,
      previousRange,
      kpis: [
        kpi('results.volume', 'Tests completed', volume),
        kpi('results.abnormal_rate', 'Abnormal results', rate('results.abnormal_rate', null)),
        kpi(
          'results.tat_median',
          'Median turnaround time',
          tat('results.tat_median', figures.tatMedian),
        ),
        kpi(
          'results.tat_p90',
          '90th percentile turnaround time',
          tat('results.tat_p90', figures.tatP90),
        ),
        qcKpi,
      ],
      charts: [
        chart,
        chartOf(
          'results.abnormal_rate',
          'Abnormal results by test',
          'test',
          rateValue(figures.rateNumerator, figures.rateDenominator),
          byTest(),
        ),
        turnaroundChart,
        {
          type: 'bar',
          metric: 'qc.violations',
          title: 'QC rule violations by test',
          test: null,
          groupBy: 'test',
          ci: false,
          qc:
            qcState === 'READY'
              ? {
                  available: true,
                  state: 'READY',
                  result: metricResult(
                    'qc.violations',
                    department,
                    range,
                    qcViolationsValue(figures.qcViolations?.('total') ?? [120, 3, 2]),
                    {
                      groupBy: 'test',
                      series: configuredForms(department)
                        .filter((form) => !form.test.retired)
                        .map((form, index): MetricPoint => ({
                          key: form.test.code,
                          label: form.test.name,
                          firstDay: null,
                          lastDay: null,
                          value: qcViolationsValue(
                            figures.qcViolations?.(form.test.code) ??
                              (index === 0 ? [range.days * 2, 3, 2] : [range.days * 2, 0, 1]),
                          ),
                        })),
                    },
                  ),
                }
              : qc,
          result: null,
        },
      ],
    }
  }
  const dengueVolume = Math.round(figures.volume / 3)
  return {
    department,
    departmentName: 'Serology',
    range,
    previousRange,
    kpis: [
      kpi('results.volume', 'Tests completed', volume),
      kpi(
        'results.volume',
        'Dengue IgM tests',
        compared(
          'results.volume',
          countValue(dengueVolume),
          countValue(Math.round(figures.previousVolume / 3)),
          'dengue_igm',
        ),
        { test: 'dengue_igm' },
      ),
      kpi(
        'results.positivity_rate',
        'Dengue IgM positivity',
        rate('results.positivity_rate', 'dengue_igm'),
        {
          test: 'dengue_igm',
          ci: true,
        },
      ),
      kpi(
        'results.tat_median',
        'Median turnaround time',
        tat('results.tat_median', figures.tatMedian),
      ),
      qcKpi,
    ],
    charts: [
      chartOf(
        'results.positivity_rate',
        'Dengue IgM positivity by week',
        'week',
        rateValue(figures.rateNumerator, figures.rateDenominator),
        weekSeries(range, (week) => rateValue(...weekRate(week))),
        { test: 'dengue_igm', ci: true },
      ),
      {
        type: 'bar',
        metric: 'results.volume',
        title: 'Dengue IgM tests by region',
        test: 'dengue_igm',
        groupBy: 'region',
        ci: false,
        qc: null,
        result: metricResult('results.volume', department, range, countValue(dengueVolume), {
          test: 'dengue_igm',
          dataFrom: dataFromOf('dengue_igm'),
          groupBy: 'region',
          series: Array.from({ length: 10 }, (_, index) => ({
            key: String(index + 1),
            label: `Region ${index + 1}`,
            firstDay: null,
            lastDay: null,
            value: countValue(
              index === 3
                ? dengueVolume - 9 * Math.floor(dengueVolume / 20)
                : Math.floor(dengueVolume / 20),
            ),
          })),
        }),
      },
      chartOf(
        'results.positivity_rate',
        'Positivity by test',
        'test',
        rateValue(figures.rateNumerator, figures.rateDenominator),
        byTest(),
        { ci: true },
      ),
      turnaroundChart,
    ],
  }
}

/** The last QC violation of a department in the hub fixture (S2.10a), or null for none. */
export function hubViolationFixture(department: string): HubQcViolation {
  return department === 'haem-chem'
    ? {
        test: 'glucose',
        testName: 'Glucose',
        level: 2,
        control: null,
        rules: ['1-3s', '2-2s'],
        reject: true,
        // 17 Nov 2026, 09:12 in Guyana.
        measuredAt: '2026-11-17T13:12:00Z',
      }
    : {
        test: 'dengue_igm',
        testName: 'Dengue IgM ELISA',
        level: null,
        control: 'Positive control',
        rules: ['KIT_CONTROL_MISMATCH'],
        reject: true,
        measuredAt: '2026-11-16T14:05:00Z',
      }
}

/**
 * `GET /hub` as the API answers it (S2.10a): one panel per department the
 * caller may see, ordered by department code, each built from that
 * department's dashboard fixture for the same period, so the hub's figures
 * equal the dashboard's (as the backend guarantees). QC per department:
 * READY with figures, or the state only. Microbiology (S3b.10) is a panel of
 * kind AMR whose `amrKpis` are the KPIs of `amrDashboardFixture` for the same
 * period and every facility, with its QC section NOT_CONFIGURED whatever
 * `qcStateOf` says (the API decides that first).
 */
export function hubFixture(
  departments: readonly string[],
  range: MetricRange,
  previousRange: MetricRange,
  figures: DashboardFigures,
  qcStateOf: (department: string) => HubQcStateName = () => 'READY',
  violationOf: (department: string) => HubQcViolation | null = hubViolationFixture,
  amrFigures: AmrFigures = NATIONAL_FIGURES,
): Hub {
  const panels = [...departments]
    .sort()
    .filter(
      (code): code is 'haem-chem' | 'micro' | 'serology' =>
        code === 'haem-chem' || code === 'micro' || code === 'serology',
    )
    .map((code): HubDepartment => {
      if (code === 'micro') {
        const dashboard = amrDashboardFixture(range, previousRange, null, amrFigures)
        return {
          department: code,
          departmentName: dashboard.departmentName,
          kind: 'AMR',
          volume: null,
          positivity: null,
          turnaroundMedian: null,
          qc: {
            available: false,
            state: 'NOT_CONFIGURED',
            openRejectedRuns: null,
            runs: null,
            lastViolation: null,
          },
          amrKpis: dashboard.kpis,
        }
      }
      const dashboard = dashboardFixture(code, range, previousRange, figures)
      const kpiResult = (metric: string) => {
        const found = dashboard.kpis.find((kpi) => kpi.metric === metric && kpi.test === null)
        if (!found?.result) throw new Error(`No ${metric} KPI in the ${code} fixture`)
        return found.result
      }
      const positivity = dashboard.kpis.find((kpi) => kpi.metric === 'results.positivity_rate')
      const state = qcStateOf(code)
      const qc: HubQcSection =
        state === 'READY'
          ? {
              available: true,
              state,
              openRejectedRuns: figures.qc.reviewOpen,
              runs: figures.qc,
              lastViolation: figures.qc.runs === 0 ? null : violationOf(code),
            }
          : { available: false, state, openRejectedRuns: null, runs: null, lastViolation: null }
      return {
        department: code,
        departmentName: dashboard.departmentName,
        kind: 'RESULTS',
        volume: kpiResult('results.volume'),
        positivity:
          positivity?.result != null
            ? { label: positivity.label, result: positivity.result }
            : null,
        turnaroundMedian: kpiResult('results.tat_median'),
        qc,
        amrKpis: null,
      }
    })
  return { range, previousRange, departments: panels }
}

type Answer = Response | Promise<Response>

export interface DashboardBackendOptions {
  me: Me
  now: Date
  /** Figures for a period of `days` days (default `defaultFigures`). */
  figures?: (days: number) => DashboardFigures
  qcState?: QcState
  /** Answer the dashboard request yourself (errors, holds); return undefined for the default. */
  dashboard?: (request: Request) => Answer | undefined
  /** Answer the comparison metric request yourself; return undefined for the default. */
  metric?: (request: Request) => Answer | undefined
  /** Answer the turnaround P90 request yourself (S2.8b); return undefined for the default. */
  p90?: (request: Request) => Answer | undefined
  /** Results `GET /results` lists (newest received first), for the latest results (S2.8b). */
  results?: Result[]
  /** Answer `GET /results` yourself (errors, holds); return undefined for the default. */
  resultsList?: (request: Request) => Answer | undefined
  /** Answer `GET /hub` yourself (errors, holds); return undefined for the default. */
  hub?: (request: Request) => Answer | undefined
  /** The hub's QC state per department (default `qcState`, else READY). */
  hubQcState?: (department: string) => HubQcStateName
  /** The hub's Microbiology figures for a period of `days` days (default `NATIONAL_FIGURES`, S3b.10). */
  amrFigures?: (days: number) => AmrFigures
  /** Answer `GET /exports/{format}` yourself (errors, holds); return undefined for the default (S3.2). */
  exports?: (request: Request) => Answer | undefined
}

/** Media types of the export formats (S3.1; the PDF summary, S3.10). */
export const EXPORT_CONTENT_TYPES = {
  csv: 'text/csv',
  xlsx: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  pdf: 'application/pdf',
} as const

/**
 * The fake PDF summary's body (S3.10): a header and a trailer only, enough to
 * tell it from the fake spreadsheets. The real file is checked in the backend
 * tests and the e2e.
 */
export const FAKE_PDF_BODY = '%PDF-1.7\n%fake summary\n%%EOF\n'

/** The fake export body for a format: the PDF summary's, or the given rows. */
export function fakeExportBody(format: keyof typeof EXPORT_CONTENT_TYPES, rows: string): string {
  return format === 'pdf' ? FAKE_PDF_BODY : rows
}

export function stubDashboardBackend(options: DashboardBackendOptions) {
  const figuresFor = options.figures ?? defaultFigures
  return stubFetch(async (request) => {
    const url = new URL(request.url)
    const path = url.pathname
    if (!request.headers.get('Authorization'))
      return jsonResponse(401, problem(401, 'Unauthorized'))
    // As the API, the 401 comes before the refusal of a page number (M1.19). This fake has no
    // coarse 403 of its own.
    const refused = refusedOffsetPage(url.searchParams)
    if (refused && path === '/api/v1/results' && request.method === 'GET') {
      return jsonResponse(400, invalidRequest([refused]))
    }
    const { me } = options
    if (path === '/api/v1/me') return jsonResponse(200, me)
    const sees = (code: string) => me.departments.some((department) => department.code === code)

    const tests = /^\/api\/v1\/departments\/([^/]+)\/tests$/.exec(path)
    if (tests) {
      const code = decodeURIComponent(tests[1]!)
      if (!sees(code)) return jsonResponse(404, problem(404, 'Not Found'))
      return jsonResponse(
        200,
        configuredForms(code)
          .map((form) => form.test)
          .filter((test) => !test.retired),
      )
    }

    const params = (): PeriodParams => ({
      range: (url.searchParams.get('range') as Preset | null) ?? undefined,
      from: url.searchParams.get('from') ?? undefined,
      to: url.searchParams.get('to') ?? undefined,
    })

    const dashboard = /^\/api\/v1\/departments\/([^/]+)\/dashboard$/.exec(path)
    if (dashboard) {
      const custom = options.dashboard?.(request)
      if (custom) return custom
      const code = decodeURIComponent(dashboard[1]!)
      if (!sees(code) || (code !== 'haem-chem' && code !== 'serology')) {
        return jsonResponse(404, problem(404, 'Not Found'))
      }
      const { range, previousRange } = periods(params(), options.now)
      return jsonResponse(
        200,
        dashboardFixture(code, range, previousRange, figuresFor(range.days), options.qcState),
      )
    }

    if (path === '/api/v1/hub') {
      // HUB_READ first (403 for department users), as the API does.
      if (!me.permissions.includes('HUB_READ')) return jsonResponse(403, problem(403, 'Forbidden'))
      const custom = options.hub?.(request)
      if (custom) return custom
      const { range, previousRange } = periods(params(), options.now)
      const visible = me.departments
        .filter(
          (department) =>
            department.permissions.includes('HUB_READ') &&
            department.permissions.includes('DASHBOARD_READ'),
        )
        .map((department) => department.code)
      return jsonResponse(
        200,
        hubFixture(
          visible,
          range,
          previousRange,
          figuresFor(range.days),
          options.hubQcState ?? (() => options.qcState ?? 'READY'),
          hubViolationFixture,
          options.amrFigures?.(range.days) ?? NATIONAL_FIGURES,
        ),
      )
    }

    if (path === '/api/v1/metrics/results.tat_p90') {
      const custom = options.p90?.(request)
      if (custom) return custom
      const code = url.searchParams.get('department') ?? ''
      if (!sees(code)) return jsonResponse(404, problem(404, 'Not Found'))
      const { range } = periods(params(), options.now)
      const figures = figuresFor(range.days)
      return jsonResponse(
        200,
        metricResult('results.tat_p90', code, range, minutesValue(figures.tatP90, figures.tatN), {
          groupBy: url.searchParams.get('groupBy'),
          test: url.searchParams.get('test'),
          series: weekSeries(range, weekTurnaround('p90')),
        }),
      )
    }

    const formSchema = /^\/api\/v1\/departments\/([^/]+)\/form-schema$/.exec(path)
    if (formSchema) {
      const code = decodeURIComponent(formSchema[1]!)
      const form = sees(code)
        ? configuredForms(code).find(
            (candidate) => candidate.test.code === url.searchParams.get('test'),
          )
        : undefined
      return form ? jsonResponse(200, form) : jsonResponse(404, problem(404, 'Not Found'))
    }

    if (path === '/api/v1/results') {
      const custom = options.resultsList?.(request)
      if (custom) return custom
      const code = url.searchParams.get('department') ?? ''
      if (!sees(code)) return jsonResponse(404, problem(404, 'Not Found'))
      const from = url.searchParams.get('from')
      const to = url.searchParams.get('to')
      const size = Number(url.searchParams.get('size') ?? '50')
      const matching = (options.results ?? [])
        .filter((result) => result.department === code)
        .filter((result) => !from || Date.parse(result.receivedAt) >= Date.parse(from))
        .filter((result) => !to || Date.parse(result.receivedAt) < Date.parse(to))
        .sort((a, b) => Date.parse(b.receivedAt) - Date.parse(a.receivedAt))
      // The dashboard asks for the first page only (S2.8b); its cursors as the API gives them (M1.14).
      const window = readWindow(
        matching,
        (result) => ({ at: result.receivedAt, id: result.id }),
        false,
        size,
        { offset: 0 },
      )
      return jsonResponse(200, {
        items: window.items,
        size,
        totalItems: matching.length,
        nextCursor: window.nextCursor,
        previousCursor: window.previousCursor,
      })
    }

    const exportFile = /^\/api\/v1\/exports\/([^/]+)$/.exec(path)
    if (exportFile) {
      // EXPORT in the department first (403), as the API does (S3.1).
      const code = url.searchParams.get('department') ?? ''
      if (!sees(code)) return jsonResponse(404, problem(404, 'Not Found'))
      const permitted = me.departments.some(
        (department) => department.code === code && department.permissions.includes('EXPORT'),
      )
      if (!permitted) return jsonResponse(403, problem(403, 'Forbidden'))
      const custom = options.exports?.(request)
      if (custom) return custom
      const format = exportFile[1] as keyof typeof EXPORT_CONTENT_TYPES
      if (!(format in EXPORT_CONTENT_TYPES)) return jsonResponse(404, problem(404, 'Not Found'))
      const { range } = periods(params(), options.now)
      return new Response(fakeExportBody(format, 'Row,Test code\r\n1,glucose\r\n'), {
        status: 200,
        headers: {
          'Content-Type': EXPORT_CONTENT_TYPES[format],
          'Content-Disposition': `attachment; filename="${code}-${range.firstDay}-${range.lastDay}.${format}"`,
          'Cache-Control': 'no-store',
        },
      })
    }

    if (path === '/api/v1/metrics/results.volume') {
      const custom = options.metric?.(request)
      if (custom) return custom
      const code = url.searchParams.get('department') ?? ''
      if (!sees(code)) return jsonResponse(404, problem(404, 'Not Found'))
      const { range } = periods(params(), options.now)
      const figures = figuresFor(range.days)
      const total = figures.previousVolume
      return jsonResponse(
        200,
        metricResult('results.volume', code, range, countValue(total), {
          groupBy: 'day',
          test: url.searchParams.get('test'),
          dataFrom: figures.dataFrom
            ? figures.dataFrom(code, url.searchParams.get('test'))
            : FIXTURE_DATA_FROM,
          series: daySeries(range, () => Math.floor(total / range.days)),
        }),
      )
    }
    return jsonResponse(404, problem(404, 'Not Found'))
  })
}
