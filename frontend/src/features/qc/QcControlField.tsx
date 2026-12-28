import type { UseFormRegister } from 'react-hook-form'

import type { TestDefinition } from '@/api/entry'
import { storedNumber } from '@/components/charts/chartSpec'
import { targetSdDecimals } from '@/components/charts/leveyJenningsChart'
import { Field } from '@/components/form/Field'
import { fieldIdFor } from '@/components/form/fieldErrors'
import { Input } from '@/components/ui/input'
import { RadioGroup, RadioGroupItem } from '@/components/ui/radio-group'
import type { FormModel } from '@/features/forms/formModel'

import { unknownControlType } from './qcDisplay'
import { rangeContains, rangeHint, type QcPlausibleRange } from './qcPlausibleRange'
import {
  controlLabel,
  distanceText,
  kitLimitHint,
  parseControlValue,
  readingField,
  type QcControl,
  type QcRunValues,
} from './qcRunModel'

interface QcControlFieldProps {
  control: QcControl
  test: TestDefinition
  /** The test's result form, for a kit control's coded readings in words. */
  form: FormModel | undefined
  /**
   * A numeric test's plausible range (S2.16), shown under the field; null when
   * not known. Never used for a limit control: the server checks its range.
   */
  range: QcPlausibleRange | null
  /** The value typed so far (numeric), for its distance from the target. */
  value: string
  error: string | undefined
  register: UseFormRegister<QcRunValues>
}

/** The options of a kit control: the coded readings of the form field that holds its expected value. */
function kitOptions(form: FormModel | undefined, expected: string | null) {
  const field = form?.fields.find((candidate) =>
    candidate.options?.some((option) => String(option.value) === expected),
  )
  return (field?.options ?? []).map((option) => ({
    value: String(option.value),
    label: option.label,
  }))
}

/**
 * A lot's target mean and SD (S3.6): the mean with the test's decimals
 * ("0.90", "5.0"), the SD as the chart's Targets note writes it, one decimal
 * more than the test's or as many as it needs ("0.030", "0.15"); neither with
 * fewer decimals than it was set with. Either missing is a dash.
 */
function targets(
  mean: number | null,
  sd: number | null,
  test: TestDefinition,
  unit: string,
): { mean: string; sd: string } {
  // The chart's own fallback when a test has no display decimals (`chartInput`).
  const decimals = test.displayDecimals ?? 2
  return {
    // From each target's decimal digits: padded to the rule, never rounded (S3.6 review).
    mean: mean === null ? '–' : `${storedNumber(mean, decimals)}${unit}`,
    sd: sd === null ? '–' : `${storedNumber(sd, targetSdDecimals(sd, decimals))}${unit}`,
  }
}

/**
 * One control of a QC run (plan S2.9b): a numeric level, labelled with its
 * unit, with its lot, target mean and SD and the test's plausible range
 * (S2.16) below, and how far the value
 * typed is from the target (in SD, as the chart writes it); a limit control
 * (S3.13 U4b3), labelled with its lot's unit, with the side of the kit limit
 * a valid reading lies on, and no browser check of its range (the server's
 * refusal is shown at the field); or a kit control, with its lot, the
 * reading it should give, and the test's coded readings as options.
 */
export function QcControlField({
  control,
  test,
  form,
  range,
  value,
  error,
  register,
}: QcControlFieldProps) {
  const id = fieldIdFor(readingField(control.key))
  const lot = control.lot
  const name = `readings.${control.key}` as const

  switch (control.type) {
    case 'numeric':
    case 'categorical':
      break
    case 'limit':
      return (
        <Field
          id={id}
          label={controlLabel(control, test.unit)}
          hint={lot ? kitLimitHint(lot) : undefined}
          error={error}
          required
        >
          {(controlProps) => (
            <Input
              {...controlProps}
              {...register(name)}
              inputMode="decimal"
              autoComplete="off"
              className="w-32"
            />
          )}
        </Field>
      )
    default:
      return unknownControlType(control.type)
  }

  if (control.type === 'categorical') {
    const options = kitOptions(form, lot?.expectedValue ?? null)
    const expected = lot?.expectedValue
      ? (options.find((option) => option.value === lot.expectedValue)?.label ?? lot.expectedValue)
      : null
    const hint = lot
      ? `Lot ${lot.lotNo}.${expected ? ` Expected reading: ${expected}.` : ''}`
      : undefined
    if (options.length === 0) {
      return (
        <Field id={id} label={control.name} hint={hint} error={error} required>
          {(controlProps) => (
            <Input
              {...controlProps}
              {...register(name)}
              autoComplete="off"
              spellCheck={false}
              className="max-w-60"
            />
          )}
        </Field>
      )
    }
    return (
      <Field id={id} label={control.name} hint={hint} error={error} required group>
        {(controlProps) => (
          <RadioGroup>
            {options.map((option, index) => (
              <RadioGroupItem
                key={option.value}
                id={index === 0 ? controlProps.id : `${controlProps.id}-${index}`}
                aria-invalid={controlProps['aria-invalid']}
                {...register(name)}
                value={option.value}
                label={option.label}
              />
            ))}
          </RadioGroup>
        )}
      </Field>
    )
  }

  const unit = test.unit ? ` ${test.unit}` : ''
  // No distance for a value outside the plausible range ("+666,626.67 SD" helps no one): the
  // range message says what to do.
  const typed = parseControlValue(value)
  const plausible = !range || typed === null || rangeContains(range, typed)
  const distance = lot && plausible ? distanceText(lot, value) : null
  const target = lot ? targets(lot.targetMean, lot.targetSd, test, unit) : null
  const hint =
    lot && target ? (
      <>
        Lot {lot.lotNo}: target mean {target.mean}, SD {target.sd}.
        {range ? ` ${rangeHint(range)}` : ''}
        {distance ? (
          <>
            {/* The space keeps the two sentences apart when the description is read out. */} <br />
            <span data-slot="qc-distance" className="text-text">
              This value is {distance}
            </span>
          </>
        ) : null}
      </>
    ) : undefined
  return (
    <Field id={id} label={controlLabel(control, test.unit)} hint={hint} error={error} required>
      {(controlProps) => (
        <Input
          {...controlProps}
          {...register(name)}
          inputMode="decimal"
          autoComplete="off"
          className="w-32"
        />
      )}
    </Field>
  )
}
