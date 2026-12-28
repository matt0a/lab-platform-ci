import { render, screen } from '@testing-library/react'
import { useForm } from 'react-hook-form'
import { describe, expect, it } from 'vitest'

import type { TestDefinition } from '@/api/entry'
import type { QcLot } from '@/api/qc'
import { leveyJenningsChart } from '@/components/charts/leveyJenningsChart'

import { QcControlField } from './QcControlField'
import type { QcControl, QcRunValues } from './qcRunModel'

/*
 * The target line under a numeric control on the QC entry form (S3.6, from
 * the S3.13 U1 reviews): the SD is written with the decimals the chart's
 * Targets note uses, so "SD 0.03" on the form and "SD 0.030" on the chart no
 * longer disagree; the mean keeps the test's decimals; a stored target is
 * never rounded. Synthetic lots only.
 */

const CREATININE: TestDefinition = {
  code: 'creatinine',
  name: 'Creatinine',
  resultType: 'numeric',
  formSchemaVersion: 2,
  unit: 'mg/dL',
  displayDecimals: 2,
  retired: false,
}

const GLUCOSE: TestDefinition = {
  ...CREATININE,
  code: 'glucose',
  name: 'Glucose',
  unit: 'mmol/L',
  displayDecimals: 1,
}

function lot(lotNo: string, mean: number, sd: number, test = 'creatinine'): QcLot {
  return {
    id: '00000000-0000-7000-a000-0000000000c1',
    department: 'haem-chem',
    test,
    controlType: 'numeric',
    controlName: null,
    expectedValue: null,
    level: 1,
    lotNo,
    targetMean: mean,
    targetSd: sd,
    limitSide: null,
    limitValue: null,
    unit: null,
    displayDecimals: null,
    validFrom: '2026-08-20T04:00:00Z',
    validTo: null,
  }
}

function Harness({ control, test }: { control: QcControl; test: TestDefinition }) {
  const { register } = useForm<QcRunValues>()
  return (
    <QcControlField
      control={control}
      test={test}
      form={undefined}
      range={null}
      value=""
      error={undefined}
      register={register}
    />
  )
}

function hintFor(test: TestDefinition, qcLot: QcLot) {
  render(
    <Harness
      control={{ key: 'level-1', name: 'Level 1', type: 'numeric', lot: qcLot }}
      test={test}
    />,
  )
  const field = screen.getByRole('textbox', { name: `Level 1 (${test.unit})` })
  return field
}

/** The chart's Targets note for the same lot, as the Levey-Jennings page writes it. */
function chartTargets(test: TestDefinition, qcLot: QcLot): string {
  const spec = leveyJenningsChart({
    analyte: test.name,
    levelName: 'Level 1',
    unit: test.unit ?? '',
    decimals: test.displayDecimals ?? 2,
    lots: [{ lot: qcLot.lotNo, mean: qcLot.targetMean!, sd: qcLot.targetSd! }],
    readings: [],
  })
  return spec.notes.find((note) => note.startsWith('Targets: ')) ?? ''
}

describe('QC entry target line (S3.6)', () => {
  it('writes a creatinine SD of 0.03 as 0.030, as the chart does, with the mean at 0.90', () => {
    const qcLot = lot('CRE-L1-2611', 0.9, 0.03)
    expect(hintFor(CREATININE, qcLot)).toHaveAccessibleDescription(
      'Lot CRE-L1-2611: target mean 0.90 mg/dL, SD 0.030 mg/dL.',
    )
    expect(chartTargets(CREATININE, qcLot).replace(/\u00a0/g, ' ')).toBe(
      'Targets: lot CRE-L1-2611 mean 0.90 mg/dL, SD 0.030 mg/dL.',
    )
  })

  it('writes glucose SDs as the chart does (0.15, 0.40), the means with the test’s one decimal', () => {
    const level1 = lot('GLU-L1-2611', 5.0, 0.15, 'glucose')
    const { unmount } = render(
      <Harness
        control={{ key: 'level-1', name: 'Level 1', type: 'numeric', lot: level1 }}
        test={GLUCOSE}
      />,
    )
    expect(screen.getByRole('textbox', { name: 'Level 1 (mmol/L)' })).toHaveAccessibleDescription(
      'Lot GLU-L1-2611: target mean 5.0 mmol/L, SD 0.15 mmol/L.',
    )
    unmount()
    expect(hintFor(GLUCOSE, lot('GLU-L2-2611', 15.0, 0.4, 'glucose'))).toHaveAccessibleDescription(
      'Lot GLU-L2-2611: target mean 15.0 mmol/L, SD 0.40 mmol/L.',
    )
  })

  it('never rounds a stored target: every decimal it was set with is shown', () => {
    expect(hintFor(CREATININE, lot('CRE-L1-2612', 0.9125, 0.0312))).toHaveAccessibleDescription(
      'Lot CRE-L1-2612: target mean 0.9125 mg/dL, SD 0.0312 mg/dL.',
    )
  })

  it('keeps five and more decimals, and a very small SD, exactly as stored, as the chart does (S3.6 review)', () => {
    const cases = [
      [
        0.91256,
        0.03125,
        'target mean 0.91256 mg/dL, SD 0.03125 mg/dL.',
        'mean 0.91256 mg/dL, SD 0.03125 mg/dL.',
      ],
      [
        0.9,
        0.00001,
        'target mean 0.90 mg/dL, SD 0.00001 mg/dL.',
        'mean 0.900 mg/dL, SD 0.00001 mg/dL.',
      ],
      [
        0.9,
        1.5e-7,
        'target mean 0.90 mg/dL, SD 0.00000015 mg/dL.',
        'mean 0.900 mg/dL, SD 0.00000015 mg/dL.',
      ],
    ] as const
    for (const [mean, sd, hint, chart] of cases) {
      const qcLot = lot('CRE-L1-2612', mean, sd)
      const { unmount } = render(
        <Harness
          control={{ key: 'level-1', name: 'Level 1', type: 'numeric', lot: qcLot }}
          test={CREATININE}
        />,
      )
      expect(screen.getByRole('textbox', { name: 'Level 1 (mg/dL)' })).toHaveAccessibleDescription(
        `Lot CRE-L1-2612: ${hint}`,
      )
      unmount()
      expect(chartTargets(CREATININE, qcLot).replace(/\u00a0/g, ' ')).toBe(
        `Targets: lot CRE-L1-2612 ${chart}`,
      )
    }
  })
})
