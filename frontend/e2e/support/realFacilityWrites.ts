import { test } from './test.ts'

/*
 * An explicit opt-in before a journey writes resistant cultures (CRE, ESBL,
 * MRSA, VRE) at a real facility from facilities.json (S3b.11 code review,
 * D66). Such cultures must never reach the demo or rehearsal database: they
 * would show as resistance at a real hospital, and a CRE culture raises a
 * real alert. Documentation alone did not stop it, so the tests that write
 * them run only with E2E_ALLOW_REAL_FACILITY_WRITES=1, set by the CI e2e job
 * (a throwaway stack) and by hand only against a throwaway stack.
 *
 * Used by cre-alert.spec.ts, culture-form.spec.ts, micro-entry.spec.ts (every
 * test: each writes or opens the culture written) and amr.spec.ts (the two
 * tests that enter cultures; its read-only tests run without it).
 */

export const REAL_FACILITY_WRITES_FLAG = 'E2E_ALLOW_REAL_FACILITY_WRITES'

/** Whether this run may write resistant cultures at real facilities. */
export const realFacilityWritesAllowed = process.env[REAL_FACILITY_WRITES_FLAG] === '1'

export const REAL_FACILITY_WRITES_REASON = `Writes resistant cultures at real facilities: set ${REAL_FACILITY_WRITES_FLAG}=1, only against a throwaway stack, never the demo or rehearsal database.`

// CI runs these journeys on its own throwaway stack: a missing flag there would quietly skip them.
if (process.env.CI && !realFacilityWritesAllowed) {
  throw new Error(
    `${REAL_FACILITY_WRITES_FLAG}=1 must be set in CI, which runs on a throwaway stack, so the journeys that write cultures at real facilities still run.`,
  )
}

/**
 * Skip what follows unless real-facility writes are allowed: at a file's top
 * level (or in a describe) it skips every test there; as a test's first line,
 * that test only.
 */
export function requireRealFacilityWrites() {
  test.skip(!realFacilityWritesAllowed, REAL_FACILITY_WRITES_REASON)
}
