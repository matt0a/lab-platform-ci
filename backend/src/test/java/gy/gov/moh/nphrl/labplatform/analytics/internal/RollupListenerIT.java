package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.LockWaits;
import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.results.ResultRecorded;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * The {@code ResultRecorded} listener, the cache versions and the per-save confirmation (plan S2.4b), through the real
 * API. A listener is paused by holding its key's advisory lock from another connection, so no production code has a
 * test hook. Rows accumulate across tests, so every test works on a Guyana day of its own.
 */
@TestPropertySource(properties = "labplatform.rollups.lock-timeout=PT60S")
class RollupListenerIT extends SamplesAndResultsApiSupport {

    private static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    private static final Duration WAIT = Duration.ofSeconds(45);

    private static final AtomicInteger NEXT_DAY = new AtomicInteger();

    @Autowired
    private RollupService service;

    @Autowired
    private RollupBuilds builds;

    @Autowired
    private RollupUpdateListener listener;

    @Autowired
    private RollupUpdateHandler handler;

    @Autowired
    private MetricCache cache;

    @Autowired
    private EventRegistryMaintenance maintenance;

    @Autowired
    private ApplicationEventPublisher events;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private PlatformTransactionManager transactionManager;

    // ---- the listener ----

    @Test
    void aSavedResultReachesTheRollupThroughTheListener() throws Exception {
        LocalDate day = nextDay();
        Saved first = save(day, "POSITIVE");
        awaitDone(first.eventId());
        Saved second = save(day, "NEGATIVE");
        awaitDone(second.eventId());

        assertThat(storedRows(day)).isNotEmpty().isEqualTo(rawRows(day));
        assertThat(single(day).total()).isEqualTo(2);
        assertThat(single(day).positive()).isEqualTo(1);
        awaitPublicationCompleted(second.eventId());
    }

    @Test
    void theEventInTheRegistryCarriesNoPatientIdentifier() throws Exception {
        LocalDate day = nextDay();
        Map<String, Object> sample = sampleBody("serology");
        sample.put("receivedAt", noon(day).toString());
        sample.put("collectedAt", noon(day).minusSeconds(3600).toString());
        String patientCode = (String) sample.get("patientCode");
        String accession =
                registerSample(SEROLOGY_ENTRY, sample).get("accessionNo").asString();

        JsonNode entered = enterResult(SEROLOGY_ENTRY, dengueBody(accession, "POSITIVE"));
        UUID eventId = UUID.fromString(entered.get("eventId").asString());
        awaitDone(eventId);

        String payload = jdbc.sql(
                        "SELECT serialized_event FROM event_publication WHERE strpos(serialized_event, :id) > 0")
                .param("id", eventId.toString())
                .query(String.class)
                .single();
        assertThat(payload).doesNotContain(patientCode).doesNotContain(accession);
    }

    @Test
    void twoOverlappingRecomputesOfOneKeyEndEqualToAFreshAggregate() throws Exception {
        LocalDate day = nextDay();
        Saved first = save(day, "POSITIVE");
        awaitDone(first.eventId());
        RollupKey key = new RollupKey(SEROLOGY, dengue(), day);
        CountDownLatch firstHasRead = new CountDownLatch(1);
        CountDownLatch finishFirst = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<?> older = threads.submit(() -> AccessContextHolder.runInSystemScope(
                    "integration-test",
                    () -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                        service.recompute(key);
                        firstHasRead.countDown();
                        awaitLatch(finishFirst);
                    })));
            assertThat(firstHasRead.await(30, TimeUnit.SECONDS)).isTrue();

            // Committed after the first recompute read the raw rows; its listener waits for the key.
            Saved late = save(day, "NEGATIVE");
            Future<?> newer = threads.submit(
                    () -> AccessContextHolder.runInSystemScope("integration-test", () -> service.recompute(key)));
            awaitKeyWaiters(key, 2);
            assertThat(newer.isDone())
                    .as("the second recompute waits for the first")
                    .isFalse();

            finishFirst.countDown();
            older.get(30, TimeUnit.SECONDS);
            newer.get(30, TimeUnit.SECONDS);
            awaitDone(late.eventId());

            assertThat(storedRows(day)).isEqualTo(rawRows(day));
            assertThat(single(day).total()).isEqualTo(2);
        } finally {
            finishFirst.countDown();
            threads.shutdownNow();
        }
    }

    @Test
    void aRebuildRunningAlongsideAListenerEndsCorrect() throws Exception {
        LocalDate day = nextDay();
        Saved first = save(day, "POSITIVE");
        awaitDone(first.eventId());
        // S2.16 (housekeeping): no other full rebuild may still be in flight when the lock is taken, so the combined
        // wait below counts only this test's rebuild (awaitListenerAndRebuildQueued's assumption).
        await().atMost(WAIT).until(builds::isReady);

        Saved late;
        RollupKey key = new RollupKey(SEROLOGY, dengue(), day);
        try (HeldLock held = HeldLock.on(key.lockName(), this)) {
            late = save(day, "NEGATIVE");
            builds.requestFullRebuild();
            awaitListenerAndRebuildQueued(key);
            assertThat(status(late.eventId())).isEqualTo("PENDING");
        }

        awaitDone(late.eventId());
        await().atMost(WAIT).until(builds::isReady);
        assertThat(storedRows(day)).isEqualTo(rawRows(day));
        assertThat(single(day).total()).isEqualTo(2);
    }

    @Test
    void aDuplicateDeliveryLeavesTheTotalsUnchanged() throws Exception {
        LocalDate day = nextDay();
        Saved saved = save(day, "POSITIVE");
        awaitDone(saved.eventId());
        Instant firstCompletion = completedAt(saved.eventId());
        long version = version(SEROLOGY);
        ResultRecorded replay = event(saved.eventId(), SEROLOGY, dengue(), noon(day));

        listener.on(replay);

        await().atMost(WAIT).until(() -> version(SEROLOGY) > version);
        assertThat(storedRows(day)).isEqualTo(rawRows(day));
        assertThat(single(day).total()).isEqualTo(1);
        assertThat(completedAt(saved.eventId()))
                .as("the first confirmation stands")
                .isEqualTo(firstCompletion);
    }

    @Test
    void theHandlerSeesOnlyItsEventsDepartment() throws Exception {
        LocalDate day = nextDay();
        Saved saved = save(day, "POSITIVE");
        awaitDone(saved.eventId());
        long haemVersion = version(HAEM_CHEM);
        UUID foreignEvent = UUID.randomUUID();
        ResultRecorded foreign = event(foreignEvent, HAEM_CHEM, glucose(), noon(day));

        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openDepartmentTaskScope(
                SEROLOGY, RollupUpdateListener.SCOPE_REASON, Set.of(Permission.RESULT_READ))) {
            assertThatThrownBy(() -> handler.apply(foreign)).isInstanceOf(AccessDeniedException.class);
        }

        assertThat(version(HAEM_CHEM))
                .as("nothing recomputed for the other department")
                .isEqualTo(haemVersion);
        assertThat(jdbc.sql("SELECT count(*) FROM projection_ack WHERE event_id = :id")
                        .param("id", foreignEvent)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    // ---- cache invalidation ----

    @Test
    void aLoadOverlappingARecomputeIsNotCachedAndTheNewFiguresShowAtOnce() throws Exception {
        LocalDate day = nextDay();
        Saved first = save(day, "POSITIVE");
        awaitDone(first.eventId());
        String parameters = "day=" + day;
        CountDownLatch loaderHasRead = new CountDownLatch(1);
        CountDownLatch finishLoad = new CountDownLatch(1);
        ExecutorService thread = Executors.newSingleThreadExecutor();
        int storedBefore = cache.storedEntries();
        try {
            Saved late;
            Future<Integer> stale;
            try (HeldLock held = HeldLock.on(new RollupKey(SEROLOGY, dengue(), day).lockName(), this)) {
                late = save(day, "NEGATIVE");
                stale = thread.submit(() -> AccessContextHolder.callInSystemScope(
                        "integration-test",
                        () -> cache.get("results.volume", parameters, Set.of(SEROLOGY), () -> {
                            int total = single(day).total();
                            loaderHasRead.countDown();
                            awaitLatch(finishLoad);
                            return total;
                        })));
                assertThat(loaderHasRead.await(30, TimeUnit.SECONDS)).isTrue();
            }
            awaitDone(late.eventId());
            finishLoad.countDown();
            assertThat(stale.get(30, TimeUnit.SECONDS))
                    .as("the overlapping load keeps what it read")
                    .isEqualTo(1);
            assertThat(cache.storedEntries())
                    .as("the stale load was not stored")
                    .isEqualTo(storedBefore);

            AtomicInteger loads = new AtomicInteger();
            int fresh = cachedVolume(parameters, day, loads);

            assertThat(fresh).as("no waiting for the time limit").isEqualTo(2);
            assertThat(loads).hasValue(1);
            assertThat(cache.storedEntries())
                    .as("an undisturbed load is stored")
                    .isEqualTo(storedBefore + 1);
            assertThat(cachedVolume(parameters, day, loads)).isEqualTo(2);
            assertThat(loads).as("and served from the cache").hasValue(1);
        } finally {
            finishLoad.countDown();
            thread.shutdownNow();
        }
    }

    @Test
    void aRecomputeMakesTheNextRequestLoadAgain() throws Exception {
        LocalDate day = nextDay();
        awaitDone(save(day, "POSITIVE").eventId());
        String parameters = "again=" + day;
        AtomicInteger loads = new AtomicInteger();
        assertThat(cachedVolume(parameters, day, loads)).isEqualTo(1);
        assertThat(cachedVolume(parameters, day, loads)).isEqualTo(1);
        assertThat(loads).hasValue(1);

        awaitDone(save(day, "NEGATIVE").eventId());

        assertThat(cachedVolume(parameters, day, loads)).isEqualTo(2);
        assertThat(loads).hasValue(2);
    }

    @Test
    void qcMetricsAreNeverCached() {
        AtomicInteger loads = new AtomicInteger();

        for (int i = 0; i < 3; i++) {
            AccessContextHolder.runInSystemScope(
                    "integration-test",
                    () -> cache.get("qc.status", "never", Set.of(HAEM_CHEM), loads::incrementAndGet));
        }

        assertThat(loads).hasValue(3);
    }

    @Test
    void aCachedValueIsNeverServedToAnotherScope() {
        AtomicInteger loads = new AtomicInteger();
        String parameters = "scope-" + UUID.randomUUID();

        Integer system = AccessContextHolder.callInSystemScope(
                "integration-test",
                () -> cache.get("results.volume", parameters, Set.of(SEROLOGY), loads::incrementAndGet));
        Integer task;
        try (AccessContextHolder.OpenScope scope =
                AccessContextHolder.openDepartmentTaskScope(SEROLOGY, "cache-test", Set.of(Permission.RESULT_READ))) {
            task = cache.get("results.volume", parameters, Set.of(SEROLOGY), loads::incrementAndGet);
        }

        assertThat(system).isEqualTo(1);
        assertThat(task).as("loaded for its own scope").isEqualTo(2);
    }

    @Test
    void aDepartmentOutsideTheScopeIsRefusedBeforeAnythingIsLoaded() {
        AtomicInteger loads = new AtomicInteger();

        try (AccessContextHolder.OpenScope scope =
                AccessContextHolder.openDepartmentTaskScope(SEROLOGY, "cache-test", Set.of(Permission.RESULT_READ))) {
            assertThatThrownBy(() -> cache.get("results.volume", "foreign", Set.of(HAEM_CHEM), loads::incrementAndGet))
                    .isInstanceOf(AccessDeniedException.class);
        }

        assertThat(loads).hasValue(0);
    }

    @Test
    void theCacheFailsClosedWithoutAScope() {
        assertThatThrownBy(() -> cache.get("results.volume", "none", Set.of(SEROLOGY), () -> 1))
                .isInstanceOf(IllegalStateException.class);
    }

    // ---- the per-save confirmation ----

    @Test
    void aSaveStaysPendingWhileAnotherKeyAdvancesTheVersionThenIsDoneAndIncluded() throws Exception {
        LocalDate day = nextDay();
        LocalDate otherDay = nextDay();
        Saved saved;
        try (HeldLock held = HeldLock.on(new RollupKey(SEROLOGY, dengue(), day).lockName(), this)) {
            saved = save(day, "POSITIVE");
            assertThat(status(saved.eventId())).isEqualTo("PENDING");

            long before = version(SEROLOGY);
            awaitDone(save(otherDay, "NEGATIVE").eventId());

            assertThat(version(SEROLOGY)).as("another key moved the version").isGreaterThan(before);
            assertThat(status(saved.eventId()))
                    .as("the version confirms nothing")
                    .isEqualTo("PENDING");
            assertThat(storedRows(day)).isEmpty();
        }

        awaitDone(saved.eventId());

        assertThat(single(day).total()).as("the figures include the save").isEqualTo(1);
        assertThat(storedRows(day)).isEqualTo(rawRows(day));
    }

    @Test
    void theConfirmationIsScopedToTheCallersDepartments() throws Exception {
        Saved saved = save(nextDay(), "POSITIVE");
        awaitDone(saved.eventId());
        String path = "/api/v1/projections/" + saved.eventId();

        assertThat(getAs(SEROLOGY_HEAD, path).getResponse().getStatus()).isEqualTo(200);
        assertThat(getAs(DIRECTOR, path).getResponse().getStatus()).isEqualTo(200);

        MvcResult foreign = getAs(HAEM_CHEM_ENTRY, path);
        MvcResult unknown = getAs(HAEM_CHEM_ENTRY, "/api/v1/projections/" + UUID.randomUUID());
        MvcResult malformed = getAs(HAEM_CHEM_ENTRY, "/api/v1/projections/not-a-uuid");
        assertThat(foreign.getResponse().getStatus()).isEqualTo(404);
        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
        assertThat(malformed.getResponse().getStatus()).isEqualTo(404);
        assertThat(withoutInstance(foreign))
                .as("another department's event looks exactly like an unknown one")
                .isEqualTo(withoutInstance(unknown));
    }

    @Test
    void aReplayedSaveReturnsTheSameEventAndPublishesNothingNew() throws Exception {
        LocalDate day = nextDay();
        String accession = accession(day);
        Map<String, Object> body = dengueBody(accession, "POSITIVE");
        String key = issueKey(SEROLOGY_ENTRY, "result", "serology");

        MvcResult first = postWithKey(SEROLOGY_ENTRY, RESULTS, body, key);
        MvcResult replay = postWithKey(SEROLOGY_ENTRY, RESULTS, body, key);

        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        String eventId = json(first).get("eventId").asString();
        assertThat(json(replay).get("eventId").asString()).isEqualTo(eventId);
        awaitDone(UUID.fromString(eventId));
        assertThat(jdbc.sql("SELECT count(*) FROM projection_ack a JOIN event_publication p"
                                + " ON strpos(p.serialized_event, a.event_id::text) > 0 WHERE a.event_id = :id")
                        .param("id", UUID.fromString(eventId))
                        .query(Long.class)
                        .single())
                .isOne();
        assertThat(single(day).total()).isEqualTo(1);
    }

    @Test
    void readingAResultReturnsTheEventOfItsEntry() throws Exception {
        Saved saved = save(nextDay(), "POSITIVE");

        JsonNode read = json(getAs(SEROLOGY_ENTRY, RESULTS + "/" + saved.resultId()));

        assertThat(read.get("eventId").asString()).isEqualTo(saved.eventId().toString());
    }

    /**
     * The event is really published before the rollback: the pending confirmation and the publication are seen inside
     * the transaction, so their absence afterwards can only come from the rollback.
     */
    @Test
    void aSaveRolledBackAfterPublishingLeavesNothingBehind() throws Exception {
        LocalDate day = nextDay();
        UUID dengue = dengue();
        UUID sample = jdbc.sql("SELECT id FROM sample WHERE accession_no = :accession")
                .param("accession", accession(day))
                .query(UUID.class)
                .single();
        UUID resultId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        UUID actor = userId(ADMIN);
        ResultRecorded event = new ResultRecorded(
                eventId, resultId, SEROLOGY, dengue, sample, 1, List.of(), noon(day), actor, noon(day));

        AccessContextHolder.runInSystemScope(
                "integration-test",
                () -> new TransactionTemplate(transactionManager).executeWithoutResult(transaction -> {
                    jdbc.sql("""
                                    INSERT INTO result (id, sample_id, department_id, test_definition_id,
                                                        form_schema_id, received_at, interpretation, status,
                                                        entered_by, entered_at, released_at)
                                    SELECT :id, :sample, :department, t.id, t.current_form_schema_id, :receivedAt,
                                           'POSITIVE', 'ENTERED', :actor, :receivedAt, :receivedAt
                                      FROM test_definition t WHERE t.id = :test
                                    """)
                            .param("id", resultId)
                            .param("sample", sample)
                            .param("department", SEROLOGY)
                            .param("receivedAt", SqlFixtures.utc(noon(day)))
                            .param("actor", actor)
                            .param("test", dengue)
                            .update();
                    events.publishEvent(event);
                    entityManager.flush();

                    assertThat(acknowledgements(eventId))
                            .as("pending inside the transaction")
                            .isOne();
                    assertThat(publications(eventId))
                            .as("stored inside the transaction")
                            .isOne();
                    transaction.setRollbackOnly();
                }));

        assertThat(jdbc.sql("SELECT count(*) FROM result WHERE id = :id")
                        .param("id", resultId)
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(acknowledgements(eventId)).isZero();
        assertThat(publications(eventId)).isZero();

        // A later save has been through the asynchronous path by now, so a stray update would have run too.
        awaitDone(save(nextDay(), "NEGATIVE").eventId());
        assertThat(storedRows(day)).isEmpty();
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM rollup_build_progress
                         WHERE department_id = :department AND test_definition_id = :test AND day = :day
                        """)
                        .param("department", SEROLOGY)
                        .param("test", dengue)
                        .param("day", day)
                        .query(Long.class)
                        .single())
                .as("the key was never recomputed")
                .isZero();
    }

    /**
     * Both deliveries of one publication are in flight together: the original waits on the key's lock while the real
     * recovery resubmits it, and the second delivery waits behind it. The lock's release is the latch.
     */
    @Test
    void aResubmissionOverlappingTheOriginalDeliveryCountsTheResultOnce() throws Exception {
        LocalDate day = nextDay();
        long versionBefore = version(SEROLOGY);
        Saved saved;
        RollupKey key = new RollupKey(SEROLOGY, dengue(), day);
        try (HeldLock original = HeldLock.on(key.lockName(), this)) {
            saved = save(day, "POSITIVE");
            UUID eventId = saved.eventId();
            awaitKeyWaiters(key, 1);
            await().atMost(WAIT)
                    .untilAsserted(() -> assertThat(publicationStatus(eventId)).isEqualTo("PROCESSING"));
            jdbc.sql("""
                            UPDATE event_publication SET publication_date = publication_date - interval '3 minutes'
                             WHERE strpos(serialized_event, :id) > 0
                            """).param("id", eventId.toString()).update();

            maintenance.recover();

            assertThat(attempts(eventId)).as("resubmitted while still running").isEqualTo(2);
            awaitKeyWaiters(key, 2);
            assertThat(status(eventId)).isEqualTo("PENDING");
            assertThat(storedRows(day)).isEmpty();
        }

        awaitDone(saved.eventId());
        awaitPublicationCompleted(saved.eventId());
        await().atMost(WAIT).until(() -> version(SEROLOGY) >= versionBefore + 2);
        assertThat(storedRows(day)).isNotEmpty().isEqualTo(rawRows(day));
        assertThat(single(day).total()).as("counted once").isEqualTo(1);

        maintenance.recover();

        assertThat(attempts(saved.eventId()))
                .as("a completed publication is not delivered again")
                .isEqualTo(2);
    }

    @Test
    void aRefusedDuplicateSaveLeavesNoConfirmation() throws Exception {
        String accession = accession(nextDay());
        Map<String, Object> body = dengueBody(accession, "POSITIVE");
        enterResult(SEROLOGY_ENTRY, body);
        long before = jdbc.sql("SELECT count(*) FROM projection_ack")
                .query(Long.class)
                .single();

        MvcResult duplicate = postAs(SEROLOGY_ENTRY, RESULTS, body);

        assertThat(duplicate.getResponse().getStatus()).isEqualTo(409);
        assertThat(jdbc.sql("SELECT count(*) FROM projection_ack")
                        .query(Long.class)
                        .single())
                .isEqualTo(before);
    }

    // ---- helpers ----

    /** One stored rollup row, without its sums. */
    private record Row(int total, int positive) {}

    private record Saved(UUID eventId, UUID resultId) {}

    /** Holds an advisory lock in an open transaction on a connection of its own until closed. */
    private static final class HeldLock implements AutoCloseable {

        private final CountDownLatch release = new CountDownLatch(1);
        private final ExecutorService thread = Executors.newSingleThreadExecutor();
        private final Future<?> holder;

        private HeldLock(String lockName, RollupListenerIT test) throws InterruptedException {
            CountDownLatch held = new CountDownLatch(1);
            holder = thread.submit(() -> new TransactionTemplate(test.transactionManager)
                    .executeWithoutResult(status -> {
                        test.jdbc
                                .sql("SELECT pg_advisory_xact_lock(hashtextextended(:lockName, 0))")
                                .param("lockName", lockName)
                                .query(rs -> {});
                        held.countDown();
                        awaitLatch(release);
                    }));
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();
        }

        static HeldLock on(String lockName, RollupListenerIT test) throws InterruptedException {
            return new HeldLock(lockName, test);
        }

        @Override
        public void close() throws Exception {
            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
            thread.shutdownNow();
        }
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(60, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch not released in time");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting");
        }
    }

    /** A day of its own for each test, far from the days other test classes use. */
    private static LocalDate nextDay() {
        return LocalDate.parse("2024-01-01").plusDays(NEXT_DAY.getAndIncrement());
    }

    private static Instant noon(LocalDate day) {
        return day.atTime(12, 0).atZone(GUYANA).toInstant();
    }

    private String accession(LocalDate day) throws Exception {
        Map<String, Object> sample = sampleBody("serology");
        sample.put("receivedAt", noon(day).toString());
        sample.put("collectedAt", noon(day).minusSeconds(3600).toString());
        return registerSample(SEROLOGY_ENTRY, sample).get("accessionNo").asString();
    }

    private Map<String, Object> dengueBody(String accession, String interpretation) {
        return resultBody(
                "serology",
                accession,
                "dengue_igm",
                1,
                Map.of("result", interpretation, "od_value", 1.284, "kit_lot", "DIGM-2611"));
    }

    private Saved save(LocalDate day, String interpretation) throws Exception {
        JsonNode entered = enterResult(SEROLOGY_ENTRY, dengueBody(accession(day), interpretation));
        return new Saved(
                UUID.fromString(entered.get("eventId").asString()),
                UUID.fromString(entered.get("id").asString()));
    }

    private ResultRecorded event(UUID eventId, UUID department, UUID test, Instant receivedAt) {
        return new ResultRecorded(
                eventId,
                UUID.randomUUID(),
                department,
                test,
                UUID.randomUUID(),
                1,
                List.of(),
                receivedAt,
                userId(ADMIN),
                receivedAt);
    }

    private String status(UUID eventId) throws Exception {
        MvcResult response = getAs(SEROLOGY_ENTRY, "/api/v1/projections/" + eventId);
        assertThat(response.getResponse().getStatus()).isEqualTo(200);
        return json(response).get("status").asString();
    }

    private long acknowledgements(UUID eventId) {
        return jdbc.sql("SELECT count(*) FROM projection_ack WHERE event_id = :id")
                .param("id", eventId)
                .query(Long.class)
                .single();
    }

    private long publications(UUID eventId) {
        return jdbc.sql("SELECT count(*) FROM event_publication WHERE strpos(serialized_event, :id) > 0")
                .param("id", eventId.toString())
                .query(Long.class)
                .single();
    }

    private String publicationStatus(UUID eventId) {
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

    private void awaitDone(UUID eventId) {
        await().atMost(WAIT).untilAsserted(() -> assertThat(status(eventId)).isEqualTo("DONE"));
    }

    private void awaitPublicationCompleted(UUID eventId) {
        await().atMost(WAIT)
                .until(() -> jdbc.sql("""
                                SELECT count(*) FROM event_publication
                                 WHERE strpos(serialized_event, :id) > 0 AND completion_date IS NOT NULL
                                """)
                                .param("id", eventId.toString())
                                .query(Long.class)
                                .single()
                        == 1);
    }

    /** Waits until at least {@code waiters} sessions queue on the key's own lock (never a global count: LockWaits). */
    private void awaitKeyWaiters(RollupKey key, int waiters) {
        LockWaits.awaitAdvisoryWaiters(jdbc, key.lockName(), waiters, WAIT);
    }

    /**
     * Waits until the listener and the full rebuild both queue. Each waits on the key's lock or on the invalidation
     * lock, whichever the other one holds: the rebuild's exclusive invalidation lock waits on the listener's shared one,
     * or the listener waits behind it and the rebuild then waits on the key. At least one waits on the key (no other
     * test uses this day), and the invalidation lock has waiters only while an exclusive request (this rebuild) queues.
     *
     * <p>Assumes no other full rebuild is in flight: another rebuild queued on the invalidation lock would count towards
     * the second waiter and could end the wait before this test's rebuild has queued. The caller therefore waits for
     * {@code builds::isReady} before it takes the held lock and requests its rebuild.
     */
    private void awaitListenerAndRebuildQueued(RollupKey key) {
        await().atMost(WAIT).until(() -> {
            long onKey = LockWaits.advisoryWaiters(jdbc, key.lockName());
            long onInvalidation = LockWaits.advisoryWaiters(jdbc, RollupJdbc.INVALIDATION_LOCK_NAME);
            return onKey >= 1 && onKey + onInvalidation >= 2;
        });
    }

    private Instant completedAt(UUID eventId) {
        return jdbc.sql("SELECT completed_at FROM projection_ack WHERE event_id = :id")
                .param("id", eventId)
                .query(java.time.OffsetDateTime.class)
                .single()
                .toInstant();
    }

    private long version(UUID department) {
        return jdbc.sql("SELECT coalesce(max(version), 0) FROM rollup_version WHERE department_id = :department")
                .param("department", department)
                .query(Long.class)
                .single();
    }

    private int cachedVolume(String parameters, LocalDate day, AtomicInteger loads) {
        return AccessContextHolder.callInSystemScope(
                "integration-test",
                () -> cache.get("results.volume", parameters, Set.of(SEROLOGY), () -> {
                    loads.incrementAndGet();
                    return single(day).total();
                }));
    }

    private Row single(LocalDate day) {
        return jdbc.sql("""
                        SELECT total_count, positive_count FROM daily_result_stats
                         WHERE department_id = :department AND test_definition_id = :test AND day = :day
                        """)
                .param("department", SEROLOGY)
                .param("test", dengue())
                .param("day", day)
                .query((rs, row) -> new Row(rs.getInt("total_count"), rs.getInt("positive_count")))
                .single();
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
        return testId(SEROLOGY, "dengue_igm");
    }

    private UUID glucose() {
        return testId(HAEM_CHEM, "glucose");
    }

    private UUID testId(UUID department, String code) {
        return jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = :code")
                .param("department", department)
                .param("code", code)
                .query(UUID.class)
                .single();
    }
}
