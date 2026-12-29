package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.time.Duration;
import java.util.Optional;

/**
 * Planted wrong shapes for {@code ScopingArchitectureTest.theListedAdmissionReaderCallsNoLifetimeMethod} (main-application
 * plan, Erratum 7 to section 5c, E197). Compiled in the test sources only, never a bean, never run.
 */
public final class RequestAdmissionViolationFixtures {

    private RequestAdmissionViolationFixtures() {}

    /**
     * Wrong: a second reader of the admission time, of the same name, shape and return type as
     * {@link RequestAdmissionReader#sinceAdmission()}, calling no lifetime method either. It is not on the rule's list, so
     * it is reported.
     */
    public static final class UnlistedAdmissionReader {

        private final SessionClock clock;

        UnlistedAdmissionReader(SessionClock clock) {
            this.clock = clock;
        }

        Optional<Duration> sinceAdmission() {
            SessionResults.AdmittedSession admitted = AdmittedRequests.current();
            return admitted == null
                    ? Optional.empty()
                    : Optional.of(Duration.between(admitted.admittedAt(), clock.now()));
        }
    }
}
