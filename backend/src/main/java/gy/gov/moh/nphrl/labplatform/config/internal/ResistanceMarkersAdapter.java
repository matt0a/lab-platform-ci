package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.ResistanceMarkers;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The config module's {@link ResistanceMarkers}: the {@code resistance_marker} rows, and the membership rows of the
 * <b>current markers release only</b>, the highest stored one (5e (a), "The current release"; finding 5). So a later
 * release that removes an eligibility removes it from the answer, and the earlier release's rows stay as they were.
 * Reads the database, never the in-memory catalog (5e (d)), so only a committed load changes what it answers.
 */
@Service
class ResistanceMarkersAdapter implements ResistanceMarkers {

    private final ResistanceMarkerRepository markers;
    private final ResistanceMarkerGroupRepository memberships;
    private final ReferenceReleaseRepository releases;

    ResistanceMarkersAdapter(
            ResistanceMarkerRepository markers,
            ResistanceMarkerGroupRepository memberships,
            ReferenceReleaseRepository releases) {
        this.markers = markers;
        this.memberships = memberships;
        this.releases = releases;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Marker> list() {
        Map<String, TreeSet<String>> eligible = currentSet();
        List<Marker> list = new ArrayList<>();
        for (ResistanceMarker row : markers.findAllByOrderByCodeAsc()) {
            list.add(new Marker(
                    row.getCode(),
                    row.getLabel(),
                    row.getStandardName(),
                    row.isActive(),
                    List.copyOf(eligible.getOrDefault(row.getCode(), new TreeSet<>()))));
        }
        return List.copyOf(list);
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> eligibleGroups(String markerCode) {
        if (markerCode == null) {
            return List.of();
        }
        return List.copyOf(currentSet().getOrDefault(markerCode, new TreeSet<>()));
    }

    /** The current markers release's membership set, by marker, each group set ordered by code. */
    private Map<String, TreeSet<String>> currentSet() {
        Map<String, TreeSet<String>> eligible = new TreeMap<>();
        currentRelease()
                .ifPresent(release -> memberships
                        .findByReleaseId(release)
                        .forEach(row -> eligible.computeIfAbsent(row.getMarkerCode(), code -> new TreeSet<>())
                                .add(row.getGroupCode())));
        return eligible;
    }

    /** The id of the highest stored markers release; empty when none is stored. */
    private Optional<UUID> currentRelease() {
        List<ReferenceRelease> stored = releases.findByKindOrderByReleaseAsc(ReferenceKind.MARKERS);
        return stored.isEmpty()
                ? Optional.empty()
                : Optional.of(stored.getLast().getId());
    }
}
