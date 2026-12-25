package gy.gov.moh.nphrl.labplatform.config.internal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A writable copy of the real configuration ({@code src/main/resources/config}) in a temporary folder, for tests
 * that simulate a changed, new or broken file. {@link #location()} is the value for
 * {@code labplatform.config.location}.
 */
final class ConfigTree {

    static final Path SOURCE = Path.of("src/main/resources/config");

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Path root;

    private ConfigTree(Path root) {
        this.root = root;
    }

    /**
     * Copies the real configuration into {@code directory} (which must exist and be empty), without its import
     * profiles ({@code imports/}, main-application plan S5.4). The tests that use it change department files and forms
     * (they remove tests, add form versions, retire or un-retire tests); the strict profile check at start would refuse
     * such a tree for reasons that are not theirs, so the profiles are left out and the loader finds none. The
     * profiles' own tests use {@link #copyOfRealConfigWithImportProfiles}.
     */
    static ConfigTree copyOfRealConfig(Path directory) {
        return copy(directory, false);
    }

    /**
     * Copies the real configuration into {@code directory}, its import profiles included: the trees of the profile
     * loader's own tests ({@code ImportProfilesTest}), so that the strict check is never tested only on trees without
     * profiles.
     */
    static ConfigTree copyOfRealConfigWithImportProfiles(Path directory) {
        return copy(directory, true);
    }

    private static ConfigTree copy(Path directory, boolean withImportProfiles) {
        Path profiles = SOURCE.resolve(ImportProfileReader.FOLDER);
        try (Stream<Path> files = Files.walk(SOURCE)) {
            for (Path source : files.toList()) {
                if (!withImportProfiles && source.startsWith(profiles)) {
                    continue;
                }
                Path target = directory.resolve(SOURCE.relativize(source).toString());
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(source, target);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new ConfigTree(directory);
    }

    /** {@code file:} URI of the folder, ending in {@code /}. */
    String location() {
        String uri = root.toUri().toString();
        return uri.endsWith("/") ? uri : uri + "/";
    }

    Path path(String relative) {
        return root.resolve(relative);
    }

    ObjectNode read(String relative) {
        try {
            return (ObjectNode) JSON.readTree(Files.readString(path(relative)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    void write(String relative, JsonNode content) {
        try {
            Files.writeString(
                    path(relative), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(content));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Replaces the only occurrence of {@code from} in a file's raw text (for number spellings and escapes that a
     * JSON tree round trip would normalise away).
     */
    ConfigTree replaceText(String relative, String from, String to) {
        try {
            String text = Files.readString(path(relative));
            int first = text.indexOf(from);
            if (first < 0 || text.indexOf(from, first + 1) >= 0) {
                throw new IllegalArgumentException("expected exactly one occurrence in " + relative);
            }
            Files.writeString(path(relative), text.replace(from, to));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return this;
    }

    /** Reads, changes and writes back one JSON file. */
    ConfigTree edit(String relative, Consumer<ObjectNode> change) {
        ObjectNode content = read(relative);
        change.accept(content);
        write(relative, content);
        return this;
    }

    /**
     * Publishes version {@code version} of a test as a copy of version 1 (with {@code $id} and UI version adjusted),
     * changed by {@code change}, without referencing it from the department file.
     */
    ConfigTree addVersion(String department, String test, int version, Consumer<ObjectNode> change) {
        String base = "forms/" + department + "/" + test;
        ObjectNode schema = read(base + ".v1.schema.json");
        schema.put("$id", "nphrl:" + department + "/" + test + "/v" + version);
        change.accept(schema);
        write(base + ".v" + version + ".schema.json", schema);
        ObjectNode ui = read(base + ".v1.ui.json");
        ui.put("version", version);
        write(base + ".v" + version + ".ui.json", ui);
        return this;
    }

    /** Points the department file's entry for {@code test} at {@code version}. */
    ConfigTree reference(String department, String test, int version) {
        return edit("departments/" + department + ".json", file -> {
            for (JsonNode entry : file.get("tests")) {
                if (entry.get("code").asString().equals(test)) {
                    ((ObjectNode) entry).put("formSchema", "forms/" + department + "/" + test + ".v" + version);
                }
            }
        });
    }

    // ---- Reference releases (main-application plan, stage 6, step M6.0; 5e (a), "How a test makes a later release")
    // ----

    /**
     * The file stems of the eight reference kinds, in the plan's loading order (5e (a)). M6.1's {@code ReferenceKind}
     * returns the same stems from {@code fileStem()}; M6.1's {@code ConfigTreeTest} case proves the two lists equal, so
     * they cannot drift. Stems, not that enum, because this support is built before the enum exists.
     */
    static final List<String> RELEASE_STEMS = List.of(
            "facilities",
            "antibiotics",
            "organisms",
            "markers",
            "screening-tests",
            "expert-vocabulary",
            "cards",
            "code-maps");

    /** The release header key of every current and history file (5e (a)). */
    static final String RELEASE_HEADER = "x-release";

    /** The two kinds whose current file stays at the top of {@code config/} (5e (a)). */
    private static final Set<String> TOP_LEVEL_STEMS = Set.of("facilities", "antibiotics");

    /** The {@code x-illustrative} note of a kind's first fixture release (5e (a): the note contains "Decision D12"). */
    static final String FIXTURE_ILLUSTRATIVE_NOTE = "Illustrative values (Decision D12): a test-only fixture release.";

    /**
     * The current file of a kind, relative to the tree's root: {@code <stem>.json} for facilities and antibiotics,
     * {@code reference/<stem>.json} for the six other kinds (5e (a)).
     *
     * @throws IllegalArgumentException for a stem that is not one of {@link #RELEASE_STEMS}
     */
    static String currentReleaseFile(String kind) {
        requireStem(kind);
        return TOP_LEVEL_STEMS.contains(kind) ? kind + ".json" : "reference/" + kind + ".json";
    }

    /**
     * The history copy of release {@code number} of a kind, relative to the tree's root:
     * {@code reference/history/<stem>.r<N>.json}, for every kind (5e (a)).
     *
     * @throws IllegalArgumentException for a stem that is not one of {@link #RELEASE_STEMS}, or a number below 1
     */
    static String historyReleaseFile(String kind, int number) {
        requireStem(kind);
        if (number < 1) {
            throw new IllegalArgumentException("A release number starts at 1.");
        }
        return "reference/history/" + kind + ".r" + number + ".json";
    }

    /**
     * Makes the next release of a kind in this tree, as a test makes a later release (5e (a); plan M6.0). A file
     * operation only: whether a reader accepts {@code x-release} is decided per kind by the step that enables the kind.
     *
     * <ul>
     *   <li>With a current file: its {@code x-release.number} N is read from the file (never written in the test), the
     *       file is copied byte for byte to {@code reference/history/<kind>.r<N>.json} ({@link #historyReleaseFile}),
     *       and the current file
     *       is written with {@code x-release.number} N+1 and then {@code edit} applied. So a fixture release always
     *       follows the tree's highest number and repeats every entry of the release before it.
     *   <li>Without a current file (and without history copies): release 1 is written, starting from
     *       {@link #FIXTURE_ILLUSTRATIVE_NOTE} and a test-only {@code x-release} header, then {@code edit}; no history
     *       copy is made.
     * </ul>
     *
     * The edit runs after the number is set, so a test may still change the header (for a refused-numbering case).
     *
     * @param kind the kind's file stem, one of {@link #RELEASE_STEMS}
     * @throws IllegalStateException if the current file has no {@code x-release} object with an integer
     *     {@code number} of at least 1 (naming the file), so this cannot be used on antibiotics before M6.2 or on
     *     facilities before M6.3; if the history copy it would write already exists (a history copy is written once);
     *     or if a kind without a current file already has history copies
     */
    ConfigTree addRelease(String kind, Consumer<ObjectNode> edit) {
        String current = currentReleaseFile(kind);
        if (!Files.exists(path(current))) {
            return addFirstRelease(kind, current, edit);
        }
        ObjectNode content = read(current);
        int number = releaseNumber(current, content);
        String history = historyReleaseFile(kind, number);
        if (Files.exists(path(history))) {
            throw new IllegalStateException(
                    history + " already exists: a history copy is written once, when the next release is made.");
        }
        try {
            Files.createDirectories(path(history).getParent());
            Files.copy(path(current), path(history));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        ((ObjectNode) content.get(RELEASE_HEADER)).put("number", number + 1);
        edit.accept(content);
        write(current, content);
        return this;
    }

    private ConfigTree addFirstRelease(String kind, String current, Consumer<ObjectNode> edit) {
        Path historyFolder = path(historyReleaseFile(kind, 1)).getParent();
        if (Files.isDirectory(historyFolder)) {
            try (Stream<Path> files = Files.list(historyFolder)) {
                if (files.anyMatch(file -> file.getFileName().toString().startsWith(kind + ".r"))) {
                    throw new IllegalStateException(
                            current + " is missing but history copies of " + kind + " exist: not a first release.");
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        ObjectNode content = JSON.createObjectNode();
        content.put("x-illustrative", FIXTURE_ILLUSTRATIVE_NOTE);
        content.putObject(RELEASE_HEADER)
                .put("number", 1)
                .put("approvedByRole", "BIOINFORMATICS_OFFICER")
                .put("approvedOn", "2026-12-21")
                .put("confirmed", false)
                .put("note", "A test-only fixture release.");
        edit.accept(content);
        try {
            Files.createDirectories(path(current).getParent());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        write(current, content);
        return this;
    }

    /** The {@code x-release.number} of a current file; refuses a file without a usable header, naming the file. */
    private static int releaseNumber(String file, ObjectNode content) {
        JsonNode header = content.get(RELEASE_HEADER);
        JsonNode number = header == null ? null : header.get("number");
        if (header == null
                || !header.isObject()
                || number == null
                || !number.isIntegralNumber()
                || !number.canConvertToInt()
                || number.intValue() < 1) {
            throw new IllegalStateException(file + " has no \"x-release\" header with a release number of at least 1,"
                    + " so a later release cannot be made from it.");
        }
        return number.intValue();
    }

    private static void requireStem(String kind) {
        if (!RELEASE_STEMS.contains(kind)) {
            throw new IllegalArgumentException("Not a reference kind's file stem: " + kind);
        }
    }

    /** The {@code value} property of a numeric form schema (for edits). */
    static ObjectNode valueField(ObjectNode schema) {
        return (ObjectNode) schema.get("properties").get("value");
    }
}
