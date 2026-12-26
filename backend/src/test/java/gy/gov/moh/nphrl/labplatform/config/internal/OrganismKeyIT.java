package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The organism key on isolates and the start-up form check (main-application plan, stage 6, step M6.5; migration R5,
 * "the organism key on isolates"). Shares the isolation tests' database, whose organism list was loaded at the start.
 *
 * <ul>
 *   <li>A new isolate whose organism code no organism row holds is refused by the database (R5's key), inside a
 *       transaction rolled back, so the shared database keeps nothing; the same isolate with a listed code is accepted,
 *       so the refusal is the key's and not the set-up's.
 *   <li>The key is a foreign key on {@code organism (code)} and is not validated after every migration (the catalogue
 *       reading pins "never validated by a migration").
 *   <li>The tests' count of isolates with no organism row (the key is {@code NOT VALID}, so rows written before R5 are
 *       covered by this count in the tests and by the form check, not by PostgreSQL) sees an isolate written past the
 *       key, and finds none among isolates written through it.
 *   <li>A published culture form version that lists an organism the current organism release does not hold stops the
 *       load with the fixed message naming the form, the version and the code; nothing is written.
 * </ul>
 *
 * Synthetic values only: role logins, patient codes {@code P-} with six characters of the synthetic alphabet, accession
 * numbers of the synthetic form.
 */
class OrganismKeyIT extends DepartmentIsolationIT {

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

    /** R5's key: an unknown organism code is refused; a listed one is accepted. Rolled back. */
    @Test
    void aNewIsolateWithAnUnknownOrganismCodeIsRefusedByTheDatabase() {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            status.setRollbackOnly();
            UUID result = cultureResult();

            insertIsolate(result, 1, "KLEBSIELLA_PNEUMONIAE");
            assertThatThrownBy(() -> insertIsolate(result, 2, "NOT_AN_ORGANISM"))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("result_isolate_organism_fk");
        });

        assertThat(jdbc.sql("SELECT count(*) FROM result_isolate WHERE organism_code = 'NOT_AN_ORGANISM'")
                        .query(Long.class)
                        .single())
                .isZero();
    }

    /**
     * "Never validated by a migration" pinned (unit M6-U2a's code review, round 1, suggestion 2): R5's key is a foreign
     * key from {@code result_isolate (organism_code)} to {@code organism (code)} and is still not validated after every
     * migration has run. This shared database was migrated before any isolate existed, so a validated key (R5 without
     * {@code NOT VALID}, planted fault G1, or a later {@code VALIDATE CONSTRAINT}) would pass every migration here; only
     * this catalogue reading turns red for it ({@code OrganismKeyMigrationIT} catches G1 on a database with isolates).
     */
    @Test
    void theOrganismKeyIsAForeignKeyOnTheOrganismCodeThatIsNeverValidated() {
        assertThat(jdbc.sql("""
                                SELECT c.contype::text || '|' || c.conrelid::regclass::text || '|'
                                       || c.confrelid::regclass::text || '|' || c.convalidated || '|'
                                       || pg_get_constraintdef(c.oid)
                                  FROM pg_constraint c WHERE c.conname = 'result_isolate_organism_fk'
                                """).query(String.class).list())
                .containsExactly("f|result_isolate|organism|false|FOREIGN KEY (organism_code) REFERENCES"
                        + " organism(code) ON DELETE RESTRICT NOT VALID");
    }

    /**
     * The count of isolates whose code no organism row holds, the cover the tests give the rows written before R5
     * (besides the form check). On this shared database every isolate was written after R5, so the key alone keeps the
     * count at zero and a bare count could not fail here; so the case, inside one rolled-back transaction, first writes
     * an isolate of a listed organism (the database then holds at least one, whatever ran before) and finds the count
     * zero, then writes an isolate past the key ({@code session_replication_role = replica}, as an isolate written
     * before R5 was) and finds exactly that one: the count is shown able to see what it is there to see.
     */
    @Test
    void theCountOfIsolatesWithoutAnOrganismRowSeesOneWrittenPastTheKey() {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            status.setRollbackOnly();
            UUID result = cultureResult();
            insertIsolate(result, 1, "KLEBSIELLA_PNEUMONIAE");
            assertThat(jdbc.sql("SELECT count(*) FROM result_isolate")
                            .query(Long.class)
                            .single())
                    .isPositive();
            assertThat(isolatesWithoutAnOrganismRow()).isEmpty();

            jdbc.sql("SET LOCAL session_replication_role = replica").update();
            insertIsolate(result, 2, "NOT_AN_ORGANISM");

            assertThat(isolatesWithoutAnOrganismRow()).containsExactly("NOT_AN_ORGANISM");
        });

        assertThat(isolatesWithoutAnOrganismRow()).as("rolled back").isEmpty();
    }

    /**
     * The start-up form check: a culture version 4 (a copy of version 1, referenced as the current one) that lists
     * {@code NOT_AN_ORGANISM} in place of the catch-all {@code OTHER_ORGANISM} (renamed everywhere, so the form's own
     * rules stay consistent and the reader accepts it) stops the load with the fixed message; nothing is written.
     */
    @Test
    void aFormVersionListingAnOrganismOutsideTheReleaseStopsTheLoad(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addVersion("micro", "culture", 4, schema -> {})
                .reference("micro", "culture", 4);
        renameEverywhere(tree, "forms/micro/culture.v4.schema.json", "OTHER_ORGANISM", "NOT_AN_ORGANISM");
        long versionsBefore = cultureVersionCount();
        int organismRelease = tree.read(
                        ReferenceReleaseReader.currentFile(gy.gov.moh.nphrl.labplatform.config.ReferenceKind.ORGANISMS))
                .at("/x-release/number")
                .intValue();

        transactions.rollbackAfter(() -> assertThatThrownBy(() -> transactions.load(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(
                        ConfigLoader.formOrganismMissing("micro", "culture", 4, "NOT_AN_ORGANISM", organismRelease)));

        assertThat(cultureVersionCount()).isEqualTo(versionsBefore);
    }

    // ---- helpers ----

    /** A culture result of its own (user, patient, sample, result on the current culture version). */
    private UUID cultureResult() {
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        UUID test = jdbc.sql("SELECT id FROM test_definition WHERE department_id = :d AND code = 'culture'")
                .param("d", SeededDepartments.MICRO_ID)
                .query(UUID.class)
                .single();
        UUID schema = jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                .param("id", test)
                .query(UUID.class)
                .single();
        Instant receivedAt = Instant.parse("2004-06-01T13:00:00Z");
        UUID user = fixtures.user("micro.organismkey");
        UUID patient = fixtures.patient("P-ZZ7K3Q");
        UUID sample = fixtures.sample(SeededDepartments.MICRO_ID, patient, "NPHRL-040601-0901", receivedAt);
        return fixtures.qualitativeResult(SeededDepartments.MICRO_ID, sample, test, schema, receivedAt, user);
    }

    private void insertIsolate(UUID result, int position, String organism) {
        jdbc.sql("""
                        INSERT INTO result_isolate (id, result_id, department_id, position, organism_code,
                                                    screen_complete, phenotypes)
                        VALUES (:id, :result, :department, :position, :organism, false, '{}')
                        """)
                .param("id", UUID.randomUUID())
                .param("result", result)
                .param("department", SeededDepartments.MICRO_ID)
                .param("position", position)
                .param("organism", organism)
                .update();
    }

    /** The organism codes of the isolates whose code no organism row holds (the tests' count, as codes). */
    private java.util.List<String> isolatesWithoutAnOrganismRow() {
        return jdbc.sql("""
                        SELECT i.organism_code FROM result_isolate i
                         WHERE NOT EXISTS (SELECT 1 FROM organism o WHERE o.code = i.organism_code)
                         ORDER BY i.organism_code
                        """).query(String.class).list();
    }

    private long cultureVersionCount() {
        return jdbc.sql("""
                        SELECT count(*) FROM form_schema f JOIN test_definition t ON t.id = f.test_definition_id
                         WHERE t.department_id = :d AND t.code = 'culture'
                        """)
                .param("d", SeededDepartments.MICRO_ID)
                .query(Long.class)
                .single();
    }

    private static void renameEverywhere(ConfigTree tree, String file, String from, String to) {
        try {
            Path path = tree.path(file);
            String text = Files.readString(path);
            if (!text.contains(from)) {
                throw new IllegalStateException(from + " is not in " + file);
            }
            Files.writeString(path, text.replace(from, to));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
