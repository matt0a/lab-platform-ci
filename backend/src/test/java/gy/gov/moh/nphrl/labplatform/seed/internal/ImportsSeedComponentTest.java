package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.imports.SyntheticLoads;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.Order;

/**
 * The seed's imports component (main-application plan 5c (l), S5.3), without a database: its place among the
 * components, what it reports, and the two rules it shares with the imports module, pinned to the seed's own constants
 * (the imports module may not depend on the seed, so {@link SyntheticLoads} holds copies).
 */
class ImportsSeedComponentTest {

    @Test
    void itSitsAfterMicrobiologyAndBeforeTheClinicalDataSoAResetRemovesLoadsBeforeSamples() {
        assertThat(ImportsSeedComponent.class.getAnnotation(Order.class).value())
                .isEqualTo(ImportsSeedComponent.ORDER)
                .isEqualTo(120)
                .isGreaterThan(ClinicalSeed.ORDER)
                .isLessThan(MicroSeed.ORDER);
    }

    @Test
    void itSeedsNothingAndReportsWhatItsResetDeleted() {
        SyntheticLoads loads = () -> new SyntheticLoads.Deleted(5, 2);
        ImportsSeedComponent component = new ImportsSeedComponent(null, loads);

        assertThat(component.name()).isEqualTo("imports");
        assertThat(component.seed(null)).containsExactly(Map.entry(ImportsSeedComponent.LOADS, 0L));
        assertThat(component.deleteSynthetic())
                .containsExactly(
                        Map.entry(ImportsSeedComponent.STAGED_ROWS, 5L), Map.entry(ImportsSeedComponent.LOADS, 2L));
    }

    @Test
    void theImportsModulesCopiesOfTheSeedsRulesEqualTheSeeds() {
        assertThat(SyntheticLoads.SEED_SCOPE_REASON).isEqualTo(SeedJdbc.SCOPE_REASON);
        assertThat(SyntheticLoads.RESET_PROFILES).isEqualTo(SyntheticSeedRunner.RESET_PROFILES);
    }
}
