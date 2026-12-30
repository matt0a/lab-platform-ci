import { useState } from 'react'
import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'

import { Input } from '@/components/ui/input'

import { ErrorSummary } from './ErrorSummary'
import { Field } from './Field'
import { fieldIdFor, problemFieldErrors, type FieldError } from './fieldErrors'

/** A Problem Details body as the backend returns it for invalid attributes (S1.8). */
const problem = {
  type: 'about:blank',
  title: 'Bad Request',
  status: 400,
  detail: 'The result has invalid fields.',
  errors: [
    { field: 'attributes.glucose', message: 'Enter a glucose value between 0 and 50 mmol/L.' },
    { field: 'patientCode', message: 'Enter a patient code in the format P-XXXXXX.' },
    { field: null, message: 'This sample was registered in another department.' },
  ],
}

function ExampleForm({ initial = [] as FieldError[] }) {
  const [errors, setErrors] = useState<FieldError[]>(initial)
  const [submitCount, setSubmitCount] = useState(0)
  const errorFor = (field: string) => errors.find((e) => e.field === field)?.message
  return (
    <form
      noValidate
      onSubmit={(event) => {
        event.preventDefault()
        setErrors(problemFieldErrors(problem))
        setSubmitCount((n) => n + 1)
      }}
    >
      <ErrorSummary errors={errors} focusKey={submitCount} />
      <Field id={fieldIdFor('patientCode')} label="Patient code" error={errorFor('patientCode')}>
        {(control) => <Input {...control} />}
      </Field>
      <Field
        id={fieldIdFor('attributes.glucose')}
        label="Glucose (mmol/L)"
        error={errorFor('attributes.glucose')}
      >
        {(control) => <Input {...control} />}
      </Field>
      <button type="submit">Save result</button>
    </form>
  )
}

describe('ErrorSummary', () => {
  it('renders nothing when there are no errors', () => {
    render(<ExampleForm />)
    expect(screen.queryByRole('region', { name: 'There is a problem' })).not.toBeInTheDocument()
  })

  it('takes focus on a failed submit and lists the server errors', async () => {
    const user = userEvent.setup()
    render(<ExampleForm />)
    await user.click(screen.getByRole('button', { name: 'Save result' }))

    const summary = screen.getByRole('region', { name: 'There is a problem' })
    expect(summary).toHaveFocus()
    expect(within(summary).getByRole('heading', { level: 2 })).toHaveTextContent(
      'There is a problem',
    )
    const links = within(summary).getAllByRole('link')
    expect(links.map((link) => link.getAttribute('href'))).toEqual([
      '#field-attributes-glucose',
      '#field-patientCode',
    ])
    // A form-level error is listed as text, without a link.
    expect(
      within(summary).getByText('This sample was registered in another department.'),
    ).not.toHaveAttribute('href')
  })

  it('moves focus back to the summary on every failed submit', async () => {
    const user = userEvent.setup()
    render(<ExampleForm />)
    await user.click(screen.getByRole('button', { name: 'Save result' }))
    await user.click(screen.getByRole('textbox', { name: 'Patient code' }))
    await user.click(screen.getByRole('button', { name: 'Save result' }))
    expect(screen.getByRole('region', { name: 'There is a problem' })).toHaveFocus()
  })

  it('focuses the field when a link is activated with Enter', async () => {
    const user = userEvent.setup()
    render(<ExampleForm />)
    await user.click(screen.getByRole('button', { name: 'Save result' }))
    await user.tab()
    expect(
      screen.getByRole('link', { name: 'Enter a glucose value between 0 and 50 mmol/L.' }),
    ).toHaveFocus()
    await user.keyboard('{Enter}')
    expect(screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })).toHaveFocus()
  })

  it('focuses when it first appears with errors', () => {
    render(<ErrorSummary errors={[{ field: 'glucose', message: 'Enter a glucose value.' }]} />)
    expect(screen.getByRole('region', { name: 'There is a problem' })).toHaveFocus()
  })

  it('uses a custom field id mapping', () => {
    render(
      <ErrorSummary
        errors={[{ field: 'index_value', message: 'Enter the index value.' }]}
        fieldId={(field) => `result-${field}`}
      />,
    )
    expect(screen.getByRole('link', { name: 'Enter the index value.' })).toHaveAttribute(
      'href',
      '#result-index_value',
    )
  })
})

describe('fieldErrors', () => {
  it.each([
    ['attributes.glucose', 'field-attributes-glucose'],
    ['/attributes/glucose', 'field-attributes-glucose'],
    ['attributes[index_value]', 'field-attributes-index_value'],
    ['patientCode', 'field-patientCode'],
    ['', 'field-form'],
    ['notes with space', 'field-notes-with-space'],
  ])('maps %j to the id %s', (path, id) => {
    expect(fieldIdFor(path)).toBe(id)
  })

  it('reads errors[] from Problem Details and skips malformed entries and duplicates', () => {
    expect(
      problemFieldErrors({
        status: 400,
        errors: [
          { field: 'glucose', message: 'Enter a number.' },
          { field: 'glucose', message: 'Enter a number.' },
          { field: '', message: 'Form-level problem.' },
          { field: 'x', message: '' },
          { message: 42 },
          'not an object',
        ],
      }),
    ).toEqual([
      { field: 'glucose', message: 'Enter a number.' },
      { field: null, message: 'Form-level problem.' },
    ])
  })

  it('falls back to the detail when there are no field errors', () => {
    expect(
      problemFieldErrors({ status: 409, detail: 'Accession number already registered.' }),
    ).toEqual([{ field: null, message: 'Accession number already registered.' }])
  })

  it.each([null, undefined, 'text', 42, {}])('returns no errors for %j', (body) => {
    expect(problemFieldErrors(body)).toEqual([])
  })

  it('with a description, shows that sentence once and exposes it as the description', () => {
    render(
      <ErrorSummary
        errors={[{ field: null, message: 'The reason.' }]}
        title="Not saved (Glucose for NPHRL-261118-0001)"
        description="The other save was saved. The reason."
      />,
    )
    const summary = screen.getByRole('region', {
      name: 'Not saved (Glucose for NPHRL-261118-0001)',
    })
    expect(summary).toHaveAccessibleDescription('The other save was saved. The reason.')
    expect(summary).toHaveFocus()
    expect(within(summary).getByText('The other save was saved. The reason.')).toBeVisible()
    // The sentence replaces the list, so the reason is not there twice.
    expect(within(summary).queryByRole('list')).toBeNull()
  })

  it('without a description, the region has none', () => {
    render(<ErrorSummary errors={[{ field: null, message: 'The reason.' }]} />)
    expect(screen.getByRole('region', { name: 'There is a problem' })).not.toHaveAttribute(
      'aria-describedby',
    )
  })
})
