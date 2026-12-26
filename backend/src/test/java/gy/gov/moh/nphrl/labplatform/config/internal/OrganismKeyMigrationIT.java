package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.MigrationVersions;
import gy.gov.moh.nphrl.labplatform.testsupport.MigrationStateFixture;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Migration R5 ("the organism key on isolates") on a database that already holds isolates (main-application plan,
 * stage 6, step M6.5; 5e "Why R5 is NOT VALID"). A container of its own is migrated to R3 (the facility release
 * columns), a migration numbered before R4 whatever numbers the merges give them (the case checks the order by the
 * versions found from both descriptions, and that the database has no organism table), so it holds
 * {@code result_isolate} and no organism table; {@link MigrationStateFixture} writes isolates of every
 * organism group, entered under culture versions 1 and 3. Then the application is started on it by hand: its Flyway
 * runs R4 and R5 while {@code organism} is still empty (the loader fills it later on the same start), which a validated
 * key would refuse.
 *
 * <ul>
 *   <li>the migrations pass and the start succeeds;
 *   <li>the loader fills {@code organism} with the shipped organism release;
 *   <li>the existing isolates are untouched, and none names a code with no organism row;
 *   <li>a new isolate with an unknown code is refused by the key.
 * </ul>
 *
 * Its own container and a by-hand start, as {@code ConfigLoaderStartupIT}; the profile is {@code test}.
 */
class OrganismKeyMigrationIT {

    /**
     * R3, a migration numbered before R4, by description (Amendment 27 (b): no migration is named by its number). Named
     * rather than derived as "the version just before R4": what the case needs is a schema with {@code result_isolate}
     * and without {@code organism}, which any migration before R4 gives; the case checks both that R3's version is below
     * R4's and that the table is absent, so a renumbering that broke either turns it red. A derived target would need a
     * version-based entry into {@link MigrationStateFixture}, whose factories take descriptions only.
     */
    private static final String BEFORE_ORGANISM_TABLES = "amr_r3_add_facility_kind_and_release";

    private static final String JWT_SECRET = "fake-test-only-organism-key-jwt-secret-000000000000";

    @Test
    void isolatesWrittenBeforeTheOrganismListSurviveTheKeyAndNewOnesAreChecked() {
        assertThat(Long.parseLong(MigrationVersions.of(BEFORE_ORGANISM_TABLES)))
                .as("R3 is numbered before R4")
                .isLessThan(Long.parseLong(MigrationVersions.of(MigrationStateFixture.ORGANISM_TABLES)));
        try (MigrationStateFixture database = MigrationStateFixture.migratedTo(BEFORE_ORGANISM_TABLES)) {
            assertThat(database.hasTable("organism"))
                    .as("no organism table before R4")
                    .isFalse();
            Map<String, String> oneOrganismPerGroup = new LinkedHashMap<>();
            ShippedConfiguration.organisms()
                    .forEach(organism -> oneOrganismPerGroup.putIfAbsent(organism.groupCode(), organism.code()));
            assertThat(oneOrganismPerGroup.keySet())
                    .as("every organism group of the shipped release")
                    .containsExactlyInAnyOrderElementsOf(ShippedConfiguration.organismGroups().stream()
                            .map(ShippedConfiguration.OrganismGroupRow::code)
                            .toList());
            List<UUID> written = new ArrayList<>();
            for (int version : List.of(1, 3)) {
                for (String organism : oneOrganismPerGroup.values()) {
                    written.add(database.isolate(version, organism));
                }
            }
            List<String> before = isolates(database);
            assertThat(before).hasSize(written.size());

            try (ConfigurableApplicationContext context = start(database)) {
                assertThat(context.isRunning()).isTrue();
            }

            assertThat(database.hasTable("organism")).isTrue();
            assertThat(database.jdbc()
                            .sql("SELECT code FROM organism ORDER BY display_order")
                            .query(String.class)
                            .list())
                    .as("the loader filled the organism list")
                    .containsExactlyElementsOf(ShippedConfiguration.organisms().stream()
                            .map(ShippedConfiguration.OrganismRow::code)
                            .toList());
            assertThat(isolates(database))
                    .as("the existing isolates are untouched")
                    .isEqualTo(before);
            assertThat(database.jdbc().sql("""
                                    SELECT count(*) FROM result_isolate i
                                     WHERE NOT EXISTS (SELECT 1 FROM organism o WHERE o.code = i.organism_code)
                                    """).query(Long.class).single()).isZero();
            assertThatThrownBy(() -> database.isolate(3, "NOT_AN_ORGANISM"))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("result_isolate_organism_fk");
        }
    }

    /** Every isolate whole, in id order. */
    private static List<String> isolates(MigrationStateFixture database) {
        return database.jdbc().sql("""
                        SELECT id || '|' || result_id || '|' || position || '|' || organism_code || '|'
                               || screen_complete || '|' || phenotypes::text FROM result_isolate ORDER BY id
                        """).query(String.class).list();
    }

    /** Starts the application on the fixture's container in the test profile, with the packaged configuration. */
    private static ConfigurableApplicationContext start(MigrationStateFixture database) {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        return application.run(
                "--spring.profiles.active=test",
                "--spring.datasource.url=" + database.jdbcUrl(),
                "--spring.datasource.username=" + database.username(),
                "--spring.datasource.password=" + database.password(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.security.jwt-secret=" + JWT_SECRET);
    }
}
