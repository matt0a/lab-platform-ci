package gy.gov.moh.nphrl.labplatform.alerts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.OffsetPagingRejection;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * The notifications API (plan S3.3): own notifications only, within the departments where the caller holds
 * {@code ALERT_READ}; typed subjects; the open count; acknowledgement by the recipient only (else 404, unchanged),
 * idempotent; {@code ALERT_READ} required (Data entry 403). Department isolation is shown with notifications written
 * by the real listener and with rows written directly for a department the reader cannot see.
 */
class NotificationsApiIT extends AlertsSupport {

    @Autowired
    private NotificationRepository notifications;

    @Autowired
    private AlertEventRepository alerts;

    @Test
    void dataEntryIsRefusedEveryEndpoint() throws Exception {
        for (String user : List.of(HAEM_CHEM_ENTRY, SEROLOGY_ENTRY)) {
            assertThat(getAs(user, NOTIFICATIONS).getResponse().getStatus()).isEqualTo(403);
            assertThat(getAs(user, NOTIFICATIONS + "/summary").getResponse().getStatus())
                    .isEqualTo(403);
            assertThat(acknowledge(user, UUID.randomUUID().toString())
                            .getResponse()
                            .getStatus())
                    .isEqualTo(403);
        }
    }

    @Test
    void anEnteredRejectionShowsForTheHeadAndTheDirectorWithATypedSubject() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID level1 = lot(test, 1);
        UUID level2 = lot(test, 2);
        // Level 2 alone breaks 1-3s, so the link is level 2's lot, not the run's first lot.
        UUID run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 100), reading(level2, 204)));
        awaitDeliveries(run);

        for (String user : List.of(HAEM_CHEM_HEAD, DIRECTOR)) {
            JsonNode item = itemOfRun(notificationsOfUser(user, "?state=all"), run);
            assertThat(item).as("%s sees the notification", user).isNotNull();
            assertThat(item.get("state").asString()).isEqualTo("OPEN");
            assertThat(item.get("acknowledgedAt").isNull()).isTrue();
            assertThat(item.get("ruleCode").asString()).isEqualTo("1-3s");
            assertThat(item.get("message").asString()).isEqualTo(test.name() + " QC run rejected by rule 1-3s");
            assertThat(item.get("department").get("code").asString()).isEqualTo("haem-chem");
            assertThat(item.get("department").get("name").asString()).isEqualTo("Haematology/Chemistry");
            JsonNode subject = item.get("subject");
            assertThat(subject.get("type").asString()).isEqualTo("QC_RUN");
            assertThat(subject.get("runId").asString()).isEqualTo(run.toString());
            assertThat(subject.get("lotId").asString()).isEqualTo(level2.toString());
            assertThat(Instant.parse(subject.get("runAt").asString())).isEqualTo(T);
            assertThat(subject.get("test").get("code").asString()).isEqualTo(test.code());
            assertThat(subject.get("test").get("name").asString()).isEqualTo(test.name());
            assertThat(subject.has("resultId"))
                    .as("no result reference on a QC_RUN subject")
                    .isFalse();
        }
        assertThat(itemOfRun(notificationsOfUser(SEROLOGY_HEAD, "?state=all"), run))
                .as("the Serology head sees no Haem/Chem notification")
                .isNull();
        assertThat(itemOfRun(notificationsOfUser(ADMIN, "?state=all"), run))
                .as("Admin is not a recipient")
                .isNull();
    }

    // ---- CRE alerts (plan S3b.11, acceptance row 10) ----

    @Test
    void aCreAlertShowsForTheMicrobiologyHeadAndTheDirectorWithAResultSubject() throws Exception {
        UUID result = enterCulture(MICRO_ENTRY, isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE")));
        awaitCreDeliveries(result);

        for (String user : List.of(MICRO_HEAD, DIRECTOR)) {
            JsonNode item = itemWith(notificationsOfUser(user, "?state=all"), "resultId", result);
            assertThat(item).as("%s sees the notification", user).isNotNull();
            assertThat(item.get("state").asString()).isEqualTo("OPEN");
            assertThat(item.get("ruleCode").asString()).isEqualTo("CRE");
            assertThat(item.get("message").asString()).isEqualTo("CRE detected in a culture");
            assertThat(item.get("department").get("code").asString()).isEqualTo("micro");
            assertThat(item.get("department").get("name").asString()).isEqualTo("Microbiology");
            JsonNode subject = item.get("subject");
            assertThat(subject.get("type").asString()).isEqualTo("RESULT");
            assertThat(subject.get("resultId").asString()).isEqualTo(result.toString());
            assertThat(subject.get("test").get("code").asString()).isEqualTo("culture");
            assertThat(subject.get("test").get("name").asString()).isEqualTo("Culture");
            assertThat(subject.propertyNames())
                    .as("no QC run reference on a RESULT subject")
                    .containsExactlyInAnyOrder("type", "resultId", "test");
        }
        for (String user : List.of(HAEM_CHEM_HEAD, SEROLOGY_HEAD, ADMIN)) {
            assertThat(itemWith(notificationsOfUser(user, "?state=all"), "resultId", result))
                    .as("%s does not see the Microbiology alert", user)
                    .isNull();
        }
        for (String user : List.of(MICRO_ENTRY)) {
            assertThat(getAs(user, NOTIFICATIONS).getResponse().getStatus()).isEqualTo(403);
            assertThat(getAs(user, NOTIFICATIONS + "/summary").getResponse().getStatus())
                    .isEqualTo(403);
        }
    }

    @Test
    void aCreNotificationIsAcknowledgedByItsRecipientOnly() throws Exception {
        UUID result = enterCulture(MICRO_ENTRY, isolate("ESCHERICHIA_COLI", true, List.of("CRE")));
        awaitCreDeliveries(result);
        String headsId = itemWith(notificationsOfUser(MICRO_HEAD, ""), "resultId", result)
                .get("id")
                .asString();
        long headOpen = summary(MICRO_HEAD);
        long directorOpen = summary(DIRECTOR);

        for (String other : List.of(DIRECTOR, HAEM_CHEM_HEAD, SEROLOGY_HEAD, ADMIN)) {
            assertThat(acknowledge(other, headsId).getResponse().getStatus())
                    .as("%s acknowledging the Microbiology head's notification", other)
                    .isEqualTo(404);
        }
        assertThat(acknowledge(MICRO_ENTRY, headsId).getResponse().getStatus())
                .as("Data entry")
                .isEqualTo(403);
        assertThat(acknowledgedAt(UUID.fromString(headsId))).isNull();

        MvcResult acknowledged = acknowledge(MICRO_HEAD, headsId);
        assertThat(acknowledged.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(acknowledged).get("state").asString()).isEqualTo("ACKNOWLEDGED");
        assertThat(json(acknowledged).get("message").asString()).isEqualTo("CRE detected in a culture");
        assertThat(summary(MICRO_HEAD)).isEqualTo(headOpen - 1);
        assertThat(summary(DIRECTOR))
                .as("the Director's own copy is still open")
                .isEqualTo(directorOpen);
        assertThat(itemWith(notificationsOfUser(DIRECTOR, "?state=open"), "resultId", result))
                .isNotNull();
    }

    /**
     * Privacy review of S3b.11: a recipient who loses access later. A second Microbiology head (also head of Serology,
     * so the account keeps {@code ALERT_READ} somewhere) receives the CRE alert, then loses the Microbiology grant: the
     * alert leaves their list and open count, and acknowledging it is 404 with no change. The first head and the
     * Director keep their own copies.
     */
    @Test
    void aRecipientWhoLosesMicrobiologyNoLongerSeesOrAcknowledgesTheCreAlert() throws Exception {
        String secondHead = testUser("micro.head", Map.of(MICRO, List.of("LAB_HEAD"), SEROLOGY, List.of("LAB_HEAD")));
        try {
            UUID result = enterCulture(MICRO_ENTRY, isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE")));
            awaitCreDeliveries(result);
            JsonNode own = itemWith(notificationsOfUser(secondHead, "?state=all"), "resultId", result);
            assertThat(own).as("the second head received it").isNotNull();
            String id = own.get("id").asString();
            long openBefore = summary(secondHead);

            revoke(secondHead, MICRO, "LAB_HEAD");

            assertThat(itemWith(notificationsOfUser(secondHead, "?state=all"), "resultId", result))
                    .as("no longer listed")
                    .isNull();
            assertThat(summary(secondHead)).as("no longer counted").isEqualTo(openBefore - 1);
            assertThat(summary(secondHead))
                    .isEqualTo(jdbc.sql("""
                                    SELECT count(*) FROM notification
                                     WHERE recipient_user_id = :user AND department_id = :serology
                                       AND acknowledged_at IS NULL
                                    """)
                            .param("user", userId(secondHead))
                            .param("serology", SEROLOGY)
                            .query(Long.class)
                            .single());
            MvcResult refused = acknowledge(secondHead, id);
            assertThat(refused.getResponse().getStatus()).isEqualTo(404);
            assertThat(withoutInstance(refused))
                    .as("the same answer as an id that does not exist")
                    .isEqualTo(withoutInstance(
                            acknowledge(secondHead, UUID.randomUUID().toString())));
            assertThat(acknowledgedAt(UUID.fromString(id))).isNull();
            assertThat(acknowledgementAudit(id)).isEmpty();

            for (String user : List.of(MICRO_HEAD, DIRECTOR)) {
                JsonNode item = itemWith(notificationsOfUser(user, "?state=all"), "resultId", result);
                assertThat(item).as("%s still sees their own copy", user).isNotNull();
                assertThat(item.get("state").asString()).isEqualTo("OPEN");
            }
        } finally {
            // Later tests of the shared database compute their recipients again; keep them to the seeded accounts.
            jdbc.sql("UPDATE app_user SET enabled = false WHERE username = :username")
                    .param("username", secondHead)
                    .update();
            identityLookup.evictAll();
        }
    }

    @Test
    void theSerologyHeadSeesOnlySerologyNotifications() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(lot(test, 1), 104)));
        awaitDeliveries(run);

        JsonNode page = notificationsOfUser(SEROLOGY_HEAD, "?state=all");
        page.get("items")
                .forEach(item -> assertThat(item.get("department").get("code").asString())
                        .isEqualTo("serology"));
        assertThat(page.get("totalItems").asLong())
                .isEqualTo(jdbc.sql("""
                                SELECT count(*) FROM notification
                                 WHERE recipient_user_id = :user AND department_id = :serology
                                """)
                        .param("user", userId(SEROLOGY_HEAD))
                        .param("serology", SEROLOGY)
                        .query(Long.class)
                        .single());
    }

    /**
     * A notification addressed to the Serology head but in Haem/Chem (written directly: the listener never does this)
     * stays invisible to them: not listed, not counted, and 404 on acknowledgement, with no change.
     */
    @Test
    void aNotificationInADepartmentTheRecipientCannotSeeNeverAppears() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID run = sqlRun(test, T);
        UUID alert = UUID.randomUUID();
        UUID foreign = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO alert_event (id, department_id, subject_type, qc_run_id, rule_code, raised_at)
                        VALUES (:id, :department, 'QC_RUN', :run, '1-3s', now())
                        """)
                .param("id", alert)
                .param("department", HAEM_CHEM)
                .param("run", run)
                .update();
        jdbc.sql("""
                        INSERT INTO notification (id, alert_event_id, recipient_user_id, department_id, created_at)
                        VALUES (:id, :alert, :user, :department, now())
                        """)
                .param("id", foreign)
                .param("alert", alert)
                .param("user", userId(SEROLOGY_HEAD))
                .param("department", HAEM_CHEM)
                .update();
        long openBefore = summary(SEROLOGY_HEAD);

        JsonNode all = notificationsOfUser(SEROLOGY_HEAD, "?state=all");
        all.get("items").forEach(item -> assertThat(item.get("id").asString()).isNotEqualTo(foreign.toString()));
        assertThat(acknowledge(SEROLOGY_HEAD, foreign.toString()).getResponse().getStatus())
                .isEqualTo(404);
        assertThat(acknowledgedAt(foreign)).isNull();
        assertThat(summary(SEROLOGY_HEAD)).isEqualTo(openBefore);
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM notification
                         WHERE recipient_user_id = :user AND department_id = :serology AND acknowledged_at IS NULL
                        """)
                        .param("user", userId(SEROLOGY_HEAD))
                        .param("serology", SEROLOGY)
                        .query(Long.class)
                        .single())
                .as("the count is over Serology only")
                .isEqualTo(openBefore);
    }

    @Test
    void acknowledgingIsForTheRecipientOnlyIdempotentAndMovesTheCounts() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(lot(test, 1), 104)));
        awaitDeliveries(run);
        String headsId = itemOfRun(notificationsOfUser(HAEM_CHEM_HEAD, ""), run)
                .get("id")
                .asString();
        String directorsId =
                itemOfRun(notificationsOfUser(DIRECTOR, ""), run).get("id").asString();
        long headOpen = summary(HAEM_CHEM_HEAD);
        long directorOpen = summary(DIRECTOR);

        // Someone else's: 404 and unchanged, for another recipient, a lab head of another department and Admin.
        for (String other : List.of(DIRECTOR, SEROLOGY_HEAD, ADMIN)) {
            assertThat(acknowledge(other, headsId).getResponse().getStatus())
                    .as("%s acknowledging the head's notification", other)
                    .isEqualTo(404);
        }
        assertThat(acknowledgedAt(UUID.fromString(headsId))).isNull();
        assertThat(acknowledge(HAEM_CHEM_HEAD, "not-a-uuid").getResponse().getStatus())
                .isEqualTo(404);
        assertThat(acknowledge(HAEM_CHEM_HEAD, UUID.randomUUID().toString())
                        .getResponse()
                        .getStatus())
                .isEqualTo(404);
        // Privacy review: someone else's notification is answered exactly like an id that does not exist.
        for (String other : List.of(DIRECTOR, SEROLOGY_HEAD, ADMIN)) {
            MvcResult foreign = acknowledge(other, headsId);
            MvcResult unknown = acknowledge(other, UUID.randomUUID().toString());
            assertThat(foreign.getResponse().getContentType())
                    .isEqualTo(unknown.getResponse().getContentType());
            assertThat(withoutInstance(foreign))
                    .as("%s: foreign equals unknown", other)
                    .isEqualTo(withoutInstance(unknown));
        }
        assertThat(acknowledgementAudit(headsId))
                .as("a refused acknowledgement is not audited")
                .isEmpty();

        MvcResult first = acknowledge(HAEM_CHEM_HEAD, headsId);
        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        JsonNode acknowledged = json(first);
        assertThat(acknowledged.get("state").asString()).isEqualTo("ACKNOWLEDGED");
        Instant at = Instant.parse(acknowledged.get("acknowledgedAt").asString());
        assertThat(acknowledgedAt(UUID.fromString(headsId))).isEqualTo(at);

        MvcResult again = acknowledge(HAEM_CHEM_HEAD, headsId);
        assertThat(again.getResponse().getStatus()).isEqualTo(200);
        assertThat(Instant.parse(json(again).get("acknowledgedAt").asString()))
                .as("idempotent")
                .isEqualTo(at);
        assertThat(acknowledgedAt(UUID.fromString(headsId))).isEqualTo(at);

        // Privacy review: one metadata-only audit row for the acknowledgement, none for the repeat.
        assertThat(acknowledgementAudit(headsId)).singleElement().satisfies(row -> {
            assertThat(row.get("entity_type")).isEqualTo("NOTIFICATION");
            assertThat(row.get("department_id")).isEqualTo(HAEM_CHEM);
            assertThat(row.get("actor_id")).isEqualTo(userId(HAEM_CHEM_HEAD));
            assertThat(row.get("diff")).isEqualTo("{}");
            assertThat(((java.sql.Timestamp) row.get("occurred_at")).toInstant())
                    .isEqualTo(at);
        });

        assertThat(summary(HAEM_CHEM_HEAD)).isEqualTo(headOpen - 1);
        assertThat(summary(DIRECTOR))
                .as("the Director's own copy is still open")
                .isEqualTo(directorOpen);
        assertThat(itemOfRun(notificationsOfUser(HAEM_CHEM_HEAD, "?state=open"), run))
                .isNull();
        assertThat(itemOfRun(notificationsOfUser(HAEM_CHEM_HEAD, "?state=all"), run)
                        .get("state")
                        .asString())
                .isEqualTo("ACKNOWLEDGED");
        assertThat(itemOfRun(notificationsOfUser(DIRECTOR, "?state=open"), run)
                        .get("id")
                        .asString())
                .isEqualTo(directorsId);
    }

    /**
     * Codex review of S3.3, round 1: the recipient acknowledges the same notification twice at the same time. Both
     * requests are held on the notification's row (locked from another connection) and released together: both answer
     * 200 with the same time, the row's version rises once, the open count drops once and one audit row is written.
     */
    @Test
    void twoConcurrentAcknowledgementsChangeTheNotificationOnce() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(lot(test, 1), 104)));
        awaitDeliveries(run);
        String id = itemOfRun(notificationsOfUser(HAEM_CHEM_HEAD, ""), run)
                .get("id")
                .asString();
        long versionBefore = version(id);
        long openBefore = summary(HAEM_CHEM_HEAD);
        tokenFor(HAEM_CHEM_HEAD);
        java.util.concurrent.ExecutorService threads = java.util.concurrent.Executors.newFixedThreadPool(2);
        List<java.util.concurrent.Future<MvcResult>> requests = new ArrayList<>();
        try (java.sql.Connection held =
                holdLock("SELECT id FROM notification WHERE id = ? FOR UPDATE", UUID.fromString(id))) {
            for (int i = 0; i < 2; i++) {
                requests.add(threads.submit(() -> acknowledge(HAEM_CHEM_HEAD, id)));
            }
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> jdbc.sql("""
                                    SELECT count(*) FROM pg_stat_activity
                                     WHERE wait_event_type = 'Lock' AND query ILIKE '%from notification%for%update%'
                                    """).query(Long.class).single() >= 2);
            held.rollback();
        } finally {
            threads.shutdown();
        }
        List<Instant> times = new ArrayList<>();
        for (java.util.concurrent.Future<MvcResult> request : requests) {
            MvcResult result = request.get(60, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(result.getResponse().getStatus()).isEqualTo(200);
            times.add(Instant.parse(json(result).get("acknowledgedAt").asString()));
        }

        assertThat(times).hasSize(2).containsOnly(acknowledgedAt(UUID.fromString(id)));
        assertThat(version(id)).as("one update").isEqualTo(versionBefore + 1);
        assertThat(summary(HAEM_CHEM_HEAD)).isEqualTo(openBefore - 1);
        assertThat(acknowledgementAudit(id)).hasSize(1);
    }

    /**
     * M1.19: the first page, newest first, with its totals and no offset fields; there is a next page exactly when
     * there are more notifications than one page (the page count and the page past the end, by number, are gone; the
     * cursor walks below page through the list).
     */
    @Test
    void theListIsNewestFirstAndPaged() throws Exception {
        JsonNode page = notificationsOfUser(DIRECTOR, "?state=all");
        assertNoOffsetFields(page);
        assertThat(page.get("size").asInt()).isEqualTo(NotificationService.PAGE_SIZE);
        List<Instant> created = new ArrayList<>();
        page.get("items")
                .forEach(item -> created.add(Instant.parse(item.get("createdAt").asString())));
        assertThat(created).isSortedAccordingTo(java.util.Comparator.reverseOrder());
        long total = page.get("totalItems").asLong();
        assertThat(page.get("previousCursor").isNull()).isTrue();
        assertThat(page.get("nextCursor").isNull()).isEqualTo(total <= NotificationService.PAGE_SIZE);
    }

    /** The state cases; every form of the removed page number is {@link #everyFormOfTheRemovedPageNumberIsRefused}. */
    @Test
    void invalidParametersAre400WithFieldErrors() throws Exception {
        for (String query : List.of("?state=closed", "?state=OPEN")) {
            MvcResult result = getAs(HAEM_CHEM_HEAD, NOTIFICATIONS + query);
            assertThat(result.getResponse().getStatus()).as(query).isEqualTo(400);
            assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(json(result).get("errors").get(0).get("field").asString())
                    .isEqualTo("state");
        }
    }

    /** The JPA side of isolation: a Serology task cannot load or list Haem/Chem alerts or notifications by id. */
    @Test
    void foreignAlertsAndNotificationsAreNotLoadedById() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(lot(test, 1), 104)));
        awaitDeliveries(run);
        UUID alert = jdbc.sql("SELECT id FROM alert_event WHERE qc_run_id = :run")
                .param("run", run)
                .query(UUID.class)
                .single();
        List<UUID> delivered = jdbc.sql("SELECT id FROM notification WHERE alert_event_id = :alert")
                .param("alert", alert)
                .query(UUID.class)
                .list();
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);

        Boolean foreignSeen = AccessContextHolder.callInDepartmentTask(
                SEROLOGY,
                "alerts-test",
                Set.of(Permission.ALERT_READ),
                () -> transaction.execute(status -> alerts.findById(alert).isPresent()
                        || notifications.findAllById(delivered).iterator().hasNext()));
        Boolean ownSeen = AccessContextHolder.callInDepartmentTask(
                HAEM_CHEM,
                "alerts-test",
                Set.of(Permission.ALERT_READ),
                () -> transaction.execute(status -> alerts.findById(alert).isPresent()
                        && notifications.findAllById(delivered).size() == delivered.size()));

        assertThat(foreignSeen).isFalse();
        assertThat(ownSeen).isTrue();
    }

    // ---- keyset paging (plan M1.13) ----
    //
    // Every test reads as readers of its own ({@link #alertReader}): fresh role-style logins whose only role holds
    // ALERT_READ alone, so no listener ever addresses them (recipients are lab heads and Directors by role, D52) and no
    // other test's notification can reach their lists. Their notifications are written with SQL, each on an alert of
    // its own, on fixture days of 2032 three days apart ({@link #fixtureStart}) that no other test uses. Expected pages
    // are read from the database in the list's order (created_at, then id as PostgreSQL orders uuids, newest first).

    @Test
    void aCursorWalkForwardAndBackOver130RowsGivesEveryRowOnceAndInOrder() throws Exception {
        String reader = alertReader(HAEM_CHEM);
        Subject subject = subject(HAEM_CHEM);
        Instant start = fixtureStart();
        for (int i = 0; i < 130; i++) {
            notify(reader, subject, start.plusSeconds(60L * i), null);
        }
        List<String> expected = expectedIds(reader, List.of(HAEM_CHEM), false, null, Integer.MAX_VALUE);
        assertThat(expected).hasSize(130);

        for (String state : List.of("all", "open")) {
            List<JsonNode> forward = walkForward(reader, "state=" + state);
            assertThat(forward).extracting(page -> page.get("items").size()).containsExactly(50, 50, 30);
            assertThat(allIds(forward)).as("forward, %s", state).isEqualTo(expected);
            assertEnds(forward);
            for (JsonNode page : forward) {
                assertThat(page.get("totalItems").asLong()).isEqualTo(130);
                assertThat(page.get("size").asInt()).isEqualTo(NotificationService.PAGE_SIZE);
            }

            List<JsonNode> backward = walkBackward(reader, "state=" + state, forward.getLast());
            assertThat(backward).extracting(page -> page.get("items").size()).containsExactly(50, 50, 30);
            assertThat(allIds(backward)).as("backward, %s", state).isEqualTo(expected);
            assertEnds(backward);
        }
    }

    @Test
    void sixtyRowsWithOneTimePageByTheIdWithoutGapsOrRepeats() throws Exception {
        String reader = alertReader(HAEM_CHEM);
        Subject subject = subject(HAEM_CHEM);
        Instant same = fixtureStart();
        for (int i = 0; i < 60; i++) {
            notify(reader, subject, same, null);
        }
        List<String> expected = expectedIds(reader, List.of(HAEM_CHEM), false, null, Integer.MAX_VALUE);
        assertThat(expected).hasSize(60);

        List<JsonNode> forward = walkForward(reader, "state=all");
        assertThat(forward).extracting(page -> page.get("items").size()).containsExactly(50, 10);
        assertThat(allIds(forward)).as("forward").isEqualTo(expected);
        assertEnds(forward);
        forward.forEach(page -> page.get("items")
                .forEach(item -> assertThat(Instant.parse(item.get("createdAt").asString()))
                        .isEqualTo(same)));

        List<JsonNode> backward = walkBackward(reader, "state=all", forward.getLast());
        assertThat(allIds(backward)).as("backward").isEqualTo(expected);
        assertEnds(backward);
    }

    /**
     * The state holds on every cursor page: of 120 notifications every third is acknowledged, so "open" walks 80 rows,
     * every one open, and "all" walks 120, each with its own state; the totals count the state's rows on every page.
     */
    @Test
    void theStateHoldsOnEveryCursorPage() throws Exception {
        MixedRows rows = mixedRows();

        List<JsonNode> open = walkForward(rows.reader(), "state=open");
        List<JsonNode> openBack = walkBackward(rows.reader(), "state=open", open.getLast());
        assertThat(open).extracting(page -> page.get("items").size()).containsExactly(50, 30);
        assertThat(allIds(open)).isEqualTo(rows.expected(true, null)).hasSize(80);
        assertThat(allIds(openBack)).isEqualTo(rows.expected(true, null));
        assertEnds(open);
        assertEnds(openBack);
        for (JsonNode page : concat(open, openBack)) {
            assertThat(page.get("totalItems").asLong()).isEqualTo(80);
            page.get("items").forEach(item -> {
                assertThat(item.get("state").asString()).isEqualTo("OPEN");
                assertThat(item.get("acknowledgedAt").isNull()).isTrue();
            });
        }

        List<JsonNode> all = walkForward(rows.reader(), "state=all");
        List<JsonNode> allBack = walkBackward(rows.reader(), "state=all", all.getLast());
        assertThat(all).extracting(page -> page.get("items").size()).containsExactly(50, 50, 20);
        assertThat(allIds(all)).isEqualTo(rows.expected(false, null)).hasSize(120);
        assertThat(allIds(allBack)).isEqualTo(rows.expected(false, null));
        assertEnds(all);
        assertEnds(allBack);
        List<String> states = new ArrayList<>();
        for (JsonNode page : all) {
            assertThat(page.get("totalItems").asLong()).isEqualTo(120);
            page.get("items").forEach(item -> states.add(item.get("state").asString()));
        }
        assertThat(states).filteredOn("ACKNOWLEDGED"::equals).hasSize(40);
    }

    /**
     * Open and all page independently: a cursor carries no state, so a cursor made under one state and replayed under
     * the other is only a position. It returns the other state's rows beyond it, with that state's totals; under "open"
     * never an acknowledged row, under "all" the acknowledged rows beyond it too.
     */
    @Test
    void aCursorReplayedUnderTheOtherStateIsOnlyAPosition() throws Exception {
        MixedRows rows = mixedRows();
        JsonNode openFirst = notificationsOfUser(rows.reader(), "?state=open");
        JsonNode allFirst = notificationsOfUser(rows.reader(), "?state=all");

        for (String cursor : List.of(
                openFirst.get("nextCursor").asString(),
                allFirst.get("nextCursor").asString())) {
            KeysetCursor position = KeysetCursor.decode(cursor);
            JsonNode underAll = notificationsOfUser(rows.reader(), "?state=all&cursor=" + cursor);
            JsonNode underOpen = notificationsOfUser(rows.reader(), "?state=open&cursor=" + cursor);

            assertThat(ids(underAll)).isEqualTo(rows.expected(false, position)).isNotEmpty();
            assertThat(underAll.get("totalItems").asLong()).isEqualTo(120);
            assertThat(ids(underOpen)).isEqualTo(rows.expected(true, position)).isNotEmpty();
            assertThat(underOpen.get("totalItems").asLong()).isEqualTo(80);
            underOpen
                    .get("items")
                    .forEach(item -> assertThat(item.get("state").asString()).isEqualTo("OPEN"));
            List<String> states = new ArrayList<>();
            underAll.get("items").forEach(item -> states.add(item.get("state").asString()));
            assertThat(states).as("the acknowledged rows beyond it too").contains("ACKNOWLEDGED", "OPEN");
        }
        // The open list's second page, read through the all list's position: none of the all list's first page again.
        JsonNode openAfterAll = notificationsOfUser(
                rows.reader(),
                "?state=open&cursor=" + allFirst.get("nextCursor").asString());
        assertThat(ids(openAfterAll)).doesNotContainAnyElementsOf(ids(allFirst));
    }

    /**
     * A cursor never shows another recipient's rows: the recipient comes from the signed-in user on every page, never
     * from the cursor. Two readers of one department have notifications at the same times (and more between them); each
     * walks only their own, a cursor of the other's list replayed by the first gives only the first's rows beyond its
     * position, and so does a cursor forged on the other's row, in either direction.
     */
    @Test
    void aCursorNeverShowsAnotherRecipientsRows() throws Exception {
        String reader = alertReader(HAEM_CHEM);
        String other = alertReader(HAEM_CHEM);
        Subject subject = subject(HAEM_CHEM);
        Instant start = fixtureStart();
        List<UUID> othersRows = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            Instant at = start.plusSeconds(60L * i);
            notify(reader, subject, at, null);
            othersRows.add(notify(other, subject, at, null));
            othersRows.add(notify(other, subject, at.plusSeconds(30), null));
        }
        List<String> expected = expectedIds(reader, List.of(HAEM_CHEM), false, null, Integer.MAX_VALUE);
        assertThat(expected).hasSize(60);
        List<String> foreign = othersRows.stream().map(UUID::toString).toList();

        List<JsonNode> forward = walkForward(reader, "state=all");
        List<JsonNode> backward = walkBackward(reader, "state=all", forward.getLast());
        assertThat(allIds(forward)).isEqualTo(expected);
        assertThat(allIds(backward)).isEqualTo(expected);
        for (JsonNode page : concat(forward, backward)) {
            assertThat(page.get("totalItems").asLong()).isEqualTo(60);
        }

        JsonNode othersFirst = notificationsOfUser(other, "?state=all");
        JsonNode othersSecond = notificationsOfUser(
                other, "?state=all&cursor=" + othersFirst.get("nextCursor").asString());
        UUID othersRow = othersRows.get(41);
        Instant othersTime = start.plusSeconds(60L * 20 + 30);
        List<KeysetCursor> positions = List.of(
                KeysetCursor.decode(othersFirst.get("nextCursor").asString()),
                KeysetCursor.decode(othersSecond.get("previousCursor").asString()),
                KeysetCursor.after(othersTime, othersRow),
                KeysetCursor.before(othersTime, othersRow));
        for (KeysetCursor position : positions) {
            for (String state : List.of("all", "open")) {
                JsonNode page = notificationsOfUser(reader, "?state=" + state + "&cursor=" + position.encode());
                assertThat(ids(page))
                        .as("%s, %s", position, state)
                        .isNotEmpty()
                        .isEqualTo(
                                expectedIds(reader, List.of(HAEM_CHEM), false, position, NotificationService.PAGE_SIZE))
                        .doesNotContainAnyElementsOf(foreign);
                assertThat(page.get("totalItems").asLong()).isEqualTo(60);
            }
        }
    }

    /**
     * Department isolation on cursor pages (plan section 2: every changed endpoint gets an isolation case): a reader
     * who holds ALERT_READ in Haem/Chem only never sees their notifications in Serology (written directly; the listener
     * never does this), on any cursor page, with a cursor forged on such a row in either direction; the totals count
     * Haem/Chem only.
     */
    @Test
    void aCursorPageNeverShowsANotificationInADepartmentTheReaderCannotSee() throws Exception {
        String reader = alertReader(HAEM_CHEM);
        Subject haemChem = subject(HAEM_CHEM);
        Subject serology = subject(SEROLOGY);
        Instant start = fixtureStart();
        List<String> hidden = new ArrayList<>();
        for (int i = 0; i < 55; i++) {
            notify(reader, haemChem, start.plusSeconds(60L * i), null);
            if (i % 5 == 0) {
                hidden.add(notify(reader, serology, start.plusSeconds(60L * i), null)
                        .toString());
            }
        }
        List<String> expected = expectedIds(reader, List.of(HAEM_CHEM), false, null, Integer.MAX_VALUE);
        assertThat(expected).hasSize(55);
        assertThat(hidden).hasSize(11);

        for (String state : List.of("all", "open")) {
            List<JsonNode> forward = walkForward(reader, "state=" + state);
            List<JsonNode> backward = walkBackward(reader, "state=" + state, forward.getLast());
            assertThat(allIds(forward)).isEqualTo(expected);
            assertThat(allIds(backward)).isEqualTo(expected);
            for (JsonNode page : concat(forward, backward)) {
                assertThat(page.get("totalItems").asLong()).isEqualTo(55);
                page.get("items")
                        .forEach(item -> assertThat(item.at("/department/code").asString())
                                .isEqualTo("haem-chem"));
            }
        }
        UUID serologyRow = UUID.fromString(hidden.get(5));
        Instant serologyTime = start.plusSeconds(60L * 25);
        for (KeysetCursor forged : List.of(
                KeysetCursor.after(serologyTime, serologyRow), KeysetCursor.before(serologyTime, serologyRow))) {
            JsonNode page = notificationsOfUser(reader, "?state=all&cursor=" + forged.encode());
            assertThat(ids(page))
                    .isNotEmpty()
                    .isEqualTo(expectedIds(reader, List.of(HAEM_CHEM), false, forged, NotificationService.PAGE_SIZE))
                    .doesNotContainAnyElementsOf(hidden);
            assertThat(page.get("totalItems").asLong()).isEqualTo(55);
        }
    }

    /**
     * A forged cursor is only a position: on a row that does not exist, or on another day, it returns the reader's own
     * rows nearest beyond it.
     */
    @Test
    void aForgedCursorReturnsOnlyTheReadersRowsBeyondItsPosition() throws Exception {
        String reader = alertReader(HAEM_CHEM);
        Subject subject = subject(HAEM_CHEM);
        Instant start = fixtureStart();
        for (int i = 0; i < 70; i++) {
            notify(reader, subject, start.plusSeconds(60L * i), null);
        }

        // A position on the next day, newer than every row: the newest 50 rows, the first page.
        KeysetCursor nextDay = KeysetCursor.after(start.plus(java.time.Duration.ofDays(1)), new UUID(-1, -1));
        JsonNode fromAnotherDay = notificationsOfUser(reader, "?state=all&cursor=" + nextDay.encode());
        assertThat(ids(fromAnotherDay))
                .isEqualTo(expectedIds(reader, List.of(HAEM_CHEM), false, null, NotificationService.PAGE_SIZE));
        assertThat(fromAnotherDay.get("previousCursor").isNull()).isTrue();
        assertThat(fromAnotherDay.get("nextCursor").isNull()).isFalse();

        // A row that does not exist, between two rows, in both directions.
        for (KeysetCursor nowhere : List.of(
                KeysetCursor.before(start.plusSeconds(60L * 10 + 30), UUID.randomUUID()),
                KeysetCursor.after(start.plusSeconds(60L * 60 + 30), UUID.randomUUID()))) {
            JsonNode page = notificationsOfUser(reader, "?state=all&cursor=" + nowhere.encode());
            assertThat(ids(page))
                    .as(nowhere.direction().text())
                    .isEqualTo(expectedIds(reader, List.of(HAEM_CHEM), false, nowhere, NotificationService.PAGE_SIZE))
                    .hasSize(NotificationService.PAGE_SIZE);
        }
    }

    /**
     * M1.19: the page number is gone. Every form of it is refused with one field error and the fixed message, alone,
     * beside both states and beside a valid cursor; the same request without it is answered.
     */
    @Test
    void everyFormOfTheRemovedPageNumberIsRefused() throws Exception {
        String reader = alertReader(HAEM_CHEM);
        Subject subject = subject(HAEM_CHEM);
        Instant start = fixtureStart();
        for (int i = 0; i < 60; i++) {
            notify(reader, subject, start.plusSeconds(60L * i), null);
        }
        String cursor =
                notificationsOfUser(reader, "?state=all").get("nextCursor").asString();

        for (String obsolete : OffsetPagingRejection.OBSOLETE_QUERIES) {
            assertOffsetPageRefused(reader, NOTIFICATIONS + "?" + obsolete);
            assertOffsetPageRefused(reader, NOTIFICATIONS + "?state=all&" + obsolete);
            assertOffsetPageRefused(reader, NOTIFICATIONS + "?state=open&" + obsolete);
            assertOffsetPageRefused(reader, NOTIFICATIONS + "?state=all&cursor=" + cursor + "&" + obsolete);
        }
        assertThat(ids(notificationsOfUser(reader, "?state=all&cursor=" + cursor)))
                .hasSize(10);
    }

    /**
     * Privacy note N1 on M1.19: the coarse gate ({@code @PreAuthorize}, {@code ALERT_READ}) runs before the service
     * that parses the query, so a signed-in user without {@code ALERT_READ} anywhere (data entry) is refused with 403
     * whatever page number is sent, and the 403 does not repeat the value. (This list has no department parameter, so
     * there is no other department's list to compare with.)
     */
    @Test
    void withoutAlertReadTheCoarseGateRefusesBeforeThePageNumberIsRead() throws Exception {
        String noAlertRead = testUser("alerts.noread.", Map.of(HAEM_CHEM, List.of("DATA_ENTRY")));
        assertThat(accessContextOf(noAlertRead).permissions()).doesNotContain(Permission.ALERT_READ);
        for (String obsolete : OffsetPagingRejection.OBSOLETE_QUERIES) {
            for (String state : List.of("?", "?state=all&")) {
                MvcResult refused = getAs(noAlertRead, NOTIFICATIONS + state + obsolete);
                assertThat(refused.getResponse().getStatus())
                        .as("no ALERT_READ")
                        .isEqualTo(403);
                assertThat(refused.getResponse().getContentType()).startsWith("application/problem+json");
                assertThat(refused.getResponse().getContentAsString())
                        .doesNotContain(OffsetPagingRejection.IDENTIFIER_VALUE)
                        .doesNotContain(KeysetCursor.OFFSET_PAGE_REFUSED);
            }
        }
    }

    /** Privacy note N1 on M1.19: without a token the answer is 401 from the security chain, never the 400. */
    @Test
    void withoutATokenTheAnswerIs401NotTheRefusal() throws Exception {
        for (String obsolete : OffsetPagingRejection.OBSOLETE_QUERIES) {
            MvcResult anonymous = mockMvc.perform(
                            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                    NOTIFICATIONS + "?state=all&" + obsolete))
                    .andReturn();
            assertThat(anonymous.getResponse().getStatus()).as("no token").isEqualTo(401);
            assertThat(anonymous.getResponse().getContentAsString())
                    .doesNotContain(OffsetPagingRejection.IDENTIFIER_VALUE)
                    .doesNotContain(KeysetCursor.OFFSET_PAGE_REFUSED);
        }
    }

    /**
     * Cursors at the extreme times reach PostgreSQL and are answered: newest first, the rows after the latest time and
     * the rows before the earliest time are all the reader's rows; after the earliest and before the latest, none.
     */
    @Test
    void cursorsAtTheEarliestAndTheLatestTimeAreAnsweredWithAFullOrAnEmptyPage() throws Exception {
        String reader = alertReader(HAEM_CHEM);
        Subject subject = subject(HAEM_CHEM);
        Instant start = fixtureStart();
        List<String> all = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            all.addFirst(
                    notify(reader, subject, start.plusSeconds(3_600L * i), null).toString());
        }
        Instant earliest = Instant.parse("0001-01-01T00:00:00Z");
        Instant latest = Instant.parse("9999-12-31T23:59:59.999999999Z");
        Map<KeysetCursor, List<String>> expected = new java.util.LinkedHashMap<>();
        expected.put(KeysetCursor.after(latest, new UUID(-1, -1)), all);
        expected.put(KeysetCursor.before(earliest, new UUID(0, 0)), all);
        expected.put(KeysetCursor.after(earliest, new UUID(0, 0)), List.of());
        expected.put(KeysetCursor.before(latest, new UUID(-1, -1)), List.of());

        for (String state : List.of("all", "open")) {
            for (Map.Entry<KeysetCursor, List<String>> entry : expected.entrySet()) {
                JsonNode page = notificationsOfUser(
                        reader, "?state=" + state + "&cursor=" + entry.getKey().encode());

                assertThat(ids(page)).as("%s, %s", entry.getKey(), state).isEqualTo(entry.getValue());
                assertThat(page.get("nextCursor").isNull()).isTrue();
                assertThat(page.get("previousCursor").isNull()).isTrue();
                assertThat(page.get("totalItems").asLong()).isEqualTo(3);
                assertNoOffsetFields(page);
            }
        }
    }

    /**
     * A notification created before year 1 (only possible by writing it with SQL) cannot be a cursor's boundary, since
     * a cursor holds years 1 to 9999. Its page is still answered (never a 500), with no cursor on that row's side; the
     * rows inside the cursor's years keep theirs. (Since M1.19 there are no page numbers to reach it by either.)
     */
    @Test
    void aRowCreatedBeforeYearOneIsListedWithNoCursorOnItsSide() throws Exception {
        String reader = alertReader(HAEM_CHEM);
        Subject subject = subject(HAEM_CHEM);
        Instant start = fixtureStart();
        for (int i = 0; i < 50; i++) {
            notify(reader, subject, start.plusSeconds(60L * i), null);
        }
        UUID ancient = notify(reader, subject, Instant.parse("0000-06-01T00:00:00Z"), null);

        JsonNode first = notificationsOfUser(reader, "?state=all");
        assertThat(first.get("totalItems").asLong()).isEqualTo(51);
        assertThat(ids(first)).hasSize(50).doesNotContain(ancient.toString());
        JsonNode next = notificationsOfUser(
                reader, "?state=all&cursor=" + first.get("nextCursor").asString());
        assertThat(ids(next)).containsExactly(ancient.toString());
        assertThat(next.get("nextCursor").isNull()).as("the last row").isTrue();
        assertThat(next.get("previousCursor").isNull())
                .as("no cursor before the row of 1 BC")
                .isTrue();
        assertNoOffsetFields(next);
        // M1.19: the second page by number (which also held only that row, with no cursors) is gone.
    }

    @Test
    void aMalformedCursorOrACursorWithAPageIsAFieldErrorThatEchoesNothing() throws Exception {
        String reader = alertReader(HAEM_CHEM);
        String forged = "P-7F3K9Q";
        String cursor = KeysetCursor.after(fixtureStart(), UUID.randomUUID()).encode();

        MvcResult malformed = getAs(reader, NOTIFICATIONS + "?cursor=" + forged);
        assertThat(malformed.getResponse().getStatus()).isEqualTo(400);
        assertThat(malformed.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(json(malformed).get("errors")).singleElement().satisfies(error -> {
            assertThat(error.get("field").asString()).isEqualTo(KeysetCursor.FIELD);
            assertThat(error.get("message").asString()).isEqualTo(KeysetCursor.INVALID_MESSAGE);
        });
        assertThat(malformed.getResponse().getContentAsString()).doesNotContain(forged);

        MvcResult withPage =
                getAs(reader, NOTIFICATIONS + "?state=all&" + OffsetPagingRejection.FIRST_PAGE + "&cursor=" + cursor);
        assertThat(withPage.getResponse().getStatus()).isEqualTo(400);
        // M1.19: the page number is refused as removed (it was refused as "not together with cursor" before).
        assertThat(json(withPage).get("errors")).singleElement().satisfies(error -> {
            assertThat(error.get("field").asString()).isEqualTo(OffsetPagingRejection.PARAMETER);
            assertThat(error.get("message").asString()).isEqualTo(KeysetCursor.OFFSET_PAGE_REFUSED);
        });
        assertThat(withPage.getResponse().getContentAsString()).doesNotContain(cursor);

        // Every invalid parameter is reported at once.
        MvcResult both = getAs(reader, NOTIFICATIONS + "?state=closed&cursor=" + forged);
        assertThat(both.getResponse().getStatus()).isEqualTo(400);
        List<String> fields = new ArrayList<>();
        json(both).get("errors").forEach(error -> fields.add(error.get("field").asString()));
        assertThat(fields).containsExactlyInAnyOrder("state", KeysetCursor.FIELD);

        // Data entry is refused whatever the cursor (ALERT_READ is checked first), and the refusal holds nothing.
        for (String user : List.of(HAEM_CHEM_ENTRY, SEROLOGY_ENTRY)) {
            for (String sent : List.of(cursor, forged)) {
                MvcResult refused = getAs(user, NOTIFICATIONS + "?cursor=" + sent);
                assertThat(refused.getResponse().getStatus()).as(user).isEqualTo(403);
                assertThat(refused.getResponse().getContentAsString()).doesNotContain(forged);
            }
        }
    }

    /**
     * The boundary row of a cursor is deleted before the next page is asked for. A cursor is a position (a time and an
     * id), not a reference to a row, so the next page is still the rows beyond that position: no row that existed
     * throughout is shown twice or skipped, and the totals count the rows as they are now.
     */
    @Test
    void theBoundaryRowDeletedBetweenPagesLeavesItsPositionValid() throws Exception {
        LinearRows rows = linearRows(55);
        JsonNode first = notificationsOfUser(rows.reader(), "?state=all");
        assertThat(ids(first)).isEqualTo(rows.newestFirst(54, 5));

        jdbc.sql("DELETE FROM notification WHERE id = :id")
                .param("id", rows.at(5))
                .update();

        JsonNode second = notificationsOfUser(
                rows.reader(), "?state=all&cursor=" + first.get("nextCursor").asString());
        assertThat(ids(second)).isEqualTo(rows.newestFirst(4, 0));
        assertThat(second.get("totalItems").asLong()).isEqualTo(54);
        assertNoOffsetFields(second);
        assertThat(second.get("nextCursor").isNull()).isTrue();
        // Back from the second page, 49 rows are left before it, all on the first page.
        JsonNode back = notificationsOfUser(
                rows.reader(),
                "?state=all&cursor=" + second.get("previousCursor").asString());
        assertThat(ids(back)).isEqualTo(rows.newestFirst(54, 6));
        assertThat(back.get("previousCursor").isNull()).isTrue();
        assertThat(back.get("nextCursor").isNull()).isFalse();
    }

    /**
     * Rows are added on both sides of the boundary between two pages. Going on, the walk shows the row added ahead of
     * it and never the one added behind it; walking back from the end shows every row, the new ones included, once and
     * in order.
     */
    @Test
    void rowsAddedOnBothSidesOfTheBoundaryBetweenPagesAreNeitherRepeatedNorSkipped() throws Exception {
        LinearRows rows = linearRows(55);
        JsonNode first = notificationsOfUser(rows.reader(), "?state=all");
        assertThat(ids(first)).isEqualTo(rows.newestFirst(54, 5));

        UUID behind = notify(rows.reader(), rows.subject(), rows.time(10).plusSeconds(30), null);
        UUID ahead = notify(rows.reader(), rows.subject(), rows.time(4).plusSeconds(30), null);

        JsonNode second = notificationsOfUser(
                rows.reader(), "?state=all&cursor=" + first.get("nextCursor").asString());
        List<String> expectedSecond = new ArrayList<>(List.of(ahead.toString()));
        expectedSecond.addAll(rows.newestFirst(4, 0));
        assertThat(ids(second)).isEqualTo(expectedSecond);
        assertThat(second.get("totalItems").asLong()).isEqualTo(57);
        assertThat(second.get("nextCursor").isNull()).isTrue();

        List<JsonNode> backward = walkBackward(rows.reader(), "state=all", second);
        List<String> everyRow = new ArrayList<>(rows.newestFirst(54, 11));
        everyRow.add(behind.toString());
        everyRow.addAll(rows.newestFirst(10, 5));
        everyRow.addAll(expectedSecond);
        assertThat(allIds(backward)).isEqualTo(everyRow);
        assertThat(backward).extracting(page -> page.get("items").size()).containsExactly(1, 50, 6);
        assertEnds(backward);
    }

    /**
     * A notification changes state between pages: the reader acknowledges, while paging through "open", a row already
     * shown, the boundary row itself and a row not yet shown. The cursor is a position, not a row, so the next open page
     * is the rows still open beyond it: the acknowledged row ahead is left out (it is no longer open), the boundary
     * row's position still holds, and no row that stayed open is skipped or repeated. (A page by number skipped rows
     * here, because the rows already shown moved up; page numbers are gone since M1.19.) Under "all" the same position
     * shows every row beyond it, the acknowledged one with its new state.
     */
    @Test
    void rowsAcknowledgedBetweenPagesNeitherSkipNorRepeatAnOpenRow() throws Exception {
        LinearRows rows = linearRows(55);
        JsonNode first = notificationsOfUser(rows.reader(), "?state=open");
        assertThat(ids(first)).isEqualTo(rows.newestFirst(54, 5));
        String cursor = first.get("nextCursor").asString();

        for (int row : List.of(30, 5, 3)) {
            assertThat(acknowledge(rows.reader(), rows.at(row).toString())
                            .getResponse()
                            .getStatus())
                    .isEqualTo(200);
        }

        JsonNode second = notificationsOfUser(rows.reader(), "?state=open&cursor=" + cursor);
        assertThat(ids(second))
                .containsExactly(
                        rows.at(4).toString(),
                        rows.at(2).toString(),
                        rows.at(1).toString(),
                        rows.at(0).toString());
        assertThat(second.get("totalItems").asLong()).isEqualTo(52);
        assertThat(second.get("nextCursor").isNull()).isTrue();
        JsonNode back = notificationsOfUser(
                rows.reader(),
                "?state=open&cursor=" + second.get("previousCursor").asString());
        List<String> stillOpenBefore = new ArrayList<>(rows.newestFirst(54, 31));
        stillOpenBefore.addAll(rows.newestFirst(29, 6));
        assertThat(ids(back)).isEqualTo(stillOpenBefore);
        assertThat(back.get("previousCursor").isNull()).isTrue();
        // M1.19: the contrast with the second open page by number (which moved past rows 4 and 2) is gone with it.

        JsonNode underAll = notificationsOfUser(rows.reader(), "?state=all&cursor=" + cursor);
        assertThat(ids(underAll)).isEqualTo(rows.newestFirst(4, 0));
        assertThat(underAll.get("items").get(1).get("state").asString()).isEqualTo("ACKNOWLEDGED");
        assertThat(underAll.get("totalItems").asLong()).isEqualTo(55);
    }

    /**
     * M1-U5 review round 1, finding 1 (Codex), the notifications side: a cursor's time is read at the database's
     * precision, truncated once to the microsecond, for the keyset key and the time bound alike. Twelve notifications at
     * three adjacent microseconds ({@code .123456}, {@code .123457}, {@code .123458}), four ids at each, two below and
     * two above the cursor's id; forged cursors at {@code .123456} and {@code .123457} plus 100, 500, 789 and 999
     * nanoseconds, after and before, in both states. Each page is exactly the rows beyond the truncated position, and
     * the two pages of one position together are every row once, in order.
     */
    @Test
    void aCursorTimeFinerThanAMicrosecondIsReadAtTheMicrosecondInBothDirections() throws Exception {
        String reader = alertReader(HAEM_CHEM);
        Subject subject = subject(HAEM_CHEM);
        Instant base = fixtureStart().plusNanos(123_456_000);
        UUID cursorId = new UUID(0x40L << 56, 0L);
        for (int micro = 0; micro < 3; micro++) {
            for (int k = 0; k < 4; k++) {
                // Leading byte 0x10, 0x30 (below the cursor's 0x40) or 0x50, 0x70 (above), as PostgreSQL orders uuids.
                UUID id = new UUID(
                        ((0x10L + 0x20L * k) << 56) | micro, UUID.randomUUID().getLeastSignificantBits());
                notify(id, reader, subject, base.plusNanos(1_000L * micro), null);
            }
        }
        List<String> all = expectedIds(reader, List.of(HAEM_CHEM), false, null, Integer.MAX_VALUE);
        assertThat(all).hasSize(12);

        for (String state : List.of("all", "open")) {
            for (int micro = 0; micro < 2; micro++) {
                for (int nanos : List.of(100, 500, 789, 999)) {
                    Instant forged = base.plusNanos(1_000L * micro + nanos);
                    Instant truncated = forged.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
                    List<String> expectedAfter = expectedIds(
                            reader,
                            List.of(HAEM_CHEM),
                            false,
                            KeysetCursor.after(truncated, cursorId),
                            Integer.MAX_VALUE);
                    List<String> expectedBefore = expectedIds(
                            reader,
                            List.of(HAEM_CHEM),
                            false,
                            KeysetCursor.before(truncated, cursorId),
                            Integer.MAX_VALUE);
                    // By hand: after .123456 lie the two rows there with smaller ids; after .123457 also the four at
                    // .123456.
                    assertThat(expectedAfter).hasSize(micro == 0 ? 2 : 6);

                    JsonNode after = notificationsOfUser(
                            reader,
                            "?state=" + state + "&cursor="
                                    + KeysetCursor.after(forged, cursorId).encode());
                    JsonNode before = notificationsOfUser(
                            reader,
                            "?state=" + state + "&cursor="
                                    + KeysetCursor.before(forged, cursorId).encode());

                    assertThat(ids(after)).as("after %s, %s", forged, state).isEqualTo(expectedAfter);
                    assertThat(ids(before)).as("before %s, %s", forged, state).isEqualTo(expectedBefore);
                    List<String> together = new ArrayList<>(ids(before));
                    together.addAll(ids(after));
                    assertThat(together)
                            .as("no row skipped or repeated at %s, %s", forged, state)
                            .isEqualTo(all);
                    assertThat(after.get("nextCursor").isNull()).isTrue();
                    assertThat(after.get("previousCursor").isNull()).isFalse();
                    assertThat(before.get("previousCursor").isNull()).isTrue();
                    assertThat(before.get("nextCursor").isNull()).isFalse();
                    assertThat(ids(notificationsOfUser(
                                    reader,
                                    "?state=" + state + "&cursor="
                                            + after.get("previousCursor").asString())))
                            .as("back from the page after %s, %s", forged, state)
                            .isEqualTo(expectedBefore);
                    assertThat(ids(notificationsOfUser(
                                    reader,
                                    "?state=" + state + "&cursor="
                                            + before.get("nextCursor").asString())))
                            .as("on from the page before %s, %s", forged, state)
                            .isEqualTo(expectedAfter);
                }
            }
        }
    }

    /**
     * M1-U5 privacy review, note 4: the alert departments are those where the reader holds {@code ALERT_READ}, not
     * every department the reader can see. This reader sees Serology through data entry there (no {@code ALERT_READ})
     * and holds {@code ALERT_READ} only in Haem/Chem, so the department filter alone would not hide their Serology
     * notifications (written directly; the listener never does this): only the alert-permission rule does. They never
     * appear and are never counted, on any cursor page, in the open count, or with a cursor forged on one of them in
     * either direction and either state. (The pages by number this also covered are gone since M1.19.)
     */
    @Test
    void aCursorPageNeverShowsANotificationInADepartmentTheReaderSeesWithoutAlertRead() throws Exception {
        alertReader(HAEM_CHEM); // the test-only alert reader role
        String reader = testUser(
                "alerts.reader.", Map.of(HAEM_CHEM, List.of(ALERT_READER_ROLE), SEROLOGY, List.of("DATA_ENTRY")));
        var access = accessContextOf(reader);
        assertThat(access.canSeeDepartment(SEROLOGY)).as("sees Serology").isTrue();
        assertThat(access.hasPermission(SEROLOGY, Permission.ALERT_READ)).isFalse();
        assertThat(access.hasPermission(HAEM_CHEM, Permission.ALERT_READ)).isTrue();

        Subject haemChem = subject(HAEM_CHEM);
        Subject serology = subject(SEROLOGY);
        Instant start = fixtureStart();
        List<String> hidden = new ArrayList<>();
        for (int i = 0; i < 55; i++) {
            notify(reader, haemChem, start.plusSeconds(60L * i), null);
            if (i % 5 == 0) {
                hidden.add(notify(reader, serology, start.plusSeconds(60L * i), null)
                        .toString());
            }
        }
        List<String> expected = expectedIds(reader, List.of(HAEM_CHEM), false, null, Integer.MAX_VALUE);
        assertThat(expected).hasSize(55);
        assertThat(hidden).hasSize(11);

        for (String state : List.of("all", "open")) {
            List<JsonNode> forward = walkForward(reader, "state=" + state);
            List<JsonNode> backward = walkBackward(reader, "state=" + state, forward.getLast());
            assertThat(allIds(forward)).as(state).isEqualTo(expected);
            assertThat(allIds(backward)).as(state).isEqualTo(expected);
            assertThat(forward).as(state).hasSize(2);
            for (JsonNode page : concat(forward, backward)) {
                assertThat(page.get("totalItems").asLong()).as(state).isEqualTo(55);
                assertThat(ids(page)).doesNotContainAnyElementsOf(hidden);
                page.get("items")
                        .forEach(item -> assertThat(item.at("/department/code").asString())
                                .isEqualTo("haem-chem"));
            }
            UUID serologyRow = UUID.fromString(hidden.get(5));
            Instant serologyTime = start.plusSeconds(60L * 25);
            for (KeysetCursor forged : List.of(
                    KeysetCursor.after(serologyTime, serologyRow), KeysetCursor.before(serologyTime, serologyRow))) {
                JsonNode page = notificationsOfUser(reader, "?state=" + state + "&cursor=" + forged.encode());
                assertThat(ids(page))
                        .as("%s, %s", forged.direction().text(), state)
                        .isNotEmpty()
                        .isEqualTo(
                                expectedIds(reader, List.of(HAEM_CHEM), false, forged, NotificationService.PAGE_SIZE))
                        .doesNotContainAnyElementsOf(hidden);
                assertThat(page.get("totalItems").asLong()).isEqualTo(55);
            }
        }
        assertThat(summary(reader)).as("the open count").isEqualTo(55);
    }

    // ---- keyset paging helpers (plan M1.13) ----

    /** A test-only role holding ALERT_READ alone (created once per database): never an alert recipient by role. */
    private static final String ALERT_READER_ROLE = "TEST_ALERT_READER";

    private static final java.util.concurrent.atomic.AtomicInteger FIXTURE_DAYS =
            new java.util.concurrent.atomic.AtomicInteger();

    private static final java.util.concurrent.atomic.AtomicLong RULES = new java.util.concurrent.atomic.AtomicLong();

    /** A QC run (plain SQL, no readings) of a fresh test of the department, the subject of the fixture alerts. */
    private record Subject(UUID department, UUID run) {}

    private Subject subject(UUID department) {
        return new Subject(department, sqlRun(numericTest(department), T));
    }

    /** Noon UTC on the next fixture day: 2032, three days apart. */
    private static Instant fixtureStart() {
        return Instant.parse("2032-01-01T12:00:00Z")
                .plus(java.time.Duration.ofDays(3L * FIXTURE_DAYS.getAndIncrement()));
    }

    /** A fresh reader (role-style login) holding only {@link #ALERT_READER_ROLE} in each of {@code departments}. */
    private String alertReader(UUID... departments) {
        jdbc.sql("""
                        INSERT INTO role (id, code, name, all_departments)
                        VALUES (:id, :code, 'Alert reader (test only)', false)
                        ON CONFLICT (code) DO NOTHING
                        """)
                .param("id", UUID.randomUUID())
                .param("code", ALERT_READER_ROLE)
                .update();
        jdbc.sql("""
                        INSERT INTO role_permission (role_id, permission_id)
                        SELECT r.id, p.id FROM role r, permission p WHERE r.code = :code AND p.code = 'ALERT_READ'
                        ON CONFLICT DO NOTHING
                        """).param("code", ALERT_READER_ROLE).update();
        Map<UUID, List<String>> roles = new java.util.LinkedHashMap<>();
        for (UUID department : departments) {
            roles.put(department, List.of(ALERT_READER_ROLE));
        }
        return testUser("alerts.reader.", roles);
    }

    /**
     * One notification of {@code reader} on a new alert of {@code subject}, created at {@code at}; open, or
     * acknowledged at {@code acknowledgedAt}. Returns its id.
     */
    private UUID notify(String reader, Subject subject, Instant at, Instant acknowledgedAt) {
        return notify(UUID.randomUUID(), reader, subject, at, acknowledgedAt);
    }

    /** {@link #notify(String, Subject, Instant, Instant)} with a chosen notification id. */
    private UUID notify(UUID id, String reader, Subject subject, Instant at, Instant acknowledgedAt) {
        UUID alert = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO alert_event (id, department_id, subject_type, qc_run_id, rule_code, raised_at)
                        VALUES (:id, :department, 'QC_RUN', :run, :rule, :at)
                        """)
                .param("id", alert)
                .param("department", subject.department())
                .param("run", subject.run())
                .param("rule", "KS" + RULES.incrementAndGet())
                .param("at", gy.gov.moh.nphrl.labplatform.SqlFixtures.utc(at))
                .update();
        jdbc.sql("""
                        INSERT INTO notification (id, alert_event_id, recipient_user_id, department_id, created_at,
                                                  acknowledged_at)
                        VALUES (:id, :alert, :user, :department, :at, :acknowledgedAt)
                        """)
                .param("id", id)
                .param("alert", alert)
                .param("user", userId(reader))
                .param("department", subject.department())
                .param("at", gy.gov.moh.nphrl.labplatform.SqlFixtures.utc(at))
                .param(
                        "acknowledgedAt",
                        acknowledgedAt == null ? null : gy.gov.moh.nphrl.labplatform.SqlFixtures.utc(acknowledgedAt),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .update();
        return id;
    }

    /**
     * 120 notifications of a fresh Haem/Chem reader one minute apart; every third ({@code i % 3 == 0}, 40 rows) is
     * acknowledged.
     */
    private record MixedRows(String reader, NotificationsApiIT test) {

        List<String> expected(boolean openOnly, KeysetCursor position) {
            return test.expectedIds(
                    reader,
                    List.of(HAEM_CHEM),
                    openOnly,
                    position,
                    position == null ? Integer.MAX_VALUE : NotificationService.PAGE_SIZE);
        }
    }

    private MixedRows mixedRows() {
        String reader = alertReader(HAEM_CHEM);
        Subject subject = subject(HAEM_CHEM);
        Instant start = fixtureStart();
        for (int i = 0; i < 120; i++) {
            Instant at = start.plusSeconds(60L * i);
            notify(reader, subject, at, i % 3 == 0 ? at.plusSeconds(5) : null);
        }
        return new MixedRows(reader, this);
    }

    /**
     * {@code count} open notifications of a fresh Haem/Chem reader, row {@code i} created {@code i} minutes after the
     * fixture start (so row 0 is the oldest, and the newest row comes first in the list).
     */
    private record LinearRows(String reader, Subject subject, Instant start, List<UUID> oldestFirst) {

        Instant time(int i) {
            return start.plusSeconds(60L * i);
        }

        UUID at(int i) {
            return oldestFirst.get(i);
        }

        /** The ids of rows {@code from} down to {@code to}, newest first. */
        List<String> newestFirst(int from, int to) {
            List<String> ids = new ArrayList<>();
            for (int i = from; i >= to; i--) {
                ids.add(at(i).toString());
            }
            return ids;
        }
    }

    private LinearRows linearRows(int count) {
        String reader = alertReader(HAEM_CHEM);
        Subject subject = subject(HAEM_CHEM);
        Instant start = fixtureStart();
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ids.add(notify(reader, subject, start.plusSeconds(60L * i), null));
        }
        return new LinearRows(reader, subject, start, ids);
    }

    /**
     * The ids of the page the list must return: at most {@code limit} of the reader's notifications in
     * {@code departments} (open ones only, where asked) beyond {@code position} (all from the start without one), the
     * nearest ones, newest first.
     */
    List<String> expectedIds(
            String reader, List<UUID> departments, boolean openOnly, KeysetCursor position, int limit) {
        boolean before = position != null && position.direction() == KeysetCursor.Direction.BEFORE;
        StringBuilder sql = new StringBuilder(
                "SELECT id::text FROM notification WHERE recipient_user_id = :user AND department_id IN (:departments)");
        Map<String, Object> params = new java.util.HashMap<>();
        params.put("user", userId(reader));
        params.put("departments", departments);
        if (openOnly) {
            sql.append(" AND acknowledged_at IS NULL");
        }
        if (position != null) {
            sql.append(" AND (created_at, id) ").append(before ? ">" : "<").append(" (:at, :id)");
            params.put("at", gy.gov.moh.nphrl.labplatform.SqlFixtures.utc(position.at()));
            params.put("id", position.id());
        }
        String direction = before ? "ASC" : "DESC";
        sql.append(" ORDER BY created_at ")
                .append(direction)
                .append(", id ")
                .append(direction)
                .append(" LIMIT :limit");
        params.put("limit", limit);
        List<String> ids =
                jdbc.sql(sql.toString()).params(params).query(String.class).list();
        return before ? ids.reversed() : ids;
    }

    /** Pages from the first, following nextCursor until it is null. */
    private List<JsonNode> walkForward(String reader, String query) throws Exception {
        List<JsonNode> pages = new ArrayList<>();
        JsonNode page = notificationsOfUser(reader, "?" + query);
        pages.add(page);
        while (!cursorOf(page, "nextCursor").isNull()) {
            assertThat(pages).as("a walk that does not end").hasSizeLessThan(100);
            page = notificationsOfUser(
                    reader, "?" + query + "&cursor=" + page.get("nextCursor").asString());
            pages.add(page);
        }
        return pages;
    }

    /** {@code last} and the pages before it, following previousCursor until it is null; first page first. */
    private List<JsonNode> walkBackward(String reader, String query, JsonNode last) throws Exception {
        List<JsonNode> pages = new ArrayList<>();
        JsonNode page = last;
        pages.addFirst(page);
        while (!cursorOf(page, "previousCursor").isNull()) {
            assertThat(pages).as("a walk that does not end").hasSizeLessThan(100);
            page = notificationsOfUser(
                    reader,
                    "?" + query + "&cursor=" + page.get("previousCursor").asString());
            pages.addFirst(page);
        }
        return pages;
    }

    /** The cursor field, which every page has (a string, or null at that end). */
    private static JsonNode cursorOf(JsonNode page, String field) {
        assertThat(page.has(field)).as(field).isTrue();
        return page.get(field);
    }

    /** No previous page on the first, no next page on the last, both on every other page; no offset field (M1.19). */
    private static void assertEnds(List<JsonNode> pages) {
        for (int i = 0; i < pages.size(); i++) {
            assertThat(cursorOf(pages.get(i), "previousCursor").isNull())
                    .as("previous of page %d", i)
                    .isEqualTo(i == 0);
            assertThat(cursorOf(pages.get(i), "nextCursor").isNull())
                    .as("next of page %d", i)
                    .isEqualTo(i == pages.size() - 1);
            assertNoOffsetFields(pages.get(i));
        }
    }

    private static List<String> ids(JsonNode page) {
        List<String> ids = new ArrayList<>();
        page.get("items").forEach(item -> ids.add(item.get("id").asString()));
        return ids;
    }

    private static List<String> allIds(List<JsonNode> pages) {
        List<String> all = new ArrayList<>();
        pages.forEach(page -> all.addAll(ids(page)));
        return all;
    }

    private static List<JsonNode> concat(List<JsonNode> first, List<JsonNode> second) {
        List<JsonNode> all = new ArrayList<>(first);
        all.addAll(second);
        return all;
    }

    // ---- helpers ----

    private MvcResult acknowledge(String username, String id) throws Exception {
        return mockMvc.perform(post(NOTIFICATIONS + "/" + id + "/acknowledge")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(username)))
                .andReturn();
    }

    private long summary(String username) throws Exception {
        MvcResult result = getAs(username, NOTIFICATIONS + "/summary");
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        return json(result).get("open").asLong();
    }

    /** The {@code NOTIFICATION_ACKNOWLEDGED} audit rows of one notification. */
    private List<java.util.Map<String, Object>> acknowledgementAudit(String notificationId) {
        return jdbc.sql("""
                        SELECT entity_type, department_id, actor_id, diff::text AS diff, occurred_at
                          FROM audit_event
                         WHERE action = 'NOTIFICATION_ACKNOWLEDGED' AND entity_id = CAST(:id AS uuid)
                        """).param("id", notificationId).query().listOfRows();
    }

    private long version(String notificationId) {
        return jdbc.sql("SELECT version FROM notification WHERE id = CAST(:id AS uuid)")
                .param("id", notificationId)
                .query(Long.class)
                .single();
    }

    /** The stored acknowledgement time; null while open (the row must exist). */
    private Instant acknowledgedAt(UUID notification) {
        List<Instant> found = jdbc.sql("SELECT acknowledged_at FROM notification WHERE id = :id")
                .param("id", notification)
                .query((rs, row) -> {
                    java.sql.Timestamp value = rs.getTimestamp(1);
                    return value == null ? null : value.toInstant();
                })
                .list();
        assertThat(found).hasSize(1);
        return found.getFirst();
    }

    /**
     * The item of {@code page} about {@code run}, or null; the page must hold all of the user's recent items. Items of
     * other subject types (a RESULT subject has no run id, S3b.11) are skipped.
     */
    private static JsonNode itemOfRun(JsonNode page, UUID run) {
        return itemWith(page, "runId", run);
    }

    /** The item of {@code page} whose subject's {@code field} is {@code id}, or null. */
    private static JsonNode itemWith(JsonNode page, String field, UUID id) {
        for (JsonNode item : page.get("items")) {
            JsonNode value = item.path("subject").path(field);
            if (value.isString() && id.toString().equals(value.stringValue())) {
                return item;
            }
        }
        return null;
    }
}
