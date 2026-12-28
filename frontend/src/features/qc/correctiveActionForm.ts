import { z } from 'zod'

import { isApiError } from '@/api/problem'
import type { QcRun } from '@/api/qc'
import type { FieldError } from '@/components/form/fieldErrors'
import { sampleRejection } from '@/features/forms/saveErrors'
import { formatDateTime } from '@/lib/format'

import { testNameInSentence } from './qcDisplay'

/*
 * The corrective-action form (plan S2.9b, S2.6b): what was done about a
 * rejected run whose review is open. Same rules as the backend's
 * QcCorrectiveActionRequest (required, at most 1000 characters), checked in
 * the browser first; the server also refuses control and invisible
 * formatting characters.
 */

export const ACTION_MAX_LENGTH = 1000

/** Under the text box (S2.6b privacy review): the text is QC information only. */
export const PERSONAL_DATA_HINT =
  'QC information only. Do not enter patient names, contact details, patient codes or accession numbers.'

export interface CorrectiveActionValues {
  action: string
}

/** What a pending save keeps to show its dialog again after a remount. */
export interface CorrectiveActionSnapshot {
  run: QcRun
  /** "Glucose run of 21 Nov 2026, 10:15". */
  runName: string
  values: CorrectiveActionValues
}

export const correctiveActionSchema = z.object({
  action: z
    .string()
    .refine((value) => value.trim() !== '', {
      message: 'Describe what was done about the rejected run.',
    })
    .refine((value) => value.length <= ACTION_MAX_LENGTH, {
      message: `Shorten the description to ${ACTION_MAX_LENGTH.toLocaleString('en-GB')} characters or fewer.`,
    }),
})

const count = (value: number) => value.toLocaleString('en-GB')

/**
 * The running count under the text box (S2.9b UI review): "850 characters
 * left", or past the limit "1,150 characters, 150 too many".
 */
export function characterCount(length: number): string {
  const left = ACTION_MAX_LENGTH - length
  if (left >= 0) return `${count(left)} ${left === 1 ? 'character' : 'characters'} left.`
  return `${count(length)} characters, ${count(-left)} too many.`
}

/** The 409 of a run whose review is no longer open, in words that say what to do. */
export const REVIEW_NOT_OPEN =
  'This run’s review has already been closed. Close this window to see the updated list.'

/** The server refused the action because the run's review is no longer open (S2.6b, 409). */
export function isReviewNotOpen(error: unknown): boolean {
  return (
    isApiError(error) &&
    error.status === 409 &&
    (error.problem as { title?: unknown } | null)?.title === 'Review not open'
  )
}

const RUN_OF = ' run of '

/** "Glucose run of 21 Nov 2026, 10:15", to start a sentence or a title. */
export function runName(testName: string, run: Pick<QcRun, 'runAt'>): string {
  return `${testName}${RUN_OF}${formatDateTime(run.runAt)}`
}

/** A `runName` in the middle of a sentence: "glucose run of …", "Dengue NS1 antigen run of …". */
export function runNameInSentence(name: string): string {
  const at = name.lastIndexOf(RUN_OF)
  if (at < 0) return testNameInSentence(name)
  return `${testNameInSentence(name.slice(0, at))}${name.slice(at)}`
}

/** What the save is about: "the corrective action for the glucose run of 21 Nov 2026, 10:15". */
export function correctiveActionSubject(name: string): string {
  return `the corrective action for the ${runNameInSentence(name)}`
}

/** Field errors for a refused corrective action: the text's own, or one for the whole form. */
export function correctiveActionRejection(error: unknown): FieldError[] {
  if (isReviewNotOpen(error)) return [{ field: null, message: REVIEW_NOT_OPEN }]
  return sampleRejection(error, { action: 'action' }, { action: 'The corrective action' })
}
