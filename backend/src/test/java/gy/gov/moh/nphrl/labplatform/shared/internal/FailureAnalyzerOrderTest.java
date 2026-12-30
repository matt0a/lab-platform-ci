package gy.gov.moh.nphrl.labplatform.shared.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.config.internal.ConfigLoadException;
import gy.gov.moh.nphrl.labplatform.shared.FailureAnalyzerOrder;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerBoundary;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringBootExceptionReporter;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalysisReporter;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.annotation.Order;
import org.springframework.core.annotation.OrderUtils;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.core.io.support.SpringFactoriesLoader.FailureHandler;

/**
 * The order of the failure analyzers (plan M2.6w, Amendment 26): the application's specific analyzers first, then the
 * two of a refused setting, then Spring Boot's unordered ones, whatever the class-path order of the
 * {@code spring.factories} files. Four tests: (i) the exact order values, written out; (ii) the analyzers as
 * {@code SpringFactoriesLoader} loads and sorts them over a class loader that lists the application's
 * {@code spring.factories} AFTER Spring Boot's; (iii) Spring Boot's real {@code FailureAnalyzers} on that loader, for a
 * failure both a specific analyzer and ours would answer; (iv) every analyzer the application registers carries one of
 * the two reviewed orders, with the check itself shown on planted analyzers.
 */
@MarkerBoundary
class FailureAnalyzerOrderTest {

    /**
     * The application's twelve specific analyzers, by name: each is package-private in its module. The files module's
     * (unit M2-U5) writes the order as its value, since that module may depend on no other; (i) pins the value. The
     * retention module's (main-application plan M4.16a) reports its start refusals.
     */
    static final List<String> SPECIFIC = List.of(
            "gy.gov.moh.nphrl.labplatform.shared.internal.SecretsDirectoryFailureAnalyzer",
            "gy.gov.moh.nphrl.labplatform.shared.internal.YamlSyntaxFailureAnalyzer",
            "gy.gov.moh.nphrl.labplatform.shared.internal.ConfigDataPropertyFailureAnalyzer",
            "gy.gov.moh.nphrl.labplatform.identity.internal.InvalidJwtSecretFailureAnalyzer",
            "gy.gov.moh.nphrl.labplatform.identity.internal.InvalidSeedPasswordFailureAnalyzer",
            // Main-application plan M3.9: the identity mode's refusals.
            "gy.gov.moh.nphrl.labplatform.identity.internal.IdentityModeFailureAnalyzer",
            "gy.gov.moh.nphrl.labplatform.config.internal.ConfigLoadFailureAnalyzer",
            "gy.gov.moh.nphrl.labplatform.jobs.internal.PurgeSwitchRefusedFailureAnalyzer",
            "gy.gov.moh.nphrl.labplatform.retention.internal.RetentionStartRefusedFailureAnalyzer",
            // Main-application plan M4.31b: an installation that does not say what it holds.
            "gy.gov.moh.nphrl.labplatform.shared.internal.InstallationRefusedFailureAnalyzer",
            "gy.gov.moh.nphrl.labplatform.shared.internal.FlywayValidationFailureAnalyzer",
            "gy.gov.moh.nphrl.labplatform.files.internal.FilesRootRefusedFailureAnalyzer");

    static final List<String> REFUSED_SETTING =
            List.of(RefusedSettingFailureAnalyzer.class.getName(), RefusedSettingValueFailureAnalyzer.class.getName());

    static final String BIND = "org.springframework.boot.diagnostics.analyzer.BindFailureAnalyzer";

    /** (i) The exact order values, written out (not read from the constants they pin). */
    @Test
    void theOrderValuesAreExact() throws ClassNotFoundException {
        for (String name : SPECIFIC) {
            assertThat(OrderUtils.getOrder(Class.forName(name))).as(name).isEqualTo(Integer.MAX_VALUE - 2);
        }
        for (String name : REFUSED_SETTING) {
            assertThat(OrderUtils.getOrder(Class.forName(name))).as(name).isEqualTo(Integer.MAX_VALUE - 1);
        }
        assertThat(OrderUtils.getOrder(Class.forName(BIND)))
                .as("Spring Boot's, unordered")
                .isNull();
    }

    /** What an analyzer of the application without one of the two reviewed orders is told. */
    static final String NO_REVIEWED_ORDER = " carries neither reviewed order: give it"
            + " @Order(FailureAnalyzerOrder.SPECIFIC) and add its name to FailureAnalyzerOrderTest.SPECIFIC";

    /** What an analyzer with the specific order that the pinned list does not name is told. */
    static final String NOT_ON_THE_LIST = " has FailureAnalyzerOrder.SPECIFIC but is not on"
            + " FailureAnalyzerOrderTest.SPECIFIC: add its name there";

    /** What an analyzer with the refused-setting order other than the two is told. */
    static final String NOT_A_REFUSED_SETTING_ANALYZER = " has FailureAnalyzerOrder.REFUSED_SETTING but is not one of"
            + " the two refused-setting analyzers: give it FailureAnalyzerOrder.SPECIFIC instead, or review the change";

    /**
     * (iv) Every failure analyzer that the application's own {@code spring.factories} registers carries one of the two
     * reviewed orders, so an analyzer registered later without one fails here (found when unit M2-U5 was laid onto its
     * branch: its {@code FilesRootRefusedFailureAnalyzer}). The pinned {@link #SPECIFIC} list stays as the second line:
     * an analyzer with the specific order must be named there too. "The application's own" is decided by where the
     * class was loaded from: a folder (the build's output), not a jar. Every registration on the class path is read as
     * text, without creating any analyzer.
     */
    @Test
    void everyAnalyzerTheApplicationRegistersCarriesAReviewedOrder() throws IOException {
        List<Class<?>> registered = registeredAnalyzers(getClass().getClassLoader());
        List<Class<?>> ours = registered.stream()
                .filter(FailureAnalyzerOrderTest::loadedFromAFolder)
                .toList();

        assertThat(registered)
                .extracting(Class::getName)
                .as("Spring Boot's are read too")
                .contains(BIND);
        assertThat(ours)
                .extracting(Class::getName)
                .as("the application's analyzers, found by their folder")
                .containsAll(SPECIFIC)
                .containsAll(REFUSED_SETTING)
                .doesNotContain(BIND);
        assertThat(orderProblems(ours)).isEmpty();
    }

    /** (iv) The check itself, on planted analyzers of the test output (a folder too); none of them is registered. */
    @Test
    void theOrderCheckNamesEveryAnalyzerWithoutAReviewedOrderOrMissingFromTheList() throws ClassNotFoundException {
        assertThat(loadedFromAFolder(UnorderedAnalyzer.class))
                .as("a class of the test output")
                .isTrue();
        assertThat(loadedFromAFolder(Class.forName(BIND)))
                .as("Spring Boot's, from its jar")
                .isFalse();

        assertThat(orderProblems(List.of(
                        UnorderedAnalyzer.class,
                        SpecificButUnlisted.class,
                        RefusedSettingButAnother.class,
                        AnotherOrder.class,
                        Class.forName(SPECIFIC.getFirst()),
                        RefusedSettingFailureAnalyzer.class)))
                .containsExactly(
                        UnorderedAnalyzer.class.getName() + NO_REVIEWED_ORDER,
                        SpecificButUnlisted.class.getName() + NOT_ON_THE_LIST,
                        RefusedSettingButAnother.class.getName() + NOT_A_REFUSED_SETTING_ANALYZER,
                        AnotherOrder.class.getName() + NO_REVIEWED_ORDER);
    }

    /** What is wrong with the orders of the given analyzers, in their order; empty when nothing is. */
    static List<String> orderProblems(List<Class<?>> analyzers) {
        List<String> problems = new ArrayList<>();
        for (Class<?> analyzer : analyzers) {
            Integer order = OrderUtils.getOrder(analyzer);
            String name = analyzer.getName();
            if (order != null && order == FailureAnalyzerOrder.SPECIFIC) {
                if (!SPECIFIC.contains(name)) {
                    problems.add(name + NOT_ON_THE_LIST);
                }
            } else if (order != null && order == FailureAnalyzerOrder.REFUSED_SETTING) {
                if (!REFUSED_SETTING.contains(name)) {
                    problems.add(name + NOT_A_REFUSED_SETTING_ANALYZER);
                }
            } else {
                problems.add(name + NO_REVIEWED_ORDER);
            }
        }
        return problems;
    }

    /**
     * Every class registered as a {@link FailureAnalyzer} by any {@code META-INF/spring.factories} the loader lists, in
     * their order, loaded without being initialised. A name the application registers must load; a library's name that
     * does not (an optional dependency absent) is left out, as it cannot be the application's.
     */
    static List<Class<?>> registeredAnalyzers(ClassLoader loader) throws IOException {
        List<Class<?>> analyzers = new ArrayList<>();
        for (URL factories : Collections.list(loader.getResources("META-INF/spring.factories"))) {
            Properties properties = new Properties();
            try (InputStream in = factories.openStream()) {
                properties.load(in);
            }
            String names = properties.getProperty(FailureAnalyzer.class.getName());
            if (names == null) {
                continue;
            }
            for (String name : names.split(",")) {
                if (name.isBlank()) {
                    continue;
                }
                try {
                    analyzers.add(Class.forName(name.strip(), false, loader));
                } catch (ClassNotFoundException | LinkageError absent) {
                    if ("file".equals(factories.getProtocol())) {
                        throw new AssertionError("a class the application registers does not load: " + name, absent);
                    }
                }
            }
        }
        return analyzers;
    }

    /** Whether the class was loaded from a folder (the build's output), not from a jar. */
    static boolean loadedFromAFolder(Class<?> type) {
        CodeSource source = type.getProtectionDomain().getCodeSource();
        if (source == null
                || source.getLocation() == null
                || !"file".equals(source.getLocation().getProtocol())) {
            return false;
        }
        try {
            return Files.isDirectory(Path.of(source.getLocation().toURI()));
        } catch (URISyntaxException unreadable) {
            throw new IllegalStateException(unreadable);
        }
    }

    /** Planted: an analyzer with no order. Never registered. */
    static final class UnorderedAnalyzer extends AbstractFailureAnalyzer<IllegalStateException> {
        @Override
        protected FailureAnalysis analyze(Throwable rootFailure, IllegalStateException cause) {
            return null;
        }
    }

    /** Planted: the specific order, but not on {@link #SPECIFIC}. Never registered. */
    @Order(FailureAnalyzerOrder.SPECIFIC)
    static final class SpecificButUnlisted extends AbstractFailureAnalyzer<IllegalStateException> {
        @Override
        protected FailureAnalysis analyze(Throwable rootFailure, IllegalStateException cause) {
            return null;
        }
    }

    /** Planted: the refused-setting order on another analyzer. Never registered. */
    @Order(FailureAnalyzerOrder.REFUSED_SETTING)
    static final class RefusedSettingButAnother extends AbstractFailureAnalyzer<IllegalStateException> {
        @Override
        protected FailureAnalysis analyze(Throwable rootFailure, IllegalStateException cause) {
            return null;
        }
    }

    /** Planted: an order that is neither of the two. Never registered. */
    @Order(0)
    static final class AnotherOrder extends AbstractFailureAnalyzer<IllegalStateException> {
        @Override
        protected FailureAnalysis analyze(Throwable rootFailure, IllegalStateException cause) {
            return null;
        }
    }

    /** (ii) Loaded and sorted on a loader that lists the application's {@code spring.factories} last. */
    @Test
    void theApplicationsAnalyzersComeFirstWhateverTheClassPathOrder() {
        ApplicationLast loader = new ApplicationLast(getClass().getClassLoader(), null);
        assertThat(loader.reordered())
                .as("the application's spring.factories is listed last")
                .isTrue();

        List<String> order = SpringFactoriesLoader.forDefaultResourceLocation(loader)
                .load(FailureAnalyzer.class, null, FailureHandler.handleMessage((message, failure) -> {}))
                .stream()
                .map(analyzer -> analyzer.getClass().getName())
                .toList();

        assertThat(order)
                .as("loaded")
                .containsAll(SPECIFIC)
                .containsAll(REFUSED_SETTING)
                .contains(BIND);
        int lastSpecific = SPECIFIC.stream().mapToInt(order::indexOf).max().orElseThrow();
        int firstOurs = REFUSED_SETTING.stream().mapToInt(order::indexOf).min().orElseThrow();
        int lastOurs = REFUSED_SETTING.stream().mapToInt(order::indexOf).max().orElseThrow();
        assertThat(lastSpecific).as("the specific ones before ours").isLessThan(firstOurs);
        assertThat(lastOurs).as("ours before Spring Boot's BindFailureAnalyzer").isLessThan(order.indexOf(BIND));
    }

    /**
     * (iii) Spring Boot's own {@code FailureAnalyzers}, built with its two-argument constructor on that loader (loading
     * the class through it would not select its internal loader), reports a {@code ConfigLoadException} whose cause is a
     * real {@code BindException} with a property: both {@code ConfigLoadFailureAnalyzer} and ours find their type in
     * the chain, and the specific one answers. The capturing reporter is listed only by the loader's extra
     * {@code spring.factories}, so its receiving exactly one analysis shows the loader was used.
     */
    @Test
    void theSpecificAnalyzerStillAnswersFirst(@TempDir Path directory) throws Exception {
        Path extra = directory.resolve("spring.factories");
        Files.writeString(
                extra,
                FailureAnalysisReporter.class.getName() + "=" + CapturingReporter.class.getName() + "\n",
                StandardCharsets.ISO_8859_1);
        ApplicationLast loader =
                new ApplicationLast(getClass().getClassLoader(), extra.toUri().toURL());
        Constructor<?> constructor = Class.forName("org.springframework.boot.diagnostics.FailureAnalyzers")
                .getDeclaredConstructor(ConfigurableApplicationContext.class, SpringFactoriesLoader.class);
        constructor.setAccessible(true);
        SpringBootExceptionReporter analyzers = (SpringBootExceptionReporter)
                constructor.newInstance(null, SpringFactoriesLoader.forDefaultResourceLocation(loader));
        BindException withAProperty = RefusedSettingFailureAnalyzerTest.bindEntry(aMarkerAsTheLockTimeout());
        assertThat(withAProperty.getProperty()).isNotNull();
        CapturingReporter.ANALYSES.clear();

        boolean reported = analyzers.reportException(new ConfigLoadException("a fixed text", withAProperty));

        assertThat(reported).isTrue();
        assertThat(CapturingReporter.ANALYSES)
                .as("the capturing reporter was discovered")
                .hasSize(1);
        assertThat(CapturingReporter.ANALYSES.getFirst().getDescription())
                .isEqualTo("The department configuration could not be loaded: a fixed text");
    }

    private static Map<String, String> aMarkerAsTheLockTimeout() {
        return Map.of("labplatform.entry.lock-timeout", SyntheticMarkers.REFUSED_SETTING_NOTE.boundaryText());
    }

    /**
     * Lists every {@code META-INF/spring.factories} of its parent with the application's own main output LAST (and an
     * extra file after it, when given); every other resource and every class as its parent does.
     */
    static final class ApplicationLast extends ClassLoader {

        private static final String FACTORIES = "META-INF/spring.factories";

        private final URL extra;

        ApplicationLast(ClassLoader parent, URL extra) {
            super(parent);
            this.extra = extra;
        }

        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            List<URL> all = Collections.list(getParent().getResources(name));
            if (!name.equals(FACTORIES)) {
                return Collections.enumeration(all);
            }
            List<URL> application =
                    all.stream().filter(ApplicationLast::isMainOutput).toList();
            List<URL> reordered = new ArrayList<>(all);
            reordered.removeAll(application);
            reordered.addAll(application);
            if (extra != null) {
                reordered.add(extra);
            }
            return Collections.enumeration(reordered);
        }

        /** Whether the main output's file is listed after at least one other, and is listed at all. */
        boolean reordered() {
            try {
                List<URL> listed = Collections.list(getResources(FACTORIES));
                int application = -1;
                for (int i = 0; i < listed.size(); i++) {
                    if (isMainOutput(listed.get(i))) {
                        application = i;
                    }
                }
                return application > 0;
            } catch (IOException unreadable) {
                throw new IllegalStateException(unreadable);
            }
        }

        private static boolean isMainOutput(URL url) {
            String path = url.toString().replace('\\', '/');
            return path.contains("/target/classes/");
        }
    }

    /** A reporter listed only by the test loader's extra file: it keeps what it receives. */
    public static final class CapturingReporter implements FailureAnalysisReporter {

        static final List<FailureAnalysis> ANALYSES = new CopyOnWriteArrayList<>();

        public CapturingReporter() {}

        @Override
        public void report(FailureAnalysis analysis) {
            ANALYSES.add(analysis);
        }
    }
}
