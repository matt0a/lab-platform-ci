package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.FormVersion;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.TestFile;
import gy.gov.moh.nphrl.labplatform.config.internal.OrganismReleaseFile.GroupEntry;
import gy.gov.moh.nphrl.labplatform.config.internal.OrganismReleaseFile.OrganismEntry;
import java.util.List;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * The shipped configuration as the loader reads it, for test support outside this package (main-application plan,
 * stage 6, step M6.5: {@code testsupport.MigrationStateFixture}). It reads {@code classpath:config/} with the loader's
 * own reader ({@link ConfigFileReader}, which calls {@link ReferenceReleaseReader}), so a form version's checksum is the
 * loader's canonical-JSON checksum and an organism row is the organisms parser's entry: a database a test builds from
 * these rows is one a later application start accepts ("Published form schema changed" and the organism reconcile
 * never fire on them). Reads files only; no database, no Spring context.
 */
public final class ShippedConfiguration {

    /** One shipped version of the culture form: its schema and UI as JSON text, and its published checksum. */
    public record CultureVersion(int version, String schemaJson, String uiJson, String checksum) {}

    /** One antibiotic of the shipped list, with the columns the list has had since it was created (V32). */
    public record AntibioticRow(String code, String name, String awareGroup, boolean active) {}

    /** One organism group of the current organism release, its label runs as JSON text. */
    public record OrganismGroupRow(String code, String labelJson, int displayOrder, boolean active) {}

    /** One organism of the current organism release; {@code replacedBy} null when none. */
    public record OrganismRow(
            String code,
            String name,
            String groupCode,
            String kind,
            String gram,
            String replacedBy,
            int displayOrder,
            boolean active) {}

    private static final String LOCATION = "classpath:config/";

    private ShippedConfiguration() {}

    /** The culture test's name in {@code departments/micro.json}. */
    public static String cultureName() {
        return culture().name();
    }

    /** Every shipped version of the culture form, oldest first. */
    public static List<CultureVersion> cultureVersions() {
        return culture().versions().values().stream()
                .map(ShippedConfiguration::cultureVersion)
                .toList();
    }

    /** The shipped antibiotic list, in file order. */
    public static List<AntibioticRow> antibiotics() {
        return files().antibiotics().antibiotics().stream()
                .map(entry -> new AntibioticRow(entry.code(), entry.name(), entry.awareGroup(), entry.active()))
                .toList();
    }

    /** The groups of the current organism release, in file order. */
    public static List<OrganismGroupRow> organismGroups() {
        return organismRelease().groups().stream()
                .map(ShippedConfiguration::groupRow)
                .toList();
    }

    /** The organisms of the current organism release, in file order. */
    public static List<OrganismRow> organisms() {
        return organismRelease().organisms().stream()
                .map(ShippedConfiguration::organismRow)
                .toList();
    }

    private static ConfigFiles files() {
        return new ConfigFileReader(new PathMatchingResourcePatternResolver(), LOCATION).read();
    }

    private static TestFile culture() {
        return files().department("micro").orElseThrow().tests().stream()
                .filter(test -> test.code().equals("culture"))
                .findFirst()
                .orElseThrow();
    }

    private static CultureVersion cultureVersion(FormVersion version) {
        return new CultureVersion(
                version.version(), version.schema().toString(), version.ui().toString(), version.checksum());
    }

    private static OrganismReleaseFile.Parsed organismRelease() {
        ConfigFiles.ReleaseFile current =
                files().releases(ReferenceKind.ORGANISMS).getLast();
        return OrganismReleaseFile.parse(current.content(), current.path());
    }

    private static OrganismGroupRow groupRow(GroupEntry group) {
        return new OrganismGroupRow(group.code(), group.label().toString(), group.order(), group.active());
    }

    private static OrganismRow organismRow(OrganismEntry organism) {
        return new OrganismRow(
                organism.code(),
                organism.name(),
                organism.groupCode(),
                organism.kind().name(),
                organism.gram().name(),
                organism.replacedBy(),
                organism.order(),
                organism.active());
    }
}
