package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.LoggingPins;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MvcResult;

/**
 * The text of a corrective action is never written to the log (privacy review of S2.6b), for a recorded action, its
 * replay, and the refusals: 400 (too long, a control character), 404 (another department's run), 409 (a review that is
 * not open, a key reused for another text). As in {@code SamplesAndResultsLoggingIT}, the application's, Spring MVC's
 * and Spring Security's loggers are raised to DEBUG (and Hibernate's SQL), under the privacy pins of
 * {@code logback-spring.xml}, which are checked first; each text carries a unique marker the output must not contain.
 */
@ExtendWith(OutputCaptureExtension.class)
class QcCorrectiveActionLogsIT extends QcApiSupport {

    private static final List<String> VERBOSE_LOGGERS = List.of(
            "gy.gov.moh.nphrl.labplatform",
            "org.springframework.security",
            "org.springframework.web",
            "org.hibernate.SQL");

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
    void atDebugNoCorrectiveActionTextIsLogged(CapturedOutput output) throws Exception {
        LoggingPins.assertEffective(loggingSystem);
        QcTest test = numericTest(HAEM_CHEM);
        UUID level1 = numericLot(test, 1);
        UUID rejected = id(enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 104))));
        UUID accepted = id(enterRun(HAEM_CHEM_ENTRY, test, T.plusSeconds(86_400), List.of(reading(level1, 100))));
        String headToken = tokenFor(HAEM_CHEM_HEAD);
        String serologyToken = tokenFor(SEROLOGY_HEAD);
        String marker = "Marker" + Long.toString(System.nanoTime(), 36);
        String recordedText = "Re-ran the controls " + marker + "-recorded";
        String key = issueKeyWithToken(headToken, "qc_corrective_action", test.department());
        int start = output.getAll().length();

        MvcResult recorded = postWithTokenAndKey(headToken, path(rejected), body(recordedText), key);
        MvcResult replay = postWithTokenAndKey(headToken, path(rejected), body(recordedText), key);
        MvcResult reused = postWithTokenAndKey(headToken, path(rejected), body(marker + "-reused"), key);
        settle(headToken, key);
        MvcResult notOpen = withKey(headToken, test.department(), path(accepted), body(marker + "-not-open"));
        MvcResult tooLong =
                withKey(headToken, test.department(), path(rejected), body(marker + "-too-long " + "x".repeat(1000)));
        MvcResult control = withKey(headToken, test.department(), path(rejected), body(marker + "-control\u0007"));
        MvcResult foreign = withKey(serologyToken, "serology", path(rejected), body(marker + "-foreign"));
        MvcResult read = getWithToken(
                headToken,
                "/api/v1/qc/corrective-actions/" + json(recorded).get("id").asString());

        String windowCheck = "CaptureWindowCheck" + Long.toString(System.nanoTime(), 36);
        org.slf4j.LoggerFactory.getLogger(QcCorrectiveActionLogsIT.class).info("capture check {}", windowCheck);

        String logged = output.getAll().substring(start);
        assertThat(recorded.getResponse().getStatus()).isEqualTo(201);
        assertThat(replay.getResponse().getStatus()).isEqualTo(201);
        assertThat(reused.getResponse().getStatus()).isEqualTo(409);
        assertThat(notOpen.getResponse().getStatus()).isEqualTo(409);
        assertThat(tooLong.getResponse().getStatus()).isEqualTo(400);
        assertThat(control.getResponse().getStatus()).isEqualTo(400);
        assertThat(foreign.getResponse().getStatus()).isEqualTo(404);
        assertThat(read.getResponse().getStatus()).isEqualTo(200);
        for (MvcResult refused : List.of(reused, notOpen, tooLong, control, foreign)) {
            assertThat(refused.getResponse().getContentAsString())
                    .as("no refusal echoes the text")
                    .doesNotContain(marker);
        }
        // Plan M2.6b: the capture works (this test's own INFO line, on an application logger, is in it), and no
        // library line below INFO is (the floor), where before Spring's and Hibernate's DEBUG lines showed that it
        // captured.
        assertThat(logged).as("the capture works").contains("capture check " + windowCheck);
        assertThat(LoggingPins.libraryLinesBelowInfo(logged))
                .as("no library line below INFO")
                .isEmpty();
        assertThat(logged).doesNotContain(marker);
    }

    private MvcResult withKey(String token, String department, String path, Map<String, Object> body) throws Exception {
        String key = issueKeyWithToken(token, "qc_corrective_action", department);
        try {
            return postWithTokenAndKey(token, path, body, key);
        } finally {
            settle(token, key);
        }
    }

    private static String path(UUID run) {
        return QC_RUNS + "/" + run + "/corrective-actions";
    }

    private static Map<String, Object> body(String text) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("action", text);
        return body;
    }
}
