package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ApprovingRole;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseHeader;
import gy.gov.moh.nphrl.labplatform.shared.CanonicalJson;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;
import tools.jackson.databind.JsonNode;

/**
 * Reads the release files of every reference kind the loader reads as releases (main-application plan, stage 6, 5e (a);
 * step M6.1), without touching the database: 5e (a)'s step 1 ("reads every file of the kind") and the numbering check.
 *
 * <ul>
 *   <li><b>Where.</b> A kind's current file is {@code <stem>.json} at the top of the location for facilities and
 *       antibiotics and {@code reference/<stem>.json} for the six others; every earlier release is
 *       {@code reference/history/<stem>.r<N>.json}. A {@code .json} file in {@code reference/} or
 *       {@code reference/history/} that is no kind's release file is refused (5e (a): eight kinds, one folder each).
 *   <li><b>Each file:</b> the header {@code x-release} with exactly {@code number}, {@code approvedByRole} (the closed
 *       list {@link ApprovingRole}), {@code approvedOn}, {@code confirmed} and {@code note} (at most
 *       {@value #MAX_NOTE_LENGTH} characters); for the six new kinds also {@code x-illustrative}, a text that contains
 *       "{@value #DECISION_D12}"; then its kind's entry parser; its checksum is the SHA-256 of its canonical JSON
 *       ({@link CanonicalJson}, as the form versions). A history copy's header number equals its name's.
 *   <li><b>The numbers:</b> from 1 with no gap, the current file the highest. A missing history copy and a current file
 *       that skips ahead are the same gap, refused with one message.
 * </ul>
 *
 * <p><b>Which kinds</b> ({@link #ENABLED}): a kind is read as releases only from the step that brings it, so that no
 * earlier start refuses today's files. M6.1 read {@link ReferenceKind#MARKERS} only (its file, release 1, ships from
 * M6.4); M6.2 added antibiotics ({@code antibiotics.json}, release 1), M6.3 facilities ({@code facilities.json}, release
 * 1), M6.4 organisms (release 1), M6.6 screening tests (no shipped file yet) and the expert vocabulary (release 1, empty),
 * M6.7 cards (no shipped file in stage 6) and M6.8 code maps (release 1 ships, decision D347), so every kind is now read
 * as releases. The other kinds' files are read exactly as before (by {@link ConfigFileReader}) or not at all.
 *
 * <p>{@link ReferenceTextScan} (M6.1a) runs on every file here, history copies too, after the header and the
 * illustrative note and before the kind's parser. Every problem throws {@link ConfigLoadException} with a fixed message
 * naming the file or the kind and release.
 */
final class ReferenceReleaseReader {

    /**
     * A kind's entry parser: checks the entries of one release file and returns what the loader needs of them: their
     * codes in file order, the code lists the file holds and the values of the kind's declared reference fields
     * (step M6.4b).
     */
    @FunctionalInterface
    interface ReleaseParser {
        Parsed parse(JsonNode root, String path);
    }

    /**
     * What a kind's parser returns for one release file.
     *
     * @param codes the codes of the release's entries in file order (the "leaves out" check)
     * @param lists every code list the file holds, by target list, with all its codes (active and retired)
     * @param references the values of each field {@link ReferenceFields} declares for the kind, by row, in file order:
     *     exactly the kind's declared rows ({@link ReferenceFields#of}), each present even when it has no value
     */
    record Parsed(
            List<String> codes,
            Map<ReferenceFields.TargetList, Set<String>> lists,
            Map<ReferenceFields.Row, List<String>> references) {

        Parsed {
            codes = List.copyOf(codes);
            lists = Map.copyOf(lists);
            references = Map.copyOf(references);
        }

        /** A kind with one code list and no declared reference field (antibiotics, facilities). */
        static Parsed oneList(ReferenceFields.TargetList list, List<String> codes) {
            return new Parsed(codes, Map.of(list, new java.util.LinkedHashSet<>(codes)), Map.of());
        }
    }

    /** The release header's key (5e (a)). */
    static final String RELEASE_HEADER = "x-release";

    /** The folder of history copies, below the location. */
    static final String HISTORY = "reference/history/";

    /** The folder of the six new kinds' current files, below the location. */
    static final String REFERENCE = "reference/";

    static final int MAX_NOTE_LENGTH = 500;

    static final String DECISION_D12 = "Decision D12";

    private static final Set<String> HEADER_KEYS =
            Set.of("number", "approvedByRole", "approvedOn", "confirmed", "note");

    /** The kinds whose current file stays at the top of the location (5e (a)). */
    private static final Set<ReferenceKind> TOP_LEVEL = Set.of(ReferenceKind.FACILITIES, ReferenceKind.ANTIBIOTICS);

    /**
     * A history copy's name: a stem and a release number of at most nine digits (a longer one is no kind's file, refused
     * with {@link #unknownFile}, instead of overflowing the number).
     */
    private static final Pattern HISTORY_NAME = Pattern.compile("([a-z][a-z-]*)\\.r([1-9][0-9]{0,8})\\.json");

    /** The header's date ({@code approvedOn}): {@code YYYY-MM-DD} exactly. */
    private static final Pattern ISO_DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");

    /** A code of a reference list: the format of {@code result_isolate.organism_code} (V29) and the antibiotic codes. */
    static final Pattern CODE = Pattern.compile("^[A-Z][A-Z0-9_]{0,31}$");

    /** The markers file's top-level keys (5e (c), as Erratum 1, E6 defines the file). */
    private static final Set<String> MARKERS_FILE_KEYS = Set.of("x-illustrative", RELEASE_HEADER, "markers");

    /** A markers entry's keys, exactly (E6). */
    private static final Set<String> MARKER_KEYS = Set.of("code", "label", "standardName", "eligibleGroups", "active");

    // ---- the fixed messages of the reader (5e (a), "The fixed messages", Erratum 1, E5): one static method each,
    // which
    // builds the whole text; ReferenceReleaseMessagesTest pins every one word for word. ----

    /** A file of an enabled kind without {@code x-release}. */
    static String headerMissing(String path) {
        return "A release file of a reference list needs an \"x-release\" header: " + path + ".";
    }

    /** {@code x-release} not an object, its keys not exactly the five, a value of the wrong type, or a bad date. */
    static String headerShape(String path) {
        return "The \"x-release\" header needs exactly number (a whole number from 1), approvedByRole, approvedOn (a"
                + " date, YYYY-MM-DD), confirmed (true or false) and note (text): " + path + ".";
    }

    /** A role outside the closed list. */
    static String roleUnknown(String path) {
        return "The \"x-release\" approvedByRole must be HEAD_OF_MICROBIOLOGY, DIRECTOR or BIOINFORMATICS_OFFICER: "
                + path + ".";
    }

    /** A note over {@value #MAX_NOTE_LENGTH} characters. */
    static String noteTooLong(String path) {
        return "The \"x-release\" note must be at most " + MAX_NOTE_LENGTH + " characters: " + path + ".";
    }

    /** A file of one of the six new kinds without {@code x-illustrative}, or with one that lacks "Decision D12". */
    static String illustrative(String path) {
        return "A release file of a reference list needs \"x-illustrative\", a text that contains \"" + DECISION_D12
                + "\": " + path + ".";
    }

    /** A {@code .json} file that is no kind's release file. */
    static String unknownFile(String path) {
        return "Not a release file of any reference list: " + path + ".";
    }

    /** A history copy whose header number differs from the number in its name. */
    static String historyNumber(String path) {
        return "The \"x-release\" number of a history copy must equal the number in its name: " + path + ".";
    }

    /** History copies of a kind whose current file is missing. */
    static String currentMissing(ReferenceKind kind) {
        return "The current file of " + kind.fileStem() + " is missing (" + currentFile(kind)
                + "), but history copies of it exist.";
    }

    /** A history copy numbered at or above the current file's release. */
    static String historyAbove(ReferenceKind kind, int number, int current) {
        return "Release " + number + " of " + kind.fileStem() + " is a history copy, but the current file ("
                + currentFile(kind) + ") holds release " + current + ": the current file holds the highest release.";
    }

    /** A markers file of the wrong shape (E6). */
    static String markersShape(String path) {
        return "A markers release needs a \"markers\" array of entries, each with exactly code, label, standardName,"
                + " eligibleGroups and active (and only x-illustrative and x-release beside the array): " + path + ".";
    }

    /** A marker code twice in one file. */
    static String markerTwice(String code, String path) {
        return "Marker code listed twice: " + code + " in " + path + ".";
    }

    /**
     * The kinds read as releases, with their entry parsers, grown step by step (5e (a)); every other kind is read as
     * before. {@code ReferenceReleaseLoader} has a projection for exactly these kinds.
     */
    static final Map<ReferenceKind, ReleaseParser> ENABLED = enabled();

    private static Map<ReferenceKind, ReleaseParser> enabled() {
        EnumMap<ReferenceKind, ReleaseParser> enabled = new EnumMap<>(ReferenceKind.class);
        // M6.2: the antibiotic list's own entry parsing, on any release file of the kind.
        enabled.put(
                ReferenceKind.ANTIBIOTICS,
                (root, path) -> Parsed.oneList(
                        ReferenceFields.TargetList.ANTIBIOTIC,
                        ConfigFileReader.antibioticList(root, path).antibiotics().stream()
                                .map(ConfigFiles.AntibioticFile::code)
                                .toList()));
        // M6.3: the facility list's own entry parsing (the DEMO- prefix refused there too), on any release file.
        enabled.put(
                ReferenceKind.FACILITIES,
                (root, path) -> Parsed.oneList(
                        ReferenceFields.TargetList.FACILITY,
                        ConfigFileReader.facilityList(root, path).stream()
                                .map(ConfigFiles.FacilityFile::code)
                                .toList()));
        // M6.4: the organism list, its groups and organisms in one file; M6.4b: its two declared fields.
        enabled.put(
                ReferenceKind.ORGANISMS,
                (root, path) -> OrganismReleaseFile.parse(root, path).forReader());
        // M6.1's markers parser; M6.4b: its declared field, the eligible groups.
        enabled.put(ReferenceKind.MARKERS, ReferenceReleaseReader::parseMarkers);
        // M6.6: the screening tests, and the expert vocabulary (phenotypes and confidence levels in one file), each
        // with its one declared field (rows 4 and 5).
        enabled.put(
                ReferenceKind.SCREENING_TESTS,
                (root, path) -> ScreeningTestReleaseFile.forReader(ScreeningTestReleaseFile.parse(root, path)));
        enabled.put(
                ReferenceKind.EXPERT_VOCABULARY,
                (root, path) -> ExpertVocabularyReleaseFile.parse(root, path).forReader());
        // M6.7: the cards (no release ships in stage 6, M6-Q7), with their five declared fields (rows 6 to 10).
        enabled.put(ReferenceKind.CARDS, (root, path) -> CardReleaseFile.forReader(CardReleaseFile.parse(root, path)));
        // M6.8: the code maps (release 1 ships, decision D347), with rows 11 to 17.
        enabled.put(
                ReferenceKind.CODE_MAPS,
                (root, path) -> CodeMapReleaseFile.forReader(CodeMapReleaseFile.parse(root, path)));
        return Collections.unmodifiableMap(enabled);
    }

    private final ResourcePatternResolver resolver;
    private final String location;

    /** @param location base location, e.g. {@code classpath:config/} or {@code file:/srv/config/} */
    ReferenceReleaseReader(ResourcePatternResolver resolver, String location) {
        this.resolver = resolver;
        this.location = location.endsWith("/") ? location : location + "/";
    }

    /** The current file of {@code kind}, below the location (5e (a)). */
    static String currentFile(ReferenceKind kind) {
        return TOP_LEVEL.contains(kind) ? kind.fileStem() + ".json" : REFERENCE + kind.fileStem() + ".json";
    }

    /** The history copy of release {@code number} of {@code kind}, below the location (5e (a)). */
    static String historyFile(ReferenceKind kind, int number) {
        return HISTORY + kind.fileStem() + ".r" + number + ".json";
    }

    /**
     * Every release file of every enabled kind, by kind, each list in ascending number (history copies, then the current
     * file); an enabled kind without a file has an empty list.
     *
     * @throws ConfigLoadException for the first file or numbering problem found
     */
    Map<ReferenceKind, List<ReleaseFile>> read() {
        // The word list first, on every read, release files or not: a missing or empty list stops every start (unit
        // M6-U1a's reviews).
        ReferenceTextScan scan = ReferenceTextScan.load(resolver);
        refuseUnknownFiles();
        Map<ReferenceKind, List<ReleaseFile>> releases = new EnumMap<>(ReferenceKind.class);
        for (ReferenceKind kind : ReferenceKind.values()) {
            ReleaseParser parser = ENABLED.get(kind);
            if (parser != null) {
                releases.put(kind, readKind(kind, parser, scan));
            }
        }
        return releases;
    }

    private List<ReleaseFile> readKind(ReferenceKind kind, ReleaseParser parser, ReferenceTextScan scan) {
        Resource current = resolver.getResource(location + currentFile(kind));
        SortedMap<Integer, Resource> history = historyFiles(kind);
        if (!current.exists()) {
            if (!history.isEmpty()) {
                throw new ConfigLoadException(currentMissing(kind));
            }
            return List.of();
        }
        List<ReleaseFile> files = new ArrayList<>();
        for (Map.Entry<Integer, Resource> copy : history.entrySet()) {
            String path = historyFile(kind, copy.getKey());
            ReleaseFile file = readFile(kind, parser, scan, path, copy.getValue());
            if (file.number() != copy.getKey()) {
                throw new ConfigLoadException(historyNumber(path));
            }
            files.add(file);
        }
        ReleaseFile currentRelease = readFile(kind, parser, scan, currentFile(kind), current);
        int highest = currentRelease.number();
        for (int number : history.keySet()) {
            if (number >= highest) {
                throw new ConfigLoadException(historyAbove(kind, number, highest));
            }
        }
        TreeSet<Integer> numbers = new TreeSet<>(history.keySet());
        numbers.add(highest);
        for (int number = 1; number <= highest; number++) {
            if (!numbers.contains(number)) {
                throw new ConfigLoadException(missing(kind, number, numbers));
            }
        }
        files.add(currentRelease);
        return List.copyOf(files);
    }

    /** The one message for a gap in a kind's numbers (5e (a), step 2; "The fixed messages"). */
    static String missing(ReferenceKind kind, int number, Set<Integer> held) {
        return "Release " + number + " of " + kind.fileStem() + " is missing: the files hold releases "
                + held.stream().sorted().map(String::valueOf).collect(Collectors.joining(", ")) + ".";
    }

    private ReleaseFile readFile(
            ReferenceKind kind, ReleaseParser parser, ReferenceTextScan scan, String path, Resource resource) {
        JsonNode root = ConfigFileReader.readObject(resource, path);
        ReleaseHeader header = header(root, path);
        if (!TOP_LEVEL.contains(kind)) {
            JsonNode note = root.get("x-illustrative");
            if (note == null || !note.isString() || !note.asString().contains(DECISION_D12)) {
                throw new ConfigLoadException(illustrative(path));
            }
        }
        // The reference text scan (M6.1a): every text field, names included, before the kind's parser.
        scan.scan(root, kind, header.number(), path);
        Parsed parsed = parser.parse(root, path);
        requireDeclaredShape(kind, parsed);
        String checksum = CanonicalJson.sha256(CanonicalJson.write(root));
        return new ReleaseFile(
                kind,
                header.number(),
                path,
                header,
                root,
                checksum,
                parsed.codes(),
                parsed.lists(),
                parsed.references());
    }

    /**
     * A parser returns exactly the code lists of its kind and exactly its kind's declared reference fields (M6.4b): a
     * declared row whose values no parser returns, or values for an undeclared field, are a fault of the code, not of
     * the file.
     */
    private static void requireDeclaredShape(ReferenceKind kind, Parsed parsed) {
        Set<ReferenceFields.TargetList> lists = Arrays.stream(ReferenceFields.TargetList.values())
                .filter(list -> list.kind() == kind)
                .collect(Collectors.toSet());
        if (!parsed.lists().keySet().equals(lists)
                || !parsed.references().keySet().equals(Set.copyOf(ReferenceFields.of(kind)))) {
            throw new IllegalStateException("The parser of " + kind.fileStem()
                    + " must return exactly its kind's code lists and declared reference fields.");
        }
    }

    private static ReleaseHeader header(JsonNode root, String path) {
        JsonNode header = root.get(RELEASE_HEADER);
        if (header == null) {
            throw new ConfigLoadException(headerMissing(path));
        }
        if (!header.isObject() || !HEADER_KEYS.equals(Set.copyOf(header.propertyNames()))) {
            throw new ConfigLoadException(headerShape(path));
        }
        JsonNode number = header.get("number");
        JsonNode role = header.get("approvedByRole");
        JsonNode approvedOn = header.get("approvedOn");
        JsonNode confirmed = header.get("confirmed");
        JsonNode note = header.get("note");
        if (!number.isIntegralNumber()
                || !number.canConvertToInt()
                || number.intValue() < 1
                || !role.isString()
                || !approvedOn.isString()
                || !confirmed.isBoolean()
                || !note.isString()) {
            throw new ConfigLoadException(headerShape(path));
        }
        ApprovingRole approvingRole = Arrays.stream(ApprovingRole.values())
                .filter(value -> value.name().equals(role.asString()))
                .findFirst()
                .orElseThrow(() -> new ConfigLoadException(roleUnknown(path)));
        // YYYY-MM-DD exactly (LocalDate.parse alone also takes "+12026-12-21" and "-2026-12-21"); the parse
        // exception is not attached as the cause, because its text quotes the header's value (M6-U1a's reviews).
        if (!ISO_DATE.matcher(approvedOn.asString()).matches()) {
            throw new ConfigLoadException(headerShape(path));
        }
        LocalDate date;
        try {
            date = LocalDate.parse(approvedOn.asString());
        } catch (DateTimeParseException notADate) {
            throw new ConfigLoadException(headerShape(path));
        }
        if (note.asString().length() > MAX_NOTE_LENGTH) {
            throw new ConfigLoadException(noteTooLong(path));
        }
        return new ReleaseHeader(number.intValue(), approvingRole, date, confirmed.booleanValue(), note.asString());
    }

    /** A kind's history copies by the number in their names. */
    private SortedMap<Integer, Resource> historyFiles(ReferenceKind kind) {
        SortedMap<Integer, Resource> copies = new TreeMap<>();
        for (Resource resource : resources(HISTORY + "*.json")) {
            Matcher name = HISTORY_NAME.matcher(String.valueOf(resource.getFilename()));
            if (name.matches() && name.group(1).equals(kind.fileStem())) {
                copies.put(Integer.parseInt(name.group(2)), resource);
            }
        }
        return copies;
    }

    /**
     * A {@code .json} file in {@code reference/} that is not a new kind's current file, or in {@code reference/history/}
     * that is not {@code <stem>.r<N>.json} of a kind, is refused: a stray or misnamed release would otherwise be
     * silently skipped.
     */
    private void refuseUnknownFiles() {
        Set<String> currentNames = new HashSet<>();
        Set<String> stems = new HashSet<>();
        for (ReferenceKind kind : ReferenceKind.values()) {
            stems.add(kind.fileStem());
            if (!TOP_LEVEL.contains(kind)) {
                currentNames.add(kind.fileStem() + ".json");
            }
        }
        for (Resource resource : resources(REFERENCE + "*.json")) {
            if (!currentNames.contains(resource.getFilename())) {
                throw new ConfigLoadException(unknownFile(REFERENCE + resource.getFilename()));
            }
        }
        for (Resource resource : resources(HISTORY + "*.json")) {
            Matcher name = HISTORY_NAME.matcher(String.valueOf(resource.getFilename()));
            if (!name.matches() || !stems.contains(name.group(1))) {
                throw new ConfigLoadException(unknownFile(HISTORY + resource.getFilename()));
            }
        }
    }

    /**
     * The files matching {@code pattern} ({@code <folder>/*.json}); none when the folder does not exist. The shipped
     * configuration has no {@code reference/history/} folder until a step publishes a second release (and had no
     * {@code reference/} folder before M6.1a's word list), and a {@code classpath:} pattern whose folder is missing is
     * not an empty match: the resolver fails to resolve the folder to a URL (found at M6.1's first run).
     */
    private Resource[] resources(String pattern) {
        String folder = pattern.substring(0, pattern.lastIndexOf('/') + 1);
        if (!resolver.getResource(location + folder).exists()) {
            return new Resource[0];
        }
        try {
            return resolver.getResources(location + pattern);
        } catch (IOException e) {
            throw new ConfigLoadException("Configuration files could not be listed: " + pattern + ".", e);
        }
    }

    // ---- the kinds' entry parsers ----

    /**
     * The markers parser of M6.1, for the markers file as 5e (c) defines it (Erratum 1, E6): an object with exactly
     * {@code x-illustrative}, {@code x-release} and {@code markers}, an array of entries, each with exactly
     * {@code code} ({@link #CODE}, each code once in the file), {@code label} and {@code standardName} (non-empty text,
     * not blank, at most {@link #TEXT_LIMIT} characters),
     * {@code eligibleGroups} (an array of codes in the same format, each at most once; it may be empty) and
     * {@code active} (true or false). Every entry is checked; the codes are returned in file order for the "leaves out"
     * check. Whether each eligible group exists is a cross-kind existence check against organism groups (M6.4b); the
     * projection onto rows is M6.4's.
     */
    static List<String> markers(JsonNode root, String path) {
        if (!MARKERS_FILE_KEYS.equals(Set.copyOf(root.propertyNames()))
                || !root.path("markers").isArray()) {
            throw new ConfigLoadException(markersShape(path));
        }
        List<String> codes = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode entry : root.path("markers")) {
            if (!markerEntryIsWellFormed(entry)) {
                throw new ConfigLoadException(markersShape(path));
            }
            refuseBlank(entry.get("label").asString(), path, "/markers/" + codes.size() + "/label");
            refuseBlank(entry.get("standardName").asString(), path, "/markers/" + codes.size() + "/standardName");
            refuseTooLong(entry.get("label").asString(), path, "/markers/" + codes.size() + "/label");
            refuseTooLong(entry.get("standardName").asString(), path, "/markers/" + codes.size() + "/standardName");
            String code = entry.get("code").asString();
            if (!seen.add(code)) {
                throw new ConfigLoadException(markerTwice(code, path));
            }
            codes.add(code);
        }
        return codes;
    }

    /**
     * The markers kind's parser for the reader (M6.1's checks, {@link #markers}), with the values of its one declared
     * reference field, every marker's {@code eligibleGroups} in file order (row 3 of E22's "The references", M6.4b),
     * whose existence the loader's shared check proves against the organism groups.
     */
    static Parsed parseMarkers(JsonNode root, String path) {
        List<String> codes = markers(root, path);
        List<String> eligibleGroups = new ArrayList<>();
        for (JsonNode entry : root.path("markers")) {
            entry.get("eligibleGroups").forEach(group -> eligibleGroups.add(group.asString()));
        }
        return new Parsed(
                codes,
                Map.of(ReferenceFields.TargetList.RESISTANCE_MARKER, new java.util.LinkedHashSet<>(codes)),
                Map.of(ReferenceFields.MARKER_ELIGIBLE_GROUPS, eligibleGroups));
    }

    /**
     * Refuses a name or label of a release file whose matching copy ({@link ReferenceTextScan#normalise}: NFKD, marks,
     * format and ignorable characters removed, spaces and controls collapsed) is empty or white space only, so that a
     * no-break space or a zero-width character alone is no name (Erratum 2 to 5e, open point O3, decided for every new
     * kind's names and labels). The message names the field's pointer, never its text.
     */
    static void refuseBlank(String text, String path, String field) {
        if (ReferenceTextScan.normalise(text).isBlank()) {
            throw new ConfigLoadException(blankText(path, field));
        }
    }

    /** A name or label that is empty or white space only, at {@code field} (a JSON pointer) of {@code path}. */
    static String blankText(String path, String field) {
        return "A name or label is empty or holds only white space in " + path + ": " + field + ".";
    }

    /**
     * The longest name or label a stable row of the new kinds may hold, in characters: migration R4's CHECKs
     * {@code organism_name_check}, {@code resistance_marker_label_check} and
     * {@code resistance_marker_standard_name_check} ({@code length(...) <= 200}; {@code OrganismReleasesIT} compares
     * this value with them), and the same limit in migrations R6 and R7 ({@code screen_test_name_check},
     * {@code expert_phenotype_label_check}, {@code expert_phenotype_antibiotic_class_label_check},
     * {@code expert_confidence_label_check}, {@code ast_card_name_check}; {@code ReferenceTableKeysIT} compares). An
     * organism group's label (runs of text in {@code jsonb}) has no such limit.
     */
    static final int TEXT_LIMIT = 200;

    /**
     * Refuses a name or label longer than {@link #TEXT_LIMIT} characters, counted as PostgreSQL's {@code length} counts
     * them in a UTF-8 database (code points, not Java's UTF-16 units), so the file is refused with a fixed message
     * before the database would refuse the row (unit M6-U2a's code review, round 1, suggestion 6). The message names
     * the field's pointer, never its text.
     */
    static void refuseTooLong(String text, String path, String field) {
        if (text.codePointCount(0, text.length()) > TEXT_LIMIT) {
            throw new ConfigLoadException(textTooLong(path, field));
        }
    }

    /** A name or label over {@link #TEXT_LIMIT} characters, at {@code field} (a JSON pointer) of {@code path}. */
    static String textTooLong(String path, String field) {
        return "A name or label is longer than " + TEXT_LIMIT + " characters in " + path + ": " + field + ".";
    }

    private static boolean markerEntryIsWellFormed(JsonNode entry) {
        if (!entry.isObject() || !MARKER_KEYS.equals(Set.copyOf(entry.propertyNames()))) {
            return false;
        }
        JsonNode code = entry.get("code");
        JsonNode label = entry.get("label");
        JsonNode standardName = entry.get("standardName");
        JsonNode groups = entry.get("eligibleGroups");
        if (!code.isString()
                || !CODE.matcher(code.asString()).matches()
                || !isNonEmptyText(label)
                || !isNonEmptyText(standardName)
                || !groups.isArray()
                || !entry.get("active").isBoolean()) {
            return false;
        }
        Set<String> groupCodes = new HashSet<>();
        for (JsonNode group : groups) {
            if (!group.isString() || !CODE.matcher(group.asString()).matches() || !groupCodes.add(group.asString())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isNonEmptyText(JsonNode node) {
        return node.isString() && !node.asString().isEmpty();
    }
}
