import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { useForm, useWatch } from 'react-hook-form'
import { describe, expect, it } from 'vitest'

import { configuredForms, DEPARTMENT_CODES } from '@/test/entryBackend'

import { attributeFieldId, attributePath, attributesResolver } from './ajvResolver'
import {
  buildFormModel,
  emptyFormValues,
  requiredFields,
  toDocument,
  type AttributeValues,
  type FormModel,
} from './formModel'
import { hintBesideNote, type PatientSex } from './fieldText'
import { SchemaForm } from './SchemaForm'

const forms = DEPARTMENT_CODES.flatMap((department) => configuredForms(department))

function modelOf(test: string): FormModel {
  const form = forms.find((candidate) => candidate.test.code === test)!
  return buildFormModel(form.schema, form.ui)
}

function Harness({ model, sex }: { model: FormModel; sex?: PatientSex | null }) {
  const { register, handleSubmit, control, formState } = useForm<{ attributes: AttributeValues }>({
    resolver: attributesResolver(model),
    defaultValues: { attributes: emptyFormValues(model) },
  })
  const attributes = useWatch({ control, name: 'attributes' })
  return (
    <form noValidate onSubmit={(event) => void handleSubmit(() => {})(event)}>
      <SchemaForm
        model={model}
        register={(name) => register(attributePath(name) as `attributes.${string}`)}
        errorFor={(name) => formState.errors.attributes?.[name]?.message}
        required={requiredFields(model, toDocument(model, attributes))}
        document={toDocument(model, attributes)}
        sex={sex}
      />
      <button type="submit">Save result</button>
    </form>
  )
}

describe('hintBesideNote (S2.15b UI review)', () => {
  it('puts the note first and drops a help sentence that says it again', () => {
    expect(
      hintBesideNote(
        'Only for a reactive result.',
        'Highest dilution that is still reactive. Reactive results only; leave empty for non-reactive results.',
      ),
    ).toBe('Only for a reactive result. Highest dilution that is still reactive.')
    expect(
      hintBesideNote(
        'Not used for RDT.',
        'Sample OD divided by the cut-off. ELISA only; leave empty for RDT. Plausible range 0.00 to 20.00.',
      ),
    ).toBe('Not used for RDT. Sample OD divided by the cut-off. Plausible range 0.00 to 20.00.')
  })

  it('keeps help that limits nothing, or limits it to another choice', () => {
    expect(hintBesideNote('Not used for RDT.', 'Technical notes only. Do not enter names.')).toBe(
      'Not used for RDT. Technical notes only. Do not enter names.',
    )
    expect(hintBesideNote('Only for a reactive result.', undefined)).toBe(
      'Only for a reactive result.',
    )
    expect(hintBesideNote('Only when the specimen type is Other.', 'Free text.')).toBe(
      'Only when the specimen type is Other. Free text.',
    )
  })
})

describe('SchemaForm renders all seven forms', () => {
  it('has the seven demo tests', () => {
    expect(forms.map((form) => form.test.code)).toEqual([
      'haemoglobin',
      'wbc',
      'glucose',
      'creatinine',
      // S2.15: file order; the retired Dengue NS1 and HIV screen forms stay for their stored results.
      'dengue_igm',
      // S3.13 U4a3 (D107): the HIV Ag/Ab ELISA, after dengue IgM.
      'hiv_elisa',
      'hiv_rapid',
      'syphilis_rpr',
      'dengue_ns1',
      'hiv_screen',
    ])
  })

  it.each(forms.map((form) => [form.test.code, form] as const))(
    '%s: every field once, labelled, in layout sections',
    (_code, form) => {
      const model = buildFormModel(form.schema, form.ui)
      render(<Harness model={model} />)
      const schemaFields = Object.keys(form.schema.properties as object)
      expect(model.fields.map((field) => field.name).sort()).toEqual([...schemaFields].sort())
      for (const field of model.fields) {
        const control = document.getElementById(attributeFieldId(field.name))
        expect(control, field.name).not.toBeNull()
        if (field.widget === 'radio') {
          const group = screen.getByRole('group', {
            name: new RegExp(`^${field.label.replace(/[()]/g, '\\$&')}`),
          })
          expect(within(group).getAllByRole('radio')).toHaveLength(field.options!.length)
        } else {
          // The visible label names the control and carries the unit.
          expect(control).toHaveAccessibleName(field.label)
        }
        if (field.unit && field.unit !== 'ratio') expect(field.label).toContain(`(${field.unit})`)
      }
      for (const section of (form.ui as { layout: { title: string }[] }).layout) {
        expect(screen.getByRole('heading', { level: 2, name: section.title })).toBeVisible()
      }
    },
  )

  it('shows the glucose reference range next to the input and the plausible range below', () => {
    render(<Harness model={modelOf('glucose')} />)
    const input = screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })
    expect(input).toHaveAttribute('inputmode', 'decimal')
    expect(input).toHaveAccessibleDescription(
      'Plasma glucose. The reference range shown is for a fasting sample. Plausible range 0.5 to 60.0 mmol/L. Critical below 2.5 or above 25.0 mmol/L. Reference range 3.9 to 6.1 mmol/L',
    )
    expect(screen.getByText('Reference range 3.9 to 6.1 mmol/L')).toBeVisible()
    expect(input).toHaveAttribute('aria-required', 'true')
  })

  it.each([
    [undefined, 'Reference range female 12.0 to 15.5, male 13.5 to 17.5 g/dL'],
    ['F', 'Reference range (female) 12.0 to 15.5 g/dL'],
    ['M', 'Reference range (male) 13.5 to 17.5 g/dL'],
    ['U', 'No reference range: the patient’s sex is not known'],
  ] as const)('haemoglobin by sex (%s): "%s"', (sex, text) => {
    render(<Harness model={modelOf('haemoglobin')} sex={sex ?? null} />)
    expect(screen.getByText(text)).toBeVisible()
  })

  it('renders Dengue NS1 method and result as radios and marks the index required for ELISA', async () => {
    const user = userEvent.setup()
    render(<Harness model={modelOf('dengue_ns1')} />)
    const method = screen.getByRole('group', { name: 'Method (required)' })
    expect(
      within(method)
        .getAllByRole('radio')
        .map((radio) => radio.getAttribute('value')),
    ).toEqual(['ELISA', 'RDT'])
    expect(within(method).getByRole('radio', { name: 'Rapid diagnostic test' })).toBeInTheDocument()
    const index = screen.getByRole('textbox', { name: 'Index value (ratio)' })
    expect(index).not.toHaveAttribute('aria-required')
    await user.click(within(method).getByRole('radio', { name: 'ELISA' }))
    expect(index).toHaveAttribute('aria-required', 'true')
    expect(screen.getByRole('textbox', { name: 'Kit lot number' })).toHaveAccessibleDescription(
      'Use 3 to 20 capital letters, digits or hyphens.',
    )
  })

  it('renders the RPR titre as a list of dilutions', () => {
    render(<Harness model={modelOf('syphilis_rpr')} />)
    const titre = screen.getByRole('combobox', { name: 'Titre (1:n)' })
    expect(
      within(titre)
        .getAllByRole('option')
        .map((option) => option.textContent),
    ).toEqual(['Choose the titre', '1:1', '1:2', '1:4', '1:8', '1:16', '1:32', '1:64'])
  })

  it('shows the range status while typing, critical in the error colour', async () => {
    const user = userEvent.setup()
    render(<Harness model={modelOf('glucose')} />)
    const input = screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })
    await user.type(input, '7.2')
    expect(screen.getByText('Above reference range')).toHaveClass('text-warning')
    await user.clear(input)
    await user.type(input, '30')
    expect(screen.getByText('Above critical limit')).toHaveClass('text-error')
    await user.clear(input)
    await user.type(input, '2.0')
    expect(screen.getByText('Below critical limit')).toHaveClass('text-error')
  })

  it('shows the readable message at the field for an invalid value', async () => {
    const user = userEvent.setup()
    render(<Harness model={modelOf('glucose')} />)
    await user.type(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' }), '75')
    await user.click(screen.getByRole('button', { name: 'Save result' }))
    const input = screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })
    expect(input).toHaveAttribute('aria-invalid', 'true')
    expect(input).toHaveAccessibleDescription(
      expect.stringContaining('Error: Enter a glucose value between 0.5 and 60.0 mmol/L.'),
    )
  })
})
