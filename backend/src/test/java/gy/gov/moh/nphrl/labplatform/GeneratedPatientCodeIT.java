package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * Generated patient codes (plan S1.13b, D40 demo version), written before the implementation. NPHRL has no patient
 * codes today, so {@code createSample} without a patient code (absent or empty) creates a new patient with a new
 * {@code P-XXXXXX} code, in the sample's transaction under the operation lock, and returns it.
 *
 * <ul>
 *   <li>A blank code gives a new patient with a valid code and the submitted sex, age band and region.
 *   <li>A replay with the same key returns the same generated code; no second patient or sample.
 *   <li>A generated code that is already taken is retried with another; after a fixed number of attempts the save is
 *       refused with a fixed 409 and nothing is written.
 *   <li>A supplied code keeps today's behaviour (tested in {@code SampleRegistrationIT}).
 *   <li>The generated code never reaches the log, even with the application and Spring at DEBUG.
 *   <li>Isolation is unchanged: no key or create for another department, and another department cannot read the
 *       sample.
 * </ul>
 */
@ExtendWith(OutputCaptureExtension.class)
class GeneratedPatientCodeIT extends SamplesAndResultsApiSupport {

    @Autowired
    private ScriptedPatientCodes codes;

    private final LoggingSystem loggingSystem = LoggingSystem.get(getClass().getClassLoader());

    @AfterEach
    void forgetScriptedCodes() {
        codes.clear();
    }

    @Test
    void anAbsentOrEmptyCodeCreatesANewPatientWithAValidCode() throws Exception {
        for (Object blank : new Object[] {null, ""}) {
            Map<String, Object> body = withoutCode(sampleBody("serology"), blank);
            body.put("sex", "M");
            body.put("ageBand", "45-54");
            body.put("region", 6);
            RowCounts before = counts();

            JsonNode sample = registerSample(SEROLOGY_ENTRY, body);

            String code = sample.get("patientCode").asString();
            assertThat(code).as("blank=%s", blank).matches("^P-[2-9A-HJKMNP-Z]{6}$");
            assertThat(counts().patients()).isEqualTo(before.patients() + 1);
            assertThat(counts().samples()).isEqualTo(before.samples() + 1);
            Map<String, Object> patient = jdbc.sql("""
                            SELECT p.sex, p.age_band, p.region FROM patient p
                              JOIN sample s ON s.patient_id = p.id
                             WHERE s.id = :sample AND p.patient_code = :code
                            """)
                    .param("sample", UUID.fromString(sample.get("id").asString()))
                    .param("code", code)
                    .query()
                    .singleRow();
            assertThat(patient).containsEntry("sex", "M").containsEntry("age_band", "45-54");
            assertThat(((Number) patient.get("region")).intValue()).isEqualTo(6);
            assertThat(sample.get("sex").asString()).isEqualTo("M");
        }
    }

    @Test
    void twoBlankRegistrationsGetTwoDifferentPatients() throws Exception {
        String first = registerSample(SEROLOGY_ENTRY, withoutCode(sampleBody("serology"), null))
                .get("patientCode")
                .asString();
        String second = registerSample(SEROLOGY_ENTRY, withoutCode(sampleBody("serology"), null))
                .get("patientCode")
                .asString();

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void aReplayReturnsTheSameGeneratedCodeAndCreatesNoSecondPatient() throws Exception {
        Map<String, Object> body = withoutCode(sampleBody("haem-chem"), null);
        String key = issueKey(HAEM_CHEM_ENTRY, "sample", "haem-chem");
        MvcResult original = postWithKey(HAEM_CHEM_ENTRY, SAMPLES, body, key);
        assertThat(original.getResponse().getStatus()).isEqualTo(201);
        RowCounts before = counts();

        MvcResult replay = postWithKey(HAEM_CHEM_ENTRY, SAMPLES, body, key);

        assertThat(replay.getResponse().getStatus()).isEqualTo(201);
        assertThat(json(replay)).isEqualTo(json(original));
        assertThat(json(replay).get("patientCode").asString())
                .isEqualTo(json(original).get("patientCode").asString());
        assertThat(counts()).isEqualTo(before);
        assertThat(codes.remaining()).isZero();
    }

    @Test
    void aGeneratedCodeThatIsTakenIsRetriedWithAnother() throws Exception {
        JsonNode existing = registerSample(SEROLOGY_ENTRY, sampleBody("serology"));
        String taken = existing.get("patientCode").asString();
        String fresh = freshCode();
        codes.script(List.of(taken, fresh));
        Map<String, Object> body = withoutCode(sampleBody("serology"), "");
        body.put("sex", "M");
        RowCounts before = counts();

        JsonNode sample = registerSample(SEROLOGY_ENTRY, body);

        assertThat(sample.get("patientCode").asString()).isEqualTo(fresh);
        assertThat(sample.get("sex").asString()).isEqualTo("M");
        assertThat(counts().patients()).isEqualTo(before.patients() + 1);
        assertThat(codes.remaining()).isZero();
        assertThat(jdbc.sql("SELECT sex FROM patient WHERE patient_code = :code")
                        .param("code", taken)
                        .query(String.class)
                        .single())
                .as("the existing patient is untouched")
                .isEqualTo(existing.get("sex").asString());
    }

    @Test
    void afterTheRetryCapTheSaveIsRefusedAndNothingIsWritten() throws Exception {
        String taken = registerSample(SEROLOGY_ENTRY, sampleBody("serology"))
                .get("patientCode")
                .asString();
        List<String> alwaysTaken = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            alwaysTaken.add(taken);
        }
        codes.script(alwaysTaken);
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "sample", "serology");
        RowCounts before = counts();

        MvcResult refused = postWithKey(SEROLOGY_ENTRY, SAMPLES, withoutCode(sampleBody("serology"), null), key);

        assertThat(refused.getResponse().getStatus()).isEqualTo(409);
        assertThat(json(refused).get("title").asString()).isEqualTo("Patient code not created");
        assertThat(refused.getResponse().getContentAsString()).doesNotContain(taken);
        assertThat(codes.remaining()).as("exactly ten attempts").isZero();
        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.sql("SELECT status FROM operation WHERE id = :id")
                        .param("id", UUID.fromString(key))
                        .query(String.class)
                        .single())
                .as("rolled back: the save can be retried or abandoned")
                .isEqualTo("ISSUED");
    }

    @Test
    void aBlankCodeIsStillCheckedForTheDepartmentAndTheSampleStaysIsolated() throws Exception {
        RowCounts before = counts();

        MvcResult foreign = postAs(SEROLOGY_ENTRY, SAMPLES, withoutCode(sampleBody("haem-chem"), null));

        assertThat(foreign.getResponse().getStatus()).isEqualTo(403);
        assertThat(counts()).isEqualTo(before);

        JsonNode sample = registerSample(SEROLOGY_ENTRY, withoutCode(sampleBody("serology"), null));
        MvcResult haemLookup =
                lookupAs(HAEM_CHEM_ENTRY, sample.get("accessionNo").asString());
        MvcResult haemById =
                getAs(HAEM_CHEM_ENTRY, SAMPLES + "/" + sample.get("id").asString());
        for (MvcResult result : List.of(haemLookup, haemById)) {
            assertThat(result.getResponse().getStatus()).isEqualTo(404);
            assertThat(result.getResponse().getContentAsString())
                    .doesNotContain(sample.get("patientCode").asString());
        }
    }

    @Test
    void whitespaceIsNotABlankCode() throws Exception {
        RowCounts before = counts();

        MvcResult result = postAs(SEROLOGY_ENTRY, SAMPLES, withoutCode(sampleBody("serology"), "   "));

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(result).at("/errors/0/field").asString()).isEqualTo("patientCode");
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void theGeneratedCodeIsNeverLogged(CapturedOutput output) throws Exception {
        tokenFor(SEROLOGY_ENTRY);
        Map<String, LogLevel> debug = new LinkedHashMap<>();
        for (String logger :
                List.of("gy.gov.moh.nphrl.labplatform", "org.springframework.security", "org.springframework.web")) {
            debug.put(logger, LogLevel.DEBUG);
        }
        String code;
        try (LoggingPins.Raised raised = LoggingPins.raise(loggingSystem, debug)) {
            LoggingPins.assertEffective(loggingSystem);
            int start = output.getAll().length();
            Map<String, Object> body = withoutCode(sampleBody("serology"), null);
            String key = issueKey(SEROLOGY_ENTRY, "sample", "serology");
            MvcResult created = postWithKey(SEROLOGY_ENTRY, SAMPLES, body, key);
            postWithKey(SEROLOGY_ENTRY, SAMPLES, body, key);
            code = json(created).get("patientCode").asString();
            getAs(SEROLOGY_ENTRY, SAMPLES + "/" + json(created).get("id").asString());
            String windowCheck = "CaptureWindowCheck" + Long.toString(System.nanoTime(), 36);
            org.slf4j.LoggerFactory.getLogger(GeneratedPatientCodeIT.class).info("capture check {}", windowCheck);

            String logged = output.getAll().substring(start);
            // Plan M2.6b: the capture works (this test's own INFO line, on an application logger, is in it), and no
            // library line below INFO is (the floor), where before Spring's DEBUG lines showed that it captured.
            assertThat(logged).as("the capture works").contains("capture check " + windowCheck);
            assertThat(LoggingPins.libraryLinesBelowInfo(logged))
                    .as("no library line below INFO")
                    .isEmpty();
            assertThat(logged)
                    .doesNotContain(code)
                    .doesNotContain(json(created).get("accessionNo").asString());
        }
    }

    // ---- helpers ----

    /** The body with the patient code left out ({@code null}) or set to {@code value}. */
    private static Map<String, Object> withoutCode(Map<String, Object> body, Object value) {
        if (value == null) {
            body.remove("patientCode");
        } else {
            body.put("patientCode", value);
        }
        return body;
    }

    /** A code no patient has yet. */
    private String freshCode() {
        while (true) {
            String candidate = randomPatientCode();
            boolean taken = jdbc.sql("SELECT EXISTS (SELECT 1 FROM patient WHERE patient_code = :code)")
                    .param("code", candidate)
                    .query(Boolean.class)
                    .single();
            if (!taken) {
                return candidate;
            }
        }
    }
}
