package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.shared.RetentionTarget;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The retention target {@value #NAME} (main-application plan, section 5d, part (g); step M4.16a, the job's first
 * target): projection acknowledgements ({@code projection_ack}, V17), which answer only "is my save in the figures yet"
 * ({@code GET /api/v1/projections/{eventId}}). Its keeping time is the retention job's setting of the same name
 * ({@code labplatform.retention.projection-acks}); this class reads no setting.
 *
 * <p><b>What goes.</b> The rows that completed before the cutoff ({@code completed_at < :cutoff}, strictly). A pending row
 * ({@code completed_at} null) is never deleted, whatever its age: its save is not in the figures yet, and the table has
 * no other time to count from. After its row is gone, asking for an old save's acknowledgement answers as for an
 * unknown event id.
 *
 * <p><b>Scoping.</b> One database-wide {@code DELETE}, run by the retention job only: it refuses to run outside a
 * transaction or outside a system scope, and it carries {@code department_id = ANY(:allowed)} like every native statement
 * on department data, where {@code allowed} is every department (a system scope covers them all, as in
 * {@code RollupJdbc}). Allow-listed for native SQL in {@code DataAccessArchitectureTest}. It returns a count only.
 */
@Component
class ProjectionAckRetention implements RetentionTarget {

    /** The target's code, the retention setting's name. */
    static final String NAME = "projection-acks";

    private static final String ALL_DEPARTMENTS = "SELECT id FROM department";

    private static final String PURGE = """
            DELETE FROM projection_ack
             WHERE completed_at < :cutoff
               AND department_id = ANY(:allowed)
            """;

    private final JdbcClient jdbc;

    ProjectionAckRetention(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String name() {
        return NAME;
    }

    /**
     * Deletes the acknowledgements that completed before {@code cutoff}, in the caller's transaction.
     *
     * @throws IllegalStateException outside a transaction or a system scope (fail closed)
     */
    @Override
    public long purgeOlderThan(Instant cutoff) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("The purge of projection acknowledgements runs inside a transaction.");
        }
        AccessContext context = AccessContextHolder.require();
        if (!(context.scope() instanceof ExecutionScope.SystemScope) || !context.allDepartments()) {
            throw new IllegalStateException("The purge of projection acknowledgements runs only in a system scope.");
        }
        UUID[] allowed = jdbc.sql(ALL_DEPARTMENTS).query(UUID.class).list().toArray(UUID[]::new);
        return jdbc.sql(PURGE)
                .param("cutoff", cutoff.atOffset(ZoneOffset.UTC))
                .param("allowed", allowed)
                .update();
    }
}
