import { identityToken, onSignedIn } from '@/api/identity'
import { sessionStore } from '@/api/session'

import { stopHeartbeats } from './heartbeats'

/*
 * The only place the entry pages keep a user's work between page visits
 * (plan S1.13b). Memory only: nothing here is ever written to browser
 * storage or history. Everything belongs to one owner (role login):
 *
 * - pending saves: the payload of each save whose outcome is not yet known,
 *   by operation key, so a remounted form attaches to the same attempt and a
 *   retry resends exactly the same body with the same key;
 * - the accession handoff from sample registration to result entry;
 * - values remembered per test for the session (method, kit lot).
 *
 * When someone else signs in, all of it is dropped at once. A deliberate
 * sign-out drops everything. When the session expires or the server answers
 * 401, pending saves and remembered values stay (the same user can sign in
 * again and the save is retried with its key); the handoff is dropped on any
 * session change. Recovery never depends on this memory: after a reload the
 * server's list of unresolved operations is the source of truth.
 */

/** The operation kinds of the API (S1.13b), QC runs and corrective actions included (S2.9b). */
export type SaveKind = 'sample' | 'result' | 'qc_run' | 'qc_corrective_action'

export interface AttemptResult<T> {
  ok: boolean
  data?: T
  error?: unknown
}

/** One save whose outcome is not yet known. */
export interface PendingSave {
  key: string
  kind: SaveKind
  department: string
  /** The exact request body; every retry resends it. */
  body: unknown
  /** The form values, to show them again (locked) after a remount. */
  snapshot: unknown
  /** What the save is about, e.g. "Glucose for NPHRL-261118-0001". */
  subject: string
  /** Retries sent so far with this key. */
  attempts: number
  /** The attempt currently running, shared by every form that attaches to it. */
  inFlight: Promise<AttemptResult<unknown>> | null
  /** The pending automatic retry of this key (one per key). */
  timer: ReturnType<typeof setTimeout> | undefined
  /** Tells the server this save is still being tried (M1.5c); see `heartbeats.ts`. */
  heartbeat: (key: string) => Promise<void>
  /**
   * This tab asked the server to abandon the key itself (a definite rejection
   * or a record-busy answer being settled). If it is found ABANDONED later,
   * this tab cancelled it, not another window (M1.5d); found still ISSUED, it
   * gets this tab's abandon again, never the save (M1.6). Memory only.
   */
  abandonedHere?: boolean
  /**
   * The definite refusal this tab settled with its own abandon was the 409
   * "Save cancelled": another window had cancelled the save (Amendment 8,
   * anchor (a)). Found ABANDONED later by a returning form, the save then arms
   * that form's check (anchor (c)); a save abandoned after a genuine 400 or 422
   * does not. Memory only.
   */
  cancelledElsewhere?: boolean
  /**
   * The save followed a check (Amendment 8): the two facts its refusal's words
   * need, so a form that resumes it after the first went away words a "Result
   * already recorded" as the first would have (M1-U2d review round 1, finding
   * 1). A boolean and a time; never a listed record or any field of one. They
   * live here, on the pending save, and go with it. Memory only.
   */
  checkpoint?: CheckpointFacts
}

/**
 * What the words of a refusal need of a check (Amendment 8): that one ran, and
 * when the listed save of the same entry was made, if one was listed. Nothing
 * else of the listed records.
 */
export interface CheckpointFacts {
  checked: true
  /** When the listed save of the same entry was made; null if none was listed. */
  sameSavedAt: string | null
}

interface Handoff {
  department: string
  accessionNo: string
}

let owner: string | null = null
const pending = new Map<string, PendingSave>()
let handoff: Handoff | null = null
const remembered = new Map<string, Record<string, string>>()

function clearTimers() {
  for (const entry of pending.values()) {
    if (entry.timer !== undefined) clearTimeout(entry.timer)
  }
}

/** Drop everything (deliberate sign-out; tests). No heartbeat is sent after it. */
export function clearEntryMemory(): void {
  clearTimers()
  stopHeartbeats()
  pending.clear()
  remembered.clear()
  handoff = null
  owner = null
}

/** The signed-in user is known: anything that belongs to another user is dropped. */
export function bindOwner(username: string): void {
  if (owner === username) return
  clearEntryMemory()
  owner = username
}

owner = identityToken().username

// Another user: everything is dropped (bindOwner). The same user's `/me` being
// fetched again changes nothing, so a handoff survives a background refresh.
onSignedIn((username) => {
  bindOwner(username)
})

sessionStore.onEnd((reason) => {
  handoff = null
  if (reason === 'signed-out') clearEntryMemory()
})

/**
 * Whether `username` may write here now: only the signed-in user. A write
 * for anyone else (a late answer from an earlier session or user) is
 * dropped and never rebinds the store or clears the current user's work.
 */
function mayWrite(username: string): boolean {
  if (identityToken().username !== username) return false
  if (owner !== username) bindOwner(username)
  return true
}

// ---- pending saves ----

export function addPendingSave(username: string, entry: PendingSave): void {
  if (!mayWrite(username)) return
  pending.set(entry.key, entry)
}

export function getPendingSave(username: string, key: string): PendingSave | undefined {
  return owner === username ? pending.get(key) : undefined
}

export function removePendingSave(key: string): void {
  const entry = pending.get(key)
  if (entry?.timer !== undefined) clearTimeout(entry.timer)
  pending.delete(key)
}

/** The user's pending saves of one kind in one department, oldest first. */
export function pendingSaves(username: string, kind: SaveKind, department: string): PendingSave[] {
  if (owner !== username) return []
  return [...pending.values()].filter(
    (entry) => entry.kind === kind && entry.department === department,
  )
}

/** Every pending save of `username`, in the order they were added (none for anyone else). */
export function heldSaves(username: string): PendingSave[] {
  return owner === username ? [...pending.values()] : []
}

/** Everything held in memory, for tests that prove another user's work is gone. */
export function entryMemorySize(): {
  owner: string | null
  pending: number
  handoff: boolean
  remembered: number
} {
  return { owner, pending: pending.size, handoff: handoff !== null, remembered: remembered.size }
}

// ---- accession handoff ----

/** After a sample is registered: "Enter a result" opens with this accession number. */
export function setHandoff(username: string, department: string, accessionNo: string): void {
  if (!mayWrite(username)) return
  handoff = { department, accessionNo }
}

/** The handed-over accession number for this user and department, if any (not cleared). */
export function peekHandoff(username: string, department: string): string | null {
  return owner === username && handoff?.department === department ? handoff.accessionNo : null
}

/** Clear the handoff once the result form has used it. */
export function clearHandoff(): void {
  handoff = null
}

// ---- values remembered per test ----

/**
 * Fields whose last value is offered again for the next sample of the same
 * test in this session (speed of entry; plan S1.13b UI fixes).
 */
export const REMEMBERED_FIELDS: ReadonlySet<string> = new Set(['method', 'kit_lot'])

function rememberKey(department: string, test: string) {
  return `${department}\u0000${test}`
}

export function rememberValues(
  username: string,
  department: string,
  test: string,
  values: Record<string, string>,
): void {
  if (!mayWrite(username)) return
  remembered.set(rememberKey(department, test), values)
}

export function rememberedValues(
  username: string,
  department: string,
  test: string,
): Record<string, string> {
  if (owner !== username) return {}
  return remembered.get(rememberKey(department, test)) ?? {}
}
