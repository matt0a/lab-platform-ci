package gy.gov.moh.nphrl.labplatform;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The inventory of the packaged application's libraries (plan M2.6c, Amendment 13, correction 4): every entry of
 * {@code BOOT-INF/lib/} in the repackaged jar, with the SHA-256 of that nested jar's bytes, and the pure comparison of
 * two inventories that {@code PackagedLibrariesIT} and {@code PackagedLibrariesTest} use.
 *
 * <p><b>The committed list</b> is {@value #LIST}: one line per entry, the file name as packaged (it carries artifact,
 * version and classifier), one space, and the hash in lower-case hexadecimal; lines starting with {@code #} and blank
 * lines are ignored. It is written by {@link #main} from a real build, never by hand.
 *
 * <p><b>Writing or updating the list</b> (after the review the failure message describes), from {@code backend/}:
 *
 * <pre>
 * ./mvnw -B -ntp -DskipTests package
 * java -cp target/test-classes gy.gov.moh.nphrl.labplatform.PackagedLibraries \
 *     target/lab-platform-0.0.1-SNAPSHOT.jar src/test/resources/packaged-libraries.txt
 * </pre>
 *
 * {@code -DskipTests} still compiles the test classes; this class uses the JDK only, so no other class path is
 * needed. It prints how many entries it wrote. Compare the count with the evidence folder's {@code README.md} (146 on
 * 11 Dec 2026) before committing the file.
 */
public final class PackagedLibraries {

    /** The committed list, relative to the module directory. */
    public static final String LIST = "src/test/resources/packaged-libraries.txt";

    /** Where the packaged libraries are in a Spring Boot jar. */
    static final String LIB = "BOOT-INF/lib/";

    /** What to do when the inventory differs (plan M2.6c). */
    public static final String WHAT_TO_DO = """
            The packaged application's libraries differ from the reviewed inventory (%s). For each jar named above: \
            run the scripts of .reviews/evidence/log-sweep-2026-12-11/ over its sources (its README.md says how, and \
            what to do for a jar without sources), read the candidates, add a row to LogTextRules (with its tests) or \
            a "left on purpose" entry with its reason, add the result file to the evidence folder, and read whether \
            the jar prints record or credential text at DEBUG through SLF4J (the deny-list of Amendment 14), and \
            whether a property source or an environment is turned into text (correction 2); what it writes through \
            java.util.logging is refused under a lift by its route (correction 1). Then update the \
            list with gy.gov.moh.nphrl.labplatform.PackagedLibraries (its Javadoc gives the command). A changed hash \
            of the same version is a changed build: review it the same way.""".formatted(LIST);

    /** One packaged library: its file name as packaged and the SHA-256 of its bytes. */
    public record Entry(String fileName, String sha256) {}

    private PackagedLibraries() {}

    /**
     * Writes the inventory of the jar {@code args[0]} to the file {@code args[1]}, sorted by file name, with a header.
     */
    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            throw new IllegalArgumentException("usage: PackagedLibraries <repackaged jar> <list to write>");
        }
        List<Entry> entries = read(Path.of(args[0]));
        Files.writeString(Path.of(args[1]), format(entries), StandardCharsets.UTF_8);
        System.out.println(entries.size() + " entries of " + LIB + " written to " + args[1]);
    }

    /** Every file entry under {@code BOOT-INF/lib/} of {@code jar} with the SHA-256 of its bytes, by file name. */
    public static List<Entry> read(Path jar) throws IOException {
        List<Entry> entries = new ArrayList<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (ZipEntry entry : zip.stream().toList()) {
                String name = entry.getName();
                if (entry.isDirectory() || !name.startsWith(LIB) || name.length() == LIB.length()) {
                    continue;
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    entries.add(new Entry(name.substring(LIB.length()), sha256(in)));
                }
            }
        }
        entries.sort(Comparator.comparing(Entry::fileName));
        return entries;
    }

    /** The list's text: a header, then one sorted line per entry. */
    public static String format(List<Entry> entries) {
        StringBuilder text = new StringBuilder();
        text.append("# The packaged application's libraries (BOOT-INF/lib/) with the SHA-256 of each nested jar.\n");
        text.append("# Written by gy.gov.moh.nphrl.labplatform.PackagedLibraries; checked by PackagedLibrariesIT.\n");
        text.append("# Change it only after the review its failure message describes (plan M2.6c, correction 4).\n");
        entries.stream()
                .sorted(Comparator.comparing(Entry::fileName))
                .forEach(entry -> text.append(entry.fileName())
                        .append(' ')
                        .append(entry.sha256())
                        .append('\n'));
        return text.toString();
    }

    /** The entries of the list's text; a line that is not a file name, a space and 64 hex digits is an error. */
    public static List<Entry> parse(String text) {
        List<Entry> entries = new ArrayList<>();
        int number = 0;
        for (String line : text.lines().toList()) {
            number++;
            String stripped = line.strip();
            if (stripped.isEmpty() || stripped.startsWith("#")) {
                continue;
            }
            String[] parts = stripped.split(" ");
            if (parts.length != 2 || !parts[1].matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("line " + number + " is not '<file name> <sha-256>'");
            }
            entries.add(new Entry(parts[0], parts[1]));
        }
        return entries;
    }

    /**
     * The differences between the reviewed inventory {@code expected} and the packaged one {@code actual}, sorted;
     * empty when they are the same. A file present in only one of them is "removed" or "added", unless a file of the
     * other side has the same hash, which makes it "renamed"; the same name with another hash is "changed". A name
     * listed twice on either side is reported as well.
     */
    public static List<String> compare(List<Entry> expected, List<Entry> actual) {
        List<String> differences = new ArrayList<>();
        Map<String, String> expectedByName = byName(expected, "the reviewed list", differences);
        Map<String, String> actualByName = byName(actual, "the packaged jar", differences);

        Map<String, String> removed = new LinkedHashMap<>();
        expectedByName.forEach((name, hash) -> {
            if (!actualByName.containsKey(name)) {
                removed.put(name, hash);
            } else if (!actualByName.get(name).equals(hash)) {
                String packaged = actualByName.get(name);
                differences.add("changed: " + name + " (reviewed " + hash + ", packaged " + packaged + ")");
            }
        });
        Map<String, String> added = new LinkedHashMap<>();
        actualByName.forEach((name, hash) -> {
            if (!expectedByName.containsKey(name)) {
                added.put(name, hash);
            }
        });
        for (Map.Entry<String, String> gone : List.copyOf(removed.entrySet())) {
            String renamedTo = added.entrySet().stream()
                    .filter(candidate -> candidate.getValue().equals(gone.getValue()))
                    .map(Map.Entry::getKey)
                    .findFirst()
                    .orElse(null);
            if (renamedTo != null) {
                differences.add("renamed: " + gone.getKey() + " -> " + renamedTo + " (same bytes)");
                removed.remove(gone.getKey());
                added.remove(renamedTo);
            }
        }
        removed.keySet().forEach(name -> differences.add("removed: " + name));
        added.forEach((name, hash) -> differences.add("added: " + name + " " + hash));
        differences.sort(Comparator.naturalOrder());
        return differences;
    }

    private static Map<String, String> byName(List<Entry> entries, String side, List<String> differences) {
        Map<String, String> byName = new TreeMap<>();
        for (Entry entry : entries) {
            if (byName.put(entry.fileName(), entry.sha256()) != null) {
                differences.add("listed twice in " + side + ": " + entry.fileName());
            }
        }
        return byName;
    }

    private static String sha256(InputStream in) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every JDK", e);
        }
        byte[] buffer = new byte[64 * 1024];
        for (int read = in.read(buffer); read >= 0; read = in.read(buffer)) {
            digest.update(buffer, 0, read);
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
