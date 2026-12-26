package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Susceptibility cards (migration R7; stage 6, M6.7): reference data, not department-owned, so not filtered by
 * department. Keyed by code. Rows are never deleted (the loader updates or retires them).
 */
interface AstCardRepository extends JpaRepository<AstCard, String> {

    /** Every card in the current release's order. */
    List<AstCard> findAllByOrderByDisplayOrderAsc();

    /** The cards that came from a release: the code maps' row 14 (M6.8). */
    List<AstCard> findByReleaseIdIsNotNull();
}
