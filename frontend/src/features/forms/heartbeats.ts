import { identityToken } from '@/api/identity'
import { sessionStore } from '@/api/session'

import { heldSaves, type PendingSave } from './entryMemory'

/*
 * The first window keeps its save's lease (plan M1.5c, Amendment 4). The
 * server keeps an unfinished save "active" for 20 s after it was issued or
 * last heard of; another window waits for an active save instead of
 * cancelling it (M1.5d). While this tab is still trying a save, it says so:
 *
 * - one heartbeat as soon as the key arrives (`sendHeartbeat`, from SaveFlow);
 * - then ONE timer, every HEARTBEAT_INTERVAL_MS, sends one heartbeat for each
 *   pending save of the signed-in user that is being tried: an attempt in
 *   flight, or an automatic retry scheduled. A save whose form went away with
 *   nothing in flight is not being tried, so its lease lapses;
 * - only while a session exists; nothing is sent for anyone else's saves;
 * - a heartbeat that fails is ignored and never changes what a form shows: the
 *   save itself decides its outcome;
 * - the timer stops when nothing is being tried, and `clearEntryMemory` (a
 *   deliberate sign-out, another user) stops it at once.
 *
 * Nothing is stored: the heartbeat reads the in-memory pending saves, and its
 * request carries only the server-issued key.
 */

/** Three of these fit in the server's 20 s lease, so one or two lost heartbeats do not end it. */
export const HEARTBEAT_INTERVAL_MS = 5_000

let timer: ReturnType<typeof setInterval> | undefined

function beingTried(entry: PendingSave): boolean {
  return entry.inFlight !== null || entry.timer !== undefined
}

/** The signed-in user's pending saves that are being tried; none without a session. */
function savesBeingTried(): PendingSave[] {
  const username = identityToken().username
  if (username === null || !sessionStore.hasSession()) return []
  return heldSaves(username).filter(beingTried)
}

function send(entry: PendingSave): void {
  // Ignored: a lost or refused heartbeat only lets the lease run out.
  entry.heartbeat(entry.key).catch(() => undefined)
}

function tick(): void {
  const saves = savesBeingTried()
  if (saves.length === 0) {
    stopHeartbeats()
    return
  }
  for (const entry of saves) send(entry)
}

/** One heartbeat now for a save whose key has just arrived, if it is the signed-in user's. */
export function sendHeartbeat(entry: PendingSave): void {
  const username = identityToken().username
  if (username === null || !sessionStore.hasSession()) return
  if (!heldSaves(username).includes(entry)) return
  send(entry)
}

/**
 * Start the timer if a save is being tried and it is not running; stop it if
 * none is. Called whenever an attempt starts, a retry is scheduled, an attempt's
 * outcome has been handled, or a form goes away. The running timer is never
 * restarted, so its rhythm holds across retries.
 */
export function syncHeartbeats(): void {
  if (savesBeingTried().length === 0) stopHeartbeats()
  else timer ??= setInterval(tick, HEARTBEAT_INTERVAL_MS)
}

export function stopHeartbeats(): void {
  if (timer !== undefined) clearInterval(timer)
  timer = undefined
}

/** Whether the heartbeat timer is running (tests). */
export function heartbeatsRunning(): boolean {
  return timer !== undefined
}
