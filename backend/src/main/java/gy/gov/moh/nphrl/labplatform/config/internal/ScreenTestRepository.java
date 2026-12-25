package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Screening tests (migration R6; stage 6, M6.6): reference data, not department-owned, so not filtered by department.
 * Keyed by code. Rows are never deleted (the loader updates or retires them).
 */
interface ScreenTestRepository extends JpaRepository<ScreenTest, String> {

    /** Every screening test in the current release's order. */
    List<ScreenTest> findAllByOrderByDisplayOrderAsc();

    /**
     * Every screening test that came from a release ({@code release_id} not null), active and retired: the target list
     * of a reference from another kind (the loader's shared reference check; M6.7, row 8: a card's screen entries).
     */
    List<ScreenTest> findByReleaseIdIsNotNull();
}
