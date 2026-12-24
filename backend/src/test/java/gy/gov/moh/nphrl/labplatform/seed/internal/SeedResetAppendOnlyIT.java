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
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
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
 * <p>The injected class B list is {@link AppendOnlyTables#classB()} followed by two test-only {@code seeded} tables,
 * never the fixtures alone: {@code fixture_history_entry}, with a {@code RESTRICT} foreign key to {@code result} and
 * synthetic rows on seeded results, and {@code fixture_orphan_entry}, with no foreign key (a history row whose record
 * was deleted earlier, found by its own flag), which also holds one non-synthetic row. Every assertion over the list
 * runs over all its seeded entries, real ones included (none on this base).
 *
 * <p>No database statement log is used (it would hold bound values); the capture holds statement texts only, and every
 * case that captures checks that it holds no patient code or accession number.
 */
class SeedResetAppendOnlyIT {

    private static final LocalDate ANCHOR = LocalDate.of(2026, 11, 16);
    private static final Instant NOW = Instant.parse("2026-11-17T04:00:00Z");

    private static final String HISTORY_TABLE = "fixture_history_entry";
    private static final String ORPHAN_TABLE = "fixture_orphan_entry";

    /** The seed's formats, searched without their anchors (as {@code ClinicalSeedIT} pins them). */
    private static final Pattern PATIENT_CODE = Pattern.compile("P-[2-9A-HJKMNP-Z]{6}");

    private static final Pattern ACCESSION_NUMBER = Pattern.compile("NPHRL-[0-9]{6}-[0-9]{4}");
    private static final Pattern DESTRUCTIVE = Pattern.compile("(?is)^\\s*(DELETE|UPDATE|TRUNCATE)\\b.*");
    private static final Pattern SET_OWNER = Pattern.compile("(?i)^SET LOCAL ROLE (?!NONE$)\\S+$");
    private static final Pattern SET_NONE = Pattern.compile("(?i)^SET LOCAL ROLE NONE$");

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
        for (String table : List.of(HISTORY_TABLE, ORPHAN_TABLE)) {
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
        owner.sql("INSERT INTO " + HISTORY_TABLE + " (id, result_id, is_synthetic)"
                        + " SELECT gen_random_uuid(), id, true FROM result WHERE is_synthetic ORDER BY id LIMIT 5")
                .update();
        owner.sql("INSERT INTO " + ORPHAN_TABLE + " (id, is_synthetic)"
                        + " SELECT gen_random_uuid(), true FROM generate_series(1, 3)")
                .update();
        observer.clear();
    }

    @Test
    void theInjectedListStartsWithTheRealOneInItsOrder() {
        List<ClassB> injected = context.getBean(ClassBList.class).entries();
        List<ClassB> real = AppendOnlyTables.classB().entries();
        assertThat(injected.subList(0, real.size())).isEqualTo(real);
        assertThat(injected.subList(real.size(), injected.size()))
                .extracting(ClassB::table)
                .containsExactly(HISTORY_TABLE, ORPHAN_TABLE);
    }

    // ---- reset and reseed ----

    @Test
    void aResetClearsTheClassBTablesFirstAsTheOwnerAndReseeds() {
        List<ClassB> seeded = seededEntries();
        Map<String, Long> before = syntheticCounts(seeded);
        Map<String, List<UUID>> keysBefore = syntheticKeys(seeded);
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
        assertThat(report.summary())
                .endsWith("; history: deleted " + before.get(HISTORY_TABLE) + " " + HISTORY_TABLE + " rows, "
                        + before.get(ORPHAN_TABLE) + " " + ORPHAN_TABLE + " rows");
        // After the completed reset: the fixtures (nothing reseeds them) hold no synthetic row and keep their other
        // row;
        // in every seeded entry, no row from before the reset is left.
        assertThat(syntheticCount(HISTORY_TABLE)).isZero();
        assertThat(syntheticCount(ORPHAN_TABLE)).isZero();
        assertThat(count("SELECT count(*) FROM " + ORPHAN_TABLE + " WHERE NOT is_synthetic"))
                .isEqualTo(1);
        for (ClassB entry : seeded) {
            for (UUID key : keysBefore.get(entry.table())) {
                assertThat(owner.sql("SELECT count(*) FROM public." + entry.table() + " WHERE id = :id")
                                .param("id", key)
                                .query(Long.class)
                                .single())
                        .as("a row of " + entry.table() + " from before the reset")
                        .isZero();
            }
        }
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
    void theRuntimeLoginWithoutTheSetGrantIsRefusedWithTheFixedLine() {
        long history = syntheticCount(HISTORY_TABLE);
        long orphans = syntheticCount(ORPHAN_TABLE);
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
        observer.assertNoText(PATIENT_CODE, ACCESSION_NUMBER);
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
        boolean inside = false;
        int pairs = 0;
        int insidePid = -1;
        // Executions only: a prepared statement is recorded twice (PREPARE, then EXECUTE with the same text).
        for (Entry entry : observer.entries()) {
            if (entry.kind() != StatementObserver.Kind.EXECUTE) {
                continue;
            }
            String sql = entry.sql() == null ? "" : entry.sql().strip();
            if (SET_OWNER.matcher(sql).matches()) {
                assertThat(inside).as("no nested role switch").isFalse();
                inside = true;
                insidePid = entry.backendPid();
                pairs++;
            } else if (SET_NONE.matcher(sql).matches()) {
                assertThat(inside).as("SET LOCAL ROLE NONE closes an open pair").isTrue();
                inside = false;
            } else if (isProtectedDestructive(sql)) {
                assertThat(inside)
                        .as("a destructive statement on an append-only table outside the role pair")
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
        assertThat(pairs).as("exactly one role pair").isEqualTo(1);
        observer.assertNoText(PATIENT_CODE, ACCESSION_NUMBER);
    }

    private static boolean isProtectedDestructive(String sql) {
        String strip = sql.strip();
        return DESTRUCTIVE.matcher(strip).matches() && protectedTables().contains(targetOf(strip));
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

    private static Map<String, List<UUID>> syntheticKeys(List<ClassB> entries) {
        Map<String, List<UUID>> keys = new LinkedHashMap<>();
        for (ClassB entry : entries) {
            keys.put(
                    entry.table(),
                    owner.sql("SELECT id FROM public." + entry.table() + " WHERE is_synthetic")
                            .query(UUID.class)
                            .list());
        }
        return keys;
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

        /** {@code classB()} followed by the two fixtures, never the fixtures alone. */
        @Bean
        ClassBList fixtureClassBList() {
            List<ClassB> entries = new ArrayList<>(AppendOnlyTables.classB().entries());
            entries.add(new ClassB(HISTORY_TABLE, true));
            entries.add(new ClassB(ORPHAN_TABLE, true));
            return new ClassBList(entries);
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
