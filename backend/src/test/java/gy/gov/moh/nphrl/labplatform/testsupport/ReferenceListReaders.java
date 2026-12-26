package gy.gov.moh.nphrl.labplatform.testsupport;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * Two signed-in logins for the "every signed-in role sees the same reference list" cases (main-application plan, stage
 * 6, M6.9; register item 177 (a)): a holder of the quality assurance role (laboratory-wide, no department: migration
 * V54's role, with its two permissions only) and a login with no grant at all. Created once per database (the inserts
 * skip a row that exists), with the given fake test password; role-style logins, no person's name. A plain helper: no
 * Spring stereotype.
 */
public final class ReferenceListReaders {

    /** The quality assurance holder's login. */
    public static final String QUALITY_ASSURANCE = "qa.reference.reader";

    /** A login with no department and no role. */
    public static final String NO_DEPARTMENT = "nodept.reference.reader";

    private ReferenceListReaders() {}

    /** Makes sure both logins exist on this database, the first holding the quality assurance role. */
    public static void ensure(JdbcClient jdbc, String password) {
        String hash = new BCryptPasswordEncoder().encode(password);
        for (String username : new String[] {QUALITY_ASSURANCE, NO_DEPARTMENT}) {
            jdbc.sql("""
                            INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                            VALUES (:id, :username, :hash, 'Reference list reader (test only)', true, now())
                            ON CONFLICT (username) DO NOTHING
                            """)
                    .param("id", UUID.randomUUID())
                    .param("username", username)
                    .param("hash", hash)
                    .update();
        }
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, u.id, CAST(NULL AS uuid), r.id, r.all_departments
                          FROM app_user u, role r
                         WHERE u.username = :username AND r.code = 'QUALITY_ASSURANCE'
                           AND NOT EXISTS (SELECT 1 FROM user_department_role g WHERE g.user_id = u.id)
                        """)
                .param("id", UUID.randomUUID())
                .param("username", QUALITY_ASSURANCE)
                .update();
    }
}
