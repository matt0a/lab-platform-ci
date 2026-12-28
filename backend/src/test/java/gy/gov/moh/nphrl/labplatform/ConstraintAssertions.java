package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Asserts that a write is rejected by one specific, named database constraint (not just "some error"), so a
 * test proves the constraint it is about. PostgreSQL names the violated constraint in the driver message.
 */
public final class ConstraintAssertions {

    private ConstraintAssertions() {}

    public static void assertViolates(String constraintName, ThrowingCallable write) {
        Throwable thrown = catchThrowable(write);
        assertThat(thrown)
                .as("write should violate constraint %s", constraintName)
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(rootCause(thrown).getMessage()).contains("\"" + constraintName + "\"");
    }

    private static Throwable rootCause(Throwable thrown) {
        Throwable cause = thrown;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause;
    }
}
