package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.node.ArrayNode;

/**
 * The test support {@link ReferenceReleaseTx} (main-application plan, stage 6, step M6.0), on the shared database of
 * the isolation tests, where the loader ran at startup, with a real loader projection:
 *
 * <ul>
 *   <li>an antibiotic {@value #ADDED} added to a tree's {@code antibiotics.json} is found by the same transaction's SQL
 *       after {@link ReferenceReleaseTx#load} (which flushes), and is gone after {@link ReferenceReleaseTx#rollbackAfter}
 *       returns;
 *   <li>after a direct SQL edit and {@link ReferenceReleaseTx#afterSqlEdit}, the next load of the same tree sees the
 *       edit and sets the row back to the file;
 *   <li>a scope is not opened inside the scope or inside a transaction: refused as {@code AccessContextHolder} refuses it
 *       today; and the load and the edit hook refuse to run outside {@code rollbackAfter}.
 * </ul>
 *
 * Every case leaves the antibiotic rows exactly as it found them. Since M6.2 the projection case adds its antibiotic by
 * {@code ConfigTree.addRelease("antibiotics", …)} instead of an in-place edit (plan 5e, "Existing tests and fixtures
 * that change"); its assertions stay. The last case never loads its tree, so its in-place edit stays.
 */
class ReferenceReleaseTxTest extends DepartmentIsolationIT {

    /** The antibiotic the projection case adds: a test-only code with a neutral, plainly invented name. */
    static final String ADDED = "TSX";

    private static final String ADDED_NAME = "Test antibiotic TSX (illustrative, test only)";

    /** The name a direct SQL edit gives AMP in the second case (the file's name is "Ampicillin"). */
    private static final String EDITED_NAME = "Ampicillin (edited by SQL, test only)";

    @Autowired
    private ConfigLoader loader;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private jakarta.persistence.EntityManager entityManager;

    private ReferenceReleaseTx releases;

    @BeforeEach
    void createTheSupport() {
        releases = new ReferenceReleaseTx(loader, transactionManager, entityManager);
    }

    @Test
    void aLoadIsSeenBySqlAfterItsFlushAndIsGoneAfterRollbackAfter(@TempDir Path temp) {
        List<String> before = antibioticRows();
        assertThat(before)
                .as("the shared database holds the real list, without the test code")
                .isNotEmpty();
        assertThat(count(ADDED)).isZero();
        // Since M6.2 the shipped antibiotic file is release 1, stored on the shared database: the added antibiotic
        // comes as release 2 (an in-place edit would be refused as a stored release whose file now differs).
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease(
                        "antibiotics",
                        file -> ((ArrayNode) file.get("antibiotics"))
                                .addObject()
                                .put("code", ADDED)
                                .put("name", ADDED_NAME)
                                .put("aware", "ACCESS")
                                .put("active", true));
        AtomicBoolean ran = new AtomicBoolean();

        releases.rollbackAfter(() -> {
            ConfigLoader.LoadSummary summary = releases.load(tree);

            assertThat(summary.antibiotics()).isEqualTo(before.size() + 1);
            assertThat(summary.antibioticsWritten())
                    .as("only the added antibiotic is new")
                    .isEqualTo(1);
            assertThat(count(ADDED))
                    .as("found by the transaction's SQL after the flush")
                    .isEqualTo(1);
            assertThat(antibioticRows()).contains(ADDED + "|" + ADDED_NAME + "|ACCESS|true");
            ran.set(true);
        });

        assertThat(ran).as("the work ran").isTrue();
        assertThat(count(ADDED)).as("gone after rollbackAfter returned").isZero();
        assertThat(antibioticRows()).isEqualTo(before);
    }

    @Test
    void afterAnSqlEditTheNextLoadSeesTheEditAndSetsTheRowBackToTheFile(@TempDir Path temp) {
        List<String> before = antibioticRows();
        assertThat(name("AMP")).isEqualTo("Ampicillin");
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        AtomicBoolean ran = new AtomicBoolean();

        releases.rollbackAfter(() -> {
            assertThat(releases.load(tree).antibioticsWritten())
                    .as("the real files on a database that holds them")
                    .isZero();
            jdbc.sql("UPDATE antibiotic SET name = :name WHERE code = 'AMP'")
                    .param("name", EDITED_NAME)
                    .update();
            releases.afterSqlEdit();
            assertThat(name("AMP")).isEqualTo(EDITED_NAME);

            ConfigLoader.LoadSummary second = releases.load(tree);

            assertThat(second.antibioticsWritten())
                    .as("the second load read the edited row, not the entity the first load left managed")
                    .isEqualTo(1);
            assertThat(name("AMP")).as("set back to the file's name").isEqualTo("Ampicillin");
            ran.set(true);
        });

        assertThat(ran).as("the work ran").isTrue();
        assertThat(antibioticRows()).isEqualTo(before);
    }

    @Test
    void aScopeIsNeverOpenedInsideTheScopeOrInsideATransaction() {
        AtomicBoolean ran = new AtomicBoolean();

        releases.rollbackAfter(() -> {
            assertThatThrownBy(() -> releases.rollbackAfter(() -> {}))
                    .as("nested inside rollbackAfter")
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("An access scope is already active on this thread; scopes do not nest.");
            ran.set(true);
        });
        assertThat(ran).as("the outer work ran").isTrue();

        assertThatThrownBy(() -> new TransactionTemplate(transactionManager)
                        .executeWithoutResult(status -> releases.rollbackAfter(() -> {})))
                .as("inside a transaction opened before the scope")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("Open the access scope before the transaction starts");
    }

    @Test
    void theLoadAndTheEditHookRunOnlyInsideRollbackAfter(@TempDir Path temp) {
        List<String> before = antibioticRows();
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        ConfigFileReader.ANTIBIOTICS_FILE,
                        file -> ((ArrayNode) file.get("antibiotics"))
                                .addObject()
                                .put("code", ADDED)
                                .put("name", ADDED_NAME)
                                .put("aware", "ACCESS")
                                .put("active", true));

        assertThatThrownBy(() -> releases.load(tree))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("load runs only inside rollbackAfter, so that what it writes is rolled back.");
        assertThatThrownBy(() -> releases.afterSqlEdit())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("afterSqlEdit runs only inside rollbackAfter, so that what it writes is rolled back.");
        assertThat(antibioticRows()).isEqualTo(before);
    }

    private int count(String code) {
        return jdbc.sql("SELECT count(*) FROM antibiotic WHERE code = :code")
                .param("code", code)
                .query(Integer.class)
                .single();
    }

    private String name(String code) {
        return jdbc.sql("SELECT name FROM antibiotic WHERE code = :code")
                .param("code", code)
                .query(String.class)
                .single();
    }

    /** code|name|aware_group|active of every antibiotic, by code. */
    private List<String> antibioticRows() {
        return jdbc.sql("SELECT code || '|' || name || '|' || aware_group || '|' || active FROM antibiotic"
                        + " ORDER BY code")
                .query(String.class)
                .list();
    }
}
