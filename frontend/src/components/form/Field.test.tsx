import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'

import { Input } from '@/components/ui/input'
import { RadioGroup, RadioGroupItem } from '@/components/ui/radio-group'

import { Field } from './Field'

describe('Field', () => {
  it('labels the control with the unit and links the help text', () => {
    render(
      <Field id="field-glucose" label="Glucose (mmol/L)" hint="Plausible range 0 to 50 mmol/L.">
        {(control) => <Input {...control} />}
      </Field>,
    )
    const input = screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })
    expect(input).toHaveAttribute('id', 'field-glucose')
    expect(input).toHaveAttribute('aria-describedby', 'field-glucose-hint')
    expect(input).toHaveAccessibleDescription('Plausible range 0 to 50 mmol/L.')
    expect(input).not.toHaveAttribute('aria-invalid')
    expect(input).not.toHaveAttribute('aria-required')
  })

  it('shows "(required)" in words and marks the control aria-required', () => {
    render(
      <Field id="field-patient" label="Patient code" required>
        {(control) => <Input {...control} />}
      </Field>,
    )
    expect(screen.getByText('(required)')).toBeVisible()
    const input = screen.getByRole('textbox', { name: 'Patient code' })
    expect(input).toHaveAttribute('aria-required', 'true')
    // Not repeated in the accessible name: aria-required already announces it.
    expect(input).toHaveAccessibleName('Patient code')
  })

  it('links the error before the help text and marks the control invalid', () => {
    render(
      <Field
        id="field-glucose"
        label="Glucose (mmol/L)"
        hint="Plausible range 0 to 50 mmol/L."
        error="Enter a glucose value between 0 and 50 mmol/L."
      >
        {(control) => <Input {...control} />}
      </Field>,
    )
    const input = screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })
    expect(input).toHaveAttribute('aria-invalid', 'true')
    expect(input).toHaveAttribute('aria-describedby', 'field-glucose-error field-glucose-hint')
    expect(input).toHaveAccessibleDescription(
      'Error: Enter a glucose value between 0 and 50 mmol/L. Plausible range 0 to 50 mmol/L.',
    )
    const error = document.getElementById('field-glucose-error')!
    expect(error).toHaveClass('text-error')
    // Icon plus text, never colour alone.
    expect(error.querySelector('svg')).toHaveAttribute('aria-hidden', 'true')
  })

  it('renders a radio group as a fieldset named by its legend', () => {
    render(
      <Field
        id="field-result"
        label="Dengue NS1 result"
        hint="As read from the kit."
        error="Choose a result."
        required
        group
      >
        {(control) => (
          <RadioGroup>
            <RadioGroupItem
              id={control.id}
              name="result"
              value="POS"
              label="Positive"
              aria-invalid={control['aria-invalid']}
            />
            <RadioGroupItem id="field-result-neg" name="result" value="NEG" label="Negative" />
          </RadioGroup>
        )}
      </Field>,
    )
    const group = screen.getByRole('group', { name: 'Dengue NS1 result (required)' })
    expect(group.tagName).toBe('FIELDSET')
    expect(group).toHaveAccessibleDescription('Error: Choose a result. As read from the kit.')
    // The first option carries the field id, so error summary links land on it.
    expect(screen.getByRole('radio', { name: 'Positive' })).toHaveAttribute('id', 'field-result')
    expect(screen.getByRole('radio', { name: 'Positive' })).toHaveAttribute('aria-invalid', 'true')
  })
})
