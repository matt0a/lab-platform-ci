package gy.gov.moh.nphrl.labplatform.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.dialect.Dialect;
import com.networknt.schema.dialect.Dialects;
import com.networknt.schema.keyword.AnnotationKeyword;
import com.networknt.schema.keyword.DisallowUnknownKeywordFactory;
import com.networknt.schema.path.PathType;
import gy.gov.moh.nphrl.labplatform.config.internal.FormSchemaDialect;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Static checks of the department configuration content (plan S1.7, content half): the seven demo test forms in
 * {@code src/main/resources/config/} and the shared validation fixtures in
 * {@code src/test/resources/config-fixtures/}. No Spring context: the files are read from disk and validated with
 * {@code com.networknt:json-schema-validator} (draft 2020-12), as the startup loader will.
 *
 * <p>networknt accepts unknown keywords by default (it logs a warning and treats them as annotations), whereas the
 * frontend's Ajv 2020 in strict mode rejects them. {@link #strictRegistry()} therefore registers the agreed
 * {@code x-*} vocabulary as annotations and rejects every other unknown keyword, so both validators accept the same
 * schemas.
 */
class ConfigContentTest {

    private static final Path CONFIG = Path.of("src/main/resources/config");
    private static final Path FIXTURES = Path.of("src/test/resources/config-fixtures");

    private static final String DRAFT_2020_12 = "https://json-schema.org/draft/2020-12/schema";

    /**
     * The only {@code x-*} annotation keywords a form schema may use. Must equal the frontend Ajv
     * {@code addVocabulary} list (plan §2.7). This is the single definition: the strict networknt dialect and the
     * vocabulary check both use it.
     */
    public static final Set<String> X_VOCABULARY = Set.of(
            "x-unit",
            "x-decimals",
            "x-reference-range",
            "x-critical-range",
            "x-enum-labels",
            "x-illustrative",
            "x-item-label",
            "x-enum-groups",
            "x-eligible-groups",
            // S3b.13 U1b: the panel hints of a culture isolate's susceptibility results.
            "x-panels",
            "x-panel-exclusions",
            "x-urine-only",
            "x-breakpoints",
            "x-illustrative-panel");

    /**
     * Number fields that deliberately have no {@code x-reference-range}/{@code x-critical-range} (form file#field →
     * reason). Every other number field must declare both.
     */
    private static final Map<String, String> RANGE_EXEMPTIONS = Map.of(
            "dengue_ns1.v1.schema.json#index_value",
            "ELISA index ratio: interpreted against the kit cut-off through the result code, not flagged",
            "dengue_ns1.v2.schema.json#index_value",
            "ELISA index ratio: interpreted against the kit cut-off through the result code, not flagged",
            "dengue_igm.v1.schema.json#od_value",
            "ELISA optical density: interpreted against the kit cut-off through the result code, not flagged",
            // S3.13 U4a3 (D107): as dengue IgM's OD; the run's control limits live in the QC configuration.
            "hiv_elisa.v1.schema.json#od_value",
            "ELISA optical density: interpreted against the kit cut-off through the result code, not flagged");

    /**
     * Published form versions older than the current one, kept on disk for the results entered on them (D31), as
     * department/test → versions. Dengue NS1 v2 (S1.13b) forbids an index value for RDT; creatinine v2 (S3.13 U1)
     * reads mg/dL with the chemistry report's interval; culture v2 (S3.13 U2) words its categories as the Microbiology
     * bench worksheets do; culture v3 (S3b.13 U1c) adds the susceptibility results, so culture v2 joins v1 as an
     * older version. The older files stay unchanged.
     */
    private static final Map<String, Set<Integer>> OLDER_VERSIONS =
            Map.of("serology/dengue_ns1", Set.of(1), "haem-chem/creatinine", Set.of(1), "micro/culture", Set.of(1, 2));

    /** A schema pointer inside a conditional block ({@code if}, {@code then} or {@code else}). */
    private static final Pattern CONDITIONAL = Pattern.compile(".*/(if|then|else)(/.*)?");

    /** A fixture folder of a later form version: {@code <department>/<test>/v<N>} (README in config-fixtures). */
    private static final Pattern VERSION_FOLDER = Pattern.compile("^v([1-9][0-9]*)$");

    /**
     * Expected positivity configuration per qualitative test, written independently of the config files: test →
     * (positiveValues, excludeFromPositivityDenominator). Numeric tests have neither.
     */
    private static final Map<String, List<List<String>>> EXPECTED_POSITIVITY = Map.of(
            // S2.15 (D60, D61): positive or negative, no exclusions (an equivocal dengue IgM is repeated, never
            // reported).
            "serology/dengue_igm", List.of(List.of("POSITIVE"), List.of()),
            "serology/hiv_rapid", List.of(List.of("POSITIVE"), List.of()),
            // S3.13 U4a3 (D107): positive or negative; an equivocal OD/CO is repeated in duplicate, never reported.
            "serology/hiv_elisa", List.of(List.of("POSITIVE"), List.of()),
            // Retired (S2.15): one positivity rule per test for all its published versions, unchanged.
            "serology/dengue_ns1", List.of(List.of("POS"), List.of("EQV")),
            "serology/hiv_screen", List.of(List.of("REACTIVE"), List.of("INDETERMINATE")),
            "serology/syphilis_rpr", List.of(List.of("REACTIVE"), List.of()),
            // Stage 3b definitions: positivity = performed cultures with an organism isolated; REJECTED = not
            // performed.
            "micro/culture", List.of(List.of("ORGANISM_ISOLATED"), List.of("REJECTED")));

    /**
     * Named metrics of the analytics semantic layer (department-config skill, plan §2.8), written independently of
     * the production vocabulary. {@code qc.precision} replaced {@code qc.cv} in S2.5: a CV pooled across control
     * levels or lots is meaningless, so the only precision metric covers one lot (one level) at a time. The AMR metrics
     * of the plan's Stage 3b metric matrix joined in S3b.9a.
     */
    private static final Set<String> MVP_METRICS = Set.of(
            "results.volume",
            "results.positivity_rate",
            "results.tat_median",
            "results.tat_p90",
            "results.abnormal_rate",
            "qc.status",
            "qc.violations",
            "qc.precision",
            "amr.cultures",
            "amr.positivity",
            "amr.contamination",
            "amr.priority_resistance",
            "amr.top_organisms");

    /** Metric names that no configuration may use any more. */
    private static final Set<String> RETIRED_METRICS = Set.of("qc.cv");

    private static final Set<String> WESTGARD_RULES = Set.of("1-2s", "1-3s", "2-2s", "R-4s", "4-1s", "10x");
    private static final Set<String> WIDGETS = Set.of("number", "text", "textarea", "select", "radio", "date");
    private static final Set<String> CHART_TYPES = Set.of("line", "bar");

    /** V4 seeds exactly these departments (code → name). */
    private static final Map<String, String> SEEDED_DEPARTMENTS =
            Map.of("haem-chem", "Haematology/Chemistry", "serology", "Serology", "micro", "Microbiology");

    /**
     * The departments with tests, QC and a results and QC dashboard. Microbiology (S3b.2) has its culture test from
     * S3b.4 but no QC, and its AMR dashboard (KPIs only) from S3b.9a, checked on its own.
     */
    private static final Set<String> DASHBOARD_DEPARTMENTS = Set.of("haem-chem", "serology");

    /**
     * The seven MVP demo tests (plan §2.7, Serology's as aligned in S2.15), the HIV Ag/Ab ELISA (S3.13 U4a3, D107),
     * the two retired ones kept for their stored results (S2.15) and the Microbiology culture (S3b.4), as
     * department/test.
     */
    private static final Set<String> DEMO_TESTS = Set.of(
            "haem-chem/haemoglobin",
            "haem-chem/wbc",
            "haem-chem/glucose",
            "haem-chem/creatinine",
            "serology/dengue_igm",
            "serology/hiv_elisa",
            "serology/hiv_rapid",
            "serology/syphilis_rpr",
            "serology/dengue_ns1",
            "serology/hiv_screen",
            "micro/culture");

    /** S2.15 (D60, D61): the tests retired from the demo, kept for the results already entered on them. */
    private static final Set<String> RETIRED_TESTS = Set.of("serology/dengue_ns1", "serology/hiv_screen");

    /** S2.15 (D61): haematology runs three control levels, biochemistry two. */
    private static final Map<String, Integer> CONTROL_LEVELS =
            Map.of("haemoglobin", 3, "wbc", 3, "glucose", 2, "creatinine", 2);

    /**
     * The Stage 3b definitions (plan, Stage 3b), written independently of the form: the culture categories, and which
     * resistance phenotypes may be recorded on which organisms (ESBL and CRE on Enterobacterales; MBL on
     * Enterobacterales, Pseudomonas aeruginosa and Acinetobacter baumannii; MRSA and ICR on Staphylococcus aureus; VRE
     * on Enterococcus faecalis and faecium).
     */
    private static final List<String> CULTURE_CATEGORIES = List.of(
            "NO_GROWTH", "NO_SIGNIFICANT_GROWTH", "MIXED_GROWTH", "CONTAMINATED", "ORGANISM_ISOLATED", "REJECTED");

    private static final Set<String> ENTEROBACTERALES = Set.of(
            "ESCHERICHIA_COLI",
            "KLEBSIELLA_PNEUMONIAE",
            "KLEBSIELLA_OXYTOCA",
            "ENTEROBACTER_CLOACAE",
            "CITROBACTER_FREUNDII",
            "PROTEUS_MIRABILIS",
            "MORGANELLA_MORGANII",
            "SERRATIA_MARCESCENS",
            "SALMONELLA_SPP",
            "SHIGELLA_SPP");

    private static final Map<String, Set<String>> ELIGIBLE_ORGANISMS = Map.of(
            "ESBL", ENTEROBACTERALES,
            "CRE", ENTEROBACTERALES,
            "MBL",
                    Stream.concat(
                                    ENTEROBACTERALES.stream(),
                                    Stream.of("PSEUDOMONAS_AERUGINOSA", "ACINETOBACTER_BAUMANNII"))
                            .collect(Collectors.toSet()),
            "MRSA", Set.of("STAPHYLOCOCCUS_AUREUS"),
            "ICR", Set.of("STAPHYLOCOCCUS_AUREUS"),
            "VRE", Set.of("ENTEROCOCCUS_FAECALIS", "ENTEROCOCCUS_FAECIUM"));

    /** {@code department.code} / {@code test_definition.code} CHECK constraints (V2). */
    private static final Pattern CODE = Pattern.compile("^[a-z][a-z0-9]*([_-][a-z0-9]+)*$");

    /** {@code result.interpretation} / {@code qc_lot.expected_value} CHECK constraints (V5). */
    private static final Pattern ENUM_CODE = Pattern.compile("^[A-Z][A-Z0-9_]{0,31}$");

    private static final Pattern FORM_REF = Pattern.compile("^forms/([a-z0-9_-]+)/([a-z0-9_-]+)\\.v([1-9][0-9]*)$");
    private static final Pattern SCHEMA_FILE = Pattern.compile("^([a-z0-9_-]+)\\.v([1-9][0-9]*)\\.schema\\.json$");
    private static final Pattern SCHEMA_ID = Pattern.compile("^nphrl:([a-z0-9_-]+)/([a-z0-9_-]+)/v([1-9][0-9]*)$");

    /** {@code result.value_text} / free text bound (V5) and the skill's limit for optional free text. */
    private static final int MAX_FREE_TEXT = 500;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    // ---------------------------------------------------------------------------------------------------------
    // Departments and tests
    // ---------------------------------------------------------------------------------------------------------

    @Test
    void departmentFilesAreExactlyTheSeededDepartments() throws IOException {
        Map<String, JsonNode> departments = departments();

        assertThat(departments.keySet()).containsExactlyInAnyOrderElementsOf(SEEDED_DEPARTMENTS.keySet());
        departments.forEach((fileCode, department) -> {
            assertThat(department.path("code").asString())
                    .as("code of %s.json", fileCode)
                    .isEqualTo(fileCode);
            assertThat(fileCode).matches(CODE);
            assertThat(department.path("name").asString()).isEqualTo(SEEDED_DEPARTMENTS.get(fileCode));
            assertThat(department.path("sensitivity").asString()).isIn("standard", "sensitive");
            assertThat(department.path("tests").isArray()).isTrue();
        });
    }

    /**
     * S3b.2: Microbiology is restricted and requires a facility at registration (on the hub since S3b.10, with its AMR
     * panel); S3b.4 gave it exactly one test, the culture, with its isolates mapped, and still no QC; its dashboard
     * (S3b.9a) is checked below.
     */
    @Test
    void microbiologyIsARestrictedDepartmentWithTheCultureTestThatRequiresAFacility() throws IOException {
        JsonNode micro = departments().get("micro");

        assertThat(micro.path("restricted").booleanValue()).isTrue();
        assertThat(micro.path("restricted").isBoolean()).isTrue();
        assertThat(micro.path("hubPanel").isBoolean()).isTrue();
        assertThat(micro.path("hubPanel").booleanValue()).isTrue();
        assertThat(micro.path("facilityRequired").isBoolean()).isTrue();
        assertThat(micro.path("facilityRequired").booleanValue()).isTrue();
        assertThat(micro.path("tests")).hasSize(1);
        JsonNode culture = micro.path("tests").get(0);
        assertThat(culture.path("code").asString()).isEqualTo("culture");
        assertThat(culture.path("resultType").asString()).isEqualTo("qualitative");
        // S3b.13 U1c: the culture's current version is v3 (susceptibility results on the invented panel, D106); v1 and
        // v2 (S3.13 U2, the bench worksheets' wording) stay published (D31).
        assertThat(culture.path("formSchema").asString()).isEqualTo("forms/micro/culture.v3");
        assertThat(culture.path("interpretationField").asString()).isEqualTo("category");
        assertThat(culture.path("isolatesField").asString()).isEqualTo("isolates");
        assertThat(culture.path("valueField").isNull()).isTrue();
        assertThat(micro.has("qc")).isFalse();
        for (String code : DASHBOARD_DEPARTMENTS) {
            assertThat(departments().get(code).path("restricted").booleanValue())
                    .as(code)
                    .isFalse();
            assertThat(departments().get(code).has("facilityRequired")).as(code).isFalse();
        }
    }

    /**
     * S3b.9a: Microbiology's dashboard is the plan's KPI set (cultures, blood-culture positivity, contamination, the
     * priority-resistance shares with their not-screened counts), AMR metrics only, no test and no comparison; the
     * charts read the metric endpoints, so the file has none.
     */
    @Test
    void microbiologysDashboardIsThePlansAmrKpiSet() throws IOException {
        JsonNode dashboard = departments().get("micro").path("dashboard");

        assertThat(new HashSet<>(dashboard.propertyNames())).isEqualTo(Set.of("kpis", "charts"));
        assertThat(dashboard.path("charts").isArray()).isTrue();
        assertThat(dashboard.path("charts")).isEmpty();
        List<String> kpis = new ArrayList<>();
        for (JsonNode kpi : dashboard.path("kpis")) {
            String metric = kpi.path("metric").asString();
            assertThat(metric).startsWith("amr.").isIn(MVP_METRICS);
            assertThat(kpi.has("test")).as(metric).isFalse();
            assertThat(kpi.has("compare")).as(metric).isFalse();
            String label = kpi.path("label").asString();
            assertThat(label).as(metric).isNotBlank();
            assertThat(Character.isUpperCase(label.charAt(0)))
                    .as("sentence case: %s", label)
                    .isTrue();
            assertThat(label.substring(1))
                    .as("sentence case: %s", label)
                    .isEqualTo(label.substring(1).toLowerCase());
            kpis.add(metric + (kpi.has("specimen") ? "/" + kpi.path("specimen").asString() : ""));
        }
        assertThat(kpis)
                .containsExactly(
                        "amr.cultures",
                        "amr.positivity",
                        "amr.positivity/BLOOD",
                        "amr.contamination",
                        "amr.priority_resistance");
    }

    @Test
    void departmentsDeclareExactlyTheDemoTests() throws IOException {
        List<String> declared = new ArrayList<>();
        for (Map.Entry<String, JsonNode> department : departments().entrySet()) {
            for (JsonNode test : department.getValue().path("tests")) {
                declared.add(department.getKey() + "/" + test.path("code").asString());
            }
        }
        assertThat(declared).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(DEMO_TESTS);
    }

    /**
     * S2.15: exactly Dengue NS1 and HIV screen are retired (a JSON boolean {@code true}); every other test leaves the
     * flag out. No dashboard or QC entry names a retired test (the loader refuses one too).
     */
    @Test
    void exactlyTheRetiredTestsCarryTheRetiredFlagAndNothingCurrentNamesThem() throws IOException {
        Set<String> retired = new HashSet<>();
        for (Map.Entry<String, JsonNode> department : departments().entrySet()) {
            for (JsonNode test : department.getValue().path("tests")) {
                String key = department.getKey() + "/" + test.path("code").asString();
                if (test.has("retired")) {
                    assertThat(test.path("retired").isBoolean()).as(key).isTrue();
                    assertThat(test.path("retired").booleanValue()).as(key).isTrue();
                    retired.add(key);
                }
            }
            Set<String> named = new HashSet<>();
            JsonNode dashboard = department.getValue().path("dashboard");
            dashboard.path("kpis").forEach(entry -> named.add(entry.path("test").asString("")));
            dashboard
                    .path("charts")
                    .forEach(entry -> named.add(entry.path("test").asString("")));
            department
                    .getValue()
                    .path("qc")
                    .path("tests")
                    .forEach(entry -> named.add(entry.path("test").asString()));
            assertThat(named.stream().map(code -> department.getKey() + "/" + code))
                    .as("dashboard and QC entries of %s", department.getKey())
                    .doesNotContainAnyElementsOf(RETIRED_TESTS);
        }
        assertThat(retired).isEqualTo(RETIRED_TESTS);
    }

    /** S2.15 (D60): the Serology dashboard's dengue figures are dengue IgM, with the plan's labels. */
    @Test
    void theSerologyDashboardShowsDengueIgm() throws IOException {
        JsonNode dashboard = departments().get("serology").path("dashboard");
        List<String> labels = new ArrayList<>();
        dashboard.path("kpis").forEach(kpi -> {
            if (kpi.path("test").asString("").startsWith("dengue")) {
                assertThat(kpi.path("test").asString()).isEqualTo("dengue_igm");
                labels.add(kpi.path("label").asString());
            }
        });
        dashboard.path("charts").forEach(chart -> {
            if (chart.path("test").asString("").startsWith("dengue")) {
                assertThat(chart.path("test").asString()).isEqualTo("dengue_igm");
                labels.add(chart.path("title").asString());
            }
        });

        assertThat(labels)
                .containsExactly(
                        "Dengue IgM tests",
                        "Dengue IgM positivity",
                        "Dengue IgM positivity by week",
                        "Dengue IgM tests by region");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("testEntries")
    void testEntryPointsToExistingFormFiles(String key, String department, JsonNode test) {
        String code = test.path("code").asString();
        assertThat(code).matches(CODE);
        assertThat(test.path("name").asString()).isNotBlank();

        Matcher ref = FORM_REF.matcher(test.path("formSchema").asString());
        assertThat(ref.matches()).as("formSchema of %s", key).isTrue();
        assertThat(ref.group(1)).as("form folder is the department").isEqualTo(department);
        assertThat(ref.group(2)).as("form file is named after the test").isEqualTo(code);
        assertThat(CONFIG.resolve(ref.group(0) + ".schema.json")).isRegularFile();
        assertThat(CONFIG.resolve(ref.group(0) + ".ui.json")).isRegularFile();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("testEntries")
    void testEntryMapsOntoTheTypedResultColumns(String key, String department, JsonNode test) throws IOException {
        JsonNode properties = schemaFor(test).path("properties");
        String resultType = test.path("resultType").asString();
        JsonNode valueField = test.path("valueField");
        JsonNode interpretationField = test.path("interpretationField");
        List<String> positive = strings(test.path("positiveValues"));
        List<String> excluded = strings(test.path("excludeFromPositivityDenominator"));

        assertThat(resultType).isIn("numeric", "qualitative");
        assertThat(test.has("valueField") && test.has("interpretationField"))
                .as("%s declares both mappings (null when unused)", key)
                .isTrue();
        if (!valueField.isNull()) {
            JsonNode value = properties.path(valueField.asString());
            assertThat(value.isObject()).as("valueField %s exists", valueField).isTrue();
            assertThat(value.path("type").asString()).isIn("number", "integer");
        }

        if (resultType.equals("numeric")) {
            // test_definition_numeric_fields_check: NUMERIC needs display_decimals (taken from the value field).
            assertThat(valueField.isNull())
                    .as("numeric %s needs a valueField", key)
                    .isFalse();
            JsonNode value = properties.path(valueField.asString());
            assertThat(value.path("type").asString()).isEqualTo("number");
            assertThat(value.path("x-unit").asString()).isNotBlank();
            assertThat(value.path("x-decimals").isIntegralNumber()).isTrue();
            assertThat(interpretationField.isNull()).isTrue();
            assertThat(positive).isEmpty();
            assertThat(excluded).isEmpty();
        } else {
            assertThat(interpretationField.isNull())
                    .as("qualitative %s needs an interpretationField", key)
                    .isFalse();
            JsonNode interpretation = properties.path(interpretationField.asString());
            assertThat(interpretation.path("type").asString()).isEqualTo("string");
            List<String> codes = strings(interpretation.path("enum"));
            assertThat(codes).isNotEmpty();
            assertThat(positive).isNotEmpty().isSubsetOf(codes).doesNotHaveDuplicates();
            assertThat(excluded).isSubsetOf(codes).doesNotHaveDuplicates().doesNotContainAnyElementsOf(positive);
        }

        List<List<String>> expectedPositivity = EXPECTED_POSITIVITY.getOrDefault(key, List.of(List.of(), List.of()));
        assertThat(positive).as("%s positiveValues", key).isEqualTo(expectedPositivity.get(0));
        assertThat(excluded).as("%s excludeFromPositivityDenominator", key).isEqualTo(expectedPositivity.get(1));
    }

    // ---------------------------------------------------------------------------------------------------------
    // JSON Schemas
    // ---------------------------------------------------------------------------------------------------------

    @ParameterizedTest(name = "{0}")
    @MethodSource("schemaFiles")
    void schemaCompilesAsDraft202012WithOnlyTheAgreedVocabulary(Path file) throws IOException {
        JsonNode schema = read(file);

        assertThat(schema.path("$schema").asString()).isEqualTo(DRAFT_2020_12);
        Schema compiled = strictRegistry().getSchema(schema);
        compiled.initializeValidators();
        assertThat(compiled.validate(JSON.readTree("{}")))
                .as("an empty document is rejected")
                .isNotEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("schemaFiles")
    void schemaIdMatchesItsLocation(Path file) throws IOException {
        Matcher name = SCHEMA_FILE.matcher(file.getFileName().toString());
        assertThat(name.matches()).as("file name %s", file).isTrue();
        String department = file.getParent().getFileName().toString();

        Matcher id = SCHEMA_ID.matcher(read(file).path("$id").asString());
        assertThat(id.matches()).as("$id of %s", file).isTrue();
        assertThat(id.group(1)).isEqualTo(department);
        assertThat(id.group(2)).isEqualTo(name.group(1));
        assertThat(id.group(3)).isEqualTo(name.group(2));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("schemaFiles")
    void everyObjectSchemaForbidsAdditionalProperties(Path file) throws IOException {
        JsonNode schema = read(file);
        assertThat(schema.path("type").asString()).isEqualTo("object");

        walkSchema(schema, "", (pointer, node) -> {
            if (!node.path("type").asString("").equals("object")) {
                return;
            }
            if (CONDITIONAL.matcher(pointer).matches()) {
                // S3b.13: a conditional on the closed susceptibility object only narrows it, setting some of its
                // properties to false; the object it narrows is closed itself (checked where it is declared).
                assertThat(node.propertyNames())
                        .as("a conditional object schema holds only type and properties, at %s#%s", file, pointer)
                        .containsExactlyInAnyOrder("type", "properties");
                assertThat(node.path("properties").values())
                        .as("a conditional object schema only sets properties to false, at %s#%s", file, pointer)
                        .allMatch(value -> value.isBoolean() && !value.booleanValue());
                return;
            }
            assertThat(node.path("additionalProperties").isBoolean()
                            && !node.path("additionalProperties").booleanValue())
                    .as("additionalProperties: false at %s#%s", file, pointer)
                    .isTrue();
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("schemaFiles")
    void xKeywordsAreLimitedToTheAgreedVocabulary(Path file) throws IOException {
        Set<String> used = new TreeSet<>();
        walkSchema(
                read(file),
                "",
                (pointer, node) -> node.propertyNames().stream()
                        .filter(keyword -> keyword.startsWith("x-"))
                        .forEach(used::add));

        assertThat(used).isSubsetOf(X_VOCABULARY);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("schemaFiles")
    void enumCodesMatchTheDatabaseCodeFormat(Path file) throws IOException {
        walkSchema(read(file), "", (pointer, node) -> {
            JsonNode values = node.path("enum");
            for (JsonNode value : values) {
                if (value.isString()) {
                    assertThat(value.asString())
                            .as("enum code at %s#%s", file, pointer)
                            .matches(ENUM_CODE);
                } else {
                    assertThat(value.isIntegralNumber())
                            .as("non-string enums are integers")
                            .isTrue();
                }
            }
            if (node.has("x-enum-labels")) {
                Set<String> codes =
                        values.values().stream().map(JsonNode::asString).collect(Collectors.toSet());
                JsonNode labels = node.path("x-enum-labels");
                assertThat(new HashSet<>(labels.propertyNames()))
                        .as("x-enum-labels keys at %s#%s", file, pointer)
                        .isEqualTo(codes);
                labels.values().forEach(label -> assertThat(label.asString()).isNotBlank());
            }
            if (node.has("x-enum-groups")) {
                Set<String> codes =
                        values.values().stream().map(JsonNode::asString).collect(Collectors.toSet());
                JsonNode groups = node.path("x-enum-groups");
                assertThat(new HashSet<>(groups.propertyNames()))
                        .as("x-enum-groups keys at %s#%s", file, pointer)
                        .isEqualTo(codes);
                groups.values().forEach(group -> assertThat(group.asString()).matches(ENUM_CODE));
            }
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("schemaFiles")
    void fieldsHaveTitlesAndFreeTextIsBounded(Path file) throws IOException {
        read(file).path("properties").properties().forEach(entry -> {
            String field = entry.getKey();
            JsonNode property = entry.getValue();
            assertThat(field).as("field name in %s", file).matches(CODE);
            assertThat(property.path("title").asString())
                    .as("title of %s", field)
                    .isNotBlank();
            if (property.path("type").asString().equals("string") && !property.has("enum")) {
                assertThat(property.path("maxLength").isIntegralNumber())
                        .as("%s.%s has maxLength", file, field)
                        .isTrue();
                assertThat(property.path("maxLength").intValue()).isBetween(1, MAX_FREE_TEXT);
            }
            if (field.equals("comment")) {
                assertThat(property.path("description").asString())
                        .contains("Technical notes only")
                        .contains("patient names");
            }
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("schemaFiles")
    void numericFieldsHaveConsistentUnitsAndRanges(Path file) throws IOException {
        read(file).path("properties").properties().forEach(entry -> {
            String field = file.getFileName() + "#" + entry.getKey();
            JsonNode property = entry.getValue();
            if (!property.path("type").asString().equals("number")) {
                assertThat(property.has("x-reference-range") || property.has("x-critical-range"))
                        .as("%s: ranges only on number fields", field)
                        .isFalse();
                return;
            }
            assertThat(property.path("minimum").isNumber())
                    .as("%s minimum", field)
                    .isTrue();
            assertThat(property.path("maximum").isNumber())
                    .as("%s maximum", field)
                    .isTrue();
            double min = property.path("minimum").doubleValue();
            double max = property.path("maximum").doubleValue();
            assertThat(min).as("%s plausible range", field).isLessThan(max);

            String unit = property.path("x-unit").asString();
            assertThat(unit).as("%s x-unit", field).isNotBlank();
            assertThat(property.path("title").asString())
                    .as("%s title shows the unit", field)
                    .endsWith("(" + unit + ")");
            assertThat(property.path("x-decimals").isIntegralNumber())
                    .as("%s x-decimals", field)
                    .isTrue();
            assertThat(property.path("x-decimals").intValue()).isBetween(0, 6);

            boolean exempt = RANGE_EXEMPTIONS.containsKey(field);
            assertThat(property.has("x-reference-range") && property.has("x-critical-range"))
                    .as("%s: x-reference-range and x-critical-range %s", field, exempt ? "absent (exempt)" : "present")
                    .isEqualTo(!exempt);
            if (exempt) {
                assertThat(property.has("x-reference-range") || property.has("x-critical-range"))
                        .as("%s is exempt, so it has no ranges at all", field)
                        .isFalse();
            }

            List<double[]> referenceRanges = referenceRanges(field, property.path("x-reference-range"));
            for (double[] range : referenceRanges) {
                assertThat(range[0]).as("%s reference low < high", field).isLessThan(range[1]);
                assertThat(range[0]).isBetween(min, max);
                assertThat(range[1]).isBetween(min, max);
            }
            JsonNode critical = property.path("x-critical-range");
            if (!critical.isMissingNode()) {
                assertThat(new HashSet<>(critical.propertyNames()))
                        .as("%s x-critical-range has low and/or high", field)
                        .isNotEmpty()
                        .isSubsetOf("low", "high");
                assertThat(referenceRanges)
                        .as("%s critical limits need a reference range", field)
                        .isNotEmpty();
                if (critical.has("low")) {
                    double low = critical.path("low").doubleValue();
                    assertThat(low).isBetween(min, max);
                    referenceRanges.forEach(range -> assertThat(low)
                            .as("%s critical low below the reference range", field)
                            .isLessThan(range[0]));
                }
                if (critical.has("high")) {
                    double high = critical.path("high").doubleValue();
                    assertThat(high).isBetween(min, max);
                    referenceRanges.forEach(range -> assertThat(high)
                            .as("%s critical high above the reference range", field)
                            .isGreaterThan(range[1]));
                }
            }
        });
    }

    @Test
    void rangeExemptionsNameExistingNumberFields() throws IOException {
        Set<String> numberFields = new HashSet<>();
        for (Path file : schemaFiles().toList()) {
            read(file).path("properties").properties().stream()
                    .filter(entry -> entry.getValue().path("type").asString().equals("number"))
                    .forEach(entry -> numberFields.add(file.getFileName() + "#" + entry.getKey()));
        }
        assertThat(numberFields).containsAll(RANGE_EXEMPTIONS.keySet());
    }

    @Test
    void strictRegistryRejectsUnknownKeywordsLikeAjvStrictMode() throws IOException {
        JsonNode unknownExtension = JSON.readTree("""
                {"$schema": "%s", "type": "object", "properties": {"a": {"type": "number", "x-colour": "red"}}}
                """.formatted(DRAFT_2020_12));
        JsonNode misspelt = JSON.readTree("""
                {"$schema": "%s", "type": "object", "properties": {"a": {"type": "number", "maximun": 5}}}
                """.formatted(DRAFT_2020_12));
        JsonNode agreed = JSON.readTree("""
                {"$schema": "%s", "type": "object", "x-illustrative": "note",
                 "properties": {"a": {"type": "number", "x-unit": "g/dL", "x-decimals": 1}}}
                """.formatted(DRAFT_2020_12));

        assertThatThrownBy(() -> strictRegistry().getSchema(unknownExtension).initializeValidators())
                .hasMessageContaining("x-colour");
        assertThatThrownBy(() -> strictRegistry().getSchema(misspelt).initializeValidators())
                .hasMessageContaining("maximun");
        Schema compiled = strictRegistry().getSchema(agreed);
        compiled.initializeValidators();
        assertThat(compiled.validate(JSON.readTree("{\"a\": 1}"))).isEmpty();
    }

    /** The startup loader (S1.7) compiles every schema with the same strict dialect as this test. */
    @Test
    void theLoaderUsesTheSameStrictDialect() throws IOException {
        assertThat(FormSchemaDialect.X_VOCABULARY).isEqualTo(X_VOCABULARY);
        assertThat(FormSchemaDialect.DRAFT_2020_12).isEqualTo(DRAFT_2020_12);
        JsonNode unknownExtension = JSON.readTree("""
                {"$schema": "%s", "type": "object", "properties": {"a": {"type": "number", "x-colour": "red"}}}
                """.formatted(DRAFT_2020_12));
        assertThatThrownBy(() -> FormSchemaDialect.compile(unknownExtension)).hasMessageContaining("x-colour");
        JsonNode empty = JSON.readTree("{}");
        for (Path file : schemaFiles().toList()) {
            JsonNode schema = read(file);
            assertThat(FormSchemaDialect.compile(schema).validate(empty))
                    .as("%s: same errors in both registries", file)
                    .hasSameSizeAs(strictRegistry().getSchema(schema).validate(empty));
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // UI layouts
    // ---------------------------------------------------------------------------------------------------------

    @ParameterizedTest(name = "{0}")
    @MethodSource("schemaFiles")
    void uiLayoutListsEverySchemaFieldExactlyOnce(Path schemaFile) throws IOException {
        Matcher name = SCHEMA_FILE.matcher(schemaFile.getFileName().toString());
        assertThat(name.matches()).isTrue();
        Path uiFile = schemaFile.resolveSibling(name.group(1) + ".v" + name.group(2) + ".ui.json");
        assertThat(uiFile).isRegularFile();
        JsonNode ui = read(uiFile);
        Set<String> schemaFields =
                new HashSet<>(read(schemaFile).path("properties").propertyNames());

        assertThat(new HashSet<>(ui.propertyNames())).isSubsetOf("version", "layout", "widgets", "x-illustrative");
        assertThat(ui.path("version").intValue())
                .as("UI version = file version")
                .isEqualTo(Integer.parseInt(name.group(2)));

        List<String> laidOut = new ArrayList<>();
        assertThat(ui.path("layout").isArray() && !ui.path("layout").isEmpty()).isTrue();
        for (JsonNode section : ui.path("layout")) {
            assertThat(section.path("type").asString()).isEqualTo("section");
            assertThat(section.path("title").asString()).isNotBlank();
            assertThat(section.path("fields").isEmpty())
                    .as("empty section in %s", uiFile)
                    .isFalse();
            laidOut.addAll(strings(section.path("fields")));
        }
        assertThat(laidOut).as("fields in %s", uiFile).doesNotHaveDuplicates();
        assertThat(laidOut).containsExactlyInAnyOrderElementsOf(schemaFields);

        JsonNode widgets = ui.path("widgets");
        assertThat(new HashSet<>(widgets.propertyNames())).isSubsetOf(schemaFields);
        widgets.values().forEach(widget -> assertThat(widget.asString()).isIn(WIDGETS));
    }

    @Test
    void everyFormFileBelongsToATestOfItsDepartment() throws IOException {
        Set<String> referenced = new HashSet<>();
        for (Map.Entry<String, JsonNode> department : departments().entrySet()) {
            for (JsonNode test : department.getValue().path("tests")) {
                String ref = test.path("formSchema").asString();
                referenced.add(ref + ".schema.json");
                referenced.add(ref + ".ui.json");
                Matcher current = FORM_REF.matcher(ref);
                assertThat(current.matches()).isTrue();
                for (int older : OLDER_VERSIONS.getOrDefault(
                        department.getKey() + "/" + test.path("code").asString(), Set.of())) {
                    assertThat(older).as("older version of %s", ref).isLessThan(Integer.parseInt(current.group(3)));
                    String olderRef = "forms/" + current.group(1) + "/" + current.group(2) + ".v" + older;
                    referenced.add(olderRef + ".schema.json");
                    referenced.add(olderRef + ".ui.json");
                }
            }
        }
        Set<String> present;
        try (Stream<Path> files = Files.walk(CONFIG.resolve("forms"))) {
            present = files.filter(Files::isRegularFile)
                    .map(file -> CONFIG.relativize(file).toString().replace('\\', '/'))
                    .collect(Collectors.toSet());
        }
        // Every current version, plus the published older versions kept for the results entered on them (D31).
        assertThat(present).isEqualTo(referenced);
    }

    @Test
    void everyConfigFileCarriesTheIllustrativeNote() throws IOException {
        List<Path> files;
        try (Stream<Path> walk = Files.walk(CONFIG)) {
            files = walk.filter(file -> file.toString().endsWith(".json")).toList();
        }
        // 3 departments (Microbiology from S3b.2), the facility list (S3b.2), the antibiotic list (S3b.13 U1a), 11
        // current forms (the culture from S3b.4, dengue IgM and HIV rapid from S2.15, the HIV Ag/Ab ELISA from S3.13
        // U4a3, and the retired Dengue NS1 v2 and HIV screen v1) and 4 older published forms (Dengue NS1 v1; creatinine
        // v1, S3.13 U1; culture v1, S3.13 U2; culture v2, S3b.13 U1c), each a schema and a UI file; from stage 6,
        // M6.4, the organisms and markers releases (reference/organisms.json, reference/markers.json);
        // (main-application plan S5.4) the 8 import profiles of the offered tests; from M6.6 the expert vocabulary
        // (reference/expert-vocabulary.json); and from M6.8 the code maps (reference/code-maps.json, release 1 shipped
        // by decision D347). One named term per file, no total (Erratum 3 to 5e, E64): screening-tests.json does not
        // ship yet (open question M6-Q3) and adds + 1 when it does.
        assertThat(files).hasSize(3 + 1 + 1 + (11 + 4) * 2 + 2 + 8 + 1 + 1);
        for (Path file : files) {
            assertThat(read(file).path("x-illustrative").asString())
                    .as("x-illustrative in %s", file)
                    .contains("Decision D12");
        }
    }

    /**
     * S3.13 U1 (D106): creatinine v2 carries the unit and the reference interval printed on NPHRL's chemistry report
     * (0.70 to 1.50 mg/dL, one interval for every sex); the plausible range, decimals and critical limit stay
     * illustrative (D12, D61). The department file points at v2, and the frozen v1 still reads µmol/L (D31).
     */
    @Test
    void creatinineVersion2IsAsPrintedOnTheChemistryReport() throws IOException {
        JsonNode schema = read(CONFIG.resolve("forms/haem-chem/creatinine.v2.schema.json"));
        JsonNode value = schema.at("/properties/value");

        assertThat(schema.path("$id").asString()).isEqualTo("nphrl:haem-chem/creatinine/v2");
        assertThat(schema.path("x-illustrative").asString())
                .isEqualTo("Illustrative values (Decision D12): the plausible range, display decimals and the critical"
                        + " limit are placeholders. The unit and the reference interval (0.70 to 1.50 mg/dL) are as"
                        + " printed on NPHRL's chemistry report (Decision D106). Not NPHRL's SOP.");
        assertThat(strings(schema.path("required"))).containsExactly("value");
        assertThat(new HashSet<>(schema.path("properties").propertyNames())).isEqualTo(Set.of("value", "comment"));
        assertThat(value.path("type").asString()).isEqualTo("number");
        assertThat(value.path("title").asString()).isEqualTo("Creatinine (mg/dL)");
        assertThat(value.path("description").asString())
                .isEqualTo("Serum creatinine. Reference interval as printed on the NPHRL chemistry report.");
        assertThat(value.path("minimum").decimalValue()).isEqualByComparingTo("0.10");
        assertThat(value.path("maximum").decimalValue()).isEqualByComparingTo("35.00");
        assertThat(value.path("x-unit").asString()).isEqualTo("mg/dL");
        assertThat(value.path("x-decimals").intValue()).isEqualTo(2);
        assertThat(new HashSet<>(value.path("x-reference-range").propertyNames()))
                .as("one interval, not by sex")
                .isEqualTo(Set.of("low", "high"));
        assertThat(value.at("/x-reference-range/low").decimalValue()).isEqualByComparingTo("0.70");
        assertThat(value.at("/x-reference-range/high").decimalValue()).isEqualByComparingTo("1.50");
        assertThat(new HashSet<>(value.path("x-critical-range").propertyNames()))
                .isEqualTo(Set.of("high"));
        assertThat(value.at("/x-critical-range/high").decimalValue()).isEqualByComparingTo("5.66");
        // The comment field is v1's, unchanged.
        JsonNode v1 = read(CONFIG.resolve("forms/haem-chem/creatinine.v1.schema.json"));
        assertThat(schema.at("/properties/comment")).isEqualTo(v1.at("/properties/comment"));
        JsonNode ui = read(CONFIG.resolve("forms/haem-chem/creatinine.v2.ui.json"));
        JsonNode uiV1 = read(CONFIG.resolve("forms/haem-chem/creatinine.v1.ui.json"));
        assertThat(ui.path("version").intValue()).isEqualTo(2);
        assertThat(ui.path("layout")).isEqualTo(uiV1.path("layout"));
        assertThat(ui.path("widgets")).isEqualTo(uiV1.path("widgets"));

        assertThat(testsOf(departments().get("haem-chem"))
                        .get("creatinine")
                        .path("formSchema")
                        .asString())
                .isEqualTo("forms/haem-chem/creatinine.v2");
        assertThat(v1.at("/properties/value/x-unit").asString()).isEqualTo("µmol/L");
        assertThat(v1.at("/properties/value/title").asString()).isEqualTo("Creatinine (µmol/L)");
    }

    // ---------------------------------------------------------------------------------------------------------
    // Microbiology culture (S3b.4)
    // ---------------------------------------------------------------------------------------------------------

    /**
     * The categories of the Stage 3b definitions, with NPHRL's wording in the labels (questionnaire, section 3; since
     * S3.13 U2 the Microbiology bench worksheets' wording, D106). The frozen v1 keeps its own words (D31).
     */
    @Test
    void theCultureFormHasTheDefinitionsCategoriesAndSpecimens() throws IOException {
        JsonNode properties = cultureSchema().path("properties");

        assertThat(strings(properties.path("category").path("enum"))).isEqualTo(CULTURE_CATEGORIES);
        assertThat(properties.at("/category/x-enum-labels/NO_GROWTH").asString())
                .isEqualTo("No growth");
        assertThat(properties.at("/category/x-enum-labels/CONTAMINATED").asString())
                .isEqualTo("Possible contamination");
        assertThat(properties
                        .at("/category/x-enum-labels/NO_SIGNIFICANT_GROWTH")
                        .asString())
                .isEqualTo("No significant growth after 48 hrs");
        // S3b.13 U1c, carried in from S3.13 U2's browser review: no-break spaces in "5 days" and "48 hrs", every
        // option name quoted alike, and the full label "Rejected, not cultured". v2 keeps its published text (D31).
        assertThat(properties.at("/category/description").asString())
                .isEqualTo(
                        "“No growth”: for blood, the report reads “No growth after 5\u00a0days (Negative)”; for urine"
                                + " and other specimens, “No growth after 48\u00a0hrs”. “Possible contamination”: the report asks"
                                + " for the sample to be collected again. Record organisms only for “Organism isolated”."
                                + " “Rejected, not cultured” means no culture was performed.");
        assertThat(read(CONFIG.resolve("forms/micro/culture.v2.schema.json"))
                        .at("/properties/category/description")
                        .asString())
                .as("the published v2 is unchanged (D31)")
                .isEqualTo("No growth: for blood, “No growth after 5 days (Negative)”; for urine and other specimens,"
                        + " “No growth after 48 hrs”. Possible contamination: the report asks for the sample to be"
                        + " collected again. Record organisms only for Organism isolated; Rejected means no culture"
                        + " was performed.");
        JsonNode v1 = read(CONFIG.resolve("forms/micro/culture.v1.schema.json"));
        assertThat(v1.at("/properties/category/x-enum-labels/NO_SIGNIFICANT_GROWTH")
                        .asString())
                .as("the frozen v1 is unchanged (D31)")
                .isEqualTo("Insignificant growth");
        assertThat(v1.at("/properties/category/description").asString())
                .as("the frozen v1 is unchanged (D31)")
                .isEqualTo("No growth covers no growth at 48 hours and, for blood, no growth after 5 days. Record"
                        + " organisms only for Organism isolated; Rejected means no culture was performed.");
        assertThat(strings(properties.path("specimen").path("enum"))).containsExactly("BLOOD", "URINE", "OTHER");
        assertThat(strings(properties.path("specimen_other").path("enum")))
                .isNotEmpty()
                .allSatisfy(code -> assertThat(code).matches(ENUM_CODE));
        assertThat(properties.path("isolates").path("maxItems").intValue()).isEqualTo(3);
        assertThat(properties.path("isolates").path("minItems").intValue()).isEqualTo(1);
        // S3b.13 U1c: each isolate may carry its susceptibility results.
        assertThat(new HashSet<>(properties.at("/isolates/items/properties").propertyNames()))
                .isEqualTo(Set.of("organism", "screen_complete", "phenotypes", "susceptibility"));
        assertThat(strings(properties.at("/isolates/items/required"))).containsExactly("organism", "screen_complete");
    }

    /**
     * The organism list carries each organism's group, and the phenotype hints name exactly the organisms of the plan's
     * eligibility rule (written independently above), so the form renderer and the AMR metrics agree with the plan.
     */
    @Test
    void theOrganismGroupsAndPhenotypeHintsFollowTheDefinitions() throws IOException {
        JsonNode isolate = cultureSchema().at("/properties/isolates/items/properties");
        List<String> organisms = strings(isolate.path("organism").path("enum"));
        JsonNode groups = isolate.path("organism").path("x-enum-groups");
        JsonNode eligible = isolate.path("phenotypes").path("x-eligible-groups");

        assertThat(organisms).containsAll(ENTEROBACTERALES).contains("STAPHYLOCOCCUS_AUREUS", "OTHER_ORGANISM");
        assertThat(strings(isolate.path("phenotypes").path("items").path("enum")))
                .containsExactlyInAnyOrderElementsOf(ELIGIBLE_ORGANISMS.keySet());
        ELIGIBLE_ORGANISMS.forEach((phenotype, expected) -> {
            Set<String> eligibleGroups = new HashSet<>(strings(eligible.path(phenotype)));
            Set<String> byHint = organisms.stream()
                    .filter(organism ->
                            eligibleGroups.contains(groups.path(organism).asString()))
                    .collect(Collectors.toSet());
            assertThat(byHint).as("organisms eligible for %s", phenotype).isEqualTo(expected);
        });
    }

    /**
     * The form enforces the same rule (tests first for the definitions): for every organism and phenotype, an isolate
     * with a complete screen is accepted with the phenotype exactly when the plan says it applies; a phenotype is never
     * accepted without a complete screen.
     */
    @Test
    void theCultureFormAcceptsAPhenotypeExactlyOnTheEligibleOrganisms() throws IOException {
        JsonNode schema = cultureSchema();
        Schema compiled = strictRegistry().getSchema(schema);
        List<String> organisms = strings(schema.at("/properties/isolates/items/properties/organism/enum"));

        for (String organism : organisms) {
            for (Map.Entry<String, Set<String>> rule : ELIGIBLE_ORGANISMS.entrySet()) {
                JsonNode complete = culture(organism, true, rule.getKey());
                JsonNode partial = culture(organism, false, rule.getKey());
                assertThat(compiled.validate(complete).isEmpty())
                        .as("%s on %s with a complete screen", rule.getKey(), organism)
                        .isEqualTo(rule.getValue().contains(organism));
                assertThat(compiled.validate(partial).isEmpty())
                        .as("%s on %s without a complete screen", rule.getKey(), organism)
                        .isFalse();
            }
        }
    }

    /**
     * S3.13 U2 (D106): culture v2 changes wording only. With its {@code $id}, the "No significant growth" label and
     * the culture-result help text set back to v1's, v2 equals v1 exactly: the codes, enums, rules, organism and
     * phenotype lists, every other label and description, and the note. Its layout equals v1's too.
     */
    @Test
    void cultureVersion2ChangesOnlyTheWordingOfTheCultureResult() throws IOException {
        JsonNode v1 = read(CONFIG.resolve("forms/micro/culture.v1.schema.json"));
        JsonNode v2 = read(CONFIG.resolve("forms/micro/culture.v2.schema.json"));
        assertThat(v2.path("$id").asString()).isEqualTo("nphrl:micro/culture/v2");
        assertThat(v2).isNotEqualTo(v1);

        tools.jackson.databind.node.ObjectNode rewound = (tools.jackson.databind.node.ObjectNode) v2.deepCopy();
        rewound.put("$id", v1.path("$id").asString());
        tools.jackson.databind.node.ObjectNode category =
                (tools.jackson.databind.node.ObjectNode) rewound.at("/properties/category");
        category.put("description", v1.at("/properties/category/description").asString());
        ((tools.jackson.databind.node.ObjectNode) category.get("x-enum-labels"))
                .put(
                        "NO_SIGNIFICANT_GROWTH",
                        v1.at("/properties/category/x-enum-labels/NO_SIGNIFICANT_GROWTH")
                                .asString());
        assertThat(rewound).isEqualTo(v1);

        JsonNode ui = read(CONFIG.resolve("forms/micro/culture.v2.ui.json"));
        JsonNode uiV1 = read(CONFIG.resolve("forms/micro/culture.v1.ui.json"));
        assertThat(ui.path("version").intValue()).isEqualTo(2);
        assertThat(ui.path("layout")).isEqualTo(uiV1.path("layout"));
        assertThat(ui.path("widgets")).isEqualTo(uiV1.path("widgets"));
        assertThat(ui.path("x-illustrative")).isEqualTo(uiV1.path("x-illustrative"));
    }

    /**
     * S3b.13 U1c (acceptance row 5): culture v3 adds the susceptibility results and changes the culture-result help
     * text and the note, nothing else. With its {@code $id}, help text and note set back to v2's, and the isolate's
     * {@code susceptibility} field and its rules (appended after v2's rules) removed, v3 equals v2 exactly: every code,
     * label, enum and rule of the categories, specimens, organisms and phenotypes. Its layout equals v2's.
     */
    @Test
    void cultureVersion3AddsTheSusceptibilityResultsAndChangesNothingElse() throws IOException {
        JsonNode v2 = read(CONFIG.resolve("forms/micro/culture.v2.schema.json"));
        JsonNode v3 = cultureSchema();
        assertThat(v3.path("$id").asString()).isEqualTo("nphrl:micro/culture/v3");
        assertThat(v3.path("x-illustrative").asString())
                .isEqualTo(
                        v2.path("x-illustrative").asString() + " Version 3 adds per-antibiotic susceptibility results"
                                + " (S, I or R) on an invented antibiotic panel (D106), made up from the antibiotics NPHRL"
                                + " Microbiology was seen to test, until Microbiology supplies its panels.");

        tools.jackson.databind.node.ObjectNode rewound = (tools.jackson.databind.node.ObjectNode) v3.deepCopy();
        rewound.put("$id", v2.path("$id").asString());
        rewound.put("x-illustrative", v2.path("x-illustrative").asString());
        ((tools.jackson.databind.node.ObjectNode) rewound.at("/properties/category"))
                .put("description", v2.at("/properties/category/description").asString());
        tools.jackson.databind.node.ObjectNode item =
                (tools.jackson.databind.node.ObjectNode) rewound.at("/properties/isolates/items");
        ((tools.jackson.databind.node.ObjectNode) item.get("properties")).remove("susceptibility");
        tools.jackson.databind.node.ArrayNode rules = (tools.jackson.databind.node.ArrayNode) item.get("allOf");
        int v2Rules = v2.at("/properties/isolates/items/allOf").size();
        for (int i = rules.size() - 1; i >= v2Rules; i--) {
            assertThat(rules.get(i).at("/then/properties").propertyNames())
                    .as("an added rule is about the susceptibility results only")
                    .containsExactly("susceptibility");
            rules.remove(i);
        }
        assertThat(rewound).isEqualTo(v2);

        JsonNode ui = read(CONFIG.resolve("forms/micro/culture.v3.ui.json"));
        JsonNode uiV2 = read(CONFIG.resolve("forms/micro/culture.v2.ui.json"));
        assertThat(ui.path("version").intValue()).isEqualTo(3);
        assertThat(ui.path("layout")).isEqualTo(uiV2.path("layout"));
        assertThat(ui.path("widgets")).isEqualTo(uiV2.path("widgets"));
        assertThat(ui.path("x-illustrative")).isEqualTo(uiV2.path("x-illustrative"));
    }

    // ---- the antibiotic panel of culture v3 (S3b.13 U1c, acceptance row 4; written out independently here) ----

    /** The approved panel preview (Matthias, 25 Nov 2026): each organism group's antibiotics, in order. */
    private static final Map<String, List<String>> PANELS = orderedMap(
            "ENTEROBACTERALES", List.of("AMP", "CXM", "CAZ", "IPM", "GEN", "AMK", "CIP", "NOR", "SXT", "NIT", "FOS"),
            "P_AERUGINOSA", List.of("TZP", "CAZ", "IPM", "CIP"),
            "A_BAUMANNII", List.of("CAZ", "IPM", "GEN", "AMK", "CIP", "SXT"),
            "S_AUREUS", List.of("OXA", "CIP", "SXT", "ERY", "CLI", "VAN", "LNZ"),
            "E_FAECALIS_FAECIUM", List.of("AMP", "NIT", "VAN", "LNZ"));

    /** The antibiotics not reported for an organism of a group with a panel. */
    private static final Map<String, List<String>> EXCLUSIONS = orderedMap(
            "KLEBSIELLA_PNEUMONIAE", List.of("AMP", "FOS"),
            "KLEBSIELLA_OXYTOCA", List.of("AMP", "FOS"),
            "ENTEROBACTER_CLOACAE", List.of("AMP", "CXM", "FOS"),
            "CITROBACTER_FREUNDII", List.of("AMP", "CXM", "FOS"),
            "SERRATIA_MARCESCENS", List.of("AMP", "CXM", "NIT", "FOS"),
            "MORGANELLA_MORGANII", List.of("AMP", "CXM", "NIT", "FOS"),
            "PROTEUS_MIRABILIS", List.of("NIT", "FOS"),
            "SALMONELLA_SPP", List.of("CXM", "IPM", "GEN", "AMK", "NOR", "NIT", "FOS"),
            "SHIGELLA_SPP", List.of("CXM", "IPM", "GEN", "AMK", "NOR", "NIT", "FOS"));

    /** The reference list: code, name and WHO AWaRe group, in the fixed order by class. */
    private static final List<List<String>> ANTIBIOTICS = List.of(
            List.of("AMP", "Ampicillin", "ACCESS"),
            List.of("OXA", "Oxacillin", "ACCESS"),
            List.of("TZP", "Piperacillin-tazobactam", "WATCH"),
            List.of("CXM", "Cefuroxime", "WATCH"),
            List.of("CAZ", "Ceftazidime", "WATCH"),
            List.of("IPM", "Imipenem", "WATCH"),
            List.of("GEN", "Gentamicin", "ACCESS"),
            List.of("AMK", "Amikacin", "ACCESS"),
            List.of("CIP", "Ciprofloxacin", "WATCH"),
            List.of("NOR", "Norfloxacin", "WATCH"),
            List.of("SXT", "Trimethoprim-sulfamethoxazole", "ACCESS"),
            List.of("NIT", "Nitrofurantoin", "ACCESS"),
            List.of("FOS", "Fosfomycin (oral)", "WATCH"),
            List.of("ERY", "Erythromycin", "WATCH"),
            List.of("CLI", "Clindamycin", "ACCESS"),
            List.of("VAN", "Vancomycin", "WATCH"),
            List.of("LNZ", "Linezolid", "RESERVE"));

    @SuppressWarnings("unchecked")
    private static <V> Map<String, V> orderedMap(Object... keysAndValues) {
        Map<String, V> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], (V) keysAndValues[i + 1]);
        }
        return map;
    }

    /**
     * Row 4: the panel of culture v3 is the approved preview exactly: groups in order with their caption runs (italic
     * exactly where stated), each group's antibiotics in order, the exclusions, the urine-only list, the breakpoint
     * edition and the illustrative-panel line; one result per panel antibiotic, in the reference order, titled with its
     * reference name, S, I or R with fixed labels. The reference list's codes, names and AWaRe words and its edition are
     * pinned too.
     */
    @Test
    void cultureVersion3CarriesTheApprovedPanel() throws IOException {
        JsonNode file = read(CONFIG.resolve("antibiotics.json"));
        assertThat(file.path("aware").asString()).isEqualTo("WHO AWaRe classification, 2025");
        List<List<String>> listed = new ArrayList<>();
        file.path("antibiotics")
                .forEach(row -> listed.add(List.of(
                        row.path("code").asString(),
                        row.path("name").asString(),
                        row.path("aware").asString())));
        assertThat(listed).isEqualTo(ANTIBIOTICS);

        JsonNode susceptibility = cultureSchema().at("/properties/isolates/items/properties/susceptibility");
        assertThat(susceptibility.path("type").asString()).isEqualTo("object");
        assertThat(susceptibility.path("title").asString()).isEqualTo("Susceptibility results");
        assertThat(susceptibility.path("description").asString())
                .isEqualTo("Record S, I or R as reported (VITEK 2 or disk diffusion). Leave an antibiotic on Not tested"
                        + " if it was not tested or not reported.");
        assertThat(susceptibility.path("additionalProperties").isBoolean()).isTrue();
        assertThat(susceptibility.path("additionalProperties").booleanValue()).isFalse();
        assertThat(susceptibility.path("x-breakpoints").asString()).isEqualTo("CLSI M100, 36th edition");
        assertThat(susceptibility.path("x-illustrative-panel").asString())
                .isEqualTo("Illustrative antibiotic panel: made up from the antibiotics NPHRL Microbiology was seen to"
                        + " test, until Microbiology supplies its panels.");
        assertThat(strings(susceptibility.path("x-urine-only"))).containsExactly("NIT", "NOR", "FOS");

        Map<String, List<String>> panels = new LinkedHashMap<>();
        List<String> captions = new ArrayList<>();
        for (JsonNode panel : susceptibility.path("x-panels")) {
            panels.put(panel.path("group").asString(), strings(panel.path("antibiotics")));
            StringBuilder caption = new StringBuilder();
            panel.path("label")
                    .forEach(run -> caption.append(run.path("italic").booleanValue() ? "*" : "")
                            .append(run.path("text").asString())
                            .append(run.path("italic").booleanValue() ? "*" : ""));
            captions.add(caption.toString());
        }
        assertThat(panels).containsExactlyEntriesOf(PANELS);
        assertThat(captions)
                .as("caption runs, italic runs between asterisks")
                .containsExactly(
                        "Enterobacterales",
                        "*Pseudomonas aeruginosa*",
                        "*Acinetobacter baumannii* complex",
                        "*Staphylococcus aureus*",
                        "*Enterococcus faecalis* and *E. faecium*");
        Map<String, List<String>> exclusions = new LinkedHashMap<>();
        susceptibility
                .path("x-panel-exclusions")
                .properties()
                .forEach(entry -> exclusions.put(entry.getKey(), strings(entry.getValue())));
        assertThat(exclusions).containsExactlyEntriesOf(EXCLUSIONS);

        List<String> onAPanel = ANTIBIOTICS.stream()
                .map(row -> row.get(0))
                .filter(code -> PANELS.values().stream().anyMatch(panel -> panel.contains(code)))
                .toList();
        assertThat(susceptibility.path("properties").propertyNames()).containsExactlyElementsOf(onAPanel);
        for (List<String> row : ANTIBIOTICS) {
            JsonNode result = susceptibility.path("properties").path(row.get(0));
            assertThat(result.path("title").asString()).as(row.get(0)).isEqualTo(row.get(1));
            assertThat(result.path("type").asString()).as(row.get(0)).isEqualTo("string");
            assertThat(strings(result.path("enum"))).as(row.get(0)).containsExactly("S", "I", "R");
            assertThat(result.path("x-enum-labels").path("S").asString()).isEqualTo("Susceptible");
            assertThat(result.path("x-enum-labels").path("I").asString()).isEqualTo("Intermediate");
            assertThat(result.path("x-enum-labels").path("R").asString()).isEqualTo("Resistant");
        }
    }

    /**
     * Row 3 on the published form, against the panel written out above (tests first): for every organism and
     * antibiotic, a letter is accepted exactly when the antibiotic is on the organism group's panel and not excluded for
     * the organism; an organism without a panel refuses {@code susceptibility}, even empty; a letter other than S, I or
     * R is refused; NIT, NOR and FOS are not refused on a blood culture (no form rule for urine-only antibiotics).
     */
    @Test
    void cultureVersion3AcceptsALetterExactlyOnTheOrganismsPanel() throws IOException {
        JsonNode schema = cultureSchema();
        Schema compiled = strictRegistry().getSchema(schema);
        JsonNode groups = schema.at("/properties/isolates/items/properties/organism/x-enum-groups");

        for (String organism : strings(schema.at("/properties/isolates/items/properties/organism/enum"))) {
            List<String> panel = PANELS.get(groups.path(organism).asString());
            for (List<String> row : ANTIBIOTICS) {
                String code = row.get(0);
                boolean reported = panel != null
                        && panel.contains(code)
                        && !EXCLUSIONS.getOrDefault(organism, List.of()).contains(code);
                assertThat(compiled.validate(letters(organism, "{\"" + code + "\": \"I\"}"))
                                .isEmpty())
                        .as("%s on %s", code, organism)
                        .isEqualTo(reported);
            }
            assertThat(compiled.validate(letters(organism, "{}")).isEmpty())
                    .as("no results on %s", organism)
                    .isEqualTo(panel != null);
        }
        assertThat(compiled.validate(letters("ESCHERICHIA_COLI", "{\"CIP\": \"SDD\"}")))
                .isNotEmpty();
        assertThat(compiled.validate(letters("ESCHERICHIA_COLI", "{\"NIT\": \"S\", \"NOR\": \"R\", \"FOS\": \"S\"}")))
                .isEmpty();
    }

    /** A blood culture with one isolate, an incomplete screen and the given susceptibility results. */
    private static JsonNode letters(String organism, String susceptibility) {
        return JSON.readTree("""
                {"specimen": "BLOOD", "category": "ORGANISM_ISOLATED",
                 "isolates": [{"organism": "%s", "screen_complete": false, "susceptibility": %s}]}
                """.formatted(organism, susceptibility));
    }

    /** The culture's current form version (S3b.13 U1c: v3). */
    private static JsonNode cultureSchema() throws IOException {
        return read(CONFIG.resolve("forms/micro/culture.v3.schema.json"));
    }

    private static JsonNode culture(String organism, boolean screenComplete, String phenotype) {
        return JSON.readTree("""
                {"specimen": "BLOOD", "category": "ORGANISM_ISOLATED",
                 "isolates": [{"organism": "%s", "screen_complete": %s, "phenotypes": ["%s"]}]}
                """.formatted(organism, screenComplete, phenotype));
    }

    // ---------------------------------------------------------------------------------------------------------
    // Dashboard and QC configuration
    // ---------------------------------------------------------------------------------------------------------

    @ParameterizedTest(name = "{0}")
    @MethodSource("departmentCodes")
    void dashboardReferencesOnlyNamedMvpMetrics(String departmentCode) throws IOException {
        JsonNode department = departments().get(departmentCode);
        Set<String> tests = testsOf(department).keySet();
        JsonNode dashboard = department.path("dashboard");

        assertThat(new HashSet<>(dashboard.propertyNames())).isEqualTo(Set.of("kpis", "charts"));
        assertThat(dashboard.path("kpis").isEmpty()).isFalse();
        assertThat(dashboard.path("charts").isEmpty()).isFalse();
        for (JsonNode kpi : dashboard.path("kpis")) {
            assertThat(kpi.path("metric").asString()).isIn(MVP_METRICS);
            assertThat(kpi.path("label").asString()).isNotBlank();
            if (kpi.has("compare")) {
                assertThat(kpi.path("compare").asString()).isEqualTo("previous");
            }
            if (kpi.has("test")) {
                assertThat(kpi.path("test").asString()).isIn(tests);
            }
        }
        for (JsonNode chart : dashboard.path("charts")) {
            assertThat(chart.path("metric").asString()).isIn(MVP_METRICS);
            assertThat(chart.path("type").asString()).isIn(CHART_TYPES);
            assertThat(chart.path("title").asString()).isNotBlank();
            if (chart.has("test")) {
                assertThat(chart.path("test").asString()).isIn(tests);
            }
        }
    }

    /**
     * The startup reader accepts exactly this vocabulary (plan S2.5): {@code qc.precision} is in, the pooled
     * {@code qc.cv} is out.
     */
    @Test
    void theProductionMetricVocabularyIsTheMvpListWithoutQcCv() {
        assertThat(DepartmentDashboards.METRICS).isEqualTo(MVP_METRICS);
        assertThat(DepartmentDashboards.METRICS).doesNotContainAnyElementsOf(RETIRED_METRICS);
        assertThat(MVP_METRICS).doesNotContainAnyElementsOf(RETIRED_METRICS);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("departmentCodes")
    void noDashboardEntryUsesARetiredMetric(String departmentCode) throws IOException {
        JsonNode dashboard = departments().get(departmentCode).path("dashboard");
        List<JsonNode> entries = new ArrayList<>();
        dashboard.path("kpis").forEach(entries::add);
        dashboard.path("charts").forEach(entries::add);

        assertThat(entries)
                .isNotEmpty()
                .allSatisfy(entry -> assertThat(entry.path("metric").asString()).isNotIn(RETIRED_METRICS));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("departmentCodes")
    void qcConfigCoversEveryTestWithValidTargets(String departmentCode) throws IOException {
        JsonNode department = departments().get(departmentCode);
        Map<String, JsonNode> tests = testsOf(department);
        List<String> covered = new ArrayList<>();

        for (JsonNode qc : department.path("qc").path("tests")) {
            String code = qc.path("test").asString();
            assertThat(tests).as("QC entry for unknown test %s", code).containsKey(code);
            covered.add(code);
            JsonNode test = tests.get(code);
            JsonNode properties = schemaFor(test).path("properties");

            // One branch per entry shape, chosen by its key (S3.13 U4a3); any other shape fails the test.
            if (qc.has("levels")) {
                assertThat(test.path("resultType").asString())
                        .as("%s with control levels", code)
                        .isEqualTo("numeric");
                assertThat(qc.has("kitControls")).isFalse();
                String unit = properties
                        .path(test.path("valueField").asString())
                        .path("x-unit")
                        .asString();
                List<Integer> levels = new ArrayList<>();
                List<String> lots = new ArrayList<>();
                for (JsonNode level : qc.path("levels")) {
                    levels.add(level.path("level").intValue());
                    lots.add(level.path("lot").asString());
                    assertThat(level.path("level").intValue()).isBetween(1, 9); // qc_lot_level_check
                    assertThat(level.path("lot").asString()).isNotBlank();
                    assertThat(level.path("mean").isNumber()).isTrue();
                    assertThat(level.path("sd").isNumber()).isTrue();
                    assertThat(level.path("sd").doubleValue())
                            .as("target SD of %s level %s", code, level.path("level"))
                            .isGreaterThan(0.0); // qc_lot_target_sd_positive_check
                    assertThat(level.path("unit").asString()).isEqualTo(unit);
                }
                assertThat(levels)
                        .as("%s control levels", code)
                        .hasSize(CONTROL_LEVELS.get(code))
                        .doesNotHaveDuplicates();
                assertThat(lots).doesNotHaveDuplicates();
                assertThat(strings(qc.path("rules")))
                        .as("%s Westgard rules", code)
                        .doesNotHaveDuplicates()
                        .containsExactlyInAnyOrderElementsOf(WESTGARD_RULES);
                assertThat(qc.path("frequency").asString()).isEqualTo("daily");
            } else if (qc.has("kitControls")) {
                assertThat(test.path("resultType").asString())
                        .as("%s with kit controls", code)
                        .isEqualTo("qualitative");
                assertThat(qc.has("levels")).isFalse();
                List<String> codes = strings(properties
                        .path(test.path("interpretationField").asString())
                        .path("enum"));
                List<String> names = new ArrayList<>();
                List<String> expected = new ArrayList<>();
                for (JsonNode control : qc.path("kitControls")) {
                    names.add(control.path("name").asString());
                    expected.add(control.path("expected").asString());
                }
                assertThat(names)
                        .hasSize(2)
                        .doesNotHaveDuplicates()
                        .allSatisfy(n -> assertThat(n).isNotBlank());
                assertThat(expected)
                        .isSubsetOf(codes)
                        .allSatisfy(e -> assertThat(e).matches(ENUM_CODE));
                assertThat(expected)
                        .as("%s: a positive and a negative kit control", code)
                        .containsAnyElementsOf(strings(test.path("positiveValues")))
                        .doesNotHaveDuplicates();
            } else if (qc.has("limitControls")) {
                assertLimitControls(
                        code, test, qc, properties.path(test.path("valueField").asString()));
            } else {
                throw new AssertionError("QC entry of " + code + " has no levels, kitControls or limitControls");
            }
        }
        // Every test offered for new results has QC; a retired test has none (S2.15).
        assertThat(covered)
                .doesNotHaveDuplicates()
                .containsExactlyInAnyOrderElementsOf(tests.keySet().stream()
                        .filter(code -> !RETIRED_TESTS.contains(departmentCode + "/" + code))
                        .toList());
    }

    /**
     * The limit controls of a qualitative test (S3.13 U4a3, D107), written independently of the loader: the entry has
     * only {@code test} and {@code limitControls}; each control has a level from 1 to 9, a name and a lot, and exactly
     * one of {@code below} or {@code above} as a number strictly inside the value field's minimum and maximum with no
     * more decimals than its {@code x-decimals}; levels and names are unique. The HIV Ag/Ab ELISA has exactly the four
     * controls of its worksheet (D107).
     */
    private static void assertLimitControls(String code, JsonNode test, JsonNode qc, JsonNode value) {
        assertThat(test.path("resultType").asString())
                .as("%s with limit controls", code)
                .isEqualTo("qualitative");
        assertThat(qc.has("levels")).isFalse();
        assertThat(qc.has("kitControls")).isFalse();
        assertThat(qc.propertyNames()).containsExactlyInAnyOrder("test", "limitControls");
        assertThat(value.path("type").asString()).isEqualTo("number");
        BigDecimal minimum = value.path("minimum").decimalValue();
        BigDecimal maximum = value.path("maximum").decimalValue();
        int decimals = value.path("x-decimals").intValue();
        List<Integer> levels = new ArrayList<>();
        List<String> names = new ArrayList<>();
        List<String> configured = new ArrayList<>();
        for (JsonNode control : qc.path("limitControls")) {
            int level = control.path("level").intValue();
            assertThat(control.path("level").isIntegralNumber()).isTrue();
            assertThat(level).isBetween(1, 9); // qc_lot_level_check
            assertThat(control.path("name").asString()).isNotBlank();
            assertThat(control.path("lot").asString()).isNotBlank();
            assertThat(control.has("below") ^ control.has("above"))
                    .as("%s level %s: exactly one of below or above", code, level)
                    .isTrue();
            JsonNode limitNode = control.has("below") ? control.path("below") : control.path("above");
            assertThat(limitNode.isNumber()).isTrue();
            BigDecimal limit = limitNode.decimalValue();
            assertThat(limit)
                    .as("%s level %s limit", code, level)
                    .isGreaterThan(minimum)
                    .isLessThan(maximum);
            assertThat(limit.stripTrailingZeros().scale()).isLessThanOrEqualTo(decimals);
            levels.add(level);
            names.add(control.path("name").asString());
            configured.add(level + " " + control.path("name").asString() + " "
                    + (control.has("below") ? "below " : "above ") + limit.setScale(3, RoundingMode.UNNECESSARY));
        }
        assertThat(levels).doesNotHaveDuplicates();
        assertThat(names).doesNotHaveDuplicates();
        if (code.equals("hiv_elisa")) {
            assertThat(configured)
                    .containsExactly(
                            "1 Negative control mean below 0.150",
                            "2 Highest negative control below 0.170",
                            "3 Antibody positive control above 0.900",
                            "4 Antigen positive control above 0.900");
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Shared fixtures (backend and frontend validate the same files)
    // ---------------------------------------------------------------------------------------------------------

    @Test
    void everyDemoTestHasAFixtureFolder() throws IOException {
        Set<String> folders;
        try (Stream<Path> walk = Files.walk(FIXTURES, 2)) {
            folders = walk.filter(path -> FIXTURES.relativize(path).getNameCount() == 2)
                    .filter(Files::isDirectory)
                    .map(path -> FIXTURES.relativize(path).toString().replace('\\', '/'))
                    .collect(Collectors.toSet());
        }
        assertThat(folders).isEqualTo(DEMO_TESTS);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fixtureFolders")
    void fixtureManifestListsEveryFileAndCoversTheRequiredCases(String key) throws IOException {
        Path folder = FIXTURES.resolve(key);
        JsonNode manifest = read(folder.resolve("fixtures.json"));
        JsonNode test = testsOf(departments().get(manifest.path("department").asString()))
                .get(manifest.path("test").asString());
        String testKey = testKeyOf(key);

        assertThat(manifest.path("department").asString() + "/"
                        + manifest.path("test").asString())
                .isEqualTo(testKey);
        assertThat(test).as("manifest test exists in the department config").isNotNull();
        Matcher form = FORM_REF.matcher(manifest.path("formSchema").asString());
        assertThat(form.matches()).as("formSchema of %s", key).isTrue();
        assertThat("forms/" + form.group(1) + "/" + form.group(2))
                .as("the manifest's form is a version of its own test")
                .isEqualTo(FORM_REF.matcher(test.path("formSchema").asString()).replaceFirst("forms/$1/$2"));
        assertThat(CONFIG.resolve(manifest.path("formSchema").asString() + ".schema.json"))
                .isRegularFile();
        assertThat(Integer.parseInt(form.group(3)))
                .as("the folder names the manifest's version (the test folder itself holds version 1)")
                .isEqualTo(versionOfFolder(key));

        Set<String> listed = new HashSet<>();
        Set<String> invalidKeywords = new HashSet<>();
        boolean anyValid = false;
        for (JsonNode fixture : manifest.path("fixtures")) {
            assertThat(listed.add(fixture.path("file").asString()))
                    .as("listed once")
                    .isTrue();
            assertThat(fixture.path("description").asString()).isNotBlank();
            if (fixture.path("valid").booleanValue()) {
                anyValid = true;
                assertThat(fixture.has("errors")).isFalse();
            } else {
                assertThat(fixture.path("errors").isEmpty())
                        .as("%s lists its expected errors", fixture.path("file"))
                        .isFalse();
                fixture.path("errors")
                        .forEach(error ->
                                invalidKeywords.add(error.path("keyword").asString()));
            }
        }
        Set<String> present;
        try (Stream<Path> files = Files.list(folder)) {
            present = files.filter(Files::isRegularFile)
                    .map(file -> file.getFileName().toString())
                    .filter(file -> !file.equals("fixtures.json"))
                    .collect(Collectors.toSet());
        }
        assertThat(listed).isEqualTo(present);
        try (Stream<Path> files = Files.list(folder)) {
            assertThat(files.filter(Files::isDirectory)
                            .map(dir -> dir.getFileName().toString())
                            .toList())
                    .as("only form version folders (v2, v3, ...) inside a test folder")
                    .allMatch(name -> VERSION_FOLDER.matcher(name).matches() && !name.equals("v1"));
        }
        assertThat(anyValid).as("at least one valid fixture").isTrue();
        // Skill checklist: missing required, out of range, bad value and extra property (numeric forms have no
        // enum, so a wrong type stands in for the bad enum there).
        assertThat(invalidKeywords).contains("required", "additionalProperties");
        assertThat(invalidKeywords).containsAnyOf("enum", "type");
        assertThat(invalidKeywords).containsAnyOf("maximum", "minimum", "maxLength", "enum");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("fixtureCases")
    void fixtureValidatesExactlyAsItsManifestSays(String name, Schema schema, JsonNode document, JsonNode fixture) {
        List<Error> errors = schema.validate(document);

        if (fixture.path("valid").booleanValue()) {
            assertThat(errors).as("%s is valid", name).isEmpty();
        } else {
            Set<String> actual = errors.stream()
                    .map(error -> fieldPath(error) + " " + error.getKeyword())
                    .collect(Collectors.toCollection(TreeSet::new));
            Set<String> expected = new TreeSet<>();
            fixture.path("errors")
                    .forEach(error -> expected.add(error.path("path").asString() + " "
                            + error.path("keyword").asString()));
            assertThat(actual).as("%s field errors (%s)", name, errors).isEqualTo(expected);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Sources and helpers
    // ---------------------------------------------------------------------------------------------------------

    static Stream<String> departmentCodes() {
        return DASHBOARD_DEPARTMENTS.stream().sorted();
    }

    static Stream<Object[]> testEntries() throws IOException {
        List<Object[]> entries = new ArrayList<>();
        for (Map.Entry<String, JsonNode> department : departments().entrySet()) {
            for (JsonNode test : department.getValue().path("tests")) {
                entries.add(new Object[] {
                    department.getKey() + "/" + test.path("code").asString(), department.getKey(), test
                });
            }
        }
        return entries.stream();
    }

    static Stream<Path> schemaFiles() throws IOException {
        try (Stream<Path> walk = Files.walk(CONFIG.resolve("forms"))) {
            return walk.filter(file -> file.toString().endsWith(".schema.json")).sorted().toList().stream();
        }
    }

    /**
     * Every test's current form version has fixtures (the frontend validates the same files), and so does every
     * published older version that is still on disk.
     */
    @Test
    void everyFormVersionOnDiskHasItsOwnFixtureManifest() throws IOException {
        Set<String> withFixtures = new TreeSet<>();
        for (String key : fixtureFolders().toList()) {
            withFixtures.add(read(FIXTURES.resolve(key).resolve("fixtures.json"))
                    .path("formSchema")
                    .asString());
        }
        Set<String> onDisk;
        try (Stream<Path> files = Files.walk(CONFIG.resolve("forms"))) {
            onDisk = files.filter(file -> file.toString().endsWith(".schema.json"))
                    .map(file -> CONFIG.relativize(file).toString().replace('\\', '/'))
                    .map(file -> file.substring(0, file.length() - ".schema.json".length()))
                    .collect(Collectors.toCollection(TreeSet::new));
        }
        assertThat(withFixtures).isEqualTo(onDisk);
    }

    /** The test folders, plus a {@code v<N>} folder for each later form version (README in config-fixtures). */
    static Stream<String> fixtureFolders() throws IOException {
        List<String> folders = new ArrayList<>();
        for (String test : DEMO_TESTS.stream().sorted().toList()) {
            folders.add(test);
            try (Stream<Path> children = Files.list(FIXTURES.resolve(test))) {
                children.filter(Files::isDirectory)
                        .map(dir -> dir.getFileName().toString())
                        .filter(name -> VERSION_FOLDER.matcher(name).matches())
                        .sorted()
                        .forEach(name -> folders.add(test + "/" + name));
            }
        }
        return folders.stream();
    }

    /** {@code serology/dengue_ns1/v2} → {@code serology/dengue_ns1}. */
    private static String testKeyOf(String folderKey) {
        String[] parts = folderKey.split("/");
        return parts[0] + "/" + parts[1];
    }

    /** The form version whose fixtures a folder holds: 1 for the test folder, N for its {@code vN} folder. */
    private static int versionOfFolder(String folderKey) {
        String[] parts = folderKey.split("/");
        if (parts.length == 2) {
            return 1;
        }
        Matcher version = VERSION_FOLDER.matcher(parts[2]);
        assertThat(version.matches()).as("version folder %s", folderKey).isTrue();
        return Integer.parseInt(version.group(1));
    }

    static Stream<Object[]> fixtureCases() throws IOException {
        List<Object[]> cases = new ArrayList<>();
        for (String key : fixtureFolders().toList()) {
            Path folder = FIXTURES.resolve(key);
            JsonNode manifest = read(folder.resolve("fixtures.json"));
            Schema schema = strictRegistry()
                    .getSchema(read(CONFIG.resolve(manifest.path("formSchema").asString() + ".schema.json")));
            for (JsonNode fixture : manifest.path("fixtures")) {
                String file = fixture.path("file").asString();
                cases.add(new Object[] {key + "/" + file, schema, read(folder.resolve(file)), fixture});
            }
        }
        return cases.stream();
    }

    /**
     * Draft 2020-12 registry that accepts the agreed {@code x-*} annotation keywords and rejects any other unknown
     * keyword (networknt's default only logs a warning), matching Ajv 2020 in strict mode with
     * {@code addVocabulary}. Error locations are JSON Pointers.
     */
    static SchemaRegistry strictRegistry() {
        Dialect dialect = Dialect.builder(Dialects.getDraft202012())
                .keywords(X_VOCABULARY.stream().map(AnnotationKeyword::new).toList())
                .unknownKeywordFactory(DisallowUnknownKeywordFactory.getInstance())
                .build();
        return SchemaRegistry.withDialect(
                dialect,
                builder -> builder.schemaRegistryConfig(SchemaRegistryConfig.builder()
                        .pathType(PathType.JSON_POINTER)
                        .build()));
    }

    /**
     * The field an error belongs to, as a JSON Pointer: the instance location, plus the property name for
     * {@code required} (the missing field) and {@code additionalProperties} (the extra field). This is the mapping
     * the frontend resolver applies to Ajv errors ({@code instancePath} + {@code params.missingProperty}).
     */
    private static String fieldPath(Error error) {
        String location = error.getInstanceLocation().toString();
        boolean namesProperty =
                error.getKeyword().equals("required") || error.getKeyword().equals("additionalProperties");
        return namesProperty && error.getProperty() != null ? location + "/" + error.getProperty() : location;
    }

    /** Visits every subschema (object form) that validates the document, with its JSON Pointer in the schema. */
    private static void walkSchema(JsonNode schema, String pointer, BiConsumer<String, JsonNode> visitor) {
        if (!schema.isObject()) {
            return; // boolean schema
        }
        visitor.accept(pointer, schema);
        for (String keyword : List.of("properties", "$defs", "patternProperties", "dependentSchemas")) {
            schema.path(keyword)
                    .properties()
                    .forEach(entry ->
                            walkSchema(entry.getValue(), pointer + "/" + keyword + "/" + entry.getKey(), visitor));
        }
        for (String keyword :
                List.of("if", "then", "else", "not", "items", "contains", "additionalProperties", "propertyNames")) {
            if (schema.has(keyword)) {
                walkSchema(schema.path(keyword), pointer + "/" + keyword, visitor);
            }
        }
        for (String keyword : List.of("allOf", "anyOf", "oneOf", "prefixItems")) {
            int index = 0;
            for (JsonNode subschema : schema.path(keyword)) {
                walkSchema(subschema, pointer + "/" + keyword + "/" + index++, visitor);
            }
        }
    }

    /**
     * Reference ranges of a numeric field as [low, high] pairs. Shape: {@code {"low", "high"}} for everyone, or
     * {@code {"bySex": {"F": {...}, "M": {...}}}} when the range depends on the patient's sex.
     */
    private static List<double[]> referenceRanges(String field, JsonNode range) {
        if (range.isMissingNode()) {
            return List.of();
        }
        if (range.has("bySex")) {
            assertThat(new HashSet<>(range.propertyNames()))
                    .as("%s x-reference-range", field)
                    .isEqualTo(Set.of("bySex"));
            JsonNode bySex = range.path("bySex");
            assertThat(new HashSet<>(bySex.propertyNames()))
                    .as("%s bySex", field)
                    .isEqualTo(Set.of("F", "M"));
            return List.of(lowHigh(field, bySex.path("F")), lowHigh(field, bySex.path("M")));
        }
        return List.of(lowHigh(field, range));
    }

    private static double[] lowHigh(String field, JsonNode range) {
        assertThat(new HashSet<>(range.propertyNames()))
                .as("%s range keys", field)
                .isEqualTo(Set.of("low", "high"));
        assertThat(range.path("low").isNumber() && range.path("high").isNumber())
                .isTrue();
        return new double[] {range.path("low").doubleValue(), range.path("high").doubleValue()};
    }

    private static Map<String, JsonNode> departments() throws IOException {
        Map<String, JsonNode> departments = new LinkedHashMap<>();
        try (Stream<Path> files = Files.list(CONFIG.resolve("departments"))) {
            for (Path file : files.sorted().toList()) {
                String name = file.getFileName().toString();
                assertThat(name).endsWith(".json");
                departments.put(name.substring(0, name.length() - ".json".length()), read(file));
            }
        }
        return departments;
    }

    private static Map<String, JsonNode> testsOf(JsonNode department) {
        Map<String, JsonNode> tests = new LinkedHashMap<>();
        department.path("tests").forEach(test -> tests.put(test.path("code").asString(), test));
        return tests;
    }

    private static JsonNode schemaFor(JsonNode test) throws IOException {
        return read(CONFIG.resolve(test.path("formSchema").asString() + ".schema.json"));
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asString()));
        return values;
    }

    private static JsonNode read(Path file) throws IOException {
        return JSON.readTree(Files.readString(file));
    }
}
