package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.results.ResultRecorded;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Deliveries interrupted by a stop of the application (plan §2.2, S2.4b). The first application saves a result and its
 * delivery completes; SQL then puts the database in the state a crash during that delivery leaves (publication
 * unfinished, nothing recomputed, confirmation pending). The progress marker stays, so the startup build does not
 * repair the key: only the event registry can.
 */
@Testcontainers
class RollupRestartRecoveryIT {

    private static final Instant RECEIVED_AT = Instant.parse("2026-03-10T16:00:00Z");

    private static final Duration WAIT = Duration.ofSeconds(60);

    @Container
    final PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private JdbcClient outside;

    @BeforeEach
    void connect() {
        outside = JdbcClient.create(
                new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
    }

    @Test
    void aDeliveryInterruptedWhileProcessingIsCompletedAtTheNextStart() {
        UUID eventId = deliveredThenInterrupted("PROCESSING", Duration.ZERO);

        try (ConfigurableApplicationContext restarted = start("-")) {
            await().atMost(WAIT).until(() -> confirmed(eventId));
        }

        assertRecovered(eventId);
    }

    @Test
    void aDeliveryInterruptedAfterAResubmissionIsCompletedByTheSchedule() {
        UUID eventId = deliveredThenInterrupted("RESUBMITTED", Duration.ofMinutes(3));

        try (ConfigurableApplicationContext restarted = start("*/1 * * * * *")) {
            await().atMost(WAIT).until(() -> confirmed(eventId));
        }

        assertRecovered(eventId);
    }

    private void assertRecovered(UUID eventId) {
        await().atMost(WAIT)
                .until(() -> outside.sql("""
                        SELECT count(*) FROM event_publication
                         WHERE strpos(serialized_event, :id) > 0 AND completion_date IS NOT NULL
                        """)
                                .param("id", eventId.toString())
                                .query(Long.class)
                                .single()
                        == 1);
        List<String> raw = RollupRawAggregate.raw(outside);
        assertThat(raw).hasSize(1);
        assertThat(RollupRawAggregate.stored(outside)).as("counted once").isEqualTo(raw);
    }

    private boolean confirmed(UUID eventId) {
        return outside.sql("SELECT completed_at IS NOT NULL FROM projection_ack WHERE event_id = :id")
                .param("id", eventId)
                .query(Boolean.class)
                .single();
    }

    /** Saves one result through a first application, then rewinds its delivery to what a crash would have left. */
    private UUID deliveredThenInterrupted(String status, Duration age) {
        UUID eventId = UUID.randomUUID();
        try (ConfigurableApplicationContext first = start("-")) {
            JdbcClient jdbc = first.getBean(JdbcClient.class);
            UUID dengue = RollupSeedInterleavingIT.dengue(jdbc);
            ResultRecorded event = new ResultRecorded(
                    eventId,
                    UUID.randomUUID(),
                    SeededDepartments.SEROLOGY_ID,
                    dengue,
                    UUID.randomUUID(),
                    1,
                    List.of(),
                    RECEIVED_AT,
                    jdbc.sql("SELECT id FROM app_user WHERE username = 'admin'")
                            .query(UUID.class)
                            .single(),
                    RECEIVED_AT);
            ApplicationEventPublisher events = first;
            AccessContextHolder.runInSystemScope(
                    "integration-test",
                    () -> new TransactionTemplate(first.getBean(PlatformTransactionManager.class))
                            .executeWithoutResult(transaction -> {
                                RollupSeedInterleavingIT.result(jdbc, dengue, 1, "POS");
                                events.publishEvent(event);
                            }));
            await().atMost(WAIT).until(() -> confirmed(eventId));
            await().atMost(WAIT)
                    .until(() -> outside.sql("""
                            SELECT count(*) FROM event_publication
                             WHERE strpos(serialized_event, :id) > 0 AND completion_date IS NOT NULL
                            """)
                                    .param("id", eventId.toString())
                                    .query(Long.class)
                                    .single()
                            == 1);
        }

        outside.sql("""
                        UPDATE event_publication
                           SET status = :status, completion_date = NULL,
                               publication_date = publication_date - make_interval(secs => :seconds)
                         WHERE strpos(serialized_event, :id) > 0
                        """)
                .param("status", status)
                .param("seconds", (double) age.toSeconds())
                .param("id", eventId.toString())
                .update();
        outside.sql("UPDATE projection_ack SET completed_at = NULL WHERE event_id = :id")
                .param("id", eventId)
                .update();
        outside.sql("DELETE FROM daily_result_stats").update();
        assertThat(RollupRawAggregate.stored(outside)).isEmpty();
        return eventId;
    }

    private ConfigurableApplicationContext start(String recoveryCron) {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        List<String> args = new ArrayList<>(List.of(
                "--spring.profiles.active=ci",
                "--labplatform.identity.mode=local",
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.events.recovery-cron=" + recoveryCron,
                "--spring.modulith.events.staleness.check-interval=PT1S",
                "--labplatform.security.jwt-secret=fake-test-only-rollup-restart-recovery-jwt-secret-000000",
                "--labplatform.seed.user-password=fake-test-only-rollup-restart-recovery-password"));
        return application.run(args.toArray(String[]::new));
    }
}
