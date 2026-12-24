import { dashboardSearchSchema, type DashboardSearch } from '@/features/dashboard/dashboardSearch'

/*
 * The facility filter of the Microbiology dashboard (plan S3b.9b), kept in
 * the URL beside the time range: `/d/micro?facility=GPH`; absent means every
 * facility (national). The value is the facility's code, as the API takes it.
 */

/** The department whose dashboard is the AMR dashboard (plan D54, S3b.9). */
export const AMR_DEPARTMENT = 'micro'

/** A facility code as the API defines it (config `facilities.json`, S3b.2). */
export const FACILITY_CODE = /^[A-Z0-9][A-Z0-9_-]{0,31}$/

export interface FacilitySearch {
  /**
   * Absent: every facility. Present: the URL's facility as text, valid or
   * not; the page sends only a valid code and shows anything else as not
   * found (S3b.9b review round 1), never as every facility.
   */
  facility?: string
}

/**
 * The URL's facility as text. TanStack Router parses search values as JSON
 * where it can, so `?facility=123` arrives as a number, `?facility=true` as
 * a boolean and a repeated `facility` as an array: each is kept as text
 * (`"123"`, `"true"`, `'["A","B"]'`), never dropped, so only a truly absent
 * facility means every facility. An empty, blank, over-long or lower-case
 * value is kept as given too; it is not a facility code, so the page shows
 * it as not found without asking the API.
 */
export function facilityFromUrl(raw: unknown): string | undefined {
  if (raw === undefined) return undefined
  if (typeof raw === 'string') return raw
  if (typeof raw === 'number' || typeof raw === 'boolean' || raw === null) return String(raw)
  try {
    return JSON.stringify(raw) ?? ''
  } catch {
    return ''
  }
}

/** True when the facility text is a code the API could know (else: not found, nothing sent). */
export function isFacilityCode(facility: string): boolean {
  return FACILITY_CODE.test(facility)
}

/** The priority resistance the charts show (plan S3b.9c), as the URL writes it. */
export const RESISTANCE_VALUES = ['esbl', 'cre', 'mrsa'] as const
export type ResistanceValue = (typeof RESISTANCE_VALUES)[number]

/** The resistance shown when the URL names none (or one it does not know): ESBL. */
export const DEFAULT_RESISTANCE: ResistanceValue = 'esbl'

export interface ResistanceSearch {
  /**
   * The resistance tab of the AMR charts (S3b.9c review round 1), so a link
   * can open on CRE: `?resistance=cre`. Absent: ESBL, the default, which is
   * never written to the URL.
   */
  resistance?: Exclude<ResistanceValue, 'esbl'>
}

/**
 * The URL's resistance: `cre` or `mrsa`; anything else (absent, `esbl`,
 * unknown, another case, not text) is the default and leaves the URL.
 */
export function resistanceFromUrl(raw: unknown): ResistanceSearch['resistance'] {
  return raw === 'cre' || raw === 'mrsa' ? raw : undefined
}

/** The specimen the organisms-over-time chart shows (plan S3b.15), as the URL writes it. */
export const SPECIMEN_VALUES = ['all', 'blood', 'urine'] as const
export type SpecimenValue = (typeof SPECIMEN_VALUES)[number]

/** The specimen shown when the URL names none (or one it does not know): all specimens. */
export const DEFAULT_SPECIMEN: SpecimenValue = 'all'

export interface SpecimenSearch {
  /**
   * The specimen tab of the organisms-over-time chart (S3b.15): `?specimen=blood` or
   * `urine`. Absent: all specimens, the default, which the page never writes to the URL.
   * Kept as the URL's text (`facilityFromUrl`), so an unknown value is read as all
   * specimens (`specimenFromUrl`) without the address being rewritten (plan S3b.15).
   */
  specimen?: string
}

/**
 * The tab the URL's specimen opens: `blood` or `urine`; anything else (absent, `all`,
 * unknown, another case, not text) is all specimens, written as undefined.
 */
export function specimenFromUrl(raw: unknown): Exclude<SpecimenValue, 'all'> | undefined {
  return raw === 'blood' || raw === 'urine' ? raw : undefined
}

export type DepartmentDashboardSearch = DashboardSearch &
  FacilitySearch &
  ResistanceSearch &
  SpecimenSearch

/**
 * `validateSearch` for `/d/$dept`: the time range (`dashboardSearchSchema`)
 * plus the facility, the resistance tab and the organisms chart's specimen
 * tab. `facility`, `resistance` and `specimen` are always present in the
 * result (undefined when absent or, for the resistance, the default or
 * unknown), so TanStack Router never keeps a stray raw value; the specimen,
 * like the facility, is kept as text, and read with `specimenFromUrl`.
 */
export function departmentDashboardSearch(raw: Record<string, unknown>): DepartmentDashboardSearch {
  return {
    ...dashboardSearchSchema.parse(raw),
    facility: facilityFromUrl(raw.facility),
    resistance: resistanceFromUrl(raw.resistance),
    specimen: facilityFromUrl(raw.specimen),
  }
}
