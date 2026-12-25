package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Chart;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Dashboard;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Kpi;
import gy.gov.moh.nphrl.labplatform.config.NumericRanges;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.FormVersion;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.TestFile;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The startup loader's file half (plan S1.7), without a database: reads the real configuration from the classpath
 * exactly as the application does, and broken or versioned copies of it from a temporary folder.
 */
class ConfigFileReaderTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path FIXTURES = Path.of("src/test/resources/config-fixtures");

    @TempDir
    Path temp;

    private static ConfigFiles readClasspath() {
        return new ConfigFileReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();
    }

    private static ConfigFiles read(ConfigTree tree) {
        return new ConfigFileReader(new PathMatchingResourcePatternResolver(), tree.location()).read();
    }

    private static TestFile test(ConfigFiles files, String department, String test) {
        return files.department(department).orElseThrow().test(test).orElseThrow();
    }

    // ---- the real configuration ----

    @Test
    void readsTheThreeDepartmentsAndTheTenTests() {
        ConfigFiles files = readClasspath();

        assertThat(files.departments())
                .extracting(ConfigFiles.DepartmentFile::code)
                .containsExactly("haem-chem", "micro", "serology");
        assertThat(files.department("micro").orElseThrow().tests())
                .as("S3b.4: Microbiology has the culture")
                .extracting(TestFile::code, TestFile::interpretationField, TestFile::isolatesField)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("culture", "category", "isolates"));
        assertThat(files.department("haem-chem").orElseThrow().tests())
                .extracting(TestFile::code)
                .containsExactly("haemoglobin", "wbc", "glucose", "creatinine");
        // S2.15 (D60, D61): dengue IgM and HIV rapid added; Dengue NS1 and HIV screen retired, kept in the file.
        assertThat(files.department("serology").orElseThrow().tests())
                .extracting(TestFile::code, TestFile::retired)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("dengue_igm", false),
                        // S3.13 U4a3 (D107): the HIV Ag/Ab ELISA, after dengue IgM.
                        org.assertj.core.groups.Tuple.tuple("hiv_elisa", false),
                        org.assertj.core.groups.Tuple.tuple("hiv_rapid", false),
                        org.assertj.core.groups.Tuple.tuple("syphilis_rpr", false),
                        org.assertj.core.groups.Tuple.tuple("dengue_ns1", true),
                        org.assertj.core.groups.Tuple.tuple("hiv_screen", true));
        assertThat(files.department("haem-chem").orElseThrow().tests()).noneMatch(TestFile::retired);
        assertThat(files.department("haem-chem").orElseThrow().sensitivity()).isEqualTo(Sensitivity.STANDARD);
        // Four Haem/Chem, six Serology (the HIV Ag/Ab ELISA from S3.13 U4a3) and the Microbiology culture.
        assertThat(files.department("serology").orElseThrow().tests()).hasSize(6);
        assertThat(files.testCount()).isEqualTo(4 + 6 + 1);
        assertThat(files.department("serology").orElseThrow().tests())
                .as("only the culture maps isolates")
                .allSatisfy(test -> assertThat(test.isolatesField()).isNull());
    }

    @Test
    void numericTestsTakeUnitAndDecimalsFromTheValueField() {
        ConfigFiles files = readClasspath();

        TestFile glucose = test(files, "haem-chem", "glucose");
        assertThat(glucose.resultType()).isEqualTo(ResultType.NUMERIC);
        assertThat(glucose.currentVersion()).isEqualTo(1);
        assertThat(glucose.current().unit()).isEqualTo("mmol/L");
        assertThat(glucose.current().displayDecimals()).isEqualTo(1);
        assertThat(test(files, "haem-chem", "wbc").current().unit()).isEqualTo("×10⁹/L");
        // S3.13 U1 (D106): creatinine v2 in mg/dL, as printed on NPHRL's chemistry report, with two decimals.
        assertThat(test(files, "haem-chem", "creatinine").currentVersion()).isEqualTo(2);
        assertThat(test(files, "haem-chem", "creatinine").current().unit()).isEqualTo("mg/dL");
        assertThat(test(files, "haem-chem", "creatinine").current().displayDecimals())
                .isEqualTo(2);
    }

    /** Qualitative tests have no unit and no display precision, even when they map a numeric value field. */
    @Test
    void qualitativeTestsHaveNoUnit() {
        ConfigFiles files = readClasspath();

        // The HIV Ag/Ab ELISA's OD unit lives on its limit controls only (S3.13 U4a3).
        for (String code :
                List.of("dengue_igm", "hiv_elisa", "hiv_rapid", "syphilis_rpr", "dengue_ns1", "hiv_screen")) {
            TestFile test = test(files, "serology", code);
            assertThat(test.resultType()).as(code).isEqualTo(ResultType.QUALITATIVE);
            assertThat(test.current().unit()).as(code).isNull();
            assertThat(test.current().displayDecimals()).as(code).isNull();
        }
        TestFile dengue = test(files, "serology", "dengue_ns1");
        assertThat(dengue.valueField()).isEqualTo("index_value");
        assertThat(dengue.interpretationField()).isEqualTo("result");
        assertThat(dengue.positiveValues()).containsExactly("POS");
        assertThat(dengue.excludeFromPositivityDenominator()).containsExactly("EQV");
        assertThat(dengue.current().ranges()).as("the index value is exempt").isEqualTo(NumericRanges.NONE);
        assertThat(test(files, "serology", "hiv_screen").valueField()).isNull();
        // S2.15 (D60): dengue IgM records its OD as the typed value; positive or negative with no exclusions.
        TestFile igm = test(files, "serology", "dengue_igm");
        assertThat(igm.currentVersion()).isEqualTo(1);
        assertThat(igm.valueField()).isEqualTo("od_value");
        assertThat(igm.interpretationField()).isEqualTo("result");
        assertThat(igm.positiveValues()).containsExactly("POSITIVE");
        assertThat(igm.excludeFromPositivityDenominator()).isEmpty();
        assertThat(igm.current().ranges()).as("the OD is exempt").isEqualTo(NumericRanges.NONE);
        assertThat(igm.current().schema().at("/properties/result/enum").values().stream()
                        .map(JsonNode::asString)
                        .toList())
                .as("no equivocal code: an equivocal reading is repeated and never reported")
                .containsExactly("POSITIVE", "NEGATIVE");
        TestFile hiv = test(files, "serology", "hiv_rapid");
        assertThat(hiv.valueField()).isNull();
        assertThat(hiv.positiveValues()).containsExactly("POSITIVE");
        assertThat(hiv.excludeFromPositivityDenominator()).isEmpty();
    }

    // ---- retired tests (S2.15) ----

    @Test
    void aRetiredTestKeepsItsFormsAndPositivityRule() {
        TestFile dengue = test(readClasspath(), "serology", "dengue_ns1");

        assertThat(dengue.retired()).isTrue();
        assertThat(dengue.versions()).containsOnlyKeys(1, 2);
        assertThat(dengue.currentVersion()).isEqualTo(2);
        assertThat(dengue.positiveValues()).containsExactly("POS");
        assertThat(dengue.excludeFromPositivityDenominator()).containsExactly("EQV");
    }

    @Test
    void aTestWithoutTheFlagIsNotRetiredAndFalseIsAccepted() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/serology.json",
                        file -> serologyTest(file, "syphilis_rpr").put("retired", false));

        assertThat(test(read(tree), "serology", "syphilis_rpr").retired()).isFalse();
        assertThat(test(readClasspath(), "haem-chem", "glucose").retired()).isFalse();
    }

    /** The flag must be a JSON boolean when present, so a typo never leaves a test half retired. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("brokenRetiredFlags")
    void aNonBooleanRetiredFlagFails(String name, java.util.function.Consumer<ObjectNode> change) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("departments/serology.json", file -> change.accept(serologyTest(file, "dengue_ns1")));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("A test's \"retired\" must be true or false (a JSON boolean): department serology, test"
                        + " dengue_ns1.");
    }

    static Stream<Arguments> brokenRetiredFlags() {
        return Stream.of(
                Arguments.of("null", (java.util.function.Consumer<ObjectNode>) test -> test.putNull("retired")),
                Arguments.of("string", (java.util.function.Consumer<ObjectNode>) test -> test.put("retired", "true")),
                Arguments.of("number", (java.util.function.Consumer<ObjectNode>) test -> test.put("retired", 1)));
    }

    @Test
    void aDashboardKpiNamingARetiredTestFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/serology.json",
                        file -> kpi(dashboardOf(file), 2).put("test", "dengue_ns1"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ConfigFileReader.DASHBOARD_RETIRED_TEST + "departments/serology.json.");
    }

    @Test
    void aDashboardChartNamingARetiredTestFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/serology.json",
                        file -> chart(dashboardOf(file), 0).put("test", "hiv_screen"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ConfigFileReader.DASHBOARD_RETIRED_TEST + "departments/serology.json.");
    }

    @Test
    void aQcEntryNamingARetiredTestFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("departments/serology.json", file -> qcEntry(file, 0).put("test", "dengue_ns1"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ConfigFileReader.QC_RETIRED_TEST + "department serology, test dengue_ns1.");
    }

    /** Retiring a test the dashboard or QC still names fails the same way (the order of the edit does not matter). */
    @Test
    void retiringATestTheDashboardAndQcStillNameFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/serology.json",
                        file -> serologyTest(file, "dengue_igm").put("retired", true));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageStartingWith("A ")
                .hasMessageContaining("retired test");
    }

    @Test
    void aRetiredTestStillHasItsPublishedFormsChecked() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("forms/serology/hiv_screen.v1.schema.json", schema -> schema.put("$id", "nphrl:serology/x/v1"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("department serology, test hiv_screen, version 1");
    }

    private static ObjectNode serologyTest(ObjectNode file, String code) {
        for (JsonNode test : file.get("tests")) {
            if (test.path("code").asString().equals(code)) {
                return (ObjectNode) test;
            }
        }
        throw new IllegalArgumentException("no test " + code);
    }

    private static ObjectNode dashboardOf(ObjectNode file) {
        return (ObjectNode) file.get("dashboard");
    }

    @Test
    void sexSpecificReferenceRangesAreParsed() {
        NumericRanges haemoglobin =
                test(readClasspath(), "haem-chem", "haemoglobin").current().ranges();

        assertThat(haemoglobin.bySex()).isTrue();
        assertThat(haemoglobin.common()).isNull();
        assertThat(haemoglobin.female()).isEqualTo(range("12.0", "15.5"));
        assertThat(haemoglobin.male()).isEqualTo(range("13.5", "17.5"));
        assertThat(haemoglobin.referenceRangeFor("F")).contains(range("12.0", "15.5"));
        assertThat(haemoglobin.referenceRangeFor("M")).contains(range("13.5", "17.5"));
        assertThat(haemoglobin.referenceRangeFor("U"))
                .as("sex U: no LOW/HIGH flag when the range depends on sex")
                .isEmpty();
        assertThat(haemoglobin.criticalLow()).isEqualByComparingTo("7.0");
        assertThat(haemoglobin.criticalHigh()).isEqualByComparingTo("20.0");

        // S3.13 U1 (D106): one interval for every sex, as printed on NPHRL's chemistry report; critical limit stays
        // illustrative (the old 500 µmol/L at 88.4 µmol/L per mg/dL, D61).
        NumericRanges creatinine =
                test(readClasspath(), "haem-chem", "creatinine").current().ranges();
        assertThat(creatinine.bySex()).isFalse();
        assertThat(creatinine.common().low()).isEqualByComparingTo("0.70");
        assertThat(creatinine.common().high()).isEqualByComparingTo("1.50");
        assertThat(creatinine.female()).isNull();
        assertThat(creatinine.male()).isNull();
        assertThat(creatinine.criticalLow()).isNull();
        assertThat(creatinine.criticalHigh()).isEqualByComparingTo("5.66");
    }

    @Test
    void aCommonReferenceRangeAppliesToEverySex() {
        NumericRanges glucose =
                test(readClasspath(), "haem-chem", "glucose").current().ranges();

        assertThat(glucose.bySex()).isFalse();
        for (String sex : List.of("F", "M", "U")) {
            assertThat(glucose.referenceRangeFor(sex)).as(sex).contains(range("3.9", "6.1"));
        }
        assertThat(glucose.criticalLow()).isEqualByComparingTo("2.5");
        assertThat(glucose.criticalHigh()).isEqualByComparingTo("25.0");
    }

    @Test
    void checksumsAreLowercaseSha256AndDifferPerFile() {
        ConfigFiles files = readClasspath();
        Set<String> checksums = new TreeSet<>();
        files.departments()
                .forEach(department -> department.tests().forEach(test -> {
                    String checksum = test.current().checksum();
                    assertThat(checksum).matches("[0-9a-f]{64}");
                    checksums.add(checksum);
                }));
        // Eleven tests (S2.15: dengue IgM and HIV rapid next to the retired Dengue NS1 and HIV screen; S3.13 U4a3: the
        // HIV Ag/Ab ELISA), one checksum each.
        assertThat(checksums).hasSize(files.testCount()).hasSize(11);
    }

    // ---- shared fixtures through the loaded schemas ----

    /**
     * Every fixture in {@code config-fixtures} validates through the schema the loader read for its test and form
     * version exactly as its manifest says (normalised (path, keyword) errors, see the fixtures README). Each test's
     * current version has its fixtures; a published older version keeps its own (Dengue NS1 v1, S1.13b).
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("fixtures")
    void fixtureValidatesThroughTheLoadedSchemaAsItsManifestSays(
            String name, String department, String test, int formVersion, JsonNode document, JsonNode fixture) {
        FormVersion version = test(LOADED, department, test).versions().get(formVersion);
        assertThat(version).as("%s: version %s was loaded", name, formVersion).isNotNull();
        Schema schema = FormSchemaDialect.compile(version.schema());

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
            assertThat(actual).as("%s field errors", name).isEqualTo(expected);
        }
    }

    private static final ConfigFiles LOADED = readClasspath();

    static Stream<Object[]> fixtures() throws IOException {
        List<Object[]> cases = new ArrayList<>();
        List<Path> manifests;
        try (Stream<Path> walk = Files.walk(FIXTURES)) {
            manifests = walk.filter(p -> p.getFileName().toString().equals("fixtures.json"))
                    .sorted()
                    .toList();
        }
        // Eleven tests (the culture from S3b.4; dengue IgM and HIV rapid from S2.15, next to the retired Dengue NS1 and
        // HIV screen; the HIV Ag/Ab ELISA from S3.13 U4a3), plus Dengue NS1 v2 (S1.13b), creatinine v2 (S3.13 U1),
        // culture v2 (S3.13 U2) and culture v3 (S3b.13 U1c) next to their published older versions.
        assertThat(manifests).hasSize(11 + 4);
        assertThat(manifests)
                .as("the HIV Ag/Ab ELISA v1 (S3.13 U4a3) has its manifest")
                .anyMatch(manifest -> manifest.endsWith(Path.of("serology", "hiv_elisa", "fixtures.json")));
        assertThat(manifests)
                .as("culture v2 (S3.13 U2) has its own manifest next to v1's")
                .anyMatch(manifest -> manifest.endsWith(Path.of("micro", "culture", "v2", "fixtures.json")))
                .anyMatch(manifest -> manifest.endsWith(Path.of("micro", "culture", "fixtures.json")));
        assertThat(manifests)
                .as("culture v3 (S3b.13 U1c, the susceptibility results) has its own manifest")
                .anyMatch(manifest -> manifest.endsWith(Path.of("micro", "culture", "v3", "fixtures.json")));
        assertThat(test(LOADED, "micro", "culture").currentVersion()).isEqualTo(3);
        Set<String> currentWithFixtures = new TreeSet<>();
        for (Path manifestFile : manifests) {
            JsonNode manifest = JSON.readTree(Files.readString(manifestFile));
            String department = manifest.path("department").asString();
            String test = manifest.path("test").asString();
            String prefix = "forms/" + department + "/" + test + ".v";
            String formSchema = manifest.path("formSchema").asString();
            assertThat(formSchema)
                    .as("the fixtures are for a version of their test")
                    .startsWith(prefix);
            int formVersion = Integer.parseInt(formSchema.substring(prefix.length()));
            if (formVersion == test(LOADED, department, test).currentVersion()) {
                currentWithFixtures.add(department + "/" + test);
            }
            for (JsonNode fixture : manifest.path("fixtures")) {
                String file = fixture.path("file").asString();
                JsonNode document = JSON.readTree(Files.readString(manifestFile.resolveSibling(file)));
                cases.add(new Object[] {
                    department + "/" + test + "/v" + formVersion + "/" + file,
                    department,
                    test,
                    formVersion,
                    document,
                    fixture
                });
            }
        }
        // S3.13 U4a3: eleven tests with the HIV Ag/Ab ELISA, each current version with its fixtures.
        assertThat(currentWithFixtures)
                .as("every test's current version has fixtures")
                .hasSize(LOADED.testCount())
                .hasSize(11)
                .contains("serology/hiv_elisa");
        return cases.stream();
    }

    private static String fieldPath(Error error) {
        String location = error.getInstanceLocation().toString();
        boolean namesProperty =
                error.getKeyword().equals("required") || error.getKeyword().equals("additionalProperties");
        return namesProperty && error.getProperty() != null ? location + "/" + error.getProperty() : location;
    }

    // ---- versions ----

    @Test
    void aNewVersionReferencedByTheDepartmentFileBecomesCurrentAndTheOldOneIsKept() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addVersion(
                        "haem-chem",
                        "glucose",
                        2,
                        schema -> ConfigTree.valueField(schema).put("x-decimals", 2))
                .reference("haem-chem", "glucose", 2);

        TestFile glucose = test(read(tree), "haem-chem", "glucose");

        assertThat(glucose.currentVersion()).isEqualTo(2);
        assertThat(glucose.versions().keySet()).containsExactly(1, 2);
        assertThat(glucose.current().displayDecimals()).isEqualTo(2);
        assertThat(glucose.versions().get(1).displayDecimals()).isEqualTo(1);
        assertThat(glucose.versions().get(1).checksum())
                .isEqualTo(
                        test(readClasspath(), "haem-chem", "glucose").current().checksum());
        assertThat(glucose.current().checksum())
                .isNotEqualTo(glucose.versions().get(1).checksum());
    }

    @Test
    void aNewerVersionThatIsNotReferencedFailsClearly() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).addVersion("haem-chem", "glucose", 2, schema -> {});

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("The department file must reference the newest form schema version: department"
                        + " haem-chem, test glucose references version 1 but version 2 exists.");
    }

    @Test
    void aReferencedVersionWithoutFilesFailsClearly() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).reference("serology", "hiv_screen", 3);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("department serology, test hiv_screen, version 3");
    }

    // ---- formatting does not matter, content does ----

    @Test
    void reformattingAPublishedFileKeepsItsChecksum() throws IOException {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        String file = "forms/haem-chem/glucose.v1.schema.json";
        // Reverse member order at every nesting level, compact formatting.
        Files.writeString(tree.path(file), JSON.writeValueAsString(reversed(tree.read(file))));
        assertThat(JSON.writeValueAsString(reversed(tree.read(file))))
                .as("precondition: nested order really changed")
                .isNotEqualTo(JSON.writeValueAsString(tree.read(file)));

        assertThat(checksum(tree, "haem-chem", "glucose")).isEqualTo(publishedChecksum("haem-chem", "glucose"));
    }

    /** {@code 25}, {@code 25.0}, {@code 2.5e1} and {@code 25.000} are the same number in JSON Schema. */
    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"25", "25.000", "2.5e1", "2.50E+1"})
    void equalNumbersInAnotherSpellingKeepTheChecksum(String spelling) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .replaceText(
                        "forms/haem-chem/glucose.v1.schema.json", "\"high\": 25.0 }", "\"high\": " + spelling + " }");

        assertThat(checksum(tree, "haem-chem", "glucose")).isEqualTo(publishedChecksum("haem-chem", "glucose"));
    }

    /** Parsed exactly: a difference beyond double precision is still a different published file. */
    @Test
    void distinctDecimalsChangeTheChecksumEvenBeyondDoublePrecision() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .replaceText(
                        "forms/haem-chem/glucose.v1.schema.json",
                        "\"high\": 25.0 }",
                        "\"high\": 25.0000000000000001 }");

        assertThat(checksum(tree, "haem-chem", "glucose")).isNotEqualTo(publishedChecksum("haem-chem", "glucose"));
    }

    /** An integer beyond 2^53 and the same value written with a fraction are equal (no double rounding). */
    @Test
    void largeIntegersAndTheirDecimalSpellingAreEqual() {
        ConfigTree integer = ConfigTree.copyOfRealConfig(temp.resolve("a"))
                .replaceText(
                        "forms/haem-chem/glucose.v1.schema.json", "\"maximum\": 60.0", "\"maximum\": 9007199254740993");
        ConfigTree decimal = ConfigTree.copyOfRealConfig(temp.resolve("b"))
                .replaceText(
                        "forms/haem-chem/glucose.v1.schema.json",
                        "\"maximum\": 60.0",
                        "\"maximum\": 9007199254740993.0");
        ConfigTree neighbour = ConfigTree.copyOfRealConfig(temp.resolve("c"))
                .replaceText(
                        "forms/haem-chem/glucose.v1.schema.json",
                        "\"maximum\": 60.0",
                        "\"maximum\": 9007199254740992.0");

        assertThat(checksum(integer, "haem-chem", "glucose")).isEqualTo(checksum(decimal, "haem-chem", "glucose"));
        assertThat(checksum(decimal, "haem-chem", "glucose")).isNotEqualTo(checksum(neighbour, "haem-chem", "glucose"));
    }

    @Test
    void unicodeEscapesAndLiteralCharactersAreEqual() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .replaceText(
                        "forms/haem-chem/creatinine.v1.schema.json",
                        "\"x-unit\": \"µmol/L\"",
                        "\"x-unit\": \"\\u00b5mol\\/L\"");

        // S3.13 U1: creatinine's current version is v2 (mg/dL), so the frozen v1 is compared explicitly. Its
        // checksum is the one PublishedChecksumsTest pins.
        TestFile copy = test(read(tree), "haem-chem", "creatinine");
        FormVersion copyV1 = copy.versions().get(1);
        assertThat(copyV1.checksum())
                .isEqualTo(test(LOADED, "haem-chem", "creatinine")
                        .versions()
                        .get(1)
                        .checksum())
                .isEqualTo("b5fc543c17cb957fce150b19a67623bb951e1231d4b98a4109efac1f4d5b63c6");
        assertThat(copyV1.unit()).isEqualTo("µmol/L");
        assertThat(copyV1.displayDecimals()).isZero();
        assertThat(copy.currentVersion()).isEqualTo(2);
        assertThat(copy.current().unit()).isEqualTo("mg/dL");
        assertThat(copy.current().displayDecimals()).isEqualTo(2);
    }

    /** The stored schema keeps the file's numbers exactly (no rounding to double). */
    @Test
    void numbersAreReadExactly() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .replaceText(
                        "forms/haem-chem/glucose.v1.schema.json",
                        "\"high\": 25.0 }",
                        "\"high\": 25.0000000000000001 }");

        FormVersion glucose = test(read(tree), "haem-chem", "glucose").current();

        assertThat(glucose.ranges().criticalHigh()).isEqualTo(new BigDecimal("25.0000000000000001"));
        assertThat(ConfigTree.valueField((ObjectNode) glucose.schema())
                        .get("x-critical-range")
                        .get("high")
                        .decimalValue())
                .isEqualTo(new BigDecimal("25.0000000000000001"));
    }

    @Test
    void changingAValueOrTheUiLayoutChangesTheChecksum() {
        String published =
                test(readClasspath(), "haem-chem", "glucose").current().checksum();

        ConfigTree schemaChanged = ConfigTree.copyOfRealConfig(temp.resolve("a"))
                .edit(
                        "forms/haem-chem/glucose.v1.schema.json",
                        schema ->
                                ((ObjectNode) ConfigTree.valueField(schema).get("x-reference-range")).put("high", 6.0));
        ConfigTree uiChanged = ConfigTree.copyOfRealConfig(temp.resolve("b"))
                .edit(
                        "forms/haem-chem/glucose.v1.ui.json",
                        ui -> ((ObjectNode) ui.get("widgets")).put("comment", "text"));

        assertThat(test(read(schemaChanged), "haem-chem", "glucose").current().checksum())
                .isNotEqualTo(published);
        assertThat(test(read(uiChanged), "haem-chem", "glucose").current().checksum())
                .isNotEqualTo(published);
    }

    // ---- broken files fail with a clear, fixed message ----

    @Test
    void theStrictDialectRejectsAnUnknownXKeyword() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "forms/haem-chem/glucose.v1.schema.json",
                        schema -> ConfigTree.valueField(schema).put("x-colour", "red"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Form schema is not valid in the strict draft 2020-12 dialect (unknown keyword or"
                        + " invalid schema): department haem-chem, test glucose, version 1.")
                .cause()
                .hasMessageContaining("x-colour");
    }

    @Test
    void theStrictDialectRejectsAMisspeltKeyword() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("forms/serology/hiv_screen.v1.schema.json", schema -> schema.put("maxProperites", 3));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("department serology, test hiv_screen, version 1");
    }

    @Test
    void aUiLayoutMissingAFieldFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("forms/haem-chem/wbc.v1.ui.json", ui -> ((ObjectNode) ui).remove("widgets"))
                .edit(
                        "forms/haem-chem/wbc.v1.ui.json",
                        ui -> ui.putArray("layout")
                                .addObject()
                                .put("type", "section")
                                .put("title", "Result")
                                .putArray("fields")
                                .add("value"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("UI layout must list every schema field exactly once: department haem-chem, test wbc,"
                        + " version 1.");
    }

    @Test
    void aNumericValueFieldWithoutUnitFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "forms/haem-chem/glucose.v1.schema.json",
                        schema -> ConfigTree.valueField(schema).remove("x-unit"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("The value field of a numeric test needs x-unit: department haem-chem, test glucose,"
                        + " version 1.");
    }

    @Test
    void aMalformedSexSpecificRangeFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "forms/haem-chem/haemoglobin.v1.schema.json",
                        schema -> ((ObjectNode) ConfigTree.valueField(schema)
                                        .get("x-reference-range")
                                        .get("bySex"))
                                .remove("M"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("x-reference-range or x-critical-range of the value field is malformed: department"
                        + " haem-chem, test haemoglobin, version 1.");
    }

    @Test
    void anUnknownResultTypeFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/serology.json",
                        file -> ((ObjectNode) file.get("tests").get(0)).put("resultType", "Qualitative"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("resultType must be \"numeric\" or \"qualitative\": department serology, test dengue_igm.");
    }

    @Test
    void aPositiveValueOutsideTheInterpretationCodesFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/serology.json",
                        file -> serologyTest(file, "hiv_rapid")
                                .putArray("positiveValues")
                                .add("REACTIVE"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("department serology, test hiv_rapid, version 1");
    }

    // ---- the isolates mapping (S3b.4) ----

    /** The culture's current form version (S3b.13 U1c: v3, the susceptibility results; v1 and v2 are frozen, D31). */
    private static final String CULTURE = "forms/micro/culture.v3.schema.json";

    private static final String CULTURE_WHERE = "department micro, test culture, version 3.";

    private static ObjectNode isolate(ObjectNode schema) {
        return (ObjectNode) schema.get("properties").get("isolates").get("items");
    }

    @Test
    void anIsolatesFieldOnANumericTestFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/haem-chem.json",
                        file -> ((ObjectNode) file.get("tests").get(2)).put("isolatesField", "value"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Only a qualitative test may map an isolatesField: department haem-chem, test glucose,"
                        + " version 1.");
    }

    @Test
    void anIsolatesFieldThatIsNotAGroupFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/serology.json",
                        file -> serologyTest(file, "hiv_rapid").put("isolatesField", "result"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("isolatesField must name a repeatable group of 1 to 3 isolates: department serology,"
                        + " test hiv_rapid, version 1.");
    }

    @Test
    void moreThanThreeIsolatesFail() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(CULTURE, schema -> ((ObjectNode) schema.get("properties").get("isolates")).put("maxItems", 4));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("isolatesField must name a repeatable group of 1 to 3 isolates: " + CULTURE_WHERE);
    }

    static Stream<Arguments> misshapenIsolates() {
        return Stream.of(
                Arguments.of("an extra isolate field", (java.util.function.Consumer<ObjectNode>)
                        schema -> ((ObjectNode) isolate(schema).get("properties"))
                                .putObject("mic")
                                .put("type", "number")
                                .put("title", "MIC")),
                Arguments.of("screen not required", (java.util.function.Consumer<ObjectNode>)
                        schema -> isolate(schema).putArray("required").add("organism")),
                // S3b.13: susceptibility is the one optional field, and it is an object.
                Arguments.of("susceptibility that is not an object", (java.util.function.Consumer<ObjectNode>)
                        schema -> {
                            ((ObjectNode) isolate(schema).get("properties"))
                                    .putObject("susceptibility")
                                    .put("type", "string")
                                    .put("title", "Susceptibility results");
                            // Since U1c the current version's rules narrow the object; without them only the shape is
                            // wrong.
                            tools.jackson.databind.node.ArrayNode rules = (tools.jackson.databind.node.ArrayNode)
                                    isolate(schema).get("allOf");
                            for (int i = rules.size() - 1; i >= 0; i--) {
                                if (rules.get(i).at("/then/properties").has("susceptibility")) {
                                    rules.remove(i);
                                }
                            }
                        }),
                Arguments.of("a phenotype outside the database vocabulary", (java.util.function.Consumer<ObjectNode>)
                        schema -> {
                            ObjectNode phenotypes = (ObjectNode)
                                    isolate(schema).get("properties").get("phenotypes");
                            ((tools.jackson.databind.node.ArrayNode)
                                            phenotypes.get("items").get("enum"))
                                    .add("KPC");
                            ((ObjectNode) phenotypes.get("items").get("x-enum-labels")).put("KPC", "KPC");
                            ((ObjectNode) phenotypes.get("x-eligible-groups"))
                                    .putArray("KPC")
                                    .add("ENTEROBACTERALES");
                        }));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("misshapenIsolates")
    void aMisshapenIsolateFails(String name, java.util.function.Consumer<ObjectNode> change) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit(CULTURE, change);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                // S3b.13 U1b (loader check 1): the message also names the optional susceptibility object.
                .hasMessage("An isolate must have exactly organism (coded, with x-enum-groups), screen_complete and"
                        + " phenotypes (out of CRE, ESBL, ICR, MBL, MRSA, VRE, with x-eligible-groups), and optionally"
                        + " susceptibility (an object); organism and screen_complete required: " + CULTURE_WHERE);
    }

    /** The form's rules and the hints the form renderer uses must agree for every organism and phenotype. */
    @Test
    void aHintThatWidensEligibilityBeyondTheRulesFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        CULTURE,
                        schema -> ((ObjectNode) isolate(schema)
                                        .get("properties")
                                        .get("phenotypes")
                                        .get("x-eligible-groups"))
                                .putArray("VRE")
                                .add("E_FAECALIS_FAECIUM")
                                .add("S_AUREUS"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("The form's isolate rules disagree with its x-enum-groups and x-eligible-groups hints"
                        + " (organism STAPHYLOCOCCUS_AUREUS, VRE): " + CULTURE_WHERE);
    }

    @Test
    void aRegroupedOrganismWhoseRuleWasNotChangedFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        CULTURE,
                        schema -> ((ObjectNode) isolate(schema)
                                        .get("properties")
                                        .get("organism")
                                        .get("x-enum-groups"))
                                .put("KLEBSIELLA_OXYTOCA", "S_AUREUS"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("The form's isolate rules disagree with its x-enum-groups and x-eligible-groups hints"
                        + " (organism KLEBSIELLA_OXYTOCA, ESBL): " + CULTURE_WHERE);
    }

    @Test
    void aRuleAllowingPhenotypesWithoutACompleteScreenFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        CULTURE,
                        schema -> ((tools.jackson.databind.node.ArrayNode)
                                        isolate(schema).get("allOf"))
                                .remove(1));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("The form's isolate rules disagree with its x-enum-groups and x-eligible-groups hints"
                        + " (organism ESCHERICHIA_COLI, ESBL): " + CULTURE_WHERE);
    }

    @Test
    void aDepartmentFileWhoseCodeDiffersFromItsNameFails() {
        ConfigTree tree =
                ConfigTree.copyOfRealConfig(temp).edit("departments/serology.json", file -> file.put("code", "sero"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Department code does not match its file name: departments/serology.json.");
    }

    // ---- the antibiotic reference list (S3b.13 U1a) ----

    /**
     * The invented panel's seventeen antibiotics (D106), in the fixed order by class: WHONET codes, reference names and
     * WHO AWaRe groups as plain reference data; FOS is oral fosfomycin, so Watch, named "Fosfomycin (oral)".
     */
    @Test
    void readsTheAntibioticListInItsFixedOrder() {
        ConfigFiles.AntibioticListFile list = readClasspath().antibiotics();

        assertThat(list.awareEdition()).isEqualTo("WHO AWaRe classification, 2025");
        assertThat(list.antibiotics())
                .extracting(
                        ConfigFiles.AntibioticFile::code,
                        ConfigFiles.AntibioticFile::name,
                        ConfigFiles.AntibioticFile::awareGroup)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("AMP", "Ampicillin", "ACCESS"),
                        org.assertj.core.groups.Tuple.tuple("OXA", "Oxacillin", "ACCESS"),
                        org.assertj.core.groups.Tuple.tuple("TZP", "Piperacillin-tazobactam", "WATCH"),
                        org.assertj.core.groups.Tuple.tuple("CXM", "Cefuroxime", "WATCH"),
                        org.assertj.core.groups.Tuple.tuple("CAZ", "Ceftazidime", "WATCH"),
                        org.assertj.core.groups.Tuple.tuple("IPM", "Imipenem", "WATCH"),
                        org.assertj.core.groups.Tuple.tuple("GEN", "Gentamicin", "ACCESS"),
                        org.assertj.core.groups.Tuple.tuple("AMK", "Amikacin", "ACCESS"),
                        org.assertj.core.groups.Tuple.tuple("CIP", "Ciprofloxacin", "WATCH"),
                        org.assertj.core.groups.Tuple.tuple("NOR", "Norfloxacin", "WATCH"),
                        org.assertj.core.groups.Tuple.tuple("SXT", "Trimethoprim-sulfamethoxazole", "ACCESS"),
                        org.assertj.core.groups.Tuple.tuple("NIT", "Nitrofurantoin", "ACCESS"),
                        org.assertj.core.groups.Tuple.tuple("FOS", "Fosfomycin (oral)", "WATCH"),
                        org.assertj.core.groups.Tuple.tuple("ERY", "Erythromycin", "WATCH"),
                        org.assertj.core.groups.Tuple.tuple("CLI", "Clindamycin", "ACCESS"),
                        org.assertj.core.groups.Tuple.tuple("VAN", "Vancomycin", "WATCH"),
                        org.assertj.core.groups.Tuple.tuple("LNZ", "Linezolid", "RESERVE"));
        assertThat(list.antibiotics()).allMatch(ConfigFiles.AntibioticFile::active);
        assertThat(list.find("FOS"))
                .contains(new ConfigFiles.AntibioticFile("FOS", "Fosfomycin (oral)", "WATCH", true));
        assertThat(list.find("XYZ")).isEmpty();
    }

    @Test
    void theAntibioticListIsMarkedIllustrative() throws IOException {
        JsonNode file = JSON.readTree(Files.readString(ConfigTree.SOURCE.resolve(ConfigFileReader.ANTIBIOTICS_FILE)));

        assertThat(file.path("x-illustrative").asString())
                .contains("Decision D12")
                .contains("D106");
    }

    /**
     * {@code "active": false} keeps the antibiotic in the list, with its flag. Since U1c every listed antibiotic is on
     * the current culture version's panel (which may use active rows only), so a test-only row is made inactive.
     */
    @Test
    void anInactiveAntibioticIsReadWithItsFlag() {
        ConfigTree tree = editAntibiotics(list -> list.addObject()
                .put("code", "TST")
                .put("name", "Test antibiotic (illustrative)")
                .put("aware", "RESERVE")
                .put("active", false));

        assertThat(read(tree).antibiotics().antibiotics().get(17))
                .isEqualTo(new ConfigFiles.AntibioticFile("TST", "Test antibiotic (illustrative)", "RESERVE", false));
    }

    @Test
    void aMissingAntibioticListFails() throws IOException {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        Files.delete(tree.path(ConfigFileReader.ANTIBIOTICS_FILE));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("The antibiotic list is missing (antibiotics.json).");
    }

    /**
     * Since stage 6's M6.2 the antibiotic list is release 1 of the kind antibiotics: the file needs its release header
     * (plan 5e (a)), read by {@code ReferenceReleaseReader} before the list's entries.
     */
    @Test
    void anAntibioticListWithoutItsReleaseHeaderFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(ConfigFileReader.ANTIBIOTICS_FILE, file -> file.remove("x-release"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.headerMissing(ConfigFileReader.ANTIBIOTICS_FILE));
    }

    static Stream<Arguments> malformedAntibioticHeaders() {
        return Stream.of(
                Arguments.of("not an object", (java.util.function.Consumer<ObjectNode>)
                        file -> file.put("x-release", "release 1")),
                Arguments.of("a number that is text", (java.util.function.Consumer<ObjectNode>)
                        file -> ((ObjectNode) file.get("x-release")).put("number", "1")),
                Arguments.of("a missing note", (java.util.function.Consumer<ObjectNode>)
                        file -> ((ObjectNode) file.get("x-release")).remove("note")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("malformedAntibioticHeaders")
    void anAntibioticListWithAMalformedReleaseHeaderFails(String name, java.util.function.Consumer<ObjectNode> change) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit(ConfigFileReader.ANTIBIOTICS_FILE, change);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.headerShape(ConfigFileReader.ANTIBIOTICS_FILE));
    }

    static Stream<Arguments> misshapenAntibioticLists() {
        return Stream.of(
                Arguments.of(
                        "an unknown key", (java.util.function.Consumer<ObjectNode>) file -> file.put("panels", "AMP")),
                Arguments.of(
                        "no array", (java.util.function.Consumer<ObjectNode>) file -> file.put("antibiotics", "AMP")),
                Arguments.of("no antibiotics", (java.util.function.Consumer<ObjectNode>)
                        file -> file.remove("antibiotics")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("misshapenAntibioticLists")
    void aMisshapenAntibioticListFails(String name, java.util.function.Consumer<ObjectNode> change) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit(ConfigFileReader.ANTIBIOTICS_FILE, change);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("The antibiotic list must be an object with \"aware\" and an \"antibiotics\" array only:"
                        + " antibiotics.json.");
    }

    static Stream<Arguments> badAwareEditions() {
        return Stream.of(
                Arguments.of("missing", (java.util.function.Consumer<ObjectNode>) file -> file.remove("aware")),
                Arguments.of("blank", (java.util.function.Consumer<ObjectNode>) file -> file.put("aware", " ")),
                Arguments.of("a number", (java.util.function.Consumer<ObjectNode>) file -> file.put("aware", 2025)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("badAwareEditions")
    void anAntibioticListWithoutTheAwareEditionFails(String name, java.util.function.Consumer<ObjectNode> change) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit(ConfigFileReader.ANTIBIOTICS_FILE, change);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("The antibiotic list needs \"aware\", the WHO AWaRe edition as text: antibiotics.json.");
    }

    static Stream<Arguments> antibioticsWithMissingOrUnknownKeys() {
        return Stream.of(
                Arguments.of("no active", (java.util.function.Consumer<ObjectNode>) entry -> entry.remove("active")),
                Arguments.of("no aware", (java.util.function.Consumer<ObjectNode>) entry -> entry.remove("aware")),
                Arguments.of("no name", (java.util.function.Consumer<ObjectNode>) entry -> entry.remove("name")),
                Arguments.of("an extra key", (java.util.function.Consumer<ObjectNode>)
                        entry -> entry.put("class", "penicillins")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("antibioticsWithMissingOrUnknownKeys")
    void anAntibioticWithMissingOrUnknownKeysFails(String name, java.util.function.Consumer<ObjectNode> change) {
        ConfigTree tree = editAntibiotics(list -> change.accept((ObjectNode) list.get(0)));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("An antibiotic needs exactly \"code\", \"name\", \"aware\" and \"active\":"
                        + " antibiotics.json.");
    }

    @Test
    void aDuplicateAntibioticCodeFails() {
        ConfigTree tree = editAntibiotics(list -> list.addObject()
                .put("code", "CIP")
                .put("name", "Another test antibiotic")
                .put("aware", "WATCH")
                .put("active", true));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Antibiotic code listed twice: CIP in antibiotics.json.");
    }

    @Test
    void aDuplicateAntibioticNameFailsWhateverItsCase() {
        ConfigTree tree = editAntibiotics(list -> list.addObject()
                .put("code", "CIP2")
                .put("name", " ciprofloxacin")
                .put("aware", "WATCH")
                .put("active", true));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Antibiotic name listed twice: CIP2 in antibiotics.json.");
    }

    static Stream<Arguments> badAntibioticCodes() {
        return Stream.of(
                Arguments.of("empty", (java.util.function.Consumer<ObjectNode>) entry -> entry.put("code", "")),
                Arguments.of("lower case", (java.util.function.Consumer<ObjectNode>) entry -> entry.put("code", "amp")),
                Arguments.of("a leading digit", (java.util.function.Consumer<ObjectNode>)
                        entry -> entry.put("code", "1AMP")),
                Arguments.of("a hyphen", (java.util.function.Consumer<ObjectNode>) entry -> entry.put("code", "AM-P")),
                Arguments.of("33 characters", (java.util.function.Consumer<ObjectNode>)
                        entry -> entry.put("code", "A".repeat(33))),
                Arguments.of(
                        "a newline", (java.util.function.Consumer<ObjectNode>) entry -> entry.put("code", "AMP\n")),
                Arguments.of("a number", (java.util.function.Consumer<ObjectNode>) entry -> entry.put("code", 7)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("badAntibioticCodes")
    void aBadAntibioticCodeFails(String name, java.util.function.Consumer<ObjectNode> change) {
        ConfigTree tree = editAntibiotics(list -> change.accept((ObjectNode) list.get(0)));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("An antibiotic code must be a capital letter followed by at most 31 capital letters,"
                        + " digits or _: antibiotics.json.");
    }

    static Stream<Arguments> badAwareGroups() {
        return Stream.of(
                Arguments.of(
                        "lower case", (java.util.function.Consumer<ObjectNode>) entry -> entry.put("aware", "access")),
                Arguments.of(
                        "not a group", (java.util.function.Consumer<ObjectNode>) entry -> entry.put("aware", "OTHER")),
                Arguments.of("blank", (java.util.function.Consumer<ObjectNode>) entry -> entry.put("aware", "")),
                Arguments.of("null", (java.util.function.Consumer<ObjectNode>) entry -> entry.putNull("aware")),
                Arguments.of("a number", (java.util.function.Consumer<ObjectNode>) entry -> entry.put("aware", 1)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("badAwareGroups")
    void aBadAwareGroupFails(String name, java.util.function.Consumer<ObjectNode> change) {
        ConfigTree tree = editAntibiotics(list -> change.accept((ObjectNode) list.get(0)));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("An antibiotic's AWaRe group must be ACCESS, WATCH or RESERVE: antibiotic AMP in"
                        + " antibiotics.json.");
    }

    @Test
    void aBlankOrOverlongAntibioticNameFails() {
        for (String bad : new String[] {" ", "x".repeat(201)}) {
            ConfigTree tree = editAntibiotics(list -> ((ObjectNode) list.get(0)).put("name", bad));

            assertThatThrownBy(() -> read(tree))
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage("An antibiotic needs a name of at most 200 characters: antibiotic AMP in"
                            + " antibiotics.json.");
        }
    }

    /**
     * Not blank by the reference text scan's normalised copy (draft Erratum 2 to 5e, E42, a named change of this
     * reader test): a name that is empty, only spaces, only no-break spaces or only a zero-width space is refused with
     * the name message, unchanged. The last two pass {@code String.isBlank()}, the check before unit M6-U1b's second
     * batch.
     */
    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"", "   ", "\u00A0\u00A0", "\u200B"})
    void anAntibioticNameBlankInItsNormalisedCopyFails(String blank) {
        ConfigTree tree = editAntibiotics(list -> ((ObjectNode) list.get(0)).put("name", blank));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("An antibiotic needs a name of at most 200 characters: antibiotic AMP in"
                        + " antibiotics.json.");
    }

    @Test
    void aNonBooleanActiveFlagOfAnAntibioticFails() {
        ConfigTree tree = editAntibiotics(list -> ((ObjectNode) list.get(0)).put("active", "yes"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("An antibiotic needs \"active\": true or false: antibiotic AMP in antibiotics.json.");
    }

    private ConfigTree editAntibiotics(java.util.function.Consumer<tools.jackson.databind.node.ArrayNode> change) {
        return ConfigTree.copyOfRealConfig(newTemp())
                .edit(
                        ConfigFileReader.ANTIBIOTICS_FILE,
                        file -> change.accept((tools.jackson.databind.node.ArrayNode) file.get("antibiotics")));
    }

    /** A fresh empty folder under the test's temporary folder (one copy of the config per edit). */
    private Path newTemp() {
        try {
            return Files.createTempDirectory(temp, "config");
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    // ---- susceptibility results on fixture versions (S3b.13 U1b, acceptance row 3) ----

    private static final String CULTURE_V3_WHERE = "department micro, test culture, version 3.";

    /**
     * S3b.13 U1c: the published culture v3 is the fixture's v3 exactly (the same panel, captions, exclusions, urine-only
     * list, hints, results and rules, built from v2 and {@code antibiotics.json} by {@link CultureSusceptibilityFixture})
     * apart from its own culture-result help text and note.
     */
    @Test
    void thePublishedCultureVersion3IsTheFixturesPanel() throws IOException {
        Path forms = ConfigTree.SOURCE.resolve("forms/micro");
        ObjectNode published = (ObjectNode) JSON.readTree(Files.readString(forms.resolve("culture.v3.schema.json")));
        ObjectNode fixture = CultureSusceptibilityFixture.schema(
                (ObjectNode) JSON.readTree(Files.readString(forms.resolve("culture.v2.schema.json"))),
                (ObjectNode)
                        JSON.readTree(Files.readString(ConfigTree.SOURCE.resolve(ConfigFileReader.ANTIBIOTICS_FILE))),
                CultureSusceptibilityFixture.Spec.invented(),
                3);
        fixture.put("x-illustrative", published.path("x-illustrative").asString());
        ((ObjectNode) fixture.at("/properties/category"))
                .put(
                        "description",
                        published.at("/properties/category/description").asString());

        assertThat(published).isEqualTo(fixture);
        assertThat(test(LOADED, "micro", "culture").current().schema()).isEqualTo(published);
    }

    /** A fixture culture v3 with the invented panel, referenced by {@code micro.json}. */
    private ConfigTree cultureV3(java.util.function.Consumer<ObjectNode> change) {
        return CultureSusceptibilityFixture.publish(
                ConfigTree.copyOfRealConfig(newTemp()), 3, CultureSusceptibilityFixture.Spec.invented(), change, true);
    }

    /**
     * The invented panel loads as the current version, and its rules agree with its hints exactly: for every organism
     * and antibiotic a letter is accepted only when the antibiotic is on the organism group's panel and not excluded
     * for it; organisms of a group without a panel (OTHER) refuse {@code susceptibility} altogether.
     */
    @Test
    void aFixtureVersionWithTheInventedPanelLoadsAndItsRulesAgreeWithItsHints() {
        ConfigFiles files = read(cultureV3(schema -> {}));
        TestFile culture = test(files, "micro", "culture");
        assertThat(culture.currentVersion()).isEqualTo(3);
        Schema entry = FormSchemaDialect.compile(culture.current().schema().at("/properties/isolates/items"));
        CultureSusceptibilityFixture.Spec spec = CultureSusceptibilityFixture.Spec.invented();
        JsonNode groups = culture.current().schema().at("/properties/isolates/items/properties/organism/x-enum-groups");
        List<String> codes = List.of(
                "AMP", "OXA", "TZP", "CXM", "CAZ", "IPM", "GEN", "AMK", "CIP", "NOR", "SXT", "NIT", "FOS", "ERY", "CLI",
                "VAN", "LNZ");

        int accepted = 0;
        for (String organism :
                CultureSusceptibilityFixture.organisms(culture.current().schema())) {
            List<String> panel = spec.panels().get(groups.path(organism).asString());
            for (String code : codes) {
                boolean reported = panel != null
                        && panel.contains(code)
                        && !spec.exclusions().getOrDefault(organism, List.of()).contains(code);
                assertThat(entry.validate(susceptibilityIsolate(organism, "{\"" + code + "\": \"R\"}")))
                        .as("%s %s", organism, code)
                        .matches(errors -> errors.isEmpty() == reported);
                accepted += reported ? 1 : 0;
            }
            assertThat(entry.validate(susceptibilityIsolate(organism, "{}")))
                    .as("%s with no results", organism)
                    .matches(errors -> errors.isEmpty() == (panel != null));
        }
        // E. coli 11; the other Enterobacterales 11 minus their exclusions (2, 2, 3, 3, 4, 4, 2, 7, 7); P. aeruginosa
        // 4,
        // A. baumannii 6, S. aureus 7, the two enterococci 4 each; OTHER none.
        assertThat(accepted).isEqualTo(11 + (11 * 9 - (2 + 2 + 3 + 3 + 4 + 4 + 2 + 7 + 7)) + 4 + 6 + 7 + 4 + 4);
        assertThat(entry.validate(susceptibilityIsolate("ESCHERICHIA_COLI", "{\"CIP\": \"X\"}")))
                .as("a letter other than S, I or R")
                .isNotEmpty();
        assertThat(entry.validate(susceptibilityIsolate("ESCHERICHIA_COLI", "{\"NIT\": \"S\", \"FOS\": \"I\"}")))
                .as("urine-only antibiotics are not enforced by the form (no new form rule)")
                .isEmpty();
    }

    /** An isolate with organism, an incomplete screen and the given susceptibility object. */
    private static JsonNode susceptibilityIsolate(String organism, String susceptibility) {
        return JSON.readTree("{\"organism\": \"" + organism + "\", \"screen_complete\": false, \"susceptibility\": "
                + susceptibility + "}");
    }

    /** Each case changes one thing of the fixture v3 and stops the load with exactly one fixed message. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("brokenPanels")
    void aFixtureVersionWhosePanelBreaksALoaderCheckNeverLoads(
            String name, java.util.function.Consumer<ObjectNode> change, String message) {
        ConfigTree tree = cultureV3(change);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(message);
    }

    static Stream<Arguments> brokenPanels() {
        String where = CULTURE_V3_WHERE;
        return Stream.of(
                // Loader check 2: an extra code (not on the antibiotic list), a title that is not the reference name.
                panelCase(
                        "an extra code, not on the antibiotic list",
                        susceptibility -> {
                            ((ObjectNode) susceptibility.get("properties"))
                                    .putObject("XYZ")
                                    .put("type", "string")
                                    .put("title", "Test antibiotic")
                                    .set("enum", JSON.readTree("[\"S\", \"I\", \"R\"]"));
                            ((tools.jackson.databind.node.ArrayNode) susceptibility
                                            .get("x-panels")
                                            .get(1)
                                            .get("antibiotics"))
                                    .add("XYZ");
                        },
                        ConfigFileReader.ANTIBIOTIC_UNKNOWN + " (XYZ): " + where),
                panelCase(
                        "an unknown urine-only code",
                        susceptibility ->
                                ((tools.jackson.databind.node.ArrayNode) susceptibility.get("x-urine-only")).add("XYZ"),
                        ConfigFileReader.ANTIBIOTIC_UNKNOWN + " (XYZ): " + where),
                panelCase(
                        "a title that is not the reference name",
                        susceptibility ->
                                ((ObjectNode) susceptibility.at("/properties/FOS")).put("title", "Fosfomycin"),
                        ConfigFileReader.ANTIBIOTIC_TITLE + " (FOS): " + where),
                // The properties are exactly the antibiotics on the panels: a missing code, a code on no panel.
                Arguments.of(
                        "a missing code (on a panel, no property)",
                        (java.util.function.Consumer<ObjectNode>) schema -> {
                            ((ObjectNode) CultureSusceptibilityFixture.susceptibility(schema)
                                            .get("properties"))
                                    .remove("CIP");
                            // The rules may only name declared antibiotics (convention checker), so CIP leaves them
                            // too.
                            CultureSusceptibilityFixture.isolate(schema)
                                    .get("allOf")
                                    .forEach(rule -> {
                                        JsonNode narrowed = rule.at("/then/properties/susceptibility/properties");
                                        if (narrowed.isObject()) {
                                            ((ObjectNode) narrowed).remove("CIP");
                                        }
                                    });
                        },
                        ConfigFileReader.PANEL_PROPERTIES + where),
                panelCase(
                        "a code on no panel",
                        susceptibility -> removeCode(
                                (tools.jackson.databind.node.ArrayNode)
                                        susceptibility.get("x-panels").get(3).get("antibiotics"),
                                "ERY"),
                        ConfigFileReader.PANEL_PROPERTIES + where),
                // Loader check 3: a wrong group, and the x-panels entry and label shape.
                panelCase(
                        "a group that is not a group of the organism list",
                        susceptibility -> panel(susceptibility, 1).put("group", "STREPTOCOCCI"),
                        ConfigFileReader.PANEL_SHAPE + where),
                panelCase(
                        "a group listed twice",
                        susceptibility -> panel(susceptibility, 2).put("group", "P_AERUGINOSA"),
                        ConfigFileReader.PANEL_SHAPE + where),
                panelCase(
                        "an entry without label",
                        susceptibility -> panel(susceptibility, 0).remove("label"),
                        ConfigFileReader.PANEL_SHAPE + where),
                panelCase(
                        "an empty run list",
                        susceptibility -> panel(susceptibility, 0).putArray("label"),
                        ConfigFileReader.PANEL_SHAPE + where),
                panelCase(
                        "a blank joined text",
                        susceptibility -> panel(susceptibility, 0)
                                .set("label", JSON.readTree("[{\"text\": \" \", \"italic\": false}]")),
                        ConfigFileReader.PANEL_SHAPE + where),
                panelCase(
                        "a run without text",
                        susceptibility -> ((ObjectNode)
                                        panel(susceptibility, 4).get("label").get(1))
                                .remove("text"),
                        ConfigFileReader.PANEL_SHAPE + where),
                panelCase(
                        "a run without italic",
                        susceptibility -> ((ObjectNode)
                                        panel(susceptibility, 4).get("label").get(0))
                                .remove("italic"),
                        ConfigFileReader.PANEL_SHAPE + where),
                panelCase(
                        "a run whose italic is not a boolean",
                        susceptibility -> ((ObjectNode)
                                        panel(susceptibility, 2).get("label").get(0))
                                .put("italic", "yes"),
                        ConfigFileReader.PANEL_SHAPE + where),
                panelCase(
                        "a run with another key",
                        susceptibility -> ((ObjectNode)
                                        panel(susceptibility, 2).get("label").get(1))
                                .put("bold", true),
                        ConfigFileReader.PANEL_SHAPE + where),
                panelCase(
                        "an entry with another key",
                        susceptibility -> panel(susceptibility, 0).put("order", 1),
                        ConfigFileReader.PANEL_SHAPE + where),
                panelCase(
                        "a code listed twice on a panel",
                        susceptibility -> ((tools.jackson.databind.node.ArrayNode)
                                        panel(susceptibility, 1).get("antibiotics"))
                                .add("CIP"),
                        ConfigFileReader.PANEL_SHAPE + where),
                // Loader check 4: exclusions.
                panelCase(
                        "an exclusion of an organism whose group has no panel",
                        susceptibility -> ((ObjectNode) susceptibility.get("x-panel-exclusions"))
                                .putArray("CANDIDA_ALBICANS")
                                .add("CIP"),
                        ConfigFileReader.PANEL_EXCLUSIONS + where),
                panelCase(
                        "an exclusion of a code not on the organism's panel",
                        susceptibility -> ((ObjectNode) susceptibility.get("x-panel-exclusions"))
                                .putArray("ESCHERICHIA_COLI")
                                .add("OXA"),
                        ConfigFileReader.PANEL_EXCLUSIONS + where),
                // Loader check 5: urine-only codes on a panel (a code of the list on no panel is checked below).
                panelCase(
                        "a urine-only code listed twice",
                        susceptibility ->
                                ((tools.jackson.databind.node.ArrayNode) susceptibility.get("x-urine-only")).add("NIT"),
                        ConfigFileReader.URINE_ONLY + where),
                // Loader check 6: an exclusion not honoured by the rules, and a rule without its hint.
                panelCase(
                        "an exclusion not honoured by the rules",
                        susceptibility -> ((tools.jackson.databind.node.ArrayNode)
                                        susceptibility.at("/x-panel-exclusions/KLEBSIELLA_PNEUMONIAE"))
                                .add("GEN"),
                        ConfigFileReader.SUSCEPTIBILITY_RULES + " (organism KLEBSIELLA_PNEUMONIAE, GEN): " + where),
                panelCase(
                        "an exclusion hint without its rule",
                        susceptibility ->
                                ((ObjectNode) susceptibility.get("x-panel-exclusions")).remove("PROTEUS_MIRABILIS"),
                        ConfigFileReader.SUSCEPTIBILITY_RULES + " (organism PROTEUS_MIRABILIS, NIT): " + where),
                panelCase(
                        "a group's panel swapped with another group's rules",
                        susceptibility -> {
                            JsonNode first =
                                    panel(susceptibility, 1).get("antibiotics").deepCopy();
                            panel(susceptibility, 1)
                                    .set("antibiotics", panel(susceptibility, 2).get("antibiotics"));
                            panel(susceptibility, 2).set("antibiotics", first);
                        },
                        ConfigFileReader.SUSCEPTIBILITY_RULES + " (organism PSEUDOMONAS_AERUGINOSA, TZP): " + where),
                // The shape: letters other than S, I and R; no breakpoints; no panels.
                panelCase(
                        "a letter other than S, I or R",
                        susceptibility -> ((tools.jackson.databind.node.ArrayNode)
                                        susceptibility.at("/properties/CIP/enum"))
                                .add("SDD"),
                        ConfigFileReader.SUSCEPTIBILITY_SHAPE + where),
                panelCase(
                        "no breakpoints",
                        susceptibility -> susceptibility.remove("x-breakpoints"),
                        ConfigFileReader.SUSCEPTIBILITY_SHAPE + where),
                panelCase(
                        "no panels",
                        susceptibility -> susceptibility.remove("x-panels"),
                        ConfigFileReader.SUSCEPTIBILITY_SHAPE + where));
    }

    private static Arguments panelCase(
            String name, java.util.function.Consumer<ObjectNode> susceptibilityChange, String message) {
        return Arguments.of(
                name,
                (java.util.function.Consumer<ObjectNode>)
                        schema -> susceptibilityChange.accept(CultureSusceptibilityFixture.susceptibility(schema)),
                message);
    }

    private static ObjectNode panel(ObjectNode susceptibility, int index) {
        return (ObjectNode) susceptibility.get("x-panels").get(index);
    }

    private static void removeCode(tools.jackson.databind.node.ArrayNode codes, String code) {
        for (int i = codes.size() - 1; i >= 0; i--) {
            if (codes.get(i).asString().equals(code)) {
                codes.remove(i);
            }
        }
    }

    /** Loader check 6 on the rules: organisms without a panel must refuse susceptibility (not merely accept nothing). */
    @Test
    void anOrganismWithoutAPanelThatAcceptsSusceptibilityFails() {
        ConfigTree tree = cultureV3(schema -> {
            tools.jackson.databind.node.ArrayNode rules = (tools.jackson.databind.node.ArrayNode)
                    CultureSusceptibilityFixture.isolate(schema).get("allOf");
            for (int i = rules.size() - 1; i >= 0; i--) {
                if (rules.get(i).at("/then/properties/susceptibility").isBoolean()) {
                    ((ObjectNode) rules.get(i).at("/then/properties")).put("susceptibility", true);
                }
            }
        });

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ConfigFileReader.SUSCEPTIBILITY_RULES + " (organism COAG_NEG_STAPHYLOCOCCI, AMP): "
                        + CULTURE_V3_WHERE);
    }

    /** Loader check 5: a urine-only code that is on the antibiotic list but on no panel. */
    @Test
    void aUrineOnlyCodeOnNoPanelFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(newTemp())
                .edit(
                        ConfigFileReader.ANTIBIOTICS_FILE,
                        file -> ((tools.jackson.databind.node.ArrayNode) file.get("antibiotics"))
                                .addObject()
                                .put("code", "TST")
                                .put("name", "Test antibiotic (illustrative)")
                                .put("aware", "ACCESS")
                                .put("active", true));
        CultureSusceptibilityFixture.publish(
                tree,
                3,
                CultureSusceptibilityFixture.Spec.invented(),
                schema -> ((tools.jackson.databind.node.ArrayNode) CultureSusceptibilityFixture.susceptibility(schema)
                                .get("x-urine-only"))
                        .add("TST"),
                true);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ConfigFileReader.URINE_ONLY + CULTURE_V3_WHERE);
    }

    /**
     * Loader check 2, active for the current version only: once an antibiotic is made inactive, the version that uses
     * it keeps loading as an older version (its results stay readable), but it can no longer be the current one.
     */
    @Test
    void anInactiveAntibioticStopsTheCurrentVersionButNotAnOlderOne() {
        java.util.function.Consumer<ObjectNode> inactiveCiprofloxacin = file -> {
            for (JsonNode antibiotic : file.get("antibiotics")) {
                if (antibiotic.get("code").asString().equals("CIP")) {
                    ((ObjectNode) antibiotic).put("active", false);
                }
            }
        };
        ConfigTree current = CultureSusceptibilityFixture.publish(
                ConfigTree.copyOfRealConfig(newTemp()).edit(ConfigFileReader.ANTIBIOTICS_FILE, inactiveCiprofloxacin),
                3);

        assertThatThrownBy(() -> read(current))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ConfigFileReader.ANTIBIOTIC_INACTIVE + " (CIP): " + CULTURE_V3_WHERE);

        ConfigTree older =
                ConfigTree.copyOfRealConfig(newTemp()).edit(ConfigFileReader.ANTIBIOTICS_FILE, inactiveCiprofloxacin);
        CultureSusceptibilityFixture.publish(
                older, 3, CultureSusceptibilityFixture.Spec.invented(), schema -> {}, false);
        CultureSusceptibilityFixture.publish(
                older, 4, CultureSusceptibilityFixture.Spec.invented().without("CIP"), schema -> {}, true);

        TestFile culture = test(read(older), "micro", "culture");
        assertThat(culture.currentVersion()).isEqualTo(4);
        assertThat(culture.versions()).containsKeys(1, 2, 3, 4);
        assertThat(culture.versions()
                        .get(3)
                        .schema()
                        .at("/properties/isolates/items/properties/susceptibility/properties")
                        .has("CIP"))
                .isTrue();
        assertThat(culture.current()
                        .schema()
                        .at("/properties/isolates/items/properties/susceptibility/properties")
                        .has("CIP"))
                .isFalse();
    }

    /** An older version may use an inactive antibiotic only while it is still on the list: removing it never loads. */
    @Test
    void anAntibioticOfAnOlderVersionMustStayOnTheList() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(newTemp());
        CultureSusceptibilityFixture.publish(
                tree, 3, CultureSusceptibilityFixture.Spec.invented(), schema -> {}, false);
        CultureSusceptibilityFixture.publish(
                tree, 4, CultureSusceptibilityFixture.Spec.invented().without("CIP"), schema -> {}, true);
        tree.edit(ConfigFileReader.ANTIBIOTICS_FILE, file -> {
            tools.jackson.databind.node.ArrayNode list =
                    (tools.jackson.databind.node.ArrayNode) file.get("antibiotics");
            for (int i = list.size() - 1; i >= 0; i--) {
                if (list.get(i).get("code").asString().equals("CIP")) {
                    list.remove(i);
                }
            }
        });

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ConfigFileReader.ANTIBIOTIC_UNKNOWN + " (CIP): department micro, test culture, version 3.");
    }

    /**
     * Review of U1a and U1b (finding 1): a published version is frozen, so renaming an antibiotic in the reference
     * list must not stop it loading. v3 (current) loads with the old name; after the rename, v4 (current, the new title)
     * loads next to the unchanged v3, which keeps its old title; and a title that is not the reference name still stops
     * the current version.
     */
    @Test
    void anOlderVersionKeepsItsTitlesAfterAnAntibioticIsRenamed() {
        java.util.function.Consumer<ObjectNode> renameCiprofloxacin = file -> {
            for (JsonNode antibiotic : file.get("antibiotics")) {
                if (antibiotic.get("code").asString().equals("CIP")) {
                    ((ObjectNode) antibiotic).put("name", "Ciprofloxacin (renamed, test only)");
                }
            }
        };
        String cipTitle = "/properties/isolates/items/properties/susceptibility/properties/CIP/title";
        ConfigTree tree = CultureSusceptibilityFixture.publish(ConfigTree.copyOfRealConfig(newTemp()), 3);
        assertThat(test(read(tree), "micro", "culture")
                        .current()
                        .schema()
                        .at(cipTitle)
                        .asString())
                .isEqualTo("Ciprofloxacin");

        tree.edit(ConfigFileReader.ANTIBIOTICS_FILE, renameCiprofloxacin);
        CultureSusceptibilityFixture.publish(tree, 4, CultureSusceptibilityFixture.Spec.invented(), schema -> {}, true);

        TestFile culture = test(read(tree), "micro", "culture");
        assertThat(culture.currentVersion()).isEqualTo(4);
        assertThat(culture.current().schema().at(cipTitle).asString()).isEqualTo("Ciprofloxacin (renamed, test only)");
        assertThat(culture.versions().get(3).schema().at(cipTitle).asString())
                .as("the older version keeps its published title")
                .isEqualTo("Ciprofloxacin");

        // v3 published with the old name, then the rename: v3 is still the current version, so its title must follow.
        ConfigTree wrongTitle = CultureSusceptibilityFixture.publish(ConfigTree.copyOfRealConfig(newTemp()), 3)
                .edit(ConfigFileReader.ANTIBIOTICS_FILE, renameCiprofloxacin);

        assertThatThrownBy(() -> read(wrongTitle))
                .as("the current version titled with the old name")
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ConfigFileReader.ANTIBIOTIC_TITLE + " (CIP): " + CULTURE_V3_WHERE);
    }

    /**
     * Review of U1a and U1b (finding 2): an organism without a panel whose rule refuses every antibiotic but still
     * accepts {@code susceptibility: {}} fails on the empty object itself, so the empty-object half of loader check 6 is
     * tested on its own.
     */
    @Test
    void anOrganismWithoutAPanelThatAcceptsAnEmptySusceptibilityFails() {
        ConfigTree tree = cultureV3(schema -> {
            List<String> codes = new ArrayList<>(CultureSusceptibilityFixture.susceptibility(schema)
                    .get("properties")
                    .propertyNames());
            tools.jackson.databind.node.ArrayNode rules = (tools.jackson.databind.node.ArrayNode)
                    CultureSusceptibilityFixture.isolate(schema).get("allOf");
            int replaced = 0;
            for (JsonNode rule : rules) {
                if (rule.at("/then/properties/susceptibility").isBoolean()) {
                    ObjectNode everyLetterRefused = ((ObjectNode) rule.at("/then/properties"))
                            .putObject("susceptibility")
                            .put("type", "object");
                    ObjectNode off = everyLetterRefused.putObject("properties");
                    codes.forEach(code -> off.put(code, false));
                    replaced++;
                }
            }
            assertThat(replaced)
                    .as("the one rule for the organisms without a panel")
                    .isEqualTo(1);
        });

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ConfigFileReader.SUSCEPTIBILITY_RULES + " (organism COAG_NEG_STAPHYLOCOCCI, no results): "
                        + CULTURE_V3_WHERE);
    }

    // ---- restricted departments (S3b.1) ----

    @Test
    void neitherMvpDepartmentIsRestricted() {
        ConfigFiles files = readClasspath();

        assertThat(files.department("haem-chem").orElseThrow().restricted()).isFalse();
        assertThat(files.department("serology").orElseThrow().restricted()).isFalse();
    }

    @Test
    void aDepartmentMarkedRestrictedIsRead() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("departments/serology.json", file -> file.put("restricted", true));

        assertThat(read(tree).department("serology").orElseThrow().restricted()).isTrue();
        assertThat(read(tree).department("haem-chem").orElseThrow().restricted())
                .isFalse();
    }

    /** The flag is required and must be a JSON boolean, so a typo never leaves a department unrestricted. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("brokenRestrictedFlags")
    void aMissingOrNonBooleanRestrictedFlagFails(String name, java.util.function.Consumer<ObjectNode> change) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit("departments/serology.json", change);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Department file needs \"restricted\": true or false (a JSON boolean):"
                        + " departments/serology.json.");
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> brokenRestrictedFlags() {
        return Stream.of(
                org.junit.jupiter.params.provider.Arguments.of(
                        "missing", (java.util.function.Consumer<ObjectNode>) file -> file.remove("restricted")),
                org.junit.jupiter.params.provider.Arguments.of(
                        "null", (java.util.function.Consumer<ObjectNode>) file -> file.putNull("restricted")),
                org.junit.jupiter.params.provider.Arguments.of(
                        "string", (java.util.function.Consumer<ObjectNode>) file -> file.put("restricted", "true")),
                org.junit.jupiter.params.provider.Arguments.of(
                        "number", (java.util.function.Consumer<ObjectNode>) file -> file.put("restricted", 1)),
                org.junit.jupiter.params.provider.Arguments.of(
                        "object", (java.util.function.Consumer<ObjectNode>) file -> file.putObject("restricted")));
    }

    // ---- the sealed flag (main-application plan M3.6, migration add_department_sealed) ----

    @Test
    void theShippedDepartmentsAreReadUnsealedAndARestrictedSealedOneIsRead() {
        assertThat(read(ConfigTree.copyOfRealConfig(temp)).departments())
                .allSatisfy(department ->
                        assertThat(department.sealed()).as(department.code()).isFalse());
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp.resolve("sealed"))
                .edit("departments/serology.json", file -> {
                    file.put("restricted", true);
                    file.put("sealed", true);
                });

        assertThat(read(tree).department("serology").orElseThrow().sealed()).isTrue();
    }

    /** As {@code restricted}: required and a JSON boolean, so a typo never leaves a department unsealed. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("brokenSealedFlags")
    void aMissingOrNonBooleanSealedFlagFails(String name, java.util.function.Consumer<ObjectNode> change) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit("departments/serology.json", change);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Department file needs \"sealed\": true or false (a JSON boolean):"
                        + " departments/serology.json.");
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> brokenSealedFlags() {
        return Stream.of(
                org.junit.jupiter.params.provider.Arguments.of(
                        "missing", (java.util.function.Consumer<ObjectNode>) file -> file.remove("sealed")),
                org.junit.jupiter.params.provider.Arguments.of(
                        "null", (java.util.function.Consumer<ObjectNode>) file -> file.putNull("sealed")),
                org.junit.jupiter.params.provider.Arguments.of(
                        "string", (java.util.function.Consumer<ObjectNode>) file -> file.put("sealed", "false")),
                org.junit.jupiter.params.provider.Arguments.of(
                        "number", (java.util.function.Consumer<ObjectNode>) file -> file.put("sealed", 0)));
    }

    @Test
    void aSealedDepartmentThatIsNotRestrictedFails() {
        ConfigTree tree =
                ConfigTree.copyOfRealConfig(temp).edit("departments/serology.json", file -> file.put("sealed", true));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("A sealed department must also be restricted (\"restricted\": true):"
                        + " departments/serology.json.");
    }

    // ---- the identified-view flag (main-application plan M3.8) ----

    @Test
    void theShippedDepartmentsAreReadWithTheIdentifiedViewOffAndASwitchedOnOneIsRead() {
        assertThat(read(ConfigTree.copyOfRealConfig(temp)).departments())
                .allSatisfy(department -> assertThat(department.identifiedView())
                        .as(department.code())
                        .isFalse());
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp.resolve("identified"))
                .edit("departments/serology.json", file -> file.put("identifiedView", true));

        assertThat(read(tree).department("serology").orElseThrow().identifiedView())
                .isTrue();
    }

    /** As {@code restricted} and {@code sealed}: required and a JSON boolean. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("brokenIdentifiedViewFlags")
    void aMissingOrNonBooleanIdentifiedViewFlagFails(String name, java.util.function.Consumer<ObjectNode> change) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit("departments/serology.json", change);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Department file needs \"identifiedView\": true or false (a JSON boolean):"
                        + " departments/serology.json.");
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> brokenIdentifiedViewFlags() {
        return Stream.of(
                org.junit.jupiter.params.provider.Arguments.of(
                        "missing", (java.util.function.Consumer<ObjectNode>) file -> file.remove("identifiedView")),
                org.junit.jupiter.params.provider.Arguments.of(
                        "null", (java.util.function.Consumer<ObjectNode>) file -> file.putNull("identifiedView")),
                org.junit.jupiter.params.provider.Arguments.of("string", (java.util.function.Consumer<ObjectNode>)
                        file -> file.put("identifiedView", "false")),
                org.junit.jupiter.params.provider.Arguments.of(
                        "number", (java.util.function.Consumer<ObjectNode>) file -> file.put("identifiedView", 0)));
    }

    @Test
    void duplicateJsonKeysAreRejected() throws IOException {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        Path file = tree.path("forms/serology/hiv_screen.v1.ui.json");
        Files.writeString(file, Files.readString(file).replaceFirst("\\{", "{\"version\": 1,"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Configuration file is not readable JSON: forms/serology/hiv_screen.v1.ui.json.");
    }

    @Test
    void noDepartmentFilesFails() {
        assertThatThrownBy(() -> new ConfigFileReader(
                                new PathMatchingResourcePatternResolver(),
                                temp.toUri().toString())
                        .read())
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("No department configuration files found (departments/*.json).");
    }

    // ---- range consistency (new versions) ----

    static final String RANGES_INCONSISTENT = "The value field's ranges are inconsistent (they must satisfy critical"
            + " low < reference low <= reference high < critical high, all within minimum and maximum):";

    /** A new glucose v2 whose value field gets {@code change}; must fail with the fixed range message. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("inconsistentRanges")
    void inconsistentRangesInANewVersionFail(String name, String test, java.util.function.Consumer<ObjectNode> change) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addVersion("haem-chem", test, 2, schema -> change.accept(ConfigTree.valueField(schema)))
                .reference("haem-chem", test, 2);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(RANGES_INCONSISTENT + " department haem-chem, test " + test + ", version 2.");
    }

    static Stream<Object[]> inconsistentRanges() {
        return Stream.of(
                new Object[] {
                    "critical limits inverted (low 30, high 2)",
                    "glucose",
                    (java.util.function.Consumer<ObjectNode>) value ->
                            value.putObject("x-critical-range").put("low", 30).put("high", 2)
                },
                new Object[] {
                    "critical low not below the reference low",
                    "glucose",
                    (java.util.function.Consumer<ObjectNode>)
                            value -> ((ObjectNode) value.get("x-critical-range")).put("low", 3.9)
                },
                new Object[] {
                    "critical high not above the reference high",
                    "glucose",
                    (java.util.function.Consumer<ObjectNode>)
                            value -> ((ObjectNode) value.get("x-critical-range")).put("high", 6.0)
                },
                new Object[] {
                    "critical limit outside the plausible maximum",
                    "glucose",
                    (java.util.function.Consumer<ObjectNode>)
                            value -> ((ObjectNode) value.get("x-critical-range")).put("high", 61)
                },
                new Object[] {
                    "reference range below the plausible minimum",
                    "glucose",
                    (java.util.function.Consumer<ObjectNode>)
                            value -> value.put("minimum", 4.0).remove("x-critical-range")
                },
                new Object[] {
                    "by sex: female critical low above the female reference low",
                    "haemoglobin",
                    (java.util.function.Consumer<ObjectNode>)
                            value -> ((ObjectNode) value.get("x-critical-range")).put("low", 12.5)
                },
                new Object[] {
                    "by sex: male reference high above the critical high",
                    "haemoglobin",
                    (java.util.function.Consumer<ObjectNode>) value -> ((ObjectNode)
                                    value.get("x-reference-range").get("bySex").get("M"))
                            .put("high", 21.0)
                },
                new Object[] {
                    "by sex: female reference low above its high",
                    "haemoglobin",
                    (java.util.function.Consumer<ObjectNode>) value -> ((ObjectNode)
                                    value.get("x-reference-range").get("bySex").get("F"))
                            .put("low", 16.0)
                },
                new Object[] {
                    "only critical limits, inverted",
                    "wbc",
                    (java.util.function.Consumer<ObjectNode>) value -> {
                        value.remove("x-reference-range");
                        value.putObject("x-critical-range").put("low", 30).put("high", 2);
                    }
                });
    }

    @Test
    void aReferenceRangeWithLowEqualToHighIsAccepted() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addVersion(
                        "haem-chem",
                        "glucose",
                        2,
                        schema -> ((ObjectNode) ConfigTree.valueField(schema).get("x-reference-range"))
                                .put("low", 5.0)
                                .put("high", 5.0))
                .reference("haem-chem", "glucose", 2);

        assertThat(test(read(tree), "haem-chem", "glucose").current().ranges().common())
                .isEqualTo(range("5.0", "5.0"));
    }

    // ---- display annotations are never coerced ----

    @ParameterizedTest(name = "{0}")
    @MethodSource("badAnnotations")
    void displayAnnotationsOfTheWrongShapeFail(String name, java.util.function.Consumer<ObjectNode> change) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addVersion("haem-chem", "glucose", 2, schema -> change.accept(ConfigTree.valueField(schema)))
                .reference("haem-chem", "glucose", 2);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageEndingWith("department haem-chem, test glucose, version 2.")
                .message()
                .containsAnyOf("x-unit", "x-decimals");
    }

    static Stream<Object[]> badAnnotations() {
        return Stream.of(
                new Object[] {"x-unit as a number", (java.util.function.Consumer<ObjectNode>) v -> v.put("x-unit", 123)
                },
                new Object[] {"x-unit blank", (java.util.function.Consumer<ObjectNode>) v -> v.put("x-unit", " ")},
                new Object[] {
                    "x-decimals beyond int (would narrow to 0)",
                    (java.util.function.Consumer<ObjectNode>) v -> v.put("x-decimals", 4294967296L)
                },
                new Object[] {
                    "x-decimals as a string", (java.util.function.Consumer<ObjectNode>) v -> v.put("x-decimals", "1")
                },
                new Object[] {"x-decimals 7", (java.util.function.Consumer<ObjectNode>) v -> v.put("x-decimals", 7)},
                new Object[] {
                    "x-decimals fractional", (java.util.function.Consumer<ObjectNode>) v -> v.put("x-decimals", 1.5)
                });
    }

    /** Annotations are checked on every field, not only on the mapped value field. */
    @Test
    void anXUnitOfTheWrongTypeOnAnotherFieldFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "forms/serology/dengue_ns1.v1.schema.json",
                        schema -> ((ObjectNode) schema.get("properties").get("index_value")).put("x-unit", 1));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("x-unit")
                .hasMessageEndingWith("department serology, test dengue_ns1, version 1.");
    }

    // ---- Ajv strict-mode conventions ----

    @Test
    void anUndeclaredRequiredPropertyAtTheTopLevelFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "forms/serology/hiv_screen.v1.schema.json",
                        schema -> ((tools.jackson.databind.node.ArrayNode) schema.get("required")).add("not_declared"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Form schema breaks the Ajv strict-mode conventions (required property not declared in"
                        + " properties at the same level, at /required): department serology, test hiv_screen,"
                        + " version 1.");
    }

    /** A conditional {@code then} must declare the property it requires (review stage1-s1.7c). */
    @Test
    void anUndeclaredRequiredPropertyInsideThenFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "forms/serology/syphilis_rpr.v1.schema.json",
                        schema -> ((ObjectNode) schema.get("allOf").get(0).get("then")).remove("properties"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Form schema breaks the Ajv strict-mode conventions (required property not declared in"
                        + " properties at the same level, at /allOf/0/then/required): department serology, test"
                        + " syphilis_rpr, version 1.");
    }

    /** Codex round 2: Ajv strict rejects properties matched by a root pattern; the loader must too. */
    @Test
    void rootPatternPropertiesFailWithTheKeywordAndPointer() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "forms/haem-chem/glucose.v1.schema.json",
                        schema -> schema.putObject("patternProperties")
                                .putObject("^val")
                                .put("type", "string"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Form schema breaks the Ajv strict-mode conventions (keyword not allowed here, at"
                        + " /patternProperties): department haem-chem, test glucose, version 1.");
    }

    /** Codex round 2: a typed allOf conflicting with the field's own type (Ajv strictTypes). */
    @Test
    void aTypedAllOfOnAFieldFailsWithTheKeywordAndPointer() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addVersion(
                        "haem-chem",
                        "glucose",
                        2,
                        schema -> ConfigTree.valueField(schema)
                                .putArray("allOf")
                                .addObject()
                                .put("type", "string"))
                .reference("haem-chem", "glucose", 2);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Form schema breaks the Ajv strict-mode conventions (keyword not allowed here, at"
                        + " /properties/value/allOf): department haem-chem, test glucose, version 2.");
    }

    /**
     * Codex round 3: allowed keywords with invalid values. The official draft 2020-12 meta-schema refuses them
     * (before the allow-list), with the meta-schema keyword and the pointer into the form schema.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("metaSchemaInvalid")
    void invalidKeywordValuesFailTheMetaSchema(
            String name, java.util.function.Consumer<ObjectNode> change, String violation) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit("forms/haem-chem/glucose.v1.schema.json", change);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Form schema is not a valid draft 2020-12 schema (meta-schema " + violation
                        + "): department haem-chem, test glucose, version 1.");
    }

    static Stream<Object[]> metaSchemaInvalid() {
        java.util.function.Function<ObjectNode, ObjectNode> comment =
                schema -> (ObjectNode) schema.get("properties").get("comment");
        return Stream.of(
                new Object[] {
                    "root title 7",
                    (java.util.function.Consumer<ObjectNode>) schema -> schema.put("title", 7),
                    "type at /title"
                },
                new Object[] {
                    "maxLength 1.5",
                    (java.util.function.Consumer<ObjectNode>)
                            schema -> comment.apply(schema).put("maxLength", 1.5),
                    "type at /properties/comment/maxLength"
                },
                new Object[] {
                    "maxLength \"500\"",
                    (java.util.function.Consumer<ObjectNode>)
                            schema -> comment.apply(schema).put("maxLength", "500"),
                    "type at /properties/comment/maxLength"
                },
                new Object[] {
                    "multipleOf 0",
                    (java.util.function.Consumer<ObjectNode>)
                            schema -> ConfigTree.valueField(schema).put("multipleOf", 0),
                    "exclusiveMinimum at /properties/value/multipleOf"
                });
    }

    /** The meta-schema comes from the jar: the real forms validate against it with remote fetching off. */
    @Test
    void theRealFormsAreValidAgainstTheBundledMetaSchema() {
        LOADED.departments()
                .forEach(department -> department
                        .tests()
                        .forEach(test -> assertThat(FormSchemaDialect.metaSchemaViolations(
                                        test.current().schema()))
                                .as(department.code() + "/" + test.code())
                                .isEmpty()));
    }

    private static String checksum(ConfigTree tree, String department, String test) {
        return test(read(tree), department, test).current().checksum();
    }

    private static String publishedChecksum(String department, String test) {
        return test(LOADED, department, test).current().checksum();
    }

    /** A copy with the member order reversed in every object, recursively. */
    private static JsonNode reversed(JsonNode node) {
        if (node.isObject()) {
            ObjectNode copy = JSON.createObjectNode();
            List<String> names = new ArrayList<>(node.propertyNames());
            java.util.Collections.reverse(names);
            names.forEach(name -> copy.set(name, reversed(node.get(name))));
            return copy;
        }
        if (node.isArray()) {
            tools.jackson.databind.node.ArrayNode copy = JSON.createArrayNode();
            node.forEach(item -> copy.add(reversed(item)));
            return copy;
        }
        return node;
    }

    private static NumericRanges.Range range(String low, String high) {
        return new NumericRanges.Range(new BigDecimal(low), new BigDecimal(high));
    }

    // ---- QC section (S1.10: read so QC lots can be created from the file) ----

    @Test
    void readsTheQcSectionOfBothDepartments() {
        ConfigFiles files = readClasspath();

        List<ConfigFiles.QcTestFile> haemChem =
                files.department("haem-chem").orElseThrow().qc();
        assertThat(haemChem)
                .extracting(ConfigFiles.QcTestFile::test)
                .containsExactly("haemoglobin", "wbc", "glucose", "creatinine");
        ConfigFiles.QcTestFile glucose = haemChem.get(2);
        assertThat(glucose.kitControls()).isEmpty();
        assertThat(glucose.levels())
                .containsExactly(
                        new ConfigFiles.QcLevelFile(1, "GLU-L1-2611", new BigDecimal("5.0"), new BigDecimal("0.15")),
                        new ConfigFiles.QcLevelFile(2, "GLU-L2-2611", new BigDecimal("15.0"), new BigDecimal("0.4")));

        List<ConfigFiles.QcTestFile> serology =
                files.department("serology").orElseThrow().qc();
        // S2.15: the kit controls moved to the new tests, with their POSITIVE and NEGATIVE codes.
        assertThat(serology)
                .extracting(ConfigFiles.QcTestFile::test)
                .containsExactly("dengue_igm", "hiv_rapid", "syphilis_rpr", "hiv_elisa");
        assertThat(serology.get(0).levels()).isEmpty();
        assertThat(serology.get(0).limitControls()).isEmpty();
        // S3.13 U4a3 (D107): the HIV Ag/Ab ELISA has limit controls only (read in readsTheHivElisaLimitControls).
        assertThat(serology.get(3).kitControls()).isEmpty();
        assertThat(serology.get(3).levels()).isEmpty();
        assertThat(serology.get(3).limitControls()).hasSize(4);
        assertThat(glucose.limitControls()).isEmpty();
        assertThat(serology.get(0).kitControls())
                .containsExactly(
                        new ConfigFiles.KitControlFile("Positive control", "POSITIVE"),
                        new ConfigFiles.KitControlFile("Negative control", "NEGATIVE"));
        assertThat(serology.get(1).kitControls())
                .containsExactly(
                        new ConfigFiles.KitControlFile("Positive control", "POSITIVE"),
                        new ConfigFiles.KitControlFile("Negative control", "NEGATIVE"));
        // S2.15 (D61): haematology has a third control level, biochemistry stays at two.
        assertThat(haemChem.get(0).levels())
                .extracting(ConfigFiles.QcLevelFile::level, ConfigFiles.QcLevelFile::lot)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(1, "HGB-L1-2611"),
                        org.assertj.core.groups.Tuple.tuple(2, "HGB-L2-2611"),
                        org.assertj.core.groups.Tuple.tuple(3, "HGB-L3-2611"));
        assertThat(haemChem.get(0).levels().get(2))
                .isEqualTo(
                        new ConfigFiles.QcLevelFile(3, "HGB-L3-2611", new BigDecimal("17.5"), new BigDecimal("0.3")));
        assertThat(haemChem.get(1).levels().get(2))
                .isEqualTo(
                        new ConfigFiles.QcLevelFile(3, "WBC-L3-2611", new BigDecimal("2.5"), new BigDecimal("0.12")));
        assertThat(haemChem.get(3).levels()).hasSize(2);
        // S3.13 U1: the creatinine lots in mg/dL, with the SDs that keep the seed's z grid (1/300 and 1/1200).
        assertThat(haemChem.get(3).levels())
                .containsExactly(
                        new ConfigFiles.QcLevelFile(1, "CRE-L1-2611", new BigDecimal("0.90"), new BigDecimal("0.03")),
                        new ConfigFiles.QcLevelFile(2, "CRE-L2-2611", new BigDecimal("5.10"), new BigDecimal("0.12")));
    }

    @Test
    void aDepartmentFileWithoutAQcSectionHasNoQcConfiguration() {
        ConfigTree tree =
                ConfigTree.copyOfRealConfig(temp).edit("departments/serology.json", file -> file.remove("qc"));

        assertThat(read(tree).department("serology").orElseThrow().qc()).isEmpty();
    }

    @Test
    void aQcEntryForAnUnknownTestFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("departments/haem-chem.json", file -> qcEntry(file, 0).put("test", "platelets"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("A QC entry must name a test of the department file: departments/haem-chem.json.");
    }

    @Test
    void aTestListedTwiceInTheQcSectionFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("departments/haem-chem.json", file -> qcEntry(file, 1).put("test", "haemoglobin"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("QC configuration listed twice: department haem-chem, test haemoglobin.");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("brokenControlLevels")
    void anInvalidControlLevelFails(String name, java.util.function.Consumer<ObjectNode> change) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/haem-chem.json",
                        file -> change.accept(
                                (ObjectNode) qcEntry(file, 2).get("levels").get(1)));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("A QC control level needs a level from 1 to 9, a lot number, a target mean and a target"
                        + " SD above 0: department haem-chem, test glucose.");
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> brokenControlLevels() {
        return Stream.of(
                arguments("SD zero", level -> level.put("sd", 0)),
                arguments("SD negative", level -> level.put("sd", -0.4)),
                arguments("SD missing", level -> level.remove("sd")),
                arguments("mean not a number", level -> level.put("mean", "15.0")),
                arguments("level 0", level -> level.put("level", 0)),
                arguments("level 10", level -> level.put("level", 10)),
                arguments("blank lot", level -> level.put("lot", " ")));
    }

    private static org.junit.jupiter.params.provider.Arguments arguments(
            String name, java.util.function.Consumer<ObjectNode> change) {
        return org.junit.jupiter.params.provider.Arguments.of(name, change);
    }

    @Test
    void duplicateControlLevelsFail() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/haem-chem.json",
                        file -> ((ObjectNode) qcEntry(file, 2).get("levels").get(1)).put("level", 1));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("QC control levels and their lot numbers must be unique: department haem-chem, test"
                        + " glucose.");
    }

    @Test
    void aNumericTestWithKitControlsFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/haem-chem.json",
                        file -> qcEntry(file, 2)
                                .putArray("kitControls")
                                .addObject()
                                .put("name", "Positive control")
                                .put("expected", "POS"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("The QC configuration of a numeric test needs control levels and no kit controls:"
                        + " department haem-chem, test glucose.");
    }

    @Test
    void aKitControlExpectingAnUnknownCodeFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/serology.json",
                        file -> ((ObjectNode)
                                        qcEntry(file, 0).get("kitControls").get(0))
                                .put("expected", "POS"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("A kit control needs a name and an expected value that is a code of the interpretation"
                        + " field: department serology, test dengue_igm.");
    }

    @Test
    void aQualitativeTestWithoutKitControlsFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("departments/serology.json", file -> qcEntry(file, 1).remove("kitControls"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("The QC configuration of a qualitative test needs kit controls and no control levels:"
                        + " department serology, test hiv_rapid.");
    }

    private static ObjectNode qcEntry(ObjectNode departmentFile, int index) {
        return (ObjectNode) departmentFile.get("qc").get("tests").get(index);
    }

    // ---- limit controls (S3.13 U4a, D107: the HIV Ag/Ab ELISA's kit limits) ----

    private static final String ELISA = "department serology, test hiv_elisa";

    @Test
    void readsTheHivElisaLimitControls() {
        ConfigFiles.QcTestFile elisa =
                readClasspath().department("serology").orElseThrow().qc().get(3);

        assertThat(elisa.test()).isEqualTo("hiv_elisa");
        assertThat(elisa.levels()).isEmpty();
        assertThat(elisa.kitControls()).isEmpty();
        assertThat(elisa.limitControls())
                .extracting(
                        ConfigFiles.LimitControlFile::level,
                        ConfigFiles.LimitControlFile::name,
                        ConfigFiles.LimitControlFile::lot,
                        ConfigFiles.LimitControlFile::side)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                1, "Negative control mean", "HIVE-2611", QcConfigDirectory.Side.BELOW),
                        org.assertj.core.groups.Tuple.tuple(
                                2, "Highest negative control", "HIVE-2611", QcConfigDirectory.Side.BELOW),
                        org.assertj.core.groups.Tuple.tuple(
                                3, "Antibody positive control", "HIVE-2611", QcConfigDirectory.Side.ABOVE),
                        org.assertj.core.groups.Tuple.tuple(
                                4, "Antigen positive control", "HIVE-2611", QcConfigDirectory.Side.ABOVE));
        assertThat(elisa.limitControls())
                .extracting(ConfigFiles.LimitControlFile::limit)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(
                        new BigDecimal("0.150"),
                        new BigDecimal("0.170"),
                        new BigDecimal("0.900"),
                        new BigDecimal("0.9"));
        // The value field the limits are judged on: OD with 3 decimals, 0 to 4 (the test itself has no unit).
        TestFile test = test(readClasspath(), "serology", "hiv_elisa");
        assertThat(test.valueField()).isEqualTo("od_value");
        assertThat(test.current().plausibleRange()).isEqualTo(range("0", "4"));
    }

    @Test
    void limitControlsInAnyFileOrderAreReadInLevelOrder() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit("departments/serology.json", file -> {
            tools.jackson.databind.node.ArrayNode controls =
                    (tools.jackson.databind.node.ArrayNode) qcEntry(file, 3).get("limitControls");
            JsonNode first = controls.remove(0);
            controls.add(first);
        });

        assertThat(read(tree).department("serology").orElseThrow().qc().get(3).limitControls())
                .extracting(ConfigFiles.LimitControlFile::level)
                .containsExactly(1, 2, 3, 4);
    }

    @Test
    void aLimitWithTrailingZerosBeyondTheDisplayDecimalsIsTheSameLimit() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/serology.json",
                        file -> limitControl(file, 0).put("below", new BigDecimal("0.15000")));

        assertThat(read(tree)
                        .department("serology")
                        .orElseThrow()
                        .qc()
                        .get(3)
                        .limitControls()
                        .getFirst()
                        .limit())
                .isEqualByComparingTo("0.150");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("brokenLimitControls")
    void anInvalidLimitControlConfigurationFails(
            String name, java.util.function.Consumer<ObjectNode> change, String message) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit("departments/serology.json", change);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(message);
    }

    static Stream<Arguments> brokenLimitControls() {
        String side = ConfigFileReader.LIMIT_SIDE + ELISA + ".";
        String duplicate = ConfigFileReader.LIMIT_DUPLICATE + ELISA + ".";
        String invalid = ConfigFileReader.LIMIT_CONTROL_INVALID + ELISA + ".";
        String shape = ConfigFileReader.LIMIT_ENTRY_SHAPE + ELISA + ".";
        return Stream.of(
                Arguments.of(
                        "neither below nor above",
                        change(file -> limitControl(file, 0).remove("below")),
                        side),
                Arguments.of(
                        "both below and above",
                        change(file -> limitControl(file, 0).put("above", new BigDecimal("0.100"))),
                        side),
                Arguments.of(
                        "a limit that is not a number",
                        change(file -> limitControl(file, 0).put("below", "0.150")),
                        side),
                Arguments.of(
                        "a repeated level", change(file -> limitControl(file, 1).put("level", 1)), duplicate),
                Arguments.of(
                        "a repeated name",
                        change(file -> limitControl(file, 1).put("name", "Negative control mean")),
                        duplicate),
                Arguments.of("level 0", change(file -> limitControl(file, 0).put("level", 0)), invalid),
                Arguments.of("level 10", change(file -> limitControl(file, 3).put("level", 10)), invalid),
                Arguments.of(
                        "a blank name", change(file -> limitControl(file, 2).put("name", " ")), invalid),
                Arguments.of("no lot", change(file -> limitControl(file, 2).remove("lot")), invalid),
                Arguments.of(
                        "a limit on the minimum",
                        change(file -> limitControl(file, 0).put("below", 0)),
                        ConfigFileReader.LIMIT_OUTSIDE_PLAUSIBLE_RANGE + ELISA + ", level 1."),
                Arguments.of(
                        "a limit on the maximum",
                        change(file -> limitControl(file, 3).put("above", 4)),
                        ConfigFileReader.LIMIT_OUTSIDE_PLAUSIBLE_RANGE + ELISA + ", level 4."),
                Arguments.of(
                        "a limit outside the range",
                        change(file -> limitControl(file, 3).put("above", new BigDecimal("4.500"))),
                        ConfigFileReader.LIMIT_OUTSIDE_PLAUSIBLE_RANGE + ELISA + ", level 4."),
                Arguments.of(
                        "a limit below zero",
                        change(file -> limitControl(file, 1).put("below", new BigDecimal("-0.170"))),
                        ConfigFileReader.LIMIT_OUTSIDE_PLAUSIBLE_RANGE + ELISA + ", level 2."),
                Arguments.of(
                        "too many decimals",
                        change(file -> limitControl(file, 0).put("below", new BigDecimal("0.1505"))),
                        ConfigFileReader.LIMIT_TOO_MANY_DECIMALS + ELISA + ", level 1."),
                Arguments.of(
                        "an unknown key on a control",
                        change(file -> limitControl(file, 0).put("unit", "OD")),
                        ConfigFileReader.LIMIT_CONTROL_UNKNOWN_KEY + ELISA + "."),
                Arguments.of(
                        "an unknown key on the entry",
                        change(file -> qcEntry(file, 3).putArray("rules").add("1-3s")),
                        shape),
                Arguments.of(
                        "kit controls beside the limit controls",
                        change(file -> qcEntry(file, 3)
                                .putArray("kitControls")
                                .addObject()
                                .put("name", "Positive control")
                                .put("expected", "POSITIVE")),
                        shape),
                Arguments.of(
                        "no limit controls", change(file -> qcEntry(file, 3).putArray("limitControls")), shape));
    }

    private static java.util.function.Consumer<ObjectNode> change(java.util.function.Consumer<ObjectNode> change) {
        return change;
    }

    private static ObjectNode limitControl(ObjectNode departmentFile, int index) {
        return (ObjectNode) qcEntry(departmentFile, 3).get("limitControls").get(index);
    }

    @Test
    void limitControlsOnANumericTestFail() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/haem-chem.json",
                        file -> qcEntry(file, 2)
                                .putArray("limitControls")
                                .addObject()
                                .put("level", 1)
                                .put("name", "Low control")
                                .put("lot", "GLU-L1-2611")
                                .put("below", new BigDecimal("6.0")));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ConfigFileReader.LIMIT_ON_NUMERIC_TEST + "department haem-chem, test glucose.");
    }

    @ParameterizedTest(name = "value field without {0}")
    @org.junit.jupiter.params.provider.ValueSource(strings = {"x-unit", "x-decimals", "minimum", "maximum"})
    void limitControlsNeedAValueFieldWithUnitDecimalsAndRange(String keyword) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "forms/serology/hiv_elisa.v1.schema.json",
                        schema -> ((ObjectNode) schema.get("properties").get("od_value")).remove(keyword));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ConfigFileReader.LIMIT_WITHOUT_VALUE_FIELD + ELISA + ".");
    }

    @Test
    void limitControlsOnAQualitativeTestWithoutAValueFieldFail() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit("departments/serology.json", file -> {
            ObjectNode hivRapid = qcEntry(file, 1);
            hivRapid.remove("kitControls");
            hivRapid.set("limitControls", qcEntry(file, 3).get("limitControls").deepCopy());
        });

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ConfigFileReader.LIMIT_WITHOUT_VALUE_FIELD + "department serology, test hiv_rapid.");
    }

    // ---- QC plausible range (S2.16, D69) ----

    @Test
    void thePlausibleRangeIsTheValueFieldsMinimumAndMaximum() {
        ConfigFiles files = readClasspath();

        assertThat(test(files, "haem-chem", "glucose").current().plausibleRange())
                .isEqualTo(range("0.5", "60.0"));
        assertThat(test(files, "haem-chem", "haemoglobin").current().plausibleRange())
                .isEqualTo(range("1.0", "25.0"));
        assertThat(test(files, "haem-chem", "wbc").current().plausibleRange()).isEqualTo(range("0.0", "500.0"));
        assertThat(test(files, "haem-chem", "creatinine").current().plausibleRange())
                .isEqualTo(range("0.10", "35.00"));
    }

    @Test
    void aTestWithNoNumericValueFieldHasNoPlausibleRange() {
        ConfigFiles files = readClasspath();

        assertThat(test(files, "serology", "hiv_rapid").valueField()).isNull();
        assertThat(test(files, "serology", "hiv_rapid").current().plausibleRange())
                .isNull();
        assertThat(test(files, "micro", "culture").current().plausibleRange()).isNull();
    }

    @ParameterizedTest(name = "without {0}")
    @org.junit.jupiter.params.provider.ValueSource(strings = {"minimum", "maximum"})
    void aNumericQcTestWhoseCurrentFormLacksABoundFails(String keyword) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addVersion(
                        "haem-chem",
                        "glucose",
                        2,
                        schema -> ConfigTree.valueField(schema).remove(keyword))
                .reference("haem-chem", "glucose", 2);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ConfigFileReader.QC_WITHOUT_PLAUSIBLE_RANGE + "department haem-chem, test glucose.");
    }

    @Test
    void aValueFieldWhoseMinimumIsAboveItsMaximumFails() {
        // Without reference or critical ranges, so the range consistency check (which would also object) has no limit.
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addVersion(
                        "haem-chem",
                        "glucose",
                        2,
                        schema -> ConfigTree.valueField(schema)
                                .put("minimum", new BigDecimal("70.0"))
                                .put("maximum", new BigDecimal("60.0"))
                                .remove(List.of("x-reference-range", "x-critical-range")))
                .reference("haem-chem", "glucose", 2);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("The value field's minimum is above its maximum: department haem-chem, test glucose,"
                        + " version 2.");
    }

    @Test
    void aNumericTestWithoutQcNeedsNoPlausibleRange() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addVersion(
                        "haem-chem",
                        "glucose",
                        2,
                        schema -> ConfigTree.valueField(schema).remove("maximum"))
                .reference("haem-chem", "glucose", 2)
                .edit(
                        "departments/haem-chem.json",
                        file -> ((tools.jackson.databind.node.ArrayNode)
                                        file.get("qc").get("tests"))
                                .remove(2));

        TestFile glucose = test(read(tree), "haem-chem", "glucose");

        assertThat(glucose.current().plausibleRange()).isNull();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("lotsOutsideThePlausibleRange")
    void aLotWhoseTargetMeanPlusOrMinusTenSdLeavesThePlausibleRangeFails(
            String name, int level, String mean, String sd) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit("departments/haem-chem.json", file -> {
            ObjectNode changed = (ObjectNode) qcEntry(file, 2).get("levels").get(level - 1);
            changed.put("mean", new BigDecimal(mean));
            changed.put("sd", new BigDecimal(sd));
        });

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ConfigFileReader.QC_TARGETS_OUTSIDE_PLAUSIBLE_RANGE + "department haem-chem, test glucose,"
                        + " level " + level + ".");
    }

    static Stream<Arguments> lotsOutsideThePlausibleRange() {
        // Glucose's plausible range is 0.5-60.0 mmol/L.
        return Stream.of(
                Arguments.of("below the minimum: 5.0 - 10 x 0.451", 1, "5.0", "0.451"),
                Arguments.of("above the maximum: 55.0 + 10 x 0.51", 2, "55.0", "0.51"),
                Arguments.of("a mean outside the range", 2, "61.0", "0.4"));
    }

    @Test
    void aLotWhoseTargetMeanPlusOrMinusTenSdReachesABoundExactlyIsAccepted() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit("departments/haem-chem.json", file -> {
            ObjectNode level1 = (ObjectNode) qcEntry(file, 2).get("levels").get(0);
            level1.put("sd", new BigDecimal("0.45")); // 5.0 - 4.5 = 0.5, the minimum
            ObjectNode level2 = (ObjectNode) qcEntry(file, 2).get("levels").get(1);
            level2.put("mean", new BigDecimal("55.0"));
            level2.put("sd", new BigDecimal("0.5")); // 55.0 + 5.0 = 60.0, the maximum
        });

        assertThat(read(tree).department("haem-chem").orElseThrow().qc().get(2).levels())
                .extracting(ConfigFiles.QcLevelFile::sd)
                .containsExactly(new BigDecimal("0.45"), new BigDecimal("0.5"));
    }

    @Test
    void everyConfiguredLotFitsWithAWideMargin() {
        // The tightest margin of the real configuration is about 20 SD (plan S2.16): far more than the 10 required.
        ConfigFiles files = readClasspath();
        for (ConfigFiles.DepartmentFile department : files.departments()) {
            for (ConfigFiles.QcTestFile qc : department.qc()) {
                NumericRanges.Range range =
                        department.test(qc.test()).orElseThrow().current().plausibleRange();
                for (ConfigFiles.QcLevelFile level : qc.levels()) {
                    BigDecimal margin = level.mean()
                            .subtract(range.low())
                            .min(range.high().subtract(level.mean()))
                            .divide(level.sd(), java.math.MathContext.DECIMAL64);
                    assertThat(margin)
                            .as("%s level %d", qc.test(), level.level())
                            .isGreaterThan(new BigDecimal("19"));
                }
            }
        }
    }

    // ---- QC section fails closed (S1.10 review) ----

    @Test
    void anUnknownKeyInTheQcSectionFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("departments/haem-chem.json", file -> ((ObjectNode) file.get("qc")).put("notes", "x"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("The QC section has an unknown key: departments/haem-chem.json.");
    }

    @Test
    void anUnknownKeyInANumericQcEntryFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("departments/haem-chem.json", file -> qcEntry(file, 2).put("westgard", true));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("A QC entry has an unknown key: department haem-chem, test glucose.");
    }

    @Test
    void rulesOrAFrequencyOnAKitControlEntryFail() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/serology.json",
                        file -> qcEntry(file, 0).putArray("rules").add("1-2s"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("A QC entry has an unknown key: department serology, test dengue_igm.");
    }

    @Test
    void anUnknownKeyInAControlLevelFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/haem-chem.json",
                        file -> ((ObjectNode) qcEntry(file, 2).get("levels").get(0)).put("cv", 3.0));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("A QC control level has an unknown key: department haem-chem, test glucose.");
    }

    @Test
    void anUnknownKeyInAKitControlFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/serology.json",
                        file -> ((ObjectNode)
                                        qcEntry(file, 1).get("kitControls").get(0))
                                .put("lot", "K-1"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("A kit control has an unknown key: department serology, test hiv_rapid.");
    }

    @ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.ValueSource(strings = {"mg/dL", "", "MMOL/L"})
    void aControlLevelInAnotherUnitThanTheTestFails(String unit) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/haem-chem.json",
                        file -> ((ObjectNode) qcEntry(file, 2).get("levels").get(1)).put("unit", unit));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("A QC control level's unit must be the test's unit: department haem-chem, test glucose.");
    }

    @Test
    void aControlLevelWithoutAUnitIsInTheTestsUnit() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/haem-chem.json",
                        file -> ((ObjectNode) qcEntry(file, 2).get("levels").get(1)).remove("unit"));

        assertThat(read(tree).department("haem-chem").orElseThrow().qc().get(2).levels())
                .hasSize(2);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("brokenRules")
    void rulesOutsideTheSixWestgardCodesFail(String name, java.util.function.Consumer<ObjectNode> change) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("departments/haem-chem.json", file -> change.accept(qcEntry(file, 0)));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("QC rules must be distinct codes out of 1-2s, 1-3s, 2-2s, R-4s, 4-1s and 10x: department"
                        + " haem-chem, test haemoglobin.");
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> brokenRules() {
        return Stream.of(
                arguments("unknown code", entry -> entry.putArray("rules").add("1-4s")),
                arguments("lower-case R-4s", entry -> entry.putArray("rules").add("r-4s")),
                arguments(
                        "duplicate",
                        entry -> entry.putArray("rules").add("1-3s").add("1-3s")),
                arguments("not an array", entry -> entry.put("rules", "1-3s")),
                arguments("not strings", entry -> entry.putArray("rules").add(13)));
    }

    @Test
    void aFrequencyOtherThanDailyFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("departments/haem-chem.json", file -> qcEntry(file, 0).put("frequency", "weekly"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("QC frequency must be \"daily\": department haem-chem, test haemoglobin.");
    }

    // ---- dashboard section (S2.5: the dashboard endpoint reads it) ----

    @Test
    void readsTheDashboardSectionOfBothDepartmentsInFileOrder() {
        ConfigFiles files = readClasspath();

        Dashboard serology = files.department("serology").orElseThrow().dashboard();
        assertThat(serology.kpis())
                .extracting(Kpi::metric)
                .containsExactly(
                        "results.volume",
                        "results.volume",
                        "results.positivity_rate",
                        "results.tat_median",
                        "qc.status");
        // S2.15 (D60): the dengue figures are dengue IgM.
        assertThat(serology.kpis().get(1))
                .isEqualTo(new Kpi("results.volume", "Dengue IgM tests", "dengue_igm", true, false));
        assertThat(serology.kpis().get(2))
                .isEqualTo(new Kpi("results.positivity_rate", "Dengue IgM positivity", "dengue_igm", true, true));
        assertThat(serology.kpis().get(4)).isEqualTo(new Kpi("qc.status", "QC status", null, false, false));
        assertThat(serology.charts().get(0))
                .isEqualTo(new Chart(
                        "line",
                        "results.positivity_rate",
                        "Dengue IgM positivity by week",
                        "dengue_igm",
                        "week",
                        true));
        assertThat(serology.charts().get(1))
                .isEqualTo(new Chart(
                        "bar", "results.volume", "Dengue IgM tests by region", "dengue_igm", "region", false));
        Dashboard haemChem = files.department("haem-chem").orElseThrow().dashboard();
        assertThat(haemChem.kpis()).hasSize(5);
        assertThat(haemChem.charts()).extracting(Chart::groupBy).containsExactly("day", "test", "week", "test");
    }

    @Test
    void aDepartmentFileWithoutADashboardHasAnEmptyDashboard() {
        ConfigTree tree =
                ConfigTree.copyOfRealConfig(temp).edit("departments/serology.json", file -> file.remove("dashboard"));

        assertThat(read(tree).department("serology").orElseThrow().dashboard()).isEqualTo(Dashboard.EMPTY);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("brokenDashboards")
    void anInvalidDashboardFails(String name, java.util.function.Consumer<ObjectNode> change, String message) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("departments/haem-chem.json", file -> change.accept((ObjectNode) file.get("dashboard")));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(message + ": departments/haem-chem.json.");
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> brokenDashboards() {
        String unknownMetric = "A dashboard entry names an unknown metric";
        return Stream.of(
                dashboardCase(
                        "the retired pooled qc.cv",
                        dashboard -> kpi(dashboard, 0).put("metric", "qc.cv"),
                        unknownMetric),
                dashboardCase(
                        "an unknown metric on a chart",
                        dashboard -> chart(dashboard, 0).put("metric", "results.median_age"),
                        unknownMetric),
                dashboardCase(
                        "SQL instead of a metric name",
                        dashboard -> kpi(dashboard, 0).put("metric", "SELECT count(*) FROM result"),
                        unknownMetric),
                dashboardCase(
                        "a test of another department",
                        dashboard -> kpi(dashboard, 0).put("test", "dengue_ns1"),
                        "A dashboard entry must name a test of the department file"),
                dashboardCase(
                        "an unknown KPI key",
                        dashboard -> kpi(dashboard, 0).put("sql", "x"),
                        "A dashboard KPI has an unknown key"),
                dashboardCase(
                        "an unknown chart key",
                        dashboard -> chart(dashboard, 0).put("lot", "GLU-L1-2611"),
                        "A dashboard chart has an unknown key"),
                dashboardCase(
                        "a comparison other than previous",
                        dashboard -> kpi(dashboard, 0).put("compare", "last-year"),
                        "A dashboard KPI compare must be \"previous\""),
                dashboardCase(
                        "an unknown grouping",
                        dashboard -> chart(dashboard, 0).put("groupBy", "month"),
                        "A dashboard chart groupBy must be day, week, region or test"),
                dashboardCase(
                        "a pie chart",
                        dashboard -> chart(dashboard, 0).put("type", "pie"),
                        "A dashboard chart type must be \"line\" or \"bar\""),
                dashboardCase(
                        "ci as text",
                        dashboard -> chart(dashboard, 0).put("ci", "yes"),
                        "A dashboard entry's ci must be true or false"),
                dashboardCase(
                        "an unknown section key",
                        dashboard -> dashboard.put("filters", "x"),
                        "The dashboard section must be an object with \"kpis\" and \"charts\" arrays only"),
                dashboardCase(
                        "kpis not an array",
                        dashboard -> dashboard.put("kpis", "x"),
                        "The dashboard's \"kpis\" must be an array"),
                // S2.5 review: what each metric can do is checked at startup, not at the first dashboard request.
                dashboardCase(
                        "a QC status KPI compared with the previous period",
                        dashboard -> kpi(dashboard, 4).put("compare", "previous"),
                        COMPARE_UNSUPPORTED),
                dashboardCase(
                        "a QC precision KPI compared with the previous period",
                        dashboard ->
                                kpi(dashboard, 4).put("metric", "qc.precision").put("compare", "previous"),
                        COMPARE_UNSUPPORTED),
                dashboardCase(
                        "QC violations grouped by region",
                        dashboard -> chart(dashboard, 3).put("groupBy", "region"),
                        GROUPING_UNSUPPORTED),
                dashboardCase(
                        "QC status grouped by region",
                        dashboard ->
                                chart(dashboard, 3).put("metric", "qc.status").put("groupBy", "region"),
                        GROUPING_UNSUPPORTED),
                dashboardCase(
                        "QC precision grouped by test",
                        dashboard -> chart(dashboard, 3).put("metric", "qc.precision"),
                        GROUPING_UNSUPPORTED),
                dashboardCase(
                        "QC precision grouped by day",
                        dashboard -> chart(dashboard, 0).put("metric", "qc.precision"),
                        GROUPING_UNSUPPORTED));
    }

    static final String COMPARE_UNSUPPORTED =
            "A dashboard KPI compares a metric that has no previous-period comparison (results.* only)";

    static final String GROUPING_UNSUPPORTED = "A dashboard chart groups a metric in a way it does not support"
            + " (QC metrics by day, week or test; qc.precision not at all)";

    /** The capabilities the reader checks are the analytics catalogue's own (one definition, no drift). */
    @Test
    void everyMetricGroupingAndComparisonTheVocabularyAllowsIsAcceptedAndNoOther() {
        for (String metric : gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.METRICS) {
            boolean results = metric.startsWith("results.");
            boolean amr = metric.startsWith("amr.");
            assertThat(gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.isAmr(metric))
                    .as(metric)
                    .isEqualTo(amr);
            assertThat(gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.supportsComparison(metric))
                    .as(metric)
                    .isEqualTo(results);
            for (String groupBy : gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.GROUP_BY) {
                // AMR metrics are never charted from a dashboard file (S3b.9a).
                boolean expected = results || (!amr && !metric.equals("qc.precision") && !groupBy.equals("region"));
                assertThat(gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.supportsGrouping(metric, groupBy))
                        .as("%s by %s", metric, groupBy)
                        .isEqualTo(expected);
            }
        }
    }

    // ---- the AMR dashboard (S3b.9a) ----

    @Test
    void readsMicrobiologysAmrKpiRow() {
        Dashboard micro = readClasspath().department("micro").orElseThrow().dashboard();

        assertThat(micro.amr()).isTrue();
        assertThat(micro.charts()).isEmpty();
        assertThat(micro.kpis())
                .containsExactly(
                        new Kpi("amr.cultures", "Cultures", null, false, false, null),
                        new Kpi("amr.positivity", "Culture positivity", null, false, true, null),
                        new Kpi("amr.positivity", "Blood-culture positivity", null, false, true, "BLOOD"),
                        new Kpi("amr.contamination", "Blood-culture contamination", null, false, true, null),
                        new Kpi(
                                "amr.priority_resistance",
                                "Priority resistance, share of screened isolates",
                                null,
                                false,
                                true,
                                null));
        assertThat(readClasspath()
                        .department("serology")
                        .orElseThrow()
                        .dashboard()
                        .amr())
                .isFalse();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("brokenAmrDashboards")
    void anInvalidAmrDashboardFails(String name, java.util.function.Consumer<ObjectNode> change, String message) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("departments/micro.json", file -> change.accept((ObjectNode) file.get("dashboard")));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(message + "departments/micro.json.");
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> brokenAmrDashboards() {
        return Stream.of(
                amrCase(
                        "an AMR chart",
                        dashboard -> ((tools.jackson.databind.node.ArrayNode) dashboard.get("charts"))
                                .addObject()
                                .put("type", "bar")
                                .put("metric", "amr.top_organisms")
                                .put("title", "Top organisms")
                                .put("groupBy", "organism"),
                        ConfigFileReader.AMR_CHART),
                amrCase(
                        "a results KPI next to the AMR KPIs",
                        dashboard -> kpi(dashboard, 0).put("metric", "results.volume"),
                        ConfigFileReader.AMR_MIXED),
                amrCase(
                        "a results chart next to the AMR KPIs",
                        dashboard -> ((tools.jackson.databind.node.ArrayNode) dashboard.get("charts"))
                                .addObject()
                                .put("type", "line")
                                .put("metric", "results.volume")
                                .put("title", "Cultures by week")
                                .put("groupBy", "week"),
                        ConfigFileReader.AMR_MIXED),
                amrCase(
                        "an AMR KPI naming a test",
                        dashboard -> kpi(dashboard, 0).put("test", "culture"),
                        ConfigFileReader.AMR_TEST),
                amrCase(
                        "an AMR KPI compared with the previous period",
                        dashboard -> kpi(dashboard, 0).put("compare", "previous"),
                        ConfigFileReader.COMPARE_UNSUPPORTED),
                amrCase(
                        "a specimen on contamination",
                        dashboard ->
                                amrKpi(dashboard, "amr.contamination", null).put("specimen", "BLOOD"),
                        ConfigFileReader.SPECIMEN_UNSUPPORTED),
                amrCase(
                        "a specimen on priority resistance",
                        dashboard -> amrKpi(dashboard, "amr.priority_resistance", null)
                                .put("specimen", "URINE"),
                        ConfigFileReader.SPECIMEN_UNSUPPORTED),
                amrCase(
                        "an unknown specimen group",
                        dashboard ->
                                amrKpi(dashboard, "amr.positivity", "BLOOD").put("specimen", "CSF"),
                        ConfigFileReader.SPECIMEN_UNKNOWN),
                amrCase(
                        "a lower-case specimen group",
                        dashboard ->
                                amrKpi(dashboard, "amr.positivity", "BLOOD").put("specimen", "blood"),
                        ConfigFileReader.SPECIMEN_UNKNOWN),
                amrCase(
                        "a specimen that is not text",
                        dashboard ->
                                amrKpi(dashboard, "amr.positivity", "BLOOD").put("specimen", 1),
                        ConfigFileReader.SPECIMEN_UNKNOWN),
                amrCase(
                        "an unknown AMR metric",
                        dashboard -> kpi(dashboard, 0).put("metric", "amr.antibiogram"),
                        "A dashboard entry names an unknown metric: "));
    }

    private static org.junit.jupiter.params.provider.Arguments amrCase(
            String name, java.util.function.Consumer<ObjectNode> change, String message) {
        return org.junit.jupiter.params.provider.Arguments.of(name, change, message);
    }

    /** A specimen group is for AMR KPIs only. */
    @Test
    void aSpecimenOnAResultsKpiFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/serology.json",
                        file -> kpi((ObjectNode) file.get("dashboard"), 0).put("specimen", "BLOOD"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ConfigFileReader.SPECIMEN_UNSUPPORTED + "departments/serology.json.");
    }

    /** An AMR KPI in a department without an isolates test (Serology) stops startup. */
    @Test
    void anAmrKpiInADepartmentWithoutIsolatesFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit("departments/serology.json", file -> {
            ObjectNode dashboard = (ObjectNode) file.get("dashboard");
            dashboard.putArray("charts");
            tools.jackson.databind.node.ArrayNode kpis = dashboard.putArray("kpis");
            kpis.addObject().put("metric", "amr.cultures").put("label", "Cultures");
        });

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ConfigFileReader.AMR_WITHOUT_ISOLATES + "departments/serology.json.");
    }

    @Test
    void aBlankKpiLabelFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/haem-chem.json",
                        file -> kpi((ObjectNode) file.get("dashboard"), 1).put("label", " "));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("\"label\" is missing or empty: departments/haem-chem.json.");
    }

    private static ObjectNode kpi(ObjectNode dashboard, int index) {
        return (ObjectNode) dashboard.get("kpis").get(index);
    }

    /**
     * The one Microbiology KPI with {@code metric} and {@code specimen} (S3b.15: {@code micro.json} lists
     * {@code amr.positivity} twice, so a position no longer names one KPI).
     */
    private static ObjectNode amrKpi(ObjectNode dashboard, String metric, String specimen) {
        return (ObjectNode) gy.gov.moh.nphrl.labplatform.AmrKpiLookup.kpi(dashboard.get("kpis"), metric, specimen);
    }

    private static ObjectNode chart(ObjectNode dashboard, int index) {
        return (ObjectNode) dashboard.get("charts").get(index);
    }

    private static org.junit.jupiter.params.provider.Arguments dashboardCase(
            String name, java.util.function.Consumer<ObjectNode> change, String message) {
        return org.junit.jupiter.params.provider.Arguments.of(name, change, message);
    }

    // ---- every number of a parsed file within the reader's bounds (plan M2.16; deferred item 51) ----

    /**
     * Where a number is planted: the file, the object that holds it, its member, and the end of its JSON Pointer. Two
     * kinds of place have no acceptance case, because the file's other rules refuse the boundary after the walk (the
     * plan's "where the file's other rules allow it"):
     *
     * <ul>
     *   <li>a member that does not exist in the real file ({@code exclusiveMinimum}, {@code exclusiveMaximum}): the
     *       schema convention refuses the new keyword;
     *   <li>a limit control's {@code below} and {@code above}: a limit may have at most the value field's
     *       {@code x-decimals} decimals, at most 6 ({@code LIMIT_TOO_MANY_DECIMALS}), and the boundary has 50.
     * </ul>
     */
    record NumberPlace(
            String name,
            String file,
            java.util.function.Function<ObjectNode, ObjectNode> holder,
            String member,
            String pointerEnd,
            boolean acceptable) {

        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<NumberPlace> numberPlaces() {
        String glucose = "forms/haem-chem/glucose.v1.schema.json";
        return Stream.of(
                new NumberPlace(
                        "a reference range",
                        glucose,
                        schema -> (ObjectNode) ConfigTree.valueField(schema).get("x-reference-range"),
                        "high",
                        "/x-reference-range/high",
                        true),
                new NumberPlace(
                        "a critical range",
                        glucose,
                        schema -> (ObjectNode) ConfigTree.valueField(schema).get("x-critical-range"),
                        "high",
                        "/x-critical-range/high",
                        true),
                new NumberPlace(
                        "a sex-specific range",
                        "forms/haem-chem/haemoglobin.v1.schema.json",
                        schema -> (ObjectNode) ConfigTree.valueField(schema)
                                .get("x-reference-range")
                                .get("bySex")
                                .get("F"),
                        "high",
                        "/x-reference-range/bySex/F/high",
                        true),
                new NumberPlace(
                        "exclusiveMinimum",
                        glucose,
                        ConfigTree::valueField,
                        "exclusiveMinimum",
                        "/exclusiveMinimum",
                        false),
                new NumberPlace(
                        "exclusiveMaximum",
                        glucose,
                        ConfigTree::valueField,
                        "exclusiveMaximum",
                        "/exclusiveMaximum",
                        false),
                new NumberPlace(
                        "a QC mean", "departments/haem-chem.json", file -> numericLevel(file), "mean", "/mean", true),
                new NumberPlace("a QC sd", "departments/haem-chem.json", file -> numericLevel(file), "sd", "/sd", true),
                new NumberPlace(
                        "a limit control's below",
                        "departments/serology.json",
                        file -> limitControl(file, "below"),
                        "below",
                        "/below",
                        false),
                new NumberPlace(
                        "a limit control's above",
                        "departments/serology.json",
                        file -> limitControl(file, "above"),
                        "above",
                        "/above",
                        false));
    }

    /** The first control level of the first numeric QC entry of a department file. */
    private static ObjectNode numericLevel(ObjectNode file) {
        for (JsonNode entry : file.get("qc").get("tests")) {
            if (entry.path("levels").size() > 0) {
                return (ObjectNode) entry.get("levels").get(0);
            }
        }
        throw new AssertionError("no numeric QC entry");
    }

    /** The first limit control of a department file that has {@code side} ({@code below} or {@code above}). */
    private static ObjectNode limitControl(ObjectNode file, String side) {
        for (JsonNode entry : file.get("qc").get("tests")) {
            for (JsonNode control : entry.path("limitControls")) {
                if (control.has(side)) {
                    return (ObjectNode) control;
                }
            }
        }
        throw new AssertionError("no limit control with " + side);
    }

    static Stream<NumberPlace> acceptablePlaces() {
        return numberPlaces().filter(NumberPlace::acceptable);
    }

    private ConfigTree planted(NumberPlace place, BigDecimal number) {
        return ConfigTree.copyOfRealConfig(newTemp())
                .edit(place.file(), file -> place.holder().apply(file).put(place.member(), number));
    }

    /**
     * Beyond the scale bound only ({@code 1e-51}: one significant digit, no integer digit): refused by the walk, with
     * the file and the node's JSON Pointer in the text and not the number. Only these cases tell the scale bound
     * apart (round 2, finding 6).
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("numberPlaces")
    void aNumberBeyondTheScaleBoundIsRefusedByItsPlace(NumberPlace place) {
        ConfigTree tree = planted(place, new BigDecimal("1e-51"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageStartingWith(ConfigFileReader.NUMBER_OUT_OF_BOUNDS + ": ")
                .hasMessageContaining(Path.of(place.file()).getFileName().toString())
                .hasMessageEndingWith(place.pointerEnd() + ".")
                .satisfies(refusal ->
                        assertThat(refusal.getMessage()).doesNotContain("E-51").doesNotContain("e-51"));
    }

    /** 31 digits before the point: refused by the walk, the number not in the text. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("numberPlaces")
    void aNumberWithThirtyOneIntegerDigitsIsRefusedByItsPlace(NumberPlace place) {
        ConfigTree tree = planted(place, new BigDecimal("9".repeat(31)));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageStartingWith(ConfigFileReader.NUMBER_OUT_OF_BOUNDS + ": ")
                .hasMessageEndingWith(place.pointerEnd() + ".")
                .satisfies(refusal -> assertThat(refusal.getMessage()).doesNotContain("9999"));
    }

    /**
     * At the scale boundary (50 digits after the point) every place whose file's other rules allow it is accepted:
     * the real value plus {@code 1e-50}, so the ranges stay consistent. The integer-digit boundary (30 digits before
     * the point) is accepted in {@code JsonRequestReaderTest}; no range of the real files allows 30 integer digits.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("acceptablePlaces")
    void aNumberAtTheScaleBoundaryIsAccepted(NumberPlace place) {
        BigDecimal[] boundary = new BigDecimal[1];
        ConfigTree tree = ConfigTree.copyOfRealConfig(newTemp()).edit(place.file(), file -> {
            ObjectNode holder = place.holder().apply(file);
            boundary[0] = holder.get(place.member()).decimalValue().add(new BigDecimal("1e-50"));
            holder.put(place.member(), boundary[0]);
        });

        assertThat(boundary[0].scale()).isEqualTo(50);
        assertThat(read(tree)).isNotNull();
    }
}
