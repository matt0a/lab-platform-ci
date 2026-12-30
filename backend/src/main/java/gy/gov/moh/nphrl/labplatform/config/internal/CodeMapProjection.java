package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.CodeMapReleaseFile.MapEntry;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The code maps' projection onto {@code reference_code_map} (main-application plan, stage 6, 5e (a) and (g); step M6.8),
 * run by {@link ReferenceReleaseLoader}'s one ordered path, one release at a time.
 *
 * <ul>
 *   <li><b>Membership rows only.</b> A code map has no stable row: each release inserts its complete set under its own
 *       id, a note-only release included, and never updates or deletes one. Readers select the current release's set.
 *   <li><b>The counts</b> (5e (a), "The counts follow from this"): the entries of the release against the release before
 *       it, an entry being what it is about, keyed as the release's two keys are ({@link ReferenceCodeMap#identity}: an
 *       inward entry by its code kind, code system and normalised outside value; an outward-only entry by its code
 *       kind, code system and platform code): {@code added}, an entry the earlier release did not hold; {@code changed},
 *       an inward entry it mapped to another platform code or in the other inward direction, or an outward-only entry
 *       whose outside value it revised ({@link ReferenceCodeMap#countedValue}); {@code retired} (for code maps: left
 *       out), one it held that this release leaves out. A note-only release counts 0, 0, 0; release 1 counts every entry
 *       as added.
 *   <li><b>The reconcile</b> with stored release S: release S's rows are compared with its file, row for row; a
 *       difference is refused ({@link ReferenceReleaseLoader#membershipDiffers}), never repaired, because the rows are
 *       written only by the loader. Nothing is restored.
 * </ul>
 *
 * Writes through JPA only, in the loader's one transaction; logs nothing, and its counts carry no outside value.
 */
@Component
class CodeMapProjection implements ReferenceReleaseLoader.Projection {

    private final ReferenceCodeMapRepository maps;
    private final ReferenceReleaseRepository releases;

    CodeMapProjection(ReferenceCodeMapRepository maps, ReferenceReleaseRepository releases) {
        this.maps = maps;
        this.releases = releases;
    }

    @Override
    public Set<String> reconcile(ReleaseFile stored, UUID storedId, boolean unseenAfter) {
        List<String> rows = new ArrayList<>();
        maps.findByReleaseId(storedId).forEach(row -> rows.add(row.line()));
        List<String> file = new ArrayList<>();
        parse(stored).forEach(entry -> file.add(entry.line()));
        rows.sort(null);
        file.sort(null);
        if (!rows.equals(file)) {
            throw new ConfigLoadException(
                    ReferenceReleaseLoader.membershipDiffers(ReferenceKind.CODE_MAPS, stored.number()));
        }
        return Set.of();
    }

    @Override
    public void refuseRowsOutside(ReleaseFile first, boolean moreThanOneFile) {
        // No stable rows, and a map row cannot exist without its stored release (release_id NOT NULL, a key to
        // reference_release): with none stored there is no row to be outside release 1.
    }

    @Override
    public void refuseForeignReleaseIds(Set<UUID> storedIds) {
        // No check (step M6.9b; Erratum 3 to 5e, E67): a code map has no stable row, and the check is about stable rows
        // (register item 148). Its membership rows are read by their release's id, so a row under another kind's id is
        // never answered, and the reconcile compares release S's rows with its file.
    }

    @Override
    public ReferenceReleaseLoader.Counts project(ReleaseFile release, UUID releaseId) {
        List<MapEntry> entries = parse(release);
        Map<String, String> before = previousSet(release.number());
        Map<String, String> after = new HashMap<>();
        for (MapEntry entry : entries) {
            maps.save(new ReferenceCodeMap(releaseId, entry));
            after.put(entry.identity(), entry.countedValue());
        }
        int added = 0;
        int changed = 0;
        for (Map.Entry<String, String> mapped : after.entrySet()) {
            String earlier = before.get(mapped.getKey());
            if (earlier == null) {
                added++;
            } else if (!earlier.equals(mapped.getValue())) {
                changed++;
            }
        }
        int leftOut = 0;
        for (String identity : before.keySet()) {
            if (!after.containsKey(identity)) {
                leftOut++;
            }
        }
        return new ReferenceReleaseLoader.Counts(added, changed, leftOut, Set.of());
    }

    /**
     * The set of the release before {@code number}, as its stored rows give it (identity to counted value); empty for
     * release 1. The ordered path stores each release and its rows before it processes the next, in the same
     * transaction, so release {@code number - 1} is stored here (the query flushes this start's writes).
     */
    private Map<String, String> previousSet(int number) {
        Map<String, String> set = new HashMap<>();
        if (number < 2) {
            return set;
        }
        UUID previous = releases.findByKindAndRelease(ReferenceKind.CODE_MAPS, number - 1)
                .map(ReferenceReleaseRepository.ReleaseId::getId)
                .orElseThrow(() -> new IllegalStateException(
                        "Release " + (number - 1) + " of code-maps is not stored before release " + number + "."));
        for (ReferenceCodeMap row : maps.findByReleaseId(previous)) {
            set.put(row.identity(), row.countedValue());
        }
        return set;
    }

    private static List<MapEntry> parse(ReleaseFile release) {
        return CodeMapReleaseFile.parse(release.content(), release.path());
    }
}
