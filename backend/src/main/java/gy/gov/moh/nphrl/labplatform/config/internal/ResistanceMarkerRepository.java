package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Resistance markers (migration R4; stage 6, M6.4): reference data, not department-owned, so not filtered by
 * department. Keyed by code. Rows are never deleted (the loader updates or retires them).
 */
interface ResistanceMarkerRepository extends JpaRepository<ResistanceMarker, String> {

    /** Every marker, ordered by code. */
    List<ResistanceMarker> findAllByOrderByCodeAsc();

    /**
     * Every marker that came from a release ({@code release_id} not null), active and retired: the target list of a
     * reference from another kind (the loader's shared reference check; rows 4 and 5, M6.6).
     */
    List<ResistanceMarker> findByReleaseIdIsNotNull();
}
