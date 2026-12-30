package gy.gov.moh.nphrl.labplatform.testsupport;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.config.internal.ShippedConfiguration;
import org.junit.jupiter.api.Test;

/**
 * {@link MigrationStateFixture} is version-aware (main-application plan, stage 6, step M6.5). Each case starts a
 * container of its own (as {@code TwoAccountDatabaseTest} does in the unit phase).
 */
class MigrationStateFixtureTest {

    /**
     * At the latest migration (after R4, with R5's key): the fixture writes the organism groups and organisms of the
     * shipped release before the isolate, and an isolate it writes passes R5's key.
     */
    @Test
    void afterTheOrganismTablesTheFixtureWritesTheOrganismListBeforeAnIsolate() {
        try (MigrationStateFixture database = MigrationStateFixture.migratedToLatest()) {
            assertThat(database.hasTable("organism")).isTrue();
            assertThat(count(database, "organism")).isZero();

            database.isolate(3, "KLEBSIELLA_PNEUMONIAE");

            assertThat(count(database, "organism_group"))
                    .isEqualTo(ShippedConfiguration.organismGroups().size());
            assertThat(count(database, "organism"))
                    .isEqualTo(ShippedConfiguration.organisms().size());
            assertThat(database.jdbc()
                            .sql("SELECT organism_code FROM result_isolate")
                            .query(String.class)
                            .list())
                    .containsExactly("KLEBSIELLA_PNEUMONIAE");
        }
    }

    /** Before R4 there is no organism table, and the fixture writes an isolate without one. */
    @Test
    void beforeTheOrganismTablesTheFixtureWritesNoOrganismRow() {
        try (MigrationStateFixture database =
                MigrationStateFixture.migratedTo("amr_r3_add_facility_kind_and_release")) {
            assertThat(database.hasTable("organism")).isFalse();

            database.isolate(1, "ESCHERICHIA_COLI");

            assertThat(count(database, "result_isolate")).isEqualTo(1);
            assertThat(database.hasTable("organism")).isFalse();
        }
    }

    /** The tables {@link #count} reads (the only names put into its statement). */
    private static final java.util.Set<String> COUNTED =
            java.util.Set.of("organism", "organism_group", "result_isolate");

    private static long count(MigrationStateFixture database, String table) {
        if (!COUNTED.contains(table)) {
            throw new IllegalArgumentException("Not a table this test counts: " + table);
        }
        return database.jdbc()
                .sql("SELECT count(*) FROM " + table)
                .query(Long.class)
                .single();
    }
}
