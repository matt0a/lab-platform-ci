package gy.gov.moh.nphrl.labplatform.retention;

import gy.gov.moh.nphrl.labplatform.shared.RetentionPeriod;
import java.util.Optional;

/**
 * Where the retention job reads each target's keeping time (main-application plan, section 5d, part (g), "Where a
 * target's period comes from"; the second reading of Part 1b, point 2; step M4.16a): by the target's name.
 *
 * <p>Main code has exactly one implementation, the module's validated settings record ({@code RetentionProperties},
 * pinned by an ArchUnit line in {@code RetentionStartIT}). A test that registers targets with test-only names supplies
 * their periods through a {@code @TestConfiguration} bean of this type, marked {@code @Primary}, that answers its own
 * names and otherwise asks the settings record; without it, such a target could never start, because the job refuses a
 * start in which a target's name has no period.
 *
 * <p>Deliberately not marked {@code @FunctionalInterface}: main code implements it by its one named class, never by a
 * lambda (which the ArchUnit line could not see as a class; it also refuses a main-code method returning this type).
 */
public interface RetentionPeriods {

    /**
     * The keeping time of the target named {@code name}: {@link RetentionPeriod#keep()} when it is never purged, empty
     * when no setting has that name.
     */
    Optional<RetentionPeriod> periodFor(String name);
}
