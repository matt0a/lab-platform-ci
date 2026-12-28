package gy.gov.moh.nphrl.labplatform.testsupport;

import static gy.gov.moh.nphrl.labplatform.testsupport.TwoAccountDatabase.DEPLOY;
import static gy.gov.moh.nphrl.labplatform.testsupport.TwoAccountDatabase.OWNER;
import static gy.gov.moh.nphrl.labplatform.testsupport.TwoAccountDatabase.RUNTIME;
import static gy.gov.moh.nphrl.labplatform.testsupport.TwoAccountDatabase.RUNTIME_GROUP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.fail;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * {@link TwoAccountDatabase}: the accounts of the shared init script, and the wiring of a Spring context to them
 * (main-application plan, step M4.2c, as changed by Erratum 1, items E2, E4 and E8, rows 8.3, 8.4, 8.6, 8.7, 8.13).
 *
 * <p><strong>The wiring case</strong> runs on a container of this class's own ({@link TwoAccountDatabase#startNew()}
 * in {@code @BeforeAll}), so the shared container never starts here, and it is built so that only the tested context
 * can have migrated, its run witnessed directly:
 *
 * <ul>
 *   <li><b>Witness 1:</b> before the context, the owner sees no {@code flyway_schema_history} and nothing in
 *       {@code public}.
 *   <li><b>Witness 2:</b> the context's Flyway run, recorded by a test-only Flyway {@link Callback} ({@link Recorder}):
 *       0 versioned rows at {@code BEFORE_MIGRATE}; every migration on the class path applied by this run, in order,
 *       each with {@code current_user} = {@value TwoAccountDatabase#OWNER}; {@code migrationsExecuted} = N and no
 *       initial schema version.
 *   <li>Then what the database recorded: {@code installed_by} and the owner of every table, sequence and function; the
 *       context's own {@code current_user} and {@code session_user}. The write time ({@code installed_on}) is
 *       corroboration only: a local timestamp a clock adjustment could reverse.
 * </ul>
 *
 * <p><strong>The guard cases</strong> each build a context with {@link TwoAccountDatabase.Guard} alone (never
 * {@code Install}), and each is refused, by text, before any bean is created: no container starts.
 */
class TwoAccountDatabaseTest {

    private static final Pattern MIGRATION = Pattern.compile("V([1-9][0-9]*)__[a-z0-9_]+\\.sql");

    /** The container's own superuser, which must appear nowhere. */
    private static final String SUPERUSER = "test";

    private static TwoAccountDatabase.Handle handle;

    @BeforeAll
    static void startTheClassesOwnContainer() {
        handle = TwoAccountDatabase.startNew();
    }

    @AfterAll
    static void stopIt() {
        if (handle != null) {
            handle.close();
        }
    }

    // ---- the accounts and the wiring, on the class's own container ----

    @Test
    void aContextOnAFreshContainerMigratesAsTheOwnerAndRunsAsTheRuntimeLogin() throws Exception {
        JdbcClient owner = handle.ownerJdbc();

        // Witness 1: nobody migrated before.
        assertThat(owner.sql("SELECT to_regclass('public.flyway_schema_history') IS NULL")
                        .query(Boolean.class)
                        .single())
                .as("no history table before the context")
                .isTrue();
        assertThat(owner.sql("SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace"
                                + " WHERE n.nspname = 'public'")
                        .query(Long.class)
                        .single())
                .as("no relation or sequence in public before the context")
                .isZero();
        assertThat(owner.sql("SELECT count(*) FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace"
                                + " WHERE n.nspname = 'public'")
                        .query(Long.class)
                        .single())
                .as("no function in public before the context")
                .isZero();
        LocalDateTime before =
                owner.sql("SELECT localtimestamp").query(LocalDateTime.class).single();

        // The accounts, as the script made them (before the context).
        assertTheAccounts(owner);

        List<Integer> versions = migrationVersionsOnTheClassPath();
        int n = versions.size();
        assertThat(n).as("migrations on the class path").isGreaterThan(30);

        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(LabPlatformApplication.class)
                .sources(RecorderConfiguration.class)
                .initializers(handle.contextInitializer())
                .run("--server.port=0", "--labplatform.identity.mode=local")) {
            Recorder recorder = context.getBean(Recorder.class);

            // Witness 2: this context's own Flyway run.
            assertThat(recorder.beforeMigrateUser)
                    .as("BEFORE_MIGRATE current_user")
                    .isEqualTo(OWNER);
            assertThat(recorder.beforeMigrateVersionedRows)
                    .as("versioned rows when this run started")
                    .isZero();
            assertThat(recorder.applied)
                    .as("the migrations this run applied, in order")
                    .extracting(Applied::version)
                    .containsExactlyElementsOf(
                            versions.stream().map(String::valueOf).toList());
            assertThat(recorder.applied)
                    .as("current_user of every migration")
                    .extracting(Applied::currentUser)
                    .containsOnly(OWNER);
            assertThat(recorder.result).as("the migrate result").isNotNull();
            assertThat(recorder.result.migrationsExecuted).isEqualTo(n);
            assertThat(recorder.result.initialSchemaVersion).isNull();
            assertThat(context.getBean(Flyway.class).getConfiguration().getInstalledBy())
                    .as("Flyway records its connection's user")
                    .isNull();

            // What the database recorded.
            assertThat(owner.sql("SELECT count(*) FROM flyway_schema_history WHERE version IS NOT NULL")
                            .query(Long.class)
                            .single())
                    .isEqualTo(n);
            assertThat(owner.sql("SELECT DISTINCT installed_by FROM flyway_schema_history WHERE version IS NOT NULL")
                            .query(String.class)
                            .list())
                    .containsExactly(OWNER);
            assertThat(owner.sql("SELECT DISTINCT c.relowner::regrole::text FROM pg_class c"
                                    + " JOIN pg_namespace n ON n.oid = c.relnamespace"
                                    + " WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p', 'S')")
                            .query(String.class)
                            .list())
                    .as("owners of the tables and sequences in public")
                    .containsExactly(OWNER);
            assertThat(owner.sql("SELECT DISTINCT p.proowner::regrole::text FROM pg_proc p"
                                    + " JOIN pg_namespace n ON n.oid = p.pronamespace WHERE n.nspname = 'public'")
                            .query(String.class)
                            .list())
                    .as("owners of the functions in public")
                    .containsExactly(OWNER);
            JdbcClient application = JdbcClient.create(context.getBean(DataSource.class));
            assertThat(application
                            .sql("SELECT current_user || ' ' || session_user")
                            .query(String.class)
                            .single())
                    .as("the context's own connection")
                    .isEqualTo(RUNTIME + " " + RUNTIME);
            assertThat(List.of(recorder.beforeMigrateUser, OWNER, RUNTIME)).doesNotContain(SUPERUSER);

            // Corroboration only, not proof: the rows were written after the owner's earlier reading.
            assertThat(owner.sql("SELECT count(*) FROM flyway_schema_history"
                                    + " WHERE version IS NOT NULL AND installed_on < :before")
                            .param("before", before)
                            .query(Long.class)
                            .single())
                    .isZero();

            // The SET membership grants no DELETE by inheritance (8.4), after the migrations made the table.
            assertThat(owner.sql("SELECT has_table_privilege(:login, 'public.audit_event', 'DELETE')")
                            .param("login", RUNTIME)
                            .query(Boolean.class)
                            .single())
                    .isFalse();
            assertThat(owner.sql("SELECT pg_has_role(:login, :owner, 'SET')")
                            .param("login", RUNTIME)
                            .param("owner", OWNER)
                            .query(Boolean.class)
                            .single())
                    .as("labplatform_app may SET ROLE to the owner")
                    .isTrue();
            assertThat(ownedBy(owner, RUNTIME))
                    .as("objects owned by labplatform_app")
                    .isZero();
            assertThat(ownedBy(owner, DEPLOY))
                    .as("objects owned by labplatform_app_deploy")
                    .isZero();
        }
    }

    private static void assertTheAccounts(JdbcClient owner) {
        assertThat(owner.sql("SELECT rolname || ' ' || rolsuper || ' ' || rolcanlogin || ' ' || rolcreaterole"
                                + " || ' ' || rolcreatedb FROM pg_roles WHERE rolname IN (:roles)"
                                + " ORDER BY rolname COLLATE \"C\"")
                        .param("roles", List.of(OWNER, RUNTIME_GROUP, RUNTIME, DEPLOY))
                        .query(String.class)
                        .list())
                .containsExactly(
                        RUNTIME + " false true false false",
                        DEPLOY + " false true false false",
                        OWNER + " false true false false",
                        RUNTIME_GROUP + " false false false false");
        // Exactly the script's grants (8.6, 8.7): no row added by role creation.
        assertThat(owner.sql("SELECT r.rolname || ' to ' || m.rolname || ' inherit ' || a.inherit_option"
                                + " || ' set ' || a.set_option || ' admin ' || a.admin_option"
                                + " FROM pg_auth_members a JOIN pg_roles r ON r.oid = a.roleid"
                                + " JOIN pg_roles m ON m.oid = a.member"
                                + " WHERE r.rolname IN (:roles) OR m.rolname IN (:roles)")
                        .param("roles", List.of(OWNER, RUNTIME_GROUP, RUNTIME, DEPLOY))
                        .query(String.class)
                        .list())
                .containsExactlyInAnyOrder(
                        OWNER + " to " + RUNTIME + " inherit false set true admin false",
                        RUNTIME_GROUP + " to " + RUNTIME + " inherit true set true admin false",
                        RUNTIME_GROUP + " to " + DEPLOY + " inherit true set true admin false");
        // TEMPORARY revoked from PUBLIC by the database's owner (E4, 8.13).
        for (String login : List.of(OWNER, RUNTIME, DEPLOY)) {
            assertThat(owner.sql("SELECT has_database_privilege(:login, current_database(), 'TEMPORARY')")
                            .param("login", login)
                            .query(Boolean.class)
                            .single())
                    .as("TEMPORARY for " + login)
                    .isFalse();
        }
        assertThat(owner.sql("SELECT has_schema_privilege(:login, 'public', 'CREATE')")
                        .param("login", OWNER)
                        .query(Boolean.class)
                        .single())
                .isTrue();
        assertThat(owner.sql("SELECT has_schema_privilege(:login, 'public', 'CREATE')")
                        .param("login", RUNTIME)
                        .query(Boolean.class)
                        .single())
                .isFalse();
    }

    /** Relations, functions, types and schemas of the current database owned by {@code role}. */
    private static long ownedBy(JdbcClient jdbc, String role) {
        return jdbc.sql("""
                        SELECT (SELECT count(*) FROM pg_class WHERE relowner = r.oid)
                             + (SELECT count(*) FROM pg_proc WHERE proowner = r.oid)
                             + (SELECT count(*) FROM pg_type WHERE typowner = r.oid)
                             + (SELECT count(*) FROM pg_namespace WHERE nspowner = r.oid)
                          FROM pg_roles r WHERE r.rolname = :role
                        """).param("role", role).query(Long.class).single();
    }

    private static List<Integer> migrationVersionsOnTheClassPath() throws Exception {
        List<Integer> versions = new ArrayList<>();
        for (Resource resource :
                new PathMatchingResourcePatternResolver().getResources("classpath*:db/migration/V*.sql")) {
            Matcher matcher = MIGRATION.matcher(resource.getFilename());
            assertThat(matcher.matches()).as(resource.getFilename()).isTrue();
            versions.add(Integer.parseInt(matcher.group(1)));
        }
        versions.sort(Comparator.naturalOrder());
        return versions;
    }

    // ---- the guard ----

    @Test
    void theGuardRefusesTheSharedTestcontainersConfiguration() {
        assertRefused(TestcontainersConfiguration.class, TwoAccountDatabase.REFUSED_TESTCONTAINERS_CONFIGURATION);
    }

    @Test
    void theGuardRefusesAServiceConnectionContainer() {
        assertRefused(ServiceConnectionContainer.class, TwoAccountDatabase.REFUSED_SERVICE_CONNECTION);
        assertThat(ServiceConnectionContainer.started)
                .as("the case's container method ran")
                .isFalse();
    }

    @Test
    void theGuardRefusesConnectionDetailsOfTheContextsOwn() {
        assertRefused(OwnConnectionDetails.class, TwoAccountDatabase.REFUSED_CONNECTION_DETAILS);
        assertThat(OwnConnectionDetails.started)
                .as("the case's details method ran")
                .isFalse();
    }

    private static void assertRefused(Class<?> caseConfiguration, String message) {
        List<ConfigurableApplicationContext> started = new ArrayList<>();
        Throwable failure = catchThrowable(() -> started.add(new SpringApplicationBuilder(
                        LabPlatformApplication.class, TwoAccountDatabase.Guard.class, caseConfiguration)
                .run("--server.port=0", "--labplatform.identity.mode=local")));
        if (failure == null) {
            started.forEach(ConfigurableApplicationContext::close);
            fail("expected the guard's refusal, the context started");
        }
        assertThat(rootCause(failure)).isInstanceOf(IllegalStateException.class).hasMessage(message);
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause;
    }

    /** A test-only {@code @ServiceConnection} container from the same image and script; refused before it runs. */
    @TestConfiguration(proxyBeanMethods = false)
    static class ServiceConnectionContainer {

        static volatile boolean started;

        @Bean
        @ServiceConnection
        PostgreSQLContainer serviceConnectionContainer() {
            started = true;
            return new PostgreSQLContainer(DockerImageName.parse(TwoAccountDatabase.IMAGE))
                    .withInitScript(TwoAccountDatabase.INIT_SCRIPT);
        }
    }

    /** Test-only connection details that would start such a container and give its superuser; refused first. */
    @TestConfiguration(proxyBeanMethods = false)
    static class OwnConnectionDetails {

        static volatile boolean started;

        @Bean
        JdbcConnectionDetails ownJdbcConnectionDetails() {
            started = true;
            PostgreSQLContainer container = new PostgreSQLContainer(DockerImageName.parse(TwoAccountDatabase.IMAGE))
                    .withInitScript(TwoAccountDatabase.INIT_SCRIPT);
            container.start();
            return new JdbcConnectionDetails() {
                @Override
                public String getUsername() {
                    return container.getUsername();
                }

                @Override
                public String getPassword() {
                    return container.getPassword();
                }

                @Override
                public String getJdbcUrl() {
                    return container.getJdbcUrl();
                }
            };
        }
    }

    // ---- witness 2: the recorder ----

    /** One migration applied by the recorded run. */
    record Applied(String version, String currentUser) {}

    /** Records the context's own Flyway run on its own connections (Erratum 1, E2, witness 2). */
    static final class Recorder implements Callback {

        volatile String beforeMigrateUser;
        volatile long beforeMigrateVersionedRows = -1;
        final List<Applied> applied = Collections.synchronizedList(new ArrayList<>());
        volatile MigrateResult result;

        @Override
        public boolean supports(Event event, Context context) {
            return event == Event.BEFORE_MIGRATE
                    || event == Event.AFTER_EACH_MIGRATE
                    || event == Event.AFTER_MIGRATE_OPERATION_FINISH;
        }

        @Override
        public boolean canHandleInTransaction(Event event, Context context) {
            return true;
        }

        @Override
        public void handle(Event event, Context context) {
            try {
                switch (event) {
                    case BEFORE_MIGRATE -> {
                        beforeMigrateUser = currentUser(context.getConnection());
                        beforeMigrateVersionedRows = versionedRows(context.getConnection());
                    }
                    case AFTER_EACH_MIGRATE ->
                        applied.add(new Applied(
                                context.getMigrationInfo().getVersion().getVersion(),
                                currentUser(context.getConnection())));
                    case AFTER_MIGRATE_OPERATION_FINISH -> result = (MigrateResult) context.getOperationResult();
                    default -> {}
                }
            } catch (Exception e) {
                throw new IllegalStateException("The recorder could not read its connection", e);
            }
        }

        @Override
        public String getCallbackName() {
            return "two-account-recorder";
        }

        private static String currentUser(Connection connection) throws Exception {
            try (Statement statement = connection.createStatement();
                    ResultSet rows = statement.executeQuery("SELECT current_user")) {
                rows.next();
                return rows.getString(1);
            }
        }

        /** The versioned rows already in the history; 0 while Flyway has not yet created it. */
        private static long versionedRows(Connection connection) throws Exception {
            if (!historyExists(connection)) {
                return 0;
            }
            try (Statement statement = connection.createStatement();
                    ResultSet rows = statement.executeQuery(
                            "SELECT count(*) FROM flyway_schema_history WHERE version IS NOT NULL")) {
                rows.next();
                return rows.getLong(1);
            }
        }

        private static boolean historyExists(Connection connection) throws Exception {
            try (Statement statement = connection.createStatement();
                    ResultSet rows =
                            statement.executeQuery("SELECT to_regclass('flyway_schema_history') IS NOT NULL")) {
                rows.next();
                return rows.getBoolean(1);
            }
        }
    }

    /** Gives the wiring case's context its recorder (Spring Boot hands every {@code Callback} bean to Flyway). */
    @TestConfiguration(proxyBeanMethods = false)
    static class RecorderConfiguration {

        @Bean
        Recorder twoAccountRecorder() {
            return new Recorder();
        }
    }
}
