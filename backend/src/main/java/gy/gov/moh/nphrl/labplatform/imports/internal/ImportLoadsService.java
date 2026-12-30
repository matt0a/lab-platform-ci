package gy.gov.moh.nphrl.labplatform.imports.internal;

import gy.gov.moh.nphrl.labplatform.config.ImportProfiles;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.imports.internal.ImportBatchJdbc.BatchRow;
import gy.gov.moh.nphrl.labplatform.imports.internal.ImportLoadLookup.FoundLoad;
import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The reads of loads (main-application plan 5c, steps S5.10d and S5.10l): a department's loads, newest first, and one
 * load. The list is what the reconciliation of (c) relies on: a person whose upload was answered "outcome unknown" finds
 * their own committed load there ({@code uploadedByYou}). Neither is read-audited ((j)): they show no patient identifier
 * and nothing of a row.
 *
 * <p><b>The order of the list's checks</b> is the upload's (E93, E99, D326), before any import SQL is called (E61):
 *
 * <ol>
 *   <li>the department's id from memory ({@link ImportProfiles#departmentIdOf}) and whether the caller's context knows
 *       it; if not (an unknown code, a department the caller cannot see, a sealed one it is outside), the unknown
 *       department's 404;
 *   <li>{@code IMPORT_LOAD} or {@code IMPORT_ACCEPT} there, else 403 (the Director, the Admin, a Viewer);
 *   <li>the gate for real data ({@link ImportGate}: 403 {@code imports-not-open}).
 * </ol>
 *
 * <p>A department no profile names gets its loads like any other (E99: none today for Microbiology, but a department
 * whose profile a later configuration removed keeps the loads it has). No coarse gate is declared on the endpoint: it
 * would answer 403 for every code alike, where the sealed department's sweep (E138) asks for the 404.
 */
@Service
class ImportLoadsService {

    /** The loads of one page (the plan says "keyset paged" and names no size). */
    static final int PAGE_SIZE = 50;

    /** The refusal of a cursor that reads backwards: this list writes next-page cursors only. */
    static final String NEXT_PAGE_ONLY = "only the next page is offered; send nextCursor";

    private final ImportProfiles profiles;
    private final ImportGate gate;
    private final ImportBatchJdbc batches;
    private final ImportsProperties properties;
    private final ImportLoadLookup lookup;

    ImportLoadsService(
            ImportProfiles profiles,
            ImportGate gate,
            ImportBatchJdbc batches,
            ImportsProperties properties,
            ImportLoadLookup lookup) {
        this.profiles = profiles;
        this.gate = gate;
        this.batches = batches;
        this.properties = properties;
        this.lookup = lookup;
    }

    /**
     * One page of the department's loads; see the class description for the checks.
     *
     * @param cursor the previous page's {@code nextCursor}; null for the first page
     */
    @Transactional(readOnly = true)
    public ImportLoadsPage list(String departmentCode, String cursor) {
        if (departmentCode == null || departmentCode.isBlank()) {
            throw Problems.invalid("department", ImportService.DEPARTMENT_MISSING);
        }
        AccessContext access = AccessContextHolder.require();
        UUID departmentId = profiles.departmentIdOf(departmentCode)
                .filter(access::knowsDepartment)
                .orElseThrow(() -> Problems.notFound(ImportService.DEPARTMENT_NOT_FOUND));
        if (!ImportLoadLookup.holdsAnImportPermission(access, departmentId)) {
            // Neither is held, so this always refuses, with the access context's one 403.
            access.requireDepartment(departmentId, Permission.IMPORT_LOAD);
        }
        if (!gate.open()) {
            throw ImportProblems.notOpen();
        }
        UUID caller = access.userId().orElseThrow(() -> new IllegalStateException("The list runs in a user scope."));
        KeysetCursor position = cursor == null ? null : KeysetCursor.decode(cursor);
        if (position != null && position.direction() != KeysetCursor.Direction.AFTER) {
            throw Problems.invalid(KeysetCursor.FIELD, NEXT_PAGE_ONLY);
        }
        Instant afterAt = position == null ? null : position.atMicroseconds();
        UUID afterId = position == null ? null : position.id();
        // One more than a page tells whether another page follows.
        List<BatchRow> rows = batches.list(departmentId, afterAt, afterId, PAGE_SIZE + 1);
        List<BatchRow> shown = rows.size() > PAGE_SIZE ? rows.subList(0, PAGE_SIZE) : rows;
        String next = null;
        if (rows.size() > PAGE_SIZE) {
            BatchRow last = shown.getLast();
            next = KeysetCursor.after(last.createdAt(), last.id()).encode();
        }
        return new ImportLoadsPage(
                shown.stream()
                        .map(row -> ImportLoadResponse.of(row, departmentCode, caller))
                        .toList(),
                next,
                properties.bodyLimitBytes());
    }

    /**
     * One load (S5.10l): looked up only where the caller holds an import permission, whoever uploaded it; any other load
     * is the one 404 ({@link ImportLoadLookup}). Then the gate, so that a load the caller may not see keeps its 404 with
     * imports closed (Erratum 5, E136).
     */
    @Transactional(readOnly = true)
    public ImportLoadResponse get(String id) {
        FoundLoad load = lookup.require(id);
        if (!gate.open()) {
            throw ImportProblems.notOpen();
        }
        return ImportLoadResponse.of(load.row(), lookup.departmentCode(load), load.caller());
    }
}
