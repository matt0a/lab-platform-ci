package gy.gov.moh.nphrl.labplatform.alerts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.CreateHooks;
import gy.gov.moh.nphrl.labplatform.LockWaits;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.results.ResistancePhenotypesRecorded;
import gy.gov.moh.nphrl.labplatform.results.ResultRecorded;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * The CRE alert end to end (plan S3b.11, D73; acceptance rows 1 to 9 and 23): cultures saved through the real result
 * API, the production listener, the event publication registry and its resubmission. Recipients are computed from the
 * database at the time of each test, because other tests of the shared database add users; the cases that matter are
 * asserted by name. Every registry helper filters by {@link #CRE_ALERT_LISTENER}. Synthetic data only: coded patients,
 * standard organism and phenotype codes, an illustrative facility.
 */
class CreAlertsIT extends AlertsSupport {

    private static final String SUBJECT = "CRE detected in a culture: Microbiology";

    @Autowired
    private CreAlertHandler handler;

    @Autowired
    private CreateHooks.Hook hook;

    @Autowired
    private EntityManager entityManager;

    @AfterEach
    void disarm() {
        emails.reset();
        hook.disarm();
    }

    // ---- which cultures alert (rows 1 to 3) ----

    @Test
    void aCreCultureGivesOneResultAlertAndOneNotificationPerRecipient() throws Exception {
        UUID result = enterCulture(MICRO_ENTRY, isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE")));

        assertThat(awaitCreDeliveries(result)).isOne();
        List<UUID> to = expectedRestrictedRecipients(MICRO);
        assertThat(to).contains(userId(MICRO_HEAD), userId(DIRECTOR));
        assertThat(resultAlertRules(result)).containsExactly("CRE");
        Map<String, Object> alert =
                jdbc.sql("""
                        SELECT department_id, subject_type, qc_run_id, result_id, is_synthetic
                          FROM alert_event WHERE result_id = :result
                        """).param("result", result).query().singleRow();
        assertThat(alert.get("department_id")).isEqualTo(MICRO);
        assertThat(alert.get("subject_type")).isEqualTo("RESULT");
        assertThat(alert.get("qc_run_id")).isNull();
        assertThat(alert.get("result_id")).isEqualTo(result);
        assertThat(alert.get("is_synthetic")).as("the result's flag").isEqualTo(true);
        assertThat(resultNotificationRecipients(result)).containsExactlyElementsOf(to);
        drainEmailJobs(); // M2.10: the emails are jobs; one complete drain after the delivery completed
        assertThat(resultEmails(result, emails.sent()))
                .as("one email per new notification, after the commit")
                .hasSize(to.size())
                .allSatisfy(email -> {
                    assertThat(email.subject()).isEqualTo(SUBJECT);
                    assertThat(email.body())
                            .startsWith("Microbiology: a culture entered on ")
                            .endsWith(" (Guyana time) has an isolate recorded with CRE (carbapenemase or carbapenem"
                                    + " resistance). Review it on the alerts page.");
                });
    }

    @Test
    void twoCreIsolatesGiveOneAlertAndCreWithEsblGivesTheCreAlertOnly() throws Exception {
        UUID both = enterCulture(
                MICRO_ENTRY,
                isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE")),
                isolate("ESCHERICHIA_COLI", true, List.of("CRE")));
        UUID mixed = enterCulture(
                MICRO_ENTRY,
                isolate("ESCHERICHIA_COLI", true, List.of("ESBL")),
                isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE")));

        List<UUID> to = expectedRestrictedRecipients(MICRO);
        for (UUID result : List.of(both, mixed)) {
            assertThat(awaitCreDeliveries(result)).as("one publication").isOne();
            assertThat(resultAlertRules(result)).containsExactly("CRE");
            assertThat(resultNotificationRecipients(result)).containsExactlyElementsOf(to);
            drainEmailJobs(); // M2.10: after this result's delivery completed (a drain finding nothing is harmless)
            assertThat(resultEmails(result, emails.attempted())).hasSize(to.size());
        }
        assertThat(storedCreEvent(both).phenotypes()).containsExactly("CRE");
        assertThat(storedCreEvent(mixed).phenotypes()).containsExactly("CRE", "ESBL");
    }

    @Test
    void otherPhenotypesNoIsolatesAndAnIncompleteScreenRaiseNothing() throws Exception {
        UUID esbl = enterCulture(MICRO_ENTRY, isolate("ESCHERICHIA_COLI", true, List.of("ESBL")));
        UUID mrsa = enterCulture(MICRO_ENTRY, isolate("STAPHYLOCOCCUS_AUREUS", true, List.of("MRSA")));
        for (UUID result : List.of(esbl, mrsa)) {
            assertThat(awaitCreDeliveries(result))
                    .as("the phenotypes were published and the delivery completed")
                    .isOne();
            assertThat(resultAlertRules(result)).isEmpty();
            assertThat(resultNotificationRecipients(result)).isEmpty();
        }

        Map<String, Object> noGrowth = new java.util.LinkedHashMap<>();
        noGrowth.put("specimen", "URINE");
        noGrowth.put("category", "NO_GROWTH");
        UUID withoutIsolates =
                UUID.fromString(enterResult(MICRO_ENTRY, cultureBody(microAccession(MICRO_ENTRY), noGrowth))
                        .get("id")
                        .asString());
        UUID incompleteScreen = enterCulture(MICRO_ENTRY, isolate("KLEBSIELLA_PNEUMONIAE", false, null));
        UUID glucose = UUID.fromString(enterResult(
                        HAEM_CHEM_ENTRY,
                        resultBody(
                                "haem-chem",
                                newAccession(HAEM_CHEM_ENTRY, "haem-chem"),
                                "glucose",
                                1,
                                Map.of("value", 5.2)))
                .get("id")
                .asString());
        UUID hiv = UUID.fromString(enterResult(
                        SEROLOGY_ENTRY,
                        resultBody(
                                "serology",
                                newAccession(SEROLOGY_ENTRY, "serology"),
                                "hiv_rapid",
                                1,
                                Map.of("result", "NEGATIVE", "kit_lot", "HIVR-2611")))
                .get("id")
                .asString());
        // The publication is written in the entry transaction, so after the 201 its absence is final.
        for (UUID result : List.of(withoutIsolates, incompleteScreen, glucose, hiv)) {
            assertThat(crePublications(result, "true"))
                    .as("no ResistancePhenotypesRecorded for this result")
                    .isZero();
            assertThat(resultAlertRules(result)).isEmpty();
        }
        assertThat(jdbc.sql("SELECT count(*) FROM event_publication WHERE strpos(serialized_event, :id) > 0")
                        .param("id", glucose.toString())
                        .query(Long.class)
                        .single())
                .as("the glucose result's ResultRecorded was published (the filter is the listener, not the id)")
                .isPositive();
    }

    // ---- recipients (row 4) ----

    @Test
    void recipientsAreTheMicrobiologyHeadsAndTheDirectorNeverTheAdminOrOtherDepartments() throws Exception {
        String secondHead = testUser("micro.head", Map.of(MICRO, List.of("LAB_HEAD")));
        String disabledHead = testUser("micro.head", Map.of(MICRO, List.of("LAB_HEAD")));
        String mixedAdmin = testUser("admin", Map.of(MICRO, List.of("DATA_ENTRY")));
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, NULL, r.id, r.all_departments FROM role r WHERE r.code = 'ADMIN'
                        """)
                .param("id", UUID.randomUUID())
                .param("user", userId(mixedAdmin))
                .update();
        jdbc.sql("UPDATE app_user SET enabled = false WHERE username = :username")
                .param("username", disabledHead)
                .update();
        identityLookup.evictAll();
        try {
            UUID result = enterCulture(MICRO_ENTRY, isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE")));
            awaitCreDeliveries(result);

            assertThat(resultNotifiedLogins(result))
                    .as("two Microbiology lab heads and the Director")
                    .contains(MICRO_HEAD, secondHead, DIRECTOR)
                    .doesNotContain(disabledHead, HAEM_CHEM_HEAD, SEROLOGY_HEAD, ADMIN, MICRO_ENTRY, mixedAdmin)
                    .doesNotHaveDuplicates();
            assertThat(resultNotificationRecipients(result))
                    .containsExactlyElementsOf(expectedRestrictedRecipients(MICRO));
            for (String user : List.of(ADMIN, mixedAdmin)) {
                assertThat(resultsListed(user)).as("%s does not list it", user).doesNotContain(result.toString());
                assertThat(openCount(user))
                        .as("%s's open count has no Microbiology notification", user)
                        .isEqualTo(openNotificationsOutsideMicro(user));
            }

            UUID byTheHead = enterCulture(MICRO_HEAD, isolate("ESCHERICHIA_COLI", true, List.of("CRE")));
            awaitCreDeliveries(byTheHead);
            assertThat(resultNotifiedLogins(byTheHead))
                    .as("no self-exclusion: the head who entered it is notified too")
                    .contains(MICRO_HEAD, DIRECTOR);
        } finally {
            // Later tests of the shared database compute their recipients again; keep them to the seeded accounts.
            jdbc.sql("UPDATE app_user SET enabled = false WHERE username IN (:names)")
                    .param("names", List.of(secondHead, mixedAdmin))
                    .update();
            identityLookup.evictAll();
        }
    }

    @Test
    void withNoEnabledRecipientTheAlertIsWrittenWithoutNotificationsAndTheDeliveryCompletes() throws Exception {
        List<UUID> disabled =
                jdbc.sql("""
                        SELECT DISTINCT u.id FROM app_user u
                          JOIN user_department_role g ON g.user_id = u.id
                          JOIN role r ON r.id = g.role_id
                         WHERE u.enabled
                           AND ((r.code = 'LAB_HEAD' AND g.department_id = :micro) OR r.code = 'DIRECTOR')
                        """).param("micro", MICRO).query(UUID.class).list();
        assertThat(disabled).contains(userId(MICRO_HEAD), userId(DIRECTOR));
        UUID result;
        String accession = microAccession(MICRO_ENTRY);
        try {
            jdbc.sql("UPDATE app_user SET enabled = false WHERE id IN (:ids)")
                    .param("ids", disabled)
                    .update();
            identityLookup.evictAll();
            assertThat(expectedRestrictedRecipients(MICRO)).isEmpty();
            JsonNode saved = enterResult(
                    MICRO_ENTRY,
                    cultureBody(accession, culture("BLOOD", isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE")))));
            result = UUID.fromString(saved.get("id").asString());
            assertThat(awaitCreDeliveries(result)).isOne();
        } finally {
            jdbc.sql("UPDATE app_user SET enabled = true WHERE id IN (:ids)")
                    .param("ids", disabled)
                    .update();
            identityLookup.evictAll();
        }
        assertThat(resultAlertRules(result)).containsExactly("CRE");
        assertThat(resultNotificationRecipients(result)).isEmpty();
        drainEmailJobs(); // M2.10: after the delivery completed
        assertThat(resultEmails(result, emails.attempted())).isEmpty();
        assertThat(creCompleted(result)).isTrue();
    }

    // ---- replay, retries and duplicates (row 5) ----

    @Test
    void aReplayedKeyConcurrentRetriesAndASecondCultureForTheSampleAddNothing() throws Exception {
        String accession = microAccession(MICRO_ENTRY);
        Map<String, Object> body = cultureBody(
                accession, culture("BLOOD", isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE", "ESBL"))));
        String token = tokenFor(MICRO_ENTRY);
        String key = issueKeyWithToken(token, "result", "micro");
        UUID result;
        try {
            List<MvcResult> both = concurrently(token, body, key);
            assertThat(both)
                    .allSatisfy(response -> assertThat(response.getResponse().getStatus())
                            .as(response.getResponse().getContentAsString())
                            .isEqualTo(201));
            result = UUID.fromString(json(both.get(0)).get("id").asString());
            assertThat(json(both.get(1)).get("id").asString()).isEqualTo(result.toString());
            assertThat(awaitCreDeliveries(result))
                    .as("concurrent retries publish once")
                    .isOne();
            List<UUID> to = expectedRestrictedRecipients(MICRO);
            assertThat(resultAlertRules(result)).containsExactly("CRE");
            assertThat(resultNotificationRecipients(result)).containsExactlyElementsOf(to);
            drainEmailJobs(); // M2.10: after the delivery completed
            assertThat(resultEmails(result, emails.attempted())).hasSize(to.size());

            MvcResult replay = postWithTokenAndKey(token, RESULTS, body, key);
            assertThat(replay.getResponse().getStatus()).isEqualTo(201);
            assertThat(json(replay).get("id").asString()).isEqualTo(result.toString());
            assertThat(crePublications(result, "true"))
                    .as("a replay publishes nothing")
                    .isOne();
        } finally {
            settle(token, key);
        }
        long publications = allCrePublications();
        List<UUID> recipients = resultNotificationRecipients(result);
        // M2.10: a complete drain and nothing pending before the baseline (the earlier sends stay as DONE rows).
        drainEmailJobs();
        assertNothingPending();
        int emailsBefore = emails.attempted().size();

        MvcResult second = postAs(
                MICRO_ENTRY,
                RESULTS,
                cultureBody(accession, culture("BLOOD", isolate("ESCHERICHIA_COLI", true, List.of("CRE")))));

        assertThat(second.getResponse().getStatus()).isEqualTo(409);
        assertThat(allCrePublications())
                .as("no publication for the refused culture")
                .isEqualTo(publications);
        assertThat(resultAlertRules(result)).containsExactly("CRE");
        assertThat(resultNotificationRecipients(result)).isEqualTo(recipients);
        // M2.10: a complete drain before the comparison, so a wrongly enqueued email would be counted.
        drainEmailJobs();
        assertNothingPending();
        assertThat(emails.attempted()).hasSize(emailsBefore);
    }

    // ---- rollback (row 6) ----

    /**
     * The hook is armed after the sample is registered, so it fires on the culture's {@code ResultRecorded}, inside the
     * entry transaction (where a {@code JdbcClient} read joins the transaction and, after a flush of the persistence
     * context that holds the JPA registry's row, sees its uncommitted rows). It only records, then throws the injected
     * failure; every assertion runs after the request.
     */
    @Test
    void aFailureInTheEntryTransactionLeavesNoPublicationAlertOrNotification() throws Exception {
        String accession = microAccession(MICRO_ENTRY);
        AtomicInteger runs = new AtomicInteger();
        AtomicReference<Class<?>> eventClass = new AtomicReference<>();
        AtomicReference<UUID> resultId = new AtomicReference<>();
        AtomicLong publicationsInside = new AtomicLong(-1);
        IllegalStateException injected = new IllegalStateException("injected failure after the writes (test only)");
        hook.armOnce(event -> {
            runs.incrementAndGet();
            eventClass.set(event.getClass());
            if (event instanceof ResultRecorded recorded) {
                resultId.set(recorded.resultId());
                // The registry is the JPA one: its row is in the persistence context until a flush.
                entityManager.flush();
                publicationsInside.set(crePublications(recorded.resultId(), "true"));
            }
            throw injected;
        });
        long publicationsBefore = allCrePublications();
        drainEmailJobs(); // M2.10: before the baseline
        assertNothingPending();
        int emailsBefore = emails.attempted().size();

        Throwable failure = catchThrowable(() -> postAs(
                MICRO_ENTRY,
                RESULTS,
                cultureBody(
                        accession,
                        culture(
                                "BLOOD",
                                isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE")),
                                isolate("ESCHERICHIA_COLI", true, List.of("CRE"))))));

        assertThat(runs.get()).as("the hook ran once").isOne();
        assertThat(eventClass.get()).isEqualTo(ResultRecorded.class);
        assertThat(publicationsInside.get())
                .as("the CRE publication existed in the entry transaction")
                .isOne();
        assertThat(failure).isNotNull();
        assertThat(rootCause(failure)).isSameAs(injected);
        UUID result = resultId.get();
        assertThat(jdbc.sql("SELECT count(*) FROM result WHERE id = :id")
                        .param("id", result)
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM result_isolate WHERE result_id = :id")
                        .param("id", result)
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(crePublications(result, "true")).isZero();
        assertThat(allCrePublications()).isEqualTo(publicationsBefore);
        assertThat(resultAlertRules(result)).isEmpty();
        assertThat(resultNotificationRecipients(result)).isEmpty();
        drainEmailJobs(); // M2.10: before the comparison
        assertNothingPending();
        assertThat(emails.attempted()).hasSize(emailsBefore);
    }

    // ---- restart and redelivery (row 7) ----

    /**
     * A failure injected mid fan-out (a test-only trigger refuses the last recipient's notification of this culture's
     * alert) rolls the whole handler back and the publication is FAILED. Once the cause is gone, the registry's
     * resubmission completes it exactly once; a further resubmission, a republish of the same event, the same event
     * delivered twice at once and a direct replay add nothing.
     */
    @Test
    void aFailureMidFanOutRollsBackAndTheRegistryResubmissionCompletesItOnce() throws Exception {
        List<UUID> to = expectedRestrictedRecipients(MICRO);
        assertThat(to)
                .as("the failure comes after at least one written notification")
                .hasSizeGreaterThanOrEqualTo(2);
        UUID last = to.getLast();
        Map<String, Object> sample = sampleBody("micro");
        sample.put("facilityCode", "NARH");
        JsonNode registered = registerSample(MICRO_ENTRY, sample);
        UUID sampleId = UUID.fromString(registered.get("id").asString());
        String suffix = installNotificationFailure(last, sampleId);
        UUID result;
        try {
            JsonNode saved = enterResult(
                    MICRO_ENTRY,
                    cultureBody(
                            registered.get("accessionNo").asString(),
                            culture("BLOOD", isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE")))));
            result = UUID.fromString(saved.get("id").asString());
            await().atMost(WAIT).until(() -> "FAILED".equals(creStatus(result)));
        } finally {
            dropNotificationFailure(suffix);
        }
        assertThat(resultAlertRules(result))
                .as("the alert rolled back with its notifications")
                .isEmpty();
        assertThat(resultNotificationRecipients(result)).isEmpty();
        // M2.10: after the failed fan-out; the rolled-back transaction enqueued nothing, so nothing is attempted.
        drainEmailJobs();
        assertNothingPending();
        assertThat(resultEmails(result, emails.attempted())).isEmpty();

        ageCre(result, Duration.ofMinutes(3));
        resubmitCreOlderThanTwoMinutes(result);

        await().atMost(WAIT).until(() -> creCompleted(result));
        assertThat(creAttempts(result)).as("delivered once more").isEqualTo(2);
        assertThat(resultAlertRules(result)).containsExactly("CRE");
        assertThat(resultNotificationRecipients(result)).containsExactlyElementsOf(to);
        drainEmailJobs(); // M2.10: after the resubmission completed
        assertNothingPending();
        assertThat(resultEmails(result, emails.attempted())).hasSize(to.size());

        // Restart and replay: a further resubmission finds nothing; the same event published again adds nothing.
        ResistancePhenotypesRecorded event = storedCreEvent(result);
        resubmitCreOlderThanTwoMinutes(result);
        publish(event);
        assertThat(awaitCreDeliveries(result)).isEqualTo(2);
        assertThat(creAttempts(result)).isEqualTo(2);
        List<AlertEmail> concurrent = deliverTwiceAtOnce(event);
        assertThat(concurrent)
                .as("the same event delivered twice at once creates nothing")
                .isEmpty();
        List<AlertEmail> replayed = AccessContextHolder.callInDepartmentTask(
                MICRO, CreAlertListener.SCOPE_REASON, CreAlertHandler.TASK_PERMISSIONS, () -> handler.raise(event));
        assertThat(replayed).as("a direct replay creates nothing").isEmpty();
        assertThat(resultAlertRules(result)).containsExactly("CRE");
        assertThat(resultNotificationRecipients(result)).containsExactlyElementsOf(to);
        // M2.10: after the further resubmission, the republish, the double delivery and the direct replay.
        drainEmailJobs();
        assertNothingPending();
        assertThat(resultEmails(result, emails.attempted())).hasSize(to.size());
    }

    /**
     * The same event delivered twice at the same time on a result that has no alert yet: both handlers are held at the
     * alert insert (the result's row is locked, so the foreign key check waits), then released together. One alert,
     * one notification each, and every notification created by exactly one of the two.
     */
    @Test
    void theSameEventDeliveredTwiceConcurrentlyGivesOneAlertAndOneNotificationEach() throws Exception {
        UUID result = departmentRows(MICRO).resultId();
        ResistancePhenotypesRecorded event = creEvent(result);
        CyclicBarrier start = new CyclicBarrier(2);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        List<Future<List<AlertEmail>>> deliveries = new ArrayList<>();
        try (java.sql.Connection held = holdLock("SELECT id FROM result WHERE id = ? FOR UPDATE", result)) {
            for (int i = 0; i < 2; i++) {
                deliveries.add(threads.submit(() -> {
                    start.await(30, TimeUnit.SECONDS);
                    return AccessContextHolder.callInDepartmentTask(
                            MICRO,
                            CreAlertListener.SCOPE_REASON,
                            CreAlertHandler.TASK_PERMISSIONS,
                            () -> handler.raise(event));
                }));
            }
            LockWaits.awaitBlockedBy(jdbc, held, "%INSERT INTO alert_event%", 2, Duration.ofSeconds(30));
            held.rollback();
        } finally {
            threads.shutdown();
        }
        List<AlertEmail> created = new ArrayList<>();
        for (Future<List<AlertEmail>> delivery : deliveries) {
            created.addAll(delivery.get(60, TimeUnit.SECONDS));
        }
        threads.awaitTermination(30, TimeUnit.SECONDS);

        List<UUID> to = expectedRestrictedRecipients(MICRO);
        assertThat(resultAlertRules(result)).containsExactly("CRE");
        assertThat(resultNotificationRecipients(result)).containsExactlyElementsOf(to);
        assertThat(created)
                .as("each notification was created by exactly one delivery")
                .extracting(AlertEmail::notificationId)
                .doesNotHaveDuplicates()
                .hasSize(to.size());
    }

    // ---- scope (row 8) ----

    @Test
    void theHandlerRunsOnlyInTheEventDepartmentsAlertTask() {
        UUID result = departmentRows(MICRO).resultId();
        ResistancePhenotypesRecorded event = creEvent(result);

        assertThatThrownBy(() -> handler.raise(event)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AccessContextHolder.runInDepartmentTask(
                        HAEM_CHEM,
                        CreAlertListener.SCOPE_REASON,
                        CreAlertHandler.TASK_PERMISSIONS,
                        () -> handler.raise(event)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> AccessContextHolder.runInSystemScope("integration-test", () -> handler.raise(event)))
                .isInstanceOf(AccessDeniedException.class);
        try (AccessContextHolder.OpenScope user = AccessContextHolder.openUserScope(accessContextOf(MICRO_HEAD))) {
            assertThatThrownBy(() -> handler.raise(event)).isInstanceOf(AccessDeniedException.class);
        }
        assertThat(AccessContextHolder.current()).isEmpty();
        assertThat(resultAlertRules(result)).isEmpty();
    }

    /**
     * Privacy review of S3b.11: an event that names Microbiology but carries a Haem/Chem result id. The Microbiology
     * task cannot see that result (department filter), so the handler raises nothing; through the production listener
     * the delivery completes with no alert and no notification.
     */
    @Test
    void anEventWithAResultOfAnotherDepartmentRaisesNothingAndTheDeliveryCompletes() {
        UUID foreign = departmentRows(HAEM_CHEM).resultId();
        ResistancePhenotypesRecorded event = creEvent(foreign);
        drainEmailJobs(); // M2.10: before the baseline
        assertNothingPending();
        int emailsBefore = emails.attempted().size();

        List<AlertEmail> direct = AccessContextHolder.callInDepartmentTask(
                MICRO, CreAlertListener.SCOPE_REASON, CreAlertHandler.TASK_PERMISSIONS, () -> handler.raise(event));
        assertThat(direct).isEmpty();

        publish(event);

        assertThat(awaitCreDeliveries(foreign)).as("the delivery completed").isOne();
        assertThat(creAttempts(foreign)).isOne();
        assertThat(jdbc.sql("SELECT count(*) FROM alert_event WHERE result_id = :result")
                        .param("result", foreign)
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(resultNotificationRecipients(foreign)).isEmpty();
        drainEmailJobs(); // M2.10: before the comparison
        assertNothingPending();
        assertThat(emails.attempted()).hasSize(emailsBefore);
    }

    // ---- sender failure (row 9) ----

    @Test
    void aFailingSenderLeavesTheNotificationsAndIsNotRepeated() throws Exception {
        assertNothingPending(); // M2.10: before arming the failure
        emails.failWhen(email -> email.subject().equals(SUBJECT));

        UUID result = enterCulture(MICRO_ENTRY, isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE")));

        assertThat(awaitCreDeliveries(result)).isOne();
        List<UUID> to = expectedRestrictedRecipients(MICRO);
        assertThat(resultNotificationRecipients(result))
                .as("persisted notifications")
                .containsExactlyElementsOf(to);
        // M2.10: one complete drain at the fixed queue time makes one attempt per job; each failed job is a retry.
        drainEmailJobs();
        assertDeferredRetriesOnly(resultNotificationIds(result));
        assertThat(resultEmails(result, emails.attempted()))
                .as("emails attempted")
                .hasSize(to.size());
        assertThat(resultEmails(result, emails.sent())).as("emails logged").isEmpty();
        assertThat(creAttempts(result))
                .as("the delivery completed once: a failing sender does not make it repeat")
                .isOne();
    }

    // ---- event identity (row 23) ----

    @Test
    void theTwoEventsOfOneSaveHaveDifferentVersion7Ids() throws Exception {
        JsonNode saved = enterResult(
                MICRO_ENTRY,
                cultureBody(
                        microAccession(MICRO_ENTRY),
                        culture("BLOOD", isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE")))));
        UUID result = UUID.fromString(saved.get("id").asString());
        UUID recordedEventId = UUID.fromString(saved.get("eventId").asString());

        awaitCreDeliveries(result);
        ResistancePhenotypesRecorded stored = storedCreEvent(result);

        assertThat(stored.resultId()).isEqualTo(result);
        assertThat(stored.departmentId()).isEqualTo(MICRO);
        assertThat(stored.eventId()).isNotEqualTo(recordedEventId);
        assertThat(stored.eventId().version()).isEqualTo(7);
        assertThat(recordedEventId.version()).isEqualTo(7);
        assertThat(crePublications(recordedEventId, "true"))
                .as("the registry helpers count only the CRE listener's rows")
                .isZero();
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM event_publication
                         WHERE strpos(serialized_event, :result) > 0 AND listener_id <> :listener
                        """)
                        .param("result", result.toString())
                        .param("listener", CRE_ALERT_LISTENER)
                        .query(Long.class)
                        .single())
                .as("the same save's ResultRecorded publications exist and are not counted")
                .isPositive();
    }

    // ---- helpers ----

    private static ResistancePhenotypesRecorded creEvent(UUID resultId) {
        return new ResistancePhenotypesRecorded(
                UuidV7.next(),
                resultId,
                MICRO,
                UUID.randomUUID(),
                List.of("CRE"),
                Instant.parse("2026-11-22T14:15:00Z"));
    }

    private List<AlertEmail> deliverTwiceAtOnce(ResistancePhenotypesRecorded event) throws Exception {
        CyclicBarrier start = new CyclicBarrier(2);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            List<Future<List<AlertEmail>>> deliveries = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                deliveries.add(threads.submit(() -> {
                    start.await(30, TimeUnit.SECONDS);
                    return AccessContextHolder.callInDepartmentTask(
                            MICRO,
                            CreAlertListener.SCOPE_REASON,
                            CreAlertHandler.TASK_PERMISSIONS,
                            () -> handler.raise(event));
                }));
            }
            List<AlertEmail> created = new ArrayList<>();
            for (Future<List<AlertEmail>> delivery : deliveries) {
                created.addAll(delivery.get(60, TimeUnit.SECONDS));
            }
            return created;
        } finally {
            threads.shutdownNow();
        }
    }

    /** The result ids of every notification in the user's list (all states, first page). */
    private List<String> resultsListed(String username) throws Exception {
        List<String> listed = new ArrayList<>();
        notificationsOfUser(username, "?state=all").get("items").forEach(item -> {
            JsonNode id = item.path("subject").path("resultId");
            listed.add(id.isString() ? id.stringValue() : "");
        });
        return listed;
    }

    private long openCount(String username) throws Exception {
        MvcResult result = getAs(username, NOTIFICATIONS + "/summary");
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        return json(result).get("open").asLong();
    }

    private long openNotificationsOutsideMicro(String username) {
        return jdbc.sql("""
                        SELECT count(*) FROM notification n
                          JOIN department d ON d.id = n.department_id
                         WHERE n.recipient_user_id = :user AND n.acknowledged_at IS NULL AND NOT d.restricted
                        """).param("user", userId(username)).query(Long.class).single();
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause;
    }

    /**
     * The same request twice with the same key: the first pauses inside its transaction (after the result, its
     * isolates, both publications and the audit row were written) until the second waits on the key's operation row,
     * then both finish.
     */
    private List<MvcResult> concurrently(String token, Object body, String key) throws Exception {
        CountDownLatch firstInside = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        hook.armOnce(event -> {
            firstInside.countDown();
            try {
                releaseFirst.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<MvcResult> first = threads.submit(() -> postWithTokenAndKey(token, RESULTS, body, key));
            assertThat(firstInside.await(30, TimeUnit.SECONDS)).isTrue();
            Future<MvcResult> second = threads.submit(() -> postWithTokenAndKey(token, RESULTS, body, key));
            awaitBlockedOn(OPERATION_ROW_LOCK);
            releaseFirst.countDown();
            return List.of(first.get(60, TimeUnit.SECONDS), second.get(60, TimeUnit.SECONDS));
        } finally {
            releaseFirst.countDown();
            threads.shutdownNow();
        }
    }
}
