package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** Expert-system confidence levels (migration R6; stage 6, M6.6): reference data, not department-owned. By code. */
interface ExpertConfidenceRepository extends JpaRepository<ExpertConfidence, String> {

    /** Every confidence level in the current release's order. */
    List<ExpertConfidence> findAllByOrderByDisplayOrderAsc();

    /** The confidence levels that came from a release: the code maps' row 17 (M6.8). */
    List<ExpertConfidence> findByReleaseIdIsNotNull();
}
