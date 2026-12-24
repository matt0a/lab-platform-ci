package gy.gov.moh.nphrl.labplatform.imports.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The scope check of the imports module's department SQL ({@link ImportBatchJdbc}, {@link ImportRowJdbc}): native SQL
 * bypasses the department filter, so each statement runs only in a transaction, in a user scope that can see the
 * department or a department task scope of exactly it, and carries that one department as {@code :allowed}. A system
 * scope is refused: the seed's deletes of synthetic loads have their own check ({@link SyntheticLoadsJdbc}).
 *
 * <p><b>This is not a permission check:</b> any user scope that can see the department passes it (a Viewer, the
 * Director, the Admin), so every caller checks {@code IMPORT_LOAD} or {@code IMPORT_ACCEPT} in the department first
 * (Erratum 2 to section 5c, E61).
 */
final class ImportScope {

    static final String NO_TRANSACTION = "Import SQL runs only in a transaction.";

    static final String NOT_PERMITTED = "Not permitted in this department.";

    private ImportScope() {}

    /**
     * Fails closed. The refusal names neither the department nor the user.
     *
     * @return the one department the statement may touch, as {@code :allowed}
     * @throws IllegalStateException without a transaction or without a scope
     * @throws AccessDeniedException if the scope does not cover the department
     */
    static UUID[] requireDepartment(UUID departmentId) {
        Objects.requireNonNull(departmentId, "departmentId");
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(NO_TRANSACTION);
        }
        AccessContext access = AccessContextHolder.require();
        boolean covered = switch (access.scope()) {
            case ExecutionScope.DepartmentTaskScope task -> task.departmentId().equals(departmentId);
            case ExecutionScope.UserScope user -> access.canSeeDepartment(departmentId);
            case ExecutionScope.SystemScope system -> false;
        };
        if (!covered) {
            throw new AccessDeniedException(NOT_PERMITTED);
        }
        return new UUID[] {departmentId};
    }
}
