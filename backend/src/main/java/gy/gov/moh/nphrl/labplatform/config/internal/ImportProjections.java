package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ImportProjection;
import gy.gov.moh.nphrl.labplatform.config.ImportProjection.Field;
import gy.gov.moh.nphrl.labplatform.config.ImportProjection.Kind;
import gy.gov.moh.nphrl.labplatform.config.ImportProjection.NotImportable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;

/**
 * Computes a form version's importable projection from its schema (main-application plan 5c (b), S5.4): the rules of
 * {@link ImportProjection}, applied to the top-level {@code properties} in the schema's order. Pure: no database, no
 * scope; used by {@link ResultFormsAdapter#importProjection} and by the import profiles' check at start.
 */
final class ImportProjections {

    private ImportProjections() {}

    /**
     * The projection of {@code schema}.
     *
     * @param isolatesField the test's isolates field from its department file; non-null makes the form not importable
     */
    static ImportProjection of(JsonNode schema, String isolatesField) {
        List<Field> fields = new ArrayList<>();
        Set<String> required = new TreeSet<>();
        schema.path("required").forEach(name -> required.add(name.asString()));
        JsonNode properties = schema.path("properties");
        for (String name : properties.propertyNames()) {
            field(name, properties.get(name), required.contains(name)).ifPresent(fields::add);
        }
        Optional<NotImportable> refusal = Optional.empty();
        if (isolatesField != null) {
            refusal = Optional.of(NotImportable.HAS_ISOLATES);
        } else if (!fields.stream().map(Field::name).toList().containsAll(required)) {
            refusal = Optional.of(NotImportable.REQUIRED_FIELD_NOT_IMPORTABLE);
        }
        return new ImportProjection(fields, refusal);
    }

    /** The property as a projected field, or empty when it is not in the projection. */
    private static Optional<Field> field(String name, JsonNode property, boolean required) {
        JsonNode type = property.path("type");
        if (!type.isString()) {
            return Optional.empty();
        }
        JsonNode values = property.path("enum");
        switch (type.asString()) {
            case "number" -> {
                return Optional.of(simple(name, Kind.NUMBER, required));
            }
            case "integer" -> {
                return Optional.of(
                        values.isArray() ? enumField(name, property, required) : simple(name, Kind.INTEGER, required));
            }
            case "boolean" -> {
                return Optional.of(simple(name, Kind.BOOLEAN, required));
            }
            case "string" -> {
                if (values.isArray()) {
                    return Optional.of(enumField(name, property, required));
                }
                String format = textOf(property, "format");
                if (format.equals("date")) {
                    return Optional.of(simple(name, Kind.DATE, required));
                }
                if (format.equals("date-time")) {
                    return Optional.of(simple(name, Kind.DATE_TIME, required));
                }
                String pattern = property.path("pattern").isString()
                        ? property.get("pattern").asString()
                        : null;
                JsonNode maxLength = property.path("maxLength");
                if (pattern != null
                        && ImportProjection.REVIEWED_CODE_PATTERNS.contains(pattern)
                        && maxLength.isIntegralNumber()
                        && maxLength.asInt() <= ImportProjection.MAX_CODE_LENGTH) {
                    return Optional.of(new Field(name, Kind.CODE, required, List.of(), Map.of(), pattern, false));
                }
                // Any other string: free text, never imported.
                return Optional.empty();
            }
            default -> {
                // An array or an object (the culture form's isolates), or anything else.
                return Optional.empty();
            }
        }
    }

    /** The text of {@code property}'s {@code key}, or the empty string when it is absent or not text. */
    private static String textOf(JsonNode property, String key) {
        JsonNode value = property.path(key);
        return value.isString() ? value.asString() : "";
    }

    private static Field simple(String name, Kind kind, boolean required) {
        return new Field(name, kind, required, List.of(), Map.of(), null, kind == Kind.INTEGER);
    }

    private static Field enumField(String name, JsonNode property, boolean required) {
        boolean integer = property.path("type").asString().equals("integer");
        List<String> codes = new ArrayList<>();
        property.path("enum").forEach(code -> codes.add(code.asString()));
        Map<String, String> labels = new LinkedHashMap<>();
        JsonNode configured = property.path("x-enum-labels");
        for (String code : codes) {
            JsonNode label = configured.path(code);
            if (label.isString()) {
                labels.put(code, label.asString());
            }
        }
        return new Field(name, Kind.ENUM, required, codes, labels, null, integer);
    }
}
