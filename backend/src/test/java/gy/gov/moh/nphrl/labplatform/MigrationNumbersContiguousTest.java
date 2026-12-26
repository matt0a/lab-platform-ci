package gy.gov.moh.nphrl.labplatform;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The migrations on this branch run from V1 to their highest with no gap, and no two share a description (plan
 * Amendment 23 (n), kept by Amendment 27 (b) rules 1, 2 and 8; A27-U0). A branch numbers its unmerged migrations from
 * one above its base's highest, so this passes on every branch; a branch holding V45 without V44 cannot pass its own
 * gate. {@link MigrationVersions#of(String)} finds a version by its description, so that no test names an unmerged
 * number (rule 4).
 *
 * <p>The rules are also run against planted file lists, to prove each can fail.
 */
class MigrationNumbersContiguousTest {

    @Test
    void theBranchsMigrationsRunFromV1WithNoGapAndUniqueDescriptions() {
        List<String> fileNames = MigrationVersions.fileNames();

        assertThat(fileNames).as("the migrations are found").contains("V1__create_event_publication.sql");
        assertThat(MigrationVersions.findings(fileNames)).as("findings").isEmpty();
    }

    @Test
    void aGapIsFound() {
        assertThat(MigrationVersions.findings(List.of("V1__a.sql", "V2__b.sql", "V4__d.sql")))
                .containsExactly("V3 is missing below the highest, V4");
    }

    @Test
    void aMissingFirstMigrationIsFound() {
        assertThat(MigrationVersions.findings(List.of("V2__b.sql")))
                .containsExactly("V1 is missing below the highest, V2");
    }

    @Test
    void aVersionUsedTwiceIsFound() {
        assertThat(MigrationVersions.findings(List.of("V1__a.sql", "V2__b.sql", "V2__c.sql")))
                .containsExactly("V2 is used by 2 files: [V2__b.sql, V2__c.sql]");
    }

    @Test
    void aDescriptionUsedTwiceIsFound() {
        assertThat(MigrationVersions.findings(List.of("V1__create_job.sql", "V2__create_job.sql")))
                .containsExactly(
                        "the description 'create_job' is used by 2 files: [V1__create_job.sql, V2__create_job.sql]");
    }

    @Test
    void aNameTheCheckCannotReadIsFound() {
        assertThat(MigrationVersions.findings(List.of(
                        "V1__a.sql",
                        "V1.1__dotted.sql",
                        "V01__leading_zero.sql",
                        "R__Repeatable View.sql",
                        "notes.txt",
                        "sub/V2__nested.sql")))
                .containsExactly(
                        "V1.1__dotted.sql: " + MigrationVersions.NOT_A_MIGRATION,
                        "V01__leading_zero.sql: " + MigrationVersions.NOT_A_MIGRATION,
                        "R__Repeatable View.sql: " + MigrationVersions.NOT_A_MIGRATION,
                        "notes.txt: " + MigrationVersions.NOT_A_MIGRATION,
                        "sub/V2__nested.sql: in a subfolder of db/migration, which Flyway applies too;"
                                + " a migration stays at the top of the folder");
    }

    /**
     * Flyway reads its location recursively, so the check does too (code review of A27-U0, round 1, finding 1): a test
     * folder holding {@code V1__first.sql} and {@code sub/V2__nested.sql} is read with the subfolder's file by its
     * relative path, which is a finding.
     */
    @Test
    void aMigrationInASubfolderIsReadAndFound() {
        List<String> fileNames = MigrationVersions.fileNames("db/migration-scan-fixture");

        assertThat(fileNames).containsExactly("V1__first.sql", "sub/V2__nested.sql");
        assertThat(MigrationVersions.findings(fileNames))
                .containsExactly("sub/V2__nested.sql: in a subfolder of db/migration, which Flyway applies too;"
                        + " a migration stays at the top of the folder");
    }

    /**
     * File names are read as they are on disk, never as encoded URL text (code review of A27-U0, round 2, finding 3): a
     * folder on the classpath holding a space, a percent sign and a non-ASCII letter in its names lists them as written;
     * each is a finding under its real name, because a description is snake_case; the subfolder's file stays a finding;
     * and {@code of} finds the readable one and neither form of the spaced one.
     */
    @Test
    void namesAreReadAsWrittenFromAFolder(@TempDir Path temp) throws IOException {
        Path folder = temp.resolve("classes");
        for (String name : AWKWARD_NAMES) {
            Path file = folder.resolve(ROOT + "/" + name);
            Files.createDirectories(file.getParent());
            Files.writeString(file, "-- test fixture, never applied");
        }

        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {folder.toUri().toURL()}, null)) {
            assertNamesAreReadAsWritten(loader);
        }
    }

    /** The same from a jar on the classpath, the other way Flyway reads a location (round 2, finding 3). */
    @Test
    void namesAreReadAsWrittenFromAJar(@TempDir Path temp) throws IOException {
        Path jar = temp.resolve("migrations.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            for (String directory : List.of("db/", ROOT + "/", ROOT + "/sub/")) {
                out.putNextEntry(new JarEntry(directory));
                out.closeEntry();
            }
            for (String name : AWKWARD_NAMES) {
                out.putNextEntry(new JarEntry(ROOT + "/" + name));
                out.write("-- test fixture, never applied".getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }

        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
            assertNamesAreReadAsWritten(loader);
        }
    }

    private static final String ROOT = "db/migration";

    /** A space, a percent sign and a non-ASCII letter (written as an escape), and a file in a subfolder. */
    private static final List<String> AWKWARD_NAMES = List.of(
            "V1__first.sql", "V2__add column.sql", "V3__100%_done.sql", "V4__caf\u00e9.sql", "sub/V5__nested.sql");

    private static void assertNamesAreReadAsWritten(ClassLoader loader) {
        List<String> fileNames = MigrationVersions.fileNames(loader, ROOT);

        assertThat(fileNames).containsExactlyElementsOf(AWKWARD_NAMES);
        assertThat(MigrationVersions.findings(fileNames))
                .containsExactly(
                        "V2__add column.sql: " + MigrationVersions.NOT_A_MIGRATION,
                        "V3__100%_done.sql: " + MigrationVersions.NOT_A_MIGRATION,
                        "V4__caf\u00e9.sql: " + MigrationVersions.NOT_A_MIGRATION,
                        "sub/V5__nested.sql: in a subfolder of db/migration, which Flyway applies too;"
                                + " a migration stays at the top of the folder");
        assertThat(MigrationVersions.of(loader, ROOT, "first")).isEqualTo("1");
        for (String description : List.of("add column", "add%20column")) {
            assertThatThrownBy(() -> MigrationVersions.of(loader, ROOT, description))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("0 migrations have the description '" + description + "' (one expected)");
        }
    }

    /**
     * A repeatable migration, which the project's migration rules allow for views, is accepted outside the version
     * checks; its description still counts among the descriptions (code review of A27-U0, round 3, finding 4).
     */
    @Test
    void aRepeatableMigrationIsAcceptedOutsideTheVersions() {
        assertThat(MigrationVersions.findings(List.of("V1__a.sql", "V2__b.sql", "R__a_view.sql")))
                .isEmpty();
        assertThat(MigrationVersions.findings(List.of("V1__a_view.sql", "R__a_view.sql")))
                .containsExactly("the description 'a_view' is used by 2 files: [V1__a_view.sql, R__a_view.sql]");
    }

    /**
     * Flyway also applies Spring beans that implement {@code JavaMigration}, from outside any location, which this
     * check does not list (code review of A27-U0, round 3, finding 4): so no production class implements it. A
     * test-only Java migration shows the rule can fail.
     */
    @Test
    void noProductionClassIsAJavaMigration() {
        ArchRule rule = noClasses().should().beAssignableTo(JAVA_MIGRATION);

        rule.check(new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("gy.gov.moh.nphrl.labplatform"));
        assertThat(rule.evaluate(new ClassFileImporter().importClasses(RogueJavaMigration.class))
                        .getFailureReport()
                        .getDetails())
                .anyMatch(line -> line.contains("$RogueJavaMigration"));
    }

    private static final String JAVA_MIGRATION = "org.flywaydb.core.api.migration.JavaMigration";

    /** Test-only, never applied: a Java migration outside any Flyway location and never a Spring bean. */
    static final class RogueJavaMigration extends BaseJavaMigration {
        @Override
        public void migrate(Context context) {}
    }

    /** An extreme version is one finding, not a loop that never ends (code review of A27-U0, round 1, finding 6). */
    @Test
    void anExtremeVersionIsOneFinding() {
        assertThat(MigrationVersions.findings(List.of("V1__a.sql", "V2147483647__far.sql")))
                .containsExactly(
                        "V2147483647 is more than 1000 above the number of files (2): the versions have a gap");
    }

    @Test
    void ofFindsAVersionByItsDescription() {
        assertThat(MigrationVersions.of("create_event_publication")).isEqualTo("1");
        assertThat(MigrationVersions.of("create_job")).isEqualTo("36");
        assertThat(MigrationVersions.of("job_kind_limit_and_outcome_code")).isEqualTo("37");
    }

    @Test
    void ofRefusesAnUnknownDescriptionAndAPartOfOne() {
        assertThatThrownBy(() -> MigrationVersions.of("no_such_migration"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("0 migrations have the description 'no_such_migration' (one expected)");
        assertThatThrownBy(() -> MigrationVersions.of("create"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("0 migrations have the description 'create' (one expected)");
    }
}
