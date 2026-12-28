package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The libraries whose log lines Amendment 13 was read from are still the versions it was read from (plan M2.6c). The
 * table of known lines ({@link LogTextRules}), the lines left as they are, and the forms in which an exception's text
 * reaches the log were read from the sources of exactly these versions; a new version may word a line differently, add
 * one or move one to another logger, and then the table is wrong without any other test noticing.
 *
 * <p><b>The versions the facts were reread in</b> for Spring Boot 4.1.4 (plan Amendment 24, step F.0, and F.1 after the
 * merges) are in {@code .reviews/evidence/boot-4.1.4/reread.md}: every class named here, each verdict, and each cited
 * line's old and new number. The labels in this test's comments and in the Javadoc of the tests that cite these classes
 * ("Spring Framework 7.0.10's FrameworkServlet" and the like) record where a fact was first read, and their line numbers
 * are not rewritten; {@code reread.md} gives each one's number in the version expected here.
 *
 * <p><b>How a version is found.</b> For each named class (every class the facts were read from, loaded without being
 * initialised), the jar that holds it is found from the class's code source. From that jar, every version entry
 * present is read: {@code META-INF/maven/<groupId>/<artifactId>/pom.properties} ({@code version}), and the main section
 * of {@code META-INF/MANIFEST.MF} ({@code Implementation-Version} and {@code Bundle-Version}). Every entry present must
 * equal the expected version. A jar with none of the three fails the test ("no version entry"): the version cannot be
 * confirmed, and the test does not guess it from the file name. Today every jar has at least one (Flyway only
 * {@code pom.properties}, HikariCP {@code pom.properties} and {@code Bundle-Version}, pgjdbc and the Spring jars only
 * the manifest). A class that is not found, or not in a jar, fails the test as well.
 */
class LoggedLibrariesVersionTest {

    private static final Attributes.Name BUNDLE_VERSION = new Attributes.Name("Bundle-Version");

    /** One library: its name, the Maven coordinates of the jar, the version read, and the classes read in it. */
    record Library(String name, String groupId, String artifactId, String version, List<String> classes) {}

    static final List<Library> LIBRARIES = List.of(
            new Library(
                    "Hibernate ORM",
                    "org.hibernate.orm",
                    "hibernate-core",
                    "7.4.18.Final",
                    List.of(
                            "org.hibernate.engine.jdbc.spi.SqlExceptionHelper",
                            "org.hibernate.engine.jdbc.spi.SQLExceptionLogging",
                            "org.hibernate.engine.jdbc.JdbcLogging",
                            "org.hibernate.resource.jdbc.internal.LogicalConnectionLogging",
                            "org.hibernate.resource.jdbc.internal.ResourceRegistryStandardImpl",
                            "org.hibernate.internal.CoreMessageLogger",
                            "org.hibernate.collection.internal.CollectionLogger",
                            "org.hibernate.internal.util.EntityPrinter",
                            // Amendment 14, correction 2: the settings line and where its settings come from.
                            "org.hibernate.internal.SessionFactoryLogging",
                            "org.hibernate.internal.SessionFactorySettings",
                            "org.hibernate.cfg.Environment",
                            "org.hibernate.jpa.boot.internal.MergedSettings",
                            // Correction 6 (M2-U2b), the "no emitter" rows: 3a and 13b, R1, and the read path.
                            "org.hibernate.resource.jdbc.internal.AbstractLogicalConnectionImplementor",
                            "org.hibernate.engine.transaction.internal.TransactionImpl",
                            "org.hibernate.type.descriptor.jdbc.BasicExtractor",
                            "org.hibernate.type.descriptor.JdbcExtractingLogging",
                            "org.hibernate.sql.results.graph.tuple.TupleResultAssembler",
                            "org.hibernate.sql.results.jdbc.internal.DeferredResultSetAccess")),
            new Library(
                    "HikariCP",
                    "com.zaxxer",
                    "HikariCP",
                    "7.0.2",
                    List.of(
                            "com.zaxxer.hikari.pool.PoolBase",
                            "com.zaxxer.hikari.pool.HikariPool",
                            "com.zaxxer.hikari.pool.ProxyConnection",
                            // Amendment 14, correction 2: the configuration dump and its URL mask.
                            "com.zaxxer.hikari.HikariConfig",
                            "com.zaxxer.hikari.util.UtilityElf")),
            new Library(
                    "PostgreSQL JDBC driver",
                    "org.postgresql",
                    "postgresql",
                    "42.7.15",
                    List.of("org.postgresql.core.v3.QueryExecutorImpl")),
            new Library(
                    "logback-classic",
                    "ch.qos.logback",
                    "logback-classic",
                    "1.5.38",
                    List.of(
                            "ch.qos.logback.classic.spi.ThrowableProxy",
                            "ch.qos.logback.classic.Logger",
                            // Amendment 22 (M2.6h): the first configuration and how logback runs it.
                            "ch.qos.logback.classic.util.ContextInitializer",
                            "ch.qos.logback.classic.spi.ConfiguratorRank",
                            "ch.qos.logback.classic.spi.LogbackServiceProvider",
                            "ch.qos.logback.classic.LoggerContext",
                            "ch.qos.logback.classic.encoder.PatternLayoutEncoder",
                            // M2.6h addition (deviations item 11): Joran's framework packages.
                            "ch.qos.logback.classic.model.processor.ConfigurationModelHandler",
                            // M2.6k: the field the comparison reads for a threshold filter's level (no getter).
                            "ch.qos.logback.classic.filter.ThresholdFilter",
                            // M2.6l: the control's line shape (BasicConfigurator's layout).
                            "ch.qos.logback.classic.layout.TTLLLayout")),
            new Library(
                    "logback-core",
                    "ch.qos.logback",
                    "logback-core",
                    "1.5.38",
                    List.of(
                            "ch.qos.logback.core.OutputStreamAppender",
                            "ch.qos.logback.core.spi.AppenderAttachable",
                            // Amendment 22 (M2.6h): life cycle, statuses and conversion words.
                            "ch.qos.logback.core.ContextBase",
                            "ch.qos.logback.core.LifeCycleManager",
                            "ch.qos.logback.core.BasicStatusManager",
                            "ch.qos.logback.core.ConsoleAppender",
                            "ch.qos.logback.core.encoder.LayoutWrappingEncoder",
                            "ch.qos.logback.core.pattern.PatternLayoutBase",
                            "ch.qos.logback.core.pattern.parser.Compiler",
                            "ch.qos.logback.core.util.ContextUtil")),
            new Library("slf4j", "org.slf4j", "slf4j-api", "2.0.20", List.of("org.slf4j.helpers.MessageFormatter")),
            // Amendment 22 (M2.6q): what a YAML failure holds, and what YamlSyntaxFailureAnalyzer reads of it.
            new Library(
                    "SnakeYAML",
                    "org.yaml",
                    "snakeyaml",
                    // Its pom.properties says 2.6, its Bundle-Version 2.6.0: the same OSGi version (sameVersion).
                    "2.6",
                    List.of("org.yaml.snakeyaml.error.MarkedYAMLException", "org.yaml.snakeyaml.error.Mark")),
            // Amendment 22 (M2.6i): the bridge the first configuration installs on java.util.logging's root.
            new Library(
                    "jul-to-slf4j",
                    "org.slf4j",
                    "jul-to-slf4j",
                    "2.0.20",
                    List.of("org.slf4j.bridge.SLF4JBridgeHandler")),
            new Library(
                    "jboss-logging",
                    "org.jboss.logging",
                    "jboss-logging",
                    "3.6.3.Final",
                    List.of("org.jboss.logging.Slf4jLocationAwareLogger", "org.jboss.logging.LoggerProviders")),
            new Library(
                    "Spring Framework (spring-core)",
                    "org.springframework",
                    "spring-core",
                    "7.0.12",
                    List.of(
                            "org.springframework.core.log.LogFormatUtils",
                            // Amendment 14, correction 2: a property source's toString().
                            "org.springframework.core.env.PropertySource")),
            new Library(
                    "Spring Framework (spring-beans)",
                    "org.springframework",
                    "spring-beans",
                    "7.0.12",
                    // Amendment 14, correction 2: the YAML document dump.
                    List.of("org.springframework.beans.factory.config.YamlProcessor")),
            new Library(
                    "Spring Framework (spring-context)",
                    "org.springframework",
                    "spring-context",
                    "7.0.12",
                    List.of("org.springframework.context.support.AbstractApplicationContext")),
            new Library(
                    "Spring Framework (spring-tx)",
                    "org.springframework",
                    "spring-tx",
                    "7.0.12",
                    List.of(
                            "org.springframework.transaction.interceptor.TransactionAspectSupport",
                            "org.springframework.transaction.support.TransactionTemplate",
                            "org.springframework.transaction.support.AbstractPlatformTransactionManager",
                            "org.springframework.transaction.support.TransactionSynchronizationUtils")),
            new Library(
                    "Spring Framework (spring-orm)",
                    "org.springframework",
                    "spring-orm",
                    "7.0.12",
                    List.of(
                            "org.springframework.orm.jpa.JpaTransactionManager",
                            "org.springframework.orm.jpa.EntityManagerFactoryUtils",
                            "org.springframework.orm.jpa.vendor.HibernateJpaDialect",
                            "org.springframework.orm.jpa.AbstractEntityManagerFactoryBean")),
            new Library(
                    "Spring Framework (spring-jdbc)",
                    "org.springframework",
                    "spring-jdbc",
                    "7.0.12",
                    List.of(
                            "org.springframework.jdbc.core.JdbcTemplate",
                            "org.springframework.jdbc.support.JdbcUtils",
                            "org.springframework.jdbc.datasource.DataSourceUtils")),
            new Library(
                    "Spring Framework (spring-webmvc)",
                    "org.springframework",
                    "spring-webmvc",
                    "7.0.12",
                    List.of(
                            "org.springframework.web.servlet.handler.AbstractHandlerExceptionResolver",
                            "org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver",
                            "org.springframework.web.servlet.mvc.annotation.ResponseStatusExceptionResolver",
                            "org.springframework.web.servlet.mvc.support.DefaultHandlerExceptionResolver",
                            "org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler",
                            "org.springframework.web.servlet.mvc.method.annotation"
                                    + ".AbstractMessageConverterMethodProcessor",
                            "org.springframework.web.servlet.mvc.method.annotation.RequestResponseBodyMethodProcessor",
                            "org.springframework.web.servlet.mvc.method.annotation.HttpEntityMethodProcessor",
                            "org.springframework.web.servlet.FrameworkServlet")),
            new Library(
                    "Spring Modulith (spring-modulith-events-core)",
                    "org.springframework.modulith",
                    "spring-modulith-events-core",
                    "2.1.1",
                    List.of("org.springframework.modulith.events.support.CompletionRegisteringAdvisor")),
            new Library(
                    "Spring Boot (spring-boot-tomcat)",
                    "org.springframework.boot",
                    "spring-boot-tomcat",
                    "4.1.4",
                    List.of("org.springframework.boot.tomcat.servlet.DeferredServletContainerInitializers")),
            new Library(
                    "Spring Boot",
                    "org.springframework.boot",
                    "spring-boot",
                    "4.1.4",
                    List.of(
                            "org.springframework.boot.logging.logback.LogbackLoggingSystem",
                            "org.springframework.boot.SpringApplication",
                            // Amendment 14, correction 2: the YAML loader of a second application.
                            "org.springframework.boot.env.OriginTrackedYamlLoader",
                            // Amendment 22 (M2.6h): the competing configurator, the conversion words, the console's
                            // charset and threshold, and the status listener's 300 ms.
                            "org.springframework.boot.logging.logback.RootLogLevelConfigurator",
                            "org.springframework.boot.logging.logback.ColorConverter",
                            "org.springframework.boot.logging.logback.EnclosedInSquareBracketsConverter",
                            "org.springframework.boot.logging.logback.ExtendedWhitespaceThrowableProxyConverter",
                            "org.springframework.boot.logging.LoggingSystemProperties",
                            "org.springframework.boot.logging.logback.SystemStatusListener",
                            // M2.6l: the configuration name refused for its '*', the failure no analyzer handles.
                            "org.springframework.boot.context.config.StandardConfigDataLocationResolver",
                            // M2.6q: how failure analyzers are loaded, ordered and picked, and how a report is printed.
                            "org.springframework.boot.diagnostics.FailureAnalyzers",
                            "org.springframework.boot.diagnostics.LoggingFailureAnalysisReporter")),
            new Library(
                    "Spring Boot (spring-boot-webmvc)",
                    "org.springframework.boot",
                    "spring-boot-webmvc",
                    "4.1.4",
                    List.of(
                            "org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration",
                            // Correction 6 (M2-U2b), case 12, rule (vi): the error body's attributes.
                            "org.springframework.boot.webmvc.error.DefaultErrorAttributes")),
            new Library(
                    "Tomcat",
                    "org.apache.tomcat.embed",
                    "tomcat-embed-core",
                    "11.0.30",
                    List.of(
                            "org.apache.catalina.core.StandardWrapperValve",
                            "org.apache.catalina.core.ContainerBase",
                            "org.apache.tomcat.util.http.parser.Cookie",
                            "org.apache.tomcat.util.log.UserDataHelper",
                            "org.apache.tomcat.util.http.Rfc6265CookieProcessor",
                            // Correction 6 (M2-U2b), case 12: the valves and the dispatcher of the "no emitter" rows.
                            "org.apache.catalina.core.StandardHostValve",
                            "org.apache.catalina.core.ApplicationDispatcher",
                            "org.apache.catalina.authenticator.AuthenticatorBase",
                            "org.apache.catalina.core.StandardContextValve")),
            new Library(
                    "Flyway",
                    "org.flywaydb",
                    "flyway-core",
                    "12.4.0",
                    List.of(
                            "org.flywaydb.core.internal.command.DbMigrate",
                            "org.flywaydb.core.internal.sqlscript.DefaultSqlScriptExecutor",
                            "org.flywaydb.core.api.exception.FlywayValidateException",
                            "org.flywaydb.core.internal.exception.FlywaySqlException")),
            // Amendment 14, correction 2: development and test libraries on a lifted start's class path. Not packaged,
            // so PackagedLibrariesIT does not see their upgrades; these entries do.
            new Library(
                    "Testcontainers",
                    "org.testcontainers",
                    "testcontainers",
                    "2.0.5",
                    List.of(
                            "org.testcontainers.utility.RegistryAuthLocator",
                            "org.testcontainers.dockerclient.AuthDelegatingDockerClientConfig")),
            new Library(
                    "docker-java's zerodep transport",
                    "com.github.docker-java",
                    "docker-java-transport-zerodep",
                    "3.7.1",
                    List.of(
                            "com.github.dockerjava.zerodep.shaded.org.apache.hc.client5.http.impl.Wire",
                            "com.github.dockerjava.zerodep.shaded.org.apache.hc.client5.http.impl.io"
                                    + ".DefaultManagedHttpClientConnection",
                            "com.github.dockerjava.zerodep.shaded.org.apache.hc.client5.http.impl.auth.GGSSchemeBase")),
            new Library(
                    "Spring Boot devtools",
                    "org.springframework.boot",
                    "spring-boot-devtools",
                    "4.1.4",
                    List.of(
                            "org.springframework.boot.devtools.livereload.Connection",
                            "org.springframework.boot.devtools.autoconfigure.DevToolsProperties$Livereload")));

    /** What to do when a version changed. */
    static final String WHAT_TO_DO = """
            A library whose log lines Amendment 13 (plan M2.6) was read from has a new version. Before changing the \
            expected version here: read again, in the new version's sources, the named classes (Hibernate: \
            SqlExceptionHelper, SQLExceptionLogging, JdbcLogging, LogicalConnectionLogging, \
            ResourceRegistryStandardImpl, CoreMessageLogger; HikariCP: PoolBase, HikariPool, ProxyConnection; Spring: \
            TransactionAspectSupport, TransactionTemplate, AbstractPlatformTransactionManager, JpaTransactionManager, \
            TransactionSynchronizationUtils, EntityManagerFactoryUtils, JdbcTemplate, JdbcUtils, DataSourceUtils, \
            HibernateJpaDialect, AbstractApplicationContext, AbstractEntityManagerFactoryBean, the MVC resolvers, \
            FrameworkServlet; Tomcat: StandardWrapperValve; pgjdbc: QueryExecutorImpl; slf4j: MessageFormatter; Spring \
            Boot: LogbackLoggingSystem; and, for the rows of correction 4: Spring Modulith's \
            CompletionRegisteringAdvisor, ResponseEntityExceptionHandler, Flyway's DefaultSqlScriptExecutor, Spring \
            Boot's DeferredServletContainerInitializers, Tomcat's Cookie parser and UserDataHelper; and, for the \
            developer's lift of M2.6f and its deny-list at DEBUG in LibraryLevelFloor: Hibernate's EntityPrinter and \
            CoreMessageLogger, Spring MVC's AbstractMessageConverterMethodProcessor and its two subclasses; and, for \
            Amendment 14, correction 2: Hibernate's SessionFactoryLogging, SessionFactorySettings, Environment and \
            MergedSettings, HikariCP's HikariConfig and UtilityElf, Spring's PropertySource and YamlProcessor, Spring \
            Boot's OriginTrackedYamlLoader, Testcontainers' RegistryAuthLocator and AuthDelegatingDockerClientConfig, \
            the zerodep transport's Wire, DefaultManagedHttpClientConnection and GGSSchemeBase, and devtools' \
            LiveReload Connection and DevToolsProperties; and, for correction 6's rows of review unit M2-U2b \
            (absences settled from the sources): Tomcat's StandardHostValve, ApplicationDispatcher, AuthenticatorBase \
            and StandardContextValve (case 12), Hibernate's AbstractLogicalConnectionImplementor (rows 3a and 13b), \
            TransactionImpl (row 13b), BasicExtractor with JdbcExtractingLogging (row R1), TupleResultAssembler and \
            DeferredResultSetAccess (the read path of a successful query), and Spring Boot's DefaultErrorAttributes \
            (case 12, rule (vi)); and, for Amendment 22's first configuration \
            (FirstLoggingConfigurator): logback's ContextInitializer (the configurators' order and \
            DO_NOT_INVOKE_NEXT_IF_ANY), ConfiguratorRank, LogbackServiceProvider (the status printer), \
            PatternLayoutEncoder, LayoutWrappingEncoder, PatternLayoutBase and Compiler (a conversion word without a \
            supplier records an ERROR, prints the parser-error literal and leaves the encoder started), ContextBase.reset and \
            LifeCycleManager (what a reset stops), the fields ContextBase.objectMap and ThresholdFilter.level (which \
            the comparison of M2.6j reads by reflection, for want of a getter), \
            BasicStatusManager (its listeners and its first 150 entries), ConsoleAppender (its three INFO notes), \
            LoggerContext.reset, Joran's ConfigurationModelHandler and logback's ContextUtil (the groovy runtime \
            framework package every Joran configuration adds, which the first configuration adds too), Spring Boot's \
            RootLogLevelConfigurator (no rank), ColorConverter, \
            EnclosedInSquareBracketsConverter and ExtendedWhitespaceThrowableProxyConverter and defaults.xml's conversion \
            rules, LoggingSystemProperties (the console's charset and threshold), SystemStatusListener (its 300 ms) and \
            SpringApplication's static logger; logback's TTLLLayout (the control's line shape, step M2.6l); Spring \
            Boot's StandardConfigDataLocationResolver (a configuration name holding '*' refused, quoting the name, \
            step M2.6l); for the analyzers of a failed configuration load (steps M2.6q and M2.6r): SnakeYAML's \
            MarkedYAMLException and Mark (the message holds the line's text; the mark gives line and column), \
            Spring Boot's FailureAnalyzers (every spring.factories, then @Order, the first analysis wins) and \
            LoggingFailureAnalysisReporter (the description printed as the line's text); and, for its \
            java.util.logging bridge (step M2.6i): jul-to-slf4j's \
            SLF4JBridgeHandler.install (one handler added to JUL's root), and three behaviours of Spring Boot's \
            LogbackLoggingSystem: (1) configureJdkLoggingBridgeHandler installs its bridge only when \
            isJulUsingASingleConsoleHandlerAtMost holds, so it skips its own install when it finds ours; (2) its \
            bridgeHandlerInstalled then stays false, so its cleanUp does not uninstall ours; (3) stopAndReset still \
            adds the LevelChangePropagator, because isBridgeHandlerInstalled sees one SLF4JBridgeHandler; then rerun \
            FirstLoggingConfiguratorTest, LabPlatformApplicationMainOrderTest and the unit's other tests); \
            correct the table of known lines (LogTextRules), its lists \
            of lines left as they are, and the deny-list; and a change to SafeText's treatment of Properties (its \
            LISTED or WALKED_CONTAINERS) reopens fact 4 of Amendment 14, correction 2; run the tests \
            of review units M2-U2a and M2-U2b; then change the expected version (and the packaged inventory, \
            PackagedLibrariesIT).""";

    @Test
    void theLoggedLibrariesAreTheVersionsTheFactsWereReadFrom() throws Exception {
        List<String> problems = new ArrayList<>();
        for (Library library : LIBRARIES) {
            for (String className : library.classes()) {
                problems.addAll(check(library, className));
            }
        }
        assertThat(problems).as(WHAT_TO_DO).isEmpty();
    }

    /**
     * The planted cases, so that the check cannot pass by finding nothing: a wrong expected version, a class that is
     * not there, and a jar without any version entry are each reported.
     */
    @Test
    void aChangedVersionAMissingClassAndAJarWithoutAVersionAreReported(@TempDir Path directory) throws Exception {
        Library hibernate = LIBRARIES.getFirst();
        Library older = new Library(
                hibernate.name(), hibernate.groupId(), hibernate.artifactId(), "7.4.12.Final", hibernate.classes());
        assertThat(check(older, hibernate.classes().getFirst()))
                .isNotEmpty()
                .allSatisfy(problem -> assertThat(problem)
                        .contains("Hibernate ORM")
                        .contains("is 7.4.18.Final")
                        .contains("read from 7.4.12.Final"));

        assertThat(check(hibernate, "org.hibernate.engine.jdbc.spi.NoSuchHelper"))
                .singleElement()
                .asString()
                .contains("not found");

        Path bare = directory.resolve("bare.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(bare))) {
            out.putNextEntry(new ZipEntry("gy/test/Bare.class"));
            out.closeEntry();
        }
        assertThat(problems(hibernate, "gy.test.Bare", bare))
                .singleElement()
                .asString()
                .contains("no version entry");
    }

    /**
     * A Bundle-Version is compared as an OSGi version (missing parts 0), and only a Bundle-Version: planted jars with
     * SnakeYAML's two entries (step M2.6q), then with a different micro part, then with the padded form written as an
     * Implementation-Version, which must be equal as written.
     */
    @Test
    void aBundleVersionIsComparedAsAnOsgiVersionAndNothingElseIs(@TempDir Path directory) throws Exception {
        Library snakeYaml = LIBRARIES.stream()
                .filter(library -> library.name().equals("SnakeYAML"))
                .findFirst()
                .orElseThrow();
        assertThat(snakeYaml.version()).isEqualTo("2.6");

        assertThat(problems(
                        snakeYaml, "gy.test.Yaml", jar(directory.resolve("same.jar"), "2.6", BUNDLE_VERSION, "2.6.0")))
                .isEmpty();
        assertThat(problems(
                        snakeYaml, "gy.test.Yaml", jar(directory.resolve("micro.jar"), "2.6", BUNDLE_VERSION, "2.6.1")))
                .singleElement()
                .asString()
                .contains("MANIFEST.MF Bundle-Version")
                .contains("is 2.6.1");
        assertThat(problems(
                        snakeYaml,
                        "gy.test.Yaml",
                        jar(
                                directory.resolve("implementation.jar"),
                                "2.6",
                                Attributes.Name.IMPLEMENTATION_VERSION,
                                "2.6.0")))
                .singleElement()
                .asString()
                .contains("MANIFEST.MF Implementation-Version")
                .contains("is 2.6.0");
        assertThat(problems(
                        snakeYaml, "gy.test.Yaml", jar(directory.resolve("pom.jar"), "2.6.0", BUNDLE_VERSION, "2.6")))
                .singleElement()
                .asString()
                .contains("pom.properties")
                .contains("is 2.6.0");
    }

    /** A jar with SnakeYAML's pom.properties at {@code pomVersion} and one manifest entry. */
    private static Path jar(Path file, String pomVersion, Attributes.Name entry, String manifestVersion)
            throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(entry, manifestVersion);
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(file), manifest)) {
            out.putNextEntry(new ZipEntry("META-INF/maven/org.yaml/snakeyaml/pom.properties"));
            out.write(("version=" + pomVersion + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return file;
    }

    /** The problems with one class of one library; empty when its jar's every version entry is the expected one. */
    static List<String> check(Library library, String className) throws IOException, URISyntaxException {
        Class<?> type;
        try {
            type = Class.forName(className, false, LoggedLibrariesVersionTest.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            return List.of(library.name() + ": class " + className + " not found");
        }
        CodeSource source = type.getProtectionDomain().getCodeSource();
        URL location = source == null ? null : source.getLocation();
        if (location == null) {
            return List.of(library.name() + ": " + className + " has no code source");
        }
        Path jar = Path.of(location.toURI());
        if (!Files.isRegularFile(jar)) {
            return List.of(library.name() + ": " + className + " is not in a jar (" + jar.getFileName() + ")");
        }
        return problems(library, className, jar);
    }

    /** The problems with {@code jar}, which holds {@code className}, against the version {@code library} expects. */
    static List<String> problems(Library library, String className, Path jar) throws IOException {
        Map<String, String> versions = versionEntries(jar, library);
        if (versions.isEmpty()) {
            return List.of(library.name() + ": no version entry in " + jar.getFileName() + " (holding " + className
                    + "); the version cannot be confirmed");
        }
        List<String> problems = new ArrayList<>();
        versions.forEach((entry, version) -> {
            if (!sameVersion(entry, version, library.version())) {
                problems.add(library.name() + ": " + entry + " of " + jar.getFileName() + " (holding " + className
                        + ") is " + version + ", the facts were read from " + library.version());
            }
        });
        return problems;
    }

    /** Up to three numeric parts: the form of an OSGi version without a qualifier. */
    private static final java.util.regex.Pattern OSGI_NUMERIC =
            java.util.regex.Pattern.compile("[0-9]+(\\.[0-9]+){0,2}");

    /**
     * Whether {@code version}, read from {@code entry}, is the {@code expected} one. Every entry must be equal as
     * written, with one exception: a {@code Bundle-Version} is an OSGi version, whose missing minor and micro parts are
     * 0, so a Bundle-Version of 2.6.0 is the Maven version 2.6 (SnakeYAML 2.6, step M2.6q). A different number, or any
     * other entry written differently, is still a problem.
     */
    static boolean sameVersion(String entry, String version, String expected) {
        if (version.equals(expected)) {
            return true;
        }
        return entry.equals("MANIFEST.MF " + BUNDLE_VERSION)
                && OSGI_NUMERIC.matcher(version).matches()
                && OSGI_NUMERIC.matcher(expected).matches()
                && osgi(version).equals(osgi(expected));
    }

    /** A numeric version with its missing parts written as 0: 2.6 becomes 2.6.0. */
    private static String osgi(String version) {
        String[] parts = version.split("\\.");
        return parts[0] + "." + (parts.length > 1 ? parts[1] : "0") + "." + (parts.length > 2 ? parts[2] : "0");
    }

    /** Every version entry present in {@code jar}, by where it was found. */
    private static Map<String, String> versionEntries(Path jar, Library library) throws IOException {
        Map<String, String> versions = new LinkedHashMap<>();
        try (JarFile file = new JarFile(jar.toFile())) {
            String pom = "META-INF/maven/" + library.groupId() + "/" + library.artifactId() + "/pom.properties";
            ZipEntry entry = file.getEntry(pom);
            if (entry != null) {
                Properties properties = new Properties();
                try (InputStream in = file.getInputStream(entry)) {
                    properties.load(in);
                }
                String version = properties.getProperty("version");
                if (version != null) {
                    versions.put(pom, version.strip());
                }
            }
            Manifest manifest = file.getManifest();
            if (manifest != null) {
                Attributes main = manifest.getMainAttributes();
                for (Attributes.Name name : List.of(Attributes.Name.IMPLEMENTATION_VERSION, BUNDLE_VERSION)) {
                    String version = main.getValue(name);
                    if (version != null) {
                        versions.put("MANIFEST.MF " + name, version.strip());
                    }
                }
            }
        }
        return versions;
    }
}
