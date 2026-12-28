package gy.gov.moh.nphrl.labplatform.shared.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.MigrationVersions;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * {@code labplatform.db.app-role} reaches the migrations only checked (main-application plan M4.2; the privacy review
 * of unit M4-C1a, notes 2 and 3). Flyway pastes the placeholder {@code app_role} into the audit log's migration as raw
 * text inside a string literal, so a value with a quote would break out of it and run as the migration account before
 * the migration's own check. {@link DatabaseAccountsConfiguration} gives Flyway the value of the checked
 * {@link DatabaseAccountsProperties} through a customizer, so a refused value stops the start before any migration
 * statement runs, with lazy initialisation too; and the migration refuses {@code public}, {@code none} and
 * {@code pg_} names again, as a second layer.
 *
 * <p>A PostgreSQL 17 container of this class's own; each case migrates a database of its own, created empty, as the
 * container's superuser (one account, as in {@code dev}), with the group role {@value #GROUP} present.
 */
class AppRoleBeforeFlywayIT {

    private static final String GROUP = "labplatform_runtime";

    /** A value that leaves the migration's string literal if it is pasted in unchecked. */
    private static final String QUOTED = "x'y";

    private static final AtomicInteger DATABASES = new AtomicInteger();

    /** The migration's fixed refusal of an app_role that names the migrating account or an owner it would strip. */
    private static final String MIGRATING_ACCOUNT_REFUSED =
            "app_role names the account that runs the migration, or owns the schema or the audit tables";

    private static PostgreSQLContainer container;

    @BeforeAll
    static void start() {
        container = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
                .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");
        container.start();
        superuser("test").sql("CREATE ROLE " + GROUP + " NOLOGIN").update();
    }

    @AfterAll
    static void stop() {
        container.stop();
    }

    /** Not vacuous: the same wiring with a plain role name migrates, and the group holds the migration's grants. */
    @Test
    void aPlainRoleNameMigratesAndIsGrantedTo() {
        String database = newDatabase();
        runner(database, GROUP).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(Flyway.class).getConfiguration().getPlaceholders())
                    .containsEntry(DatabaseAccountsConfiguration.APP_ROLE_PLACEHOLDER, GROUP);
        });
        assertThat(superuser(database)
                        .sql("SELECT has_table_privilege(?, 'public.audit_event', 'INSERT')")
                        .param(GROUP)
                        .query(Boolean.class)
                        .single())
                .isTrue();
    }

    /**
     * The counted view of stage 7's migration A4 (step M7.5; unit M7-U2a's review, round 1: code suggestion 6, privacy
     * note 1): through the default privileges the group holds SELECT on it and can read it; and the view checks the
     * reader's own rights on its tables ({@code security_invoker}), so once SELECT on {@code ast_result} is taken from
     * the group, reading the view as the group is refused instead of answered with the owner's rights.
     */
    @Test
    void theGroupReadsTheCountedViewWithItsOwnRightsOnItsTables() throws SQLException {
        String database = newDatabase();
        runner(database, GROUP).run(context -> assertThat(context).hasNotFailed());
        JdbcClient owner = superuser(database);

        assertThat(owner.sql("SELECT has_table_privilege(?, 'public.ast_counted_result', 'SELECT')")
                        .param(GROUP)
                        .query(Boolean.class)
                        .single())
                .as("the group holds SELECT on the view")
                .isTrue();
        assertThat(countedResultsAsTheGroup(database))
                .as("the group can read the view (no letter in this database)")
                .isZero();

        owner.sql("REVOKE SELECT ON ast_result FROM " + GROUP).update();

        assertThatThrownBy(() -> countedResultsAsTheGroup(database))
                .as("the view gives no more than the reader's own rights on its tables")
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("permission denied for table ast_result");
    }

    @Test
    void aValueWithAQuoteIsRefusedBeforeAnyMigrationStatementRuns() {
        String database = newDatabase();
        runner(database, QUOTED).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().hasMessage(DatabaseAccountsProperties.INVALID_APP_ROLE);
        });
        assertNothingMigrated(database);
    }

    /**
     * The same when a bean created before the settings needs the database first, as the application's JPA and JDBC
     * beans can: the order of bean creation does not decide it. (In the case above the settings happen to be created
     * before the migration; with no customizer that order alone would refuse the value, and this case would not.)
     */
    @Test
    void aValueWithAQuoteIsRefusedEvenWhenABeanNeedsTheDatabaseBeforeTheSettingsAreCreated() {
        String database = newDatabase();
        runner(database, QUOTED, EarlyDatabaseUser.class).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().hasMessage(DatabaseAccountsProperties.INVALID_APP_ROLE);
        });
        assertNothingMigrated(database);
    }

    /**
     * Under lazy initialisation the properties are created only on demand; the customizer is that demand when the
     * migration is built, so the refusal still comes first. Nothing else in this context asks for Flyway, so the case
     * asks for the migration's initialiser itself, as the application's first use of the database does.
     */
    @Test
    void underLazyInitialisationTheValueIsStillRefusedBeforeAnyMigrationStatementRuns() {
        String database = newDatabase();
        runner(database, QUOTED)
                .withInitializer(context ->
                        context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor()))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    Throwable refused = catchThrowable(() -> context.getBean(FlywayMigrationInitializer.class));
                    assertThat(refused).rootCause().hasMessage(DatabaseAccountsProperties.INVALID_APP_ROLE);
                });
        assertNothingMigrated(database);
    }

    /** Whatever {@code spring.flyway.placeholders.app_role} holds, the migration gets the checked setting. */
    @Test
    void thePlaceholderSetDirectlyIsReplacedByTheCheckedSetting() {
        String database = newDatabase();
        runner(database, "")
                .withPropertyValues(
                        "spring.flyway.placeholders[app_role]=" + QUOTED, "spring.flyway.placeholders.other=kept")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(Flyway.class).getConfiguration().getPlaceholders())
                            .containsEntry(DatabaseAccountsConfiguration.APP_ROLE_PLACEHOLDER, "")
                            .containsEntry("other", "kept");
                });
        assertThat(superuser(database)
                        .sql("SELECT has_table_privilege(?, 'public.audit_event', 'SELECT')")
                        .param(GROUP)
                        .query(Boolean.class)
                        .single())
                .as("one account: nothing granted")
                .isFalse();
    }

    /**
     * A placeholder key that differs from {@code app_role} only in letter case would win over the checked value in
     * Flyway (round 2, finding 2: which of the two wins depends on a hash order, {@code app_ROLE} would and
     * {@code APP_ROLE} would happen not to), so each form is refused before any migration statement runs, with a
     * plain role name set.
     */
    @ParameterizedTest
    @ValueSource(strings = {"app_ROLE", "APP_ROLE", "App_Role"})
    void aPlaceholderKeyDifferingOnlyInCaseIsRefusedBeforeAnyMigrationStatementRuns(String variant) {
        String database = newDatabase();
        runner(database, GROUP)
                .withPropertyValues("spring.flyway.placeholders[" + variant + "]=" + QUOTED)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .rootCause()
                            .hasMessage(DatabaseAccountsConfiguration.CASE_VARIANT_REFUSED);
                });
        assertNothingMigrated(database);
    }

    /**
     * Round 3, note 2: a configured key named like Flyway's own {@code flyway:defaultSchema} meets it in the same
     * case-blind map and could supply the schema name pasted into the migration; refused before any statement runs.
     */
    @Test
    void aPlaceholderKeyNamedLikeAFlywayBuiltInIsRefusedBeforeAnyMigrationStatementRuns() {
        String database = newDatabase();
        runner(database, GROUP)
                .withPropertyValues("spring.flyway.placeholders[FLYWAY:DEFAULTSCHEMA]=" + QUOTED)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .rootCause()
                            .hasMessage(DatabaseAccountsConfiguration.BUILT_IN_KEY_REFUSED);
                });
        assertNothingMigrated(database);
    }

    /** Round 3, note 2: another placeholder syntax is refused before any statement runs. */
    @Test
    void anotherPlaceholderSeparatorIsRefusedBeforeAnyMigrationStatementRuns() {
        String database = newDatabase();
        runner(database, GROUP)
                .withPropertyValues("spring.flyway.placeholder-separator=.")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .rootCause()
                            .hasMessage(DatabaseAccountsConfiguration.PLACEHOLDER_SYNTAX_REFUSED);
                });
        assertNothingMigrated(database);
    }

    /** {@code ${flyway:defaultSchema}} is pasted into the migration as text too: a schema that is not plain is refused. */
    @Test
    void aDefaultSchemaThatIsNotAPlainNameIsRefusedBeforeAnyMigrationStatementRuns() {
        String database = newDatabase();
        runner(database, GROUP)
                .withPropertyValues("spring.flyway.default-schema=" + QUOTED)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .rootCause()
                            .hasMessage(DatabaseAccountsConfiguration.SCHEMA_REFUSED);
                });
        assertNothingMigrated(database);
        assertThat(superuser(database)
                        .sql("SELECT count(*) FROM pg_namespace WHERE nspname = ?")
                        .param(QUOTED)
                        .query(Long.class)
                        .single())
                .as("no schema created")
                .isZero();
    }

    /**
     * The second layer: the migration itself, given a name the Java check refuses ({@code public}, {@code none}, a
     * {@code pg_} name; Flyway built by hand, so the check is bypassed), refuses it, and nothing is granted to anyone.
     */
    @ParameterizedTest
    @ValueSource(strings = {"public", "none", "pg_monitor"})
    void theMigrationRefusesPublicNoneAndPredefinedNames(String role) {
        String database = newDatabase();
        Throwable refused = catchThrowable(() -> Flyway.configure()
                .dataSource(url(database), container.getUsername(), container.getPassword())
                .locations("classpath:db/migration")
                .placeholders(Map.of(DatabaseAccountsConfiguration.APP_ROLE_PLACEHOLDER, role))
                .outputQueryResults(false)
                .load()
                .migrate());
        assertThat(refused).hasStackTraceContaining("app_role is not a valid role name");
        JdbcClient jdbc = superuser(database);
        assertThat(jdbc.sql("SELECT to_regclass('public.audit_read_action') IS NULL")
                        .query(Boolean.class)
                        .single())
                .as("the audit log's migration rolled back")
                .isTrue();
        assertThat(grantsToPublic(jdbc)).as("tables PUBLIC holds a right on").isZero();
    }

    /**
     * The migration refuses {@code app_role} naming the account that runs it (code review round 2, suggestion 11): its
     * revokes would take the owner's own rights on the audit tables. The audit log's migration rolls back whole (no
     * table, no trigger function, no purge function), and the error names no role.
     */
    @Test
    void theMigrationRefusesAnAppRoleThatNamesTheMigratingAccount() {
        String database = newDatabase();
        String migrating = container.getUsername();
        Throwable refused = catchThrowable(() -> Flyway.configure()
                .dataSource(url(database), migrating, container.getPassword())
                .locations("classpath:db/migration")
                .placeholders(Map.of(DatabaseAccountsConfiguration.APP_ROLE_PLACEHOLDER, migrating))
                .outputQueryResults(false)
                .load()
                .migrate());
        assertThat(refused).hasStackTraceContaining(MIGRATING_ACCOUNT_REFUSED);
        StringBuilder messages = new StringBuilder();
        for (Throwable cause = refused; cause != null; cause = cause.getCause()) {
            messages.append(cause.getMessage()).append('\n');
        }
        assertThat(messages.toString().lines().filter(line -> line.contains(MIGRATING_ACCOUNT_REFUSED)))
                .as("the refusal's lines name no role")
                .isNotEmpty()
                .noneMatch(line -> line.contains(migrating));
        JdbcClient jdbc = superuser(database);
        assertThat(jdbc.sql("""
                        SELECT to_regclass('public.audit_read_action') IS NULL
                           AND to_regprocedure('public.labplatform_refuse_change()') IS NULL
                           AND to_regprocedure('public.labplatform_audit_purge(text, timestamptz, uuid, uuid)') IS NULL
                        """).query(Boolean.class).single())
                .as("the audit log's migration rolled back whole")
                .isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM pg_trigger WHERE tgrelid = 'public.audit_event'::regclass"
                                + " AND NOT tgisinternal")
                        .query(Long.class)
                        .single())
                .as("no trigger left on audit_event")
                .isZero();
    }

    /**
     * The schema-owner clause alone (confirm reading of code review round 2, suggestion 2): the migrations run as the
     * superuser into a schema owned by a separate named role, and {@code app_role} names that role.
     */
    @Test
    void theMigrationRefusesAnAppRoleThatNamesTheSchemasOwner() {
        String database = newDatabase();
        JdbcClient jdbc = superuser(database);
        jdbc.sql("CREATE ROLE app_schema_owner NOLOGIN").update();
        jdbc.sql("CREATE SCHEMA app_owned AUTHORIZATION app_schema_owner").update();
        Throwable refused = catchThrowable(() -> Flyway.configure()
                .dataSource(url(database), container.getUsername(), container.getPassword())
                .locations("classpath:db/migration")
                .schemas("app_owned")
                .defaultSchema("app_owned")
                .placeholders(Map.of(DatabaseAccountsConfiguration.APP_ROLE_PLACEHOLDER, "app_schema_owner"))
                .outputQueryResults(false)
                .load()
                .migrate());
        assertThat(refused).hasStackTraceContaining(MIGRATING_ACCOUNT_REFUSED);
        assertAuditMigrationRolledBack(jdbc, "app_owned");
    }

    /**
     * The audit-tables-owner clause alone (confirm reading, suggestion 1): the earlier migrations run as a login that
     * thereby owns {@code audit_event}; the audit log's migration then runs as a second login that inherits the first
     * (INHERIT, no SET), and {@code app_role} names the first. Neither {@code current_user} nor the schema's owner
     * ({@code pg_database_owner}) is that role.
     */
    @Test
    void theMigrationRefusesAnAppRoleThatNamesTheAuditTablesOwner() {
        String database = newDatabase();
        assertThat(auditMigrationAsLaterLogin(database, "tables_owner"))
                .hasStackTraceContaining(MIGRATING_ACCOUNT_REFUSED);
        assertAuditMigrationRolledBack(superuser(database), "public");
    }

    /**
     * The current_user clause alone: the same two logins, and {@code app_role} names the login running the audit log's
     * migration, which owns neither the schema nor the audit tables.
     */
    @Test
    void theMigrationRefusesAnAppRoleThatNamesTheLoginRunningIt() {
        String database = newDatabase();
        assertThat(auditMigrationAsLaterLogin(database, "later_login"))
                .hasStackTraceContaining(MIGRATING_ACCOUNT_REFUSED);
        assertAuditMigrationRolledBack(superuser(database), "public");
    }

    /**
     * Stage 6's class B revoke (migration R1, {@code amr_r1_create_reference_release}) checks the name again as the audit
     * log's migration does: a database migrated to just before R1 with a valid {@code app_role}, then the rest with a
     * name the Java check refuses (Flyway built by hand), is refused by R1 itself with the same fixed message; R1 rolls
     * back (no {@code reference_release}) and nothing is granted to PUBLIC. Only R1 and later run in the second run, so
     * the refusal is R1's.
     */
    @ParameterizedTest
    @ValueSource(strings = {"public", "none", "pg_monitor"})
    void theReferenceReleaseMigrationRefusesPublicNoneAndPredefinedNames(String role) {
        String database = newDatabase();
        assertThat(referenceReleaseMigrationWith(database, role, container.getUsername(), container.getPassword()))
                .hasStackTraceContaining("app_role is not a valid role name");
        JdbcClient jdbc = superuser(database);
        assertReferenceReleaseMigrationRolledBack(jdbc);
        assertThat(grantsToPublic(jdbc)).as("tables PUBLIC holds a right on").isZero();
    }

    /** The same, for an {@code app_role} that names the account running R1 (its revoke would strip the owner). */
    @Test
    void theReferenceReleaseMigrationRefusesAnAppRoleThatNamesTheMigratingAccount() {
        String database = newDatabase();
        String migrating = container.getUsername();
        assertThat(referenceReleaseMigrationWith(database, migrating, migrating, container.getPassword()))
                .hasStackTraceContaining(MIGRATING_ACCOUNT_REFUSED);
        assertReferenceReleaseMigrationRolledBack(superuser(database));
    }

    /**
     * Migrates {@code database} to just before R1 with {@value #GROUP} as {@code app_role}, then the rest with
     * {@code appRole} as {@code user}; returns what the second run threw.
     */
    private static Throwable referenceReleaseMigrationWith(String database, String appRole, String user, String pw) {
        String r1 = MigrationVersions.of("amr_r1_create_reference_release");
        Flyway.configure()
                .dataSource(url(database), container.getUsername(), container.getPassword())
                .locations("classpath:db/migration")
                .placeholders(Map.of(DatabaseAccountsConfiguration.APP_ROLE_PLACEHOLDER, GROUP))
                .target(String.valueOf(Integer.parseInt(r1) - 1))
                .outputQueryResults(false)
                .load()
                .migrate();
        return catchThrowable(() -> Flyway.configure()
                .dataSource(url(database), user, pw)
                .locations("classpath:db/migration")
                .placeholders(Map.of(DatabaseAccountsConfiguration.APP_ROLE_PLACEHOLDER, appRole))
                .outputQueryResults(false)
                .load()
                .migrate());
    }

    /** R1 left nothing: no {@code reference_release}, and the last applied migration is the one before it. */
    private static void assertReferenceReleaseMigrationRolledBack(JdbcClient jdbc) {
        assertThat(jdbc.sql("SELECT to_regclass('public.reference_release') IS NULL")
                        .query(Boolean.class)
                        .single())
                .as("migration R1 rolled back")
                .isTrue();
        String r1 = MigrationVersions.of("amr_r1_create_reference_release");
        assertThat(jdbc.sql("SELECT max(version::int) FROM flyway_schema_history WHERE success")
                        .query(Integer.class)
                        .single())
                .as("the last applied migration")
                .isEqualTo(Integer.parseInt(r1) - 1);
    }

    /**
     * Runs every migration before the audit log's as {@code tables_owner} (which then owns {@code audit_event}), then
     * the rest as {@code later_login}, a member of {@code tables_owner} with INHERIT and without SET, with
     * {@code appRole}; returns what the second run threw.
     */
    private static Throwable auditMigrationAsLaterLogin(String database, String appRole) {
        JdbcClient jdbc = superuser(database);
        jdbc.sql("DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'tables_owner') THEN"
                        + " CREATE ROLE tables_owner LOGIN PASSWORD 'made-up-tables-owner-test-only';"
                        + " CREATE ROLE later_login LOGIN PASSWORD 'made-up-later-login-test-only'; END IF; END $$")
                .update();
        jdbc.sql("GRANT CREATE ON SCHEMA public TO tables_owner").update();
        jdbc.sql("GRANT tables_owner TO later_login WITH INHERIT TRUE, SET FALSE")
                .update();
        String auditMigration = MigrationVersions.of("make_audit_event_append_only");
        Flyway.configure()
                .dataSource(url(database), "tables_owner", "made-up-tables-owner-test-only")
                .locations("classpath:db/migration")
                .target(String.valueOf(Integer.parseInt(auditMigration) - 1))
                .outputQueryResults(false)
                .load()
                .migrate();
        return catchThrowable(() -> Flyway.configure()
                .dataSource(url(database), "later_login", "made-up-later-login-test-only")
                .locations("classpath:db/migration")
                .placeholders(Map.of(DatabaseAccountsConfiguration.APP_ROLE_PLACEHOLDER, appRole))
                .outputQueryResults(false)
                .load()
                .migrate());
    }

    /** The audit log's migration left nothing in {@code schema}: no read-action table, no function, no trigger. */
    private static void assertAuditMigrationRolledBack(JdbcClient jdbc, String schema) {
        assertThat(jdbc.sql("""
                        SELECT to_regclass(:s || '.audit_read_action') IS NULL
                           AND to_regprocedure(:s || '.labplatform_refuse_change()') IS NULL
                           AND to_regprocedure(:s || '.labplatform_audit_purge(text, timestamptz, uuid, uuid)') IS NULL
                           AND NOT EXISTS (SELECT 1 FROM pg_trigger
                                            WHERE tgrelid = to_regclass(:s || '.audit_event') AND NOT tgisinternal)
                        """).param("s", schema).query(Boolean.class).single())
                .as("the audit log's migration rolled back whole in " + schema)
                .isTrue();
    }

    /**
     * What PostgreSQL does with the names, which is why they are refused (the review read it from the grammar): a
     * {@code GRANT} to the quoted name {@code "public"} is a grant to PUBLIC, every role; {@code "none"} is refused as
     * reserved; a predefined {@code pg_} role takes the grant.
     */
    @Test
    void postgresqlReadsQuotedPublicAsEveryRole() {
        String database = newDatabase();
        JdbcClient jdbc = superuser(database);
        jdbc.sql("CREATE TABLE probe (id int)").update();
        assertThat(grantsToPublic(jdbc)).isZero();

        jdbc.sql("GRANT SELECT ON probe TO \"public\"").update();
        assertThat(grantsToPublic(jdbc)).as("after GRANT … TO \"public\"").isEqualTo(1);

        Throwable none = catchThrowable(
                () -> jdbc.sql("GRANT SELECT ON probe TO \"none\"").update());
        assertThat(none).hasStackTraceContaining("role name \"none\" is reserved");

        jdbc.sql("GRANT SELECT ON probe TO \"pg_monitor\"").update();
        assertThat(jdbc.sql("SELECT has_table_privilege('pg_monitor', 'public.probe', 'SELECT')")
                        .query(Boolean.class)
                        .single())
                .isTrue();
    }

    // ---- helpers ----

    /**
     * The application's Flyway wiring: the auto-configuration, the two customizers and the setting; {@code first}, if
     * given, is registered before the application's configuration classes.
     */
    private static ApplicationContextRunner runner(String database, String appRole, Class<?>... first) {
        DataSource dataSource =
                new DriverManagerDataSource(url(database), container.getUsername(), container.getPassword());
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(FlywayAutoConfiguration.class))
                .withUserConfiguration(first)
                .withUserConfiguration(DatabaseAccountsConfiguration.class, FlywayQueryOutputConfiguration.class)
                .withBean(DataSource.class, () -> dataSource)
                .withPropertyValues("labplatform.db.app-role=" + appRole);
    }

    /** No table at all in the database: not even Flyway's history, so no migration statement ran. */
    private static void assertNothingMigrated(String database) {
        // In every schema, not only public (round 3, note 5): with a default schema set, Flyway would migrate there.
        List<String> tables = superuser(database).sql("""
                        SELECT n.nspname || '.' || c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                         WHERE c.relkind IN ('r', 'p')
                           AND n.nspname NOT IN ('pg_catalog', 'information_schema') AND n.nspname NOT LIKE 'pg\\_toast%'
                        """).query(String.class).list();
        assertThat(tables).as("tables after the refused start").isEmpty();
    }

    private static long grantsToPublic(JdbcClient jdbc) {
        return jdbc.sql("""
                        SELECT count(*) FROM pg_class c
                         WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r', 'p')
                           AND EXISTS (SELECT 1 FROM aclexplode(c.relacl) a WHERE a.grantee = 0)
                        """).query(Long.class).single();
    }

    private static String newDatabase() {
        String name = "app_role_case_" + DATABASES.incrementAndGet();
        superuser("test").sql("CREATE DATABASE " + name).update();
        return name;
    }

    private static String url(String database) {
        return "jdbc:postgresql://" + container.getHost() + ":" + container.getMappedPort(5432) + "/" + database;
    }

    /** The rows of {@code ast_counted_result}, counted on one connection that has taken the group's role. */
    private static long countedResultsAsTheGroup(String database) throws SQLException {
        try (Connection connection =
                        DriverManager.getConnection(url(database), container.getUsername(), container.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("SET ROLE " + GROUP);
            try (ResultSet count = statement.executeQuery("SELECT count(*) FROM ast_counted_result")) {
                count.next();
                return count.getLong(1);
            }
        }
    }

    private static JdbcClient superuser(String database) {
        return JdbcClient.create(
                new DriverManagerDataSource(url(database), container.getUsername(), container.getPassword()));
    }

    /** A bean that needs the migrated database when it is created, registered before the settings. */
    @Configuration(proxyBeanMethods = false)
    static class EarlyDatabaseUser {

        EarlyDatabaseUser(ObjectProvider<FlywayMigrationInitializer> migration) {
            migration.getObject();
        }
    }
}
