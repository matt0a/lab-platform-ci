import type { Facility } from '@/api/entry'

/**
 * "NARH – New Amsterdam Regional Hospital": how a facility reads in the list
 * and on a registered sample. Code first, so typing a code in the list jumps
 * to it (the browser's type-ahead matches from the start; UI review S3b.3
 * round 2); the list itself stays ordered by name.
 */
export function facilityText(facility: { code: string; name: string }): string {
  return `${facility.code} – ${facility.name}`
}

/** The facilities ordered by name (the API already does; the list never depends on it). */
export function sortedFacilities<T extends Pick<Facility, 'name'>>(facilities: readonly T[]): T[] {
  return [...facilities].sort((a, b) => a.name.localeCompare(b.name, 'en'))
}

/** "Facility: NARH – New Amsterdam Regional Hospital." or, with none, "Facility: not recorded." */
export function sampleFacilityLine(facility: { code: string; name: string } | null): string {
  return facility ? `Facility: ${facilityText(facility)}.` : 'Facility: not recorded.'
}
