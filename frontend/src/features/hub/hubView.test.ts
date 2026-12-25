import { describe, expect, it } from 'vitest'

import type { HubQcSection, HubQcViolation } from '@/api/hub'
import {
  defaultFigures,
  hubFixture,
  periods,
  type DashboardFigures,
  type QcState,
} from '@/test/dashboardBackend'
import { FACILITY_FIGURES, NATIONAL_FIGURES, NO_FIGURES, type AmrFigures } from '@/test/amrBackend'
import { asRead } from '@/test/text'
import { amrKpiTiles, PHENOTYPE_LABELS } from '@/features/amr/amrView'

import {
  hubAmrTiles,
  hubFigureTiles,
  hubIsEmpty,
  hubQcState,
  phenotypeCountLines,
  PHENOTYPE_GROUPS,
  resistanceFootnote,
  SHARE_FROM_30,
  violationNote,
} from './hubView'

const NOW = new Date('2026-11-18T16:00:00Z')

function panels() {
  const { range, previousRange } = periods({ range: '30d' }, NOW)
  return hubFixture(['haem-chem', 'serology'], range, previousRange, defaultFigures(30)).departments
}

const violation = (overrides: Partial<HubQcViolation>): HubQcViolation => ({
  test: 'glucose',
  testName: 'Glucose',
  level: 1,
  control: null,
  rules: ['1-3s'],
  reject: true,
  measuredAt: '2026-11-17T13:12:00Z',
  ...overrides,
})

describe('hubFigureTiles', () => {
  it('orders tiles the same in every panel, positivity last and only where configured', () => {
    const [haemChem, serology] = panels()
    expect(hubFigureTiles(haemChem!).map((tile) => tile.label)).toEqual([
      'Tests completed',
      'Median turnaround time',
    ])
    expect(hubFigureTiles(serology!).map((tile) => tile.label)).toEqual([
      'Tests completed',
      'Median turnaround time',
      'Dengue IgM positivity',
    ])
  })

  it('compares every figure with the previous period, in hours for turnaround', () => {
    const [haemChem] = panels()
    const [volume, turnaround] = hubFigureTiles(haemChem!)
    expect(volume).toMatchObject({ kind: 'count', value: 1200, previous: 1080 })
    expect(turnaround).toMatchObject({ kind: 'hours', value: 5.2, previous: 5.6, unit: 'hours' })
  })
})

describe('hubQcState', () => {
  const none = { openRejectedRuns: null, runs: null, lastViolation: null }
  it.each(['PREPARING', 'FAILED', 'DISABLED'] as const)('%s is being prepared', (state) => {
    expect(hubQcState({ available: false, state, ...none })).toBe('preparing')
  })

  it('NOT_PERMITTED is never "being prepared"', () => {
    expect(hubQcState({ available: false, state: 'NOT_PERMITTED', ...none })).toBe('not-permitted')
  })

  it('READY gives the run counts, with the open rejected runs', () => {
    const [haemChem] = panels()
    const qc: HubQcSection = haemChem!.qc
    expect(hubQcState(qc)).toEqual({ ...defaultFigures(30).qc, reviewOpen: 1 })
  })

  it('a READY section without counts is never shown as passing', () => {
    expect(hubQcState({ available: true, state: 'READY', ...none })).toBe('preparing')
  })
})

describe('violationNote', () => {
  it.each([
    [violation({}), '1-3s on Glucose (level 1)'],
    [violation({ rules: ['1-3s', '2-2s'], level: 2 }), '1-3s and 2-2s on Glucose (level 2)'],
    [violation({ rules: ['1-2s', '1-3s', 'R-4s'] }), '1-2s, 1-3s and R-4s on Glucose (level 1)'],
    [violation({ rules: ['1-2s'], reject: false }), '1-2s warning on Glucose (level 1)'],
    [
      violation({
        testName: 'Syphilis RPR',
        level: null,
        control: 'Negative control',
        rules: ['KIT_CONTROL_MISMATCH'],
      }),
      'kit control mismatch on Syphilis RPR (negative control)',
    ],
    // S3.13 U4b1b: a limit control has a level and a name; the hub names the control.
    [
      violation({
        testName: 'HIV Ag/Ab ELISA',
        level: 4,
        control: 'Antigen positive control',
        rules: ['KIT_LIMIT'],
      }),
      'outside kit limit on HIV Ag/Ab ELISA (antigen positive control)',
    ],
  ])('without a Reject badge, %#: Last violation: %s', (input, what) => {
    const text = violationNote(input, false)
    expect(text.lead).toBe('Last violation')
    expect(text.what).toBe(what)
    // The date keeps its no-break spaces, so it never wraps mid-date.
    expect(text.when).toBe('17 Nov 2026, 09:12')
    expect(asRead(text.when)).toBe('17 Nov 2026, 09:12')
  })

  it('under a Reject badge, a reject rule is still the last violation', () => {
    expect(violationNote(violation({ rules: ['1-3s', '2-2s'] }), true)).toMatchObject({
      lead: 'Last violation',
      what: '1-3s and 2-2s on Glucose (level 1)',
    })
  })

  it('under a Reject badge, a warning is never read as the latest problem (S2.10b UI review)', () => {
    expect(
      violationNote(violation({ testName: 'Creatinine', rules: ['1-2s'], reject: false }), true),
    ).toMatchObject({
      lead: 'Latest warning (not a rejection)',
      what: '1-2s on Creatinine (level 1)',
    })
  })

  it.each([
    ['Positive control', 'positive control'],
    ['Negative control', 'negative control'],
    ['HIV positive control', 'HIV positive control'],
    ['IgM control', 'IgM control'],
  ])('lower-cases the control name %j mid-sentence, keeping acronyms', (control, shown) => {
    expect(
      violationNote(violation({ level: null, control, rules: ['KIT_CONTROL_MISMATCH'] }), false)
        .what,
    ).toBe(`kit control mismatch on Glucose (${shown})`)
  })
})

describe('hubIsEmpty (S2.10b UI review)', () => {
  const emptyFigures = (): DashboardFigures => ({
    ...defaultFigures(30),
    volume: 0,
    previousVolume: 0,
    rateNumerator: 0,
    rateDenominator: 0,
    previousRateNumerator: 0,
    previousRateDenominator: 0,
    tatMedian: null,
    tatP90: null,
    tatN: 0,
    previousTatMedian: null,
    qc: { runs: 0, accepted: 0, warning: 0, rejected: 0, reviewOpen: 0, reviewClosed: 0 },
  })
  const hubOf = (figures: DashboardFigures, qcState: QcState = 'READY') => {
    const { range, previousRange } = periods({ range: '30d' }, NOW)
    return hubFixture(['haem-chem', 'serology'], range, previousRange, figures, () => qcState)
  }

  it('is empty when no department has tests, released results or QC runs', () => {
    expect(hubIsEmpty(hubOf(emptyFigures()))).toBe(true)
  })

  it.each([
    ['tests', { volume: 3 }],
    ['released results', { tatMedian: 300, tatN: 2 }],
    ['eligible results', { rateDenominator: 4 }],
    ['QC runs', { qc: { ...emptyFigures().qc, runs: 1, accepted: 1 } }],
  ])('is not empty with %s', (_what, change) => {
    expect(hubIsEmpty(hubOf({ ...emptyFigures(), ...change }))).toBe(false)
  })

  it('is not empty while QC results are being prepared or not readable (QC runs unknown)', () => {
    expect(hubIsEmpty(hubOf(emptyFigures(), 'PREPARING'))).toBe(false)
    expect(hubIsEmpty(hubOf(emptyFigures(), 'NOT_PERMITTED'))).toBe(false)
  })

  it('is not empty without departments (that has its own empty state)', () => {
    const { range, previousRange } = periods({ range: '30d' }, NOW)
    expect(hubIsEmpty(hubFixture([], range, previousRange, emptyFigures()))).toBe(false)
  })

  describe('with the Microbiology panel (S3b.10)', () => {
    const withMicro = (figures: DashboardFigures, amr: AmrFigures) => {
      const { range, previousRange } = periods({ range: '30d' }, NOW)
      return hubFixture(
        ['haem-chem', 'micro', 'serology'],
        range,
        previousRange,
        figures,
        () => 'READY',
        () => null,
        amr,
      )
    }
    const oneCulture: AmrFigures = { ...NO_FIGURES, cultures: { performed: 1, rejected: 0 } }

    it('is empty with zero cultures and empty other departments', () => {
      expect(hubIsEmpty(withMicro(emptyFigures(), NO_FIGURES))).toBe(true)
    })

    it('is not empty with one culture', () => {
      expect(hubIsEmpty(withMicro(emptyFigures(), oneCulture))).toBe(false)
    })

    it('is not empty with zero cultures when another department has figures', () => {
      expect(hubIsEmpty(withMicro(defaultFigures(30), NO_FIGURES))).toBe(false)
    })

    it('never waits for the QC of a department that configures none', () => {
      const hub = withMicro(emptyFigures(), NO_FIGURES)
      const serology = hub.departments.find((entry) => entry.department === 'serology')!
      serology.qc = { ...serology.qc, available: false, state: 'NOT_CONFIGURED', runs: null }
      expect(hubIsEmpty(hub)).toBe(true)
    })
  })
})

describe('the Microbiology panel (S3b.10)', () => {
  const microPanel = (amr: AmrFigures = NATIONAL_FIGURES) => {
    const { range, previousRange } = periods({ range: '30d' }, NOW)
    const hub = hubFixture(
      ['micro'],
      range,
      previousRange,
      defaultFigures(30),
      () => 'READY',
      () => null,
      amr,
    )
    return hub.departments[0]!
  }

  it('is of kind AMR with QC not configured, which shows no QC tile', () => {
    const panel = microPanel()
    expect(panel.kind).toBe('AMR')
    expect(hubQcState(panel.qc)).toBe('not-configured')
    expect(hubFigureTiles(panel)).toEqual([])
  })

  it('takes the dashboard’s own tiles, cultures in the panel’s order and the three phenotypes', () => {
    const panel = microPanel()
    const { cultures, resistance } = hubAmrTiles(panel, true)
    // The same tiles as the dashboard gets from the same KPIs, but for "Cultures positive" (S3b.15).
    const dashboardTiles = panel.amrKpis!.flatMap(amrKpiTiles)
    expect(cultures).toEqual(
      dashboardTiles.filter(
        (tile) => tile.type !== 'phenotype' && tile.label !== 'Cultures positive',
      ),
    )
    expect(cultures.map((tile) => tile.label)).toEqual([
      'Cultures received',
      'Blood cultures positive',
      'Blood cultures possibly contaminated',
    ])
    expect(resistance?.label).toBe('Priority resistance, share of screened isolates')
    expect(resistance?.phenotypes.map((tile) => tile.phenotype)).toEqual(['ESBL', 'CRE', 'MRSA'])
    // The dashboard's phenotype tiles, each with the hub's own count lines added (D80).
    expect(resistance?.phenotypes).toEqual(
      dashboardTiles
        .filter((tile) => tile.type === 'phenotype')
        .map((tile, index) => ({
          ...tile,
          countLines: resistance!.phenotypes[index]!.countLines,
        })),
    )
    expect(resistance?.phenotypes.map((tile) => tile.countLines)).toEqual([
      ['22 of 80 screened isolates.', '4 not screened.'],
      ['5 of 80 screened isolates.', '4 not screened.'],
      ['9 of 31 screened isolates.', '2 not screened.'],
    ])
  })

  it('leaves out the all-specimens "Cultures positive" KPI: five KPIs give the tiles four gave (S3b.15, D80)', () => {
    const five = microPanel()
    expect(five.amrKpis).toHaveLength(5)
    const four = {
      ...five,
      amrKpis: five.amrKpis!.filter(
        (kpi) => !(kpi.amr?.metric === 'amr.positivity' && kpi.amr.specimen == null),
      ),
    }
    expect(four.amrKpis).toHaveLength(4)
    for (const hints of [true, false]) {
      expect(hubAmrTiles(five, hints)).toEqual(hubAmrTiles(four, hints))
    }
    const { cultures, resistance } = hubAmrTiles(five, true)
    expect(cultures).toHaveLength(3)
    expect(cultures.map((tile) => tile.label)).not.toContain('Cultures positive')
    expect(resistance).not.toBeNull()
    // Also with none performed, and at a facility (the KPI keeps no specimen there either).
    for (const figures of [NO_FIGURES, FACILITY_FIGURES]) {
      expect(hubAmrTiles(microPanel(figures), true).cultures.map((tile) => tile.label)).toEqual([
        'Cultures received',
        'Blood cultures positive',
        'Blood cultures possibly contaminated',
      ])
    }
  })

  it('drops every tile’s advice when the page says it once (hints false)', () => {
    const quiet = hubAmrTiles(microPanel(NO_FIGURES), false)
    const loud = hubAmrTiles(microPanel(NO_FIGURES), true)
    expect(loud.cultures.every((tile) => tile.advice === 'Choose another time range.')).toBe(true)
    for (const tile of [...quiet.cultures, ...quiet.resistance!.phenotypes]) {
      expect(tile.advice).toBeNull()
    }
  })

  it('names each phenotype’s group so the label reads exactly as the dashboard’s', () => {
    for (const phenotype of ['ESBL', 'CRE', 'MRSA'] as const) {
      expect(`${phenotype} among ${PHENOTYPE_GROUPS[phenotype]}`).toBe(PHENOTYPE_LABELS[phenotype])
    }
  })

  it('adds the footnote only when a phenotype with isolates has no share', () => {
    const tiles = (amr: AmrFigures) => hubAmrTiles(microPanel(amr), true).resistance!.phenotypes
    expect(resistanceFootnote(tiles(NATIONAL_FIGURES))).toBeNull()
    expect(resistanceFootnote(tiles(NO_FIGURES))).toBeNull()
    expect(resistanceFootnote(tiles(FACILITY_FIGURES))).toBe(
      'A share is shown from 30 screened isolates.',
    )
    // Only unscreened isolates: no share either, so the footnote says why.
    expect(
      resistanceFootnote(
        tiles({ ...NO_FIGURES, phenotypes: { ...NO_FIGURES.phenotypes, MRSA: [0, 0, 2] } }),
      ),
    ).toBe(SHARE_FROM_30)
  })

  describe('the hub’s count lines (D80), built inline', () => {
    /** The resistance tile for these [resistant, screened, not screened] per phenotype. */
    const resistanceOf = (phenotypes: AmrFigures['phenotypes']) =>
      hubAmrTiles(microPanel({ ...NATIONAL_FIGURES, phenotypes }), true).resistance!
    const phenotype = (
      resistance: ReturnType<typeof resistanceOf>,
      code: 'ESBL' | 'CRE' | 'MRSA',
    ) => resistance.phenotypes.find((entry) => entry.phenotype === code)!

    it('gives four-digit counts in two short lines, the column naming the phenotype', () => {
      const resistance = resistanceOf({ ESBL: [412, 1503, 37], CRE: [5, 80, 4], MRSA: [9, 31, 2] })
      const esbl = phenotype(resistance, 'ESBL')
      expect(esbl.countLines).toEqual(['412 of 1,503 screened isolates.', '37 not screened.'])
      expect(esbl.share).toBe(412 / 1503)
      expect(resistanceFootnote(resistance.phenotypes)).toBeNull()
    })

    it('with isolates but none screened: too few, "No screened isolates." and the footnote', () => {
      const resistance = resistanceOf({ ESBL: [22, 80, 4], CRE: [5, 80, 4], MRSA: [0, 0, 2] })
      const mrsa = phenotype(resistance, 'MRSA')
      expect(mrsa.share).toBeNull()
      expect(mrsa.tooFewIsolates).toBe(true)
      expect(mrsa.noIsolates).toBe(false)
      expect(mrsa.countLines).toEqual(['No screened isolates.', '2 not screened.'])
      expect(resistanceFootnote(resistance.phenotypes)).toBe(SHARE_FROM_30)
    })

    it('shows "0 not screened." whenever there are isolates', () => {
      const resistance = resistanceOf({ ESBL: [0, 35, 0], CRE: [5, 80, 4], MRSA: [9, 31, 2] })
      expect(phenotype(resistance, 'ESBL').countLines).toEqual([
        '0 of 35 screened isolates.',
        '0 not screened.',
      ])
    })

    it('says one screened isolate in the singular', () => {
      const resistance = resistanceOf({ ESBL: [22, 80, 4], CRE: [1, 1, 0], MRSA: [9, 31, 2] })
      const cre = phenotype(resistance, 'CRE')
      expect(cre.countLines).toEqual(['1 of 1 screened isolate.', '0 not screened.'])
      expect(cre.share).toBeNull()
      expect(resistanceFootnote(resistance.phenotypes)).toBe(SHARE_FROM_30)
    })

    it('with no isolates at all: "No isolates", neither line, and no footnote for it', () => {
      const resistance = resistanceOf({ ESBL: [22, 80, 4], CRE: [5, 80, 4], MRSA: [0, 0, 0] })
      const mrsa = phenotype(resistance, 'MRSA')
      expect(mrsa.noIsolates).toBe(true)
      expect(mrsa.countLines).toBeNull()
      expect(resistanceFootnote(resistance.phenotypes)).toBeNull()
    })

    it('phenotypeCountLines gives the same strings from the API’s counts', () => {
      expect(phenotypeCountLines({ resistant: 412, screened: 1503, notScreened: 37 })).toEqual([
        '412 of 1,503 screened isolates.',
        '37 not screened.',
      ])
      expect(phenotypeCountLines({ resistant: 0, screened: 0, notScreened: 0 })).toBeNull()
    })
  })
})
