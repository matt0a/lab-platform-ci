package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Organism groups (migration R4; stage 6, M6.4): reference data, not department-owned, so not filtered by department.
 * Keyed by code. Rows are never deleted (the loader updates or retires them).
 */
interface OrganismGroupRepository extends JpaRepository<OrganismGroup, String> {

    /** Every group in the current release's order. */
    List<OrganismGroup> findAllByOrderByDisplayOrderAsc();

    /**
     * Every group that came from a release ({@code release_id} not null), active and retired: the target list of a
     * reference from another kind (the loader's shared reference check, M6.4b).
     */
    List<OrganismGroup> findByReleaseIdIsNotNull();
}
