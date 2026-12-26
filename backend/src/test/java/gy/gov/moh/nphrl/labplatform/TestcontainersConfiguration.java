package gy.gov.moh.nphrl.labplatform;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    /**
     * Opt-in, for investigating a throwaway stack only (plan S2.11): extra PostgreSQL server settings as
     * {@code name=value} pairs separated by commas, e.g.
     * {@code -Dlabplatform.test.postgres.settings=log_error_verbosity=default,jit=off}. A setting named here replaces
     * the default one of the same name. Unset (the default, and in every test run), nothing changes.
     */
    static final String SETTINGS_PROPERTY = "labplatform.test.postgres.settings";

    /**
     * Opt-in, for investigating a throwaway stack only (plan S2.11): another PostgreSQL 17 image tag, e.g.
     * {@code -Dlabplatform.test.postgres.image=postgres:17.6}. Unset, the image is {@code postgres:17}.
     */
    static final String IMAGE_PROPERTY = "labplatform.test.postgres.image";

    private static final String DEFAULT_IMAGE = "postgres:17";

    /** postgres:17, or a PostgreSQL 17 tag such as postgres:17.6 or postgres:17-bookworm, optionally pinned. */
    private static final Pattern POSTGRES_17 =
            Pattern.compile("postgres:17(?:[.-][A-Za-z0-9._-]+)?(?:@sha256:[0-9a-f]{64})?");

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgresContainer() {
        // Same terse server error log as compose.yaml; fsync=off is the Testcontainers default command.
        String image = image(System.getProperty(IMAGE_PROPERTY));
        return new PostgreSQLContainer(DockerImageName.parse(image)
                        .asCompatibleSubstituteFor(DEFAULT_IMAGE.split(":")[0]))
                .withCommand(command(System.getProperty(SETTINGS_PROPERTY, "")));
    }

    /** The image to run: postgres:17 when unset; only PostgreSQL 17 tags are accepted. */
    static String image(String requested) {
        if (requested == null || requested.isBlank()) {
            return DEFAULT_IMAGE;
        }
        String image = requested.trim();
        if (!POSTGRES_17.matcher(image).matches()) {
            throw new IllegalArgumentException(IMAGE_PROPERTY
                    + ": only postgres:17 or a postgres:17 tag (e.g. postgres:17.6) is allowed, got " + image);
        }
        return image;
    }

    /** {@code postgres -c fsync=off -c log_error_verbosity=terse}, with any extra settings applied. */
    static String[] command(String extraSettings) {
        Map<String, String> settings = new LinkedHashMap<>();
        settings.put("fsync", "off");
        settings.put("log_error_verbosity", "terse");
        for (String pair : extraSettings.split(",")) {
            String trimmed = pair.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int equals = trimmed.indexOf('=');
            if (equals <= 0) {
                throw new IllegalArgumentException(SETTINGS_PROPERTY + ": expected name=value, got " + trimmed);
            }
            settings.put(
                    trimmed.substring(0, equals).trim(),
                    trimmed.substring(equals + 1).trim());
        }
        List<String> command = new ArrayList<>();
        command.add("postgres");
        settings.forEach((name, value) -> {
            command.add("-c");
            command.add(name + "=" + value);
        });
        return command.toArray(String[]::new);
    }
}
