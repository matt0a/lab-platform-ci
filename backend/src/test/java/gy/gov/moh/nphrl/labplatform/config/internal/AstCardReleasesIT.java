package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.config.AstCards;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.node.ObjectNode;

/**
 * Cards as releases (main-application plan, stage 6, 5e (d); step M6.7, "AstCardReleasesIT"), on the isolation tests'
 * shared database, each load inside one rolled-back transaction ({@link ReferenceReleaseTx}). The fixture cards
 * ({@link CardsFixture}) are added as the first card release on a copy of the shipped tree, which also gets the
 * test-only screening tests their screen entries name ({@link ScreeningTestsFixture}). Answers are read through
 * {@link AstCards}, which reads the database (5e (d)). No card release ships (M6-Q7), so k (read from the tree) is 0
 * today; the cases hold as written if one ships. Every row query names the fixture's own codes ({@code TEST_G...}).
 */
class AstCardReleasesIT extends DepartmentIsolationIT {

    @Autowired
    private ConfigLoader loader;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private jakarta.persistence.EntityManager entityManager;

    @Autowired
    private AstCards cards;

    private ReferenceReleaseTx transactions;

    @BeforeEach
    void createTheSupport() {
        transactions = new ReferenceReleaseTx(loader, transactionManager, entityManager);
    }

    /**
     * The order is the printed order (by position): TEST_GN1's entries are not in the codes' order, and TEST_GP1's file
     * lists its entries out of their printed order; both come back by position. Rolled back.
     */
    @Test
    void entriesComeInTheCardsPrintedOrder(@TempDir Path temp) {
        ConfigTree tree = treeWithFixtureCards(temp);

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(cards.entries(CardsFixture.GN))
                    .extracting(AstCards.Entry::position, AstCardReleasesIT::code)
                    .containsExactly(
                            tuple(1, "AMP"),
                            tuple(2, "SXT"),
                            tuple(3, "CIP"),
                            tuple(4, "GEN"),
                            tuple(5, "NIT"),
                            tuple(6, ScreeningTestsFixture.SCREEN_A));
            assertThat(cards.entries(CardsFixture.GP))
                    .extracting(AstCardReleasesIT::code)
                    .containsExactly("OXA", "VAN", "LNZ", ScreeningTestsFixture.SCREEN_B);
        });
    }

    /**
     * {@code cardsFor} follows the organism's group; urine-only, on-card and "not claimed" answer as the fixture says.
     * Rolled back.
     */
    @Test
    void cardsForFollowsGroupsAndTheMarksAnswer(@TempDir Path temp) {
        ConfigTree tree = treeWithFixtureCards(temp);

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(cards.cardsFor("ESCHERICHIA_COLI"))
                    .extracting(AstCards.Card::code)
                    .containsExactly(CardsFixture.GN);
            assertThat(cards.cardsFor("STAPHYLOCOCCUS_AUREUS"))
                    .extracting(AstCards.Card::code)
                    .containsExactly(CardsFixture.GP);
            assertThat(cards.cardsFor("ENTEROCOCCUS_FAECIUM"))
                    .extracting(AstCards.Card::code)
                    .containsExactly(CardsFixture.GP);
            assertThat(cards.cardsFor("CANDIDA_ALBICANS")).isEmpty();
            assertThat(cards.onCard(CardsFixture.GN, "NIT")).isTrue();
            assertThat(cards.onCard(CardsFixture.GN, "VAN")).isFalse();
            assertThat(cards.urineOnly(CardsFixture.GN, "NIT")).isTrue();
            assertThat(cards.urineOnly(CardsFixture.GN, "AMP")).isFalse();
            assertThat(cards.expectedNotClaimed(CardsFixture.GN, "KLEBSIELLA_PNEUMONIAE", "AMP"))
                    .isTrue();
            assertThat(cards.expectedNotClaimed(CardsFixture.GN, "ESCHERICHIA_COLI", "AMP"))
                    .isFalse();
            assertThat(cards.card(CardsFixture.GP).orElseThrow().groups())
                    .containsExactly("E_FAECALIS_FAECIUM", "S_AUREUS");
        });
    }

    /**
     * Then a second release that removes one entry (TEST_GN1's GEN), one group membership (TEST_GP1's
     * {@code E_FAECALIS_FAECIUM}) and one exclusion (TEST_GN1's): each is gone from the current answer, and the first
     * release's membership rows still hold all three (finding 5). The card rows keep the first release's id: groups,
     * entries and exclusions are membership, not a card's content, so the release counts 0, 0, 0. Rolled back.
     */
    @Test
    void aSecondReleaseRemovesAnEntryAGroupAndAnExclusionFromTheCurrentAnswerOnly(@TempDir Path temp) {
        ConfigTree tree = treeWithFixtureCards(temp);
        int k = CardsFixture.currentNumber(tree) - 1;

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            tree.addRelease("cards", removingThree());

            transactions.load(tree);

            assertThat(cards.entries(CardsFixture.GN))
                    .extracting(AstCardReleasesIT::code)
                    .doesNotContain("GEN")
                    .hasSize(5);
            assertThat(cards.cardsFor("ENTEROCOCCUS_FAECIUM")).isEmpty();
            assertThat(cards.expectedNotClaimed(CardsFixture.GN, "KLEBSIELLA_PNEUMONIAE", "AMP"))
                    .isFalse();
            assertThat(entriesOf(k + 1)).contains("TEST_GN1|4|GEN");
            assertThat(groupsOf(k + 1)).contains("TEST_GP1|E_FAECALIS_FAECIUM");
            assertThat(exclusionsOf(k + 1)).contains("TEST_GN1|AMP|KLEBSIELLA_PNEUMONIAE");
            assertThat(entriesOf(k + 2)).doesNotContain("TEST_GN1|4|GEN");
            assertThat(cardStamps()).containsOnly("r" + (k + 1)).hasSize(2);
            assertThat(auditCounts(k + 2)).isEqualTo("0/0/0");
        });
    }

    /** A release that leaves out a card code is refused (E37: the test-only TEST_GP1, which no shipped file names). */
    @Test
    void aReleaseThatLeavesOutACardIsRefused(@TempDir Path temp) {
        ConfigTree tree = treeWithFixtureCards(temp);
        int k = CardsFixture.currentNumber(tree) - 1;
        tree.addRelease("cards", CardsFixture.removingCard(CardsFixture.GP));

        transactions.rollbackAfter(() -> assertThatThrownBy(() -> transactions.load(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseLoader.leavesOut(ReferenceKind.CARDS, k + 2, CardsFixture.GP)));

        assertThat(jdbc.sql("SELECT count(*) FROM ast_card WHERE code LIKE 'TEST_G%'")
                        .query(Long.class)
                        .single())
                .isZero();
    }

    /**
     * A note-only card release keeps every card row's {@code release_id} and inserts a copy of the groups, entries and
     * exclusions under its own id, so the current answer is unchanged (5e (a)). Rolled back.
     */
    @Test
    void aNoteOnlyReleaseCopiesTheSetsAndMovesNoCardRow(@TempDir Path temp) {
        ConfigTree tree = treeWithFixtureCards(temp);
        int k = CardsFixture.currentNumber(tree) - 1;

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            List<AstCards.Entry> before = cards.entries(CardsFixture.GN);
            tree.addRelease("cards", MarkersFixture.noteOnly("Note only."));

            transactions.load(tree);

            assertThat(cardStamps()).containsOnly("r" + (k + 1)).hasSize(2);
            assertThat(entriesOf(k + 2)).isEqualTo(entriesOf(k + 1)).hasSize(10);
            assertThat(groupsOf(k + 2)).isEqualTo(groupsOf(k + 1)).hasSize(3);
            assertThat(exclusionsOf(k + 2)).isEqualTo(exclusionsOf(k + 1)).hasSize(2);
            assertThat(cards.entries(CardsFixture.GN)).isEqualTo(before);
            assertThat(auditCounts(k + 2)).isEqualTo("0/0/0");
        });
    }

    /**
     * A retired card is still answered, with {@code active} false (unit M6-U2b's review round 1, finding 5; the note on
     * {@link AstCards}): with the fixture release k+1 stored, release k+2 retires TEST_GP1. {@code card} answers it with
     * {@code active} false, {@code cardsFor} still lists it for a Staphylococcus with {@code active} false, its row
     * carries release k+2's id while TEST_GN1 keeps k+1's, and the audit row counts 0 added, 0 changed, 1 retired.
     * Rolled back.
     */
    @Test
    void aRetiredCardIsStillAnsweredWithActiveFalse(@TempDir Path temp) {
        ConfigTree tree = treeWithFixtureCards(temp);
        int k = CardsFixture.currentNumber(tree) - 1;

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            tree.addRelease("cards", CardsFixture.card(CardsFixture.GP, card -> card.put("active", false)));

            transactions.load(tree);

            assertThat(cards.card(CardsFixture.GP)).hasValueSatisfying(card -> {
                assertThat(card.active()).isFalse();
                assertThat(card.groups()).containsExactly("E_FAECALIS_FAECIUM", "S_AUREUS");
            });
            assertThat(cards.cardsFor("STAPHYLOCOCCUS_AUREUS"))
                    .extracting(AstCards.Card::code, AstCards.Card::active)
                    .containsExactly(tuple(CardsFixture.GP, false));
            assertThat(cards.card(CardsFixture.GN).orElseThrow().active()).isTrue();
            assertThat(cardStamps()).containsExactly("r" + (k + 1), "r" + (k + 2));
            assertThat(auditCounts(k + 2)).isEqualTo("0/0/1");
        });
    }

    /**
     * A release that retires one card and swaps two cards' order (unit M6-U2b's review round 1, finding 6): release k+1
     * is the fixture (TEST_GN1 at 0, TEST_GP1 at 1), release k+2 adds TEST_GN2 (at 2), and release k+3 retires TEST_GN2
     * and lists TEST_GP1 before TEST_GN1. All three rows take release k+3's id (two orders moved, one card retired),
     * with the new orders, and the audit row counts 0 added, 2 changed, 1 retired; {@code cardsFor} answers the retired
     * card with {@code active} false. So a content rule that ignored {@code active} or {@code display_order} turns this red. Rolled back.
     */
    @Test
    void aReleaseThatRetiresOneCardAndSwapsTwoStampsThoseRows(@TempDir Path temp) {
        ConfigTree tree = treeWithFixtureCards(temp);
        int k = CardsFixture.currentNumber(tree) - 1;
        tree.addRelease("cards", CardsFixture.addingGn2());

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            assertThat(auditCounts(k + 2)).isEqualTo("1/0/0");
            tree.addRelease(
                    "cards",
                    CardsFixture.card(CardsFixture.GN2, card -> card.put("active", false))
                            .andThen(CardsFixture.swapping(CardsFixture.GN, CardsFixture.GP)));

            transactions.load(tree);

            assertThat(cardsWhole())
                    .containsExactly(
                            "TEST_GN1|Test Gram-negative card 1 (test only)|1|true|r" + (k + 3),
                            "TEST_GN2|Test Gram-negative card 2 (test only)|2|false|r" + (k + 3),
                            "TEST_GP1|Test Gram-positive card 1 (test only)|0|true|r" + (k + 3));
            assertThat(auditCounts(k + 3)).isEqualTo("0/2/1");
            assertThat(cards.cardsFor("ESCHERICHIA_COLI"))
                    .extracting(AstCards.Card::code, AstCards.Card::active)
                    .containsExactly(tuple(CardsFixture.GN, true), tuple(CardsFixture.GN2, false));
        });
    }

    /**
     * A start that skips a release: the first card release, a second that removes one entry and renames TEST_GP1, and a
     * third, note-only, loaded in one go. Each of the three holds its own full membership set under its own id; the
     * current answer is the third's (without the entry); the first's set still holds the entry; each card row's
     * {@code release_id} is the release that last changed it: TEST_GN1 the first (an entry is membership, not content),
     * TEST_GP1 the second (renamed there; review round 1, finding 6). Rolled back.
     */
    @Test
    void aStartThatSkipsAReleaseInsertsEachReleasesWholeSet(@TempDir Path temp) {
        ConfigTree tree = treeWithFixtureCards(temp);
        int k = CardsFixture.currentNumber(tree) - 1;
        tree.addRelease(
                        "cards",
                        CardsFixture.removingEntryAt(CardsFixture.GN, 4)
                                .andThen(CardsFixture.card(
                                        CardsFixture.GP,
                                        card -> card.put("name", "Test Gram-positive card 1, renamed (test only)"))))
                .addRelease("cards", MarkersFixture.noteOnly("Note only."));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);

            assertThat(entriesOf(k + 1)).contains("TEST_GN1|4|GEN").hasSize(10);
            assertThat(entriesOf(k + 2)).doesNotContain("TEST_GN1|4|GEN").hasSize(9);
            assertThat(entriesOf(k + 3)).isEqualTo(entriesOf(k + 2));
            assertThat(groupsOf(k + 3)).isEqualTo(groupsOf(k + 1));
            assertThat(cards.entries(CardsFixture.GN))
                    .extracting(AstCardReleasesIT::code)
                    .doesNotContain("GEN");
            assertThat(cardStamps()).containsExactly("r" + (k + 1), "r" + (k + 2));
            assertThat(auditCounts(k + 2)).isEqualTo("0/1/0");
            assertThat(auditCounts(k + 3)).isEqualTo("0/0/0");
        });
    }

    /**
     * Added (the main session's decision 4 for unit M6-U2b; the plan names this case for markers only): a hand-edited
     * card membership row. With the fixture release k+1 stored, one entry row of it is deleted by SQL; the next load of
     * the same tree is refused with the membership message, the set not repaired, and no release or audit row written.
     * Rolled back.
     */
    @Test
    void aHandEditedCardMembershipRowIsRefused(@TempDir Path temp) {
        ConfigTree tree = treeWithFixtureCards(temp);
        int k = CardsFixture.currentNumber(tree) - 1;

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            jdbc.sql("""
                            DELETE FROM ast_card_entry
                             WHERE card_code = 'TEST_GN1' AND position = 4 AND release_id =
                                   (SELECT id FROM reference_release WHERE kind = 'CARDS' AND release = :release)
                            """).param("release", k + 1).update();
            transactions.afterSqlEdit();
            String releasesBefore = releasesAndAudit();

            assertThatThrownBy(() -> transactions.load(tree))
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage(ReferenceReleaseLoader.membershipDiffers(ReferenceKind.CARDS, k + 1));
            assertThat(entriesOf(k + 1)).doesNotContain("TEST_GN1|4|GEN").hasSize(9);
            assertThat(releasesAndAudit()).isEqualTo(releasesBefore);
        });
    }

    /**
     * Added: step 3 for the cards' stable rows (5e (a); Erratum 2 to 5e, E38). With the fixture release k+1 stored, card
     * TEST_GP1 deleted by SQL and TEST_GN1 renamed by SQL are put back by the next load of the same tree (S = N), each
     * with release k+1's content and id; no release row and no audit row is written. Rolled back.
     */
    @Test
    void aCardDeletedOrEditedByHandIsRestoredWithItsId(@TempDir Path temp) {
        ConfigTree tree = treeWithFixtureCards(temp);
        int k = CardsFixture.currentNumber(tree) - 1;

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            List<String> stored = cardsWhole();
            jdbc.sql("DELETE FROM ast_card WHERE code = :code")
                    .param("code", CardsFixture.GP)
                    .update();
            jdbc.sql("UPDATE ast_card SET name = 'Hand edit (test only)' WHERE code = :code")
                    .param("code", CardsFixture.GN)
                    .update();
            transactions.afterSqlEdit();
            String releasesBefore = releasesAndAudit();

            transactions.load(tree);

            assertThat(stored).hasSize(2).allSatisfy(row -> assertThat(row).endsWith("|r" + (k + 1)));
            assertThat(cardsWhole()).isEqualTo(stored);
            assertThat(releasesAndAudit()).isEqualTo(releasesBefore);
        });
    }

    // ---- helpers ----

    /** A copy of the shipped tree with the test-only screening tests and the fixture cards as the first card release. */
    private static ConfigTree treeWithFixtureCards(Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        tree.addRelease("screening-tests", ScreeningTestsFixture.release(tree));
        tree.addRelease("cards", CardsFixture.release(tree));
        return tree;
    }

    private static Consumer<ObjectNode> removingThree() {
        return CardsFixture.removingEntryAt(CardsFixture.GN, 4)
                .andThen(CardsFixture.removingGroup(CardsFixture.GP, "E_FAECALIS_FAECIUM"))
                .andThen(CardsFixture.removingExclusions(CardsFixture.GN));
    }

    private static String code(AstCards.Entry entry) {
        return entry.antibioticCode() != null ? entry.antibioticCode() : entry.screenTestCode();
    }

    /** Card|position|code of every fixture entry of cards release {@code release}, ordered. */
    private List<String> entriesOf(int release) {
        return jdbc.sql("""
                        SELECT e.card_code || '|' || e.position || '|' || coalesce(e.antibiotic_code, e.screen_test_code)
                          FROM ast_card_entry e JOIN reference_release r ON r.id = e.release_id
                         WHERE r.kind = 'CARDS' AND r.release = :release AND e.card_code LIKE 'TEST_G%' ORDER BY 1
                        """).param("release", release).query(String.class).list();
    }

    private List<String> groupsOf(int release) {
        return jdbc.sql("""
                        SELECT g.card_code || '|' || g.group_code
                          FROM ast_card_group g JOIN reference_release r ON r.id = g.release_id
                         WHERE r.kind = 'CARDS' AND r.release = :release AND g.card_code LIKE 'TEST_G%' ORDER BY 1
                        """).param("release", release).query(String.class).list();
    }

    private List<String> exclusionsOf(int release) {
        return jdbc.sql("""
                        SELECT x.card_code || '|' || x.antibiotic_code || '|' || x.organism_code
                          FROM ast_card_exclusion x JOIN reference_release r ON r.id = x.release_id
                         WHERE r.kind = 'CARDS' AND r.release = :release AND x.card_code LIKE 'TEST_G%' ORDER BY 1
                        """).param("release", release).query(String.class).list();
    }

    /** The release that last changed each fixture card, as {@code r<number>}. */
    private List<String> cardStamps() {
        return jdbc.sql("""
                        SELECT 'r' || coalesce(r.release::text, '-') FROM ast_card c
                          LEFT JOIN reference_release r ON r.id = c.release_id
                         WHERE c.code LIKE 'TEST_G%' ORDER BY c.code
                        """).query(String.class).list();
    }

    /** Every fixture card whole, content and stamp, by code. */
    private List<String> cardsWhole() {
        return jdbc.sql("""
                        SELECT c.code || '|' || c.name || '|' || c.display_order || '|' || c.active
                               || '|r' || coalesce(r.release::text, '-')
                          FROM ast_card c LEFT JOIN reference_release r ON r.id = c.release_id
                         WHERE c.code LIKE 'TEST_G%' ORDER BY c.code
                        """).query(String.class).list();
    }

    /** The cards releases stored and their audit rows, counted. */
    private String releasesAndAudit() {
        return jdbc.sql("""
                        SELECT (SELECT count(*) FROM reference_release WHERE kind = 'CARDS') || '/'
                               || (SELECT count(*) FROM audit_event
                                    WHERE action = 'REFERENCE_RELEASE_LOADED' AND diff->>'kind' = 'CARDS')
                        """).query(String.class).single();
    }

    /** added/changed/retired of the audit row of cards release {@code release}. */
    private String auditCounts(int release) {
        return jdbc.sql("""
                        SELECT (diff->>'added') || '/' || (diff->>'changed') || '/' || (diff->>'retired')
                          FROM audit_event
                         WHERE action = 'REFERENCE_RELEASE_LOADED' AND diff->>'kind' = 'CARDS'
                               AND (diff->>'release')::int = :release
                        """).param("release", release).query(String.class).single();
    }
}
