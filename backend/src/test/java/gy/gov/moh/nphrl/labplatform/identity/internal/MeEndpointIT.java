package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET /api/v1/me} for each seeded role returns exactly the plan §2.4 permissions and the right
 * departments (Admin and Director: all; heads and data entry: their own), all loaded from the database. A
 * disabled user's still-valid token stops working once the cached grants are evicted or expire.
 */
class MeEndpointIT extends SeededUsersIntegrationTest {

    /** D36 (V10): no SAMPLE_REGISTER, RESULT_ENTER, QC_ENTER or QC_CORRECTIVE_ACTION. */
    private static final Set<String> ADMIN = Set.of(
            "RESULT_READ", "DASHBOARD_READ", "HUB_READ", "QC_READ", "EXPORT", "ALERT_READ", "AUDIT_READ", "AI_ASK");

    private static final Set<String> GLOBAL_ONLY = Set.of("AUDIT_READ", "RESTRICTED_DEPARTMENT_ACCESS");

    /** D36: the Admin writes no lab data, and (stage 5, S5.3) loads no file of it. */
    private static final Set<String> LAB_DATA_WRITES = Set.of(
            "SAMPLE_REGISTER", "RESULT_ENTER", "QC_ENTER", "QC_CORRECTIVE_ACTION", "IMPORT_LOAD", "IMPORT_ACCEPT");
    /** S3b.1 (V24): the Director also holds RESTRICTED_DEPARTMENT_ACCESS and (D55) AUDIT_READ. */
    private static final Set<String> DIRECTOR = Set.of(
            "RESULT_READ",
            "DASHBOARD_READ",
            "HUB_READ",
            "QC_READ",
            "EXPORT",
            "ALERT_READ",
            "AUDIT_READ",
            "AI_ASK",
            "RESTRICTED_DEPARTMENT_ACCESS");

    private static final Set<String> LAB_HEAD = Set.of(
            "SAMPLE_REGISTER",
            "RESULT_ENTER",
            "RESULT_READ",
            "DASHBOARD_READ",
            "QC_ENTER",
            "QC_READ",
            "QC_CORRECTIVE_ACTION",
            "EXPORT",
            "ALERT_READ",
            "AI_ASK",
            // Stage 5, S5.3 (plan 5c (i)): a lab head loads files and accepts or reverses loads.
            "IMPORT_LOAD",
            "IMPORT_ACCEPT");
    /** Stage 5, S5.3: data entry loads files but does not accept them. */
    private static final Set<String> DATA_ENTRY = Set.of(
            "SAMPLE_REGISTER", "RESULT_ENTER", "RESULT_READ", "DASHBOARD_READ", "QC_ENTER", "QC_READ", "IMPORT_LOAD");

    private static final List<String> BOTH = List.of("haem-chem:Haematology/Chemistry", "serology:Serology");

    /** Every department, Microbiology (restricted, S3b.2) included: the Director's. */
    private static final List<String> ALL =
            List.of("haem-chem:Haematology/Chemistry", "micro:Microbiology", "serology:Serology");

    @Autowired
    private UserDepartmentRoleRepository grants;

    @Autowired
    private RoleRepository roles;

    @Autowired
    private org.springframework.jdbc.core.simple.JdbcClient jdbc;

    static Stream<Arguments> seededUsers() {
        return Stream.of(
                // S3b.2: Microbiology exists and is restricted, so the Admin's grant no longer covers every department.
                Arguments.of("admin", "Administrator", "ADMIN", ADMIN, false, BOTH),
                Arguments.of("director", "Director", "DIRECTOR", DIRECTOR, true, ALL),
                Arguments.of(
                        "haemchem.head",
                        "Haem/Chem lab head",
                        "LAB_HEAD",
                        LAB_HEAD,
                        false,
                        List.of("haem-chem:Haematology/Chemistry")),
                Arguments.of(
                        "haemchem.entry",
                        "Haem/Chem data entry",
                        "DATA_ENTRY",
                        DATA_ENTRY,
                        false,
                        List.of("haem-chem:Haematology/Chemistry")),
                Arguments.of(
                        "serology.head",
                        "Serology lab head",
                        "LAB_HEAD",
                        LAB_HEAD,
                        false,
                        List.of("serology:Serology")),
                Arguments.of(
                        "serology.entry",
                        "Serology data entry",
                        "DATA_ENTRY",
                        DATA_ENTRY,
                        false,
                        List.of("serology:Serology")),
                Arguments.of(
                        "micro.head",
                        "Microbiology lab head",
                        "LAB_HEAD",
                        LAB_HEAD,
                        false,
                        List.of("micro:Microbiology")),
                Arguments.of(
                        "micro.entry",
                        "Microbiology data entry",
                        "DATA_ENTRY",
                        DATA_ENTRY,
                        false,
                        List.of("micro:Microbiology")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("seededUsers")
    void meShowsExactlyTheRolePermissionsAndDepartments(
            String username,
            String displayName,
            String role,
            Set<String> permissions,
            boolean allDepartments,
            List<String> departments)
            throws Exception {
        MvcResult result = getMe(tokenFor(username));

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode me = json(result);
        assertThat(me.get("username").asString()).isEqualTo(username);
        assertThat(me.get("displayName").asString()).isEqualTo(displayName);
        assertThat(me.get("role").asString()).isEqualTo(role);
        assertThat(strings(me.get("permissions")))
                .containsExactlyElementsOf(permissions.stream().sorted().toList());
        assertThat(me.get("allDepartments").asBoolean()).isEqualTo(allDepartments);
        List<String> shown = new ArrayList<>();
        me.get("departments")
                .forEach(d ->
                        shown.add(d.get("code").asString() + ":" + d.get("name").asString()));
        assertThat(shown).containsExactlyElementsOf(departments);
        // Every seeded user holds one role, so each department shows exactly that role's permissions (S1.13b),
        // without the GLOBAL_ONLY ones (AUDIT_READ, RESTRICTED_DEPARTMENT_ACCESS), which belong to no department and
        // show only at the top level (privacy review S3b.1, finding 6).
        List<String> inDepartment = permissions.stream()
                .filter(permission -> !GLOBAL_ONLY.contains(permission))
                .sorted()
                .toList();
        me.get("departments")
                .forEach(d -> assertThat(strings(d.get("permissions")))
                        .as("%s in %s", username, d.get("code").asString())
                        .containsExactlyElementsOf(inDepartment));
        if (username.equals("admin")) {
            me.get("departments")
                    .forEach(d ->
                            assertThat(strings(d.get("permissions"))).doesNotContainAnyElementsOf(LAB_DATA_WRITES));
        }
    }

    /**
     * Codex S1.13 round 1, finding 5: the top-level permissions are a union over departments, so what a user may do in
     * one department comes only from that department's entry. A user with Data entry in Serology and a QC-reading role
     * in Haem/Chem sees both departments, but entry permissions only in Serology.
     */
    @Test
    void aMixedGrantUserSeesPermissionsPerDepartment() throws Exception {
        AppUser probe = probeUser("probe.mixed.grants", SEED_PASSWORD);
        grants.saveAndFlush(UserDepartmentRole.inDepartment(
                probe, roles.findById(SeededRoles.DATA_ENTRY_ID).orElseThrow(), SeededDepartments.SEROLOGY_ID));
        grants.saveAndFlush(UserDepartmentRole.inDepartment(probe, qcReaderRole(), SeededDepartments.HAEM_CHEM_ID));
        identityLookup.evict(probe.getId());

        JsonNode me = json(getMe(tokenFor("probe.mixed.grants")));

        assertThat(strings(me.get("permissions"))).contains("SAMPLE_REGISTER", "RESULT_ENTER", "QC_READ");
        assertThat(me.get("allDepartments").asBoolean()).isFalse();
        assertThat(me.get("departments")).hasSize(2);
        JsonNode haemChem = me.get("departments").get(0);
        JsonNode serology = me.get("departments").get(1);
        assertThat(haemChem.get("code").asString()).isEqualTo("haem-chem");
        assertThat(strings(haemChem.get("permissions"))).containsExactly("QC_READ");
        assertThat(serology.get("code").asString()).isEqualTo("serology");
        assertThat(strings(serology.get("permissions")))
                .containsExactlyElementsOf(DATA_ENTRY.stream().sorted().toList());
    }

    /** A test-only role holding only QC_READ (created once per database). */
    private Role qcReaderRole() {
        return roles.findByCode("TEST_QC_READER_ME").orElseGet(() -> {
            jdbc.sql("""
                            INSERT INTO role (id, code, name, all_departments)
                            VALUES (:id, 'TEST_QC_READER_ME', 'QC reader (test only)', false)
                            """).param("id", java.util.UUID.randomUUID()).update();
            jdbc.sql("""
                            INSERT INTO role_permission (role_id, permission_id)
                            SELECT r.id, p.id FROM role r, permission p
                             WHERE r.code = 'TEST_QC_READER_ME' AND p.code = 'QC_READ'
                            """).update();
            return roles.findByCode("TEST_QC_READER_ME").orElseThrow();
        });
    }

    @Test
    void permissionsComeFromTheDatabaseNotTheToken() throws Exception {
        AppUser probe = probeUser("probe.regranted", SEED_PASSWORD);
        String token = tokenFor("probe.regranted");
        assertThat(strings(json(getMe(token)).get("permissions"))).isEmpty();

        grants.saveAndFlush(UserDepartmentRole.inDepartment(
                probe, roles.findById(SeededRoles.DATA_ENTRY_ID).orElseThrow(), SeededDepartments.SEROLOGY_ID));
        identityLookup.evict(probe.getId());

        JsonNode me = json(getMe(token));
        assertThat(strings(me.get("permissions"))).contains("RESULT_ENTER");
        assertThat(me.get("departments").get(0).get("code").asString()).isEqualTo("serology");
    }

    @Test
    void disabledUsersTokenIsRejectedOnceTheCachedGrantsAreEvicted() throws Exception {
        AppUser probe = probeUser("probe.disabled.token", SEED_PASSWORD);
        String token = tokenFor("probe.disabled.token");
        assertThat(getMe(token).getResponse().getStatus()).isEqualTo(200);

        AppUser reloaded = users.findById(probe.getId()).orElseThrow();
        reloaded.disable();
        users.saveAndFlush(reloaded);

        // Within the 60 s cache window the old answer may still be used (documented trade-off) ...
        assertThat(getMe(token).getResponse().getStatus()).isEqualTo(200);
        // ... once the entry is gone (eviction here; expiry is proven in IdentityLookupIT) the token stops working.
        identityLookup.evict(probe.getId());
        MvcResult rejected = getMe(token);
        assertThat(rejected.getResponse().getStatus()).isEqualTo(401);
        assertThat(rejected.getResponse().getContentAsString()).isEqualTo(ProblemDetailsAuthenticationEntryPoint.BODY);
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }
}
