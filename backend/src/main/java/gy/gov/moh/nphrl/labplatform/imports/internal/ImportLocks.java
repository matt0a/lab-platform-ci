package gy.gov.moh.nphrl.labplatform.imports.internal;

import java.util.Objects;
import java.util.UUID;

/**
 * The keys of the imports module's two department locks (main-application plan 5c (o), S5.3), as texts that the
 * transaction-scoped advisory lock hashes ({@code pg_advisory_xact_lock(hashtextextended(:key, 0))}, taken by S5.10's
 * {@code ImportTransactionSql}):
 *
 * <ul>
 *   <li>the <b>staging lock</b> {@code import-stage:<department id>}, taken only by an upload's write: it serialises
 *       a department's {@code batch_no} and its {@code SAME_FILE} check;
 *   <li>the <b>apply lock</b> {@code import-apply:<department id>}, taken only by the accept and reverse jobs.
 * </ul>
 *
 * A path never takes both, so an upload and an accept or reverse never wait for each other. Each is first in the
 * lock order of (o), before the load's row. The keys hold a department id only, never anything of a file.
 */
final class ImportLocks {

    static final String STAGING_PREFIX = "import-stage:";

    static final String APPLY_PREFIX = "import-apply:";

    private ImportLocks() {}

    /** The department's staging lock key: {@code import-stage:<department id>}. */
    static String stagingKey(UUID departmentId) {
        return STAGING_PREFIX + Objects.requireNonNull(departmentId, "departmentId");
    }

    /** The department's apply lock key: {@code import-apply:<department id>}. */
    static String applyKey(UUID departmentId) {
        return APPLY_PREFIX + Objects.requireNonNull(departmentId, "departmentId");
    }
}
