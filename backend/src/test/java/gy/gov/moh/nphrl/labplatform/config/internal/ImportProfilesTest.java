package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.ImportProfiles;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.Availability;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.Column;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.ColumnType;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.ImportProfile;
import gy.gov.moh.nphrl.labplatform.config.internal.ImportProfileReader.ProfileFile;
import gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The import profiles (main-application plan 5c (a), S5.4), without a database: the shipped files, the loader's rules
 * with one bad file each, and the lookup. The shipped headers are compared with two independent derivations: the
 * projection of the test's current form (the loader's own rule) and the corpus's template headers of S5.2
 * ({@link SyntheticFiles#header}, written out there).
 */
class ImportProfilesTest {

    private static final List<String> OFFERED = List.of(
            "haem-chem/creatinine",
            "haem-chem/glucose",
            "haem-chem/haemoglobin",
            "haem-chem/wbc",
            "serology/dengue_igm",
            "serology/hiv_elisa",
            "serology/hiv_rapid",
            "serology/syphilis_rpr");

    @TempDir
    Path temp;

    // ---- the shipped profiles ----

    @Test
    void thereIsOneProfileForEveryOfferedTestAndNoneForARetiredTestOrTheCulture() {
        List<ProfileFile> profiles = read("classpath:config/");

        assertThat(profiles)
                .extracting(profile -> profile.departmentCode() + "/" + profile.testCode())
                .containsExactlyElementsOf(OFFERED);
        assertThat(profiles).allSatisfy(profile -> assertThat(profile.version()).isOne());
        assertThat(profiles).extracting(ProfileFile::testCode).doesNotContain("dengue_ns1", "hiv_screen", "culture");
    }

    @Test
    void eachProfileIsItsCurrentFormsProjectionFollowedByTheRequiredReleaseTime() {
        ConfigFiles config = config("classpath:config/");
        for (ProfileFile profile : read("classpath:config/")) {
            ConfigFiles.TestFile test = config.department(profile.departmentCode())
                    .flatMap(department -> department.test(profile.testCode()))
                    .orElseThrow();
            List<String> expected = new java.util.ArrayList<>();
            expected.add("accession_no");
            ImportProjections.of(test.current().schema(), test.isolatesField())
                    .fields()
                    .forEach(field -> expected.add(profile.testCode() + "." + field.name()));
            expected.add(profile.testCode() + ".released_at");

            assertThat(profile.formVersion()).as(profile.testCode()).isEqualTo(test.currentVersion());
            assertThat(headers(profile)).as(profile.testCode()).isEqualTo(expected);
            assertThat(headers(profile))
                    .as("the corpus's template header of %s (S5.2)", profile.testCode())
                    .isEqualTo(SyntheticFiles.header(profile.testCode()));
            Column released = profile.columns().getLast();
            assertThat(released.type()).isEqualTo(ColumnType.DATE_TIME);
            assertThat(released.required()).isTrue();
            assertThat(profile.columns().getFirst())
                    .isEqualTo(Column.of("accession_no", "accession_no", ColumnType.ACCESSION_NO, true));
        }
    }

    @Test
    void aColumnCarriesItsFieldsTypeRequiredFlagEnumAndPattern() {
        ProfileFile rpr = read("classpath:config/").stream()
                .filter(profile -> profile.testCode().equals("syphilis_rpr"))
                .findFirst()
                .orElseThrow();

        Column titre = rpr.columns().get(2);
        assertThat(titre.header()).isEqualTo("syphilis_rpr.titre");
        assertThat(titre.field()).isEqualTo("titre");
        assertThat(titre.type()).isEqualTo(ColumnType.ENUM);
        assertThat(titre.required()).isFalse();
        assertThat(titre.enumCodes()).containsExactly("1", "2", "4", "8", "16", "32", "64");
        assertThat(titre.enumLabels()).containsEntry("16", "1:16");
        Column kitLot = rpr.columns().get(3);
        assertThat(kitLot.type()).isEqualTo(ColumnType.CODE);
        assertThat(kitLot.pattern()).isEqualTo("^[A-Z0-9-]{3,20}$");
    }

    // ---- one bad file per loader rule ----

    @Test
    void aFileNameThatDoesNotMatchItsContentIsRefused() {
        refused(
                ImportProfileReader.FILE_NAME,
                tree -> move(tree, "haem-chem/glucose.v1.json", "haem-chem/glucose.json"));
        refused(
                ImportProfileReader.FILE_NAME,
                tree -> edit(tree, "haem-chem/glucose.v1.json", f -> f.put("version", 2)));
        refused(
                ImportProfileReader.FILE_NAME,
                tree -> edit(tree, "haem-chem/glucose.v1.json", f -> f.put("department", "serology")));
        refused(ImportProfileReader.FILE_NAME, tree -> copy(tree, "haem-chem/glucose.v1.json", "stray.json"));
    }

    @Test
    void anUnknownOrMissingKeyIsRefused() {
        refused(ImportProfileReader.SHAPE, tree -> edit(tree, "haem-chem/glucose.v1.json", f -> f.put("sheet", "x")));
        refused(ImportProfileReader.SHAPE, tree -> edit(tree, "haem-chem/glucose.v1.json", f -> f.remove("fileKind")));
        refused(
                ImportProfileReader.SHAPE,
                tree -> edit(
                        tree,
                        "haem-chem/glucose.v1.json",
                        f -> ((ObjectNode) f.get("columns").get(1)).put("synonym", "Glucose")));
        refused(
                ImportProfileReader.SHAPE,
                tree -> edit(
                        tree,
                        "haem-chem/glucose.v1.json",
                        f -> ((ObjectNode) f.get("columns").get(1)).put("required", "yes")));
    }

    @Test
    void aFileKindOtherThanCsvIsRefused() {
        refused(
                ImportProfileReader.FILE_KIND,
                tree -> edit(tree, "haem-chem/glucose.v1.json", f -> f.put("fileKind", "XLSX")));
    }

    @Test
    void aProfileOfAnUnknownTestARetiredTestOrTheCultureIsRefused() {
        refused(
                ImportProfileReader.UNKNOWN_TEST,
                tree -> renamedCopy(tree, "haem-chem/glucose.v1.json", "haem-chem/lactate.v1.json", "lactate"));
        refused(
                ImportProfileReader.RETIRED_TEST,
                tree -> renamedCopy(tree, "serology/hiv_rapid.v1.json", "serology/hiv_screen.v1.json", "hiv_screen"));
        refused(ImportProfileReader.NOT_IMPORTABLE, tree -> {
            Path micro = tree.path("imports/micro");
            Files.createDirectories(micro);
            ObjectNode culture = tree.read("imports/haem-chem/glucose.v1.json");
            culture.put("department", "micro").put("test", "culture").put("formVersion", 3);
            tree.write("imports/micro/culture.v1.json", culture);
        });
    }

    @Test
    void aProfileOfAnUnknownFormVersionOrMadeFromAnOlderFormVersionIsRefused() {
        refused(
                ImportProfileReader.FORM_VERSION,
                tree -> edit(tree, "haem-chem/glucose.v1.json", f -> f.put("formVersion", 9)));
        // Creatinine's current form is v2 (S3.13 U1); a newest profile made from v1 is not current.
        refused(
                ImportProfileReader.NOT_CURRENT,
                tree -> edit(tree, "haem-chem/creatinine.v1.json", f -> f.put("formVersion", 1)));
    }

    /** An older profile version made from an older form version is kept; the newest one is current. */
    @Test
    void anOlderProfileVersionOfAnOlderFormVersionIsKept() throws Exception {
        ConfigTree tree = ConfigTree.copyOfRealConfigWithImportProfiles(temp);
        ObjectNode older = tree.read("imports/haem-chem/creatinine.v1.json");
        tree.write("imports/haem-chem/creatinine.v1.json", older.deepCopy().put("formVersion", 1));
        tree.write("imports/haem-chem/creatinine.v2.json", older.put("version", 2));

        List<ProfileFile> profiles = read(tree.location());

        assertThat(profiles)
                .filteredOn(profile -> profile.testCode().equals("creatinine"))
                .extracting(profile -> profile.version() + "/" + profile.formVersion())
                .containsExactly("1/1", "2/2");
    }

    @Test
    void aProfileWithoutTheRequiredReleaseTimeIsRefused() {
        refused(
                ImportProfileReader.RELEASED_AT,
                tree -> edit(tree, "haem-chem/glucose.v1.json", f -> ((ArrayNode) f.get("columns")).remove(2)));
        refused(
                ImportProfileReader.RELEASED_AT,
                tree -> edit(
                        tree,
                        "haem-chem/glucose.v1.json",
                        f -> ((ObjectNode) f.get("columns").get(2)).put("required", false)));
        refused(
                ImportProfileReader.RELEASED_AT,
                tree -> edit(
                        tree,
                        "haem-chem/glucose.v1.json",
                        f -> ((ObjectNode) f.get("columns").get(2)).put("type", "DATE")));
    }

    /** A profile that drifts from its form in any way: renamed, reordered, retyped, re-flagged, an extra column. */
    @Test
    void aProfileThatDriftsFromItsFormIsRefused() {
        String file = "serology/dengue_igm.v1.json";
        refused(
                ImportProfileReader.COLUMNS,
                tree -> edit(tree, file, f -> ((ObjectNode) f.get("columns").get(2)).put("header", "dengue_igm.od")));
        refused(
                ImportProfileReader.COLUMNS,
                tree -> edit(tree, file, f -> {
                    ArrayNode columns = (ArrayNode) f.get("columns");
                    ObjectNode odValue = (ObjectNode) columns.remove(2);
                    columns.insert(3, odValue);
                }));
        refused(
                ImportProfileReader.COLUMNS,
                tree -> edit(tree, file, f -> ((ObjectNode) f.get("columns").get(2)).put("type", "INTEGER")));
        refused(
                ImportProfileReader.COLUMNS,
                tree -> edit(tree, file, f -> ((ObjectNode) f.get("columns").get(3)).put("required", false)));
        refused(
                ImportProfileReader.COLUMNS,
                tree -> edit(
                        tree,
                        file,
                        f -> ((ArrayNode) f.get("columns"))
                                .insert(
                                        4,
                                        ((ObjectNode) f.get("columns").get(3))
                                                .deepCopy()
                                                .put("header", "dengue_igm.comment"))));
        refused(
                ImportProfileReader.COLUMNS,
                tree -> edit(
                        tree, file, f -> ((ObjectNode) f.get("columns").get(0)).put("header", "Accession number")));
    }

    /**
     * Erratum 4, E109 (S5.10h): a form whose importable projection holds a field named {@code accession_no} or
     * {@code released_at} is refused at start, with a message that names the form and the field only. The fixture form
     * is otherwise loadable: the field is a plain number in the form and its layout, and the profile lists it in its
     * place, so without the refusal the profile would load with two columns under that name.
     */
    @Test
    void aFormFieldNamedLikeTheReadersOwnColumnsIsRefused() {
        for (String reserved : List.of("accession_no", "released_at")) {
            Path root;
            try {
                root = Files.createTempDirectory(temp, "reserved");
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            ConfigTree tree = ConfigTree.copyOfRealConfigWithImportProfiles(root);
            tree.edit(
                    "forms/haem-chem/glucose.v1.schema.json",
                    schema -> ((ObjectNode) schema.get("properties"))
                            .putObject(reserved)
                            .put("type", "number")
                            .put("title", "Test-only number (mmol/L)")
                            .put("description", "A fixture field.")
                            .put("minimum", 0)
                            .put("maximum", 10));
            tree.edit(
                    "forms/haem-chem/glucose.v1.ui.json",
                    ui -> ((ArrayNode) ui.get("layout").get(0).get("fields")).add(reserved));
            edit(
                    tree,
                    "haem-chem/glucose.v1.json",
                    f -> ((ArrayNode) f.get("columns"))
                            .insert(
                                    2,
                                    ((ObjectNode) f.get("columns").get(1))
                                            .deepCopy()
                                            .put("header", "glucose." + reserved)
                                            .put("required", false)));

            assertThatThrownBy(() -> read(tree.location()))
                    .as(reserved)
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage(
                            ImportProfileReader.RESERVED_FIELD + "forms/haem-chem/glucose.v1, field " + reserved + ".");
        }
    }

    /**
     * The two trees of {@link ConfigTree} (the main session's condition on S5.4): the one that keeps the profiles holds
     * all eight and is the one this class's strict-loader tests use; the one that leaves them out (used by the
     * department and form tests, which change files the profiles check) holds none. So the strict loader is never
     * tested only on trees without profiles: this class names the variant without profiles exactly once, here.
     */
    @Test
    void theLoadersOwnTestsUseTheTreeThatKeepsTheProfiles() throws Exception {
        Path with = Files.createDirectories(temp.resolve("with"));
        Path without = Files.createDirectories(temp.resolve("without"));

        assertThat(read(ConfigTree.copyOfRealConfigWithImportProfiles(with).location()))
                .hasSize(8);
        ConfigTree plain = ConfigTree.copyOfRealConfig(without);
        assertThat(read(plain.location())).isEmpty();
        assertThat(plain.path(ImportProfileReader.FOLDER)).doesNotExist();

        String source = Files.readString(
                Path.of("src/test/java/gy/gov/moh/nphrl/labplatform/config/internal/ImportProfilesTest.java"));
        assertThat(occurrences(source, "ConfigTree." + "copyOfRealConfig("))
                .as("the tree without profiles, named only in this test")
                .isOne();
        assertThat(occurrences(source, "ConfigTree." + "copyOfRealConfigWithImportProfiles("))
                .as("the strict loader's trees keep the profiles")
                .isGreaterThanOrEqualTo(3);
    }

    private static int occurrences(String text, String token) {
        int count = 0;
        for (int at = text.indexOf(token); at >= 0; at = text.indexOf(token, at + 1)) {
            count++;
        }
        return count;
    }

    // ---- the lookup ----

    @Test
    void theLookupOffersTheCurrentProfileAndNamesARetiredTest() {
        ConfigFiles config = config("classpath:config/");
        ImportProfilesCatalog catalog = new ImportProfilesCatalog();
        Map<String, UUID> departments = new HashMap<>();
        Map<String, UUID> tests = new HashMap<>();
        config.departments().forEach(department -> {
            departments.put(department.code(), UUID.randomUUID());
            department.tests().forEach(test -> tests.put(department.code() + "/" + test.code(), UUID.randomUUID()));
        });
        assertThat(catalog.find("haem-chem", "glucose").availability())
                .as("nothing before the install")
                .isEqualTo(Availability.NOT_OFFERED);

        catalog.install(read("classpath:config/"), config, departments, tests);

        ImportProfiles.Lookup glucose = catalog.find("haem-chem", "glucose");
        assertThat(glucose.availability()).isEqualTo(Availability.OFFERED);
        ImportProfile profile = glucose.profile().orElseThrow();
        assertThat(profile.departmentId()).isEqualTo(departments.get("haem-chem"));
        assertThat(profile.testDefinitionId()).isEqualTo(tests.get("haem-chem/glucose"));
        assertThat(profile.headers()).containsExactly("accession_no", "glucose.value", "glucose.released_at");
        assertThat(catalog.find("serology", "dengue_ns1").availability()).isEqualTo(Availability.TEST_RETIRED);
        assertThat(catalog.find("serology", "hiv_screen").availability()).isEqualTo(Availability.TEST_RETIRED);
        assertThat(catalog.find("micro", "culture").availability()).isEqualTo(Availability.NOT_OFFERED);
        assertThat(catalog.find("serology", "glucose").availability())
                .as("another department's test")
                .isEqualTo(Availability.NOT_OFFERED);
        assertThat(catalog.find("haem-chem", "lactate").availability()).isEqualTo(Availability.NOT_OFFERED);
        assertThat(catalog.find(null, "glucose").availability()).isEqualTo(Availability.NOT_OFFERED);
        assertThat(catalog.all()).hasSize(8);
    }

    /**
     * Erratum 4 to section 5c, E93 New (1), point 1 (S5.10g): the id of every department the department files name,
     * whether or not a profile names it (Microbiology, today), as the configuration load resolved it; none for a code
     * the files do not name, and none before the install.
     */
    @Test
    void everyConfiguredDepartmentHasItsIdWithOrWithoutAProfile() {
        ConfigFiles config = config("classpath:config/");
        ImportProfilesCatalog catalog = new ImportProfilesCatalog();
        Map<String, UUID> departments = new HashMap<>();
        Map<String, UUID> tests = new HashMap<>();
        config.departments().forEach(department -> {
            departments.put(department.code(), UUID.randomUUID());
            department.tests().forEach(test -> tests.put(department.code() + "/" + test.code(), UUID.randomUUID()));
        });
        assertThat(catalog.departmentIdOf("haem-chem"))
                .as("nothing before the install")
                .isEmpty();

        catalog.install(read("classpath:config/"), config, departments, tests);

        assertThat(departments).containsKeys("haem-chem", "serology", "micro");
        assertThat(catalog.departmentIdOf("haem-chem")).contains(departments.get("haem-chem"));
        assertThat(catalog.departmentIdOf("serology")).contains(departments.get("serology"));
        assertThat(catalog.all()).noneMatch(profile -> profile.departmentCode().equals("micro"));
        assertThat(catalog.departmentIdOf("micro")).as("no profile names it").contains(departments.get("micro"));
        assertThat(catalog.departmentIdOf("no-such-department")).isEmpty();
        assertThat(catalog.departmentIdOf(null)).isEmpty();
    }

    // ---- helpers ----

    /** A copy of the real configuration with its profiles, changed by {@code change}, is refused by {@code rule}. */
    private void refused(String rule, TreeChange change) {
        Path root;
        try {
            root = Files.createTempDirectory(temp, "tree");
            ConfigTree tree = ConfigTree.copyOfRealConfigWithImportProfiles(root);
            change.apply(tree);
            assertThatThrownBy(() -> read(tree.location()))
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessageStartingWith(rule);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @FunctionalInterface
    private interface TreeChange {
        void apply(ConfigTree tree) throws java.io.IOException;
    }

    private static void edit(ConfigTree tree, String file, Consumer<ObjectNode> change) {
        tree.edit("imports/" + file, change);
    }

    private static void move(ConfigTree tree, String from, String to) throws java.io.IOException {
        Files.move(tree.path("imports/" + from), tree.path("imports/" + to));
    }

    private static void copy(ConfigTree tree, String from, String to) throws java.io.IOException {
        Files.copy(tree.path("imports/" + from), tree.path("imports/" + to));
    }

    private static void renamedCopy(ConfigTree tree, String from, String to, String test) {
        ObjectNode content = tree.read("imports/" + from);
        content.put("test", test);
        tree.write("imports/" + to, content);
    }

    private static List<String> headers(ProfileFile profile) {
        return profile.columns().stream().map(Column::header).toList();
    }

    private static ConfigFiles config(String location) {
        return new ConfigFileReader(new PathMatchingResourcePatternResolver(), location).read();
    }

    private static List<ProfileFile> read(String location) {
        return new ImportProfileReader(new PathMatchingResourcePatternResolver(), location).read(config(location));
    }
}
