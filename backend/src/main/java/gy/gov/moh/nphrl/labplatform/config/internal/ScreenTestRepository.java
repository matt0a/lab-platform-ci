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
}
