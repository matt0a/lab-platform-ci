package gy.gov.moh.nphrl.labplatform.files.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import gy.gov.moh.nphrl.labplatform.files.ObjectStore;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.SpringBootExceptionReporter;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalysisReporter;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.io.support.SpringFactoriesLoader;

/**
 * The file store's wiring (plan M2.13, with pre-review points 6 and 9 of 14 Dec 2026): no {@link ObjectStore} bean
 * unless {@code labplatform.files.root} is set (and {@code false} counts as not set); with it, the filesystem adapter
 * over that folder; and every value the store refuses stops the start with a {@link FilesRootRefusedException} whose
 * fixed text {@link FilesRootRefusedFailureAnalyzer} turns into a short report, with no path in it.
 *
 * <p>Lazy initialisation does not postpone a refusal (the rule of plan Amendment 21, applied when unit M2-U5 was
 * laid onto its branch): with Spring Boot's lazy-initialisation post-processor added to the context, as
 * {@code SpringApplication} adds it for {@code spring.main.lazy-initialization=true}, a refused folder still fails
 * the context, and a good one is created during the start.
 */
class FilesConfigurationTest {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(FilesConfiguration.class);

    @TempDir
    Path base;

    @Test
    void withoutTheSettingTheContextStartsWithNoObjectStore() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(ObjectStore.class);
            assertThat(context.getBean(FilesProperties.class).root()).isNull();
        });
    }

    @Test
    void theValueFalseMeansNoObjectStoreLikeNoValue() {
        runner.withPropertyValues("labplatform.files.root=false").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(ObjectStore.class);
        });
    }

    @Test
    void withTheSettingTheObjectStoreIsTheFilesystemAdapterOverThatFolder() {
        runner.withPropertyValues("labplatform.files.root=" + base).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(ObjectStore.class);
            assertThat(context.getBean(ObjectStore.class)).isInstanceOf(FilesystemObjectStore.class);
            assertThat(base.resolve(FilesystemObjectStore.OBJECTS)).isDirectory();
            assertThat(base.resolve(FilesystemObjectStore.STAGING)).isDirectory();
        });
    }

    @Test
    void anEmptySettingStopsTheStart() {
        assertRefused("labplatform.files.root=", FilesProperties.ROOT_EMPTY);
    }

    @Test
    void aValueThatIsNoPathOnThisSystemStopsTheStart() {
        assertRefused("labplatform.files.root=" + base + "\u0000x", FilesProperties.ROOT_INVALID);
        assertThatThrownBy(() -> new FilesProperties("/data/files\u0000x").rootPath())
                .isInstanceOf(FilesRootRefusedException.class)
                .hasMessage(FilesProperties.ROOT_INVALID)
                .hasNoCause();
    }

    @Test
    void aRelativePathStopsTheStart() {
        assertRefused("labplatform.files.root=relative/files", FilesystemObjectStore.ROOT_NOT_ABSOLUTE);
    }

    @Test
    void aMissingFolderStopsTheStart() {
        assertRefused("labplatform.files.root=" + base.resolve("missing"), FilesystemObjectStore.ROOT_MISSING);
    }

    @Test
    void aFileStopsTheStart() throws IOException {
        Path file = Files.write(base.resolve("a-file"), new byte[] {1});
        assertRefused("labplatform.files.root=" + file, FilesystemObjectStore.ROOT_NOT_A_FOLDER);
    }

    @Test
    void anObjectsEntryThatIsAFileStopsTheStart() throws IOException {
        Path root = Files.createDirectory(base.resolve("objects-is-a-file"));
        Files.write(root.resolve(FilesystemObjectStore.OBJECTS), new byte[] {1});
        assertRefused("labplatform.files.root=" + root, FilesystemObjectStore.LAYOUT_BROKEN);
    }

    @Test
    void aFolderInsideStagingStopsTheStart() throws IOException {
        Path root = Files.createDirectory(base.resolve("folder-in-staging"));
        Files.createDirectories(root.resolve(FilesystemObjectStore.STAGING).resolve("a-folder"));
        assertRefused("labplatform.files.root=" + root, FilesystemObjectStore.STAGING_HOLDS_A_FOLDER);
    }

    @Test
    void aRootThatIsASymbolicLinkStopsTheStartWithAClearMessage() throws IOException {
        assumeTrue(FilesystemObjectStoreTest.symbolicLinksCanBeMade(base), FilesystemObjectStoreTest.LINKS_UNAVAILABLE);
        Path folder = Files.createDirectory(base.resolve("folder"));
        Path link = Files.createSymbolicLink(base.resolve("link"), folder);

        assertRefused("labplatform.files.root=" + link, FilesystemObjectStore.ROOT_IS_A_LINK);
    }

    @Test
    void theActionNamesTheSettingAndTheAnalyzerIsRegistered() throws IOException {
        assertThat(FilesRootRefusedException.ACTION)
                .contains("labplatform.files.root", "LABPLATFORM_FILES_ROOT")
                .doesNotContain("/", "\\");

        List<String> factories = new ArrayList<>();
        for (URL resource : Collections.list(getClass().getClassLoader().getResources("META-INF/spring.factories"))) {
            try (InputStream in = resource.openStream()) {
                factories.add(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        assertThat(factories)
                .as("the analyzer is registered beside the project's other start-up analyzers")
                .anyMatch(text -> text.contains(FilesRootRefusedFailureAnalyzer.class.getName())
                        && text.contains("InvalidJwtSecretFailureAnalyzer"));
    }

    /**
     * Spring Boot's own {@code FailureAnalyzers} reports a refused root through this module's analyzer, with its fixed
     * text and action, while the application's {@code spring.factories} is listed after every library's (the order of
     * plan M2.6w, met when unit M2-U5 was combined with unit M2-U6b): neither one of Spring Boot's analyzers nor one of
     * a refused setting answers first. A capturing reporter is listed only by an extra {@code spring.factories}, so its
     * receiving exactly one analysis shows the loader was used.
     */
    @Test
    void springBootsOwnFailureAnalyzersReportARefusedRootThroughThisAnalyzer() throws Exception {
        Path extra = Files.writeString(
                base.resolve("spring.factories"),
                FailureAnalysisReporter.class.getName() + "=" + CapturingReporter.class.getName() + "\n",
                StandardCharsets.ISO_8859_1);
        ApplicationFactoriesLast loader = new ApplicationFactoriesLast(
                getClass().getClassLoader(), extra.toUri().toURL());
        assertThat(loader.applicationListedAfterAnother())
                .as("the application's spring.factories is listed after another")
                .isTrue();
        Constructor<?> constructor = Class.forName("org.springframework.boot.diagnostics.FailureAnalyzers")
                .getDeclaredConstructor(ConfigurableApplicationContext.class, SpringFactoriesLoader.class);
        constructor.setAccessible(true);
        SpringBootExceptionReporter analyzers = (SpringBootExceptionReporter)
                constructor.newInstance(null, SpringFactoriesLoader.forDefaultResourceLocation(loader));
        CapturingReporter.ANALYSES.clear();

        runner.withPropertyValues("labplatform.files.root=" + base.resolve("missing"))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(analyzers.reportException(context.getStartupFailure()))
                            .as("an analyzer answered")
                            .isTrue();
                });

        assertThat(CapturingReporter.ANALYSES)
                .as("the capturing reporter was discovered")
                .hasSize(1);
        FailureAnalysis analysis = CapturingReporter.ANALYSES.getFirst();
        assertThat(analysis.getDescription()).isEqualTo(FilesystemObjectStore.ROOT_MISSING);
        assertThat(analysis.getAction()).isEqualTo(FilesRootRefusedException.ACTION);
    }

    /** Lists every {@code spring.factories} of its parent with the application's main output last, then the extra. */
    static final class ApplicationFactoriesLast extends ClassLoader {

        private static final String FACTORIES = "META-INF/spring.factories";

        private final URL extra;

        ApplicationFactoriesLast(ClassLoader parent, URL extra) {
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
                    all.stream().filter(ApplicationFactoriesLast::isMainOutput).toList();
            List<URL> reordered = new ArrayList<>(all);
            reordered.removeAll(application);
            reordered.addAll(application);
            reordered.add(extra);
            return Collections.enumeration(reordered);
        }

        /** Whether the main output's file is listed, after at least one other. */
        boolean applicationListedAfterAnother() throws IOException {
            List<URL> listed = Collections.list(getResources(FACTORIES));
            int application = -1;
            for (int i = 0; i < listed.size(); i++) {
                if (isMainOutput(listed.get(i))) {
                    application = i;
                }
            }
            return application > 0;
        }

        private static boolean isMainOutput(URL url) {
            return url.toString().replace('\\', '/').contains("/target/classes/");
        }
    }

    /** A reporter listed only by the test's extra {@code spring.factories}: it keeps what it receives. */
    public static final class CapturingReporter implements FailureAnalysisReporter {

        static final List<FailureAnalysis> ANALYSES = new CopyOnWriteArrayList<>();

        public CapturingReporter() {}

        @Override
        public void report(FailureAnalysis analysis) {
            ANALYSES.add(analysis);
        }
    }

    // ---- lazy initialisation does not postpone a refusal ----

    @Test
    void underLazyInitialisationAMissingFolderStillStopsTheStart() {
        assertRefused(
                FilesConfigurationTest::lazily,
                "labplatform.files.root=" + base.resolve("missing"),
                FilesystemObjectStore.ROOT_MISSING);
    }

    @Test
    void underLazyInitialisationAnEmptySettingStillStopsTheStart() {
        assertRefused(FilesConfigurationTest::lazily, "labplatform.files.root=", FilesProperties.ROOT_EMPTY);
    }

    /**
     * The positive control: a good folder under lazy initialisation; the adapter was created during the start (its
     * folders exist before anything asks for the bean, and its singleton exists: a bean definition alone, which a lazy
     * bean that was never created also has, would not do).
     */
    @Test
    void underLazyInitialisationAGoodFolderIsStillCreatedDuringTheStart() {
        lazily(runner).withPropertyValues("labplatform.files.root=" + base).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(base.resolve(FilesystemObjectStore.OBJECTS))
                    .as("created at start, before anything asked for the store")
                    .isDirectory();
            String[] names = context.getBeanNamesForType(ObjectStore.class);
            assertThat(names).as("the adapter's bean definition").hasSize(1);
            assertThat(context.getSourceApplicationContext().getBeanFactory().containsSingleton(names[0]))
                    .as("the adapter was created, not only defined")
                    .isTrue();
        });
    }

    @Test
    void underLazyInitialisationNoSettingStillMeansNoObjectStore() {
        lazily(runner).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(ObjectStore.class);
        });
    }

    /**
     * The callback creates a store that is not created yet, not nothing: a lazy store in a context of its own is still
     * absent after the refresh, and the callback of a configuration given that context's provider creates it (its
     * folders appear). An empty callback would fail this test.
     */
    @Test
    void theCallbackCreatesAStoreThatLazyInitialisationLeftUncreated() {
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            context.registerBean(
                    "store",
                    ObjectStore.class,
                    () -> new FilesystemObjectStore(base),
                    definition -> definition.setLazyInit(true));
            context.refresh();
            assertThat(base.resolve(FilesystemObjectStore.OBJECTS))
                    .as("the lazy store is not created by the refresh")
                    .doesNotExist();

            new FilesConfiguration(context.getBeanProvider(ObjectStore.class)).afterSingletonsInstantiated();

            assertThat(base.resolve(FilesystemObjectStore.OBJECTS)).isDirectory();
            assertThat(context.getBeanFactory().containsSingleton("store")).isTrue();
        }
    }

    /** The first means: a bean definition whose laziness is set is left alone by Spring Boot's lazy initialisation. */
    @Test
    void theAdaptersBeanIsNeverLazy() throws NoSuchMethodException {
        Lazy lazy = FilesConfiguration.class
                .getDeclaredMethod("objectStore", FilesProperties.class)
                .getAnnotation(Lazy.class);
        assertThat(lazy).as("@Lazy on the adapter's bean method").isNotNull();
        assertThat(lazy.value()).as("@Lazy(false)").isFalse();
    }

    /** The second means: Spring Boot keeps every bean of this type eager under lazy initialisation. */
    @Test
    void theConfigurationIsASmartInitializingSingleton() {
        assertThat(SmartInitializingSingleton.class.isAssignableFrom(FilesConfiguration.class))
                .as("FilesConfiguration implements SmartInitializingSingleton")
                .isTrue();
    }

    /** Lazy initialisation as {@code SpringApplication} applies it for {@code spring.main.lazy-initialization=true}. */
    private static ApplicationContextRunner lazily(ApplicationContextRunner runner) {
        return runner.withInitializer(
                context -> context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor()));
    }

    private void assertRefused(String setting, String reason) {
        assertRefused(Function.identity(), setting, reason);
    }

    /**
     * The start with this setting fails with a {@link FilesRootRefusedException} holding exactly {@code reason}; the
     * analyzer answers with that text and the one action, and neither holds the test's folder.
     */
    private void assertRefused(
            Function<ApplicationContextRunner, ApplicationContextRunner> how, String setting, String reason) {
        how.apply(runner).withPropertyValues(setting).run(context -> {
            assertThat(context).hasFailed();
            Throwable failure = context.getStartupFailure();
            assertThat(failure)
                    .rootCause()
                    .isInstanceOf(FilesRootRefusedException.class)
                    .hasMessage(reason);

            FailureAnalysis analysis = new FilesRootRefusedFailureAnalyzer().analyze(failure);
            assertThat(analysis).as("the analyzer answers").isNotNull();
            assertThat(analysis.getDescription()).isEqualTo(reason);
            assertThat(analysis.getAction()).isEqualTo(FilesRootRefusedException.ACTION);
            assertThat(analysis.getDescription() + analysis.getAction())
                    .as("no path in the report")
                    .doesNotContain(base.toString())
                    .doesNotContain(base.getFileName().toString())
                    .doesNotContain("relative/files");
        });
    }
}
