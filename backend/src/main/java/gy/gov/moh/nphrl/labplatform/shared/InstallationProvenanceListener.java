package gy.gov.moh.nphrl.labplatform.shared;

import jakarta.persistence.PrePersist;
import java.util.Objects;

/**
 * Stamps a new record with what the installation says of itself (main-application plan, section 5d, step M4.32): an
 * {@link InstallationStamped} entity whose flag is not stated when it is persisted takes
 * {@link InstallationData#provenance()}; one whose flag is stated keeps it.
 *
 * <p>Hibernate builds the listener with the session factory, through Spring, which gives it the context's
 * {@link InstallationData}. It is not a Spring component and holds nothing static, since several contexts with
 * different profiles run in one test process. It has no default on purpose: where the bean is missing the listener
 * cannot be built and the entity manager factory does not start, so no entity that carries this listener is saved with
 * a guessed flag. A native insert does not pass here.
 */
public class InstallationProvenanceListener {

    private final InstallationData installation;

    public InstallationProvenanceListener(InstallationData installation) {
        this.installation = Objects.requireNonNull(installation, "installation");
    }

    @PrePersist
    void stamp(Object entity) {
        if (entity instanceof InstallationStamped stamped && !stamped.provenanceStated()) {
            stamped.stampProvenance(installation.provenance());
        }
    }
}
