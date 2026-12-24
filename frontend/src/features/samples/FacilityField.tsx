import type { UseFormRegisterReturn } from 'react-hook-form'

import type { Facility } from '@/api/entry'
import { Field } from '@/components/form/Field'
import { fieldIdFor } from '@/components/form/fieldErrors'
import { Select } from '@/components/ui/select'

import { facilityText, sortedFacilities } from './facilities'

interface FacilityFieldProps {
  /** The active facilities; null when the list could not be loaded (optional departments only). */
  facilities: readonly Facility[] | null
  /** The department needs a facility on every sample (S3b.2 `facilityRequired`). */
  required: boolean
  error?: string
  /** `register('facilityCode')` of the form. */
  registration: UseFormRegisterReturn
}

/**
 * The facility that sent the sample (plan S3b.3): one native select of the
 * active facilities, ordered by name and read as "CODE – Name": typing a
 * code jumps to it (the browser's own type-ahead matches from the start),
 * with full keyboard and screen reader support. The value sent is the code.
 *
 * Later: if the real coded list from Disa*Lab grows past about 25 facilities,
 * replace this with an accessible searchable combobox (UI review S3b.3 round 1;
 * a separate filter box beside the select dropped typed text silently).
 */
export function FacilityField({ facilities, required, error, registration }: FacilityFieldProps) {
  const unavailable = facilities === null
  let hint = required
    ? 'The facility that sent the sample.'
    : 'Optional. The facility that sent the sample.'
  if (unavailable) {
    hint =
      'Optional. The facility list could not be loaded. You can register the sample without one, or reload the page to try again.'
  }
  return (
    <Field
      id={fieldIdFor('facilityCode')}
      label="Facility"
      hint={hint}
      error={error}
      required={required}
    >
      {(controlProps) => (
        // Not registered while unavailable: a disabled registered control would read as no value
        // at all; the form keeps its empty code, which an optional department accepts.
        <Select
          {...controlProps}
          {...(unavailable ? { disabled: true } : registration)}
          className="max-w-md"
        >
          <option value="">{required ? 'Choose the facility' : 'Not recorded'}</option>
          {sortedFacilities(facilities ?? []).map((facility) => (
            <option key={facility.code} value={facility.code}>
              {facilityText(facility)}
            </option>
          ))}
        </Select>
      )}
    </Field>
  )
}
