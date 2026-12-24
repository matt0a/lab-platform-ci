package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.DepartmentFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.FacilityFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.TestFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The configuration half of plan step S3b.2, without a database: the Microbiology department file (restricted, the
 * culture test and the AMR dashboard of later steps, a facility required at registration), the optional
 * department flags
 * {@code hubPanel} and {@code facilityRequired}, and the facility list {@code facilities.json} with its startup checks
 * (duplicate code or name, bad region, unknown or missing keys, a missing file).
 */
class FacilityConfigTest {

    @TempDir
    Path temp;

    private static ConfigFiles readClasspath() {
        return new ConfigFileReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();
    }

    private static ConfigFiles read(ConfigTree tree) {
        return new ConfigFileReader(new PathMatchingResourcePatternResolver(), tree.location()).read();
    }

    // ---- the real configuration ----

    /**
     * Microbiology: restricted, a facility required, on the hub since S3b.10 (its AMR panel); the culture test (S3b.4),
     * no QC, and from S3b.9a the AMR dashboard (KPIs only).
     */
    @Test
    void microbiologyIsARestrictedDepartmentThatRequiresAFacility() {
        DepartmentFile micro = readClasspath().department("micro").orElseThrow();

        assertThat(micro.name()).isEqualTo("Microbiology");
        assertThat(micro.sensitivity()).isEqualTo(Sensitivity.STANDARD);
        assertThat(micro.restricted()).isTrue();
        assertThat(micro.hubPanel()).isTrue();
        assertThat(micro.facilityRequired()).isTrue();
        assertThat(micro.tests()).extracting(TestFile::code).containsExactly("culture");
        assertThat(micro.qc()).isEmpty();
        assertThat(micro.dashboard().amr()).isTrue();
        assertThat(micro.dashboard().kpis()).hasSize(5);
        assertThat(micro.dashboard().charts()).isEmpty();
    }

    /** S3b.2: the loader accepts a department with no tests, no QC and no dashboard. */
    @Test
    void aDepartmentWithNoTestsIsAccepted() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit("departments/micro.json", file -> {
            file.putArray("tests");
            file.remove("dashboard");
        });

        DepartmentFile micro = read(tree).department("micro").orElseThrow();

        assertThat(micro.tests()).isEmpty();
        assertThat(micro.qc()).isEmpty();
        assertThat(micro.dashboard().kpis()).isEmpty();
    }

    /** S3b.9a: AMR KPIs need a test with isolates in the same file. */
    @Test
    void anAmrDashboardWithoutACultureTestFails() {
        ConfigTree tree =
                ConfigTree.copyOfRealConfig(temp).edit("departments/micro.json", file -> file.putArray("tests"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ConfigFileReader.AMR_WITHOUT_ISOLATES + "departments/micro.json.");
    }

    @Test
    void haemChemAndSerologyStayOnTheHubAndDoNotRequireAFacility() {
        ConfigFiles files = readClasspath();

        for (String code : new String[] {"haem-chem", "serology"}) {
            DepartmentFile department = files.department(code).orElseThrow();
            assertThat(department.hubPanel()).as(code).isTrue();
            assertThat(department.facilityRequired()).as(code).isFalse();
        }
    }

    @Test
    void theIllustrativeFacilityListCoversEveryRegionAndIsActive() {
        ConfigFiles files = readClasspath();

        assertThat(files.facilities()).hasSize(10);
        assertThat(files.facilities())
                .contains(
                        new FacilityFile("NARH", "New Amsterdam Regional Hospital", 6, true),
                        new FacilityFile("GPH", "Georgetown Public Hospital", 4, true));
        assertThat(files.facilities())
                .extracting(FacilityFile::region)
                .containsExactlyInAnyOrder(4, 6, 1, 2, 3, 5, 7, 8, 9, 10);
        assertThat(files.facilities()).allMatch(FacilityFile::active);
    }

    @Test
    void theFacilityListIsMarkedIllustrative() throws IOException {
        String text = Files.readString(ConfigTree.SOURCE.resolve(ConfigFileReader.FACILITIES_FILE));

        assertThat(text).contains("\"x-illustrative\"").contains("Illustrative until the head of Microbiology");
    }

    /**
     * Since stage 6's M6.3 the facility list is release 1 of the kind facilities: the file needs its release header
     * (plan 5e (a)), read by {@code ReferenceReleaseReader} before the list's entries.
     */
    @Test
    void aFacilityListWithoutItsReleaseHeaderFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(ConfigFileReader.FACILITIES_FILE, file -> file.remove("x-release"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.headerMissing(ConfigFileReader.FACILITIES_FILE));
    }

    static Stream<Arguments> malformedFacilityHeaders() {
        return Stream.of(
                Arguments.of("not an object", (Consumer<ObjectNode>) file -> file.put("x-release", "release 1")),
                Arguments.of("a number that is text", (Consumer<ObjectNode>)
                        file -> ((ObjectNode) file.get("x-release")).put("number", "1")),
                Arguments.of("a missing note", (Consumer<ObjectNode>)
                        file -> ((ObjectNode) file.get("x-release")).remove("note")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("malformedFacilityHeaders")
    void aFacilityListWithAMalformedReleaseHeaderFails(String name, Consumer<ObjectNode> change) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit(ConfigFileReader.FACILITIES_FILE, change);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.headerShape(ConfigFileReader.FACILITIES_FILE));
    }

    // ---- department flags ----

    @Test
    void absentFlagsKeepADepartmentOnTheHubWithoutAFacility() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit("departments/micro.json", file -> {
            file.remove("hubPanel");
            file.remove("facilityRequired");
        });

        DepartmentFile micro = read(tree).department("micro").orElseThrow();

        assertThat(micro.hubPanel()).isTrue();
        assertThat(micro.facilityRequired()).isFalse();
    }

    /** S3b.10 switched Microbiology's panel on; an explicit {@code false} still leaves a department off the hub. */
    @Test
    void anExplicitFalseHubPanelIsRead() {
        ConfigTree tree =
                ConfigTree.copyOfRealConfig(temp).edit("departments/micro.json", file -> file.put("hubPanel", false));

        DepartmentFile micro = read(tree).department("micro").orElseThrow();

        assertThat(micro.hubPanel()).isFalse();
    }

    @ParameterizedTest(name = "{0} = {1}")
    @MethodSource("nonBooleanFlags")
    void aNonBooleanFlagFails(String field, String kind, Consumer<ObjectNode> change) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit("departments/micro.json", change);

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Department file field \"" + field + "\" must be true or false (a JSON boolean):"
                        + " departments/micro.json.");
    }

    static Stream<Arguments> nonBooleanFlags() {
        return Stream.of("hubPanel", "facilityRequired")
                .flatMap(field -> Stream.of(
                        Arguments.of(field, "null", (Consumer<ObjectNode>) file -> file.putNull(field)),
                        Arguments.of(field, "string", (Consumer<ObjectNode>) file -> file.put(field, "false")),
                        Arguments.of(field, "number", (Consumer<ObjectNode>) file -> file.put(field, 0))));
    }

    @Test
    void aRequiredFacilityWithNoActiveFacilityFails() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        ConfigFileReader.FACILITIES_FILE,
                        file -> ((ArrayNode) file.get("facilities"))
                                .forEach(facility -> ((ObjectNode) facility).put("active", false)));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("A department requires a facility at registration, but facilities.json lists no active"
                        + " facility.");
    }

    @Test
    void inactiveFacilitiesAreReadWithTheirFlag() {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        ConfigFileReader.FACILITIES_FILE,
                        file -> ((ObjectNode) ((ArrayNode) file.get("facilities")).get(1)).put("active", false));

        assertThat(read(tree).facilities().get(1))
                .isEqualTo(new FacilityFile("NARH", "New Amsterdam Regional Hospital", 6, false));
    }

    // ---- facility list validation ----

    @Test
    void aMissingFacilityListFails() throws IOException {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        Files.delete(tree.path(ConfigFileReader.FACILITIES_FILE));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("The facility list is missing (facilities.json).");
    }

    @Test
    void aDuplicateFacilityCodeFails() {
        ConfigTree tree = editFacilities(list -> list.addObject()
                .put("code", "NARH")
                .put("name", "Another illustrative facility")
                .put("region", 6)
                .put("active", true));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Facility code listed twice: NARH in facilities.json.");
    }

    /** D66: the DEMO- prefix is reserved for the synthetic seed's made-up facilities; the file may never use it. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"DEMO-A", "DEMO-X", "DEMO-"})
    void theCodePrefixOfTheSeedsMadeUpFacilitiesFails(String code) {
        ConfigTree tree = editFacilities(list -> list.addObject()
                .put("code", code)
                .put("name", "A facility that may not be listed")
                .put("region", 4)
                .put("active", true));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Facility codes starting with DEMO- are reserved for the synthetic seed's made-up"
                        + " facilities: " + code + " in facilities.json.");
    }

    @Test
    void aDuplicateFacilityNameFailsWhateverItsCase() {
        ConfigTree tree = editFacilities(list -> list.addObject()
                .put("code", "NARH2")
                .put("name", "new amsterdam regional hospital ")
                .put("region", 6)
                .put("active", true));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Facility name listed twice: NARH2 in facilities.json.");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("badRegions")
    void aBadRegionFails(String name, Consumer<ObjectNode> change) {
        ConfigTree tree = editFacilities(list -> change.accept((ObjectNode) list.get(0)));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("A facility region must be a whole number from 1 to 10: facility GPH in facilities.json.");
    }

    static Stream<Arguments> badRegions() {
        return Stream.of(
                Arguments.of("0", (Consumer<ObjectNode>) facility -> facility.put("region", 0)),
                Arguments.of("11", (Consumer<ObjectNode>) facility -> facility.put("region", 11)),
                Arguments.of("-4", (Consumer<ObjectNode>) facility -> facility.put("region", -4)),
                Arguments.of("4.5", (Consumer<ObjectNode>) facility -> facility.put("region", 4.5)),
                Arguments.of("text", (Consumer<ObjectNode>) facility -> facility.put("region", "4")),
                Arguments.of("null", (Consumer<ObjectNode>) facility -> facility.putNull("region")),
                Arguments.of("huge", (Consumer<ObjectNode>) facility -> facility.put("region", 4_294_967_300L)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("badCodes")
    void aBadFacilityCodeFails(String code) {
        ConfigTree tree = editFacilities(list -> ((ObjectNode) list.get(0)).put("code", code));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("A facility code must be 1 to 32 capital letters, digits, - or _: facilities.json.");
    }

    static Stream<String> badCodes() {
        return Stream.of("", "gph", "G PH", "-GPH", "G".repeat(33), "GPH\n");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("badEntries")
    void aFacilityWithMissingOrUnknownKeysFails(String name, Consumer<ObjectNode> change) {
        ConfigTree tree = editFacilities(list -> change.accept((ObjectNode) list.get(0)));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("A facility needs exactly \"code\", \"name\", \"region\" and \"active\": facilities.json.");
    }

    static Stream<Arguments> badEntries() {
        return Stream.of(
                Arguments.of("no active", (Consumer<ObjectNode>) facility -> facility.remove("active")),
                Arguments.of("no region", (Consumer<ObjectNode>) facility -> facility.remove("region")),
                Arguments.of("extra key", (Consumer<ObjectNode>) facility -> facility.put("address", "x")));
    }

    @Test
    void aNonBooleanActiveFlagFails() {
        ConfigTree tree = editFacilities(list -> ((ObjectNode) list.get(0)).put("active", "yes"));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("A facility needs \"active\": true or false: facility GPH in facilities.json.");
    }

    @Test
    void aBlankOrOverlongNameFails() {
        for (String bad : new String[] {" ", "x".repeat(201)}) {
            ConfigTree tree = editFacilities(list -> ((ObjectNode) list.get(0)).put("name", bad));

            assertThatThrownBy(() -> read(tree))
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage("A facility needs a name of at most 200 characters: facility GPH in facilities.json.");
        }
    }

    /**
     * Not blank by the reference text scan's normalised copy (draft Erratum 2 to 5e, E42, a named change of this
     * reader test): a name that is empty, only spaces, only no-break spaces or only a zero-width space is refused with
     * the name message, unchanged. The last two pass {@code String.isBlank()}, the check before unit M6-U1b's second
     * batch.
     */
    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "\u00A0\u00A0", "\u200B"})
    void aFacilityNameBlankInItsNormalisedCopyFails(String blank) {
        ConfigTree tree = editFacilities(list -> ((ObjectNode) list.get(0)).put("name", blank));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("A facility needs a name of at most 200 characters: facility GPH in facilities.json.");
    }

    @Test
    void anUnknownTopLevelKeyOrNoArrayFails() {
        for (Consumer<ObjectNode> change : java.util.List.<Consumer<ObjectNode>>of(
                file -> file.put("regions", 10),
                file -> file.put("facilities", "GPH"),
                file -> file.remove("facilities"))) {
            ConfigTree tree = ConfigTree.copyOfRealConfig(newTemp()).edit(ConfigFileReader.FACILITIES_FILE, change);

            assertThatThrownBy(() -> read(tree))
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage("The facility list must be an object with a \"facilities\" array only:"
                            + " facilities.json.");
        }
    }

    private ConfigTree editFacilities(Consumer<ArrayNode> change) {
        return ConfigTree.copyOfRealConfig(newTemp())
                .edit(ConfigFileReader.FACILITIES_FILE, file -> change.accept(((ArrayNode) file.get("facilities"))));
    }

    /** A fresh empty folder under the test's temporary folder (one copy of the config per edit). */
    private Path newTemp() {
        try {
            return Files.createTempDirectory(temp, "config");
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
