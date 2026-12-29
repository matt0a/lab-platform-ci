package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.FacilityFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;

/**
 * The facilities' projection onto {@code facility} (main-application plan, stage 6, 5e (a) and (d); step M6.3), run by
 * {@link ReferenceReleaseLoader}'s one ordered path, one release at a time, as {@link AntibioticProjection} is.
 *
 * <ul>
 *   <li><b>Content</b> is the name, the region and {@code active}. {@code kind} (migration R3) is not set by release 1,
 *       so every row keeps R3's default {@code OTHER}; a row's {@code release_id} is the release that last created or
 *       changed its content.
 *   <li><b>A release</b> (step 4): a code with no row is created ({@code added}); a row whose content differs is updated
 *       and takes the release's id ({@code retired} when {@code active} goes from true to false, else {@code changed});
 *       an equal row is not touched and keeps its id.
 *   <li><b>The reconcile</b> with stored release S (step 3): a row edited by hand is restored to release S's content and
 *       keeps its id; a real row whose code release S does not hold is refused.
 *   <li><b>The null rule</b>, in both: a row with a null {@code release_id} whose content equals the entry takes the
 *       comparison's release id and is not counted.
 *   <li><b>The seed's made-up facilities</b> ({@code is_synthetic}, V30, D66), S3b.2's rules unchanged: they are left
 *       alone (never compared, never counted as missing from a release); any of them outside the dev, demo and ci
 *       profiles stops the start; a release code equal to one of theirs stops it. The {@code DEMO-} prefix is refused
 *       by the release file's own parsing ({@link ConfigFileReader#facilityList}), history copies too.
 * </ul>
 *
 * Writes through JPA only, in the loader's one transaction; logs nothing (the loader logs counts).
 */
final class FacilityProjection implements ReferenceReleaseLoader.Projection {

    /** The second sentence of the facilities' refusal of a stored code missing from a release (S3b.2's words). */
    static final String NEVER_REMOVED =
            "Facilities are never removed (samples keep them): set \"active\": false to stop offering one.";

    /** The table's label in the release-id check's message (Erratum 3 to 5e, E49; step M6.9b). */
    static final String LABEL = "Facility";

    private final FacilityRepository facilities;
    private final boolean syntheticAllowed;

    FacilityProjection(FacilityRepository facilities, boolean syntheticAllowed) {
        this.facilities = facilities;
        this.syntheticAllowed = syntheticAllowed;
    }

    /** The stored rows by code: the real ones and the made-up ones apart. */
    private record Rows(Map<String, Facility> real, Set<String> synthetic) {}

    @Override
    public Set<String> reconcile(ReleaseFile stored, UUID storedId, boolean unseenAfter) {
        List<FacilityFile> entries = entries(stored);
        Rows rows = rows();
        refuseSyntheticCodes(rows, stored, entries);
        int number = stored.number();
        refuseRowsNotIn(
                rows,
                entries,
                unseenAfter ? code -> missingFromLastStored(code, number) : FacilityProjection::missingFromFile);
        Set<String> restored = new LinkedHashSet<>();
        for (FacilityFile entry : entries) {
            Facility row = rows.real().get(entry.code());
            if (row == null) {
                // A row of the stored release that is missing (rows are never deleted; possible only by hand).
                facilities.save(newRow(entry, storedId));
                restored.add(entry.code());
            } else if (row.matches(entry.name(), entry.region(), entry.active())) {
                fill(row, storedId);
            } else {
                row.update(entry.name(), entry.region(), entry.active());
                fill(row, storedId);
                restored.add(entry.code());
            }
        }
        return restored;
    }

    @Override
    public void refuseRowsOutside(ReleaseFile first, boolean moreThanOneFile) {
        List<FacilityFile> entries = entries(first);
        Rows rows = rows();
        refuseSyntheticCodes(rows, first, entries);
        refuseRowsNotIn(
                rows,
                entries,
                moreThanOneFile ? FacilityProjection::missingFromRelease1 : FacilityProjection::missingFromFile);
    }

    /**
     * Step 3, first (Erratum 3 to 5e, E49; step M6.9b): refuses a facility whose {@code release_id} is set and is not
     * one of the kind's stored releases, in code order, with the label {@value #LABEL}. Every row is read, the seed's
     * made-up ones too (Erratum 4 to 5e, E158): they never carry a release id (S3b.2), so a made-up row is never
     * refused in the normal case; one whose id was set by hand to an id that is not a stored facilities release is
     * refused with the same message as a real row.
     */
    @Override
    public void refuseForeignReleaseIds(Set<UUID> storedIds) {
        Map<String, Facility> rows = new TreeMap<>();
        facilities.findAll().forEach(row -> rows.put(row.getCode(), row));
        for (Map.Entry<String, Facility> row : rows.entrySet()) {
            UUID releaseId = row.getValue().getReleaseId();
            if (releaseId != null && !storedIds.contains(releaseId)) {
                throw new ConfigLoadException(
                        ReferenceReleaseLoader.foreignReleaseId(LABEL, row.getKey(), ReferenceKind.FACILITIES));
            }
        }
    }

    @Override
    public ReferenceReleaseLoader.Counts project(ReleaseFile release, UUID releaseId) {
        List<FacilityFile> entries = entries(release);
        Rows rows = rows();
        refuseSyntheticCodes(rows, release, entries);
        int added = 0;
        int changed = 0;
        int retired = 0;
        Set<String> written = new LinkedHashSet<>();
        for (FacilityFile entry : entries) {
            Facility row = rows.real().get(entry.code());
            if (row == null) {
                facilities.save(newRow(entry, releaseId));
                added++;
                written.add(entry.code());
            } else if (row.matches(entry.name(), entry.region(), entry.active())) {
                fill(row, releaseId);
            } else {
                boolean wasActive = row.isActive();
                row.update(entry.name(), entry.region(), entry.active());
                row.setReleaseId(releaseId);
                if (wasActive && !entry.active()) {
                    retired++;
                } else {
                    changed++;
                }
                written.add(entry.code());
            }
        }
        return new ReferenceReleaseLoader.Counts(added, changed, retired, written);
    }

    /**
     * S3b.2's rules on the seed's made-up rows, for the release compared: none may exist outside the dev, demo and ci
     * profiles, and no code of the release may be one of theirs.
     */
    private void refuseSyntheticCodes(Rows rows, ReleaseFile release, List<FacilityFile> entries) {
        if (!rows.synthetic().isEmpty() && !syntheticAllowed) {
            throw new ConfigLoadException(ConfigLoader.SYNTHETIC_FACILITY_OUTSIDE_PROFILES);
        }
        for (FacilityFile entry : entries) {
            if (rows.synthetic().contains(entry.code())) {
                throw new ConfigLoadException("Facility " + entry.code() + " in " + release.path()
                        + " has the code of a made-up facility of the synthetic seed. Choose another code.");
            }
        }
    }

    /**
     * Refuses a real row whose code the release does not hold, with {@code message} for that code: the words of the
     * release the row was checked against (Erratum 2 to 5e, E32): S3b.2's words naming the file when that release is
     * the current file (S = N, or none stored and one release file); the last stored release when unseen releases
     * follow (S &lt; N); release 1 when none is stored and more than one release file exists.
     */
    private static void refuseRowsNotIn(Rows rows, List<FacilityFile> entries, Function<String, String> message) {
        Set<String> listed = new TreeSet<>();
        entries.forEach(entry -> listed.add(entry.code()));
        for (String code : new TreeSet<>(rows.real().keySet())) {
            if (!listed.contains(code)) {
                throw new ConfigLoadException(message.apply(code));
            }
        }
    }

    /** S3b.2's refusal, unchanged: a stored code missing from {@code facilities.json}. */
    static String missingFromFile(String code) {
        return "Facility " + code + " is in the database but missing from " + ConfigFileReader.FACILITIES_FILE + ". "
                + NEVER_REMOVED;
    }

    /**
     * The same when no release is stored and more than one release file exists (S = 0, N &gt; 1): the row was checked
     * against release 1, not the current file (Erratum 2 to 5e, E32, New (3)).
     */
    static String missingFromRelease1(String code) {
        return "Facility " + code + " is in the database but missing from release 1 of "
                + ReferenceKind.FACILITIES.fileStem() + ". " + NEVER_REMOVED;
    }

    /** The same when unseen releases follow the last stored release {@code lastStored} (5e (a), step 3; E5). */
    static String missingFromLastStored(String code, int lastStored) {
        return ReferenceReleaseLoader.missingFromLastStored("Facility", code, ReferenceKind.FACILITIES, lastStored)
                + " " + NEVER_REMOVED;
    }

    private Rows rows() {
        Map<String, Facility> real = new HashMap<>();
        Set<String> synthetic = new TreeSet<>();
        facilities.findAll().forEach(row -> {
            if (row.isSynthetic()) {
                synthetic.add(row.getCode());
            } else {
                real.put(row.getCode(), row);
            }
        });
        return new Rows(real, synthetic);
    }

    private static List<FacilityFile> entries(ReleaseFile release) {
        return ConfigFileReader.facilityList(release.content(), release.path());
    }

    private static Facility newRow(FacilityFile entry, UUID releaseId) {
        return new Facility(entry.code(), entry.name(), entry.region(), entry.active(), releaseId);
    }

    /** The null rule: fills a missing release id; counts nothing. */
    private static void fill(Facility row, UUID releaseId) {
        if (row.getReleaseId() == null) {
            row.setReleaseId(releaseId);
        }
    }
}
