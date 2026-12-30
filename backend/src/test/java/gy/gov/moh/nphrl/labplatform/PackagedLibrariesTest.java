package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.PackagedLibraries.Entry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The pure comparison of {@link PackagedLibraries} on planted inventories (plan M2.6c, Amendment 13, correction 4): an
 * added jar, a removed jar, a changed hash and a renamed file are each reported, and equal inventories give nothing.
 * Also the reading of a planted repackaged jar and the round trip of the committed list's format.
 */
class PackagedLibrariesTest {

    private static final String A = "a".repeat(64);
    private static final String B = "b".repeat(64);
    private static final String C = "c".repeat(64);

    private static final List<Entry> REVIEWED = List.of(
            new Entry("spring-boot-4.1.2.jar", A),
            new Entry("hibernate-core-7.4.13.Final.jar", B),
            new Entry("HikariCP-7.0.2.jar", C));

    @Test
    void theSameInventoryGivesNoDifference() {
        assertThat(PackagedLibraries.compare(REVIEWED, List.copyOf(REVIEWED))).isEmpty();
        assertThat(PackagedLibraries.compare(REVIEWED, List.of(REVIEWED.get(2), REVIEWED.get(0), REVIEWED.get(1))))
                .as("order does not matter")
                .isEmpty();
    }

    @Test
    void anAddedJarIsReported() {
        String hash = "d".repeat(64);
        List<Entry> packaged = append(REVIEWED, new Entry("spring-modulith-events-core-2.1.2.jar", hash));
        assertThat(PackagedLibraries.compare(REVIEWED, packaged))
                .containsExactly("added: spring-modulith-events-core-2.1.2.jar " + hash);
    }

    @Test
    void aRemovedJarIsReported() {
        assertThat(PackagedLibraries.compare(REVIEWED, REVIEWED.subList(0, 2)))
                .containsExactly("removed: HikariCP-7.0.2.jar");
    }

    @Test
    void aChangedHashIsReported() {
        List<Entry> packaged =
                List.of(REVIEWED.get(0), new Entry("hibernate-core-7.4.13.Final.jar", C), REVIEWED.get(2));
        assertThat(PackagedLibraries.compare(REVIEWED, packaged))
                .containsExactly("changed: hibernate-core-7.4.13.Final.jar (reviewed " + B + ", packaged " + C + ")");
    }

    @Test
    void aRenamedFileIsReported() {
        List<Entry> packaged =
                List.of(REVIEWED.get(0), new Entry("hibernate-core-7.4.14.Final.jar", B), REVIEWED.get(2));
        assertThat(PackagedLibraries.compare(REVIEWED, packaged))
                .containsExactly(
                        "renamed: hibernate-core-7.4.13.Final.jar -> hibernate-core-7.4.14.Final.jar (same bytes)");
    }

    @Test
    void aVersionUpgradeIsAnAddedAndARemovedJar() {
        String hash = "e".repeat(64);
        List<Entry> packaged =
                List.of(REVIEWED.get(0), new Entry("hibernate-core-7.4.14.Final.jar", hash), REVIEWED.get(2));
        assertThat(PackagedLibraries.compare(REVIEWED, packaged))
                .containsExactly(
                        "added: hibernate-core-7.4.14.Final.jar " + hash, "removed: hibernate-core-7.4.13.Final.jar");
    }

    @Test
    void aNameListedTwiceIsReported() {
        assertThat(PackagedLibraries.compare(append(REVIEWED, REVIEWED.get(0)), REVIEWED))
                .containsExactly("listed twice in the reviewed list: spring-boot-4.1.2.jar");
    }

    @Test
    void theFailureMessageSaysWhatToDo() {
        assertThat(PackagedLibraries.WHAT_TO_DO)
                .contains(".reviews/evidence/log-sweep-2026-12-11/")
                .contains("README.md")
                .contains("without sources")
                .contains("LogTextRules")
                .contains("left on purpose")
                .contains("evidence folder")
                // Amendment 14, correction 1: the deny-list reading, and the route rule named.
                .contains("at DEBUG through SLF4J (the deny-list of Amendment 14)")
                .contains("refused under a lift by its route (correction 1)")
                // Amendment 14, correction 2: property sources and environments turned into text.
                .contains("whether a property source or an environment is turned into text (correction 2)")
                .contains(PackagedLibraries.LIST);
    }

    @Test
    void aPlantedRepackagedJarIsReadWithTheHashesOfItsNestedJars(@TempDir Path directory) throws Exception {
        Path jar = directory.resolve("lab-platform-0.0.1-SNAPSHOT.jar");
        byte[] first = "first nested jar".getBytes(StandardCharsets.UTF_8);
        byte[] second = "second nested jar".getBytes(StandardCharsets.UTF_8);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            put(zip, "BOOT-INF/lib/", null);
            put(zip, "BOOT-INF/lib/z-library-1.0.jar", first);
            put(zip, "BOOT-INF/lib/a-library-2.0.jar", second);
            put(zip, "BOOT-INF/classes/application.yaml", first);
            put(zip, "META-INF/MANIFEST.MF", second);
        }

        List<Entry> read = PackagedLibraries.read(jar);

        assertThat(read)
                .containsExactly(
                        new Entry("a-library-2.0.jar", sha256(second)), new Entry("z-library-1.0.jar", sha256(first)));
        assertThat(PackagedLibraries.parse(PackagedLibraries.format(read))).isEqualTo(read);
        assertThatThrownBy(() -> PackagedLibraries.read(directory.resolve("missing.jar")))
                .isInstanceOf(IOException.class);
    }

    @Test
    void aMalformedListLineIsRefused() {
        assertThatThrownBy(() -> PackagedLibraries.parse("# header\nspring-boot-4.1.2.jar not-a-hash\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("line 2");
    }

    private static List<Entry> append(List<Entry> entries, Entry extra) {
        List<Entry> all = new java.util.ArrayList<>(entries);
        all.add(extra);
        return all;
    }

    private static void put(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        if (bytes != null) {
            zip.write(bytes);
        }
        zip.closeEntry();
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
