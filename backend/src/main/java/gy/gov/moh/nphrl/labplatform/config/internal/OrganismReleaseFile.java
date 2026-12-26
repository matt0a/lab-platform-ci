package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.Organisms;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * The organisms release file (main-application plan, stage 6, 5e (c); step M6.4):
 * {@code config/reference/organisms.json} and its history copies, which hold the kind's two code lists, the organism
 * groups and the organisms. Its entry parser,
 * called by {@link ReferenceReleaseReader} on every release file of the kind, history copies too, after the header, the
 * illustrative note and the text scan; and the parse the projection ({@link OrganismProjection}) reads a release with.
 *
 * <p><b>The file</b>: an object with exactly {@code x-illustrative}, {@code x-release}, {@code groups} and
 * {@code organisms}.
 *
 * <ul>
 *   <li>Each group has exactly {@code code} ({@link ReferenceReleaseReader#CODE}, each code once),
 *       {@code label} (a non-empty array of runs, each with exactly {@code text}, non-empty text, and {@code italic},
 *       true or false: the shape of the culture form's {@code x-panels}) and {@code active} (true or false).
 *   <li>Each organism has exactly {@code code} (the same format, each code once), {@code name} (non-empty text, not
 *       blank, at most {@link ReferenceReleaseReader#TEXT_LIMIT} characters, each name once), {@code groupCode} (a
 *       code), {@code kind} ({@code SPECIES}, {@code SPECIES_GROUP} or {@code CATCH_ALL}), {@code gram}
 *       ({@code NEGATIVE}, {@code POSITIVE}, {@code YEAST} or {@code OTHER}), {@code replacedBy} (a code other than
 *       the organism's own, or null) and {@code active} (true or false).
 *   <li>A code names one item of the kind: no code is both a group's and an organism's, so the "leaves out" check over
 *       the kind's codes cannot take a dropped group for a kept organism.
 * </ul>
 *
 * <p>Whether an organism's {@code groupCode} and {@code replacedBy} name a code of the right list is the loader's one
 * shared reference check (5e (a), "References between code lists", step M6.4b), which reads them from
 * {@link Parsed#forReader}; here they are checked for format only.
 * Every refusal names the file and, where it has one, a code; never a name or a label.
 */
final class OrganismReleaseFile {

    /** The file's top-level keys, exactly. */
    static final Set<String> FILE_KEYS =
            Set.of("x-illustrative", ReferenceReleaseReader.RELEASE_HEADER, "groups", "organisms");

    /** A group entry's keys, exactly. */
    static final Set<String> GROUP_KEYS = Set.of("code", "label", "active");

    /** A label run's keys, exactly (the shape of {@code x-panels}' labels). */
    static final Set<String> RUN_KEYS = Set.of("text", "italic");

    /** An organism entry's keys, exactly. */
    static final Set<String> ORGANISM_KEYS =
            Set.of("code", "name", "groupCode", "kind", "gram", "replacedBy", "active");

    private OrganismReleaseFile() {}

    /**
     * One organism group of a release.
     *
     * @param label the caption's runs as in the file (a copy; never modified)
     * @param order the group's place in the file's {@code groups} array, 0 first
     */
    record GroupEntry(String code, JsonNode label, boolean active, int order) {

        GroupEntry {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(label, "label");
        }
    }

    /**
     * One organism of a release.
     *
     * @param replacedBy null when none
     * @param order the organism's place in the file's {@code organisms} array, 0 first
     */
    record OrganismEntry(
            String code,
            String name,
            String groupCode,
            Organisms.Kind kind,
            Organisms.Gram gram,
            String replacedBy,
            boolean active,
            int order) {

        OrganismEntry {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(groupCode, "groupCode");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(gram, "gram");
        }
    }

    /** A parsed release: its groups and its organisms, each in file order. */
    record Parsed(List<GroupEntry> groups, List<OrganismEntry> organisms) {

        Parsed {
            groups = List.copyOf(groups);
            organisms = List.copyOf(organisms);
        }

        /** Every code of the release, the groups' then the organisms', in file order (the "leaves out" check). */
        List<String> codes() {
            List<String> codes = new ArrayList<>();
            groups.forEach(group -> codes.add(group.code()));
            organisms.forEach(organism -> codes.add(organism.code()));
            return List.copyOf(codes);
        }

        /** The group codes of the release, in file order. */
        List<String> groupCodes() {
            return groups.stream().map(GroupEntry::code).toList();
        }

        /** The organism codes of the release, in file order. */
        List<String> organismCodes() {
            return organisms.stream().map(OrganismEntry::code).toList();
        }

        /**
         * What the reader hands the loader (M6.4b): the codes, the file's two code lists (groups and organisms, each
         * whole, active and retired) and the values of the kind's two declared reference fields, every organism's
         * {@code groupCode} and every {@code replacedBy} that is not null (rows 1 and 2 of E22's "The references").
         */
        ReferenceReleaseReader.Parsed forReader() {
            return new ReferenceReleaseReader.Parsed(
                    codes(),
                    Map.of(
                            ReferenceFields.TargetList.ORGANISM_GROUP, new LinkedHashSet<>(groupCodes()),
                            ReferenceFields.TargetList.ORGANISM, new LinkedHashSet<>(organismCodes())),
                    Map.of(
                            ReferenceFields.ORGANISM_GROUP_CODE,
                            organisms.stream().map(OrganismEntry::groupCode).toList(),
                            ReferenceFields.ORGANISM_REPLACED_BY,
                            organisms.stream()
                                    .map(OrganismEntry::replacedBy)
                                    .filter(Objects::nonNull)
                                    .toList()));
        }
    }

    // ---- the parser's messages: one static method each, naming the file and at most a code ----

    /** An organisms file of the wrong shape. */
    static String shape(String path) {
        return "An organisms release needs a \"groups\" array of entries, each with exactly code, label (runs, each"
                + " with exactly text and italic) and active, and an \"organisms\" array of entries, each with exactly"
                + " code, name, groupCode, kind (SPECIES, SPECIES_GROUP or CATCH_ALL), gram (NEGATIVE, POSITIVE, YEAST"
                + " or OTHER), replacedBy (a code or null) and active (and only x-illustrative and x-release beside the"
                + " arrays): " + path + ".";
    }

    /** A group code twice in one file. */
    static String groupTwice(String code, String path) {
        return "Organism group code listed twice: " + code + " in " + path + ".";
    }

    /** An organism code twice in one file. */
    static String organismTwice(String code, String path) {
        return "Organism code listed twice: " + code + " in " + path + ".";
    }

    /** Two organisms with one name in one file (the message names the second one's code, not the name). */
    static String nameTwice(String code, String path) {
        return "Organism name listed twice: organism " + code + " repeats an earlier organism's name in " + path + ".";
    }

    /** A code that is both a group's and an organism's. */
    static String codeInBothLists(String code, String path) {
        return "Organism code " + code + " is also an organism group code in " + path + ": a code names one item.";
    }

    /**
     * An organism that names itself in {@code replacedBy}: meaningless for a taxonomic change, which always gets a new
     * code (unit M6-U2a's code review, round 1, suggestion 7).
     */
    static String replacedBySelf(String code, String path) {
        return "Organism " + code + " names itself in replacedBy in " + path + ": a code is replaced by another code.";
    }

    /**
     * Parses and checks one organisms release file.
     *
     * @throws ConfigLoadException with one of the messages above
     */
    static Parsed parse(JsonNode root, String path) {
        if (!FILE_KEYS.equals(Set.copyOf(root.propertyNames()))
                || !root.path("groups").isArray()
                || !root.path("organisms").isArray()) {
            throw new ConfigLoadException(shape(path));
        }
        List<GroupEntry> groups = new ArrayList<>();
        Set<String> groupCodes = new HashSet<>();
        int order = 0;
        for (JsonNode entry : root.path("groups")) {
            if (!groupIsWellFormed(entry)) {
                throw new ConfigLoadException(shape(path));
            }
            StringBuilder label = new StringBuilder();
            entry.get("label").forEach(run -> label.append(run.get("text").asString()));
            ReferenceReleaseReader.refuseBlank(label.toString(), path, "/groups/" + groups.size() + "/label");
            String code = entry.get("code").asString();
            if (!groupCodes.add(code)) {
                throw new ConfigLoadException(groupTwice(code, path));
            }
            groups.add(new GroupEntry(
                    code, entry.get("label").deepCopy(), entry.get("active").booleanValue(), order++));
        }
        List<OrganismEntry> organisms = new ArrayList<>();
        Set<String> organismCodes = new HashSet<>();
        Set<String> names = new HashSet<>();
        order = 0;
        for (JsonNode entry : root.path("organisms")) {
            Optional<OrganismEntry> parsed = organism(entry, order);
            if (parsed.isEmpty()) {
                throw new ConfigLoadException(shape(path));
            }
            OrganismEntry organism = parsed.get();
            ReferenceReleaseReader.refuseBlank(organism.name(), path, "/organisms/" + order + "/name");
            ReferenceReleaseReader.refuseTooLong(organism.name(), path, "/organisms/" + order + "/name");
            if (organism.code().equals(organism.replacedBy())) {
                throw new ConfigLoadException(replacedBySelf(organism.code(), path));
            }
            if (!organismCodes.add(organism.code())) {
                throw new ConfigLoadException(organismTwice(organism.code(), path));
            }
            if (!names.add(organism.name())) {
                throw new ConfigLoadException(nameTwice(organism.code(), path));
            }
            if (groupCodes.contains(organism.code())) {
                throw new ConfigLoadException(codeInBothLists(organism.code(), path));
            }
            organisms.add(organism);
            order++;
        }
        return new Parsed(groups, organisms);
    }

    private static boolean groupIsWellFormed(JsonNode entry) {
        if (!entry.isObject() || !GROUP_KEYS.equals(Set.copyOf(entry.propertyNames()))) {
            return false;
        }
        JsonNode label = entry.get("label");
        if (!isCode(entry.get("code"))
                || !label.isArray()
                || label.isEmpty()
                || !entry.get("active").isBoolean()) {
            return false;
        }
        for (JsonNode run : label) {
            if (!run.isObject()
                    || !RUN_KEYS.equals(Set.copyOf(run.propertyNames()))
                    || !isNonEmptyText(run.get("text"))
                    || !run.get("italic").isBoolean()) {
                return false;
            }
        }
        return true;
    }

    private static Optional<OrganismEntry> organism(JsonNode entry, int order) {
        if (!entry.isObject() || !ORGANISM_KEYS.equals(Set.copyOf(entry.propertyNames()))) {
            return Optional.empty();
        }
        JsonNode replacedBy = entry.get("replacedBy");
        Optional<Organisms.Kind> kind = named(Organisms.Kind.values(), entry.get("kind"));
        Optional<Organisms.Gram> gram = named(Organisms.Gram.values(), entry.get("gram"));
        if (!isCode(entry.get("code"))
                || !isNonEmptyText(entry.get("name"))
                || !isCode(entry.get("groupCode"))
                || kind.isEmpty()
                || gram.isEmpty()
                || !(replacedBy.isNull() || isCode(replacedBy))
                || !entry.get("active").isBoolean()) {
            return Optional.empty();
        }
        return Optional.of(new OrganismEntry(
                entry.get("code").asString(),
                entry.get("name").asString(),
                entry.get("groupCode").asString(),
                kind.get(),
                gram.get(),
                replacedBy.isNull() ? null : replacedBy.asString(),
                entry.get("active").booleanValue(),
                order));
    }

    /** The enum value whose name is the node's text, exactly; empty for anything else. */
    private static <E extends Enum<E>> Optional<E> named(E[] values, JsonNode node) {
        if (!node.isString()) {
            return Optional.empty();
        }
        return Arrays.stream(values)
                .filter(value -> value.name().equals(node.asString()))
                .findFirst();
    }

    private static boolean isCode(JsonNode node) {
        return node.isString()
                && ReferenceReleaseReader.CODE.matcher(node.asString()).matches();
    }

    private static boolean isNonEmptyText(JsonNode node) {
        return node.isString() && !node.asString().isEmpty();
    }
}
