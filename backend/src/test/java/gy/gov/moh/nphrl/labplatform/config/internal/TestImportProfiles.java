package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.Column;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.ColumnType;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.FileKind;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.ImportProfile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.TestFile;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * Import profiles for tests of other packages (test sources only; main-application plan S5.5): the shipped profiles as
 * the loader reads them, a profile made from a retired test's form (its upload is refused before any read, but the
 * reader's tests read its layout), and the test-only profile {@code boolean_probe} with one boolean field (no shipped
 * form has one; plan 5c (c)). The ids are made-up, fixed per name: no database is involved.
 */
public final class TestImportProfiles {

    private TestImportProfiles() {}

    /** The shipped profile of {@code test} in {@code department}, as the loader reads and checks it. */
    public static ImportProfile shipped(String department, String test) {
        ConfigFiles config = config();
        return new ImportProfileReader(new PathMatchingResourcePatternResolver(), "classpath:config/")
                .read(config).stream()
                        .filter(file -> file.departmentCode().equals(department)
                                && file.testCode().equals(test))
                        .reduce((a, b) -> a.version() >= b.version() ? a : b)
                        .map(file -> new ImportProfile(
                                file.departmentCode(),
                                id(department),
                                file.testCode(),
                                id(department + "/" + test),
                                file.version(),
                                file.formVersion(),
                                file.fileKind(),
                                file.columns()))
                        .orElseThrow(() -> new IllegalArgumentException("no shipped profile"));
    }

    /**
     * A profile built from the current form of a configured test by the loader's own rule, whether or not one is
     * shipped (a retired test has none).
     */
    public static ImportProfile fromForm(String department, String test) {
        TestFile file = config().department(department)
                .flatMap(departmentFile -> departmentFile.test(test))
                .orElseThrow(() -> new IllegalArgumentException("no configured test"));
        return new ImportProfile(
                department,
                id(department),
                test,
                id(department + "/" + test),
                1,
                file.currentVersion(),
                FileKind.CSV,
                ImportProfileReader.expectedColumns(
                        test, ImportProjections.of(file.current().schema(), file.isolatesField())));
    }

    /**
     * The test-only profile {@code boolean_probe} (Haem/Chem): {@code accession_no}, {@code boolean_probe.control_passed}
     * (a required boolean), {@code boolean_probe.released_at}; as S5.2's corpus describes it.
     */
    public static ImportProfile booleanProbe() {
        return new ImportProfile(
                "haem-chem",
                id("haem-chem"),
                "boolean_probe",
                id("haem-chem/boolean_probe"),
                1,
                1,
                FileKind.CSV,
                List.of(
                        Column.of("accession_no", "accession_no", ColumnType.ACCESSION_NO, true),
                        Column.of("boolean_probe.control_passed", "control_passed", ColumnType.BOOLEAN, true),
                        Column.of("boolean_probe.released_at", "released_at", ColumnType.DATE_TIME, true)));
    }

    private static ConfigFiles config() {
        return new ConfigFileReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();
    }

    private static UUID id(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
    }
}
