package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.AntibioticFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;

/**
 * The antibiotics' projection onto {@code antibiotic} (main-application plan, stage 6, 5e (a); step M6.2), run by
 * {@link ReferenceReleaseLoader}'s one ordered path, one release at a time, never for the newest file alone.
 *
 * <ul>
 *   <li><b>Content</b> is the name, the AWaRe group, {@code active} and {@code display_order} (the entry's place in the
 *       release file, 0 first). A row's {@code release_id} is the release that last created or changed its content.
 *   <li><b>A release</b> (step 4): a code with no row is created ({@code added}); a row whose content differs is updated
 *       and takes the release's id ({@code retired} when {@code active} goes from true to false, else {@code changed}; a
 *       reactivation is a change); an equal row is not touched and keeps its id.
 *   <li><b>The reconcile</b> with stored release S (step 3): a row edited by hand is restored to release S's content and
 *       keeps its id; a row whose code release S does not hold is refused.
 *   <li><b>The null rule</b>, in both: a row with a null {@code release_id} (rows written before migration R2, or
 *       inserted by hand) whose content equals the entry takes the comparison's release id and is not counted; a null
 *       {@code display_order} beside equal name, group and flag is filled and not counted (filling a missing value is
 *       not a change).
 * </ul>
 *
 * Writes through JPA only, in the loader's one transaction; logs nothing (the loader logs counts).
 */
final class AntibioticProjection implements ReferenceReleaseLoader.Projection {

    /** The second sentence of the antibiotics' refusal of a stored code missing from a release (S3b.13's words). */
    static final String NEVER_REMOVED =
            "Antibiotics are never removed (results and older form versions keep them): set \"active\": false instead.";

    /** The table's label in the release-id check's message (Erratum 3 to 5e, E49; step M6.9b). */
    static final String LABEL = "Antibiotic";

    private final AntibioticRepository antibiotics;

    AntibioticProjection(AntibioticRepository antibiotics) {
        this.antibiotics = antibiotics;
    }

    /** One entry of a release with its place in the file. */
    private record Entry(AntibioticFile file, int order) {}

    @Override
    public Set<String> reconcile(ReleaseFile stored, UUID storedId, boolean unseenAfter) {
        List<Entry> entries = entries(stored);
        Map<String, Antibiotic> rows = rows();
        int number = stored.number();
        refuseRowsNotIn(
                rows,
                entries,
                unseenAfter ? code -> missingFromLastStored(code, number) : AntibioticProjection::missingFromFile);
        Set<String> restored = new LinkedHashSet<>();
        for (Entry entry : entries) {
            Antibiotic row = rows.get(entry.file().code());
            if (row == null) {
                // A row of the stored release that is missing (rows are never deleted; possible only by hand).
                antibiotics.save(newRow(entry, storedId));
                restored.add(entry.file().code());
            } else if (equalOrFillable(row, entry)) {
                fill(row, entry, storedId);
            } else {
                update(row, entry);
                if (row.getReleaseId() == null) {
                    row.setReleaseId(storedId);
                }
                restored.add(entry.file().code());
            }
        }
        return restored;
    }

    @Override
    public void refuseRowsOutside(ReleaseFile first, boolean moreThanOneFile) {
        refuseRowsNotIn(
                rows(),
                entries(first),
                moreThanOneFile ? AntibioticProjection::missingFromRelease1 : AntibioticProjection::missingFromFile);
    }

    /**
     * Step 3, first (Erratum 3 to 5e, E49; step M6.9b): refuses an antibiotic whose {@code release_id} is set and is
     * not one of the kind's stored releases, in code order, with the label {@value #LABEL}.
     */
    @Override
    public void refuseForeignReleaseIds(Set<UUID> storedIds) {
        Map<String, Antibiotic> rows = rows();
        for (String code : new TreeSet<>(rows.keySet())) {
            UUID releaseId = rows.get(code).getReleaseId();
            if (releaseId != null && !storedIds.contains(releaseId)) {
                throw new ConfigLoadException(
                        ReferenceReleaseLoader.foreignReleaseId(LABEL, code, ReferenceKind.ANTIBIOTICS));
            }
        }
    }

    @Override
    public ReferenceReleaseLoader.Counts project(ReleaseFile release, UUID releaseId) {
        Map<String, Antibiotic> rows = rows();
        int added = 0;
        int changed = 0;
        int retired = 0;
        Set<String> written = new LinkedHashSet<>();
        for (Entry entry : entries(release)) {
            Antibiotic row = rows.get(entry.file().code());
            if (row == null) {
                antibiotics.save(newRow(entry, releaseId));
                added++;
                written.add(entry.file().code());
            } else if (equalOrFillable(row, entry)) {
                fill(row, entry, releaseId);
            } else {
                boolean wasActive = row.isActive();
                update(row, entry);
                row.setReleaseId(releaseId);
                if (wasActive && !entry.file().active()) {
                    retired++;
                } else {
                    changed++;
                }
                written.add(entry.file().code());
            }
        }
        return new ReferenceReleaseLoader.Counts(added, changed, retired, written);
    }

    /**
     * Refuses a row whose code the release does not hold, with {@code message} for that code: the words of the release
     * the row was checked against (Erratum 2 to 5e, E32): S3b.13's words naming the file when that release is the
     * current file (S = N, or none stored and one release file); the last stored release when unseen releases follow
     * (S &lt; N); release 1 when none is stored and more than one release file exists.
     */
    private static void refuseRowsNotIn(
            Map<String, Antibiotic> rows, List<Entry> entries, Function<String, String> message) {
        Set<String> listed = new TreeSet<>();
        entries.forEach(entry -> listed.add(entry.file().code()));
        for (String code : new TreeSet<>(rows.keySet())) {
            if (!listed.contains(code)) {
                throw new ConfigLoadException(message.apply(code));
            }
        }
    }

    /** S3b.13's refusal, unchanged: a stored code missing from {@code antibiotics.json}. */
    static String missingFromFile(String code) {
        return "Antibiotic " + code + " is in the database but missing from " + ConfigFileReader.ANTIBIOTICS_FILE + ". "
                + NEVER_REMOVED;
    }

    /**
     * The same when no release is stored and more than one release file exists (S = 0, N &gt; 1): the row was checked
     * against release 1, not the current file (Erratum 2 to 5e, E32, New (3)).
     */
    static String missingFromRelease1(String code) {
        return "Antibiotic " + code + " is in the database but missing from release 1 of "
                + ReferenceKind.ANTIBIOTICS.fileStem() + ". " + NEVER_REMOVED;
    }

    /** The same when unseen releases follow the last stored release {@code lastStored} (5e (a), step 3; E5). */
    static String missingFromLastStored(String code, int lastStored) {
        return ReferenceReleaseLoader.missingFromLastStored("Antibiotic", code, ReferenceKind.ANTIBIOTICS, lastStored)
                + " " + NEVER_REMOVED;
    }

    private Map<String, Antibiotic> rows() {
        Map<String, Antibiotic> rows = new HashMap<>();
        antibiotics.findAll().forEach(row -> rows.put(row.getCode(), row));
        return rows;
    }

    private static List<Entry> entries(ReleaseFile release) {
        List<AntibioticFile> files = ConfigFileReader.antibioticList(release.content(), release.path())
                .antibiotics();
        return java.util.stream.IntStream.range(0, files.size())
                .mapToObj(index -> new Entry(files.get(index), index))
                .toList();
    }

    private static Antibiotic newRow(Entry entry, UUID releaseId) {
        AntibioticFile file = entry.file();
        return new Antibiotic(file.code(), file.name(), file.awareGroup(), file.active(), entry.order(), releaseId);
    }

    /** Equal content, or equal but for a display order not filled yet (the null rule). */
    private static boolean equalOrFillable(Antibiotic row, Entry entry) {
        AntibioticFile file = entry.file();
        if (row.matches(file.name(), file.awareGroup(), file.active(), entry.order())) {
            return true;
        }
        return row.getDisplayOrder() == null && row.matchesExceptOrder(file.name(), file.awareGroup(), file.active());
    }

    /** The null rule: fills a missing display order and a missing release id; counts nothing. */
    private static void fill(Antibiotic row, Entry entry, UUID releaseId) {
        if (row.getDisplayOrder() == null) {
            row.fillDisplayOrder(entry.order());
        }
        if (row.getReleaseId() == null) {
            row.setReleaseId(releaseId);
        }
    }

    private static void update(Antibiotic row, Entry entry) {
        AntibioticFile file = entry.file();
        row.update(file.name(), file.awareGroup(), file.active(), entry.order());
    }
}
