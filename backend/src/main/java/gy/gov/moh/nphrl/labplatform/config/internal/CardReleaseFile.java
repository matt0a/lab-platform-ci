package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.AstCards;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * The cards release file (main-application plan, stage 6, 5e (d); step M6.7): {@code config/reference/cards.json} and
 * its history copies. No card release ships in stage 6 (M6-Q7): the file is read from a test tree, or from the first
 * plan that reads cards. Its entry parser, called by {@link ReferenceReleaseReader} on every release file of the kind
 * after the header, the illustrative note and the text scan; the parse the projection ({@link CardProjection}) reads a
 * release with; and the values of its five declared reference fields ({@link ReferenceFields}, rows 6 to 10).
 *
 * <p><b>The file</b> (the builder's definition, for the next erratum; the plan names the columns and E22 the reference
 * fields, not the file): an object with exactly {@code x-illustrative}, {@code x-release} and {@code cards}, an array of
 * cards, each with exactly:
 *
 * <ul>
 *   <li>{@code code} ({@link ReferenceReleaseReader#CODE}, each code once), {@code name} (text that is not blank, at
 *       most {@link ReferenceReleaseReader#TEXT_LIMIT} characters, each name once), {@code active} (true or false);
 *   <li>{@code groups}: the organism group codes it serves, each once;
 *   <li>{@code entries}: its entries in any file order, each with exactly {@code position} (a whole number from 1, each
 *       once per card), {@code entryKind} ({@code ANTIBIOTIC} or {@code SCREEN}), the one code that matches the kind
 *       ({@code antibioticCode} or {@code screenTestCode}) and {@code urineOnly} (true or false; true only on an
 *       {@code ANTIBIOTIC} entry); an antibiotic at most once per card. A screening test listed twice on one card (at
 *       two positions) is accepted: whether that can happen on a real card is a laboratory question for the head of
 *       Microbiology with the card list (M6-Q7; unit M6-U2b's review round 1, finding 8, held for the next erratum by
 *       decision D336 (5));
 *   <li>{@code exclusions}: each with exactly {@code antibioticCode} and {@code organismCode}, each pair once. Whether
 *       the antibiotic is also one of the card's entries is not checked: the plan states no such rule (a question for
 *       the review), and such a check here would refuse E22 row 9's declaration case before the shared reference check.
 * </ul>
 *
 * Key sets are closed (Erratum 2 to 5e, E29). Whether a group, an antibiotic, a screening test or an organism exists in
 * its list is the loader's shared reference check; here codes are checked for format only. Every refusal names the
 * file, the card and at most a code, a position or a pointer, never a name. Plain reference data: what a card reports,
 * in its printed order; nothing here ranks antibiotics, names one as a choice or gives advice (D51, D71, D73, D75).
 */
final class CardReleaseFile {

    /** The file's top-level keys, exactly. */
    static final Set<String> FILE_KEYS = Set.of("x-illustrative", ReferenceReleaseReader.RELEASE_HEADER, "cards");

    /** A card's keys, exactly. */
    static final Set<String> CARD_KEYS = Set.of("code", "name", "active", "groups", "entries", "exclusions");

    /** An antibiotic entry's keys, exactly. */
    static final Set<String> ANTIBIOTIC_ENTRY_KEYS = Set.of("position", "entryKind", "antibioticCode", "urineOnly");

    /** A screen entry's keys, exactly. */
    static final Set<String> SCREEN_ENTRY_KEYS = Set.of("position", "entryKind", "screenTestCode", "urineOnly");

    /** An exclusion's keys, exactly. */
    static final Set<String> EXCLUSION_KEYS = Set.of("antibioticCode", "organismCode");

    private CardReleaseFile() {}

    /**
     * One entry of a card in a release.
     *
     * @param antibioticCode the antibiotic of an {@code ANTIBIOTIC} entry; null for a screen
     * @param screenTestCode the screening test of a {@code SCREEN} entry; null for an antibiotic
     */
    record EntryLine(
            int position, AstCards.EntryKind kind, String antibioticCode, String screenTestCode, boolean urineOnly) {

        EntryLine {
            Objects.requireNonNull(kind, "kind");
        }
    }

    /** One "not claimed" mark of a card in a release. */
    record ExclusionLine(String antibioticCode, String organismCode) {}

    /**
     * One card of a release.
     *
     * @param order the card's place in the file's array, 0 first
     * @param entries in the card's printed order (by position)
     */
    record CardEntry(
            String code,
            String name,
            boolean active,
            int order,
            List<String> groups,
            List<EntryLine> entries,
            List<ExclusionLine> exclusions) {

        CardEntry {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
            groups = List.copyOf(groups);
            entries = List.copyOf(entries);
            exclusions = List.copyOf(exclusions);
        }
    }

    // ---- the parser's messages: each names the file, the card and at most a code or a position, never a name ----

    /** A cards file of the wrong shape. */
    static String shape(String path) {
        return "A cards release needs a \"cards\" array of cards, each with exactly code, name, active, groups (codes),"
                + " entries (each with exactly position, entryKind ANTIBIOTIC or SCREEN, the antibioticCode or the"
                + " screenTestCode that matches it, and urineOnly) and exclusions (each with exactly antibioticCode and"
                + " organismCode), and only x-illustrative and x-release beside the array: " + path + ".";
    }

    /** A card code twice in one file. */
    static String cardTwice(String code, String path) {
        return "Card code listed twice: " + code + " in " + path + ".";
    }

    /** Two cards with one name in one file (naming the second one's code, not the name). */
    static String cardNameTwice(String code, String path) {
        return "Card name listed twice: card " + code + " repeats an earlier card's name in " + path + ".";
    }

    /** An organism group twice on one card. */
    static String groupTwice(String card, String group, String path) {
        return "Card " + card + " lists organism group " + group + " twice in " + path + ".";
    }

    /** A position twice on one card. */
    static String positionTwice(String card, int position, String path) {
        return "Card " + card + " lists position " + position + " twice in " + path + ".";
    }

    /** An antibiotic twice on one card (M6.7's second planted fault, as an input: Erratum 2 to 5e, E40). */
    static String antibioticTwice(String card, String antibiotic, String path) {
        return "Card " + card + " lists antibiotic " + antibiotic + " twice in " + path + ".";
    }

    /** Urine-only on a screen entry (M6.7's first planted fault, as an input: Erratum 2 to 5e, E40). */
    static String urineOnlyOnScreen(String card, int position, String path) {
        return "Card " + card + " marks its screening test at position " + position
                + " urine-only; urine-only applies to antibiotic entries only: " + path + ".";
    }

    /** One exclusion twice on one card. */
    static String exclusionTwice(String card, String antibiotic, String organism, String path) {
        return "Card " + card + " lists the exclusion of antibiotic " + antibiotic + " for organism " + organism
                + " twice in " + path + ".";
    }

    /**
     * Parses and checks one cards release file; the cards in file order, each card's entries by position.
     *
     * @throws ConfigLoadException with one of the messages above, or the reader's blank-text message (E42)
     */
    static List<CardEntry> parse(JsonNode root, String path) {
        if (!FILE_KEYS.equals(Set.copyOf(root.propertyNames()))
                || !root.path("cards").isArray()) {
            throw new ConfigLoadException(shape(path));
        }
        List<CardEntry> cards = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        Set<String> names = new HashSet<>();
        int order = 0;
        for (JsonNode node : root.path("cards")) {
            CardEntry card = card(node, order, path);
            order++;
            if (!codes.add(card.code())) {
                throw new ConfigLoadException(cardTwice(card.code(), path));
            }
            if (!names.add(card.name())) {
                throw new ConfigLoadException(cardNameTwice(card.code(), path));
            }
            cards.add(card);
        }
        return List.copyOf(cards);
    }

    /**
     * What the reader hands the loader: the card codes in file order (the "leaves out" check), the kind's one code list
     * (the cards, active and retired) and the values of its five declared reference fields, in file order (rows 6 to 10
     * of E22's "The references"). Rows 7 and 9 share the field name {@code antibioticCode} (E22's own table) but are two
     * rows of the table ({@code ast_card_entry} and {@code ast_card_exclusion}), so each gets its own values: an entry's
     * antibiotics for row 7, an exclusion's for row 9.
     */
    static ReferenceReleaseReader.Parsed forReader(List<CardEntry> cards) {
        List<String> codes = cards.stream().map(CardEntry::code).toList();
        List<String> groups = new ArrayList<>();
        List<String> entryAntibiotics = new ArrayList<>();
        List<String> entryScreens = new ArrayList<>();
        List<String> exclusionAntibiotics = new ArrayList<>();
        List<String> exclusionOrganisms = new ArrayList<>();
        for (CardEntry card : cards) {
            groups.addAll(card.groups());
            for (EntryLine entry : card.entries()) {
                if (entry.antibioticCode() != null) {
                    entryAntibiotics.add(entry.antibioticCode());
                }
                if (entry.screenTestCode() != null) {
                    entryScreens.add(entry.screenTestCode());
                }
            }
            for (ExclusionLine exclusion : card.exclusions()) {
                exclusionAntibiotics.add(exclusion.antibioticCode());
                exclusionOrganisms.add(exclusion.organismCode());
            }
        }
        return new ReferenceReleaseReader.Parsed(
                codes,
                Map.of(ReferenceFields.TargetList.AST_CARD, new LinkedHashSet<>(codes)),
                Map.of(
                        ReferenceFields.CARD_GROUPS, groups,
                        ReferenceFields.CARD_ENTRY_ANTIBIOTIC, entryAntibiotics,
                        ReferenceFields.CARD_ENTRY_SCREEN_TEST, entryScreens,
                        ReferenceFields.CARD_EXCLUSION_ANTIBIOTIC, exclusionAntibiotics,
                        ReferenceFields.CARD_EXCLUSION_ORGANISM, exclusionOrganisms));
    }

    private static CardEntry card(JsonNode node, int order, String path) {
        if (!node.isObject() || !CARD_KEYS.equals(Set.copyOf(node.propertyNames()))) {
            throw new ConfigLoadException(shape(path));
        }
        JsonNode codeNode = node.get("code");
        JsonNode name = node.get("name");
        if (!isCode(codeNode)
                || !name.isString()
                || name.asString().isEmpty()
                || !node.get("active").isBoolean()
                || !node.get("groups").isArray()
                || !node.get("entries").isArray()
                || !node.get("exclusions").isArray()) {
            throw new ConfigLoadException(shape(path));
        }
        ReferenceReleaseReader.refuseBlank(name.asString(), path, "/cards/" + order + "/name");
        ReferenceReleaseReader.refuseTooLong(name.asString(), path, "/cards/" + order + "/name");
        String code = codeNode.asString();
        Set<String> groups = new LinkedHashSet<>();
        for (JsonNode group : node.get("groups")) {
            if (!isCode(group)) {
                throw new ConfigLoadException(shape(path));
            }
            if (!groups.add(group.asString())) {
                throw new ConfigLoadException(groupTwice(code, group.asString(), path));
            }
        }
        List<EntryLine> entries = new ArrayList<>();
        Set<Integer> positions = new HashSet<>();
        Set<String> antibiotics = new HashSet<>();
        for (JsonNode entry : node.get("entries")) {
            EntryLine line = entry(code, entry, path);
            if (!positions.add(line.position())) {
                throw new ConfigLoadException(positionTwice(code, line.position(), path));
            }
            if (line.antibioticCode() != null && !antibiotics.add(line.antibioticCode())) {
                throw new ConfigLoadException(antibioticTwice(code, line.antibioticCode(), path));
            }
            entries.add(line);
        }
        entries.sort((left, right) -> Integer.compare(left.position(), right.position()));
        List<ExclusionLine> exclusions = new ArrayList<>();
        Set<ExclusionLine> seen = new HashSet<>();
        for (JsonNode exclusion : node.get("exclusions")) {
            if (!exclusion.isObject()
                    || !EXCLUSION_KEYS.equals(Set.copyOf(exclusion.propertyNames()))
                    || !isCode(exclusion.get("antibioticCode"))
                    || !isCode(exclusion.get("organismCode"))) {
                throw new ConfigLoadException(shape(path));
            }
            ExclusionLine line = new ExclusionLine(
                    exclusion.get("antibioticCode").asString(),
                    exclusion.get("organismCode").asString());
            if (!seen.add(line)) {
                throw new ConfigLoadException(exclusionTwice(code, line.antibioticCode(), line.organismCode(), path));
            }
            exclusions.add(line);
        }
        return new CardEntry(
                code,
                name.asString(),
                node.get("active").booleanValue(),
                order,
                List.copyOf(groups),
                entries,
                exclusions);
    }

    private static EntryLine entry(String card, JsonNode entry, String path) {
        if (!entry.isObject() || !entry.path("entryKind").isString()) {
            throw new ConfigLoadException(shape(path));
        }
        String kind = entry.get("entryKind").asString();
        boolean antibiotic = AstCards.EntryKind.ANTIBIOTIC.name().equals(kind);
        boolean screen = AstCards.EntryKind.SCREEN.name().equals(kind);
        if (!antibiotic && !screen) {
            throw new ConfigLoadException(shape(path));
        }
        Set<String> keys = antibiotic ? ANTIBIOTIC_ENTRY_KEYS : SCREEN_ENTRY_KEYS;
        if (!keys.equals(Set.copyOf(entry.propertyNames()))) {
            throw new ConfigLoadException(shape(path));
        }
        JsonNode position = entry.get("position");
        JsonNode urineOnly = entry.get("urineOnly");
        if (!position.isIntegralNumber()
                || !position.canConvertToInt()
                || position.intValue() < 1
                || !urineOnly.isBoolean()
                || !isCode(entry.get(antibiotic ? "antibioticCode" : "screenTestCode"))) {
            throw new ConfigLoadException(shape(path));
        }
        if (screen && urineOnly.booleanValue()) {
            throw new ConfigLoadException(urineOnlyOnScreen(card, position.intValue(), path));
        }
        return new EntryLine(
                position.intValue(),
                antibiotic ? AstCards.EntryKind.ANTIBIOTIC : AstCards.EntryKind.SCREEN,
                antibiotic ? entry.get("antibioticCode").asString() : null,
                screen ? entry.get("screenTestCode").asString() : null,
                urineOnly.booleanValue());
    }

    private static boolean isCode(JsonNode node) {
        return node != null
                && node.isString()
                && ReferenceReleaseReader.CODE.matcher(node.asString()).matches();
    }
}
