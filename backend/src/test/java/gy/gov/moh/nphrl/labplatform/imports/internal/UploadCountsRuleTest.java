package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * No production class reaches {@link UploadCounts}' two seams for tests (main-application plan 5c, step S5.10r, Erratum
 * 6's E176; review round 1 of unit S5-U4g): a production caller of {@link UploadCounts#forgetAll()} would switch off the
 * limit on one person's uploads, and one of {@link UploadCounts#people()} would learn who uploaded lately. Read from the
 * production class files, test classes left out; <b>calls and method references alike</b>, which ArchUnit keeps apart
 * ({@code getMethodCallsFromSelf}, {@code getMethodReferencesFromSelf}). {@link UploadCounts} is final, so no subclass can
 * be the way round.
 *
 * <p><b>What it cannot see</b>, left to review: a call by reflection, and a new production method inside
 * {@link UploadCounts} that clears or hands out the map itself.
 */
class UploadCountsRuleTest {

    /** The seams that only tests may reach. */
    static final Set<String> TEST_ONLY = Set.of("forgetAll", "people");

    @Test
    void noProductionClassReachesTheSeamsForTests() {
        JavaClasses production = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("gy.gov.moh.nphrl.labplatform");
        assertThat(production.contain(UploadCounts.class))
                .as("the production classes are read")
                .isTrue();

        assertThat(accessors(production))
                .as("production classes that reach a test-only seam of UploadCounts")
                .isEmpty();
    }

    /** The control: the rule finds the test sources' caller, so a rule that matched nothing fails. */
    @Test
    void theRuleFindsTheTestCaller() {
        JavaClasses tests = new ClassFileImporter().importClasses(UploadCountsTest.class, UploadCounts.class);

        assertThat(accessors(tests)).containsExactly(UploadCountsTest.class.getName());
    }

    /** The control for method references: a class that only takes one is found too. */
    @Test
    void theRuleFindsAMethodReference() {
        JavaClasses tests = new ClassFileImporter().importClasses(TakesAReference.class, UploadCounts.class);

        assertThat(accessors(tests)).containsExactly(TakesAReference.class.getName());
    }

    /** The control for the other seam: a class that only reads the people is found too. */
    @Test
    void theRuleFindsAReaderOfThePeople() {
        JavaClasses tests = new ClassFileImporter().importClasses(ReadsThePeople.class, UploadCounts.class);

        assertThat(accessors(tests)).containsExactly(ReadsThePeople.class.getName());
    }

    /** Takes a reference to {@code forgetAll} and calls nothing. */
    static final class TakesAReference {
        Runnable forget(UploadCounts counts) {
            return counts::forgetAll;
        }
    }

    /** Calls {@code people} and nothing else of the counts. */
    static final class ReadsThePeople {
        int recent(UploadCounts counts) {
            return counts.people().size();
        }
    }

    /** The classes that call one of the seams or take a reference to it, each once. */
    static List<String> accessors(JavaClasses classes) {
        return classes.stream()
                .flatMap(type -> Stream.<JavaAccess<?>>concat(
                        type.getMethodCallsFromSelf().stream(), type.getMethodReferencesFromSelf().stream()))
                .filter(access -> TEST_ONLY.contains(access.getTarget().getName())
                        && access.getTargetOwner().isEquivalentTo(UploadCounts.class))
                .map(access -> access.getOriginOwner().getName())
                .distinct()
                .sorted()
                .toList();
    }
}
