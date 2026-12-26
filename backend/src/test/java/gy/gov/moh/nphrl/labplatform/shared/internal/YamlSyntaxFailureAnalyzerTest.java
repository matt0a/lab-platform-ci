package gy.gov.moh.nphrl.labplatform.shared.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import gy.gov.moh.nphrl.labplatform.shared.logging.MalformedYaml;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerAssertions;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.composer.ComposerException;
import org.yaml.snakeyaml.constructor.DuplicateKeyException;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.parser.ParserException;
import org.yaml.snakeyaml.scanner.ScannerException;

/**
 * {@link YamlSyntaxFailureAnalyzer} (main-application plan, Amendment 22, change (d), step M2.6q), on SnakeYAML's own
 * exceptions of each kind the configuration loader can throw: the scanner's, the parser's, the composer's and a
 * duplicate key (the constructor's), made by parsing the synthetic files {@link MalformedYaml} writes into a temporary
 * folder, each with a plain marker and a patient code on its failing line. The description holds the exception's simple class name, the
 * line and the column (from 1), and neither marker; the expected texts are written out here.
 */
class YamlSyntaxFailureAnalyzerTest {

    private final YamlSyntaxFailureAnalyzer analyzer = new YamlSyntaxFailureAnalyzer();

    @ParameterizedTest
    @CsvSource({
        "SCANNER,   ScannerException,      3, 16",
        "PARSER,    ParserException,       3, 1",
        "COMPOSER,  ComposerException,     3, 17",
        "DUPLICATE, DuplicateKeyException, 3, 3"
    })
    void theDescriptionHoldsTheKindTheLineAndTheColumnAndNoTextOfTheLine(
            MalformedYaml.Kind file, String kind, int line, int column, @TempDir Path directory) throws IOException {
        MarkedYAMLException failure = parse(directory, file);
        assertThat(failure.getClass().getSimpleName())
                .as("the kind SnakeYAML throws for %s", file)
                .isEqualTo(kind);

        FailureAnalysis analysis = analyzer.analyze(new IllegalStateException("a wrapper", failure));

        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription())
                .isEqualTo("A configuration file could not be read as YAML (" + kind + ") at line " + line + ", column "
                        + column + ". The text of that line is not shown.");
        MarkerAssertions.lacks(analysis.getDescription(), SyntheticMarkers.YAML_FAILURE_VALUES);
        MarkerAssertions.lacks(analysis.getAction(), SyntheticMarkers.YAML_FAILURE_VALUES);
        // Every default location of Spring Boot 4.1.2 (ConfigDataEnvironment, lines 82-83): classpath:/ and
        // classpath:/config/, then ./, ./config/ and ./config/*/ (second reader of M2-U2c, finding 3). Written out
        // up to the three configuration settings the action names, and from its last sentence on: the settings'
        // names are configuration literals that DotEnvStandInScanTest allows in listed files only, and its list is
        // full (Map.of's ten entries). Both extensions of Spring Boot's YAML loader, and a changed configuration name,
        // said in words (code review of M2-U2c, round 1, suggestion 1).
        assertThat(analysis.getAction())
                .startsWith("Correct the YAML of the configuration files the application reads: application.yaml or"
                        + " application.yml and, for each active profile, application-<profile>.yaml or"
                        + " application-<profile>.yml, in the application itself (at its root and in its config/"
                        + " folder) and in the folders Spring Boot looks in next to it (./, ./config/ and each folder"
                        + " directly under ./config/), and any file named by ")
                .endsWith(". If another configuration name is set in place of application, the files carry that name"
                        + " instead. The line and column are those of the file that could not be read.");
    }

    /** Not vacuous: the markers ARE in what the analyzer never reads (the message, and for two kinds the problem). */
    @Test
    void theMarkersAreInTheExceptionsOwnTextsWhichTheAnalyzerNeverReads(@TempDir Path directory) throws IOException {
        MarkerAssertions.holds(
                parse(directory, MalformedYaml.Kind.SCANNER).getMessage(), SyntheticMarkers.YAML_FAILURE_NOTE);
        MarkerAssertions.holds(
                parse(directory, MalformedYaml.Kind.COMPOSER).getProblem(), SyntheticMarkers.YAML_FAILURE_NOTE);
        MarkerAssertions.holds(
                parse(directory, MalformedYaml.Kind.DUPLICATE).getProblem(), SyntheticMarkers.YAML_FAILURE_VALUES);
    }

    @Test
    void anotherFailureIsNotAnalyzed() {
        assertThat(analyzer.analyze(new IllegalStateException("not YAML"))).isNull();
    }

    /** Registered in this module's {@code META-INF/spring.factories} under Spring Boot's failure analyzer key. */
    @Test
    void theAnalyzerIsRegistered() throws IOException {
        assertThat(registeredAnalyzers()).contains(YamlSyntaxFailureAnalyzer.class.getName());
    }

    /**
     * Writes the file of {@code file} into {@code directory} and parses it as Spring Boot's loader would (duplicate keys
     * refused).
     */
    static MarkedYAMLException parse(Path directory, MalformedYaml.Kind file) throws IOException {
        Path written = MalformedYaml.write(directory.resolve(file.name().toLowerCase(Locale.ROOT) + ".yaml"), file);
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        Yaml yaml = new Yaml(options);
        MarkedYAMLException failure;
        try (Reader in = Files.newBufferedReader(written, StandardCharsets.UTF_8)) {
            failure = catchThrowableOfType(MarkedYAMLException.class, () -> {
                for (Object ignored : yaml.loadAll(in)) {
                    // Every document is read, so that a failure in any of them is thrown.
                }
            });
        }
        assertThat(failure).as("%s fails to parse", file).isNotNull();
        assertThat(List.of(
                        ScannerException.class,
                        ParserException.class,
                        ComposerException.class,
                        DuplicateKeyException.class))
                .anyMatch(type -> type.isInstance(failure));
        return failure;
    }

    /** Every failure analyzer named in a {@code META-INF/spring.factories} on the class path. */
    static List<String> registeredAnalyzers() throws IOException {
        List<String> registered = new ArrayList<>();
        for (URL url : Collections.list(
                YamlSyntaxFailureAnalyzerTest.class.getClassLoader().getResources("META-INF/spring.factories"))) {
            Properties factories = new Properties();
            try (InputStream in = url.openStream()) {
                factories.load(in);
            }
            String analyzers = factories.getProperty(FailureAnalyzer.class.getName());
            if (analyzers != null) {
                Arrays.stream(analyzers.split(",")).map(String::strip).forEach(registered::add);
            }
        }
        return registered;
    }
}
