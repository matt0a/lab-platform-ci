package gy.gov.moh.nphrl.labplatformtest.privacy.handlers.internal;

import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;

/** The bodies the planted inherited handlers answer (package-private, so no root reaches them by itself). */
final class Bodies {

    private Bodies() {}

    /** A raw count, answered through an inherited mapped method. */
    record RawBody(long count) {}

    /** A raw count, answered through a mapped default method. */
    record RawDefault(long count) {}

    /** The control. */
    record ShownBody(ShownCount count) {}

    /** The control of the mapped default method (code review round 3, suggestion 6). */
    record ShownDefault(ShownCount count) {}
}
