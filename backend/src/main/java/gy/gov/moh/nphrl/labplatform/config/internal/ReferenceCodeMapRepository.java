package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes.CodeKind;
import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes.CodeSystem;
import gy.gov.moh.nphrl.labplatform.config.internal.CodeMapReleaseFile.Direction;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * The code-map releases' rows (migration R8; stage 6, step M6.8): versioned by release and written only by the loader,
 * so the repository offers the insert and the finders only, no {@code delete*} or {@code saveAll} (the pattern of
 * {@link ReferenceReleaseRepository}); {@code ReferenceCodeMapRepositoryTest} pins its members. Each finder's arguments
 * are bound as parameters, never written into a query.
 */
interface ReferenceCodeMapRepository extends Repository<ReferenceCodeMap, UUID> {

    /** Inserts one map of a release. */
    ReferenceCodeMap save(ReferenceCodeMap map);

    /** One release's set. */
    List<ReferenceCodeMap> findByReleaseId(UUID releaseId);

    /** The row of release {@code releaseId} for one normalised outside value of a kind and system, if it maps inward. */
    List<ReferenceCodeMap> findByReleaseIdAndCodeKindAndCodeSystemAndNormalisedValueAndDirectionIn(
            UUID releaseId, CodeKind kind, CodeSystem system, String normalisedValue, Collection<Direction> directions);

    /** The row of release {@code releaseId} for one platform code of a kind and system, if it maps outward. */
    List<ReferenceCodeMap> findByReleaseIdAndCodeKindAndCodeSystemAndPlatformCodeAndDirectionIn(
            UUID releaseId, CodeKind kind, CodeSystem system, String platformCode, Collection<Direction> directions);
}
