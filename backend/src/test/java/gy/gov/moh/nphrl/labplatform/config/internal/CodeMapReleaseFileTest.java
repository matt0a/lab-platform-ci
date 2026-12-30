package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.CodeNormaliser;
import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes.CodeKind;
import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes.CodeSystem;
import gy.gov.moh.nphrl.labplatform.config.internal.CodeMapReleaseFile.Direction;
import gy.gov.moh.nphrl.labplatform.config.internal.CodeMapReleaseFile.MapEntry;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The code-maps release file's parser (main-application plan, stage 6, 5e (g); step M6.8), on the test-only fixture
 * ({@link CodeMapsFixture}): the entries in file order with their normalised values, the values of rows 11 to 17 apart,
 * closed key sets at every level (Erratum 2 to 5e, E29), and the rules a release keeps, M6.8's planted faults 1 and 3
 * among them as inputs (Erratum 2 to 5e, E40). Every message names the file and at most a kind, a system, a code and
 * pointers, never an outside value. Expected values are written out by hand.
 */
class CodeMapReleaseFileTest {

    private static final String PATH = "reference/code-maps.json";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void theFixtureIsReadInFileOrderWithTheValuesOfEachRowApart() {
        List<MapEntry> entries = CodeMapReleaseFile.parse(CodeMapsFixture.standalone(JSON), PATH);

        assertThat(entries)
                .extracting(
                        MapEntry::index,
                        MapEntry::codeKind,
                        MapEntry::codeSystem,
                        MapEntry::externalValue,
                        MapEntry::normalisedValue,
                        MapEntry::platformCode,
                        MapEntry::direction)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                0, CodeKind.ANTIBIOTIC, CodeSystem.WHONET, "TST-AMP", "tst-amp", "AMP", Direction.BOTH),
                        org.assertj.core.groups.Tuple.tuple(
                                1, CodeKind.ANTIBIOTIC, CodeSystem.WHONET, "TST-CIP", "tst-cip", "CIP", Direction.BOTH),
                        org.assertj.core.groups.Tuple.tuple(
                                2, CodeKind.ANTIBIOTIC, CodeSystem.WHONET, "TST-GEN", "tst-gen", "GEN", Direction.BOTH),
                        org.assertj.core.groups.Tuple.tuple(
                                3,
                                CodeKind.ORGANISM,
                                CodeSystem.VITEK_NAME,
                                "Test organism name A (test only)",
                                "test organism name a (test only)",
                                "ESCHERICHIA_COLI",
                                Direction.INBOUND));

        ReferenceReleaseReader.Parsed parsed = CodeMapReleaseFile.forReader(entries);
        assertThat(parsed.codes()).as("a code map has no code of its own").isEmpty();
        assertThat(parsed.lists()).as("and no code list").isEmpty();
        assertThat(parsed.references())
                .isEqualTo(Map.of(
                        ReferenceFields.CODE_MAP_ORGANISM, List.of("ESCHERICHIA_COLI"),
                        ReferenceFields.CODE_MAP_ANTIBIOTIC, List.of("AMP", "CIP", "GEN"),
                        ReferenceFields.CODE_MAP_FACILITY, List.of(),
                        ReferenceFields.CODE_MAP_AST_CARD, List.of(),
                        ReferenceFields.CODE_MAP_SCREEN_TEST, List.of(),
                        ReferenceFields.CODE_MAP_EXPERT_PHENOTYPE, List.of(),
                        ReferenceFields.CODE_MAP_EXPERT_CONFIDENCE, List.of()));
    }

    static Stream<Arguments> shapes() {
        return Stream.of(
                Arguments.of("an unknown top-level key", edit(file -> file.put("comment", "x"))),
                Arguments.of("no maps array", edit(file -> file.remove("maps"))),
                Arguments.of("maps not an array", edit(file -> file.put("maps", "x"))),
                Arguments.of("an entry not an object", edit(file -> maps(file).add("x"))),
                Arguments.of("an unknown entry key", entry(0, e -> e.put("note", "x"))),
                Arguments.of("an entry without direction", entry(0, e -> e.remove("direction"))),
                Arguments.of("an unknown code kind", entry(0, e -> e.put("codeKind", "PATIENT"))),
                Arguments.of("an unknown code system", entry(0, e -> e.put("codeSystem", "LOINC"))),
                Arguments.of("an unknown direction", entry(0, e -> e.put("direction", "OUT"))),
                Arguments.of("an outside value that is not text", entry(0, e -> e.put("externalValue", 7))),
                Arguments.of("a platform code in lower case", entry(0, e -> e.put("platformCode", "amp"))),
                Arguments.of(
                        "an organism code in the facility format",
                        entry(3, e -> e.put("platformCode", "1ESCHERICHIA"))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("shapes")
    void aFileOfTheWrongShapeIsRefused(String name, ObjectNode file) {
        assertThatThrownBy(() -> CodeMapReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CodeMapReleaseFile.shape(PATH));
    }

    @Test
    void anOutsideValueOf200CharactersAndAFacilityCodeInItsOwnFormatAreRead() {
        ObjectNode file = CodeMapsFixture.standalone(JSON);
        ((ObjectNode) maps(file).get(0)).put("externalValue", "T".repeat(200));
        CodeMapsFixture.adding("FACILITY", "DISALAB", "TST-FAC-1", "TEST-1", "INBOUND")
                .accept(file);

        assertThat(CodeMapReleaseFile.parse(file, PATH)).hasSize(5);
    }

    // ---- Erratum 3 to 5e, E61: the column's limits in code points, each refused by its pointer ----

    /** An outside value of 201 code points is refused with its own length message, naming its pointer only. */
    @Test
    void anOutsideValueOf201CodePointsIsRefusedByItsPointer() {
        ObjectNode file = entry(1, e -> e.put("externalValue", "T".repeat(201)));

        assertThatThrownBy(() -> CodeMapReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CodeMapReleaseFile.externalTooLong(1, PATH))
                .hasMessageNotContaining("TTT");

        ObjectNode notPlainEither = entry(1, e -> e.put("externalValue", "T".repeat(200) + "\u1E9E"));
        assertThatThrownBy(() -> CodeMapReleaseFile.parse(notPlainEither, PATH))
                .as("the length is checked before the form (step M6.9h)")
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CodeMapReleaseFile.externalTooLong(1, PATH));
    }

    /**
     * Unit M6-U3's code review confirm round, finding 4: Jackson 3 reads a JSON escape of a high surrogate with no partner
     * as that lone surrogate (shown first, so the case does not rest on an assumption about the reader); such a value
     * has no UTF-8 form, and is refused with a message naming its pointer only.
     */
    @Test
    void anOutsideValueHoldingAnUnpairedSurrogateIsRefusedByItsPointer() {
        String lone = JSON.readTree("\"TST\\uD83DX\"").asString();
        assertThat(lone).hasSize(5);
        assertThat(Character.isHighSurrogate(lone.charAt(3))).isTrue();
        assertThat(Character.isLowSurrogate(lone.charAt(4))).isFalse();
        ObjectNode file = entry(2, e -> e.put("externalValue", lone));

        assertThatThrownBy(() -> CodeMapReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CodeMapReleaseFile.unpairedSurrogate(2, PATH))
                .hasMessageNotContaining("TST");
    }

    /**
     * 150 characters above U+FFFF are 150 code points (300 UTF-16 units): read, as R8's {@code length(...) <= 200}
     * holds them. Each written as an escaped surrogate pair inside a string literal: U+1D400, whose normal form is "a", so
     * the value has a plain form (Erratum 5 to 5e, E214); inward only, because it is not plain as written.
     */
    @Test
    void anOutsideValueOf150CharactersAboveUffffIsRead() {
        String value = "\uD835\uDC00".repeat(150);
        assertThat(value).hasSize(300);
        ObjectNode file = entry(1, e -> e.put("externalValue", value).put("direction", "INBOUND"));

        assertThat(CodeMapReleaseFile.parse(file, PATH).get(1).externalValue()).isEqualTo(value);
    }

    /** A normalised form of exactly 400 code points is read: 100 times U+2487, whose normal form is "(20)". */
    @Test
    void aNormalisedFormOf400CodePointsIsRead() {
        String value = "\u2487".repeat(100);
        ObjectNode file = entry(1, e -> e.put("externalValue", value).put("direction", "INBOUND"));

        String normalised = CodeMapReleaseFile.parse(file, PATH).get(1).normalisedValue();
        assertThat(normalised.codePointCount(0, normalised.length())).isEqualTo(400);
    }

    /** A normalised form of 401 code points is refused with its own message, naming the entry's pointer. */
    @Test
    void aNormalisedFormOf401CodePointsIsRefusedByItsPointer() {
        ObjectNode file = entry(1, e -> e.put("externalValue", "\uFDFA".repeat(22) + "TTTTT"));

        assertThatThrownBy(() -> CodeMapReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CodeMapReleaseFile.normalisedTooLong(1, PATH));
    }

    /**
     * A normalised form of 370 code points that is 560 UTF-16 units (190 characters above U+FFFF and 10 ligatures of 18
     * letters) is not refused for its length: the 400 limit counts code points too. It is refused by the check that comes
     * after the length, because its form is not plain (step M6.9g; Erratum 5 to 5e, E214).
     */
    @Test
    void aNormalisedFormOver400Utf16UnitsButUnder400CodePointsIsRefusedAsNotPlainNotAsTooLong() {
        String value = "\uD83D\uDE00".repeat(190) + "\uFDFA".repeat(10);
        ObjectNode file = entry(1, e -> e.put("externalValue", value));

        String normalised = CodeNormaliser.normalise(value);
        assertThat(normalised.codePointCount(0, normalised.length())).isEqualTo(370);
        assertThat(normalised).hasSize(560);
        assertThatThrownBy(() -> CodeMapReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CodeMapReleaseFile.notPlain(1, PATH));
    }

    // ---- step M6.9g: only a plain form is accepted (Erratum 5 to 5e, E212 and E214) ----

    static Stream<Arguments> valuesWithoutAPlainForm() {
        return Stream.of(
                        Arguments.of("U+1E9E", "TST-\u1E9E"),
                        Arguments.of("U+0130", "TST-\u0130"),
                        Arguments.of("U+200E", "TST-\u200EA"))
                .flatMap(value -> Stream.of(Direction.values())
                        .map(direction -> Arguments.of(value.get()[0], value.get()[1], direction)));
    }

    /** Case (f): a value whose form keeps a character outside U+0020 to U+007E is refused, whatever its direction. */
    @ParameterizedTest(name = "{0}, {2}")
    @MethodSource("valuesWithoutAPlainForm")
    void anOutsideValueWithoutAPlainFormIsRefusedByItsPointerInEveryDirection(
            String name, String value, Direction direction) {
        ObjectNode file = entry(1, e -> e.put("externalValue", value).put("direction", direction.name()));

        assertThatThrownBy(() -> CodeMapReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CodeMapReleaseFile.notPlain(1, PATH))
                .hasMessageNotContaining("TST");
    }

    /**
     * Case (g): two spellings of one outside code, mapped to two platform codes, whose forms differ, so the one-value
     * rule cannot see them as one: the file is refused at the spelling that has no plain form.
     */
    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("twoSpellingsWithTwoForms")
    void twoSpellingsWithTwoFormsAreRefusedAtTheOneWithoutAPlainForm(
            String kind, String system, String plain, String special, String first, String second) {
        ObjectNode file = CodeMapsFixture.standalone(JSON);
        CodeMapsFixture.adding(kind, system, plain, first, "INBOUND")
                .andThen(CodeMapsFixture.adding(kind, system, special, second, "INBOUND"))
                .accept(file);

        assertThatThrownBy(() -> CodeMapReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CodeMapReleaseFile.notPlain(5, PATH));
    }

    static Stream<Arguments> twoSpellingsWithTwoForms() {
        return Stream.of(
                Arguments.of("ANTIBIOTIC", "DISALAB", "TST-NIT", "TST-N\u0130T", "AMP", "CIP"),
                Arguments.of("AST_CARD", "VITEK_CODE", "AST-N401", "AST\u2012N401", "TST_CARD_A", "TST_CARD_B"));
    }

    /**
     * Cases (h) and (k): two spellings with one plain form are one value, so they cannot map to two platform codes: the
     * small sharp s and "SS"; the superscript five, which counts as its plain digit (E211, "What the rule does not do").
     */
    @ParameterizedTest
    @MethodSource("twoSpellingsWithOneForm")
    void twoSpellingsWithOnePlainFormAreOneValue(String special, String plain) {
        ObjectNode file = CodeMapsFixture.standalone(JSON);
        CodeMapsFixture.adding("ANTIBIOTIC", "DISALAB", special, "AMP", "INBOUND")
                .andThen(CodeMapsFixture.adding("ANTIBIOTIC", "DISALAB", plain, "CIP", "INBOUND"))
                .accept(file);

        assertThatThrownBy(() -> CodeMapReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CodeMapReleaseFile.valueTwice(CodeKind.ANTIBIOTIC, CodeSystem.DISALAB, 4, 5, PATH));
    }

    static Stream<Arguments> twoSpellingsWithOneForm() {
        return Stream.of(Arguments.of("TST-MA\u00DF", "TST-MASS"), Arguments.of("TST10\u2075", "TST105"));
    }

    // ---- step M6.9h: a value that is sent out is plain as written (Erratum 5 to 5e, E212 and E214) ----

    /** Two spellings of the fixture's own "TST-CIP", equal to it once normalised: a hidden and a look-alike character. */
    private static final String HIDDEN_SPACE = "TST-C\u200BIP";

    private static final String FULL_WIDTH_T = "\uFF34ST-CIP";

    static Stream<Arguments> outwardValuesNotPlainAsWritten() {
        return Stream.of(
                Arguments.of("a zero-width space", HIDDEN_SPACE, Direction.OUTBOUND),
                Arguments.of("a zero-width space", HIDDEN_SPACE, Direction.BOTH),
                Arguments.of("a full-width T", FULL_WIDTH_T, Direction.OUTBOUND),
                Arguments.of("a full-width T", FULL_WIDTH_T, Direction.BOTH));
    }

    /**
     * Case (l): refused for an entry that maps outward, by its pointer. Each value is written into the fixture's own
     * TST-CIP entry, so no other entry has the same form and only this check can refuse the file.
     */
    @ParameterizedTest(name = "{0}, {2}")
    @MethodSource("outwardValuesNotPlainAsWritten")
    void anOutwardValueNotPlainAsWrittenIsRefusedByItsPointer(String name, String value, Direction direction) {
        ObjectNode file = entry(1, e -> e.put("externalValue", value).put("direction", direction.name()));

        assertThatThrownBy(() -> CodeMapReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CodeMapReleaseFile.outwardNotPlain(1, PATH))
                .hasMessageNotContaining("IP");
    }

    /** Case (m), the control: the same two values are read for an entry that maps inward only, by their plain form. */
    @ParameterizedTest
    @ValueSource(strings = {HIDDEN_SPACE, FULL_WIDTH_T})
    void anInwardOnlyValueNotPlainAsWrittenIsReadByItsPlainForm(String value) {
        ObjectNode file = entry(1, e -> e.put("externalValue", value).put("direction", "INBOUND"));

        MapEntry read = CodeMapReleaseFile.parse(file, PATH).get(1);
        assertThat(read.externalValue()).isEqualTo(value);
        assertThat(read.normalisedValue()).isEqualTo("tst-cip");
    }

    /**
     * Unit M6-U3's privacy review, note 2: an outside value holding a control character (U+0000 to U+001F) is refused
     * with a message naming only its pointer, before it could reach the database.
     */
    @ParameterizedTest
    @ValueSource(strings = {"TST\u0000AMP", "TST\u0001AMP", "TST\tAMP", "TST\u001FAMP"})
    void anOutsideValueHoldingAControlCharacterIsRefusedByItsPointer(String value) {
        ObjectNode file = entry(2, e -> e.put("externalValue", value));

        assertThatThrownBy(() -> CodeMapReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CodeMapReleaseFile.controlCharacter(2, PATH))
                .hasMessageNotContaining("TST");
    }

    @Test
    void anOutsideValueOfOnlySpacesAndInvisibleCharactersIsRefusedByItsPointer() {
        ObjectNode file = entry(2, e -> e.put("externalValue", " \u200B\u00AD "));

        assertThatThrownBy(() -> CodeMapReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CodeMapReleaseFile.emptyValue(2, PATH));
    }

    /** Thirty presentation-form ligatures: 30 characters in the file, 540 once NFKC writes each out. */
    @Test
    void anOutsideValueLongerThanTheColumnOnceNormalisedIsRefused() {
        ObjectNode file = entry(1, e -> e.put("externalValue", "\uFDFA".repeat(30)));

        assertThatThrownBy(() -> CodeMapReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CodeMapReleaseFile.normalisedTooLong(1, PATH));
    }

    /** M6.8's planted fault 1, as an input: one normalised value mapped to two platform codes in one release. */
    @Test
    void oneOutsideValueMappedToTwoPlatformCodesIsRefused() {
        ObjectNode file = CodeMapsFixture.standalone(JSON);
        CodeMapsFixture.adding("ANTIBIOTIC", "WHONET", "tst-amp", "OXA", "INBOUND")
                .accept(file);

        assertThatThrownBy(() -> CodeMapReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CodeMapReleaseFile.valueTwice(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, 0, 4, PATH));
    }

    /** M6.8's planted fault 3, as an input: two values differing only by an en dash and a hyphen are one value. */
    @Test
    void twoValuesDifferingOnlyByAnEnDashAndAHyphenAreOneValue() {
        ObjectNode file = CodeMapsFixture.standalone(JSON);
        CodeMapsFixture.adding("ORGANISM", "VITEK_CODE", "TST-ORG-1", "ESCHERICHIA_COLI", "INBOUND")
                .andThen(CodeMapsFixture.adding(
                        "ORGANISM", "VITEK_CODE", "TST\u2013ORG\u20131", "KLEBSIELLA_PNEUMONIAE", "INBOUND"))
                .accept(file);

        assertThatThrownBy(() -> CodeMapReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CodeMapReleaseFile.valueTwice(CodeKind.ORGANISM, CodeSystem.VITEK_CODE, 4, 5, PATH));
    }

    /**
     * Unit M6-U3's code review round 1, finding 2 (plan M6.8's inward key): the one-value rule holds among the entries
     * that map inward only, so an outward-only entry may use a value an inward entry maps (here to another platform
     * code, which then has its own outside code), and two outward-only entries may share one value, each a distinct
     * entry for the counts.
     */
    @Test
    void outwardOnlyEntriesMayShareAnOutsideValue() {
        ObjectNode file = CodeMapsFixture.standalone(JSON);
        CodeMapsFixture.adding("ANTIBIOTIC", "WHONET", "TST-AMP", "OXA", "OUTBOUND")
                .andThen(CodeMapsFixture.adding("ANTIBIOTIC", "WHONET", "TST-SHARED", "LNZ", "OUTBOUND"))
                .andThen(CodeMapsFixture.adding("ANTIBIOTIC", "WHONET", "tst-shared", "VAN", "OUTBOUND"))
                .accept(file);

        List<MapEntry> entries = CodeMapReleaseFile.parse(file, PATH);

        assertThat(entries).hasSize(7);
        assertThat(entries.stream().map(MapEntry::identity).distinct()).hasSize(7);
    }

    /** An inward entry for a value an outward-only entry already uses is still read; two inward ones are refused. */
    @Test
    void anInwardEntryAfterAnOutwardOnlyOneWithTheSameValueIsReadButNotASecondInwardOne() {
        ObjectNode file = CodeMapsFixture.standalone(JSON);
        CodeMapsFixture.adding("ANTIBIOTIC", "WHONET", "TST-SHARED", "LNZ", "OUTBOUND")
                .andThen(CodeMapsFixture.adding("ANTIBIOTIC", "WHONET", "TST-SHARED", "VAN", "INBOUND"))
                .accept(file);
        assertThat(CodeMapReleaseFile.parse(file, PATH)).hasSize(6);

        CodeMapsFixture.adding("ANTIBIOTIC", "WHONET", "tst-shared", "OXA", "BOTH")
                .accept(file);
        assertThatThrownBy(() -> CodeMapReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(CodeMapReleaseFile.valueTwice(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, 5, 6, PATH));
    }

    /** One value is one per kind and system: the same spelling in another system or kind is another entry. */
    @Test
    void theSameValueInAnotherSystemOrKindIsAnotherEntry() {
        ObjectNode file = CodeMapsFixture.standalone(JSON);
        CodeMapsFixture.adding("ANTIBIOTIC", "DISALAB", "TST-AMP", "OXA", "INBOUND")
                .andThen(CodeMapsFixture.adding("ORGANISM", "WHONET", "TST-AMP", "ESCHERICHIA_COLI", "INBOUND"))
                .accept(file);

        assertThat(CodeMapReleaseFile.parse(file, PATH)).hasSize(6);
    }

    /** At most one outside code per platform code among the entries that map outward. */
    @Test
    void aPlatformCodeWithTwoOutsideCodesOutwardIsRefused() {
        ObjectNode file = CodeMapsFixture.standalone(JSON);
        CodeMapsFixture.adding("ANTIBIOTIC", "WHONET", "TST-AMP-2", "AMP", "OUTBOUND")
                .accept(file);

        assertThatThrownBy(() -> CodeMapReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(
                        CodeMapReleaseFile.outboundTwice(CodeKind.ANTIBIOTIC, CodeSystem.WHONET, "AMP", 0, 4, PATH));
    }

    /** Many outside values may map inward to one platform code. */
    @Test
    void twoInwardValuesToOnePlatformCodeAreRead() {
        ObjectNode file = CodeMapsFixture.standalone(JSON);
        CodeMapsFixture.adding("ANTIBIOTIC", "WHONET", "TST-AMP-2", "AMP", "INBOUND")
                .accept(file);

        assertThat(CodeMapReleaseFile.parse(file, PATH)).hasSize(5);
    }

    /** An entry's text form, should a later line print one, holds no outside value. */
    @Test
    void anEntrysTextHoldsNoOutsideValue() {
        MapEntry organism =
                CodeMapReleaseFile.parse(CodeMapsFixture.standalone(JSON), PATH).get(3);

        assertThat(organism.toString())
                .isEqualTo("MapEntry[3, ORGANISM, VITEK_NAME, ESCHERICHIA_COLI, INBOUND]")
                .doesNotContainIgnoringCase("organism name a");
    }

    private static ObjectNode edit(Consumer<ObjectNode> change) {
        ObjectNode file = CodeMapsFixture.standalone(JSON);
        change.accept(file);
        return file;
    }

    private static ObjectNode entry(int index, Consumer<ObjectNode> change) {
        return edit(file -> change.accept((ObjectNode) maps(file).get(index)));
    }

    private static tools.jackson.databind.node.ArrayNode maps(ObjectNode file) {
        return (tools.jackson.databind.node.ArrayNode) file.get("maps");
    }
}
