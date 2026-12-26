package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * The cards releases' group rows (migration R7; stage 6, M6.7): versioned by release and written only by the loader, so
 * the repository offers the insert and the finders only, no {@code delete*} or {@code saveAll} (the pattern of
 * {@link ReferenceReleaseRepository}, E-n5).
 */
interface AstCardGroupRepository extends Repository<AstCardGroup, UUID> {

    AstCardGroup save(AstCardGroup group);

    /** One release's set. */
    List<AstCardGroup> findByReleaseId(UUID releaseId);

    /** One card's groups in one release (unit M6-U2b's review round 1, finding 4). */
    List<AstCardGroup> findByReleaseIdAndCardCode(UUID releaseId, String cardCode);
}
