package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * No production class reaches {@link UploadCounts#forgetAll()} (main-application plan 5c, step S5.10r, Erratum 6's E176):
 * the seam is for test support only, and a production caller would switch off the limit on one person's uploads. Read from
 * the production class files, test classes left out; <b>calls and method references alike</b>, which ArchUnit keeps apart
 * ({@code getMethodCallsFromSelf}, {@code getMethodReferencesFromSelf}). A call by reflection is out of the rule's reach
 * and is left to review.
 */
class UploadCountsRuleTest {

    @Test
    void noProductionClassForgetsTheCounts() {
        JavaClasses production = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("gy.gov.moh.nphrl.labplatform");
        assertThat(production.contain(UploadCounts.class))
                .as("the production classes are read")
                .isTrue();

        assertThat(accessors(production))
                .as("production classes that access UploadCounts.forgetAll()")
                .isEmpty();
    }

    /** The control: the rule finds the test sources' caller, so a rule that matched nothing fails. */
    @Test
    void theRuleFindsTheTestCaller() {
        JavaClasses tests = new ClassFileImporter().importClasses(UploadCountsTest.class, UploadCounts.class);

        assertThat(accessors(tests)).containsExactly(UploadCountsTest.class.getName());
    }

    /** The classes that call the seam or take a reference to it, each once. */
    static List<String> accessors(JavaClasses classes) {
        return classes.stream()
                .flatMap(type -> Stream.<JavaAccess<?>>concat(
                        type.getMethodCallsFromSelf().stream(), type.getMethodReferencesFromSelf().stream()))
                .filter(access -> access.getTarget().getName().equals("forgetAll")
                        && access.getTargetOwner().isEquivalentTo(UploadCounts.class))
                .map(access -> access.getOriginOwner().getName())
                .distinct()
                .sorted()
                .toList();
    }
}
