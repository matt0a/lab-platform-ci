package gy.gov.moh.nphrl.labplatform.shared;

import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads a JSON request body into a request record and validates it with Bean Validation, without ever putting a
 * submitted value into an exception, a log line or the response (same reasoning as the login reader in
 * {@code identity}): Spring MVC logs bound arguments and resolved binding exceptions at DEBUG, and Jackson and
 * Bean Validation messages quote the input, which here may contain patient codes and accession numbers.
 *
 * <ul>
 *   <li>The body is read with a size cap, parsed into a tree (floats as exact decimals) and must be an object.
 *   <li>Members that are not components of the record are field errors ("is not a known field").
 *   <li>A member of the wrong type or format is a field error; the Jackson message is dropped.
 *   <li>Bean Validation runs on the record; each violation becomes {@code {field, message}} with the
 *       annotation's fixed message.
 * </ul>
 *
 * <p><b>Bounded work</b> (security review of S1.8): every body is checked before anything else looks at it, so a
 * small body can never cost much time or memory later (canonical JSON, schema validation, binding, storage).
 *
 * <ul>
 *   <li>Parser limits ({@link StreamReadConstraints}): at most {@link #MAX_NESTING_DEPTH} levels, number tokens of at
 *       most {@link #MAX_NUMBER_LENGTH} characters, {@link #MAX_TOKENS} tokens, the body size cap.
 *   <li>Then a walk of the tree: at most {@link #MAX_NODES} nodes, and every number within
 *       {@code |scale| <= }{@link #MAX_NUMBER_SCALE}, at most {@link #MAX_INTEGER_DIGITS} digits before the decimal
 *       point and at most {@link #MAX_NUMBER_PRECISION} significant digits. A short token such as
 *       {@code 1e1000000000} passes the parser but has a scale of minus one billion: written in plain notation it
 *       would be a billion characters.
 * </ul>
 *
 * Failures are 400 Problem Details from {@link Problems}. Request records should override {@code toString} when
 * they carry identifiers.
 */
@Component
public class JsonRequestReader {

    /** Generous for any request of the MVP (a result form is well under 2 KiB). */
    public static final int MAX_BODY_BYTES = 64 * 1024;

    /** Levels of objects and arrays (a result body uses 2). */
    public static final int MAX_NESTING_DEPTH = 20;

    /** Nodes in the parsed tree (a result body has about 10). */
    public static final int MAX_NODES = 1_000;

    /** Parser tokens; a little more than the node limit allows, so the tree walk gives the precise refusal. */
    static final long MAX_TOKENS = 4L * MAX_NODES;

    /** Characters of one number token. */
    public static final int MAX_NUMBER_LENGTH = 120;

    /** Largest {@code |scale|} of a number: 1e-50 is fine, 1e-51 is not. */
    public static final int MAX_NUMBER_SCALE = 50;

    /** Most digits before the decimal point: 1e29 (30 digits) is fine, 1e30 is not. */
    public static final int MAX_INTEGER_DIGITS = 30;

    /** Most significant digits of a number. */
    public static final int MAX_NUMBER_PRECISION = 100;

    static final String UNKNOWN_FIELD = "is not a known field";
    static final String WRONG_TYPE = "has the wrong type or format";
    static final String NUMBER_OUT_OF_BOUNDS = "contains a number that is too large, too small or has too many digits";

    private final JsonMapper reader;
    private final Validator validator;

    public JsonRequestReader(JsonMapper jsonMapper, Validator validator) {
        JsonFactory bounded = ((JsonFactory) jsonMapper.tokenStreamFactory())
                .rebuild()
                .streamReadConstraints(StreamReadConstraints.builder()
                        .maxNestingDepth(MAX_NESTING_DEPTH)
                        .maxNumberLength(MAX_NUMBER_LENGTH)
                        .maxTokenCount(MAX_TOKENS)
                        .maxDocumentLength(MAX_BODY_BYTES)
                        .maxStringLength(MAX_BODY_BYTES)
                        .maxNameLength(1_000)
                        .build())
                .build();
        // Reading only: request records need no customisation of the application's mapper (which writes responses).
        // Whole-number fields (region, formSchemaVersion) never silently truncate 4.7 to 4.
        this.reader = JsonMapper.builder(bounded)
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .build();
        this.validator = validator;
    }

    /**
     * A parsed and validated body.
     *
     * @param tree the body as parsed (for request fingerprints)
     * @param value the bound, valid request record
     */
    public record Body<T>(JsonNode tree, T value) {}

    /**
     * @throws ErrorResponseException 400 with {@code errors: [{field, message}]}; never quotes a value
     */
    public <T extends Record> Body<T> read(InputStream body, Class<T> type) {
        JsonNode tree = parse(body);
        Set<String> known = Arrays.stream(type.getRecordComponents())
                .map(RecordComponent::getName)
                .collect(Collectors.toSet());
        List<FieldError> unknown = tree.propertyNames().stream()
                .filter(name -> !known.contains(name))
                .map(name -> new FieldError(fieldName(name), UNKNOWN_FIELD))
                .toList();
        if (!unknown.isEmpty()) {
            throw Problems.invalid(unknown);
        }
        T value;
        try {
            value = reader.treeToValue(tree, type);
        } catch (JacksonException wrongType) {
            // The message is deliberately dropped: it can quote the submitted text.
            String field = wrongType.getPath().isEmpty()
                    ? "body"
                    : fieldName(wrongType.getPath().getFirst().getPropertyName());
            throw Problems.invalid(field, WRONG_TYPE);
        }
        List<FieldError> errors = new ArrayList<>();
        for (ConstraintViolation<T> violation : validator.validate(value)) {
            errors.add(new FieldError(violation.getPropertyPath().toString(), violation.getMessage()));
        }
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }
        return new Body<>(tree, value);
    }

    private JsonNode parse(InputStream body) {
        byte[] bytes;
        try {
            bytes = body.readNBytes(MAX_BODY_BYTES + 1);
        } catch (IOException unreadable) {
            throw Problems.malformed();
        }
        if (bytes.length > MAX_BODY_BYTES) {
            throw Problems.malformed();
        }
        JsonNode tree;
        try {
            tree = reader.readTree(bytes);
        } catch (StreamConstraintsException beyondLimits) {
            throw Problems.tooComplex();
        } catch (JacksonException unparseable) {
            // Dropped without its message or cause: Jackson quotes the submitted text.
            throw Problems.malformed();
        }
        if (tree == null || !tree.isObject()) {
            throw Problems.malformed();
        }
        checkBounds(tree);
        return tree;
    }

    /**
     * At most {@link #MAX_NODES} nodes, and every number within the scale and precision bounds (reported on the
     * top-level member that contains it, without the value). Recursion depth is bounded by the parser's nesting
     * limit.
     */
    private static void checkBounds(JsonNode tree) {
        int[] nodes = {1};
        String outOfBounds = null;
        for (Map.Entry<String, JsonNode> member : tree.properties()) {
            if (!walk(member.getValue(), nodes) && outOfBounds == null) {
                outOfBounds = fieldName(member.getKey());
            }
            if (nodes[0] > MAX_NODES) {
                throw Problems.tooComplex();
            }
        }
        if (outOfBounds != null) {
            throw Problems.invalid(outOfBounds, NUMBER_OUT_OF_BOUNDS);
        }
    }

    /** Counts the nodes of {@code node} into {@code nodes}; false if it contains a number out of bounds. */
    private static boolean walk(JsonNode node, int[] nodes) {
        nodes[0]++;
        if (nodes[0] > MAX_NODES) {
            return true; // the caller refuses the whole body
        }
        if (node.isNumber()) {
            return numberWithinBounds(node);
        }
        boolean within = true;
        if (node.isContainer()) {
            for (JsonNode child : node.values()) {
                within &= walk(child, nodes);
                if (nodes[0] > MAX_NODES) {
                    return within;
                }
            }
        }
        return within;
    }

    /**
     * Within the scale, integer-digit and precision bounds; never expands the number. Also the check of every number
     * in a configuration file ({@code ConfigFileReader}, plan M2.16): {@code |scale| <= 50}, at most 30 digits before
     * the point, at most 100 significant digits (redundant for a non-zero number under the first two, which already
     * give at most 80), and a double or float must be finite.
     */
    public static boolean numberWithinBounds(JsonNode number) {
        // Every number token is at most MAX_NUMBER_LENGTH characters (parser limit), so turning it into a
        // BigDecimal is cheap; only expanding its exponent would not be, and that never happens here.
        if (number.isDouble() || number.isFloat()) {
            double value = number.doubleValue();
            if (!Double.isFinite(value)) {
                return false;
            }
        }
        BigDecimal value = number.decimalValue();
        long scale = value.scale();
        long integerDigits = value.signum() == 0 ? 0 : value.precision() - scale;
        return Math.abs(scale) <= MAX_NUMBER_SCALE
                && integerDigits <= MAX_INTEGER_DIGITS
                && value.precision() <= MAX_NUMBER_PRECISION;
    }

    /** A member name as a field name: names that are not plain identifiers are not echoed. */
    private static String fieldName(String name) {
        return name != null && name.matches("[A-Za-z][A-Za-z0-9_]{0,63}") ? name : "body";
    }
}
