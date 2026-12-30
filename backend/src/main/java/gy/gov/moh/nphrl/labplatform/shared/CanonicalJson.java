package gy.gov.moh.nphrl.labplatform.shared;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Canonical JSON text: the one canonicaliser of the application, used for request fingerprints (idempotency keys,
 * S1.8b) and the published form schema checksums (config, S1.7). Formatting does not matter, meaning does:
 *
 * <ul>
 *   <li>no whitespace; object members sorted by name (Java string order); arrays keep their order;
 *   <li>numbers by value: {@code 13}, {@code 13.0} and {@code 1.3e1} are all written {@code 13}; the output is
 *       always bounded by the input's digits (see {@link #number});
 *   <li>strings escaped by Jackson.
 * </ul>
 */
public final class CanonicalJson {

    /** Largest {@code |scale|} written in plain notation (at most about 100 zeros). */
    static final int MAX_PLAIN_SCALE = 100;

    private static final JsonMapper STRINGS = JsonMapper.builder().build();

    private CanonicalJson() {}

    /** The canonical text of {@code node}. */
    public static String write(JsonNode node) {
        StringBuilder out = new StringBuilder();
        write(node, out);
        return out.toString();
    }

    /** Lowercase hex SHA-256 of the UTF-8 bytes of {@code text}. */
    public static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /**
     * A number by value, never longer than its digits plus a short exponent. Trailing zeros are removed first, so
     * {@code 25}, {@code 25.0} and {@code 2.5e1} are all {@code 25}. Within {@code |scale| <= }
     * {@link #MAX_PLAIN_SCALE} the plain notation is used (byte-identical to the S1.7 form schema checksums); beyond
     * it, {@code <unscaled digits>e<exponent>} (e.g. {@code 1e1000000000}), which a plain number can never equal,
     * instead of expanding into as many zeros as the exponent says.
     */
    static String number(BigDecimal value) {
        if (value.signum() == 0) {
            return "0";
        }
        BigDecimal stripped = value.stripTrailingZeros();
        long scale = stripped.scale();
        if (Math.abs(scale) <= MAX_PLAIN_SCALE) {
            return stripped.toPlainString();
        }
        return stripped.unscaledValue() + "e" + (-scale);
    }

    private static void write(JsonNode node, StringBuilder out) {
        if (node.isObject()) {
            Map<String, JsonNode> sorted = new TreeMap<>();
            node.properties().forEach(entry -> sorted.put(entry.getKey(), entry.getValue()));
            out.append('{');
            Iterator<Map.Entry<String, JsonNode>> members = sorted.entrySet().iterator();
            while (members.hasNext()) {
                Map.Entry<String, JsonNode> member = members.next();
                out.append(STRINGS.writeValueAsString(member.getKey())).append(':');
                write(member.getValue(), out);
                if (members.hasNext()) {
                    out.append(',');
                }
            }
            out.append('}');
        } else if (node.isArray()) {
            out.append('[');
            for (int i = 0; i < node.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                write(node.get(i), out);
            }
            out.append(']');
        } else if (node.isNumber()) {
            out.append(number(node.decimalValue()));
        } else if (node.isString()) {
            out.append(STRINGS.writeValueAsString(node.asString()));
        } else if (node.isBoolean()) {
            out.append(node.booleanValue());
        } else if (node.isNull() || node.isMissingNode()) {
            out.append("null");
        } else {
            throw new IllegalArgumentException("Unsupported JSON node type: " + node.getNodeType());
        }
    }
}
