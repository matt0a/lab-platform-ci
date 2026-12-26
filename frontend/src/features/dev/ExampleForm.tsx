import { useState, type FormEvent } from 'react'

import { ErrorSummary } from '@/components/form/ErrorSummary'
import { Field } from '@/components/form/Field'
import { fieldIdFor, type FieldError } from '@/components/form/fieldErrors'
import { SaveStatus, type SaveState } from '@/components/form/SaveStatus'
import { Button } from '@/components/ui/button'
import { Checkbox } from '@/components/ui/checkbox'
import { Input } from '@/components/ui/input'
import { RadioGroup, RadioGroupItem } from '@/components/ui/radio-group'
import { Select } from '@/components/ui/select'
import { Textarea } from '@/components/ui/textarea'

const PATIENT_CODE = /^P-[0-9A-Z]{6}$/

interface Values {
  patientCode: string
  test: string
  glucose: string
  result: string
  comment: string
  repeat: boolean
}

const initialValues: Values = {
  patientCode: '',
  test: '',
  glucose: '',
  result: '',
  comment: '',
  repeat: false,
}

function validate(values: Values): FieldError[] {
  const errors: FieldError[] = []
  if (!PATIENT_CODE.test(values.patientCode.trim())) {
    errors.push({
      field: 'patientCode',
      message: 'Enter a patient code in the format P-XXXXXX, for example P-7F3K9Q.',
    })
  }
  if (!values.test) errors.push({ field: 'test', message: 'Choose a test.' })
  const glucose = Number(values.glucose)
  if (values.glucose.trim() === '' || Number.isNaN(glucose) || glucose < 0 || glucose > 50) {
    errors.push({ field: 'glucose', message: 'Enter a glucose value between 0 and 50 mmol/L.' })
  }
  if (!values.result) errors.push({ field: 'result', message: 'Choose an interpretation.' })
  return errors
}

/**
 * Interactive example of Field, ErrorSummary and SaveStatus working together.
 * Client-side only: nothing is sent to the API.
 */
export function ExampleForm() {
  const [values, setValues] = useState<Values>(initialValues)
  const [errors, setErrors] = useState<FieldError[]>([])
  const [submitCount, setSubmitCount] = useState(0)
  const [saveState, setSaveState] = useState<SaveState>({ status: 'idle' })

  const errorFor = (field: keyof Values) => errors.find((e) => e.field === field)?.message
  const set = <K extends keyof Values>(key: K, value: Values[K]) =>
    setValues((current) => ({ ...current, [key]: value }))

  const onSubmit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const found = validate(values)
    setErrors(found)
    setSubmitCount((count) => count + 1)
    setSaveState(
      found.length > 0
        ? { status: 'not-saved', reason: 'fix the problems listed at the top of the form.' }
        : { status: 'saved', savedAt: Date.now() },
    )
  }

  return (
    <form noValidate onSubmit={onSubmit} className="flex max-w-(--form-max-width) flex-col gap-6">
      <ErrorSummary errors={errors} focusKey={submitCount} />

      <Field
        id={fieldIdFor('patientCode')}
        label="Patient code"
        hint="Format P-XXXXXX, for example P-7F3K9Q."
        error={errorFor('patientCode')}
        required
      >
        {(control) => (
          <Input
            {...control}
            name="patientCode"
            autoComplete="off"
            spellCheck={false}
            className="max-w-60"
            value={values.patientCode}
            onChange={(event) => set('patientCode', event.target.value.toUpperCase())}
          />
        )}
      </Field>

      <Field id={fieldIdFor('test')} label="Test" error={errorFor('test')} required>
        {(control) => (
          <Select
            {...control}
            name="test"
            className="max-w-80"
            value={values.test}
            onChange={(event) => set('test', event.target.value)}
          >
            <option value="">Choose a test</option>
            <option value="glucose">Glucose</option>
            <option value="creatinine">Creatinine</option>
            <option value="haemoglobin">Haemoglobin</option>
          </Select>
        )}
      </Field>

      <Field
        id={fieldIdFor('glucose')}
        label="Glucose (mmol/L)"
        hint="Plausible range 0 to 50 mmol/L. Reference range 3.9 to 6.1 mmol/L."
        error={errorFor('glucose')}
        required
      >
        {(control) => (
          <Input
            {...control}
            name="glucose"
            inputMode="decimal"
            autoComplete="off"
            className="max-w-40"
            value={values.glucose}
            onChange={(event) => set('glucose', event.target.value)}
          />
        )}
      </Field>

      <Field
        id={fieldIdFor('result')}
        label="Interpretation"
        hint="As read from the analyser report."
        error={errorFor('result')}
        required
        group
      >
        {(control) => (
          <RadioGroup>
            {[
              { value: 'NORMAL', label: 'Normal' },
              { value: 'HIGH', label: 'High' },
              { value: 'LOW', label: 'Low' },
            ].map((option, index) => (
              <RadioGroupItem
                key={option.value}
                id={index === 0 ? control.id : `${control.id}-${option.value.toLowerCase()}`}
                aria-invalid={control['aria-invalid']}
                name="result"
                value={option.value}
                label={option.label}
                checked={values.result === option.value}
                onChange={() => set('result', option.value)}
              />
            ))}
          </RadioGroup>
        )}
      </Field>

      <Field
        id={fieldIdFor('comment')}
        label="Comment"
        hint="Optional. Up to 500 characters. Do not enter names or phone numbers."
      >
        {(control) => (
          <Textarea
            {...control}
            name="comment"
            maxLength={500}
            value={values.comment}
            onChange={(event) => set('comment', event.target.value)}
          />
        )}
      </Field>

      <Checkbox
        id={fieldIdFor('repeat')}
        name="repeat"
        label="Repeat test requested"
        checked={values.repeat}
        onChange={(event) => set('repeat', event.target.checked)}
      />

      <div className="flex flex-col gap-3">
        <div>
          <Button type="submit">Save result</Button>
        </div>
        <SaveStatus state={saveState} />
      </div>
    </form>
  )
}
