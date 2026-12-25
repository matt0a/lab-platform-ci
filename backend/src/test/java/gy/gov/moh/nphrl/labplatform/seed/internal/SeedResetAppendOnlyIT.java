package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.shared.AppendOnlyTables;
import gy.gov.moh.nphrl.labplatform.shared.AppendOnlyTables.ClassB;
import gy.gov.moh.nphrl.labplatform.shared.AppendOnlyTables.ClassBList;
import gy.gov.moh.nphrl.labplatform.testsupport.StatementObserver;
import gy.gov.moh.nphrl.labplatform.testsupport.StatementObserver.Entry;
import gy.gov.moh.nphrl.labplatform.testsupport.TwoAccountDatabase;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The seed's class B phase (main-application plan M4.2b; section 5d, part (d), "The seed's reset with class B tables",
 * parts 1 to 5), on a {@link TwoAccountDatabase} container of this class's own: the application runs as
 * {@code labplatform_app}, which may {@code SET ROLE} to the owner without inheriting it, with Flyway as the owner, the
 * seed enabled in the {@code ci} profile, a pool of one connection, and {@link StatementObserver} on the application's
 * data source.
 *
 * <p>The injected class B list is {@link AppendOnlyTables#classB()} followed by three test-only {@code seeded} tables,
 * never the fixtures alone: {@code fixture_history_entry}, with a {@code RESTRICT} foreign key to {@code result} and
 * synthetic rows on seeded results; {@code fixture_orphan_entry}, with no foreign key (a history row whose record was
 * deleted earlier, found by its own flag), which also holds one non-synthetic row; and {@code fixture_linked_entry},
 * whose primary key is not named {@code id}, with a {@code RESTRICT} foreign key to the ordinary test table
 * {@code fixture_parent_entry} (key {@code parent_key}), which a test-only component deletes and reseeds, so after a
 * reset its history rows point at parents the new seed wrote. Every assertion over the list runs over all its seeded
 * entries, real ones included (none on this base), reading keys and foreign keys from the catalogue.
 *
 * <p>No database statement log is used (it would hold bound values); the capture holds statement texts only, and after
 * every case an {@code @AfterEach} checks that it holds no patient code or accession number.
 */
@ExtendWith(OutputCaptureExtension.class)
class SeedResetAppendOnlyIT {

    private static final LocalDate ANCHOR = LocalDate.of(2026, 11, 16);
    private static final Instant NOW = Instant.parse("2026-11-17T04:00:00Z");

    private static final String HISTORY_TABLE = "fixture_history_entry";
    private static final String ORPHAN_TABLE = "fixture_orphan_entry";
    private static final String LINKED_TABLE = "fixture_linked_entry";
    private static final String PARENT_TABLE = "fixture_parent_entry";

    /** The seed's formats, searched without their anchors (as {@code ClinicalSeedIT} pins them). */
    private static final Pattern PATIENT_CODE = Pattern.compile("P-[2-9A-HJKMNP-Z]{6}");

    private static final Pattern ACCESSION_NUMBER = Pattern.compile("NPHRL-[0-9]{6}-[0-9]{4}");
    private static final Pattern DESTRUCTIVE = Pattern.compile("(?is)^\\s*(DELETE|UPDATE|TRUNCATE)\\b.*");
    private static final Pattern SET_OWNER = Pattern.compile("(?i)^SET LOCAL ROLE (?!NONE$)\\S+$");
    private static final Pattern SET_NONE = Pattern.compile("(?i)^SET LOCAL ROLE NONE$");

    /** The entry kinds the capture's rule reads (only PREPARE is skipped). */
    private static final Set<StatementObserver.Kind> READ_KINDS = Set.of(
            StatementObserver.Kind.EXECUTE, StatementObserver.Kind.BATCH_ADD, StatementObserver.Kind.BATCH_EXECUTE);

    /** The seed's advisory lock, as the driver receives it (SeedJdbc.lock: a named parameter becomes a ?). */
    private static final String SEED_LOCK = "SELECT pg_advisory_xact_lock(?)";

    private static TwoAccountDatabase.Handle database;
    private static ConfigurableApplicationContext context;
    private static StatementObserver observer;
    private static SyntheticSeeder seeder;
    private static JdbcClient owner;

    @BeforeAll
    static void startTheApplicationOnTwoAccounts() {
        database = TwoAccountDatabase.startNew();
        context = new SpringApplicationBuilder(
                        LabPlatformApplication.class, Fixtures.class, StatementObserver.Install.class)
                .initializers(database.contextInitializer())
                .run(
                        "--spring.profiles.active=ci",
                        "--server.port=0",
                        "--spring.docker.compose.enabled=false",
                        "--labplatform.jobs.worker.enabled=false",
                        "--labplatform.security.jwt-secret=fake-test-only-seed-reset-append-only-jwt-secret-000000",
                        "--labplatform.seed.user-password=fake-test-only-seed-reset-password",
                        "--labplatform.seed.enabled=true",
                        "--labplatform.seed.anchor=" + ANCHOR,
                        "--spring.datasource.hikari.maximum-pool-size=1",
                        "--spring.datasource.hikari.connection-timeout=300000");
        observer = context.getBean(StatementObserver.class);
        seeder = context.getBean(SyntheticSeeder.class);
        owner = database.ownerJdbc();
        // The fixtures, created by the owner the way a stage's migration would (marker and revokes included).
        owner.sql("CREATE TABLE " + HISTORY_TABLE + " (id uuid PRIMARY KEY,"
                        + " result_id uuid NOT NULL REFERENCES result (id) ON DELETE RESTRICT ON UPDATE NO ACTION,"
                        + " is_synthetic boolean NOT NULL)")
                .update();
        owner.sql("CREATE TABLE " + ORPHAN_TABLE + " (id uuid PRIMARY KEY, is_synthetic boolean NOT NULL)")
                .update();
        // An ordinary table (on neither list) that a test-only component deletes and reseeds, and a class B table
        // whose key is not named id and which refers to it.
        owner.sql("CREATE TABLE " + PARENT_TABLE + " (parent_key uuid PRIMARY KEY, is_synthetic boolean NOT NULL)")
                .update();
        owner.sql("CREATE TABLE " + LINKED_TABLE + " (link_key uuid PRIMARY KEY,"
                        + " parent_key uuid NOT NULL REFERENCES " + PARENT_TABLE
                        + " (parent_key) ON DELETE RESTRICT ON UPDATE NO ACTION, is_synthetic boolean NOT NULL)")
                .update();
        for (String table : List.of(HISTORY_TABLE, ORPHAN_TABLE, LINKED_TABLE)) {
            owner.sql("COMMENT ON TABLE " + table + " IS '" + AppendOnlyTables.MARKER + " test-only fixture.'")
                    .update();
            owner.sql("REVOKE UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER ON " + table + " FROM "
                            + TwoAccountDatabase.RUNTIME_GROUP)
                    .update();
        }
        owner.sql("INSERT INTO " + ORPHAN_TABLE + " VALUES (:id, false)")
                .param("id", UUID.randomUUID())
                .update();
    }

    @AfterAll
    static void stopIt() {
        if (context != null) {
            context.close();
        }
        if (database != null) {
            database.close();
        }
    }

    @BeforeEach
    void freshFixtureRowsAndCapture() {
        Fixtures.FAIL_AFTER_DELETES.set(false);
        Fixtures.PROBE.set(null);
        Fixtures.LAST.set(null);
        owner.sql("INSERT INTO " + PARENT_TABLE + " (parent_key, is_synthetic)"
                        + " SELECT gen_random_uuid(), true FROM generate_series(1, 2)")
                .update();
        owner.sql("INSERT INTO " + LINKED_TABLE + " (link_key, parent_key, is_synthetic)"
                        + " SELECT gen_random_uuid(), parent_key, true FROM " + PARENT_TABLE + " WHERE is_synthetic")
                .update();
        owner.sql("INSERT INTO " + HISTORY_TABLE + " (id, result_id, is_synthetic)"
                        + " SELECT gen_random_uuid(), id, true FROM result WHERE is_synthetic ORDER BY id LIMIT 5")
                .update();
        owner.sql("INSERT INTO " + ORPHAN_TABLE + " (id, is_synthetic)"
                        + " SELECT gen_random_uuid(), true FROM generate_series(1, 3)")
                .update();
        observer.clear();
    }

    /** Every case's capture holds no patient code or accession number (code review round 2, suggestion 4). */
    @AfterEach
    void noIdentifierInTheCapture() {
        observer.assertNoText(PATIENT_CODE, ACCESSION_NUMBER);
    }

    @Test
    void theInjectedListStartsWithTheRealOneInItsOrder() {
        List<ClassB> injected = context.getBean(ClassBList.class).entries();
        List<ClassB> real = AppendOnlyTables.classB().entries();
        assertThat(injected.subList(0, real.size())).isEqualTo(real);
        assertThat(injected.subList(real.size(), injected.size()))
                .extracting(ClassB::table)
                .containsExactly(HISTORY_TABLE, ORPHAN_TABLE, LINKED_TABLE);
    }

    // ---- reset and reseed ----

    @Test
    void aResetClearsTheClassBTablesFirstAsTheOwnerAndReseeds() {
        List<ClassB> seeded = seededEntries();
        Map<String, Long> before = syntheticCounts(seeded);
        Map<String, Set<String>> keysBefore = syntheticKeys(seeded);
        BeforeReset beforeReset = beforeReset(seeded);
        int pid = backendPid();
        assertThat(before.get(HISTORY_TABLE)).isEqualTo(5);
        assertThat(before.get(ORPHAN_TABLE)).isGreaterThanOrEqualTo(3);
        Fixtures.PROBE.set(SeedResetAppendOnlyIT::syntheticInsideThePair);

        SyntheticSeeder.SeedReport report = seeder.run(ANCHOR, NOW, true);

        // At the end of the deletion phase, inside the role pair: as the owner, no synthetic row in any seeded entry.
        Probe probe = Fixtures.LAST.get();
        assertThat(probe).as("the probe ran inside the class B phase").isNotNull();
        assertThat(probe.currentUser()).isEqualTo(TwoAccountDatabase.OWNER);
        for (ClassB entry : seeded) {
            assertThat(probe.synthetic().get(entry.table())).as(entry.table()).isZero();
        }
        // The returned counts: one per seeded entry, in the list's order, equal to the counts read before.
        Map<String, Long> deleted = report.component(SyntheticSeeder.HISTORY).deleted();
        assertThat(deleted.keySet()).containsExactlyElementsOf(before.keySet());
        assertThat(deleted).isEqualTo(before);
        assertThat(report.components().getLast().name()).isEqualTo(SyntheticSeeder.HISTORY);
        assertThat(report.components())
                .extracting(SyntheticSeeder.ComponentReport::name)
                .containsSubsequence("qc", SyntheticSeeder.HISTORY);
        // Every seeded entry in the list's order: the real class B tables first (stage 5's import_write since S5.9a,
        // which holds no synthetic row here), then the fixtures.
        List<String> history = new ArrayList<>();
        before.forEach((table, rows) -> history.add(rows + " " + table + " rows"));
        assertThat(history)
                .endsWith(
                        before.get(HISTORY_TABLE) + " " + HISTORY_TABLE + " rows",
                        before.get(ORPHAN_TABLE) + " " + ORPHAN_TABLE + " rows",
                        before.get(LINKED_TABLE) + " " + LINKED_TABLE + " rows");
        assertThat(report.summary()).endsWith("; history: deleted " + String.join(", ", history));
        // After the completed reset: the two fixtures nothing reseeds hold no synthetic row and keep their other row;
        // the reseeded one holds the new seed's rows.
        assertThat(syntheticCount(HISTORY_TABLE)).isZero();
        assertThat(syntheticCount(ORPHAN_TABLE)).isZero();
        assertThat(count("SELECT count(*) FROM " + ORPHAN_TABLE + " WHERE NOT is_synthetic"))
                .isEqualTo(1);
        assertThat(syntheticCount(LINKED_TABLE))
                .as("the reseeded fixture's new rows")
                .isEqualTo(2);
        // In every seeded entry, no row from before the reset is left (keys read from the catalogue, not assumed to be
        // id).
        for (ClassB entry : seeded) {
            Set<String> previous = keysBefore.get(entry.table());
            if (previous.isEmpty()) {
                // A real entry the seed never writes (stage 5's import_write, S5.9a): empty before, empty after.
                assertThat(allKeys(entry.table()))
                        .as(entry.table() + ", empty before the reset")
                        .isEmpty();
                continue;
            }
            assertThat(allKeys(entry.table()))
                    .as("rows of " + entry.table() + " from before the reset")
                    .doesNotContainAnyElementsOf(previous);
        }
        // Plan 5d (d) part 5, the real entries: every row present is synthetic (the non-synthetic counts are those of
        // before) and refers to a parent the new seed wrote. Not vacuous here: the reseeded fixture's key was checked.
        Map<String, Long> checked = assertRealEntriesAfterReset(seeded, beforeReset);
        assertThat(checked)
                .as("foreign keys checked, with the rows joined")
                .containsKey(LINKED_TABLE + "_parent_key_fkey");
        assertThat(checked.get(LINKED_TABLE + "_parent_key_fkey")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM result WHERE is_synthetic")).isPositive();
        assertThat(count("SELECT count(*) FROM pg_constraint WHERE conrelid = 'public." + HISTORY_TABLE
                        + "'::regclass AND contype = 'f' AND convalidated"))
                .as("the foreign key, untouched")
                .isEqualTo(1);
        // The next transaction on the same physical connection runs as the runtime login.
        assertThat(backendPid()).isEqualTo(pid);
        assertThat(applicationQuery("SELECT current_user")).isEqualTo(TwoAccountDatabase.RUNTIME);
        assertTheCapture();
    }

    private static Map<String, Long> syntheticInsideThePair(JdbcClient jdbc) {
        Map<String, Long> synthetic = new LinkedHashMap<>();
        for (ClassB entry : seededEntries()) {
            synthetic.put(
                    entry.table(),
                    jdbc.sql("SELECT count(*) FROM public." + entry.table() + " WHERE is_synthetic")
                            .query(Long.class)
                            .single());
        }
        return synthetic;
    }

    @Test
    void aFailureAfterTheComponentsDeletesRollsTheClassBDeletesBack() {
        long history = syntheticCount(HISTORY_TABLE);
        long orphans = syntheticCount(ORPHAN_TABLE);
        long results = count("SELECT count(*) FROM result WHERE is_synthetic");
        long samples = count("SELECT count(*) FROM sample WHERE is_synthetic");
        Fixtures.FAIL_AFTER_DELETES.set(true);

        assertThatThrownBy(() -> seeder.run(ANCHOR, NOW, true)).hasMessage(Fixtures.FAILURE);

        assertThat(syntheticCount(HISTORY_TABLE)).isEqualTo(history);
        assertThat(syntheticCount(ORPHAN_TABLE)).isEqualTo(orphans);
        assertThat(count("SELECT count(*) FROM result WHERE is_synthetic")).isEqualTo(results);
        assertThat(count("SELECT count(*) FROM sample WHERE is_synthetic")).isEqualTo(samples);
        assertThat(applicationQuery("SELECT current_user")).isEqualTo(TwoAccountDatabase.RUNTIME);
        assertTheCapture();
    }

    @Test
    void theRuntimeLoginWithoutTheSetGrantIsRefusedWithTheFixedLine(CapturedOutput output) {
        long history = syntheticCount(HISTORY_TABLE);
        long orphans = syntheticCount(ORPHAN_TABLE);
        long linked = syntheticCount(LINKED_TABLE);
        int start = output.getAll().length();
        JdbcClient superuser = database.superuserJdbc();
        superuser
                .sql("REVOKE " + TwoAccountDatabase.OWNER + " FROM " + TwoAccountDatabase.RUNTIME)
                .update();
        try {
            // A membership is checked when SET ROLE runs, so the pool's open connection is refused too.
            assertThatThrownBy(() -> seeder.run(ANCHOR, NOW, true))
                    .isInstanceOf(SeedRefusedException.class)
                    .hasMessage(SyntheticSeeder.CLASS_B_REFUSED);
        } finally {
            superuser
                    .sql("GRANT " + TwoAccountDatabase.OWNER + " TO " + TwoAccountDatabase.RUNTIME
                            + " WITH INHERIT FALSE, SET TRUE")
                    .update();
        }
        assertThat(syntheticCount(HISTORY_TABLE)).isEqualTo(history);
        assertThat(syntheticCount(ORPHAN_TABLE)).isEqualTo(orphans);
        assertThat(syntheticCount(LINKED_TABLE)).isEqualTo(linked);
        // Plan (d) part 3: exactly one fixed line (code review round 2, suggestion 5).
        String written = output.getAll().substring(start);
        assertThat(written.split(Pattern.quote(SyntheticSeeder.CLASS_B_REFUSED), -1).length - 1)
                .as("lines holding the fixed refusal")
                .isEqualTo(1);
    }

    /**
     * A non-synthetic row in a seed table refuses the reset before the class B phase. The refusal rolls the seed's one
     * transaction back, so rows still there would not show the order: the statement capture does (no role switch and no
     * class B delete on any connection).
     */
    @Test
    void aNonSyntheticRowInASeedTableRefusesTheResetBeforeTheClassBPhase() {
        long history = syntheticCount(HISTORY_TABLE);
        UUID real = owner.sql("SELECT id FROM result WHERE is_synthetic ORDER BY id LIMIT 1")
                .query(UUID.class)
                .single();
        owner.sql("UPDATE result SET is_synthetic = false WHERE id = :id")
                .param("id", real)
                .update();
        try {
            assertThatThrownBy(() -> seeder.run(ANCHOR, NOW, true)).isInstanceOf(SeedRefusedException.class);
        } finally {
            owner.sql("UPDATE result SET is_synthetic = true WHERE id = :id")
                    .param("id", real)
                    .update();
        }
        assertThat(syntheticCount(HISTORY_TABLE)).isEqualTo(history);
        // In-case evidence that the capture saw the seed's connection (code review round 1, suggestion 3): its
        // advisory-lock statement, then a rollback on the same backend process.
        Entry lock = observer.entries().stream()
                .filter(entry -> entry.kind() == StatementObserver.Kind.EXECUTE
                        && SEED_LOCK.equals(
                                entry.sql() == null ? null : entry.sql().strip()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("the seed's advisory-lock statement was not captured"));
        assertThat(observer.forBackend(lock.backendPid()))
                .as("a rollback on the seed's connection after its lock")
                .anyMatch(
                        entry -> entry.kind() == StatementObserver.Kind.ROLLBACK && entry.sequence() > lock.sequence());
        assertThat(observer.entries())
                .as("no role switch to the owner on any connection")
                .noneMatch(entry -> entry.sql() != null
                        && SET_OWNER.matcher(entry.sql().strip()).matches());
        assertThat(observer.entries())
                .as("no destructive statement on a class B table on any connection")
                .noneMatch(entry -> entry.sql() != null && isProtectedDestructive(entry.sql()));
        observer.assertNoText(PATIENT_CODE, ACCESSION_NUMBER);
    }

    // ---- the isolated call, the profile rule and the scope ----

    @Test
    void classBResetCallDeletesExactlyTheSyntheticRows() {
        long synthetic = syntheticCount(ORPHAN_TABLE);
        long history = syntheticCount(HISTORY_TABLE);

        Map<String, Long> deleted = ClassBResetCall.run(context);

        assertThat(deleted).containsEntry(HISTORY_TABLE, history).containsEntry(ORPHAN_TABLE, synthetic);
        assertThat(syntheticCount(ORPHAN_TABLE)).isZero();
        assertThat(syntheticCount(HISTORY_TABLE)).isZero();
        assertThat(count("SELECT count(*) FROM " + ORPHAN_TABLE + " WHERE NOT is_synthetic"))
                .isEqualTo(1);
        assertThat(applicationQuery("SELECT current_user")).isEqualTo(TwoAccountDatabase.RUNTIME);
        observer.assertNoText(PATIENT_CODE, ACCESSION_NUMBER);
    }

    @Test
    void inTheDemoProfileTheClassBPhaseIsRefused() {
        MockEnvironment demo = new MockEnvironment();
        // No application starts in demo here: the seeder is built by hand on an environment that names the profile.
        demo.setActiveProfiles(SyntheticSeedRunner.DEMO_PROFILE);
        SyntheticSeeder inDemo = new SyntheticSeeder(
                List.of(),
                context.getBean(SeedJdbc.class),
                context.getBean(PlatformTransactionManager.class),
                context,
                context.getBeanProvider(Clock.class),
                context.getBeanProvider(ClassBList.class),
                demo);
        long orphans = syntheticCount(ORPHAN_TABLE);

        assertThatThrownBy(() -> AccessContextHolder.callInSystemScope(
                        SeedJdbc.SCOPE_REASON,
                        () -> new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
                                .execute(status -> inDemo.classBReset())))
                .isInstanceOf(SeedRefusedException.class)
                .hasMessage(SyntheticSeedRunner.RESET_REFUSED);
        assertThat(syntheticCount(ORPHAN_TABLE)).isEqualTo(orphans);
    }

    /**
     * With no seeded entry (an empty list, as the real one is on this base, or only entries that are not seeded) the
     * phase has nothing to delete: it neither switches to the owner nor needs the grant to (the privacy review of unit
     * M4-C1a, note 4). The seeder is built by hand on the {@code ci} profile with each such list, and runs with the
     * runtime login's grant on the owner revoked.
     */
    @Test
    void withNoSeededEntryThePhaseTakesNoRoleAndNeedsNoGrant() {
        long orphans = syntheticCount(ORPHAN_TABLE);
        JdbcClient superuser = database.superuserJdbc();
        superuser
                .sql("REVOKE " + TwoAccountDatabase.OWNER + " FROM " + TwoAccountDatabase.RUNTIME)
                .update();
        try {
            for (List<ClassB> entries : List.of(List.<ClassB>of(), List.of(new ClassB(ORPHAN_TABLE, false)))) {
                observer.clear();
                DefaultListableBeanFactory lists = new DefaultListableBeanFactory();
                lists.registerSingleton("classBList", new ClassBList(entries));
                MockEnvironment ci = new MockEnvironment();
                ci.setActiveProfiles("ci");
                SyntheticSeeder withList = new SyntheticSeeder(
                        List.of(),
                        context.getBean(SeedJdbc.class),
                        context.getBean(PlatformTransactionManager.class),
                        context,
                        context.getBeanProvider(Clock.class),
                        lists.getBeanProvider(ClassBList.class),
                        ci);

                Map<String, Long> deleted = AccessContextHolder.callInSystemScope(
                        SeedJdbc.SCOPE_REASON,
                        () -> new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
                                .execute(status -> withList.classBReset()));

                assertThat(deleted).as("deleted, with " + entries).isEmpty();
                assertThat(observer.entries())
                        .as("no role switch, with " + entries)
                        .noneMatch(entry -> entry.sql() != null
                                && entry.sql().strip().toUpperCase().startsWith("SET LOCAL ROLE"));
            }
        } finally {
            superuser
                    .sql("GRANT " + TwoAccountDatabase.OWNER + " TO " + TwoAccountDatabase.RUNTIME
                            + " WITH INHERIT FALSE, SET TRUE")
                    .update();
        }
        assertThat(syntheticCount(ORPHAN_TABLE)).isEqualTo(orphans);
        observer.assertNoText(PATIENT_CODE, ACCESSION_NUMBER);
    }

    @Test
    void outsideTheSeedsScopeTheClassBPhaseIsRefusedBySeedJdbc() {
        long orphans = syntheticCount(ORPHAN_TABLE);

        assertThatThrownBy(() -> new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
                        .execute(status -> seeder.classBReset()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Seed SQL runs only in the seed's system scope and transaction.");
        assertThat(syntheticCount(ORPHAN_TABLE)).isEqualTo(orphans);
    }

    // ---- the capture ----

    /**
     * Destructive statements on class A and class B tables only between {@code SET LOCAL ROLE <owner>} and
     * {@code SET LOCAL ROLE NONE} on one connection, and only on class B tables (so never in a component's deletion
     * path, which runs after the pair); inside the pair nothing but those deletes and reads; exactly one pair; no
     * patient code or accession number anywhere in the capture.
     */
    private static void assertTheCapture() {
        assertThat(captureRule(observer.entries(), protectedTables()))
                .as("exactly one role pair")
                .isEqualTo(1);
        observer.assertNoText(PATIENT_CODE, ACCESSION_NUMBER);
    }

    /**
     * The capture's rule over {@code entries}; returns the number of role pairs. Executions and batches are read
     * (code review round 1, suggestion 2): {@code EXECUTE}, {@code BATCH_ADD} and {@code BATCH_EXECUTE}, a destructive
     * {@code BATCH_ADD} exactly like an {@code EXECUTE}. Only {@code PREPARE} is skipped (its {@code EXECUTE} repeats
     * the text), and entries with no text (transaction ends, a plain batch's execution).
     */
    static int captureRule(List<Entry> entries, Set<String> protectedTables) {
        boolean inside = false;
        int pairs = 0;
        int insidePid = -1;
        for (Entry entry : entries) {
            if (!READ_KINDS.contains(entry.kind()) || entry.sql() == null) {
                continue;
            }
            String sql = entry.sql().strip();
            if (SET_OWNER.matcher(sql).matches()) {
                assertThat(inside).as("no nested role switch").isFalse();
                inside = true;
                insidePid = entry.backendPid();
                pairs++;
            } else if (SET_NONE.matcher(sql).matches()) {
                assertThat(inside).as("SET LOCAL ROLE NONE closes an open pair").isTrue();
                inside = false;
            } else if (isProtectedDestructive(sql, protectedTables)) {
                assertThat(inside)
                        .as("a destructive statement on an append-only table outside the role pair (" + entry.kind()
                                + ")")
                        .isTrue();
                assertThat(entry.backendPid()).isEqualTo(insidePid);
                assertThat(AppendOnlyTables.CLASS_A).doesNotContain(targetOf(sql));
            } else if (inside) {
                assertThat(sql.toLowerCase())
                        .as("inside the pair only class B deletes and reads (" + entry.kind() + ")")
                        .startsWith("select");
            }
        }
        assertThat(inside).as("the pair was closed").isFalse();
        return pairs;
    }

    /**
     * The rule reads batches (suggestion 2): a class B delete sent as a batch outside the role pair is refused, and the
     * same inside the pair is accepted. Entries built by hand; no database.
     */
    @Test
    void theCaptureRuleReadsBatchedStatements() {
        Set<String> protectedTables = Set.of(ORPHAN_TABLE);
        String delete = "DELETE FROM public." + ORPHAN_TABLE + " WHERE is_synthetic";
        List<Entry> outside = List.of(
                new Entry(1, 7, delete, StatementObserver.Kind.PREPARE, 0),
                new Entry(2, 7, delete, StatementObserver.Kind.BATCH_ADD, 0),
                new Entry(3, 7, delete, StatementObserver.Kind.BATCH_EXECUTE, 0));
        assertThatThrownBy(() -> captureRule(outside, protectedTables))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("outside the role pair (BATCH_ADD)");
        List<Entry> inside = List.of(
                new Entry(1, 7, "SET LOCAL ROLE labplatform_owner", StatementObserver.Kind.EXECUTE, 0),
                new Entry(2, 7, delete, StatementObserver.Kind.BATCH_ADD, 0),
                new Entry(3, 7, delete, StatementObserver.Kind.BATCH_EXECUTE, 0),
                new Entry(4, 7, "SET LOCAL ROLE NONE", StatementObserver.Kind.EXECUTE, 0));
        assertThat(captureRule(inside, protectedTables)).isEqualTo(1);
    }

    private static boolean isProtectedDestructive(String sql) {
        return isProtectedDestructive(sql, protectedTables());
    }

    private static boolean isProtectedDestructive(String sql, Set<String> protectedTables) {
        String strip = sql.strip();
        return DESTRUCTIVE.matcher(strip).matches() && protectedTables.contains(targetOf(strip));
    }

    /** The table a DELETE, UPDATE or TRUNCATE names, without its schema. */
    private static String targetOf(String sql) {
        String[] words = sql.strip().replaceAll("\\s+", " ").split(" ");
        int i = 1;
        if (words.length > 1 && (words[1].equalsIgnoreCase("FROM") || words[1].equalsIgnoreCase("TABLE"))) {
            i = 2;
        }
        String table = words.length > i ? words[i].toLowerCase() : "";
        return table.contains(".") ? table.substring(table.indexOf('.') + 1) : table;
    }

    private static Set<String> protectedTables() {
        Set<String> tables = new HashSet<>(AppendOnlyTables.CLASS_A);
        context.getBean(ClassBList.class).entries().forEach(entry -> tables.add(entry.table()));
        return tables;
    }

    // ---- helpers ----

    private static List<ClassB> seededEntries() {
        return context.getBean(ClassBList.class).entries().stream()
                .filter(ClassB::seeded)
                .toList();
    }

    private static Map<String, Long> syntheticCounts(List<ClassB> entries) {
        Map<String, Long> counts = new LinkedHashMap<>();
        entries.forEach(entry -> counts.put(entry.table(), syntheticCount(entry.table())));
        return counts;
    }

    /** The primary keys of each entry's synthetic rows, as row texts of the columns {@code pg_index} names. */
    private static Map<String, Set<String>> syntheticKeys(List<ClassB> entries) {
        Map<String, Set<String>> keys = new LinkedHashMap<>();
        for (ClassB entry : entries) {
            keys.put(
                    entry.table(),
                    new HashSet<>(owner.sql("SELECT ROW(" + String.join(", ", primaryKey(entry.table()))
                                    + ")::text FROM public." + entry.table() + " WHERE is_synthetic")
                            .query(String.class)
                            .list()));
        }
        return keys;
    }

    /** The primary keys of every row of {@code table} now, as row texts. */
    private static List<String> allKeys(String table) {
        return owner.sql("SELECT ROW(" + String.join(", ", primaryKey(table)) + ")::text FROM public." + table)
                .query(String.class)
                .list();
    }

    /** The primary-key columns of {@code table}, quoted, in key order, read from {@code pg_index} (never assumed). */
    static List<String> primaryKey(String table) {
        List<String> columns =
                owner.sql("""
                        SELECT quote_ident(a.attname)
                          FROM pg_index i
                         CROSS JOIN LATERAL unnest(i.indkey::int2[]) WITH ORDINALITY AS k(attnum, position)
                          JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = k.attnum
                         WHERE i.indrelid = to_regclass(:t) AND i.indisprimary
                         ORDER BY k.position
                        """).param("t", "public." + table).query(String.class).list();
        assertThat(columns).as("the primary key of " + table).isNotEmpty();
        return columns;
    }

    /** One foreign key of a class B table: its parent and the paired columns, quoted, read from {@code pg_constraint}. */
    record ForeignKey(String name, String parent, List<String> columns, List<String> parentColumns) {

        /** The join of the entry's rows {@code c} to the parent's rows {@code p} on this key. */
        String on() {
            List<String> pairs = new ArrayList<>();
            for (int i = 0; i < columns.size(); i++) {
                pairs.add("p." + parentColumns.get(i) + " = c." + columns.get(i));
            }
            return String.join(" AND ", pairs);
        }

        String parentKeyText() {
            return "ROW("
                    + String.join(
                            ", ",
                            parentColumns.stream().map(column -> "p." + column).toList()) + ")::text";
        }
    }

    /**
     * The foreign keys {@code table} holds. The parent is carried as its schema-qualified name from
     * {@code confrelid} (code review round 2, suggestion 3), and a parent outside {@code public} fails here rather than
     * being skipped or read from a same-named table.
     */
    static List<ForeignKey> foreignKeys(String table) {
        List<String> outside =
                owner.sql("""
                        SELECT k.conname FROM pg_constraint k JOIN pg_class p ON p.oid = k.confrelid
                         WHERE k.contype = 'f' AND k.conrelid = to_regclass(:t)
                           AND p.relnamespace <> 'public'::regnamespace
                        """).param("t", "public." + table).query(String.class).list();
        assertThat(outside)
                .as("foreign keys of " + table + " to a parent outside public")
                .isEmpty();
        return owner.sql("""
                        SELECT k.conname, quote_ident(n.nspname) || '.' || quote_ident(p.relname),
                               (SELECT string_agg(quote_ident(a.attname), ',' ORDER BY u.position)
                                  FROM unnest(k.conkey) WITH ORDINALITY AS u(attnum, position)
                                  JOIN pg_attribute a ON a.attrelid = k.conrelid AND a.attnum = u.attnum),
                               (SELECT string_agg(quote_ident(a.attname), ',' ORDER BY u.position)
                                  FROM unnest(k.confkey) WITH ORDINALITY AS u(attnum, position)
                                  JOIN pg_attribute a ON a.attrelid = k.confrelid AND a.attnum = u.attnum)
                          FROM pg_constraint k JOIN pg_class p ON p.oid = k.confrelid
                          JOIN pg_namespace n ON n.oid = p.relnamespace
                         WHERE k.contype = 'f' AND k.conrelid = to_regclass(:t)
                         ORDER BY k.conname
                        """)
                .param("t", "public." + table)
                .query((rows, number) -> new ForeignKey(
                        rows.getString(1),
                        rows.getString(2),
                        List.of(rows.getString(3).split(",")),
                        List.of(rows.getString(4).split(","))))
                .list();
    }

    /**
     * Whether {@code qualifiedTable} (schema-qualified, as {@link #foreignKeys} gives it) carries the seed's
     * {@code is_synthetic} flag (reference data does not). A name that resolves to no table fails, never "no flag".
     */
    private static boolean hasSyntheticFlag(String qualifiedTable) {
        assertThat(owner.sql("SELECT to_regclass(:t) IS NOT NULL")
                        .param("t", qualifiedTable)
                        .query(Boolean.class)
                        .single())
                .as("the parent " + qualifiedTable + " resolves")
                .isTrue();
        return owner.sql("""
                        SELECT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid = to_regclass(:t)
                                        AND attname = 'is_synthetic' AND NOT attisdropped)
                        """).param("t", qualifiedTable).query(Boolean.class).single();
    }

    /** What the check on real entries reads before a reset: non-synthetic counts, and each parent's synthetic keys. */
    record BeforeReset(Map<String, Long> nonSynthetic, Map<String, Set<String>> parentKeys) {}

    private static BeforeReset beforeReset(List<ClassB> seeded) {
        Map<String, Long> nonSynthetic = new LinkedHashMap<>();
        Map<String, Set<String>> parentKeys = new HashMap<>();
        for (ClassB entry : seeded) {
            nonSynthetic.put(
                    entry.table(), count("SELECT count(*) FROM public." + entry.table() + " WHERE NOT is_synthetic"));
            for (ForeignKey key : foreignKeys(entry.table())) {
                if (hasSyntheticFlag(key.parent())) {
                    parentKeys.put(
                            key.name(),
                            new HashSet<>(owner.sql("SELECT " + key.parentKeyText() + " FROM " + key.parent()
                                            + " p WHERE p.is_synthetic")
                                    .query(String.class)
                                    .list()));
                }
            }
        }
        return new BeforeReset(nonSynthetic, parentKeys);
    }

    /**
     * Plan 5d (d) part 5, the bullet on real entries (code review round 1, finding 1), over the injected list so that
     * it needs no change when a real table is added: for every seeded entry, after the completed reset, its rows that
     * are not synthetic are exactly as many as before (only a planted one survives), and through each of its foreign
     * keys to a table the seed writes (one with {@code is_synthetic}; reference data such as {@code department} is
     * not written by the seed and is skipped), every parent its rows point at is synthetic and none is a parent row
     * from before the reset.
     *
     * @return per foreign key checked, the number of the entry's rows joined to a parent (for non-vacuity)
     */
    private static Map<String, Long> assertRealEntriesAfterReset(List<ClassB> seeded, BeforeReset before) {
        Map<String, Long> checked = new LinkedHashMap<>();
        for (ClassB entry : seeded) {
            assertThat(count("SELECT count(*) FROM public." + entry.table() + " WHERE NOT is_synthetic"))
                    .as("rows of " + entry.table() + " that are not synthetic, against before the reset")
                    .isEqualTo(before.nonSynthetic().get(entry.table()));
            for (ForeignKey key : foreignKeys(entry.table())) {
                if (!before.parentKeys().containsKey(key.name())) {
                    continue;
                }
                String join = " FROM public." + entry.table() + " c JOIN " + key.parent() + " p ON " + key.on();
                assertThat(count("SELECT count(*)" + join + " WHERE NOT p.is_synthetic"))
                        .as("rows of " + entry.table() + " pointing at a parent that is not synthetic (" + key.name()
                                + ")")
                        .isZero();
                List<String> parents = owner.sql("SELECT " + key.parentKeyText() + join)
                        .query(String.class)
                        .list();
                var earlier = before.parentKeys().get(key.name());
                if (!earlier.isEmpty()) {
                    // With no parent row before the reset (stage 5's import_write, S5.9a: the seed writes no load),
                    // there is nothing an old row could point at; the non-synthetic check above still ran.
                    assertThat(parents)
                            .as("rows of " + entry.table() + " pointing at a parent from before the reset ("
                                    + key.name() + ")")
                            .doesNotContainAnyElementsOf(earlier);
                }
                checked.put(key.name(), (long) parents.size());
            }
        }
        return checked;
    }

    private static long syntheticCount(String table) {
        return count("SELECT count(*) FROM public." + table + " WHERE is_synthetic");
    }

    private static long count(String sql) {
        return owner.sql(sql).query(Long.class).single();
    }

    private static int backendPid() {
        return JdbcClient.create(context.getBean(DataSource.class))
                .sql("SELECT pg_backend_pid()")
                .query(Integer.class)
                .single();
    }

    private static String applicationQuery(String sql) {
        return JdbcClient.create(context.getBean(DataSource.class))
                .sql(sql)
                .query(String.class)
                .single();
    }

    /** What the probe inside the role pair saw. */
    record Probe(String currentUser, Map<String, Long> synthetic) {}

    /** The injected class B list, the probe's hook and the component that fails on request. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {

        static final String FAILURE = "Planted failure after the components' deletes.";
        static final AtomicBoolean FAIL_AFTER_DELETES = new AtomicBoolean();
        static final AtomicReference<Function<JdbcClient, Map<String, Long>>> PROBE = new AtomicReference<>();
        static final AtomicReference<Probe> LAST = new AtomicReference<>();

        /** {@code classB()} followed by the three fixtures, never the fixtures alone. */
        @Bean
        ClassBList fixtureClassBList() {
            List<ClassB> entries = new ArrayList<>(AppendOnlyTables.classB().entries());
            entries.add(new ClassB(HISTORY_TABLE, true));
            entries.add(new ClassB(ORPHAN_TABLE, true));
            entries.add(new ClassB(LINKED_TABLE, true));
            return new ClassBList(entries);
        }

        /**
         * Deletes the synthetic parents of {@code fixture_linked_entry} on a reset (after the class B phase cleared the
         * linked rows) and seeds two new parents with one linked row each, as a stage's component would reseed a real
         * class B table and its parents. A no-op while the fixture tables do not exist (the start's own seed runs
         * before they are created).
         */
        @Bean
        @Order(20)
        static SeedComponent linkedReseeder(ObjectProvider<JdbcClient> jdbc) {
            return new SeedComponent() {
                @Override
                public String name() {
                    return "fixture-linked";
                }

                @Override
                public Map<String, Long> counts() {
                    if (!fixturesExist(jdbc.getObject())) {
                        return Map.of("linked", 0L);
                    }
                    return Map.of(
                            "linked",
                            jdbc.getObject()
                                    .sql("SELECT count(*) FROM public." + LINKED_TABLE + " WHERE is_synthetic")
                                    .query(Long.class)
                                    .single());
                }

                @Override
                public Map<String, Long> seed(SeedContext seedContext) {
                    JdbcClient client = jdbc.getObject();
                    if (!fixturesExist(client)) {
                        return Map.of();
                    }
                    for (int i = 0; i < 2; i++) {
                        UUID parent = UUID.randomUUID();
                        client.sql("INSERT INTO public." + PARENT_TABLE
                                        + " (parent_key, is_synthetic) VALUES (:k, true)")
                                .param("k", parent)
                                .update();
                        client.sql("INSERT INTO public." + LINKED_TABLE
                                        + " (link_key, parent_key, is_synthetic) VALUES (:k, :p, true)")
                                .param("k", UUID.randomUUID())
                                .param("p", parent)
                                .update();
                    }
                    return Map.of("parents", 2L, "linked", 2L);
                }

                @Override
                public Map<String, Long> deleteSynthetic() {
                    JdbcClient client = jdbc.getObject();
                    if (!fixturesExist(client)) {
                        return Map.of();
                    }
                    return Map.of(
                            "parents", (long) client.sql("DELETE FROM public." + PARENT_TABLE + " WHERE is_synthetic")
                                    .update());
                }
            };
        }

        private static boolean fixturesExist(JdbcClient client) {
            return client.sql("SELECT to_regclass('public." + LINKED_TABLE + "') IS NOT NULL")
                    .query(Boolean.class)
                    .single();
        }

        /** Seeded first and reset last (the lowest order); fails on request, after every other component deleted. */
        @Bean
        @Order(10)
        SeedComponent failureProbe() {
            return new SeedComponent() {
                @Override
                public String name() {
                    return "failure-probe";
                }

                @Override
                public Map<String, Long> counts() {
                    return Map.of("probes", 1L);
                }

                @Override
                public Map<String, Long> seed(SeedContext seedContext) {
                    return Map.of();
                }

                @Override
                public Map<String, Long> deleteSynthetic() {
                    if (FAIL_AFTER_DELETES.get()) {
                        throw new IllegalStateException(FAILURE);
                    }
                    return Map.of();
                }
            };
        }

        /** Gives the seeder its probe: inside the role pair it reads {@code current_user} and the synthetic counts. */
        @Bean
        static BeanPostProcessor classBProbeInstaller(ObjectProvider<JdbcClient> jdbc) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (bean instanceof SyntheticSeeder target) {
                        target.classBPhaseHook(() -> {
                            Function<JdbcClient, Map<String, Long>> probe = PROBE.get();
                            if (probe != null) {
                                JdbcClient client = jdbc.getObject();
                                LAST.set(new Probe(
                                        client.sql("SELECT current_user")
                                                .query(String.class)
                                                .single(),
                                        probe.apply(client)));
                            }
                        });
                    }
                    return bean;
                }
            };
        }
    }
}
