import type {
  AmrAntibiogramAntibiotic,
  AmrAntibiogramCell,
  AmrAntibiogramLabelPart,
  AmrAntibiogramResult,
  AmrMetricResult,
  AmrOrganismCounts,
  AmrOrganismsResult,
  AmrPhenotypeShare,
  AmrSpecimenCounts,
  AmrValue,
} from '@/api/amr'
import type { Me } from '@/api/auth'
import type { DashboardKpi, DepartmentDashboard, MetricRange } from '@/api/dashboard'
import type { Facility } from '@/api/entry'

import {
  EXPORT_CONTENT_TYPES,
  fakeExportBody,
  periods,
  type PeriodParams,
} from './dashboardBackend'
import { configuredAntibiotics, configuredFacilities, configuredForms } from './entryBackend'
import { jsonResponse, problem, stubFetch } from './fakeApi'
import { ME_FIXTURES } from './meFixtures'

/*
 * A fake backend for the Microbiology (AMR) dashboard (plan S3b.9b): `/me`,
 * Microbiology's tests (from the real config), `GET /facilities` (the
 * config's active facilities) and `GET /departments/micro/dashboard`,
 * answering like the API (S3b.9a): 404 for a department that is not the
 * caller's, and, only after that, 404 for an unknown or inactive facility.
 * The KPIs are those of `micro.json`; the figures are synthetic and given
 * per facility (null: every facility). With S3b.9c, also the charts'
 * `GET /metrics/amr.*` series; with S3b.15, `GET /metrics/amr.organisms` and
 * the fifth KPI ("Culture positivity", every specimen). With S3b.12, the culture export
 * `GET /exports/{format}?department=micro[&facility=]`. With S3b.13, the antibiogram
 * `GET /metrics/amr.antibiogram`, built from the real current culture form's panels and the
 * real antibiotic reference list. Patients never appear.
 */

const DATA_ENTRY = ME_FIXTURES['haemchem.entry'].permissions
const LAB_HEAD = ME_FIXTURES['haemchem.head'].permissions

/** `micro.head` (S3b.2): Lab Head in Microbiology only. */
export const MICRO_HEAD: Me = {
  username: 'micro.head',
  displayName: 'Microbiology lab head',
  role: 'LAB_HEAD',
  permissions: LAB_HEAD,
  allDepartments: false,
  departments: [{ code: 'micro', name: 'Microbiology', permissions: LAB_HEAD }],
}

/** `micro.entry` with the dashboard permission it holds (S3b.2). */
export const MICRO_DATA_ENTRY: Me = {
  username: 'micro.entry',
  displayName: 'Microbiology data entry',
  role: 'DATA_ENTRY',
  permissions: DATA_ENTRY,
  allDepartments: false,
  departments: [{ code: 'micro', name: 'Microbiology', permissions: DATA_ENTRY }],
}

/** The Director covers Microbiology, a restricted department (S3b.1). */
export const DIRECTOR_WITH_MICRO: Me = {
  ...ME_FIXTURES.director,
  departments: [
    ...ME_FIXTURES.director.departments,
    {
      code: 'micro',
      name: 'Microbiology',
      permissions: ME_FIXTURES.director.departments[0]!.permissions,
    },
  ],
}

/** The figures behind the five KPIs, for one facility or every facility. */
export interface AmrFigures {
  /** Cultures per category; REJECTED is "not performed". */
  cultures: { performed: number; rejected: number }
  /**
   * Performed cultures of every specimen with an organism isolated, and the performed cultures
   * ("Cultures positive", plan S3b.15). Default: the ORGANISM_ISOLATED count of `cultures`
   * (a third of those performed) over those performed.
   */
  culturesPositive?: [number, number]
  /** Performed blood cultures, and those with an organism isolated. */
  bloodPositive: [number, number]
  /** Performed blood cultures, and those recorded contaminated. */
  bloodContaminated: [number, number]
  /** Per phenotype: resistant, screened, not screened. */
  phenotypes: Record<AmrPhenotypeShare['phenotype'], [number, number, number]>
}

/** National figures with enough isolates for every share. */
export const NATIONAL_FIGURES: AmrFigures = {
  cultures: { performed: 412, rejected: 8 },
  bloodPositive: [36, 120],
  bloodContaminated: [6, 120],
  phenotypes: { ESBL: [22, 80, 4], CRE: [5, 80, 4], MRSA: [9, 31, 2] },
}

/** One facility: blood cultures under 30, too few isolates for every share. */
export const FACILITY_FIGURES: AmrFigures = {
  cultures: { performed: 40, rejected: 1 },
  bloodPositive: [4, 12],
  bloodContaminated: [1, 12],
  phenotypes: { ESBL: [3, 9, 1], CRE: [1, 9, 0], MRSA: [0, 0, 2] },
}

/** No cultures at all in the period. */
export const NO_FIGURES: AmrFigures = {
  cultures: { performed: 0, rejected: 0 },
  bloodPositive: [0, 0],
  bloodContaminated: [0, 0],
  phenotypes: { ESBL: [0, 0, 0], CRE: [0, 0, 0], MRSA: [0, 0, 0] },
}

const emptyAmrValue: AmrValue = { categories: null, count: null, phenotypes: null, rate: null }

/** A rate as the API gives it: Wilson bounds (approximate here), none at n = 0. */
function amrRate(numerator: number, denominator: number): AmrValue['rate'] {
  if (denominator === 0) {
    return { numerator, denominator, rate: null, lower: null, upper: null, lowConfidence: false }
  }
  const rate = numerator / denominator
  return {
    numerator,
    denominator,
    rate,
    lower: Math.max(0, rate - 0.05),
    upper: Math.min(1, rate + 0.05),
    lowConfidence: denominator < 30,
  }
}

/** A phenotype share as the API gives it: no share below 30 screened isolates. */
function share(
  phenotype: AmrPhenotypeShare['phenotype'],
  [resistant, screened, notScreened]: [number, number, number],
): AmrPhenotypeShare {
  const tooFewIsolates = screened < 30
  const value = tooFewIsolates ? null : resistant / screened
  return {
    phenotype,
    resistant,
    screened,
    notScreened,
    tooFewIsolates,
    share: value,
    lower: value == null ? null : Math.max(0, value - 0.05),
    upper: value == null ? null : Math.min(1, value + 0.05),
  }
}

function amrResult(
  metric: AmrMetricResult['metric'],
  range: MetricRange,
  facility: string | null,
  specimen: string | null,
  value: AmrValue,
): AmrMetricResult {
  return {
    department: 'micro',
    facility,
    groupBy: null,
    metric,
    range,
    series: [],
    specimen,
    value,
  }
}

const kpi = (
  metric: string,
  label: string,
  amr: AmrMetricResult,
  options: { ci?: boolean; specimen?: string | null } = {},
): DashboardKpi => ({
  amr,
  ci: options.ci ?? false,
  compare: false,
  label,
  metric,
  qc: null,
  result: null,
  specimen: options.specimen ?? null,
  test: null,
})

/**
 * The Microbiology dashboard as `micro.json` configures it (S3b.9a), with figures: five KPIs,
 * "Culture positivity" over every specimen second (plan S3b.15, U1b's `micro.json` line).
 */
export function amrDashboardFixture(
  range: MetricRange,
  previousRange: MetricRange,
  facility: string | null,
  figures: AmrFigures,
): DepartmentDashboard {
  const { performed, rejected } = figures.cultures
  const culturesPositive = figures.culturesPositive ?? [Math.floor(performed / 3), performed]
  return {
    department: 'micro',
    departmentName: 'Microbiology',
    range,
    previousRange,
    charts: [],
    kpis: [
      kpi(
        'amr.cultures',
        'Cultures',
        amrResult('amr.cultures', range, facility, null, {
          ...emptyAmrValue,
          count: performed + rejected,
          categories: [
            { category: 'NO_GROWTH', count: performed - Math.floor(performed / 3) },
            { category: 'NO_SIGNIFICANT_GROWTH', count: 0 },
            { category: 'MIXED_GROWTH', count: 0 },
            { category: 'CONTAMINATED', count: 0 },
            { category: 'ORGANISM_ISOLATED', count: Math.floor(performed / 3) },
            { category: 'REJECTED', count: rejected },
          ],
        }),
      ),
      kpi(
        'amr.positivity',
        'Culture positivity',
        amrResult('amr.positivity', range, facility, null, {
          ...emptyAmrValue,
          rate: amrRate(...culturesPositive),
        }),
        { ci: true },
      ),
      kpi(
        'amr.positivity',
        'Blood-culture positivity',
        amrResult('amr.positivity', range, facility, 'BLOOD', {
          ...emptyAmrValue,
          rate: amrRate(...figures.bloodPositive),
        }),
        { ci: true, specimen: 'BLOOD' },
      ),
      kpi(
        'amr.contamination',
        'Blood-culture contamination',
        amrResult('amr.contamination', range, facility, null, {
          ...emptyAmrValue,
          rate: amrRate(...figures.bloodContaminated),
        }),
        { ci: true },
      ),
      kpi(
        'amr.priority_resistance',
        'Priority resistance, share of screened isolates',
        amrResult('amr.priority_resistance', range, facility, null, {
          ...emptyAmrValue,
          phenotypes: (['ESBL', 'CRE', 'MRSA'] as const).map((phenotype) =>
            share(phenotype, figures.phenotypes[phenotype]),
          ),
        }),
        { ci: true },
      ),
    ],
  }
}

/*
 * The charts' series (plan S3b.9c): `GET /metrics/amr.<name>?groupBy=` as
 * the API answers them (S3b.9a). Months are every calendar month the range
 * touches, cut at its edges (`firstDay`, `lastDay`); facilities are every
 * active facility (by name), or the one filtered to; specimen groups are
 * always Blood, Urine and Other; organisms are those with first isolates,
 * most first. Shares only from 30 screened isolates, as the API decides.
 */

type Triple = [number, number, number]
export type PhenotypeTriples = Record<AmrPhenotypeShare['phenotype'], Triple>

/** The figures behind the charts; each may be replaced per test. */
export interface AmrChartFigures {
  /** Per month (index from the first), for a facility or every facility (null). */
  month: (index: number, facility: string | null) => PhenotypeTriples
  /** Per facility code. */
  facility: (code: string) => PhenotypeTriples
  /** Per specimen group: [numerator, denominator]. */
  specimen: (facility: string | null) => Record<'BLOOD' | 'URINE' | 'OTHER', [number, number]>
  /** Organisms with first isolates: [code, name, count], most first (`amr.top_organisms`). */
  organisms: (facility: string | null) => [string, string, number][]
  /** Organisms by specimen group and by month (`amr.organisms`, plan S3b.15), in any order. */
  organismCounts: (facility: string | null) => OrganismFigure[]
}

/** One organism of `amr.organisms`: its period counts and, optionally, its month counts. */
export interface OrganismFigure {
  code: string
  name: string
  /** Period keys: all across specimens; blood, urine and other within each group. */
  total: AmrSpecimenCounts
  /**
   * Per-month keys for month `index` of `months` (default: each field of `total` spread
   * evenly, rounded, at least 1 where the period has any). Months need not add up to the period.
   */
  byMonth?: (index: number, months: number) => AmrSpecimenCounts
}

/** Counts by specimen group: `counts(40, 12, 26, 4)`. */
export const counts = (all: number, blood: number, urine: number, other: number) => ({
  all,
  blood,
  urine,
  other,
})

const spread = (total: AmrSpecimenCounts, months: number): AmrSpecimenCounts => {
  const share = (value: number) => (value === 0 ? 0 : Math.max(1, Math.round(value / months)))
  return counts(share(total.all), share(total.blood), share(total.urine), share(total.other))
}

/**
 * National: E. coli most of all and in urine, *S. aureus* with no urine isolate; one facility
 * (default): two organisms. The all-specimens counts are those of `organisms` above, so the
 * table's "All specimens" equals `amr.top_organisms`.
 */
export const DEFAULT_ORGANISM_COUNTS = (facility: string | null): OrganismFigure[] =>
  facility == null
    ? [
        { code: 'ESCHERICHIA_COLI', name: 'Escherichia coli', total: counts(40, 12, 26, 4) },
        {
          code: 'KLEBSIELLA_PNEUMONIAE',
          name: 'Klebsiella pneumoniae',
          total: counts(22, 8, 12, 3),
        },
        { code: 'STAPHYLOCOCCUS_AUREUS', name: 'Staphylococcus aureus', total: counts(9, 5, 0, 4) },
        { code: 'SALMONELLA_SPP', name: 'Salmonella species', total: counts(3, 3, 0, 0) },
        {
          code: 'COAG_NEG_STAPHYLOCOCCI',
          name: 'Coagulase-negative staphylococci',
          total: counts(2, 2, 0, 0),
        },
      ]
    : [
        { code: 'ESCHERICHIA_COLI', name: 'Escherichia coli', total: counts(4, 1, 3, 0) },
        { code: 'KLEBSIELLA_PNEUMONIAE', name: 'Klebsiella pneumoniae', total: counts(2, 1, 1, 0) },
      ]

const byCountThenName =
  (count: (organism: AmrOrganismCounts) => number) =>
  (a: AmrOrganismCounts, b: AmrOrganismCounts) =>
    count(b) - count(a) || a.name.localeCompare(b.name, 'en-GB') || a.code.localeCompare(b.code)

/**
 * `GET /metrics/amr.organisms` as the API answers it (plan S3b.15): every month the range
 * touches, clipped; the organisms with any non-zero count, by `total.all`, name, code; the
 * totals as the organisms' sums, field by field; the top five per specimen with a count above 0.
 */
export function amrOrganismsFixture(
  range: MetricRange,
  facility: string | null,
  figures: readonly OrganismFigure[],
): AmrOrganismsResult {
  const buckets = monthBuckets(range)
  const organisms = figures
    .map((figure): AmrOrganismCounts => ({
      code: figure.code,
      name: figure.name,
      total: figure.total,
      byMonth: buckets.map((_, index) =>
        figure.byMonth
          ? figure.byMonth(index, buckets.length)
          : spread(figure.total, buckets.length),
      ),
    }))
    .filter((organism) =>
      [organism.total, ...organism.byMonth].some((entry) =>
        Object.values(entry).some((n) => n > 0),
      ),
    )
    .sort(byCountThenName((organism) => organism.total.all))
  const sum = (list: readonly AmrSpecimenCounts[]) =>
    list.reduce(
      (acc, entry) =>
        counts(
          acc.all + entry.all,
          acc.blood + entry.blood,
          acc.urine + entry.urine,
          acc.other + entry.other,
        ),
      counts(0, 0, 0, 0),
    )
  const top = (field: 'all' | 'blood' | 'urine') =>
    organisms
      .filter((organism) => organism.total[field] > 0)
      .sort(byCountThenName((organism) => organism.total[field]))
      .slice(0, 5)
      .map((organism) => organism.code)
  return {
    metric: 'amr.organisms',
    department: 'micro',
    range,
    facility,
    total: sum(organisms.map((organism) => organism.total)),
    months: buckets.map((bucket, index) => ({
      ...bucket,
      total: sum(organisms.map((organism) => organism.byMonth[index]!)),
    })),
    organisms,
    topFive: { all: top('all'), blood: top('blood'), urine: top('urine') },
  }
}

const NONE: Triple = [0, 0, 0]

/** Too few isolates in every month (D65: what believable volumes give). */
export const SMALL_MONTH: PhenotypeTriples = { ESBL: [3, 12, 1], CRE: [1, 12, 1], MRSA: [1, 4, 0] }

export const DEFAULT_CHART_FIGURES: AmrChartFigures = {
  month: () => SMALL_MONTH,
  facility: (code) =>
    code === 'GPH'
      ? { ESBL: [12, 40, 2], CRE: [2, 40, 2], MRSA: [5, 10, 1] }
      : code === 'NARH'
        ? { ESBL: [3, 9, 1], CRE: [1, 9, 0], MRSA: [0, 0, 2] }
        : { ESBL: NONE, CRE: NONE, MRSA: NONE },
  specimen: (facility) =>
    facility == null
      ? { BLOOD: [36, 120], URINE: [50, 200], OTHER: [0, 0] }
      : { BLOOD: [4, 12], URINE: [5, 20], OTHER: [0, 0] },
  organisms: (facility) =>
    facility == null
      ? [
          ['ESCHERICHIA_COLI', 'Escherichia coli', 40],
          ['KLEBSIELLA_PNEUMONIAE', 'Klebsiella pneumoniae', 22],
          ['STAPHYLOCOCCUS_AUREUS', 'Staphylococcus aureus', 9],
          ['SALMONELLA_SPP', 'Salmonella species', 3],
          ['COAG_NEG_STAPHYLOCOCCI', 'Coagulase-negative staphylococci', 2],
        ]
      : [
          ['ESCHERICHIA_COLI', 'Escherichia coli', 4],
          ['KLEBSIELLA_PNEUMONIAE', 'Klebsiella pneumoniae', 2],
        ],
  organismCounts: DEFAULT_ORGANISM_COUNTS,
}

const phenotypesOf = (triples: PhenotypeTriples) =>
  (['ESBL', 'CRE', 'MRSA'] as const).map((phenotype) => share(phenotype, triples[phenotype]))

/** Every calendar month the range touches, each cut to the range. */
export function monthBuckets(range: MetricRange) {
  const buckets: { key: string; firstDay: string; lastDay: string }[] = []
  let [year, month] = range.firstDay.split('-').map(Number) as [number, number]
  for (;;) {
    const key = `${year}-${String(month).padStart(2, '0')}`
    if (key > range.lastDay.slice(0, 7)) break
    const end = new Date(Date.UTC(year, month, 0)).getUTCDate()
    const first = `${key}-01` < range.firstDay ? range.firstDay : `${key}-01`
    const last = `${key}-${String(end).padStart(2, '0')}`
    buckets.push({ key, firstDay: first, lastDay: last > range.lastDay ? range.lastDay : last })
    month += 1
    if (month === 13) {
      month = 1
      year += 1
    }
  }
  return buckets
}

/** One chart's series as the API gives it. */
export function amrChartFixture(
  metric: string,
  groupBy: string | null,
  range: MetricRange,
  facility: string | null,
  figures: AmrFigures,
  chartFigures: AmrChartFigures,
  facilities: Facility[],
): AmrMetricResult | null {
  const point = (key: string, label: string | null, value: AmrValue, days?: [string, string]) => ({
    key,
    label,
    firstDay: days?.[0] ?? null,
    lastDay: days?.[1] ?? null,
    value,
  })
  const base = (name: AmrMetricResult['metric'], value: AmrValue) => ({
    ...amrResult(name, range, facility, null, value),
    groupBy,
  })
  if (metric === 'amr.priority_resistance' && (groupBy === 'month' || groupBy === 'facility')) {
    const whole = { ...emptyAmrValue, phenotypes: phenotypesOf(figures.phenotypes) }
    const series =
      groupBy === 'month'
        ? monthBuckets(range).map((bucket, index) =>
            point(
              bucket.key,
              null,
              { ...emptyAmrValue, phenotypes: phenotypesOf(chartFigures.month(index, facility)) },
              [bucket.firstDay, bucket.lastDay],
            ),
          )
        : facilities
            .filter((entry) => entry.active && (facility == null || entry.code === facility))
            .map((entry) =>
              point(entry.code, entry.name, {
                ...emptyAmrValue,
                phenotypes: phenotypesOf(chartFigures.facility(entry.code)),
              }),
            )
    return { ...base('amr.priority_resistance', whole), series }
  }
  if (metric === 'amr.positivity' && groupBy === 'specimen') {
    const groups = chartFigures.specimen(facility)
    const labels = { BLOOD: 'Blood', URINE: 'Urine', OTHER: 'Other' } as const
    const all = Object.values(groups).reduce<[number, number]>(
      (sum, [n, d]) => [sum[0] + n, sum[1] + d],
      [0, 0],
    )
    return {
      ...base('amr.positivity', { ...emptyAmrValue, rate: amrRate(...all) }),
      series: (['BLOOD', 'URINE', 'OTHER'] as const).map((code) =>
        point(code, labels[code], { ...emptyAmrValue, rate: amrRate(...groups[code]) }),
      ),
    }
  }
  if (metric === 'amr.top_organisms' && groupBy === 'organism') {
    const organisms = chartFigures.organisms(facility)
    const total = organisms.reduce((sum, [, , count]) => sum + count, 0)
    return {
      ...base('amr.top_organisms', { ...emptyAmrValue, count: total }),
      series: organisms.map(([code, name, count]) =>
        point(code, name, { ...emptyAmrValue, count }),
      ),
    }
  }
  return null
}

/*
 * The antibiogram (plan S3b.13, "The metric: amr.antibiogram"), as the API answers it, from
 * the real current culture form's susceptibility hints (`x-panels`, `x-panel-exclusions`,
 * `x-urine-only`, `x-breakpoints`, `x-illustrative-panel`) and the real reference list
 * (`antibiotics.json`): every panel in the form's order, even without organisms; per panel
 * the organisms given figures, in the form's organism order (never by figure); per cell the
 * API's state rule. Synthetic figures only.
 */

/** [S, I, R] recorded for one antibiotic. */
export type Letters = [number, number, number]

/** One organism's antibiogram figures: its first isolates and its letters per antibiotic code. */
export interface AntibiogramFigure {
  /** Organism code of the culture form (`ESCHERICHIA_COLI`). */
  code: string
  firstIsolates: number
  /** Counted letters per antibiotic code; an absent code has none (NO_RESULTS). */
  letters?: Readonly<Record<string, Letters>>
}

/** What else an antibiogram answer says, beside the organisms' figures. */
export interface AntibiogramExtras {
  unpanelledFirstIsolates?: number
  excludedNonUrine?: number
  /** Default: the current form's `x-illustrative-panel` is present. */
  illustrativePanel?: boolean
  /**
   * Antibiotics recorded under an older form version and no longer on a group's panel, per
   * group code: appended after the panel's own columns, in the reference list's order.
   */
  olderAntibiotics?: Readonly<Record<string, readonly string[]>>
  /** Replace the panels' antibiotic codes, per group code (a larger panel, for the split). */
  panelAntibiotics?: Readonly<Record<string, readonly string[]>>
}

interface CulturePanelHints {
  panels: { group: string; label: AmrAntibiogramLabelPart[]; antibiotics: string[] }[]
  exclusions: Record<string, string[]>
  urineOnly: string[]
  breakpoints: string | null
  illustrative: boolean
  /** Organisms of the form, in its order: code, label, group. */
  organisms: { code: string; name: string; group: string }[]
}

/** The current culture form's susceptibility hints and organisms (from the real config). */
export function culturePanelHints(): CulturePanelHints {
  const form = configuredForms('micro').find((entry) => entry.test.code === 'culture')
  if (!form) throw new Error('micro.json has no culture test')
  const isolate = (
    form.schema as {
      properties: { isolates: { items: { properties: Record<string, Record<string, unknown>> } } }
    }
  ).properties.isolates.items.properties
  const organism = isolate.organism as {
    enum: string[]
    'x-enum-labels': Record<string, string>
    'x-enum-groups': Record<string, string>
  }
  const susceptibility = (isolate.susceptibility ?? {}) as {
    'x-panels'?: CulturePanelHints['panels']
    'x-panel-exclusions'?: Record<string, string[]>
    'x-urine-only'?: string[]
    'x-breakpoints'?: string
    'x-illustrative-panel'?: string
  }
  return {
    panels: susceptibility['x-panels'] ?? [],
    exclusions: susceptibility['x-panel-exclusions'] ?? {},
    urineOnly: susceptibility['x-urine-only'] ?? [],
    breakpoints: susceptibility['x-breakpoints'] ?? null,
    illustrative: susceptibility['x-illustrative-panel'] != null,
    organisms: organism.enum.map((code) => ({
      code,
      name: organism['x-enum-labels'][code] ?? code,
      group: organism['x-enum-groups'][code] ?? 'OTHER',
    })),
  }
}

/**
 * One cell by the API's rule (`AmrFigures.cell`): excluded, nothing tested, under the minimum,
 * or a share. Every state keeps the counts given (S, I and R, and `tested` their sum); only a
 * PERCENT cell has a share.
 */
export function antibiogramCell(
  antibiotic: string,
  letters: Letters | undefined,
  excluded: boolean,
  minimumTested = 30,
): AmrAntibiogramCell {
  const [susceptible, intermediate, resistant] = letters ?? [0, 0, 0]
  const tested = susceptible + intermediate + resistant
  // As AmrFigures.cell: an exclusion keeps its recorded counts and only has no share.
  const state = excluded
    ? 'NOT_ON_PANEL'
    : tested === 0
      ? 'NO_RESULTS'
      : tested < minimumTested
        ? 'TOO_FEW_ISOLATES'
        : 'PERCENT'
  return {
    antibiotic,
    state,
    tested,
    susceptible,
    intermediate,
    resistant,
    susceptibleShare: state === 'PERCENT' ? susceptible / tested : null,
  }
}

/** `GET /metrics/amr.antibiogram` for the given organisms' figures (any order given). */
export function amrAntibiogramFixture(
  range: MetricRange,
  facility: string | null,
  figures: readonly AntibiogramFigure[],
  extras: AntibiogramExtras = {},
): AmrAntibiogramResult {
  const hints = culturePanelHints()
  const reference = configuredAntibiotics()
  const referenceOrder = reference.antibiotics.map((entry) => entry.code)
  const column = (code: string): AmrAntibiogramAntibiotic => {
    const entry = reference.antibiotics.find((candidate) => candidate.code === code)
    if (!entry) throw new Error(`${code} is not on the antibiotic reference list`)
    return {
      code,
      name: entry.name,
      awareGroup: entry.awareGroup,
      urineOnly: hints.urineOnly.includes(code),
    }
  }
  return {
    metric: 'amr.antibiogram',
    department: 'micro',
    range,
    facility,
    minimumTested: 30,
    breakpoints: hints.breakpoints,
    awareEdition: reference.edition,
    illustrativePanel: extras.illustrativePanel ?? hints.illustrative,
    unpanelledFirstIsolates: extras.unpanelledFirstIsolates ?? 0,
    excludedNonUrine: extras.excludedNonUrine ?? 0,
    panels: hints.panels.map((panel) => {
      const own = extras.panelAntibiotics?.[panel.group] ?? panel.antibiotics
      const older = [...(extras.olderAntibiotics?.[panel.group] ?? [])].sort(
        (a, b) => referenceOrder.indexOf(a) - referenceOrder.indexOf(b),
      )
      const codes = [...own, ...older]
      return {
        group: panel.group,
        label: panel.label.map((part) => part.text).join(''),
        labelParts: panel.label,
        antibiotics: codes.map(column),
        organisms: hints.organisms
          .filter((organism) => organism.group === panel.group)
          .flatMap((organism) => {
            const figure = figures.find((entry) => entry.code === organism.code)
            if (!figure || figure.firstIsolates <= 0) return []
            const excluded = hints.exclusions[organism.code] ?? []
            return [
              {
                code: organism.code,
                name: organism.name,
                firstIsolates: figure.firstIsolates,
                cells: codes.map((code) =>
                  antibiogramCell(code, figure.letters?.[code], excluded.includes(code)),
                ),
              },
            ]
          }),
      }
    }),
  }
}

/**
 * National (the organisms of DEFAULT_ORGANISM_COUNTS, so first isolates equal the table's
 * "All specimens"): *E. coli* with shares, two cells under 30 and no FOS result; *K.
 * pneumoniae*, *S. aureus* and *Salmonella* under 30 everywhere, with the exclusions
 * (`NOT_ON_PANEL`); two first isolates of organisms without a panel. One facility: *E. coli*
 * and *K. pneumoniae*, too few everywhere. The other groups have no organisms.
 */
export const DEFAULT_ANTIBIOGRAM_FIGURES = (facility: string | null): AntibiogramFigure[] =>
  facility == null
    ? [
        {
          code: 'ESCHERICHIA_COLI',
          firstIsolates: 40,
          letters: {
            AMP: [15, 1, 20],
            CXM: [30, 1, 6],
            CAZ: [36, 0, 2],
            IPM: [38, 0, 0],
            GEN: [33, 1, 4],
            AMK: [37, 0, 0],
            CIP: [26, 2, 10],
            NOR: [18, 0, 8],
            SXT: [22, 1, 15],
            NIT: [24, 0, 1],
          },
        },
        {
          code: 'KLEBSIELLA_PNEUMONIAE',
          firstIsolates: 22,
          letters: {
            CXM: [17, 0, 4],
            CAZ: [19, 0, 2],
            IPM: [21, 0, 0],
            GEN: [18, 0, 3],
            AMK: [21, 0, 0],
            CIP: [16, 1, 4],
            NOR: [8, 0, 3],
            SXT: [15, 1, 5],
            NIT: [7, 1, 4],
          },
        },
        {
          code: 'STAPHYLOCOCCUS_AUREUS',
          firstIsolates: 9,
          letters: {
            OXA: [6, 0, 3],
            CIP: [7, 0, 2],
            SXT: [9, 0, 0],
            ERY: [6, 1, 2],
            CLI: [8, 0, 1],
            VAN: [9, 0, 0],
          },
        },
        {
          code: 'SALMONELLA_SPP',
          firstIsolates: 3,
          letters: { AMP: [3, 0, 0], CAZ: [3, 0, 0], CIP: [2, 1, 0], SXT: [3, 0, 0] },
        },
      ]
    : [
        {
          code: 'ESCHERICHIA_COLI',
          firstIsolates: 4,
          letters: {
            AMP: [2, 0, 2],
            CXM: [3, 0, 1],
            IPM: [4, 0, 0],
            CIP: [3, 0, 1],
            NIT: [3, 0, 0],
          },
        },
        { code: 'KLEBSIELLA_PNEUMONIAE', firstIsolates: 2, letters: { CXM: [1, 0, 1] } },
      ]

/** The default answer: national with two unpanelled first isolates; a facility with none. */
export function defaultAntibiogram(range: MetricRange, facility: string | null) {
  return amrAntibiogramFixture(range, facility, DEFAULT_ANTIBIOGRAM_FIGURES(facility), {
    unpanelledFirstIsolates: facility == null ? 2 : 0,
  })
}

type Answer = Response | Promise<Response>

export interface AmrBackendOptions {
  me: Me
  now: Date
  /** Figures per facility code (null: every facility). Default: national, else one facility's. */
  figures?: (facility: string | null) => AmrFigures
  /** The facility list (default: the config's); unknown or inactive codes are 404 on the dashboard. */
  facilities?: Facility[]
  /** Answer the dashboard request yourself (errors, holds); return undefined for the default. */
  dashboard?: (request: Request) => Answer | undefined
  /** Answer `GET /facilities` yourself; return undefined for the default. */
  facilityList?: (request: Request) => Answer | undefined
  /** The figures behind the charts (S3b.9c); default DEFAULT_CHART_FIGURES. */
  chartFigures?: Partial<AmrChartFigures>
  /** Answer a chart's `GET /metrics/amr.*` yourself (errors, holds); undefined for the default. */
  chart?: (request: Request, metric: string, groupBy: string | null) => Answer | undefined
  /**
   * Answer `GET /exports/{format}` yourself (errors, holds) once access is checked; return
   * undefined for the default (S3b.12).
   */
  exports?: (request: Request) => Answer | undefined
  /**
   * The antibiogram's answer for a range and facility once access and the facility are
   * checked (S3b.13); default `defaultAntibiogram`. Errors and holds go through `chart`.
   */
  antibiogram?: (range: MetricRange, facility: string | null) => AmrAntibiogramResult
}

/** The culture export's header row (S3b.12, CultureColumn), for the fake file's body. */
export const CULTURE_EXPORT_HEADER =
  'Row,Facility code,Facility,Specimen,Culture result,Received,Entered,Sex,' +
  'Isolate 1 organism,Isolate 1 screen complete,Isolate 1 phenotypes,' +
  'Isolate 2 organism,Isolate 2 screen complete,Isolate 2 phenotypes,' +
  'Isolate 3 organism,Isolate 3 screen complete,Isolate 3 phenotypes,Synthetic'

const defaultFigures = (facility: string | null) =>
  facility == null ? NATIONAL_FIGURES : FACILITY_FIGURES

export function stubAmrBackend(options: AmrBackendOptions) {
  const figuresFor = options.figures ?? defaultFigures
  const facilities = options.facilities ?? configuredFacilities()
  return stubFetch(async (request) => {
    const url = new URL(request.url)
    const path = url.pathname
    if (!request.headers.get('Authorization'))
      return jsonResponse(401, problem(401, 'Unauthorized'))
    const { me } = options
    if (path === '/api/v1/me') return jsonResponse(200, me)
    const sees = (code: string) => me.departments.some((department) => department.code === code)

    if (path === '/api/v1/facilities') {
      const custom = options.facilityList?.(request)
      if (custom) return custom
      return jsonResponse(
        200,
        facilities.filter((facility) => facility.active),
      )
    }

    const tests = /^\/api\/v1\/departments\/([^/]+)\/tests$/.exec(path)
    if (tests) {
      const code = decodeURIComponent(tests[1]!)
      if (!sees(code)) return jsonResponse(404, problem(404, 'Not Found'))
      return jsonResponse(
        200,
        configuredForms(code).map((form) => form.test),
      )
    }

    const dashboard = /^\/api\/v1\/departments\/([^/]+)\/dashboard$/.exec(path)
    if (dashboard) {
      const code = decodeURIComponent(dashboard[1]!)
      // Access first, then the facility (S3b.9a): no facility probing without access.
      if (!sees(code) || code !== 'micro') return jsonResponse(404, problem(404, 'Not Found'))
      const custom = options.dashboard?.(request)
      if (custom) return custom
      const facility = url.searchParams.get('facility')
      if (
        facility != null &&
        !facilities.some((entry) => entry.code === facility && entry.active)
      ) {
        return jsonResponse(404, problem(404, 'Not Found'))
      }
      const params: PeriodParams = {
        range: (url.searchParams.get('range') as PeriodParams['range'] | null) ?? undefined,
        from: url.searchParams.get('from') ?? undefined,
        to: url.searchParams.get('to') ?? undefined,
      }
      const { range, previousRange } = periods(params, options.now)
      return jsonResponse(
        200,
        amrDashboardFixture(range, previousRange, facility, figuresFor(facility)),
      )
    }

    const exportFile = /^\/api\/v1\/exports\/([^/]+)$/.exec(path)
    if (exportFile) {
      /*
       * The API's order (S3b.12): field errors, then the department, then EXPORT
       * there (403), and only then the facility, so a caller without access
       * cannot probe facility codes. A blank facility means all facilities.
       */
      const code = url.searchParams.get('department') ?? ''
      const facility = url.searchParams.get('facility')?.trim() || null
      if (facility != null && facility.length > 64) {
        return jsonResponse(
          400,
          problem(400, 'Bad Request', { errors: [{ field: 'facility', message: 'is too long' }] }),
        )
      }
      if (!sees(code)) return jsonResponse(404, problem(404, 'Not Found'))
      const permitted = me.departments.some(
        (department) => department.code === code && department.permissions.includes('EXPORT'),
      )
      if (!permitted) return jsonResponse(403, problem(403, 'Forbidden'))
      const custom = options.exports?.(request)
      if (custom) return custom
      if (
        facility != null &&
        !facilities.some((entry) => entry.code === facility && entry.active)
      ) {
        return jsonResponse(404, problem(404, 'Not Found', { detail: 'Facility not found.' }))
      }
      const format = exportFile[1] as keyof typeof EXPORT_CONTENT_TYPES
      if (!(format in EXPORT_CONTENT_TYPES)) return jsonResponse(404, problem(404, 'Not Found'))
      const params: PeriodParams = {
        range: (url.searchParams.get('range') as PeriodParams['range'] | null) ?? undefined,
        from: url.searchParams.get('from') ?? undefined,
        to: url.searchParams.get('to') ?? undefined,
      }
      const { range } = periods(params, options.now)
      const scope = facility ?? 'all-facilities'
      return new Response(fakeExportBody(format, `${CULTURE_EXPORT_HEADER}\r\n`), {
        status: 200,
        headers: {
          'Content-Type': EXPORT_CONTENT_TYPES[format],
          'Content-Disposition': `attachment; filename="${code}-${scope}-${range.firstDay}-${range.lastDay}.${format}"`,
          'Cache-Control': 'no-store',
        },
      })
    }

    const metric = /^\/api\/v1\/metrics\/(amr\.[a-z_]+)$/.exec(path)
    if (metric) {
      const name = metric[1]!
      const department = url.searchParams.get('department')
      // Access first (403 without the dashboard permission there), then the facility.
      if (department !== 'micro') return jsonResponse(400, problem(400, 'Bad Request'))
      if (!sees('micro')) return jsonResponse(403, problem(403, 'Forbidden'))
      const groupBy = url.searchParams.get('groupBy')
      const custom = options.chart?.(request, name, groupBy)
      if (custom) return custom
      const facility = url.searchParams.get('facility')
      if (
        facility != null &&
        !facilities.some((entry) => entry.code === facility && entry.active)
      ) {
        return jsonResponse(404, problem(404, 'Not Found'))
      }
      const params: PeriodParams = {
        range: (url.searchParams.get('range') as PeriodParams['range'] | null) ?? undefined,
        from: url.searchParams.get('from') ?? undefined,
        to: url.searchParams.get('to') ?? undefined,
      }
      const { range } = periods(params, options.now)
      if (name === 'amr.organisms') {
        // No groupBy and no specimen: every specimen group always (plan S3b.15).
        if (groupBy != null) return jsonResponse(400, problem(400, 'Bad Request'))
        const organismCounts = options.chartFigures?.organismCounts ?? DEFAULT_ORGANISM_COUNTS
        return jsonResponse(200, amrOrganismsFixture(range, facility, organismCounts(facility)))
      }
      if (name === 'amr.antibiogram') {
        // No groupBy and no specimen: one answer per range and facility (plan S3b.13).
        if (groupBy != null || url.searchParams.has('specimen')) {
          return jsonResponse(400, problem(400, 'Bad Request'))
        }
        return jsonResponse(200, (options.antibiogram ?? defaultAntibiogram)(range, facility))
      }
      const body = amrChartFixture(
        name,
        groupBy,
        range,
        facility,
        figuresFor(facility),
        { ...DEFAULT_CHART_FIGURES, ...options.chartFigures },
        facilities,
      )
      return body ? jsonResponse(200, body) : jsonResponse(400, problem(400, 'Bad Request'))
    }
    return jsonResponse(404, problem(404, 'Not Found'))
  })
}
