package gy.gov.moh.nphrl.labplatform.privacyplantedround5.base;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/**
 * Planted application bases of {@code PrivacyArchitectureTest}'s route rule (code review round 4 of unit M4-C2,
 * suggestion 3), in a package the test does not list, as a base in {@code shared} would be: one carries a route (a health
 * contributor whose details come from an abstract count), one carries none. Never instantiated.
 */
public final class PlantedBases {

    private PlantedBases() {}

    /** A health contributor whose details a subclass fills with a count. */
    public abstract static class AbstractOpenHealth implements HealthIndicator {

        protected abstract long open();

        @Override
        public Health health() {
            return Health.up().withDetail("open", open()).build();
        }
    }

    /** The control's base: no route. */
    public abstract static class PlainBase {

        protected abstract String label();
    }
}
