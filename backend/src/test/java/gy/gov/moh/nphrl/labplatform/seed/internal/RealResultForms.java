package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Vocabulary;
import gy.gov.moh.nphrl.labplatform.config.NumericRanges;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.config.internal.TestIsolateVocabularies;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The current result forms of the real configuration files ({@code src/main/resources/config}), as
 * {@code ResultForms.currentForm} returns them, for unit tests of the clinical generator without Spring. Test and form
 * schema ids are derived from the codes; {@code ClinicalSeedIT} proves that everything else equals the loaded
 * configuration.
 */
final class RealResultForms {

    private static final Path CONFIG = Path.of("src/main/resources/config");

    private static final Pattern VERSION = Pattern.compile("^forms/[a-z0-9-]+/([a-z0-9_]+)\\.v(\\d+)$");

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private RealResultForms() {}

    /** Key {@code <department code>/<test code>} → current form, as {@code ClinicalSeed.currentForms} builds it. */
    static Map<String, ResultForm> load() {
        Map<String, ResultForm> forms = new LinkedHashMap<>();
        forms.putAll(department(SeededDepartments.HAEM_CHEM_CODE));
        forms.putAll(department(SeededDepartments.SEROLOGY_CODE));
        return forms;
    }

    /** The Microbiology culture's current form (S3b.8), as {@code MicroSeed.cultureForm} returns it. */
    static ResultForm culture() {
        return department(SeededDepartments.MICRO_CODE).get(SeededDepartments.MICRO_CODE + "/culture");
    }

    /** The JSON Schema of the Microbiology culture's current form version (the file {@code micro.json} points at). */
    static JsonNode cultureSchema() {
        JsonNode file = read(CONFIG.resolve("departments/" + SeededDepartments.MICRO_CODE + ".json"));
        for (JsonNode test : file.path("tests")) {
            if (test.path("code").asString().equals("culture")) {
                return read(CONFIG.resolve(test.path("formSchema").asString() + ".schema.json"));
            }
        }
        throw new IllegalStateException("micro.json has no culture test");
    }

    /**
     * The isolate vocabulary of the culture's current form version (S3b.13 U4a: its antibiotic panels), parsed by the
     * config module's own parser, as {@code MicroSeed.cultureVocabulary} returns it from {@code IsolateVocabularies}.
     */
    static Vocabulary cultureVocabulary() {
        ResultForm culture = culture();
        return TestIsolateVocabularies.parse(
                culture.formSchemaId(), culture.version(), cultureSchema(), culture.isolatesField());
    }

    /**
     * The isolate vocabulary of the form file {@code formPath} (e.g. {@code forms/micro/culture.v2}) under
     * {@code form}'s id and version, for a test that runs the generator on an older version.
     */
    static Vocabulary vocabularyOf(ResultForm form, String formPath) {
        return TestIsolateVocabularies.parse(
                form.formSchemaId(),
                form.version(),
                read(CONFIG.resolve(formPath + ".schema.json")),
                form.isolatesField());
    }

    /** The {@code value} field's plausible range ({@code minimum}, {@code maximum}) of a numeric test's schema. */
    static BigDecimal[] plausibleRange(String departmentCode, String testCode) {
        JsonNode value = valueProperty(departmentCode, testCode);
        return new BigDecimal[] {
            value.path("minimum").decimalValue(), value.path("maximum").decimalValue()
        };
    }

    static UUID testId(String code) {
        return RealQcConfig.testId(code);
    }

    static UUID formId(String code, int version) {
        return UUID.nameUUIDFromBytes(("form:" + code + ":v" + version).getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, ResultForm> department(String code) {
        JsonNode file = read(CONFIG.resolve("departments/" + code + ".json"));
        Map<String, ResultForm> forms = new LinkedHashMap<>();
        for (JsonNode test : file.path("tests")) {
            String testCode = test.path("code").asString();
            String formPath = test.path("formSchema").asString();
            Matcher matcher = VERSION.matcher(formPath);
            if (!matcher.matches()) {
                throw new IllegalStateException("unexpected form path " + formPath);
            }
            int version = Integer.parseInt(matcher.group(2));
            boolean numeric = test.path("resultType").asString().equals("numeric");
            String valueField = test.path("valueField").isNull()
                    ? null
                    : test.path("valueField").asString();
            String interpretationField = test.path("interpretationField").isNull()
                    ? null
                    : test.path("interpretationField").asString();
            JsonNode schema = read(CONFIG.resolve(formPath + ".schema.json"));
            JsonNode value =
                    valueField == null ? null : schema.path("properties").path(valueField);
            forms.put(
                    code + "/" + testCode,
                    new ResultForm(
                            testId(testCode),
                            testCode,
                            test.path("name").asString(),
                            numeric,
                            numeric ? value.path("x-unit").asString() : null,
                            numeric ? value.path("x-decimals").intValue() : null,
                            formId(testCode, version),
                            version,
                            valueField,
                            interpretationField,
                            test.path("isolatesField").isString()
                                    ? test.path("isolatesField").asString()
                                    : null,
                            value == null ? NumericRanges.NONE : ranges(value),
                            value == null ? null : plausibleRange(value),
                            test.path("retired").asBoolean(false)));
        }
        return forms;
    }

    private static JsonNode valueProperty(String departmentCode, String testCode) {
        JsonNode file = read(CONFIG.resolve("departments/" + departmentCode + ".json"));
        for (JsonNode test : file.path("tests")) {
            if (test.path("code").asString().equals(testCode)) {
                return read(CONFIG.resolve(test.path("formSchema").asString() + ".schema.json"))
                        .path("properties")
                        .path(test.path("valueField").asString());
            }
        }
        throw new IllegalArgumentException("unknown test " + testCode);
    }

    /** Same reading of {@code x-reference-range} and {@code x-critical-range} as the config loader. */
    private static NumericRanges ranges(JsonNode value) {
        JsonNode reference = value.path("x-reference-range");
        NumericRanges.Range common = null;
        NumericRanges.Range female = null;
        NumericRanges.Range male = null;
        if (reference.has("bySex")) {
            female = range(reference.path("bySex").path("F"));
            male = range(reference.path("bySex").path("M"));
        } else if (!reference.isMissingNode()) {
            common = range(reference);
        }
        JsonNode critical = value.path("x-critical-range");
        return new NumericRanges(
                common,
                female,
                male,
                critical.has("low") ? critical.path("low").decimalValue() : null,
                critical.has("high") ? critical.path("high").decimalValue() : null);
    }

    /** Same reading of {@code minimum} and {@code maximum} as the config loader (S2.16): null unless both. */
    static NumericRanges.Range plausibleRange(JsonNode value) {
        return value.path("minimum").isNumber() && value.path("maximum").isNumber()
                ? new NumericRanges.Range(
                        value.path("minimum").decimalValue(),
                        value.path("maximum").decimalValue())
                : null;
    }

    private static NumericRanges.Range range(JsonNode node) {
        return new NumericRanges.Range(
                node.path("low").decimalValue(), node.path("high").decimalValue());
    }

    private static JsonNode read(Path path) {
        try {
            return JSON.readTree(Files.readString(path));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
