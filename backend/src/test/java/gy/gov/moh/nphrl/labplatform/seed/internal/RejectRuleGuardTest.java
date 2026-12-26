package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The seed's reject-pattern filter, on hand-made sequences (lab-qc-statistics skill definitions). */
class RejectRuleGuardTest {

    @Test
    void oneReadingBeyond3SdRejectsAndExactly3SdDoesNot() {
        assertThat(RejectRuleGuard.rejects(List.of(), 3.01, List.of())).isTrue();
        assertThat(RejectRuleGuard.rejects(List.of(), -3.01, List.of())).isTrue();
        assertThat(RejectRuleGuard.rejects(List.of(), 3.0, List.of())).isFalse();
        // 1-2s is only a warning.
        assertThat(RejectRuleGuard.rejects(List.of(), 2.5, List.of())).isFalse();
    }

    @Test
    void twoConsecutiveBeyondTheSame2SdLimitAcrossRuns() {
        assertThat(RejectRuleGuard.acrossRun(List.of(2.1), 2.2)).containsExactly("2-2s");
        assertThat(RejectRuleGuard.acrossRun(List.of(-2.1), -2.2)).containsExactly("2-2s");
        assertThat(RejectRuleGuard.acrossRun(List.of(2.1), -2.2)).isEmpty();
        assertThat(RejectRuleGuard.acrossRun(List.of(2.0), 2.2)).isEmpty();
    }

    @Test
    void withinARunSameLimitAndRange() {
        assertThat(RejectRuleGuard.rejects(List.of(), 2.1, List.of(2.3))).isTrue();
        assertThat(RejectRuleGuard.rejects(List.of(), -2.1, List.of(2.3))).isTrue();
        assertThat(RejectRuleGuard.rejects(List.of(), 1.9, List.of(2.3))).isFalse();
    }

    @Test
    void fourBeyond1SdAndTenOnOneSide() {
        assertThat(RejectRuleGuard.acrossRun(List.of(1.2, 1.5, 1.1), 1.3)).containsExactly("4-1s");
        assertThat(RejectRuleGuard.acrossRun(List.of(1.2, 0.9, 1.1), 1.3)).isEmpty();
        List<Double> nine = List.of(0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9);
        assertThat(RejectRuleGuard.acrossRun(nine, 0.1)).containsExactly("10x");
        assertThat(RejectRuleGuard.acrossRun(nine, -0.1)).isEmpty();
        assertThat(RejectRuleGuard.acrossRun(nine, 0.0)).isEmpty();
    }

    @Test
    void aCandidateMustNotChangeAPlantedBlockThatFollows() {
        // Planted pair -2.3, -2.4: on its own it gives 2-2s on the second reading only.
        List<Double> pair = List.of(-2.3, -2.4);
        assertThat(RejectRuleGuard.disturbsPlanted(List.of(), 0.5, pair)).isFalse();
        // A reading below -2 just before would make the first planted reading a 2-2s too.
        assertThat(RejectRuleGuard.disturbsPlanted(List.of(), -2.1, pair)).isTrue();
        // Two readings below -1 before it would complete 4-1s on the second planted reading.
        assertThat(RejectRuleGuard.disturbsPlanted(List.of(-1.5), -1.2, pair)).isTrue();
    }
}
