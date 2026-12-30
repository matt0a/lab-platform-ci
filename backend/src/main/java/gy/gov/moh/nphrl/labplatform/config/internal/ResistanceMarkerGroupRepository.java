package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * The markers releases' membership rows (migration R4; stage 6, M6.4): reference data, not department-owned, so not
 * filtered by department. Versioned by release and written only by the loader: a row is inserted once and never updated
 * or deleted, so the repository offers only the insert and the one finder the loader and the reader need, and no
 * {@code delete*}, {@code deleteAll} or {@code saveAll}, as {@link ReferenceReleaseRepository} (unit M6-U1a's privacy
 * review, note 5; carried as E-n5).
 */
interface ResistanceMarkerGroupRepository extends Repository<ResistanceMarkerGroup, UUID> {

    /** Inserts a new membership row (its id generated). */
    ResistanceMarkerGroup save(ResistanceMarkerGroup membership);

    /** One release's membership set. */
    List<ResistanceMarkerGroup> findByReleaseId(UUID releaseId);
}
