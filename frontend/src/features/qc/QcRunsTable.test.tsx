import { render, screen, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'

import type { TestDefinition } from '@/api/entry'
import type { QcLot, QcReading, QcRun } from '@/api/qc'

import { QcRunsTable } from './QcRunsTable'
import { asRead } from '@/test/text'

/*
 * The runs list shows control values as recorded (S2.9a UI review, round 3):
 * two creatinine readings either side of −2 SD (73.99, a warning, and 74.01,
 * accepted) never both read "74 µmol/L", and a lot's values are padded to
 * its largest recorded precision so the decimals line up.
 */

const CREATININE: TestDefinition = {
  code: 'creatinine',
  name: 'Creatinine',
  resultType: 'numeric',
  formSchemaVersion: 1,
  unit: 'µmol/L',
  displayDecimals: 0,
  retired: false,
}

const reading = (
  id: string,
  lotId: string,
  level: number,
  value: number,
  rules: string[] = [],
): QcReading => ({
  id,
  lotId,
  lotNo: lotId === 'l1' ? 'CRE-L1-2611' : 'CRE-L2-2611',
  level,
  controlType: 'numeric',
  controlName: null,
  expectedValue: null,
  measuredAt: '2026-09-16T11:30:00Z',
  valueNumeric: value,
  valueText: null,
  zScore: 0,
  violations: rules,
  evaluatedAt: '2026-09-16T11:30:00Z',
})

const run = (id: string, runAt: string, status: QcRun['status'], readings: QcReading[]): QcRun => ({
  id,
  department: 'haem-chem',
  test: 'creatinine',
  runAt,
  status,
  reviewState: 'NONE',
  readings,
})

function renderRuns(runs: QcRun[], options: { lotDecimals?: ReadonlyMap<string, number> } = {}) {
  render(
    <QcRunsTable
      runs={runs}
      lotDecimals={options.lotDecimals}
      tests={new Map([['creatinine', CREATININE]])}
      caption="QC runs"
      problemsTitle="Rules broken"
      codeText={(_, code) => code}
      renderChartLink={(_, __, text) => <span>{text}</span>}
    />,
  )
  return (dateTime: string) =>
    screen
      .getByRole('rowheader', { name: (name) => asRead(name) === dateTime })
      .closest('tr') as HTMLElement
}

describe('QcRunsTable values as recorded', () => {
  it('shows 73.99 (warning) and 74.01 (accepted) as recorded, never both "74"', () => {
    const row = renderRuns([
      run('a', '2026-09-16T11:30:00Z', 'ACCEPTED', [
        reading('r1', 'l1', 1, 74.01),
        reading('r2', 'l2', 2, 450),
      ]),
      run('b', '2026-09-15T11:30:00Z', 'WARNING', [
        reading('r3', 'l1', 1, 73.99, ['1-2s']),
        reading('r4', 'l2', 2, 452),
      ]),
    ])
    expect(within(row('16 Sep 2026, 07:30')).getByText(/^74\.01/)).toBeVisible()
    expect(within(row('15 Sep 2026, 07:30')).getByText(/^73\.99/)).toBeVisible()
    expect(screen.queryByText(/^74 µmol\/L/)).not.toBeInTheDocument()
    // Level 2 (recorded whole) keeps the test's 0 decimals.
    expect(within(row('16 Sep 2026, 07:30')).getByText(/^450/)).toHaveTextContent('450 µmol/L')
    // "Level 1" stays whole, and its value keeps its unit (browser review).
    const first = row('16 Sep 2026, 07:30')
    for (const name of first.querySelectorAll('[data-slot="qc-reading-name"]')) {
      expect(name).toHaveClass('whitespace-nowrap')
    }
    for (const value of first.querySelectorAll('[data-slot="qc-reading-value"]')) {
      expect(value).toHaveClass('whitespace-nowrap')
    }
  })

  it('pads to the lot’s precision over all its readings when given, not just this page’s', () => {
    const row = renderRuns(
      [run('a', '2026-09-16T11:30:00Z', 'ACCEPTED', [reading('r1', 'l1', 1, 80.5)])],
      {
        lotDecimals: new Map([['l1', 3]]),
      },
    )
    expect(row('16 Sep 2026, 07:30')).toHaveTextContent('80.500 µmol/L')
  })

  it('never rounds a reading to a cached lot precision lower than its own (Codex round 5)', () => {
    const row = renderRuns(
      [run('a', '2026-09-16T11:30:00Z', 'WARNING', [reading('r1', 'l1', 1, 74.01, ['1-2s'])])],
      { lotDecimals: new Map([['l1', 0]]) },
    )
    expect(row('16 Sep 2026, 07:30')).toHaveTextContent('74.01 µmol/L')
    expect(screen.queryByText(/^74 µmol\/L/)).not.toBeInTheDocument()
  })

  it('pads a lot’s values to its largest recorded precision, so the decimals line up', () => {
    const row = renderRuns([
      run('a', '2026-09-16T11:30:00Z', 'ACCEPTED', [reading('r1', 'l1', 1, 80.5)]),
      run('b', '2026-09-15T11:30:00Z', 'ACCEPTED', [reading('r2', 'l1', 1, 79.125)]),
      run('c', '2026-09-14T11:30:00Z', 'ACCEPTED', [reading('r3', 'l1', 1, 81)]),
    ])
    expect(row('16 Sep 2026, 07:30')).toHaveTextContent('80.500 µmol/L')
    expect(row('15 Sep 2026, 07:30')).toHaveTextContent('79.125 µmol/L')
    expect(row('14 Sep 2026, 07:30')).toHaveTextContent('81.000 µmol/L')
  })
})

describe('QcRunsTable limit controls (HIV Ag/Ab ELISA, S3.13 U4b1b)', () => {
  const ELISA_TEST: TestDefinition = {
    code: 'hiv_elisa',
    name: 'HIV Ag/Ab ELISA',
    resultType: 'qualitative',
    formSchemaVersion: 1,
    unit: null,
    displayDecimals: null,
    retired: false,
  }
  const limitLot = (level: number, controlName: string): QcLot => ({
    id: `hive-${level}`,
    department: 'serology',
    test: 'hiv_elisa',
    controlType: 'limit',
    controlName,
    expectedValue: null,
    level,
    lotNo: 'HIVE-2611',
    targetMean: null,
    targetSd: null,
    limitSide: level <= 2 ? 'below' : 'above',
    limitValue: level === 1 ? 0.15 : level === 2 ? 0.17 : 0.9,
    unit: 'OD',
    displayDecimals: 3,
    validFrom: '2026-05-23T04:00:00Z',
    validTo: null,
  })
  const LOTS = [
    limitLot(1, 'Negative control mean'),
    limitLot(2, 'Highest negative control'),
    limitLot(3, 'Antibody positive control'),
    limitLot(4, 'Antigen positive control'),
  ]
  const values = [0.07, 0.094, 2.12, 0.84]
  const elisaRun: QcRun = {
    id: 'elisa-run',
    department: 'serology',
    test: 'hiv_elisa',
    runAt: '2026-09-01T14:00:00Z',
    status: 'REJECTED',
    reviewState: 'CLOSED',
    readings: LOTS.map((lot, index) => ({
      id: `e${lot.level}`,
      lotId: lot.id,
      lotNo: lot.lotNo,
      level: lot.level,
      controlType: 'limit',
      controlName: lot.controlName,
      expectedValue: null,
      measuredAt: '2026-09-01T14:00:00Z',
      valueNumeric: values[index]!,
      valueText: null,
      zScore: null,
      violations: lot.level === 4 ? ['KIT_LIMIT'] : [],
      evaluatedAt: '2026-09-01T14:00:00Z',
    })),
  }

  function renderElisa(lots?: ReadonlyMap<string, QcLot>) {
    const linked: string[] = []
    render(
      <QcRunsTable
        runs={[elisaRun]}
        lots={lots}
        tests={new Map([['hiv_elisa', ELISA_TEST]])}
        caption="QC runs"
        problemsTitle="Problems found"
        codeText={(_, code) => code}
        renderChartLink={(_, reading, text) => {
          linked.push(reading.id)
          return <a href="#chart">{text}</a>
        }}
      />,
    )
    const row = screen
      .getByRole('rowheader', { name: (name) => asRead(name) === '1 Sep 2026, 10:00' })
      .closest('tr') as HTMLElement
    return { row, linked }
  }

  it('names each control and shows its optical density in the lot’s unit and decimals', () => {
    const { row, linked } = renderElisa(new Map(LOTS.map((lot) => [lot.id, lot])))
    const items = within(row).getAllByRole('listitem')
    expect(items.slice(0, 4).map((item) => asRead(item.textContent ?? ''))).toEqual([
      'Negative control mean0.070 OD',
      'Highest negative control0.094 OD',
      'Antibody positive control2.120 OD',
      'Antigen positive control0.840 OD',
    ])
    // No z-score and no "Level 4": a limit control is named, never numbered.
    expect(row).not.toHaveTextContent(/Level \d|SD/)
    // The rule in words, by the control's name.
    expect(within(row).getByText('Antigen positive control: outside kit limit')).toBeVisible()
    // Each control links to its kit limit chart (U4b2), named by the control.
    expect(linked).toEqual(['e1', 'e2', 'e3', 'e4'])
    expect(
      within(row)
        .getAllByRole('link')
        .map((link) => link.textContent),
    ).toEqual([
      'Negative control mean',
      'Highest negative control',
      'Antibody positive control',
      'Antigen positive control',
    ])
  })

  it('shows a lot without display decimals or unit as recorded, never rounded to 1 (U4b review)', () => {
    const bare = new Map(
      LOTS.map((lot) => [lot.id, { ...lot, displayDecimals: null, unit: null }] as const),
    )
    const { row } = renderElisa(bare)
    expect(within(row).getAllByRole('listitem')[3]).toHaveTextContent(
      /^Antigen positive control0\.84$/,
    )
    expect(within(row).getAllByRole('listitem')[0]).toHaveTextContent(
      /^Negative control mean0\.07$/,
    )
    expect(row).not.toHaveTextContent('OD')
  })

  it('keeps each value with its unit and lets control names wrap, so the cell never overflows (browser review)', () => {
    const { row } = renderElisa(new Map(LOTS.map((lot) => [lot.id, lot])))
    const list = row.querySelector('[data-slot="qc-readings"]')!
    // Neither column may shrink below its narrowest content (no minmax(0, …) track).
    expect(list).toHaveClass(
      'grid-cols-[minmax(min-content,max-content)_minmax(min-content,max-content)]',
    )
    expect(list.className).not.toContain('minmax(0')
    const values = [...row.querySelectorAll('[data-slot="qc-reading-value"]')]
    expect(values).toHaveLength(4)
    for (const value of values) {
      expect(value).toHaveClass('whitespace-nowrap')
      expect(value).toHaveTextContent(/^\d\.\d{3} OD$/)
    }
    // A control's name may wrap; it is never kept on one line.
    for (const name of row.querySelectorAll('[data-slot="qc-reading-name"]')) {
      expect(name).not.toHaveClass('whitespace-nowrap')
    }
  })

  it('shows the values as recorded, without a unit, while the lots are not known', () => {
    // The runs page waits for the lots before it shows rows; the table never invents a unit.
    const { row } = renderElisa()
    expect(within(row).getAllByRole('listitem')[3]).toHaveTextContent(
      /^Antigen positive control0\.84$/,
    )
    expect(row).not.toHaveTextContent('OD')
  })
})
