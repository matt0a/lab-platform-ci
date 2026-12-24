import { formatTime } from '@/lib/format'

import type { SaveKind } from './entryMemory'

/*
 * The words of the check before a save that follows an earlier save that was
 * not made (Amendment 8, D166; plan "Texts"). One table for the four kinds, so
 * the sample, result, QC run and corrective-action surfaces say the same thing
 * the same way. The list is evidence for the person, never a verdict: no text
 * says that an entry is a duplicate, and none discards by default.
 */

export interface CheckpointWords {
  /** "Was this sample already registered?" */
  heading: string
  /** "Your sample registration started at 10:38 was not saved. Since then you registered …" */
  intro: (since: string, department: string) => string
  /** The default, focused: "Back to the form" ("Back to the action" in the dialog). */
  back: string
  /** "This is a different sample, register it" */
  save: string
  /** "Already registered, discard this one" */
  discard: string
  /**
   * "Registered at 10:41." after an item's details; null where the item says
   * itself when it was saved (a corrective action: "For a glucose run,
   * recorded 8 Dec 2026, 10:41.", M1.6e).
   */
  savedAt: ((at: string) => string) | null
  /** An item without details (no read permission, or the record could not be read). */
  unread: (at: string) => string
  /** More saves than the five shown. */
  more: string
  /** "checking-since": the one status line while the list is read. */
  checking: string
  /** The list could not be read ("Try again" offered). */
  failed: string
  /** The anchor is not available (not retried). */
  unavailable: string
  /** The button that saves after a failed check. */
  anyway: string
  /** After "Already …, discard this one". */
  discarded: string
}

/** The verb of a kind in "you registered", "you entered", "you recorded". */
const VERB: Readonly<Record<SaveKind, string>> = {
  sample: 'registered',
  result: 'entered',
  qc_run: 'entered',
  qc_corrective_action: 'recorded',
}

/** What the more line counts: "more samples", "more results", … */
const PLURAL: Readonly<Record<SaveKind, string>> = {
  sample: 'samples',
  result: 'results',
  qc_run: 'runs',
  qc_corrective_action: 'actions',
}

/** "A sample you registered at 10:41." for an item without details. */
const UNREAD: Readonly<Record<SaveKind, string>> = {
  sample: 'A sample you registered',
  result: 'A result you entered',
  qc_run: 'A QC run you entered',
  qc_corrective_action: 'A corrective action you recorded',
}

function capitalised(word: string): string {
  return word.charAt(0).toUpperCase() + word.slice(1)
}

function words(
  kind: SaveKind,
  parts: Pick<CheckpointWords, 'heading' | 'back' | 'save' | 'discard' | 'anyway' | 'discarded'> & {
    /** "sample registration", "result save", "QC run", "corrective action" */
    started: string
    /** "these samples", "these results", "these runs", "these actions" */
    these: string
    /** "Compare them with the one in the form." */
    compare: string
    /** The item says itself when it was saved: no "Recorded at 10:41." after it. */
    itemSaysWhen?: true
  },
): CheckpointWords {
  const verb = VERB[kind]
  return {
    heading: parts.heading,
    intro: (since, department) =>
      `Your ${parts.started} started at ${formatTime(since)} was not saved. Since then you ${verb} ${parts.these} in ${department}. ${parts.compare}`,
    back: parts.back,
    save: parts.save,
    discard: parts.discard,
    savedAt: parts.itemSaysWhen ? null : (at) => `${capitalised(verb)} at ${formatTime(at)}.`,
    unread: (at) => `${UNREAD[kind]} at ${formatTime(at)}.`,
    more: `You ${verb} more ${PLURAL[kind]} since then. Only the first 5 are shown; the one you are looking for may not be among them.`,
    checking: `Checking what you ${verb} since the save that was not made…`,
    failed: `Could not check what you ${verb} since then`,
    unavailable: `Cannot show what you ${verb} since then`,
    anyway: parts.anyway,
    discarded: parts.discarded,
  }
}

/** The texts of the check for each kind of save (plan Amendment 8, "Texts"). */
export const CHECKPOINT_WORDS: Readonly<Record<SaveKind, CheckpointWords>> = {
  sample: words('sample', {
    heading: 'Was this sample already registered?',
    started: 'sample registration',
    these: 'these samples',
    compare: 'Compare them with the one in the form.',
    back: 'Back to the form',
    save: 'This is a different sample, register it',
    discard: 'Already registered, discard this one',
    anyway: 'Register it anyway',
    discarded:
      'Not registered again. Nothing was saved, and the form is empty for the next sample.',
  }),
  result: words('result', {
    heading: 'Was this result already entered?',
    started: 'result save',
    these: 'these results',
    compare: 'Compare them with the one in the form.',
    back: 'Back to the form',
    save: 'This is a different result, save it',
    discard: 'Already entered, discard this one',
    anyway: 'Save it anyway',
    discarded: 'Not entered again. Nothing was saved, and the form is empty for the next result.',
  }),
  qc_run: words('qc_run', {
    heading: 'Was this run already entered?',
    started: 'QC run',
    these: 'these runs',
    compare: 'Compare them with the one in the form.',
    back: 'Back to the form',
    save: 'This is a different run, save it',
    discard: 'Already entered, discard this one',
    anyway: 'Save it anyway',
    discarded: 'Not entered again. Nothing was saved, and the form is empty for the next run.',
  }),
  qc_corrective_action: words('qc_corrective_action', {
    heading: 'Was this corrective action already recorded?',
    started: 'corrective action',
    these: 'these actions',
    compare: 'Compare them with this one.',
    // "For a glucose run, recorded 8 Dec 2026, 10:41." (never the action's text).
    itemSaysWhen: true,
    back: 'Back to the action',
    save: 'This is a different action, record it',
    discard: 'Already recorded, discard this one',
    anyway: 'Record it anyway',
    discarded: 'Not recorded again. Nothing was saved.',
  }),
}

/*
 * What saving would do after a failed check, truthfully, for each kind (plan
 * "When the list could not be read"). A sample's depends on its accession
 * number: a generated one makes a second copy; a typed one is refused.
 */

/** A sample with the accession number left blank (the next number is generated). */
export const SAMPLE_FAILED_BODY_GENERATED =
  'Look in the other window first. If this sample is already registered there, registering it here makes a second copy.'
/** A sample with its accession number typed. */
export const SAMPLE_FAILED_BODY_TYPED =
  'Look in the other window first. If this sample is already registered there with this accession number, registering it here will be refused.'
export const QC_RUN_FAILED_BODY =
  'Look in the other window first. If this run is already entered there, saving it here makes a second copy.'
export const RESULT_FAILED_BODY =
  'Look in the other window first. If this result is already entered there, saving it here will be refused, and the two values need comparing.'
export const CORRECTIVE_ACTION_FAILED_BODY =
  'Look in the other window first. If this action is already recorded there, recording it here is refused unless the run’s review was opened again.'

/*
 * A fact the client can state from its own values, marked on an item (never a
 * verdict, never by patient code or time).
 */
export const SAME_ACCESSION = 'Same accession number as the one in the form.'
export const SAME_SAMPLE_AND_TEST = 'Same sample and test as the one in the form.'
export const SAME_RUN = 'For the same run as this action.'
