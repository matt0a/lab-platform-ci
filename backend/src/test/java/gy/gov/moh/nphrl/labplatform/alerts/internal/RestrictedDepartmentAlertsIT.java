package gy.gov.moh.nphrl.labplatform.alerts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.email.EmailMessage;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.AlertRecipients;
import java.util.ArrayList;
import java.util.List;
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
 *       or open count, and acknowledging it is 404 with no change.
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
                        INSERT INTO department (id, code, name, sensitivity, restricted)
                        VALUES (:id, :code, 'Restricted fixture (test only)', 'SENSITIVE', true)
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
