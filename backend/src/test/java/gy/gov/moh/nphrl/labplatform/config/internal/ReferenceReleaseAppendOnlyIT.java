package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import gy.gov.moh.nphrl.labplatform.testsupport.TwoAccountDatabase;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * {@code reference_release} is append-only by grants (class B; main-application plan, stage 6, 5e (f), step M6.1, as
 * Erratum 1 to 5e, E11 gives it): the runtime account may read the table and reaches its {@code INSERT}, but every
 * {@code UPDATE}, {@code DELETE} and {@code TRUNCATE} is refused for want of the privilege.
 *
 * <p><b>No Spring context and no committed row.</b> It runs on {@code TwoAccountDatabase}'s shared container, started
 * and migrated as the owner (with {@code labplatform.db.app-role} set, so R1's revokes ran) by {@code TwoAccountDatabase}
 * itself on first use (Erratum 1 to 5d, E1), through its runtime connection, one statement at a time, each in its own
 * auto-committed statement, reading the SQLSTATE of the driver's {@link SQLException}. Nothing is ever written: a release
 * row left there would make the next context on that container refuse its start ("stored but its file is gone"), and the
 * runtime account could not remove it.
 *
 * <ul>
 *   <li>{@code SELECT} succeeds, and an {@code INSERT} valid in every column but {@code kind} fails at the {@code kind}
 *       CHECK ({@code 23514}), not at the privilege check ({@code 42501}): M4.2's default privileges reached this table.
 *   <li>So the {@code 42501} of {@code UPDATE} and {@code DELETE} rests on R1's revokes (the default privileges gave
 *       both). PostgreSQL checks a statement's table privileges when the executor starts, before any row is read (PG17
 *       {@code ExecCheckPermissions}; {@code truncate_check_perms} for {@code TRUNCATE}), so {@code WHERE false} is
 *       still refused. {@code TRUNCATE} was never granted; it, {@code REFERENCES} and {@code TRIGGER} are pinned with
 *       the exact set {@code SELECT, INSERT, MAINTAIN} by {@code AppendOnlyTablesTest}'s rule 2a.
 * </ul>
 */
class ReferenceReleaseAppendOnlyIT {

    private static final String PERMISSION_DENIED = "42501";
    private static final String CHECK_VIOLATION = "23514";

    @Test
    void theRuntimeAccountReadsAndReachesInsertButMayNeverUpdateDeleteOrTruncate() {
        JdbcClient runtime = TwoAccountDatabase.runtimeJdbc();

        assertThat(runtime.sql("SELECT count(*) FROM reference_release")
                        .query(Long.class)
                        .single())
                .as("SELECT stays with the runtime account")
                .isNotNull();

        Throwable insert = catchThrowable(() -> runtime.sql("""
                        INSERT INTO reference_release (id, kind, release, checksum, content, approved_by_role,
                                                       approved_on, confirmed, loaded_at)
                        VALUES (:id, 'NOT_A_KIND', 1, :checksum, CAST(:content AS jsonb), 'BIOINFORMATICS_OFFICER',
                                :approvedOn, false, :loadedAt)
                        """)
                .param("id", UuidV7.next())
                .param("checksum", "0".repeat(64))
                .param("content", "{\"x-illustrative\": \"Illustrative values (Decision D12): a test-only row.\"}")
                .param("approvedOn", LocalDate.of(2026, 12, 21))
                .param("loadedAt", OffsetDateTime.of(2026, 12, 21, 12, 0, 0, 0, ZoneOffset.UTC))
                .update());
        assertThat(sqlState(insert))
                .as("the INSERT passed the privilege check and was refused by the kind CHECK; nothing is written")
                .isEqualTo(CHECK_VIOLATION);

        for (String statement : new String[] {
            "UPDATE reference_release SET confirmed = true WHERE false",
            "DELETE FROM reference_release WHERE false",
            "TRUNCATE reference_release"
        }) {
            Throwable refused = catchThrowable(() -> runtime.sql(statement).update());
            assertThat(sqlState(refused)).as(statement).isEqualTo(PERMISSION_DENIED);
            assertThat(refused).as(statement).hasStackTraceContaining("permission denied for table reference_release");
        }
    }

    /** The SQLSTATE of the first {@link SQLException} in the cause chain, or null if the statement succeeded. */
    private static String sqlState(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }
}
