package gy.gov.moh.nphrl.labplatform.shared.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import gy.gov.moh.nphrl.labplatform.shared.internal.SecretsDirectoryGuard.SecretsDirectoryException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * {@link SecretsDirectoryFailureAnalyzer} (main-application plan, Amendment 22, change (d), step M2.6q), on a refusal
 * of the secrets directory's own check: the description is the refusal's message, fixed text and the file names found
 * (a deliberate disclosure of metadata); the action points to {@code ENVIRONMENT.md}'s Secrets table. The expected
 * texts are written out here.
 */
class SecretsDirectoryFailureAnalyzerTest {

    private final SecretsDirectoryFailureAnalyzer analyzer = new SecretsDirectoryFailureAnalyzer();

    @Test
    void theDescriptionNamesTheFilesFoundAndTheActionTheSecretsTable(@TempDir Path directory) throws IOException {
        Files.writeString(directory.resolve("not-a-secret.txt"), "ordinary");
        Files.writeString(directory.resolve("JWT_SECRET"), "ordinary");
        SecretsDirectoryException refusal =
                catchThrowableOfType(SecretsDirectoryException.class, () -> SecretsDirectoryGuard.check(directory));
        assertThat(refusal).as("the check refuses the directory").isNotNull();

        FailureAnalysis analysis = analyzer.analyze(new IllegalStateException("a wrapper", refusal));

        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription())
                .isEqualTo("Files not allowed in the secrets directory: not-a-secret.txt. Only the file names in the"
                        + " \"File\" column of the \"Secrets\" table in backend/ENVIRONMENT.md may be there"
                        + " (JWT_SECRET, SEED_USER_PASSWORD, spring.datasource.password); remove the others. File"
                        + " contents are never shown.")
                .doesNotContain("ordinary");
        assertThat(analysis.getAction())
                .isEqualTo("Remove the files the description names from the secrets directory"
                        + " (LABPLATFORM_SECRETS_DIR, /run/secrets/ by default). Only the file names in the \"File\""
                        + " column of the \"Secrets\" table in backend/ENVIRONMENT.md may be there.");
    }

    @Test
    void anotherFailureIsNotAnalyzed() {
        assertThat(analyzer.analyze(new IllegalStateException("not the secrets directory")))
                .isNull();
    }

    /** Registered in this module's {@code META-INF/spring.factories} under Spring Boot's failure analyzer key. */
    @Test
    void theAnalyzerIsRegistered() throws IOException {
        assertThat(YamlSyntaxFailureAnalyzerTest.registeredAnalyzers())
                .contains(SecretsDirectoryFailureAnalyzer.class.getName());
    }
}
