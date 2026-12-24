package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Registry recovery of the rollup listener (plan §2.2, S2.4b). A delivery fails for a real reason: its key's lock is
 * held past the short lock limit of this context. The recovery job is run by hand; the age of a publication is moved
 * with SQL, so the real two-minute and seven-day limits are what is tested.
 */
@TestPropertySource(
        properties = {
            "labplatform.rollups.lock-timeout=PT1S",
            // The staleness limits stay the real two minutes; only the check runs more often than once a minute.
            "spring.modulith.events.staleness.check-interval=PT1S"
        })
class RollupRecoveryIT extends SamplesAndResultsApiSupport {

    private static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    private static final Duration WAIT = Duration.ofSeconds(45);

    private static final AtomicInteger NEXT_DAY = new AtomicInteger();

    @Autowired
    private EventRegistryMaintenance maintenance;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void aListenerThatFailsIsResubmittedAndTheTotalsEndCorrect() throws Exception {
        LocalDate day = nextDay();
        UUID eventId = failedDelivery(day);
        assertThat(ackCompleted(eventId)).isFalse();
        assertThat(storedRows(day)).as("the failed delivery wrote nothing").isEmpty();

        age(eventId, Duration.ofMinutes(3));
        maintenance.recover();

        awaitCompleted(eventId);
        assertThat(ackCompleted(eventId)).isTrue();
        assertThat(storedRows(day)).isNotEmpty().isEqualTo(rawRows(day));
        assertThat(attempts(eventId)).as("delivered once more").isEqualTo(2);
    }

    @Test
    void aFailedPublicationYoungerThanTwoMinutesIsLeftAlone() throws Exception {
        LocalDate day = nextDay();
        UUID eventId = failedDelivery(day);

        maintenance.recover();

        assertThat(status(eventId)).isEqualTo("FAILED");
        assertThat(attempts(eventId)).isOne();
        assertThat(storedRows(day)).isEmpty();

        age(eventId, Duration.ofMinutes(3));
        maintenance.recover();
        awaitCompleted(eventId);
    }

    @Test
    void aPublicationInterruptedAfterBeingResubmittedIsDeliveredAgain() throws Exception {
        LocalDate day = nextDay();
        UUID eventId = failedDelivery(day);
        age(eventId, Duration.ofMinutes(3));
        // What a crash right after a resubmission leaves behind; Spring Modulith never resubmits this status itself.
        jdbc.sql("UPDATE event_publication SET status = 'RESUBMITTED' WHERE strpos(serialized_event, :id) > 0")
                .param("id", eventId.toString())
                .update();

        await().atMost(WAIT).untilAsserted(() -> assertThat(status(eventId)).isEqualTo("FAILED"));
        maintenance.recover();

        awaitCompleted(eventId);
        assertThat(storedRows(day)).isNotEmpty().isEqualTo(rawRows(day));
    }

    @Test
    void aDeliveryBlockedOnTheVersionRowFailsInTimeAndRecovers() throws Exception {
        LocalDate earlier = nextDay();
        delivered(earlier);
        LocalDate day = nextDay();
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService thread = Executors.newSingleThreadExecutor();
        UUID eventId;
        try {
            Future<?> holder =
                    thread.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                        jdbc.sql("SELECT version FROM rollup_version WHERE department_id = :department FOR UPDATE")
                                .param("department", SEROLOGY)
                                .query(Long.class)
                                .single();
                        held.countDown();
                        try {
                            release.await(60, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    }));
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();

            eventId = save(day);
            UUID blocked = eventId;
            await().atMost(WAIT).untilAsserted(() -> assertThat(status(blocked)).isEqualTo("FAILED"));
            assertThat(storedRows(day)).as("rolled back with the version").isEmpty();

            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            thread.shutdownNow();
        }

        age(eventId, Duration.ofMinutes(3));
        maintenance.recover();

        awaitCompleted(eventId);
        assertThat(storedRows(day)).isNotEmpty().isEqualTo(rawRows(day));
    }

    @Test
    void repeatedRecoveryDoesNotChangeTheTotals() throws Exception {
        LocalDate day = nextDay();
        UUID eventId = failedDelivery(day);
        age(eventId, Duration.ofMinutes(3));
        maintenance.recover();
        awaitCompleted(eventId);

        maintenance.recover();
        maintenance.recover();

        assertThat(attempts(eventId))
                .as("a completed publication is not delivered again")
                .isEqualTo(2);
        assertThat(storedRows(day)).isEqualTo(rawRows(day));
    }

    @Test
    void completedPublicationsOlderThanSevenDaysAreDeletedAndOthersKept() throws Exception {
        UUID old = delivered(nextDay());
        UUID recent = delivered(nextDay());
        UUID incomplete = failedDelivery(nextDay());
        jdbc.sql("""
                        UPDATE event_publication SET completion_date = now() - interval '8 days'
                         WHERE strpos(serialized_event, :id) > 0
                        """).param("id", old.toString()).update();
        jdbc.sql("""
                        UPDATE event_publication SET completion_date = now() - interval '6 days'
                         WHERE strpos(serialized_event, :id) > 0
                        """).param("id", recent.toString()).update();

        maintenance.recover();

        assertThat(publications(old)).as("completed 8 days ago").isZero();
        assertThat(publications(recent)).as("completed 6 days ago").isOne();
        assertThat(publications(incomplete))
                .as("never deleted while incomplete")
                .isOne();
    }

    @Test
    void theRecoveryRunsEveryFiveMinutesWithTheAgreedLimits() throws Exception {
        Scheduled schedule =
                EventRegistryMaintenance.class.getDeclaredMethod("scheduled").getAnnotation(Scheduled.class);

        assertThat(schedule.cron()).isEqualTo("${labplatform.events.recovery-cron:0 */5 * * * *}");
        assertThat(EventRegistryMaintenance.RESUBMIT_OLDER_THAN).isEqualTo(Duration.ofMinutes(2));
        assertThat(EventRegistryMaintenance.KEEP_COMPLETED).isEqualTo(Duration.ofDays(7));
    }

    // ---- helpers ----

    /** Saves a result while its key's lock is held, so the delivery times out and its publication is FAILED. */
    private UUID failedDelivery(LocalDate day) throws Exception {
        RollupKey key = new RollupKey(SEROLOGY, dengue(), day);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService thread = Executors.newSingleThreadExecutor();
        try {
            Future<?> holder =
                    thread.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:lockName, 0))")
                                .param("lockName", key.lockName())
                                .query(rs -> {});
                        held.countDown();
                        try {
                            release.await(60, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    }));
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();

            UUID eventId = save(day);
            await().atMost(WAIT).untilAsserted(() -> assertThat(status(eventId)).isEqualTo("FAILED"));

            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
            return eventId;
        } finally {
            release.countDown();
            thread.shutdownNow();
        }
    }

    private UUID delivered(LocalDate day) throws Exception {
        UUID eventId = save(day);
        awaitCompleted(eventId);
        return eventId;
    }

    private UUID save(LocalDate day) throws Exception {
        Map<String, Object> sample = sampleBody("serology");
        Instant noon = day.atTime(12, 0).atZone(GUYANA).toInstant();
        sample.put("receivedAt", noon.toString());
        sample.put("collectedAt", noon.minusSeconds(3600).toString());
        String accession =
                registerSample(SEROLOGY_ENTRY, sample).get("accessionNo").asString();
        JsonNode entered = enterResult(
                SEROLOGY_ENTRY,
                resultBody(
                        "serology",
                        accession,
                        "dengue_igm",
                        1,
                        Map.of("result", "POSITIVE", "od_value", 1.284, "kit_lot", "DIGM-2611")));
        return UUID.fromString(entered.get("eventId").asString());
    }

    private void age(UUID eventId, Duration by) {
        jdbc.sql("""
                        UPDATE event_publication SET publication_date = publication_date - make_interval(secs => :seconds)
                         WHERE strpos(serialized_event, :id) > 0
                        """)
                .param("seconds", (double) by.toSeconds())
                .param("id", eventId.toString())
                .update();
    }

    /**
     * Completion is the completion date, which is what keeps a publication from being delivered again. The status alone
     * can say FAILED afterwards: the staleness monitor may mark a publication it listed just before the delivery ended.
     */
    private void awaitCompleted(UUID eventId) {
        await().atMost(WAIT)
                .until(() -> jdbc.sql("""
                                SELECT completion_date IS NOT NULL FROM event_publication
                                 WHERE strpos(serialized_event, :id) > 0
                                """)
                        .param("id", eventId.toString())
                        .query(Boolean.class)
                        .single());
    }

    private String status(UUID eventId) {
        return jdbc.sql("SELECT status FROM event_publication WHERE strpos(serialized_event, :id) > 0")
                .param("id", eventId.toString())
                .query(String.class)
                .single();
    }

    private int attempts(UUID eventId) {
        return jdbc.sql("SELECT completion_attempts FROM event_publication WHERE strpos(serialized_event, :id) > 0")
                .param("id", eventId.toString())
                .query(Integer.class)
                .single();
    }

    private long publications(UUID eventId) {
        return jdbc.sql("SELECT count(*) FROM event_publication WHERE strpos(serialized_event, :id) > 0")
                .param("id", eventId.toString())
                .query(Long.class)
                .single();
    }

    private boolean ackCompleted(UUID eventId) {
        return jdbc.sql("SELECT completed_at IS NOT NULL FROM projection_ack WHERE event_id = :id")
                .param("id", eventId)
                .query(Boolean.class)
                .single();
    }

    private static LocalDate nextDay() {
        return LocalDate.parse("2023-01-01").plusDays(NEXT_DAY.getAndIncrement());
    }

    private List<String> storedRows(LocalDate day) {
        return ofDay(RollupRawAggregate.stored(jdbc), day);
    }

    private List<String> rawRows(LocalDate day) {
        return ofDay(RollupRawAggregate.raw(jdbc), day);
    }

    private List<String> ofDay(List<String> rows, LocalDate day) {
        String prefix = SEROLOGY + "|" + dengue() + "|" + day + "|";
        return rows.stream().filter(row -> row.startsWith(prefix)).toList();
    }

    private UUID dengue() {
        return jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = 'dengue_igm'")
                .param("department", SEROLOGY)
                .query(UUID.class)
                .single();
    }
}
