package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Stored reference releases (migration R1): reference data, not department-owned, so not filtered by department. The
 * loader inserts and reads; nothing updates or deletes a release (class B).
 */
interface ReferenceReleaseRepository extends JpaRepository<ReferenceRelease, UUID> {

    /** A kind's stored releases, lowest number first. */
    List<ReferenceRelease> findByKindOrderByReleaseAsc(ReferenceKind kind);
}
