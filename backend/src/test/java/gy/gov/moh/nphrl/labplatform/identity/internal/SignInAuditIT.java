package gy.gov.moh.nphrl.labplatform.identity.internal;

import static gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.signIn;
import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.identity.SignInRefusalReason;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The refused sign-ins of the local session sign-in (main-application plan M3.11, section 5a (g)): one
 * {@code SIGN_IN_REFUSED} row per refusal of a known account, with its reason and the account as actor; none for an
 * unknown username and none for a success; and a refusal's row survives a rollback of the transaction around it,
 * because {@link SignInAudit} writes it in its own.
 *
 * <p>Planted fault (M3.11b): {@link SignInAudit} with {@code PROPAGATION_REQUIRED} (the refusal's row written in the
 * caller's transaction) turns {@link #aRefusalsRowSurvivesTheRollbackAroundIt} red.
 */
class SignInAuditIT extends DepartmentIsolationIT {

    @Autowired
    private SignInAudit signInAudit;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void aWrongPasswordForAKnownAccountWritesOneRowWithItsReason() throws Exception {
        UUID user = userId(SEROLOGY_HEAD);
        int before = refusals(user);

        MvcResult result =
                signIn(mockMvc, SEROLOGY_HEAD, "synthetic-wrong-password", SessionTestSupport.TEST_CSRF_TOKEN, null);

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(refusals(user)).isEqualTo(before + 1);
        assertThat(latestReason(user)).isEqualTo("WRONG_PASSWORD");
        assertThat(latestRow(user)).containsExactly("USER_SESSION", "null", "null");
    }

    @Test
    void aDisabledAccountWithItsPasswordWritesOneDisabledRow() throws Exception {
        UUID user = userId(HAEM_CHEM_ENTRY);
        int before = refusals(user);
        setEnabled(user, false);
        try {
            MvcResult result =
                    signIn(mockMvc, HAEM_CHEM_ENTRY, SEED_PASSWORD, SessionTestSupport.TEST_CSRF_TOKEN, null);

            assertThat(result.getResponse().getStatus()).isEqualTo(401);
            assertThat(refusals(user)).isEqualTo(before + 1);
            assertThat(latestReason(user)).isEqualTo("DISABLED");
        } finally {
            setEnabled(user, true);
        }
    }

    @Test
    void anUnknownUsernameWritesNoRow() throws Exception {
        int before = allRefusals();

        MvcResult result =
                signIn(mockMvc, "nobody.at.all", "synthetic-wrong-password", SessionTestSupport.TEST_CSRF_TOKEN, null);

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(allRefusals()).isEqualTo(before);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_event WHERE diff::text LIKE '%nobody.at.all%'")
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    @Test
    void aSuccessfulSignInWritesSignedInAndNoRefusal() throws Exception {
        UUID user = userId(SEROLOGY_ENTRY);
        int refusalsBefore = refusals(user);
        int signedInBefore = count("SIGNED_IN", user);

        MvcResult result = signIn(mockMvc, SEROLOGY_ENTRY, SEED_PASSWORD, SessionTestSupport.TEST_CSRF_TOKEN, null);

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(refusals(user)).isEqualTo(refusalsBefore);
        assertThat(count("SIGNED_IN", user)).isEqualTo(signedInBefore + 1);
    }

    @Test
    void aRefusalsRowSurvivesTheRollbackAroundIt() {
        UUID user = userId(DIRECTOR);
        int before = refusals(user);
        TransactionTemplate outer = new TransactionTemplate(transactionManager);

        outer.executeWithoutResult(status -> {
            signInAudit.refused(user, SignInRefusalReason.WRONG_PASSWORD);
            status.setRollbackOnly();
        });

        assertThat(refusals(user)).as("committed in its own transaction").isEqualTo(before + 1);
    }

    private int refusals(UUID user) {
        return count("SIGN_IN_REFUSED", user);
    }

    private int count(String action, UUID user) {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = :action AND actor_id = :user")
                .param("action", action)
                .param("user", user)
                .query(Integer.class)
                .single();
    }

    private int allRefusals() {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'SIGN_IN_REFUSED'")
                .query(Integer.class)
                .single();
    }

    private String latestReason(UUID user) {
        return jdbc.sql("""
                        SELECT diff ->> 'reason' FROM audit_event
                        WHERE action = 'SIGN_IN_REFUSED' AND actor_id = :user
                        ORDER BY occurred_at DESC, id DESC LIMIT 1
                        """).param("user", user).query(String.class).single();
    }

    /** Entity type, entity id and department of the latest refusal (the ids as text, "null" when absent). */
    private List<String> latestRow(UUID user) {
        return jdbc.sql("""
                        SELECT entity_type, coalesce(entity_id::text, 'null') AS entity,
                               coalesce(department_id::text, 'null') AS department
                        FROM audit_event
                        WHERE action = 'SIGN_IN_REFUSED' AND actor_id = :user
                        ORDER BY occurred_at DESC, id DESC LIMIT 1
                        """)
                .param("user", user)
                .query((rs, row) -> List.of(rs.getString(1), rs.getString(2), rs.getString(3)))
                .single();
    }

    private void setEnabled(UUID user, boolean enabled) {
        jdbc.sql("UPDATE app_user SET enabled = :enabled WHERE id = :id")
                .param("enabled", enabled)
                .param("id", user)
                .update();
        identityLookup.evict(user);
    }
}
