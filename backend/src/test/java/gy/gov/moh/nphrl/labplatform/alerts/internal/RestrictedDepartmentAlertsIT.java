package gy.gov.moh.nphrl.labplatform.alerts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.email.EmailMessage;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.AlertRecipients;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * QC alerts in a restricted department (plan S3.3 with S3b.1; privacy review of S3.3, round 1, finding 1). The same
 * test-only restricted department and logins as {@code RestrictedDepartmentSupport} (S3b.1), in a database of its own
 * (the property below separates the context), so the restricted department never reaches the shared database:
 *
 * <ul>
 *   <li>a rejected run there notifies its own lab head and the Director, never the Admin (whose all-departments grant
 *       does not cover it) nor an Admin who also holds a Data entry grant there;
 *   <li>a Director role without {@code RESTRICTED_DEPARTMENT_ACCESS} would not be a recipient there (the lookup follows
 *       the effective-permission rule, not the role name alone);
 *   <li>a notification written directly for the Admin in the restricted department never appears in the Admin's list
 *       or open count, and acknowledging it is 404 with no change;
 *   <li>(main-application plan M3.7) in a sealed fixture department a QC alert notifies its lab head and not the
 *       Director; a restricted, unsealed department still reaches the Director; a department missing from the catalog
 *       counts as sealed; and a Director's email queued before the department is sealed is not sent by M2.9's
 *       dispatch recheck, while the lab head's is.
 * </ul>
 */
@TestPropertySource(properties = "labplatform.test.fixture=restricted-department-alerts")
class RestrictedDepartmentAlertsIT extends AlertsSupport {

    static final UUID RESTRICTED = UUID.fromString("01900000-0000-7000-8000-0000000001f1");
    static final String RESTRICTED_CODE = "restricted-fixture";

    static final String RESTRICTED_HEAD = "restricted.head";
    static final String RESTRICTED_ENTRY = "restricted.entry";
    static final String MIXED_ADMIN = "mixed.admin";

    @Autowired
    private AlertRecipients recipients;

    @BeforeEach
    void restrictedDepartmentFixture() {
        jdbc.sql("""
                        INSERT INTO department (id, code, name, sensitivity, restricted, sealed, identified_view)
                        VALUES (:id, :code, 'Restricted fixture (test only)', 'SENSITIVE', true, false, false)
                        ON CONFLICT (id) DO NOTHING
                        """).param("id", RESTRICTED).param("code", RESTRICTED_CODE).update();
        user(RESTRICTED_HEAD, List.of(new Grant("LAB_HEAD", RESTRICTED)));
        user(RESTRICTED_ENTRY, List.of(new Grant("DATA_ENTRY", RESTRICTED)));
        user(MIXED_ADMIN, List.of(new Grant("ADMIN", null), new Grant("DATA_ENTRY", RESTRICTED)));
        identityLookup.evictAll();
        accessContexts.evictDepartments();
    }

    @Test
    void aRejectedRunInTheRestrictedDepartmentNotifiesItsHeadAndTheDirectorNeverTheAdmin() throws Exception {
        QcTest test = numericTest(RESTRICTED);
        UUID level1 = lot(test, 1);

        UUID run = enterRun(RESTRICTED_ENTRY, test, T, List.of(reading(level1, 104)));
        awaitDeliveries(run);

        assertThat(alertRules(run)).containsExactly("1-3s");
        List<String> notified =
                jdbc.sql("""
                        SELECT u.username FROM notification n
                          JOIN alert_event a ON a.id = n.alert_event_id
                          JOIN app_user u ON u.id = n.recipient_user_id
                         WHERE a.qc_run_id = :run
                        """).param("run", run).query(String.class).list();
        assertThat(notified)
                .containsExactlyInAnyOrder(RESTRICTED_HEAD, DIRECTOR)
                .doesNotContain(ADMIN, MIXED_ADMIN, RESTRICTED_ENTRY, HAEM_CHEM_HEAD, SEROLOGY_HEAD);
        drainEmailJobs(); // M2.10: the emails are jobs; one complete drain after the delivery completed
        assertThat(emailsOf(run, emails.sent()))
                .extracting(EmailMessage::recipientRole)
                .containsExactlyInAnyOrder("Lab head", "Director");

        for (String user : List.of(RESTRICTED_HEAD, DIRECTOR)) {
            assertThat(runsListed(user)).as("%s sees it", user).contains(run.toString());
        }
        for (String user : List.of(ADMIN, MIXED_ADMIN)) {
            assertThat(runsListed(user)).as("%s does not", user).doesNotContain(run.toString());
        }
    }

    /**
     * The effective-permission rule, not the role name: with {@code RESTRICTED_DEPARTMENT_ACCESS} taken from the
     * Director role for a moment, the Director is still a recipient in Haem/Chem but no longer in the restricted
     * department.
     */
    @Test
    void aDirectorRoleWithoutRestrictedAccessIsNoRecipientInTheRestrictedDepartment() {
        UUID director = userId(DIRECTOR);
        assertThat(recipientIds(RESTRICTED)).contains(director).contains(userId(RESTRICTED_HEAD));
        String revoke = """
                DELETE FROM role_permission
                 WHERE role_id = (SELECT id FROM role WHERE code = 'DIRECTOR')
                   AND permission_id = (SELECT id FROM permission WHERE code = 'RESTRICTED_DEPARTMENT_ACCESS')
                """;
        String restore = """
                INSERT INTO role_permission (role_id, permission_id)
                SELECT r.id, p.id FROM role r, permission p
                 WHERE r.code = 'DIRECTOR' AND p.code = 'RESTRICTED_DEPARTMENT_ACCESS'
                ON CONFLICT DO NOTHING
                """;
        try {
            assertThat(jdbc.sql(revoke).update()).isOne();
            identityLookup.evictAll();

            assertThat(recipientIds(RESTRICTED)).doesNotContain(director).contains(userId(RESTRICTED_HEAD));
            assertThat(recipientIds(HAEM_CHEM)).contains(director);
        } finally {
            jdbc.sql(restore).update();
            identityLookup.evictAll();
        }
        assertThat(recipientIds(RESTRICTED)).contains(director);
    }

    @Test
    void aNotificationForTheAdminInTheRestrictedDepartmentIsHiddenAndCannotBeAcknowledged() throws Exception {
        QcTest test = numericTest(RESTRICTED);
        UUID run = sqlRun(test, T);
        UUID alert = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO alert_event (id, department_id, subject_type, qc_run_id, rule_code, raised_at)
                        VALUES (:id, :department, 'QC_RUN', :run, '1-3s', now())
                        """)
                .param("id", alert)
                .param("department", RESTRICTED)
                .param("run", run)
                .update();
        long adminOpenBefore = summary(ADMIN);
        long mixedOpenBefore = summary(MIXED_ADMIN);
        List<UUID> written = new ArrayList<>();
        for (String user : List.of(ADMIN, MIXED_ADMIN)) {
            UUID id = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO notification (id, alert_event_id, recipient_user_id, department_id, created_at)
                            VALUES (:id, :alert, :user, :department, now())
                            """)
                    .param("id", id)
                    .param("alert", alert)
                    .param("user", userId(user))
                    .param("department", RESTRICTED)
                    .update();
            written.add(id);
        }

        assertThat(runsListed(ADMIN)).doesNotContain(run.toString());
        assertThat(runsListed(MIXED_ADMIN)).doesNotContain(run.toString());
        assertThat(summary(ADMIN)).isEqualTo(adminOpenBefore);
        assertThat(summary(MIXED_ADMIN)).isEqualTo(mixedOpenBefore);
        MvcResult adminAck = acknowledge(ADMIN, written.get(0).toString());
        MvcResult mixedAck = acknowledge(MIXED_ADMIN, written.get(1).toString());
        assertThat(adminAck.getResponse().getStatus()).isEqualTo(404);
        assertThat(mixedAck.getResponse().getStatus()).isEqualTo(404);
        assertThat(withoutInstance(adminAck))
                .as("the same answer as an id that does not exist")
                .isEqualTo(withoutInstance(acknowledge(ADMIN, UUID.randomUUID().toString())));
        assertThat(jdbc.sql("SELECT count(*) FROM notification WHERE id IN (:ids) AND acknowledged_at IS NOT NULL")
                        .param("ids", written)
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM audit_event WHERE entity_id IN (:ids)")
                        .param("ids", written)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    // ---- sealed departments (main-application plan M3.7, section 5a (e)) ----

    static final UUID SEALED = UUID.fromString("01900000-0000-7000-8000-0000000001f6");
    static final String SEALED_CODE = "sealed-alerts-fixture";
    static final String SEALED_HEAD = "sealed.head";
    static final String SEALED_ENTRY = "sealed.entry";

    /** Restricted and unsealed until a test seals it (and unseals it again in {@code finally}). */
    static final UUID SEALABLE = UUID.fromString("01900000-0000-7000-8000-0000000001f7");

    static final String SEALABLE_CODE = "sealable-fixture";
    static final String SEALABLE_HEAD = "sealable.head";
    static final String SEALABLE_ENTRY = "sealable.entry";

    /**
     * In a sealed department a QC alert notifies its lab head and never the Director (nor the Admin), by notification,
     * by email and in the lists; the lookup itself answers the lab head only. Positive control in the same test: the
     * Director is a recipient of the restricted, unsealed department.
     */
    @Test
    void aQcAlertInASealedDepartmentNotifiesItsLabHeadAndNotTheDirector() throws Exception {
        sealedFixtures();
        QcTest test = numericTest(SEALED);
        UUID level1 = lot(test, 1);

        UUID run = enterRun(SEALED_ENTRY, test, T, List.of(reading(level1, 104)));
        awaitDeliveries(run);

        assertThat(alertRules(run)).containsExactly("1-3s");
        assertThat(notifiedLogins(run)).containsExactly(SEALED_HEAD);
        drainEmailJobs();
        assertThat(emailsOf(run, emails.sent()))
                .extracting(EmailMessage::recipientRole)
                .containsExactly("Lab head");
        assertThat(runsListed(SEALED_HEAD)).contains(run.toString());
        assertThat(runsListed(DIRECTOR)).doesNotContain(run.toString());

        assertThat(recipientIds(SEALED)).containsExactly(userId(SEALED_HEAD));
        assertThat(recipientIds(RESTRICTED)).as("positive control").contains(userId(DIRECTOR));
    }

    /** A restricted department that is not sealed still reaches the Director (the role holds restricted access). */
    @Test
    void aRestrictedUnsealedDepartmentStillReachesTheDirector() {
        sealedFixtures();
        assertThat(accessContexts.catalog().isSealed(RESTRICTED)).isFalse();
        assertThat(accessContexts.catalog().isRestricted(RESTRICTED)).isTrue();
        assertThat(recipientIds(RESTRICTED))
                .contains(userId(DIRECTOR), userId(RESTRICTED_HEAD))
                .doesNotContain(userId(ADMIN), userId(MIXED_ADMIN));
        assertThat(recipientIds(SEALABLE)).contains(userId(DIRECTOR), userId(SEALABLE_HEAD));
    }

    /**
     * A department the catalog does not know counts as sealed (fail closed): with the catalog read before the
     * department was added, its alerts reach only its lab head, although it is neither restricted nor sealed; once the
     * catalog is read again, the Director is a recipient too (the positive control). The department is sealed
     * afterwards (with the eviction), so no later test of this class meets it unsealed.
     */
    @Test
    void aDepartmentMissingFromTheCatalogCountsAsSealed() {
        accessContexts.catalog(); // read now, before the department exists
        UUID late = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO department (id, code, name, sensitivity, restricted, sealed, identified_view)
                        VALUES (:id, :code, 'Late fixture (test only)', 'STANDARD', false, false, false)
                        """)
                .param("id", late)
                .param("code", "late-" + Long.toString(System.nanoTime(), 36))
                .update();
        try {
            String lateHead = testUser("late.head.", Map.of(late, List.of("LAB_HEAD")));

            assertThat(accessContexts.catalog().departments())
                    .as("the catalog is stale")
                    .doesNotContain(late);
            assertThat(recipientIds(late)).containsExactly(userId(lateHead));

            accessContexts.evictDepartments();
            assertThat(recipientIds(late)).contains(userId(DIRECTOR), userId(lateHead));
        } finally {
            jdbc.sql("UPDATE department SET restricted = true, sealed = true WHERE id = :id")
                    .param("id", late)
                    .update();
            accessContexts.evictDepartments();
        }
    }

    /**
     * M2.9's dispatch recheck: a QC alert raised while the department was unsealed queues the Director's email and the
     * lab head's; the department is then sealed (the fixture flips the flag and evicts the catalog) before the queue is
     * drained. The Director's job ends {@code DONE} with {@code RECIPIENT_NO_LONGER_ELIGIBLE} and nothing reaches the
     * sender for it; the lab head's email is sent.
     */
    @Test
    void aDirectorsEmailQueuedBeforeTheDepartmentIsSealedIsNotSentAndTheLabHeadsIs() throws Exception {
        sealedFixtures();
        QcTest test = numericTest(SEALABLE);
        UUID level1 = lot(test, 1);
        UUID run = enterRun(SEALABLE_ENTRY, test, T, List.of(reading(level1, 104)));
        awaitDeliveries(run);
        assertThat(notifiedLogins(run))
                .as("raised while unsealed: the Director is notified")
                .containsExactlyInAnyOrder(SEALABLE_HEAD, DIRECTOR);
        UUID forDirector = notificationOf(run, DIRECTOR);
        UUID forHead = notificationOf(run, SEALABLE_HEAD);
        assertThat(jobOf(forDirector)).as("queued, not yet sent").isEqualTo("QUEUED|null");
        assertThat(jobOf(forHead)).isEqualTo("QUEUED|null");

        try {
            seal(SEALABLE, true);
            drainEmailJobs();

            assertThat(emails.attempted())
                    .extracting(EmailMessage::idempotencyKey)
                    .as("nothing reaches the sender for the Director")
                    .doesNotContain("alert-email/" + forDirector);
            assertThat(emails.sent()).extracting(EmailMessage::idempotencyKey).contains("alert-email/" + forHead);
            assertThat(emailsOf(run, emails.sent()))
                    .extracting(EmailMessage::recipientRole)
                    .containsExactly("Lab head");
            assertThat(jobOf(forDirector)).isEqualTo("DONE|" + AlertEmailJobHandler.RECIPIENT_NO_LONGER_ELIGIBLE);
            assertThat(jobOf(forHead)).isEqualTo("DONE|null");
            assertNothingPending();
        } finally {
            seal(SEALABLE, false);
        }
    }

    /** The sealed and the sealable fixture departments with their lab heads and data entry logins. */
    private void sealedFixtures() {
        jdbc.sql("""
                        INSERT INTO department (id, code, name, sensitivity, restricted, sealed, identified_view)
                        VALUES (:id, :code, 'Sealed fixture (test only)', 'SENSITIVE', true, true, false)
                        ON CONFLICT (id) DO NOTHING
                        """).param("id", SEALED).param("code", SEALED_CODE).update();
        jdbc.sql("""
                        INSERT INTO department (id, code, name, sensitivity, restricted, sealed, identified_view)
                        VALUES (:id, :code, 'Sealable fixture (test only)', 'SENSITIVE', true, false, false)
                        ON CONFLICT (id) DO NOTHING
                        """).param("id", SEALABLE).param("code", SEALABLE_CODE).update();
        user(SEALED_HEAD, List.of(new Grant("LAB_HEAD", SEALED)));
        user(SEALED_ENTRY, List.of(new Grant("DATA_ENTRY", SEALED)));
        user(SEALABLE_HEAD, List.of(new Grant("LAB_HEAD", SEALABLE)));
        user(SEALABLE_ENTRY, List.of(new Grant("DATA_ENTRY", SEALABLE)));
        identityLookup.evictAll();
        accessContexts.evictDepartments();
    }

    /**
     * Sets the department's sealed flag (it is restricted, as the CHECK of migration add_department_sealed requires)
     * and evicts the catalog.
     */
    private void seal(UUID department, boolean sealed) {
        jdbc.sql("UPDATE department SET sealed = :sealed WHERE id = :id")
                .param("sealed", sealed)
                .param("id", department)
                .update();
        accessContexts.evictDepartments();
    }

    /** The login of each notification's recipient of the run's alerts. */
    private List<String> notifiedLogins(UUID run) {
        return jdbc.sql("""
                        SELECT u.username FROM notification n
                          JOIN alert_event a ON a.id = n.alert_event_id
                          JOIN app_user u ON u.id = n.recipient_user_id
                         WHERE a.qc_run_id = :run
                        """).param("run", run).query(String.class).list();
    }

    /** The one notification of the run's alerts for {@code username}. */
    private UUID notificationOf(UUID run, String username) {
        return jdbc.sql("""
                        SELECT n.id FROM notification n JOIN alert_event a ON a.id = n.alert_event_id
                         WHERE a.qc_run_id = :run AND n.recipient_user_id = :user
                        """)
                .param("run", run)
                .param("user", userId(username))
                .query(UUID.class)
                .single();
    }

    /** {@code status|outcome_code} of the one alert email job of a notification. */
    private String jobOf(UUID notification) {
        return jdbc.sql("""
                        SELECT status || '|' || coalesce(outcome_code, 'null') FROM job
                         WHERE kind = 'alert-email' AND payload ->> 'notificationId' = :notification
                        """)
                .param("notification", notification.toString())
                .query(String.class)
                .single();
    }

    // ---- helpers ----

    record Grant(String role, UUID department) {}

    /** A role login with the seed password and these grants (created once per database). */
    private void user(String username, List<Grant> grants) {
        boolean exists = jdbc.sql("SELECT count(*) FROM app_user WHERE username = :username")
                        .param("username", username)
                        .query(Long.class)
                        .single()
                > 0;
        if (exists) {
            return;
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Synthetic test login', true, now())
                        """)
                .param("id", id)
                .param("username", username)
                .param("hash", new BCryptPasswordEncoder().encode(SEED_PASSWORD))
                .update();
        for (Grant grant : grants) {
            jdbc.sql("""
                            INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                            SELECT :id, :user, CAST(:department AS uuid), r.id, r.all_departments
                              FROM role r WHERE r.code = :role
                            """)
                    .param("id", UUID.randomUUID())
                    .param("user", id)
                    .param("department", grant.department())
                    .param("role", grant.role())
                    .update();
        }
    }

    /** The run ids of every notification in the user's list (all states, first page). */
    private List<String> runsListed(String username) throws Exception {
        JsonNode page = notificationsOfUser(username, "?state=all");
        List<String> runs = new ArrayList<>();
        page.get("items")
                .forEach(item -> runs.add(item.get("subject").get("runId").asString()));
        return runs;
    }

    private List<UUID> recipientIds(UUID department) {
        return AccessContextHolder.callInDepartmentTask(
                department,
                QcAlertListener.SCOPE_REASON,
                QcAlertHandler.TASK_PERMISSIONS,
                () -> new TransactionTemplate(transactionManager)
                        .execute(status -> recipients.qcAlertRecipients(department).stream()
                                .map(AlertRecipients.Recipient::userId)
                                .toList()));
    }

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
}
