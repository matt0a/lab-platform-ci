package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.math.BigDecimal;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * {@link CanonicalJson}: numbers by value, members sorted, and the output always bounded by the input size (an
 * exponent such as {@code 1e1000000000} must not expand into a billion digits).
 */
class CanonicalJsonTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    @Test
    void numbersAreWrittenByValue() {
        assertThat(write("25"))
                .isEqualTo(write("25.0"))
                .isEqualTo(write("2.5e1"))
                .isEqualTo("25");
        assertThat(write("0.000")).isEqualTo("0");
        assertThat(write("-1.50")).isEqualTo("-1.5");
        assertThat(write("1e2")).isEqualTo("100");
        assertThat(write("1.5e-3")).isEqualTo("0.0015");
    }

    @Test
    void normalNumbersKeepThePlainNotationUpToTheBound() {
        assertThat(CanonicalJson.write(NODES.numberNode(new BigDecimal("1e100"))))
                .isEqualTo("1" + "0".repeat(100));
        assertThat(CanonicalJson.write(NODES.numberNode(new BigDecimal("1e-100"))))
                .isEqualTo("0." + "0".repeat(99) + "1");
    }

    @Test
    void hugeExponentsStayShortAndKeepEquality() {
        assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
            String big = CanonicalJson.write(NODES.numberNode(new BigDecimal("1e1000000000")));
            String tiny = CanonicalJson.write(NODES.numberNode(new BigDecimal("1e-1000000000")));

            assertThat(big).hasSizeLessThan(40).isEqualTo("1e1000000000");
            assertThat(tiny).hasSizeLessThan(40).isEqualTo("1e-1000000000");
            assertThat(CanonicalJson.write(NODES.numberNode(new BigDecimal("10.0e999999999"))))
                    .as("the same value, written differently")
                    .isEqualTo(big);
            assertThat(CanonicalJson.write(NODES.numberNode(new BigDecimal("1e101"))))
                    .isEqualTo("1e101")
                    .isNotEqualTo(CanonicalJson.write(NODES.numberNode(new BigDecimal("1e100"))));
        });
    }

    @Test
    void membersAreSortedAndArraysKeepTheirOrder() {
        assertThat(write("{\"b\":[3,1],\"a\":{\"d\":true,\"c\":null}}"))
                .isEqualTo("{\"a\":{\"c\":null,\"d\":true},\"b\":[3,1]}");
    }

    private static String write(String json) {
        JsonNode node = JSON.readTree(json);
        return CanonicalJson.write(node);
    }
}
