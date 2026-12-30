package gy.gov.moh.nphrl.labplatform.testsupport;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * Two signed-in logins for the "every signed-in role sees the same reference list" cases (main-application plan, stage
 * 6, M6.9; register item 177 (a)): a holder of the quality assurance role (laboratory-wide, no department: migration
 * V54's role, with its two permissions only) and a login with no grant at all. Created once per database (the inserts
 * skip a row that exists), with the given fake test password; role-style logins, no person's name. A plain helper: no
 * Spring stereotype.
 *
 * <p>Because the inserts keep a login of the same name that is already there, {@link #ensure} then checks the grants
 * of the two rows it finds (register item 177 (i), unit M6-U4's first commit): the quality assurance login must hold
 * exactly one grant, the quality assurance role for all departments with no department, and the other login none. A
 * row of the same name made elsewhere with another role or a department fails loudly here, instead of quietly turning
 * a case about these two logins into a case about some other login.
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
        List<String> qualityAssurance = grants(jdbc, QUALITY_ASSURANCE);
        if (!qualityAssurance.equals(List.of("QUALITY_ASSURANCE all-departments no-department"))) {
            throw new IllegalStateException("The login " + QUALITY_ASSURANCE + " exists with other grants than the"
                    + " quality assurance role alone: " + qualityAssurance);
        }
        List<String> noDepartment = grants(jdbc, NO_DEPARTMENT);
        if (!noDepartment.isEmpty()) {
            throw new IllegalStateException(
                    "The login " + NO_DEPARTMENT + " exists with grants it must not hold: " + noDepartment);
        }
    }

    /** Each grant of the login as "ROLE_CODE all-departments|one-department no-department|department". */
    private static List<String> grants(JdbcClient jdbc, String username) {
        return jdbc.sql("""
                        SELECT r.code
                               || CASE WHEN g.role_all_departments THEN ' all-departments' ELSE ' one-department' END
                               || CASE WHEN g.department_id IS NULL THEN ' no-department' ELSE ' department' END
                          FROM app_user u
                          JOIN user_department_role g ON g.user_id = u.id
                          JOIN role r ON r.id = g.role_id
                         WHERE u.username = :username
                         ORDER BY 1
                        """).param("username", username).query(String.class).list();
    }
}
