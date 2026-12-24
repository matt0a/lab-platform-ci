package gy.gov.moh.nphrl.labplatform.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import gy.gov.moh.nphrl.labplatform.shared.CanonicalJson;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The idempotency key header and the request fingerprint (plan S1.8b). */
class IdempotencyRequestTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String KEY = "0198e1a2-3b4c-7d5e-8f60-718293a4b5c6";

    @Test
    void theFingerprintIgnoresFormattingAndMemberOrder() {
        JsonNode a = JSON.readTree("{\"department\":\"serology\",\"region\":4,\"x\":{\"b\":1.50,\"a\":true}}");
        JsonNode b =
                JSON.readTree("{ \"x\": {\"a\": true, \"b\": 1.5}, \"region\": 4.0, \"department\": \"serology\" }");

        assertThat(fingerprint("/api/v1/samples", a)).isEqualTo(fingerprint("/api/v1/samples", b));
    }

    @Test
    void theFingerprintCoversMethodPathDepartmentAndBody() {
        JsonNode body = JSON.readTree("{\"department\":\"serology\",\"region\":4}");
        String base = fingerprint("/api/v1/samples", body);

        assertThat(base).matches("[0-9a-f]{64}");
        assertThat(fingerprint("/api/v1/results", body)).isNotEqualTo(base);
        assertThat(fingerprint("/api/v1/samples", JSON.readTree("{\"department\":\"haem-chem\",\"region\":4}")))
                .isNotEqualTo(base);
        assertThat(fingerprint("/api/v1/samples", JSON.readTree("{\"department\":\"serology\",\"region\":5}")))
                .isNotEqualTo(base);
        assertThat(IdempotentCreates.Request.of(KEY, "PUT", "/api/v1/samples", body)
                        .fingerprint())
                .isNotEqualTo(base);
    }

    /**
     * Stored records keep their fingerprints for the whole MVP, so the hash must never change: the expected value is
     * {@code sha256sum} of {@code POST\n/api/v1/samples\nserology\n{"department":"serology","region":4,"value":6.1}}.
     */
    @Test
    void theFingerprintIsStable() {
        JsonNode body = JSON.readTree("{\"value\": 6.10, \"region\": 4, \"department\": \"serology\"}");

        assertThat(fingerprint("/api/v1/samples", body))
                .isEqualTo("de2dfb76913caeb0828eb47195e1bfcaf48ad73ad8128cae2172e46c409a125d");
    }

    @Test
    void theKeyIsParsedCaseInsensitively() {
        JsonNode body = JSON.readTree("{}");

        assertThat(IdempotentCreates.Request.of(KEY.toUpperCase(), "POST", "/p", body)
                        .key())
                .isEqualTo(UUID.fromString(KEY));
    }

    @Test
    void aMissingOrMalformedKeyIsAFieldErrorWithoutTheValue() {
        for (String key : new String[] {null, "", "  ", "SENTINEL", KEY + "0", "{" + KEY + "}"}) {
            ErrorResponseException failure = catchThrowableOfType(
                    ErrorResponseException.class,
                    () -> IdempotentCreates.Request.of(key, "POST", "/p", JSON.readTree("{}")));

            assertThat(failure).as(String.valueOf(key)).isNotNull();
            assertThat(failure.getStatusCode().value()).isEqualTo(400);
            assertThat((List<?>) failure.getBody().getProperties().get("errors"))
                    .hasSize(1);
            assertThat(String.valueOf(failure.getBody()))
                    .contains("Idempotency-Key")
                    .doesNotContain("SENTINEL");
        }
    }

    @Test
    void canonicalJsonWritesNumbersByValueAndSortsMembers() {
        assertThat(CanonicalJson.write(JSON.readTree("{\"b\":[1.0,2.50,1e1],\"a\":null,\"c\":\"\\u00e9\"}")))
                .isEqualTo("{\"a\":null,\"b\":[1,2.5,10],\"c\":\"é\"}");
        assertThat(CanonicalJson.write(JSON.readTree("{\"z\":0.000}"))).isEqualTo("{\"z\":0}");
    }

    @Test
    void theRequestDoesNotPrintItsKey() {
        assertThat(IdempotentCreates.Request.of(KEY, "POST", "/p", JSON.readTree("{}"))
                        .toString())
                .doesNotContain(KEY);
    }

    private static String fingerprint(String path, JsonNode body) {
        return IdempotentCreates.Request.of(KEY, "POST", path, body).fingerprint();
    }
}
