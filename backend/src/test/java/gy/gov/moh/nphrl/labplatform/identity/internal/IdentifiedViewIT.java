package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.IdentifiedViewGate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * The identified view gate (main-application plan, stage M3, step M3.8, section 5a (e), D139) through real grants,
 * {@code GET /api/v1/me} and {@link IdentifiedViewGate}. A synthetic fixture department {@code identtest} has the
 * identified view switched on (no shipped department does):
 *
 * <ul>
 *   <li>Lab head, Data entry and Senior scientist grants there yield {@code IDENTIFIED_VIEW} in {@code /me} for that
 *       department only, and the gate passes for them there; the same users' grants in Haem/Chem yield neither;
 *   <li>the Director and the Admin get neither, in the fixture department or anywhere;
 *   <li>the seeded department users, whose roles hold the permission, get neither in their shipped departments.
 * </ul>
 *
 * <p>Its own test context and database (the marker property), so the fixture department never reaches the shared
 * database. Synthetic only: role-style logins, a fixture code.
 */
@TestPropertySource(properties = "labplatform.test.fixture=identified-view")
class IdentifiedViewIT extends SamplesAndResultsApiSupport {

    static final UUID IDENTTEST = UUID.fromString("01900000-0000-7000-8000-0000000001f9");
    static final String IDENTTEST_CODE = "identtest";

    private static final String ME = "/api/v1/me";
    private static final List<String> DEPARTMENT_ROLES = List.of("LAB_HEAD", "DATA_ENTRY", "SENIOR_SCIENTIST");

    @BeforeEach
    void identifiedViewFixture() {
        jdbc.sql("""
                        INSERT INTO department (id, code, name, sensitivity, restricted, sealed, identified_view)
                        VALUES (:id, :code, 'Identified view fixture (test only)', 'SENSITIVE', false, false, true)
                        ON CONFLICT (id) DO NOTHING
                        """).param("id", IDENTTEST).param("code", IDENTTEST_CODE).update();
        identityLookup.evictAll();
        accessContexts.evictDepartments();
    }

    @Test
    void departmentGrantsThereYieldTheIdentifiedViewForThatDepartmentOnlyAndTheGatePasses() throws Exception {
        assertThat(jdbc.sql("SELECT identified_view FROM department WHERE id = :id")
                        .param("id", IDENTTEST)
                        .query(Boolean.class)
                        .single())
                .as("positive control: the flag is on in the database")
                .isTrue();
        for (String role : DEPARTMENT_ROLES) {
            String user = testUser(
                    "ident." + role.toLowerCase(Locale.ROOT).replace('_', '.') + ".",
                    Map.of(IDENTTEST, List.of(role), HAEM_CHEM, List.of(role)));

            JsonNode me = json(getAs(user, ME));
            assertThat(permissionsIn(me, IDENTTEST_CODE))
                    .as("%s in identtest", role)
                    .contains("IDENTIFIED_VIEW");
            assertThat(permissionsIn(me, "haem-chem"))
                    .as("%s in a shipped department", role)
                    .isNotEmpty()
                    .doesNotContain("IDENTIFIED_VIEW");

            try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(user))) {
                assertThat(IdentifiedViewGate.permits(IDENTTEST)).as(role).isTrue();
                assertThatCode(() -> IdentifiedViewGate.require(IDENTTEST)).doesNotThrowAnyException();
                assertThat(IdentifiedViewGate.permits(HAEM_CHEM)).as(role).isFalse();
                assertThatThrownBy(() -> IdentifiedViewGate.require(HAEM_CHEM))
                        .isInstanceOf(AccessDeniedException.class)
                        .hasMessage("Not permitted in this department.");
            }
        }
    }

    @Test
    void theDirectorAndTheAdminGetNeither() throws Exception {
        for (String reader : List.of(DIRECTOR, ADMIN)) {
            JsonNode me = json(getAs(reader, ME));
            assertThat(permissionsIn(me, IDENTTEST_CODE))
                    .as("positive control: %s reads the fixture department", reader)
                    .contains("RESULT_READ")
                    .doesNotContain("IDENTIFIED_VIEW");
            assertThat(strings(me.get("permissions"))).as(reader).doesNotContain("IDENTIFIED_VIEW");
            me.get("departments")
                    .forEach(department -> assertThat(strings(department.get("permissions")))
                            .as("%s in %s", reader, department.get("code").asString())
                            .doesNotContain("IDENTIFIED_VIEW"));

            try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(reader))) {
                assertThat(IdentifiedViewGate.permits(IDENTTEST)).as(reader).isFalse();
                assertThatThrownBy(() -> IdentifiedViewGate.require(IDENTTEST))
                        .isInstanceOf(AccessDeniedException.class);
            }
        }
    }

    @Test
    void theSameRolesInAShippedDepartmentGetNeither() throws Exception {
        String senior = testUser("ident.shipped.senior.", Map.of(HAEM_CHEM, List.of("SENIOR_SCIENTIST")));
        for (String user : List.of(HAEM_CHEM_HEAD, HAEM_CHEM_ENTRY, SEROLOGY_HEAD, SEROLOGY_ENTRY, senior)) {
            assertThat(identityLookup.loadGrants(userId(user)).orElseThrow().grantedCodesBeforeScoping())
                    .as("positive control: %s's role holds the identified view in the database", user)
                    .contains("IDENTIFIED_VIEW");

            JsonNode me = json(getAs(user, ME));
            assertThat(strings(me.get("permissions"))).as(user).doesNotContain("IDENTIFIED_VIEW");
            try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(user))) {
                for (UUID shipped : List.of(HAEM_CHEM, SEROLOGY)) {
                    assertThat(IdentifiedViewGate.permits(shipped)).as(user).isFalse();
                }
            }
        }
        assertThat(jdbc.sql("SELECT count(*) FROM department WHERE identified_view AND id <> :fixture")
                        .param("fixture", IDENTTEST)
                        .query(Long.class)
                        .single())
                .as("no shipped department has the flag")
                .isZero();
    }

    /** The permissions {@code /me} lists for the department {@code code}. */
    private static List<String> permissionsIn(JsonNode me, String code) {
        for (JsonNode department : me.get("departments")) {
            if (department.get("code").asString().equals(code)) {
                return strings(department.get("permissions"));
            }
        }
        throw new AssertionError("/me does not list " + code);
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asString()));
        return values;
    }
}
