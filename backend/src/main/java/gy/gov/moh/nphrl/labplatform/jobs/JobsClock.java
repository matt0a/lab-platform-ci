package gy.gov.moh.nphrl.labplatform.jobs;

import java.time.Instant;

/**
 * The job queue's own clock (plan M2.5): every time the queue writes or compares (enqueue's {@code created_at} and
 * {@code run_after}, a claim's lease expiry, a retry's {@code run_after}, {@code finished_at}) comes from it, never from
 * the database's {@code now()}. The default bean is the system UTC clock.
 *
 * <p>Deliberately not the shared {@link java.time.Clock}: several services take an optional {@code Clock} bean and
 * several test contexts define one, so a test can fix the queue's time without changing any figure, and the reverse
 * (M2.8 supplies a {@code @Primary} mutable one in the shared test context). Public for that reason only: no class
 * outside the jobs module uses it in main code ({@code PortabilityArchitectureTest}).
 */
@FunctionalInterface
public interface JobsClock {

    /** The current instant. */
    Instant now();
}
