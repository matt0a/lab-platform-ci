package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The release-id check reaches every stable table (main-application plan, stage 6, step M6.9b; Erratum 3 to 5e, E49;
 * unit M6-U4's code review, round 1, suggestion 1). The interface makes every kind's projection implement
 * {@code refuseForeignReleaseIds}, not call it for each of its tables, so each table has its own case: here the six
 * that {@code OrganismReleasesIT} (the organisms), {@code AntibioticSkippedReleasesIT} and {@code FacilityReleasesIT}
 * do not reach. A later stable table gets a line here.
 *
 * <p>The three kinds that ship no row of their own (screening tests, expert vocabulary, cards) take the test-only rows
 * of their fixtures. Shares the isolation tests' database: every change is made inside one rolled-back transaction
 * ({@link ReferenceReleaseTx}).
 */
class ForeignReleaseIdIT extends DepartmentIsolationIT {

    @Autowired
    private ConfigLoader loader;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private jakarta.persistence.EntityManager entityManager;

    private ReferenceReleaseTx transactions;

    @BeforeEach
    void createTheSupport() {
        transactions = new ReferenceReleaseTx(loader, transactionManager, entityManager);
    }

    /**
     * After a load of a tree that holds a row in every table, one row's {@code release_id} is set by SQL to the id of
     * the stored facilities release 1, which the key to {@code reference_release} accepts. The next load of the same tree is
     * refused with the release-id message, asserted whole, with the table's own label and its kind's file name; no
     * release and no audit row is written, and the row keeps the id the set-up gave it. Rolled back.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "organism_group, ENTEROBACTERALES, Organism group, organisms",
        "resistance_marker, ESBL, Resistance marker, markers",
        "screen_test, TEST_SCREEN_A, Screening test, screening-tests",
        "expert_phenotype, TEST_PHENOTYPE_A, Expert phenotype, expert-vocabulary",
        "expert_confidence, TEST_CONFIDENCE_HIGH, Expert confidence, expert-vocabulary",
        "ast_card, TEST_GN1, Card, cards"
    })
    void aReleaseIdOfAnotherKindsReleaseIsRefusedInEveryStableTable(
            String table, String code, String label, String list, @TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        tree.addRelease("screening-tests", ScreeningTestsFixture.release(tree))
                .addRelease("expert-vocabulary", ExpertVocabularyFixture.release(tree))
                .addRelease("cards", CardsFixture.release(tree));

        transactions.rollbackAfter(() -> {
            transactions.load(tree);
            long releases = count("SELECT count(*) FROM reference_release");
            long audit = count("SELECT count(*) FROM audit_event WHERE action = 'REFERENCE_RELEASE_LOADED'");
            // The table's name is one of the six constants above.
            assertThat(jdbc.sql("UPDATE " + table + " SET release_id = (SELECT id FROM reference_release"
                                    + " WHERE kind = 'FACILITIES' AND release = 1) WHERE code = :code")
                            .param("code", code)
                            .update())
                    .as("the row of %s", table)
                    .isOne();
            transactions.afterSqlEdit();

            assertThatThrownBy(() -> transactions.load(tree))
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage(label + " code " + code + " carries a release id that names no stored release of "
                            + list + ". A row's release id is written only by the loader.");

            assertThat(count("SELECT count(*) FROM reference_release")).isEqualTo(releases);
            assertThat(count("SELECT count(*) FROM audit_event WHERE action = 'REFERENCE_RELEASE_LOADED'"))
                    .isEqualTo(audit);
            assertThat(jdbc.sql("SELECT r.kind || ' ' || r.release FROM " + table + " t"
                                    + " JOIN reference_release r ON r.id = t.release_id WHERE t.code = :code")
                            .param("code", code)
                            .query(String.class)
                            .single())
                    .as("the row keeps the id the set-up gave it")
                    .isEqualTo("FACILITIES 1");
        });
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }
}
