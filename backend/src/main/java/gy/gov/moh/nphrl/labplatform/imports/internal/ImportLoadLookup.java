package gy.gov.moh.nphrl.labplatform.imports.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.imports.internal.ImportBatchJdbc.BatchRow;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The lookup of every import endpoint that takes a load's id (main-application plan 5c, step S5.10l; E61, E88, E93 (iv)):
 * the load is looked up <b>only in the departments where the caller holds {@code IMPORT_LOAD} or
 * {@code IMPORT_ACCEPT}</b>. A load not found there is the one 404, with one body, whatever the reason: an unknown id, a
 * load of a department the caller cannot see, one of a sealed department it is outside, or one of a department it only
 * sees (the Director, the Admin, a Viewer, also one who holds an import permission elsewhere). Never a 403, which would
 * say that the load exists. The endpoint's own permission, the gate and its other checks come after.
 *
 * <p>A department where the caller holds neither permission is never passed to {@link ImportBatchJdbc#find}, whose scope
 * check would answer 403 for one the caller cannot see. Both permissions are department-only, so a user's
 * {@link AccessContext#departmentIds()} (every department it holds any permission in) holds every candidate.
 *
 * <p><b>The proof of a successful lookup</b> is the value it returns, {@link FoundLoad}, which only this class can make
 * (Erratum 7, E183, E184): a method that reads or changes one load for a request takes that value and not an id, so a
 * path that skipped the lookup has nothing to pass it and does not compile. {@code LoadByIdRuleTest} holds what the
 * compiler does not (S5.10u, E185).
 */
@Component
class ImportLoadLookup {

    /** The detail of the one 404. */
    static final String NOT_FOUND = "Load not found.";

    /** The refusal of a scope with no person: a fixed text. */
    static final String NO_PERSON = "A load is looked up only for a person's request.";

    private final ImportBatchJdbc batches;
    private final DepartmentDirectory departments;

    ImportLoadLookup(ImportBatchJdbc batches, DepartmentDirectory departments) {
        this.batches = batches;
        this.departments = departments;
    }

    /**
     * The load the request names, read in the caller's transaction (which {@code ImportScope} requires).
     *
     * <p>Only for a person: a job has nobody who may see the load, so it must not get the value that says so (E186); it
     * names its load through the methods made for a task. A task's or a system scope here is a fault of the code that
     * asks, not an answer for a caller.
     *
     * @param id the id as the path gives it; a text that is no id is an unknown id
     * @throws org.springframework.web.ErrorResponseException the one 404
     * @throws IllegalStateException in a scope with no person
     */
    FoundLoad require(String id) {
        if (AccessContextHolder.require().userId().isEmpty()) {
            throw new IllegalStateException(NO_PERSON);
        }
        UUID parsed;
        try {
            parsed = UUID.fromString(Objects.requireNonNull(id, "id"));
        } catch (IllegalArgumentException notAnId) {
            throw Problems.notFound(NOT_FOUND);
        }
        return find(parsed).orElseThrow(() -> Problems.notFound(NOT_FOUND));
    }

    private Optional<FoundLoad> find(UUID id) {
        AccessContext access = AccessContextHolder.require();
        for (UUID departmentId : access.departmentIds()) {
            // The filter comes first: no other department is asked (E61, H1).
            if (holdsAnImportPermission(access, departmentId)) {
                Optional<BatchRow> row = batches.find(departmentId, id);
                if (row.isPresent()) {
                    return Optional.of(new FoundLoad(row.get(), access));
                }
            }
        }
        return Optional.empty();
    }

    /** {@code IMPORT_LOAD} or {@code IMPORT_ACCEPT} in the department: who may see its loads (E61, D322). */
    static boolean holdsAnImportPermission(AccessContext access, UUID departmentId) {
        return access.hasPermission(departmentId, Permission.IMPORT_LOAD)
                || access.hasPermission(departmentId, Permission.IMPORT_ACCEPT);
    }

    /** The code of the load's department, for an answer. */
    String departmentCode(FoundLoad load) {
        UUID departmentId = load.departmentId();
        return departments.findAll().stream()
                .filter(department -> department.id().equals(departmentId))
                .map(DepartmentDirectory.Department::code)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("A load's department is not in the directory."));
    }

    /**
     * A load this lookup found for the current caller: the proof that the caller may see it. Its one constructor is
     * private, so only the lookup makes one. It is passed on within the request that looked the load up, and never kept
     * in a field.
     *
     * <p><b>It answers only in the very access context it was made in</b> (S5.10u, E185): every request opens a new one
     * ({@code AccessContextFilter}), so the comparison is by identity. In any other scope, for another user, and for the
     * same person in a later request (who may have lost the permission since), whatever is asked of it is refused with
     * one fixed text. No method that takes the value has to remember the check.
     */
    static final class FoundLoad {

        /** The refusal: neither the load nor the person is named. */
        static final String OUTSIDE_ITS_REQUEST = "A load is used only in the request that looked it up.";

        private final BatchRow row;
        private final AccessContext madeIn;

        private FoundLoad(BatchRow row, AccessContext madeIn) {
            this.row = Objects.requireNonNull(row, "row");
            this.madeIn = Objects.requireNonNull(madeIn, "madeIn");
        }

        /** The load as the lookup read it; not locked, so its state may have moved since. */
        BatchRow row() {
            requireItsRequest();
            return row;
        }

        UUID id() {
            return row().id();
        }

        UUID departmentId() {
            return row().departmentId();
        }

        /** The person who looked the load up, from the access context the value was made in. */
        UUID caller() {
            requireItsRequest();
            return madeIn.userId().orElseThrow(() -> new IllegalStateException(NO_PERSON));
        }

        private void requireItsRequest() {
            if (AccessContextHolder.current().filter(now -> now == madeIn).isEmpty()) {
                throw new IllegalStateException(OUTSIDE_ITS_REQUEST);
            }
        }

        /** A fixed text, in any scope: nothing of the load, the caller or the file's fingerprint (E64). */
        @Override
        public String toString() {
            return "FoundLoad[a load found for its caller]";
        }
    }
}
