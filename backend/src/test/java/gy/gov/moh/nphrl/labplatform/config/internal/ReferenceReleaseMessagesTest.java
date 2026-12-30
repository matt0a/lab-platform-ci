package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The words of the fixed messages of the release reader and the ordered path, pinned once (main-application plan, stage
 * 6, 5e (a), "The fixed messages", added by Erratum 1 to 5e, E5; step M6.1). Every other test asserts which refusal
 * fired through the same message methods, so this class is the only place where a changed word turns red (planted fault
 * 8). Each expected text is the table's text filled with E5's fixed arguments and written out as a literal: kind
 * {@code MARKERS}, k 2, N 3, S 1, held {1, 3}, code {@code ESBL}, label {@code Resistance marker}, path and current path
 * {@code reference/markers.json}.
 *
 * <p>The cross-kind row ("Release k of stem names code in field, which is not a code of target list") came with its
 * method in step M6.4b, which built that check (Erratum 1, E22), with E5's two further fixed arguments: field
 * {@code eligibleGroups}, target list {@code organism groups}.
 *
 * <p>Unit M6-U2a's code review (round 1, suggestion 9) added the rows of M6.4's kind change and M6.5's form check, and
 * the refusals its suggestions 6 and 7 added; each is filled with the literal arguments written in its row (test-only
 * codes where a code is not the shipped one).
 */
class ReferenceReleaseMessagesTest {

    private static final ReferenceKind KIND = ReferenceKind.MARKERS;
    private static final String PATH = "reference/markers.json";
    private static final String CODE = "ESBL";
    private static final String LABEL = "Resistance marker";

    // ---- the reader ----

    @Test
    void aFileWithoutTheHeader() {
        assertThat(ReferenceReleaseReader.headerMissing(PATH))
                .isEqualTo("A release file of a reference list needs an \"x-release\" header: reference/markers.json.");
    }

    @Test
    void aHeaderOfTheWrongShape() {
        assertThat(ReferenceReleaseReader.headerShape(PATH))
                .isEqualTo("The \"x-release\" header needs exactly number (a whole number from 1), approvedByRole,"
                        + " approvedOn (a date, YYYY-MM-DD), confirmed (true or false) and note (text):"
                        + " reference/markers.json.");
    }

    @Test
    void aRoleOutsideTheClosedList() {
        assertThat(ReferenceReleaseReader.roleUnknown(PATH))
                .isEqualTo("The \"x-release\" approvedByRole must be HEAD_OF_MICROBIOLOGY, DIRECTOR or"
                        + " BIOINFORMATICS_OFFICER: reference/markers.json.");
    }

    @Test
    void aNoteOver500Characters() {
        assertThat(ReferenceReleaseReader.noteTooLong(PATH))
                .isEqualTo("The \"x-release\" note must be at most 500 characters: reference/markers.json.");
    }

    @Test
    void aNewKindsFileWithoutTheIllustrativeNote() {
        assertThat(ReferenceReleaseReader.illustrative(PATH))
                .isEqualTo("A release file of a reference list needs \"x-illustrative\", a text that contains"
                        + " \"Decision D12\": reference/markers.json.");
    }

    @Test
    void aFileOfNoKind() {
        assertThat(ReferenceReleaseReader.unknownFile(PATH))
                .isEqualTo("Not a release file of any reference list: reference/markers.json.");
    }

    @Test
    void aHistoryCopyWhoseNumberIsNotItsNames() {
        assertThat(ReferenceReleaseReader.historyNumber(PATH))
                .isEqualTo("The \"x-release\" number of a history copy must equal the number in its name:"
                        + " reference/markers.json.");
    }

    @Test
    void historyCopiesWithoutACurrentFile() {
        assertThat(ReferenceReleaseReader.currentMissing(KIND))
                .isEqualTo("The current file of markers is missing (reference/markers.json), but history copies of"
                        + " it exist.");
    }

    @Test
    void aHistoryCopyAtOrAboveTheCurrentFile() {
        assertThat(ReferenceReleaseReader.historyAbove(KIND, 2, 3))
                .isEqualTo("Release 2 of markers is a history copy, but the current file (reference/markers.json)"
                        + " holds release 3: the current file holds the highest release.");
    }

    @Test
    void aGapInTheFilesNumbers() {
        assertThat(ReferenceReleaseReader.missing(KIND, 2, Set.of(3, 1)))
                .isEqualTo("Release 2 of markers is missing: the files hold releases 1, 3.");
    }

    @Test
    void aMarkersFileOfTheWrongShape() {
        assertThat(ReferenceReleaseReader.markersShape(PATH))
                .isEqualTo("A markers release needs a \"markers\" array of entries, each with exactly code, label,"
                        + " standardName, eligibleGroups and active (and only x-illustrative and x-release beside the"
                        + " array): reference/markers.json.");
    }

    @Test
    void aMarkerCodeTwice() {
        assertThat(ReferenceReleaseReader.markerTwice(CODE, PATH))
                .isEqualTo("Marker code listed twice: ESBL in reference/markers.json.");
    }

    // ---- the parsers of steps M6.6 and M6.7 (unit M6-U2b's review round 1, finding 7) ----

    /**
     * Each message of the screening-tests parser, pinned once as a literal, so a message that started quoting a name
     * turns red here; the parser tests assert which refusal fired through the same methods.
     */
    @Test
    void theScreeningTestsParsersMessages() {
        String path = "reference/screening-tests.json";
        assertThat(ScreeningTestReleaseFile.shape(path))
                .isEqualTo("A screening-tests release needs a \"screeningTests\" array of entries, each with exactly"
                        + " code, name, resultKind (POS_NEG), relatesToMarker (a code or null) and active (and only"
                        + " x-illustrative and x-release beside the array): reference/screening-tests.json.");
        assertThat(ScreeningTestReleaseFile.codeTwice("TST_SCREEN", path))
                .isEqualTo("Screening test code listed twice: TST_SCREEN in reference/screening-tests.json.");
        assertThat(ScreeningTestReleaseFile.nameTwice("TST_SCREEN", path))
                .isEqualTo("Screening test name listed twice: screening test TST_SCREEN repeats an earlier test's name"
                        + " in reference/screening-tests.json.");
    }

    /** Each message of the expert-vocabulary parser, pinned once as a literal. */
    @Test
    void theExpertVocabularyParsersMessages() {
        String path = "reference/expert-vocabulary.json";
        assertThat(ExpertVocabularyReleaseFile.shape(path))
                .isEqualTo("An expert-vocabulary release needs a \"phenotypes\" array of entries, each with exactly"
                        + " code, label, antibioticClassLabel, relatesToMarker (a code or null) and active, and a"
                        + " \"confidenceLevels\" array of entries, each with exactly code, label and active (and only"
                        + " x-illustrative and x-release beside the arrays): reference/expert-vocabulary.json.");
        assertThat(ExpertVocabularyReleaseFile.codeTwice("TST_PHENOTYPE", path))
                .isEqualTo("Expert vocabulary code listed twice: TST_PHENOTYPE in reference/expert-vocabulary.json.");
    }

    /** Each message of the cards parser, pinned once as a literal (card {@code TST_CARD}, position 2). */
    @Test
    void theCardsParsersMessages() {
        String path = "reference/cards.json";
        assertThat(CardReleaseFile.shape(path))
                .isEqualTo("A cards release needs a \"cards\" array of cards, each with exactly code, name, active,"
                        + " groups (codes), entries (each with exactly position, entryKind ANTIBIOTIC or SCREEN, the"
                        + " antibioticCode or the screenTestCode that matches it, and urineOnly) and exclusions (each"
                        + " with exactly antibioticCode and organismCode), and only x-illustrative and x-release beside"
                        + " the array: reference/cards.json.");
        assertThat(CardReleaseFile.cardTwice("TST_CARD", path))
                .isEqualTo("Card code listed twice: TST_CARD in reference/cards.json.");
        assertThat(CardReleaseFile.cardNameTwice("TST_CARD", path))
                .isEqualTo("Card name listed twice: card TST_CARD repeats an earlier card's name in"
                        + " reference/cards.json.");
        assertThat(CardReleaseFile.groupTwice("TST_CARD", "TST_GROUP", path))
                .isEqualTo("Card TST_CARD lists organism group TST_GROUP twice in reference/cards.json.");
        assertThat(CardReleaseFile.positionTwice("TST_CARD", 2, path))
                .isEqualTo("Card TST_CARD lists position 2 twice in reference/cards.json.");
        assertThat(CardReleaseFile.antibioticTwice("TST_CARD", "TST", path))
                .isEqualTo("Card TST_CARD lists antibiotic TST twice in reference/cards.json.");
        assertThat(CardReleaseFile.urineOnlyOnScreen("TST_CARD", 2, path))
                .isEqualTo("Card TST_CARD marks its screening test at position 2 urine-only; urine-only applies to"
                        + " antibiotic entries only: reference/cards.json.");
        assertThat(CardReleaseFile.exclusionTwice("TST_CARD", "TST", "TST_ORGANISM", path))
                .isEqualTo("Card TST_CARD lists the exclusion of antibiotic TST for organism TST_ORGANISM twice in"
                        + " reference/cards.json.");
    }

    /** The code-maps parser's messages (M6.8): each names the file and pointers, never an outside value. */
    @Test
    void theCodeMapsParsersMessages() {
        String path = "reference/code-maps.json";
        assertThat(CodeMapReleaseFile.shape(path))
                .isEqualTo(
                        "A code-maps release needs a \"maps\" array of entries, each with exactly codeKind (ORGANISM,"
                                + " ANTIBIOTIC, FACILITY, AST_CARD, SCREEN_TEST, EXPERT_PHENOTYPE or EXPERT_CONFIDENCE),"
                                + " codeSystem (VITEK_NAME, VITEK_CODE, DISALAB or WHONET), externalValue (text of at most 200"
                                + " characters), platformCode (a code) and direction (INBOUND, OUTBOUND or BOTH), and only"
                                + " x-illustrative and x-release beside the array: reference/code-maps.json.");
        assertThat(CodeMapReleaseFile.emptyValue(3, path))
                .isEqualTo("An outside value is empty or holds only spaces and invisible characters in"
                        + " reference/code-maps.json: /maps/3/externalValue.");
        assertThat(CodeMapReleaseFile.normalisedTooLong(3, path))
                .isEqualTo("An outside value is longer than 400 characters once normalised in"
                        + " reference/code-maps.json: /maps/3/externalValue.");
        // Unit M6-U3's privacy review, note 2.
        assertThat(CodeMapReleaseFile.controlCharacter(3, path))
                .isEqualTo("An outside value holds a control character in reference/code-maps.json:"
                        + " /maps/3/externalValue.");
        // Unit M6-U3's confirm round: code finding 4, and privacy note 1 (a length message of its own).
        assertThat(CodeMapReleaseFile.unpairedSurrogate(3, path))
                .isEqualTo("An outside value holds an unpaired surrogate in reference/code-maps.json:"
                        + " /maps/3/externalValue.");
        assertThat(CodeMapReleaseFile.externalTooLong(3, path))
                .isEqualTo("An outside value is longer than 200 characters in reference/code-maps.json:"
                        + " /maps/3/externalValue.");
        // Step M6.9g (Erratum 5 to 5e, E212).
        assertThat(CodeMapReleaseFile.notPlain(3, path))
                .isEqualTo("An outside value holds a character outside plain ASCII once normalised in"
                        + " reference/code-maps.json: /maps/3/externalValue.");
        // Step M6.9h (Erratum 5 to 5e, E212).
        assertThat(CodeMapReleaseFile.outwardNotPlain(3, path))
                .isEqualTo("An outside value that is sent out holds a character outside plain ASCII as written in"
                        + " reference/code-maps.json: /maps/3/externalValue.");
        assertThat(CodeMapReleaseFile.valueTwice(
                        ReferenceCodes.CodeKind.ORGANISM, ReferenceCodes.CodeSystem.VITEK_CODE, 1, 4, path))
                .isEqualTo(
                        "One outside value of ORGANISM in VITEK_CODE is listed twice (/maps/1 and /maps/4, equal once"
                                + " normalised); one outside value maps to exactly one platform code:"
                                + " reference/code-maps.json.");
        assertThat(CodeMapReleaseFile.outboundTwice(
                        ReferenceCodes.CodeKind.ANTIBIOTIC, ReferenceCodes.CodeSystem.WHONET, "TST", 1, 4, path))
                .isEqualTo("Platform code TST of ANTIBIOTIC has two outside codes in WHONET (/maps/1 and /maps/4); a"
                        + " platform code has at most one outside code per system: reference/code-maps.json.");
    }

    // ---- the ordered path ----

    @Test
    void aStoredReleaseWhoseFileNowDiffers() {
        assertThat(ReferenceReleaseLoader.differs(KIND, 2))
                .isEqualTo("Release 2 of markers is stored but its file now differs. A published release is never"
                        + " changed: make a new release instead.");
    }

    @Test
    void aStoredReleaseWhoseFileIsGone() {
        assertThat(ReferenceReleaseLoader.gone(KIND, 2))
                .isEqualTo("Release 2 of markers is stored but its file is gone. Published releases stay on disk"
                        + " (config/reference/history/).");
    }

    @Test
    void aGapInTheStoredReleases() {
        assertThat(ReferenceReleaseLoader.storedGap(KIND, 2))
                .isEqualTo("Release 2 of markers is missing from the database, but a later release of it is stored.");
    }

    /**
     * The release argument is k (2), which differs from N (3) and S (1), so the pinned text shows which number reached
     * the method (Erratum 2 to 5e, E32, New (6); it passed 3 until M6.4).
     */
    @Test
    void aStableRowOfANewKindMissingFromTheReleaseItWasCheckedAgainst() {
        assertThat(ReferenceReleaseLoader.missingFromRelease(LABEL, CODE, KIND, 2))
                .isEqualTo("Resistance marker code ESBL is in the database but missing from release 2 of markers.");
    }

    /**
     * The same message with each label M6.4 adds (organism group, organism, resistance marker), the release argument k
     * (2) as above. Which release reaches the method is the projections' part: with none stored and two release files,
     * release 1 (the main session's ruling on Erratum 2's open point O4, 24 Dec 2026, about 10:10), proven by
     * {@code ConfigLoaderStartupIT.aRowInRelease2OnlyIsRefusedNamingRelease1WhenNoReleaseIsStored}.
     */
    @Test
    void eachLabelOfTheNewKindsFillsTheMessageOfARowMissingFromTheReleaseItWasCheckedAgainst() {
        assertThat(ReferenceReleaseLoader.missingFromRelease(
                        OrganismProjection.GROUP_LABEL, "TST_GROUP", ReferenceKind.ORGANISMS, 2))
                .isEqualTo("Organism group code TST_GROUP is in the database but missing from release 2 of organisms.");
        assertThat(ReferenceReleaseLoader.missingFromRelease(
                        OrganismProjection.ORGANISM_LABEL, "TST_ORGANISM", ReferenceKind.ORGANISMS, 2))
                .isEqualTo("Organism code TST_ORGANISM is in the database but missing from release 2 of organisms.");
        assertThat(ReferenceReleaseLoader.missingFromRelease(
                        MarkerProjection.MARKER_LABEL, "TST_MARKER", ReferenceKind.MARKERS, 2))
                .isEqualTo(
                        "Resistance marker code TST_MARKER is in the database but missing from release 2 of markers.");
        // M6.6: the screening tests and the expert vocabulary's two lists.
        assertThat(ReferenceReleaseLoader.missingFromRelease(
                        ScreeningTestProjection.LABEL, "TST_SCREEN", ReferenceKind.SCREENING_TESTS, 2))
                .isEqualTo("Screening test code TST_SCREEN is in the database but missing from release 2 of"
                        + " screening-tests.");
        assertThat(ReferenceReleaseLoader.missingFromRelease(
                        ExpertVocabularyProjection.PHENOTYPE_LABEL,
                        "TST_PHENOTYPE",
                        ReferenceKind.EXPERT_VOCABULARY,
                        2))
                .isEqualTo("Expert phenotype code TST_PHENOTYPE is in the database but missing from release 2 of"
                        + " expert-vocabulary.");
        assertThat(ReferenceReleaseLoader.missingFromRelease(
                        ExpertVocabularyProjection.CONFIDENCE_LABEL,
                        "TST_CONFIDENCE",
                        ReferenceKind.EXPERT_VOCABULARY,
                        2))
                .isEqualTo("Expert confidence code TST_CONFIDENCE is in the database but missing from release 2 of"
                        + " expert-vocabulary.");
        // M6.7: the cards.
        assertThat(ReferenceReleaseLoader.missingFromRelease(CardProjection.LABEL, "TST_CARD", ReferenceKind.CARDS, 2))
                .isEqualTo("Card code TST_CARD is in the database but missing from release 2 of cards.");
    }

    @Test
    void aStableRowMissingFromTheLastStoredReleaseWhenUnseenReleasesFollow() {
        assertThat(ReferenceReleaseLoader.missingFromLastStored(LABEL, CODE, KIND, 1))
                .isEqualTo("Resistance marker ESBL is in the database but missing from release 1 of markers, the last"
                        + " stored release.");
    }

    /**
     * The antibiotics' own S &lt; N wording (Erratum 2 to 5e, E32, New (1)): the loader's sentence for the kind, then
     * S3b.13's second sentence. The release argument is 2, so the text shows which number reached the method.
     */
    @Test
    void anAntibioticRowMissingFromTheLastStoredReleaseWhenUnseenReleasesFollow() {
        assertThat(AntibioticProjection.missingFromLastStored("TST", 2))
                .isEqualTo("Antibiotic TST is in the database but missing from release 2 of antibiotics, the last"
                        + " stored release. Antibiotics are never removed (results and older form versions keep them):"
                        + " set \"active\": false instead.");
    }

    /** The facilities' own S &lt; N wording, as the antibiotics' row above, with S3b.2's second sentence. */
    @Test
    void aFacilityRowMissingFromTheLastStoredReleaseWhenUnseenReleasesFollow() {
        assertThat(FacilityProjection.missingFromLastStored("TST-F", 2))
                .isEqualTo("Facility TST-F is in the database but missing from release 2 of facilities, the last"
                        + " stored release. Facilities are never removed (samples keep them): set \"active\": false to"
                        + " stop offering one.");
    }

    /**
     * The antibiotics' wording with no release stored and more than one release file (S = 0, N &gt; 1): the row was
     * checked against release 1, which the refusal names (Erratum 2 to 5e, E32, New (3)).
     */
    @Test
    void anAntibioticRowMissingFromRelease1WhenNoneIsStoredAndMoreThanOneFileExists() {
        assertThat(AntibioticProjection.missingFromRelease1("TST"))
                .isEqualTo("Antibiotic TST is in the database but missing from release 1 of antibiotics. Antibiotics"
                        + " are never removed (results and older form versions keep them): set \"active\": false"
                        + " instead.");
    }

    /** The facilities' wording in the same case, as the antibiotics' row above. */
    @Test
    void aFacilityRowMissingFromRelease1WhenNoneIsStoredAndMoreThanOneFileExists() {
        assertThat(FacilityProjection.missingFromRelease1("TST-F"))
                .isEqualTo("Facility TST-F is in the database but missing from release 1 of facilities. Facilities are"
                        + " never removed (samples keep them): set \"active\": false to stop offering one.");
    }

    @Test
    void membershipRowsThatDifferFromTheFile() {
        assertThat(ReferenceReleaseLoader.membershipDiffers(KIND, 1))
                .isEqualTo("The membership rows of release 1 of markers differ from its file; they are written only by"
                        + " the loader.");
    }

    /**
     * A stable row whose release id names no stored release of its kind (Erratum 3 to 5e, E49's row; step M6.9b): E5's
     * fixed arguments, label {@code Resistance marker}, code {@code ESBL}, kind {@code MARKERS}; then the antibiotics'
     * and the facilities' labels, which those two projections pass themselves (the other kinds pass theirs through
     * {@code StableRows}, as the row of a missing stable row above shows).
     */
    @Test
    void aStableRowWhoseReleaseIdNamesNoStoredReleaseOfItsKind() {
        assertThat(ReferenceReleaseLoader.foreignReleaseId(LABEL, CODE, KIND))
                .isEqualTo("Resistance marker code ESBL carries a release id that names no stored release of markers."
                        + " A row's release id is written only by the loader.");
        assertThat(ReferenceReleaseLoader.foreignReleaseId(
                        AntibioticProjection.LABEL, "TST", ReferenceKind.ANTIBIOTICS))
                .isEqualTo("Antibiotic code TST carries a release id that names no stored release of antibiotics. A"
                        + " row's release id is written only by the loader.");
        assertThat(ReferenceReleaseLoader.foreignReleaseId(FacilityProjection.LABEL, "TST-F", ReferenceKind.FACILITIES))
                .isEqualTo("Facility code TST-F carries a release id that names no stored release of facilities. A"
                        + " row's release id is written only by the loader.");
    }

    /**
     * The cross-kind row (Erratum 1 to 5e, E5's row from M6.4b; E22): E5's fixed arguments, field
     * {@code eligibleGroups} and target list {@code organism groups}.
     */
    @Test
    void aReleaseThatNamesACodeItsTargetListDoesNotHold() {
        assertThat(ReferenceReleaseLoader.unknownReference(
                        KIND, 2, CODE, "eligibleGroups", ReferenceFields.TargetList.ORGANISM_GROUP))
                .isEqualTo("Release 2 of markers names ESBL in eligibleGroups, which is not a code of organism"
                        + " groups.");
    }

    // ---- the messages of M6.4 and M6.5 that were compared only with their own methods (unit M6-U2a's code review,
    // round 1, suggestion 9), and the two refusals that review added (suggestions 6 and 7) ----

    @Test
    void aReleaseThatChangesAnOrganismsKind() {
        assertThat(OrganismProjection.kindChanged(2, "ESCHERICHIA_COLI"))
                .isEqualTo("Release 2 of organisms changes the kind of organism ESCHERICHIA_COLI. An organism's kind"
                        + " never changes: list it under a new code, and name that code in replacedBy.");
    }

    @Test
    void aFormVersionListingAnOrganismOutsideTheCurrentRelease() {
        assertThat(ConfigLoader.formOrganismMissing("micro", "culture", 4, "TST_ORGANISM", 2))
                .isEqualTo("Form version 4 of department micro, test culture, lists organism TST_ORGANISM, which is"
                        + " not in release 2 of organisms, the current organism list. Every organism of a published"
                        + " form version needs its code in the organism list: add it in a new release.");
    }

    @Test
    void aFormVersionWithAnAntibioticOutsideTheCurrentRelease() {
        assertThat(ConfigLoader.formAntibioticMissing("micro", "culture", 4, "TST", 2))
                .isEqualTo("Form version 4 of department micro, test culture, has antibiotic TST on a panel, which is"
                        + " not in release 2 of antibiotics, the current antibiotic list. Every antibiotic of a"
                        + " published form version needs its code in the antibiotic list: add it in a new release.");
    }

    @Test
    void aFormVersionWithIsolatesWhenTheOrganismListHasNoRelease() {
        assertThat(ConfigLoader.noRelease(ReferenceKind.ORGANISMS))
                .isEqualTo("A published form version holds isolates, but the organisms list has no release:"
                        + " reference/organisms.json is missing.");
    }

    /**
     * The row of "The fixed messages" for a blank name or label (Erratum 2, E42; its literal owed to step M6.9b by
     * Erratum 3 to 5e, E51), with the same arguments as the over-the-limit row below.
     */
    @Test
    void aNameOrLabelThatIsBlank() {
        assertThat(ReferenceReleaseReader.blankText(PATH, "/markers/1/label"))
                .isEqualTo("A name or label is empty or holds only white space in reference/markers.json:"
                        + " /markers/1/label.");
    }

    @Test
    void aNameOrLabelOverTheLimit() {
        assertThat(ReferenceReleaseReader.textTooLong(PATH, "/markers/1/label"))
                .isEqualTo(
                        "A name or label is longer than 200 characters in reference/markers.json: /markers/1/label.");
    }

    @Test
    void anOrganismThatNamesItselfInReplacedBy() {
        assertThat(OrganismReleaseFile.replacedBySelf("TST_ORGANISM", "reference/organisms.json"))
                .isEqualTo("Organism TST_ORGANISM names itself in replacedBy in reference/organisms.json: a code is"
                        + " replaced by another code.");
    }

    @Test
    void aReleaseThatLeavesOutACode() {
        assertThat(ReferenceReleaseLoader.leavesOut(KIND, 3, CODE))
                .isEqualTo("Release 3 of markers leaves out ESBL, which release 2 holds. A code is never dropped: set"
                        + " \"active\": false in a new release instead.");
    }

    /**
     * A code moved to the kind's other list (unit M6-U2b's review round 1, finding 1): E5's fixed arguments, the list
     * {@code resistance markers} (the markers' one list, so the text shows which label reached the method).
     */
    @Test
    void aReleaseThatLeavesACodeOutOfItsList() {
        assertThat(ReferenceReleaseLoader.leavesOutOfList(KIND, 3, ReferenceFields.TargetList.RESISTANCE_MARKER, CODE))
                .isEqualTo("Release 3 of markers leaves out ESBL from its resistance markers, which release 2 holds"
                        + " there. A code stays in its own list: set \"active\": false in a new release instead, and"
                        + " give a new item a new code.");
    }
}
