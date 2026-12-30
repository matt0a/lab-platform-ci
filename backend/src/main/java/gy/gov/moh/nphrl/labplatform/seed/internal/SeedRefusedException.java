package gy.gov.moh.nphrl.labplatform.seed.internal;

/**
 * The synthetic seed refused to run (wrong profile, reset outside dev/ci, invalid anchor, demo without an anchor, or
 * non-synthetic rows present). Fixed messages, no data and no configured values.
 */
class SeedRefusedException extends IllegalStateException {

    SeedRefusedException(String message) {
        super(message);
    }
}
