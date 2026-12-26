import { tz } from '@date-fns/tz'
import { format } from 'date-fns'
import { z } from 'zod'

import type { Facility, RegisterSampleRequest } from '@/api/entry'
import { isApiError } from '@/api/problem'
import { GUYANA_TIME_ZONE, isCalendarDate } from '@/lib/format'

/*
 * The sample registration form (plan S1.13): same rules as the backend's
 * RegisterSampleRequest, checked in the browser first. Dates and times are
 * entered in Guyana time (UTC−4 all year, no daylight saving) and sent as
 * ISO-8601 instants with the -04:00 offset.
 */

/** Same pattern as the backend (Patient.PATIENT_CODE): no 0, 1, I, L or O. */
export const PATIENT_CODE = /^P-[2-9A-HJKMNP-Z]{6}$/
/** Same pattern as the backend (Sample.ACCESSION_NO). */
export const ACCESSION_NO = /^NPHRL-[0-9]{6}-[0-9]{4}$/

const GUYANA_OFFSET = '-04:00'
/** Clock difference the backend accepts for "received now" (SampleService.FUTURE_TOLERANCE). */
const FUTURE_TOLERANCE_MS = 5 * 60_000

export const SEX_OPTIONS = [
  { value: 'F', label: 'Female' },
  { value: 'M', label: 'Male' },
  { value: 'U', label: 'Not known' },
] as const

export const AGE_BANDS = [
  { value: '0-4', label: '0 to 4 years' },
  { value: '5-14', label: '5 to 14 years' },
  { value: '15-24', label: '15 to 24 years' },
  { value: '25-34', label: '25 to 34 years' },
  { value: '35-44', label: '35 to 44 years' },
  { value: '45-54', label: '45 to 54 years' },
  { value: '55-64', label: '55 to 64 years' },
  { value: '65+', label: '65 years and over' },
] as const

export const REGIONS = Array.from({ length: 10 }, (_, index) => ({
  value: String(index + 1),
  label: `Region ${index + 1}`,
}))

export const PRIORITIES = [
  { value: 'ROUTINE', label: 'Routine' },
  { value: 'URGENT', label: 'Urgent' },
] as const

export interface SampleValues {
  accessionNo: string
  /** The code of the facility that sent the sample (S3b.3); empty when none is chosen. */
  facilityCode: string
  patientCode: string
  sex: string
  ageBand: string
  region: string
  receivedDate: string
  receivedTime: string
  collectedDate: string
  collectedTime: string
  priority: string
}

/** The order fields appear on the page, for the error summary. */
export const SAMPLE_FIELD_ORDER: readonly (keyof SampleValues)[] = [
  'accessionNo',
  'facilityCode',
  'receivedDate',
  'receivedTime',
  'collectedDate',
  'collectedTime',
  'priority',
  'patientCode',
  'sex',
  'ageBand',
  'region',
]

/** Labels used to turn the server's field messages into sentences. */
export const SAMPLE_FIELD_LABELS: Readonly<Record<string, string>> = {
  accessionNo: 'Accession number',
  facilityCode: 'Facility',
  patientCode: 'Patient code',
  sex: 'Sex',
  ageBand: 'Age band',
  region: 'Region',
  receivedAt: 'Date and time received',
  collectedAt: 'Date and time collected',
  priority: 'Priority',
}

/** Where a server error on a request field is shown on the form. */
export const SAMPLE_SERVER_FIELDS: Readonly<Record<string, keyof SampleValues>> = {
  accessionNo: 'accessionNo',
  facilityCode: 'facilityCode',
  patientCode: 'patientCode',
  sex: 'sex',
  ageBand: 'ageBand',
  region: 'region',
  receivedAt: 'receivedDate',
  collectedAt: 'collectedDate',
  priority: 'priority',
}

const inGuyana = tz(GUYANA_TIME_ZONE)

/** `yyyy-MM-dd` of an instant in Guyana time (a date input's value). */
export function guyanaDateInput(instant: number): string {
  return format(instant, 'yyyy-MM-dd', { in: inGuyana })
}

/** `HH:mm`, 24-hour, of an instant in Guyana time. */
export function guyanaTimeInput(instant: number): string {
  return format(instant, 'HH:mm', { in: inGuyana })
}

/** Empty form, received now (Guyana time), routine priority. */
export function emptySampleValues(now: number = Date.now()): SampleValues {
  return {
    accessionNo: '',
    facilityCode: '',
    patientCode: '',
    sex: '',
    ageBand: '',
    region: '',
    receivedDate: guyanaDateInput(now),
    receivedTime: guyanaTimeInput(now),
    collectedDate: '',
    collectedTime: '',
    priority: 'ROUTINE',
  }
}

const TIME = /^([01]?\d|2[0-3]):?([0-5]\d)$/

/** "9:05", "0905" and "905" → "09:05"; null when not a 24-hour time. */
export function normaliseTime(value: string): string | null {
  const match = TIME.exec(value.trim().replace('.', ':'))
  return match ? `${match[1]!.padStart(2, '0')}:${match[2]}` : null
}

/** An ISO-8601 instant for a Guyana calendar date and 24-hour time. */
export function guyanaInstant(date: string, time: string): string {
  return `${date}T${time}:00${GUYANA_OFFSET}`
}

const upper = (value: string) => value.trim().toUpperCase()

export const FACILITY_REQUIRED_MESSAGE = 'Choose the facility that sent the sample.'
export const FACILITY_NOT_LISTED_MESSAGE = 'Choose a facility from the list.'

/**
 * The facility rule of one department (S3b.2): whether a sample must name a
 * facility, and the active facilities that may be named.
 */
export interface FacilityRule {
  required: boolean
  facilities: readonly Pick<Facility, 'code'>[]
}

/** No facility needed, none offered (the rule for tests of the other fields). */
export const NO_FACILITY_RULE: FacilityRule = { required: false, facilities: [] }

/**
 * The server's message for the facility field, in the form's words: its
 * "is required" and "Choose a facility from the list" read as the browser's
 * own check does. Other fields keep the server's message.
 */
export function sampleServerMessage(field: string, message: string): string {
  if (field !== 'facilityCode') return message
  return message === 'is required' ? FACILITY_REQUIRED_MESSAGE : FACILITY_NOT_LISTED_MESSAGE
}

/**
 * Conflicts (409) the server answers about one field without a field list,
 * by their title (SampleService): shown at that field, not only at the top.
 */
const CONFLICT_FIELDS: Readonly<Record<string, keyof SampleValues>> = {
  'Accession number already registered': 'accessionNo',
  'Patient details do not match': 'patientCode',
}

/** The form field a refused registration is about, for a 409 that names none; else null. */
export function sampleConflictField(error: unknown): keyof SampleValues | null {
  if (!isApiError(error) || error.status !== 409) return null
  const title = (error.problem as { title?: unknown } | null)?.title
  return typeof title === 'string' ? (CONFLICT_FIELDS[title] ?? null) : null
}

const SEX_MESSAGE = 'Choose the patient’s sex, or Not known.'

/**
 * A field React Hook Form reads as null or undefined counts as empty, so it
 * gets the field's own message and the checks across fields still run. A
 * radio group with no option checked reads null once it has been focused and
 * left; Zod's built-in "Invalid input: expected string, received null" must
 * never reach the screen (UI acceptance B6, C3).
 */
function emptyWhenMissing(values: SampleValues): SampleValues {
  const raw: unknown = values
  if (raw === null || typeof raw !== 'object') return values
  const fields = raw as Partial<Record<keyof SampleValues, unknown>>
  return {
    ...values,
    ...Object.fromEntries(SAMPLE_FIELD_ORDER.map((field) => [field, fields[field] ?? ''])),
  }
}

/** The form's rules, with plain messages (ui-standards copy rules). */
export function sampleSchema(
  now: () => number = Date.now,
  facility: FacilityRule = NO_FACILITY_RULE,
) {
  const listed = new Set(facility.facilities.map((candidate) => candidate.code))
  const rules = z
    .object({
      facilityCode: z.string().superRefine((value, context) => {
        if (value === '') {
          if (facility.required) {
            context.addIssue({ code: 'custom', message: FACILITY_REQUIRED_MESSAGE })
          }
          return
        }
        // A value restored from an earlier visit may name a facility no longer offered.
        if (!listed.has(value)) {
          context.addIssue({ code: 'custom', message: FACILITY_NOT_LISTED_MESSAGE })
        }
      }),
      accessionNo: z
        .string()
        .transform(upper)
        .refine((value) => value === '' || ACCESSION_NO.test(value), {
          message:
            'Enter the accession number as NPHRL-YYMMDD-NNNN, for example NPHRL-261118-0001, or leave it empty.',
        }),
      // Optional (D40): left empty, the server creates a new patient code.
      patientCode: z
        .string()
        .transform(upper)
        .refine((value) => value === '' || PATIENT_CODE.test(value), {
          message:
            'Enter the patient code as P- and 6 capital letters or digits, without 0, 1, I, L or O, for example P-7F3K9Q.',
        }),
      // Any other type (a number, say) also gets the field's own message, never Zod's built-in one.
      sex: z.string({ error: SEX_MESSAGE }).refine((value) => ['F', 'M', 'U'].includes(value), {
        message: SEX_MESSAGE,
      }),
      ageBand: z.string().refine((value) => AGE_BANDS.some((band) => band.value === value), {
        message: 'Choose the age band.',
      }),
      region: z.string().refine((value) => REGIONS.some((region) => region.value === value), {
        message: 'Choose the region.',
      }),
      receivedDate: z.string(),
      receivedTime: z.string(),
      collectedDate: z.string(),
      collectedTime: z.string(),
      priority: z.string().refine((value) => value === 'ROUTINE' || value === 'URGENT', {
        message: 'Choose the priority.',
      }),
    })
    .superRefine((values, context) => {
      const issue = (path: keyof SampleValues, message: string) =>
        context.addIssue({ code: 'custom', path: [path], message })

      const receivedTime = normaliseTime(values.receivedTime)
      if (!isCalendarDate(values.receivedDate)) issue('receivedDate', 'Enter the date received.')
      if (!receivedTime) {
        issue('receivedTime', 'Enter the time received as hours and minutes, for example 09:30.')
      }
      let received: number | null = null
      if (isCalendarDate(values.receivedDate) && receivedTime) {
        received = Date.parse(guyanaInstant(values.receivedDate, receivedTime))
        if (received > now() + FUTURE_TOLERANCE_MS) {
          issue('receivedDate', 'The date and time received must not be in the future.')
        }
      }

      const hasCollectedDate = values.collectedDate.trim() !== ''
      const hasCollectedTime = values.collectedTime.trim() !== ''
      if (!hasCollectedDate && !hasCollectedTime) return
      const collectedTime = normaliseTime(values.collectedTime)
      if (!isCalendarDate(values.collectedDate)) {
        issue('collectedDate', 'Enter the date collected, or leave both collection fields empty.')
      }
      if (!collectedTime) {
        issue(
          'collectedTime',
          'Enter the time collected as hours and minutes, for example 08:15, or leave both collection fields empty.',
        )
      }
      if (isCalendarDate(values.collectedDate) && collectedTime && received !== null) {
        const collected = Date.parse(guyanaInstant(values.collectedDate, collectedTime))
        if (collected > received) {
          issue(
            'collectedDate',
            'The date and time collected must not be after the date and time received.',
          )
        }
      }
    })
  return z.preprocess(emptyWhenMissing, rules)
}

export type ParsedSampleValues = z.output<ReturnType<typeof sampleSchema>>

/** The API request for valid form values. */
export function toSampleRequest(
  department: string,
  values: ParsedSampleValues,
): RegisterSampleRequest {
  const receivedTime = normaliseTime(values.receivedTime) ?? values.receivedTime
  const collectedTime = normaliseTime(values.collectedTime)
  const collected =
    values.collectedDate.trim() !== '' && collectedTime
      ? guyanaInstant(values.collectedDate, collectedTime)
      : null
  return {
    department,
    ...(values.accessionNo ? { accessionNo: values.accessionNo } : {}),
    ...(values.facilityCode ? { facilityCode: values.facilityCode } : {}),
    ...(values.patientCode ? { patientCode: values.patientCode } : {}),
    sex: values.sex as RegisterSampleRequest['sex'],
    ageBand: values.ageBand as RegisterSampleRequest['ageBand'],
    region: Number(values.region),
    receivedAt: guyanaInstant(values.receivedDate, receivedTime),
    ...(collected ? { collectedAt: collected } : {}),
    priority: values.priority as 'ROUTINE' | 'URGENT',
  }
}
