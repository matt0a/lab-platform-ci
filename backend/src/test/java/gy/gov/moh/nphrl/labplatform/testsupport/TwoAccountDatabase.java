package gy.gov.moh.nphrl.labplatform.testsupport;

import com.zaxxer.hikari.HikariDataSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * A PostgreSQL 17 test database with the two accounts of a deployment (main-application plan, step M4.2c; section 5d,
 * Erratum 1, items E1 and E12). Its containers run the one shared init script {@value #INIT_SCRIPT}: the owner
 * {@value #OWNER} (not a superuser) runs Flyway and owns every object; the runtime login {@value #RUNTIME} and the
 * deployment-like login {@value #DEPLOY} are members of the group role {@value #RUNTIME_GROUP}, to which the migrations
 * grant; {@value #RUNTIME} may also {@code SET ROLE} to the owner without inheriting its rights. For stages 5, 6 and 7
 * to use instead of their own.
 *
 * <ul>
 *   <li><b>The shared container</b> ({@link #shared()}) sits in a lazy holder: it starts, and is migrated once as the
 *       owner by this class, on its first use, and is never a Spring bean, so no {@code @ServiceConnection} can be put
 *       on it. {@link #ownerJdbc()}, {@link #runtimeJdbc()} and {@link #observedRuntimeDataSource} reach it.
 *   <li><b>A container of a test's own</b>: {@link #startNew()} gives a handle on a started, unmigrated container from
 *       the same image and script. Calling it does not start the shared container.
 *   <li><b>Wiring a Spring context</b> to run as the runtime account with Flyway as the owner, given as properties
 *       ({@code spring.datasource.*} to {@value #RUNTIME}, {@code spring.flyway.user} and {@code password} to
 *       {@value #OWNER} with no {@code spring.flyway.url}, {@code labplatform.db.app-role} to {@value #RUNTIME_GROUP}),
 *       in two ways, each of which installs {@link ExclusiveGuard} by construction: {@link Install} for the shared
 *       container (a {@code @TestConfiguration} for {@code @SpringBootTest} classes), and a handle's
 *       {@link Handle#contextInitializer()} for its container (for a context built with {@code SpringApplicationBuilder}
 *       or {@code ApplicationContextRunner}). The method that gives a context a handle's properties is package-private,
 *       so no test can give them without the guard.
 *   <li><b>The guard</b> refuses, before any bean exists, a context that also holds the shared
 *       {@code TestcontainersConfiguration}, a {@code @ServiceConnection} container, or connection details of its own:
 *       each would win over, or compete with, these properties.
 * </ul>
 *
 * <p>The passwords are made up for throwaway containers ({@value #INIT_SCRIPT} holds the same).
 */
public final class TwoAccountDatabase {

    public static final String IMAGE = "postgres:17";
    public static final String INIT_SCRIPT = "db/test-accounts.sql";

    public static final String OWNER = "labplatform_owner";
    public static final String RUNTIME_GROUP = "labplatform_runtime";
    public static final String RUNTIME = "labplatform_app";
    public static final String DEPLOY = "labplatform_app_deploy";

    static final String OWNER_PASSWORD = "made-up-owner-test-only";
    static final String RUNTIME_PASSWORD = "made-up-app-test-only";
    static final String DEPLOY_PASSWORD = "made-up-deploy-test-only";

    /** The guard's refusal of the shared configuration (check (b)). */
    public static final String REFUSED_TESTCONTAINERS_CONFIGURATION = "A context on TwoAccountDatabase must not also"
            + " import TestcontainersConfiguration: its container's connection details would win over the two accounts.";

    /** The guard's refusal of a {@code @ServiceConnection} container (check (a)). */
    public static final String REFUSED_SERVICE_CONNECTION = "A context on TwoAccountDatabase must not hold a"
            + " @ServiceConnection container: its connection details would win over the two accounts.";

    /** The guard's refusal of connection details of the context's own (check (c)). */
    public static final String REFUSED_CONNECTION_DETAILS = "A context on TwoAccountDatabase must not declare"
            + " JdbcConnectionDetails or FlywayConnectionDetails of its own: they would win over the two accounts.";

    /** The attribute Spring Boot's {@code ConnectionDetailsRegistrar} sets on every definition it registers. */
    static final String SERVICE_CONNECTION_ATTRIBUTE =
            "org.springframework.boot.testcontainers.service.connection.ServiceConnection";

    static final String TESTCONTAINERS_CONFIGURATION = "gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration";

    /** Spring Boot's properties-backed connection details, the only ones a context on this database may hold. */
    static final List<String> PROPERTIES_BACKED = List.of(
            "org.springframework.boot.jdbc.autoconfigure.PropertiesJdbcConnectionDetails",
            "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration$PropertiesFlywayConnectionDetails");

    private TwoAccountDatabase() {}

    /** A handle on a started, unmigrated container of the caller's own; the caller closes it. */
    public static Handle startNew() {
        return new Handle(newContainer(), false);
    }

    /** The shared container, started and migrated as the owner on first use; never closed by a test. */
    public static Handle shared() {
        return Shared.HANDLE;
    }

    /** The owner's connection to the shared container. */
    public static JdbcClient ownerJdbc() {
        return shared().ownerJdbc();
    }

    /** The runtime login's connection to the shared container. */
    public static JdbcClient runtimeJdbc() {
        return shared().runtimeJdbc();
    }

    /**
     * A pool of one connection to the shared container as the runtime login, observed by {@code observer}. The shared
     * handle tracks it with the class that called this method: {@link #closeSharedPools()}, called from that class,
     * closes it (a test class that takes these calls that in {@code @AfterEach}), and the handle closes whatever is left
     * when the JVM ends. A shared pool must not outlive the test that took it: do not keep one in a cached Spring
     * context or a field of another class. The taker is the class that declares the calling method, and only a call to
     * {@link #closeSharedPools()} from that same declaring class closes the pool: a helper class, a superclass or a
     * nested class that takes it is recorded as the taker, so the matching {@code closeSharedPools()} must be called
     * there too (otherwise the pool stays open until the JVM ends).
     */
    public static DataSource observedRuntimeDataSource(StatementObserver observer) {
        return shared().observedRuntimeDataSource(observer, CALLER.getCallerClass());
    }

    /**
     * Closes the pools the shared handle handed out to the calling class (code review round 2, suggestion 6), so one
     * class's clean-up never closes a pool another class still holds. Each holds one connection and a Hikari thread.
     */
    public static void closeSharedPools() {
        shared().closePoolsOf(CALLER.getCallerClass());
    }

    private static final StackWalker CALLER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private static PostgreSQLContainer newContainer() {
        PostgreSQLContainer container = new PostgreSQLContainer(DockerImageName.parse(IMAGE))
                .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse")
                .withInitScript(INIT_SCRIPT);
        container.start();
        return container;
    }

    /** The lazy holder of the shared container (initialised on first use). */
    private static final class Shared {

        static final Handle HANDLE = startAndMigrate();

        private static Handle startAndMigrate() {
            Handle handle = new Handle(newContainer(), true);
            handle.migrate();
            // The shared handle is never closed by a test: what it handed out and nobody closed ends with the JVM.
            Runtime.getRuntime().addShutdownHook(new Thread(handle::closePools, "two-account-database-pools"));
            return handle;
        }
    }

    /** One container of this database: its accounts, and how a Spring context is wired to it. */
    public static final class Handle implements AutoCloseable {

        private final PostgreSQLContainer container;
        private final boolean shared;
        /** The pools handed out, each with the class that took it (null when taken through the handle directly). */
        private final Map<HikariDataSource, Class<?>> pools = new LinkedHashMap<>();

        private Handle(PostgreSQLContainer container, boolean shared) {
            this.container = container;
            this.shared = shared;
        }

        /** The JDBC address of the container's database. */
        public String url() {
            return container.getJdbcUrl();
        }

        /** A connection as the owner, {@value TwoAccountDatabase#OWNER}, to this container only. */
        public JdbcClient ownerJdbc() {
            return JdbcClient.create(new DriverManagerDataSource(url(), OWNER, OWNER_PASSWORD));
        }

        /** A connection as the runtime login, {@value TwoAccountDatabase#RUNTIME}, to this container only. */
        public JdbcClient runtimeJdbc() {
            return JdbcClient.create(new DriverManagerDataSource(url(), RUNTIME, RUNTIME_PASSWORD));
        }

        /**
         * A pool of one connection as the runtime login, observed by {@code observer}. The handle tracks it and closes it
         * in {@link #closePools()}, on {@link #close()} for a container of a test's own. (The shared container's pools
         * are taken through {@link TwoAccountDatabase#observedRuntimeDataSource}, which records the taker.)
         */
        public DataSource observedRuntimeDataSource(StatementObserver observer) {
            return observedRuntimeDataSource(observer, null);
        }

        private DataSource observedRuntimeDataSource(StatementObserver observer, Class<?> taker) {
            HikariDataSource pool = new HikariDataSource();
            pool.setJdbcUrl(url());
            pool.setUsername(RUNTIME);
            pool.setPassword(RUNTIME_PASSWORD);
            pool.setMaximumPoolSize(1);
            pool.setPoolName("two-account-observed");
            synchronized (pools) {
                pools.put(pool, taker);
            }
            return observer.wrap(pool);
        }

        /**
         * The only public way to wire a context to this container: before the refresh it puts the properties first in
         * the environment and adds {@link ExclusiveGuard} to the context, together.
         */
        public ApplicationContextInitializer<ConfigurableApplicationContext> contextInitializer() {
            return context -> {
                context.getEnvironment()
                        .getPropertySources()
                        .addFirst(new MapPropertySource("twoAccountDatabase", properties()));
                context.addBeanFactoryPostProcessor(new ExclusiveGuard());
            };
        }

        /** The properties of a context on this container; package-private, so only the two wirings can give them. */
        Map<String, Object> properties() {
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("spring.datasource.url", url());
            properties.put("spring.datasource.username", RUNTIME);
            properties.put("spring.datasource.password", RUNTIME_PASSWORD);
            properties.put("spring.flyway.user", OWNER);
            properties.put("spring.flyway.password", OWNER_PASSWORD);
            properties.put("labplatform.db.app-role", RUNTIME_GROUP);
            return properties;
        }

        /**
         * Runs every migration on this container as the owner, as the shared container is migrated (added in M4.2a: a
         * test that needs the migrated catalogue on a container of its own, to plant faults in it). Not for a container
         * a Spring context is to migrate.
         */
        public void migrate() {
            Flyway.configure()
                    .dataSource(url(), OWNER, OWNER_PASSWORD)
                    .locations("classpath:db/migration")
                    .placeholders(Map.of("app_role", RUNTIME_GROUP))
                    .outputQueryResults(false)
                    .load()
                    .migrate();
        }

        /**
         * A connection as the container's own superuser, to this container only (added in M4.2a): for a test that must
         * change roles and memberships, which neither account may (M4.2a's planted memberships). Never for a Spring
         * context.
         */
        public JdbcClient superuserJdbc() {
            return JdbcClient.create(
                    new DriverManagerDataSource(url(), container.getUsername(), container.getPassword()));
        }

        /** Closes every pool this handle has handed out so far, whoever took it; later calls hand out new ones. */
        public void closePools() {
            synchronized (pools) {
                pools.keySet().forEach(HikariDataSource::close);
                pools.clear();
            }
        }

        /** Closes the pools this handle handed out to {@code taker} (code review round 2, suggestion 6). */
        void closePoolsOf(Class<?> taker) {
            synchronized (pools) {
                pools.entrySet().removeIf(pool -> {
                    if (pool.getValue() == taker) {
                        pool.getKey().close();
                        return true;
                    }
                    return false;
                });
            }
        }

        /** Stops a container of a test's own and its pools; the shared container is left to the end of the JVM. */
        @Override
        public void close() {
            closePools();
            if (!shared) {
                container.stop();
            }
        }
    }

    /**
     * Wires a {@code @SpringBootTest} context to the shared container: imports {@link Guard} and declares one
     * {@link DynamicPropertyRegistrar} with the properties of {@link Handle#properties()}. The shared container starts
     * when a property is first read, after the guard has run.
     */
    @TestConfiguration(proxyBeanMethods = false)
    @Import(Guard.class)
    public static class Install {

        @Bean
        static DynamicPropertyRegistrar twoAccountDatabaseProperties() {
            return registry -> {
                for (String name : List.of(
                        "spring.datasource.url",
                        "spring.datasource.username",
                        "spring.datasource.password",
                        "spring.flyway.user",
                        "spring.flyway.password",
                        "labplatform.db.app-role")) {
                    Supplier<Object> value = () -> shared().properties().get(name);
                    registry.add(name, value);
                }
            };
        }
    }

    /** The guard alone, as a static {@code @Bean} {@link BeanFactoryPostProcessor}; {@link Install} imports it. */
    @TestConfiguration(proxyBeanMethods = false)
    public static class Guard {

        @Bean
        static BeanFactoryPostProcessor twoAccountDatabaseGuard() {
            return new ExclusiveGuard();
        }
    }

    /**
     * Refuses, after every {@code BeanDefinitionRegistryPostProcessor} has registered its definitions and before any
     * bean is created, a context on this database that also holds (each with its fixed message):
     *
     * <ol>
     *   <li>check (b), first: a definition of {@code TestcontainersConfiguration} (also when imported through a base
     *       class);
     *   <li>check (a): a definition carrying the attribute {@value #SERVICE_CONNECTION_ATTRIBUTE}, which Spring Boot sets
     *       on every connection-details definition it registers for a {@code @ServiceConnection} container;
     *   <li>check (c): a {@code JdbcConnectionDetails} or {@code FlywayConnectionDetails} definition (found without
     *       instantiating anything) whose declared type is not Spring Boot's properties-backed one.
     * </ol>
     *
     * Check (b) runs first because that configuration's container also brings (a)'s definitions: so a case holding it
     * is refused for what it is, and a guard without (b) refuses it with (a)'s message instead (Erratum 1, E3, fault
     * 7).
     */
    static final class ExclusiveGuard implements BeanFactoryPostProcessor {

        @Override
        public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
            for (String name : beanFactory.getBeanDefinitionNames()) {
                BeanDefinition definition = beanFactory.getBeanDefinition(name);
                if (TESTCONTAINERS_CONFIGURATION.equals(definition.getBeanClassName())) {
                    throw new IllegalStateException(REFUSED_TESTCONTAINERS_CONFIGURATION);
                }
            }
            for (String name : beanFactory.getBeanDefinitionNames()) {
                BeanDefinition definition = beanFactory.getBeanDefinition(name);
                if (definition.getAttribute(SERVICE_CONNECTION_ATTRIBUTE) != null) {
                    throw new IllegalStateException(REFUSED_SERVICE_CONNECTION);
                }
            }
            for (Class<?> type : List.of(JdbcConnectionDetails.class, FlywayConnectionDetails.class)) {
                for (String name : beanFactory.getBeanNamesForType(type, true, false)) {
                    Class<?> declared = beanFactory.getType(name, false);
                    if (declared == null || !PROPERTIES_BACKED.contains(declared.getName())) {
                        throw new IllegalStateException(REFUSED_CONNECTION_DETAILS);
                    }
                }
            }
        }
    }
}
