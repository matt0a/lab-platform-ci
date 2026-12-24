package gy.gov.moh.nphrl.labplatform.privacyplantedround3.statics;

import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import java.util.UUID;

/**
 * Planted public type of a listed top-level package (the fresh reading before round 3, suggestion 7): its public static
 * methods are an API other modules call. One answers a raw count, one a record reached only through it, one a shown
 * count (the control). Never called.
 */
public final class AlertCounts {

    private AlertCounts() {}

    /** A raw count answered. */
    public static long open(UUID department) {
        return 0;
    }

    /** A record no root reaches by itself (package-private). */
    record Raw(long count) {}

    /** Answers that record. */
    public static Raw raw() {
        return null;
    }

    /** The control. */
    public static ShownCount shown(UUID department) {
        return null;
    }
}
