package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Request bodies built to cost the server time or memory (security review of S1.8/S1.8b): huge exponents, a
 * 10,000-digit number, deep nesting and a huge array, in a sample body and in result attributes. Each is a fast 400
 * that echoes nothing and writes nothing (no domain, audit or idempotency row), and a normal request with the same
 * key afterwards is still a normal create.
 */
class HostileBodiesIT extends SamplesAndResultsApiSupport {

    private static final Duration FAST = Duration.ofSeconds(1);

    private static final List<String> HOSTILE_VALUES = List.of(
            "1e1000000000",
            "1e-1000000000",
            "9".repeat(10_000),
            "[".repeat(40) + "1" + "]".repeat(40),
            "{\"a\":".repeat(40) + "1" + "}".repeat(40),
            "[" + "0,".repeat(5_000) + "0]");

    @Test
    void hostileResultAttributesAreAFastBadRequestAndWriteNothing() throws Exception {
        String accession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");
        String key = issueKey(HAEM_CHEM_ENTRY, "result", "haem-chem");
        RowCounts before = counts();

        for (String value : HOSTILE_VALUES) {
            String body = "{\"department\":\"haem-chem\",\"accessionNo\":\"" + accession + "\",\"test\":\"glucose\","
                    + "\"formSchemaVersion\":1,\"attributes\":{\"value\":" + value + "}}";
            assertFastBadRequest(postWithKey(HAEM_CHEM_ENTRY, RESULTS, body, key), value);
        }
        assertThat(counts()).isEqualTo(before);

        MvcResult normal = postWithKey(
                HAEM_CHEM_ENTRY, RESULTS, resultBody("haem-chem", accession, "glucose", 1, Map.of("value", 5.5)), key);
        assertThat(normal.getResponse().getStatus())
                .as("the key was never used")
                .isEqualTo(201);
    }

    /** Regression for the number-amplification finding of the S1.8 privacy-security review. */
    @Test
    void hugeExponentsInAttributesAreAFastFieldErrorWithNoRowsAndNoIdempotencyRecord() throws Exception {
        String accession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");
        RowCounts before = counts();

        for (String value : List.of("1e999999999", "-1e-999999999")) {
            String key = UUID.randomUUID().toString();
            String body = "{\"department\":\"haem-chem\",\"accessionNo\":\"" + accession + "\",\"test\":\"glucose\","
                    + "\"formSchemaVersion\":1,\"attributes\":{\"value\":" + value + "}}";

            MvcResult result = postWithKey(HAEM_CHEM_ENTRY, RESULTS, body, key);

            assertFastBadRequest(result, value);
            assertThat(json(result).at("/errors/0/field").asString()).isEqualTo("attributes");
            assertThat(jdbc.sql("SELECT count(*) FROM idempotency_record WHERE idem_key = :key")
                            .param("key", UUID.fromString(key))
                            .query(Long.class)
                            .single())
                    .isZero();
        }
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void hostileSampleFieldsAreAFastBadRequestAndWriteNothing() throws Exception {
        RowCounts before = counts();

        for (String value : HOSTILE_VALUES) {
            Map<String, Object> fields = sampleBody("serology");
            fields.remove("region");
            String body = jsonMapper.writeValueAsString(fields);
            body = body.substring(0, body.length() - 1) + ",\"region\":" + value + "}";
            assertFastBadRequest(postAs(SEROLOGY_ENTRY, SAMPLES, body), value);
        }
        assertThat(counts()).isEqualTo(before);
    }

    // ---- extreme decimals at the QC endpoints (plan M2.16; deferred item 51) ----

    private static final String QC_RUNS = "/api/v1/qc/runs";

    /** The reader's own refusal of a number out of bounds (JsonRequestReader.NUMBER_OUT_OF_BOUNDS). */
    private static final String OUT_OF_BOUNDS = "contains a number that is too large, too small or has too many digits";

    /**
     * Beyond the integer digits and the scale bound; beyond the scale bound only (one digit, no integer digit); beyond
     * the integer digits only; beyond the scale bound only with 30 integer digits.
     */
    private static final List<String> OUT_OF_BOUNDS_VALUES =
            List.of("1e1000000000", "1e-51", "9".repeat(31), "9".repeat(30) + "." + "9".repeat(51));

    /** The acceptance boundary: 30 digits before the point and 50 after it. */
    private static final String AT_THE_BOUNDARY = "9".repeat(30) + "." + "9".repeat(50);

    private static String createRunBody(String value) {
        return "{\"department\":\"haem-chem\",\"testCode\":\"glucose\",\"runAt\":\"2026-12-01T10:00:00Z\","
                + "\"readings\":[{\"lotId\":\"" + UUID.randomUUID() + "\",\"value\":" + value + "}]}";
    }

    private static String readingBody(String value) {
        return "{\"lotId\":\"" + UUID.randomUUID() + "\",\"value\":" + value + "}";
    }

    private long qcRows() {
        return jdbc.sql("SELECT (SELECT count(*) FROM qc_run) + (SELECT count(*) FROM qc_measurement)")
                .query(Long.class)
                .single();
    }

    private long idempotencyRecords(String key) {
        return jdbc.sql("SELECT count(*) FROM idempotency_record WHERE idem_key = :key")
                .param("key", UUID.fromString(key))
                .query(Long.class)
                .single();
    }

    /**
     * Each refusal is the reader's own field error, with the exact bounds message: a value the reader let through
     * could still get a 400 from a later check, such as the lot's plausible range. The field is the top-level member
     * that holds the number: {@code readings} for a run, {@code value} for a reading.
     */
    private void assertReaderRefusal(MvcResult result, String field, String value) throws Exception {
        assertFastBadRequest(result, value);
        assertThat(json(result).at("/errors/0/field").asString()).as(value).isEqualTo(field);
        assertThat(json(result).at("/errors/0/message").asString()).as(value).isEqualTo(OUT_OF_BOUNDS);
    }

    private void assertNotTheReadersRefusal(MvcResult result) throws Exception {
        assertThat(result.getResponse().getContentAsString()).doesNotContain(OUT_OF_BOUNDS);
    }

    @Test
    void extremeDecimalsInANewQcRunAreTheReadersFieldErrorAndWriteNothing() throws Exception {
        long before = qcRows();
        for (String value : OUT_OF_BOUNDS_VALUES) {
            String key = UUID.randomUUID().toString();

            MvcResult result = postWithKey(HAEM_CHEM_ENTRY, QC_RUNS, createRunBody(value), key);

            assertReaderRefusal(result, "readings", value);
            assertThat(idempotencyRecords(key)).isZero();
        }
        assertThat(qcRows()).isEqualTo(before);

        // The control: the same body with a number at the boundary passes the reader (a later check may refuse it).
        assertNotTheReadersRefusal(postWithKey(
                HAEM_CHEM_ENTRY,
                QC_RUNS,
                createRunBody(AT_THE_BOUNDARY),
                UUID.randomUUID().toString()));
    }

    /** The readings handler parses the path id before the body, so a fresh random id reaches the reader. */
    @Test
    void extremeDecimalsInANewQcReadingAreTheReadersFieldErrorAndWriteNothing() throws Exception {
        String readings = QC_RUNS + "/" + UUID.randomUUID() + "/readings";
        long before = qcRows();
        for (String value : OUT_OF_BOUNDS_VALUES) {
            String key = UUID.randomUUID().toString();

            MvcResult result = postWithKey(HAEM_CHEM_ENTRY, readings, readingBody(value), key);

            assertReaderRefusal(result, "value", value);
            assertThat(idempotencyRecords(key)).isZero();
        }
        assertThat(qcRows()).isEqualTo(before);

        assertNotTheReadersRefusal(postWithKey(
                HAEM_CHEM_ENTRY,
                readings,
                readingBody(AT_THE_BOUNDARY),
                UUID.randomUUID().toString()));
    }

    /** The round trip itself is timed in {@link #postWithTokenAndKey}. */
    private void assertFastBadRequest(MvcResult result, String value) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(value.length() > 40 ? value.substring(0, 40) + "..." : value)
                .isEqualTo(400);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        String body = result.getResponse().getContentAsString();
        assertThat(body).doesNotContain("1000000000").doesNotContain("99999").hasSizeLessThan(2_000);
    }

    @Override
    protected MvcResult postWithTokenAndKey(String token, String path, Object body, String key) throws Exception {
        long start = System.nanoTime();
        MvcResult result = super.postWithTokenAndKey(token, path, body, key);
        Duration took = Duration.ofNanos(System.nanoTime() - start);
        if (result.getResponse().getStatus() == 400) {
            assertThat(took).as("a refused hostile body is answered fast").isLessThan(FAST);
        }
        return result;
    }
}
