package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Fail-closed allow-list of the form-schema shapes our result forms use (department-config skill), so that a schema
 * the backend loads always compiles in the frontend's Ajv 2020 strict mode (plan §2.7, reviews stage1-s1.7 rounds 1
 * and 2). Rather than re-implementing Ajv's strict rules one by one, only this small, known-good subset of draft
 * 2020-12 is accepted; everything else (e.g. {@code patternProperties}, {@code anyOf}, {@code oneOf}, {@code not},
 * {@code $ref}, tuples, union types, typed {@code allOf}) is refused with the keyword's JSON Pointer. CI also
 * compiles every form with the real Ajv ({@code frontend/src/lib/formSchemas.test.ts}).
 *
 * <ul>
 *   <li><b>Root:</b> {@code $schema}, {@code $id}, {@code title}, {@code description}, {@code x-illustrative},
 *       {@code type: "object"}, {@code additionalProperties: false} (both required), {@code properties},
 *       {@code required} (declared fields only) and {@code allOf} as a list of {@code if}/{@code then}/{@code else}
 *       blocks.
 *   <li><b>Fields</b> ({@code properties/<name>}): a single {@code type} ({@code string}, {@code number},
 *       {@code integer}, {@code boolean}) plus {@code title}, {@code description}, {@code enum}, {@code const},
 *       {@code default}, the number keywords on number/integer fields, the string keywords on string fields, and the
 *       {@code x-*} annotations (units, decimals and ranges on number fields; enum labels only with an enum;
 *       {@code x-enum-groups} only on a string enum, naming the group of every code). Values of
 *       {@code enum}/{@code const}/{@code default} must have the field's type.
 *   <li><b>Array fields</b> (S3b.4), {@code type: "array"} with {@code title}, {@code description},
 *       {@code x-illustrative}, a required {@code maxItems} and an optional {@code minItems}, in one of two shapes:
 *       <ul>
 *         <li>an <b>array of enum</b> (a multi-select): {@code items} is {@code {type: "string", enum, x-enum-labels}},
 *             {@code uniqueItems: true} is required and {@code maxItems} is at most the number of values; it may carry
 *             {@code x-eligible-groups} (each value to the groups it applies to, groups named by the one sibling field
 *             with {@code x-enum-groups});
 *         <li>a <b>repeatable group</b> of 1 to {@value #MAX_GROUP_ITEMS} entries: {@code items} is a closed object
 *             ({@code type: "object"}, {@code additionalProperties: false}, {@code properties}, {@code required},
 *             {@code allOf} of conditional blocks over its own fields) whose fields follow these same rules, except
 *             that a group never holds another group; it may carry {@code x-item-label} (the label of one entry).
 *       </ul>
 *   <li><b>A closed object of string enums</b> (S3b.13, a culture isolate's susceptibility results): only inside a
 *       repeatable group entry, at most one per entry, {@code type: "object"} with {@code title}, {@code description},
 *       {@code additionalProperties: false} (required) and non-empty {@code properties}, each a string enum with only
 *       {@code type}, {@code title}, {@code description}, {@code enum} and {@code x-enum-labels} (no array or object
 *       inside); it may carry the five panel hints ({@link #PANEL_HINTS}), whose JSON types are checked here and whose
 *       content the config loader checks against the antibiotic list and the form's rules.
 *   <li><b>Conditional blocks</b> ({@code if}/{@code then}/{@code else}): only {@code properties} and
 *       {@code required}. Each property is a declared field (of the same object) and holds {@code true},
 *       {@code false} or a subschema: {@code const}/{@code enum} (and optionally the field's own {@code type}) for a
 *       scalar field, or {@code type: "array"} with {@code items: {enum}} (a subset of the field's values),
 *       {@code minItems} and {@code maxItems} for an array of enum, or {@code type: "object"} with {@code properties}
 *       setting some of the object's own properties to {@code false} for a closed object of string enums (S3b.13); a
 *       repeatable group takes only {@code true} or {@code false}. Each required name is declared in the same block's {@code properties} (Ajv strictRequired),
 *       e.g. {@code {"properties": {"titre": true}, "required": ["titre"]}}.
 * </ul>
 *
 * Violations are a fixed rule text and a JSON Pointer into the schema (configuration, never data).
 */
final class SchemaConventionChecker {

    /** Most entries a repeatable group may allow (the culture form allows three isolates). */
    static final int MAX_GROUP_ITEMS = 10;

    private static final Set<String> ROOT_KEYWORDS = Set.of(
            "$schema",
            "$id",
            "title",
            "description",
            "x-illustrative",
            "type",
            "additionalProperties",
            "properties",
            "required",
            "allOf");

    private static final Set<String> FIELD_TYPES = Set.of("string", "number", "integer", "boolean");

    private static final Set<String> COMMON_FIELD_KEYWORDS =
            Set.of("type", "title", "description", "enum", "const", "default", "x-illustrative");

    /** Keywords allowed on a field only for these types. */
    private static final Map<String, Set<String>> TYPED_FIELD_KEYWORDS = Map.ofEntries(
            Map.entry("minimum", Set.of("number", "integer")),
            Map.entry("maximum", Set.of("number", "integer")),
            Map.entry("exclusiveMinimum", Set.of("number", "integer")),
            Map.entry("exclusiveMaximum", Set.of("number", "integer")),
            Map.entry("multipleOf", Set.of("number", "integer")),
            Map.entry("x-unit", Set.of("number", "integer")),
            Map.entry("x-decimals", Set.of("number", "integer")),
            Map.entry("x-reference-range", Set.of("number")),
            Map.entry("x-critical-range", Set.of("number")),
            Map.entry("minLength", Set.of("string")),
            Map.entry("maxLength", Set.of("string")),
            Map.entry("pattern", Set.of("string")),
            Map.entry("x-enum-labels", Set.of("string", "number", "integer")),
            Map.entry("x-enum-groups", Set.of("string")));

    private static final Set<String> ARRAY_KEYWORDS = Set.of(
            "type",
            "title",
            "description",
            "x-illustrative",
            "items",
            "uniqueItems",
            "minItems",
            "maxItems",
            "x-item-label",
            "x-eligible-groups");

    private static final Set<String> ENUM_ITEM_KEYWORDS = Set.of("type", "enum", "x-enum-labels");

    private static final Set<String> GROUP_KEYWORDS =
            Set.of("type", "additionalProperties", "properties", "required", "allOf");

    private static final Set<String> CONDITIONAL_KEYWORDS = Set.of("properties", "required");

    private static final Set<String> CONDITIONAL_FIELD_KEYWORDS = Set.of("type", "const", "enum");

    private static final Set<String> CONDITIONAL_ARRAY_KEYWORDS = Set.of("type", "items", "minItems", "maxItems");

    /**
     * The panel hints of a closed object of string enums (S3b.13): the organism groups' antibiotic panels, the
     * antibiotics not reported for some organisms, the urine-only antibiotics, the breakpoint edition and the
     * illustrative-panel note.
     */
    static final Set<String> PANEL_HINTS =
            Set.of("x-panels", "x-panel-exclusions", "x-urine-only", "x-breakpoints", "x-illustrative-panel");

    private static final Set<String> OBJECT_KEYWORDS;

    static {
        Set<String> keywords =
                new HashSet<>(Set.of("type", "title", "description", "additionalProperties", "properties"));
        keywords.addAll(PANEL_HINTS);
        OBJECT_KEYWORDS = Set.copyOf(keywords);
    }

    private static final Set<String> OBJECT_ENUM_KEYWORDS =
            Set.of("type", "title", "description", "enum", "x-enum-labels");

    private static final Set<String> CONDITIONAL_OBJECT_KEYWORDS = Set.of("type", "properties");

    /** A group code of {@code x-enum-groups} and {@code x-eligible-groups}, e.g. {@code ENTEROBACTERALES}. */
    private static final Pattern GROUP_CODE = Pattern.compile("^[A-Z][A-Z0-9_]{0,31}$");

    private SchemaConventionChecker() {}

    /** Every violation as {@code "<rule>, at <pointer>"}; empty when the schema is within the allow-list. */
    static List<String> violations(JsonNode schema) {
        List<String> out = new ArrayList<>();
        if (!schema.isObject()) {
            out.add("a form schema must be a JSON object, at ");
            return out;
        }
        notAllowed(schema, "", ROOT_KEYWORDS, out);
        if (!"object".equals(text(schema.get("type")))) {
            out.add("the root type must be \"object\", at /type");
        }
        JsonNode additional = schema.get("additionalProperties");
        if (additional == null || !additional.isBoolean() || additional.booleanValue()) {
            out.add("additionalProperties must be false, at /additionalProperties");
        }
        JsonNode properties = schema.get("properties");
        if (properties == null || !properties.isObject() || properties.isEmpty()) {
            out.add("properties must be an object of field schemas, at /properties");
            return out;
        }
        fieldsAndRules(schema, "", true, out);
        return out;
    }

    /** The fields, {@code required}, conditional blocks and group hints of an object (the root or a group). */
    private static void fieldsAndRules(JsonNode object, String pointer, boolean groupsAllowed, List<String> out) {
        JsonNode properties = object.get("properties");
        properties
                .properties()
                .forEach(entry ->
                        field(entry.getValue(), pointer + "/properties/" + escape(entry.getKey()), groupsAllowed, out));
        long objects = properties.values().stream()
                .filter(field -> "object".equals(text(field.get("type"))))
                .count();
        if (!groupsAllowed && objects > 1) {
            out.add("a group entry holds at most one object field, at " + pointer + "/properties");
        }
        required(object, pointer, out);
        JsonNode allOf = object.get("allOf");
        if (allOf != null) {
            if (!allOf.isArray() || allOf.isEmpty()) {
                out.add("allOf must be a list of if/then/else blocks, at " + pointer + "/allOf");
            } else {
                for (int i = 0; i < allOf.size(); i++) {
                    conditionalBlock(allOf.get(i), pointer + "/allOf/" + i, properties, out);
                }
            }
        }
        eligibleGroups(properties, pointer + "/properties", out);
    }

    // ---- fields ----

    private static void field(JsonNode field, String pointer, boolean groupsAllowed, List<String> out) {
        if (!field.isObject()) {
            out.add("a field schema must be an object, at " + pointer);
            return;
        }
        String type = text(field.get("type"));
        if ("array".equals(type)) {
            array(field, pointer, groupsAllowed, out);
            return;
        }
        if ("object".equals(type)) {
            object(field, pointer, groupsAllowed, out);
            return;
        }
        if (type == null || !FIELD_TYPES.contains(type)) {
            out.add("type must be one of string, number, integer, boolean, array, at " + pointer + "/type");
            return;
        }
        for (String keyword : field.propertyNames()) {
            if (COMMON_FIELD_KEYWORDS.contains(keyword)) {
                continue;
            }
            Set<String> types = TYPED_FIELD_KEYWORDS.get(keyword);
            if (types == null) {
                out.add("keyword not allowed here, at " + pointer + "/" + escape(keyword));
            } else if (!types.contains(type)) {
                out.add("keyword does not apply to a " + type + " field, at " + pointer + "/" + escape(keyword));
            }
        }
        values(field, pointer, type, out);
        annotations(field, pointer, out);
    }

    /** {@code enum}, {@code const} and {@code default} hold values of the field's type. */
    private static void values(JsonNode field, String pointer, String type, List<String> out) {
        JsonNode values = field.get("enum");
        if (values != null) {
            if (!values.isArray() || values.isEmpty()) {
                out.add("enum must be a non-empty list, at " + pointer + "/enum");
            } else if (!values.values().stream().allMatch(value -> hasType(value, type))) {
                out.add("enum values must have the field's type, at " + pointer + "/enum");
            }
        }
        for (String keyword : List.of("const", "default")) {
            if (field.has(keyword) && !hasType(field.get(keyword), type)) {
                out.add(keyword + " must have the field's type, at " + pointer + "/" + keyword);
            }
        }
        for (String keyword : List.of("x-enum-labels", "x-enum-groups")) {
            if (field.has(keyword) && values == null) {
                out.add(keyword + " needs an enum, at " + pointer + "/" + keyword);
            }
        }
    }

    private static void annotations(JsonNode field, String pointer, List<String> out) {
        for (String keyword : List.of("x-unit", "x-illustrative", "x-item-label")) {
            JsonNode value = field.get(keyword);
            if (value != null && (!value.isString() || value.asString().isBlank())) {
                out.add(keyword + " must be a non-blank string, at " + pointer + "/" + keyword);
            }
        }
        JsonNode decimals = field.get("x-decimals");
        if (decimals != null
                && !(decimals.isIntegralNumber()
                        && decimals.canConvertToInt()
                        && decimals.intValue() >= 0
                        && decimals.intValue() <= 6)) {
            out.add("x-decimals must be an integer from 0 to 6, at " + pointer + "/x-decimals");
        }
        JsonNode labels = field.get("x-enum-labels");
        if (labels != null
                && !(labels.isObject()
                        && labels.values().stream()
                                .allMatch(l -> l.isString() && !l.asString().isBlank()))) {
            out.add("x-enum-labels must map codes to non-blank strings, at " + pointer + "/x-enum-labels");
        }
        JsonNode groups = field.get("x-enum-groups");
        if (groups != null
                && !(groups.isObject()
                        && new HashSet<>(groups.propertyNames()).equals(new HashSet<>(strings(field.get("enum"))))
                        && groups.values().stream().allMatch(SchemaConventionChecker::isGroupCode))) {
            out.add("x-enum-groups must map every enum code to a group code, at " + pointer + "/x-enum-groups");
        }
    }

    // ---- array fields: arrays of enum and repeatable groups (S3b.4) ----

    private static void array(JsonNode field, String pointer, boolean groupsAllowed, List<String> out) {
        notAllowed(field, pointer, ARRAY_KEYWORDS, out);
        annotations(field, pointer, out);
        Integer max = count(field.get("maxItems"));
        Integer min = count(field.get("minItems"));
        if (max == null) {
            out.add("an array field needs maxItems (a whole number), at " + pointer + "/maxItems");
        }
        if (field.has("minItems") && min == null) {
            out.add("minItems must be a whole number, at " + pointer + "/minItems");
        }
        if (max != null && min != null && min > max) {
            out.add("minItems must not exceed maxItems, at " + pointer + "/minItems");
        }
        JsonNode items = field.get("items");
        if (items == null || !items.isObject()) {
            out.add("an array field needs items: a string enum or a group of fields, at " + pointer + "/items");
            return;
        }
        String itemType = text(items.get("type"));
        if ("object".equals(itemType)) {
            group(field, items, pointer, max, groupsAllowed, out);
        } else if ("string".equals(itemType)) {
            enumArray(field, items, pointer, max, out);
        } else {
            out.add("array items must be a string enum or a group of fields (type object), at " + pointer
                    + "/items/type");
        }
    }

    private static void enumArray(JsonNode field, JsonNode items, String pointer, Integer max, List<String> out) {
        if (field.has("x-item-label")) {
            out.add("x-item-label applies to a repeatable group only, at " + pointer + "/x-item-label");
        }
        JsonNode unique = field.get("uniqueItems");
        if (unique == null || !unique.isBoolean() || !unique.booleanValue()) {
            out.add("an array of enum needs uniqueItems: true, at " + pointer + "/uniqueItems");
        }
        String at = pointer + "/items";
        notAllowed(items, at, ENUM_ITEM_KEYWORDS, out);
        JsonNode values = items.get("enum");
        if (values == null
                || !values.isArray()
                || values.isEmpty()
                || !values.values().stream().allMatch(JsonNode::isString)) {
            out.add("the items of an array field must be a non-empty string enum, at " + at + "/enum");
        } else if (max != null && max > values.size()) {
            out.add("maxItems cannot exceed the number of values, at " + pointer + "/maxItems");
        }
        annotations(items, at, out);
    }

    private static void group(
            JsonNode field, JsonNode items, String pointer, Integer max, boolean groupsAllowed, List<String> out) {
        if (!groupsAllowed) {
            out.add("a repeatable group cannot hold another group, at " + pointer + "/items");
            return;
        }
        for (String keyword : List.of("uniqueItems", "x-eligible-groups")) {
            if (field.has(keyword)) {
                out.add(keyword + " does not apply to a repeatable group, at " + pointer + "/" + keyword);
            }
        }
        if (max != null && (max < 1 || max > MAX_GROUP_ITEMS)) {
            out.add("a repeatable group allows 1 to " + MAX_GROUP_ITEMS + " entries, at " + pointer + "/maxItems");
        }
        String at = pointer + "/items";
        notAllowed(items, at, GROUP_KEYWORDS, out);
        JsonNode additional = items.get("additionalProperties");
        if (additional == null || !additional.isBoolean() || additional.booleanValue()) {
            out.add("additionalProperties must be false, at " + at + "/additionalProperties");
        }
        JsonNode properties = items.get("properties");
        if (properties == null || !properties.isObject() || properties.isEmpty()) {
            out.add("properties must be an object of field schemas, at " + at + "/properties");
            return;
        }
        fieldsAndRules(items, at, false, out);
    }

    // ---- a closed object of string enums inside a group entry (S3b.13) ----

    /**
     * A closed object of string enums: only inside a repeatable group entry (never at the root, so never inside a
     * conditional's target at the root either), with string enum properties only and the panel hints.
     */
    private static void object(JsonNode field, String pointer, boolean groupsAllowed, List<String> out) {
        if (groupsAllowed) {
            out.add("an object field is allowed only inside a repeatable group entry, at " + pointer);
            return;
        }
        notAllowed(field, pointer, OBJECT_KEYWORDS, out);
        JsonNode additional = field.get("additionalProperties");
        if (additional == null || !additional.isBoolean() || additional.booleanValue()) {
            out.add("additionalProperties must be false, at " + pointer + "/additionalProperties");
        }
        JsonNode properties = field.get("properties");
        if (properties == null || !properties.isObject() || properties.isEmpty()) {
            out.add("properties must be an object of string enum fields, at " + pointer + "/properties");
        } else {
            properties.properties().forEach(entry -> {
                String at = pointer + "/properties/" + escape(entry.getKey());
                JsonNode property = entry.getValue();
                if (!property.isObject()
                        || !"string".equals(text(property.get("type")))
                        || property.get("enum") == null) {
                    out.add("an object field holds string enum fields only, at " + at);
                    return;
                }
                notAllowed(property, at, OBJECT_ENUM_KEYWORDS, out);
                values(property, at, "string", out);
                annotations(property, at, out);
            });
        }
        panelHints(field, pointer, out);
    }

    /** The JSON types of the panel hints; their content is checked by the config loader. */
    private static void panelHints(JsonNode field, String pointer, List<String> out) {
        JsonNode panels = field.get("x-panels");
        if (panels != null && (!panels.isArray() || panels.isEmpty())) {
            out.add("x-panels must be a non-empty list, at " + pointer + "/x-panels");
        }
        JsonNode exclusions = field.get("x-panel-exclusions");
        if (exclusions != null && !exclusions.isObject()) {
            out.add("x-panel-exclusions must be an object, at " + pointer + "/x-panel-exclusions");
        }
        JsonNode urineOnly = field.get("x-urine-only");
        if (urineOnly != null
                && !(urineOnly.isArray() && urineOnly.values().stream().allMatch(JsonNode::isString))) {
            out.add("x-urine-only must be a list of codes, at " + pointer + "/x-urine-only");
        }
        for (String keyword : List.of("x-breakpoints", "x-illustrative-panel")) {
            JsonNode value = field.get(keyword);
            if (value != null && (!value.isString() || value.asString().isBlank())) {
                out.add(keyword + " must be a non-blank string, at " + pointer + "/" + escape(keyword));
            }
        }
    }

    /**
     * {@code x-eligible-groups} on the arrays of enum of one object: every value of the array maps to a non-empty list
     * of distinct groups, each a group of the object's one field with {@code x-enum-groups}.
     */
    private static void eligibleGroups(JsonNode properties, String pointer, List<String> out) {
        List<JsonNode> grouped = new ArrayList<>();
        properties.values().forEach(field -> {
            if (field.isObject() && field.has("x-enum-groups")) {
                grouped.add(field);
            }
        });
        properties.properties().forEach(entry -> {
            JsonNode eligible = entry.getValue().get("x-eligible-groups");
            if (eligible == null
                    || !"string".equals(text(entry.getValue().path("items").get("type")))) {
                return; // on anything but an array of enum the keyword itself is refused
            }
            String at = pointer + "/" + escape(entry.getKey()) + "/x-eligible-groups";
            if (grouped.size() != 1) {
                out.add("x-eligible-groups needs exactly one sibling field with x-enum-groups, at " + at);
                return;
            }
            Set<String> groups =
                    new HashSet<>(strings(grouped.get(0).get("x-enum-groups").values()));
            Set<String> values =
                    new HashSet<>(strings(entry.getValue().path("items").get("enum")));
            boolean valid = eligible.isObject()
                    && new HashSet<>(eligible.propertyNames()).equals(values)
                    && eligible.values().stream()
                            .allMatch(list -> list.isArray()
                                    && !list.isEmpty()
                                    && list.values().stream().allMatch(JsonNode::isString)
                                    && new HashSet<>(strings(list)).size() == list.size()
                                    && groups.containsAll(strings(list)));
            if (!valid) {
                out.add("x-eligible-groups must map every value to a list of distinct groups of the sibling's"
                        + " x-enum-groups, at " + at);
            }
        });
    }

    // ---- required and conditional blocks ----

    /** Every name in {@code required} is declared in {@code properties} of the same schema object. */
    private static void required(JsonNode schema, String pointer, List<String> out) {
        JsonNode required = schema.get("required");
        if (required == null) {
            return;
        }
        JsonNode properties = schema.path("properties");
        if (!required.isArray()
                || !required.values().stream().allMatch(name -> name.isString() && properties.has(name.asString()))) {
            out.add("required property not declared in properties at the same level, at " + pointer + "/required");
        }
    }

    private static void conditionalBlock(JsonNode block, String pointer, JsonNode fields, List<String> out) {
        if (!block.isObject()) {
            out.add("allOf entries must be if/then/else blocks, at " + pointer);
            return;
        }
        for (String keyword : block.propertyNames()) {
            if (!Set.of("if", "then", "else").contains(keyword)) {
                out.add("keyword not allowed here, at " + pointer + "/" + escape(keyword));
            }
        }
        if (!block.has("if")) {
            out.add("then or else without if, at " + pointer);
        } else if (!block.has("then") && !block.has("else")) {
            out.add("if without then or else, at " + pointer + "/if");
        }
        for (String keyword : List.of("if", "then", "else")) {
            if (block.has(keyword)) {
                conditional(block.get(keyword), pointer + "/" + keyword, fields, out);
            }
        }
    }

    private static void conditional(JsonNode schema, String pointer, JsonNode fields, List<String> out) {
        if (!schema.isObject()) {
            out.add("a conditional block must be an object, at " + pointer);
            return;
        }
        notAllowed(schema, pointer, CONDITIONAL_KEYWORDS, out);
        JsonNode properties = schema.path("properties");
        if (schema.has("properties") && !properties.isObject()) {
            out.add("properties must be an object, at " + pointer + "/properties");
            return;
        }
        properties.properties().forEach(entry -> {
            String at = pointer + "/properties/" + escape(entry.getKey());
            JsonNode declared = fields.get(entry.getKey());
            if (declared == null) {
                out.add("conditional property is not a declared field, at " + at);
                return;
            }
            JsonNode sub = entry.getValue();
            if (sub.isBoolean()) {
                return;
            }
            if (!sub.isObject()) {
                out.add("a conditional property holds true, false or a const/enum schema, at " + at);
                return;
            }
            String fieldType = text(declared.get("type"));
            if ("array".equals(fieldType)) {
                arrayConditional(sub, at, declared, out);
                return;
            }
            if ("object".equals(fieldType)) {
                objectConditional(sub, at, declared, out);
                return;
            }
            notAllowed(sub, at, CONDITIONAL_FIELD_KEYWORDS, out);
            if (sub.has("type") && !Objects.equals(text(sub.get("type")), fieldType)) {
                out.add("conditional type differs from the field's type, at " + at + "/type");
            }
            if (fieldType != null) {
                if (sub.has("const") && !hasType(sub.get("const"), fieldType)) {
                    out.add("const must have the field's type, at " + at + "/const");
                }
                JsonNode values = sub.get("enum");
                if (values != null
                        && (!values.isArray() || !values.values().stream().allMatch(v -> hasType(v, fieldType)))) {
                    out.add("enum values must have the field's type, at " + at + "/enum");
                }
            }
        });
        required(schema, pointer, out);
    }

    /**
     * A conditional subschema on an array field: only on an array of enum (a group takes {@code true} or
     * {@code false}), with {@code type: "array"} (Ajv strictTypes), {@code minItems}, {@code maxItems} and
     * {@code items: {enum}} narrowing the field's own values.
     */
    private static void arrayConditional(JsonNode sub, String at, JsonNode declared, List<String> out) {
        JsonNode declaredItems = declared.path("items");
        if (!"string".equals(text(declaredItems.get("type")))) {
            out.add("a conditional on a repeatable group holds only true or false, at " + at);
            return;
        }
        notAllowed(sub, at, CONDITIONAL_ARRAY_KEYWORDS, out);
        if (!"array".equals(text(sub.get("type")))) {
            out.add("a conditional on an array field needs type \"array\", at " + at + "/type");
        }
        for (String keyword : List.of("minItems", "maxItems")) {
            if (sub.has(keyword) && count(sub.get(keyword)) == null) {
                out.add(keyword + " must be a whole number, at " + at + "/" + keyword);
            }
        }
        JsonNode items = sub.get("items");
        if (items == null) {
            return;
        }
        if (!items.isObject()) {
            out.add("a conditional items schema must be an object with an enum, at " + at + "/items");
            return;
        }
        notAllowed(items, at + "/items", Set.of("enum"), out);
        JsonNode values = items.get("enum");
        List<String> allowed = strings(declaredItems.get("enum"));
        if (values == null
                || !values.isArray()
                || values.isEmpty()
                || !values.values().stream().allMatch(v -> v.isString() && allowed.contains(v.asString()))) {
            out.add("a conditional items enum must be a non-empty subset of the field's values, at " + at
                    + "/items/enum");
        }
    }

    /**
     * A conditional subschema on a closed object of string enums (S3b.13): {@code type: "object"} (Ajv strictTypes)
     * and {@code properties} setting some of the object's own properties to {@code false}, nothing else.
     */
    private static void objectConditional(JsonNode sub, String at, JsonNode declared, List<String> out) {
        notAllowed(sub, at, CONDITIONAL_OBJECT_KEYWORDS, out);
        if (!"object".equals(text(sub.get("type")))) {
            out.add("a conditional on an object field needs type \"object\", at " + at + "/type");
        }
        JsonNode properties = sub.get("properties");
        if (properties == null) {
            return;
        }
        if (!properties.isObject()) {
            out.add("properties must be an object, at " + at + "/properties");
            return;
        }
        JsonNode own = declared.path("properties");
        properties.properties().forEach(entry -> {
            String path = at + "/properties/" + escape(entry.getKey());
            if (!own.has(entry.getKey())) {
                out.add("conditional property is not a declared field, at " + path);
            } else if (!entry.getValue().isBoolean() || entry.getValue().booleanValue()) {
                out.add("a conditional on an object field sets its properties to false only, at " + path);
            }
        });
    }

    // ---- helpers ----

    private static void notAllowed(JsonNode schema, String pointer, Set<String> allowed, List<String> out) {
        for (String keyword : schema.propertyNames()) {
            if (!allowed.contains(keyword)) {
                out.add("keyword not allowed here, at " + pointer + "/" + escape(keyword));
            }
        }
    }

    private static boolean hasType(JsonNode value, String type) {
        return switch (type) {
            case "string" -> value.isString();
            case "integer" ->
                value.isIntegralNumber()
                        || (value.isNumber()
                                && value.decimalValue().stripTrailingZeros().scale() <= 0);
            case "number" -> value.isNumber();
            case "boolean" -> value.isBoolean();
            default -> false;
        };
    }

    /** A non-negative whole number that fits an int, or null. */
    private static Integer count(JsonNode node) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt() || node.intValue() < 0) {
            return null;
        }
        return node.intValue();
    }

    private static boolean isGroupCode(JsonNode node) {
        return node.isString() && GROUP_CODE.matcher(node.asString()).matches();
    }

    /** The string values of an array node (other values and a missing node give nothing). */
    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        if (array != null) {
            array.values().forEach(value -> {
                if (value.isString()) {
                    values.add(value.asString());
                }
            });
        }
        return values;
    }

    /** The string values of a collection of nodes (an object's values). */
    private static List<String> strings(java.util.Collection<JsonNode> nodes) {
        List<String> values = new ArrayList<>();
        nodes.forEach(value -> {
            if (value.isString()) {
                values.add(value.asString());
            }
        });
        return values;
    }

    /** The string value of a node, or null if it is absent or not a string. */
    private static String text(JsonNode node) {
        return node != null && node.isString() ? node.asString() : null;
    }

    /** JSON Pointer escaping of one reference token. */
    private static String escape(String token) {
        return token.replace("~", "~0").replace("/", "~1");
    }
}
