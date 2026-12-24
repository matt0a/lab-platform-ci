package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.zaxxer.hikari.HikariDataSource;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Database errors must not carry row contents into logs or exception messages (S1.5 review): PostgreSQL's
 * DETAIL ("Failing row contains (...)", "Key (username)=(...)") would expose password hashes, usernames and,
 * from S1.4 on, patient codes. Guarded twice: PgJDBC {@code logServerErrorDetail=false} (application.yaml) keeps
 * the detail out of exception messages and therefore out of Hibernate's WARN log, and the server runs with
 * {@code log_error_verbosity=terse} (compose.yaml, Testcontainers) so its own log has no DETAIL lines either.
 * The safe diagnostic, the constraint name, is still reported.
 */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class DatabaseErrorLoggingIT {

    /** BCrypt-shaped sentinel (passes the hash CHECK) that must never be printed. */
    private static final String SENTINEL_HASH = "$2a$10$SENTINELhash" + "Z".repeat(41);

    @Autowired
    private AppUserRepository users;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private PostgreSQLContainer postgres;

    @Test
    void theDriverIsConfiguredWithoutServerErrorDetails() throws SQLException {
        HikariDataSource hikari = dataSource.unwrap(HikariDataSource.class);

        assertThat(hikari.getDataSourceProperties().getProperty("logServerErrorDetail"))
                .isEqualTo("false");
        assertThat(postgres.getCommandParts()).containsSubsequence("-c", "log_error_verbosity=terse");
    }

    @Test
    void checkViolationLogsTheConstraintNameButNoRowContents(CapturedOutput output) {
        String sentinelUsername = "SENTINEL.Upper.Case";

        Throwable failure = catchThrowable(() -> users.saveAndFlush(
                new AppUser(sentinelUsername, SENTINEL_HASH, "Probe user", Instant.parse("2026-11-17T12:00:00Z"))));

        assertThat(failure).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(constraintName(failure)).isEqualTo("app_user_username_format_check");
        assertNothingLeaked(failure, output, "app_user_username_format_check", sentinelUsername);
    }

    @Test
    void duplicateKeyLogsTheConstraintNameButNotTheKey(CapturedOutput output) {
        String sentinelUsername = "sentinel.duplicate";
        users.saveAndFlush(new AppUser(sentinelUsername, SENTINEL_HASH, "Probe user", Instant.now()));

        Throwable failure = catchThrowable(
                () -> users.saveAndFlush(new AppUser(sentinelUsername, SENTINEL_HASH, "Probe user", Instant.now())));

        assertThat(failure).isInstanceOf(DataIntegrityViolationException.class);
        // Callers that need to react to duplicates use the constraint name, never the detail text.
        assertThat(constraintName(failure)).isEqualTo("app_user_username_key");
        assertNothingLeaked(failure, output, "app_user_username_key", sentinelUsername);
    }

    @Test
    void plainJdbcErrorsCarryNoRowContentsEither(CapturedOutput output) {
        String sentinelUsername = "SENTINEL Jdbc";

        Throwable failure = catchThrowable(() -> jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Probe user', true, now())
                        """)
                .param("id", UUID.randomUUID())
                .param("username", sentinelUsername)
                .param("hash", SENTINEL_HASH)
                .update());

        assertThat(failure).isInstanceOf(DataIntegrityViolationException.class);
        assertNothingLeaked(failure, output, "app_user_username_format_check", sentinelUsername);
    }

    private void assertNothingLeaked(
            Throwable failure, CapturedOutput output, String constraint, String sentinelUsername) {
        String messages = messages(failure);
        assertThat(messages).contains(constraint).doesNotContain(SENTINEL_HASH).doesNotContain(sentinelUsername);
        assertThat(messages).doesNotContain("Failing row").doesNotContain("Key (");

        assertThat(output.getAll()).doesNotContain(SENTINEL_HASH).doesNotContain(sentinelUsername);
        assertThat(output.getAll()).doesNotContain("Failing row contains");

        String serverLog = postgres.getLogs();
        assertThat(serverLog).contains(constraint);
        assertThat(serverLog).doesNotContain(SENTINEL_HASH).doesNotContain(sentinelUsername);
        assertThat(serverLog).doesNotContain("DETAIL:");
    }

    private static String constraintName(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof ConstraintViolationException violation) {
                return violation.getConstraintName();
            }
        }
        return null;
    }

    /** Messages and {@code toString()} of the whole cause chain. */
    private static String messages(Throwable failure) {
        List<String> parts = new ArrayList<>();
        for (Throwable t = failure; t != null && parts.size() < 50; t = t.getCause()) {
            parts.add(String.valueOf(t));
            parts.add(String.valueOf(t.getMessage()));
        }
        return String.join("\n", parts);
    }
}
