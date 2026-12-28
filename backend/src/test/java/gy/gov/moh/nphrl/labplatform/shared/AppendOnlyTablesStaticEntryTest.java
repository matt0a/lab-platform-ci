package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link AppendOnlyTables} initialises with a class B entry declared in its own {@code CLASS_B}, as production code
 * holds one (stage 6's M6.1 adds the first). Static fields are initialised in declaration order, and a {@code ClassB}
 * checks its name against a pattern of the same class: declared after {@code CLASS_B}, the pattern was still null when
 * the first entry was built, and every use of the class failed. No other test saw it: the list was empty on this
 * branch, and every other test builds its {@code ClassB} entries after the class is initialised (the injected lists of
 * {@code AppendOnlyTablesTest} and {@code SeedResetAppendOnlyIT}), never during it.
 *
 * <p>The case compiles a copy of the class from its own source, with one more entry at the head of {@code CLASS_B},
 * into a folder of the test's own, and initialises it in a class loader of its own (so the class the other tests use
 * is not touched). Container-free.
 */
class AppendOnlyTablesStaticEntryTest {

    private static final String SOURCE = "src/main/java/gy/gov/moh/nphrl/labplatform/shared/AppendOnlyTables.java";

    private static final String PROBE = "new ClassB(\"probe_static_history\", true)";

    @Test
    void aStaticClassBEntryInitialisesWithTheClass(@TempDir Path directory) throws Exception {
        String text = Files.readString(Path.of(SOURCE), StandardCharsets.UTF_8);
        String withEntry = text.contains("CLASS_B = List.of();")
                ? text.replace("CLASS_B = List.of();", "CLASS_B = List.of(" + PROBE + ");")
                : text.replace("CLASS_B = List.of(", "CLASS_B = List.of(" + PROBE + ", ");
        assertThat(withEntry).as("the probe entry was added to CLASS_B").contains(PROBE);

        Path copy = directory.resolve("src").resolve(SOURCE.substring(SOURCE.indexOf("gy/")));
        Files.createDirectories(copy.getParent());
        Files.writeString(copy, withEntry, StandardCharsets.UTF_8);
        Path classes = Files.createDirectories(directory.resolve("classes"));
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).as("a JDK compiler").isNotNull();
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        int result = compiler.run(null, null, errors, "-d", classes.toString(), copy.toString());
        assertThat(result)
                .as("the copy compiles: " + errors.toString(StandardCharsets.UTF_8))
                .isZero();

        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {classes.toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
            Class<?> copied = Class.forName(AppendOnlyTables.class.getName(), true, loader);
            assertThat(copied).as("the copy, not the class under test").isNotSameAs(AppendOnlyTables.class);
            List<?> classB = (List<?>) copied.getField("CLASS_B").get(null);
            assertThat(classB).as("CLASS_B, initialised with the class").isNotEmpty();
            assertThat(classB.getFirst()).hasToString("ClassB[table=probe_static_history, seeded=true]");
        }
    }
}
