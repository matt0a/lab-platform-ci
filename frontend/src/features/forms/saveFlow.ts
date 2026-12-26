import {
  ISSUE_TIMEOUT_MS,
  OPERATION_TIMEOUT_MS,
  SAVE_TIMEOUT_MS,
  type LaterSave,
  type LaterSaves,
  type Operation,
  type OperationResource,
} from '@/api/entry'
import { identityToken, isCurrentIdentity, onSignedIn, type IdentityToken } from '@/api/identity'
import { ApiError, isApiError } from '@/api/problem'
import { sessionStore } from '@/api/session'

import {
  addPendingSave,
  getPendingSave,
  pendingSaves,
  removePendingSave,
  type AttemptResult,
  type CheckpointFacts,
  type PendingSave,
  type SaveKind,
} from './entryMemory'
import { withRefusedReason } from './earlierOutcomeText'
import { sendHeartbeat, syncHeartbeats } from './heartbeats'

/*
 * Saves with server-issued operation keys (plan S1.13b, replacing the S1.8b
 * client keys). For one form (a kind of record in one department):
 *
 * 1. Recovery gate. Before the form unlocks, the user's unresolved
 *    operations are fetched from the server and settled one by one:
 *    COMPLETED → "Saved earlier", then acknowledged; ABANDONED → acknowledged;
 *    ISSUED with its payload still in this tab's memory → retried with the
 *    same key, unless this tab abandoned it itself (M1.6: the abandon is sent
 *    again, never the save); ISSUED without a payload → abandoned only if the window holding
 *    it has stopped trying it (M1.5d: `ifInactive`, decided by the server's
 *    lease). While that window is still trying, the form waits ("waiting"),
 *    checks every WAIT_POLL_MS, and after WAIT_CAP_MS, or when the user presses
 *    "Cancel the earlier save", abandons it unconditionally. Either way it ends
 *    as COMPLETED or ABANDONED ("did not go through"), then acknowledged. A save
 *    of this tab found resolved elsewhere is never dropped silently: cancelled,
 *    its values come back with "Not saved"; completed, it is "Saved earlier".
 *    The form unlocks only when nothing is unresolved.
 * 2. Each new save first issues a key, then sends the create. A key that took
 *    10 s or more to arrive is never used (M1.5c): the press is "Not saved".
 *    While an attempt is in flight or a retry is scheduled, heartbeats keep the
 *    key's lease (heartbeats.ts), so another window waits for this save
 *    instead of cancelling it. Retries keep the key and the exact body.
 *    A key refused with 409 (another session holds
 *    an unresolved save) sends nothing: recovery settles that other save, and
 *    when the form unlocks this press is reported as "Not saved" for its own
 *    record, with the typed values kept for the user to save again.
 * 3. A definite rejection on any attempt (400, 409, 422) stops the retries
 *    and abandons the key under the server's lock: COMPLETED means an earlier
 *    attempt did write ("Saved"); ABANDONED means "Not saved". The outcome is
 *    acknowledged, then the form unlocks for a corrected entry with a new key.
 * 4. A 503 `record-busy` (plan S2.13: a lock wait timed out, this attempt was
 *    rolled back, an earlier one may have committed) is settled the same way:
 *    locked, then the key is abandoned under the server's lock. COMPLETED is
 *    "Saved"; ABANDONED is "Not saved" with the typed values kept; a failed
 *    abandon stays "Save status unknown", locked, and is retried.
 * 5. Anything else (no answer, timeout, other 5xx, 401/403/404) is "Save status
 *    unknown": locked, retried with back-off, one timer per key, cleared
 *    when the form goes away. A remounted form attaches to the running attempt.
 * 6. The check before a save that follows an earlier save that was not made
 *    (Amendment 8, D166), only where the surface switches it on (`checkpoint`).
 *    A form that knows of such a save (an *anchor*) is *armed*; its next press
 *    of Save first asks the server what this user has saved here, of this kind,
 *    since the oldest anchor was started ("checking-since"). Nothing saved
 *    since: the save is issued at once. Otherwise the saves are shown
 *    ("confirming") and the person chooses: back to the form (nothing sent,
 *    the anchor kept), save it (a new key, the held body sent), or discard it.
 *    The held body stays in this flow's memory only, never in `entryMemory`,
 *    and is dropped on every exit. See `#arm` for where anchors come from.
 */

/** Answers that prove the request was refused as it stands (validation, domain conflict). */
const DEFINITE = new Set([400, 409, 422])

export function isDefiniteRejection(error: unknown): boolean {
  return isApiError(error) && DEFINITE.has(error.status)
}

/** The problem type of a sample or result save that timed out waiting for a database lock (plan S2.13). */
export const RECORD_BUSY_TYPE = '/problems/record-busy'

/**
 * A 503 `record-busy` (plan S2.13): this attempt was rolled back after a
 * database lock wait timed out, but an earlier attempt with the same key may
 * have committed. Settled like a definite rejection, by abandoning the key
 * under the server's lock (COMPLETED → "Saved", ABANDONED → "Not saved"); a
 * failed abandon stays "Save status unknown". Other 503s are retried.
 */
export function isRecordBusy(error: unknown): boolean {
  if (!isApiError(error) || error.status !== 503) return false
  const type = (error.problem as { type?: unknown } | null)?.type
  return typeof type === 'string' && type.endsWith(RECORD_BUSY_TYPE)
}

/** Seconds before retry n (1-based); the last value repeats. */
export const RETRY_DELAYS_SECONDS = [2, 4, 8, 15, 30, 60] as const

/** The wait before retry `attempt` (1-based), honouring a server's Retry-After within limits. */
export function retryDelayMs(attempt: number, error: unknown): number {
  const index = Math.min(Math.max(attempt, 1), RETRY_DELAYS_SECONDS.length) - 1
  const base = RETRY_DELAYS_SECONDS[index]! * 1000
  const asked = isApiError(error) && error.retryAfterSeconds !== null ? error.retryAfterSeconds : 0
  return Math.min(Math.max(base, asked * 1000), 300_000)
}

/** How often a waiting form asks whether the earlier save has ended (M1.5d). */
export const WAIT_POLL_MS = 2_000

/**
 * The longest a form waits for an earlier save whose window is still trying it
 * (M1.5d, Amendment 4), on this tab's timer from when the wait began: the key
 * request's limit, the save's limit and 5 s. A first attempt of a window that
 * kept running is over by then; afterwards the save is abandoned unconditionally.
 */
export const WAIT_CAP_MS = ISSUE_TIMEOUT_MS + SAVE_TIMEOUT_MS + 5_000

/**
 * The server's answer to a create of a cancelled save (`IdempotentCreatesService`,
 * 409 "Save cancelled"). The one client copy of its text: a test keeps it equal to
 * what the fake backend answers, so a change of the server's words (M1.6) cannot
 * leave it behind.
 * Server copy: CANCELLED_DETAIL in IdempotentCreatesService.java (pinned by OperationsIT, OperationLeaseIT); this one by saveFlow.waiting.test.ts.
 */
export const SAVE_CANCELLED_PROBLEM = {
  status: 409,
  title: 'Save cancelled',
  detail:
    'This save was cancelled from another window, so nothing was saved. Check it was not entered again there, then save it.',
} as const

/**
 * "Not saved" for a save of this tab that another window cancelled while this
 * form was away, in the server's own words, so it reads as it does when the
 * cancelled save is retried.
 */
export function cancelledElsewhere(): ApiError {
  return new ApiError(409, { ...SAVE_CANCELLED_PROBLEM }, null)
}

/** The server's 409 "Save cancelled": another window cancelled this save (Amendment 8, anchor (a)). */
export function isSaveCancelled(error: unknown): boolean {
  if (!isApiError(error) || error.status !== SAVE_CANCELLED_PROBLEM.status) return false
  const title = (error.problem as { title?: unknown } | null)?.title
  return title === SAVE_CANCELLED_PROBLEM.title
}

/**
 * How a wait for an earlier save ended without it (UI review of 8 Dec, blocking
 * 1): "cancel", this form's user pressed "Cancel the earlier save"; "cap", the
 * 45 s limit (WAIT_CAP_MS) ran out. Both windows' texts then point at each other.
 */
export type WaitEnd = 'cancel' | 'cap'

/**
 * An outcome settled by the recovery gate, shown above the form. `endedBy`: an
 * abandoned save this form stopped waiting for, by the button or the cap;
 * absent for every other abandoned save (its window stopped trying it, another
 * window cancelled it, or this tab abandoned it itself). `held`: this tab held
 * the save's values and has put them back in the form (it abandoned the save
 * itself); absent when the values are not here and may still be shown in
 * another window (Amendment 7).
 */
export type EarlierOutcome<T> =
  | { key: string; status: 'saved'; data: T | null }
  | { key: string; status: 'abandoned'; issuedAt: string; endedBy?: WaitEnd; held?: true }

/**
 * "checking-since" and "confirming" (Amendment 8): the check before a save that
 * follows an earlier save that was not made reads the later saves, then shows
 * them with the choices. Both are locked.
 */
export type SavePhase =
  | 'checking'
  | 'idle'
  | 'saving'
  | 'unknown'
  | 'waiting'
  | 'saved'
  | 'not-saved'
  | 'checking-since'
  | 'confirming'

/**
 * Why the check could not list the later saves (Amendment 8): "retry", the
 * request failed (no answer, a time-out, a 5xx), so "Try again" is offered;
 * "unavailable", the anchor is not available (404), so it is not retried.
 */
export type CheckpointFailure = 'retry' | 'unavailable'

/** One save made since the anchor: when, and its record (null: no read permission, or unreadable). */
export interface CheckpointSave<T> {
  savedAt: string
  record: T | null
}

/** What the check shows ("checking-since": `since` only; "confirming": the answer). */
export interface Checkpoint<T> {
  /** When the oldest anchor was started, shown as "started at 10:38". */
  since: string
  /** At most five, oldest first. */
  saves: readonly CheckpointSave<T>[]
  /** More saves were made since then than those shown. */
  more: boolean
  /** The list could not be read; null when it was. */
  failure: CheckpointFailure | null
}

/**
 * The check's context, given with the "Not saved" of the save that followed it
 * (Amendment 8, "The result refusal after a check"): what it listed, whether
 * the list held the same entry (the surface's `sameEntry`), and whether the
 * person chose to save after a failed check. The texts made from it are the
 * surfaces' (M1.6d).
 */
export interface AfterCheckpoint<T> {
  saves: readonly CheckpointSave<T>[]
  /**
   * The first listed save whose record is the same entry as the one saved; null if none. For a
   * save resumed by a form that did not run its check, `record` is null: only its time is known.
   */
  same: CheckpointSave<T> | null
  failure: CheckpointFailure | null
}

/** The facts a refusal's words need, taken out of a check's context, and nothing else of it. */
export function checkpointFacts(afterCheckpoint: AfterCheckpoint<unknown>): CheckpointFacts {
  return { checked: true, sameSavedAt: afterCheckpoint.same?.savedAt ?? null }
}

/**
 * The context given with the refusal of a save that a returning form resumed
 * (M1-U2d review round 1, finding 1): rebuilt from the two facts its pending
 * save carries. No listed save and no record; `same` holds only the time.
 */
function contextOfFacts<T>(facts: CheckpointFacts): AfterCheckpoint<T> {
  return {
    saves: [],
    same: facts.sameSavedAt === null ? null : { savedAt: facts.sameSavedAt, record: null },
    failure: null,
  }
}

export interface SaveView<T> {
  phase: SavePhase
  /** Locked: the form cannot be edited or saved. */
  locked: boolean
  /** What the current save is about, e.g. "Glucose for NPHRL-261118-0001". */
  subject: string | null
  /** Retries sent so far with the current key. */
  attempts: number
  /** When the next automatic retry runs (epoch ms); null while one is running. */
  nextRetryAt: number | null
  /** The saved record ("saved"); null when it is no longer visible. */
  data: T | null
  savedAt: number | null
  /** Why it was not saved ("not-saved"): the ApiError or NetworkError. */
  error: unknown
  /** Outcomes of earlier saves settled by the recovery gate. */
  earlier: readonly EarlierOutcome<T>[]
  /**
   * The last press of Save was refused a key because another session held a
   * save. True from the refusal until the next press: `earlier` then describes
   * that other session's save, not the record on this form.
   */
  refused: boolean
  /**
   * "waiting" (M1.5d): the earlier save this form waits for, which its window
   * is still trying; null otherwise. `issuedAt` is shown as its start time.
   */
  waitingFor: { key: string; issuedAt: string } | null
  /**
   * "checking" right after a wait stopped (UI review of 8 Dec, note 3): the
   * save waited for and how the wait ended, while its final abandon runs; null
   * otherwise. The form says "Cancelling the earlier save…" or "Checking
   * whether the earlier save went through…" until that save's outcome is shown.
   */
  stopping: { key: string; endedBy: WaitEnd } | null
  /**
   * "checking-since" and "confirming" (Amendment 8): the check before this
   * save; null (or absent) otherwise.
   */
  checkpoint?: Checkpoint<T> | null
}

/**
 * The calls of the check (Amendment 8). Optional on `SaveFlowApi`, so a surface
 * that does not switch the check on need not provide them. A surface that
 * switches it on must provide all three (`CheckedSaveFlowApi`): the options'
 * type requires them, and the constructor refuses a flow without them.
 */
export interface CheckpointApi<T> {
  /** The later saves of an anchor (M1.6a). */
  laterSaves?: (key: string) => Promise<LaterSaves>
  /** The user's recently cancelled saves of this form's kind in its department (M1.6a). */
  recentlyAbandoned?: () => Promise<Operation[]>
  /** The record behind a later save; null if it is not of this kind. */
  fetchRecord?: (resource: OperationResource) => Promise<T | null>
}

export interface SaveFlowApi<B, T> extends CheckpointApi<T> {
  issue: () => Promise<Operation>
  create: (body: B, key: string) => Promise<T>
  list: () => Promise<Operation[]>
  get: (key: string) => Promise<Operation>
  /**
   * ISSUED becomes ABANDONED; with `ifInactive` (M1.5b) only if its window has
   * stopped trying it, otherwise it is answered as it is (ISSUED, active).
   */
  abandon: (key: string, options?: { ifInactive?: boolean }) => Promise<Operation>
  ack: (key: string) => Promise<Operation>
  /** This window is still trying the save: the server renews its lease (M1.5c). */
  heartbeat: (key: string) => Promise<void>
  /** The record a COMPLETED operation created (via its resource link); null if none. */
  fetchResource: (operation: Operation) => Promise<T | null>
}

/** The API of a flow with the check switched on: the check's three calls are required. */
export type CheckedSaveFlowApi<B, T> = SaveFlowApi<B, T> & Required<CheckpointApi<T>>

/**
 * The developer's error when the check is switched on without its calls
 * (Amendment 8, M1-U2c review round 1). Fixed text: it names no record, key or value.
 */
export const CHECKPOINT_CALLS_MISSING =
  'SaveFlow: the check before a save (Amendment 8) is switched on, but laterSaves, recentlyAbandoned or fetchRecord is missing.'

/**
 * Whether the check is on (Amendment 8), and the API that goes with it: off
 * (the default), any `SaveFlowApi`; on, a `CheckedSaveFlowApi`. A surface that
 * switches the check on cannot leave a call out and so skip it.
 */
export type SaveFlowCheckpointOptions<B, T> =
  | {
      /** Off by default; each surface switches it on (M1.6d, M1.6e). */
      checkpoint?: false
      api: SaveFlowApi<B, T>
    }
  | {
      /** The check before a save that follows an earlier save that was not made. */
      checkpoint: true
      api: CheckedSaveFlowApi<B, T>
    }

export type SaveFlowOptions<B, S, T> = SaveFlowBaseOptions<B, S, T> &
  SaveFlowCheckpointOptions<B, T>

export interface SaveFlowBaseOptions<B, S, T> {
  /** The signed-in role login. */
  owner: string
  kind: SaveKind
  department: string
  onChange: (view: SaveView<T>) => void
  /**
   * Put a held save's values back in the form (M1-U2b review round 1).
   * `settled` false: the save is still unresolved and is retried now, locked;
   * its outcome follows through `onSaved` or `onNotSaved`. `settled` true: the
   * save has ended unsaved and the values are only given back to be entered
   * again. Either this tab abandoned it itself (shown as "did not go through"
   * in `earlier`; no outcome callback follows), or another window cancelled it
   * (`onNotSaved` follows). Nothing about a settled restore is pending.
   */
  onRestore?: (snapshot: S, settled: boolean) => void
  /**
   * A save ended as "Saved" (live, or found by the recovery gate when `earlier`).
   * `refused`: it was found while settling another session's save after this
   * form's own press was refused, so it says nothing about this form's record.
   */
  onSaved?: (data: T | null, earlier: boolean, refused?: boolean) => void
  /**
   * A save ended as "Not saved"; `subject` names it ("Glucose for NPHRL-…").
   * `afterCheckpoint`: given only when the save followed a check (Amendment 8)
   * and was refused, with what that check knew.
   */
  onNotSaved?: (
    error: unknown,
    subject: string | null,
    afterCheckpoint?: AfterCheckpoint<T>,
  ) => void
  /**
   * Whether a listed record is the same entry as the one being saved (a fact
   * the client can state from its own values, e.g. the same sample and test).
   * Used only for `AfterCheckpoint.same`; absent: never the same.
   */
  sameEntry?: (body: B, record: T) => boolean
  /**
   * "Already entered, discard this one" (Amendment 8): nothing was sent; the
   * surface empties the form as after a save and shows its notice.
   */
  onDiscarded?: () => void
  /**
   * Resolves once the page has rendered everything reported so far. Every
   * acknowledgement waits for it, so no outcome is acknowledged before it is
   * on screen (Codex S1.13 round 3). Absent: acknowledge at once (tests).
   */
  afterShown?: () => Promise<void>
  hasSession?: () => boolean
  now?: () => number
}

const INITIAL = {
  phase: 'checking' as SavePhase,
  locked: true,
  subject: null,
  attempts: 0,
  nextRetryAt: null,
  data: null,
  savedAt: null,
  error: null,
  refused: false,
  waitingFor: null,
  stopping: null,
  checkpoint: null,
}

/** An earlier save of this user, here and of this kind, that was not made (Amendment 8). */
interface Anchor {
  key: string
  issuedAt: string
}

/**
 * The entry held while the check runs or its choices are shown (Amendment 8).
 * Memory only: it has no key yet, so it is never in `entryMemory`, has no
 * heartbeat and no lease. It lives in one slot (`#held`) and nowhere else: the
 * asynchronous reads of the check are given only its `id` and its anchor, and
 * take it from the slot after each await (M1-U2c review round 1, finding 2),
 * so clearing the slot on an exit releases the body and the form values even
 * while a read is still pending.
 */
interface HeldEntry<B, S, T> {
  /** Which check this is: a read of an earlier check, or of a cleared slot, finds another id or none. */
  id: number
  body: B
  snapshot: S
  subject: string
  /** The anchor asked about: the oldest not used up when the press came. */
  anchor: Anchor
  /** Every anchor armed when the press came; a choice, or the save's completion, uses them up. */
  anchors: readonly string[]
  saves: readonly CheckpointSave<T>[]
  more: boolean
  failure: CheckpointFailure | null
}

/**
 * A press of Save whose key is being asked for (M1-U2c review round 2): the
 * body and the form values until the key is issued, in one slot (`#issuing`)
 * and nowhere else. The asynchronous issuance is given only `id` and takes the
 * rest from the slot after its await, so an exit (which clears the slot)
 * releases them while the key request is still pending. Once the key is issued
 * they move into the ordinary pending save of `entryMemory` (Amendment 4).
 */
interface Issuing<B, S, T> {
  id: number
  body: B
  snapshot: S
  subject: string
  /** Set when the press followed a check (Amendment 8). */
  checked: CheckedSave<T> | undefined
}

/** A save issued after a check: the anchors its completion uses up, and the check's context. */
interface CheckedSave<T> {
  anchors: readonly string[]
  context: AfterCheckpoint<T>
}

/** A wait for an earlier save that its window is still trying (M1.5d). */
interface Wait {
  key: string
  /** Settled, stopped or given up: every later answer of a check is ignored. */
  done: boolean
  /** The next check. */
  poll: ReturnType<typeof setTimeout> | undefined
  /** The wait ends with this outcome (null: the form went away or changed user). */
  end: (outcome: Operation | null) => void
  /** The cap or the cancel button: abandon unconditionally, now. */
  stop: (endedBy: WaitEnd) => void
}

export class SaveFlow<B, S, T> {
  readonly #options: SaveFlowOptions<B, S, T>
  #view: SaveView<T> = { ...INITIAL, earlier: [] }
  #disposed = false
  /** The entry this form drives (its retry timer is cleared on dispose). */
  #active: PendingSave | null = null
  /** The pending retry of the recovery check, a reconciliation or an acknowledgement. */
  #timer: ReturnType<typeof setTimeout> | undefined
  #retry: (() => void) | null = null
  #failures = 0
  /** A press of Save refused a key: reported as "Not saved" when the form next unlocks. */
  #refused: { subject: string; error: unknown } | null = null
  /**
   * A save of this tab found cancelled elsewhere: its values were put back and
   * "Not saved" reported; the form unlocks on that outcome.
   */
  #heldNotSaved: { subject: string; error: unknown } | null = null
  /** The wait in progress (M1.5d), if any. */
  #wait: Wait | null = null
  /**
   * Keys whose wait reached WAIT_CAP_MS, or whose cancellation the user asked
   * for, for the life of the form: settled with the unconditional abandon at
   * once, never waited for again.
   */
  readonly #unconditional = new Set<string>()
  /** Why each of those keys is abandoned unconditionally: the button or the cap (first wins). */
  readonly #endedBy = new Map<string, WaitEnd>()
  /** One cap timer per key, started when its first wait begins (never restarted). */
  readonly #caps = new Map<string, ReturnType<typeof setTimeout>>()

  /*
   * The check (Amendment 8). All of it in this flow's memory only, dropped when
   * the form goes away or the alive check fails; the server's recently
   * cancelled list (anchor (e)) finds the anchors again on the next visit.
   */
  /** The anchors not yet used up: key → when the save was started. */
  readonly #anchors = new Map<string, string>()
  /** Anchors this form has used up: never armed again, not even from the server's list. */
  readonly #usedUp = new Set<string>()
  /**
   * Saves this form knows ended unsaved for a reason of their own (a genuine
   * 400 or 422, settled by its own abandon): never armed, not even from the
   * server's list, which cannot say why a save was cancelled.
   */
  readonly #notAnchors = new Set<string>()
  /** The entry whose check runs or whose choices are shown: its only reference. */
  #held: HeldEntry<B, S, T> | null = null
  /** The id of the latest check. */
  #checkId = 0
  /** The press whose key is being asked for: its only reference until the key is issued. */
  #issuing: Issuing<B, S, T> | null = null
  /** The id of the latest key request. */
  #issueId = 0
  /** The check's calls, when the check is on; null when it is off. */
  readonly #checkApi: Required<CheckpointApi<T>> | null
  /** Saves issued after a check, by key. */
  readonly #checked = new Map<string, CheckedSave<T>>()

  /** The session this flow belongs to; every continuation checks it is still current. */
  readonly #token: IdentityToken

  /** Stops listening for session ends and sign-ins (the check's memory, Amendment 8). */
  readonly #unsubscribe: (() => void)[] = []

  constructor(options: SaveFlowOptions<B, S, T>) {
    // Amendment 8: a surface that switched the check on never runs without it. The options' type
    // requires the three calls; a caller that gets past the types is refused here, before any
    // request (M1-U2c review round 1, finding 1).
    if (options.checkpoint === true) {
      const { laterSaves, recentlyAbandoned, fetchRecord } = options.api as SaveFlowApi<B, T>
      if (
        typeof laterSaves !== 'function' ||
        typeof recentlyAbandoned !== 'function' ||
        typeof fetchRecord !== 'function'
      ) {
        throw new Error(CHECKPOINT_CALLS_MISSING)
      }
      this.#checkApi = { laterSaves, recentlyAbandoned, fetchRecord }
    } else {
      this.#checkApi = null
    }
    this.#options = options
    this.#token = identityToken()
    if (options.checkpoint === true) {
      // The held entry goes the moment the session ends or another user signs in, not only at
      // this flow's next alive check (Amendment 8: dropped on every exit).
      const check = () => void this.#alive()
      this.#unsubscribe.push(sessionStore.onEnd(check), onSignedIn(check))
    }
  }

  /**
   * True while this flow may still act: its form is shown, and the same user
   * is signed in in the same session as when it started. Checked after every
   * await, before any callback, memory change, acknowledgement or new request,
   * so a late answer never acts for a page that is gone or for another user,
   * and an outcome nobody saw stays unacknowledged for the next visit.
   */
  #alive(): boolean {
    const alive =
      !this.#disposed &&
      this.#token.username === this.#options.owner &&
      isCurrentIdentity(this.#token)
    // A flow that is no longer alive never is again: the check's memory goes at once (Amendment 8).
    if (!alive) this.#dropCheckpoint()
    return alive
  }

  /**
   * Drop everything of the check (Amendment 8): the held entry, the anchors and
   * the record of used-up ones. The form went away, or the session ended or
   * changed; the server's recently cancelled list (anchor (e)) arms the next
   * visit again, which may then ask once more.
   */
  #dropCheckpoint() {
    // The choices are on screen: the listed records are shown there (M1.6d).
    const shown = this.#view.phase === 'confirming' && (this.#view.checkpoint ?? null) !== null
    this.#held = null
    // A press whose key is still being asked for: its body and form values go too (M1-U2c
    // review round 2). Its key, if one is issued later, is never used (see #issueFor).
    this.#issuing = null
    // The listed records leave the view too (privacy review note N1). Not through `#set`, which
    // would describe a live form.
    if ((this.#view.checkpoint ?? null) !== null) this.#view = { ...this.#view, checkpoint: null }
    if (shown) {
      // M1.6d: a surface still on screen when the session ended or another user signed in is told
      // once, so it stops showing the records. The form stays as a dead session leaves it today
      // (a save in flight whose alive check fails: the last view, locked, nothing more emitted),
      // with the entry's subject taken out too. A disposed surface is gone and is not told.
      this.#view = { ...this.#view, locked: true, subject: null }
      if (!this.#disposed) this.#options.onChange(this.#view)
    }
    this.#anchors.clear()
    this.#usedUp.clear()
    this.#notAnchors.clear()
    this.#checked.clear()
  }

  /** Whether this form checks before a save (Amendment 8); its calls were required when it was made. */
  #checks(): boolean {
    return this.#checkApi !== null
  }

  /**
   * Arm this form with an anchor (Amendment 8): an earlier save of this user,
   * here and of this kind, that was not made. From this form's own knowledge:
   * (a) its own save refused with "Save cancelled", the abandon finding it
   * ABANDONED; (b) a held save found cancelled from another window, its values
   * restored; (c) a held save this tab abandoned after a "Save cancelled"
   * refusal (`cancelledElsewhere`); (d) a save it does not hold, settled as
   * "did not go through" or "was cancelled" (M1.6c). From the server when the
   * recovery gate runs: (e) the recently cancelled saves of this kind. A newer anchor never
   * replaces an older one. Never armed again: an anchor used up, or a save this
   * form knows ended for a reason of its own.
   */
  #arm(key: string, issuedAt: string) {
    if (this.#usedUp.has(key) || this.#notAnchors.has(key)) return
    this.#anchors.set(key, issuedAt)
  }

  /**
   * A save this form knows ended unsaved for a reason of its own (its own
   * abandon after a genuine refusal): not an anchor, even if the server's list
   * armed it before this form settled it.
   */
  #disarm(key: string) {
    this.#anchors.delete(key)
    this.#notAnchors.add(key)
  }

  /** Use anchors up (an explicit choice, or a save after the check that completed). */
  #useUp(keys: readonly string[]) {
    for (const key of keys) {
      this.#anchors.delete(key)
      this.#usedUp.add(key)
    }
  }

  /** The anchors not used up, oldest first (by start time, then key). */
  #sortedAnchors(): Anchor[] {
    return [...this.#anchors.entries()]
      .map(([key, issuedAt]) => ({ key, issuedAt }))
      .sort((a, b) => Date.parse(a.issuedAt) - Date.parse(b.issuedAt) || a.key.localeCompare(b.key))
  }

  /** A save of this form completed: if it followed a check, that check's anchors are used up. */
  #completed(key: string) {
    const checked = this.#checked.get(key)
    if (!checked) return
    this.#checked.delete(key)
    this.#useUp(checked.anchors)
  }

  /** True while a check holds an entry (Amendment 8; for tests and the privacy review). */
  get holdsEntry(): boolean {
    return this.#held !== null
  }

  get view(): SaveView<T> {
    return this.#view
  }

  #now(): number {
    return (this.#options.now ?? Date.now)()
  }

  #set(next: Partial<SaveView<T>>) {
    this.#view = { ...this.#view, ...next }
    // Only a waiting form names the save it waits for.
    if (this.#view.phase !== 'waiting' && this.#view.waitingFor !== null) {
      this.#view = { ...this.#view, waitingFor: null }
    }
    // Only a checking form names the wait it has just stopped.
    if (this.#view.phase !== 'checking' && this.#view.stopping !== null) {
      this.#view = { ...this.#view, stopping: null }
    }
    // Only a form in the check (Amendment 8) shows it.
    if (
      this.#view.phase !== 'checking-since' &&
      this.#view.phase !== 'confirming' &&
      (this.#view.checkpoint ?? null) !== null
    ) {
      this.#view = { ...this.#view, checkpoint: null }
    }
    if (!this.#disposed) this.#options.onChange(this.#view)
  }

  #addEarlier(outcome: EarlierOutcome<T>) {
    if (this.#view.earlier.some((existing) => existing.key === outcome.key)) return
    this.#set({ earlier: [...this.#view.earlier, outcome] })
  }

  #clearTimer() {
    if (this.#timer !== undefined) clearTimeout(this.#timer)
    this.#timer = undefined
    this.#retry = null
  }

  /** Keep the form locked as "Save status unknown" and try `action` again later. */
  #unknownLater(error: unknown, action: () => void) {
    if (!this.#alive()) return
    this.#clearTimer()
    this.#failures += 1
    const delay = retryDelayMs(this.#failures, error)
    this.#retry = action
    this.#timer = setTimeout(() => {
      this.#timer = undefined
      this.#retry = null
      action()
    }, delay)
    this.#set({ phase: 'unknown', locked: true, nextRetryAt: this.#now() + delay })
  }

  /** Run the recovery gate. The form stays locked until it finishes. */
  start(): void {
    void this.#recover()
  }

  dispose(): void {
    this.#disposed = true
    this.#refused = null
    this.#heldNotSaved = null
    this.#dropCheckpoint()
    for (const unsubscribe of this.#unsubscribe.splice(0)) unsubscribe()
    this.#clearTimer()
    // No more checks, no cap: an earlier save still being waited for is settled on the next visit.
    this.#wait?.end(null)
    for (const cap of this.#caps.values()) clearTimeout(cap)
    if (this.#active && this.#active.timer !== undefined) {
      clearTimeout(this.#active.timer)
      this.#active.timer = undefined
    }
    // A save left with nothing in flight is no longer being tried: its lease may lapse.
    syncHeartbeats()
  }

  /** Retry now whatever is waiting (status unknown only). */
  retryNow(): void {
    if (this.#view.phase !== 'unknown') return
    const active = this.#active
    if (active && active.timer !== undefined) {
      clearTimeout(active.timer)
      active.timer = undefined
      void this.#attempt(active, false)
      return
    }
    const retry = this.#retry
    this.#clearTimer()
    retry?.()
  }

  /**
   * "Cancel the earlier save" (D159): while waiting, abandon the earlier save
   * unconditionally at once, exactly as the cap does. The wish is kept for the
   * key, so a retry after a lost request or answer never waits again. Does
   * nothing when no wait is in progress (a second press, or after the wait).
   */
  cancelEarlier(): void {
    const wait = this.#wait
    if (!wait || wait.done || this.#view.phase !== 'waiting' || !this.#alive()) return
    wait.stop('cancel')
  }

  /** The next entry has started: clear a "Saved" or "Not saved" line. */
  dismiss(): void {
    if (this.#view.locked) return
    if (this.#view.phase === 'saved' || this.#view.phase === 'not-saved') {
      this.#set({ phase: 'idle', subject: null, data: null, error: null, savedAt: null })
    }
  }

  async #recover(): Promise<void> {
    if (!this.#alive()) return
    const { api, owner, kind, department } = this.#options
    this.#set({
      phase: 'checking',
      locked: true,
      nextRetryAt: null,
      waitingFor: null,
      stopping: null,
    })
    try {
      const listed = await api.list()
      if (!this.#alive()) return
      if (this.#checks()) {
        // Anchor (e), Amendment 8: so that a reload, before or after the cancellation was
        // acknowledged, keeps the anchor. Asked before anything here is settled, so a save this
        // gate settles is armed by what this form knows about it, not by this list.
        const recent = await this.#checkApi!.recentlyAbandoned()
        if (!this.#alive()) return
        for (const operation of recent) {
          if (
            operation.kind === kind &&
            operation.department === department &&
            operation.status === 'ABANDONED'
          ) {
            this.#arm(operation.key, operation.issuedAt)
          }
        }
      }
      const operations = listed
        .filter((operation) => operation.kind === kind)
        .sort((a, b) => a.issuedAt.localeCompare(b.issuedAt))
      // A save still held in memory but not in the list: resolved elsewhere (and perhaps
      // acknowledged there too), or no longer visible. Never dropped silently (M1.5d).
      for (const entry of pendingSaves(owner, kind, department)) {
        if (operations.some((operation) => operation.key === entry.key)) continue
        const operation = await api.get(entry.key) // 404 (no longer yours) → unknown, locked
        if (!this.#alive()) return
        operations.push(operation)
      }
      for (const operation of operations) {
        if (!this.#alive()) return
        if (operation.status === 'ISSUED') {
          const entry = getPendingSave(owner, operation.key)
          if (entry?.abandonedHere) {
            // M1.6: this tab cancelled it itself after a definite refusal, and that abandon is still
            // on its way. Re-sending the save could only earn a "cancelled" answer that misdescribes
            // what happened, so this tab's abandon is sent again (idempotent) and settled as before.
            // A failed abandon is "Save status unknown", retried by this gate.
            const abandoned = await api.abandon(entry.key)
            if (!this.#alive() || !(await this.#settleEarlier(abandoned))) return
            continue
          }
          if (entry) {
            // The payload is still here: retry it with its own key. Never waited for.
            this.#resume(entry)
            return
          }
          // No payload: cancel it under the server's lock once its window stops trying it.
          const settled = await this.#settleUnheld(operation)
          if (settled === null || !(await this.#settleEarlier(settled))) return
        } else if (!(await this.#settleEarlier(operation))) {
          return
        }
      }
      if (!this.#alive()) return
      this.#failures = 0
      if (this.#reportRefused()) return
      if (this.#reportHeldNotSaved()) return
      this.#set({ phase: 'idle', locked: false, subject: null, nextRetryAt: null })
    } catch (error) {
      this.#unknownLater(error, () => void this.#recover())
    }
  }

  /**
   * An ISSUED save without its payload in this tab (M1.5d). Abandoned at once
   * if its window has stopped trying it (the conditional abandon: the server
   * compares the lease under the operation's lock). Otherwise the form waits;
   * see `#waitFor`. After the cap or a press of "Cancel the earlier save" for
   * this key, the unconditional abandon at once. Resolves with the resolved
   * operation, or null when the flow went stale meanwhile. A failed abandon
   * throws ("Save status unknown", retried by the recovery gate).
   */
  async #settleUnheld(operation: Operation): Promise<Operation | null> {
    const { api } = this.#options
    const key = operation.key
    if (!this.#unconditional.has(key)) {
      const answer = await api.abandon(key, { ifInactive: true })
      if (!this.#alive()) return null
      if (answer.status !== 'ISSUED') return answer
      // Still being tried: wait, unless the cap was reached while this request ran.
      if (!this.#unconditional.has(key)) {
        const outcome = await this.#waitFor(answer)
        if (outcome === null || !this.#alive()) return null
        this.#set({ phase: 'checking', locked: true })
        return outcome
      }
    }
    const abandoned = await api.abandon(key)
    return this.#alive() ? abandoned : null
  }

  /**
   * Wait for an earlier save whose window is still trying it (M1.5d): the form
   * stays locked and says so ("waiting"). Every WAIT_POLL_MS its status is
   * checked: COMPLETED or ABANDONED ends the wait; ISSUED but no longer active
   * (its window stopped) gets the conditional abandon again, which a heartbeat
   * that landed meanwhile turns into "still waiting"; a check that fails is no
   * news. WAIT_CAP_MS after the key's first wait began (its own timer), or when
   * the user presses "Cancel the earlier save", the unconditional abandon is
   * sent at once and its answer ends the wait (or its failure rejects it);
   * checks still on their way are then ignored. Disposing the form stops it.
   */
  #waitFor(operation: Operation): Promise<Operation | null> {
    const { api } = this.#options
    const key = operation.key
    return new Promise<Operation | null>((resolve, reject) => {
      const finish = () => {
        wait.done = true
        if (wait.poll !== undefined) clearTimeout(wait.poll)
        wait.poll = undefined
        if (this.#wait === wait) this.#wait = null
      }
      const wait: Wait = {
        key,
        done: false,
        poll: undefined,
        end: (outcome) => {
          if (wait.done) return
          finish()
          resolve(outcome)
        },
        stop: (endedBy) => {
          if (wait.done) return
          finish()
          this.#unconditional.add(key)
          if (!this.#endedBy.has(key)) this.#endedBy.set(key, endedBy)
          // No longer waiting (M1-U2b review round 1, privacy note 6): the waiting line and its
          // button go while the abandon is on its way, which ends within OPERATION_TIMEOUT_MS.
          // The form says how the wait ended (UI review of 8 Dec, note 3).
          this.#set({
            phase: 'checking',
            locked: true,
            nextRetryAt: null,
            stopping: { key, endedBy: this.#endedBy.get(key) ?? endedBy },
          })
          api.abandon(key).then(resolve, reject)
        },
      }
      const next = () => {
        if (wait.done) return
        if (!this.#alive()) {
          wait.end(null)
          return
        }
        wait.poll = setTimeout(check, WAIT_POLL_MS)
      }
      const settledBy = (answer: Operation) => {
        if (wait.done) return
        if (!this.#alive()) wait.end(null)
        else if (answer.status !== 'ISSUED') wait.end(answer)
        else if (answer.active) next()
        else {
          // Its window stopped trying: cancel it, unless a heartbeat renewed the lease meanwhile.
          api.abandon(key, { ifInactive: true }).then((abandoned) => {
            if (wait.done) return
            if (!this.#alive()) wait.end(null)
            else if (abandoned.status !== 'ISSUED') wait.end(abandoned)
            else next()
          }, next)
        }
      }
      const check = () => {
        wait.poll = undefined
        if (wait.done) return
        // The session may have ended or changed since this check was scheduled, with the form
        // still on screen: nothing is sent for the old one (M1-U2b review round 1, finding 2).
        if (!this.#alive()) {
          wait.end(null)
          return
        }
        // A check that fails (or times out) counts as no news.
        api.get(key).then(settledBy, next)
      }
      this.#wait = wait
      if (!this.#caps.has(key)) {
        this.#caps.set(
          key,
          setTimeout(() => {
            this.#unconditional.add(key)
            if (!this.#endedBy.has(key)) this.#endedBy.set(key, 'cap')
            if (this.#wait?.key === key && this.#alive()) this.#wait.stop('cap')
          }, WAIT_CAP_MS),
        )
      }
      this.#set({
        phase: 'waiting',
        locked: true,
        nextRetryAt: null,
        waitingFor: { key, issuedAt: operation.issuedAt },
      })
      next()
    })
  }

  /**
   * Unlock with the outcome of a press of Save that was refused a key, if there
   * is one. Called only when the flow is alive and everything else is settled,
   * so the other save's outcome is on screen and acknowledged first.
   */
  #reportRefused(): boolean {
    const refused = this.#refused
    if (!refused) return false
    this.#refused = null
    // Its reason is worded by what the earlier save came to, as its summary is (Amendment 7).
    const error = withRefusedReason(refused.error, this.#view.earlier, this.#options.kind)
    this.#set({
      phase: 'not-saved',
      locked: false,
      subject: refused.subject,
      nextRetryAt: null,
      data: null,
      savedAt: null,
      error,
    })
    this.#options.onNotSaved?.(error, refused.subject)
    return true
  }

  /**
   * Show an earlier save's outcome, then acknowledge it. False (and nothing
   * shown, changed or acknowledged) when the flow went stale meanwhile: the
   * outcome stays unacknowledged for the next visit.
   */
  async #settleEarlier(operation: Operation): Promise<boolean> {
    const { api, owner } = this.#options
    if (!this.#alive()) return false
    // A save of this tab resolved elsewhere, acknowledged there or not (M1.5d).
    const held = getPendingSave(owner, operation.key)
    // A held save that ended unsaved: its values stay in memory until the outcome is on screen,
    // so a form that goes away meanwhile leaves them for the next visit (M1-U2b review round 1,
    // privacy note 5). They are restored as settled: nothing about them is pending (finding 1).
    let keptUntilShown: PendingSave | null = null
    if (operation.status === 'ABANDONED' && held?.abandonedHere) {
      // This tab abandoned it itself (its answer came after the form went away): "did not go
      // through", as before, and its values come back to the form.
      keptUntilShown = held
      if (this.#active === held) this.#active = null
      this.#options.onRestore?.(held.snapshot as S, true)
      this.#addEarlier({
        key: operation.key,
        status: 'abandoned',
        issuedAt: operation.issuedAt,
        held: true,
      })
      // Anchor (c), Amendment 8: only when its abandon followed a "Save cancelled" refusal.
      if (held.cancelledElsewhere) this.#arm(operation.key, operation.issuedAt)
      else this.#disarm(operation.key)
    } else if (operation.status === 'ABANDONED' && held) {
      // Cancelled from another window: its values come back to the form, and "Not saved".
      keptUntilShown = held
      if (this.#active === held) this.#active = null
      // Anchor (b), Amendment 8.
      this.#arm(operation.key, operation.issuedAt)
      const error = cancelledElsewhere()
      this.#heldNotSaved = { subject: held.subject, error }
      this.#options.onRestore?.(held.snapshot as S, true)
      this.#options.onNotSaved?.(error, held.subject)
    } else if (operation.status === 'COMPLETED') {
      let data: T | null = null
      if (operation.resource) {
        try {
          data = await api.fetchResource(operation)
        } catch (error) {
          // A record that is no longer visible is still "Saved earlier", without details.
          if (!(isApiError(error) && error.status === 404)) throw error
        }
        if (!this.#alive()) return false
      }
      removePendingSave(operation.key)
      this.#completed(operation.key)
      this.#addEarlier({ key: operation.key, status: 'saved', data })
      this.#options.onSaved?.(data, true, this.#refused !== null)
    } else if (operation.status === 'ABANDONED') {
      removePendingSave(operation.key)
      // Anchor (d), Amendment 8: an earlier save this form does not hold, settled here as "did not
      // go through" or "was cancelled" (the waiting window, and a form whose press was refused
      // because of it). Without it, the cancelled window could save its restored values first and
      // the entry then be typed again here. "Saved earlier" never arms.
      this.#arm(operation.key, operation.issuedAt)
      const endedBy = this.#endedBy.get(operation.key)
      this.#addEarlier({
        key: operation.key,
        status: 'abandoned',
        issuedAt: operation.issuedAt,
        ...(endedBy ? { endedBy } : {}),
      })
    }
    await this.#options.afterShown?.()
    if (!this.#alive()) return false
    if (keptUntilShown !== null && getPendingSave(owner, operation.key) === keptUntilShown) {
      removePendingSave(operation.key)
    }
    // Already acknowledged by the window that resolved it: nothing to acknowledge.
    if (operation.acknowledgedAt === null) await api.ack(operation.key)
    return this.#alive()
  }

  /**
   * Unlock on the "Not saved" of a save of this tab that was cancelled
   * elsewhere (already reported by `#settleEarlier`), if there is one.
   */
  #reportHeldNotSaved(): boolean {
    const held = this.#heldNotSaved
    if (!held) return false
    this.#heldNotSaved = null
    this.#set({
      phase: 'not-saved',
      locked: false,
      subject: held.subject,
      nextRetryAt: null,
      data: null,
      savedAt: null,
      error: held.error,
    })
    return true
  }

  #resume(entry: PendingSave) {
    this.#active = entry
    this.#options.onRestore?.(entry.snapshot as S, false)
    this.#set({
      phase: 'unknown',
      locked: true,
      subject: entry.subject,
      attempts: entry.attempts,
      nextRetryAt: null,
    })
    void this.#attempt(entry, false)
  }

  /**
   * Start a new save: issue a key, then send. Ignored while locked. The body
   * and form values are kept in memory until the outcome is known.
   */
  submit(body: B, snapshot: S, subject: string): void {
    if (this.#view.locked || !this.#alive()) return
    // Amendment 8: an armed form asks first.
    if (this.#checks() && this.#anchors.size > 0) {
      this.#startCheck(body, snapshot, subject)
      return
    }
    this.#submit(body, snapshot, subject)
  }

  /**
   * A press of Save in an armed form (Amendment 8): put the entry in the slot
   * and ask what this user has saved since the oldest anchor was started. Not
   * async: nothing waits here with the entry in hand.
   */
  #startCheck(body: B, snapshot: S, subject: string) {
    const anchors = this.#sortedAnchors()
    const anchor = anchors[0]!
    this.#checkId += 1
    this.#held = {
      id: this.#checkId,
      body,
      snapshot,
      subject,
      anchor,
      anchors: anchors.map((each) => each.key),
      saves: [],
      more: false,
      failure: null,
    }
    this.#set({
      phase: 'checking-since',
      locked: true,
      subject,
      attempts: 0,
      nextRetryAt: null,
      data: null,
      error: null,
      savedAt: null,
      earlier: [],
      refused: false,
      checkpoint: { since: anchor.issuedAt, saves: [], more: false, failure: null },
    })
    void this.#readLaterSaves(this.#checkId, anchor)
  }

  /**
   * The held entry of check `id`, if the flow may still act and the slot still
   * holds that check; null otherwise. Run after every await, before the entry
   * is touched: a failed alive check clears the slot (#dropCheckpoint), and
   * nothing of the old session is sent.
   */
  #heldFor(id: number): HeldEntry<B, S, T> | null {
    if (!this.#alive()) return null
    const held = this.#held
    return held !== null && held.id === id ? held : null
  }

  /**
   * Read the later saves of check `id`'s anchor, then their records. An empty
   * answer issues the save at once; otherwise the choices are shown. A failed
   * list shows the choices without saves: "retry" (Try again offered) or
   * "unavailable" (a 404: not retried, so it cannot loop). This function is
   * given the check's id and its anchor (a key and a start time) only, never
   * the entry: while it waits, nothing here keeps the body or the form values.
   */
  async #readLaterSaves(id: number, anchor: Anchor) {
    const checkApi = this.#checkApi!
    let answer: LaterSaves
    try {
      answer = await checkApi.laterSaves(anchor.key)
    } catch (error) {
      this.#confirm(
        id,
        [],
        false,
        isApiError(error) && error.status === 404 ? 'unavailable' : 'retry',
      )
      return
    }
    if (this.#heldFor(id) === null) return
    if (answer.saves.length === 0) {
      // Nothing saved since: no question. The anchors are used up only if this save completes.
      this.#issueHeld(id)
      return
    }
    const saves = await Promise.all(answer.saves.map((save) => this.#readRecord(save)))
    this.#confirm(id, saves, answer.more, null)
  }

  /** Nothing was saved since: the held entry of check `id` is saved at once. */
  #issueHeld(id: number) {
    const held = this.#heldFor(id)
    if (held === null) return
    this.#held = null
    this.#submit(held.body, held.snapshot, held.subject, {
      anchors: held.anchors,
      context: { saves: [], same: null, failure: null },
    })
  }

  /**
   * The record behind one later save, within OPERATION_TIMEOUT_MS. One that
   * cannot be read (no read permission, a failure, a time-out, a 404) is shown
   * without details and never fails the check.
   */
  async #readRecord(save: LaterSave): Promise<CheckpointSave<T>> {
    const fetchRecord = this.#checkApi!.fetchRecord
    const resource = save.resource
    if (!resource) return { savedAt: save.savedAt, record: null }
    const record = await new Promise<T | null>((resolve) => {
      const timer = setTimeout(() => resolve(null), OPERATION_TIMEOUT_MS)
      fetchRecord(resource).then(
        (value) => {
          clearTimeout(timer)
          resolve(value)
        },
        () => {
          clearTimeout(timer)
          resolve(null)
        },
      )
    })
    return { savedAt: save.savedAt, record }
  }

  /** Show the choices of check `id` (Amendment 8), if it is still the one held. */
  #confirm(
    id: number,
    saves: readonly CheckpointSave<T>[],
    more: boolean,
    failure: CheckpointFailure | null,
  ) {
    const held = this.#heldFor(id)
    if (held === null) return
    held.saves = saves
    held.more = more
    held.failure = failure
    this.#set({
      phase: 'confirming',
      locked: true,
      checkpoint: { since: held.anchor.issuedAt, saves, more, failure },
    })
  }

  /**
   * The choice the flow acts on, if the choices are shown and the flow may
   * still act. While the list or the records are being read ("checking-since")
   * there is no choice: "Back to the form" and the others do nothing then.
   */
  #choice(): HeldEntry<B, S, T> | null {
    const held = this.#held
    if (this.#view.phase !== 'confirming' || held === null || !this.#alive()) return null
    return held
  }

  /**
   * "Back to the form" (the default): nothing is sent, the anchor stays, and the
   * form unlocks with its values as they were; the next press asks again.
   */
  backToForm(): void {
    if (!this.#choice()) return
    this.#held = null
    this.#set({ phase: 'idle', locked: false, subject: null })
  }

  /**
   * "…, save it" (or "… it anyway" after a failed check): the anchors are used
   * up, a new key is issued and the held body sent. If it is refused, its
   * "Not saved" carries the check's context (`afterCheckpoint`).
   */
  confirmSave(): void {
    const held = this.#choice()
    if (!held) return
    this.#held = null
    this.#useUp(held.anchors)
    const sameEntry = this.#options.sameEntry
    const same =
      sameEntry === undefined
        ? null
        : (held.saves.find((save) => save.record !== null && sameEntry(held.body, save.record)) ??
          null)
    this.#submit(held.body, held.snapshot, held.subject, {
      anchors: held.anchors,
      context: { saves: held.saves, same, failure: held.failure },
    })
  }

  /**
   * "Already entered, discard this one": the held body is dropped and nothing
   * is sent; the anchors are used up, the form unlocks and `onDiscarded` lets
   * the surface empty it and show its notice.
   */
  discardSave(): void {
    const held = this.#choice()
    if (!held) return
    this.#held = null
    this.#useUp(held.anchors)
    this.#set({ phase: 'idle', locked: false, subject: null })
    this.#options.onDiscarded?.()
  }

  /** "Try again" after a failed list (the "retry" variant only): the same check, read again. */
  retryCheckpoint(): void {
    const held = this.#choice()
    if (!held || held.failure !== 'retry') return
    held.failure = null
    this.#set({
      phase: 'checking-since',
      locked: true,
      checkpoint: { since: held.anchor.issuedAt, saves: [], more: false, failure: null },
    })
    void this.#readLaterSaves(held.id, held.anchor)
  }

  /**
   * A press of Save goes out: the form locks ("saving"), the body and the form
   * values go into the `#issuing` slot, and a key is asked for. Not async:
   * nothing waits here with the entry in hand.
   */
  #submit(body: B, snapshot: S, subject: string, checked?: CheckedSave<T>) {
    this.#issueId += 1
    this.#issuing = { id: this.#issueId, body, snapshot, subject, checked }
    this.#set({
      phase: 'saving',
      locked: true,
      subject,
      attempts: 0,
      nextRetryAt: null,
      data: null,
      error: null,
      savedAt: null,
      earlier: [],
      refused: false,
    })
    void this.#issueFor(this.#issueId)
  }

  /**
   * The press of key request `id`, taken out of the slot: only if the flow may
   * still act and the slot still holds that request. Null otherwise (an exit
   * cleared it, or the flow went stale): nothing of it is used.
   */
  #takeIssuing(id: number): Issuing<B, S, T> | null {
    if (!this.#alive()) return null
    const issuing = this.#issuing
    if (issuing === null || issuing.id !== id) return null
    this.#issuing = null
    return issuing
  }

  /**
   * Ask for the key of key request `id`, then send the save. This function is
   * given the request's id only, never the entry: while the key request is
   * pending, nothing here keeps the body or the form values (M1-U2c review
   * round 2). After the await, liveness and the id are checked first; only then
   * is the entry taken from the slot.
   */
  async #issueFor(id: number) {
    const { api, owner, kind, department } = this.#options
    let operation: Operation
    try {
      operation = await api.issue()
    } catch (error) {
      const pending = this.#takeIssuing(id)
      if (pending === null) return
      if (isApiError(error) && error.status === 409) {
        // An earlier save is unresolved (e.g. another tab): settle it first. Nothing was
        // sent for this press, so recovery's messages must not be worded as being about it.
        this.#refused = { subject: pending.subject, error }
        this.#set({ subject: null, refused: true })
        void this.#recover()
        return
      }
      // No create was sent, so nothing was written. A key that was issued without
      // our seeing it is settled by the recovery gate before the next save.
      this.#set({ phase: 'not-saved', locked: false, error })
      this.#options.onNotSaved?.(error, pending.subject)
      return
    }
    // A key issued after the form went away or the user changed is dropped: the
    // payload is never kept, and the next visit by its user abandons the key.
    // So is a key that came too late (issueOperation's NetworkError, above).
    const pending = this.#takeIssuing(id)
    if (pending === null) return
    if (pending.checked) this.#checked.set(operation.key, pending.checked)
    // From here the save has a key: it is the ordinary pending save of Amendment 4, kept in
    // entryMemory and sent (and resent) with this body by #attempt.
    const entry: PendingSave = {
      key: operation.key,
      kind,
      department,
      body: pending.body,
      snapshot: pending.snapshot,
      subject: pending.subject,
      attempts: 0,
      inFlight: null,
      timer: undefined,
      heartbeat: (key) => api.heartbeat(key),
      // After a check: its two facts go with the pending save, so a form that resumes it words
      // its refusal as this one would (M1-U2d review round 1, finding 1). Never a listed record.
      ...(pending.checked ? { checkpoint: checkpointFacts(pending.checked.context) } : {}),
    }
    addPendingSave(owner, entry)
    this.#active = entry
    // The lease started at issue; renew it at once, then while the save is tried (heartbeats.ts).
    sendHeartbeat(entry)
    void this.#attempt(entry, true)
  }

  async #attempt(entry: PendingSave, first: boolean) {
    if (!this.#alive()) return
    if (entry.timer !== undefined) {
      clearTimeout(entry.timer)
      entry.timer = undefined
    }
    const hasSession = this.#options.hasSession ?? (() => sessionStore.hasSession())
    if (!first && !hasSession()) {
      // Signed out (e.g. a 401): wait; the form resumes after the user signs in again.
      this.#scheduleRetry(entry, null)
      return
    }
    if (!entry.inFlight) {
      if (!first) entry.attempts += 1
      const { api } = this.#options
      const running: Promise<AttemptResult<unknown>> = api
        .create(entry.body as B, entry.key)
        .then(
          (data) => ({ ok: true, data }),
          (error: unknown) => ({ ok: false, error }),
        )
        .finally(() => {
          if (entry.inFlight === running) entry.inFlight = null
        })
      entry.inFlight = running
    }
    syncHeartbeats()
    this.#set(
      first
        ? { phase: 'saving', locked: true }
        : { phase: 'unknown', locked: true, attempts: entry.attempts, nextRetryAt: null },
    )
    const result = (await entry.inFlight) as AttemptResult<T>
    // Another form (after a remount) or a session change may have settled it meanwhile.
    if (!this.#alive() || getPendingSave(this.#options.owner, entry.key) !== entry) return
    if (result.ok) {
      removePendingSave(entry.key)
      this.#active = null
      this.#completed(entry.key)
      this.#set({ phase: 'saved', locked: true, data: result.data ?? null, savedAt: this.#now() })
      this.#options.onSaved?.(result.data ?? null, false)
      void this.#acknowledge(entry.key)
    } else if (isDefiniteRejection(result.error) || isRecordBusy(result.error)) {
      void this.#reconcile(entry, result.error)
    } else {
      this.#scheduleRetry(entry, result.error)
    }
    // An outcome, or a definite rejection being settled: no longer tried, so no more heartbeats.
    syncHeartbeats()
  }

  #scheduleRetry(entry: PendingSave, error: unknown) {
    if (!this.#alive()) return
    const delay = retryDelayMs(entry.attempts + 1, error)
    if (entry.timer !== undefined) clearTimeout(entry.timer)
    entry.timer = setTimeout(() => {
      entry.timer = undefined
      void this.#attempt(entry, false)
    }, delay)
    // A scheduled retry is still trying: the lease is kept until it runs.
    syncHeartbeats()
    this.#set({
      phase: 'unknown',
      locked: true,
      attempts: entry.attempts,
      nextRetryAt: this.#now() + delay,
    })
  }

  /** A definite rejection: abandon the key (it may turn out an earlier attempt wrote). */
  async #reconcile(entry: PendingSave, rejection: unknown) {
    if (!this.#alive()) return
    const { api } = this.#options
    this.#set({ phase: 'checking', locked: true, nextRetryAt: null })
    // Should the answer come after the form went away, the next visit knows who abandoned it.
    entry.abandonedHere = true
    // ...and whether another window had cancelled it first (Amendment 8, anchors (a) and (c)).
    if (isSaveCancelled(rejection)) entry.cancelledElsewhere = true
    let operation: Operation
    try {
      operation = await api.abandon(entry.key)
    } catch (error) {
      this.#unknownLater(error, () => void this.#reconcile(entry, rejection))
      return
    }
    // Gone meanwhile: nothing shown, so nothing acknowledged; the next visit settles it.
    if (!this.#alive()) return
    if (operation.status === 'COMPLETED') {
      // An earlier attempt did write. Its record may no longer be visible: "Saved" without details.
      const data = operation.resource ? await api.fetchResource(operation).catch(() => null) : null
      if (!this.#alive()) return
      removePendingSave(entry.key)
      this.#active = null
      // Never an anchor: it was saved.
      this.#disarm(entry.key)
      this.#completed(entry.key)
      this.#set({ phase: 'saved', locked: true, data, savedAt: this.#now() })
      this.#options.onSaved?.(data, false)
    } else {
      removePendingSave(entry.key)
      this.#active = null
      // Anchor (a), Amendment 8: cancelled from another window while this form stayed open. A
      // save refused for a reason of its own (a genuine 400 or 422) never arms.
      if (entry.cancelledElsewhere) this.#arm(entry.key, operation.issuedAt)
      else this.#disarm(entry.key)
      const checked = this.#checked.get(entry.key)
      this.#checked.delete(entry.key)
      // A save this form resumed after the one that ran its check went away: the facts its
      // pending entry carried (M1-U2d review round 1, finding 1).
      const context =
        checked?.context ?? (entry.checkpoint ? contextOfFacts<T>(entry.checkpoint) : undefined)
      this.#set({ phase: 'not-saved', locked: true, error: rejection })
      if (context) this.#options.onNotSaved?.(rejection, entry.subject, context)
      else this.#options.onNotSaved?.(rejection, entry.subject)
    }
    void this.#acknowledge(operation.key)
  }

  /** Acknowledge a shown outcome, then unlock. A failed acknowledgement is retried. */
  async #acknowledge(key: string, waitUntilShown = true) {
    if (!this.#alive()) return
    if (waitUntilShown) {
      await this.#options.afterShown?.()
      if (!this.#alive()) return
    }
    try {
      await this.#options.api.ack(key)
    } catch (error) {
      if (!this.#alive()) return
      this.#clearTimer()
      this.#failures += 1
      const delay = retryDelayMs(this.#failures, error)
      this.#retry = () => void this.#acknowledge(key, false)
      this.#timer = setTimeout(() => {
        this.#timer = undefined
        void this.#acknowledge(key, false)
      }, delay)
      return
    }
    if (!this.#alive()) return
    this.#failures = 0
    if (this.#reportRefused()) return
    this.#set({ locked: false })
  }
}
