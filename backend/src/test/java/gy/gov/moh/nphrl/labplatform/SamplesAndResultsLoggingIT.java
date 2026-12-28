package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * No patient code or accession number is ever written to the log (plan step S1.8), for successful and refused
 * sample and result requests, the accession lookup by body ({@code POST /samples/lookup}, D37), the operations
 * endpoints (S1.13b; the heartbeat since M1.5a, the conditional abandon since M1.5b, the later saves and the recently
 * abandoned list since M1.6a, whose keys are not logged either), and paths carrying an accession number that match no endpoint (the removed by-accession path,
 * with a trailing slash or an extra segment) or the wrong method or {@code Accept} of an existing one.
 * To make this meaningful, the application's, Spring MVC's and Spring Security's loggers are raised to DEBUG (as in
 * {@code AuthLoggingIT}), and in a second run Spring Security to TRACE. Loggers that print request paths are pinned
 * at INFO in {@code logback-spring.xml} ({@link LoggingPins}); the test checks they are in effect first, and fails if
 * a new logger prints a path.
 */
@ExtendWith(OutputCaptureExtension.class)
class SamplesAndResultsLoggingIT extends SamplesAndResultsApiSupport {

    private static final List<String> VERBOSE_LOGGERS =
            List.of("gy.gov.moh.nphrl.labplatform", "org.springframework.security", "org.springframework.web");

    /**
     * {@code GET /samples/<accession number>} with {@code Accept: text/csv}: the handler runs first and answers the
     * fixed, path-free 404 (an accession number is not a sample id) before any representation is chosen.
     */
    private static final int NOT_ACCEPTABLE_BY_ID = 404;

    private final LoggingSystem loggingSystem = LoggingSystem.get(getClass().getClassLoader());

    private LoggingPins.Raised raised;

    @BeforeEach
    void verboseLogging() {
        Map<String, LogLevel> debug = new LinkedHashMap<>();
        VERBOSE_LOGGERS.forEach(name -> debug.put(name, LogLevel.DEBUG));
        raised = LoggingPins.raise(loggingSystem, debug);
    }

    /** Restores the exact previous levels (never just "unset"), so no other test is affected. */
    @AfterEach
    void restoreLogging() {
        raised.close();
    }

    @Test
    void atDebugNoPatientCodeOrAccessionNumberIsLogged(CapturedOutput output) throws Exception {
        exerciseAndCheck(output);
    }

    @Test
    void withSpringSecurityAtTraceNoPatientCodeOrAccessionNumberIsLogged(CapturedOutput output) throws Exception {
        raised.also("org.springframework.security", LogLevel.TRACE);

        exerciseAndCheck(output);
    }

    private void exerciseAndCheck(CapturedOutput output) throws Exception {
        // The pins must be in effect now, with the parents raised; otherwise the assertions below would fail for a
        // reason unrelated to the endpoints (CI, 18 Nov 2026: another context in the JVM had reset logging).
        LoggingPins.assertEffective(loggingSystem);
        // Tokens first, so the captured part is about the sample and result requests.
        tokenFor(SEROLOGY_ENTRY);
        tokenFor(HAEM_CHEM_ENTRY);
        Map<String, Object> body = sampleBody("serology");
        String accession = randomAccession();
        String patientCode = (String) body.get("patientCode");
        body.put("accessionNo", accession);
        int start = output.getAll().length();

        // M1.6a: a cancelled sample registration, so the registration below is a later save of it.
        String cancelledKey = issueKey(SEROLOGY_ENTRY, "sample", "serology");
        settle(tokenFor(SEROLOGY_ENTRY), cancelledKey);
        JsonNode sample = registerSample(SEROLOGY_ENTRY, body);
        MvcResult found = lookupAs(SEROLOGY_ENTRY, accession);
        MvcResult foreign = lookupAs(HAEM_CHEM_ENTRY, accession);
        MvcResult byId = getAs(SEROLOGY_ENTRY, SAMPLES + "/" + sample.get("id").asString());
        getAs(SEROLOGY_ENTRY, "/api/v1/operations?department=serology");
        // M1.6a: the later saves of the cancelled key (its key in the path) and the recently abandoned list (keys in
        // the answer).
        MvcResult laterSaves = getAs(SEROLOGY_ENTRY, OPERATIONS + "/" + cancelledKey + "/later-saves");
        MvcResult recentlyAbandoned =
                getAs(SEROLOGY_ENTRY, OPERATIONS + "?department=serology&recentlyAbandoned=true&kind=sample");
        // The refusals of the later saves: another user's key (404) and a key that was not cancelled (409).
        MvcResult laterSavesOfAnotherUser = getAs(HAEM_CHEM_ENTRY, OPERATIONS + "/" + cancelledKey + "/later-saves");
        String issuedKey = issueKey(SEROLOGY_ENTRY, "qc_run", "serology");
        MvcResult laterSavesNotCancelled = getAs(SEROLOGY_ENTRY, OPERATIONS + "/" + issuedKey + "/later-saves");
        settle(tokenFor(SEROLOGY_ENTRY), issuedKey);
        // M1.5a: a heartbeat of an issued key, then the key settled so the result entry below gets its own.
        String heartbeatKey = issueKey(SEROLOGY_ENTRY, "result", "serology");
        MvcResult heartbeat = operationAction(tokenFor(SEROLOGY_ENTRY), heartbeatKey, "heartbeat");
        // M1.5b: the conditional abandon of the same key (still being tried, so left ISSUED).
        MvcResult conditionalAbandon =
                operationAction(tokenFor(SEROLOGY_ENTRY), heartbeatKey, "abandon?ifInactive=true");
        settle(tokenFor(SEROLOGY_ENTRY), heartbeatKey);
        // Clients that still put the number in a path (the removed endpoint): no handler, nothing echoed or logged.
        MvcResult oldPath = getAs(SEROLOGY_ENTRY, SAMPLES + "/by-accession/" + accession);
        MvcResult trailingSlash = getAs(SEROLOGY_ENTRY, SAMPLES + "/by-accession/" + accession + "/");
        MvcResult extraSegment = getAs(SEROLOGY_ENTRY, SAMPLES + "/by-accession/" + accession + "/extra");
        // Spring MVC's own refusals on a path with an accession number: 405 (wrong method on GET /samples/{id}) and
        // the wrong Accept.
        MvcResult wrongMethod = postAs(SEROLOGY_ENTRY, SAMPLES + "/" + accession, Map.of());
        MvcResult notAcceptable = mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                        SAMPLES + "/" + accession)
                                .header(
                                        org.springframework.http.HttpHeaders.AUTHORIZATION,
                                        "Bearer " + tokenFor(SEROLOGY_ENTRY))
                                .header(org.springframework.http.HttpHeaders.ACCEPT, "text/csv"))
                .andReturn();
        MvcResult lookupNotAcceptable = mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(SAMPLES + "/lookup")
                                .header(
                                        org.springframework.http.HttpHeaders.AUTHORIZATION,
                                        "Bearer " + tokenFor(SEROLOGY_ENTRY))
                                .header(org.springframework.http.HttpHeaders.ACCEPT, "text/csv")
                                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                                .content("{\"accessionNo\":\"" + accession + "\"}"))
                .andReturn();
        JsonNode result = enterResult(
                SEROLOGY_ENTRY,
                resultBody(
                        "serology", accession, "hiv_rapid", 1, Map.of("result", "NEGATIVE", "kit_lot", "HIVR-2611")));
        getAs(SEROLOGY_ENTRY, RESULTS + "?department=serology&size=5");
        getAs(SEROLOGY_ENTRY, RESULTS + "/" + result.get("id").asString());

        // Refusals: duplicate accession, patient details mismatch, foreign accession, invalid fields, bad JSON, a
        // malformed lookup.
        lookupAs(SEROLOGY_ENTRY, "P-" + patientCode + accession);
        postAs(SEROLOGY_ENTRY, SAMPLES, body);
        Map<String, Object> mismatch = sampleBody("serology");
        mismatch.put("patientCode", patientCode);
        mismatch.put("sex", "M");
        postAs(SEROLOGY_ENTRY, SAMPLES, mismatch);
        postAs(HAEM_CHEM_ENTRY, RESULTS, resultBody("haem-chem", accession, "glucose", 1, Map.of("value", 5.0)));
        Map<String, Object> invalid = sampleBody("serology");
        invalid.put("patientCode", "P-0OIL1Q");
        invalid.put("accessionNo", "NPHRL-261399-0001");
        postAs(SEROLOGY_ENTRY, SAMPLES, invalid);
        postAs(SEROLOGY_ENTRY, SAMPLES, "{\"patientCode\": \"" + patientCode + "\", \"accessionNo\": " + accession);
        postAs(
                SEROLOGY_ENTRY,
                RESULTS,
                resultBody("serology", accession, "hiv_rapid", 1, Map.of(patientCode, accession)));

        String logged = output.getAll().substring(start);
        assertThat(sample.get("accessionNo").asString()).isEqualTo(accession);
        assertThat(found.getResponse().getStatus()).isEqualTo(200);
        assertThat(foreign.getResponse().getStatus()).isEqualTo(404);
        assertThat(byId.getResponse().getStatus()).isEqualTo(200);
        assertThat(heartbeat.getResponse().getStatus()).isEqualTo(204);
        assertThat(conditionalAbandon.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(conditionalAbandon).get("status").asString()).isEqualTo("ISSUED");
        for (MvcResult unmatched : List.of(oldPath, trailingSlash, extraSegment)) {
            assertThat(unmatched.getResponse().getStatus()).isEqualTo(404);
            assertThat(unmatched.getResponse().getContentAsString()).doesNotContain(accession);
            assertThat(json(unmatched).get("instance").asString()).isEqualTo("/");
        }
        assertThat(wrongMethod.getResponse().getStatus()).isEqualTo(405);
        assertThat(notAcceptable.getResponse().getStatus()).isEqualTo(NOT_ACCEPTABLE_BY_ID);
        assertThat(lookupNotAcceptable.getResponse().getStatus()).isEqualTo(406);
        for (MvcResult refused : List.of(wrongMethod, notAcceptable, lookupNotAcceptable)) {
            String responseBody = refused.getResponse().getContentAsString();
            assertThat(responseBody).doesNotContain(accession);
            if (!responseBody.isEmpty()) {
                assertThat(json(refused).get("instance").asString())
                        .as("a fixed, path-free instance")
                        .isEqualTo("/");
            }
        }
        assertThat(wrongMethod.getResponse().getContentAsString())
                .as("405 has a Problem Details body")
                .isNotEmpty();
        // The application's own line below proves the capture works; "some output" did not (step M2.6p).
        assertThat(logged)
                .as("the patient-details mismatch is logged with the user id only")
                .contains("patient details do not match the registered patient (user " + userId(SEROLOGY_ENTRY) + ")");
        assertThat(logged)
                .doesNotContain(accession)
                .doesNotContain(patientCode)
                .doesNotContain("P-0OIL1Q")
                .doesNotContain("NPHRL-261399-0001");
        // The operation key of the heartbeat and the conditional abandon (M1.5a, M1.5b) stays out of the log too.
        assertThat(logged).as("the operation key is not logged").doesNotContain(heartbeatKey);
        // M1.6a: neither GET logs a key, the one in the path or the ones in the answer.
        assertThat(laterSaves.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(laterSaves).get("saves")).hasSize(1);
        assertThat(json(laterSaves).at("/saves/0/resource/id").asString())
                .isEqualTo(sample.get("id").asString());
        assertThat(laterSaves.getResponse().getContentAsString())
                .as("no identifier in the answer")
                .doesNotContain(accession)
                .doesNotContain(patientCode);
        assertThat(recentlyAbandoned.getResponse().getStatus()).isEqualTo(200);
        List<String> listedKeys = new java.util.ArrayList<>();
        json(recentlyAbandoned)
                .forEach(operation -> listedKeys.add(operation.get("key").asString()));
        // Not empty: at least the cancelled key was abandoned within the window. It may be beyond the first twenty when
        // the shared database holds older recent cancellations of this user, so it is not looked for in the list.
        assertThat(listedKeys).isNotEmpty();
        assertThat(laterSavesOfAnotherUser.getResponse().getStatus()).isEqualTo(404);
        assertThat(laterSavesNotCancelled.getResponse().getStatus()).isEqualTo(409);
        assertThat(logged).as("the cancelled key is not logged").doesNotContain(cancelledKey);
        assertThat(logged).as("the key of the 409 is not logged").doesNotContain(issuedKey);
        for (String listedKey : listedKeys) {
            assertThat(logged).as("a listed key is not logged").doesNotContain(listedKey);
        }
    }
}
