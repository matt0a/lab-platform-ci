package gy.gov.moh.nphrl.labplatform.identity;

import java.util.Objects;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;

/**
 * The second-person rule (main-application plan M3.5, plan (f)): an action such as verifying a result is done by a
 * different person from the one who made the record. Called by a service <em>after</em> its department and permission
 * checks (a row the caller may not see is not found, 404; a caller without the permission there is refused, 403), so
 * this rule only decides between the person who entered the record and someone else.
 *
 * <p>Fails closed: outside a user scope (a department task, a system scope) there is no second person, and the action
 * is refused; without any scope {@link AccessContextHolder#require()} throws. The refusal is the ordinary 403 with the
 * fixed body; the message names no one.
 */
public final class SecondPerson {

    private SecondPerson() {}

    /**
     * @param enteredBy the user who made the record (for a result, {@code result.entered_by})
     * @throws AccessDeniedException if the current user is {@code enteredBy}, or the current scope is not a user's
     * @throws IllegalStateException if no scope is open on this thread
     */
    public static void requireDifferentFrom(UUID enteredBy) {
        Objects.requireNonNull(enteredBy, "enteredBy");
        UUID caller = AccessContextHolder.require()
                .userId()
                .orElseThrow(() -> new AccessDeniedException("A second person must do this."));
        if (caller.equals(enteredBy)) {
            throw new AccessDeniedException("A second person must do this.");
        }
    }
}
