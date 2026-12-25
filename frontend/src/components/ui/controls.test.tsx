import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'

import { Checkbox } from './checkbox'
import { Input } from './input'
import { Label } from './label'
import { RadioGroup, RadioGroupItem } from './radio-group'
import { Select } from './select'
import { Textarea } from './textarea'

const noDefaults = /rounded-(lg|xl|2xl|3xl|full)|shadow|bg-muted|ring-3|dark:/

describe('Input', () => {
  it('is named by its label and accepts typing', async () => {
    const user = userEvent.setup()
    render(
      <>
        <Label htmlFor="glucose">Glucose (mmol/L)</Label>
        <Input id="glucose" />
      </>,
    )
    const input = screen.getByRole('textbox', { name: 'Glucose (mmol/L)' })
    await user.tab()
    expect(input).toHaveFocus()
    await user.keyboard('5.4')
    expect(input).toHaveValue('5.4')
  })

  it('uses our tokens: 40px, 2px radius, strong border, focus ring, error border', () => {
    render(<Input aria-label="Accession number" aria-invalid />)
    const input = screen.getByRole('textbox', { name: 'Accession number' })
    expect(input).toHaveClass(
      'h-10',
      'rounded-sm',
      'border-border-strong',
      'focus-visible:outline-focus',
      'aria-invalid:border-error',
    )
    expect(input).toHaveAttribute('aria-invalid', 'true')
    expect(input.className).not.toMatch(noDefaults)
  })

  it('a date field keeps its 2px focus ring while the calendar button has focus (S2.16)', () => {
    render(<Input aria-label="Date of the run" type="date" />)
    const input = screen.getByLabelText('Date of the run')
    // With the calendar button focused, Chrome's field matches :focus-within but neither
    // :focus nor :focus-visible (measured on the production build), and the button itself
    // takes no author outline: the ring is drawn on the field by :focus-within.
    expect(input).toHaveClass(
      'focus-visible:outline-focus',
      '[&[type=date]:focus-within]:outline-2',
      '[&[type=date]:focus-within]:outline-offset-2',
      '[&[type=date]:focus-within]:outline-focus',
    )
    expect(input.className).not.toMatch(/\[type=date\]:focus\]|calendar-picker-indicator:focus/)
    // Other fields are unchanged.
    render(<Input aria-label="Accession number" />)
    expect(screen.getByRole('textbox', { name: 'Accession number' }).className).not.toMatch(
      /calendar-picker|type=date/,
    )
  })

  it('a date field keeps the ring with the widths the app passes in (S3.6)', () => {
    // The class names the app's date fields add (TimeRangePicker, SchemaField): merging them
    // must not drop the ring.
    render(<Input aria-label="From" type="date" className="w-full max-w-48" />)
    expect(screen.getByLabelText('From')).toHaveClass(
      'w-full',
      'max-w-48',
      'focus-visible:outline-2',
      'focus-visible:outline-offset-2',
      'focus-visible:outline-focus',
      '[&[type=date]:focus-within]:outline-2',
      '[&[type=date]:focus-within]:outline-offset-2',
      '[&[type=date]:focus-within]:outline-focus',
    )
  })
})

describe('Textarea', () => {
  it('renders a labelled multi-line box with the shared control styles', () => {
    render(<Textarea aria-label="Comment" />)
    const textarea = screen.getByRole('textbox', { name: 'Comment' })
    expect(textarea.tagName).toBe('TEXTAREA')
    expect(textarea).toHaveClass('rounded-sm', 'border-border-strong')
    expect(textarea.className).not.toMatch(noDefaults)
  })
})

describe('Select', () => {
  it('is a native select that the keyboard can change', async () => {
    const user = userEvent.setup()
    const onChange = vi.fn()
    render(
      <>
        <Label htmlFor="test">Test</Label>
        <Select id="test" defaultValue="" onChange={onChange}>
          <option value="">Choose a test</option>
          <option value="glucose">Glucose</option>
          <option value="creatinine">Creatinine</option>
        </Select>
      </>,
    )
    const select = screen.getByRole('combobox', { name: 'Test' })
    await user.selectOptions(select, 'creatinine')
    expect(select).toHaveValue('creatinine')
    expect(onChange).toHaveBeenCalled()
    expect(select).toHaveClass('rounded-sm', 'border-border-strong')
  })
})

describe('Label', () => {
  it('is 14px semibold text', () => {
    render(<Label>Patient code</Label>)
    expect(screen.getByText('Patient code')).toHaveClass('text-sm', 'font-semibold')
  })
})

describe('Checkbox', () => {
  it('toggles with Space and is named by its visible label', async () => {
    const user = userEvent.setup()
    render(<Checkbox id="repeat" label="Repeat test requested" />)
    const box = screen.getByRole('checkbox', { name: 'Repeat test requested' })
    await user.tab()
    expect(box).toHaveFocus()
    await user.keyboard(' ')
    expect(box).toBeChecked()
    await user.click(screen.getByText('Repeat test requested'))
    expect(box).not.toBeChecked()
    expect(box).toHaveClass('accent-primary', 'focus-visible:outline-focus')
  })
})

describe('RadioGroup', () => {
  function Example() {
    return (
      <fieldset>
        <legend>Dengue NS1 result</legend>
        <RadioGroup>
          <RadioGroupItem id="pos" name="result" value="POS" label="Positive" />
          <RadioGroupItem id="neg" name="result" value="NEG" label="Negative" />
          <RadioGroupItem id="eqv" name="result" value="EQV" label="Equivocal" />
        </RadioGroup>
      </fieldset>
    )
  }

  it('groups the options under the legend', () => {
    render(<Example />)
    const group = screen.getByRole('group', { name: 'Dengue NS1 result' })
    expect(group).toContainElement(screen.getByRole('radio', { name: 'Positive' }))
    expect(screen.getAllByRole('radio')).toHaveLength(3)
  })

  it('selects with Space and moves with arrow keys', async () => {
    const user = userEvent.setup()
    render(<Example />)
    await user.tab()
    const positive = screen.getByRole('radio', { name: 'Positive' })
    expect(positive).toHaveFocus()
    await user.keyboard(' ')
    expect(positive).toBeChecked()
    await user.keyboard('{ArrowDown}')
    const negative = screen.getByRole('radio', { name: 'Negative' })
    expect(negative).toHaveFocus()
    expect(negative).toBeChecked()
    expect(positive).not.toBeChecked()
  })
})
