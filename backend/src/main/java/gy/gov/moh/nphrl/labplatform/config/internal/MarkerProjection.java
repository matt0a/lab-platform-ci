package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import gy.gov.moh.nphrl.labplatform.config.internal.MarkerReleaseFile.MarkerEntry;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The markers' projection onto {@code resistance_marker} and {@code resistance_marker_group} (main-application plan,
 * stage 6, 5e (a) and (c); step M6.4), run by {@link ReferenceReleaseLoader}'s one ordered path, one release at a time.
 *
 * <ul>
 *   <li><b>Stable rows</b> ({@code resistance_marker}: label, standard name, active) follow the content rule of
 *       {@link StableRows}, with the label {@code Resistance marker}. The release's counts are these rows' only: which
 *       groups a marker applies to is membership, not a marker's content, so a release that changes only an
 *       eligibility counts 0, 0, 0 and moves no marker's {@code release_id}.
 *   <li><b>Membership rows</b> ({@code resistance_marker_group}): each release inserts its complete set (every marker's
 *       every eligible group) under its own id, a note-only release included, and never updates or deletes one.
 *   <li><b>The reconcile</b> with stored release S (step 3): release S's membership set is compared with its file
 *       first; a difference is not repaired but refused ({@link ReferenceReleaseLoader#membershipDiffers}), because
 *       membership rows are written only by the loader. Then the stable rows as {@link StableRows}.
 * </ul>
 *
 * Writes through JPA only, in the loader's one transaction; logs nothing. Plain reference data: a marker names a kind
 * of resistance, never a choice of antibiotic (D51, D73, D75).
 */
@Component
class MarkerProjection implements ReferenceReleaseLoader.Projection {

    /** The table's label in the fixed messages (5e (a), "The fixed messages"). */
    static final String MARKER_LABEL = "Resistance marker";

    private final StableRows<ResistanceMarker, MarkerEntry> markers;
    private final ResistanceMarkerGroupRepository memberships;

    MarkerProjection(ResistanceMarkerRepository markerRepository, ResistanceMarkerGroupRepository memberships) {
        this.markers = new StableRows<>(ReferenceKind.MARKERS, MARKER_LABEL, new MarkerMapping(markerRepository));
        this.memberships = memberships;
    }

    @Override
    public Set<String> reconcile(ReleaseFile stored, UUID storedId, boolean unseenAfter) {
        List<MarkerEntry> entries = parse(stored);
        Set<String> rows = new HashSet<>();
        memberships.findByReleaseId(storedId).forEach(row -> rows.add(row.pair()));
        if (!rows.equals(MarkerReleaseFile.pairs(entries))) {
            throw new ConfigLoadException(
                    ReferenceReleaseLoader.membershipDiffers(ReferenceKind.MARKERS, stored.number()));
        }
        return markers.reconcile(entries, storedId, stored.number(), unseenAfter);
    }

    @Override
    public void refuseRowsOutside(ReleaseFile first, boolean moreThanOneFile) {
        // A new kind's refusal names release 1 whatever the number of files (Erratum 2 to 5e, E32, New (5)).
        markers.refuseRowsOutside(parse(first));
    }

    @Override
    public void refuseForeignReleaseIds(Set<UUID> storedIds) {
        // The stable rows only; the membership rows are read by their release's id (step M6.9b).
        markers.refuseForeignReleaseIds(storedIds);
    }

    @Override
    public ReferenceReleaseLoader.Counts project(ReleaseFile release, UUID releaseId) {
        List<MarkerEntry> entries = parse(release);
        ReferenceReleaseLoader.Counts counts = markers.project(entries, releaseId);
        for (MarkerEntry marker : entries) {
            for (String group : marker.eligibleGroups()) {
                memberships.save(new ResistanceMarkerGroup(releaseId, marker.code(), group));
            }
        }
        return counts;
    }

    private static List<MarkerEntry> parse(ReleaseFile release) {
        return MarkerReleaseFile.parse(release.content(), release.path());
    }

    /** {@code resistance_marker} for {@link StableRows}. */
    private record MarkerMapping(ResistanceMarkerRepository repository)
            implements StableRows.Mapping<ResistanceMarker, MarkerEntry> {

        @Override
        public Map<String, ResistanceMarker> rows() {
            Map<String, ResistanceMarker> rows = new HashMap<>();
            repository.findAll().forEach(row -> rows.put(row.getCode(), row));
            return rows;
        }

        @Override
        public String code(MarkerEntry entry) {
            return entry.code();
        }

        @Override
        public boolean entryActive(MarkerEntry entry) {
            return entry.active();
        }

        @Override
        public boolean rowActive(ResistanceMarker row) {
            return row.isActive();
        }

        @Override
        public boolean matches(ResistanceMarker row, MarkerEntry entry) {
            return row.matches(entry);
        }

        @Override
        public void update(ResistanceMarker row, MarkerEntry entry) {
            row.update(entry);
        }

        @Override
        public ResistanceMarker create(MarkerEntry entry, UUID releaseId) {
            return new ResistanceMarker(entry, releaseId);
        }

        @Override
        public UUID releaseId(ResistanceMarker row) {
            return row.getReleaseId();
        }

        @Override
        public void setReleaseId(ResistanceMarker row, UUID releaseId) {
            row.setReleaseId(releaseId);
        }

        @Override
        public void save(ResistanceMarker row) {
            repository.save(row);
        }
    }
}
