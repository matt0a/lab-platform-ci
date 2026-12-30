package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.LabelRun;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Vocabulary;
import gy.gov.moh.nphrl.labplatform.config.Organisms;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.ResistanceMarkers;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Organisms, organism groups and resistance markers as releases (main-application plan, stage 6, 5e (a) and (c); step
 * M6.4). The shipped {@code reference/organisms.json} and {@code reference/markers.json} are
 * release 1 of their kinds, stored at the start; a later release is projected onto the stable rows
 * ({@code organism_group}, {@code organism}, {@code resistance_marker}) by the one ordered path, and each markers
 * release inserts its complete membership set ({@code resistance_marker_group}) under its own id. Step M6.4b adds the
 * cases of the references between the two kinds' lists that E22 names beside {@code ReferenceFieldsIT}'s: an unknown
 * group in the current and in an intermediate release, a retired group, a group added and used in one release, and a
 * group added by an organisms release of the same start.
 *
 * <p>Shares the isolation tests' database, where release 1 of each kind was stored at the start: every change is loaded
 * inside one rolled-back transaction ({@link ReferenceReleaseTx}), so the shared database keeps release 1 alone. Every
 * release number is read from the database or the tree, never written in a test. The release-1 content is compared with
 * culture v3's vocabulary as {@link IsolateVocabularies} serves it, never retyped.
 *
 * <p>Plain reference data: organism names, group captions and resistance markers named by code, standard name or the
 * form's label (D51, D73, D75); nothing here names an antibiotic.
 */
class OrganismReleasesIT extends DepartmentIsolationIT {

    /** The organism every move case moves: an Enterobacterales organism no other case touches. */
    private static final String MOVED = "MORGANELLA_MORGANII";

    @Autowired
    private ConfigLoader loader;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private jakarta.persistence.EntityManager entityManager;

    @Autowired
    private IsolateVocabularies vocabularies;

    @Autowired
    private Organisms organisms;

    @Autowired
    private ResistanceMarkers markers;

    private ReferenceReleaseTx transactions;

    @BeforeEach
    void createTheSupport() {
        transactions = new ReferenceReleaseTx(loader, transactionManager, entityManager);
    }

    // ---- release 1: the culture form's list ----

    /**
     * At the start: release 1 of each kind stored; every organism's code, name and group equal culture v3's, in its
     * order; the groups are v3's, in the order they first appear, captioned as v3's panels caption them, and
     * {@code OTHER} as "Other organisms"; every marker's label and eligible groups equal v3's; every stable row carries
     * release 1.
     */
    @Test
    void theShippedListsAreRelease1AndEqualCultureVersion3s() {
        Vocabulary v3 = cultureV3();

        assertThat(releaseNumbers(ReferenceKind.ORGANISMS)).containsExactly(1);
        assertThat(releaseNumbers(ReferenceKind.MARKERS)).containsExactly(1);
        assertThat(organisms.list())
                .extracting(Organisms.Organism::code, Organisms.Organism::name, Organisms.Organism::groupCode)
                .containsExactlyElementsOf(v3.organisms().stream()
                        .map(organism -> org.assertj.core.groups.Tuple.tuple(
                                organism.code(), organism.label(), organism.group()))
                        .toList());
        assertThat(organisms.list())
                .filteredOn(organism -> organism.kind() == Organisms.Kind.CATCH_ALL)
                .extracting(Organisms.Organism::code)
                .as("only the form's catch-all, \"Other organism (not on this list)\"")
                .containsExactly("OTHER_ORGANISM");
        List<String> groupsInFirstUse = new ArrayList<>();
        v3.organisms().forEach(organism -> {
            if (!groupsInFirstUse.contains(organism.group())) {
                groupsInFirstUse.add(organism.group());
            }
        });
        assertThat(groupRowsInOrder())
                .extracting(row -> row.split("\\|")[0])
                .containsExactlyElementsOf(groupsInFirstUse);
        for (String group : groupsInFirstUse) {
            List<LabelRun> expected = v3.antibioticPanels()
                    .panel(group)
                    .map(IsolateVocabularies.Panel::label)
                    .orElse(List.of(new LabelRun("Other organisms", false)));
            assertThat(organisms
                            .groupOf(firstOrganismOf(v3, group))
                            .orElseThrow()
                            .label())
                    .as("the caption of %s", group)
                    .isEqualTo(expected);
        }
        assertThat(eligibility(markers.list())).isEqualTo(sorted(v3.eligibleGroups()));
        assertThat(markerLabels()).isEqualTo(formLabels());
        assertThat(stampsOf("organism")).containsOnly("r1");
        assertThat(stampsOf("organism_group")).containsOnly("r1");
        assertThat(stampsOf("resistance_marker")).containsOnly("r1");
        assertThat(membershipRows(1)).hasSize(pairCount(v3.eligibleGroups()));
    }

    // ---- a later release ----

    /**
     * Release 2 moves Morganella morganii to the group {@code OTHER}: the row shows the new group; the stored release 1
     * still holds the old one; that organism alone carries release 2's id, and the other 22 organisms, the six groups
     * and the six markers keep release 1's (5e (a)); release 2's audit row counts 0 added, 1 changed, 0 retired.
     * Rolled back.
     */
    @Test
    void aReleaseThatMovesAnOrganismToAnotherGroupStampsThatOrganismAlone(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).addRelease("organisms", moving(MOVED, "OTHER"));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(releaseNumbers(ReferenceKind.ORGANISMS)).containsExactly(1, 2);
            assertThat(organisms.find(MOVED).orElseThrow().groupCode()).isEqualTo("OTHER");
            assertThat(storedOrganismGroup(1, MOVED))
                    .as("stored release 1 keeps its content")
                    .isEqualTo("ENTEROBACTERALES");
            assertThat(storedOrganismGroup(2, MOVED)).isEqualTo("OTHER");
            Map<String, String> stamps = organismStamps();
            assertThat(stamps).hasSize(23).containsEntry(MOVED, "r2");
            stamps.remove(MOVED);
            assertThat(stamps.values()).as("the other 22 organisms").hasSize(22).containsOnly("r1");
            assertThat(stampsOf("organism_group")).containsOnly("r1");
            assertThat(stampsOf("resistance_marker")).containsOnly("r1");
            assertThat(auditCounts(ReferenceKind.ORGANISMS, 2)).isEqualTo("0/1/0");
        });

        assertThat(releaseNumbers(ReferenceKind.ORGANISMS)).containsExactly(1);
        assertThat(stampsOf("organism")).containsOnly("r1");
    }

    /**
     * A note-only release of organisms and one of markers (5e (a)): each is stored and audited with 0, 0 and 0; no
     * stable row changes and no {@code release_id} moves (every row compared whole); the markers' note-only release
     * inserts a copy of the eligibility rows under its own id, and the current answer is unchanged. Rolled back.
     */
    @Test
    void noteOnlyReleasesOfOrganismsAndMarkersChangeNoStableRow(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease("organisms", MarkersFixture.noteOnly("Release 2 of the organism list, note only."))
                .addRelease("markers", MarkersFixture.noteOnly("Release 2 of the resistance markers, note only."));
        List<String> before = stableRowsWhole();
        List<ResistanceMarkers.Marker> answerBefore = markers.list();

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(stableRowsWhole()).as("no row and no stamp moves").isEqualTo(before);
            assertThat(auditCounts(ReferenceKind.ORGANISMS, 2)).isEqualTo("0/0/0");
            assertThat(auditCounts(ReferenceKind.MARKERS, 2)).isEqualTo("0/0/0");
            assertThat(membershipRows(2))
                    .as("a copy of release 1's set, under release 2")
                    .isEqualTo(membershipRows(1));
            assertThat(markers.list()).isEqualTo(answerBefore);
        });
    }

    /**
     * A start that skips a release, organisms (5e (a), "How a start loads a kind's releases"): one load of a tree two
     * releases ahead, where release 2 moves Morganella morganii and release 3 is note-only. The organism carries release
     * 2's id; release 2 counts 0, 1, 0 and release 3 counts 0, 0, 0. Rolled back.
     */
    @Test
    void aStartThatSkipsAnOrganismsReleaseStampsTheReleaseThatChangedTheRow(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease("organisms", moving(MOVED, "OTHER"))
                .addRelease("organisms", MarkersFixture.noteOnly("Release 3 of the organism list, note only."));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(releaseNumbers(ReferenceKind.ORGANISMS)).containsExactly(1, 2, 3);
            assertThat(organismStamps()).containsEntry(MOVED, "r2");
            assertThat(auditCounts(ReferenceKind.ORGANISMS, 2)).isEqualTo("0/1/0");
            assertThat(auditCounts(ReferenceKind.ORGANISMS, 3)).isEqualTo("0/0/0");
        });
    }

    /**
     * A start that skips a release, markers: release 2 removes MBL's eligibility for {@code A_BAUMANNII} and release 3
     * is note-only, loaded in one go. Releases 2 and 3 each hold their full eligibility set under their own ids; the
     * current answer is release 3's, equal to release 2's; release 1's set is untouched. Rolled back.
     */
    @Test
    void aStartThatSkipsAMarkersReleaseInsertsEachReleasesWholeSet(@TempDir Path temp) {
        List<String> release1 = membershipRows(1);
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease("markers", removingEligibility("MBL", "A_BAUMANNII"))
                .addRelease("markers", MarkersFixture.noteOnly("Release 3 of the resistance markers, note only."));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            List<String> expected = new ArrayList<>(release1);
            expected.remove("MBL|A_BAUMANNII");
            assertThat(membershipRows(2)).isEqualTo(expected);
            assertThat(membershipRows(3)).isEqualTo(expected);
            assertThat(membershipRows(1)).isEqualTo(release1);
            assertThat(markers.eligibleGroups("MBL")).containsExactly("ENTEROBACTERALES", "P_AERUGINOSA");
        });
    }

    /**
     * A release 2 that removes one marker's eligibility for one group: the current answer lacks it, and release 1's
     * membership rows still hold it (finding 5). The answer is read through {@link ResistanceMarkers}, so a reader that
     * ignored {@code release_id} would still answer it (planted fault 3). Rolled back.
     */
    @Test
    void aReleaseThatRemovesAnEligibilityRemovesItFromTheCurrentAnswerOnly(@TempDir Path temp) {
        ConfigTree tree =
                ConfigTree.copyOfRealConfig(temp).addRelease("markers", removingEligibility("MBL", "A_BAUMANNII"));
        assertThat(markers.eligibleGroups("MBL")).contains("A_BAUMANNII");

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(markers.eligibleGroups("MBL")).containsExactly("ENTEROBACTERALES", "P_AERUGINOSA");
            assertThat(markers.list())
                    .filteredOn(marker -> marker.code().equals("MBL"))
                    .singleElement()
                    .satisfies(marker -> assertThat(marker.eligibleGroups()).doesNotContain("A_BAUMANNII"));
            assertThat(membershipRows(1)).contains("MBL|A_BAUMANNII");
            assertThat(stampsOf("resistance_marker"))
                    .as("an eligibility is not a marker's content")
                    .containsOnly("r1");
            assertThat(auditCounts(ReferenceKind.MARKERS, 2)).isEqualTo("0/0/0");
        });

        assertThat(markers.eligibleGroups("MBL")).contains("A_BAUMANNII");
    }

    // ---- hand edits ----

    /**
     * A hand-edited membership row (second reading before round 5, point 2): one eligibility row of the stored current
     * release is deleted by SQL before the transaction's first load. The next load is refused, the set not repaired, and
     * nothing is written. Rolled back.
     */
    @Test
    void aHandEditedMembershipRowIsRefused(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int stored = releaseNumbers(ReferenceKind.MARKERS).getLast();

        transactions.rollbackAfter(() -> {
            long auditBefore = releaseAudits();
            jdbc.sql("""
                            DELETE FROM resistance_marker_group
                             WHERE marker_code = 'VRE' AND release_id =
                                   (SELECT id FROM reference_release WHERE kind = 'MARKERS' AND release = :release)
                            """).param("release", stored).update();

            assertThatThrownBy(() -> transactions.load(tree))
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage(ReferenceReleaseLoader.membershipDiffers(ReferenceKind.MARKERS, stored));
            assertThat(releaseAudits()).isEqualTo(auditBefore);
        });

        assertThat(membershipRows(stored)).contains("VRE|E_FAECALIS_FAECIUM");
    }

    /**
     * A hand-edited organism (its {@code group_code} changed by SQL before the transaction's first load) is restored at
     * the next load, keeps its {@code release_id}, and no release row and no audit row is written. Rolled back.
     */
    @Test
    void aHandEditedOrganismIsRestoredAndKeepsItsReleaseId(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        List<String> before = stableRowsWhole();

        transactions.rollbackAfter(() -> {
            long auditBefore = releaseAudits();
            jdbc.sql("UPDATE organism SET group_code = 'OTHER' WHERE code = :code")
                    .param("code", MOVED)
                    .update();

            transactions.load(tree);

            assertThat(stableRowsWhole()).as("restored, with release 1's id").isEqualTo(before);
            assertThat(releaseNumbers(ReferenceKind.ORGANISMS)).containsExactly(1);
            assertThat(releaseAudits()).isEqualTo(auditBefore);
        });
    }

    // ---- refusals ----

    /**
     * A code is never dropped: a release that leaves out a code the release before it holds is refused with the fixed
     * message; nothing is written. As Erratum 2 to 5e, E37 says, the dropped code is one no other shipped file names:
     * release 2 adds the test-only organism {@code TST_ORGANISM}, release 3 leaves it out. The culture forms name all 23
     * shipped codes; a release dropping one of them would meet this same leave-out check first (the ordered path runs
     * it before the projection), and without it the loader's start-up form check of M6.5, which runs after the
     * projection, would refuse it; a code no form names keeps the case on the leave-out check alone.
     */
    @Test
    void aReleaseThatLeavesOutAnOrganismIsRefused(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease(
                        "organisms",
                        file -> ((ArrayNode) file.get("organisms"))
                                .addObject()
                                .put("code", "TST_ORGANISM")
                                .put("name", "Test organism (illustrative)")
                                .put("groupCode", "OTHER")
                                .put("kind", "SPECIES")
                                .put("gram", "OTHER")
                                .putNull("replacedBy")
                                .put("active", true))
                .addRelease("organisms", file -> {
                    ArrayNode list = (ArrayNode) file.get("organisms");
                    list.remove(list.size() - 1);
                });
        List<String> before = stableRowsWhole();

        transactions.rollbackAfter(() -> assertThatThrownBy(() -> transactions.load(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseLoader.leavesOut(ReferenceKind.ORGANISMS, 3, "TST_ORGANISM")));

        assertThat(stableRowsWhole()).isEqualTo(before);
        assertThat(releaseNumbers(ReferenceKind.ORGANISMS)).containsExactly(1);
    }

    /**
     * A code moved from one list to the other is refused (unit M6-U2b's review round 1, finding 1; 5e (a), "Codes are
     * never dropped or reused"): release k+1 adds the test-only organism {@code TST_ORGANISM} and is stored; release
     * k+2 lists {@code TST_ORGANISM} as a group instead of an organism. Every code of k+1 is still somewhere in k+2, so
     * only the list-by-list check can refuse it. The refusal names the list; nothing of release k+2 is written (no
     * release row, no audit row, every stable row as release k+1 left it). Rolled back.
     */
    @Test
    void aReleaseThatMovesAnOrganismCodeIntoTheGroupsIsRefused(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int k = tree.read(ReferenceReleaseReader.currentFile(ReferenceKind.ORGANISMS))
                .at("/x-release/number")
                .intValue();
        tree.addRelease("organisms", addingTestOrganism());
        List<String> shipped = stableRowsWhole();

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            List<String> before = stableRowsWhole();
            long auditBefore = releaseAudits();
            tree.addRelease("organisms", removingOrganism("TST_ORGANISM").andThen(addingGroup("TST_ORGANISM")));

            assertThatThrownBy(() -> transactions.load(tree))
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage(ReferenceReleaseLoader.leavesOutOfList(
                            ReferenceKind.ORGANISMS, k + 2, ReferenceFields.TargetList.ORGANISM, "TST_ORGANISM"));
            assertThat(before)
                    .filteredOn(row -> row.startsWith("organism|TST_ORGANISM|"))
                    .singleElement()
                    .satisfies(row -> assertThat(row).endsWith("|true|r" + (k + 1)));
            assertThat(before).noneMatch(row -> row.startsWith("organism_group|TST_ORGANISM|"));
            assertThat(stableRowsWhole()).isEqualTo(before);
            assertThat(releaseNumbers(ReferenceKind.ORGANISMS).getLast()).isEqualTo(k + 1);
            assertThat(releaseAudits()).isEqualTo(auditBefore);
        });

        assertThat(stableRowsWhole()).isEqualTo(shipped);
    }

    /**
     * A release id set on a stable row is checked (register item 148; Erratum 3 to 5e, E49; step M6.9b): the
     * {@code release_id} of ESCHERICHIA_COLI set by SQL to the id of the stored markers release 1, before the
     * transaction's first load; the tree is the shipped one. The key accepts that id, so only the loader's check can
     * refuse it: the load is refused with the release-id message naming the label {@code Organism}, the code and
     * {@code organisms} (the check of a projection built on {@code StableRows}); nothing is written (no release row,
     * no audit row, the row keeps the id the set-up gave it). Rolled back.
     */
    @Test
    void aReleaseIdOfAnotherKindsReleaseOnAnOrganismIsRefused(@TempDir Path temp) {
        ConfigTree same = ConfigTree.copyOfRealConfig(temp);
        List<String> before = stableRowsWhole();

        transactions.rollbackAfter(() -> {
            long auditBefore = releaseAudits();
            assertThat(jdbc.sql("""
                            UPDATE organism SET release_id = (SELECT id FROM reference_release
                                                               WHERE kind = 'MARKERS' AND release = 1)
                             WHERE code = 'ESCHERICHIA_COLI'
                            """).update()).isOne();

            assertThatThrownBy(() -> transactions.load(same))
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage(ReferenceReleaseLoader.foreignReleaseId(
                            "Organism", "ESCHERICHIA_COLI", ReferenceKind.ORGANISMS));

            assertThat(releaseNumbers(ReferenceKind.ORGANISMS)).containsExactly(1);
            assertThat(releaseAudits()).isEqualTo(auditBefore);
            assertThat(jdbc.sql("""
                            SELECT r.kind || ' ' || r.release FROM organism o
                              JOIN reference_release r ON r.id = o.release_id
                             WHERE o.code = 'ESCHERICHIA_COLI'
                            """).query(String.class).single())
                    .as("the row keeps the id the set-up gave it")
                    .isEqualTo("MARKERS 1");
        });

        assertThat(stableRowsWhole()).isEqualTo(before);
    }

    /**
     * A release that changes an organism's {@code kind} is refused (5e (a): "It may not change an organism's kind"); a
     * taxonomic change gets a new code instead. Nothing is written.
     */
    @Test
    void aReleaseThatChangesAnOrganismsKindIsRefused(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease("organisms", organism("ESCHERICHIA_COLI", entry -> entry.put("kind", "SPECIES_GROUP")));

        transactions.rollbackAfter(() -> assertThatThrownBy(() -> transactions.load(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(OrganismProjection.kindChanged(2, "ESCHERICHIA_COLI")));

        assertThat(organisms.find("ESCHERICHIA_COLI").orElseThrow().kind()).isEqualTo(Organisms.Kind.SPECIES);
        assertThat(releaseNumbers(ReferenceKind.ORGANISMS)).containsExactly(1);
    }

    /**
     * The parsers' length limit ({@link ReferenceReleaseReader#TEXT_LIMIT}, unit M6-U2a's code review, round 1,
     * suggestion 6) is R4's: each of the three CHECKs that bound a name or label holds that same limit, read from the
     * catalogue of this database, so a later migration that changes one turns this red instead of letting a file pass
     * the parser and fail at the row.
     */
    @Test
    void theParsersLengthLimitIsTheLimitOfR4sChecks() {
        assertThat(jdbc.sql("""
                                SELECT conname || '|' || pg_get_constraintdef(oid) FROM pg_constraint
                                 WHERE conname IN ('organism_name_check', 'resistance_marker_label_check',
                                                   'resistance_marker_standard_name_check')
                                 ORDER BY conname
                                """).query(String.class).list())
                .containsExactly(
                        "organism_name_check|CHECK (((btrim(name) <> ''::text) AND (length(name) <= "
                                + ReferenceReleaseReader.TEXT_LIMIT + ")))",
                        "resistance_marker_label_check|CHECK (((btrim(label) <> ''::text) AND (length(label) <= "
                                + ReferenceReleaseReader.TEXT_LIMIT + ")))",
                        "resistance_marker_standard_name_check|CHECK (((btrim(standard_name) <> ''::text) AND"
                                + " (length(standard_name) <= " + ReferenceReleaseReader.TEXT_LIMIT + ")))");
    }

    // ---- references between code lists (step M6.4b; Erratum 1 to 5e, E22) ----

    /**
     * An unknown group in the current release (E6's case, moved to M6.4b): a markers release whose
     * {@code eligibleGroups} names a code no organism group holds is refused with the cross-kind message; nothing is
     * written.
     */
    @Test
    void aMarkersReleaseNamingAnUnknownGroupIsRefused(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int next = MarkersFixture.currentNumber(tree) + 1;
        tree.addRelease("markers", addingEligibility("VRE", "UNKNOWN_GROUP"));
        long auditBefore = releaseAudits();

        transactions.rollbackAfter(() -> assertThatThrownBy(() -> transactions.load(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Release " + next + " of markers names UNKNOWN_GROUP in eligibleGroups, which is not a code"
                        + " of organism groups."));

        assertThat(releaseNumbers(ReferenceKind.MARKERS)).containsExactly(1);
        assertThat(releaseAudits()).isEqualTo(auditBefore);
    }

    /**
     * An unknown reference in an unseen intermediate release (row 3's declaration case, written out): release k+1 adds
     * {@code NO_SUCH_GROUP} to VRE's {@code eligibleGroups}, and release k+2, the current one, removes it again. The
     * check runs on every release file, not only the current one, so the load is refused naming release k+1.
     */
    @Test
    void anUnknownGroupInAnUnseenIntermediateMarkersReleaseIsRefused(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int intermediate = MarkersFixture.currentNumber(tree) + 1;
        tree.addRelease("markers", addingEligibility("VRE", "NO_SUCH_GROUP"))
                .addRelease("markers", removingEligibility("VRE", "NO_SUCH_GROUP"));

        transactions.rollbackAfter(() -> assertThatThrownBy(() -> transactions.load(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage("Release " + intermediate + " of markers names NO_SUCH_GROUP in eligibleGroups, which is"
                        + " not a code of organism groups."));

        assertThat(releaseNumbers(ReferenceKind.MARKERS)).containsExactly(1);
    }

    /**
     * A retired code is a valid reference: an organisms release retires the group {@code E_FAECALIS_FAECIUM}
     * ({@code active: false}, its organisms unchanged), and a note-only markers release still names it for VRE. The load
     * succeeds; the group's row is inactive; the new markers release's eligibility set holds VRE with it. Rolled back.
     */
    @Test
    void aRetiredGroupIsAValidReference(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int markersRelease = MarkersFixture.currentNumber(tree) + 1;
        tree.addRelease("organisms", group("E_FAECALIS_FAECIUM", entry -> entry.put("active", false)))
                .addRelease("markers", MarkersFixture.noteOnly("A markers release over a retired group, note only."));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(jdbc.sql("SELECT active FROM organism_group WHERE code = 'E_FAECALIS_FAECIUM'")
                            .query(Boolean.class)
                            .single())
                    .isFalse();
            assertThat(membershipRows(markersRelease)).contains("VRE|E_FAECALIS_FAECIUM");
        });
    }

    /**
     * A reference within one release: an organisms release adds the group {@code TEST_GROUP} and moves one organism into
     * it. The organism's group is checked against the same file's groups, not the stored rows, so the load succeeds and
     * the organism's row names {@code TEST_GROUP}. Rolled back.
     */
    @Test
    void aGroupAddedAndUsedInOneReleaseLoads(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease("organisms", addingGroup("TEST_GROUP").andThen(moving(MOVED, "TEST_GROUP")));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(organisms.find(MOVED).orElseThrow().groupCode()).isEqualTo("TEST_GROUP");
        });
    }

    /**
     * A reference to a list loaded earlier in the same start: one load of an organisms release adding
     * {@code TEST_GROUP_B} and a markers release naming it as an eligible group. Organisms load before markers
     * ({@link ReferenceKind}'s order), so the group's row exists when the markers release is checked; the load succeeds.
     * Rolled back.
     */
    @Test
    void aGroupAddedByAnOrganismsReleaseOfTheSameStartIsAValidReference(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        int markersRelease = MarkersFixture.currentNumber(tree) + 1;
        tree.addRelease("organisms", addingGroup("TEST_GROUP_B"))
                .addRelease("markers", addingEligibility("VRE", "TEST_GROUP_B"));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(membershipRows(markersRelease)).contains("VRE|TEST_GROUP_B");
        });
    }

    // ---- helpers: the releases' edits ----

    /** The edit of a markers release that adds {@code group} to {@code marker}'s eligible groups. */
    static Consumer<ObjectNode> addingEligibility(String marker, String group) {
        return file -> {
            for (JsonNode entry : file.get("markers")) {
                if (entry.get("code").asString().equals(marker)) {
                    ((ArrayNode) entry.get("eligibleGroups")).add(group);
                }
            }
        };
    }

    /** The edit of an organisms release that changes the group entry {@code code}. */
    static Consumer<ObjectNode> group(String code, Consumer<ObjectNode> change) {
        return file -> {
            for (JsonNode entry : file.get("groups")) {
                if (entry.get("code").asString().equals(code)) {
                    change.accept((ObjectNode) entry);
                }
            }
        };
    }

    /** The edit of an organisms release that adds a test-only group {@code code}, labelled as test data. */
    static Consumer<ObjectNode> addingGroup(String code) {
        return file -> {
            ObjectNode group = ((ArrayNode) file.get("groups")).addObject();
            group.put("code", code);
            group.putArray("label")
                    .addObject()
                    .put("text", "Test group (test only)")
                    .put("italic", false);
            group.put("active", true);
        };
    }

    /** The edit of an organisms release that adds the test-only organism {@code TST_ORGANISM} (group OTHER), last. */
    static Consumer<ObjectNode> addingTestOrganism() {
        return file -> ((ArrayNode) file.get("organisms"))
                .addObject()
                .put("code", "TST_ORGANISM")
                .put("name", "Test organism (illustrative)")
                .put("groupCode", "OTHER")
                .put("kind", "SPECIES")
                .put("gram", "OTHER")
                .putNull("replacedBy")
                .put("active", true);
    }

    /** The edit of an organisms release that removes the organism {@code code} (so the release leaves it out). */
    static Consumer<ObjectNode> removingOrganism(String code) {
        return file -> {
            ArrayNode list = (ArrayNode) file.get("organisms");
            for (int i = list.size() - 1; i >= 0; i--) {
                if (list.get(i).get("code").asString().equals(code)) {
                    list.remove(i);
                }
            }
        };
    }

    /** The edit of an organisms release that moves {@code code} to {@code group}. */
    static Consumer<ObjectNode> moving(String code, String group) {
        return organism(code, entry -> entry.put("groupCode", group));
    }

    /** The edit of an organisms release that changes the entry of {@code code}. */
    static Consumer<ObjectNode> organism(String code, Consumer<ObjectNode> change) {
        return file -> {
            for (JsonNode entry : file.get("organisms")) {
                if (entry.get("code").asString().equals(code)) {
                    change.accept((ObjectNode) entry);
                }
            }
        };
    }

    /** The edit of a markers release that removes {@code group} from {@code marker}'s eligible groups. */
    static Consumer<ObjectNode> removingEligibility(String marker, String group) {
        return file -> {
            for (JsonNode entry : file.get("markers")) {
                if (entry.get("code").asString().equals(marker)) {
                    ArrayNode groups = (ArrayNode) entry.get("eligibleGroups");
                    for (int i = groups.size() - 1; i >= 0; i--) {
                        if (groups.get(i).asString().equals(group)) {
                            groups.remove(i);
                        }
                    }
                }
            }
        };
    }

    // ---- helpers: culture v3 as IsolateVocabularies serves it ----

    /** Culture v3's vocabulary, as {@link IsolateVocabularies} answers it in a system scope (never retyped). */
    private Vocabulary cultureV3() {
        AtomicReference<Vocabulary> v3 = new AtomicReference<>();
        transactions.rollbackAfter(() -> vocabularies.forDepartment(SeededDepartments.MICRO_ID).stream()
                .filter(test -> test.testCode().equals("culture"))
                .flatMap(test -> test.versions().values().stream())
                .filter(vocabulary -> vocabulary.version() == 3)
                .forEach(v3::set));
        return java.util.Objects.requireNonNull(v3.get(), "culture v3's vocabulary");
    }

    private static String firstOrganismOf(Vocabulary v3, String group) {
        return v3.organisms().stream()
                .filter(organism -> organism.group().equals(group))
                .findFirst()
                .orElseThrow()
                .code();
    }

    /** v3's phenotype labels by code, read from the shipped form at the markers fixture's own place (never retyped). */
    private static Map<String, String> formLabels() {
        JsonNode labels;
        try {
            labels = tools.jackson.databind.json.JsonMapper.builder()
                    .build()
                    .readTree(java.nio.file.Files.readString(ConfigTree.SOURCE.resolve(MarkersFixture.CULTURE_V3)))
                    .at(MarkersFixture.PHENOTYPES + "/items/x-enum-labels");
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        Map<String, String> byCode = new TreeMap<>();
        labels.properties()
                .forEach(entry -> byCode.put(entry.getKey(), entry.getValue().asString()));
        return byCode;
    }

    private static Map<String, List<String>> sorted(Map<String, java.util.Set<String>> eligible) {
        Map<String, List<String>> sorted = new TreeMap<>();
        eligible.forEach((marker, groups) -> sorted.put(marker, List.copyOf(new TreeSet<>(groups))));
        return sorted;
    }

    private static Map<String, List<String>> eligibility(List<ResistanceMarkers.Marker> list) {
        Map<String, List<String>> byCode = new TreeMap<>();
        list.forEach(marker -> byCode.put(marker.code(), marker.eligibleGroups()));
        return byCode;
    }

    private static int pairCount(Map<String, java.util.Set<String>> eligible) {
        return eligible.values().stream().mapToInt(java.util.Set::size).sum();
    }

    // ---- helpers: the database ----

    private List<Integer> releaseNumbers(ReferenceKind kind) {
        return jdbc.sql("SELECT release FROM reference_release WHERE kind = :kind ORDER BY release")
                .param("kind", kind.name())
                .query(Integer.class)
                .list();
    }

    private long releaseAudits() {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'REFERENCE_RELEASE_LOADED'")
                .query(Long.class)
                .single();
    }

    /** added/changed/retired of the audit row of release {@code release} of {@code kind}. */
    private String auditCounts(ReferenceKind kind, int release) {
        return jdbc.sql("""
                        SELECT (diff->>'added') || '/' || (diff->>'changed') || '/' || (diff->>'retired')
                          FROM audit_event
                         WHERE action = 'REFERENCE_RELEASE_LOADED' AND diff->>'kind' = :kind
                               AND (diff->>'release')::int = :release
                        """)
                .param("kind", kind.name())
                .param("release", release)
                .query(String.class)
                .single();
    }

    /** Each stable table's rows whole, content and the release that last changed them, in one list. */
    private List<String> stableRowsWhole() {
        List<String> rows = new ArrayList<>(jdbc.sql("""
                        SELECT 'organism_group|' || g.code || '|' || g.label::text || '|' || g.display_order || '|'
                               || g.active || '|r' || coalesce(r.release::text, '-')
                          FROM organism_group g LEFT JOIN reference_release r ON r.id = g.release_id
                         ORDER BY g.code
                        """).query(String.class).list());
        rows.addAll(jdbc.sql("""
                        SELECT 'organism|' || o.code || '|' || o.name || '|' || o.group_code || '|' || o.kind || '|'
                               || o.gram || '|' || coalesce(o.replaced_by, '-') || '|' || o.display_order || '|'
                               || o.active || '|r' || coalesce(r.release::text, '-')
                          FROM organism o LEFT JOIN reference_release r ON r.id = o.release_id
                         ORDER BY o.code
                        """).query(String.class).list());
        rows.addAll(jdbc.sql("""
                        SELECT 'resistance_marker|' || m.code || '|' || m.label || '|' || m.standard_name || '|'
                               || m.active || '|r' || coalesce(r.release::text, '-')
                          FROM resistance_marker m LEFT JOIN reference_release r ON r.id = m.release_id
                         ORDER BY m.code
                        """).query(String.class).list());
        return rows;
    }

    /** The group rows in display order, code|display_order. */
    private List<String> groupRowsInOrder() {
        return jdbc.sql("SELECT code || '|' || display_order FROM organism_group ORDER BY display_order")
                .query(String.class)
                .list();
    }

    /** The stable tables {@link #stampsOf} reads (the only table names put into its statement). */
    private static final java.util.Set<String> STABLE_TABLES =
            java.util.Set.of("organism", "organism_group", "resistance_marker");

    /** The stamp (r + the release that last changed the row) of every row of a stable table. */
    private List<String> stampsOf(String table) {
        if (!STABLE_TABLES.contains(table)) {
            throw new IllegalArgumentException("Not a stable table of M6.4: " + table);
        }
        return jdbc.sql("SELECT 'r' || coalesce(r.release::text, '-') FROM " + table
                        + " t LEFT JOIN reference_release r ON r.id = t.release_id")
                .query(String.class)
                .list();
    }

    /** Each organism's stamp, by code. */
    private Map<String, String> organismStamps() {
        Map<String, String> stamps = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT o.code, 'r' || coalesce(r.release::text, '-') AS stamp
                          FROM organism o LEFT JOIN reference_release r ON r.id = o.release_id ORDER BY o.code
                        """)
                .query((rs, n) -> Map.entry(rs.getString("code"), rs.getString("stamp")))
                .list()
                .forEach(entry -> stamps.put(entry.getKey(), entry.getValue()));
        return stamps;
    }

    /** The group of {@code code} in the stored content of organisms release {@code release}. */
    private String storedOrganismGroup(int release, String code) {
        return jdbc.sql("""
                        SELECT entry->>'groupCode' FROM reference_release r,
                               jsonb_array_elements(r.content->'organisms') entry
                         WHERE r.kind = 'ORGANISMS' AND r.release = :release AND entry->>'code' = :code
                        """)
                .param("release", release)
                .param("code", code)
                .query(String.class)
                .single();
    }

    /** The membership set of markers release {@code release}, MARKER|GROUP, ordered. */
    private List<String> membershipRows(int release) {
        return jdbc.sql("""
                        SELECT m.marker_code || '|' || m.group_code FROM resistance_marker_group m
                          JOIN reference_release r ON r.id = m.release_id
                         WHERE r.kind = 'MARKERS' AND r.release = :release
                         ORDER BY 1
                        """).param("release", release).query(String.class).list();
    }

    /** The markers' labels by code, from the table. */
    private Map<String, String> markerLabels() {
        Map<String, String> labels = new TreeMap<>();
        jdbc.sql("SELECT code, label FROM resistance_marker")
                .query((rs, n) -> Map.entry(rs.getString("code"), rs.getString("label")))
                .list()
                .forEach(entry -> labels.put(entry.getKey(), entry.getValue()));
        return labels;
    }
}
