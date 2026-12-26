package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The session-check connections (main-application plan M3.10a, section 5a (c), "A fresh snapshot on its own
 * connection"): a pool of its own, 2 connections by default beside the main pool's 10 (Hikari's default; the database's
 * total is then 12); a connection must be obtained within 1 second and the query answer within 1 second, or the check
 * answers "unavailable" (a commit is then refused, M3.11a). Out of range stops the start with a fixed text naming the
 * setting.
 *
 * @param size the pool's connections, from 1 to 10
 * @param connectionTimeout the longest wait for a connection, from 250 milliseconds (Hikari's floor) to 10 seconds
 * @param queryTimeout the longest wait for the check's answer, from 1 to 10 seconds, whole seconds (JDBC's unit)
 */
@ConfigurationProperties("labplatform.session.check-pool")
public record SessionCheckPoolProperties(
        @DefaultValue("2") int size,
        @DefaultValue("PT1S") Duration connectionTimeout,
        @DefaultValue("PT1S") Duration queryTimeout) {

    static final int MAX_SIZE = 10;
    static final Duration MIN_CONNECTION_TIMEOUT = Duration.ofMillis(250);
    static final Duration MIN_QUERY_TIMEOUT = Duration.ofSeconds(1);
    static final Duration MAX_TIMEOUT = Duration.ofSeconds(10);

    // Constants, so that RefusedSettingFailureAnalyzer (Amendment 26) recognises each as this record's own text.
    static final String SIZE_REFUSED = "labplatform.session.check-pool.size must be from 1 to 10.";

    static final String CONNECTION_TIMEOUT_REFUSED =
            "labplatform.session.check-pool.connection-timeout must be from 250 milliseconds to 10 seconds.";

    static final String QUERY_TIMEOUT_REFUSED =
            "labplatform.session.check-pool.query-timeout must be whole seconds, from 1 to 10.";

    public SessionCheckPoolProperties {
        Objects.requireNonNull(connectionTimeout, "connectionTimeout");
        Objects.requireNonNull(queryTimeout, "queryTimeout");
        if (size < 1 || size > MAX_SIZE) {
            throw new IllegalStateException(SIZE_REFUSED);
        }
        if (connectionTimeout.compareTo(MIN_CONNECTION_TIMEOUT) < 0 || connectionTimeout.compareTo(MAX_TIMEOUT) > 0) {
            throw new IllegalStateException(CONNECTION_TIMEOUT_REFUSED);
        }
        if (queryTimeout.compareTo(MIN_QUERY_TIMEOUT) < 0
                || queryTimeout.compareTo(MAX_TIMEOUT) > 0
                || queryTimeout.toNanosPart() != 0) {
            throw new IllegalStateException(QUERY_TIMEOUT_REFUSED);
        }
    }
}
