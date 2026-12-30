package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Ajv strict-mode conventions (review stage1-s1.7 round 1). The shared case list
 * {@code schema-conventions/ajv-strict-cases.json} holds schemas the frontend's Ajv 2020 strict mode refuses
 * (checked with {@code check-with-ajv.mjs}); the backend must refuse each of them too, either in the strict
 * networknt dialect or in {@link SchemaConventionChecker}. The real form schemas pass both.
 */
class SchemaConventionCheckerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path CASES = Path.of("src/test/resources/schema-conventions/ajv-strict-cases.json");
    private static final Path FORMS = Path.of("src/main/resources/config/forms");

    @ParameterizedTest(name = "{0}")
    @MethodSource("ajvRejects")
    void everySchemaAjvRejectsIsRejectedByTheBackend(String name, JsonNode schema) {
        boolean metaSchemaRejects =
                !FormSchemaDialect.metaSchemaViolations(schema).isEmpty();
        boolean dialectRejects;
        try {
            FormSchemaDialect.compile(schema);
            dialectRejects = false;
        } catch (RuntimeException e) {
            dialectRejects = true;
        }

        assertThat(metaSchemaRejects
                        || dialectRejects
                        || !SchemaConventionChecker.violations(schema).isEmpty())
                .as("%s is refused by the meta-schema, the strict dialect or the convention checker", name)
                .isTrue();
    }

    /** The four round-3 cases pass the allow-list on keywords; it is the meta-schema that refuses them. */
    @Test
    void invalidValuesOfAllowedKeywordsAreRefusedByTheMetaSchema() throws IOException {
        List<String> metaSchemaCases = new ArrayList<>();
        JSON.readTree(Files.readString(CASES)).get("cases").forEach(c -> {
            if (c.get("name").asString().endsWith("(meta-schema)")) {
                metaSchemaCases.add(c.get("name").asString());
                assertThat(FormSchemaDialect.metaSchemaViolations(c.get("schema")))
                        .as(c.get("name").asString())
                        .isNotEmpty();
            }
        });
        assertThat(metaSchemaCases).hasSize(4);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("realForms")
    void theRealFormSchemasFollowTheConventions(Path file) throws IOException {
        assertThat(SchemaConventionChecker.violations(JSON.readTree(Files.readString(file))))
                .isEmpty();
    }

    /** The two schemas Codex found in round 2 (Ajv rejects both): refused by the allow-list, with the pointer. */
    @Test
    void codexRound2CasesAreRefusedByTheAllowList() {
        JsonNode patternProperties = JSON.readTree("""
                {"type": "object", "additionalProperties": false, "properties": {"value": {"type": "number"}},
                 "patternProperties": {"^val": {"type": "string"}}}
                """);
        JsonNode typedAllOf = JSON.readTree("""
                {"type": "object", "additionalProperties": false,
                 "properties": {"value": {"type": "number", "allOf": [{"type": "string"}]}}}
                """);

        assertThat(SchemaConventionChecker.violations(patternProperties))
                .containsExactly("keyword not allowed here, at /patternProperties");
        assertThat(SchemaConventionChecker.violations(typedAllOf))
                .containsExactly("keyword not allowed here, at /properties/value/allOf");
    }

    /** Fail closed: any keyword outside the allow-list is refused, wherever it is. */
    @ParameterizedTest(name = "{1}")
    @org.junit.jupiter.params.provider.CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            value = {
                "{\"anyOf\": [{\"required\": [\"value\"]}]}|/anyOf",
                "{\"oneOf\": [{\"required\": [\"value\"]}]}|/oneOf",
                "{\"not\": {\"required\": [\"value\"]}}|/not",
                "{\"$defs\": {\"x\": {\"type\": \"number\"}}}|/$defs",
                "{\"dependentSchemas\": {\"value\": {\"required\": [\"value\"]}}}|/dependentSchemas",
                "{\"if\": {\"required\": [\"value\"]}, \"then\": {\"required\": [\"value\"]}}|/if",
                "{\"minProperties\": 1}|/minProperties"
            })
    void unknownRootKeywordsAreRefused(String extra, String pointer) {
        tools.jackson.databind.node.ObjectNode schema = (tools.jackson.databind.node.ObjectNode) JSON.readTree("""
                {"type": "object", "additionalProperties": false, "properties": {"value": {"type": "number"}}}
                """);
        JSON.readTree(extra).properties().forEach(entry -> schema.set(entry.getKey(), entry.getValue()));

        assertThat(SchemaConventionChecker.violations(schema)).contains("keyword not allowed here, at " + pointer);
    }

    @ParameterizedTest(name = "{1}")
    @org.junit.jupiter.params.provider.CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            value = {
                "{\"type\": \"number\", \"$ref\": \"#/x\"}|keyword not allowed here, at /properties/value/$ref",
                "{\"type\": \"number\", \"anyOf\": [{\"minimum\": 1}]}|keyword not allowed here, at /properties/value/anyOf",
                "{\"type\": \"array\", \"maxItems\": 2, \"items\": {\"type\": \"number\"}}|array items must be a"
                        + " string enum or a group of fields (type object), at /properties/value/items/type",
                "{\"type\": [\"string\", \"null\"]}|type must be one of string, number, integer, boolean, array, at"
                        + " /properties/value/type",
                "{\"maximum\": 5}|type must be one of string, number, integer, boolean, array, at"
                        + " /properties/value/type",
                "{\"type\": \"number\", \"maxLength\": 3}|keyword does not apply to a number field, at"
                        + " /properties/value/maxLength",
                "{\"type\": \"string\", \"format\": \"email\"}|keyword not allowed here, at /properties/value/format",
                "{\"type\": \"string\", \"x-unit\": \"g\"}|keyword does not apply to a string field, at"
                        + " /properties/value/x-unit",
                "{\"type\": \"integer\", \"enum\": [1, \"2\"]}|enum values must have the field's type, at"
                        + " /properties/value/enum",
                "{\"type\": \"number\", \"x-unit\": 123}|x-unit must be a non-blank string, at /properties/value/x-unit",
                "{\"type\": \"number\", \"x-decimals\": 4294967296}|x-decimals must be an integer from 0 to 6, at"
                        + " /properties/value/x-decimals"
            })
    void fieldsOutsideTheAllowListAreRefused(String field, String violation) {
        tools.jackson.databind.node.ObjectNode schema = (tools.jackson.databind.node.ObjectNode) JSON.readTree("""
                {"type": "object", "additionalProperties": false, "properties": {}}
                """);
        ((tools.jackson.databind.node.ObjectNode) schema.get("properties")).set("value", JSON.readTree(field));

        assertThat(SchemaConventionChecker.violations(schema)).containsExactly(violation);
    }

    @Test
    void reportsUndeclaredRequiredPropertiesInsideThen() {
        JsonNode schema = JSON.readTree("""
                {"type": "object", "additionalProperties": false,
                 "properties": {"result": {"type": "string", "enum": ["A", "B"]}, "extra": {"type": "number"}},
                 "allOf": [{"if": {"properties": {"result": {"const": "A"}}, "required": ["result"]},
                            "then": {"required": ["extra"]}}]}
                """);

        assertThat(SchemaConventionChecker.violations(schema))
                .containsExactly("required property not declared in properties at the same level, at"
                        + " /allOf/0/then/required");
    }

    /** The shape the RPR and Dengue forms use: accepted. */
    @Test
    void theConditionalPatternOfTheRealFormsIsAccepted() {
        JsonNode schema = JSON.readTree("""
                {"type": "object", "additionalProperties": false,
                 "properties": {"result": {"type": "string", "enum": ["R", "N"]},
                                "titre": {"type": "integer", "minimum": 1, "enum": [1, 2]}},
                 "allOf": [{"if": {"properties": {"result": {"const": "R"}}, "required": ["result"]},
                            "then": {"properties": {"titre": true}, "required": ["titre"]},
                            "else": {"properties": {"titre": false}}}]}
                """);

        assertThat(SchemaConventionChecker.violations(schema)).isEmpty();
    }

    @ParameterizedTest(name = "{1}")
    @org.junit.jupiter.params.provider.CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            value = {
                "{\"if\": {\"properties\": {\"result\": {\"type\": \"number\"}}}, \"then\": {}}|conditional type"
                        + " differs from the field's type, at /allOf/0/if/properties/result/type",
                "{\"if\": {\"properties\": {\"other\": {\"const\": 1}}}, \"then\": {}}|conditional property is not a"
                        + " declared field, at /allOf/0/if/properties/other",
                "{\"if\": {\"properties\": {\"result\": {\"const\": 1}}}, \"then\": {}}|const must have the field's"
                        + " type, at /allOf/0/if/properties/result/const",
                "{\"if\": {\"properties\": {\"result\": {\"minLength\": 1}}}, \"then\": {}}|keyword not allowed here,"
                        + " at /allOf/0/if/properties/result/minLength",
                "{\"if\": {\"type\": \"object\"}, \"then\": {}}|keyword not allowed here, at /allOf/0/if/type",
                "{\"then\": {}}|then or else without if, at /allOf/0",
                "{\"if\": {}}|if without then or else, at /allOf/0/if",
                "{\"if\": {}, \"then\": {}, \"type\": \"string\"}|keyword not allowed here, at /allOf/0/type"
            })
    void conditionalBlocksOutsideTheAllowListAreRefused(String block, String violation) {
        tools.jackson.databind.node.ObjectNode schema = (tools.jackson.databind.node.ObjectNode) JSON.readTree("""
                {"type": "object", "additionalProperties": false,
                 "properties": {"result": {"type": "string", "enum": ["R", "N"]}}}
                """);
        schema.putArray("allOf").add(JSON.readTree(block));

        assertThat(SchemaConventionChecker.violations(schema)).containsExactly(violation);
    }

    // ---- arrays of enum and repeatable groups (S3b.4) ----

    /** A multi-select and a repeatable group with group hints, as the culture form uses them: accepted. */
    @Test
    void theArrayOfEnumAndRepeatableGroupShapesAreAccepted() {
        assertThat(SchemaConventionChecker.violations(JSON.readTree(GROUP_SCHEMA)))
                .isEmpty();
    }

    /**
     * Fail closed on arrays (tests first for S3b.4): each case changes one thing of {@link #GROUP_SCHEMA} and is
     * refused with exactly one rule and pointer.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("arrayCases")
    void arraysOutsideTheAllowListAreRefused(String name, String pointer, String replacement, String violation) {
        tools.jackson.databind.node.ObjectNode schema =
                (tools.jackson.databind.node.ObjectNode) JSON.readTree(GROUP_SCHEMA);
        JsonNode changed = JSON.readTree(replacement);
        int slash = pointer.lastIndexOf('/');
        JsonNode parent = schema.at(pointer.substring(0, slash));
        String key = pointer.substring(slash + 1);
        if (parent instanceof tools.jackson.databind.node.ObjectNode object) {
            if (changed.isMissingNode() || changed.isNull()) {
                object.remove(key);
            } else {
                object.set(key, changed);
            }
        } else {
            ((tools.jackson.databind.node.ArrayNode) parent).set(Integer.parseInt(key), changed);
        }

        assertThat(SchemaConventionChecker.violations(schema)).as(name).containsExactly(violation);
    }

    /** A root multi-select ({@code tags}) and a group ({@code entries}) whose entries carry the group hints. */
    private static final String GROUP_SCHEMA = """
            {"type": "object", "additionalProperties": false,
             "properties": {
               "tags": {"type": "array", "title": "Tags", "uniqueItems": true, "minItems": 0, "maxItems": 2,
                        "items": {"type": "string", "enum": ["A", "B"], "x-enum-labels": {"A": "a", "B": "b"}}},
               "entries": {"type": "array", "title": "Entries", "minItems": 1, "maxItems": 3, "x-item-label": "Entry",
                 "items": {"type": "object", "additionalProperties": false,
                   "required": ["kind", "done"],
                   "properties": {
                     "kind": {"type": "string", "enum": ["K1", "K2"], "x-enum-groups": {"K1": "G1", "K2": "G2"}},
                     "done": {"type": "boolean"},
                     "marks": {"type": "array", "uniqueItems": true, "maxItems": 2,
                               "items": {"type": "string", "enum": ["M1", "M2"]},
                               "x-eligible-groups": {"M1": ["G1"], "M2": ["G1", "G2"]}}},
                   "allOf": [
                     {"if": {"properties": {"done": {"const": false}}, "required": ["done"]},
                      "then": {"properties": {"marks": false}}},
                     {"if": {"properties": {"kind": {"const": "K2"}}, "required": ["kind"]},
                      "then": {"properties": {"marks": {"type": "array", "maxItems": 1, "items": {"enum": ["M2"]}}}}}
                   ]}}},
             "allOf": [{"if": {"properties": {"tags": {"type": "array", "maxItems": 0}}},
                        "then": {"properties": {"entries": false}}}]}
            """;

    private static final String ENTRY = "/properties/entries";
    private static final String ENTRY_FIELDS = ENTRY + "/items/properties";
    private static final String ENTRY_RULE = ENTRY + "/items/allOf/1/then/properties/marks";

    static Stream<Object[]> arrayCases() {
        return Stream.of(
                new Object[] {
                    "multi-select without uniqueItems",
                    "/properties/tags/uniqueItems",
                    "null",
                    "an array of enum needs uniqueItems: true, at /properties/tags/uniqueItems"
                },
                new Object[] {
                    "multi-select allowing duplicates",
                    "/properties/tags/uniqueItems",
                    "false",
                    "an array of enum needs uniqueItems: true, at /properties/tags/uniqueItems"
                },
                new Object[] {
                    "array without maxItems",
                    "/properties/tags/maxItems",
                    "null",
                    "an array field needs maxItems (a whole number), at /properties/tags/maxItems"
                },
                new Object[] {
                    "maxItems above the number of values",
                    "/properties/tags/maxItems",
                    "3",
                    "maxItems cannot exceed the number of values, at /properties/tags/maxItems"
                },
                new Object[] {
                    "minItems above maxItems",
                    "/properties/tags/minItems",
                    "3",
                    "minItems must not exceed maxItems, at /properties/tags/minItems"
                },
                new Object[] {
                    "multi-select with a text keyword",
                    "/properties/tags/items",
                    "{\"type\": \"string\", \"enum\": [\"A\", \"B\"], \"maxLength\": 5}",
                    "keyword not allowed here, at /properties/tags/items/maxLength"
                },
                new Object[] {
                    "array without items",
                    "/properties/extra",
                    "{\"type\": \"array\", \"maxItems\": 1}",
                    "an array field needs items: a string enum or a group of fields, at /properties/extra/items"
                },
                new Object[] {
                    "tuple keyword",
                    "/properties/tags/prefixItems",
                    "[{\"type\": \"string\"}]",
                    "keyword not allowed here, at /properties/tags/prefixItems"
                },
                new Object[] {
                    "contains keyword",
                    "/properties/tags/contains",
                    "{\"const\": \"A\"}",
                    "keyword not allowed here, at /properties/tags/contains"
                },
                new Object[] {
                    "item label on a multi-select",
                    "/properties/tags/x-item-label",
                    "\"Tag\"",
                    "x-item-label applies to a repeatable group only, at /properties/tags/x-item-label"
                },
                new Object[] {
                    "blank item label",
                    ENTRY + "/x-item-label",
                    "\" \"",
                    "x-item-label must be a non-blank string, at " + ENTRY + "/x-item-label"
                },
                new Object[] {
                    "open group",
                    ENTRY + "/items/additionalProperties",
                    "true",
                    "additionalProperties must be false, at " + ENTRY + "/items/additionalProperties"
                },
                new Object[] {
                    "group too large",
                    ENTRY + "/maxItems",
                    "11",
                    "a repeatable group allows 1 to 10 entries, at " + ENTRY + "/maxItems"
                },
                new Object[] {
                    "unique group entries",
                    ENTRY + "/uniqueItems",
                    "true",
                    "uniqueItems does not apply to a repeatable group, at " + ENTRY + "/uniqueItems"
                },
                new Object[] {
                    "group with an unknown keyword",
                    ENTRY + "/items/minProperties",
                    "1",
                    "keyword not allowed here, at " + ENTRY + "/items/minProperties"
                },
                new Object[] {
                    "group in a group",
                    ENTRY_FIELDS + "/inner",
                    "{\"type\": \"array\", \"maxItems\": 1, \"items\": {\"type\": \"object\", "
                            + "\"additionalProperties\": false, \"properties\": {\"a\": {\"type\": \"string\"}}}}",
                    "a repeatable group cannot hold another group, at " + ENTRY_FIELDS + "/inner/items"
                },
                new Object[] {
                    "group field outside the allow-list",
                    ENTRY_FIELDS + "/kind/format",
                    "\"email\"",
                    "keyword not allowed here, at " + ENTRY_FIELDS + "/kind/format"
                },
                new Object[] {
                    "group requiring an undeclared field",
                    ENTRY + "/items/required",
                    "[\"kind\", \"other\"]",
                    "required property not declared in properties at the same level, at " + ENTRY + "/items/required"
                },
                new Object[] {
                    "groups not matching the codes",
                    ENTRY_FIELDS + "/kind/x-enum-groups",
                    "{\"K1\": \"G1\", \"K3\": \"G2\"}",
                    "x-enum-groups must map every enum code to a group code, at " + ENTRY_FIELDS + "/kind/x-enum-groups"
                },
                new Object[] {
                    "eligibility naming an unknown group",
                    ENTRY_FIELDS + "/marks/x-eligible-groups",
                    "{\"M1\": [\"G1\"], \"M2\": [\"G3\"]}",
                    "x-eligible-groups must map every value to a list of distinct groups of the sibling's"
                            + " x-enum-groups, at " + ENTRY_FIELDS + "/marks/x-eligible-groups"
                },
                new Object[] {
                    "eligibility missing a value",
                    ENTRY_FIELDS + "/marks/x-eligible-groups",
                    "{\"M1\": [\"G1\"]}",
                    "x-eligible-groups must map every value to a list of distinct groups of the sibling's"
                            + " x-enum-groups, at " + ENTRY_FIELDS + "/marks/x-eligible-groups"
                },
                new Object[] {
                    "eligibility without a grouped sibling",
                    ENTRY_FIELDS + "/kind/x-enum-groups",
                    "null",
                    "x-eligible-groups needs exactly one sibling field with x-enum-groups, at " + ENTRY_FIELDS
                            + "/marks/x-eligible-groups"
                },
                new Object[] {
                    "eligibility on a group",
                    ENTRY + "/x-eligible-groups",
                    "{}",
                    "x-eligible-groups does not apply to a repeatable group, at " + ENTRY + "/x-eligible-groups"
                },
                new Object[] {
                    "array conditional without type (Ajv strictTypes)",
                    ENTRY_RULE + "/type",
                    "null",
                    "a conditional on an array field needs type \"array\", at " + ENTRY_RULE + "/type"
                },
                new Object[] {
                    "array conditional widening the values",
                    ENTRY_RULE + "/items",
                    "{\"enum\": [\"M2\", \"M3\"]}",
                    "a conditional items enum must be a non-empty subset of the field's values, at " + ENTRY_RULE
                            + "/items/enum"
                },
                new Object[] {
                    "array conditional with another keyword",
                    ENTRY_RULE + "/uniqueItems",
                    "true",
                    "keyword not allowed here, at " + ENTRY_RULE + "/uniqueItems"
                },
                new Object[] {
                    "array conditional with a fractional count",
                    ENTRY_RULE + "/maxItems",
                    "1.5",
                    "maxItems must be a whole number, at " + ENTRY_RULE + "/maxItems"
                },
                new Object[] {
                    "conditional schema on a group",
                    "/allOf/0/then/properties/entries",
                    "{\"type\": \"array\", \"maxItems\": 1}",
                    "a conditional on a repeatable group holds only true or false, at /allOf/0/then/properties/entries"
                });
    }

    // ---- a closed object of string enums inside a group entry (S3b.13 U1b) ----

    /**
     * A group entry holding one closed object of string enums with the five panel hints, and an object conditional
     * setting some of its properties to false: accepted by the allow-list, and compiled by the strict dialect, which
     * knows the hints.
     */
    @Test
    void aClosedObjectOfStringEnumsInsideAGroupEntryIsAccepted() {
        JsonNode schema = JSON.readTree(OBJECT_SCHEMA);

        assertThat(SchemaConventionChecker.violations(schema)).isEmpty();
        com.networknt.schema.Schema compiled = FormSchemaDialect.compile(schema);
        assertThat(compiled.validate(
                        JSON.readTree("{\"entries\": [{\"kind\": \"K1\", \"results\": {\"A1\": \"S\"}}]}")))
                .isEmpty();
        assertThat(compiled.validate(
                        JSON.readTree("{\"entries\": [{\"kind\": \"K1\", \"results\": {\"A2\": \"S\"}}]}")))
                .as("set to false by the conditional")
                .isNotEmpty();
        assertThat(compiled.validate(JSON.readTree("{\"entries\": [{\"kind\": \"K2\", \"results\": {}}]}")))
                .as("the object set to false")
                .isNotEmpty();
        assertThat(compiled.validate(
                        JSON.readTree("{\"entries\": [{\"kind\": \"K1\", \"results\": {\"A3\": \"S\"}}]}")))
                .as("closed")
                .isNotEmpty();
    }

    /** Fail closed on the new shape: each case changes one thing of {@link #OBJECT_SCHEMA}; exactly one violation. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("objectCases")
    void objectFieldsOutsideTheAllowListAreRefused(String name, String pointer, String replacement, String violation) {
        tools.jackson.databind.node.ObjectNode schema =
                (tools.jackson.databind.node.ObjectNode) JSON.readTree(OBJECT_SCHEMA);
        JsonNode changed = JSON.readTree(replacement);
        int slash = pointer.lastIndexOf('/');
        tools.jackson.databind.node.ObjectNode parent =
                (tools.jackson.databind.node.ObjectNode) schema.at(pointer.substring(0, slash));
        String key = pointer.substring(slash + 1);
        if (changed.isMissingNode() || changed.isNull()) {
            parent.remove(key);
        } else {
            parent.set(key, changed);
        }

        assertThat(SchemaConventionChecker.violations(schema)).as(name).containsExactly(violation);
    }

    /** A group entry ({@code entries}) holding a closed object of string enums ({@code results}) with the hints. */
    private static final String OBJECT_SCHEMA = """
            {"type": "object", "additionalProperties": false,
             "properties": {
               "entries": {"type": "array", "title": "Entries", "minItems": 1, "maxItems": 3,
                 "items": {"type": "object", "additionalProperties": false, "required": ["kind"],
                   "properties": {
                     "kind": {"type": "string", "enum": ["K1", "K2"], "x-enum-groups": {"K1": "G1", "K2": "G2"}},
                     "results": {"type": "object", "title": "Results", "description": "One letter per agent.",
                       "additionalProperties": false,
                       "properties": {
                         "A1": {"type": "string", "title": "Agent one", "enum": ["S", "I", "R"],
                                "x-enum-labels": {"S": "s", "I": "i", "R": "r"}},
                         "A2": {"type": "string", "title": "Agent two", "description": "d", "enum": ["S", "I", "R"]}},
                       "x-panels": [{"group": "G1", "label": [{"text": "Group one", "italic": true}],
                                     "antibiotics": ["A1", "A2"]}],
                       "x-panel-exclusions": {"K1": ["A2"]},
                       "x-urine-only": ["A2"],
                       "x-breakpoints": "Test edition",
                       "x-illustrative-panel": "Test panel."}},
                   "allOf": [
                     {"if": {"properties": {"kind": {"const": "K2"}}, "required": ["kind"]},
                      "then": {"properties": {"results": false}}},
                     {"if": {"properties": {"kind": {"const": "K1"}}, "required": ["kind"]},
                      "then": {"properties": {"results": {"type": "object", "properties": {"A2": false}}}}}
                   ]}}}}
            """;

    private static final String RESULTS = "/properties/entries/items/properties/results";
    private static final String RESULTS_RULE = "/properties/entries/items/allOf/1/then/properties/results";

    static Stream<Object[]> objectCases() {
        String onlyEnums = "an object field holds string enum fields only, at " + RESULTS + "/properties/A3";
        return Stream.of(
                new Object[] {
                    "an object at the root",
                    "/properties/top",
                    "{\"type\": \"object\", \"additionalProperties\": false, \"properties\": {\"A\": {\"type\":"
                            + " \"string\", \"enum\": [\"S\"]}}}",
                    "an object field is allowed only inside a repeatable group entry, at /properties/top"
                },
                new Object[] {
                    "an open object",
                    RESULTS + "/additionalProperties",
                    "null",
                    "additionalProperties must be false, at " + RESULTS + "/additionalProperties"
                },
                new Object[] {
                    "an array inside the object",
                    RESULTS + "/properties/A3",
                    "{\"type\": \"array\", \"maxItems\": 1, \"items\": {\"type\": \"string\", \"enum\": [\"S\"]}}",
                    onlyEnums
                },
                new Object[] {
                    "an object inside the object",
                    RESULTS + "/properties/A3",
                    "{\"type\": \"object\", \"additionalProperties\": false, \"properties\": {}}",
                    onlyEnums
                },
                new Object[] {
                    "free text inside the object", RESULTS + "/properties/A3", "{\"type\": \"string\"}", onlyEnums
                },
                new Object[] {
                    "a number inside the object",
                    RESULTS + "/properties/A3",
                    "{\"type\": \"number\", \"enum\": [1]}",
                    onlyEnums
                },
                new Object[] {
                    "another keyword on a property of the object",
                    RESULTS + "/properties/A1/default",
                    "\"S\"",
                    "keyword not allowed here, at " + RESULTS + "/properties/A1/default"
                },
                new Object[] {
                    "another keyword on the object",
                    RESULTS + "/minProperties",
                    "1",
                    "keyword not allowed here, at " + RESULTS + "/minProperties"
                },
                new Object[] {
                    "two objects in one entry",
                    "/properties/entries/items/properties/more",
                    "{\"type\": \"object\", \"additionalProperties\": false, \"properties\": {\"B\": {\"type\":"
                            + " \"string\", \"enum\": [\"S\"]}}}",
                    "a group entry holds at most one object field, at /properties/entries/items/properties"
                },
                new Object[] {
                    "a panel hint on another field",
                    "/properties/entries/items/properties/kind/x-panels",
                    "[]",
                    "keyword not allowed here, at /properties/entries/items/properties/kind/x-panels"
                },
                new Object[] {
                    "an empty x-panels",
                    RESULTS + "/x-panels",
                    "[]",
                    "x-panels must be a non-empty list, at " + RESULTS + "/x-panels"
                },
                new Object[] {
                    "x-panel-exclusions that is not an object",
                    RESULTS + "/x-panel-exclusions",
                    "[]",
                    "x-panel-exclusions must be an object, at " + RESULTS + "/x-panel-exclusions"
                },
                new Object[] {
                    "x-urine-only that is not a list of codes",
                    RESULTS + "/x-urine-only",
                    "[1]",
                    "x-urine-only must be a list of codes, at " + RESULTS + "/x-urine-only"
                },
                new Object[] {
                    "blank x-breakpoints",
                    RESULTS + "/x-breakpoints",
                    "\" \"",
                    "x-breakpoints must be a non-blank string, at " + RESULTS + "/x-breakpoints"
                },
                new Object[] {
                    "x-illustrative-panel that is not text",
                    RESULTS + "/x-illustrative-panel",
                    "true",
                    "x-illustrative-panel must be a non-blank string, at " + RESULTS + "/x-illustrative-panel"
                },
                new Object[] {
                    "an object conditional without type (Ajv strictTypes)",
                    RESULTS_RULE + "/type",
                    "null",
                    "a conditional on an object field needs type \"object\", at " + RESULTS_RULE + "/type"
                },
                new Object[] {
                    "an object conditional allowing a property",
                    RESULTS_RULE + "/properties/A2",
                    "true",
                    "a conditional on an object field sets its properties to false only, at " + RESULTS_RULE
                            + "/properties/A2"
                },
                new Object[] {
                    "an object conditional narrowing a property's values",
                    RESULTS_RULE + "/properties/A2",
                    "{\"enum\": [\"S\"]}",
                    "a conditional on an object field sets its properties to false only, at " + RESULTS_RULE
                            + "/properties/A2"
                },
                new Object[] {
                    "an object conditional naming an undeclared property",
                    RESULTS_RULE + "/properties/A9",
                    "false",
                    "conditional property is not a declared field, at " + RESULTS_RULE + "/properties/A9"
                },
                new Object[] {
                    "an object conditional with another keyword",
                    RESULTS_RULE + "/required",
                    "[\"A1\"]",
                    "keyword not allowed here, at " + RESULTS_RULE + "/required"
                });
    }

    @Test
    void theRootMustBeAClosedObject() {
        assertThat(SchemaConventionChecker.violations(JSON.readTree("""
                        {"type": "object", "properties": {"value": {"type": "number"}}}
                        """)))
                .containsExactly("additionalProperties must be false, at /additionalProperties");
        assertThat(SchemaConventionChecker.violations(JSON.readTree("""
                        {"type": "array", "additionalProperties": false, "properties": {"value": {"type": "number"}}}
                        """)))
                .containsExactly("the root type must be \"object\", at /type");
    }

    static Stream<Object[]> ajvRejects() throws IOException {
        List<Object[]> cases = new ArrayList<>();
        JSON.readTree(Files.readString(CASES))
                .get("cases")
                .forEach(c -> cases.add(new Object[] {c.get("name").asString(), c.get("schema")}));
        assertThat(cases).hasSizeGreaterThanOrEqualTo(15);
        return cases.stream();
    }

    static Stream<Path> realForms() throws IOException {
        try (Stream<Path> walk = Files.walk(FORMS)) {
            return walk.filter(f -> f.toString().endsWith(".schema.json")).sorted().toList().stream();
        }
    }
}
