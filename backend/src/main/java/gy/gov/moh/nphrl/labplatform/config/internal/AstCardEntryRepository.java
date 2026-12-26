package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * The cards releases' entry rows (migration R7; stage 6, M6.7): versioned by release and written only by the loader, so
 * the repository offers the insert and the finders only (E-n5's pattern).
 */
interface AstCardEntryRepository extends Repository<AstCardEntry, UUID> {

    AstCardEntry save(AstCardEntry entry);

    /** One release's set. */
    List<AstCardEntry> findByReleaseId(UUID releaseId);

    /** One card's entries in one release, in the card's printed order. */
    List<AstCardEntry> findByReleaseIdAndCardCodeOrderByPositionAsc(UUID releaseId, String cardCode);
}
