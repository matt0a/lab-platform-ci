package gy.gov.moh.nphrl.labplatform.identity;

import java.util.Objects;
import java.util.UUID;

/**
 * Why code is running and on whose behalf (plan §2.2 "Execution scopes"). Every {@link AccessContext} has exactly
 * one scope; scopes are opened only through {@link AccessContextHolder}.
 */
public sealed interface ExecutionScope {

    /**
     * An HTTP request of a signed-in user, opened by the access context filter after JWT authentication from the
     * user's grants in the database.
     */
    record UserScope(UUID userId) implements ExecutionScope {
        public UserScope {
            Objects.requireNonNull(userId, "userId");
        }
    }

    /**
     * Background work for one department (async event processing), using the department carried by the event.
     * It holds only the permissions its caller named when opening it (department-level ones: never audit, hub or
     * AI), and only in that department.
     *
     * @param reason short kebab-case code of the task, e.g. {@code rollups-update}; it is logged, so it must not have
     *     the shape of a patient code or an accession number (plan D204, {@code ScopeReasonsTest})
     */
    record DepartmentTaskScope(UUID departmentId, String reason) implements ExecutionScope {
        public DepartmentTaskScope {
            Objects.requireNonNull(departmentId, "departmentId");
            Objects.requireNonNull(reason, "reason");
        }
    }

    /**
     * Named infrastructure work across all departments (startup config loader, seed runner, nightly rebuild,
     * event registry resubmission). Logged with its reason when opened.
     *
     * @param reason short kebab-case code, e.g. {@code config-load}
     */
    record SystemScope(String reason) implements ExecutionScope {
        public SystemScope {
            Objects.requireNonNull(reason, "reason");
        }
    }
}
