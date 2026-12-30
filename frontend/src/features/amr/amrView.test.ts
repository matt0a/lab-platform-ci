import { describe, expect, it } from 'vitest'

import type { DashboardKpi } from '@/api/dashboard'
import {
  amrDashboardFixture,
  FACILITY_FIGURES,
  NATIONAL_FIGURES,
  NO_FIGURES,
} from '@/test/amrBackend'
import { metricRange } from '@/test/dashboardBackend'
import { asRead } from '@/test/text'

import {
  departmentDashboardSearch,
  facilityFromUrl,
  isFacilityCode,
  specimenFromUrl,
} from './amrSearch'
import {
  amrKpiTiles,
  amrLoadingText,
  amrTiles,
  contaminationReference,
  dashboardFacility,
  emptyHint,
  facilityPhrase,
  unbrokenName,
  facilityShown,
  isEmptyTile,
  settleDelay,
  type AmrPhenotypeTile,
  type AmrRateTile,
} from './amrView'

/*
 * The AMR KPI specs (plan S3b.9b): each KPI with a share, with too few
 * isolates and with zero cultures; plain-language labels; the API's share
 * only (never one worked out from the counts); and the facility in the URL.
 */

const RANGE = metricRange('2026-10-20', '2026-11-18', '30d')
const PREVIOUS = metricRange('2026-09-20', '2026-10-19', null)

const dashboard = (facility: string | null, figures = NATIONAL_FIGURES) =>
  amrDashboardFixture(RANGE, PREVIOUS, facility, figures)

describe('amrTiles', () => {
  it('turns each KPI with a share into a plain-language tile with its counts', () => {
    const { cultures, resistance } = amrTiles(dashboard(null))
    expect(cultures).toEqual([
      {
        type: 'count',
        label: 'Cultures received',
        count: 420,
        performed: 412,
        rejected: 8,
        emptyText: 'No cultures received',
        advice: null,
      },
      // The all-specimens positivity KPI, second in `micro.json` (plan S3b.15).
      {
        type: 'rate',
        label: 'Cultures positive',
        rate: 137 / 412,
        numerator: 137,
        denominator: 412,
        interval: { lower: 137 / 412 - 0.05, upper: 137 / 412 + 0.05 },
        countText: '137 of 412 performed cultures grew an organism.',
        emptyText: 'No cultures performed',
        advice: null,
        noun: 'cultures',
      },
      {
        type: 'rate',
        label: 'Blood cultures positive',
        rate: 0.3,
        numerator: 36,
        denominator: 120,
        interval: { lower: 0.25, upper: 0.35 },
        countText: '36 of 120 performed blood cultures grew an organism.',
        emptyText: 'No blood cultures performed',
        advice: null,
        noun: 'blood cultures',
      },
      {
        type: 'rate',
        label: 'Blood cultures possibly contaminated',
        rate: 0.05,
        numerator: 6,
        denominator: 120,
        interval: { lower: 0, upper: 0.1 },
        countText: '6 of 120 performed blood cultures recorded as possible contamination.',
        emptyText: 'No blood cultures performed',
        advice: null,
        noun: 'blood cultures',
      },
    ])
    expect(resistance.map((tile) => [tile.label, tile.share, tile.countText])).toEqual([
      ['ESBL among Enterobacterales', 22 / 80, 'ESBL in 22 of 80 screened isolates.'],
      ['CRE among Enterobacterales', 5 / 80, 'CRE in 5 of 80 screened isolates.'],
      ['MRSA among Staphylococcus aureus', 9 / 31, 'MRSA in 9 of 31 screened isolates.'],
    ])
    expect(resistance.map((tile) => tile.notScreenedText)).toEqual([
      '4 not screened.',
      '4 not screened.',
      '2 not screened.',
    ])
    expect(resistance.every((tile) => !tile.tooFewIsolates && tile.interval !== null)).toBe(true)
    // A tile with a share needs no advice.
    expect(resistance.every((tile) => tile.advice === null && !tile.noIsolates)).toBe(true)
  })

  it('gives no share with too few isolates, only the counts', () => {
    const { resistance } = amrTiles(dashboard('NARH', FACILITY_FIGURES))
    expect(resistance).toEqual<AmrPhenotypeTile[]>([
      {
        type: 'phenotype',
        label: 'ESBL among Enterobacterales',
        phenotype: 'ESBL',
        share: null,
        tooFewIsolates: true,
        interval: null,
        noIsolates: false,
        countText: 'ESBL in 3 of 9 screened isolates.',
        notScreenedText: '1 not screened.',
        advice: 'Choose another time range or facility.',
      },
      {
        type: 'phenotype',
        label: 'CRE among Enterobacterales',
        phenotype: 'CRE',
        share: null,
        tooFewIsolates: true,
        interval: null,
        noIsolates: false,
        countText: 'CRE in 1 of 9 screened isolates.',
        notScreenedText: '0 not screened.',
        advice: 'Choose another time range or facility.',
      },
      {
        type: 'phenotype',
        label: 'MRSA among Staphylococcus aureus',
        phenotype: 'MRSA',
        share: null,
        tooFewIsolates: true,
        interval: null,
        noIsolates: false,
        countText: 'No screened isolates.',
        notScreenedText: '2 not screened.',
        advice: 'Choose another time range or facility.',
      },
    ])
  })

  it('never shows a share the API did not give, even with enough screened isolates', () => {
    const fixture = dashboard(null)
    const kpi = fixture.kpis.find((entry) => entry.metric === 'amr.priority_resistance')!
    const broken: DashboardKpi = {
      ...kpi,
      amr: {
        ...kpi.amr!,
        value: {
          ...kpi.amr!.value,
          phenotypes: kpi.amr!.value.phenotypes!.map((entry) => ({
            ...entry,
            tooFewIsolates: false,
            share: null,
          })),
        },
      },
    }
    const tiles = amrKpiTiles(broken) as AmrPhenotypeTile[]
    expect(tiles.map((tile) => [tile.share, tile.tooFewIsolates])).toEqual([
      [null, true],
      [null, true],
      [null, true],
    ])
  })

  it('has no rate and says so with zero cultures', () => {
    const { cultures, resistance } = amrTiles(dashboard(null, NO_FIGURES))
    expect(cultures[0]).toMatchObject({
      type: 'count',
      count: 0,
      emptyText: 'No cultures received',
    })
    const rates = cultures.slice(1) as AmrRateTile[]
    expect(rates.map((tile) => [tile.rate, tile.interval, tile.emptyText])).toEqual([
      // "Cultures positive" (all specimens, S3b.15).
      [null, null, 'No cultures performed'],
      [null, null, 'No blood cultures performed'],
      [null, null, 'No blood cultures performed'],
    ])
    // The advice in each empty culture tile, not on a line of its own (browser review, round 2).
    expect(cultures.map((tile) => tile.advice)).toEqual([
      'Choose another time range.',
      'Choose another time range.',
      'Choose another time range.',
      'Choose another time range.',
    ])
    expect(resistance.every((tile) => tile.share === null && tile.tooFewIsolates)).toBe(true)
    // No isolates at all: "No isolates", no counts to give, and the advice (browser review).
    expect(
      resistance.map((tile) => [
        tile.noIsolates,
        tile.countText,
        tile.notScreenedText,
        tile.advice,
      ]),
    ).toEqual([
      [true, null, null, 'Choose another time range.'],
      [true, null, null, 'Choose another time range.'],
      [true, null, null, 'Choose another time range.'],
    ])
  })

  it('says one culture in the singular', () => {
    const tiles = amrTiles(
      dashboard(null, { ...NO_FIGURES, bloodPositive: [1, 1], bloodContaminated: [0, 1] }),
    )
    const blood = tiles.cultures.find((tile) => tile.label === 'Blood cultures positive')
    expect((blood as AmrRateTile).countText).toBe(
      '1 of 1 performed blood culture grew an organism.',
    )
    // All specimens too (S3b.15).
    const all = amrTiles(dashboard(null, { ...NO_FIGURES, culturesPositive: [0, 1] }))
    expect(
      (all.cultures.find((tile) => tile.label === 'Cultures positive') as AmrRateTile).countText,
    ).toBe('0 of 1 performed culture grew an organism.')
  })

  it('names the specimen a KPI is limited to', () => {
    const kpi = dashboard(null).kpis.find(
      (entry) => entry.metric === 'amr.positivity' && entry.specimen === 'BLOOD',
    )!
    const urine: DashboardKpi = {
      ...kpi,
      specimen: 'URINE',
      amr: { ...kpi.amr!, specimen: 'URINE' },
    }
    expect(amrKpiTiles(urine)[0]).toMatchObject({
      label: 'Urine cultures positive',
      countText: '36 of 120 performed urine cultures grew an organism.',
    })
    const every: DashboardKpi = { ...kpi, specimen: null, amr: { ...kpi.amr!, specimen: null } }
    expect(amrKpiTiles(every)[0]).toMatchObject({ label: 'Cultures positive' })
  })

  it('leaves out the interval unless the config asks for it', () => {
    const kpi = dashboard(null).kpis.find((entry) => entry.metric === 'amr.contamination')!
    expect(amrKpiTiles({ ...kpi, ci: false })[0]).toMatchObject({ interval: null })
  })

  it('shows no tile for a KPI without AMR figures', () => {
    const kpi = dashboard(null).kpis[0]!
    expect(amrKpiTiles({ ...kpi, amr: null })).toEqual([])
  })
})

describe('facility wording', () => {
  const names = new Map([['NARH', 'New Amsterdam Regional Hospital']])

  it('names the figures’ facility as the API gives it', () => {
    expect(dashboardFacility(dashboard(null))).toBeNull()
    expect(dashboardFacility(dashboard('NARH'))).toBe('NARH')
    expect(facilityPhrase(null, names)).toBe('all facilities')
    expect(facilityPhrase('NARH', names)).toBe('NARH – New Amsterdam Regional Hospital')
    // "(made-up)" never breaks at its hyphen: a word joiner follows it (browser review).
    const madeUp = new Map([['DEMO-B', 'Demo Hospital B (made-up)']])
    expect(facilityPhrase('DEMO-B', madeUp)).toBe('DEMO-B – Demo Hospital B (made-\u2060up)')
    expect(unbrokenName('Demo Health Centre C (made-up)')).toBe(
      'Demo Health Centre C (made-\u2060up)',
    )
    // Only between letters; the code and a spaced dash are left alone.
    expect(unbrokenName('A - B')).toBe('A - B')
    expect(facilityPhrase('GPH', names)).toBe('GPH')
  })

  it('shows a URL facility briefly, and an empty one as "no code"', () => {
    expect(facilityShown('XYZ')).toBe('XYZ')
    expect(facilityShown('  GPH ')).toBe('GPH')
    expect(facilityShown('')).toBe('no code')
    expect(facilityShown('   ')).toBe('no code')
    expect(facilityShown('A'.repeat(41))).toBe(`${'A'.repeat(40)}…`)
  })

  it('waits before asking only when moving between facilities (review round 2)', () => {
    expect(settleDelay('GPH', false)).toBe(300)
    expect(settleDelay(null, false)).toBe(0)
    expect(settleDelay(null, true)).toBe(0)
    expect(settleDelay('GPH', true)).toBe(0)
  })

  it('suggests another facility only when one is chosen', () => {
    expect(emptyHint(false)).toBe('Choose another time range.')
    expect(emptyHint(true)).toBe('Choose another time range or facility.')
  })

  it('counts a tile without a figure as empty, and a share of 0 as a figure', () => {
    const empty = amrTiles(dashboard(null, NO_FIGURES))
    expect([...empty.cultures, ...empty.resistance].every(isEmptyTile)).toBe(true)
    const zero = amrTiles(
      dashboard(null, {
        ...NATIONAL_FIGURES,
        phenotypes: { ESBL: [0, 30, 0], CRE: [0, 30, 0], MRSA: [0, 30, 0] },
      }),
    )
    expect([...zero.cultures, ...zero.resistance].some(isEmptyTile)).toBe(false)
  })

  it('names what the old figures are while new ones load', () => {
    expect(asRead(amrLoadingText(RANGE, 'all facilities'))).toBe(
      'Showing 20 Oct – 18 Nov 2026, all facilities, while the new figures load.',
    )
  })
})

describe('contaminationReference (S3b.9d)', () => {
  const OTHER_RANGE = metricRange('2026-08-21', '2026-11-18', '90d')
  const national = (figures = NATIONAL_FIGURES, range = RANGE) =>
    amrDashboardFixture(range, PREVIOUS, null, figures)
  const atFacility = (figures = FACILITY_FIGURES, range = RANGE) =>
    amrDashboardFixture(range, PREVIOUS, 'NARH', figures)
  const withContamination = (numerator: number, denominator: number) => ({
    ...NATIONAL_FIGURES,
    bloodContaminated: [numerator, denominator] as [number, number],
  })

  it('gives the all-facilities rate and counts of the API’s answer, formatted only', () => {
    expect(contaminationReference(national(), atFacility())).toBe(
      'All facilities: 5.0% (6 of 120 blood cultures).',
    )
    expect(contaminationReference(national(withContamination(12, 640)), atFacility())).toBe(
      'All facilities: 1.9% (12 of 640 blood cultures).',
    )
    // Thousands as the page writes every count.
    expect(contaminationReference(national(withContamination(123, 4567)), atFacility())).toBe(
      'All facilities: 2.7% (123 of 4,567 blood cultures).',
    )
  })

  it('adds "Low confidence." below 30 blood cultures, and says one in the singular (D64)', () => {
    expect(contaminationReference(national(withContamination(3, 29)), atFacility())).toBe(
      'All facilities: 10.3% (3 of 29 blood cultures). Low confidence.',
    )
    expect(contaminationReference(national(withContamination(3, 30)), atFacility())).toBe(
      'All facilities: 10.0% (3 of 30 blood cultures).',
    )
    expect(contaminationReference(national(withContamination(0, 1)), atFacility())).toBe(
      'All facilities: 0.0% (0 of 1 blood culture). Low confidence.',
    )
  })

  it('is null unless the shown figures are one facility’s and the reference every facility’s', () => {
    expect(contaminationReference(national(), national())).toBeNull()
    expect(contaminationReference(atFacility(), atFacility())).toBeNull()
    expect(contaminationReference(atFacility(), national())).toBeNull()
    expect(contaminationReference(undefined, atFacility())).toBeNull()
    expect(contaminationReference(national(), undefined)).toBeNull()
    expect(contaminationReference(null, null)).toBeNull()
  })

  it('is null when the two answers are for different periods, in either order', () => {
    expect(contaminationReference(national(NATIONAL_FIGURES, OTHER_RANGE), atFacility())).toBeNull()
    expect(contaminationReference(national(), atFacility(FACILITY_FIGURES, OTHER_RANGE))).toBeNull()
    // Only `from` differs, or only `to`.
    const laterFrom = { ...RANGE, from: OTHER_RANGE.from }
    const laterTo = { ...RANGE, to: metricRange('2026-10-20', '2026-11-19', null).to }
    expect(laterFrom.from).not.toBe(RANGE.from)
    expect(laterTo.to).not.toBe(RANGE.to)
    for (const range of [laterFrom, laterTo]) {
      expect(contaminationReference(national(NATIONAL_FIGURES, range), atFacility())).toBeNull()
      expect(contaminationReference(national(), atFacility(FACILITY_FIGURES, range))).toBeNull()
    }
    // The same period, both answers older ones: the line belongs with them.
    expect(
      contaminationReference(
        national(NATIONAL_FIGURES, OTHER_RANGE),
        atFacility(FACILITY_FIGURES, OTHER_RANGE),
      ),
    ).toBe('All facilities: 5.0% (6 of 120 blood cultures).')
  })

  it('is null when the facility’s tile has no rate', () => {
    expect(contaminationReference(national(), atFacility(NO_FIGURES))).toBeNull()
  })

  it('is null when the all-facilities answer has no rate or no blood culture', () => {
    expect(contaminationReference(national(withContamination(0, 0)), atFacility())).toBeNull()
    const fixture = national()
    const noRate = {
      ...fixture,
      kpis: fixture.kpis.map((kpi) =>
        kpi.amr?.metric === 'amr.contamination'
          ? {
              ...kpi,
              amr: {
                ...kpi.amr,
                value: { ...kpi.amr.value, rate: { ...kpi.amr.value.rate!, rate: null } },
              },
            }
          : kpi,
      ),
    }
    expect(contaminationReference(noRate, atFacility())).toBeNull()
    const noKpi = {
      ...fixture,
      kpis: fixture.kpis.filter((kpi) => kpi.amr?.metric !== 'amr.contamination'),
    }
    expect(contaminationReference(noKpi, atFacility())).toBeNull()
  })

  it('goes on the contamination tile only, never on positivity, cultures or resistance', () => {
    const line = 'All facilities: 5.0% (6 of 120 blood cultures).'
    const { cultures, resistance } = amrTiles(atFacility(), line)
    expect(cultures.map((tile) => (tile.type === 'rate' ? tile.referenceText : undefined))).toEqual(
      [undefined, undefined, undefined, line],
    )
    expect(cultures[3]).toMatchObject({ label: 'Blood cultures possibly contaminated' })
    expect(resistance.every((tile) => !('referenceText' in tile))).toBe(true)
    // Without a line, no tile gets one (`amrKpiTiles` sets none).
    expect(amrTiles(atFacility()).cultures.every((tile) => !('referenceText' in tile))).toBe(true)
  })
})

describe('departmentDashboardSearch', () => {
  it('keeps the facility beside the time range', () => {
    expect(departmentDashboardSearch({ range: '7d', facility: 'GPH' })).toEqual({
      range: '7d',
      from: undefined,
      to: undefined,
      facility: 'GPH',
    })
  })

  it('has every facility only when the URL names none', () => {
    expect(departmentDashboardSearch({})).toEqual({
      range: undefined,
      from: undefined,
      to: undefined,
      facility: undefined,
    })
  })

  it('keeps any other facility value as text, never dropping it (review round 1)', () => {
    // TanStack Router parses search values as JSON where it can.
    expect(facilityFromUrl('')).toBe('')
    expect(facilityFromUrl('   ')).toBe('   ')
    expect(facilityFromUrl(' GPH')).toBe(' GPH')
    expect(facilityFromUrl('X'.repeat(65))).toBe('X'.repeat(65))
    expect(facilityFromUrl(123)).toBe('123')
    expect(facilityFromUrl(1.5)).toBe('1.5')
    expect(facilityFromUrl(true)).toBe('true')
    expect(facilityFromUrl(null)).toBe('null')
    expect(facilityFromUrl(['GPH', 'NARH'])).toBe('["GPH","NARH"]')
    expect(facilityFromUrl(['GPH'])).toBe('["GPH"]')
    expect(facilityFromUrl({ code: 'GPH' })).toBe('{"code":"GPH"}')
    for (const facility of ['', '   ', 'X'.repeat(65), 42, true, null, ['GPH', 'NARH']]) {
      expect(departmentDashboardSearch({ facility }).facility).toBeDefined()
    }
  })

  it('sends only text that can be a facility code', () => {
    for (const code of ['GPH', 'NARH', '123', 'A-1_B', 'A'.repeat(32)]) {
      expect(isFacilityCode(code)).toBe(true)
    }
    for (const text of [
      '',
      ' ',
      ' GPH',
      'GPH ',
      'gph',
      'GPH,NARH',
      'true',
      'null',
      '-GPH',
      'A'.repeat(33),
    ]) {
      expect(isFacilityCode(text)).toBe(false)
    }
  })

  it('keeps an unknown code as given, so the page can say it was not found', () => {
    expect(departmentDashboardSearch({ facility: 'xyz' }).facility).toBe('xyz')
  })

  it('reads the organisms chart’s specimen: blood or urine, anything else all specimens (S3b.15)', () => {
    expect(specimenFromUrl(departmentDashboardSearch({ specimen: 'blood' }).specimen)).toBe('blood')
    expect(specimenFromUrl(departmentDashboardSearch({ specimen: 'urine' }).specimen)).toBe('urine')
    expect(departmentDashboardSearch({}).specimen).toBeUndefined()
    for (const raw of ['all', 'xyz', 'BLOOD', '', 1, null, ['blood', 'urine']]) {
      // Kept as the URL's text, so the address is not rewritten; read as all specimens.
      const kept = departmentDashboardSearch({ specimen: raw }).specimen
      expect(kept).toBe(facilityFromUrl(raw))
      expect(specimenFromUrl(kept)).toBeUndefined()
      expect(specimenFromUrl(raw)).toBeUndefined()
    }
  })
})
