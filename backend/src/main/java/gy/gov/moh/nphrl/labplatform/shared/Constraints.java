package gy.gov.moh.nphrl.labplatform.shared;

import org.hibernate.exception.ConstraintViolationException;

/**
 * Tells database constraint violations apart by constraint name (never by message text: with
 * {@code logServerErrorDetail=false} the driver leaves the row values out of the message, and code must not parse it).
 */
public final class Constraints {

    private Constraints() {}

    /** True if {@code failure} (or one of its causes) is a violation of the named constraint. */
    public static boolean violated(Throwable failure, String constraintName) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException violation
                    && constraintName.equalsIgnoreCase(violation.getConstraintName())) {
                return true;
            }
            if (cause.getCause() == cause) {
                return false;
            }
        }
        return false;
    }
}
