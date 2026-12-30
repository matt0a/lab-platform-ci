package gy.gov.moh.nphrl.labplatform.results.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.results.ImportBatchContext;
import gy.gov.moh.nphrl.labplatform.results.ImportedResults;
import gy.gov.moh.nphrl.labplatform.results.ImportedResults.Reversal;
import gy.gov.moh.nphrl.labplatform.results.ImportedResults.Row;
import gy.gov.moh.nphrl.labplatform.shared.Provenances;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

/**
 * The results side of an accept and a reverse (main-application plan S5.9b; plan 5c (f) and (g); Errata 2 E43, E47,
 * E63 and E73): {@link ImportedResults#insertNew} and {@link ImportedResults#deleteInserted} against PostgreSQL 17.
 *
 * <ul>
 *   <li>a loaded row equals a typed row column by column (the same values typed through {@code POST /api/v1/results}
 *       for a twin sample);
 *   <li>insert writes exactly the manifest, with the accepter as {@code entered_by} and the person who loaded the file
 *       as every manifest row's {@code loaded_by}; delete writes {@code DELETED} rows with the same {@code loaded_by}
 *       and keeps the {@code INSERTED} ones (class B: history is only added to);
 *   <li>the load's flag reaches the result and the manifest rows (here a synthetic load's, in the tests' synthetic
 *       installation; a non-synthetic load's in {@code InstallationProvenanceIT}'s real one, M4.33), and a load whose flag
 *       is not the installation's is refused;
 *   <li>delete is all or nothing: refused, writing nothing, when one result's version moved, one is missing, or an
 *       {@code alert_event} or a {@code result_isolate} row refers to one; delete removes the components;
 *   <li>delete does not trust the manifest alone: a forged {@code INSERTED} row naming a typed result that differs from
 *       a loaded one in one way (test, event, flag, an entry time other than the row's time) refuses the reverse, and
 *       the control shows what still passes (a row whose time copies the result's exactly); the load's own results
 *       pass the time condition in every successful reverse here, so the two columns are written equal to the
 *       microsecond; the manifest holds one row per load, result and action (the unique constraint);
 *   <li>insert's own refusals, each with its fixed text and nothing written;
 *   <li>the door (E73): each method runs in a department task scope of exactly the context's department holding
 *       {@code RESULT_ENTER} and is refused before any statement in a lab head's user scope of that department, in
 *       another department's task scope, in a task scope of the department with {@code RESULT_READ} only, in a system
 *       scope and without a transaction.
 * </ul>
 *
 * Every case but the typed twin's entry runs in a transaction that is rolled back, so no non-synthetic row and no
 * manifest row is left on the shared database. Rows are numbered as a spreadsheet shows them (D292, E74), though
 * neither method stores, returns or prints a row number.
 */
class ImportedResultsWriteIT extends SamplesAndResultsApiSupport {

    private static final String SHA = "cd".repeat(32);

    private static final String REASON = "s5-9b-test";

    @Autowired
    private ImportedResults imported;

    @Autowired
    private ResultForms forms;

    @Autowired
    private PlatformTransactionManager transactions;

    private ResultForm glucose;

    private ResultForm dengueIgm;

    private ResultForm creatinine;

    private ResultForm culture;

    // ==== a loaded row equals a typed one ====

    /** A numeric test with a value field only; a high glucose, so the flag column is compared with a value in it. */
    @Test
    void aLoadedGlucoseRowEqualsATypedOneColumnByColumn() throws Exception {
        aLoadedRowEqualsATypedRowColumnByColumn(
                "haem-chem", HAEM_CHEM, HAEM_CHEM_ENTRY, HAEM_CHEM_HEAD, glucose, "{\"value\": 9.8}");
    }

    /**
     * A test with both a value field and an interpretation field ({@code od_value}, {@code result}): here a missing
     * {@code value_numeric} still satisfies {@code result_has_value_check}, so only the comparison can see it.
     */
    @Test
    void aLoadedDengueIgmRowEqualsATypedOneColumnByColumn() throws Exception {
        aLoadedRowEqualsATypedRowColumnByColumn(
                "serology",
                SEROLOGY,
                SEROLOGY_ENTRY,
                SEROLOGY_HEAD,
                dengueIgm,
                "{\"result\": \"POSITIVE\", \"od_value\": 1.245, \"kit_lot\": \"DIGM-2611\"}");
    }

    /**
     * Every column of {@code result} compared, read from the catalogue, except the ones the plan names: ids,
     * {@code sample_id}, {@code entered_by}, {@code released_at}, {@code recorded_event_id} and the creation time
     * ({@code entered_at}). Neither path writes a {@code result_component} row (typed entry builds none), so both
     * results have the same, empty, set of components.
     */
    private void aLoadedRowEqualsATypedRowColumnByColumn(
            String code, UUID department, String entry, String head, ResultForm form, String attributes)
            throws Exception {
        Map<String, Object> body = sampleBody(code);
        Map<String, Object> twinBody = new LinkedHashMap<>(sampleBody(code));
        twinBody.put("collectedAt", body.get("collectedAt"));
        twinBody.put("receivedAt", body.get("receivedAt"));
        String typedAccession = registerSample(entry, body).get("accessionNo").asString();
        String twinAccession =
                registerSample(entry, twinBody).get("accessionNo").asString();
        Map<String, Object> typedAttributes = jsonMapper.readValue(attributes, new TypeReference<>() {});
        JsonNode typed =
                enterResult(entry, resultBody(code, typedAccession, form.testCode(), form.version(), typedAttributes));
        UUID typedId = UUID.fromString(typed.get("id").asString());
        UUID twin = sampleId(twinAccession);
        Instant received = Instant.parse((String) body.get("receivedAt"));

        inRolledBack(task(department), () -> {
            UUID batch = batch(department, true);
            List<UUID> ids = imported.insertNew(
                    new ImportBatchContext(
                            batch,
                            department,
                            form.testDefinitionId(),
                            1,
                            userId(head),
                            userId(entry),
                            Provenances.SYNTHETIC),
                    List.of(new Row(2, twin, json(attributes), received.plus(1, ChronoUnit.HOURS))));
            UUID loadedId = ids.getFirst();

            List<String> columns = jdbc.sql("""
                            SELECT column_name FROM information_schema.columns
                             WHERE table_schema = 'public' AND table_name = 'result'
                            """).query(String.class).list();
            List<String> excluded =
                    List.of("id", "sample_id", "entered_by", "released_at", "recorded_event_id", "entered_at");
            assertThat(columns).as("the excluded columns exist").containsAll(excluded);
            String compared = """
                    SELECT CAST(to_jsonb(r) - CAST(:excluded AS text[]) AS text) FROM result r WHERE r.id = :id
                    """;
            String typedRow = jdbc.sql(compared)
                    .param("excluded", excluded.toArray(String[]::new))
                    .param("id", typedId)
                    .query(String.class)
                    .single();
            String loadedRow = jdbc.sql(compared)
                    .param("excluded", excluded.toArray(String[]::new))
                    .param("id", loadedId)
                    .query(String.class)
                    .single();
            assertThat(json(loadedRow).propertyNames())
                    .as("every other column is compared")
                    .containsExactlyInAnyOrderElementsOf(columns.stream()
                            .filter(column -> !excluded.contains(column))
                            .toList());
            assertThat(json(typedRow).get("value_numeric").isNull())
                    .as("the typed row has its value column")
                    .isFalse();
            assertThat(json(loadedRow)).isEqualTo(json(typedRow));
            assertThat(components(typedId)).isZero();
            assertThat(components(loadedId)).isZero();
            // What differs, as the plan says: entered_by (the accepter), released_at (the row's), no event.
            Map<String, Object> loaded = jdbc.sql(
                            "SELECT entered_by, released_at, recorded_event_id FROM result WHERE id = :id")
                    .param("id", loadedId)
                    .query()
                    .singleRow();
            assertThat(loaded.get("entered_by")).isEqualTo(userId(head));
            assertThat(loaded.get("recorded_event_id")).isNull();
            return null;
        });
    }

    // ==== the manifest ====

    @Test
    void insertWritesExactlyTheManifestAndDeleteAddsDeletedRowsWithTheSameLoader() {
        inRolledBack(task(HAEM_CHEM), () -> {
            UUID batch = batch(HAEM_CHEM, true);
            UUID accepter = userId(HAEM_CHEM_HEAD);
            UUID loader = userId(HAEM_CHEM_ENTRY);
            ImportBatchContext accept = context(batch, glucose, 3, accepter, loader, true);
            List<UUID> samples = List.of(sample(HAEM_CHEM, 1), sample(HAEM_CHEM, 2));

            List<UUID> ids = imported.insertNew(accept, rows(samples));

            assertThat(ids).hasSize(2).doesNotHaveDuplicates();
            List<Map<String, Object>> inserted = manifest(batch, "INSERTED");
            assertThat(inserted).hasSize(2);
            assertThat(inserted).extracting(row -> row.get("result_id")).containsExactlyInAnyOrderElementsOf(ids);
            assertThat(inserted).allSatisfy(row -> {
                assertThat(row.get("department_id")).isEqualTo(HAEM_CHEM);
                assertThat(row.get("operation_generation")).isEqualTo(3);
                assertThat(row.get("result_version")).isEqualTo(0L);
                assertThat(row.get("loaded_by"))
                        .as("the person who loaded the file")
                        .isEqualTo(loader);
                assertThat(row.get("is_synthetic")).isEqualTo(true);
                assertThat(row.get("written_at")).isNotNull();
            });
            assertThat(enteredBy(ids)).as("the accepting person").containsOnly(accepter);
            assertThat(manifestCount(batch)).isEqualTo(2);

            Reversal reversal = imported.deleteInserted(context(batch, glucose, 4, accepter, loader, true));

            assertThat(reversal).isEqualTo(new Reversal(2, 0, 0, 0));
            assertThat(reversal.refused()).isFalse();
            assertThat(liveResults(ids)).isZero();
            List<Map<String, Object>> deleted = manifest(batch, "DELETED");
            assertThat(deleted).extracting(row -> row.get("result_id")).containsExactlyInAnyOrderElementsOf(ids);
            assertThat(deleted).allSatisfy(row -> {
                assertThat(row.get("loaded_by")).isEqualTo(loader);
                assertThat(row.get("operation_generation")).isEqualTo(4);
                assertThat(row.get("result_version")).isEqualTo(0L);
            });
            assertThat(manifest(batch, "INSERTED"))
                    .as("history is only added to")
                    .hasSize(2);
            return null;
        });
    }

    /** A synthetic load's flag; a non-synthetic load is refused here ({@link #aLoadOfAnotherKindIsRefused}). */
    @Test
    void theLoadsFlagReachesTheResultsAndEveryManifestRow() {
        inRolledBack(task(HAEM_CHEM), () -> {
            UUID batch = batch(HAEM_CHEM, true);
            ImportBatchContext context =
                    context(batch, glucose, 1, userId(HAEM_CHEM_HEAD), userId(HAEM_CHEM_ENTRY), true);

            List<UUID> ids = imported.insertNew(context, rows(List.of(sample(HAEM_CHEM, 1))));

            assertThat(flags("SELECT is_synthetic FROM result WHERE id = ANY(:ids)", ids))
                    .containsOnly(true);
            assertThat(components(ids.getFirst()))
                    .as("no component is built, as typed entry builds none")
                    .isZero();
            imported.deleteInserted(context);
            assertThat(flags("SELECT is_synthetic FROM import_write WHERE result_id = ANY(:ids)", ids))
                    .hasSize(2)
                    .containsOnly(true);
            return null;
        });
    }

    // ==== delete: all or nothing ====

    @Test
    void deleteRefusesWritingNothingWhenAVersionMoved() {
        refusal((ids, department) -> jdbc.sql("UPDATE result SET version = version + 1 WHERE id = :id")
                        .param("id", ids.getFirst())
                        .update())
                .expect(new Reversal(0, 1, 0, 0), 2);
    }

    @Test
    void deleteRefusesWritingNothingWhenAResultIsMissing() {
        refusal((ids, department) -> jdbc.sql("DELETE FROM result WHERE id = :id")
                        .param("id", ids.getFirst())
                        .update())
                .expect(new Reversal(0, 0, 1, 0), 1);
    }

    @Test
    void deleteRefusesWritingNothingWhenAnAlertRefersToAResult() {
        refusal((ids, department) -> jdbc.sql("""
                                INSERT INTO alert_event (id, department_id, subject_type, result_id, rule_code,
                                                         raised_at, is_synthetic)
                                VALUES (:id, :department, 'RESULT', :result, 'CRE', now(), true)
                                """)
                        .param("id", UuidV7.next())
                        .param("department", department)
                        .param("result", ids.getFirst())
                        .update())
                .expect(new Reversal(0, 0, 0, 1), 2);
    }

    @Test
    void deleteRefusesWritingNothingWhenAnIsolateRefersToAResult() {
        refusal((ids, department) -> new SqlFixtures(jdbc).resultIsolate(department, ids.getFirst(), 1))
                .expect(new Reversal(0, 0, 0, 1), 2);
    }

    @Test
    void deleteRemovesTheComponents() {
        inRolledBack(task(HAEM_CHEM), () -> {
            UUID batch = batch(HAEM_CHEM, true);
            ImportBatchContext context =
                    context(batch, glucose, 1, userId(HAEM_CHEM_HEAD), userId(HAEM_CHEM_ENTRY), true);
            List<UUID> ids = imported.insertNew(context, rows(List.of(sample(HAEM_CHEM, 1))));
            SqlFixtures sql = new SqlFixtures(jdbc);
            sql.resultComponent(HAEM_CHEM, ids.getFirst(), "part");
            sql.resultComponent(HAEM_CHEM, ids.getFirst(), "second-part");
            assertThat(components(ids.getFirst())).isEqualTo(2);

            assertThat(imported.deleteInserted(context)).isEqualTo(new Reversal(1, 0, 0, 0));

            assertThat(components(ids.getFirst())).isZero();
            assertThat(liveResults(ids)).isZero();
            return null;
        });
    }

    // ==== delete: the manifest is not trusted alone (privacy review of unit S5-U3, note 4) ====

    /** How a forged manifest row's result differs from one the load could have written: one condition each. */
    enum Forged {
        ANOTHER_TEST,
        AN_EVENT,
        ANOTHER_FLAG,
        ANOTHER_ENTRY_TIME
    }

    /**
     * An {@code INSERTED} row naming a result the load did not write, written by the test as the owner (the
     * application writes manifest rows only through {@code insertNew}): a typed result of the same department, at
     * version 0, unreferenced, which differs from a loaded one in exactly one way (another test; a
     * {@code recorded_event_id}, which typed entry sets and a load never does; the other flag; or an
     * {@code entered_at} one microsecond off the forged row's {@code written_at}, the confirm round's finding 3: an
     * event-less result of the load's test and flag, as the data generator writes them). In the first three the
     * forged row's {@code written_at} is the result's {@code entered_at}, so only the named condition differs. The
     * reverse is refused as changed and deletes nothing: the typed result and the loaded one are both still there.
     */
    @ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.EnumSource(Forged.class)
    void aForgedManifestRowNamingATypedResultRefusesTheReverse(Forged forged) {
        inRolledBack(task(HAEM_CHEM), () -> {
            UUID batch = batch(HAEM_CHEM, true);
            ImportBatchContext context =
                    context(batch, glucose, 1, userId(HAEM_CHEM_HEAD), userId(HAEM_CHEM_ENTRY), true);
            List<UUID> loaded = imported.insertNew(context, rows(List.of(sample(HAEM_CHEM, 1))));
            UUID typed = switch (forged) {
                case ANOTHER_TEST -> typedResult(sample(HAEM_CHEM, 2), creatinine, "{\"value\": 1.1}", null, true);
                case AN_EVENT -> typedResult(sample(HAEM_CHEM, 2), glucose, "{\"value\": 5.4}", UuidV7.next(), true);
                case ANOTHER_FLAG -> typedResult(sample(HAEM_CHEM, 2), glucose, "{\"value\": 5.4}", null, false);
                case ANOTHER_ENTRY_TIME -> typedResult(sample(HAEM_CHEM, 2), glucose, "{\"value\": 5.4}", null, true);
            };
            Instant writtenAt = forged == Forged.ANOTHER_ENTRY_TIME ? TYPED_AT.plus(1, ChronoUnit.MICROS) : TYPED_AT;
            forgeInsertedRow(batch, typed, writtenAt);

            Reversal reversal = imported.deleteInserted(context);

            assertThat(reversal).isEqualTo(new Reversal(0, 1, 0, 0));
            assertThat(liveResults(List.of(typed)))
                    .as("the typed result is still there")
                    .isEqualTo(1);
            assertThat(liveResults(loaded))
                    .as("nothing deleted: all or nothing")
                    .isEqualTo(1);
            assertThat(manifest(batch, "DELETED")).as("nothing written").isEmpty();
            return null;
        });
    }

    /**
     * The control of the case above, and what the check still lets through (its stated limit, {@code ImportWriteJdbc}'s
     * {@code LOCK_LIVE}): a forged row naming an event-less result of the load's test and flag, with a
     * {@code written_at} copied exactly from the result's {@code entered_at}, looks loaded in all four ways and is
     * deleted with the load's own. The check is those four conditions and nothing else, so the case above is refused
     * for the condition it changes, not by its set-up.
     */
    @Test
    void aForgedRowNamingAResultThatLooksLoadedInEveryWayIsDeletedWithTheLoad() {
        inRolledBack(task(HAEM_CHEM), () -> {
            UUID batch = batch(HAEM_CHEM, true);
            ImportBatchContext context =
                    context(batch, glucose, 1, userId(HAEM_CHEM_HEAD), userId(HAEM_CHEM_ENTRY), true);
            List<UUID> loaded = imported.insertNew(context, rows(List.of(sample(HAEM_CHEM, 1))));
            UUID lookalike = typedResult(sample(HAEM_CHEM, 2), glucose, "{\"value\": 5.4}", null, true);
            forgeInsertedRow(batch, lookalike, TYPED_AT);

            assertThat(imported.deleteInserted(context)).isEqualTo(new Reversal(2, 0, 0, 0));
            assertThat(liveResults(List.of(lookalike, loaded.getFirst()))).isZero();
            return null;
        });
    }

    /**
     * A second {@code INSERTED} row for the same load and result is refused by the database, by the constraint's name
     * (privacy review of unit S5-U3, note 5): a manifest written twice would list the result twice, and every reverse
     * of the load would then be refused.
     */
    @Test
    void aSecondInsertedRowForTheSameLoadAndResultIsRefusedByTheConstraint() {
        inRolledBack(task(HAEM_CHEM), () -> {
            UUID batch = batch(HAEM_CHEM, true);
            ImportBatchContext context =
                    context(batch, glucose, 1, userId(HAEM_CHEM_HEAD), userId(HAEM_CHEM_ENTRY), true);
            UUID result = imported.insertNew(context, rows(List.of(sample(HAEM_CHEM, 1))))
                    .getFirst();

            assertThatThrownBy(() -> forgeInsertedRow(batch, result, TYPED_AT))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class)
                    .hasMessageContaining("import_write_batch_result_action_key");
            return null;
        });
    }

    // ==== insert: its own refusals (code review of unit S5-U3, suggestion 3) ====

    /** A load staged as real, met by the tests' synthetic installation: refused before anything is read (M4.33). */
    @Test
    void aLoadOfAnotherKindIsRefused() {
        refusedInsert(
                IllegalStateException.class,
                ImportedResultsService.LOAD_OF_ANOTHER_KIND,
                (batch, sample) -> new Insert(
                        context(batch, glucose, 1, userId(HAEM_CHEM_HEAD), userId(HAEM_CHEM_ENTRY), false),
                        List.of(row(2, sample, "{\"value\": 5.4}")),
                        sample));
    }

    /** Each refusal of {@code insertNew}, with its fixed text; no result and no manifest row is written. */
    @Test
    void aSampleOfAnotherDepartmentIsRefused() {
        refusedInsert(IllegalStateException.class, ImportedResultsService.SAMPLE_NOT_IN_DEPARTMENT, (batch, sample) -> {
            UUID serologySample = sample(SEROLOGY, 1);
            return new Insert(
                    context(batch, glucose, 1, userId(HAEM_CHEM_HEAD), userId(HAEM_CHEM_ENTRY), true),
                    List.of(row(2, serologySample, "{\"value\": 5.4}")),
                    serologySample);
        });
    }

    @Test
    void valuesThatFailTheFormAreRefused() {
        refusedInsert(
                IllegalArgumentException.class,
                ImportedResultsService.VALUES_NOT_VALID,
                (batch, sample) -> new Insert(
                        context(batch, glucose, 1, userId(HAEM_CHEM_HEAD), userId(HAEM_CHEM_ENTRY), true),
                        List.of(row(2, sample, "{\"value\": \"high\"}")),
                        sample));
    }

    @Test
    void aRowWithoutAReleaseTimeIsRefused() {
        refusedInsert(
                IllegalArgumentException.class,
                ImportedResultsService.NO_RELEASE_TIME,
                (batch, sample) -> new Insert(
                        context(batch, glucose, 1, userId(HAEM_CHEM_HEAD), userId(HAEM_CHEM_ENTRY), true),
                        List.of(new Row(2, sample, json("{\"value\": 5.4}"), null)),
                        sample));
    }

    /** A context whose test is another department's (Serology's dengue IgM) or no test at all. */
    @Test
    void aContextWhoseTestIsNotTheDepartmentsIsRefused() {
        for (UUID test : List.of(dengueIgm.testDefinitionId(), UUID.randomUUID())) {
            refusedInsert(
                    IllegalStateException.class,
                    ImportedResultsService.NOT_THE_LOADS_TEST,
                    (batch, sample) -> new Insert(
                            new ImportBatchContext(
                                    batch,
                                    HAEM_CHEM,
                                    test,
                                    1,
                                    userId(HAEM_CHEM_HEAD),
                                    userId(HAEM_CHEM_ENTRY),
                                    Provenances.SYNTHETIC),
                            List.of(row(2, sample, "{\"value\": 5.4}")),
                            sample));
        }
    }

    @Test
    void anEmptyListIsRefused() {
        refusedInsert(
                IllegalArgumentException.class,
                ImportedResultsService.NO_ROWS,
                (batch, sample) -> new Insert(
                        context(batch, glucose, 1, userId(HAEM_CHEM_HEAD), userId(HAEM_CHEM_ENTRY), true),
                        List.of(),
                        sample));
    }

    /**
     * A test whose form has isolates (Microbiology's culture) is refused before any sample is looked up: its rows would
     * need {@code result_isolate} rows, which no profile column gives and which would refuse every reverse.
     */
    @Test
    void aTestWithIsolatesIsRefused() {
        UUID micro = gy.gov.moh.nphrl.labplatform.config.SeededDepartments.MICRO_ID;
        assertThat(culture.isolatesField()).as("the culture form has isolates").isNotNull();
        inRolledBack(task(micro), () -> {
            UUID batch = batch(micro, true);
            UUID sample = UUID.randomUUID();
            ImportBatchContext context = new ImportBatchContext(
                    batch,
                    micro,
                    culture.testDefinitionId(),
                    1,
                    userId(HAEM_CHEM_HEAD),
                    userId(HAEM_CHEM_ENTRY),
                    Provenances.SYNTHETIC);

            assertThatThrownBy(() -> imported.insertNew(context, List.of(row(2, sample, "{}"))))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(ImportedResultsService.ISOLATES_NOT_LOADED);
            assertThat(manifestCount(batch)).isZero();
            assertThat(count("SELECT count(*) FROM result WHERE sample_id = :id", sample))
                    .isZero();
            return null;
        });
    }

    /** One refused insert: its context, its rows and the sample whose result must not exist. */
    private record Insert(ImportBatchContext context, List<Row> rows, UUID sample) {}

    @FunctionalInterface
    private interface InsertOf {
        Insert of(UUID batch, UUID sample);
    }

    /** In the department's task scope: the insert built by {@code insert} is refused with {@code message}, nothing written. */
    private void refusedInsert(Class<? extends Exception> type, String message, InsertOf insert) {
        inRolledBack(task(HAEM_CHEM), () -> {
            UUID batch = batch(HAEM_CHEM, true);
            Insert refused = insert.of(batch, sample(HAEM_CHEM, 1));

            assertThatThrownBy(() -> imported.insertNew(refused.context(), refused.rows()))
                    .isInstanceOf(type)
                    .hasMessage(message);
            assertThat(manifestCount(batch)).as("no manifest row").isZero();
            assertThat(count("SELECT count(*) FROM result WHERE sample_id = :id", refused.sample()))
                    .as("no result")
                    .isZero();
            return null;
        });
    }

    // ==== the door (E73) ====

    /**
     * Each scope the door refuses: a lab head's user scope of the department, another department's task scope, a
     * system scope, and (code review of unit S5-U3, suggestion 4) a task scope of the department itself that holds
     * {@code RESULT_READ} only, as one opened for another reason would (the jobs declare {@code RESULT_ENTER} too).
     */
    private List<Supplier<AccessContextHolder.OpenScope>> refusedScopes() {
        return List.of(head(), task(SEROLOGY), system(), readOnlyTask(HAEM_CHEM));
    }

    @Test
    void insertIsRefusedBeforeAnyStatementOutsideTheDepartmentsTaskScope() {
        for (Supplier<AccessContextHolder.OpenScope> scope : refusedScopes()) {
            inRolledBack(scope, () -> {
                UUID batch = batch(HAEM_CHEM, true);
                UUID sample = sample(HAEM_CHEM, 1);
                ImportBatchContext context =
                        context(batch, glucose, 1, userId(HAEM_CHEM_HEAD), userId(HAEM_CHEM_ENTRY), true);

                assertThatThrownBy(() -> imported.insertNew(context, rows(List.of(sample))))
                        .isInstanceOf(AccessDeniedException.class)
                        .hasMessage(ImportWriteJdbc.NOT_PERMITTED);
                assertThat(manifestCount(batch)).isZero();
                assertThat(count("SELECT count(*) FROM result WHERE sample_id = :id", sample))
                        .isZero();
                return null;
            });
        }
    }

    /**
     * Scopes do not nest and are opened before a transaction, so the refused delete meets a load with no manifest row:
     * a door that let the call through would answer {@link ImportedResultsService#NOTHING_INSERTED}, not the refusal.
     */
    @Test
    void deleteIsRefusedBeforeAnyStatementOutsideTheDepartmentsTaskScope() {
        for (Supplier<AccessContextHolder.OpenScope> scope : refusedScopes()) {
            inRolledBack(scope, () -> {
                UUID batch = batch(HAEM_CHEM, true);
                ImportBatchContext context =
                        context(batch, glucose, 1, userId(HAEM_CHEM_HEAD), userId(HAEM_CHEM_ENTRY), true);

                assertThatThrownBy(() -> imported.deleteInserted(context))
                        .isInstanceOf(AccessDeniedException.class)
                        .hasMessage(ImportWriteJdbc.NOT_PERMITTED);
                assertThat(manifestCount(batch)).isZero();
                return null;
            });
        }
    }

    @Test
    void bothAreRefusedWithoutATransaction() {
        UUID batch = UUID.randomUUID();
        ImportBatchContext context = new ImportBatchContext(
                batch, HAEM_CHEM, UUID.randomUUID(), 1, UUID.randomUUID(), UUID.randomUUID(), Provenances.SYNTHETIC);
        try (AccessContextHolder.OpenScope scope = task(HAEM_CHEM).get()) {
            assertThatThrownBy(() -> imported.insertNew(
                            context, List.of(new Row(2, UUID.randomUUID(), json("{\"value\": 5.4}"), Instant.now()))))
                    .isInstanceOf(IllegalTransactionStateException.class);
            assertThatThrownBy(() -> imported.deleteInserted(context))
                    .isInstanceOf(IllegalTransactionStateException.class);
        }
    }

    // ==== helpers ====

    @FunctionalInterface
    private interface Change {
        void apply(List<UUID> ids, UUID department);
    }

    /** Two inserted results, one change, then a delete that must be refused with nothing written. */
    private Refusal refusal(Change change) {
        return new Refusal(change);
    }

    private final class Refusal {

        private final Change change;

        Refusal(Change change) {
            this.change = change;
        }

        void expect(Reversal expected, int resultsLeft) {
            inRolledBack(task(HAEM_CHEM), () -> {
                UUID batch = batch(HAEM_CHEM, true);
                ImportBatchContext context =
                        context(batch, glucose, 1, userId(HAEM_CHEM_HEAD), userId(HAEM_CHEM_ENTRY), true);
                List<UUID> ids = imported.insertNew(context, rows(List.of(sample(HAEM_CHEM, 1), sample(HAEM_CHEM, 2))));
                change.apply(ids, HAEM_CHEM);

                Reversal reversal = imported.deleteInserted(context);

                assertThat(reversal).isEqualTo(expected);
                assertThat(reversal.refused()).isTrue();
                assertThat(liveResults(ids)).as("nothing deleted").isEqualTo(resultsLeft);
                assertThat(manifest(batch, "DELETED")).as("nothing written").isEmpty();
                return null;
            });
        }
    }

    /** Read before each case: a scope cannot be opened inside the cases' scope and transaction. */
    @BeforeEach
    void theForms() {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openSystemScope(REASON)) {
            glucose = forms.currentForm(HAEM_CHEM, "glucose").orElseThrow();
            dengueIgm = forms.currentForm(SEROLOGY, "dengue_igm").orElseThrow();
            creatinine = forms.currentForm(HAEM_CHEM, "creatinine").orElseThrow();
            culture = forms.currentForm(gy.gov.moh.nphrl.labplatform.config.SeededDepartments.MICRO_ID, "culture")
                    .orElseThrow();
        }
    }

    private Row row(int rowNo, UUID sample, String attributes) {
        return new Row(rowNo, sample, json(attributes), RECEIVED.plus(1, ChronoUnit.HOURS));
    }

    /**
     * A released result of Haem/Chem written by plain SQL as typed entry leaves it (the value column from the form's
     * value field), at version 0, with this {@code recorded_event_id} and flag; returns its id.
     */
    private UUID typedResult(UUID sample, ResultForm form, String attributes, UUID recordedEvent, boolean synthetic) {
        JsonNode node = json(attributes);
        UUID id = UuidV7.next();
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, value_numeric, flags, attributes, status, entered_by,
                                            entered_at, released_at, recorded_event_id, is_synthetic)
                        VALUES (:id, :sample, :department, :test, :schema, :receivedAt, :value, CAST('{}' AS text[]),
                                CAST(:attributes AS jsonb), 'ENTERED', :enteredBy, :at, :at, :event, :synthetic)
                        """)
                .param("id", id)
                .param("sample", sample)
                .param("department", HAEM_CHEM)
                .param("test", form.testDefinitionId())
                .param("schema", form.formSchemaId())
                .param("receivedAt", SqlFixtures.utc(RECEIVED))
                .param("value", node.path(form.valueField()).decimalValue())
                .param("attributes", attributes)
                .param("enteredBy", userId(HAEM_CHEM_ENTRY))
                .param("at", SqlFixtures.utc(TYPED_AT))
                .param("event", recordedEvent)
                .param("synthetic", synthetic)
                .update();
        return id;
    }

    /**
     * An {@code INSERTED} manifest row naming {@code result} at version 0, written at {@code writtenAt} by the test as
     * the owner.
     */
    private void forgeInsertedRow(UUID batch, UUID result, Instant writtenAt) {
        jdbc.sql("""
                        INSERT INTO import_write (id, department_id, batch_id, operation_generation, result_id, action,
                                                  result_version, written_at, loaded_by, is_synthetic)
                        VALUES (:id, :department, :batch, 1, :result, 'INSERTED', 0, :writtenAt, :loadedBy, true)
                        """)
                .param("id", UuidV7.next())
                .param("department", HAEM_CHEM)
                .param("batch", batch)
                .param("result", result)
                .param("writtenAt", SqlFixtures.utc(writtenAt))
                .param("loadedBy", userId(HAEM_CHEM_ENTRY))
                .update();
    }

    private static ImportBatchContext context(
            UUID batch, ResultForm form, int generation, UUID actor, UUID loader, boolean synthetic) {
        return new ImportBatchContext(
                batch,
                HAEM_CHEM,
                form.testDefinitionId(),
                generation,
                actor,
                loader,
                synthetic ? Provenances.SYNTHETIC : Provenances.REAL);
    }

    /** A glucose row per sample, numbered from spreadsheet row 2, released an hour after the fixtures' receipt. */
    private List<Row> rows(List<UUID> samples) {
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < samples.size(); i++) {
            rows.add(new Row(i + 2, samples.get(i), json("{\"value\": 5.4}"), RECEIVED.plus(1, ChronoUnit.HOURS)));
        }
        return rows;
    }

    private static final Instant RECEIVED = Instant.parse("2026-11-20T13:00:00Z");

    /** The {@code entered_at} (and release time) of a result written by {@link #typedResult}. */
    private static final Instant TYPED_AT = RECEIVED.plus(2, ChronoUnit.HOURS);

    /** A load row of {@code department} written by plain SQL (the manifest's key needs one). */
    private UUID batch(UUID department, boolean synthetic) {
        UUID id = UuidV7.next();
        jdbc.sql("""
                        INSERT INTO import_batch (id, department_id, batch_no, test_code, profile_version, status,
                            file_sha256, file_bytes, new_rows, same_rows, different_rows, invalid_rows,
                            classification_version, operation_generation, created_by, created_at, version, is_synthetic)
                        VALUES (:id, :department, :batchNo, 'glucose', 1, 'STAGED', :sha, 1, 0, 0, 0, 0, 1, 0, :user,
                                now(), 0, :synthetic)
                        """)
                .param("id", id)
                .param("department", department)
                .param("batchNo", ThreadLocalRandom.current().nextInt(1_000_000, 2_000_000_000))
                .param("sha", SHA)
                .param("user", userId(HAEM_CHEM_ENTRY))
                .param("synthetic", synthetic)
                .update();
        return id;
    }

    /** A sample of {@code department} written by plain SQL, received at {@link #RECEIVED}. */
    private UUID sample(UUID department, int sequence) {
        SqlFixtures sql = new SqlFixtures(jdbc);
        UUID patient = sql.patient(randomPatientCode());
        String accession =
                "NPHRL-%06d-%04d".formatted(ThreadLocalRandom.current().nextInt(1_000_000), 9_000 + sequence);
        return sql.sample(department, patient, accession, RECEIVED);
    }

    private UUID sampleId(String accessionNo) {
        return jdbc.sql("SELECT id FROM sample WHERE accession_no = :number")
                .param("number", accessionNo)
                .query(UUID.class)
                .single();
    }

    private List<Map<String, Object>> manifest(UUID batch, String action) {
        return jdbc.sql("SELECT * FROM import_write WHERE batch_id = :batch AND action = :action")
                .param("batch", batch)
                .param("action", action)
                .query()
                .listOfRows();
    }

    private long manifestCount(UUID batch) {
        return count("SELECT count(*) FROM import_write WHERE batch_id = :id", batch);
    }

    private long liveResults(List<UUID> ids) {
        return jdbc.sql("SELECT count(*) FROM result WHERE id = ANY(:ids)")
                .param("ids", ids.toArray(UUID[]::new))
                .query(Long.class)
                .single();
    }

    private long components(UUID result) {
        return count("SELECT count(*) FROM result_component WHERE result_id = :id", result);
    }

    private List<UUID> enteredBy(List<UUID> ids) {
        return jdbc.sql("SELECT entered_by FROM result WHERE id = ANY(:ids)")
                .param("ids", ids.toArray(UUID[]::new))
                .query(UUID.class)
                .list();
    }

    private List<Boolean> flags(String sql, List<UUID> ids) {
        return jdbc.sql(sql)
                .param("ids", ids.toArray(UUID[]::new))
                .query(Boolean.class)
                .list();
    }

    private long count(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(Long.class).single();
    }

    private JsonNode json(String text) {
        return jsonMapper.readTree(text);
    }

    private static Supplier<AccessContextHolder.OpenScope> task(UUID department) {
        return () -> AccessContextHolder.openDepartmentTaskScope(
                department, REASON, Set.of(Permission.RESULT_ENTER, Permission.RESULT_READ));
    }

    /** A task scope of {@code department} holding {@code RESULT_READ} only (as the rollups' scope does). */
    private static Supplier<AccessContextHolder.OpenScope> readOnlyTask(UUID department) {
        return () -> AccessContextHolder.openDepartmentTaskScope(department, REASON, Set.of(Permission.RESULT_READ));
    }

    private static Supplier<AccessContextHolder.OpenScope> system() {
        return () -> AccessContextHolder.openSystemScope(REASON);
    }

    private Supplier<AccessContextHolder.OpenScope> head() {
        return () -> AccessContextHolder.openUserScope(accessContextOf(HAEM_CHEM_HEAD));
    }

    private void inRolledBack(Supplier<AccessContextHolder.OpenScope> scope, Supplier<Void> work) {
        try (AccessContextHolder.OpenScope open = scope.get()) {
            new TransactionTemplate(transactions).execute(status -> {
                status.setRollbackOnly();
                return work.get();
            });
        }
    }
}
