package gy.gov.moh.nphrl.labplatform;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModule;
import org.springframework.modulith.core.ApplicationModules;

/** Verifies Spring Modulith module boundaries (no cycles, no access to other modules' internals). */
class ModularityTests {

    private final ApplicationModules modules = ApplicationModules.of(LabPlatformApplication.class);

    @Test
    void verifiesModularStructure() {
        modules.verify();
    }

    /** The synthetic seed is dev tooling (plan S1.9): it may use other modules, but no module may use it. */
    @Test
    void noModuleDependsOnTheSeedModule() {
        ApplicationModule seed = modules.getModuleByName("seed").orElseThrow();

        assertThat(modules.stream().filter(module -> !module.equals(seed)))
                .isNotEmpty()
                .allSatisfy(
                        module -> assertThat(module.getAllDependencies(modules).contains(seed))
                                .as("%s depends on the seed module", module.getIdentifier())
                                .isFalse());
        // The seed itself really does use other modules (so the check above is not vacuous for it).
        assertThat(seed.getAllDependencies(modules).containsModuleNamed("config"))
                .isTrue();
        noClasses()
                .that()
                .resideOutsideOfPackage("gy.gov.moh.nphrl.labplatform.seed..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("gy.gov.moh.nphrl.labplatform.seed..")
                .check(new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                        .importPackages("gy.gov.moh.nphrl.labplatform"));
    }
}
