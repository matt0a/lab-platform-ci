package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceData;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The config module's {@link ReferenceData} (stage 6, step M6.8a): the stored rows of {@code reference_release}, read
 * through the release store's repository (an insert and its finders only), never the files on disk. "Current" is the
 * highest stored number of a kind (5e (a), "The current release"), found by its id alone, so only the one release
 * answered is read whole, never every stored release's content (unit M6-U2b's review round 1, finding 4). Logs
 * nothing.
 */
@Service
class ReferenceDataAdapter implements ReferenceData {

    private final ReferenceReleaseRepository releases;

    ReferenceDataAdapter(ReferenceReleaseRepository releases) {
        this.releases = releases;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Release> current(ReferenceKind kind) {
        Objects.requireNonNull(kind, "kind");
        return releases.findFirstByKindOrderByReleaseDesc(kind)
                .flatMap(current -> releases.findById(current.getId()))
                .map(ReferenceDataAdapter::view);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Release> release(UUID id) {
        return id == null ? Optional.empty() : releases.findById(id).map(ReferenceDataAdapter::view);
    }

    private static Release view(ReferenceRelease row) {
        return new Release(
                row.getId(),
                row.getKind(),
                row.getRelease(),
                row.getApprovedByRole(),
                row.getApprovedOn(),
                row.isConfirmed(),
                row.getChecksum(),
                row.getLoadedAt(),
                row.getContent());
    }
}
