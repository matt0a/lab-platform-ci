package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.dao.QueryTimeoutException;

/**
 * The session-check connections without a database (unit M3-U4, review 1, code finding 3 and privacy finding 2): the
 * driver properties the private pool is given, read back from its Hikari configuration (PgJDBC 42.7's
 * {@code socketTimeout} and {@code connectTimeout}, both in seconds, beside the existing {@code readOnlyMode} and
 * {@code logServerErrorDetail}), and the read's failure mapping: any {@link RuntimeException} is "unavailable", an
 * {@link Error} is not caught. The pool is built against an address nothing listens on and never opens a connection
 * (no minimum idle, no start-up attempt), so no container is needed.
 */
class SessionCheckConnectionsTest {

    @Test
    void thePlansDefaultsGiveASocketTimeoutOfThreeSecondsAndAConnectTimeoutOfOne() {
        Properties driver =
                driverProperties(new SessionCheckPoolProperties(2, Duration.ofSeconds(1), Duration.ofSeconds(1)));

        assertThat(driver)
                .containsEntry("socketTimeout", "3")
                .containsEntry("connectTimeout", "1")
                .containsEntry("readOnlyMode", "always")
                .containsEntry("logServerErrorDetail", "false");
    }

    @Test
    void theSocketTimeoutIsTheQueryTimeoutPlusTwoAndTheConnectTimeoutIsRoundedUp() {
        assertThat(driverProperties(new SessionCheckPoolProperties(2, Duration.ofMillis(1_500), Duration.ofSeconds(3))))
                .containsEntry("socketTimeout", "5")
                .containsEntry("connectTimeout", "2");
        assertThat(driverProperties(new SessionCheckPoolProperties(2, Duration.ofMillis(250), Duration.ofSeconds(10))))
                .as("the connection time-out's floor still gives at least one second")
                .containsEntry("socketTimeout", "12")
                .containsEntry("connectTimeout", "1");
        assertThat(driverProperties(new SessionCheckPoolProperties(2, Duration.ofSeconds(10), Duration.ofSeconds(1))))
                .containsEntry("socketTimeout", "3")
                .containsEntry("connectTimeout", "10");
        assertThat(driverProperties(new SessionCheckPoolProperties(2, Duration.ofMillis(2_001), Duration.ofSeconds(1))))
                .containsEntry("connectTimeout", "3");
    }

    @Test
    void anyRuntimeExceptionOfTheReadIsUnavailable() {
        assertThat(SessionCheckConnections.unavailableOnFailure(() -> {
                    throw new IllegalStateException("not a data access exception (test only)");
                }))
                .as("a runtime exception that is not a DataAccessException")
                .isInstanceOf(SessionCheckConnections.Unavailable.class);
        assertThat(SessionCheckConnections.unavailableOnFailure(() -> {
                    throw new QueryTimeoutException("test only");
                }))
                .as("a data access exception, as before")
                .isInstanceOf(SessionCheckConnections.Unavailable.class);

        SessionCheckRow row = new SessionCheckRow("binding-test-only", Instant.EPOCH, Instant.EPOCH, null, true);
        assertThat(SessionCheckConnections.unavailableOnFailure(() -> new SessionCheckConnections.Found(row)))
                .as("positive control: an answer passes through")
                .isEqualTo(new SessionCheckConnections.Found(row));
        assertThat(SessionCheckConnections.unavailableOnFailure(SessionCheckConnections.Missing::new))
                .isInstanceOf(SessionCheckConnections.Missing.class);
    }

    @Test
    void anErrorOfTheReadIsNotCaught() {
        assertThatThrownBy(() -> SessionCheckConnections.unavailableOnFailure(() -> {
                    throw new LinkageError("test only");
                }))
                .isInstanceOf(LinkageError.class);
    }

    /** The driver properties of a pool built with {@code properties}, against an address nothing listens on. */
    private static Properties driverProperties(SessionCheckPoolProperties properties) {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("details", new NowhereConnectionDetails());
        SessionCheckConnections connections =
                new SessionCheckConnections(beans.getBeanProvider(JdbcConnectionDetails.class), properties);
        try {
            return connections.driverPropertiesForTest();
        } finally {
            connections.destroy();
        }
    }

    /** A port nothing listens on; no connection is ever opened by these tests. */
    private static final class NowhereConnectionDetails implements JdbcConnectionDetails {

        @Override
        public String getUsername() {
            return "nobody";
        }

        @Override
        public String getPassword() {
            return "synthetic-test-only";
        }

        @Override
        public String getJdbcUrl() {
            return "jdbc:postgresql://127.0.0.1:1/none";
        }
    }
}
