package gy.gov.moh.nphrl.labplatform.config.internal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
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

    /** The {@code value} property of a numeric form schema (for edits). */
    static ObjectNode valueField(ObjectNode schema) {
        return (ObjectNode) schema.get("properties").get("value");
    }
}
