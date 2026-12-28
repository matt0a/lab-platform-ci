package gy.gov.moh.nphrl.labplatform.retention;

import java.time.Instant;

/**
 * The retention job's own clock (main-application plan, section 5d, part (g); step M4.16a; the {@code JobsClock}
 * pattern of plan M2.5): every cutoff and every time the job records comes from it. The default bean is the system UTC
 * clock.
 *
 * <p>Deliberately not the shared {@link java.time.Clock}, so a test can fix the job's time without changing any figure.
 * Public for that reason only: no class outside the {@code retention} module uses it in main code.
 */
@FunctionalInterface
public interface RetentionClock {

    /** The current instant. */
    Instant now();
}
