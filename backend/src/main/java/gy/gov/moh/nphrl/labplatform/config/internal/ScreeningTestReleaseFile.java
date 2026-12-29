package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ScreeningTests;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * The screening-tests release file (main-application plan, stage 6, step M6.6):
 * {@code config/reference/screening-tests.json} and its history copies. Its entry parser, called by
 * {@link ReferenceReleaseReader} on every release file of the kind, after the header, the illustrative note and the
 * text scan; the parse the projection ({@link ScreeningTestProjection}) reads a release with; and the values of its one
 * declared reference field ({@link ReferenceFields}, row 4). No release file ships yet: the plan names the six tests of
 * release 1 but not every name (open question M6-Q3), so the kind is read as releases and holds no release until the
 * file ships; its tests use a test-only fixture release.
 *
 * <p><b>The file</b> (the builder's definition, for the next erratum; the plan names the columns, not the file): an
 * object with exactly {@code x-illustrative}, {@code x-release} and {@code screeningTests}, an array of entries, each
 * with exactly {@code code} ({@link ReferenceReleaseReader#CODE}, each code once), {@code name} (text that is not blank,
 * at most {@link ReferenceReleaseReader#TEXT_LIMIT} characters, each name once), {@code resultKind}
 * ({@code POS_NEG}), {@code relatesToMarker} (a code, or null) and {@code active} (true or false). Key sets are closed
 * (Erratum 2 to 5e, E29). Whether {@code relatesToMarker} names a resistance marker is the loader's shared reference
 * check; here it is checked for format only. Every refusal names the file and at most a code or a pointer, never a
 * name.
 */
final class ScreeningTestReleaseFile {

    /** The file's top-level keys, exactly. */
    static final Set<String> FILE_KEYS =
            Set.of("x-illustrative", ReferenceReleaseReader.RELEASE_HEADER, "screeningTests");

    /** An entry's keys, exactly. */
    static final Set<String> ENTRY_KEYS = Set.of("code", "name", "resultKind", "relatesToMarker", "active");

    private ScreeningTestReleaseFile() {}

    /**
     * One screening test of a release.
     *
     * @param relatesToMarker null when none
     * @param order the entry's place in the file's array, 0 first
     */
    record Entry(
            String code,
            String name,
            ScreeningTests.ResultKind resultKind,
            String relatesToMarker,
            boolean active,
            int order) {

        Entry {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(resultKind, "resultKind");
        }
    }

    /** A screening-tests file of the wrong shape. */
    static String shape(String path) {
        return "A screening-tests release needs a \"screeningTests\" array of entries, each with exactly code, name,"
                + " resultKind (POS_NEG), relatesToMarker (a code or null) and active (and only x-illustrative and"
                + " x-release beside the array): " + path + ".";
    }

    /** A code twice in one file. */
    static String codeTwice(String code, String path) {
        return "Screening test code listed twice: " + code + " in " + path + ".";
    }

    /** Two entries with one name in one file (naming the second one's code, not the name). */
    static String nameTwice(String code, String path) {
        return "Screening test name listed twice: screening test " + code + " repeats an earlier test's name in " + path
                + ".";
    }

    /**
     * Parses and checks one screening-tests release file; the entries in file order.
     *
     * @throws ConfigLoadException with one of the messages above
     */
    static List<Entry> parse(JsonNode root, String path) {
        if (!FILE_KEYS.equals(Set.copyOf(root.propertyNames()))
                || !root.path("screeningTests").isArray()) {
            throw new ConfigLoadException(shape(path));
        }
        List<Entry> entries = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        Set<String> names = new HashSet<>();
        int order = 0;
        for (JsonNode node : root.path("screeningTests")) {
            Entry entry = entry(node, order, path);
            ReferenceReleaseReader.refuseBlank(entry.name(), path, "/screeningTests/" + order + "/name");
            ReferenceReleaseReader.refuseTooLong(entry.name(), path, "/screeningTests/" + order + "/name");
            order++;
            if (!codes.add(entry.code())) {
                throw new ConfigLoadException(codeTwice(entry.code(), path));
            }
            if (!names.add(entry.name())) {
                throw new ConfigLoadException(nameTwice(entry.code(), path));
            }
            entries.add(entry);
        }
        return List.copyOf(entries);
    }

    /**
     * What the reader hands the loader: the codes in file order (the "leaves out" check), the kind's one code list (the
     * screening tests, active and retired) and the values of its one declared reference field, every
     * {@code relatesToMarker} that is not null, in file order (row 4 of E22's "The references").
     */
    static ReferenceReleaseReader.Parsed forReader(List<Entry> entries) {
        List<String> codes = entries.stream().map(Entry::code).toList();
        return new ReferenceReleaseReader.Parsed(
                codes,
                Map.of(ReferenceFields.TargetList.SCREEN_TEST, new LinkedHashSet<>(codes)),
                Map.of(
                        ReferenceFields.SCREEN_TEST_RELATES_TO_MARKER,
                        entries.stream()
                                .map(Entry::relatesToMarker)
                                .filter(Objects::nonNull)
                                .toList()));
    }

    private static Entry entry(JsonNode node, int order, String path) {
        if (!node.isObject() || !ENTRY_KEYS.equals(Set.copyOf(node.propertyNames()))) {
            throw new ConfigLoadException(shape(path));
        }
        JsonNode code = node.get("code");
        JsonNode name = node.get("name");
        JsonNode resultKind = node.get("resultKind");
        JsonNode marker = node.get("relatesToMarker");
        JsonNode active = node.get("active");
        if (!isCode(code)
                || !name.isString()
                || name.asString().isEmpty()
                || !resultKind.isString()
                || !ScreeningTests.ResultKind.POS_NEG.name().equals(resultKind.asString())
                || !(marker.isNull() || isCode(marker))
                || !active.isBoolean()) {
            throw new ConfigLoadException(shape(path));
        }
        return new Entry(
                code.asString(),
                name.asString(),
                ScreeningTests.ResultKind.POS_NEG,
                marker.isNull() ? null : marker.asString(),
                active.booleanValue(),
                order);
    }

    private static boolean isCode(JsonNode node) {
        return node.isString()
                && ReferenceReleaseReader.CODE.matcher(node.asString()).matches();
    }
}
