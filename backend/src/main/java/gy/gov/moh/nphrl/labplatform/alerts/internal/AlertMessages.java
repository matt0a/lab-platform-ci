package gy.gov.moh.nphrl.labplatform.alerts.internal;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Objects;

/**
 * The texts of an alert, built from the department and test names (configuration), the rule code and a time. No
 * patient identifier, no free text and no reading value can reach them.
 *
 * <p><b>Where they are kept.</b> The in-app line is built each time a notification is read, and is never stored. The
 * email's subject and body are built once, when the alert is raised, and stored only in the payload of that email's
 * {@code alert-email} job (plan M2.10; Amendment 15, D194), until the daily purge removes the job: 7 days after it was
 * done, 30 days after it was given up. They are never stored on the alert or on the notification.
 *
 * <ul>
 *   <li>QC alerts (plan S3.3): test, rule and run time.
 *   <li>CRE alerts (plan S3b.11): department, "culture", the phenotype as the culture form labels it and the entry
 *       time; never the facility, organism, specimen or any patient detail, and no antibiotic named as a choice, no
 *       ranking and no treatment, isolation or prescribing advice (D51, D71, D73).
 * </ul>
 */
final class AlertMessages {

    /** Display zone of times in the email body (plan: store UTC, display in America/Guyana). */
    static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    /** The rule code of a CRE alert on a result (S3b.11). */
    static final String CRE = "CRE";

    /** The culture form's own label of the CRE phenotype ({@code x-enum-labels} in {@code culture.v2}; D73). */
    static final String CRE_LABEL = "CRE (carbapenemase or carbapenem resistance)";

    private static final DateTimeFormatter RUN_TIME = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.UK);

    private AlertMessages() {}

    /** The in-app line of a CRE alert. */
    static String creMessage() {
        return "CRE detected in a culture";
    }

    /** The email subject of a CRE alert, e.g. {@code CRE detected in a culture: Microbiology}. */
    static String creEmailSubject(String departmentName) {
        return "CRE detected in a culture: " + departmentName;
    }

    /** The short email body of a CRE alert: department, entry time in Guyana time and the phenotype's form label. */
    static String creEmailBody(String departmentName, Instant enteredAt) {
        Objects.requireNonNull(enteredAt, "enteredAt");
        return departmentName + ": a culture entered on " + RUN_TIME.format(enteredAt.atZone(GUYANA))
                + " (Guyana time) has an isolate recorded with " + CRE_LABEL + ". Review it on the alerts page.";
    }

    /**
     * The in-app line of an alert on a result: the CRE text for {@code CRE}, otherwise
     * {@code <Test> result: rule <code>} (without a test name if it is unknown).
     */
    static String resultMessage(String testName, String ruleCode) {
        if (CRE.equals(ruleCode)) {
            return creMessage();
        }
        return (testName == null ? "Result" : testName + " result") + ": rule " + ruleCode;
    }

    /** The in-app line, e.g. {@code Glucose QC run rejected by rule 1-3s}; without a test name if it is unknown. */
    static String qcRunMessage(String testName, String ruleCode) {
        return (testName == null ? "QC run" : testName + " QC run") + " rejected by rule " + ruleCode;
    }

    /** The email subject, e.g. {@code QC run rejected: Glucose (1-3s)}. */
    static String qcRunEmailSubject(String testName, String ruleCode) {
        return "QC run rejected: " + testName + " (" + ruleCode + ")";
    }

    /** The short email body: department, test, rule and run time in Guyana time. */
    static String qcRunEmailBody(String departmentName, String testName, String ruleCode, Instant runAt) {
        Objects.requireNonNull(runAt, "runAt");
        return departmentName + ": the " + testName + " QC run of " + RUN_TIME.format(runAt.atZone(GUYANA))
                + " (Guyana time) broke the reject rule " + ruleCode + ". Review it on the alerts page.";
    }

    /** The recipient's role as shown in the email log line. */
    static String roleName(String roleCode) {
        return switch (roleCode) {
            case "LAB_HEAD" -> "Lab head";
            case "DIRECTOR" -> "Director";
            default -> "Recipient";
        };
    }
}
