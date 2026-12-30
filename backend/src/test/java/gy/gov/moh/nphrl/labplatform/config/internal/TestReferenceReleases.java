package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.Set;
import java.util.TreeSet;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * Test-only access to the config module's release reader ({@link ReferenceReleaseReader}) for tests in other packages
 * (main-application plan, stage 6, M6.1: {@code SharedDatabaseHygieneIT}), so they list the shipped releases exactly as
 * the loader reads them, never through a second reader. Like {@link TestIsolateVocabularies}.
 */
public final class TestReferenceReleases {

    private TestReferenceReleases() {}

    /**
     * Every release of the shipped configuration ({@code classpath:config/}) of every kind the loader reads as releases,
     * current and history, as {@code KIND/number} (the form of {@code reference_release.kind || '/' || release}).
     */
    public static Set<String> shipped() {
        Set<String> releases = new TreeSet<>();
        new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), "classpath:config/")
                .read()
                .forEach((kind, files) -> files.forEach(file -> releases.add(kind.name() + "/" + file.number())));
        return releases;
    }
}
