package gy.gov.moh.nphrl.labplatform.identity;

import java.util.Objects;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;

/**
 * The identified view gate (main-application plan M3.8, section 5a (e), D139): the one way code asks whether the
 * current caller may see identified patient details in a department. It passes only for a signed-in user who holds
 * {@link Permission#IDENTIFIED_VIEW} there through a department grant, in a department whose configuration switches
 * the identified view on ({@link AccessContext#canSeeIdentified}); never for the Director or the Admin, a department
 * task or a system scope. No names exist yet: the gate comes first, switched off in every shipped department.
 *
 * <p>Fails closed: without a scope {@link AccessContextHolder#require()} throws. The refusal is the ordinary 403 with a
 * fixed message that names neither the department nor the user. Which classes may call it is an architecture rule
 * ({@code DataAccessArchitectureTest.IDENTIFIED_VIEW_ALLOW_LIST}, empty until a stage that shows names adds a
 * reviewed entry).
 */
public final class IdentifiedViewGate {

    private IdentifiedViewGate() {}

    /**
     * @return true if the current caller may see identified details in {@code departmentId}
     * @throws IllegalStateException if no scope is open on this thread
     */
    public static boolean permits(UUID departmentId) {
        Objects.requireNonNull(departmentId, "departmentId");
        return AccessContextHolder.require().canSeeIdentified(departmentId);
    }

    /**
     * @throws AccessDeniedException if the current caller may not see identified details in {@code departmentId}
     * @throws IllegalStateException if no scope is open on this thread
     */
    public static void require(UUID departmentId) {
        if (!permits(departmentId)) {
            throw new AccessDeniedException("Not permitted in this department.");
        }
    }
}
