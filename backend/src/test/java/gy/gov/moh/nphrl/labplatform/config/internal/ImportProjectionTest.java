package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Schema;
import gy.gov.moh.nphrl.labplatform.config.ImportProjection;
import gy.gov.moh.nphrl.labplatform.config.ImportProjection.Field;
import gy.gov.moh.nphrl.labplatform.config.ImportProjection.Kind;
import gy.gov.moh.nphrl.labplatform.config.ImportProjection.NotImportable;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.DepartmentFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.TestFile;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The importable projection of a form (main-application plan 5c (b), S5.4), over the shipped forms and small fixtures,
 * without a database. The inventory below is written out from the plan's text ("the shipped inventory, named"), not
 * computed: ten importable projections, {@code comment} in none, {@code kit_lot} in every Serology one, the culture
 * form refused; eight tests offered (importable and not retired).
 */
class ImportProjectionTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Plan 5c (b): the ten importable projections of the shipped current forms, field by field, in the form's order. */
    private static final Map<String, List<String>> INVENTORY = inventory();

    private static Map<String, List<String>> inventory() {
        Map<String, List<String>> inventory = new LinkedHashMap<>();
        inventory.put("haem-chem/haemoglobin", List.of("value:NUMBER:required"));
        inventory.put("haem-chem/wbc", List.of("value:NUMBER:required"));
        inventory.put("haem-chem/glucose", List.of("value:NUMBER:required"));
        inventory.put("haem-chem/creatinine", List.of("value:NUMBER:required"));
        inventory.put(
                "serology/dengue_igm",
                List.of("result:ENUM:required", "od_value:NUMBER:required", "kit_lot:CODE:required"));
        inventory.put(
                "serology/hiv_elisa",
                List.of("result:ENUM:required", "od_value:NUMBER:required", "kit_lot:CODE:required"));
        inventory.put("serology/hiv_rapid", List.of("result:ENUM:required", "kit_lot:CODE:required"));
        inventory.put(
                "serology/syphilis_rpr",
                List.of("result:ENUM:required", "titre:ENUM:optional", "kit_lot:CODE:required"));
        inventory.put(
                "serology/dengue_ns1",
                List.of(
                        "result:ENUM:required",
                        "method:ENUM:required",
                        "index_value:NUMBER:optional",
                        "kit_lot:CODE:required",
                        "days_since_onset:INTEGER:optional"));
        inventory.put(
                "serology/hiv_screen",
                List.of("result:ENUM:required", "method:ENUM:required", "kit_lot:CODE:required"));
        return inventory;
    }

    private static final List<String> OFFERED = List.of(
            "haem-chem/haemoglobin",
            "haem-chem/wbc",
            "haem-chem/glucose",
            "haem-chem/creatinine",
            "serology/dengue_igm",
            "serology/hiv_elisa",
            "serology/hiv_rapid",
            "serology/syphilis_rpr");

    private final ConfigFiles config =
            new ConfigFileReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();

    @Test
    void theShippedFormsProjectExactlyThePlansInventory() {
        Map<String, List<String>> importable = new LinkedHashMap<>();
        for (DepartmentFile department : config.departments()) {
            for (TestFile test : department.tests()) {
                ImportProjection projection = projection(test);
                if (projection.importable()) {
                    importable.put(department.code() + "/" + test.code(), described(projection));
                }
            }
        }

        assertThat(importable).isEqualTo(INVENTORY);
    }

    @Test
    void theCultureFormIsNotImportableAndNoProjectionHoldsTheComment() {
        TestFile culture =
                config.department("micro").flatMap(file -> file.test("culture")).orElseThrow();

        assertThat(projection(culture).refusal()).contains(NotImportable.HAS_ISOLATES);
        for (DepartmentFile department : config.departments()) {
            for (TestFile test : department.tests()) {
                assertThat(projection(test).field("comment"))
                        .as("comment in %s", test.code())
                        .isEmpty();
                if (department.code().equals("serology")) {
                    assertThat(projection(test).field("kit_lot").map(Field::kind))
                            .contains(Kind.CODE);
                }
            }
        }
    }

    @Test
    void eightTestsAreOfferedImportableAndNotRetired() {
        List<String> offered = config.departments().stream()
                .flatMap(department -> department.tests().stream()
                        .filter(test -> !test.retired() && projection(test).importable())
                        .map(test -> department.code() + "/" + test.code()))
                .toList();

        assertThat(offered).containsExactlyInAnyOrderElementsOf(OFFERED);
    }

    /** An enum field keeps its codes, in the form's order and as text, and their configured labels. */
    @Test
    void anEnumFieldCarriesItsCodesAndLabels() {
        Field titre = projection("serology", "syphilis_rpr").field("titre").orElseThrow();
        Field result = projection("serology", "syphilis_rpr").field("result").orElseThrow();

        assertThat(titre.enumCodes()).containsExactly("1", "2", "4", "8", "16", "32", "64");
        assertThat(titre.enumLabels()).containsEntry("8", "1:8").containsEntry("64", "1:64");
        assertThat(result.enumLabels()).containsEntry("NON_REACTIVE", "Non-reactive");
        Field kitLot = projection("serology", "syphilis_rpr").field("kit_lot").orElseThrow();
        assertThat(kitLot.pattern()).isEqualTo("^[A-Z0-9-]{3,20}$");
    }

    /** Each row of plan 5c (b)'s table on a small form: what is in the projection and what is not. */
    @Test
    void eachKindOfPropertyIsProjectedOrNotAsThePlansTableSays() {
        JsonNode schema = json("""
                {"type": "object", "required": ["n"], "properties": {
                  "n": {"type": "number"},
                  "i": {"type": "integer"},
                  "e": {"type": "string", "enum": ["A", "B"], "x-enum-labels": {"A": "Ay", "B": "Bee"}},
                  "c": {"type": "string", "pattern": "^[A-Z0-9-]{3,20}$", "maxLength": 20},
                  "long_code": {"type": "string", "pattern": "^[A-Z0-9-]{3,20}$", "maxLength": 33},
                  "other_pattern": {"type": "string", "pattern": "^[a-z]+$", "maxLength": 10},
                  "d": {"type": "string", "format": "date"},
                  "t": {"type": "string", "format": "date-time"},
                  "b": {"type": "boolean"},
                  "free": {"type": "string", "maxLength": 500},
                  "list": {"type": "array", "maxItems": 2, "items": {"type": "string"}},
                  "group": {"type": "object", "properties": {}}
                }}""");

        ImportProjection projection = ImportProjections.of(schema, null);

        assertThat(described(projection))
                .containsExactly(
                        "n:NUMBER:required",
                        "i:INTEGER:optional",
                        "e:ENUM:optional",
                        "c:CODE:optional",
                        "d:DATE:optional",
                        "t:DATE_TIME:optional",
                        "b:BOOLEAN:optional");
        assertThat(projection.importable()).isTrue();
    }

    /** A required free-text field makes the form not importable (plan 5c (b)). */
    @Test
    void aFormWithARequiredFreeTextFieldIsNotImportable() {
        JsonNode schema = json("""
                {"type": "object", "required": ["value", "note"], "properties": {
                  "value": {"type": "number"},
                  "note": {"type": "string", "maxLength": 500}
                }}""");

        ImportProjection projection = ImportProjections.of(schema, null);

        assertThat(projection.refusal()).contains(NotImportable.REQUIRED_FIELD_NOT_IMPORTABLE);
        assertThat(described(projection)).containsExactly("value:NUMBER:required");
        assertThat(ImportProjections.of(schema, "isolates").refusal()).contains(NotImportable.HAS_ISOLATES);
    }

    /**
     * The projection limits what a row may carry; a row is still validated against the whole form (plan 5c (b)), so
     * the conditional rules apply: Dengue NS1 by ELISA needs its index value, a reactive RPR needs its titre, and a
     * non-reactive one may not have one.
     */
    @Test
    void theConditionalRulesOfTheWholeFormStillApply() {
        Schema ns1 = FormSchemaDialect.compile(form("serology", "dengue_ns1").schema());
        Schema rpr = FormSchemaDialect.compile(form("serology", "syphilis_rpr").schema());

        assertThat(ns1.validate(json("{\"result\": \"POS\", \"method\": \"ELISA\", \"kit_lot\": \"KL-1\"}")))
                .isNotEmpty();
        assertThat(ns1.validate(json(
                        "{\"result\": \"POS\", \"method\": \"ELISA\", \"index_value\": 3.4, \"kit_lot\": \"KL-1\"}")))
                .isEmpty();
        assertThat(rpr.validate(json("{\"result\": \"REACTIVE\", \"kit_lot\": \"KL-1\"}")))
                .isNotEmpty();
        assertThat(rpr.validate(json("{\"result\": \"NON_REACTIVE\", \"titre\": 8, \"kit_lot\": \"KL-1\"}")))
                .isNotEmpty();
        assertThat(rpr.validate(json("{\"result\": \"REACTIVE\", \"titre\": 8, \"kit_lot\": \"KL-1\"}")))
                .isEmpty();
    }

    private ImportProjection projection(TestFile test) {
        return ImportProjections.of(test.current().schema(), test.isolatesField());
    }

    private ImportProjection projection(String department, String test) {
        return projection(
                config.department(department).flatMap(file -> file.test(test)).orElseThrow());
    }

    private ConfigFiles.FormVersion form(String department, String test) {
        return config.department(department)
                .flatMap(file -> file.test(test))
                .orElseThrow()
                .current();
    }

    private static List<String> described(ImportProjection projection) {
        return projection.fields().stream()
                .map(field -> field.name() + ":" + field.kind() + ":" + (field.required() ? "required" : "optional"))
                .toList();
    }

    private static JsonNode json(String text) {
        return JSON.readTree(text);
    }
}
