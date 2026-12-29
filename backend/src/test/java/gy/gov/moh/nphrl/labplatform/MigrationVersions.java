package gy.gov.moh.nphrl.labplatform;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The application's Flyway migrations, read from {@value #ROOT} and every folder below it, as Flyway reads them (plan
 * Amendment 27 (b), A27-U0). Flyway 12.4.0 scans its location recursively: {@code FileSystemClassPathLocationScanner}
 * descends into every readable directory that is not hidden, and {@code JarFileClassPathLocationScanner} takes every jar
 * entry under the location's prefix. So this class lists every file below the folder, by its path relative to it; a
 * file in a subfolder is a finding (code review of A27-U0, round 1, finding 1).
 *
 * <ul>
 *   <li>{@link #of(String)}: a migration's version found by its description, the part of the file name after
 *       {@code __} without {@code .sql} (rule 4: nothing names an unmerged number; a test that migrates to a target
 *       version finds it this way, for example {@code Flyway.configure()...target(MigrationVersions.of("create_job"))}).
 *   <li>{@link #findings(List)}: the checks of {@code MigrationNumbersContiguousTest} (Amendment 23 (n), kept by
 *       Amendment 27 (b) rule 8): every file is a versioned migration this class can read, {@code V<n>__<description>.sql}
 *       with a whole number {@code n} from 1 and no leading zero and a snake_case description, or a repeatable
 *       {@code R__<description>.sql} (outside the version checks; {@link #of(String)} finds versioned ones only); the numbers run from V1 to the highest with no gap and
 *       none twice; and no two migrations share a description.
 * </ul>
 *
 * Merged tests that migrate to a literal target ({@code QcLimitMigrationIT}, {@code QcRunReviewSchemaIT}) stay as they
 * are: their targets are merged numbers, which keep their numbers (rule 4).
 */
public final class MigrationVersions {

    /** Where Flyway reads the application's migrations ({@code spring.flyway.locations}' default, without its prefix). */
    static final String ROOT = "db/migration";

    /**
     * A versioned migration's file name at the top of the folder: a whole version from 1 without a leading zero,
     * {@code __}, a snake_case description of lower-case letters, digits and underscores ({@code .claude/rules/
     * migrations.md}). A space, a percent sign, a capital or a non-ASCII letter is a finding (code review of A27-U0,
     * round 2, finding 3).
     */
    static final Pattern NAME = Pattern.compile("V([1-9][0-9]*)__([a-z0-9_]+)\\.sql");

    /**
     * A repeatable migration's file name, {@code R__<description>.sql} with a snake_case description: the project's
     * migration rules allow it for views ({@code .claude/rules/migrations.md}). It has no version, so it stands outside
     * the version checks; its description still counts among the descriptions (code review of A27-U0, round 3,
     * finding 4).
     */
    static final Pattern REPEATABLE = Pattern.compile("R__([a-z0-9_]+)\\.sql");

    /** The finding for a file whose name neither {@link #NAME} nor {@link #REPEATABLE} matches. */
    static final String NOT_A_MIGRATION = "not a versioned migration V<n>__<description>.sql with a whole n from 1,"
            + " nor a repeatable R__<description>.sql, with a snake_case description";

    /** How far the highest version may stand above the number of files before the gap is one finding, not one each. */
    static final long FAR = 1000;

    private MigrationVersions() {}

    /**
     * The version of the one migration whose description is exactly {@code description}, as Flyway's {@code target}
     * takes it.
     *
     * @throws IllegalArgumentException if no migration, or more than one, has that description (the message names the
     *     description; descriptions are never identifiers)
     */
    public static String of(String description) {
        return of(MigrationVersions.class.getClassLoader(), ROOT, description);
    }

    /** {@link #of(String)} on the migrations below {@code root} in {@code loader}'s classpath. */
    static String of(ClassLoader loader, String root, String description) {
        Objects.requireNonNull(description, "description");
        List<String> versions = new ArrayList<>();
        for (String fileName : fileNames(loader, root)) {
            Matcher name = NAME.matcher(fileName);
            if (name.matches() && name.group(2).equals(description)) {
                versions.add(name.group(1));
            }
        }
        if (versions.size() != 1) {
            throw new IllegalArgumentException(
                    versions.size() + " migrations have the description '" + description + "' (one expected)");
        }
        return versions.get(0);
    }

    /** The files below {@value #ROOT}, each by its path relative to it, sorted. */
    static List<String> fileNames() {
        return fileNames(ROOT);
    }

    /** The files below the classpath folder {@code root} of this class's class loader. */
    static List<String> fileNames(String root) {
        return fileNames(MigrationVersions.class.getClassLoader(), root);
    }

    /**
     * The files at any depth below the folder {@code root} in every classpath entry of {@code loader} that holds it, each
     * by its real path relative to the folder ({@code a.sql}, {@code sub/b.sql}), sorted. The names are read as Flyway's
     * two scanners read them: from the file system (a walk of the folder) or from the jar's entries; never from resource
     * URLs, whose text encodes a space, a percent sign or a non-ASCII letter (code review of A27-U0, round 2, finding
     * 3). A directory is not listed (its files are); every other file is, so that nothing below the folder is passed
     * over without a word. A location that is neither a folder nor a jar fails the scan loudly.
     */
    static List<String> fileNames(ClassLoader loader, String root) {
        List<String> names = new ArrayList<>();
        try {
            for (URL location : Collections.list(loader.getResources(root))) {
                switch (location.getProtocol()) {
                    case "file" -> names.addAll(filesBelow(Path.of(location.toURI())));
                    case "jar" -> names.addAll(entriesBelow(location, root));
                    default ->
                        throw new IllegalStateException(
                                "the migrations at a '" + location.getProtocol() + "' location cannot be listed");
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
        names.sort(null);
        return names;
    }

    /** The files at any depth below {@code folder}, by their real relative paths with {@code /}. */
    private static List<String> filesBelow(Path folder) throws IOException {
        try (Stream<Path> paths = Files.walk(folder)) {
            return paths.filter(path -> !Files.isDirectory(path))
                    .map(path -> folder.relativize(path).toString().replace(File.separatorChar, '/'))
                    .toList();
        }
    }

    /** The jar entries at any depth below {@code root}, by their real names relative to it; directory entries left out. */
    private static List<String> entriesBelow(URL location, String root) throws IOException, URISyntaxException {
        JarURLConnection connection = (JarURLConnection) location.openConnection();
        Path jar = Path.of(connection.getJarFileURL().toURI());
        String prefix = root + "/";
        try (JarFile file = new JarFile(jar.toFile())) {
            return file.stream()
                    .map(JarEntry::getName)
                    .filter(name -> name.startsWith(prefix) && !name.endsWith("/"))
                    .map(name -> name.substring(prefix.length()))
                    .toList();
        }
    }

    /**
     * What is wrong with {@code fileNames} as a set of migrations, one line each; empty if nothing is. The lines name
     * files, versions and descriptions only.
     */
    static List<String> findings(List<String> fileNames) {
        List<String> findings = new ArrayList<>();
        TreeMap<Long, List<String>> byVersion = new TreeMap<>();
        Map<String, List<String>> byDescription = new HashMap<>();
        for (String fileName : fileNames) {
            if (fileName.contains("/")) {
                findings.add(fileName + ": in a subfolder of db/migration, which Flyway applies too;"
                        + " a migration stays at the top of the folder");
                continue;
            }
            Matcher repeatable = REPEATABLE.matcher(fileName);
            if (repeatable.matches()) {
                byDescription
                        .computeIfAbsent(repeatable.group(1), key -> new ArrayList<>())
                        .add(fileName);
                continue;
            }
            Matcher name = NAME.matcher(fileName);
            if (!name.matches()) {
                findings.add(fileName + ": " + NOT_A_MIGRATION);
                continue;
            }
            long version;
            try {
                version = Long.parseLong(name.group(1));
            } catch (NumberFormatException tooLarge) {
                findings.add(fileName + ": the version is not a number this check can read");
                continue;
            }
            byVersion.computeIfAbsent(version, key -> new ArrayList<>()).add(fileName);
            byDescription
                    .computeIfAbsent(name.group(2), key -> new ArrayList<>())
                    .add(fileName);
        }
        if (!byVersion.isEmpty()) {
            long highest = byVersion.lastKey();
            if (highest > fileNames.size() + FAR) {
                // One finding, not one per missing number (code review of A27-U0, round 1, finding 6).
                findings.add("V" + highest + " is more than " + FAR + " above the number of files (" + fileNames.size()
                        + "): the versions have a gap");
            } else {
                for (long version = 1; version <= highest; version++) {
                    if (!byVersion.containsKey(version)) {
                        findings.add("V" + version + " is missing below the highest, V" + highest);
                    }
                }
            }
        }
        byVersion.forEach((version, files) -> {
            if (files.size() > 1) {
                findings.add("V" + version + " is used by " + files.size() + " files: " + files);
            }
        });
        new TreeMap<>(byDescription).forEach((description, files) -> {
            if (files.size() > 1) {
                findings.add("the description '" + description + "' is used by " + files.size() + " files: " + files);
            }
        });
        return findings;
    }
}
