package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * In the {@code ci} profile {@link DevUserSeeder} creates the eight role logins (S3b.2: also Microbiology's) with BCrypt hashes of the seed
 * password, role-description display names and the plan §2.4 grants, and running it again changes nothing.
 * Startup gating and failure on a bad password are covered by {@code DevUserSeederStartupIT}.
 */
class DevUserSeederIT extends SeededUsersIntegrationTest {

    private static final List<String> SEEDED = List.of(
            "admin",
            "director",
            "haemchem.head",
            "haemchem.entry",
            "serology.head",
            "serology.entry",
            "micro.head",
            "micro.entry");

    @Autowired
    private DevUserSeeder seeder;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private Environment environment;

    @Test
    void runsInTheCiProfile() {
        assertThat(environment.getActiveProfiles()).containsExactly("ci");
    }

    @Test
    void createsTheEightRoleLoginsWithTheirGrants() {
        Map<String, String> grants = jdbc
                .sql("""
                        SELECT u.username, r.code AS role_code, d.code AS department_code
                          FROM app_user u
                          JOIN user_department_role g ON g.user_id = u.id
                          JOIN role r ON r.id = g.role_id
                          LEFT JOIN department d ON d.id = g.department_id
                         WHERE u.username = ANY(:usernames)
                        """)
                .param("usernames", SEEDED.toArray(String[]::new))
                .query((rs, rowNum) -> Map.entry(
                        rs.getString("username"), rs.getString("role_code") + "@" + rs.getString("department_code")))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

        assertThat(grants)
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "admin", "ADMIN@null",
                        "director", "DIRECTOR@null",
                        "haemchem.head", "LAB_HEAD@haem-chem",
                        "haemchem.entry", "DATA_ENTRY@haem-chem",
                        "serology.head", "LAB_HEAD@serology",
                        "serology.entry", "DATA_ENTRY@serology",
                        "micro.head", "LAB_HEAD@micro",
                        "micro.entry", "DATA_ENTRY@micro"));
    }

    @Test
    void usersAreEnabledWithRoleDescriptionsAndBcryptHashesOfTheSeedPassword() {
        for (String username : SEEDED) {
            AppUser user = users.findByUsername(username).orElseThrow();
            assertThat(user.isEnabled()).isTrue();
            assertThat(user.getPasswordHash()).startsWith("$2a$10$").doesNotContain(SEED_PASSWORD);
            assertThat(passwordEncoder.matches(SEED_PASSWORD, user.getPasswordHash()))
                    .isTrue();
        }
        assertThat(users.findByUsername("haemchem.head").orElseThrow().getDisplayName())
                .isEqualTo("Haem/Chem lab head");
        assertThat(users.findByUsername("serology.entry").orElseThrow().getDisplayName())
                .isEqualTo("Serology data entry");
        assertThat(users.findByUsername("micro.head").orElseThrow().getDisplayName())
                .isEqualTo("Microbiology lab head");
        assertThat(users.findByUsername("micro.entry").orElseThrow().getDisplayName())
                .isEqualTo("Microbiology data entry");
        assertThat(DevUserSeeder.USERS)
                .extracting(DevUserSeeder.SeedUser::username)
                .containsExactlyElementsOf(SEEDED);
    }

    @Test
    void headsAndDataEntryAreGrantedTheirOwnDepartmentById() {
        UUID haemChemHead = userId("haemchem.head");
        UUID departmentId = jdbc.sql("SELECT department_id FROM user_department_role WHERE user_id = :id")
                .param("id", haemChemHead)
                .query(UUID.class)
                .single();

        assertThat(departmentId).isEqualTo(SeededDepartments.HAEM_CHEM_ID);
    }

    @Test
    void runningAgainCreatesNothingAndChangesNothing() {
        Map<String, String> before = snapshot();

        assertThat(seeder.seedUsers()).isEqualTo(new DevUserSeeder.Outcome(0, 0, 8));

        assertThat(snapshot()).isEqualTo(before);
    }

    /** id, hash, version and grants of every seeded user. */
    private Map<String, String> snapshot() {
        return jdbc
                .sql("""
                        SELECT u.username, u.id::text || '|' || u.password_hash || '|' || u.version || '|'
                               || (SELECT count(*) FROM user_department_role g WHERE g.user_id = u.id) AS state
                          FROM app_user u
                         WHERE u.username = ANY(:usernames)
                        """)
                .param("usernames", SEEDED.toArray(String[]::new))
                .query((rs, rowNum) -> Map.entry(rs.getString("username"), rs.getString("state")))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }
}
