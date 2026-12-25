package gy.gov.moh.nphrl.labplatform.shared.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.env.ConfigTreePropertySource;

/**
 * A secrets directory named through a path with a parent element ({@code <tmp>/a/../secrets}) is read (plan Amendment
 * 24, change (f), step F.2). Since Spring Boot 4.1.3, {@code ConfigTreePropertySource} tests a {@code ..} element on
 * the path RELATIVE to the directory, so such a directory yields its files; on 4.1.2 it tested the whole path, and the
 * directory yielded nothing. Both {@code a} and {@code secrets} are created, so the path resolves on every operating
 * system; it is not normalised.
 *
 * <p>The positive case beside {@code SecretsDirectoryGuardTest}'s refusal through the same kind of path: the directory
 * holds only {@code JWT_SECRET}, whose content is a synthetic marker with no trailing line break. The guard accepts it,
 * and the value is really loaded, not silently left out. The marker is never printed (the comparisons are booleans).
 * Fault 5 (i) of step F.2 runs this class on Spring Boot 4.1.2: the value case fails (the property is absent), the
 * guard case stays green.
 */
class ConfigTreeParentPathTest {

    private static final String MARKER = "planted-parent-path-marker-zz48";

    @Test
    void theGuardAcceptsADirectoryHoldingOnlyAnAllowedFile(@TempDir Path root) throws IOException {
        Path secrets = throughAParentElement(root);

        assertThat(catchThrowable(() -> SecretsDirectoryGuard.check(secrets)))
                .as("the guard's check of %s", root.relativize(secrets))
                .isNull();
    }

    @Test
    void theValueIsLoadedThroughAParentElement(@TempDir Path root) throws IOException {
        Path secrets = throughAParentElement(root);

        Object value = new ConfigTreePropertySource("secrets", secrets).getProperty("JWT_SECRET");

        assertThat(MARKER.equals(String.valueOf(value)))
                .as("JWT_SECRET read from %s equals the planted value", root.relativize(secrets))
                .isTrue();
    }

    /** {@code <root>/a/../secrets}, with {@code a} and {@code secrets} created and {@code JWT_SECRET} written. */
    private static Path throughAParentElement(Path root) throws IOException {
        Files.createDirectories(root.resolve("a"));
        Path real = Files.createDirectories(root.resolve("secrets"));
        Files.writeString(real.resolve("JWT_SECRET"), MARKER);
        Path named = root.resolve("a").resolve("..").resolve("secrets");
        assertThat(named.toString()).as("the path keeps its parent element").contains("..");
        return named;
    }
}
