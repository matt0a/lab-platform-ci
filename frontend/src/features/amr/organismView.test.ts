import type { LineSeriesOption } from 'echarts/charts'
import { describe, expect, it } from 'vitest'

import type { AmrSpecimenCounts } from '@/api/amr'
import { CHART_PALETTE } from '@/components/charts/chartTokens'
import { amrOrganismsFixture, counts, type OrganismFigure } from '@/test/amrBackend'
import { metricRange } from '@/test/dashboardBackend'

import {
  canDrawTrend,
  fewOrganismsNote,
  hasZeroUnderAll,
  NEEDS_THREE_MONTHS,
  ORGANISM_COUNTS_NOTE,
  ORGANISM_SYMBOLS,
  organismCountsLine,
  organismTableEmptyText,
  organismTableRows,
  organismTrendEmptyText,
  organismTrendSpec,
  organismTrendTitle,
  PART_MONTH_NOTE,
  sortOrganismRows,
  SPECIMEN_TABS,
  trendOrganisms,
  ZERO_UNDER_ALL,
} from './organismView'

/*
 * The organisms table and the organisms-over-time chart (plan S3b.15) from
 * `amr.organisms` answers: which rows are listed, the counts line, the empty
 * texts, and the chart's series, part months, tooltip and data table.
 * Synthetic figures only.
 */

/** 90 days ending 18 Nov 2026: 21 Aug (part) – 18 Nov (part), four months. */
const NINETY = metricRange('2026-08-21', '2026-11-18', '90d')
/** 30 days: 20 Oct – 18 Nov, two months. */
const THIRTY = metricRange('2026-10-20', '2026-11-18', '30d')
const RANGE_TEXT = '21 Aug – 18 Nov 2026'

const ZERO = counts(0, 0, 0, 0)

/** Five organisms with distinct counts per specimen and per month. */
const FIVE: OrganismFigure[] = [
  {
    code: 'ESCHERICHIA_COLI',
    name: 'Escherichia coli',
    total: counts(40, 12, 26, 4),
    byMonth: (index) => counts(10 + index, 3, 6 + index, 1),
  },
  {
    code: 'KLEBSIELLA_PNEUMONIAE',
    name: 'Klebsiella pneumoniae',
    total: counts(22, 8, 12, 3),
    byMonth: (index) => counts(5 + index, 2, 3, 1),
  },
  {
    code: 'STAPHYLOCOCCUS_AUREUS',
    name: 'Staphylococcus aureus',
    total: counts(9, 5, 0, 4),
    byMonth: (index) => counts(index === 0 ? 0 : 2, 1, 0, 1),
  },
  {
    code: 'SALMONELLA_SPP',
    name: 'Salmonella species',
    total: counts(3, 3, 0, 0),
    byMonth: (index) => counts(index === 1 ? 1 : 0, index === 1 ? 1 : 0, 0, 0),
  },
  {
    code: 'COAG_NEG_STAPHYLOCOCCI',
    name: 'Coagulase-negative staphylococci',
    total: counts(2, 2, 0, 0),
    byMonth: () => counts(1, 1, 0, 0),
  },
  {
    code: 'ENTEROCOCCUS_FAECALIS',
    name: 'Enterococcus faecalis',
    total: counts(1, 0, 1, 0),
    byMonth: () => ZERO,
  },
]

const answer = (figures: OrganismFigure[], range = NINETY, facility: string | null = null) =>
  amrOrganismsFixture(range, facility, figures)

const series = (spec: ReturnType<typeof organismTrendSpec>) =>
  spec.option.series as LineSeriesOption[]

describe('the top-organisms table', () => {
  it('lists the API’s counts in its order, with the counts line from the totals', () => {
    const result = answer(FIVE)
    expect(organismTableRows(result)).toEqual([
      { code: 'ESCHERICHIA_COLI', name: 'Escherichia coli', all: 40, blood: 12, urine: 26 },
      {
        code: 'KLEBSIELLA_PNEUMONIAE',
        name: 'Klebsiella pneumoniae',
        all: 22,
        blood: 8,
        urine: 12,
      },
      { code: 'STAPHYLOCOCCUS_AUREUS', name: 'Staphylococcus aureus', all: 9, blood: 5, urine: 0 },
      { code: 'SALMONELLA_SPP', name: 'Salmonella species', all: 3, blood: 3, urine: 0 },
      {
        code: 'COAG_NEG_STAPHYLOCOCCI',
        name: 'Coagulase-negative staphylococci',
        all: 2,
        blood: 2,
        urine: 0,
      },
      { code: 'ENTEROCOCCUS_FAECALIS', name: 'Enterococcus faecalis', all: 1, blood: 0, urine: 1 },
    ])
    expect(organismCountsLine(result)).toBe(
      '77 first isolates of 6 organisms across all specimens; blood 30, urine 39, other specimens 11.',
    )
    expect(ORGANISM_COUNTS_NOTE).toBe(
      'Each patient’s first isolate of an organism in the period. Blood, urine and other specimens are each counted on their own, so together they can be more than all specimens.',
    )
    expect(hasZeroUnderAll(organismTableRows(result))).toBe(false)
  })

  it('uses the singular for one first isolate of one organism, and groups thousands', () => {
    const one = answer([{ code: 'A', name: 'Escherichia coli', total: counts(1, 1, 0, 0) }])
    expect(organismCountsLine(one)).toBe(
      '1 first isolate of 1 organism across all specimens; blood 1, urine 0, other specimens 0.',
    )
    const many = answer([
      { code: 'A', name: 'Escherichia coli', total: counts(1234, 300, 700, 234) },
    ])
    expect(organismCountsLine(many)).toBe(
      '1,234 first isolates of 1 organism across all specimens; blood 300, urine 700, other specimens 234.',
    )
  })

  it('sorts every column, ties by name, and keeps the API’s order for all specimens, most first', () => {
    const rows = organismTableRows(answer(FIVE))
    expect(sortOrganismRows(rows, 'all', 'descending')).toEqual(rows)
    expect(sortOrganismRows(rows, 'urine', 'descending').map((row) => row.name)).toEqual([
      'Escherichia coli',
      'Klebsiella pneumoniae',
      'Enterococcus faecalis',
      // Ties at 0, by name.
      'Coagulase-negative staphylococci',
      'Salmonella species',
      'Staphylococcus aureus',
    ])
    expect(sortOrganismRows(rows, 'blood', 'ascending').map((row) => row.blood)).toEqual([
      0, 2, 3, 5, 8, 12,
    ])
    expect(sortOrganismRows(rows, 'name', 'ascending')[0]!.name).toBe(
      'Coagulase-negative staphylococci',
    )
  })

  it('lists no organism counted only under other specimens, which stays in the counts line', () => {
    const result = answer(
      [
        { code: 'A', name: 'Escherichia coli', total: counts(3, 1, 2, 0) },
        { code: 'B', name: 'Proteus mirabilis', total: counts(0, 0, 0, 2) },
      ],
      NINETY,
      'DEMO-A',
    )
    const rows = organismTableRows(result)
    expect(rows.map((row) => row.code)).toEqual(['A'])
    for (const direction of ['ascending', 'descending'] as const) {
      for (const key of ['name', 'all', 'blood', 'urine'] as const) {
        expect(sortOrganismRows(rows, key, direction).map((row) => row.code)).toEqual(['A'])
      }
    }
    expect(organismCountsLine(result)).toContain('other specimens 2.')
    // The listed rows' columns add up to the counts line's figures.
    const sum = (key: 'all' | 'blood' | 'urine') => rows.reduce((total, row) => total + row[key], 0)
    expect([sum('all'), sum('blood'), sum('urine')]).toEqual([
      result.total.all,
      result.total.blood,
      result.total.urine,
    ])
  })

  it('shows the C case as no row and the table’s empty text (a month count, a period of zeros)', () => {
    const result = answer(
      [
        {
          code: 'ESCHERICHIA_COLI',
          name: 'Escherichia coli',
          total: ZERO,
          byMonth: (index) => (index === 2 ? counts(1, 0, 1, 0) : ZERO),
        },
      ],
      NINETY,
      'C',
    )
    expect(result.organisms).toHaveLength(1)
    expect(organismTableRows(result)).toEqual([])
    expect(organismTableEmptyText(result, RANGE_TEXT)).toBe(
      'No organisms isolated in 21 Aug – 18 Nov 2026. Choose another time range or facility.',
    )
    // The chart does not draw it either: its period count is 0 on every tab.
    expect(trendOrganisms(result, 'all')).toEqual([])
    expect(canDrawTrend(result, 'urine')).toBe(false)
    expect(organismTrendEmptyText(result, 'all', RANGE_TEXT)).toBe(
      organismTableEmptyText(result, RANGE_TEXT),
    )
  })

  it('says how many first isolates other specimens hold when only they have any', () => {
    const one = answer(
      [{ code: 'A', name: 'Proteus mirabilis', total: counts(0, 0, 0, 1) }],
      NINETY,
      'B',
    )
    expect(organismTableRows(one)).toEqual([])
    expect(organismTableEmptyText(one, RANGE_TEXT)).toBe(
      'No first isolates across all specimens, from blood or from urine in 21 Aug – 18 Nov 2026; other specimens: 1 first isolate. Choose another time range or facility.',
    )
    const two = answer(
      [{ code: 'A', name: 'Proteus mirabilis', total: counts(0, 0, 0, 2) }],
      NINETY,
      'B',
    )
    expect(organismTableEmptyText(two, '17 Nov 2026')).toBe(
      'No first isolates across all specimens, from blood or from urine on 17 Nov 2026; other specimens: 2 first isolates. Choose another time range or facility.',
    )
  })

  it('keeps the national empty text as it was', () => {
    const none = answer([])
    expect(organismTableEmptyText(none, RANGE_TEXT)).toBe(
      'No organisms isolated in 21 Aug – 18 Nov 2026. Choose another time range.',
    )
  })

  it('lists the B case with 0 under All specimens and explains it', () => {
    const result = answer(
      [{ code: 'ESCHERICHIA_COLI', name: 'Escherichia coli', total: counts(0, 1, 0, 0) }],
      NINETY,
      'B',
    )
    const rows = organismTableRows(result)
    expect(rows).toEqual([
      { code: 'ESCHERICHIA_COLI', name: 'Escherichia coli', all: 0, blood: 1, urine: 0 },
    ])
    expect(organismCountsLine(result)).toBe(
      '0 first isolates of 0 organisms across all specimens; blood 1, urine 0, other specimens 0.',
    )
    expect(hasZeroUnderAll(rows)).toBe(true)
    expect(ZERO_UNDER_ALL).toBe(
      'A 0 under All specimens means those patients’ first isolate of the organism was at another facility.',
    )
    // The All specimens tab has nothing to draw; the Blood tab draws E. coli.
    expect(canDrawTrend(result, 'all')).toBe(false)
    expect(organismTrendEmptyText(result, 'all', RANGE_TEXT)).toBe(
      'No organism’s first isolate across all specimens was at this facility in 21 Aug – 18 Nov 2026. Choose the Blood or Urine tab.',
    )
    expect(canDrawTrend(result, 'blood')).toBe(true)
    expect(trendOrganisms(result, 'blood').map((organism) => organism.code)).toEqual([
      'ESCHERICHIA_COLI',
    ])
  })
})

describe('the organisms-over-time chart', () => {
  it('names the tabs and the title', () => {
    expect(SPECIMEN_TABS.map((tab) => tab.label)).toEqual(['All specimens', 'Blood', 'Urine'])
    expect(organismTrendTitle('all', 'all facilities')).toBe(
      'Organisms by month, all specimens, all facilities',
    )
    expect(organismTrendTitle('blood', 'DEMO-A')).toBe('Organisms by month, blood, DEMO-A')
    expect(organismTrendTitle('urine', 'all facilities')).toBe(
      'Organisms by month, urine, all facilities',
    )
  })

  it('draws the API’s top five in rank order, palette 1 to 5, each with its own marker shape', () => {
    const spec = organismTrendSpec(answer(FIVE), 'all')
    const solids = series(spec).filter((entry) => String(entry.id).endsWith(':solid'))
    expect(solids.map((entry) => entry.name)).toEqual([
      'Escherichia coli',
      'Klebsiella pneumoniae',
      'Staphylococcus aureus',
      'Salmonella species',
      'Coagulase-negative staphylococci',
    ])
    expect(solids.map((entry) => entry.color)).toEqual(CHART_PALETTE.slice(0, 5))
    expect(solids.map((entry) => entry.symbol)).toEqual([
      'circle',
      'rect',
      'triangle',
      'diamond',
      'triangle',
    ])
    expect(ORGANISM_SYMBOLS).toHaveLength(5)
    // The fifth is the triangle upside down (centred, unlike ECharts' tip-anchored `arrow`), on
    // all three of its series so its hollow form and its legend icon turn too; ranks 1 to 4
    // carry no rotation.
    expect(series(spec).map((entry) => [entry.id, entry.symbolRotate])).toEqual(
      series(spec).map((entry) => [
        entry.id,
        String(entry.id).startsWith('COAG_NEG_STAPHYLOCOCCI:') ? 180 : undefined,
      ]),
    )
    expect(solids[4]!.symbolRotate).toBe(180)
    for (const entry of solids.slice(0, 4)) expect(entry).not.toHaveProperty('symbolRotate')
    // The legend: one item per organism; the first series of each name is the solid one.
    expect((spec.option.legend as { data: string[] }).data).toEqual(solids.map((e) => e.name))
    const firstOfName = new Map<string, LineSeriesOption>()
    for (const entry of series(spec)) {
      if (!firstOfName.has(String(entry.name))) firstOfName.set(String(entry.name), entry)
    }
    for (const entry of firstOfName.values()) {
      expect(entry.lineStyle?.type).toBe('solid')
    }
    expect((spec.option.legend as { selectedMode: boolean }).selectedMode).toBe(false)
  })

  it('ranks by the chosen specimen and draws its month counts, zeros as 0', () => {
    const result = answer(FIVE)
    const blood = organismTrendSpec(result, 'blood')
    expect(trendOrganisms(result, 'blood').map((organism) => organism.code)).toEqual([
      'ESCHERICHIA_COLI',
      'KLEBSIELLA_PNEUMONIAE',
      'STAPHYLOCOCCUS_AUREUS',
      'SALMONELLA_SPP',
      'COAG_NEG_STAPHYLOCOCCI',
    ])
    const salmonella = series(blood).find((entry) => entry.id === 'SALMONELLA_SPP:solid')!
    // Aug and Nov are part months (null in the solid series); Sep 1, Oct 0.
    expect(salmonella.data).toEqual([null, 1, 0, null])
    const urine = organismTrendSpec(result, 'urine')
    expect(trendOrganisms(result, 'urine').map((organism) => organism.code)).toEqual([
      'ESCHERICHIA_COLI',
      'KLEBSIELLA_PNEUMONIAE',
      'ENTEROCOCCUS_FAECALIS',
    ])
    // Enterococcus has a period count in urine but none by month: drawn as zeros.
    const enterococcus = series(urine).find((entry) => entry.id === 'ENTEROCOCCUS_FAECALIS:solid')
    expect(enterococcus?.data).toEqual([null, 0, 0, null])
    expect(urine.notes).toEqual(['Only 3 organisms were isolated from urine in the period.'])
  })

  it('draws part months hollow and dashed in leading and trailing series, never over a solid segment', () => {
    // 26 Aug – 23 Nov 2026: Aug and Nov are part months; Sep to Oct is solid only.
    const range = metricRange('2026-08-26', '2026-11-23', null)
    const spec = organismTrendSpec(answer(FIVE, range), 'all')
    const ofEColi = series(spec).filter((entry) => entry.name === 'Escherichia coli')
    expect(ofEColi.map((entry) => entry.id)).toEqual([
      'ESCHERICHIA_COLI:solid',
      'ESCHERICHIA_COLI:leading',
      'ESCHERICHIA_COLI:trailing',
    ])
    const [solid, leading, trailing] = ofEColi as [
      LineSeriesOption,
      LineSeriesOption,
      LineSeriesOption,
    ]
    expect(solid.data).toEqual([null, 11, 12, null])
    expect(solid.lineStyle?.type).toBe('solid')
    expect(solid.symbol).toBe('circle')
    expect(leading.data).toEqual([
      { value: 10, symbol: 'emptyCircle' },
      { value: 11, symbol: 'none' },
      null,
      null,
    ])
    expect(trailing.data).toEqual([
      null,
      null,
      { value: 12, symbol: 'none' },
      { value: 13, symbol: 'emptyCircle' },
    ])
    expect(leading.lineStyle?.type).toBe('dashed')
    expect(trailing.lineStyle?.type).toBe('dashed')
    // Every shape has its hollow form.
    const hollowSymbols = series(spec)
      .filter((entry) => String(entry.id).endsWith(':leading'))
      .map((entry) => (entry.data as { symbol: string }[])[0]!.symbol)
    expect(hollowSymbols).toEqual([
      'emptyCircle',
      'emptyRect',
      'emptyTriangle',
      'emptyDiamond',
      'emptyTriangle',
    ])
    // The fifth organism's three series turn its markers upside down, hollow ones included;
    // the neighbour rule ('none') holds for every rank.
    const fifth = series(spec).filter((entry) => entry.name === 'Coagulase-negative staphylococci')
    expect(fifth.map((entry) => [entry.id, entry.symbol, entry.symbolRotate])).toEqual([
      ['COAG_NEG_STAPHYLOCOCCI:solid', 'triangle', 180],
      ['COAG_NEG_STAPHYLOCOCCI:leading', 'triangle', 180],
      ['COAG_NEG_STAPHYLOCOCCI:trailing', 'triangle', 180],
    ])
    expect((fifth[1]!.data as ({ symbol: string } | null)[]).map((point) => point?.symbol)).toEqual(
      ['emptyTriangle', 'none', undefined, undefined],
    )
    expect((fifth[2]!.data as ({ symbol: string } | null)[]).map((point) => point?.symbol)).toEqual(
      [undefined, undefined, 'none', 'emptyTriangle'],
    )
    for (const entry of series(spec).filter((e) => e.name !== 'Coagulase-negative staphylococci')) {
      expect(entry, String(entry.id)).not.toHaveProperty('symbolRotate')
    }
    expect(spec.footnotes).toEqual([PART_MONTH_NOTE])
    expect(PART_MONTH_NOTE).toBe(
      'Part months cover fewer days, and the latest days can still rise as cultures are finished.',
    )
  })

  it('meets the two dashed series at the middle month of a three-month range', () => {
    const range = metricRange('2026-09-20', '2026-11-18', null)
    const spec = organismTrendSpec(answer(FIVE, range), 'all')
    const [solid, leading, trailing] = series(spec).filter(
      (entry) => entry.name === 'Escherichia coli',
    ) as [LineSeriesOption, LineSeriesOption, LineSeriesOption]
    expect(solid.data).toEqual([null, 11, null])
    expect(leading.data).toEqual([
      { value: 10, symbol: 'emptyCircle' },
      { value: 11, symbol: 'none' },
      null,
    ])
    expect(trailing.data).toEqual([
      null,
      { value: 11, symbol: 'none' },
      { value: 12, symbol: 'emptyCircle' },
    ])
  })

  it('has no leading series when only the last month is a part month', () => {
    const range = metricRange('2026-09-01', '2026-11-18', null)
    const ids = series(organismTrendSpec(answer(FIVE, range), 'all'))
      .filter((entry) => entry.name === 'Escherichia coli')
      .map((entry) => entry.id)
    expect(ids).toEqual(['ESCHERICHIA_COLI:solid', 'ESCHERICHIA_COLI:trailing'])
  })

  it('draws whole months solid with filled markers only', () => {
    const range = metricRange('2026-08-01', '2026-10-31', null)
    const spec = organismTrendSpec(answer(FIVE, range), 'all')
    expect(series(spec).every((entry) => entry.lineStyle?.type === 'solid')).toBe(true)
    expect(series(spec)).toHaveLength(5)
    expect(JSON.stringify(spec.option.series)).not.toMatch(/empty/)
    // The footnote is fixed, whatever the range.
    expect(spec.footnotes).toEqual([PART_MONTH_NOTE])
  })

  it('names the axes and months, and lists each organism once in the tooltip and table', () => {
    const spec = organismTrendSpec(answer(FIVE), 'all')
    const xAxis = spec.option.xAxis as { name: string; data: string[] }
    expect(xAxis.name).toBe('Month')
    expect(xAxis.data).toEqual(['21–31 Aug\n2026', 'Sep\n2026', 'Oct\n2026', '1–18 Nov\n2026'])
    expect((spec.option.yAxis as { name: string }).name).toBe('First isolates (count)')

    const tooltip = spec.option.tooltip as { formatter: (params: unknown) => string }
    const html = tooltip.formatter([{ dataIndex: 3 }])
    expect(html).toBe(
      '<div style="font-weight:600">1–18 Nov 2026 (part month)</div>' +
        '<div>Escherichia coli: 13 first isolates</div>' +
        '<div>Klebsiella pneumoniae: 8 first isolates</div>' +
        '<div>Staphylococcus aureus: 2 first isolates</div>' +
        '<div>Salmonella species: 0 first isolates</div>' +
        '<div>Coagulase-negative staphylococci: 1 first isolate</div>',
    )

    expect(spec.table.columns.map((column) => column.label)).toEqual([
      'Month',
      'Escherichia coli',
      'Klebsiella pneumoniae',
      'Staphylococcus aureus',
      'Salmonella species',
      'Coagulase-negative staphylococci',
    ])
    // Every header may wrap, so the table fits 1366×768 without scrolling sideways (UI review).
    expect(spec.table.columns.map((column) => column.wrapHeader)).toEqual([
      true,
      true,
      true,
      true,
      true,
      true,
    ])
    expect(spec.table.columns.map((column) => column.numeric ?? false)).toEqual([
      false,
      true,
      true,
      true,
      true,
      true,
    ])
    expect(spec.table.rows).toEqual([
      ['21–31 Aug 2026 (part month)', '10', '5', '0', '0', '1'],
      ['Sep 2026', '11', '6', '2', '1', '1'],
      ['Oct 2026', '12', '7', '2', '0', '1'],
      ['1–18 Nov 2026 (part month)', '13', '8', '2', '0', '1'],
    ])
  })

  it('reserves one note line, empty with five organisms, “Only N …” with fewer', () => {
    const five = organismTrendSpec(answer(FIVE), 'all')
    expect(five.notes).toEqual([])
    expect(five.reservedNoteLines).toBe(1)
    const one = answer([{ code: 'A', name: 'Escherichia coli', total: counts(3, 2, 1, 0) }])
    expect(organismTrendSpec(one, 'blood').notes).toEqual([
      'Only 1 organism was isolated from blood in the period.',
    ])
    expect(organismTrendSpec(one, 'blood').reservedNoteLines).toBe(1)
    expect(fewOrganismsNote(3, 'blood')).toBe(
      'Only 3 organisms were isolated from blood in the period.',
    )
    expect(fewOrganismsNote(4, 'all')).toBe(
      'Only 4 organisms were isolated across all specimens in the period.',
    )
    expect(fewOrganismsNote(5, 'all')).toBeNull()
  })

  it('needs three calendar months: two give the three-month text, 90 days draws', () => {
    const short = answer(FIVE, THIRTY)
    expect(short.months).toHaveLength(2)
    expect(canDrawTrend(short, 'all')).toBe(false)
    expect(organismTrendEmptyText(short, 'all', '20 Oct – 18 Nov 2026')).toBe(NEEDS_THREE_MONTHS)
    expect(NEEDS_THREE_MONTHS).toBe(
      'A trend needs at least three calendar months. Choose 90 days or longer.',
    )
    expect(canDrawTrend(answer(FIVE), 'all')).toBe(true)
  })

  it('decides the empty text from the tab’s top five, never from the month totals', () => {
    // Month totals above 0 for blood, but no blood isolate counted over the period.
    const monthOnly: AmrSpecimenCounts = counts(1, 1, 0, 0)
    const result = answer(
      [
        {
          code: 'A',
          name: 'Escherichia coli',
          total: counts(2, 0, 2, 0),
          byMonth: () => monthOnly,
        },
      ],
      NINETY,
      'DEMO-A',
    )
    expect(result.months.every((month) => month.total.blood > 0)).toBe(true)
    expect(canDrawTrend(result, 'blood')).toBe(false)
    expect(organismTrendEmptyText(result, 'blood', RANGE_TEXT)).toBe(
      'No first isolates from blood in 21 Aug – 18 Nov 2026. Choose another time range or facility.',
    )
    const national = answer([{ code: 'A', name: 'Escherichia coli', total: counts(2, 0, 2, 0) }])
    expect(organismTrendEmptyText(national, 'blood', RANGE_TEXT)).toBe(
      'No first isolates from blood in 21 Aug – 18 Nov 2026. Choose another time range.',
    )
    expect(organismTrendEmptyText(national, 'urine', RANGE_TEXT)).toMatch(/^No first isolates/)
  })
})
