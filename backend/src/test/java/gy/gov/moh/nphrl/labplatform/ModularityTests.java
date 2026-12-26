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
        // Plan 5c (l), S5.3: the seed's reset deletes the synthetic loads through imports.SyntheticLoads.
        assertThat(seed.getAllDependencies(modules).containsModuleNamed("imports"))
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
     * Interpretation settings are resolved on the {@code results} side, never by the config loader (main-application
     * plan, stage 7, step M7.1, design choice (b), finding 17): {@code results} depends on {@code config}, so
     * {@code config} must not depend on {@code results}.
     */
    @Test
    void theConfigModuleDoesNotDependOnTheResultsModule() {
        ApplicationModule config = modules.getModuleByName("config").orElseThrow();
        ApplicationModule results = modules.getModuleByName("results").orElseThrow();

        assertThat(config.getAllDependencies(modules).containsModuleNamed("results"))
                .as("config depends on results")
                .isFalse();
        // The other direction exists (so the check above guards a real cycle).
        assertThat(results.getAllDependencies(modules).containsModuleNamed("config"))
                .isTrue();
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

    /**
     * Plan S5.3: the imports module may depend on exactly identity, config, jobs, shared, results and accessioning;
     * never on audit, files or analytics (figures after a load are analytics' own concern). {@link #verifiesModularStructure}
     * holds the module to its declaration; this holds the declaration to the plan.
     */
    @Test
    void theImportsModuleDeclaresExactlyThePlansDependencies() throws ClassNotFoundException {
        org.springframework.modulith.ApplicationModule declaration = Class.forName(
                        "gy.gov.moh.nphrl.labplatform.imports.package-info")
                .getAnnotation(org.springframework.modulith.ApplicationModule.class);

        assertThat(declaration.allowedDependencies())
                .containsExactlyInAnyOrder("identity", "config", "jobs", "shared", "results", "accessioning");
        ApplicationModule imports = modules.getModuleByName("imports").orElseThrow();
        for (String forbidden : java.util.List.of("audit", "files", "analytics", "seed")) {
            assertThat(imports.getAllDependencies(modules).containsModuleNamed(forbidden))
                    .as("imports depends on %s", forbidden)
                    .isFalse();
        }
    }
}
