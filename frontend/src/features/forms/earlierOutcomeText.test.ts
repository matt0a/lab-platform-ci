import { writeFileSync } from 'node:fs'

import { describe, expect, it } from 'vitest'

import { ApiError } from '@/api/problem'

import { qcRunSubject } from '@/features/qc/qcRunModel'
import { testNameInSentence } from '@/features/qc/qcDisplay'
import { formatTime } from '@/lib/format'

import {
  KIND_WORDS,
  notSavedEarlierTitle,
  savedEarlierTitle,
  withRefusedReason,
} from './earlierOutcomeText'
import type { SaveKind } from './entryMemory'
import {
  notSavedReason,
  REFUSED_BY_EARLIER_SAVE,
  refusedSaveDescription,
  sampleRejection,
} from './saveErrors'
import { SAVE_CANCELLED_PROBLEM, type EarlierOutcome } from './saveFlow'

/*
 * Amendment 7, plan review round 1: one rule for the words about an earlier
 * save. No text in either window tells the user to enter, save or record
 * something again without also telling them to check the other window. The
 * matrix below is every kind of form × every ending × both places where an
 * earlier save is reported: the line above the form ("notice") and the
 * description of a refused press's summary ("summary"). Full strings.
 *
 * With M1U2B_TEXTS=<path> the same matrix, built by these functions, is
 * written to that file as a table for the plan.
 */

const KINDS: readonly SaveKind[] = ['sample', 'result', 'qc_run', 'qc_corrective_action']
const KIND_NAMES: Readonly<Record<SaveKind, string>> = {
  sample: 'Sample registration',
  result: 'Result entry',
  qc_run: 'QC run entry',
  qc_corrective_action: 'Corrective action',
}

/** Started at 16:32 UTC: 12:32 in Guyana. */
const ISSUED_AT = '2026-11-18T16:32:00Z'
const KEY = '0193b000-0000-7000-8000-000000000001'

/**
 * Each form's own name for a record found saved, as its summary gives it (the
 * same expressions as in the forms); and the subject of its "Saved earlier"
 * title. A corrective action's title never names the run.
 */
const RECORD_NAME: Readonly<Record<SaveKind, string>> = {
  sample: 'sample NPHRL-261118-0009',
  result: 'Glucose for NPHRL-261118-0009',
  qc_run: qcRunSubject('Glucose', '2026-11-18T16:00:00Z'),
  qc_corrective_action: `a ${testNameInSentence('Glucose')} run, recorded ${formatTime('2026-11-18T16:00:00Z')}`,
}

type Ending =
  | 'the cancel button'
  | 'the 45 s cap'
  | 'a lapsed lease'
  | 'abandoned by another window, observed here'
  | 'abandoned by this tab itself (values back here)'
  | 'cancelled elsewhere, values held here'
  | 'completed, record read'
  | 'completed, record not readable (404)'
  | 'no outcome confirmed (nothing found)'

const ENDINGS: readonly Ending[] = [
  'the cancel button',
  'the 45 s cap',
  'a lapsed lease',
  'abandoned by another window, observed here',
  'abandoned by this tab itself (values back here)',
  'cancelled elsewhere, values held here',
  'completed, record read',
  'completed, record not readable (404)',
  'no outcome confirmed (nothing found)',
]

/**
 * What the flow reports for an ending: the earlier outcomes a refused press is
 * described with ([] when nothing was found), or "own" for a save of this tab
 * cancelled from another window (this form's own "Not saved", not an earlier
 * outcome).
 */
function earlierFor(ending: Ending): EarlierOutcome<string>[] | 'own' {
  const abandoned = { key: KEY, status: 'abandoned' as const, issuedAt: ISSUED_AT }
  switch (ending) {
    case 'the cancel button':
      return [{ ...abandoned, endedBy: 'cancel' }]
    case 'the 45 s cap':
      return [{ ...abandoned, endedBy: 'cap' }]
    case 'a lapsed lease':
    case 'abandoned by another window, observed here':
      return [abandoned]
    case 'abandoned by this tab itself (values back here)':
      return [{ ...abandoned, held: true }]
    case 'cancelled elsewhere, values held here':
      return 'own'
    case 'completed, record read':
      return [{ key: KEY, status: 'saved', data: 'read' }]
    case 'completed, record not readable (404)':
      return [{ key: KEY, status: 'saved', data: null }]
    case 'no outcome confirmed (nothing found)':
      return []
  }
}

/** The line above the form, as the forms build it (null: none is shown). */
function notice(kind: SaveKind, ending: Ending): string | null {
  const earlier = earlierFor(ending)
  // A save of this tab cancelled from another window is this form's own "Not saved", in the
  // server's words (the client copy of IdempotentCreatesService.CANCELLED_DETAIL).
  if (earlier === 'own') return SAVE_CANCELLED_PROBLEM.detail
  const outcome = earlier[0]
  if (outcome === undefined) return null
  if (outcome.status === 'abandoned') return notSavedEarlierTitle(outcome, kind, false)
  return savedEarlierTitle(kind, outcome.data ? RECORD_NAME[kind] : null)
}

/**
 * A refused press cannot meet a save this tab abandoned itself: such a save is
 * settled by the recovery the form runs when it opens, before it unlocks, and
 * no other form of the same kind and department runs in the same tab.
 */
function refusable(ending: Ending): boolean {
  return (
    ending !== 'cancelled elsewhere, values held here' &&
    ending !== 'abandoned by this tab itself (values back here)'
  )
}

/** The line above the form while a refused press is reported (the forms' `elsewhere`). */
function noticeRefused(kind: SaveKind, ending: Ending): string | null {
  const earlier = earlierFor(ending)
  if (earlier === 'own' || !refusable(ending)) return null
  const outcome = earlier[0]
  if (outcome === undefined) return null
  if (outcome.status === 'abandoned') return notSavedEarlierTitle(outcome, kind, true)
  return savedEarlierTitle(kind, outcome.data ? RECORD_NAME[kind] : null)
}

/** The description of a refused press's summary, as the forms build it. */
function summary(kind: SaveKind, ending: Ending): string | null {
  const earlier = earlierFor(ending)
  if (earlier === 'own' || !refusable(ending)) return null
  return refusedSaveDescription(earlier, kind, () => RECORD_NAME[kind])
}

/** The server's refusal of a key while another save is unresolved. */
const REFUSED = new ApiError(
  409,
  {
    status: 409,
    title: 'Previous save not finished',
    detail: 'Finish or check the previous save first.',
  },
  null,
)

/**
 * The refused press's status line after "Not saved (<subject>): ", as the forms
 * build it: the flow words the error by the earlier outcomes, the form reads it.
 */
function statusLine(kind: SaveKind, ending: Ending): string | null {
  const earlier = earlierFor(ending)
  if (earlier === 'own' || !refusable(ending)) return null
  return notSavedReason(sampleRejection(withRefusedReason(REFUSED, earlier, kind), {}, {}))
}

const AGAIN =
  'Another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.'
const CANCELLED_HERE =
  'This save was cancelled from another window, so nothing was saved. Check it was not entered again there, then save it.'

/**
 * Every expected string, typed out: the notice above the form, the notice while a refused press
 * is reported, the refused-press summary and its status line (null: none is shown).
 */
const EXPECTED: Readonly<
  Record<
    SaveKind,
    Record<Ending, readonly [string | null, string | null, string | null, string | null]>
  >
> = {
  sample: {
    'the cancel button': [
      'Your sample registration started at 12:32 was cancelled, so it was not saved. If another window still shows it, save it there. Otherwise enter it again.',
      'Your sample registration started at 12:32 in another tab or window was cancelled, so it was not saved.',
      'Your sample registration started at 12:32 in another tab or window was cancelled, so it was not saved. Another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
    ],
    'the 45 s cap': [
      'Your sample registration started at 12:32 did not go through. If another window still shows it, save it there. Otherwise enter it again.',
      'Your sample registration started at 12:32 in another tab or window did not go through.',
      'Your sample registration started at 12:32 in another tab or window did not go through. Another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
    ],
    'a lapsed lease': [
      'Your sample registration started at 12:32 did not go through. If another window still shows it, save it there. Otherwise enter it again.',
      'Your sample registration started at 12:32 in another tab or window did not go through.',
      'Your sample registration started at 12:32 in another tab or window did not go through. Another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
    ],
    'abandoned by another window, observed here': [
      'Your sample registration started at 12:32 did not go through. If another window still shows it, save it there. Otherwise enter it again.',
      'Your sample registration started at 12:32 in another tab or window did not go through.',
      'Your sample registration started at 12:32 in another tab or window did not go through. Another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
    ],
    'abandoned by this tab itself (values back here)': [
      'Your sample registration started at 12:32 did not go through. Check it was not entered again in another window, then save it.',
      null,
      null,
      null,
    ],
    'cancelled elsewhere, values held here': [
      'This save was cancelled from another window, so nothing was saved. Check it was not entered again there, then save it.',
      null,
      null,
      null,
    ],
    'completed, record read': [
      'Saved earlier: sample NPHRL-261118-0009',
      'Saved earlier: sample NPHRL-261118-0009',
      'Your sample registration in another tab or window was saved: sample NPHRL-261118-0009. Another save of yours was still in progress, so this one was not sent. If this is the same entry, it is already saved: do not save it again. If it is a different entry, check the values and save it here.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, it is already saved: do not save it again. If it is a different entry, check the values and save it here.',
    ],
    'completed, record not readable (404)': [
      'Saved earlier: a sample you registered',
      'Saved earlier: a sample you registered',
      'Your sample registration in another tab or window was saved. Another save of yours was still in progress, so this one was not sent. If this is the same entry, it is already saved: do not save it again. If it is a different entry, check the values and save it here.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, it is already saved: do not save it again. If it is a different entry, check the values and save it here.',
    ],
    'no outcome confirmed (nothing found)': [
      null,
      null,
      'We could not confirm the outcome of your sample registration in another tab or window. Another save of yours was still in progress, so this one was not sent. If this is the same entry, check that it was not saved before you save it here. If it is a different entry, check the values and save it here.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, check that it was not saved before you save it here. If it is a different entry, check the values and save it here.',
    ],
  },
  result: {
    'the cancel button': [
      'Your result save started at 12:32 was cancelled, so it was not saved. If another window still shows it, save it there. Otherwise enter it again.',
      'Your result save started at 12:32 in another tab or window was cancelled, so it was not saved.',
      'Your result save started at 12:32 in another tab or window was cancelled, so it was not saved. Another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
    ],
    'the 45 s cap': [
      'Your result save started at 12:32 did not go through. If another window still shows it, save it there. Otherwise enter it again.',
      'Your result save started at 12:32 in another tab or window did not go through.',
      'Your result save started at 12:32 in another tab or window did not go through. Another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
    ],
    'a lapsed lease': [
      'Your result save started at 12:32 did not go through. If another window still shows it, save it there. Otherwise enter it again.',
      'Your result save started at 12:32 in another tab or window did not go through.',
      'Your result save started at 12:32 in another tab or window did not go through. Another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
    ],
    'abandoned by another window, observed here': [
      'Your result save started at 12:32 did not go through. If another window still shows it, save it there. Otherwise enter it again.',
      'Your result save started at 12:32 in another tab or window did not go through.',
      'Your result save started at 12:32 in another tab or window did not go through. Another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
    ],
    'abandoned by this tab itself (values back here)': [
      'Your result save started at 12:32 did not go through. Check it was not entered again in another window, then save it.',
      null,
      null,
      null,
    ],
    'cancelled elsewhere, values held here': [
      'This save was cancelled from another window, so nothing was saved. Check it was not entered again there, then save it.',
      null,
      null,
      null,
    ],
    'completed, record read': [
      'Saved earlier: Glucose for NPHRL-261118-0009',
      'Saved earlier: Glucose for NPHRL-261118-0009',
      'Your result save in another tab or window was saved: Glucose for NPHRL-261118-0009. Another save of yours was still in progress, so this one was not sent. If this is the same entry, it is already saved: do not save it again. If it is a different entry, check the values and save it here.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, it is already saved: do not save it again. If it is a different entry, check the values and save it here.',
    ],
    'completed, record not readable (404)': [
      'Saved earlier: a result you entered',
      'Saved earlier: a result you entered',
      'Your result save in another tab or window was saved. Another save of yours was still in progress, so this one was not sent. If this is the same entry, it is already saved: do not save it again. If it is a different entry, check the values and save it here.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, it is already saved: do not save it again. If it is a different entry, check the values and save it here.',
    ],
    'no outcome confirmed (nothing found)': [
      null,
      null,
      'We could not confirm the outcome of your result save in another tab or window. Another save of yours was still in progress, so this one was not sent. If this is the same entry, check that it was not saved before you save it here. If it is a different entry, check the values and save it here.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, check that it was not saved before you save it here. If it is a different entry, check the values and save it here.',
    ],
  },
  qc_run: {
    'the cancel button': [
      'Your QC run started at 12:32 was cancelled, so it was not saved. If another window still shows it, save it there. Otherwise enter it again.',
      'Your QC run started at 12:32 in another tab or window was cancelled, so it was not saved.',
      'Your QC run started at 12:32 in another tab or window was cancelled, so it was not saved. Another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
    ],
    'the 45 s cap': [
      'Your QC run started at 12:32 did not go through. If another window still shows it, save it there. Otherwise enter it again.',
      'Your QC run started at 12:32 in another tab or window did not go through.',
      'Your QC run started at 12:32 in another tab or window did not go through. Another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
    ],
    'a lapsed lease': [
      'Your QC run started at 12:32 did not go through. If another window still shows it, save it there. Otherwise enter it again.',
      'Your QC run started at 12:32 in another tab or window did not go through.',
      'Your QC run started at 12:32 in another tab or window did not go through. Another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
    ],
    'abandoned by another window, observed here': [
      'Your QC run started at 12:32 did not go through. If another window still shows it, save it there. Otherwise enter it again.',
      'Your QC run started at 12:32 in another tab or window did not go through.',
      'Your QC run started at 12:32 in another tab or window did not go through. Another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, check the values and save it here, and do not save it in the other window as well. If it is a different entry, check the values and save this one here; save the earlier one in the other window if it is still shown there, otherwise enter it again.',
    ],
    'abandoned by this tab itself (values back here)': [
      'Your QC run started at 12:32 did not go through. Check it was not entered again in another window, then save it.',
      null,
      null,
      null,
    ],
    'cancelled elsewhere, values held here': [
      'This save was cancelled from another window, so nothing was saved. Check it was not entered again there, then save it.',
      null,
      null,
      null,
    ],
    'completed, record read': [
      'Saved earlier: the glucose QC run of 18\u00a0Nov\u00a02026, 12:00',
      'Saved earlier: the glucose QC run of 18\u00a0Nov\u00a02026, 12:00',
      'Your QC run in another tab or window was saved: the glucose QC run of 18\u00a0Nov\u00a02026, 12:00. Another save of yours was still in progress, so this one was not sent. If this is the same entry, it is already saved: do not save it again. If it is a different entry, check the values and save it here.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, it is already saved: do not save it again. If it is a different entry, check the values and save it here.',
    ],
    'completed, record not readable (404)': [
      'Saved earlier: a QC run you entered',
      'Saved earlier: a QC run you entered',
      'Your QC run in another tab or window was saved. Another save of yours was still in progress, so this one was not sent. If this is the same entry, it is already saved: do not save it again. If it is a different entry, check the values and save it here.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, it is already saved: do not save it again. If it is a different entry, check the values and save it here.',
    ],
    'no outcome confirmed (nothing found)': [
      null,
      null,
      'We could not confirm the outcome of your QC run in another tab or window. Another save of yours was still in progress, so this one was not sent. If this is the same entry, check that it was not saved before you save it here. If it is a different entry, check the values and save it here.',
      'another save of yours was still in progress, so this one was not sent. If this is the same entry, check that it was not saved before you save it here. If it is a different entry, check the values and save it here.',
    ],
  },
  qc_corrective_action: {
    'the cancel button': [
      'Your corrective action started at 12:32 was cancelled, so it was not saved. If another window still shows it, record it there. Otherwise record it again.',
      'Your corrective action started at 12:32 in another tab or window was cancelled, so it was not saved.',
      'Your corrective action started at 12:32 in another tab or window was cancelled, so it was not saved. Another save of yours was still in progress, so this one was not sent. If this is the same action, check the text and record it here, and do not record it in the other window as well. If it is a different action, check the text and record this one here; record the earlier one in the other window if it is still shown there, otherwise record it again.',
      'another save of yours was still in progress, so this one was not sent. If this is the same action, check the text and record it here, and do not record it in the other window as well. If it is a different action, check the text and record this one here; record the earlier one in the other window if it is still shown there, otherwise record it again.',
    ],
    'the 45 s cap': [
      'Your corrective action started at 12:32 did not go through. If another window still shows it, record it there. Otherwise record it again.',
      'Your corrective action started at 12:32 in another tab or window did not go through.',
      'Your corrective action started at 12:32 in another tab or window did not go through. Another save of yours was still in progress, so this one was not sent. If this is the same action, check the text and record it here, and do not record it in the other window as well. If it is a different action, check the text and record this one here; record the earlier one in the other window if it is still shown there, otherwise record it again.',
      'another save of yours was still in progress, so this one was not sent. If this is the same action, check the text and record it here, and do not record it in the other window as well. If it is a different action, check the text and record this one here; record the earlier one in the other window if it is still shown there, otherwise record it again.',
    ],
    'a lapsed lease': [
      'Your corrective action started at 12:32 did not go through. If another window still shows it, record it there. Otherwise record it again.',
      'Your corrective action started at 12:32 in another tab or window did not go through.',
      'Your corrective action started at 12:32 in another tab or window did not go through. Another save of yours was still in progress, so this one was not sent. If this is the same action, check the text and record it here, and do not record it in the other window as well. If it is a different action, check the text and record this one here; record the earlier one in the other window if it is still shown there, otherwise record it again.',
      'another save of yours was still in progress, so this one was not sent. If this is the same action, check the text and record it here, and do not record it in the other window as well. If it is a different action, check the text and record this one here; record the earlier one in the other window if it is still shown there, otherwise record it again.',
    ],
    'abandoned by another window, observed here': [
      'Your corrective action started at 12:32 did not go through. If another window still shows it, record it there. Otherwise record it again.',
      'Your corrective action started at 12:32 in another tab or window did not go through.',
      'Your corrective action started at 12:32 in another tab or window did not go through. Another save of yours was still in progress, so this one was not sent. If this is the same action, check the text and record it here, and do not record it in the other window as well. If it is a different action, check the text and record this one here; record the earlier one in the other window if it is still shown there, otherwise record it again.',
      'another save of yours was still in progress, so this one was not sent. If this is the same action, check the text and record it here, and do not record it in the other window as well. If it is a different action, check the text and record this one here; record the earlier one in the other window if it is still shown there, otherwise record it again.',
    ],
    'abandoned by this tab itself (values back here)': [
      'Your corrective action started at 12:32 did not go through. Check it was not recorded again in another window, then record it.',
      null,
      null,
      null,
    ],
    'cancelled elsewhere, values held here': [
      'This save was cancelled from another window, so nothing was saved. Check it was not entered again there, then save it.',
      null,
      null,
      null,
    ],
    'completed, record read': [
      'Saved earlier: a corrective action you recorded',
      'Saved earlier: a corrective action you recorded',
      'Your corrective action in another tab or window was recorded: a glucose run, recorded 12:00. Another save of yours was still in progress, so this one was not sent. If this is the same action, it is already recorded: do not record it again. If it is a different action, check the text and record it here.',
      'another save of yours was still in progress, so this one was not sent. If this is the same action, it is already recorded: do not record it again. If it is a different action, check the text and record it here.',
    ],
    'completed, record not readable (404)': [
      'Saved earlier: a corrective action you recorded',
      'Saved earlier: a corrective action you recorded',
      'Your corrective action in another tab or window was recorded. Another save of yours was still in progress, so this one was not sent. If this is the same action, it is already recorded: do not record it again. If it is a different action, check the text and record it here.',
      'another save of yours was still in progress, so this one was not sent. If this is the same action, it is already recorded: do not record it again. If it is a different action, check the text and record it here.',
    ],
    'no outcome confirmed (nothing found)': [
      null,
      null,
      'We could not confirm the outcome of your corrective action in another tab or window. Another save of yours was still in progress, so this one was not sent. If this is the same action, check that it was not recorded before you record it here. If it is a different action, check the text and record it here.',
      'another save of yours was still in progress, so this one was not sent. If this is the same action, check that it was not recorded before you record it here. If it is a different action, check the text and record it here.',
    ],
  },
}

describe('the words for earlier saves: every kind × every ending × every place (Amendment 7)', () => {
  it('the shared sentences', () => {
    expect(REFUSED_BY_EARLIER_SAVE).toBe(AGAIN)
    expect(SAVE_CANCELLED_PROBLEM.detail).toBe(CANCELLED_HERE)
    expect(Object.keys(KIND_WORDS).sort()).toEqual([...KINDS].sort())
  })

  for (const kind of KINDS) {
    describe(KIND_NAMES[kind], () => {
      it.each(ENDINGS)('%s', (ending) => {
        const [noticeText, noticeRefusedText, summaryText, statusText] = EXPECTED[kind][ending]
        expect(notice(kind, ending)).toBe(noticeText)
        expect(noticeRefused(kind, ending)).toBe(noticeRefusedText)
        expect(summary(kind, ending)).toBe(summaryText)
        expect(statusLine(kind, ending)).toBe(statusText)
      })
    })
  }

  it('the rule: every line that says to enter, save or record again also says when not to', () => {
    for (const kind of KINDS) {
      for (const ending of ENDINGS) {
        for (const text of [
          notice(kind, ending),
          noticeRefused(kind, ending),
          summary(kind, ending),
          statusLine(kind, ending),
        ]) {
          if (
            text === null ||
            !/\b(enter|save|record)\b[^.]*\b(again|here)\b|\bthen (save|record) it\b/i.test(text)
          )
            continue
          // The other window, or the same entry: following it never makes the same record twice.
          expect(text).toMatch(/other window|another window|there|same entry|same action/)
        }
      }
    }
  })

  it('a refused press after a save this tab abandoned itself (not reachable; kept for safety)', () => {
    const earlier: EarlierOutcome<string>[] = [
      { key: KEY, status: 'abandoned', issuedAt: ISSUED_AT, held: true },
    ]
    expect(refusedSaveDescription(earlier, 'result', () => '')).toBe(
      'Your result save started at 12:32 did not go through. Another save of yours was still in progress, so this one was not sent. Check it was not entered again in another window, then check the values and save it here.',
    )
  })

  it.runIf(Boolean(process.env.M1U2B_TEXTS))('writes the matrix for the plan', () => {
    const lines = [
      '# M1-U2b: the words for earlier saves (generated by earlierOutcomeText.test.ts)',
      '',
      'Built by running notSavedEarlierTitle, savedEarlierTitle, refusedSaveDescription, withRefusedReason with sampleRejection and notSavedReason (the status line), and SAVE_CANCELLED_PROBLEM (frontend/src/features/forms). Start time 12:32 (Guyana time); record names as each form gives them. Every sentence is written out in full.',
      '',
    ]
    const own =
      'Not a refused press: reported as this form’s own “Not saved”, in the server’s words (left as it is).'
    const unreachable =
      'Not reachable: a save this tab abandoned itself is settled by the recovery the form runs when it opens, before it unlocks, so no press can be refused because of it.'
    const none = 'No line above the form (nothing was found).'
    for (const kind of KINDS) {
      lines.push(
        `## ${KIND_NAMES[kind]}`,
        '',
        '| Ending | Notice above the form | Notice above the form while a refused press is reported | Refused-press summary (description) | Refused-press status line, after “Not saved (<subject>): ” |',
        '| --- | --- | --- | --- | --- |',
      )
      for (const ending of ENDINGS) {
        const absent =
          ending === 'cancelled elsewhere, values held here'
            ? own
            : !refusable(ending)
              ? unreachable
              : none
        lines.push(
          `| ${ending} | ${notice(kind, ending) ?? none} | ${noticeRefused(kind, ending) ?? absent} | ${summary(kind, ending) ?? absent} | ${statusLine(kind, ending) ?? absent} |`,
        )
      }
      lines.push('')
    }
    writeFileSync(process.env.M1U2B_TEXTS!, `${lines.join('\n')}\n`)
  })
})
