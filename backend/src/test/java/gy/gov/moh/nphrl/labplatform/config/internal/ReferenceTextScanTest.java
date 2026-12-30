package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@link ReferenceTextScan} (main-application plan, stage 6, 5e (h); step M6.1a): every text field of a release file,
 * names included, is scanned with the main-code D51 word list, and a hit refuses the file with a fixed message naming
 * the kind, the release and the field. The refused cases are shaped like the release files of the kinds they name (a
 * markers note, an organism group label, an expert wording, an antibiotic name, a card name); the scan reads every
 * text field the same way, so the shape of a kind not yet read as releases needs no reader here.
 *
 * <p>Synthetic, test-only texts. Nothing here names an antibiotic as a choice except the refused texts, which exist to
 * be refused.
 */
class ReferenceTextScanTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String CURRENT = "reference/markers.json";

    /** The scan with the application's word list, loaded as every read loads it. */
    private static final ReferenceTextScan SCAN = ReferenceTextScan.load(new PathMatchingResourcePatternResolver());

    // ---- the word list: missing or empty stops every start ----

    @Test
    void aMissingWordListIsRefusedWithAFixedMessage() {
        assertThatThrownBy(() -> ReferenceTextScan.load(
                        new PathMatchingResourcePatternResolver()
                                .getResource("classpath:config/reference/no-such-list.txt"),
                        "config/reference/no-such-list.txt"))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceTextScan.listMissing("config/reference/no-such-list.txt"))
                .hasNoCause();
    }

    @Test
    void anEmptyWordListIsRefusedWithAFixedMessage() {
        assertThatThrownBy(() -> ReferenceTextScan.compile(List.of(), ReferenceTextScan.WORD_LIST))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceTextScan.listEmpty(ReferenceTextScan.WORD_LIST));
        assertThat(ReferenceTextScan.listEmpty("a list"))
                .isEqualTo("The reference word list holds no word: a list. Every reference release is scanned with it,"
                        + " so no start goes on without it.");
        assertThat(ReferenceTextScan.listMissing("a list"))
                .isEqualTo("The reference word list is missing from the application: a list. Every reference release"
                        + " is scanned with it, so no start goes on without it.");
        assertThat(ReferenceTextScan.markersOutOfOrder("a list"))
                .isEqualTo("The reference word list's marker lines are repeated or out of order: a list. Every"
                        + " reference release is scanned with it, so no start goes on until it is corrected.");
    }

    // ---- the normalised copy (unit M6-U1a's reviews) ----

    /**
     * Typography a pasted document brings cannot hide a word: each value is matched as its normalised copy (NFKD with
     * combining marks removed, format characters and the other default-ignorable code points removed, dashes to "-",
     * space separators and control characters to a space, white space collapsed). Escapes in the string literals keep
     * the characters visible in the source: U+2011 non-breaking hyphen, U+2013 en dash, U+00A0 no-break space, U+200B
     * zero-width space, U+00AD soft hyphen; since unit M6-U1b's review, U+034F combining grapheme joiner, U+FE0F and
     * U+E0100 variation selectors, U+180B Mongolian free variation selector, U+115F, U+1160, U+3164 and U+FFA0 Hangul
     * fillers, U+0301 combining acute accent, U+00E9 a precomposed accented letter, U+0085 next line and U+0007 bell.
     */
    @Test
    void typographicVariantsOfAListedWordAreRefused() {
        for (String text : List.of(
                "A first\u2011line agent.",
                "A first\u2013line agent.",
                "A first\u00A0line agent.",
                "Rec\u200Bommended.",
                "Tre\u00ADatment notes.",
                "A first  line agent.",
                "A first\nline agent.",
                // Unit M6-U1b's review, round 1: combining marks, the other default-ignorable code points, and
                // control characters as white space.
                "Recom\u034Fmend.",
                "First\u034F-line.",
                "Rec\uFE0Fommended.",
                "Rec\u180Bommended.",
                "Rec\uDB40\uDD00ommended.",
                "Rec\u115Fommended.",
                "Rec\u1160ommended.",
                "Rec\u3164ommended.",
                "Rec\uFFA0ommended.",
                "Treat\u0301ment notes.",
                "Tr\u00E9atment notes.",
                "A first\u0085line agent.",
                "A first\u0007line agent.")) {
            assertThat(SCAN.holdsAWord(text))
                    .as(text.codePoints()
                            .mapToObj(c -> c < 128 ? Character.toString(c) : String.format("\\u%04X", c))
                            .reduce("", String::concat))
                    .isTrue();
        }
        assertRefused(json("{\"note\": \"A first\\u2011line agent.\"}"), ReferenceKind.MARKERS, 1, "/note");
    }

    /**
     * Deliberate misses, pinned so that a change is seen: a look-alike letter of another script (here Cyrillic U+0435
     * for "e"; NFKC does not map scripts), a word written without its separator, and a word split across two fields
     * (each field is matched on its own). The lists stay as they are; catching these is not asked of this scan.
     */
    @Test
    void deliberateMissesAreNotRefused() {
        assertThat(SCAN.holdsAWord("R\u0435commended."))
                .as("Cyrillic look-alike")
                .isFalse();
        assertThat(SCAN.holdsAWord("A firstline agent.")).as("no separator").isFalse();
        assertThatCode(() -> SCAN.scan(
                        json("{\"a\": \"A first\", \"b\": \"line agent.\"}"), ReferenceKind.MARKERS, 1, CURRENT))
                .as("split across two fields")
                .doesNotThrowAnyException();
    }

    @Test
    void theNormalisedCopyIsWhatTheReviewsAsked() {
        assertThat(ReferenceTextScan.normalise("a\u2011b\u2013c\u2014d")).isEqualTo("a-b-c-d");
        assertThat(ReferenceTextScan.normalise("a\u00A0b\u2009c")).isEqualTo("a b c");
        assertThat(ReferenceTextScan.normalise("a\u00ADb\u200Bc\uFEFFd")).isEqualTo("abcd");
        assertThat(ReferenceTextScan.normalise("a \t\n b")).isEqualTo("a b");
        assertThat(ReferenceTextScan.normalise("Caf\u00E9 \u00C9cole"))
                .as("accented letters match as their base letters")
                .isEqualTo("Cafe Ecole");
        assertThat(ReferenceTextScan.normalise("a\u0085b\u0007c"))
                .as("control characters")
                .isEqualTo("a b c");
        assertThat(ReferenceTextScan.normalise("\uFF46\uFF49\uFF52\uFF53\uFF54"))
                .as("full-width")
                .isEqualTo("first");
    }

    // ---- the message repeats no file text through a key (unit M6-U1a's privacy review, note 1) ----

    /**
     * A hit under a key that is not a short plain name, or under a plain key that is itself a listed word: the pointer
     * writes {@code <member n>}, so the message holds no key text; a short plain key is repeated as before.
     */
    @Test
    void aHitUnderAnUnknownOrWordBearingKeyNamesThePlaceNotTheKey() {
        String freeTextKey = "Notes for the first-line use";
        JsonNode underFreeText = json("{\"code\": \"X\", \"Notes for the first-line use\": \"first-line\"}");
        assertRefused(underFreeText, ReferenceKind.MARKERS, 1, "/<member 1>");
        assertThatThrownBy(() -> SCAN.scan(underFreeText, ReferenceKind.MARKERS, 1, CURRENT))
                .message()
                .doesNotContain(freeTextKey)
                .doesNotContain("first-line use");

        JsonNode underWordKey = json("{\"entries\": [{\"first-line\": \"first-line\"}]}");
        assertRefused(underWordKey, ReferenceKind.MARKERS, 1, "/entries/0/<member 0>");

        JsonNode underPlainKey = json("{\"entries\": [{\"label\": \"Recommended\"}]}");
        assertRefused(underPlainKey, ReferenceKind.MARKERS, 1, "/entries/0/label");
    }

    // ---- refused, naming the kind, the release and the field ----

    @Test
    void aReleaseNoteWithFirstLineIsRefused() {
        JsonNode file = json("""
                {"x-illustrative": "Illustrative values (Decision D12): a test-only release.",
                 "x-release": {"number": 2, "approvedByRole": "BIOINFORMATICS_OFFICER", "approvedOn": "2026-12-23",
                               "confirmed": false, "note": "Adds a first-line agent."},
                 "markers": []}""");

        assertRefused(file, ReferenceKind.MARKERS, 2, "/x-release/note");
    }

    @Test
    void recommendedInAnOrganismGroupLabelIsRefused() {
        JsonNode file = json("""
                {"groups": [{"code": "ENTEROBACTERALES", "label": [{"text": "Enterobacterales", "italic": true}]},
                            {"code": "TEST_GROUP", "label": [{"text": "Recommended group", "italic": false}]}]}""");

        assertRefused(file, ReferenceKind.ORGANISMS, 1, "/groups/1/label/0/text");
    }

    @Test
    void aTreatmentWordInAnExpertWordingIsRefused() {
        JsonNode file = json("""
                {"phenotypes": [{"code": "TEST_PHENOTYPE", "wording": "Treat as resistant to every agent."}]}""");

        assertRefused(file, ReferenceKind.EXPERT_VOCABULARY, 3, "/phenotypes/0/wording");
    }

    @Test
    void firstLineInAnAntibioticNameIsRefused() {
        JsonNode file = json("""
                {"antibiotics": [{"code": "CRO", "name": "Ceftriaxone (first-line)", "aware": "WATCH",
                                  "active": true}]}""");

        assertRefused(file, ReferenceKind.ANTIBIOTICS, 2, "/antibiotics/0/name");
    }

    @Test
    void recommendedInACardNameIsRefused() {
        JsonNode file = json("""
                {"cards": [{"code": "TEST_GN1", "name": "Recommended Gram-negative card", "active": true}]}""");

        assertRefused(file, ReferenceKind.CARDS, 1, "/cards/0/name");
    }

    @Test
    void theMessageNamesTheKindReleaseFieldAndFileAndRepeatsNoWording() {
        assertThat(ReferenceTextScan.refused(ReferenceKind.MARKERS, 2, "/x-release/note", CURRENT))
                .isEqualTo("Release 2 of markers holds, in /x-release/note, a word that reference data never uses"
                        + " (treatment, isolation or prescribing advice, ranking, or naming an antibiotic as a choice;"
                        + " config/reference/d51-words.txt): reference/markers.json.");
    }

    // ---- passes ----

    /**
     * Agent names, organism names, phenotype labels and codes pass: the list holds no agent or class name, and a code is
     * not a word ({@code TREAT_CODE} has no word boundary after "treat").
     */
    @Test
    void agentNamesLabelsAndCodesPass() {
        JsonNode file = json("""
                {"antibiotics": [{"code": "CRO", "name": "Ceftriaxone", "aware": "WATCH", "active": true},
                                 {"code": "VAN", "name": "Vancomycin", "aware": "WATCH", "active": true}],
                 "markers": [{"code": "ICR", "label": "Inducible clindamycin resistance"},
                             {"code": "TREAT_CODE", "label": "Carbapenem-resistant Enterobacterales"}]}""");

        assertThatCode(() -> SCAN.scan(file, ReferenceKind.ANTIBIOTICS, 1, "antibiotics.json"))
                .doesNotThrowAnyException();
    }

    /**
     * Every text field of every shipped release file passes, history copies included (5e (a), step 1: a word-list
     * change that would refuse a published release fails CI here). In M6.1a no shipped file is of a kind read as
     * releases yet, so the reader lists none; the two lists that become releases in M6.2 and M6.3 are scanned as files
     * here already, so a later word-list change that would refuse them is caught before they are published. From step
     * M6.9c each file is scanned with the parts of its own kind (the expert vocabulary with part (iii) too), so a line
     * added to any part that a published release holds fails here (Erratum 3 to 5e, E62).
     */
    @Test
    void everyTextFieldOfEveryShippedReleaseFilePasses() {
        Map<ReferenceKind, List<ReleaseFile>> shipped =
                new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();
        for (List<ReleaseFile> files : shipped.values()) {
            for (ReleaseFile file : files) {
                assertThatCode(() -> SCAN.scan(file.content(), file.kind(), file.number(), file.path()))
                        .as(file.path())
                        .doesNotThrowAnyException();
            }
        }
        for (ReferenceKind kind : List.of(ReferenceKind.ANTIBIOTICS, ReferenceKind.FACILITIES)) {
            String path = ReferenceReleaseReader.currentFile(kind);
            JsonNode file = shipped(path);
            assertThatCode(() -> SCAN.scan(file, kind, 1, path)).as(path).doesNotThrowAnyException();
        }
    }

    /**
     * Stage 6, M6.4: the two files M6.4 ships, {@code reference/organisms.json} and
     * {@code reference/markers.json}, are among the shipped releases the case above scans, and every text field of each
     * passes, the notes, labels, label runs and names included. Scanned here once more by name, so a change that left
     * either kind out of the reader would not make the case above pass vacuously.
     */
    @Test
    void theShippedOrganismAndMarkerReleasesPassEveryTextFieldNotesIncluded() {
        Map<ReferenceKind, List<ReleaseFile>> shipped =
                new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();

        for (ReferenceKind kind : List.of(ReferenceKind.ORGANISMS, ReferenceKind.MARKERS)) {
            assertThat(shipped.get(kind)).as(kind.name()).isNotEmpty();
            String path = ReferenceReleaseReader.currentFile(kind);
            JsonNode file = shipped(path);
            assertThat(file.at("/x-release/note").asString())
                    .as("the note is a text field")
                    .isNotEmpty();
            assertThatCode(() -> SCAN.scan(file, kind, 1, path)).as(path).doesNotThrowAnyException();
        }
    }

    /**
     * M6.4: the reader scans an organism's name in the shipped file's shape; a listed word placed there
     * (a reader-level edit of a tree copy, no database) refuses the tree, naming the organisms release and the field.
     */
    @Test
    void aListedWordInAnOrganismNameRefusesTheOrganismsRelease(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        String path = ReferenceReleaseReader.currentFile(ReferenceKind.ORGANISMS);
        tree.edit(
                path, file -> ((ObjectNode) file.get("organisms").get(0)).put("name", "Escherichia coli (first-line)"));
        int release = tree.read(path).at("/x-release/number").intValue();

        assertThatThrownBy(() ->
                        new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), tree.location()).read())
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceTextScan.refused(ReferenceKind.ORGANISMS, release, "/organisms/0/name", path));
    }

    /**
     * M6.6: the shipped expert vocabulary (both lists empty, M7-Q5) is among the shipped releases the reader lists, and
     * every text field passes, its note and illustrative text included; a treatment word in a phenotype wording of a
     * tree copy refuses the release, naming the field (a reader-level edit, no database).
     */
    @Test
    void theShippedExpertVocabularyPassesAndATreatmentWordInAWordingIsRefused(@TempDir Path temp) {
        String path = ReferenceReleaseReader.currentFile(ReferenceKind.EXPERT_VOCABULARY);
        assertThat(new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), "classpath:config/")
                        .read()
                        .get(ReferenceKind.EXPERT_VOCABULARY))
                .extracting(ReleaseFile::path)
                .containsExactly(path);
        JsonNode shippedFile = shipped(path);
        assertThat(shippedFile.at("/x-release/note").asString()).isNotEmpty();
        assertThatCode(() -> SCAN.scan(shippedFile, ReferenceKind.EXPERT_VOCABULARY, 1, path))
                .doesNotThrowAnyException();

        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        tree.edit(
                path,
                file -> ((ArrayNode) file.get("phenotypes"))
                        .addObject()
                        .put("code", "TEST_PHENOTYPE_A")
                        .put("label", "Treat as resistant (test only)")
                        .put("antibioticClassLabel", "Test class label (test only)")
                        .putNull("relatesToMarker")
                        .put("active", true));
        int release = tree.read(path).at("/x-release/number").intValue();

        assertThatThrownBy(() ->
                        new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), tree.location()).read())
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceTextScan.refused(
                        ReferenceKind.EXPERT_VOCABULARY, release, "/phenotypes/0/label", path));
    }

    /**
     * M6.6, the expert vocabulary's two other text fields, each proven on its own (unit M6-U2b's privacy review round
     * 1, note 2): on the test-only fixture release, "recommended" in a phenotype's {@code antibioticClassLabel} and
     * "first-line" in a confidence level's {@code label} each refuse the release, naming the field's pointer (a
     * reader-level read of a tree copy, no database).
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"/phenotypes/0/antibioticClassLabel", "/confidenceLevels/0/label"})
    void aListedWordInAnExpertClassLabelOrConfidenceLabelRefusesTheRelease(String pointer, @TempDir Path temp) {
        String path = ReferenceReleaseReader.currentFile(ReferenceKind.EXPERT_VOCABULARY);
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        java.util.function.Consumer<ObjectNode> hit = pointer.startsWith("/phenotypes")
                ? ExpertVocabularyFixture.phenotype(
                        ExpertVocabularyFixture.PHENOTYPE_A,
                        entry -> entry.put("antibioticClassLabel", "Test class label, recommended (test only)"))
                : ExpertVocabularyFixture.level(
                        ExpertVocabularyFixture.HIGH,
                        entry -> entry.put("label", "Test confidence, first-line (test only)"));
        tree.addRelease(
                "expert-vocabulary", ExpertVocabularyFixture.release(tree).andThen(hit));
        int release = tree.read(path).at("/x-release/number").intValue();

        assertThatThrownBy(() ->
                        new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), tree.location()).read())
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceTextScan.refused(ReferenceKind.EXPERT_VOCABULARY, release, pointer, path));
    }

    /**
     * M6.6: no screening-tests file ships yet (open question M6-Q3), so the scan of a screening test's name is proven on
     * the test-only fixture release: it passes as written, and "recommended" in a test's name refuses it, naming the
     * field (a reader-level read of a tree copy, no database).
     */
    @Test
    void aListedWordInAScreeningTestNameRefusesTheRelease(@TempDir Path temp) {
        String path = ReferenceReleaseReader.currentFile(ReferenceKind.SCREENING_TESTS);
        ConfigTree clean = ConfigTree.copyOfRealConfig(temp.resolve("clean"));
        clean.addRelease("screening-tests", ScreeningTestsFixture.ensured());
        assertThatCode(() ->
                        new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), clean.location()).read())
                .doesNotThrowAnyException();

        ConfigTree tree = ConfigTree.copyOfRealConfig(temp.resolve("hit"));
        tree.addRelease(
                "screening-tests",
                ScreeningTestsFixture.ensured()
                        .andThen(ScreeningTestsFixture.entry(
                                ScreeningTestsFixture.SCREEN_B,
                                entry -> entry.put("name", "Test screen B, recommended (test only)"))));
        int release = tree.read(path).at("/x-release/number").intValue();

        assertThatThrownBy(() ->
                        new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), tree.location()).read())
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceTextScan.refused(
                        ReferenceKind.SCREENING_TESTS, release, "/screeningTests/1/name", path));
    }

    /**
     * M6.7: no card release ships (M6-Q7), so the reader's scan of a card's name is proven on the fixture cards: they
     * pass as written, and "recommended" in a card's name refuses the release, naming the field (5e (h): "it refuses ...
     * a card name with 'recommended'"; a reader-level read of a tree copy, no database).
     */
    @Test
    void aListedWordInACardNameRefusesTheRelease(@TempDir Path temp) {
        String path = ReferenceReleaseReader.currentFile(ReferenceKind.CARDS);
        ConfigTree clean = ConfigTree.copyOfRealConfig(temp.resolve("clean"));
        clean.addRelease("cards", CardsFixture.ensured());
        assertThatCode(() ->
                        new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), clean.location()).read())
                .doesNotThrowAnyException();

        ConfigTree tree = ConfigTree.copyOfRealConfig(temp.resolve("hit"));
        tree.addRelease(
                "cards",
                CardsFixture.ensured()
                        .andThen(CardsFixture.card(
                                CardsFixture.GP, card -> card.put("name", "Test card, recommended (test only)"))));
        int release = tree.read(path).at("/x-release/number").intValue();

        assertThatThrownBy(() ->
                        new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), tree.location()).read())
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceTextScan.refused(ReferenceKind.CARDS, release, "/cards/1/name", path));
    }

    // ---- the parts and the scan by kind (Erratum 3 to 5e, E62; decision D337 (6); step M6.9c) ----

    /**
     * Each line of part (iii), family 4 (the alert and severity wordings), in a test-only phenotype's label of the
     * fixture release refuses the expert vocabulary, naming the field's pointer (a reader-level read of a tree copy, no
     * database). One case per line: each word is a form its line matches.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"Alert", "Warnings", "Urgent", "Critical", "Severe", "Severity"})
    void eachAlertOrSeverityLineRefusesAnExpertPhenotypeLabel(String word, @TempDir Path temp) {
        assertExpertVocabularyRefused(
                temp,
                ExpertVocabularyFixture.phenotype(
                        ExpertVocabularyFixture.PHENOTYPE_A,
                        entry -> entry.put("label", "Test phenotype A, " + word + " (test only)")),
                "/phenotypes/0/label");
    }

    /**
     * A family 4 word in a test-only confidence level's code ({@code CRITICAL}, a code of the code format whose word
     * stands alone, as part (iii) is about every string of the file, codes included) and in the file's note each refuse
     * the expert vocabulary, naming the field's pointer.
     */
    @Test
    void anAlertOrSeverityWordInAnExpertCodeOrInTheNoteRefusesTheRelease(@TempDir Path temp) {
        assertExpertVocabularyRefused(
                temp.resolve("code"),
                ExpertVocabularyFixture.level(ExpertVocabularyFixture.HIGH, entry -> entry.put("code", "CRITICAL")),
                "/confidenceLevels/0/code");
        assertExpertVocabularyRefused(
                temp.resolve("note"),
                file -> ((ObjectNode) file.get(ConfigTree.RELEASE_HEADER))
                        .put("note", "Test release of the expert vocabulary, urgent (test only)."),
                "/x-release/note");
    }

    /**
     * Part (iii) is for the expert vocabulary only (decision D337 (6)): the same family 4 word in a test-only facility
     * name, organism name, screening-test name and card name passes, each scanned as its own kind; scanned as the
     * expert vocabulary, the same file is refused, so the pass is the kind's and not the text's.
     */
    @Test
    void anAlertOrSeverityWordPassesInTheNamesOfEveryOtherKind() {
        Map<ReferenceKind, String> files = Map.of(
                ReferenceKind.FACILITIES,
                "{\"facilities\": [{\"code\": \"TST-F\","
                        + " \"name\": \"Test facility, Critical Care unit (test only)\"}]}",
                ReferenceKind.ORGANISMS,
                "{\"organisms\": [{\"code\": \"TST_ORGANISM\", \"name\": \"Test organism, severe (test only)\"}]}",
                ReferenceKind.SCREENING_TESTS,
                "{\"screeningTests\": [{\"code\": \"TST_SCREEN\", \"name\": \"Test screen, urgent (test only)\"}]}",
                ReferenceKind.CARDS,
                "{\"cards\": [{\"code\": \"TST_CARD\", \"name\": \"Test card, alert (test only)\"}]}");
        files.forEach((kind, text) -> {
            JsonNode file = json(text);
            assertThatCode(() -> SCAN.scan(file, kind, 1, "a release file"))
                    .as(kind.name())
                    .doesNotThrowAnyException();
            assertThat(SCAN.firstHit(file, ReferenceKind.EXPERT_VOCABULARY))
                    .as("%s's text scanned as the expert vocabulary", kind.name())
                    .isPresent();
        });
    }

    /**
     * Part (ii) applies to every kind: with a test copy of the list (the main copy with one test-only word,
     * {@value #PART_TWO_WORD}, under part (ii)'s marker line), that word is refused in a facility name, naming the
     * field. The scan takes its list as a parameter, so the main copy is not changed. The word is not in the main copy,
     * so the application's scan passes the same file.
     */
    @Test
    void aWordOfPartTwoIsRefusedInAFacilityName(@TempDir Path temp) throws IOException {
        List<String> copied = new ArrayList<>();
        for (String line : Files.readAllLines(
                Path.of("src/main/resources", ReferenceTextScan.WORD_LIST), StandardCharsets.UTF_8)) {
            copied.add(line);
            if (line.strip().equals(ReferenceTextScan.EVERY_KIND_MARKER)) {
                copied.add("\\b" + PART_TWO_WORD + "\\b");
            }
        }
        Path copy = Files.write(temp.resolve("d51-words-test-copy.txt"), copied, StandardCharsets.UTF_8);
        FileSystemResource list = new FileSystemResource(copy);
        assertThat(ReferenceTextScan.parts(list, "a test copy of the list").everyKind())
                .as("the test-only word is part (ii)'s first line")
                .startsWith("\\b" + PART_TWO_WORD + "\\b");
        ReferenceTextScan scan = ReferenceTextScan.load(list, "a test copy of the list");
        JsonNode file = json("{\"facilities\": [{\"code\": \"TST-F\", \"name\": \"Test facility " + PART_TWO_WORD
                + " (test only)\", \"region\": 4, \"active\": true}]}");

        assertThatThrownBy(() -> scan.scan(file, ReferenceKind.FACILITIES, 2, "facilities.json"))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceTextScan.refused(
                        ReferenceKind.FACILITIES, 2, "/facilities/0/name", "facilities.json"));
        assertThatCode(() -> SCAN.scan(file, ReferenceKind.FACILITIES, 2, "facilities.json"))
                .as("the main copy holds no such word")
                .doesNotThrowAnyException();
    }

    /**
     * The marker refusal (Erratum 4 to 5e, E161): a test copy of the list with part (ii)'s marker line twice, and one
     * with part (iii)'s before part (ii)'s, are each refused with the fixed message, which names the list and holds no
     * line of it. A third copy, with part (iii)'s marker and no part (ii) marker, is read: its part (ii) is empty and
     * the lines after the marker are part (iii).
     */
    @Test
    void aListWithItsMarkersRepeatedOrOutOfOrderIsRefused(@TempDir Path temp) throws IOException {
        String everyKind = ReferenceTextScan.EVERY_KIND_MARKER;
        String expertVocabulary = ReferenceTextScan.EXPERT_VOCABULARY_MARKER;
        Map<String, List<String>> refused = Map.of(
                "part (ii)'s marker twice",
                List.of("zzsharedline", everyKind, "zzeverykindline", everyKind, expertVocabulary, "zzexpertline"),
                "part (iii)'s marker first",
                List.of("zzsharedline", expertVocabulary, "zzexpertline", everyKind, "zzeverykindline"));
        org.junit.jupiter.api.Assertions.assertAll(refused.entrySet().stream()
                .<org.junit.jupiter.api.function.Executable>map(copy -> () -> {
                    FileSystemResource list = new FileSystemResource(Files.write(
                            temp.resolve("d51-words-refused.txt"), copy.getValue(), StandardCharsets.UTF_8));
                    assertThatThrownBy(() -> ReferenceTextScan.load(list, "a test copy of the list"))
                            .as(copy.getKey())
                            .isInstanceOf(ConfigLoadException.class)
                            .hasMessage(ReferenceTextScan.markersOutOfOrder("a test copy of the list"))
                            .hasMessageNotContainingAny("zzsharedline", "zzeverykindline", "zzexpertline", "#@")
                            .hasNoCause();
                }));

        FileSystemResource withoutPartTwo = new FileSystemResource(Files.write(
                temp.resolve("d51-words-without-part-two.txt"),
                List.of("zzsharedline", expertVocabulary, "zzexpertline"),
                StandardCharsets.UTF_8));
        assertThat(ReferenceTextScan.parts(withoutPartTwo, "a test copy of the list"))
                .isEqualTo(new ReferenceTextScan.Parts(List.of("zzsharedline"), List.of(), List.of("zzexpertline")));
    }

    /** A test-only word (no shipped list holds it), for the part (ii) case. */
    private static final String PART_TWO_WORD = "zzpartwotestword";

    // ---- the advice and ranking words (Erratum 3 to 5e, E62, families 1 to 3; step M6.9d) ----

    /**
     * One refused case per line of families 1 to 3, whether the line stayed in the shared lists (part (i)) or moved to
     * part (ii) in the step's trial: the line is in one of the two parts the application's list scans every kind
     * with; a test-only note holding a word of the line matches that line on its own; and the note refuses a release of
     * a kind other than the expert vocabulary (the markers), naming the field's pointer. The notes are invented,
     * synthetic and refused on purpose; none names an antibiotic.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("adviceAndRankingLines")
    void eachAdviceOrRankingLineRefusesANoteOfEveryKind(String line, String note) {
        ReferenceTextScan.Parts parts = ReferenceTextScan.parts(
                new PathMatchingResourcePatternResolver().getResource(ReferenceTextScan.WORD_LIST_LOCATION),
                ReferenceTextScan.WORD_LIST);
        List<String> everyKind = new ArrayList<>(parts.shared());
        everyKind.addAll(parts.everyKind());
        assertThat(everyKind).as("the line is in part (i) or part (ii)").containsOnlyOnce(line);
        assertThat(Pattern.compile(line, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                        .matcher(ReferenceTextScan.normalise(note))
                        .find())
                .as("the note holds a word of its own line")
                .isTrue();
        ObjectNode file = JSON.createObjectNode();
        file.putObject(ConfigTree.RELEASE_HEADER).put("note", note);

        assertRefused(file, ReferenceKind.MARKERS, 2, "/x-release/note");
    }

    /** Each line of E62's families 1 to 3 (in the plan's order) with a test-only note holding a word of it. */
    static Stream<Arguments> adviceAndRankingLines() {
        return Stream.of(
                // Family 1: ranking, by words and by figures.
                arguments("\\b(second|third|last)[- ]line\\b", "A second-line note (test only)."),
                arguments("\\b(1st|2nd|3rd)[- ]line\\b", "A 2nd line note (test only)."),
                arguments("\\blast[- ]resort\\b", "A last resort note (test only)."),
                arguments("\\bchoices?\\b", "Choices noted (test only)."),
                arguments("\\balternatives?\\b", "An alternative note (test only)."),
                arguments("\\bmost (active|effective)\\b", "The most active entry (test only)."),
                arguments("\\b(more|less) effective\\b", "A less effective entry (test only)."),
                arguments("\\b(superior|inferior)\\b", "A superior entry (test only)."),
                arguments("\\b(better|worse) than\\b", "Better than the others (test only)."),
                arguments("\\boptimal\\b", "An optimal entry (test only)."),
                arguments("\\bmost potent\\b", "The most potent entry (test only)."),
                // Family 2: advice and use.
                arguments("\\b(in)?advi(ce|se|ses|sed|sing|sable|sory)\\b", "Inadvisable (test only)."),
                arguments("\\bprefer(s|red|ence|ences|ential|entially|able|ably)?\\b", "Preferred entry (test only)."),
                arguments("\\bsuggest(s|ed|ing|ion|ions)?\\b", "Suggested entry (test only)."),
                arguments("\\bconsider(s|ed|ing|ation|ations)?\\b", "Considered entry (test only)."),
                arguments("\\bcaution(s|ed|ary)?\\b", "Cautionary note (test only)."),
                arguments("\\bcautious(ly)?\\b", "Cautiously noted (test only)."),
                arguments("\\bdo not use\\b", "Do not use this entry (test only)."),
                arguments("\\bnot indicated\\b", "Not indicated here (test only)."),
                arguments("\\bindicated for\\b", "Indicated for some (test only)."),
                arguments("\\breserved? for\\b", "Reserved for some (test only)."),
                arguments("\\brestricted\\b", "Restricted entry (test only)."),
                arguments("\\bconsult(s|ed|ing|ation|ations)?\\b", "Consultation noted (test only)."),
                arguments("\\b(un)?safe\\b", "Unsafe entry (test only)."),
                arguments("\\b(un)?suitab(le|ility)\\b", "Unsuitable entry (test only)."),
                arguments("\\b(in)?appropriate\\b", "Inappropriate entry (test only)."),
                arguments("\\bnot for use\\b", "Not for use here (test only)."),
                arguments("\\boptions?\\b", "Options noted (test only)."),
                arguments("\\bsafety\\b", "Safety noted (test only)."),
                arguments("\\bdiscuss with\\b", "Discuss with a colleague (test only)."),
                arguments("\\bnot to be used\\b", "Not to be used here (test only)."),
                arguments("\\binstead of\\b", "Instead of the other entry (test only)."),
                // Family 3: treatment, isolation, prescribing and efficacy.
                arguments("therap(y|ies|eutic|eutics|eutically)\\b", "Monotherapy noted (test only)."),
                arguments("\\bdos(e|es|ed|ing|age|ages)\\b", "Dosage noted (test only)."),
                arguments("\\bcontra[- ]?indicat(e|es|ed|ion|ions)\\b", "Contra-indicated entry (test only)."),
                arguments("\\b(de[- ]?)?escalat(e|es|ed|ing|ion)\\b", "De-escalation noted (test only)."),
                arguments("\\bineffective\\b", "Ineffective entry (test only)."),
                arguments("\\beffective against\\b", "Effective against some (test only)."),
                arguments("\\befficac(y|ious)\\b", "Efficacy noted (test only)."),
                arguments("\\bclinical(ly)? failures?\\b", "Clinical failures noted (test only)."),
                arguments("\\bprecautions?\\b", "Precautions noted (test only)."),
                arguments("\\binfection control\\b", "Infection control noted (test only)."),
                arguments("\\bnotif(y|ies|ied|ying)\\b", "Notify the team (test only)."),
                arguments("\\bprophyla(xis|ctic)\\b", "Prophylactic entry (test only)."),
                arguments("\\bnot effective\\b", "Not effective here (test only)."),
                arguments("\\bactive against\\b", "Active against some (test only)."),
                arguments("\\b(un)?likely to respond\\b", "Unlikely to respond (test only)."),
                arguments("\\bisolate (the )?patients?\\b", "Isolate the patient (test only)."),
                arguments("\\b(barrier|cohort) nursing\\b", "Cohort nursing noted (test only)."),
                arguments("\\bspar(e|es|ed|ing)\\b", "Sparing noted (test only)."),
                arguments("\\bside room\\b", "Side room noted (test only)."),
                arguments("\\bsingle room\\b", "Single room noted (test only)."),
                arguments("\\bdecoloni[sz](e|es|ed|ing|ation)\\b", "Decolonisation noted (test only)."));
    }

    /**
     * The cases above name the 53 lines of E62's families 1 to 3 (11, 21 and 21), each once; with each case's own check
     * that its line is in part (i) or part (ii), a line dropped from the list while its case stays is seen.
     */
    @Test
    void theAdviceAndRankingCasesNameEachLineOfTheFamiliesOnce() {
        List<String> lines = adviceAndRankingLines()
                .map(arguments -> (String) arguments.get()[0])
                .toList();
        assertThat(lines).hasSize(53).doesNotHaveDuplicates();
    }

    /**
     * Reads a tree copy whose expert vocabulary is the shipped release followed by the fixture release changed by
     * {@code hit}, and asserts the reader refuses it with the scan's message naming that release and {@code pointer}.
     */
    private static void assertExpertVocabularyRefused(
            Path directory, java.util.function.Consumer<ObjectNode> hit, String pointer) {
        String path = ReferenceReleaseReader.currentFile(ReferenceKind.EXPERT_VOCABULARY);
        ConfigTree tree = ConfigTree.copyOfRealConfig(directory);
        tree.addRelease(
                "expert-vocabulary", ExpertVocabularyFixture.release(tree).andThen(hit));
        int release = tree.read(path).at("/x-release/number").intValue();

        assertThatThrownBy(() ->
                        new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), tree.location()).read())
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceTextScan.refused(ReferenceKind.EXPERT_VOCABULARY, release, pointer, path));
    }

    // ---- the reader scans history copies too ----

    /**
     * In a tree two releases ahead, the history copy of release 2 holds "first-line" in its note: the reader refuses the
     * tree, naming release 2 (reader-level, no database). On a start this is step 1, before any release is processed,
     * so nothing is written.
     */
    @Test
    void theReaderScansHistoryCopiesAndRefusesNamingTheRelease(@TempDir Path temp) {
        ConfigTree tree = ReferenceReleaseReaderTest.freshMarkers(temp);
        tree.addRelease("markers", MarkersFixture.release(tree))
                .addRelease("markers", MarkersFixture.noteOnly("Marks the first-line agents."))
                .addRelease("markers", MarkersFixture.noteOnly("Third, note only."));
        String history = ReferenceReleaseReader.historyFile(ReferenceKind.MARKERS, 2);
        assertThat(tree.read(history).at("/x-release/note").asString()).contains("first-line");

        assertThatThrownBy(() ->
                        new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), tree.location()).read())
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceTextScan.refused(ReferenceKind.MARKERS, 2, "/x-release/note", history));
    }

    // ---- helpers ----

    private static void assertRefused(JsonNode file, ReferenceKind kind, int release, String field) {
        String path = "a release file";
        assertThatThrownBy(() -> SCAN.scan(file, kind, release, path))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceTextScan.refused(kind, release, field, path));
    }

    private static ObjectNode json(String text) {
        return (ObjectNode) JSON.readTree(text);
    }

    /** A shipped configuration file, read from the source tree (as {@link ConfigTree} copies it). */
    private static JsonNode shipped(String path) {
        try {
            return JSON.readTree(Files.readString(ConfigTree.SOURCE.resolve(path), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
