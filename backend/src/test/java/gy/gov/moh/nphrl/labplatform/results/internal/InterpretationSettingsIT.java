package gy.gov.moh.nphrl.labplatform.results.internal;

import static gy.gov.moh.nphrl.labplatform.ConstraintAssertions.assertViolates;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.results.internal.InterpretationSetting.Origin;
import gy.gov.moh.nphrl.labplatform.results.internal.InterpretationSetting.Standard;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Interpretation settings (main-application plan, stage 7, step M7.1, design choice (b)): migration A1's row for
 * Microbiology; {@link InterpretationSettings#forFormVersion} for culture v3 returns it; a key is written once, also by
 * two threads at once; the unique key covers the standard and treats nulls as equal; the department filter hides the
 * rows from a Haem/Chem scope; and the resolver itself ({@link InterpretationSettingsJdbc}) refuses a Haem/Chem user and
 * a call with no transaction, writing nothing.
 *
 * <p>Rows this class adds stay on the shared test database: a setting is never changed or deleted (it becomes class B
 * in step M7.7a), and tests may add to the table (plan 5f, "The shared-reference guard"). Each case that needs a new
 * setting makes its own guideline text with a random part, so a case never depends on another's rows or on a re-run.
 * All data is synthetic; no setting holds a patient identifier.
 */
class InterpretationSettingsIT extends SamplesAndResultsApiSupport {

    private static final UUID MICRO = SeededDepartments.MICRO_ID;

    private static final String MICRO_ENTRY = "micro.entry";

    /** Migration A1's statement: culture v3's {@code x-breakpoints}. */
    private static final String CULTURE_V3_STATEMENT = "CLSI M100, 36th edition";

    private static final InterpretationSettingKey CULTURE_V3_KEY =
            new InterpretationSettingKey(Standard.CLSI, CULTURE_V3_STATEMENT, null, null, null, Origin.FORM_STATEMENT);

    @Autowired
    private InterpretationSettings settings;

    @Autowired
    private InterpretationSettingsJdbc settingsJdbc;

    @Autowired
    private InterpretationSettingRepository repository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void theMigrationsRowExistsForMicrobiology() {
        List<String> rows = jdbc.sql("""
                        SELECT department_id || '|' || standard || '|' || guideline_text || '|' || origin || '|'
                               || (parameter_set_name IS NULL) || '|' || (parameter_set_modified_on IS NULL) || '|'
                               || (software_version IS NULL)
                          FROM interpretation_setting
                         WHERE department_id = :micro AND origin = 'FORM_STATEMENT' AND standard = 'CLSI'
                           AND guideline_text = :statement
                        """)
                .param("micro", MICRO)
                .param("statement", CULTURE_V3_STATEMENT)
                .query(String.class)
                .list();

        assertThat(rows).containsExactly(MICRO + "|CLSI|" + CULTURE_V3_STATEMENT + "|FORM_STATEMENT|true|true|true");
    }

    @Test
    void forFormVersionOfCultureV3ReturnsTheMigrationsRow() {
        UUID resolved = asUser(MICRO_ENTRY, () -> settings.forFormVersion(MICRO, cultureFormSchemaId(3)));

        assertThat(resolved).isEqualTo(idOf(CULTURE_V3_KEY));
    }

    @Test
    void twoCallsGiveOneRow() {
        UUID first = asUser(MICRO_ENTRY, () -> settings.forFormVersion(MICRO, cultureFormSchemaId(3)));
        UUID second = asUser(MICRO_ENTRY, () -> settings.forFormVersion(MICRO, cultureFormSchemaId(3)));
        assertThat(second).isEqualTo(first);
        assertThat(countOf(CULTURE_V3_KEY)).isEqualTo(1);

        InterpretationSettingKey fresh = fresh(Standard.EUCAST);
        UUID inserted = asUser(MICRO_ENTRY, () -> settingsJdbc.resolve(MICRO, fresh, now()));
        UUID again = asUser(MICRO_ENTRY, () -> settingsJdbc.resolve(MICRO, fresh, now()));
        assertThat(again).as("a new key, resolved twice").isEqualTo(inserted);
        assertThat(countOf(fresh)).isEqualTo(1);
    }

    @Test
    void twoSettingsThatDifferOnlyByStandardGiveTwoRows() {
        InterpretationSettingKey clsi = fresh(Standard.CLSI);
        InterpretationSettingKey eucast = new InterpretationSettingKey(
                Standard.EUCAST, clsi.guidelineText(), null, null, null, Origin.FORM_STATEMENT);

        UUID clsiId = asUser(MICRO_ENTRY, () -> settingsJdbc.resolve(MICRO, clsi, now()));
        UUID eucastId = asUser(MICRO_ENTRY, () -> settingsJdbc.resolve(MICRO, eucast, now()));

        assertThat(eucastId).isNotEqualTo(clsiId);
        assertThat(jdbc.sql("SELECT count(*) FROM interpretation_setting WHERE guideline_text = :text")
                        .param("text", clsi.guidelineText())
                        .query(Long.class)
                        .single())
                .isEqualTo(2);
    }

    @Test
    void nullsAreNotDistinct() {
        // By direct SQL, rolled back: a second row equal to the first, nulls included, breaks the unique key.
        String text = fresh(Standard.NOT_STATED).guidelineText();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            insertDirectly(text);
            assertViolates("interpretation_setting_key", () -> insertDirectly(text));
            status.setRollbackOnly();
        });
        assertThat(jdbc.sql("SELECT count(*) FROM interpretation_setting WHERE guideline_text = :text")
                        .param("text", text)
                        .query(Long.class)
                        .single())
                .as("nothing of the rolled-back case is kept")
                .isZero();

        // Through the resolver: a key with four nulls, resolved twice, is one row.
        InterpretationSettingKey withNulls =
                new InterpretationSettingKey(Standard.NOT_STATED, null, null, null, null, Origin.DEPARTMENT_SETTING);
        UUID first = asUser(MICRO_ENTRY, () -> settingsJdbc.resolve(MICRO, withNulls, now()));
        UUID second = asUser(MICRO_ENTRY, () -> settingsJdbc.resolve(MICRO, withNulls, now()));
        assertThat(second).isEqualTo(first);
        assertThat(countOf(withNulls)).isEqualTo(1);
    }

    @Test
    void twoThreadsResolvingANewSettingAtOnceGiveOneRowAndNoError() throws Exception {
        InterpretationSettingKey key = fresh(Standard.CLSI);
        CountDownLatch firstInserted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // The first holds its transaction open after its insert; the second's insert then waits on the key.
            Future<UUID> first = pool.submit(() -> asUser(MICRO_ENTRY, () -> {
                UUID id = settingsJdbc.resolve(MICRO, key, now());
                firstInserted.countDown();
                awaitLatch(releaseFirst);
                return id;
            }));
            assertThat(firstInserted.await(30, TimeUnit.SECONDS))
                    .as("the first inserted")
                    .isTrue();
            Future<UUID> second = pool.submit(() -> asUser(MICRO_ENTRY, () -> settingsJdbc.resolve(MICRO, key, now())));
            awaitBlockedOn("%INSERT INTO interpretation_setting%");
            releaseFirst.countDown();

            UUID firstId = first.get(30, TimeUnit.SECONDS);
            UUID secondId = second.get(30, TimeUnit.SECONDS);

            assertThat(secondId).as("the second selected the first's row").isEqualTo(firstId);
            assertThat(countOf(key)).isEqualTo(1);
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void aHaemChemScopeSeesNoMicrobiologySetting() {
        UUID microSetting = idOf(CULTURE_V3_KEY);

        Boolean loaded =
                asUser(HAEM_CHEM_ENTRY, () -> repository.findById(microSetting).isPresent());
        List<UUID> departments = asUser(
                HAEM_CHEM_ENTRY,
                () -> repository.findAllByOrderByCreatedAtAscIdAsc().stream()
                        .map(InterpretationSetting::getDepartmentId)
                        .toList());

        assertThat(loaded).as("Haem/Chem loads Microbiology's setting by id").isFalse();
        assertThat(departments).as("departments of the settings Haem/Chem sees").doesNotContain(MICRO);
        assertThat(asUser(MICRO_ENTRY, () -> repository.findById(microSetting).isPresent()))
                .as("Microbiology's own staff see it (so the check above is not vacuous)")
                .isTrue();
    }

    @Test
    void theResolverRefusesAHaemChemUserAndWritesNothing() {
        InterpretationSettingKey key = fresh(Standard.CLSI);

        assertThatThrownBy(() -> asUser(HAEM_CHEM_ENTRY, () -> settings.forFormVersion(MICRO, cultureFormSchemaId(3))))
                .satisfies(InterpretationSettingsIT::refusedForTheDepartment);
        // The JDBC class's own guard, called directly (the service's check above is a second one in front of it).
        assertThatThrownBy(() -> asUser(HAEM_CHEM_ENTRY, () -> settingsJdbc.resolve(MICRO, key, now())))
                .satisfies(InterpretationSettingsIT::refusedForTheDepartment);

        assertThat(countOf(key)).as("rows written for the refused key").isZero();
    }

    @Test
    void theResolverRefusesACallWithNoTransactionAndWritesNothing() {
        InterpretationSettingKey key = fresh(Standard.CLSI);
        UUID culture = cultureFormSchemaId(3);

        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(MICRO_ENTRY))) {
            assertThatThrownBy(() -> settingsJdbc.resolve(MICRO, key, now()))
                    .isInstanceOf(IllegalTransactionStateException.class);
            assertThatThrownBy(() -> settings.forFormVersion(MICRO, culture))
                    .isInstanceOf(IllegalTransactionStateException.class);
        }

        assertThat(countOf(key)).as("rows written without a transaction").isZero();
    }

    // ---- the database's own checks of migration A1 (review of unit M7-U1, code 9) ----

    @Test
    void aStandardOutsideTheListIsRefused() {
        refusedInARolledBackTransaction(
                "interpretation_setting_standard_check", "ISO", "Text", null, null, "FORM_STATEMENT");
    }

    @Test
    void anOriginOutsideTheListIsRefused() {
        refusedInARolledBackTransaction("interpretation_setting_origin_check", "CLSI", "Text", null, null, "GUESSED");
    }

    @Test
    void aGuidelineTextOfNoneOrMoreThan200CharactersIsRefused() {
        refusedInARolledBackTransaction(
                "interpretation_setting_guideline_text_check", "CLSI", "", null, null, "FORM_STATEMENT");
        refusedInARolledBackTransaction(
                "interpretation_setting_guideline_text_check", "CLSI", "a".repeat(201), null, null, "FORM_STATEMENT");
    }

    @Test
    void aParameterSetNameOfNoneOrMoreThan120CharactersIsRefused() {
        refusedInARolledBackTransaction(
                "interpretation_setting_parameter_set_name_check", "CLSI", "Text", "", null, "INSTRUMENT_REPORT");
        refusedInARolledBackTransaction(
                "interpretation_setting_parameter_set_name_check",
                "CLSI",
                "Text",
                "a".repeat(121),
                null,
                "INSTRUMENT_REPORT");
    }

    @Test
    void aSoftwareVersionOfNoneOrMoreThan40CharactersIsRefused() {
        refusedInARolledBackTransaction(
                "interpretation_setting_software_version_check", "CLSI", "Text", null, "", "INSTRUMENT_REPORT");
        refusedInARolledBackTransaction(
                "interpretation_setting_software_version_check",
                "CLSI",
                "Text",
                null,
                "9".repeat(41),
                "INSTRUMENT_REPORT");
    }

    @Test
    void theLongestTextsEachColumnTakesAreAccepted() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            status.setRollbackOnly();
            insertRow("CLSI", "a".repeat(200), "b".repeat(120), "9".repeat(40), "INSTRUMENT_REPORT");
        });
    }

    @Test
    void aFormVersionThatIsNotOfAMicrobiologyTestWithIsolatesIsRefusedAndWritesNothing() {
        UUID serologyForm =
                jdbc.sql("""
                        SELECT fs.id FROM form_schema fs JOIN test_definition td ON td.id = fs.test_definition_id
                         WHERE td.department_id = :serology ORDER BY fs.id LIMIT 1
                        """).param("serology", SEROLOGY).query(UUID.class).single();
        long before = jdbc.sql("SELECT count(*) FROM interpretation_setting")
                .query(Long.class)
                .single();

        assertThatThrownBy(() -> asUser(MICRO_ENTRY, () -> settings.forFormVersion(MICRO, serologyForm)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("The form version is not a version of a test with isolates in this department.");

        assertThat(jdbc.sql("SELECT count(*) FROM interpretation_setting")
                        .query(Long.class)
                        .single())
                .as("settings after the refusal")
                .isEqualTo(before);
    }

    // ---- the primary key, and each column of the unique key (merge batch; code confirm, suggestion 4) ----

    @Test
    void aSecondSettingWithTheSameIdIsRefused() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            status.setRollbackOnly();
            UUID id = UUID.randomUUID();
            insertKeyRow(id, "CLSI", "Key test one", null, null, null, "FORM_STATEMENT");
            assertViolates(
                    "interpretation_setting_pkey",
                    () -> insertKeyRow(id, "CLSI", "Key test two", null, null, null, "FORM_STATEMENT"));
        });
    }

    @Test
    void twoSettingsThatDifferOnlyByOriginAreBothAccepted() {
        bothAccepted(
                new Object[] {"CLSI", "Key test origin", null, null, null, "FORM_STATEMENT"},
                new Object[] {"CLSI", "Key test origin", null, null, null, "DEPARTMENT_SETTING"});
    }

    @Test
    void twoSettingsThatDifferOnlyByParameterSetNameAreBothAccepted() {
        bothAccepted(
                new Object[] {"CLSI", "Key test set", "Set one", null, null, "INSTRUMENT_REPORT"},
                new Object[] {"CLSI", "Key test set", "Set two", null, null, "INSTRUMENT_REPORT"});
    }

    @Test
    void twoSettingsThatDifferOnlyByParameterSetDateAreBothAccepted() {
        bothAccepted(
                new Object[] {"CLSI", "Key test date", "Set", LocalDate.of(2024, 12, 1), null, "INSTRUMENT_REPORT"},
                new Object[] {"CLSI", "Key test date", "Set", LocalDate.of(2025, 6, 1), null, "INSTRUMENT_REPORT"});
    }

    @Test
    void twoSettingsThatDifferOnlyBySoftwareVersionAreBothAccepted() {
        bothAccepted(
                new Object[] {"CLSI", "Key test version", "Set", null, "9.02", "INSTRUMENT_REPORT"},
                new Object[] {"CLSI", "Key test version", "Set", null, "9.03", "INSTRUMENT_REPORT"});
    }

    /**
     * Both rows, by plain SQL, in one transaction that is always rolled back: the second differs from the first in one
     * key column only, so the unique key accepts it; and the same row again is refused (so the key does cover the
     * other columns, and the case is not vacuous).
     */
    private void bothAccepted(Object[] first, Object[] second) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            status.setRollbackOnly();
            insertKeyRow(UUID.randomUUID(), first);
            insertKeyRow(UUID.randomUUID(), second);
            assertThat(jdbc.sql("SELECT count(*) FROM interpretation_setting WHERE guideline_text = :text")
                            .param("text", first[1])
                            .query(Long.class)
                            .single())
                    .isEqualTo(2);
            assertViolates("interpretation_setting_key", () -> insertKeyRow(UUID.randomUUID(), second));
        });
    }

    private void insertKeyRow(UUID id, Object... columns) {
        jdbc.sql("""
                        INSERT INTO interpretation_setting (id, department_id, standard, guideline_text,
                                                            parameter_set_name, parameter_set_modified_on,
                                                            software_version, origin, created_at)
                        VALUES (:id, :micro, :standard, CAST(:guideline AS text), CAST(:parameterSet AS text),
                                CAST(:modifiedOn AS date), CAST(:version AS text), :origin, now())
                        """)
                .param("id", id)
                .param("micro", MICRO)
                .param("standard", columns[0])
                .param("guideline", columns[1])
                .param("parameterSet", columns[2])
                .param("modifiedOn", columns[3])
                .param("version", columns[4])
                .param("origin", columns[5])
                .update();
    }

    // ---- helpers ----

    /** One row by plain SQL, in a transaction that is always rolled back, refused by {@code constraint}. */
    private void refusedInARolledBackTransaction(
            String constraint, String standard, String guideline, String parameterSet, String version, String origin) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            status.setRollbackOnly();
            assertViolates(constraint, () -> insertRow(standard, guideline, parameterSet, version, origin));
        });
    }

    private void insertRow(String standard, String guideline, String parameterSet, String version, String origin) {
        jdbc.sql("""
                        INSERT INTO interpretation_setting (id, department_id, standard, guideline_text,
                                                            parameter_set_name, software_version, origin, created_at)
                        VALUES (:id, :micro, :standard, CAST(:guideline AS text), CAST(:parameterSet AS text),
                                CAST(:version AS text), :origin, now())
                        """)
                .param("id", UUID.randomUUID())
                .param("micro", MICRO)
                .param("standard", standard)
                .param("guideline", guideline)
                .param("parameterSet", parameterSet)
                .param("version", version)
                .param("origin", origin)
                .update();
    }

    /** A key no other case or run uses: a guideline text with a random part (hexadecimal: allowed characters). */
    private static InterpretationSettingKey fresh(Standard standard) {
        String text = "Test setting " + UUID.randomUUID().toString().replace("-", "");
        return new InterpretationSettingKey(standard, text, null, null, null, Origin.FORM_STATEMENT);
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    /** The stored id of culture form version {@code version} (Microbiology's culture test). */
    private UUID cultureFormSchemaId(int version) {
        return jdbc.sql("""
                        SELECT fs.id FROM form_schema fs JOIN test_definition td ON td.id = fs.test_definition_id
                         WHERE td.department_id = :micro AND td.code = 'culture' AND fs.version = :version
                        """)
                .param("micro", MICRO)
                .param("version", version)
                .query(UUID.class)
                .single();
    }

    /** The id of Microbiology's row with {@code key}, read by plain SQL (outside every scope). */
    private UUID idOf(InterpretationSettingKey key) {
        return jdbc.sql("SELECT id FROM interpretation_setting WHERE " + KEY_MATCH)
                .params(keyParams(key))
                .query(UUID.class)
                .single();
    }

    /** How many of Microbiology's rows have {@code key}, read by plain SQL (outside every scope). */
    private long countOf(InterpretationSettingKey key) {
        return jdbc.sql("SELECT count(*) FROM interpretation_setting WHERE " + KEY_MATCH)
                .params(keyParams(key))
                .query(Long.class)
                .single();
    }

    private static final String KEY_MATCH = """
            department_id = :department AND standard = :standard
               AND guideline_text IS NOT DISTINCT FROM CAST(:guideline AS text)
               AND parameter_set_name IS NOT DISTINCT FROM CAST(:parameterSet AS text)
               AND parameter_set_modified_on IS NOT DISTINCT FROM CAST(:modifiedOn AS date)
               AND software_version IS NOT DISTINCT FROM CAST(:softwareVersion AS text)
               AND origin = :origin
            """;

    private static Map<String, Object> keyParams(InterpretationSettingKey key) {
        Map<String, Object> params = new HashMap<>();
        params.put("department", MICRO);
        params.put("standard", key.standard().name());
        params.put("guideline", key.guidelineText());
        params.put("parameterSet", key.parameterSetName());
        params.put("modifiedOn", key.parameterSetModifiedOn());
        params.put("softwareVersion", key.softwareVersion());
        params.put("origin", key.origin().name());
        return params;
    }

    /** One row by plain SQL: Microbiology, NOT_STATED, the text, three nulls, a department setting. */
    private void insertDirectly(String text) {
        jdbc.sql("""
                        INSERT INTO interpretation_setting (id, department_id, standard, guideline_text, origin, created_at)
                        VALUES (:id, :micro, 'NOT_STATED', :text, 'DEPARTMENT_SETTING', now())
                        """)
                .param("id", UUID.randomUUID())
                .param("micro", MICRO)
                .param("text", text)
                .update();
    }

    private <T> T asUser(String username, Supplier<T> work) {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(username))) {
            return new TransactionTemplate(transactionManager).execute(status -> work.get());
        }
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("the test's release did not come");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", interrupted);
        }
    }

    private static void refusedForTheDepartment(Throwable thrown) {
        assertThat(NestedExceptionUtils.getMostSpecificCause(thrown)).isInstanceOf(AccessDeniedException.class);
    }
}
