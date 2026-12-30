package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * Stored reference releases (migration R1): reference data, not department-owned, so not filtered by department.
 * Class B: a release is inserted once and never updated or deleted. So the repository offers only what the loader
 * needs, an insert and its finders (the readers' id-only lookup of the current release and, from step M6.8a,
 * {@code ReferenceData}'s lookup by id among them), and no
 * {@code delete*}, {@code deleteAll} or {@code saveAll}: the grants that refuse a change at the database do not apply
 * where one account owns everything (the Compose and CI set-ups), and {@code @Immutable} stops updates but not deletes
 * (unit M6-U1a's privacy review, note 5). {@code ReferenceReleaseRepositoryTest} pins the exact set of members, so a
 * later change is seen.
 */
interface ReferenceReleaseRepository extends Repository<ReferenceRelease, UUID> {

    /** Inserts a new release (its id generated); a stored release is never saved again. */
    ReferenceRelease save(ReferenceRelease release);

    /** A kind's stored releases, lowest number first. */
    List<ReferenceRelease> findByKindOrderByReleaseAsc(ReferenceKind kind);

    /**
     * The id of a kind's highest stored release (its current release, 5e (a)), read alone: the closed projection
     * selects the id column only, never the release's JSON content (unit M6-U2b's review round 1, finding 4). Empty
     * when the kind has no stored release. A read: it changes nothing.
     */
    Optional<ReleaseId> findFirstByKindOrderByReleaseDesc(ReferenceKind kind);

    /** One stored release by its id, whole (step M6.8a, for {@code ReferenceData}); a read, it changes nothing. */
    Optional<ReferenceRelease> findById(UUID id);

    /**
     * The id of release {@code release} of {@code kind}, read alone (never its content): the code maps' counts compare
     * a release with the one before it (step M6.8). A read: it changes nothing.
     */
    Optional<ReleaseId> findByKindAndRelease(ReferenceKind kind, int release);

    /** A release seen only by its id. */
    interface ReleaseId {

        UUID getId();
    }
}
