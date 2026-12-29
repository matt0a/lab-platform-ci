package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Decimal values in result attributes survive storage exactly (Codex review round 3 of S1.8): the jsonb column is
 * written and read back without going through {@code double}, so the POST response, a replay, GET by id and the list
 * all show the same exact value, which also equals {@code value_numeric} and explains its flag. Every request is its
 * own transaction; responses are parsed with a decimal-preserving mapper.
 */
class ResultDecimalPrecisionIT extends SamplesAndResultsApiSupport {

    /** Just above the glucose reference high of 6.1 (illustrative, D12): HIGH, but 6.1 as a double. */
    private static final String VALUE = "6.100000000000000000000000000001";

    private static final JsonMapper DECIMALS = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    @Test
    void anExactDecimalIsTheSameOnEntryReplayReadAndList() throws Exception {
        Instant received = Instant.parse("2022-03-04T05:06:07Z").plusMillis(new java.util.Random().nextInt(1_000_000));
        Map<String, Object> sample = sampleBody("haem-chem");
        sample.put("receivedAt", received.toString());
        sample.remove("collectedAt");
        String accession =
                registerSample(HAEM_CHEM_ENTRY, sample).get("accessionNo").asString();
        String body = "{\"department\":\"haem-chem\",\"accessionNo\":\"" + accession + "\",\"test\":\"glucose\","
                + "\"formSchemaVersion\":1,\"attributes\":{\"value\":" + VALUE + "}}";
        String key = issueKey(HAEM_CHEM_ENTRY, "result", "haem-chem");

        JsonNode entered = decimals(postWithKey(HAEM_CHEM_ENTRY, RESULTS, body, key), 201);
        String id = entered.get("id").asString();
        JsonNode replayed = decimals(postWithKey(HAEM_CHEM_ENTRY, RESULTS, body, key), 201);
        JsonNode read = decimals(getAs(HAEM_CHEM_HEAD, RESULTS + "/" + id), 200);
        JsonNode listed = item(
                decimals(
                        getAs(
                                HAEM_CHEM_ENTRY,
                                RESULTS + "?department=haem-chem&test=glucose&from=" + received + "&to="
                                        + received.plusSeconds(1)),
                        200),
                id);

        for (JsonNode result : List.of(entered, replayed, read, listed)) {
            assertThat(result.at("/attributes/value").decimalValue()).isEqualTo(new BigDecimal(VALUE));
            assertThat(result.get("valueNumeric").decimalValue()).isEqualTo(new BigDecimal(VALUE));
            assertThat(result.get("flags").get(0).asString()).isEqualTo("HIGH");
        }
        assertThat(replayed).isEqualTo(entered);
        assertThat(read).isEqualTo(entered);
        assertThat(listed).isEqualTo(entered);

        Map<String, Object> stored = jdbc.sql("""
                        SELECT r.attributes ->> 'value' AS attribute, r.value_numeric::text AS numeric,
                               i.response_body #>> '{attributes,value}' AS replay
                          FROM result r, idempotency_record i
                         WHERE r.id = :id AND i.idem_key = :key
                        """)
                .param("id", UUID.fromString(id))
                .param("key", UUID.fromString(key))
                .query()
                .singleRow();
        assertThat(stored.get("attribute")).as("jsonb attribute").isEqualTo(VALUE);
        assertThat(stored.get("numeric")).as("value_numeric").isEqualTo(VALUE);
        assertThat(stored.get("replay")).as("stored response").isEqualTo(VALUE);
    }

    private JsonNode decimals(MvcResult result, int status) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(status);
        return DECIMALS.readTree(result.getResponse().getContentAsString());
    }

    private static JsonNode item(JsonNode page, String id) {
        List<JsonNode> matches = new ArrayList<>();
        page.get("items").forEach(item -> {
            if (item.get("id").asString().equals(id)) {
                matches.add(item);
            }
        });
        assertThat(matches).hasSize(1);
        return matches.getFirst();
    }
}
