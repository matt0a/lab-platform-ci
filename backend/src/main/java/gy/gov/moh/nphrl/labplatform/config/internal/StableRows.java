package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The content rule of one stable table of a new reference kind (main-application plan, stage 6, 5e (a), "What a stable
 * row's {@code release_id} means"; step M6.4), shared by the organism groups, the organisms and the resistance markers,
 * as {@link AntibioticProjection} applies it to antibiotics. A kind's projection supplies the table's {@link Mapping}
 * and calls these four operations for each of its stable tables.
 *
 * <ul>
 *   <li>{@link #project}: one unseen release onto the rows as the release before it left them. A code with no row is
 *       created ({@code added}); a row whose content differs is updated and takes the release's id ({@code retired}
 *       when {@code active} goes from true to false, else {@code changed}; a reactivation is a change); an equal row is
 *       not touched and keeps its id, except that a null {@code release_id} is filled (the null rule), uncounted.
 *   <li>{@link #reconcile}: the rows against stored release S before any unseen release (step 3). A row whose code
 *       release S does not hold is refused; a row edited by hand is restored to release S's content and keeps its id; a
 *       row of release S missing from the table (possible only by hand) is created again with release S's id; a null
 *       id is filled. Restores are returned, never counted in a release.
 *   <li>{@link #refuseRowsOutside}: with no stored release (S = 0), a row whose code release 1 does not hold is refused.
 *   <li>{@link #refuseForeignReleaseIds}: before either of the two above, a row whose {@code release_id} is set and
 *       names no stored release of the kind is refused (step M6.9b).
 * </ul>
 *
 * Writes through JPA only (the mapping's {@code save} and dirty checking), in the loader's one transaction.
 *
 * @param <R> the table's entity
 * @param <E> the release file's entry
 */
final class StableRows<R, E> {

    /** How one stable table is read, compared and written. */
    interface Mapping<R, E> {

        /** Every row of the table, by code. */
        Map<String, R> rows();

        String code(E entry);

        boolean entryActive(E entry);

        boolean rowActive(R row);

        /** True if the row's content (every content column, {@code active} and order included) equals the entry's. */
        boolean matches(R row, E entry);

        /** Takes over the entry's content; never the code and never {@code release_id}. */
        void update(R row, E entry);

        /** A new row with the entry's content, created by release {@code releaseId}. */
        R create(E entry, UUID releaseId);

        UUID releaseId(R row);

        void setReleaseId(R row, UUID releaseId);

        /** Inserts a new row. */
        void save(R row);
    }

    private final ReferenceKind kind;
    private final String label;
    private final Mapping<R, E> mapping;

    /**
     * @param kind the release kind the table belongs to, for the messages
     * @param label the table's label in the messages (5e (a), "The fixed messages": {@code Organism},
     *     {@code Organism group}, {@code Resistance marker})
     */
    StableRows(ReferenceKind kind, String label, Mapping<R, E> mapping) {
        this.kind = kind;
        this.label = label;
        this.mapping = mapping;
    }

    /** Step 4 for this table: {@code entries} of release {@code releaseId}, in file order. */
    ReferenceReleaseLoader.Counts project(List<E> entries, UUID releaseId) {
        Map<String, R> rows = mapping.rows();
        int added = 0;
        int changed = 0;
        int retired = 0;
        Set<String> written = new LinkedHashSet<>();
        for (E entry : entries) {
            R row = rows.get(mapping.code(entry));
            if (row == null) {
                mapping.save(mapping.create(entry, releaseId));
                added++;
                written.add(mapping.code(entry));
            } else if (mapping.matches(row, entry)) {
                if (mapping.releaseId(row) == null) {
                    mapping.setReleaseId(row, releaseId);
                }
            } else {
                boolean wasActive = mapping.rowActive(row);
                mapping.update(row, entry);
                mapping.setReleaseId(row, releaseId);
                if (wasActive && !mapping.entryActive(entry)) {
                    retired++;
                } else {
                    changed++;
                }
                written.add(mapping.code(entry));
            }
        }
        return new ReferenceReleaseLoader.Counts(added, changed, retired, written);
    }

    /**
     * Step 3 for this table: {@code entries} of stored release {@code storedNumber} ({@code storedId}).
     *
     * @param unseenAfter whether unseen releases follow (S &lt; N), which changes the refusal's words
     * @return the codes of the rows restored or created again
     */
    Set<String> reconcile(List<E> entries, UUID storedId, int storedNumber, boolean unseenAfter) {
        Map<String, R> rows = mapping.rows();
        refuseRowsNotIn(rows, entries, storedNumber, unseenAfter);
        Set<String> restored = new LinkedHashSet<>();
        for (E entry : entries) {
            R row = rows.get(mapping.code(entry));
            if (row == null) {
                mapping.save(mapping.create(entry, storedId));
                restored.add(mapping.code(entry));
            } else if (mapping.matches(row, entry)) {
                if (mapping.releaseId(row) == null) {
                    mapping.setReleaseId(row, storedId);
                }
            } else {
                mapping.update(row, entry);
                if (mapping.releaseId(row) == null) {
                    mapping.setReleaseId(row, storedId);
                }
                restored.add(mapping.code(entry));
            }
        }
        return restored;
    }

    /**
     * Step 3, first (Erratum 3 to 5e, E49; step M6.9b): refuses a row of this table whose {@code release_id} is set and
     * is not one of {@code storedIds}, the ids of the kind's stored releases (empty when none is stored), with
     * {@link ReferenceReleaseLoader#foreignReleaseId} and this table's label. Rows are checked in code order, so the
     * refusal names the same row on every run.
     */
    void refuseForeignReleaseIds(Set<UUID> storedIds) {
        Map<String, R> rows = mapping.rows();
        for (String code : new TreeSet<>(rows.keySet())) {
            UUID releaseId = mapping.releaseId(rows.get(code));
            if (releaseId != null && !storedIds.contains(releaseId)) {
                throw new ConfigLoadException(ReferenceReleaseLoader.foreignReleaseId(label, code, kind));
            }
        }
    }

    /** With no stored release: refuses a row whose code release 1 ({@code entries}) does not hold. */
    void refuseRowsOutside(List<E> entries) {
        refuseRowsNotIn(mapping.rows(), entries, 1, false);
    }

    private void refuseRowsNotIn(Map<String, R> rows, List<E> entries, int release, boolean unseenAfter) {
        Set<String> listed = new TreeSet<>();
        entries.forEach(entry -> listed.add(mapping.code(entry)));
        for (String code : new TreeSet<>(rows.keySet())) {
            if (!listed.contains(code)) {
                throw new ConfigLoadException(
                        unseenAfter
                                ? ReferenceReleaseLoader.missingFromLastStored(label, code, kind, release)
                                : ReferenceReleaseLoader.missingFromRelease(label, code, kind, release));
            }
        }
    }
}
