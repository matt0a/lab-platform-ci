package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.AstCards;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The cards parser, {@link CardReleaseFile} (main-application plan, stage 6, 5e (d); step M6.7), on the fixture cards
 * ({@link CardsFixture#standalone}) built in memory: no files, no database. Key sets closed at file, card, entry and
 * exclusion level (Erratum 2 to 5e, E29); the inputs of M6.7's planted faults 1 and 2 (urine-only on a screen entry; an
 * antibiotic twice on one card; E40); a card name is never blank (E42); entries returned in the card's printed order;
 * the values of the five declared reference fields, rows 7 and 9 apart.
 */
class CardReleaseFileTest {

    private static final String PATH = "reference/cards.json";

    @Test
    void theFixtureCardsAreReadWithEntriesInPrintedOrderAndTheirReferences() {
        ObjectNode file = CardsFixture.standalone();

        List<CardReleaseFile.CardEntry> cards = CardReleaseFile.parse(file, PATH);

        assertThat(cards)
                .extracting(CardReleaseFile.CardEntry::code, CardReleaseFile.CardEntry::order)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(CardsFixture.GN, 0),
                        org.assertj.core.groups.Tuple.tuple(CardsFixture.GP, 1));
        assertThat(cards.get(1).entries())
                .as("TEST_GP1's file lists positions 3, 1, 2, 4")
                .extracting(CardReleaseFile.EntryLine::position)
                .containsExactly(1, 2, 3, 4);
        assertThat(cards.get(0).entries().get(4).urineOnly()).isTrue();
        assertThat(cards.get(0).entries().get(5).kind()).isEqualTo(AstCards.EntryKind.SCREEN);
        ReferenceReleaseReader.Parsed parsed = CardReleaseFile.forReader(cards);
        assertThat(parsed.codes()).containsExactly(CardsFixture.GN, CardsFixture.GP);
        assertThat(parsed.lists())
                .containsOnlyKeys(ReferenceFields.TargetList.AST_CARD)
                .containsEntry(ReferenceFields.TargetList.AST_CARD, Set.of(CardsFixture.GN, CardsFixture.GP));
        assertThat(parsed.references())
                .as("rows 6 to 10, an entry's antibiotics (row 7) apart from an exclusion's (row 9)")
                .isEqualTo(Map.of(
                        ReferenceFields.CARD_GROUPS,
                        List.of("ENTEROBACTERALES", "S_AUREUS", "E_FAECALIS_FAECIUM"),
                        ReferenceFields.CARD_ENTRY_ANTIBIOTIC,
                        List.of("AMP", "SXT", "CIP", "GEN", "NIT", "OXA", "VAN", "LNZ"),
                        ReferenceFields.CARD_ENTRY_SCREEN_TEST,
                        List.of(ScreeningTestsFixture.SCREEN_A, ScreeningTestsFixture.SCREEN_B),
                        ReferenceFields.CARD_EXCLUSION_ANTIBIOTIC,
                        List.of("AMP", "OXA"),
                        ReferenceFields.CARD_EXCLUSION_ORGANISM,
                        List.of("KLEBSIELLA_PNEUMONIAE", "ENTEROCOCCUS_FAECALIS")));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "an unknown file key",
                "an unknown card key",
                "an unknown entry key",
                "an unknown exclusion key",
                "an antibiotic entry with a screen code",
                "a position of 0",
                "an unknown entry kind",
                "a group that is not a code",
                "an empty card name",
                "no cards array",
                "a position of 1.5",
                "a position of \"1\"",
                "a position of 2147483648",
                "a urineOnly that is not a boolean",
                "an active that is not a boolean"
            })
    void aFileOfTheWrongShapeIsRefused(String change) {
        ObjectNode file = CardsFixture.standalone();
        ObjectNode card = (ObjectNode) file.get("cards").get(0);
        ObjectNode entry = (ObjectNode) card.get("entries").get(0);
        switch (change) {
            case "an unknown file key" -> file.put("rank", 1);
            case "an unknown card key" -> card.put("rank", 1);
            case "an unknown entry key" -> entry.put("rank", 1);
            case "an unknown exclusion key" ->
                ((ObjectNode) card.get("exclusions").get(0)).put("rank", 1);
            case "an antibiotic entry with a screen code" ->
                entry.put("screenTestCode", ScreeningTestsFixture.SCREEN_A);
            case "a position of 0" -> entry.put("position", 0);
            case "an unknown entry kind" -> entry.put("entryKind", "PANEL");
            case "a group that is not a code" -> ((ArrayNode) card.get("groups")).add("enterobacterales");
            case "an empty card name" -> card.put("name", "");
            case "no cards array" -> file.remove("cards");
            // Review round 1, finding 7: the position must be a whole JSON number that fits an int.
            case "a position of 1.5" -> entry.put("position", 1.5);
            case "a position of \"1\"" -> entry.put("position", "1");
            case "a position of 2147483648" -> entry.put("position", 2147483648L);
            case "a urineOnly that is not a boolean" -> entry.put("urineOnly", "false");
            case "an active that is not a boolean" -> card.put("active", "true");
            default -> throw new IllegalArgumentException(change);
        }

        assertThatThrownBy(() -> CardReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CardReleaseFile.shape(PATH));
    }

    /**
     * A card name that is only spaces, only no-break spaces (alone or among spaces) or only a zero-width space is refused
     * with the fixed blank message naming the field's pointer and no text (Erratum 2 to 5e, E42).
     */
    @ParameterizedTest(name = "[{index}]")
    @ValueSource(strings = {"   ", "\u00A0", " \u00A0 ", "\u200B"})
    void aBlankCardNameIsRefusedNamingThePointerOnly(String value) {
        ObjectNode file = CardsFixture.standalone();
        ((ObjectNode) file.get("cards").get(1)).put("name", value);

        assertThatThrownBy(() -> CardReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.blankText(PATH, "/cards/1/name"));
    }

    /**
     * A card name over {@link ReferenceReleaseReader#TEXT_LIMIT} characters is refused with the fixed message naming the
     * field's pointer and no text (unit M6-U2b's code review, round 1, finding 2), before R7's CHECK would refuse the
     * row and put the name into the start's error.
     */
    @Test
    void aCardNameOverTheLimitIsRefusedNamingThePointerOnly() {
        ObjectNode file = CardsFixture.standalone();
        ((ObjectNode) file.get("cards").get(1)).put("name", "q".repeat(ReferenceReleaseReader.TEXT_LIMIT + 1));

        assertThatThrownBy(() -> CardReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.textTooLong(PATH, "/cards/1/name"))
                .hasMessageNotContaining("qqqq");
    }

    /**
     * The limit itself is allowed, and characters are counted as PostgreSQL counts them (code points): a card name of
     * exactly {@link ReferenceReleaseReader#TEXT_LIMIT} characters and another of 150 characters outside the Basic
     * Multilingual Plane (300 Java {@code char}s, which a count of {@code String.length()} would refuse) are read.
     */
    @Test
    void aCardNameOfExactlyTheLimitIsReadCountingCodePoints() {
        String atTheLimit = "q".repeat(ReferenceReleaseReader.TEXT_LIMIT);
        String wide = "\uD835\uDC1A".repeat(150);
        ObjectNode file = CardsFixture.standalone();
        ((ObjectNode) file.get("cards").get(0)).put("name", atTheLimit);
        ((ObjectNode) file.get("cards").get(1)).put("name", wide);
        assertThat(wide).hasSize(300);

        assertThat(CardReleaseFile.parse(file, PATH))
                .extracting(CardReleaseFile.CardEntry::name)
                .containsExactly(atTheLimit, wide);
    }

    /** M6.7's planted fault 1, as an input (E40): urine-only on a screen entry is refused. */
    @Test
    void urineOnlyOnAScreenEntryIsRefused() {
        ObjectNode file = CardsFixture.standalone();
        ((ObjectNode) file.get("cards").get(0).get("entries").get(5)).put("urineOnly", true);

        assertThatThrownBy(() -> CardReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CardReleaseFile.urineOnlyOnScreen(CardsFixture.GN, 6, PATH));
    }

    /** M6.7's planted fault 2, as an input (E40): an antibiotic twice on one card is refused. */
    @Test
    void anAntibioticTwiceOnOneCardIsRefused() {
        ObjectNode file = CardsFixture.standalone();
        ((ObjectNode) file.get("cards").get(0).get("entries").get(1)).put("antibioticCode", "AMP");

        assertThatThrownBy(() -> CardReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CardReleaseFile.antibioticTwice(CardsFixture.GN, "AMP", PATH));
    }

    @Test
    void aPositionAGroupAnExclusionACardOrACardNameTwiceIsRefused() {
        ObjectNode position = CardsFixture.standalone();
        ((ObjectNode) position.get("cards").get(0).get("entries").get(1)).put("position", 1);
        assertThatThrownBy(() -> CardReleaseFile.parse(position, PATH))
                .hasMessage(CardReleaseFile.positionTwice(CardsFixture.GN, 1, PATH));

        ObjectNode group = CardsFixture.standalone();
        ((ArrayNode) group.get("cards").get(1).get("groups")).add("S_AUREUS");
        assertThatThrownBy(() -> CardReleaseFile.parse(group, PATH))
                .hasMessage(CardReleaseFile.groupTwice(CardsFixture.GP, "S_AUREUS", PATH));

        ObjectNode exclusion = CardsFixture.standalone();
        ((ArrayNode) exclusion.get("cards").get(0).get("exclusions"))
                .addObject()
                .put("antibioticCode", "AMP")
                .put("organismCode", "KLEBSIELLA_PNEUMONIAE");
        assertThatThrownBy(() -> CardReleaseFile.parse(exclusion, PATH))
                .hasMessage(CardReleaseFile.exclusionTwice(CardsFixture.GN, "AMP", "KLEBSIELLA_PNEUMONIAE", PATH));

        ObjectNode card = CardsFixture.standalone();
        ((ObjectNode) card.get("cards").get(1)).put("code", CardsFixture.GN);
        assertThatThrownBy(() -> CardReleaseFile.parse(card, PATH))
                .hasMessage(CardReleaseFile.cardTwice(CardsFixture.GN, PATH));

        ObjectNode name = CardsFixture.standalone();
        ((ObjectNode) name.get("cards").get(1)).put("name", "Test Gram-negative card 1 (test only)");
        assertThatThrownBy(() -> CardReleaseFile.parse(name, PATH))
                .hasMessage(CardReleaseFile.cardNameTwice(CardsFixture.GP, PATH))
                .hasMessageNotContaining("Gram-negative");
    }
}
