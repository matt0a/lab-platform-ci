package gy.gov.moh.nphrl.labplatform.alerts.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/**
 * The alert texts: QC (plan S3.3) test, department, rule and run time in Guyana time (UTC-4), nothing else; CRE (plan
 * S3b.11) department, "culture", CRE with the culture form's label and the entry time, pinned verbatim.
 */
class AlertMessagesTest {

    @Test
    void theInAppMessageNamesTheTestAndRule() {
        assertThat(AlertMessages.qcRunMessage("Glucose", "1-3s")).isEqualTo("Glucose QC run rejected by rule 1-3s");
        assertThat(AlertMessages.qcRunMessage(null, "R-4s")).isEqualTo("QC run rejected by rule R-4s");
    }

    @Test
    void theEmailShowsTheRunTimeInGuyanaTime() {
        // 02:30 UTC on 1 Dec is 22:30 on 30 Nov in Guyana.
        Instant runAt = Instant.parse("2026-12-01T02:30:00Z");

        assertThat(AlertMessages.qcRunEmailSubject("Glucose", "1-3s")).isEqualTo("QC run rejected: Glucose (1-3s)");
        assertThat(AlertMessages.qcRunEmailBody("Haematology/Chemistry", "Glucose", "1-3s", runAt))
                .isEqualTo("Haematology/Chemistry: the Glucose QC run of 30 Nov 2026, 22:30 (Guyana time) broke the"
                        + " reject rule 1-3s. Review it on the alerts page.");
    }

    // ---- CRE (plan S3b.11; D51, D71, D73) ----

    @Test
    void theCreTextsArePinnedVerbatimWithTheEntryTimeInGuyanaTime() {
        // 14:15 UTC is 10:15 in Guyana (UTC-4, no daylight saving).
        Instant enteredAt = Instant.parse("2026-11-22T14:15:00Z");

        assertThat(AlertMessages.creMessage()).isEqualTo("CRE detected in a culture");
        assertThat(AlertMessages.creEmailSubject("Microbiology")).isEqualTo("CRE detected in a culture: Microbiology");
        assertThat(AlertMessages.creEmailBody("Microbiology", enteredAt))
                .isEqualTo("Microbiology: a culture entered on 22 Nov 2026, 10:15 (Guyana time) has an isolate recorded"
                        + " with CRE (carbapenemase or carbapenem resistance). Review it on the alerts page.");
        // Late evening in Guyana is the next day in UTC.
        assertThat(AlertMessages.creEmailBody("Microbiology", Instant.parse("2026-12-01T02:30:00Z")))
                .contains("a culture entered on 30 Nov 2026, 22:30 (Guyana time)");
    }

    @Test
    void theInAppMessageOfAResultAlertIsChosenByRule() {
        assertThat(AlertMessages.resultMessage("Culture", "CRE")).isEqualTo("CRE detected in a culture");
        assertThat(AlertMessages.resultMessage(null, "CRE")).isEqualTo("CRE detected in a culture");
        assertThat(AlertMessages.resultMessage("Culture", "MBL")).isEqualTo("Culture result: rule MBL");
        assertThat(AlertMessages.resultMessage(null, "MBL")).isEqualTo("Result: rule MBL");
    }

    @Test
    void theCreTextsNameNoFacilityOrganismIdentifierAntibioticChoiceOrAdvice() {
        Instant enteredAt = Instant.parse("2026-11-22T14:15:00Z");
        for (String text : List.of(
                AlertMessages.creMessage(),
                AlertMessages.creEmailSubject("Microbiology"),
                AlertMessages.creEmailBody("Microbiology", enteredAt))) {
            String lower = text.toLowerCase(Locale.ROOT);
            assertThat(lower)
                    .as("no organism, facility, specimen or patient detail: %s", text)
                    .doesNotContain("klebsiella", "coli", "enterobacter", "pneumoniae", "facility", "hospital", "narh")
                    .doesNotContain("blood", "urine", "specimen", "sex", "age band", "region", "p-", "nphrl-");
            // The only antibiotic word allowed is inside the phenotype's form label.
            String withoutLabel = lower.replace(AlertMessages.CRE_LABEL.toLowerCase(Locale.ROOT), "");
            assertThat(withoutLabel)
                    .as("no antibiotic named outside the phenotype's label: %s", text)
                    .doesNotContain("carbapenem", "penem", "meropenem", "imipenem", "ertapenem", "colistin", "cef")
                    .doesNotContain("vancomycin", "amikacin", "gentamicin", "tigecycline", "aztreonam");
            assertThat(lower)
                    .as("no choice, ranking, treatment, isolation or prescribing wording: %s", text)
                    .doesNotContain("treat", "therapy", "prescri", "recommend", "first-choice", "first choice")
                    .doesNotContain("should", "consider", "use ", "isolation", "precaution", "dose", "best");
        }
    }

    @Test
    void rolesAreShownByTheirNameNeverALogin() {
        assertThat(AlertMessages.roleName("LAB_HEAD")).isEqualTo("Lab head");
        assertThat(AlertMessages.roleName("DIRECTOR")).isEqualTo("Director");
        assertThat(AlertMessages.roleName("ANYTHING_ELSE")).isEqualTo("Recipient");
    }
}
