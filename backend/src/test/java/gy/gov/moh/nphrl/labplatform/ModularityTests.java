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

    /**
     * The retention module (main-application plan, section 5d, part (g); step M4.16a): it depends on {@code identity}
     * and {@code shared} only (its declared set), and no module depends on it, because a retention target implements
     * {@code shared.RetentionTarget} and reads no setting: "no arrow into retention".
     */
    @Test
    void noModuleDependsOnTheRetentionModule() {
        ApplicationModule retention = modules.getModuleByName("retention").orElseThrow();

        assertThat(modules.stream().filter(module -> !module.equals(retention)))
                .isNotEmpty()
                .allSatisfy(
                        module -> assertThat(module.getAllDependencies(modules).contains(retention))
                                .as("%s depends on the retention module", module.getIdentifier())
                                .isFalse());
        // The module really does use the two it declares (so its declared set is not vacuous).
        assertThat(retention.getAllDependencies(modules).containsModuleNamed("identity"))
                .isTrue();
        assertThat(retention.getAllDependencies(modules).containsModuleNamed("shared"))
                .isTrue();
    }
}
