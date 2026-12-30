package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.env.Profiles;
import org.springframework.mock.env.MockEnvironment;

/**
 * The one synthetic-profiles rule (plan Amendment 27, Errata 1, E6; A27-U0): {@code (dev | demo | ci) & !prod}, held
 * by {@link SyntheticProfiles} alone and asked by the config loader and the seed.
 */
class SyntheticProfilesTest {

    private static final String CONFIG_LOADER = "gy.gov.moh.nphrl.labplatform.config.internal.ConfigLoader";
    private static final String SEED_RUNNER = "gy.gov.moh.nphrl.labplatform.seed.internal.SyntheticSeedRunner";

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("gy.gov.moh.nphrl.labplatform");

    private static final Pattern WHITESPACE = Pattern.compile("\\s");

    static Stream<Arguments> profiles() {
        return Stream.of(
                Arguments.of(new String[] {}, false),
                Arguments.of(new String[] {"default"}, false),
                Arguments.of(new String[] {"test"}, false),
                Arguments.of(new String[] {"prod"}, false),
                Arguments.of(new String[] {"prod", "dev"}, false),
                Arguments.of(new String[] {"demo", "prod"}, false),
                Arguments.of(new String[] {"ci", "prod"}, false),
                Arguments.of(new String[] {"dev"}, true),
                Arguments.of(new String[] {"demo"}, true),
                Arguments.of(new String[] {"ci"}, true),
                Arguments.of(new String[] {"test", "ci"}, true),
                Arguments.of(new String[] {"demo", "dev"}, true));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("profiles")
    void syntheticDataIsAllowedOnlyUnderDevDemoOrCiAndNeverWithProd(String[] active, boolean allowed) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(active);

        assertThat(SyntheticProfiles.allow(environment)).isEqualTo(allowed);
    }

    /**
     * The expression is written once: no other production class holds it in its bytecode (a copy would be a string
     * constant there; the callers name no constant of {@link SyntheticProfiles}, which the compiler would inline).
     * Spaces do not count: a copy spaced differently is a copy too.
     *
     * <p>Stated limit (code review of A27-U0, round 3, finding 5): the scan sees this one textual order only. A
     * reordered copy ({@code !prod & (dev | demo | ci)}), a split rule ({@code @Profile({"dev", "demo", "ci"})} with a
     * separate prod check) or {@code matchesProfiles("dev", "demo", "ci")} passes it, and is left to code review.
     */
    @Test
    void theExpressionIsHeldBySyntheticProfilesAlone() throws IOException {
        assertThat(holding(PRODUCTION)).containsExactly(SyntheticProfiles.class.getName());
    }

    /**
     * The scan compares with whitespace removed on both sides (code review of A27-U0, round 1, finding 7): a copy
     * written without spaces, or with more of them, is found as surely as an exact one.
     */
    @Test
    void aCopySpacedDifferentlyIsFoundToo() throws IOException {
        JavaClasses copies = new ClassFileImporter()
                .importClasses(ExactCopy.class, CopyWithoutSpaces.class, CopyWithMoreSpaces.class, NotACopy.class);

        assertThat(holding(copies))
                .containsExactlyInAnyOrder(
                        ExactCopy.class.getName(),
                        CopyWithoutSpaces.class.getName(),
                        CopyWithMoreSpaces.class.getName());
    }

    /** Test-only: an exact copy of the expression. */
    static final class ExactCopy {
        Profiles rule() {
            return Profiles.of("(dev | demo | ci) & !prod");
        }
    }

    /** Test-only: the expression without its spaces. */
    static final class CopyWithoutSpaces {
        Profiles rule() {
            return Profiles.of("(dev|demo|ci)&!prod");
        }
    }

    /** Test-only: the expression with more spaces, a tab among them. */
    static final class CopyWithMoreSpaces {
        Profiles rule() {
            return Profiles.of("( dev |  demo | ci )\t&  !prod");
        }
    }

    /** Test-only: a different rule (the dev users' seeder's), which is not a copy. */
    static final class NotACopy {
        Profiles rule() {
            return Profiles.of("(dev | demo | ci) & !test & !prod");
        }
    }

    @Test
    void theConfigLoaderAndTheSeedAskTheOneRule() {
        for (String caller : List.of(CONFIG_LOADER, SEED_RUNNER)) {
            assertThat(PRODUCTION.get(caller).getMethodCallsFromSelf())
                    .as(caller)
                    .anyMatch(call -> call.getTarget().getOwner().getName().equals(SyntheticProfiles.class.getName())
                            && call.getTarget().getName().equals("allow"));
        }
    }

    /** The classes among {@code classes} whose bytecode holds the expression, whitespace removed on both sides. */
    private static Set<String> holding(JavaClasses classes) throws IOException {
        Set<String> holding = new TreeSet<>();
        for (JavaClass javaClass : classes) {
            if (bytecodeContains(javaClass, SyntheticProfiles.EXPRESSION)) {
                holding.add(javaClass.getName());
            }
        }
        return holding;
    }

    private static boolean bytecodeContains(JavaClass javaClass, String text) throws IOException {
        URI uri = javaClass.getSource().orElseThrow().getUri();
        try (InputStream in = uri.toURL().openStream()) {
            String bytecode = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
            return withoutWhitespace(bytecode).contains(withoutWhitespace(text));
        }
    }

    private static String withoutWhitespace(String text) {
        return WHITESPACE.matcher(text).replaceAll("");
    }
}
