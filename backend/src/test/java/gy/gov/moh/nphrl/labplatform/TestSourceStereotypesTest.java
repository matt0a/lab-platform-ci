package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringWriter;
import java.lang.reflect.Constructor;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Lookup;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.core.type.filter.TypeFilter;
import org.springframework.stereotype.Component;

/**
 * No class of the test sources is a Spring component unless Spring Boot's own test filter would leave it out (plan
 * M2.6f, Amendment 14, correction 1). The developer's lifted start goes through {@code TestLabPlatformApplication},
 * whose class path holds the test classes, and the application's component scan covers the whole package; test-only
 * components stay out of it because {@code spring-boot-test} registers {@code TestTypeExcludeFilter} for every
 * {@code SpringApplication} on that class path, and because the test sources hold no other component. This test keeps
 * the second true.
 *
 * <ul>
 *   <li><b>"Is a component"</b> is decided as Spring's component scan decides it: from the class file's annotation
 *       metadata with meta-annotations resolved ({@code isAnnotated(Component)}, so {@code @Configuration},
 *       {@code @RestController}, {@code @SpringBootApplication} and a home-made annotation that carries
 *       {@code @Component} all count), for a class that is independent and concrete (or abstract with a
 *       {@code @Lookup} method), as {@code ClassPathScanningCandidateComponentProvider.isCandidateComponent} requires.
 *   <li><b>"Would be left out"</b> is decided by Spring Boot 4.1.2's {@code TestTypeExcludeFilter} ITSELF (reached by
 *       reflection: the class is package-private): a {@code @TestComponent} (so every {@code @TestConfiguration}), a
 *       class carrying the test annotations it recognises, or a class nested in such a class. A file name ending in
 *       {@code Test} or {@code IT} is not a criterion.
 * </ul>
 *
 * The same method reads the real test classes ({@code target/test-classes}) and a planted tree compiled here with the
 * JDK's compiler: a top-level {@code @Component}, a top-level {@code @RestController}, a class carrying a composed
 * stereotype, a {@code @SpringBootApplication}, and a component nested in a class named {@code SomethingTest} that has no
 * recognised test annotation are each refused; a {@code @TestConfiguration} with a nested controller and a component
 * nested in a real test class are left out.
 */
class TestSourceStereotypesTest {

    private static final String FILTER_CLASS = "org.springframework.boot.test.context.filter.TestTypeExcludeFilter";

    @Test
    void noTestSourceClassIsAComponentThatSpringBootsTestFilterWouldNotLeaveOut() throws Exception {
        Path testClasses = NoAiServiceInMvpTest.moduleDirectory().resolve("target/test-classes");
        Result result = componentsNotLeftOut(testClasses, TestSourceStereotypesTest.class.getClassLoader());

        // Not vacuous: the test classes were read, and the test configurations were seen as components left out.
        assertThat(result.classesRead()).as("test classes read").isGreaterThanOrEqualTo(300);
        assertThat(result.leftOut())
                .as("components that the test filter leaves out")
                .contains(TestcontainersConfiguration.class.getName(), ScopingTestConfiguration.class.getName());
        assertThat(result.notLeftOut())
                .as("test-source components the test filter would NOT leave out")
                .isEmpty();
    }

    @Test
    void thePlantedComponentsAreRefusedAndTheTestOnesLeftOut(@TempDir Path directory) throws Exception {
        Path sources = directory.resolve("sources");
        Path classes = Files.createDirectories(directory.resolve("classes"));
        List<Path> files = new ArrayList<>();
        for (Map.Entry<String, String> source : PLANTED.entrySet()) {
            Path file = sources.resolve(source.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, source.getValue(), StandardCharsets.UTF_8);
            files.add(file);
        }
        compile(files, classes);

        Result result;
        try (URLClassLoader loader = new URLClassLoader(
                new URL[] {classes.toUri().toURL()}, TestSourceStereotypesTest.class.getClassLoader())) {
            result = componentsNotLeftOut(classes, loader);
        }

        assertThat(result.notLeftOut())
                .as("the planted components the test filter would not leave out")
                .containsExactlyInAnyOrder(
                        "planted.TopLevelComponent",
                        "planted.TopLevelController",
                        "planted.UsesHomeMadeStereotype",
                        "planted.PlantedApplication",
                        "planted.SomethingTest$NestedComponent");
        assertThat(result.leftOut())
                .as("the controls: a test configuration and what is nested in it, a component nested in a real test")
                .containsExactlyInAnyOrder(
                        "planted.PlantedTestConfiguration",
                        "planted.PlantedTestConfiguration$Inner",
                        "planted.RealTest$NestedInRealTest");
    }

    /** What a read of a class tree found: how many classes, and the components left out and not left out. */
    record Result(int classesRead, List<String> leftOut, List<String> notLeftOut) {}

    /** Reads every class file under {@code root} through {@code loader}, as Spring's scan and Spring Boot's filter do. */
    static Result componentsNotLeftOut(Path root, ClassLoader loader) throws Exception {
        MetadataReaderFactory factory = new CachingMetadataReaderFactory(loader);
        TypeFilter filter = testTypeExcludeFilter();
        List<String> leftOut = new ArrayList<>();
        List<String> notLeftOut = new ArrayList<>();
        int read = 0;
        List<Path> classFiles;
        try (Stream<Path> walk = Files.walk(root)) {
            classFiles = walk.filter(path -> path.toString().endsWith(".class"))
                    .filter(path -> !path.getFileName().toString().equals("module-info.class"))
                    .filter(path -> !path.getFileName().toString().equals("package-info.class"))
                    .toList();
        }
        for (Path file : classFiles) {
            String relative = root.relativize(file).toString().replace('\\', '/');
            String className =
                    relative.substring(0, relative.length() - ".class".length()).replace('/', '.');
            MetadataReader reader = factory.getMetadataReader(className);
            read++;
            AnnotationMetadata metadata = reader.getAnnotationMetadata();
            if (!isCandidateComponent(metadata)) {
                continue;
            }
            (filter.match(reader, factory) ? leftOut : notLeftOut).add(className);
        }
        return new Result(read, leftOut, notLeftOut);
    }

    /** As Spring's component scan: a {@code @Component} (meta-annotations resolved) that is a concrete, independent class. */
    private static boolean isCandidateComponent(AnnotationMetadata metadata) {
        return metadata.isAnnotated(Component.class.getName())
                && metadata.isIndependent()
                && (metadata.isConcrete()
                        || (metadata.isAbstract() && metadata.hasAnnotatedMethods(Lookup.class.getName())));
    }

    /** Spring Boot's own {@code TestTypeExcludeFilter} (package-private, so by reflection). */
    private static TypeFilter testTypeExcludeFilter() throws Exception {
        Class<?> type = Class.forName(FILTER_CLASS);
        Constructor<?> constructor = type.getDeclaredConstructor();
        constructor.setAccessible(true);
        return (TypeFilter) constructor.newInstance();
    }

    private static void compile(List<Path> files, Path classes) throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).as("the JDK's compiler (the tests run on a JDK)").isNotNull();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager fileManager =
                compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            Boolean compiled = compiler.getTask(
                            new StringWriter(),
                            fileManager,
                            diagnostics,
                            List.of(
                                    "-proc:none",
                                    "-encoding",
                                    "UTF-8",
                                    "-classpath",
                                    System.getProperty("java.class.path"),
                                    "-d",
                                    classes.toString()),
                            null,
                            fileManager.getJavaFileObjectsFromPaths(files))
                    .call();
            assertThat(compiled)
                    .as(
                            "the planted sources compile: %s",
                            diagnostics.getDiagnostics().stream()
                                    .map(diagnostic -> diagnostic.getMessage(Locale.ROOT))
                                    .toList())
                    .isTrue();
        }
    }

    /** The planted tree: five components the filter would not leave out, and three it would. */
    static final Map<String, String> PLANTED = Map.ofEntries(
            Map.entry("planted/TopLevelComponent.java", """
                    package planted;

                    @org.springframework.stereotype.Component
                    public class TopLevelComponent {}
                    """),
            Map.entry("planted/TopLevelController.java", """
                    package planted;

                    @org.springframework.web.bind.annotation.RestController
                    public class TopLevelController {}
                    """),
            Map.entry("planted/HomeMadeStereotype.java", """
                    package planted;

                    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
                    @java.lang.annotation.Target(java.lang.annotation.ElementType.TYPE)
                    @org.springframework.stereotype.Component
                    public @interface HomeMadeStereotype {}
                    """),
            Map.entry("planted/UsesHomeMadeStereotype.java", """
                    package planted;

                    @HomeMadeStereotype
                    public class UsesHomeMadeStereotype {}
                    """),
            Map.entry("planted/PlantedApplication.java", """
                    package planted;

                    @org.springframework.boot.autoconfigure.SpringBootApplication
                    public class PlantedApplication {}
                    """),
            Map.entry("planted/SomethingTest.java", """
                    package planted;

                    public class SomethingTest {

                        @org.springframework.stereotype.Component
                        public static class NestedComponent {}
                    }
                    """),
            Map.entry("planted/PlantedTestConfiguration.java", """
                    package planted;

                    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
                    public class PlantedTestConfiguration {

                        @org.springframework.web.bind.annotation.RestController
                        public static class Inner {}
                    }
                    """),
            Map.entry("planted/RealTest.java", """
                    package planted;

                    public class RealTest {

                        @org.junit.jupiter.api.Test
                        void aTest() {}

                        @org.springframework.stereotype.Component
                        public static class NestedInRealTest {}
                    }
                    """));
}
