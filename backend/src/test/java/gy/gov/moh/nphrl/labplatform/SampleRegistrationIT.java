package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * {@code POST /api/v1/samples}, {@code POST /api/v1/samples/lookup} and {@code GET /api/v1/samples/{id}} (plan steps
 * S1.8, S1.13b):
 * accession numbering per Guyana day, the coded patient created once and reused, field-level validation, exactly
 * one audit row per registration and none for a refused one.
 */
class SampleRegistrationIT extends SamplesAndResultsApiSupport {

    @Test
    void registersASampleWithAGeneratedAccessionNumberForTheGuyanaDayOfReceipt() throws Exception {
        Map<String, Object> body = sampleBody("serology");
        // 02:30 UTC on 17 Nov is 22:30 on 16 Nov in Guyana (UTC-4).
        body.put("receivedAt", "2026-11-17T02:30:00Z");
        body.put("collectedAt", "2026-11-17T01:00:00Z");
        body.remove("priority");

        JsonNode sample = registerSample(SEROLOGY_ENTRY, body);

        assertThat(sample.get("accessionNo").asString()).matches("NPHRL-261116-[0-9]{4}");
        assertThat(sample.get("department").asString()).isEqualTo("serology");
        assertThat(sample.get("patientCode").asString()).isEqualTo(body.get("patientCode"));
        assertThat(sample.get("sex").asString()).isEqualTo("F");
        assertThat(sample.get("ageBand").asString()).isEqualTo("25-34");
        assertThat(sample.get("region").asInt()).isEqualTo(4);
        assertThat(sample.get("receivedAt").asString()).isEqualTo("2026-11-17T02:30:00Z");
        assertThat(sample.get("priority").asString()).as("default priority").isEqualTo("ROUTINE");
        assertThat(sample.propertyNames())
                .containsExactlyInAnyOrder(
                        "id",
                        "accessionNo",
                        "department",
                        "patientCode",
                        "sex",
                        "ageBand",
                        "region",
                        "collectedAt",
                        "receivedAt",
                        "priority",
                        "facility",
                        "createdAt");
        assertThat(sample.get("facility").isNull())
                .as("S3b.2: no facility recorded")
                .isTrue();
    }

    /** The tests' installation is a synthetic one; a real one's is {@code InstallationProvenanceIT}'s (M4.32, M4.32b). */
    @Test
    void aRegisteredSampleAndItsPatientCarryTheInstallationsSyntheticFlag() throws Exception {
        Map<String, Object> body = sampleBody("serology");
        JsonNode sample = registerSample(SEROLOGY_ENTRY, body);

        assertThat(jdbc.sql("SELECT is_synthetic FROM sample WHERE id = :id")
                        .param("id", UUID.fromString(sample.get("id").asString()))
                        .query(Boolean.class)
                        .single())
                .isTrue();
        assertThat(jdbc.sql("SELECT is_synthetic FROM patient WHERE patient_code = :code")
                        .param("code", body.get("patientCode"))
                        .query(Boolean.class)
                        .single())
                .as("the new patient")
                .isTrue();
    }

    @Test
    void generatedNumbersAreSequentialPerDayAndSkipNumbersAlreadyTaken() throws Exception {
        LocalDate day = unusedDay();
        String prefix = "NPHRL-%02d%02d%02d-".formatted(day.getYear() % 100, day.getMonthValue(), day.getDayOfMonth());
        // A number typed in by hand (or seeded) before the counter reached it.
        String patient = new SqlFixtures(jdbc).patient(randomPatientCode()).toString();
        new SqlFixtures(jdbc)
                .sample(
                        SEROLOGY,
                        UUID.fromString(patient),
                        prefix + "0002",
                        day.atTime(12, 0).toInstant(java.time.ZoneOffset.ofHours(-4)));

        List<String> numbers = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Map<String, Object> body = sampleBody("haem-chem");
            body.put(
                    "receivedAt",
                    day.atTime(9, 0).toInstant(java.time.ZoneOffset.ofHours(-4)).toString());
            body.remove("collectedAt");
            numbers.add(registerSample(HAEM_CHEM_ENTRY, body).get("accessionNo").asString());
        }

        assertThat(numbers).containsExactly(prefix + "0001", prefix + "0003", prefix + "0004");
    }

    /**
     * A supplied number only locks its day; it never moves the counter, so one sample labelled {@code ...-9999}
     * cannot use up the day's generated numbers (security review of b39e4ef).
     */
    @Test
    void aSuppliedNumberLeavesTheCounterUnchangedAndGenerationContinuesNormally() throws Exception {
        LocalDate day = unusedDay();
        String prefix = prefix(day);

        assertThat(generatedOn(day)).isEqualTo(prefix + "0001");
        assertThat(counterOf(day)).isEqualTo(1);
        assertThat(suppliedOn(day, prefix + "9999")).isEqualTo(prefix + "9999");
        assertThat(counterOf(day)).as("unchanged by the supplied number").isEqualTo(1);
        assertThat(generatedOn(day)).as("the normal next number").isEqualTo(prefix + "0002");
    }

    @Test
    void aSuppliedNumberOnADayWithoutGeneratedNumbersStartsNoSequence() throws Exception {
        LocalDate day = unusedDay();
        String prefix = prefix(day);

        assertThat(suppliedOn(day, prefix + "9999")).isEqualTo(prefix + "9999");
        assertThat(counterOf(day)).as("no number generated yet").isZero();
        assertThat(generatedOn(day)).isEqualTo(prefix + "0001");
    }

    @Test
    void aGeneratedNumberThatWasSuppliedEarlierIsSkipped() throws Exception {
        LocalDate day = unusedDay();
        String prefix = prefix(day);

        assertThat(suppliedOn(day, prefix + "0001")).isEqualTo(prefix + "0001");
        assertThat(suppliedOn(day, prefix + "0002")).isEqualTo(prefix + "0002");
        assertThat(generatedOn(day)).isEqualTo(prefix + "0003");
        assertThat(generatedOn(day)).isEqualTo(prefix + "0004");
    }

    private static String prefix(LocalDate day) {
        return "NPHRL-%02d%02d%02d-".formatted(day.getYear() % 100, day.getMonthValue(), day.getDayOfMonth());
    }

    /** Registers a sample received on {@code day} (Guyana time) with a generated number; returns the number. */
    private String generatedOn(LocalDate day) throws Exception {
        Map<String, Object> body = sampleBody("serology");
        body.put(
                "receivedAt",
                day.atTime(10, 0).toInstant(java.time.ZoneOffset.ofHours(-4)).toString());
        body.remove("collectedAt");
        return registerSample(SEROLOGY_ENTRY, body).get("accessionNo").asString();
    }

    /** Registers a sample received on {@code day} with {@code accessionNo}; returns the stored number. */
    private String suppliedOn(LocalDate day, String accessionNo) throws Exception {
        Map<String, Object> body = sampleBody("serology");
        body.put(
                "receivedAt",
                day.atTime(11, 0).toInstant(java.time.ZoneOffset.ofHours(-4)).toString());
        body.remove("collectedAt");
        body.put("accessionNo", accessionNo);
        return registerSample(SEROLOGY_ENTRY, body).get("accessionNo").asString();
    }

    private int counterOf(LocalDate day) {
        return jdbc.sql("SELECT last_number FROM accession_counter WHERE day = :day")
                .param("day", day)
                .query(Integer.class)
                .single();
    }

    @Test
    void aSuppliedAccessionNumberIsUsedAsIsAndMustContainARealDate() throws Exception {
        String accession = randomAccession();
        Map<String, Object> body = sampleBody("serology");
        body.put("accessionNo", accession);

        assertThat(registerSample(SEROLOGY_ENTRY, body).get("accessionNo").asString())
                .isEqualTo(accession);

        RowCounts before = counts();
        body.put("accessionNo", "NPHRL-261332-0001");
        MvcResult notADate = postAs(SEROLOGY_ENTRY, SAMPLES, body);
        assertFieldErrors(notADate, "accessionNo");
        assertThat(notADate.getResponse().getContentAsString()).doesNotContain("NPHRL-261332");
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void aPatientCodeIsCreatedOnceAndReusedWithTheSameDetails() throws Exception {
        Map<String, Object> first = sampleBody("serology");
        String code = (String) first.get("patientCode");
        registerSample(SEROLOGY_ENTRY, first);
        Map<String, Object> second = sampleBody("haem-chem");
        second.put("patientCode", code);

        JsonNode sample = registerSample(HAEM_CHEM_ENTRY, second);

        assertThat(sample.get("patientCode").asString()).isEqualTo(code);
        assertThat(jdbc.sql("SELECT count(*) FROM patient WHERE patient_code = :code")
                        .param("code", code)
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        assertThat(jdbc.sql("""
                        SELECT count(DISTINCT s.department_id) FROM sample s JOIN patient p ON p.id = s.patient_id
                         WHERE p.patient_code = :code
                        """).param("code", code).query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void aReusedPatientCodeWithDifferentDetailsIsAConflictAndWritesNothing() throws Exception {
        Map<String, Object> first = sampleBody("serology");
        registerSample(SEROLOGY_ENTRY, first);
        RowCounts before = counts();
        double mismatchesBefore = mismatchCount();

        for (Map.Entry<String, Object> change : List.of(
                Map.<String, Object>entry("sex", "M"),
                Map.<String, Object>entry("ageBand", "65+"),
                Map.<String, Object>entry("region", 7))) {
            Map<String, Object> second = sampleBody("serology");
            second.put("patientCode", first.get("patientCode"));
            second.put(change.getKey(), change.getValue());

            MvcResult result = postAs(SEROLOGY_ENTRY, SAMPLES, second);

            assertThat(result.getResponse().getStatus()).as(change.getKey()).isEqualTo(409);
            assertThat(json(result).get("title").asString()).isEqualTo("Patient details do not match");
            assertThat(result.getResponse().getContentAsString())
                    .doesNotContain((String) first.get("patientCode"))
                    .doesNotContain("25-34");
        }
        assertThat(counts()).isEqualTo(before);
        assertThat(mismatchCount()).as("one count per refused mismatch").isEqualTo(mismatchesBefore + 3);
        assertThat(meters.get("labplatform.sample.registration.refusals")
                        .counter()
                        .getId()
                        .getTags())
                .as("no tag beyond the outcome")
                .containsExactly(io.micrometer.core.instrument.Tag.of("outcome", "patient-details-mismatch"));
    }

    @Test
    void aFractionalRegionIsAWrongTypeNotTruncated() throws Exception {
        RowCounts before = counts();
        Map<String, Object> body = sampleBody("serology");
        body.put("region", 4.7);

        MvcResult result = postAs(SEROLOGY_ENTRY, SAMPLES, body);

        assertFieldErrors(result, "region");
        assertThat(json(result).at("/errors/0/message").asString()).isEqualTo("has the wrong type or format");
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void aSuppliedSequenceOfZeroIsAFieldError() throws Exception {
        RowCounts before = counts();
        Map<String, Object> body = sampleBody("serology");
        body.put("accessionNo", "NPHRL-250314-0000");

        assertFieldErrors(postAs(SEROLOGY_ENTRY, SAMPLES, body), "accessionNo");
        assertThat(counts()).isEqualTo(before);
    }

    @org.springframework.beans.factory.annotation.Autowired
    private io.micrometer.core.instrument.MeterRegistry meters;

    private double mismatchCount() {
        io.micrometer.core.instrument.Counter counter = meters.find("labplatform.sample.registration.refusals")
                .tag("outcome", "patient-details-mismatch")
                .counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void missingAndInvalidFieldsAreFieldErrorsWithoutTheSubmittedValues() throws Exception {
        RowCounts before = counts();

        MvcResult empty = postAs(SEROLOGY_ENTRY, SAMPLES, Map.of());
        // patientCode is optional since S1.13b (D40): left out, a new code is generated (GeneratedPatientCodeIT). A
        // supplied code must still be well formed (below).
        assertFieldErrors(empty, "ageBand", "department", "receivedAt", "region", "sex");

        Map<String, Object> invalid = sampleBody("serology");
        invalid.put("patientCode", "P-0OIL1Z");
        invalid.put("sex", "X");
        invalid.put("ageBand", "30-40");
        invalid.put("region", 11);
        invalid.put("priority", "STAT");
        invalid.put("accessionNo", "NPHRL-12345-1");
        MvcResult wrong = postAs(SEROLOGY_ENTRY, SAMPLES, invalid);
        assertFieldErrors(wrong, "accessionNo", "ageBand", "patientCode", "priority", "region", "sex");
        assertThat(wrong.getResponse().getContentAsString())
                .doesNotContain("P-0OIL1Z")
                .doesNotContain("NPHRL-12345-1")
                .doesNotContain("STAT");

        Map<String, Object> badTime = sampleBody("serology");
        badTime.put("receivedAt", "yesterday");
        assertFieldErrors(postAs(SEROLOGY_ENTRY, SAMPLES, badTime), "receivedAt");

        Map<String, Object> unknownField = sampleBody("serology");
        unknownField.put("patientName", "SENTINEL");
        MvcResult unknown = postAs(SEROLOGY_ENTRY, SAMPLES, unknownField);
        assertFieldErrors(unknown, "patientName");
        assertThat(unknown.getResponse().getContentAsString()).doesNotContain("SENTINEL");

        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void timesMustBeInOrderAndNotInTheFuture() throws Exception {
        RowCounts before = counts();
        Map<String, Object> future = sampleBody("serology");
        future.put("receivedAt", Instant.now().plus(1, ChronoUnit.HOURS).toString());
        future.remove("collectedAt");
        Map<String, Object> collectedLate = sampleBody("serology");
        collectedLate.put(
                "collectedAt",
                Instant.parse((String) collectedLate.get("receivedAt"))
                        .plusSeconds(60)
                        .toString());

        assertFieldErrors(postAs(SEROLOGY_ENTRY, SAMPLES, future), "receivedAt");
        assertFieldErrors(postAs(SEROLOGY_ENTRY, SAMPLES, collectedLate), "collectedAt");
        assertThat(counts()).isEqualTo(before);
    }

    /**
     * M1-U4 follow-up (privacy review, note 1): a received time before the start of 2000 in Guyana is refused with a
     * field error on {@code receivedAt}, whether the accession number is generated or supplied. Before the bound, a
     * supplied accession number let any time through (Jackson reads a year before 1, such as {@code -0001}, as an
     * {@link Instant}), and such a row could not be a keyset cursor's boundary.
     */
    @Test
    void aReceivedTimeBefore2000InGuyanaIsAFieldErrorAndWritesNothing() throws Exception {
        RowCounts before = counts();
        for (String received :
                List.of("1999-12-31T23:59:59.999999-04:00", "0000-06-01T00:00:00Z", "-0001-01-01T00:00:00Z")) {
            for (boolean supplied : List.of(false, true)) {
                Map<String, Object> body = sampleBody("serology");
                body.put("receivedAt", received);
                body.remove("collectedAt");
                if (supplied) {
                    body.put("accessionNo", randomAccession());
                }

                MvcResult result = postAs(SEROLOGY_ENTRY, SAMPLES, body);

                assertFieldErrors(result, "receivedAt");
                assertThat(json(result).at("/errors/0/message").asString())
                        .as("%s, supplied number %s", received, supplied)
                        .isEqualTo("must be in 2000 or later");
                // M1-U5 privacy review, note 6: the refusal never echoes the submitted time.
                assertThat(result.getResponse().getContentAsString())
                        .as("%s, supplied number %s", received, supplied)
                        .doesNotContain(received);
            }
        }
        assertThat(counts()).isEqualTo(before);
    }

    /** The bound itself, the first instant of 2000 in Guyana, is accepted with a generated and a supplied number. */
    @Test
    void theFirstInstantOf2000InGuyanaIsAccepted() throws Exception {
        Map<String, Object> generated = sampleBody("serology");
        generated.put("receivedAt", "2000-01-01T00:00:00-04:00");
        generated.remove("collectedAt");
        Map<String, Object> supplied = sampleBody("serology");
        supplied.put("receivedAt", "2000-01-01T04:00:00Z");
        supplied.remove("collectedAt");
        supplied.put("accessionNo", randomAccession());

        JsonNode first = registerSample(SEROLOGY_ENTRY, generated);
        JsonNode second = registerSample(SEROLOGY_ENTRY, supplied);

        assertThat(first.get("receivedAt").asString()).isEqualTo("2000-01-01T04:00:00Z");
        assertThat(first.get("accessionNo").asString()).startsWith("NPHRL-000101-");
        assertThat(second.get("receivedAt").asString()).isEqualTo("2000-01-01T04:00:00Z");
    }

    @Test
    void aBodyThatIsNotAJsonObjectIsABadRequestWithNoFieldErrors() throws Exception {
        for (String body : List.of("not json SENTINEL", "[1, 2]", "{\"department\": ")) {
            MvcResult result = mockMvc.perform(post(SAMPLES)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(SEROLOGY_ENTRY))
                            .header(IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andReturn();

            assertThat(result.getResponse().getStatus()).as(body).isEqualTo(400);
            assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(json(result).get("errors")).isEmpty();
            assertThat(result.getResponse().getContentAsString()).doesNotContain("SENTINEL");
        }
    }

    @Test
    void eachRegistrationWritesExactlyOneAuditRowWithoutIdentifiers() throws Exception {
        long before = counts().auditEvents();

        JsonNode sample = registerSample(SEROLOGY_ENTRY, sampleBody("serology"));

        assertThat(counts().auditEvents()).isEqualTo(before + 1);
        Map<String, Object> audit = jdbc.sql("""
                        SELECT action, entity_type, department_id, actor_id, diff::text AS diff
                          FROM audit_event WHERE entity_id = :id
                        """)
                .param("id", UUID.fromString(sample.get("id").asString()))
                .query()
                .singleRow();
        assertThat(audit.get("action")).isEqualTo("SAMPLE_REGISTERED");
        assertThat(audit.get("entity_type")).isEqualTo("SAMPLE");
        assertThat(audit.get("department_id")).isEqualTo(SEROLOGY);
        assertThat(audit.get("actor_id")).isEqualTo(userId(SEROLOGY_ENTRY));
        assertThat((String) audit.get("diff"))
                .contains("\"patientCreated\": true")
                .doesNotContain(sample.get("accessionNo").asString())
                .doesNotContain(sample.get("patientCode").asString())
                .doesNotContain("NPHRL-")
                .doesNotContain("P-");
    }

    @Test
    void aRegisteredSampleIsFoundByItsAccessionNumber() throws Exception {
        JsonNode registered = registerSample(SEROLOGY_ENTRY, sampleBody("serology"));

        MvcResult found = lookupAs(SEROLOGY_HEAD, registered.get("accessionNo").asString());
        MvcResult byId =
                getAs(SEROLOGY_HEAD, SAMPLES + "/" + registered.get("id").asString());

        assertThat(found.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(found)).isEqualTo(registered);
        assertThat(byId.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(byId)).isEqualTo(registered);
    }

    /** D37: the lookup takes the number in the body; a malformed one is a field error, never echoed. */
    @Test
    void aMalformedOrMissingAccessionNumberInALookupIsAFieldError() throws Exception {
        MvcResult malformed = lookupAs(SEROLOGY_ENTRY, "not-a-number");
        MvcResult missing = mockMvc.perform(post(SAMPLES + "/lookup")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(SEROLOGY_ENTRY))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andReturn();

        for (MvcResult result : List.of(malformed, missing)) {
            assertThat(result.getResponse().getStatus()).isEqualTo(400);
            assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(json(result).at("/errors/0/field").asString()).isEqualTo("accessionNo");
            assertThat(result.getResponse().getContentAsString()).doesNotContain("not-a-number");
        }
    }

    /** A well-formed accession number with a date that does not exist matches no sample: the fixed 404. */
    @Test
    void aWellFormedButImpossibleAccessionNumberIsNotFound() throws Exception {
        MvcResult result = lookupAs(SEROLOGY_ENTRY, "NPHRL-261399-0001");

        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        assertThat(result.getResponse().getContentAsString()).doesNotContain("NPHRL-261399");
    }

    @Test
    void samplesNeedAToken() throws Exception {
        MvcResult result = mockMvc.perform(post(SAMPLES)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(sampleBody("serology"))))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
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

    /** A day in 2024 that no sample in this database was received on, so its counter starts at 1. */
    private LocalDate unusedDay() {
        for (int attempt = 0; attempt < 100; attempt++) {
            LocalDate day = LocalDate.of(2024, 1, 1).plusDays(new java.util.Random().nextInt(366));
            String prefix =
                    "NPHRL-%02d%02d%02d-%%".formatted(day.getYear() % 100, day.getMonthValue(), day.getDayOfMonth());
            boolean used = jdbc.sql("SELECT EXISTS (SELECT 1 FROM sample WHERE accession_no LIKE :prefix)"
                            + " OR EXISTS (SELECT 1 FROM accession_counter WHERE day = :day)")
                    .param("prefix", prefix)
                    .param("day", day)
                    .query(Boolean.class)
                    .single();
            if (!used) {
                return day;
            }
        }
        throw new IllegalStateException("no unused day found");
    }
}
