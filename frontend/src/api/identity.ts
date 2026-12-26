import { sessionStore } from './session'

/**
 * Who is signed in, as soon as it is known (plan S1.13b): a successful sign-in
 * and every `/me` answer announce the role login. In-memory stores that hold a
 * user's work (pending saves, the accession handoff) listen and drop anything
 * that belongs to someone else at once, wherever the user is in the app.
 *
 * Every change of identity and every session end starts a new generation.
 * Asynchronous work captures an `IdentityToken` when it starts and checks it
 * after each await: a continuation from an earlier session (even of the same
 * user) or of another user never touches shared state.
 */
type Listener = (username: string) => void

export interface IdentityToken {
  username: string | null
  generation: number
}

const listeners = new Set<Listener>()
let current: string | null = null
let generation = 0

export function announceSignedIn(username: string): void {
  if (current !== username) {
    current = username
    generation += 1
  }
  for (const listener of [...listeners]) listener(username)
}

export function onSignedIn(listener: Listener): () => void {
  listeners.add(listener)
  return () => {
    listeners.delete(listener)
  }
}

/** The signed-in user (null when nobody is) and the current generation. */
export function identityToken(): IdentityToken {
  return { username: current, generation }
}

/** True while `token` still describes the signed-in user of the same session. */
export function isCurrentIdentity(token: IdentityToken): boolean {
  return token.username !== null && token.username === current && token.generation === generation
}

sessionStore.onEnd(() => {
  current = null
  generation += 1
})
