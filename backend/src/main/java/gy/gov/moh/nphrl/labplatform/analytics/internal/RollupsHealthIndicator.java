package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.RollupReadiness;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Health contributor {@code rollups} (plan S2.4a), a member of the readiness group ({@code application.yaml}):
 * {@code OUT_OF_SERVICE} while the daily rollups are being built, {@code UP} once they are complete. No details.
 */
@Component
class RollupsHealthIndicator implements HealthIndicator {

    private final RollupReadiness readiness;

    RollupsHealthIndicator(RollupReadiness readiness) {
        this.readiness = readiness;
    }

    @Override
    public Health health() {
        return readiness.isReady() ? Health.up().build() : Health.outOfService().build();
    }
}
