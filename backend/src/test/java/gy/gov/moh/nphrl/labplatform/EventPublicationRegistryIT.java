package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Exercises the real Spring Modulith 2.1.1 JPA event publication registry against the V1 table on
 * PostgreSQL 17 (plan §2.2): rows are written in the publishing transaction, completed after the
 * after-commit listener succeeds, marked failed when it throws, and completed again after resubmission.
 * Proves the column types (payload longer than 255 characters) and the status CHECK constraint accept every
 * state the registry writes. The listeners and events exist only in the test sources.
 */
@Import({TestcontainersConfiguration.class, EventPublicationRegistryIT.TestListeners.class})
@SpringBootTest
class EventPublicationRegistryIT {

    /** Synthetic payload text, long enough to overflow a varchar(255) column. */
    private static final String LONG_NOTE = "synthetic-registry-probe-".repeat(16);

    @Autowired
    private ApplicationEventPublisher events;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private IncompleteEventPublications incompletePublications;

    @Autowired
    private RecordingListener recordingListener;

    @Autowired
    private FailingOnceListener failingOnceListener;

    @Test
    void publicationIsStoredInTheTransactionAndCompletedAfterTheListenerSucceeds() {
        RegistryProbe probe = new RegistryProbe(UUID.randomUUID(), LONG_NOTE);

        transactions.executeWithoutResult(status -> {
            events.publishEvent(probe);
            entityManager.flush();

            PublicationRow pending = rowFor(probe.probeId());
            assertThat(pending.eventType()).isEqualTo(RegistryProbe.class.getName());
            assertThat(pending.serializedLength()).isGreaterThan(255);
            assertThat(pending.status()).isEqualTo("PUBLISHED");
            assertThat(pending.completed()).isFalse();
            assertThat(recordingListener.received()).doesNotContain(probe);
        });

        assertThat(recordingListener.received()).containsOnlyOnce(probe);
        PublicationRow completed = rowFor(probe.probeId());
        assertThat(completed.status()).isEqualTo("COMPLETED");
        assertThat(completed.completed()).isTrue();
        assertThat(completed.serializedLength()).isGreaterThan(255);
        // Modulith 2.1.1 counts the first delivery as attempt 1; each resubmission adds one.
        assertThat(completed.completionAttempts()).isOne();
    }

    @Test
    void failingListenerLeavesAFailedPublicationThatResubmissionCompletes() {
        FlakyProbe probe = new FlakyProbe(UUID.randomUUID(), LONG_NOTE);

        Throwable listenerFailure =
                catchThrowable(() -> transactions.executeWithoutResult(status -> events.publishEvent(probe)));

        // Spring Framework 7 runs after-commit listeners from afterCompletion: the listener's exception is
        // logged, not rethrown, so the publishing (business) transaction is committed and its caller unaffected.
        assertThat(listenerFailure).isNull();
        assertThat(failingOnceListener.calls()).isOne();
        PublicationRow failed = rowFor(probe.probeId());
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.completed()).isFalse();
        assertThat(failed.completionAttempts()).isOne();
        // 2.1.1 initialises last_resubmission_date to the publication date; only a resubmission moves it.
        assertThat(failed.resubmitted()).isFalse();

        incompletePublications.resubmitIncompletePublications(
                publication -> publication.getEvent() instanceof FlakyProbe flaky
                        && flaky.probeId().equals(probe.probeId()));

        assertThat(failingOnceListener.calls()).isEqualTo(2);
        PublicationRow resubmitted = rowFor(probe.probeId());
        assertThat(resubmitted.status()).isEqualTo("COMPLETED");
        assertThat(resubmitted.completed()).isTrue();
        assertThat(resubmitted.completionAttempts()).isEqualTo(2);
        assertThat(resubmitted.resubmitted()).isTrue();
    }

    private PublicationRow rowFor(UUID probeId) {
        return jdbc.sql("""
                        SELECT event_type, status, length(serialized_event) AS serialized_length,
                               completion_date IS NOT NULL AS completed, completion_attempts,
                               last_resubmission_date > publication_date AS resubmitted
                          FROM event_publication
                         WHERE strpos(serialized_event, :probeId) > 0
                        """)
                .param("probeId", probeId.toString())
                .query((rs, rowNum) -> new PublicationRow(
                        rs.getString("event_type"),
                        rs.getString("status"),
                        rs.getInt("serialized_length"),
                        rs.getBoolean("completed"),
                        rs.getInt("completion_attempts"),
                        rs.getBoolean("resubmitted")))
                .single();
    }

    record PublicationRow(
            String eventType,
            String status,
            int serializedLength,
            boolean completed,
            int completionAttempts,
            boolean resubmitted) {}

    /** Test-only event handled by {@link RecordingListener}. */
    public record RegistryProbe(UUID probeId, String note) {}

    /** Test-only event handled by {@link FailingOnceListener}. */
    public record FlakyProbe(UUID probeId, String note) {}

    @TestConfiguration(proxyBeanMethods = false)
    static class TestListeners {

        @Bean
        RecordingListener recordingListener() {
            return new RecordingListener();
        }

        @Bean
        FailingOnceListener failingOnceListener() {
            return new FailingOnceListener();
        }
    }

    /**
     * After-commit listener tracked by the publication registry. Modulith proxies it (CGLIB), so state is read
     * through methods, not fields.
     */
    static class RecordingListener {

        private final List<RegistryProbe> received = new CopyOnWriteArrayList<>();

        @TransactionalEventListener
        public void on(RegistryProbe event) {
            received.add(event);
        }

        public List<RegistryProbe> received() {
            return List.copyOf(received);
        }
    }

    /** After-commit listener that fails on its first delivery and succeeds afterwards. */
    static class FailingOnceListener {

        static final String FAILURE_MESSAGE = "Simulated listener failure (test only)";

        private final AtomicInteger calls = new AtomicInteger();

        @TransactionalEventListener
        public void on(FlakyProbe event) {
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException(FAILURE_MESSAGE);
            }
        }

        public int calls() {
            return calls.get();
        }
    }
}
