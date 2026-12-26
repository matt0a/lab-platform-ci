package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.nio.file.Files;
import java.util.function.Consumer;
import java.util.function.Predicate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The card fixture of M6.7's tests (main-application plan, stage 6, 5e (i): "Tests use invented fixture releases (cards
 * {@code TEST_GN1}, {@code TEST_GP1}; organisms from release 1)", never the provisional real lists): the one helper that
 * writes card entries, so that no test defines the file's format. Two invented cards, marked as test data; their
 * entries are antibiotics of the shipped illustrative list and the test-only screens of {@link ScreeningTestsFixture}
 * (a tree that is loaded must hold that fixture release too):
 *
 * <ul>
 *   <li>{@value #GN}, serving {@code ENTEROBACTERALES}: five antibiotics and one screen, in its printed order AMP, SXT,
 *       CIP, GEN, NIT (urine-only), {@code TEST_SCREEN_A}, so its order is not the codes' order; one expected exclusion,
 *       AMP for {@code KLEBSIELLA_PNEUMONIAE}.
 *   <li>{@value #GP}, serving {@code S_AUREUS} and {@code E_FAECALIS_FAECIUM}: OXA, VAN, LNZ and {@code TEST_SCREEN_B},
 *       written in the file out of their printed order (positions 3, 1, 2, 4), so a reader that kept the file's order
 *       would show it; one expected exclusion, OXA for {@code ENTEROCOCCUS_FAECALIS}.
 * </ul>
 *
 * No card release ships in stage 6 (M6-Q7), so a tree has no cards file until a test adds one; the cases read their
 * numbers from the tree ({@link #currentNumber}), never as literals. These are test fixtures only: they describe no real
 * card, and nothing here names an antibiotic as a choice, ranks antibiotics or gives advice (D51).
 */
final class CardsFixture {

    /** The test-only Gram-negative card. */
    static final String GN = "TEST_GN1";

    /** The test-only Gram-positive card (also the "leaves out" code: E37, no shipped file names it). */
    static final String GP = "TEST_GP1";

    /** A third test-only card, added by a later release only (no shipped file names it). */
    static final String GN2 = "TEST_GN2";

    /** A test-only retired card (no shipped file names it): the cards endpoint's case (M6.9; Erratum 3 to 5e, E63). */
    static final String GP2 = "TEST_GP2";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private CardsFixture() {}

    /** The edit of the first fixture card release for {@code tree} (appended to a current cards file if one exists). */
    static Consumer<ObjectNode> release(ConfigTree tree) {
        boolean shipped = Files.exists(tree.path(ReferenceReleaseReader.currentFile(ReferenceKind.CARDS)));
        return file -> addBoth(shipped ? (ArrayNode) file.get("cards") : file.putArray("cards"));
    }

    /**
     * The edit that makes sure a release holds the two fixture cards: it adds them (creating the array in a first
     * release) unless {@value #GN} is already listed, so it may be applied to every release of a tree.
     */
    static Consumer<ObjectNode> ensured() {
        return file -> {
            ArrayNode cards = file.has("cards") ? (ArrayNode) file.get("cards") : file.putArray("cards");
            for (JsonNode card : cards) {
                if (card.get("code").asString().equals(GN)) {
                    return;
                }
            }
            addBoth(cards);
        };
    }

    /** A whole cards release 1 with the two fixture cards, built in memory (for the parser's tests: no files). */
    static ObjectNode standalone() {
        ObjectNode file = JSON.createObjectNode();
        file.put("x-illustrative", ConfigTree.FIXTURE_ILLUSTRATIVE_NOTE);
        file.putObject(ConfigTree.RELEASE_HEADER)
                .put("number", 1)
                .put("approvedByRole", "BIOINFORMATICS_OFFICER")
                .put("approvedOn", "2026-12-21")
                .put("confirmed", false)
                .put("note", "A test-only fixture release.");
        ensured().accept(file);
        return file;
    }

    /** The edit that changes the card {@code code}. */
    static Consumer<ObjectNode> card(String code, Consumer<ObjectNode> change) {
        return file -> {
            for (JsonNode card : file.get("cards")) {
                if (card.get("code").asString().equals(code)) {
                    change.accept((ObjectNode) card);
                }
            }
        };
    }

    /** The edit that changes the entry at {@code position} of the card {@code code}. */
    static Consumer<ObjectNode> entryAt(String code, int position, Consumer<ObjectNode> change) {
        return card(code, card -> {
            for (JsonNode entry : card.get("entries")) {
                if (entry.get("position").intValue() == position) {
                    change.accept((ObjectNode) entry);
                }
            }
        });
    }

    /** The edit that changes the first exclusion of the card {@code code}. */
    static Consumer<ObjectNode> firstExclusion(String code, Consumer<ObjectNode> change) {
        return card(
                code, card -> change.accept((ObjectNode) card.get("exclusions").get(0)));
    }

    /** The edit that removes the entry at {@code position} of the card {@code code}. */
    static Consumer<ObjectNode> removingEntryAt(String code, int position) {
        return card(
                code,
                card -> remove(
                        (ArrayNode) card.get("entries"),
                        entry -> entry.get("position").intValue() == position));
    }

    /** The edit that removes {@code group} from the groups of the card {@code code}. */
    static Consumer<ObjectNode> removingGroup(String code, String group) {
        return card(
                code,
                card -> remove(
                        (ArrayNode) card.get("groups"), node -> node.asString().equals(group)));
    }

    /** The edit that removes every exclusion of the card {@code code}. */
    static Consumer<ObjectNode> removingExclusions(String code) {
        return card(code, card -> card.putArray("exclusions"));
    }

    /** The edit that removes the card {@code code} (so the release leaves it out). */
    static Consumer<ObjectNode> removingCard(String code) {
        return file -> remove(
                (ArrayNode) file.get("cards"),
                card -> card.get("code").asString().equals(code));
    }

    /** The edit that adds the test-only {@value #GN2}, last: one group, one antibiotic entry, no exclusion. */
    static Consumer<ObjectNode> addingGn2() {
        return file -> {
            ObjectNode card = card(
                    (ArrayNode) file.get("cards"), GN2, "Test Gram-negative card 2 (test only)", "ENTEROBACTERALES");
            antibiotic(card.putArray("entries"), 1, "AMP", false);
            card.putArray("exclusions");
        };
    }

    /**
     * The edit that adds the test-only {@value #GP2}, last and <b>retired</b> ({@code active} false): one group, one
     * antibiotic entry, no exclusion. For the cards endpoint's case (M6.9; Erratum 3 to 5e, E63): a retired card is
     * answered, with {@code active} false.
     */
    static Consumer<ObjectNode> addingRetiredGp2() {
        return file -> {
            ObjectNode card =
                    card((ArrayNode) file.get("cards"), GP2, "Test Gram-positive card 2 (test only)", "S_AUREUS");
            card.put("active", false);
            antibiotic(card.putArray("entries"), 1, "VAN", false);
            card.putArray("exclusions");
        };
    }

    /** The edit that swaps the places of the cards {@code first} and {@code second} in the file (their order). */
    static Consumer<ObjectNode> swapping(String first, String second) {
        return file -> {
            ArrayNode cards = (ArrayNode) file.get("cards");
            int a = -1;
            int b = -1;
            for (int i = 0; i < cards.size(); i++) {
                String code = cards.get(i).get("code").asString();
                a = code.equals(first) ? i : a;
                b = code.equals(second) ? i : b;
            }
            JsonNode atA = cards.get(a);
            cards.set(a, cards.get(b));
            cards.set(b, atA);
        };
    }

    /** The cards release number of the tree's current file; 0 when the tree has none (the case in stage 6). */
    static int currentNumber(ConfigTree tree) {
        String current = ReferenceReleaseReader.currentFile(ReferenceKind.CARDS);
        return Files.exists(tree.path(current))
                ? tree.read(current).at("/x-release/number").intValue()
                : 0;
    }

    private static void addBoth(ArrayNode cards) {
        ObjectNode gn = card(cards, GN, "Test Gram-negative card 1 (test only)", "ENTEROBACTERALES");
        ArrayNode gnEntries = gn.putArray("entries");
        antibiotic(gnEntries, 1, "AMP", false);
        antibiotic(gnEntries, 2, "SXT", false);
        antibiotic(gnEntries, 3, "CIP", false);
        antibiotic(gnEntries, 4, "GEN", false);
        antibiotic(gnEntries, 5, "NIT", true);
        screen(gnEntries, 6, ScreeningTestsFixture.SCREEN_A);
        gn.putArray("exclusions").addObject().put("antibioticCode", "AMP").put("organismCode", "KLEBSIELLA_PNEUMONIAE");

        ObjectNode gp = card(cards, GP, "Test Gram-positive card 1 (test only)", "S_AUREUS", "E_FAECALIS_FAECIUM");
        ArrayNode gpEntries = gp.putArray("entries");
        antibiotic(gpEntries, 3, "LNZ", false);
        antibiotic(gpEntries, 1, "OXA", false);
        antibiotic(gpEntries, 2, "VAN", false);
        screen(gpEntries, 4, ScreeningTestsFixture.SCREEN_B);
        gp.putArray("exclusions").addObject().put("antibioticCode", "OXA").put("organismCode", "ENTEROCOCCUS_FAECALIS");
    }

    private static ObjectNode card(ArrayNode cards, String code, String name, String... groups) {
        ObjectNode card = cards.addObject();
        card.put("code", code);
        card.put("name", name);
        card.put("active", true);
        ArrayNode list = card.putArray("groups");
        for (String group : groups) {
            list.add(group);
        }
        return card;
    }

    private static void antibiotic(ArrayNode entries, int position, String code, boolean urineOnly) {
        entries.addObject()
                .put("position", position)
                .put("entryKind", "ANTIBIOTIC")
                .put("antibioticCode", code)
                .put("urineOnly", urineOnly);
    }

    private static void screen(ArrayNode entries, int position, String code) {
        entries.addObject()
                .put("position", position)
                .put("entryKind", "SCREEN")
                .put("screenTestCode", code)
                .put("urineOnly", false);
    }

    private static void remove(ArrayNode list, Predicate<JsonNode> match) {
        for (int i = list.size() - 1; i >= 0; i--) {
            if (match.test(list.get(i))) {
                list.remove(i);
            }
        }
    }
}
