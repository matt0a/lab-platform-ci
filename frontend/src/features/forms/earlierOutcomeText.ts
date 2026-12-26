import { ApiError, isApiError } from '@/api/problem'
import { formatTime } from '@/lib/format'

import type { SaveKind } from './entryMemory'
import type { EarlierOutcome, WaitEnd } from './saveFlow'

/*
 * The words for earlier saves (M1-U2b; UI review of 8 Dec; Amendment 7, plan
 * review round 1). One rule, no exceptions: no text tells the user to enter,
 * save or record something again without also telling them to check the other
 * window. A save whose values this tab does not hold may still be shown in
 * another window (a window asleep keeps its values and puts them back when it
 * returns), so its line says to save it there if so; a save whose values are
 * back in this form says to check it was not entered again elsewhere first.
 */

interface KindWords {
  /** "Your <noun> started at …" */
  noun: string
  /** "Otherwise enter it again" or "… record it again". */
  verb: 'enter' | 'record'
  /** "Saved earlier: <what>" when the saved record can no longer be read. */
  savedUnread: string
  /** "Your <noun> in another tab or window was <done>…"; "it is already <done>". */
  done: 'saved' | 'recorded'
  /** "If this is the same <item>, …" */
  item: 'entry' | 'action'
  /** "check the <what> and …" */
  what: 'values' | 'text'
  /** "… and <act> it here" */
  act: 'save' | 'record'
}

/** The words for each kind of save. */
export const KIND_WORDS: Readonly<Record<SaveKind, KindWords>> = {
  sample: {
    noun: 'sample registration',
    verb: 'enter',
    savedUnread: 'a sample you registered',
    done: 'saved',
    item: 'entry',
    what: 'values',
    act: 'save',
  },
  result: {
    noun: 'result save',
    verb: 'enter',
    savedUnread: 'a result you entered',
    done: 'saved',
    item: 'entry',
    what: 'values',
    act: 'save',
  },
  qc_run: {
    noun: 'QC run',
    verb: 'enter',
    savedUnread: 'a QC run you entered',
    done: 'saved',
    item: 'entry',
    what: 'values',
    act: 'save',
  },
  qc_corrective_action: {
    noun: 'corrective action',
    verb: 'record',
    savedUnread: 'a corrective action you recorded',
    done: 'recorded',
    item: 'action',
    what: 'text',
    act: 'record',
  },
}

type NotSaved = { issuedAt: string; endedBy?: WaitEnd; held?: true }

/**
 * What became of an earlier save not saved, and nothing more: "Your result
 * save started at HH:MM was cancelled, so it was not saved." after "Cancel the
 * earlier save", "… did not go through." after any other ending. `elsewhere`:
 * a press of Save was refused because of it, so it was started in another tab
 * or window (never said of a save this tab held).
 */
export function notSavedEarlierFact(outcome: NotSaved, kind: SaveKind, elsewhere: boolean): string {
  const start = `Your ${KIND_WORDS[kind].noun} started at ${formatTime(outcome.issuedAt)}${elsewhere && !outcome.held ? ' in another tab or window' : ''}`
  return outcome.endedBy === 'cancel' && !outcome.held
    ? `${start} was cancelled, so it was not saved.`
    : `${start} did not go through.`
}

/**
 * The line for an earlier save that was not saved, shown above the form.
 * - Values not held here (`held` absent): it may still be shown in another
 *   window. The fact, then "If another window still shows it, save it there.
 *   Otherwise enter it again." (corrective actions: "record it there …
 *   Otherwise record it again.").
 * - While a press refused because of it is reported (`elsewhere`): the fact
 *   only. The refused press's summary, which has the focus, gives the whole
 *   instruction for both entries, so the two never disagree (Amendment 7, plan
 *   review round 2, finding 1).
 * - Values back in this form (`held`, this tab abandoned it itself): "… did
 *   not go through. Check it was not entered again in another window, then
 *   save it." (corrective actions: "… recorded again … then record it.").
 */
export function notSavedEarlierTitle(
  outcome: NotSaved,
  kind: SaveKind,
  elsewhere: boolean,
): string {
  const { verb, act } = KIND_WORDS[kind]
  const fact = notSavedEarlierFact(outcome, kind, elsewhere)
  if (outcome.held) {
    const done = verb === 'enter' ? 'entered' : 'recorded'
    return `${fact} Check it was not ${done} again in another window, then ${act} it.`
  }
  if (elsewhere) return fact
  const there = verb === 'enter' ? 'save it there' : 'record it there'
  return `${fact} If another window still shows it, ${there}. Otherwise ${verb} it again.`
}

/**
 * The title of an earlier save found saved: "Saved earlier: <subject>", or,
 * when its record can no longer be read (null), what it was ("Saved earlier: a
 * result you entered"). A corrective action's title never names the run (its
 * details follow below the title).
 */
export function savedEarlierTitle(kind: SaveKind, subject: string | null): string {
  if (subject === null || kind === 'qc_corrective_action') {
    return `Saved earlier: ${KIND_WORDS[kind].savedUnread}`
  }
  return `Saved earlier: ${subject}`
}

const NOT_SENT = 'Another save of yours was still in progress, so this one was not sent.'

/**
 * What a refused press says about itself and the earlier entry (the end of its
 * summary, its error line and its status line), by what the earlier save came
 * to (Amendment 7, plan review round 2, finding 1). One destination when the
 * two are the same entry, separate instructions when they differ:
 * - not saved, values not here: "If this is the same entry, check the values
 *   and save it here, and do not save it in the other window as well. If it is
 *   a different entry, check the values and save this one here; save the
 *   earlier one in the other window if it is still shown there, otherwise
 *   enter it again.";
 * - not saved, values back here (not reachable with a refused press; kept for
 *   safety): "Check it was not entered again in another window, then check the
 *   values and save it here.";
 * - saved: "If this is the same entry, it is already saved: do not save it
 *   again. If it is a different entry, check the values and save it here.";
 * - not confirmed: "If this is the same entry, check that it was not saved
 *   before you save it here. If it is a different entry, check the values and
 *   save it here."
 * Corrective actions say "action", "text" and "record".
 */
export function refusedThisOne(
  earlier: readonly EarlierOutcome<unknown>[],
  kind: SaveKind,
): string {
  const { verb, done, item, what, act } = KIND_WORDS[kind]
  const different = `If it is a different ${item}, check the ${what} and ${act} it here.`
  if (earlier.length === 0) {
    return `${NOT_SENT} If this is the same ${item}, check that it was not ${done} before you ${act} it here. ${different}`
  }
  if (earlier.some((outcome) => outcome.status === 'saved')) {
    return `${NOT_SENT} If this is the same ${item}, it is already ${done}: do not ${act} it again. ${different}`
  }
  if (earlier.some((outcome) => outcome.status === 'abandoned' && outcome.held)) {
    const entered = verb === 'enter' ? 'entered' : 'recorded'
    return `${NOT_SENT} Check it was not ${entered} again in another window, then check the ${what} and ${act} it here.`
  }
  return `${NOT_SENT} If this is the same ${item}, check the ${what} and ${act} it here, and do not ${act} it in the other window as well. If it is a different ${item}, check the ${what} and ${act} this one here; ${act} the earlier one in the other window if it is still shown there, otherwise ${verb} it again.`
}

/**
 * The sentence of a refused press whose error carries none (never expected:
 * the flow always words it): the one for an earlier entry not saved.
 */
export const REFUSED_BY_EARLIER_SAVE = refusedThisOne(
  [{ key: '', status: 'abandoned', issuedAt: '1970-01-01T00:00:00Z' }],
  'result',
)

/**
 * The refused press's error, carrying its own sentence (`thisOne`) for the
 * error line and the status line, worded by what the earlier save came to, so
 * they say what the summary says. Anything else is returned as it is.
 */
export function withRefusedReason(
  error: unknown,
  earlier: readonly EarlierOutcome<unknown>[],
  kind: SaveKind,
): unknown {
  if (!isApiError(error)) return error
  const problem = typeof error.problem === 'object' && error.problem !== null ? error.problem : {}
  return new ApiError(
    error.status,
    { ...problem, thisOne: refusedThisOne(earlier, kind) },
    error.retryAfterSeconds,
  )
}
