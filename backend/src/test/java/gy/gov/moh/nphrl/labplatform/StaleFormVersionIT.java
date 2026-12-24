package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * Form versions at result entry (plan §2.3, step S1.8) with a configuration where HIV rapid (S2.15) has moved on to
 * version 2 (a copy of the real configuration in a temporary folder; its own application context and database):
 *
 * <ul>
 *   <li>version 2 (current) is accepted and stored with HIV rapid's version 2 form schema;
 *   <li>version 1 (stored, no longer current) is 409 "form out of date" and writes nothing;
 *   <li>version 3 (never existed) is a 400 field error on {@code formSchemaVersion} and writes nothing;
 *   <li>Syphilis RPR is still at version 1, which is accepted, and HIV rapid's version 2 is not an RPR version:
 *       versions are resolved per test;
 *   <li>Dengue NS1 (versions 1 and 2, S1.13b, D31) is retired (S2.15): entry on any version is 409 "This test is no
 *       longer offered." before the version is checked. Its version 2 rule (no index value for RDT) stays covered by
 *       the shared fixtures of {@code config-fixtures/serology/dengue_ns1/v2}.
 * </ul>
 */
class StaleFormVersionIT extends SamplesAndResultsApiSupport {

    private static final Map<String, Object> HIV = Map.of("result", "NEGATIVE", "kit_lot", "HIVR-2611");
    private static final Map<String, Object> DENGUE = Map.of("result", "NEG", "method", "RDT", "kit_lot", "RDT-0425");
    private static final Map<String, Object> RPR = Map.of("result", "NON_REACTIVE", "kit_lot", "RPR-2611");

    /** Created once per test run (the property may be read more than once). */
    private static final String CONFIG_LOCATION = configCopy();

    @DynamicPropertySource
    static void configWithHivRapidVersionTwo(DynamicPropertyRegistry registry) {
        registry.add("labplatform.config.location", () -> CONFIG_LOCATION);
    }

    @Test
    void theCurrentVersionIsAcceptedAndStoredWithThatVersionsFormSchema() throws Exception {
        String accession = newAccession(SEROLOGY_ENTRY, "serology");

        JsonNode result = enterResult(SEROLOGY_ENTRY, resultBody("serology", accession, "hiv_rapid", 2, HIV));

        assertThat(result.get("formSchemaVersion").asInt()).isEqualTo(2);
        assertThat(jdbc.sql("""
                        SELECT f.version FROM result r JOIN form_schema f ON f.id = r.form_schema_id
                         WHERE r.id = :id AND f.test_definition_id = r.test_definition_id
                        """)
                        .param("id", UUID.fromString(result.get("id").asString()))
                        .query(Integer.class)
                        .single())
                .isEqualTo(2);
    }

    @Test
    void anOlderStoredVersionIsAConflictAndWritesNothing() throws Exception {
        String accession = newAccession(SEROLOGY_ENTRY, "serology");
        RowCounts before = counts();

        MvcResult stale = postAs(SEROLOGY_ENTRY, RESULTS, resultBody("serology", accession, "hiv_rapid", 1, HIV));

        assertThat(stale.getResponse().getStatus()).isEqualTo(409);
        assertThat(stale.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(json(stale).get("title").asString()).isEqualTo("Form out of date");
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void aVersionThatNeverExistedIsAFieldErrorAndWritesNothing() throws Exception {
        String accession = newAccession(SEROLOGY_ENTRY, "serology");
        RowCounts before = counts();

        MvcResult unknown = postAs(SEROLOGY_ENTRY, RESULTS, resultBody("serology", accession, "hiv_rapid", 3, HIV));

        assertThat(unknown.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(unknown).at("/errors/0/field").asString()).isEqualTo("formSchemaVersion");
        assertThat(json(unknown).get("errors")).hasSize(1);
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void versionsAreResolvedPerTestSoRprVersionOneIsStillCurrent() throws Exception {
        String accession = newAccession(SEROLOGY_ENTRY, "serology");

        assertThat(enterResult(SEROLOGY_ENTRY, resultBody("serology", accession, "syphilis_rpr", 1, RPR))
                        .get("formSchemaVersion")
                        .asInt())
                .isEqualTo(1);
        MvcResult rprTwo = postAs(SEROLOGY_ENTRY, RESULTS, resultBody("serology", accession, "syphilis_rpr", 2, RPR));
        assertThat(rprTwo.getResponse().getStatus())
                .as("HIV rapid's version 2 is not a Syphilis RPR version")
                .isEqualTo(400);
    }

    /**
     * S2.15: Dengue NS1 is retired. Its published versions stay stored (D31), but entry on any of them, current or not,
     * is 409 "This test is no longer offered." before the version is looked at, and writes nothing.
     */
    @Test
    void aRetiredTestIsRefusedOnEveryVersionBeforeTheVersionCheck() throws Exception {
        String accession = newAccession(SEROLOGY_ENTRY, "serology");
        RowCounts before = counts();

        for (int version : new int[] {1, 2, 3}) {
            MvcResult refused =
                    postAs(SEROLOGY_ENTRY, RESULTS, resultBody("serology", accession, "dengue_ns1", version, DENGUE));

            assertThat(refused.getResponse().getStatus())
                    .as("version %s", version)
                    .isEqualTo(409);
            assertThat(refused.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(json(refused).get("title").asString()).isEqualTo("Test no longer offered");
            assertThat(json(refused).get("detail").asString()).isEqualTo("This test is no longer offered.");
        }
        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.sql("SELECT count(*) FROM form_schema f JOIN test_definition t ON t.id = f.test_definition_id"
                                + " WHERE t.code = 'dengue_ns1'")
                        .query(Long.class)
                        .single())
                .as("both published versions stay stored")
                .isEqualTo(2);
    }

    /**
     * A copy of the real configuration with {@code hiv_rapid.v2} added and made current; returns its location. The
     * import profiles ({@code imports/}, main-application plan S5.4) are left out, as {@code ConfigTree.copyOfRealConfig}
     * leaves them out: a form version made current here has no profile, and the strict profile check at start would
     * refuse the tree for a reason that is not this test's (Erratum 2 to section 5c, E59).
     */
    private static String configCopy() {
        Path source = Path.of("src/main/resources/config");
        try {
            Path target = Files.createTempDirectory("stale-form-version-config");
            try (Stream<Path> files = Files.walk(source)) {
                for (Path file : files.toList()) {
                    Path relative = source.relativize(file);
                    if (relative.getNameCount() > 0
                            && relative.getName(0).toString().equals("imports")) {
                        continue;
                    }
                    Path copy = target.resolve(relative.toString());
                    if (Files.isDirectory(file)) {
                        Files.createDirectories(copy);
                    } else {
                        Files.copy(file, copy);
                    }
                }
            }
            Path forms = target.resolve("forms/serology");
            Files.writeString(
                    forms.resolve("hiv_rapid.v2.schema.json"),
                    Files.readString(forms.resolve("hiv_rapid.v1.schema.json"))
                            .replace("nphrl:serology/hiv_rapid/v1", "nphrl:serology/hiv_rapid/v2")
                            .replace("\"title\": \"Kit lot number\"", "\"title\": \"Kit lot number (v2)\""));
            Files.writeString(
                    forms.resolve("hiv_rapid.v2.ui.json"),
                    Files.readString(forms.resolve("hiv_rapid.v1.ui.json"))
                            .replace("\"version\": 1,", "\"version\": 2,"));
            Path department = target.resolve("departments/serology.json");
            Files.writeString(
                    department,
                    Files.readString(department).replace("forms/serology/hiv_rapid.v1", "forms/serology/hiv_rapid.v2"));
            String uri = target.toUri().toString();
            return uri.endsWith("/") ? uri : uri + "/";
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
