package gy.gov.moh.nphrl.labplatform.shared.internal;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.env.ConfigTreePropertySource;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;

/**
 * The secrets directory holds only the files {@code backend/ENVIRONMENT.md} names (privacy and security review of
 * M2-U1, note N1). {@code application.yaml} imports {@code optional:configtree:${LABPLATFORM_SECRETS_DIR:/run/secrets/}},
 * and every file in a config tree would become a setting named after the file: a stray {@code spring.profiles.active}
 * would switch the profile, {@code spring.config.import} would chain another import, a {@code logging.level...} file
 * could put query values in the logs, and {@code labplatform.security.jwt-secret} would outrank the {@code JWT_SECRET}
 * variable. Only {@link #ALLOWED_FILE_NAMES}, the "File" column of the "Secrets" table in {@code ENVIRONMENT.md}, may be
 * there ({@code EnvironmentDocTest} compares the two in both directions); a sub-folder counts as a file named
 * {@code folder.file} and is refused too, and so does a hidden file such as {@code .gitkeep}.
 *
 * <p><strong>Two lines.</strong> The first is {@link SecretsDirectoryResolver}: it checks a directory's names while
 * Spring Boot resolves the {@code configtree:} location, before anything is read from it (Codex round 2 on M2-U1,
 * finding 2). This class is the second: registered in {@code META-INF/spring.factories} under
 * {@code org.springframework.boot.EnvironmentPostProcessor} and ordered right after
 * {@link ConfigDataEnvironmentPostProcessor}, it checks every config tree property source that ended up in the
 * environment, whatever created it, before logging is initialised and before any bean is created.
 *
 * <p>A refusal names files only, never their contents.
 */
public final class SecretsDirectoryGuard implements EnvironmentPostProcessor, Ordered {

    /** The file names the secrets directory may hold: the "File" column of the "Secrets" table in ENVIRONMENT.md. */
    public static final Set<String> ALLOWED_FILE_NAMES =
            Set.of("JWT_SECRET", "SEED_USER_PASSWORD", "spring.datasource.password");

    /** Right after the config data post-processor, which adds the config tree property sources. */
    public static final int ORDER = ConfigDataEnvironmentPostProcessor.ORDER + 1;

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (source instanceof ConfigTreePropertySource tree) {
                refuseOthers(tree.getPropertyNames());
            }
        }
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    /**
     * Refuses an existing directory whose file names, listed with Spring Boot's own config tree rules (names only, no
     * content read), include one outside {@link #ALLOWED_FILE_NAMES}. A missing path, or one that is not a directory,
     * is left to Spring Boot.
     */
    static void check(Path directory) {
        if (Files.isDirectory(directory)) {
            refuseOthers(new ConfigTreePropertySource("secrets directory names", directory).getPropertyNames());
        }
    }

    private static void refuseOthers(String[] names) {
        Set<String> refused = new TreeSet<>();
        for (String name : names) {
            if (!ALLOWED_FILE_NAMES.contains(name)) {
                refused.add(name);
            }
        }
        if (!refused.isEmpty()) {
            throw new SecretsDirectoryException("Files not allowed in the secrets directory: "
                    + String.join(", ", refused) + ". Only the file names in the \"File\" column of the \"Secrets\""
                    + " table in backend/ENVIRONMENT.md may be there ("
                    + String.join(", ", new TreeSet<>(ALLOWED_FILE_NAMES))
                    + "); remove the others. File contents are never shown.");
        }
    }

    /** The start was stopped by the secrets directory. Fixed text and file names only, never a value. */
    public static final class SecretsDirectoryException extends IllegalStateException {

        SecretsDirectoryException(String message) {
            super(message);
        }
    }
}
