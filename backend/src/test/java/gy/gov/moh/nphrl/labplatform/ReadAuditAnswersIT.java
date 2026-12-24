package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;

/**
 * The answers do not change when the four reads become audited (main-application plan, section 5d, step M4.6, "The
 * answers do not change"): each of the four reads, and a create and its replay, gives the same JSON as on the commit
 * before the step. The bodies were recorded on that commit ({@code -Dreadaudit.record=true}, files under
 * {@code src/test/resources/read-audit-answers/}) and are compared as text after one normalisation: every value that
 * differs by run (ids, accession numbers, patient codes, instants) is replaced by a placeholder; property names, their
 * order and every other value are compared as written, decimals included (read as {@code BigDecimal} with their scale
 * kept, so {@code 9.40} and {@code 9.4} differ; code review, round 2, suggestion 4).
 *
 * <p><b>Record mode</b> ({@code -Dreadaudit.record=true}) writes the files and then FAILS at the end of the test, so a
 * recording can never pass as a comparison. Record only with the main code of the commit before the change that the
 * answers must survive (M4.6's evidence, section 8.5, says how it was done).
 */
class ReadAuditAnswersIT extends SamplesAndResultsApiSupport {

    private static final Path RECORDED = Path.of("src/test/resources/read-audit-answers");
    private static final boolean RECORD = Boolean.getBoolean("readaudit.record");
    private static final JsonMapper PLAIN = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
            .build();

    private static final Pattern UUID_VALUE =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern ACCESSION = Pattern.compile("NPHRL-\\d{6}-\\d{4}");
    private static final Pattern PATIENT_CODE = Pattern.compile("P-[2-9A-HJ-NP-Z]{6}");
    private static final Pattern INSTANT = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z");

    /** A day no other test uses, so the list holds this test's one result. */
    private static final Instant RECEIVED = Instant.parse("1998-02-03T15:00:00Z");

    private static final String FIXTURE_TEST = "readaudit_fixture";

    @Test
    void theFourReadsAndACreateWithItsReplayAnswerAsBefore() throws Exception {
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        UUID test = jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = :code")
                .param("department", SEROLOGY)
                .param("code", FIXTURE_TEST)
                .query(UUID.class)
                .optional()
                .orElseGet(() -> fixtures.qualitativeTest(SEROLOGY, FIXTURE_TEST));
        UUID schema = jdbc.sql("SELECT id FROM form_schema WHERE test_definition_id = :test")
                .param("test", test)
                .query(UUID.class)
                .optional()
                .orElseGet(() -> fixtures.formSchema(SEROLOGY, test, 1));
        String accession = "NPHRL-980203-"
                + String.format(Locale.ROOT, "%04d", ThreadLocalRandom.current().nextInt(10_000));
        UUID patient = fixtures.patient(randomCode());
        UUID sample = fixtures.sample(SEROLOGY, patient, accession, RECEIVED);
        UUID result = fixtures.qualitativeResult(SEROLOGY, sample, test, schema, RECEIVED, userId(SEROLOGY_ENTRY));

        compare("sample-viewed", ok(getAs(SEROLOGY_ENTRY, SAMPLES + "/" + sample)));
        compare("sample-looked-up", ok(lookupAs(SEROLOGY_ENTRY, accession)));
        compare("result-viewed", ok(getAs(SEROLOGY_ENTRY, RESULTS + "/" + result)));
        compare(
                "results-listed",
                ok(getAs(
                        SEROLOGY_ENTRY,
                        RESULTS + "?department=serology&status=ENTERED"
                                + "&from=1998-02-03T00:00:00-04:00&to=1998-02-04T00:00:00-04:00")));

        Map<String, Object> body = sampleBody("serology");
        String key = issueKey(SEROLOGY_ENTRY, "sample", "serology");
        MvcResult created = postWithKey(SEROLOGY_ENTRY, SAMPLES, body, key);
        MvcResult replayed = postWithKey(SEROLOGY_ENTRY, SAMPLES, body, key);
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        assertThat(replayed.getResponse().getContentAsString())
                .isEqualTo(created.getResponse().getContentAsString());
        compare("sample-created", created.getResponse().getContentAsString());
        compare("sample-replayed", replayed.getResponse().getContentAsString());

        // Non-empty nested values (code review, round 1, suggestion 6): a Microbiology sample with its facility, and a
        // result entered through the API, with an event id, a flag and a comment.
        String microAccession = microAccession("micro.entry");
        String microLookup = ok(lookupAs("micro.entry", microAccession));
        compare("micro-sample-looked-up", microLookup);
        compare(
                "micro-sample-viewed",
                ok(getAs(
                        "micro.entry",
                        SAMPLES + "/" + PLAIN.readTree(microLookup).get("id").asString())));
        String haemAccession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");
        JsonNode entered = enterResult(
                HAEM_CHEM_ENTRY,
                resultBody(
                        "haem-chem",
                        haemAccession,
                        "glucose",
                        1,
                        Map.of("value", 9.4, "comment", "Synthetic note for a recorded answer")));
        compare(
                "entered-result-viewed",
                ok(getAs(HAEM_CHEM_ENTRY, RESULTS + "/" + entered.get("id").asString())));

        assertThat(RECORD)
                .as("the answers were recorded, not compared: run again without -Dreadaudit.record")
                .isFalse();
    }

    private static String ok(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        return result.getResponse().getContentAsString();
    }

    private void compare(String name, String body) throws IOException {
        String normalised = PLAIN.writeValueAsString(normalise(PLAIN.readTree(body)));
        Path file = RECORDED.resolve(name + ".json");
        if (RECORD) {
            Files.createDirectories(RECORDED);
            Files.writeString(file, normalised + "\n", StandardCharsets.UTF_8);
            return;
        }
        assertThat(Files.exists(file)).as("recorded answer " + file).isTrue();
        assertThat(normalised)
                .as(name)
                .isEqualTo(Files.readString(file, StandardCharsets.UTF_8).strip());
    }

    private static JsonNode normalise(JsonNode node) {
        if (node instanceof ObjectNode object) {
            ObjectNode copy = PLAIN.createObjectNode();
            object.properties().forEach(entry -> copy.set(entry.getKey(), normalise(entry.getValue())));
            return copy;
        }
        if (node instanceof ArrayNode array) {
            ArrayNode copy = PLAIN.createArrayNode();
            array.forEach(element -> copy.add(normalise(element)));
            return copy;
        }
        if (node.isString()) {
            String text = node.asString();
            if (UUID_VALUE.matcher(text).matches()) {
                return StringNode.valueOf("<uuid>");
            }
            if (ACCESSION.matcher(text).matches()) {
                return StringNode.valueOf("<accession>");
            }
            if (PATIENT_CODE.matcher(text).matches()) {
                return StringNode.valueOf("<patient>");
            }
            if (INSTANT.matcher(text).matches()) {
                return StringNode.valueOf("<instant>");
            }
        }
        return node;
    }

    private static String randomCode() {
        String alphabet = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
        StringBuilder code = new StringBuilder("P-");
        for (int i = 0; i < 6; i++) {
            code.append(alphabet.charAt(ThreadLocalRandom.current().nextInt(alphabet.length())));
        }
        return code.toString();
    }
}
