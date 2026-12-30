package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.CodeNormaliser;
import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes.CodeKind;
import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes.CodeSystem;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * The code-maps release file (main-application plan, stage 6, 5e (g); step M6.8): {@code config/reference/code-maps.json}
 * and its history copies. Release 1 ships (decision D347): the WHONET code of each of the 17 antibiotics, equal to its
 * platform code, compiled by the Bioinformatics Officer and not yet confirmed. Its entry parser, called by
 * {@link ReferenceReleaseReader} on every release file of the kind after the header, the illustrative note and the text
 * scan; the parse the projection ({@link CodeMapProjection}) reads a release with; and the values of its declared
 * reference field ({@link ReferenceFields}, rows 11 to 17).
 *
 * <p><b>The file</b> (the builder's definition, for the next erratum; the plan names the columns of
 * {@code reference_code_map}, and E22 the fields {@code platformCode}, {@code externalValue}, {@code codeSystem} and
 * {@code direction}, not the file): an object with exactly {@code x-illustrative}, {@code x-release} and {@code maps}, an
 * array of entries, each with exactly:
 *
 * <ul>
 *   <li>{@code codeKind}: one of {@link CodeKind}'s names, the platform list the entry points into;
 *   <li>{@code codeSystem}: one of {@link CodeSystem}'s names;
 *   <li>{@code externalValue}: text with no control character (U+0000 to U+001F) and no unpaired surrogate, whose
 *       {@link CodeNormaliser} form is
 *       not empty, of at most {@value #MAX_EXTERNAL_LENGTH} code points, and whose normalised form is at most
 *       {@value #MAX_NORMALISED_LENGTH} code points (NFKC can lengthen a value); both limits are counted as PostgreSQL's
 *       {@code length} counts them (Erratum 3 to 5e, E61), each refused with a message naming its pointer; and whose
 *       normalised form holds only the characters U+0020 to U+007E, whatever the entry's direction
 *       ({@link CodeNormaliser#isMatchable}; Erratum 5 to 5e, E212): the range is widened only by a reviewed plan, and an
 *       outside value is never respelled to pass the check. The value of an entry that maps outward ({@code OUTBOUND} or
 *       {@code BOTH}) holds only those characters as written too, since it is sent out as the release holds it (step
 *       M6.9h);
 *   <li>{@code platformCode}: a code in its list's format (a facility's, S3b.2; the other lists', V29); whether it is a
 *       code of the entry's list is the loader's shared reference check, never this parser's;
 *   <li>{@code direction}: {@code INBOUND}, {@code OUTBOUND} or {@code BOTH}.
 * </ul>
 *
 * <b>The rules a release keeps</b> (5e (g); plan M6.8's two keys, as migration R8's partial unique indexes), per code
 * kind and code system: among the entries that map inward ({@code INBOUND} or {@code BOTH}), one normalised outside
 * value appears once (so it resolves to exactly one platform code; many outside values may map to one platform code);
 * among the entries that map outward ({@code OUTBOUND} or {@code BOTH}), one platform code appears once. Entries that map
 * outward only may share an outside value (unit M6-U3's code review round 1, finding 2). A code map has no code of its own,
 * so the parser returns no code, and a release may leave an entry out (5e (a), "Separately"). Key sets are closed
 * (Erratum 2 to 5e, E29). Every refusal names the file and at most a code kind, a code system, a platform code and entry
 * pointers, never an outside value: no outside value reaches a message or a log line.
 */
final class CodeMapReleaseFile {

    /** The file's top-level keys, exactly. */
    static final Set<String> FILE_KEYS = Set.of("x-illustrative", ReferenceReleaseReader.RELEASE_HEADER, "maps");

    /** An entry's keys, exactly. */
    static final Set<String> ENTRY_KEYS =
            Set.of("codeKind", "codeSystem", "externalValue", "platformCode", "direction");

    /**
     * The longest outside value a release may hold, in code points: the shared limit of the reference parsers
     * ({@link ReferenceReleaseReader#TEXT_LIMIT}), R8's {@code reference_code_map_external_value_check}
     * ({@code ReferenceTableKeysIT} compares them).
     */
    static final int MAX_EXTERNAL_LENGTH = ReferenceReleaseReader.TEXT_LIMIT;

    /**
     * The longest normalised form, in code points: R8's {@code reference_code_map_normalised_value_check}
     * ({@code ReferenceTableKeysIT} compares them). NFKC may turn one character into several.
     */
    static final int MAX_NORMALISED_LENGTH = 400;

    /** Which way an entry maps. */
    enum Direction {
        /** Outside value to platform code only ({@code ReferenceCodes.resolve}). */
        INBOUND,
        /** Platform code to outside value only ({@code ReferenceCodes.external}). */
        OUTBOUND,
        /** Both. */
        BOTH;

        boolean inbound() {
            return this != OUTBOUND;
        }

        boolean outbound() {
            return this != INBOUND;
        }
    }

    /**
     * One entry of a release.
     *
     * @param index the entry's place in the file's array, 0 first (for messages as {@code /maps/<index>})
     * @param normalisedValue {@code externalValue} in {@link CodeNormaliser} form
     */
    record MapEntry(
            int index,
            CodeKind codeKind,
            CodeSystem codeSystem,
            String externalValue,
            String normalisedValue,
            String platformCode,
            Direction direction) {

        MapEntry {
            Objects.requireNonNull(codeKind, "codeKind");
            Objects.requireNonNull(codeSystem, "codeSystem");
            Objects.requireNonNull(externalValue, "externalValue");
            Objects.requireNonNull(normalisedValue, "normalisedValue");
            Objects.requireNonNull(platformCode, "platformCode");
            Objects.requireNonNull(direction, "direction");
        }

        /**
         * What an entry is about, for a release's counts: an inward entry's code kind, code system and normalised outside
         * value, an outward-only entry's code kind, code system and platform code ({@link ReferenceCodeMap#identity}).
         */
        String identity() {
            return ReferenceCodeMap.identity(codeKind, codeSystem, normalisedValue, direction, platformCode);
        }

        /** What the entry maps to, for a release's counts ({@link ReferenceCodeMap#countedValue}). */
        String countedValue() {
            return ReferenceCodeMap.countedValue(direction, platformCode, externalValue);
        }

        /** The whole entry as one text, for comparing a stored release's rows with its file. */
        String line() {
            return ReferenceCodeMap.line(codeKind, codeSystem, externalValue, normalisedValue, platformCode, direction);
        }

        /** No outside value is printed: a record's generated text would hold it. */
        @Override
        public String toString() {
            return "MapEntry[" + index + ", " + codeKind + ", " + codeSystem + ", " + platformCode + ", " + direction
                    + "]";
        }
    }

    private CodeMapReleaseFile() {}

    // ---- the parser's messages: each names the file and at most a kind, a system, a code and pointers ----

    /** A code-maps file of the wrong shape. */
    static String shape(String path) {
        return "A code-maps release needs a \"maps\" array of entries, each with exactly codeKind (ORGANISM, ANTIBIOTIC,"
                + " FACILITY, AST_CARD, SCREEN_TEST, EXPERT_PHENOTYPE or EXPERT_CONFIDENCE), codeSystem (VITEK_NAME,"
                + " VITEK_CODE, DISALAB or WHONET), externalValue (text of at most " + MAX_EXTERNAL_LENGTH
                + " characters), platformCode (a code) and direction (INBOUND, OUTBOUND or BOTH), and only"
                + " x-illustrative and x-release beside the array: " + path + ".";
    }

    /** An outside value whose normalised form is empty (only spaces and invisible characters). */
    static String emptyValue(int index, String path) {
        return "An outside value is empty or holds only spaces and invisible characters in " + path + ": /maps/" + index
                + "/externalValue.";
    }

    /** An outside value whose normalised form is longer than the column holds (counted in code points). */
    static String normalisedTooLong(int index, String path) {
        return "An outside value is longer than " + MAX_NORMALISED_LENGTH + " characters once normalised in " + path
                + ": /maps/" + index + "/externalValue.";
    }

    /** An outside value holding a control character (U+0000 to U+001F), which no outside code holds. */
    static String controlCharacter(int index, String path) {
        return "An outside value holds a control character in " + path + ": /maps/" + index + "/externalValue.";
    }

    /**
     * An outside value holding a surrogate without its partner (a JSON escape of U+D83D alone, for example), which has
     * no UTF-8 form and so could not be stored as written (unit M6-U3's code review confirm round, finding 4).
     */
    static String unpairedSurrogate(int index, String path) {
        return "An outside value holds an unpaired surrogate in " + path + ": /maps/" + index + "/externalValue.";
    }

    /**
     * An outside value longer than the column holds, counted in code points (Erratum 3 to 5e, E61; its own message,
     * unit M6-U3's privacy review confirm round, note 1).
     */
    static String externalTooLong(int index, String path) {
        return "An outside value is longer than " + MAX_EXTERNAL_LENGTH + " characters in " + path + ": /maps/" + index
                + "/externalValue.";
    }

    /**
     * An outside value whose normalised form holds a character outside U+0020 to U+007E, so two spellings of it could
     * have two forms (Erratum 5 to 5e, E212; step M6.9g). Neither the value nor a character of it is named.
     */
    static String notPlain(int index, String path) {
        return "An outside value holds a character outside plain ASCII once normalised in " + path + ": /maps/" + index
                + "/externalValue.";
    }

    /**
     * An outside value that maps outward and, as written, holds a character outside U+0020 to U+007E, such as a
     * zero-width space or a full-width letter: the receiver of a file might not match it, and a reviewer of the release
     * could not see it (Erratum 5 to 5e, E212; step M6.9h). Neither the value nor a character of it is named.
     */
    static String outwardNotPlain(int index, String path) {
        return "An outside value that is sent out holds a character outside plain ASCII as written in " + path
                + ": /maps/" + index + "/externalValue.";
    }

    /** M6.8's planted faults 1 and 3, as inputs: one normalised outside value in two entries of one kind and system. */
    static String valueTwice(CodeKind kind, CodeSystem system, int first, int second, String path) {
        return "One outside value of " + kind + " in " + system + " is listed twice (/maps/" + first + " and /maps/"
                + second + ", equal once normalised); one outside value maps to exactly one platform code: " + path
                + ".";
    }

    /** One platform code given two outside codes outward. */
    static String outboundTwice(
            CodeKind kind, CodeSystem system, String platformCode, int first, int second, String path) {
        return "Platform code " + platformCode + " of " + kind + " has two outside codes in " + system + " (/maps/"
                + first + " and /maps/" + second + "); a platform code has at most one outside code per system: "
                + path + ".";
    }

    /**
     * Parses and checks one code-maps release file; the entries in file order.
     *
     * @throws ConfigLoadException with one of the messages above
     */
    static List<MapEntry> parse(JsonNode root, String path) {
        if (!FILE_KEYS.equals(Set.copyOf(root.propertyNames()))
                || !root.path("maps").isArray()) {
            throw new ConfigLoadException(shape(path));
        }
        List<MapEntry> entries = new ArrayList<>();
        Map<String, Integer> inward = new HashMap<>();
        Map<String, Integer> outward = new HashMap<>();
        int index = 0;
        for (JsonNode node : root.path("maps")) {
            MapEntry entry = entry(node, index, path);
            if (entry.direction().inbound()) {
                // The inward key (migration R8): an inward entry's identity is its kind, system and normalised value.
                Integer earlier = inward.putIfAbsent(entry.identity(), index);
                if (earlier != null) {
                    throw new ConfigLoadException(
                            valueTwice(entry.codeKind(), entry.codeSystem(), earlier, index, path));
                }
            }
            if (entry.direction().outbound()) {
                String key = entry.codeKind() + "|" + entry.codeSystem() + "|" + entry.platformCode();
                Integer earlierOut = outward.putIfAbsent(key, index);
                if (earlierOut != null) {
                    throw new ConfigLoadException(outboundTwice(
                            entry.codeKind(), entry.codeSystem(), entry.platformCode(), earlierOut, index, path));
                }
            }
            entries.add(entry);
            index++;
        }
        return List.copyOf(entries);
    }

    /**
     * What the reader hands the loader: no code (a code map has none, so the "leaves out" check does not apply, 5e (a)),
     * no code list, and the values of the declared field rows 11 to 17: each entry's {@code platformCode} under the row
     * of its code kind, in file order, so each code kind's codes are checked against that kind's list only.
     */
    static ReferenceReleaseReader.Parsed forReader(List<MapEntry> entries) {
        Map<CodeKind, List<String>> byKind = new EnumMap<>(CodeKind.class);
        for (CodeKind kind : CodeKind.values()) {
            byKind.put(kind, new ArrayList<>());
        }
        entries.forEach(entry -> byKind.get(entry.codeKind()).add(entry.platformCode()));
        Map<ReferenceFields.Row, List<String>> references = new HashMap<>();
        byKind.forEach((kind, codes) -> references.put(ReferenceFields.codeMapRow(kind), codes));
        return new ReferenceReleaseReader.Parsed(List.of(), Map.of(), references);
    }

    private static MapEntry entry(JsonNode node, int index, String path) {
        if (!node.isObject() || !ENTRY_KEYS.equals(Set.copyOf(node.propertyNames()))) {
            throw new ConfigLoadException(shape(path));
        }
        Optional<CodeKind> kind = named(CodeKind.values(), node.get("codeKind"));
        Optional<CodeSystem> system = named(CodeSystem.values(), node.get("codeSystem"));
        Optional<Direction> direction = named(Direction.values(), node.get("direction"));
        JsonNode external = node.get("externalValue");
        JsonNode platform = node.get("platformCode");
        if (kind.isEmpty()
                || system.isEmpty()
                || direction.isEmpty()
                || !external.isString()
                || !platform.isString()
                || !codeFormat(kind.get()).matcher(platform.asString()).matches()) {
            throw new ConfigLoadException(shape(path));
        }
        if (holdsControlCharacter(external.asString())) {
            throw new ConfigLoadException(controlCharacter(index, path));
        }
        if (holdsUnpairedSurrogate(external.asString())) {
            throw new ConfigLoadException(unpairedSurrogate(index, path));
        }
        String normalised = CodeNormaliser.normalise(external.asString());
        if (normalised.isEmpty()) {
            throw new ConfigLoadException(emptyValue(index, path));
        }
        // Erratum 3 to 5e, E61: after the blank check, the column's limits counted in code points, as PostgreSQL's
        // length counts them, never Java's UTF-16 units; each refusal names the pointer only.
        if (codePoints(external.asString()) > MAX_EXTERNAL_LENGTH) {
            throw new ConfigLoadException(externalTooLong(index, path));
        }
        if (codePoints(normalised) > MAX_NORMALISED_LENGTH) {
            throw new ConfigLoadException(normalisedTooLong(index, path));
        }
        // Erratum 5 to 5e, E212 (6a): after the older checks, so each of them keeps its precedence; for an outward-only
        // entry too, since every row stores a normalised form and an entry may later change direction.
        if (!CodeNormaliser.isMatchable(external.asString())) {
            throw new ConfigLoadException(notPlain(index, path));
        }
        // E212 (6b): ReferenceCodes.external answers the value as written.
        if (direction.get().outbound() && !isPlain(external.asString())) {
            throw new ConfigLoadException(outwardNotPlain(index, path));
        }
        return new MapEntry(
                index, kind.get(), system.get(), external.asString(), normalised, platform.asString(), direction.get());
    }

    /** Whether {@code text} holds a C0 control character (U+0000 to U+001F), tab and line breaks included. */
    static boolean holdsControlCharacter(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) < 0x20) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code text} holds a high surrogate not followed by a low one, or a low surrogate not after a high one. */
    static boolean holdsUnpairedSurrogate(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1))) {
                    return true;
                }
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return true;
            }
        }
        return false;
    }

    /** Whether every character of {@code text}, as written, is one of U+0020 to U+007E. */
    private static boolean isPlain(String text) {
        return text.chars().allMatch(c -> c >= 0x20 && c <= 0x7E);
    }

    /** The length of {@code text} in code points, as PostgreSQL's {@code length} counts it in a UTF-8 database. */
    static int codePoints(String text) {
        return text.codePointCount(0, text.length());
    }

    /** A facility code has its own format (S3b.2); every other list's code is V29's. */
    private static Pattern codeFormat(CodeKind kind) {
        return kind == CodeKind.FACILITY ? ConfigFileReader.FACILITY_CODE : ReferenceReleaseReader.CODE;
    }

    /** The constant whose name the node holds exactly; empty for anything else. */
    private static <E extends Enum<E>> Optional<E> named(E[] constants, JsonNode node) {
        if (node == null || !node.isString()) {
            return Optional.empty();
        }
        return Arrays.stream(constants)
                .filter(constant -> constant.name().equals(node.asString()))
                .findFirst();
    }
}
