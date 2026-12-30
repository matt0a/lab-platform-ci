package gy.gov.moh.nphrl.labplatform.shared;

/**
 * An entity on a table with an {@code is_synthetic} column (main-application plan, section 5d, step M4.32). A record
 * typed into the application states no flag of its own: {@link InstallationProvenanceListener} stamps it with the
 * installation's when it is inserted. A record that copies a saved source's flag states it itself, and is left as it is.
 */
public interface InstallationStamped {

    /** Whether the record's flag is already stated. */
    boolean provenanceStated();

    /**
     * States the flag, once.
     *
     * @throws NullPointerException if {@code provenance} is null
     * @throws IllegalStateException if the flag is already stated
     */
    void stampProvenance(Provenance provenance);
}
