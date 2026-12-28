package gy.gov.moh.nphrl.labplatform.shared;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * JSON with exact decimals, as the {@code jsonb} columns hold it (S1.8 review): floating-point numbers are
 * {@link java.math.BigDecimal}, never {@code double}.
 *
 * <p>Entities with JSON fields keep a {@link #copyOf} of what they are given. Hibernate compares an entity's value
 * with the value it read back from the column to decide whether to update; if one held {@code 9.8} as a double and
 * the other as a decimal they would differ, and an unchanged row would be updated (and its version increased).
 */
public final class ExactJson {

    private static final JsonMapper WRITER = JsonMapper.builder().build();
    private static final JsonMapper EXACT = mapper();

    private ExactJson() {}

    /** A new mapper that reads floating-point numbers as {@code BigDecimal} (Hibernate's JSON columns use one). */
    public static JsonMapper mapper() {
        return JsonMapper.builder()
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .build();
    }

    /**
     * A deep copy of {@code node} as the column would return it: the same JSON text, read with exact decimals (so
     * {@code 9.8} stays {@code 9.8}, and {@code 25.0} stays {@code 25.0}).
     */
    public static JsonNode copyOf(JsonNode node) {
        return EXACT.readTree(WRITER.writeValueAsString(node));
    }
}
