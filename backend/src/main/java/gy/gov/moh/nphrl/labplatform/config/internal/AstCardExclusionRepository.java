package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * The cards releases' "not claimed" rows (migration R7; stage 6, M6.7): versioned by release and written only by the
 * loader, so the repository offers the insert and the finders only (E-n5's pattern).
 */
interface AstCardExclusionRepository extends Repository<AstCardExclusion, UUID> {

    AstCardExclusion save(AstCardExclusion exclusion);

    /** One release's set. */
    List<AstCardExclusion> findByReleaseId(UUID releaseId);

    /** Whether one release marks the antibiotic "not claimed" for the organism on the card (review round 1, finding 4). */
    boolean existsByReleaseIdAndCardCodeAndOrganismCodeAndAntibioticCode(
            UUID releaseId, String cardCode, String organismCode, String antibioticCode);
}
