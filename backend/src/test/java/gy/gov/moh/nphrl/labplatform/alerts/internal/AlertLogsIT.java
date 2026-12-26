package gy.gov.moh.nphrl.labplatform.alerts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.LoggingPins;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerAssertions;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerBoundary;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * No identifier reaches a log line through the alerts (plan S3.3 privacy; the CRE flow from S3b.11, which also checks
 * facilities and the stored event): with the application's, Spring MVC's,
 * Spring Security's and Hibernate's SQL loggers at DEBUG (under the privacy pins of {@code logback-spring.xml}, checked
 * first), a flow that registers a sample, records a corrective action with a unique marker, raises alerts, lists and
 * acknowledges them logs no patient code, accession number or corrective-action text. The alert emails are logged one
 * line per persisted notification, counted separately from the rows.
 */
@MarkerBoundary
@ExtendWith(OutputCaptureExtension.class)
class AlertLogsIT extends AlertsSupport {

    private static final List<String> VERBOSE_LOGGERS = List.of(
            "gy.gov.moh.nphrl.labplatform",
            "org.springframework.security",
            "org.springframework.web",
            "org.springframework.modulith",
            "org.hibernate.SQL");

    private final LoggingSystem loggingSystem = LoggingSystem.get(getClass().getClassLoader());

    private LoggingPins.Raised raised;

    @BeforeEach
    void verboseLogging() {
        Map<String, LogLevel> debug = new LinkedHashMap<>();
        VERBOSE_LOGGERS.forEach(name -> debug.put(name, LogLevel.DEBUG));
        raised = LoggingPins.raise(loggingSystem, debug);
    }

    @AfterEach
    void restoreLogging() {
        raised.close();
    }

    @Test
    void noPatientCodeAccessionNumberOrCorrectiveActionTextIsLogged(CapturedOutput output) throws Exception {
        LoggingPins.assertEffective(loggingSystem);
        QcTest test = numericTest(HAEM_CHEM);
        UUID level1 = lot(test, 1);
        String marker = "Marker" + Long.toString(System.nanoTime(), 36);
        assertQueueEmpty(); // M2.10: the window opens before this test's first producer
        int start = output.getAll().length();

        Map<String, Object> sample = sampleBody("haem-chem");
        String patientCode = (String) sample.get("patientCode");
        String accession =
                registerSample(HAEM_CHEM_ENTRY, sample).get("accessionNo").asString();
        UUID first = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 104)));
        awaitDeliveries(first);
        String headToken = tokenFor(HAEM_CHEM_HEAD);
        String key = issueKeyWithToken(headToken, "qc_corrective_action", test.department());
        try {
            MvcResult action = postWithTokenAndKey(
                    headToken,
                    "/api/v1/qc/runs/" + first + "/corrective-actions",
                    Map.of("action", "Recalibrated the analyser " + marker),
                    key);
            assertThat(action.getResponse().getStatus()).isEqualTo(201);
        } finally {
            settle(headToken, key);
        }
        UUID second = enterRun(HAEM_CHEM_ENTRY, test, T.plusSeconds(86_400), List.of(reading(level1, 96)));
        awaitDeliveries(second);
        notificationsOfUser(HAEM_CHEM_HEAD, "?state=all");
        notificationsOfUser(DIRECTOR, "");
        String notification = jdbc.sql("""
                        SELECT n.id FROM notification n JOIN alert_event a ON a.id = n.alert_event_id
                         WHERE a.qc_run_id = :run AND n.recipient_user_id = :head
                        """)
                .param("run", second)
                .param("head", userId(HAEM_CHEM_HEAD))
                .query(String.class)
                .single();
        MvcResult acknowledged = mockMvc.perform(post(NOTIFICATIONS + "/" + notification + "/acknowledge")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + headToken))
                .andReturn();
        assertThat(acknowledged.getResponse().getStatus()).isEqualTo(200);
        // M2.10: the alert emails are jobs; one complete drain inside the window, so their lines are in it.
        drainEmailJobs();
        assertNothingPending();

        String logged = output.getAll().substring(start);
        assertThat(logged).as("the flow did log something").isNotBlank();
        assertThat(logged).doesNotContain(patientCode).doesNotContain(accession).doesNotContain(marker);

        List<String> emailLines = Arrays.stream(logged.split("\\R"))
                .filter(line -> line.contains("Alert email to") && line.contains(test.name()))
                .toList();
        long persisted = notificationCount(first) + notificationCount(second);
        assertThat(persisted).isEqualTo(2L * expectedRecipients(HAEM_CHEM).size());
        assertThat(emailLines)
                .as("one email log line per persisted notification")
                .hasSize((int) persisted)
                .allSatisfy(line -> assertThat(line)
                        .containsAnyOf("Alert email to Lab head:", "Alert email to Director:")
                        .contains("(Guyana time) broke the reject rule 1-3s")
                        .doesNotContain(HAEM_CHEM_HEAD));
        assertNoLoginIn(emailLines);
    }

    /**
     * Plan S3b.11 (acceptance row 12): a Microbiology sample registered at a facility, a CRE culture saved, the alert
     * listed and acknowledged. No patient code, accession number, facility code or facility name is logged, nor stored
     * in the CRE event's serialised publication; the CRE emails are logged one line per persisted notification.
     */
    @Test
    void theCreFlowLogsAndStoresNoPatientCodeAccessionNumberOrFacility(CapturedOutput output) throws Exception {
        LoggingPins.assertEffective(loggingSystem);
        String facilityCode = "NARH";
        String facilityName = jdbc.sql("SELECT name FROM facility WHERE code = :code")
                .param("code", facilityCode)
                .query(String.class)
                .single();
        assertQueueEmpty(); // M2.10: the window opens before this test's first producer
        int start = output.getAll().length();

        Map<String, Object> sample = sampleBody("micro");
        sample.put("facilityCode", facilityCode);
        String patientCode = (String) sample.get("patientCode");
        String accession =
                registerSample(MICRO_ENTRY, sample).get("accessionNo").asString();
        UUID result = UUID.fromString(enterResult(
                        MICRO_ENTRY,
                        cultureBody(
                                accession,
                                culture("BLOOD", isolate("KLEBSIELLA_PNEUMONIAE", true, java.util.List.of("CRE")))))
                .get("id")
                .asString());
        awaitCreDeliveries(result);
        notificationsOfUser(MICRO_HEAD, "?state=all");
        notificationsOfUser(DIRECTOR, "");
        String notification = jdbc.sql("""
                        SELECT n.id FROM notification n JOIN alert_event a ON a.id = n.alert_event_id
                         WHERE a.result_id = :result AND n.recipient_user_id = :head
                        """)
                .param("result", result)
                .param("head", userId(MICRO_HEAD))
                .query(String.class)
                .single();
        MvcResult acknowledged = mockMvc.perform(post(NOTIFICATIONS + "/" + notification + "/acknowledge")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(MICRO_HEAD)))
                .andReturn();
        assertThat(acknowledged.getResponse().getStatus()).isEqualTo(200);
        // M2.10: the alert emails are jobs; one complete drain inside the window, so their lines are in it.
        drainEmailJobs();
        assertNothingPending();

        String logged = output.getAll().substring(start);
        assertThat(logged).as("the flow did log something").isNotBlank();
        assertThat(logged)
                .doesNotContain(patientCode)
                .doesNotContain(accession)
                .doesNotContain(facilityCode)
                .doesNotContainIgnoringCase(facilityName);
        List<String> stored = jdbc.sql("""
                        SELECT serialized_event FROM event_publication
                         WHERE strpos(serialized_event, :result) > 0 AND listener_id = :listener
                        """)
                .param("result", result.toString())
                .param("listener", CRE_ALERT_LISTENER)
                .query(String.class)
                .list();
        assertThat(stored)
                .singleElement()
                .satisfies(serialized -> assertThat(serialized)
                        .doesNotContain(patientCode)
                        .doesNotContain(accession)
                        .doesNotContain(facilityCode)
                        .doesNotContainIgnoringCase(facilityName)
                        .doesNotContain("KLEBSIELLA")
                        .doesNotContain("BLOOD"));

        List<String> emailLines = Arrays.stream(logged.split("\\R"))
                .filter(line -> line.contains("Alert email to") && line.contains("CRE detected in a culture"))
                .toList();
        long persisted = resultNotificationRecipients(result).size();
        assertThat(persisted).isEqualTo(expectedRestrictedRecipients(MICRO).size());
        assertThat(emailLines)
                .as("one email log line per persisted notification")
                .hasSize((int) persisted)
                .allSatisfy(line -> assertThat(line)
                        .containsAnyOf("Alert email to Lab head:", "Alert email to Director:")
                        .contains("CRE detected in a culture: Microbiology")
                        .contains("has an isolate recorded with CRE (carbapenemase or carbapenem resistance)")
                        .doesNotContainIgnoringCase("klebsiella")
                        .doesNotContain(MICRO_HEAD));
        assertNoLoginIn(emailLines);
    }

    /**
     * Privacy review of S3b.11: the failure path. A CRE delivery that fails mid fan-out (the test-only trigger of
     * {@link AlertsSupport#installNotificationFailure}, as in {@code CreAlertsIT}) and its redelivery by the registry's
     * resubmission log no patient code, accession number, facility code or name, login, nor the result's, sample's or
     * patient's id. The captured output runs from just before the culture is saved (the failed delivery starts right
     * after its commit) to the completed redelivery.
     */
    @Test
    void aFailedCreDeliveryAndItsRedeliveryLogNoIdentifierLoginOrId(CapturedOutput output) throws Exception {
        LoggingPins.assertEffective(loggingSystem);
        String facilityCode = "NARH";
        String facilityName = jdbc.sql("SELECT name FROM facility WHERE code = :code")
                .param("code", facilityCode)
                .query(String.class)
                .single();
        List<UUID> to = expectedRestrictedRecipients(MICRO);
        assertThat(to)
                .as("the failure comes after at least one written notification")
                .hasSizeGreaterThanOrEqualTo(2);
        Map<String, Object> sample = sampleBody("micro");
        sample.put("facilityCode", facilityCode);
        String patientCode = (String) sample.get("patientCode");
        tools.jackson.databind.JsonNode registered = registerSample(MICRO_ENTRY, sample);
        String accession = registered.get("accessionNo").asString();
        UUID sampleId = UUID.fromString(registered.get("id").asString());
        UUID patientId = jdbc.sql("SELECT patient_id FROM sample WHERE id = :id")
                .param("id", sampleId)
                .query(UUID.class)
                .single();
        tokenFor(MICRO_ENTRY);
        String suffix = installNotificationFailure(to.getLast(), sampleId);
        assertQueueEmpty(); // M2.10: the window opens before this test's first producer
        int start = output.getAll().length();
        UUID result;
        try {
            result = UUID.fromString(enterResult(
                            MICRO_ENTRY,
                            cultureBody(
                                    accession,
                                    culture("BLOOD", isolate("KLEBSIELLA_PNEUMONIAE", true, java.util.List.of("CRE")))))
                    .get("id")
                    .asString());
            org.awaitility.Awaitility.await().atMost(WAIT).until(() -> "FAILED".equals(creStatus(result)));
        } finally {
            dropNotificationFailure(suffix);
        }
        assertThat(resultNotificationRecipients(result))
                .as("the failed delivery rolled back")
                .isEmpty();
        ageCre(result, java.time.Duration.ofMinutes(3));
        resubmitCreOlderThanTwoMinutes(result);
        org.awaitility.Awaitility.await().atMost(WAIT).until(() -> creCompleted(result));
        assertThat(creAttempts(result)).as("failed once, delivered once more").isEqualTo(2);
        assertThat(resultNotificationRecipients(result)).containsExactlyElementsOf(to);
        // M2.10: after the redelivery completed, one complete drain inside the window (its emails are jobs).
        drainEmailJobs();
        assertNothingPending();

        String logged = output.getAll().substring(start);
        // The window holds both paths the checks below are about (S3b.11 code review, round 2): the failed delivery
        // (the trigger's exception, as the failing listener's error is logged) and the completed redelivery (its
        // alert emails, which are logged only after the redelivery's transaction committed: one per recipient).
        // Plan M2.6b (Amendment 13, correction 4): the failing listener's error is logged by the asynchronous handler
        // with its class names and frames, never the database's message (the redacting appender withholds every
        // throwable's message).
        String injected = "injected notification failure (test only)";
        List<String> records = logRecords(logged);
        List<String> asyncReports = records.stream()
                .filter(record -> record.contains("Unexpected exception occurred invoking async method"))
                .toList();
        assertThat(asyncReports)
                .as("the failed delivery was logged by the asynchronous handler")
                .isNotEmpty()
                .allSatisfy(report -> assertThat(report)
                        .contains("org.postgresql.util.PSQLException")
                        .contains("[message withheld")
                        .doesNotContain(injected));
        // Plan M2.6c (Amendment 13, correction 4): the WHOLE window is free of the database's message. Spring
        // Modulith's
        // completion interceptor turns the failure's message into TEXT and logs it at INFO ("Invocation of listener ...
        // failed with message ..."); row (h) of the table of known lines withholds it, and the listener is named by its
        // class and method (SafeText's fourth kind).
        assertThat(logged).as("the whole window").doesNotContain(injected);
        assertThat(records.stream().filter(record -> record.contains("Invocation of listener ")))
                .as("Spring Modulith's failed-listener line")
                .isNotEmpty()
                .allSatisfy(record -> assertThat(record.lines().findFirst().orElseThrow())
                        .contains(" INFO ")
                        .contains("Invocation of listener " + CreAlertListener.class.getName()
                                + ".on failed with message [message withheld]"));
        assertThat(logged.lines().filter(line -> line.contains("Alert email to ")))
                .as("the redelivery completed and sent one email per recipient")
                .hasSize(to.size())
                .allSatisfy(line -> assertThat(line).contains("CRE detected in a culture: Microbiology"));
        assertThat(logged)
                .doesNotContain(patientCode)
                .doesNotContain(accession)
                .doesNotContain(facilityCode)
                .doesNotContainIgnoringCase(facilityName)
                .doesNotContain(result.toString())
                .doesNotContain(sampleId.toString())
                .doesNotContain(patientId.toString());
        for (String login : allLogins()) {
            assertThat(logged).as("login %s", login).doesNotContain(login);
        }
    }

    /**
     * The log records of captured console output: a record starts at a line that begins with a time stamp (Spring
     * Boot's console pattern) and holds the lines after it up to the next such line (a multi-line message, a stack).
     */
    private static List<String> logRecords(String output) {
        List<String> records = new java.util.ArrayList<>();
        StringBuilder current = null;
        for (String line : output.split("\\R")) {
            if (line.matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}.*")) {
                if (current != null) {
                    records.add(current.toString());
                }
                current = new StringBuilder(line);
            } else if (current != null) {
                current.append('\n').append(line);
            }
        }
        if (current != null) {
            records.add(current.toString());
        }
        return records;
    }

    /**
     * Amendment 13, correction 4, row (i): an exception with the three values in its message, handled when the response
     * is already committed. Spring's {@code ResponseEntityExceptionHandler} then writes
     * {@code "Response already committed. Ignoring: " + ex} at WARN under the name of the class that extends it, the
     * application's {@code ApiExceptionHandler}. The handler bean is called as Spring MVC's resolver calls it (its
     * {@code handleException}, the method its {@code @ExceptionHandler} names), with a response that is committed: the
     * line keeps its prefix and the exception's class name, and holds no value. The values are synthetic.
     */
    @Test
    void anExceptionHandledAfterTheResponseWasCommittedLogsItsClassNameAndNoValue(CapturedOutput output)
            throws Exception {
        // The values (patient code, accession number, free text): the registry's SyntheticMarkers.COMMITTED_VALUES.
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setCommitted(true);
        ServletWebRequest request = new ServletWebRequest(new MockHttpServletRequest("POST", "/api/v1/x"), response);
        ResponseStatusException failure = new ResponseStatusException(
                HttpStatus.CONFLICT,
                SyntheticMarkers.compose("record ", SyntheticMarkers.COMMITTED_VALUES)
                        .boundaryText());
        // The bean itself, not a proxy: handleException is final, so a class-based proxy could not pass it on.
        ResponseEntityExceptionHandler handler = AopTestUtils.getUltimateTargetObject(apiExceptionHandler);
        assertThat(handler.getClass().getSimpleName()).isEqualTo("ApiExceptionHandler");
        int start = output.getAll().length();

        assertThat(handler.handleException(failure, request))
                .as("nothing is written to a committed response")
                .isNull();

        String logged = output.getAll().substring(start);
        assertThat(logged)
                .contains("Response already committed. Ignoring: " + ResponseStatusException.class.getName()
                        + " [message withheld]");
        MarkerAssertions.lacks(logged, SyntheticMarkers.COMMITTED_VALUES);
    }

    @Autowired
    private ResponseEntityExceptionHandler apiExceptionHandler;

    /** Every seeded login and the Microbiology ones. */
    private static List<String> allLogins() {
        List<String> logins = new java.util.ArrayList<>(SEEDED_USERS);
        logins.add(MICRO_HEAD);
        logins.add(MICRO_ENTRY);
        return logins;
    }

    /**
     * Privacy review of S3.3: no seeded login in an email line, case-insensitively. The role name "Director" is the
     * recipient's role (the only text before the subject), so it is checked exactly and the login check covers the rest
     * of the line; every other login is checked on the whole line.
     */
    private static void assertNoLoginIn(List<String> emailLines) {
        for (String line : emailLines) {
            String afterRole = line.substring(line.indexOf("Alert email to ") + "Alert email to ".length());
            String role = afterRole.substring(0, afterRole.indexOf(':'));
            assertThat(role).isIn("Lab head", "Director");
            String text = afterRole.substring(role.length());
            for (String login : SEEDED_USERS) {
                assertThat(text).as("email text").doesNotContainIgnoringCase(login);
                if (!login.equals(DIRECTOR)) {
                    assertThat(line).as("email line").doesNotContainIgnoringCase(login);
                }
            }
        }
    }
}
