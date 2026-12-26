import { render, screen, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'

import type { QcLeveyJennings, QcLeveyJenningsPoint, QcLot, QcReading } from '@/api/qc'
import {
  LOT_CHANGE_NAME,
  leveyJenningsChart,
  REJECT_NAME,
  REOPENED_NAME,
} from '@/components/charts/leveyJenningsChart'

import { LeveyJenningsReadings } from './LeveyJenningsReadings'
import {
  chartInput,
  chartReadings,
  chartKind,
  isLimitChart,
  isNumericChart,
  kitLimitDescription,
  kitLimitInput,
  limitValueTitle,
  levelLots,
  lotPeriodText,
  neighbourLotIds,
} from './leveyJenningsView'
import { chartName, hasChart, readingName, rulesText, runsCaption } from './qcDisplay'
import { asRead } from '@/test/text'

/* eslint-disable @typescript-eslint/no-explicit-any -- tests read loosely typed ECharts options */

const lot = (id: string, lotNo: string, level: number, overrides: Partial<QcLot> = {}): QcLot => ({
  id,
  lotNo,
  level,
  department: 'haem-chem',
  test: 'glucose',
  controlType: 'numeric',
  controlName: null,
  expectedValue: null,
  targetMean: 15,
  targetSd: 0.4,
  limitSide: null,
  limitValue: null,
  unit: null,
  displayDecimals: null,
  validFrom: '2026-08-20T04:00:00Z',
  validTo: null,
  ...overrides,
})

const point = (
  readingId: string,
  measuredAt: string,
  value: number,
  violations: string[] = [],
  overrides: Partial<QcLeveyJenningsPoint> = {},
): QcLeveyJenningsPoint => ({
  readingId,
  runId: `run-${readingId}`,
  measuredAt,
  value,
  zScore: 0,
  violations,
  runStatus: violations.some((rule) => rule !== '1-2s')
    ? 'REJECTED'
    : violations.length
      ? 'WARNING'
      : 'ACCEPTED',
  reviewState: violations.some((rule) => rule !== '1-2s') ? 'OPEN' : 'NONE',
  reopened: false,
  correctiveActions: [],
  ...overrides,
})

const OLD = lot('lot-old', 'GLU-L2-2608', 2, {
  targetMean: 14.7,
  validFrom: '2026-05-23T04:00:00Z',
  validTo: '2026-08-20T04:00:00Z',
})
const NEW = lot('lot-new', 'GLU-L2-2611', 2)

const chart = (
  charted: QcLot,
  points: QcLeveyJenningsPoint[],
  boundaries: QcLeveyJennings['boundaries'],
): QcLeveyJennings => ({
  department: 'haem-chem',
  test: 'glucose',
  lot: charted,
  from: null,
  to: null,
  kitLimit: null,
  limits: {
    mean: charted.targetMean!,
    sd: charted.targetSd!,
    plus1Sd: charted.targetMean! + charted.targetSd!,
    plus2Sd: charted.targetMean! + 2 * charted.targetSd!,
    plus3Sd: charted.targetMean! + 3 * charted.targetSd!,
    minus1Sd: charted.targetMean! - charted.targetSd!,
    minus2Sd: charted.targetMean! - 2 * charted.targetSd!,
    minus3Sd: charted.targetMean! - 3 * charted.targetSd!,
  },
  points,
  boundaries,
})

const newChart = chart(
  NEW,
  [
    point('n1', '2026-08-20T11:30:00Z', 15.1),
    point('n2', '2026-08-21T11:30:00Z', 15.6, ['4-1s'], { reopened: true }),
  ],
  [{ kind: 'STARTED', at: NEW.validFrom, otherLotId: OLD.id, otherLotNo: OLD.lotNo }],
)
const oldChart = chart(
  OLD,
  [
    point('o2', '2026-08-19T11:30:00Z', 14.8),
    point('o1', '2026-08-18T11:30:00Z', 15.6, ['1-2s', '2-2s']),
  ],
  [
    { kind: 'STARTED', at: OLD.validFrom, otherLotId: null, otherLotNo: null },
    { kind: 'ENDED', at: OLD.validTo!, otherLotId: NEW.id, otherLotNo: NEW.lotNo },
  ],
)

describe('neighbourLotIds: the lot on the other side of a boundary inside the period', () => {
  it('adds the previous lot when the period reaches back before the lot started', () => {
    expect(
      neighbourLotIds(newChart, {
        from: '2026-08-05T04:00:00Z',
        to: '2026-09-04T04:00:00Z',
      }),
    ).toEqual([OLD.id])
  })

  it('adds nothing when the period starts on or after the lot started', () => {
    expect(neighbourLotIds(newChart, { from: NEW.validFrom, to: '2026-09-19T04:00:00Z' })).toEqual(
      [],
    )
  })

  it('adds the next lot when the period runs past the lot’s end, never a lot that does not exist', () => {
    expect(
      neighbourLotIds(oldChart, { from: '2026-05-01T04:00:00Z', to: '2026-08-25T04:00:00Z' }),
    ).toEqual([NEW.id])
    expect(neighbourLotIds(oldChart, { from: '2026-05-01T04:00:00Z', to: OLD.validTo! })).toEqual(
      [],
    )
  })

  it('charts no other lot for a period wholly after the lot’s use (the empty state says so)', () => {
    expect(
      neighbourLotIds(oldChart, { from: '2026-10-20T04:00:00Z', to: '2026-11-19T04:00:00Z' }),
    ).toEqual([])
    expect(
      neighbourLotIds(newChart, { from: '2026-04-01T04:00:00Z', to: '2026-05-01T04:00:00Z' }),
    ).toEqual([])
  })
})

describe('chartInput: lots in run order, each against its own targets', () => {
  const input = chartInput({ name: 'Glucose', unit: 'mmol/L', displayDecimals: 1 }, 2, [
    newChart,
    oldChart,
  ])

  it('merges the lots by time and keeps each reading’s rules and run verdict', () => {
    expect(input.readings.map((r) => [r.id, r.lot])).toEqual([
      ['o1', 'GLU-L2-2608'],
      ['o2', 'GLU-L2-2608'],
      ['n1', 'GLU-L2-2611'],
      ['n2', 'GLU-L2-2611'],
    ])
    expect(input.lots).toEqual([
      { lot: 'GLU-L2-2611', mean: 15, sd: 0.4 },
      { lot: 'GLU-L2-2608', mean: 14.7, sd: 0.4 },
    ])
    expect(input.readings[0]).toMatchObject({ rules: ['1-2s', '2-2s'], runStatus: 'REJECTED' })
    expect(input.readings[3]).toMatchObject({ reopened: true, reviewState: 'OPEN' })
    expect(input).toMatchObject({ analyte: 'Glucose', levelName: 'Level 2', decimals: 1 })
  })

  it('draws the lot change, reject markers labelled with their rules, and the reopened ring', () => {
    const spec = leveyJenningsChart(input)
    const series = spec.option.series as any[]
    const lotChange = series.find((s) => s.name === LOT_CHANGE_NAME)
    expect(lotChange.markLine.data.map((d: any) => [d.xAxis, d.label.formatter])).toEqual([
      [-0.5, 'Lot GLU-L2-2608'],
      [1.5, 'Lot GLU-L2-2611'],
    ])
    const reject = series.find((s) => s.name === REJECT_NAME)
    expect(reject.data.map((d: any) => d.name)).toEqual(['2-2s, 1-2s', '4-1s (reopened)'])
    expect(series.find((s) => s.name === REOPENED_NAME).data).toHaveLength(1)
  })

  it('orders readings with the same time by reading id, as the API does', () => {
    const same = chartReadings([
      chart(
        NEW,
        [point('b', '2026-08-20T11:30:00Z', 15), point('a', '2026-08-20T11:30:00Z', 15)],
        [],
      ),
    ])
    expect(same.map((r) => r.point.readingId)).toEqual(['a', 'b'])
  })
})

/** An ELISA limit control's chart as the API sends it (S3.13 U4a5): no limits, a kit limit, no z-scores. */
const ELISA_AG_PC = lot('elisa-4', 'HIVE-2611', 4, {
  department: 'serology',
  test: 'hiv_elisa',
  controlType: 'limit',
  controlName: 'Antigen positive control',
  targetMean: null,
  targetSd: null,
  limitSide: 'above',
  limitValue: 0.9,
  unit: 'OD',
  displayDecimals: 3,
})
const limitChart: QcLeveyJennings = {
  ...chart(
    ELISA_AG_PC,
    [
      point('e1', '2026-09-01T14:00:00Z', 0.84, ['KIT_LIMIT'], { zScore: null }),
      point('e2', '2026-09-02T14:00:00Z', 1.72, [], { zScore: null }),
    ],
    [],
  ),
  department: 'serology',
  test: 'hiv_elisa',
  limits: null,
  kitLimit: { side: 'above', value: 0.9 },
}

describe('numeric charts only reach the Levey-Jennings input (S3.13 U4b1a, row 34)', () => {
  it('isNumericChart is true for a numeric lot with limits and false for a limit lot', () => {
    expect(isNumericChart(newChart)).toBe(true)
    expect(isNumericChart(limitChart)).toBe(false)
    // A numeric lot answered without limits is not drawn as one either.
    expect(isNumericChart({ ...newChart, limits: null })).toBe(false)
  })

  it('chartInput refuses a limit chart and never reads its null limits', () => {
    const elisa = { name: 'HIV Ag/Ab ELISA', unit: 'OD', displayDecimals: 3 }
    expect(() => chartInput(elisa, 4, [limitChart])).toThrow(Error)
    expect(() => chartInput(elisa, 4, [newChart, limitChart])).toThrow(
      'A Levey-Jennings chart needs numeric lots with target mean and SD',
    )
  })

  it('chartInput maps a reading without a z-score to no z', () => {
    const noZ = chart(NEW, [point('nz', '2026-08-20T11:30:00Z', 15.1, [], { zScore: null })], [])
    const input = chartInput({ name: 'Glucose', unit: 'mmol/L', displayDecimals: 1 }, 2, [noZ])
    expect(input.readings[0]!.z).toBeUndefined()
    expect(input.readings[0]).not.toHaveProperty('z', null)
  })

  it('the Readings table shows the empty mark for a reading without a z-score', () => {
    render(
      <LeveyJenningsReadings
        readings={chartReadings([limitChart])}
        valueTitle="HIV Ag/Ab ELISA (OD)"
        decimals={3}
        caption="HIV Ag/Ab ELISA antigen positive control readings"
      />,
    )
    const headers = screen.getAllByRole('columnheader').map((cell) => cell.textContent)
    const zColumn = headers.indexOf('z-score')
    expect(zColumn).toBeGreaterThan(-1)
    for (const dateTime of ['1 Sep 2026, 10:00', '2 Sep 2026, 10:00']) {
      const row = screen
        .getAllByRole('rowheader')
        .find((cell) => asRead(cell.textContent ?? '') === dateTime)
      expect(row, dateTime).toBeDefined()
      const cells = within(row!.closest('tr')!).getAllByRole('cell')
      // The row header is column 0; cells start at column 1.
      const z = cells[zColumn - 1]!
      expect(z).toHaveTextContent('–None')
      expect(within(z).getByText('None')).toHaveClass('sr-only')
    }
  })
})

describe('the Readings table of a limit chart (S3.13 U4b browser review)', () => {
  it('starts the rule cell with a capital, and keeps Westgard codes as they are', () => {
    render(
      <LeveyJenningsReadings
        readings={chartReadings([limitChart])}
        valueTitle="Optical density (OD)"
        decimals={3}
        caption="HIV Ag/Ab ELISA antigen positive control readings"
        kitLimit
      />,
    )
    const row = screen
      .getAllByRole('rowheader')
      .find((cell) => asRead(cell.textContent ?? '') === '1 Sep 2026, 10:00')!
      .closest('tr')!
    expect(within(row).getAllByRole('cell')[3]).toHaveTextContent(/^Outside kit limit$/)
  })

  it('leaves a Westgard rule cell as the codes read', () => {
    render(
      <LeveyJenningsReadings
        readings={chartReadings([oldChart])}
        valueTitle="Glucose (mmol/L)"
        decimals={1}
        caption="Glucose level 2 readings"
      />,
    )
    const row = screen
      .getAllByRole('rowheader')
      .find((cell) => asRead(cell.textContent ?? '') === '18 Aug 2026, 07:30')!
      .closest('tr')!
    expect(within(row).getAllByRole('cell')[3]).toHaveTextContent(/^2-2s, 1-2s$/)
  })
})

describe('limit charts reach the kit limit input (S3.13 U4b2, row 25)', () => {
  it('chartKind: a numeric lot with limits is Levey-Jennings, a limit lot with its kit limit a kit limit chart', () => {
    expect(chartKind(newChart)).toBe('levey-jennings')
    expect(chartKind(limitChart)).toBe('kit-limit')
    expect(isLimitChart(limitChart)).toBe(true)
    expect(isLimitChart(newChart)).toBe(false)
    // An answer without its one line is never drawn as either chart.
    expect(chartKind({ ...limitChart, kitLimit: null })).toBeNull()
    expect(chartKind({ ...newChart, limits: null })).toBeNull()
    // A kit control has no chart.
    expect(
      chartKind({ ...newChart, lot: { ...NEW, controlType: 'categorical', level: null } }),
    ).toBeNull()
  })

  it('kitLimitInput: the lot’s limit, unit and decimals, every reading without a z, in run order', () => {
    const input = kitLimitInput({ name: 'HIV Ag/Ab ELISA' }, [limitChart])
    expect(input).toMatchObject({
      analyte: 'HIV Ag/Ab ELISA',
      controlName: 'Antigen positive control',
      quantity: 'Optical density',
      unit: 'OD',
      decimals: 3,
      lots: [{ lot: 'HIVE-2611', side: 'above', value: 0.9 }],
    })
    expect(input.readings.map((r) => [r.id, r.value, r.rules, r.runStatus])).toEqual([
      ['e1', 0.84, ['KIT_LIMIT'], 'REJECTED'],
      ['e2', 1.72, [], 'ACCEPTED'],
    ])
    expect(input.readings[0]).not.toHaveProperty('z')
    // The lot's decimals by lot number, as the Levey-Jennings input does.
    expect(
      kitLimitInput({ name: 'HIV Ag/Ab ELISA' }, [limitChart], new Map([['elisa-4', 4]]))
        .lotDecimals,
    ).toEqual(new Map([['HIVE-2611', 4]]))
  })

  it('a lot without display decimals or unit: values and limit as recorded, no unit (U4b review)', () => {
    const bareLot = { ...ELISA_AG_PC, displayDecimals: null, unit: null }
    const bare = { ...limitChart, lot: bareLot }
    expect(kitLimitInput({ name: 'HIV Ag/Ab ELISA' }, [bare])).toMatchObject({
      unit: '',
      quantity: 'Value',
      decimals: 0,
    })
    expect(asRead(kitLimitDescription(bareLot, { side: 'above', value: 0.9 }))).toBe(
      "Control chart of lot HIVE-2611 against the kit's limit (valid above 0.9). In use since 20 Aug 2026.",
    )
    expect(
      asRead(kitLimitDescription({ ...bareLot, unit: 'OD' }, { side: 'below', value: 0.15 })),
    ).toBe(
      "Control chart of lot HIVE-2611 against the kit's limit (valid below 0.15 OD). In use since 20 Aug 2026.",
    )
    expect(asRead(kitLimitDescription(ELISA_AG_PC, { side: 'above', value: 0.9 }))).toBe(
      "Control chart of lot HIVE-2611 against the kit's limit (valid above 0.900 OD). In use since 20 Aug 2026.",
    )
  })

  it('kitLimitInput refuses a numeric chart, and a limit chart without its kit limit', () => {
    expect(() => kitLimitInput({ name: 'Glucose' }, [newChart])).toThrow(
      'A kit limit chart needs limit lots with their kit limit',
    )
    expect(() =>
      kitLimitInput({ name: 'HIV Ag/Ab ELISA' }, [{ ...limitChart, kitLimit: null }]),
    ).toThrow(Error)
    expect(() => kitLimitInput({ name: 'HIV Ag/Ab ELISA' }, [])).toThrow(Error)
  })

  it('limitValueTitle: "Optical density (OD)" from the lot’s unit', () => {
    expect(limitValueTitle(ELISA_AG_PC)).toBe('Optical density (OD)')
    expect(limitValueTitle({ unit: null })).toBe('Value')
  })
})

describe('one z-score everywhere: the API’s (Codex S2.9a, 1)', () => {
  it('the chart tooltip, the chart’s data table and the Readings table agree', () => {
    const exact = chart(
      NEW,
      [point('z1', '2026-08-20T11:30:00Z', 15.01, [], { zScore: 0.025 })],
      [],
    )
    const input = chartInput({ name: 'Glucose', unit: 'mmol/L', displayDecimals: 1 }, 2, [exact])
    expect(input.readings[0]!.z).toBe(0.025)
    const spec = leveyJenningsChart(input)
    const tooltip = (spec.option.tooltip as any).formatter({ dataIndex: 0, value: [0, 15.01] })
    expect(tooltip).toContain('(z +0.03)')
    expect(spec.table.rows[0]![3]).toBe('+0.03')

    render(
      <LeveyJenningsReadings
        readings={chartReadings([exact])}
        valueTitle="Glucose (mmol/L)"
        decimals={1}
        caption="Glucose level 2 readings"
      />,
    )
    const row = screen
      .getByRole('rowheader', { name: (name) => asRead(name) === '20 Aug 2026, 07:30' })
      .closest('tr')!
    expect(within(row).getByText('+0.03')).toBeInTheDocument()
  })
})

describe('Readings as recorded (UI review, round 2)', () => {
  it('two readings either side of −2 SD never read the same in the Readings table', () => {
    const creatinine = lot('cre', 'CRE-L1-2611', 1, {
      test: 'creatinine',
      targetMean: 80,
      targetSd: 3,
    })
    const readings = chartReadings([
      chart(
        creatinine,
        [
          point('past', '2026-09-15T11:30:00Z', 73.99, ['1-2s'], { zScore: -2.0033 }),
          point('inside', '2026-09-16T11:30:00Z', 74.01, [], { zScore: -1.9967 }),
        ],
        [],
      ),
    ])
    render(
      <LeveyJenningsReadings
        readings={readings}
        valueTitle="Creatinine (µmol/L)"
        decimals={0}
        caption="Creatinine level 1 readings"
      />,
    )
    const cells = (dateTime: string) =>
      within(
        screen.getByRole('rowheader', { name: (name) => asRead(name) === dateTime }).closest('tr')!,
      )
        .getAllByRole('cell')
        .map((cell) => cell.textContent)
    expect(cells('15 Sep 2026, 07:30').slice(1, 4)).toEqual(['73.99', '−2.003', '1-2s'])
    expect(cells('16 Sep 2026, 07:30').slice(1, 3)).toEqual(['74.01', '−1.997'])
  })

  it('pads a lot’s values to its largest recorded precision, per lot (UI review, round 3)', () => {
    const glucose = lot('glu', 'GLU-L2-2611', 2)
    const older = lot('old', 'GLU-L2-2608', 2, { validTo: '2026-08-20T04:00:00Z' })
    const readings = chartReadings([
      chart(older, [point('o', '2026-08-18T11:30:00Z', 14.7)], []),
      chart(
        glucose,
        [point('a', '2026-08-21T11:30:00Z', 15.48), point('b', '2026-08-22T11:30:00Z', 15.6)],
        [],
      ),
    ])
    render(
      <LeveyJenningsReadings
        readings={readings}
        valueTitle="Glucose (mmol/L)"
        decimals={1}
        caption="Glucose level 2 readings"
      />,
    )
    const value = (dateTime: string) =>
      within(
        screen.getByRole('rowheader', { name: (name) => asRead(name) === dateTime }).closest('tr')!,
      ).getAllByRole('cell')[1]!.textContent
    expect(value('21 Aug 2026, 07:30')).toBe('15.48')
    expect(value('22 Aug 2026, 07:30')).toBe('15.60')
    // The other lot keeps its own precision.
    expect(value('18 Aug 2026, 07:30')).toBe('14.7')
  })

  it('never rounds a reading to a cached lot precision lower than its own (Codex round 5)', () => {
    const glucose = lot('glu', 'GLU-L2-2611', 2)
    render(
      <LeveyJenningsReadings
        readings={chartReadings([chart(glucose, [point('a', '2026-08-21T11:30:00Z', 15.48)], [])])}
        valueTitle="Glucose (mmol/L)"
        decimals={1}
        caption="Glucose level 2 readings"
        lotDecimals={new Map([['glu', 0]])}
      />,
    )
    const cells = within(
      screen
        .getByRole('rowheader', { name: (name) => asRead(name) === '21 Aug 2026, 07:30' })
        .closest('tr')!,
    ).getAllByRole('cell')
    expect(cells[1]!.textContent).toBe('15.48')
  })

  it('pads to each lot’s precision over all its readings when given, in the table and the chart (round 4)', () => {
    const glucose = lot('glu', 'GLU-L2-2611', 2)
    const older = lot('old', 'GLU-L2-2608', 2, { validTo: '2026-08-20T04:00:00Z' })
    const charts = [
      chart(older, [point('o', '2026-08-18T11:30:00Z', 14.7)], []),
      chart(glucose, [point('b', '2026-08-22T11:30:00Z', 15.6)], []),
    ]
    // The whole lots record 3 and 2 decimals elsewhere, outside the period shown.
    const lotDecimals = new Map([
      ['old', 3],
      ['glu', 2],
    ])
    render(
      <LeveyJenningsReadings
        readings={chartReadings(charts)}
        valueTitle="Glucose (mmol/L)"
        decimals={1}
        caption="Glucose level 2 readings"
        lotDecimals={lotDecimals}
      />,
    )
    const value = (dateTime: string) =>
      within(
        screen.getByRole('rowheader', { name: (name) => asRead(name) === dateTime }).closest('tr')!,
      ).getAllByRole('cell')[1]!.textContent
    expect(value('18 Aug 2026, 07:30')).toBe('14.700')
    expect(value('22 Aug 2026, 07:30')).toBe('15.60')
    // The chart is given the same, by lot number.
    const input = chartInput(
      { name: 'Glucose', unit: 'mmol/L', displayDecimals: 1 },
      2,
      charts,
      lotDecimals,
    )
    expect(input.lotDecimals).toEqual(
      new Map([
        ['GLU-L2-2608', 3],
        ['GLU-L2-2611', 2],
      ]),
    )
    const spec = leveyJenningsChart(input)
    expect(spec.table.rows.map((row) => row.join(' | '))).toEqual([
      expect.stringContaining('14.700'),
      expect.stringContaining('15.60'),
    ])
  })
})

describe('lotPeriodText and levelLots', () => {
  it('says when a lot was in use, in Guyana days', () => {
    expect(asRead(lotPeriodText(NEW))).toBe('In use since 20 Aug 2026.')
    expect(asRead(lotPeriodText(OLD))).toBe('In use 23 May – 19 Aug 2026.')
  })

  it('finds the lot of each level used alongside the current one', () => {
    const lots = [
      lot('l1-old', 'GLU-L1-2608', 1, {
        validFrom: '2026-05-23T04:00:00Z',
        validTo: '2026-08-20T04:00:00Z',
      }),
      lot('l1-new', 'GLU-L1-2611', 1),
      OLD,
      NEW,
      lot('kit', 'NS1-POS', 0, { controlType: 'categorical', level: null }),
    ]
    expect(levelLots(lots, NEW).map((l) => l.id)).toEqual(['l1-new', 'lot-new'])
    expect(levelLots(lots, OLD).map((l) => l.id)).toEqual(['l1-old', 'lot-old'])
    expect(levelLots([NEW], NEW).map((l) => l.id)).toEqual(['lot-new'])
  })

  it('lists the limit controls of the test for a limit lot, never a numeric level (S3.13 U4b1b)', () => {
    const elisa = (id: string, level: number, controlName: string) =>
      lot(id, 'HIVE-2611', level, {
        ...ELISA_AG_PC,
        id,
        level,
        controlName,
      })
    const lots = [
      elisa('e3', 3, 'Antibody positive control'),
      elisa('e1', 1, 'Negative control mean'),
      ELISA_AG_PC,
      elisa('e2', 2, 'Highest negative control'),
      // A numeric level of another test, and a numeric lot faked onto the same test: never listed.
      NEW,
      lot('odd', 'HIVE-N-2611', 5, { ...ELISA_AG_PC, id: 'odd', level: 5, controlType: 'numeric' }),
    ]
    expect(levelLots(lots, ELISA_AG_PC).map((l) => l.id)).toEqual(['e1', 'e2', 'e3', 'elisa-4'])
    // A numeric chart's switch never lists a limit control of the same test.
    expect(levelLots(lots, lots[5]!).map((l) => l.id)).toEqual(['odd'])
  })
})

describe('qcDisplay', () => {
  it('lists reject rules first and puts the kit-control mismatch in words', () => {
    expect(rulesText(['1-2s', '1-3s'])).toBe('1-3s, 1-2s')
    expect(rulesText(['10x', '4-1s'])).toBe('4-1s, 10x')
    expect(rulesText(['KIT_CONTROL_MISMATCH'])).toBe('kit control mismatch')
    expect(rulesText(['KIT_LIMIT'])).toBe('outside kit limit')
    expect(rulesText([])).toBe('')
  })

  it('names the chart each control type opens; a kit control opens none (S3.13 U4b2)', () => {
    expect(chartName('numeric')).toBe('Levey-Jennings chart')
    expect(chartName('limit')).toBe('control chart')
    expect(chartName('categorical')).toBeNull()
    expect([hasChart('numeric'), hasChart('limit'), hasChart('categorical')]).toEqual([
      true,
      true,
      false,
    ])
  })

  it('captions the runs table by the charts its links open (S3.13 U4b browser review)', () => {
    const run = (...types: QcLot['controlType'][]) => ({
      readings: types.map((controlType) => ({ controlType }) as QcReading),
    })
    expect(runsCaption('Serology', [run('limit', 'limit')], false)).toBe(
      'QC runs in Serology, newest first. Select a control to open its chart.',
    )
    expect(runsCaption('Serology', [run('limit'), run('numeric')], true)).toBe(
      'QC runs in Serology, newest first. Select a level or control to open its chart.',
    )
    expect(runsCaption('Haematology/Chemistry', [run('numeric', 'numeric')], true)).toBe(
      'QC runs in Haematology/Chemistry, newest first. Select a level to open its Levey-Jennings chart.',
    )
    expect(runsCaption('Serology', [run('categorical')], false)).toBe(
      'QC runs in Serology, newest first.',
    )
  })

  it('names readings', () => {
    expect(readingName({ controlType: 'numeric', level: 2, controlName: null })).toBe('Level 2')
    expect(
      readingName({ controlType: 'categorical', level: null, controlName: 'Positive control' }),
    ).toBe('Positive control')
    // A limit control has a level and a name: the name (S3.13 U4b1b).
    expect(
      readingName({ controlType: 'limit', level: 4, controlName: 'Antigen positive control' }),
    ).toBe('Antigen positive control')
  })
})
