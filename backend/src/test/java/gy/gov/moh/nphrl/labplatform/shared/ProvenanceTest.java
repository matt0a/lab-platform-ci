package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;
import org.springframework.mock.env.MockEnvironment;

/**
 * The type of the synthetic flag (main-application plan, section 5d, step M4.30): the entities' converter, the reading
 * of a stored row, the binding to a native statement, the import's statement, and that code of another package which
 * names a value, passes a {@code boolean} for one or constructs one does not compile.
 */
class ProvenanceTest {

    // ---- (1) the converter ----

    @Test
    void theConverterMapsBothWaysAndKeepsNull() {
        Provenance.DbConverter converter = new Provenance.DbConverter();

        assertThat(converter.convertToDatabaseColumn(Provenance.SYNTHETIC)).isTrue();
        assertThat(converter.convertToDatabaseColumn(Provenance.REAL)).isFalse();
        assertThat(converter.convertToDatabaseColumn(null)).isNull();
        assertThat(converter.convertToEntityAttribute(true)).isSameAs(Provenance.SYNTHETIC);
        assertThat(converter.convertToEntityAttribute(false)).isSameAs(Provenance.REAL);
        assertThat(converter.convertToEntityAttribute(null)).isNull();
        assertThat(Provenance.SYNTHETIC.synthetic()).isTrue();
        assertThat(Provenance.REAL.synthetic()).isFalse();
    }

    // ---- (2) a stored row ----

    /** The other columns hold the opposite value, so a reading of any of them is seen. */
    @Test
    void aStoredRowIsReadByTheColumnsOwnLabel() throws SQLException {
        assertThat(Provenance.stored(row(true, false))).isSameAs(Provenance.SYNTHETIC);
        assertThat(Provenance.stored(row(false, true))).isSameAs(Provenance.REAL);
    }

    @Test
    void aStoredNullIsRefused() throws SQLException {
        ResultSet row = row(false, true);
        when(row.wasNull()).thenReturn(true);

        assertThatIllegalStateException()
                .isThrownBy(() -> Provenance.stored(row))
                .withMessage("The stored row does not say whether it is synthetic.");
    }

    private static ResultSet row(boolean flag, boolean others) throws SQLException {
        ResultSet row = mock(ResultSet.class);
        when(row.getBoolean("is_synthetic")).thenReturn(flag);
        when(row.getBoolean("synthetic")).thenReturn(others);
        when(row.getBoolean("enabled")).thenReturn(others);
        when(row.getBoolean(1)).thenReturn(others);
        return row;
    }

    // ---- (3) a native statement ----

    @Test
    void aStatementGetsTheValueUnderTheOneParameterName() {
        for (Provenance provenance : List.of(Provenance.REAL, Provenance.SYNTHETIC)) {
            StatementSpec statement = mock(StatementSpec.class);
            StatementSpec bound = mock(StatementSpec.class);
            when(statement.param("provenance", provenance.synthetic())).thenReturn(bound);

            assertThat(provenance.bindTo(statement)).isSameAs(bound);
            verify(statement).param("provenance", provenance.synthetic());
            verifyNoMoreInteractions(statement);
        }
    }

    // ---- (4) the import's statement ----

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("gy.gov.moh.nphrl.labplatform.shared.SyntheticProfilesTest#profiles")
    void theImportsStatementAgreesWithTheProfilesRule(String[] active, boolean allowed) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(active);

        assertThat(SyntheticProfiles.provenance(environment).synthetic())
                .isEqualTo(allowed)
                .isEqualTo(SyntheticProfiles.allow(environment));
    }

    // ---- (5) what does not compile outside the package ----

    /** The line of a planted source that must be refused ends with this comment. */
    private static final String PLANTED_LINE = "// planted";

    static Stream<Arguments> doors() {
        return Stream.of(
                Arguments.of("names a value", "compiler.err.not.def.public.cant.access", """
                        package planted;

                        import gy.gov.moh.nphrl.labplatform.shared.Provenance;

                        class Planted {
                            Object flag() {
                                return Provenance.REAL; // planted
                            }
                        }
                        """),
                Arguments.of("passes a boolean", "compiler.err.prob.found.req", """
                        package planted;

                        import gy.gov.moh.nphrl.labplatform.shared.Provenance;

                        class Planted {
                            void take(Provenance provenance) {}

                            void pass() {
                                take(true); // planted
                            }
                        }
                        """),
                Arguments.of("calls the constructor", "compiler.err.report.access", """
                        package planted;

                        import gy.gov.moh.nphrl.labplatform.shared.Provenance;

                        class Planted {
                            Object flag() {
                                return new Provenance(true); // planted
                            }
                        }
                        """));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("doors")
    void codeOfAnotherPackageCannotMakeAValue(String door, String error, String source, @TempDir Path directory)
            throws Exception {
        List<Diagnostic<? extends JavaFileObject>> errors = compile(source, directory);

        long plantedLine =
                source.lines().takeWhile(line -> !line.endsWith(PLANTED_LINE)).count() + 1;
        assertThat(errors).as(door).singleElement().satisfies(found -> {
            assertThat(found.getLineNumber()).isEqualTo(plantedLine);
            assertThat(found.getCode()).isEqualTo(error);
        });
    }

    /** The control: the same compilation accepts a class of another package that uses only the public methods. */
    @Test
    void codeOfAnotherPackageMayUseThePublicMethods(@TempDir Path directory) throws Exception {
        String source = """
                package planted;

                import gy.gov.moh.nphrl.labplatform.shared.Provenance;
                import java.sql.ResultSet;
                import java.sql.SQLException;
                import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;

                class Planted {
                    private Provenance kept;

                    boolean copy(ResultSet row, StatementSpec statement) throws SQLException {
                        kept = Provenance.stored(row);
                        kept.bindTo(statement);
                        return kept.synthetic();
                    }
                }
                """;

        assertThat(compile(source, directory)).isEmpty();
    }

    /** Compiles one source with the JDK's compiler, as {@code TestSourceStereotypesTest} does, and gives its errors. */
    private static List<Diagnostic<? extends JavaFileObject>> compile(String source, Path directory) throws Exception {
        Path file = Files.createDirectories(directory.resolve("planted")).resolve("Planted.java");
        Files.writeString(file, source, StandardCharsets.UTF_8);
        Path classes = Files.createDirectories(directory.resolve("classes"));
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).as("the JDK's compiler (the tests run on a JDK)").isNotNull();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        List<String> options = List.of(
                "-proc:none",
                "-encoding",
                "UTF-8",
                "-classpath",
                System.getProperty("java.class.path"),
                "-d",
                classes.toString());
        try (StandardJavaFileManager files =
                compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            compiler.getTask(
                            new StringWriter(),
                            files,
                            diagnostics,
                            options,
                            null,
                            files.getJavaFileObjectsFromPaths(List.of(file)))
                    .call();
        }
        return diagnostics.getDiagnostics().stream()
                .filter(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR)
                .toList();
    }
}
