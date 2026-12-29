package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import gy.gov.moh.nphrl.labplatform.config.ScreeningTests;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The screening-tests parser, {@link ScreeningTestReleaseFile} (main-application plan, stage 6, step M6.6), on JSON
 * built here: no files, no database. Its key sets are closed at file and at entry level (Erratum 2 to 5e, E29);
 * each code and each name once; a name is never blank (E42). The entries are test-only.
 */
class ScreeningTestReleaseFileTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PATH = "reference/screening-tests.json";

    @Test
    void aWellFormedFileIsReadInFileOrderWithItsReferences() {
        ObjectNode file = valid();

        List<ScreeningTestReleaseFile.Entry> entries = ScreeningTestReleaseFile.parse(file, PATH);

        assertThat(entries)
                .extracting(ScreeningTestReleaseFile.Entry::code, ScreeningTestReleaseFile.Entry::order)
                .containsExactly(tuple("TEST_SCREEN_A", 0), tuple("TEST_SCREEN_B", 1));
        assertThat(entries.getFirst().resultKind()).isEqualTo(ScreeningTests.ResultKind.POS_NEG);
        ReferenceReleaseReader.Parsed parsed = ScreeningTestReleaseFile.forReader(entries);
        assertThat(parsed.codes()).containsExactly("TEST_SCREEN_A", "TEST_SCREEN_B");
        assertThat(parsed.lists())
                .containsOnlyKeys(ReferenceFields.TargetList.SCREEN_TEST)
                .containsEntry(ReferenceFields.TargetList.SCREEN_TEST, Set.of("TEST_SCREEN_A", "TEST_SCREEN_B"));
        assertThat(parsed.references())
                .as("row 4: every relatesToMarker that is not null")
                .containsExactly(Map.entry(ReferenceFields.SCREEN_TEST_RELATES_TO_MARKER, List.of("ESBL")));
    }

    /**
     * A name that is only spaces, only no-break spaces (alone or among spaces) or only a zero-width space is refused
     * with the fixed blank message naming the field's pointer and no text (Erratum 2 to 5e, E42): the check reads
     * the scan's normalised copy, so the last three, which {@code String.isBlank()} passes, are refused too. An empty
     * name is refused by the entry's shape check (above).
     */
    @ParameterizedTest(name = "[{index}]")
    @ValueSource(strings = {"   ", "\u00A0", " \u00A0 ", "\u200B"})
    void aBlankNameIsRefusedNamingThePointerOnly(String value) {
        ObjectNode file = valid();
        ((ObjectNode) file.get("screeningTests").get(1)).put("name", value);

        assertThatThrownBy(() -> ScreeningTestReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.blankText(PATH, "/screeningTests/1/name"));
    }

    /**
     * A name over {@link ReferenceReleaseReader#TEXT_LIMIT} characters is refused with the fixed message naming the
     * field's pointer and no text (unit M6-U2b's code review, round 1, finding 2), before R6's CHECK would refuse the
     * row and put the name into the start's error.
     */
    @Test
    void aNameOverTheLimitIsRefusedNamingThePointerOnly() {
        ObjectNode file = valid();
        ((ObjectNode) file.get("screeningTests").get(1)).put("name", "q".repeat(ReferenceReleaseReader.TEXT_LIMIT + 1));

        assertThatThrownBy(() -> ScreeningTestReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.textTooLong(PATH, "/screeningTests/1/name"))
                .hasMessageNotContaining("qqqq");
    }

    /**
     * The limit itself is allowed, and characters are counted as PostgreSQL counts them (code points): a name of
     * exactly {@link ReferenceReleaseReader#TEXT_LIMIT} characters and another of 150 characters outside the Basic
     * Multilingual Plane (300 Java {@code char}s, which a count of {@code String.length()} would refuse) are read.
     */
    @Test
    void aNameOfExactlyTheLimitIsReadCountingCodePoints() {
        String atTheLimit = "q".repeat(ReferenceReleaseReader.TEXT_LIMIT);
        String wide = "\uD835\uDC1A".repeat(150);
        ObjectNode file = valid();
        ((ObjectNode) file.get("screeningTests").get(0)).put("name", atTheLimit);
        ((ObjectNode) file.get("screeningTests").get(1)).put("name", wide);
        assertThat(wide).hasSize(300);

        assertThat(ScreeningTestReleaseFile.parse(file, PATH))
                .extracting(ScreeningTestReleaseFile.Entry::name)
                .containsExactly(atTheLimit, wide);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "an unknown file key",
                "an unknown entry key",
                "an entry without relatesToMarker",
                "a result kind that is not POS_NEG",
                "an empty name",
                "a lower-case code",
                "a marker that is not a code",
                "no screeningTests array"
            })
    void aFileOfTheWrongShapeIsRefused(String change) {
        ObjectNode file = valid();
        ObjectNode first = (ObjectNode) file.get("screeningTests").get(0);
        switch (change) {
            case "an unknown file key" -> file.put("rank", 1);
            case "an unknown entry key" -> first.put("rank", 1);
            case "an entry without relatesToMarker" -> first.remove("relatesToMarker");
            case "a result kind that is not POS_NEG" -> first.put("resultKind", "NUMERIC");
            case "an empty name" -> first.put("name", "");
            case "a lower-case code" -> first.put("code", "test_screen_a");
            case "a marker that is not a code" -> first.put("relatesToMarker", "esbl test");
            case "no screeningTests array" -> file.remove("screeningTests");
            default -> throw new IllegalArgumentException(change);
        }

        assertThatThrownBy(() -> ScreeningTestReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ScreeningTestReleaseFile.shape(PATH));
    }

    @Test
    void aCodeTwiceAndANameTwiceAreRefusedNamingTheCodeOnly() {
        ObjectNode twice = valid();
        ((ObjectNode) twice.get("screeningTests").get(1)).put("code", "TEST_SCREEN_A");
        assertThatThrownBy(() -> ScreeningTestReleaseFile.parse(twice, PATH))
                .hasMessage(ScreeningTestReleaseFile.codeTwice("TEST_SCREEN_A", PATH));

        ObjectNode sameName = valid();
        ((ObjectNode) sameName.get("screeningTests").get(1)).put("name", "Test screen A (test only)");
        assertThatThrownBy(() -> ScreeningTestReleaseFile.parse(sameName, PATH))
                .hasMessage(ScreeningTestReleaseFile.nameTwice("TEST_SCREEN_B", PATH))
                .hasMessageNotContaining("Test screen A");
    }

    private static ObjectNode valid() {
        ObjectNode file = JSON.createObjectNode();
        file.put("x-illustrative", "Illustrative values (Decision D12): a test-only release.");
        file.putObject("x-release")
                .put("number", 1)
                .put("approvedByRole", "BIOINFORMATICS_OFFICER")
                .put("approvedOn", "2026-12-21")
                .put("confirmed", false)
                .put("note", "A test-only release.");
        ArrayNode tests = file.putArray("screeningTests");
        tests.addObject()
                .put("code", "TEST_SCREEN_A")
                .put("name", "Test screen A (test only)")
                .put("resultKind", "POS_NEG")
                .put("relatesToMarker", "ESBL")
                .put("active", true);
        tests.addObject()
                .put("code", "TEST_SCREEN_B")
                .put("name", "Test screen B (test only)")
                .put("resultKind", "POS_NEG")
                .putNull("relatesToMarker")
                .put("active", true);
        return file;
    }
}
