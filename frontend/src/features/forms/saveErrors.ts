import { describeApiError, isApiError, MESSAGES, withFieldLabels } from '@/api/problem'
import { problemFieldErrors, type FieldError } from '@/components/form/fieldErrors'
import { testNameInSentence } from '@/features/qc/qcDisplay'
import { formatTime } from '@/lib/format'

import { attributePath, baseMessage, withEntryLabel } from './ajvResolver'
import {
  KIND_WORDS,
  notSavedEarlierFact,
  REFUSED_BY_EARLIER_SAVE,
  refusedThisOne,
} from './earlierOutcomeText'
import type { CheckpointFacts, SaveKind } from './entryMemory'
import { keywordOfServerMessage, UNKNOWN_FIELD_MESSAGE } from './fieldMessages'
import { locateField, type FormModel } from './formModel'
import { checkpointFacts, type AfterCheckpoint, type EarlierOutcome } from './saveFlow'

/*
 * "Not saved" (plan S1.8b): a first attempt refused with 400, 409 or 422.
 * The server's Problem Details become messages next to the fields and in the
 * error summary. Field names the form does not show become one form-level
 * message; nothing the user submitted is echoed.
 */

export { REFUSED_BY_EARLIER_SAVE } from './earlierOutcomeText'

/**
 * The reason of a refused press, as the flow worded it by what the earlier
 * save came to (`withRefusedReason`), or the sentence for one not saved.
 */
export function refusedReason(error: unknown): string {
  const thisOne = isApiError(error)
    ? (error.problem as { thisOne?: unknown } | null)?.thisOne
    : undefined
  return typeof thisOne === 'string' ? thisOne : REFUSED_BY_EARLIER_SAVE
}

/**
 * The description read with a refused save's summary: what became of the save
 * in the other tab or window, in the words of its line above the form (with
 * what to do about it), then why this one was not sent and what to do with it.
 * `name` names a record the server returned.
 */
export function refusedSaveDescription<T>(
  earlier: readonly EarlierOutcome<T>[],
  kind: SaveKind,
  name: (record: T) => string,
): string {
  const { noun, done } = KIND_WORDS[kind]
  const other =
    earlier.length === 0
      ? `We could not confirm the outcome of your ${noun} in another tab or window.`
      : earlier
          .map((outcome) => {
            // The fact only: the instruction for both entries follows (Amendment 7, round 2).
            if (outcome.status === 'abandoned') return notSavedEarlierFact(outcome, kind, true)
            return outcome.data
              ? `Your ${noun} in another tab or window was ${done}: ${name(outcome.data)}.`
              : `Your ${noun} in another tab or window was ${done}.`
          })
          .join(' ')
  return `${other} ${refusedThisOne(earlier, kind)}`
}

/**
 * A save for a test retired since the page was loaded (S2.15): the server's
 * reason, and what to do. A reload lists only the tests in use.
 */
export const RETIRED_TEST_ON_SAVE =
  'This test is no longer offered. Reload the page to see the tests in use.'

/** 409 "This test is no longer offered." (S2.15): the test was retired; it takes no new results or QC runs. */
export function isRetiredTest(error: unknown): boolean {
  return (
    isApiError(error) &&
    error.status === 409 &&
    (error.problem as { title?: unknown } | null)?.title === 'Test no longer offered'
  )
}

/** The server refused a new key because an earlier save of this user is unresolved. */
export function isRefusedByEarlierSave(error: unknown): boolean {
  return (
    isApiError(error) &&
    error.status === 409 &&
    (error.problem as { title?: unknown } | null)?.title === 'Previous save not finished'
  )
}

function serverErrors(error: unknown): { field: string | null; message: string }[] {
  // By the time this is shown the earlier save is settled, so the server's "finish it first" is out of date.
  if (isRefusedByEarlierSave(error)) return [{ field: null, message: refusedReason(error) }]
  if (isRetiredTest(error)) return [{ field: null, message: RETIRED_TEST_ON_SAVE }]
  if (!isApiError(error)) return describeApiError(error).errors
  if (error.status === 400) {
    const problem = error.problem as { errors?: unknown } | null
    const list = Array.isArray(problem?.errors)
      ? problemFieldErrors({ errors: problem.errors })
      : []
    return list.length > 0 ? list : [{ field: null, message: MESSAGES.badRequest }]
  }
  if (error.status === 409 || error.status === 422) {
    const list = problemFieldErrors(error.problem)
    return list.length > 0 ? list : [{ field: null, message: MESSAGES.badRequest }]
  }
  return describeApiError(error).errors
}

function dedupe<T extends FieldError>(errors: T[]): T[] {
  const seen = new Set<string>()
  return errors.filter((error) => {
    const key = `${error.field ?? ''}\u0000${error.message}`
    if (seen.has(key)) return false
    seen.add(key)
    return true
  })
}

/**
 * Field errors for a refused sample registration. `fields` maps request
 * fields to form fields (receivedAt → receivedDate); `labels` names them.
 * `rewrite` may put a field's server message in the form's own words first.
 */
export function sampleRejection(
  error: unknown,
  fields: Readonly<Record<string, string>>,
  labels: Readonly<Record<string, string>>,
  rewrite: (field: string, message: string) => string = (_field, message) => message,
): FieldError[] {
  return dedupe(
    serverErrors(error).map((item) => {
      if (item.field === null) return { field: null, message: item.message }
      const target = fields[item.field]
      if (!target) return { field: null, message: MESSAGES.badRequest }
      const message = rewrite(item.field, item.message)
      const [sentence] = withFieldLabels([{ field: item.field, message }], labels)
      return { field: target, message: sentence!.message }
    }),
  )
}

const FORM_OUT_OF_DATE =
  'This form version is not one the server knows. Reload the page and enter the result again.'
const NO_RESULT = 'Enter the result before saving.'

/** A refused result's error, with the group entry it belongs to (so it can follow the entry). */
export interface ResultFieldError extends FieldError {
  /**
   * For a field of a group entry: the group, the entry's position when sent,
   * the field's path inside the entry ("organism", or "susceptibility.CIP" for
   * one antibiotic, S3b.13) and the message without the entry's name.
   */
  entry?: { group: string; index: number; field: string; base: string }
}

/**
 * Field errors for a refused result. Errors on `attributes/<field>` read the
 * same as the browser's own check of that field; other request fields become
 * form-level messages. `document` is the attributes that were sent, so a
 * phenotype that does not apply can be named. `afterCheckpoint`: the save
 * followed a check (Amendment 8), which words a "Result already recorded".
 */
export function resultRejection(
  error: unknown,
  model: FormModel,
  testName?: string,
  document?: Readonly<Record<string, unknown>>,
  afterCheckpoint?: AfterCheckpoint<unknown>,
): ResultFieldError[] {
  if (testName && isResultAlreadyRecorded(error)) {
    const facts = afterCheckpoint ? checkpointFacts(afterCheckpoint) : undefined
    return [{ field: null, message: alreadyRecordedMessage(testName, facts) }]
  }
  return dedupe(
    serverErrors(error).map((item) => {
      const field = item.field
      if (field === null) return { field: null, message: item.message }
      if (field.startsWith('attributes/')) {
        // A JSON Pointer below attributes, nested for lists (S3b.4): attributes/isolates/0/phenotypes/1,
        // and for one antibiotic of an isolate's susceptibility results (S3b.13): …/susceptibility/CIP.
        const pointer = field.slice('attributes'.length)
        const location = locateField(model, pointer)
        const keyword = keywordOfServerMessage(item.message) ?? 'unknown'
        // An unknown member is reported on the object that holds it, whose name is never shown.
        if (!location || keyword === 'additionalProperties') {
          return { field: null, message: UNKNOWN_FIELD_MESSAGE }
        }
        const base = baseMessage(model, location, keyword, document, pointer)
        return {
          field: attributePath(location.path),
          message: withEntryLabel(model, location.path, base),
          ...(location.entry
            ? {
                entry: {
                  group: location.entry.group.name,
                  index: location.entry.index,
                  // The path inside the entry: "phenotypes", or "susceptibility.CIP".
                  field: location.path.split('.').slice(2).join('.'),
                  base,
                },
              }
            : {}),
        }
      }
      if (field === 'attributes') {
        const keyword = keywordOfServerMessage(item.message)
        return {
          field: null,
          message: keyword === 'additionalProperties' ? UNKNOWN_FIELD_MESSAGE : NO_RESULT,
        }
      }
      if (field === 'accessionNo') {
        return {
          field: 'accessionNo',
          message: withFieldLabels([item], { accessionNo: 'Accession number' })[0]!.message,
        }
      }
      if (field === 'formSchemaVersion') return { field: null, message: FORM_OUT_OF_DATE }
      return { field: null, message: MESSAGES.badRequest }
    }),
  )
}

/** The server's 409 "Result already recorded": this sample already has a result for this test. */
export function isResultAlreadyRecorded(error: unknown): boolean {
  return (
    isApiError(error) &&
    error.status === 409 &&
    (error.problem as { title?: unknown } | null)?.title === 'Result already recorded'
  )
}

/*
 * What the words of a refusal need of a check (`CheckpointFacts`, kept in
 * `entryMemory` with a pending save) and how they are taken out of a check's
 * context (`checkpointFacts`, in `saveFlow`): nothing else of the listed
 * records, so a refusal kept on screen keeps none of them (M1-U2d privacy
 * review, L1).
 */
export type { CheckpointFacts } from './entryMemory'
export { checkpointFacts } from './saveFlow'

/** What a refused result after a check asks for, whatever the two values are (Amendment 8). */
const COMPARE_FIRST =
  'Compare its value with the one in the form before doing anything else. If they differ, do not enter it again: find out which value is right first.'

/**
 * The refusal of a result for a sample and test that already has one, worded by
 * what the client knows (Amendment 8, "The result refusal after a check"). A
 * stored result proves that a result exists, not that its value is the one in
 * the form, so no text says the task is done or which value is wrong. After a
 * check that listed the same sample and test: when that result was entered.
 * After a check that did not show it (an empty answer, or a failed check): that
 * it may have been entered in another window. Otherwise the text of before.
 */
export function alreadyRecordedMessage(testName: string, checkpoint?: CheckpointFacts): string {
  // As in the QC sentences: "a glucose result", but "a Dengue IgM ELISA result" (S2.15b UI review).
  const result = `${withArticle(testNameInSentence(testName))} result`
  if (checkpoint?.sameSavedAt) {
    return `This sample already has ${result}, entered at ${formatTime(checkpoint.sameSavedAt)} after the earlier save was not made. ${COMPARE_FIRST}`
  }
  if (checkpoint) {
    return `This sample already has ${result}. It may have been entered in another window after the earlier save was not made. ${COMPARE_FIRST}`
  }
  return `This sample already has ${result}. Check the accession number and test.`
}

/** "a glucose", "an HIV screen" (acronyms read by their letters). */
function withArticle(name: string): string {
  const first = name.split(/\s+/)[0] ?? ''
  const acronym = /^[A-Z0-9]{2,}$/.test(first)
  const vowelSound = acronym ? /^[AEFHILMNORSX]/.test(first) : /^[aeiou]/i.test(first)
  return `${vowelSound ? 'an' : 'a'} ${name}`
}

/** The reason after "Not saved: " in SaveStatus. */
export function notSavedReason(errors: readonly FieldError[]): string {
  if (errors.some((error) => error.field !== null) || errors.length > 1) {
    return 'fix the problems listed at the top of the form.'
  }
  const message = errors[0]?.message ?? MESSAGES.unexpected
  // "This sample already has…" reads as "Not saved: this sample already has…".
  return /^[A-Z][a-z]/.test(message) ? message.charAt(0).toLowerCase() + message.slice(1) : message
}
