import { useId, useRef } from 'react'

import type { Facility } from '@/api/entry'
import { Select } from '@/components/ui/select'
import { facilityText, sortedFacilities } from '@/features/samples/facilities'

import { facilityShown } from './amrView'

/**
 * A change this soon after the previous one, with focus still on the list,
 * replaces its history entry (arrowing through the list); a later one is a
 * new choice and gets its own entry (review round 2).
 */
export const REPLACE_WITHIN_MS = 1_000

/** The option for every facility (national figures), the default. */
export const ALL_FACILITIES = 'All facilities'

/** The value of the option standing for a URL facility that is not on the list (never a facility code). */
const UNLISTED = '__unlisted__'

interface FacilityFilterProps {
  /** The facility text from the URL; null for every facility. */
  value: string | null
  /** The active facilities; undefined while they load. */
  facilities: readonly Facility[] | undefined
  /** The facility list could not be loaded: only "All facilities" (and the current value) is offered. */
  listFailed: boolean
  /** The facility in the URL is not one the API offers (or not a code at all). */
  notFound: boolean
  /**
   * Write the new facility to the URL (null: every facility). `replace` is
   * true for a change within `REPLACE_WITHIN_MS` of the previous one while
   * the list kept focus, so arrowing through it adds one history entry, and
   * two deliberate choices are two Back steps.
   */
  onChange: (next: string | null, options: { replace: boolean }) => void
}

/**
 * The facility filter of the Microbiology dashboard (plan S3b.9b): one
 * native select, "All facilities" first, then the active facilities by name
 * as the registration screen writes them ("GPH – Georgetown Public
 * Hospital"), so typing a code jumps to it. The page keeps the value in the
 * URL. A value from the URL that is not on the list stays shown (as not
 * found once known), never silently swapped for another facility or for
 * "All facilities".
 */
export function FacilityFilter({
  value,
  facilities,
  listFailed,
  notFound,
  onChange,
}: FacilityFilterProps) {
  const id = useId()
  const hintId = `${id}-hint`
  // When the previous change was made with focus still on the list (null: none since focus came).
  const lastChange = useRef<number | null>(null)
  const listed = sortedFacilities(facilities ?? [])
  const unlisted = value != null && !listed.some((facility) => facility.code === value)
  let selected = ''
  if (value != null) selected = unlisted ? UNLISTED : value
  return (
    <div className="flex flex-col gap-1">
      <div className="flex flex-wrap items-center gap-3">
        <label htmlFor={id} className="text-sm font-semibold text-text">
          Facility
        </label>
        <Select
          id={id}
          value={selected}
          aria-describedby={listFailed ? hintId : undefined}
          onFocus={() => {
            lastChange.current = null
          }}
          onBlur={() => {
            lastChange.current = null
          }}
          onChange={(event) => {
            const next = event.target.value
            if (next === UNLISTED) return
            const at = performance.now()
            const previous = lastChange.current
            lastChange.current = at
            onChange(next === '' ? null : next, {
              replace: previous != null && at - previous < REPLACE_WITHIN_MS,
            })
          }}
          className="w-96 max-w-full"
        >
          <option value="">{ALL_FACILITIES}</option>
          {unlisted ? (
            <option value={UNLISTED} disabled={notFound}>
              {notFound ? `${facilityShown(value)} – not found` : facilityShown(value)}
            </option>
          ) : null}
          {listed.map((facility) => (
            <option key={facility.code} value={facility.code}>
              {facilityText(facility)}
            </option>
          ))}
        </Select>
      </div>
      {listFailed ? (
        <p id={hintId} className="text-sm text-muted">
          The facility list could not be loaded. Reload the page to try again.
        </p>
      ) : null}
    </div>
  )
}
