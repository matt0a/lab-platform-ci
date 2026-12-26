package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.qc.QcPreparationState;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Health contributor {@code qcBackfill} (plan S2.3b), a member of the readiness group ({@code application.yaml}):
 * {@code UP} once every stored QC reading has been evaluated, otherwise {@code OUT_OF_SERVICE} with the state's name.
 * Liveness does not include it, so an unfinished backfill never restarts the application.
 */
@Component
class QcBackfillHealthIndicator implements HealthIndicator {

    private final QcReadiness readiness;

    QcBackfillHealthIndicator(QcReadiness readiness) {
        this.readiness = readiness;
    }

    @Override
    public Health health() {
        QcPreparationState state = readiness.state();
        return state == QcPreparationState.READY
                ? Health.up().build()
                : Health.outOfService().withDetail("state", state.name()).build();
    }
}
