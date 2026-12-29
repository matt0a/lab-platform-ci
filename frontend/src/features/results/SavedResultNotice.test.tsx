import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'

import { buildFormModel } from '@/features/forms/formModel'
import { configuredForms, resultFixture } from '@/test/entryBackend'

import { SavedResultNotice } from './SavedResultNotice'

function modelOf(department: string, test: string) {
  const form = configuredForms(department).find((candidate) => candidate.test.code === test)!
  return buildFormModel(form.schema, form.ui)
}

describe('SavedResultNotice (S1.13b)', () => {
  it('shows a measured value with its unit and the flags in words', () => {
    render(
      <SavedResultNotice
        result={resultFixture({ valueNumeric: 7.2, flags: ['HIGH'] })}
        model={modelOf('haem-chem', 'glucose')}
        decimals={1}
      />,
    )
    expect(screen.getByText('Result saved: Glucose for NPHRL-261118-0001')).toBeVisible()
    expect(screen.getByText(/Glucose: 7\.2 mmol\/L\./)).toBeVisible()
    expect(screen.getByText('High')).toBeVisible()
  })

  it('says "No flags." for a measured value within range', () => {
    render(
      <SavedResultNotice
        result={resultFixture({ valueNumeric: 5.0, flags: [] })}
        model={modelOf('haem-chem', 'glucose')}
        decimals={1}
      />,
    )
    expect(screen.getByText('No flags.')).toBeVisible()
  })

  it('shows the RPR interpretation with its titre, and no flags line', () => {
    render(
      <SavedResultNotice
        result={resultFixture({
          test: 'syphilis_rpr',
          testName: 'Syphilis RPR',
          resultType: 'qualitative',
          unit: null,
          valueNumeric: 8,
          interpretation: 'REACTIVE',
          flags: [],
        })}
        model={modelOf('serology', 'syphilis_rpr')}
        decimals={null}
      />,
    )
    expect(screen.getByText(/Syphilis RPR: Reactive 1:8\./)).toBeVisible()
    expect(screen.queryByText(/Flags|No flags/)).not.toBeInTheDocument()
  })

  it('shows the Dengue NS1 interpretation with its index value', () => {
    render(
      <SavedResultNotice
        result={resultFixture({
          test: 'dengue_ns1',
          testName: 'Dengue NS1 antigen',
          resultType: 'qualitative',
          unit: null,
          valueNumeric: 2.45,
          interpretation: 'POS',
          flags: [],
        })}
        model={modelOf('serology', 'dengue_ns1')}
        decimals={null}
        earlier
      />,
    )
    expect(
      screen.getByText('Saved earlier: Dengue NS1 antigen for NPHRL-261118-0001'),
    ).toBeVisible()
    expect(screen.getByText(/Dengue NS1 antigen: Positive, index value 2\.45\./)).toBeVisible()
  })
})
