import { render, screen, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'

import type { TestDefinition } from '@/api/entry'
import type { QcReading, QcRun } from '@/api/qc'
import { ELISA_LOTS, LOTS } from '@/test/qcBackend'
import { asRead } from '@/test/text'

import { QcRunOutcome } from './QcRunOutcome'

/*
 * The saved run's notice (plan S2.9b) words each reading by its control type
 * (S3.13 U4b1b): a numeric level in the test's unit with its z-score; a limit
 * control by name in its lot's unit and decimals, with no z-score; a kit
 * control's coded reading and what it should read. Synthetic runs.
 */

const RUN_AT = '2026-11-18T14:00:00Z'

const reading = (overrides: Partial<QcReading>): QcReading => ({
  id: 'r',
  lotId: 'l',
  lotNo: 'LOT',
  level: null,
  controlType: 'numeric',
  controlName: null,
  expectedValue: null,
  measuredAt: RUN_AT,
  valueNumeric: null,
  valueText: null,
  zScore: null,
  violations: [],
  evaluatedAt: RUN_AT,
  ...overrides,
})

const run = (test: string, readings: QcReading[], status: QcRun['status'] = 'ACCEPTED'): QcRun => ({
  id: 'run',
  department: test === 'glucose' ? 'haem-chem' : 'serology',
  test,
  runAt: RUN_AT,
  status,
  reviewState: status === 'REJECTED' ? 'OPEN' : 'NONE',
  readings,
})

const test = (code: string, name: string, unit: string | null, decimals: number | null) =>
  ({
    code,
    name,
    resultType: unit ? 'numeric' : 'qualitative',
    formSchemaVersion: 1,
    unit,
    displayDecimals: decimals,
    retired: false,
  }) satisfies TestDefinition

const items = () => screen.getAllByRole('listitem').map((item) => asRead(item.textContent ?? ''))

describe('QcRunOutcome', () => {
  describe('the notice’s frame by verdict (S3.6)', () => {
    const glucose = test('glucose', 'Glucose', 'mmol/L', 1)
    const level1 = (violations: string[]) =>
      reading({ lotId: LOTS.glucoseL1.id, level: 1, valueNumeric: 5.6, zScore: 4, violations })
    const notice = () => document.querySelector('[data-outcome="qc-run"]') as HTMLElement
    const icon = () => notice().querySelector('svg')

    it('a rejected run: saved, but not framed as a success: the warning frame and icon, with the Rejected and Open badges and the sentence', () => {
      render(
        <QcRunOutcome
          run={run('glucose', [level1(['1-3s'])], 'REJECTED')}
          test={glucose}
          heading="Saved"
          codeText={(code) => code}
        />,
      )
      expect(notice()).toHaveAttribute('data-variant', 'warning')
      expect(notice()).not.toHaveClass('bg-success-bg')
      expect(icon()).toHaveClass('lucide-triangle-alert')
      expect(asRead(notice().textContent ?? '')).toMatch(
        /^Saved: the glucose QC run of 18 Nov 2026, 10:00/,
      )
      expect(within(notice()).getByText('Rejected')).toHaveAttribute('data-variant', 'error')
      expect(within(notice()).getByText('Open')).toHaveAttribute('data-slot', 'badge')
      expect(notice()).toHaveTextContent(
        'The run is rejected and its review is open. A lab head records the corrective action on the Quality control page.',
      )
    })

    it.each([
      ['ACCEPTED', []],
      ['WARNING', ['1-2s']],
    ] as const)('a run %s: the success frame and check icon', (status, violations) => {
      render(
        <QcRunOutcome
          run={run('glucose', [level1([...violations])], status)}
          test={glucose}
          heading="Saved"
          codeText={(code) => code}
        />,
      )
      expect(notice()).toHaveAttribute('data-variant', 'success')
      expect(icon()).toHaveClass('lucide-circle-check')
    })
  })

  it('a numeric level: its value in the test’s unit with its z-score', () => {
    render(
      <QcRunOutcome
        run={run('glucose', [
          reading({
            lotId: LOTS.glucoseL1.id,
            level: 1,
            valueNumeric: 5.1,
            zScore: 0.6667,
          }),
        ])}
        test={test('glucose', 'Glucose', 'mmol/L', 1)}
        heading="Saved"
        codeText={(code) => code}
      />,
    )
    expect(items()).toEqual(['Level 1: 5.1 mmol/L (+0.67 SD). No rules broken.'])
  })

  it('a limit control: by name, in its lot’s unit and decimals, with no z-score (S3.13 U4b1b)', () => {
    const lot = ELISA_LOTS.antigenPositive
    render(
      <QcRunOutcome
        run={run(
          'hiv_elisa',
          [
            reading({
              lotId: lot.id,
              level: 4,
              controlType: 'limit',
              controlName: 'Antigen positive control',
              valueNumeric: 0.84,
              violations: ['KIT_LIMIT'],
            }),
          ],
          'REJECTED',
        )}
        test={test('hiv_elisa', 'HIV Ag/Ab ELISA', null, null)}
        lots={Object.values(ELISA_LOTS)}
        heading="Saved"
        codeText={(code) => code}
      />,
    )
    expect(items()).toEqual([
      'Antigen positive control: 0.840 OD. Rules broken: outside kit limit.',
    ])
    expect(screen.queryByText(/SD|Level 4/)).not.toBeInTheDocument()
  })

  it('a limit control whose lot has no display decimals or unit: as recorded, no unit (U4b review)', () => {
    const lot = { ...ELISA_LOTS.antigenPositive, displayDecimals: null, unit: null }
    render(
      <QcRunOutcome
        run={run('hiv_elisa', [
          reading({
            lotId: lot.id,
            level: 4,
            controlType: 'limit',
            controlName: 'Antigen positive control',
            valueNumeric: 0.84,
            violations: ['KIT_LIMIT'],
          }),
        ])}
        test={test('hiv_elisa', 'HIV Ag/Ab ELISA', null, null)}
        lots={[lot]}
        heading="Saved"
        codeText={(code) => code}
      />,
    )
    expect(items()).toEqual(['Antigen positive control: 0.84. Rules broken: outside kit limit.'])
  })

  it('a kit control: its reading in words and what it should read', () => {
    render(
      <QcRunOutcome
        run={run('dengue_igm', [
          reading({
            lotId: LOTS.denguePositive.id,
            controlType: 'categorical',
            controlName: 'Positive control',
            expectedValue: 'POSITIVE',
            valueText: 'POSITIVE',
          }),
        ])}
        test={test('dengue_igm', 'Dengue IgM ELISA', null, null)}
        heading="Saved"
        codeText={(code) => (code === 'POSITIVE' ? 'Positive' : code)}
      />,
    )
    expect(items()).toEqual(['Positive control: Positive (expected Positive). No rules broken.'])
  })
})
