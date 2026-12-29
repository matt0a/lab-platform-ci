package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * {@code POST /api/v1/results} and {@code GET /api/v1/results/{id}} (plan step S1.8): validation against the
 * current form version, typed-column mapping, flags from the configured ranges and the patient's sex, release at
 * entry, conflicts, and exactly one audit row per entry (none for a refused one).
 */
class ResultEntryIT extends SamplesAndResultsApiSupport {

    @Test
    void aGlucoseAboveTheReferenceRangeIsSavedWithTheHighFlag() throws Exception {
        String accession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");

        JsonNode result =
                enterResult(HAEM_CHEM_ENTRY, resultBody("haem-chem", accession, "glucose", 1, Map.of("value", 6.5)));

        assertThat(result.get("flags")).hasSize(1);
        assertThat(result.get("flags").get(0).asString()).isEqualTo("HIGH");
        assertThat(result.get("valueNumeric").decimalValue()).isEqualByComparingTo("6.5");
        assertThat(result.get("test").asString()).isEqualTo("glucose");
        assertThat(result.get("testName").asString()).isEqualTo("Glucose");
        assertThat(result.get("resultType").asString()).isEqualTo("numeric");
        assertThat(result.get("unit").asString()).isEqualTo("mmol/L");
        assertThat(result.get("accessionNo").asString()).isEqualTo(accession);
        assertThat(result.get("department").asString()).isEqualTo("haem-chem");
        assertThat(result.get("status").asString()).isEqualTo("ENTERED");
        assertThat(result.get("interpretation").isNull()).isTrue();
        assertThat(result.get("attributes")).isEqualTo(jsonMapper.readTree("{\"value\": 6.5}"));
        Instant released = Instant.parse(result.get("releasedAt").asString());
        assertThat(released)
                .as("entry is release (D8)")
                .isEqualTo(Instant.parse(result.get("enteredAt").asString()));
        assertThat(released)
                .isAfterOrEqualTo(Instant.parse(result.get("receivedAt").asString()));

        Map<String, Object> stored = jdbc.sql("""
                        SELECT r.flags::text AS flags, r.value_numeric, r.status, r.released_at IS NOT NULL AS released,
                               r.received_at = s.received_at AS same_received, r.entered_by
                          FROM result r JOIN sample s ON s.id = r.sample_id WHERE r.id = :id
                        """)
                .param("id", UUID.fromString(result.get("id").asString()))
                .query()
                .singleRow();
        assertThat(stored.get("flags")).isEqualTo("{HIGH}");
        assertThat((BigDecimal) stored.get("value_numeric")).isEqualByComparingTo("6.5");
        assertThat(stored.get("released")).isEqualTo(true);
        assertThat(stored.get("same_received")).isEqualTo(true);
        assertThat(stored.get("entered_by")).isEqualTo(userId(HAEM_CHEM_ENTRY));
    }

    /** Glucose: reference 3.9-6.1, critical below 2.5 and above 25.0 (illustrative, D12); limits are inclusive. */
    @ParameterizedTest
    @CsvSource({
        "6.1, ''",
        "3.9, ''",
        "6.2, HIGH",
        "3.8, LOW",
        "2.5, LOW",
        "2.4, CRITICAL_LOW",
        "25.1, CRITICAL_HIGH",
        "25.0, HIGH"
    })
    void glucoseFlagsFollowTheConfiguredRanges(String value, String flag) throws Exception {
        String accession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");

        JsonNode result = enterResult(
                HAEM_CHEM_ENTRY,
                resultBody("haem-chem", accession, "glucose", 1, Map.of("value", new BigDecimal(value))));

        assertThat(flags(result)).isEqualTo(flag.isEmpty() ? List.of() : List.of(flag));
    }

    /**
     * Haemoglobin has a reference range by sex (F 12.0-15.5, M 13.5-17.5) and critical limits 7.0 / 20.0. Sex U has
     * no reference range (no LOW/HIGH), but the critical limits still apply.
     */
    @ParameterizedTest
    @CsvSource({
        "F, 11.0, LOW",
        "M, 13.0, LOW",
        "F, 13.0, ''",
        "M, 17.0, ''",
        "F, 16.0, HIGH",
        "U, 11.0, ''",
        "U, 18.0, ''",
        "U, 6.5, CRITICAL_LOW",
        "U, 21.0, CRITICAL_HIGH"
    })
    void haemoglobinFlagsDependOnTheSexOfThePatient(String sex, String value, String flag) throws Exception {
        Map<String, Object> sample = sampleBody("haem-chem");
        sample.put("sex", sex);
        String accession =
                registerSample(HAEM_CHEM_ENTRY, sample).get("accessionNo").asString();

        JsonNode result = enterResult(
                HAEM_CHEM_ENTRY,
                resultBody("haem-chem", accession, "haemoglobin", 1, Map.of("value", new BigDecimal(value))));

        assertThat(flags(result)).isEqualTo(flag.isEmpty() ? List.of() : List.of(flag));
    }

    /**
     * Creatinine v2 (S3.13 U1, D106): mg/dL with the chemistry report's single interval 0.70-1.50 for every sex, and
     * the illustrative critical limit above 5.66 (D61). Sex U is flagged by the same interval (v1 gave U none).
     */
    @ParameterizedTest
    @CsvSource({
        "F, 0.69, LOW",
        "M, 0.69, LOW",
        "F, 0.70, ''",
        "M, 0.70, ''",
        "F, 1.50, ''",
        "M, 1.50, ''",
        "F, 1.51, HIGH",
        "M, 1.51, HIGH",
        "F, 5.66, HIGH",
        "M, 5.66, HIGH",
        "F, 5.67, CRITICAL_HIGH",
        "M, 5.67, CRITICAL_HIGH",
        "U, 0.69, LOW"
    })
    void creatinineFlagsFollowTheChemistryReportsIntervalForEverySex(String sex, String value, String flag)
            throws Exception {
        Map<String, Object> sample = sampleBody("haem-chem");
        sample.put("sex", sex);
        String accession =
                registerSample(HAEM_CHEM_ENTRY, sample).get("accessionNo").asString();

        JsonNode result = enterResult(
                HAEM_CHEM_ENTRY,
                resultBody("haem-chem", accession, "creatinine", 2, Map.of("value", new BigDecimal(value))));

        assertThat(flags(result)).isEqualTo(flag.isEmpty() ? List.of() : List.of(flag));
        assertThat(result.get("unit").asString()).isEqualTo("mg/dL");
        assertThat(result.get("valueNumeric").decimalValue()).isEqualByComparingTo(value);
    }

    /** Creatinine v2's plausible range is 0.10-35.00 mg/dL: one step outside either bound is refused. */
    @ParameterizedTest
    @CsvSource({"0.09", "35.01"})
    void aCreatinineOutsideThePlausibleRangeIsAFieldErrorAndWritesNothing(String value) throws Exception {
        String accession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");
        RowCounts before = counts();

        assertFieldErrors(
                postAs(
                        HAEM_CHEM_ENTRY,
                        RESULTS,
                        resultBody("haem-chem", accession, "creatinine", 2, Map.of("value", new BigDecimal(value)))),
                "attributes/value");
        assertThat(counts()).isEqualTo(before);
    }

    /**
     * Creatinine v1 (µmol/L) is stored but no longer current: a result posted on it is 409 "Form out of date" and
     * writes nothing, so no value in the old unit is stored beside the mg/dL ones (S3.13 U1, D31).
     */
    @Test
    void aCreatinineResultOnTheOldMicromolarVersionIsAConflictAndWritesNothing() throws Exception {
        String accession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");
        RowCounts before = counts();

        MvcResult stale = postAs(
                HAEM_CHEM_ENTRY,
                RESULTS,
                resultBody("haem-chem", accession, "creatinine", 1, Map.of("value", new BigDecimal("80"))));

        assertThat(stale.getResponse().getStatus())
                .as(stale.getResponse().getContentAsString())
                .isEqualTo(409);
        assertThat(stale.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(json(stale).get("title").asString()).isEqualTo("Form out of date");
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void qualitativeResultsFillTheInterpretationAndTheConfiguredValueField() throws Exception {
        String accession = newAccession(SEROLOGY_ENTRY, "serology");

        JsonNode dengue = enterResult(
                SEROLOGY_ENTRY,
                resultBody(
                        "serology",
                        accession,
                        "dengue_igm",
                        1,
                        Map.of("result", "POSITIVE", "od_value", 1.284, "kit_lot", "DIGM-2611")));
        JsonNode rpr = enterResult(
                SEROLOGY_ENTRY,
                resultBody(
                        "serology",
                        accession,
                        "syphilis_rpr",
                        1,
                        Map.of("result", "REACTIVE", "titre", 8, "kit_lot", "RPR-2611")));

        assertThat(dengue.get("interpretation").asString()).isEqualTo("POSITIVE");
        assertThat(dengue.get("valueNumeric").decimalValue())
                .as("S2.15: the dengue IgM OD is the configured value field")
                .isEqualByComparingTo("1.284");
        assertThat(dengue.get("resultType").asString()).isEqualTo("qualitative");
        assertThat(dengue.get("unit").isNull()).isTrue();
        assertThat(flags(dengue)).isEmpty();
        assertThat(rpr.get("interpretation").asString()).isEqualTo("REACTIVE");
        assertThat(rpr.get("valueNumeric").decimalValue())
                .as("RPR titre stored as the integer denominator")
                .isEqualByComparingTo("8");
        assertThat(flags(rpr)).isEmpty();
    }

    @Test
    void invalidAttributesAreFieldErrorsAtTheirSchemaPathsAndWriteNothing() throws Exception {
        String haemAccession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");
        String serologyAccession = newAccession(SEROLOGY_ENTRY, "serology");
        RowCounts before = counts();

        assertFieldErrors(
                postAs(HAEM_CHEM_ENTRY, RESULTS, resultBody("haem-chem", haemAccession, "glucose", 1, Map.of())),
                "attributes/value");
        assertFieldErrors(
                postAs(
                        HAEM_CHEM_ENTRY,
                        RESULTS,
                        resultBody("haem-chem", haemAccession, "glucose", 1, Map.of("value", 61.0))),
                "attributes/value");
        assertFieldErrors(
                postAs(
                        HAEM_CHEM_ENTRY,
                        RESULTS,
                        resultBody("haem-chem", haemAccession, "glucose", 1, Map.of("value", "high"))),
                "attributes/value");
        assertFieldErrors(
                postAs(
                        HAEM_CHEM_ENTRY,
                        RESULTS,
                        resultBody("haem-chem", haemAccession, "glucose", 1, Map.of("value", 5.0, "note", "x"))),
                "attributes");
        assertFieldErrors(
                postAs(
                        SEROLOGY_ENTRY,
                        RESULTS,
                        resultBody(
                                "serology",
                                serologyAccession,
                                "dengue_igm",
                                1,
                                Map.of("result", "POSITIVE", "kit_lot", "DIGM-2611"))),
                "attributes/od_value");
        assertFieldErrors(
                postAs(
                        SEROLOGY_ENTRY,
                        RESULTS,
                        resultBody(
                                "serology",
                                serologyAccession,
                                "dengue_igm",
                                1,
                                Map.of("result", "EQUIVOCAL", "od_value", 0.351, "kit_lot", "DIGM-2611"))),
                "attributes/result");
        assertFieldErrors(
                postAs(
                        SEROLOGY_ENTRY,
                        RESULTS,
                        resultBody(
                                "serology",
                                serologyAccession,
                                "syphilis_rpr",
                                1,
                                Map.of("result", "NON_REACTIVE", "titre", 8, "kit_lot", "RPR-2611"))),
                "attributes/titre");
        assertFieldErrors(
                postAs(
                        SEROLOGY_ENTRY,
                        RESULTS,
                        resultBody(
                                "serology",
                                serologyAccession,
                                "hiv_rapid",
                                1,
                                Map.of("result", "MAYBE", "kit_lot", "HIVR-2611"))),
                "attributes/result");
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void anUnknownMemberWithAnOddNameIsReportedOnTheAttributesWithoutEchoingIt() throws Exception {
        String accession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");

        MvcResult result = postAs(
                HAEM_CHEM_ENTRY,
                RESULTS,
                resultBody("haem-chem", accession, "glucose", 1, Map.of("value", 5.0, "P-7F3K9Q", "x")));

        assertFieldErrors(result, "attributes");
        assertThat(result.getResponse().getContentAsString()).doesNotContain("P-7F3K9Q");
    }

    @Test
    void attributesThatAreNotAnObjectAreAFieldError() throws Exception {
        String accession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");
        Map<String, Object> body = resultBody("haem-chem", accession, "glucose", 1, Map.of());
        body.put("attributes", List.of(5.0));

        assertFieldErrors(postAs(HAEM_CHEM_ENTRY, RESULTS, body), "attributes");
    }

    @Test
    void aFractionalFormVersionIsAWrongTypeNotTruncated() throws Exception {
        String accession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");
        RowCounts before = counts();
        Map<String, Object> body = resultBody("haem-chem", accession, "glucose", 1, Map.of("value", 5.0));
        body.put("formSchemaVersion", 1.9);

        MvcResult result = postAs(HAEM_CHEM_ENTRY, RESULTS, body);

        assertFieldErrors(result, "formSchemaVersion");
        assertThat(json(result).at("/errors/0/message").asString()).isEqualTo("has the wrong type or format");
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void anUnknownAttributeIsReportedOnTheAttributesWithoutItsName() throws Exception {
        String accession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");

        MvcResult result = postAs(
                HAEM_CHEM_ENTRY,
                RESULTS,
                resultBody("haem-chem", accession, "glucose", 1, Map.of("value", 5.0, "patient_name", "x")));

        assertFieldErrors(result, "attributes");
        assertThat(result.getResponse().getContentAsString()).doesNotContain("patient_name");
    }

    @Test
    void aFormVersionTheTestNeverHadIsABadRequestAndWritesNothing() throws Exception {
        String accession = newAccession(SEROLOGY_ENTRY, "serology");
        RowCounts before = counts();

        MvcResult result = postAs(
                SEROLOGY_ENTRY,
                RESULTS,
                resultBody(
                        "serology", accession, "hiv_rapid", 7, Map.of("result", "NEGATIVE", "kit_lot", "HIVR-2611")));

        assertFieldErrors(result, "formSchemaVersion");
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void missingRequestFieldsAreFieldErrors() throws Exception {
        RowCounts before = counts();

        assertFieldErrors(
                postAs(SEROLOGY_ENTRY, RESULTS, Map.of()),
                "accessionNo",
                "attributes",
                "department",
                "formSchemaVersion",
                "test");
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void aSecondResultForTheSameTestAndSampleIsAConflictAndWritesNothing() throws Exception {
        String accession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");
        enterResult(HAEM_CHEM_ENTRY, resultBody("haem-chem", accession, "glucose", 1, Map.of("value", 5.0)));
        RowCounts before = counts();

        MvcResult again = postAs(
                HAEM_CHEM_ENTRY, RESULTS, resultBody("haem-chem", accession, "glucose", 1, Map.of("value", 5.5)));

        assertThat(again.getResponse().getStatus()).isEqualTo(409);
        assertThat(json(again).get("title").asString()).isEqualTo("Result already recorded");
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void eachEntryWritesExactlyOneAuditRowWithoutIdentifiersOrValues() throws Exception {
        String accession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");
        long before = counts().auditEvents();

        JsonNode result =
                enterResult(HAEM_CHEM_ENTRY, resultBody("haem-chem", accession, "glucose", 1, Map.of("value", 7.25)));

        assertThat(counts().auditEvents()).isEqualTo(before + 1);
        Map<String, Object> audit = jdbc.sql("""
                        SELECT action, entity_type, department_id, actor_id, diff::text AS diff
                          FROM audit_event WHERE entity_id = :id
                        """)
                .param("id", UUID.fromString(result.get("id").asString()))
                .query()
                .singleRow();
        assertThat(audit.get("action")).isEqualTo("RESULT_RECORDED");
        assertThat(audit.get("entity_type")).isEqualTo("RESULT");
        assertThat(audit.get("department_id")).isEqualTo(HAEM_CHEM);
        assertThat(audit.get("actor_id")).isEqualTo(userId(HAEM_CHEM_ENTRY));
        assertThat((String) audit.get("diff"))
                .contains("\"flags\": [\"HIGH\"]")
                .contains("\"formSchemaVersion\": 1")
                .doesNotContain(accession)
                .doesNotContain("NPHRL-")
                .doesNotContain("7.25");
    }

    @Test
    void aResultIsReadBackByIdAsItWasReturnedOnEntry() throws Exception {
        String accession = newAccession(SEROLOGY_ENTRY, "serology");
        JsonNode entered = enterResult(
                SEROLOGY_ENTRY,
                resultBody(
                        "serology",
                        accession,
                        "dengue_igm",
                        1,
                        Map.of("result", "NEGATIVE", "od_value", 0.105, "kit_lot", "DIGM-2611")));

        MvcResult read = getAs(SEROLOGY_HEAD, RESULTS + "/" + entered.get("id").asString());

        assertThat(read.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(read)).isEqualTo(entered);
    }

    @Test
    void aMalformedResultIdIsNotFound() throws Exception {
        assertThat(getAs(SEROLOGY_ENTRY, RESULTS + "/not-a-uuid").getResponse().getStatus())
                .isEqualTo(404);
    }

    private List<String> flags(JsonNode result) {
        List<String> flags = new ArrayList<>();
        result.get("flags").forEach(flag -> flags.add(flag.asString()));
        return flags;
    }

    private void assertFieldErrors(MvcResult result, String... fields) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(400);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        List<String> reported = new ArrayList<>();
        json(result).get("errors").forEach(error -> {
            reported.add(error.get("field").asString());
            assertThat(error.get("message").asString()).isNotBlank();
        });
        assertThat(reported).containsExactlyInAnyOrder(fields);
    }
}
