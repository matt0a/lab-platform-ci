package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Only tests implement {@link UploadHooks} (code review of unit S5-U4d, round 1, finding 9; the main session's
 * condition for the package-private interface): {@link ImportService} calls every bean of the type on every upload,
 * every data row included, so a production class implementing it would run silently in the request. Read from the
 * production class files of the application (test classes left out).
 */
class UploadHooksRuleTest {

    @Test
    void noProductionClassImplementsUploadHooks() {
        JavaClasses production = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("gy.gov.moh.nphrl.labplatform");

        assertThat(implementers(production))
                .as("production classes implementing UploadHooks")
                .isEmpty();
    }

    /** The control: the same rule finds the test sources' implementation, so a rule that matched nothing fails. */
    @Test
    void theRuleFindsTheTestImplementation() {
        JavaClasses tests = new ClassFileImporter().importClasses(UploadProbes.ArmedHooks.class, UploadHooks.class);

        assertThat(implementers(tests)).containsExactly(UploadProbes.ArmedHooks.class.getName());
    }

    static List<String> implementers(JavaClasses classes) {
        return classes.stream()
                .filter(type -> !type.isInterface())
                .filter(type -> type.isAssignableTo(UploadHooks.class))
                .map(JavaClass::getName)
                .sorted()
                .toList();
    }
}
