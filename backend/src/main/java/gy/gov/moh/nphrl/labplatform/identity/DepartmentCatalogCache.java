package gy.gov.moh.nphrl.labplatform.identity;

/**
 * The identity module's cached {@link DepartmentCatalog}, as far as other modules may touch it: they may only make it
 * be read again (unit M3-U3, review 1, finding 9). The config loader calls {@link #forget()} once its write of the
 * department rows has committed, so the next access context built reads the flags it wrote ({@code restricted},
 * {@code sealed}, {@code identifiedView}) at once, not after the cache's lifetime (60 s): a department newly sealed is
 * never covered by an all-departments grant from a catalog read before the write, whatever the order of start-up.
 */
public interface DepartmentCatalogCache {

    /** Drops the cached catalog; the next context built reads the department rows again. */
    void forget();
}
