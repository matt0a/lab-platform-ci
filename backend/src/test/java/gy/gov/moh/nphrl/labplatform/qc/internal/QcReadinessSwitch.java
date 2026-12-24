package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.qc.QcPreparationState;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import java.util.Objects;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Test-only {@link QcReadiness} for the QC readiness contract tests (plan S2.5, S2.6a): by default it reports exactly
 * what the real backfill ({@link QcBackfill}) reports, so every other test sees the real state; {@link Switch#force}
 * makes every reader (the QC endpoints and the readiness health group) see PREPARING, FAILED or DISABLED until
 * {@link Switch#release}. FAILED and DISABLED cannot be reached in a shared test context any other way (they need
 * repeated backfill failures or a context started with the backfill switched off).
 *
 * <p>Imported by {@code DepartmentIsolationIT}, so every subclass shares one context with it. Tests that force a state
 * must release it in a {@code finally} block or an {@code @AfterEach}.
 */
@TestConfiguration(proxyBeanMethods = false)
public class QcReadinessSwitch {

    @Bean
    @Primary
    Switch qcReadinessSwitch(QcBackfill backfill) {
        return new Switch(backfill);
    }

    /** The switchable readiness. Thread-safe. */
    public static class Switch implements QcReadiness {

        private final QcReadiness real;
        private volatile QcPreparationState forced;

        Switch(QcReadiness real) {
            this.real = real;
        }

        @Override
        public QcPreparationState state() {
            QcPreparationState state = forced;
            return state != null ? state : real.state();
        }

        /** Every reader sees {@code state} until {@link #release()}. */
        public void force(QcPreparationState state) {
            this.forced = Objects.requireNonNull(state, "state");
        }

        /** Back to the real backfill's state. */
        public void release() {
            this.forced = null;
        }
    }
}
