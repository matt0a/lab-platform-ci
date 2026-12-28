import { createContext, useContext } from 'react'

/*
 * The per-save refresh (plan S2.4b, S2.8b). After the user saves a result,
 * the department's pages ask `GET /projections/{eventId}` every 2 s whether
 * the figures include it. Once DONE, the dashboard's queries are fetched
 * again. Still PENDING after 30 s: the dashboard is fetched again anyway,
 * says "Figures updating", and keeps asking every 30 s until the save is in.
 * The department's `rollup_version` is never used for this (S2.4b).
 */

/** How often to ask while a save is fresh. */
export const PROJECTION_POLL_MS = 2_000
/** How long a save may take before the dashboard says "Figures updating". */
export const PROJECTION_WAIT_MS = 30_000
/** How often to ask after that, until the save is in the figures. */
export const PROJECTION_SLOW_POLL_MS = 30_000

export interface SaveRefresh {
  /** Follow a save of this user by its `eventId` (from the saved result). */
  track: (eventId: string) => void
  /**
   * When the oldest save still missing from the figures after 30 s was made
   * (epoch ms), or null when every save is in, or still within its 30 s.
   */
  updatingSince: number | null
}

const NOTHING_TO_FOLLOW: SaveRefresh = { track: () => {}, updatingSince: null }

/** Provided by the department's routes (`SaveRefreshProvider`); outside them it does nothing. */
export const SaveRefreshContext = createContext<SaveRefresh>(NOTHING_TO_FOLLOW)

export function useSaveRefresh(): SaveRefresh {
  return useContext(SaveRefreshContext)
}
