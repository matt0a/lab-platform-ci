package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.ReferenceReleaseLoaded;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import gy.gov.moh.nphrl.labplatform.shared.CanonicalJson;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * <b>The one ordered path</b> that loads every reference kind's releases (main-application plan, stage 6, 5e (a), "How a
 * start loads a kind's releases"; step M6.1). Called by {@link ConfigLoader} inside its single configuration transaction
 * and its system scope {@code config-load}; a kind supplies only its parser ({@link ReferenceReleaseReader#ENABLED}) and
 * its projection ({@link Projection}); the order, the checks, the storing and the audit are here.
 *
 * <p>For each enabled kind, in the order of {@link ReferenceKind}'s values:
 * <ol>
 *   <li>its files were read and checked by {@link ReferenceReleaseReader} (header, entries, numbers 1 to N);
 *   <li><b>the stored releases:</b> each stored release {@code k} must have its file ({@code k <= N}) with an equal
 *       checksum, stored content that the checksum describes and the file's three header values
 *       ({@link #storedEqualsFile}), so the stored releases are 1 to S, a prefix of the files;
 *   <li><b>the reconcile</b> with stored release S (S at least 1), before any unseen release: the projection restores
 *       rows edited by hand and refuses rows missing from release S. With S = 0 the projection refuses rows missing from
 *       release 1 instead;
 *   <li><b>each unseen release S+1 to N, one at a time, in ascending number:</b> its "leaves out" check against the
 *       release before it (not for code maps), its own {@code reference_release} row, its projection onto the rows as
 *       the release before it left them (stable rows created or updated, the complete membership set inserted, each
 *       under this release's id), and its own {@link ReferenceReleaseLoaded} event, whose audit row the listener writes
 *       in the same transaction.
 * </ol>
 *
 * <p><b>One transaction for the whole start</b> ({@link Propagation#MANDATORY}): a failure anywhere, such as release 3 of
 * 3 leaving out a code that release 2 holds, rolls back everything the start did: no release row, no stable or
 * membership row, no audit row. A restart with no unseen release writes no release row and no audit row.
 *
 * <p>The order within step 4 is the order of the work (Erratum 1 to 5e, E3): the release row is stored before the
 * release's projection, because membership rows carry its id in a {@code NOT NULL} key to {@code reference_release} and
 * the stable rows it writes take its id; its content does not depend on the projection. The event comes last, because
 * it carries the projection's counts. A stored set with a gap (possible only if the owner deleted a row) is refused in
 * step 2 (E4).
 *
 * <p>Every refusal of the ordered path is built by one of the static message methods below (5e (a), "The fixed
 * messages"), which {@code ReferenceReleaseMessagesTest} pins word for word. Logs counts only: one line per processed
 * release (INFO), and one line per kind with restored rows (WARN: a row deleted or edited by hand is a tampering
 * signal). A restore writes no audit row; whether a system audit action should record one is register item 127.
 */
@Component
class ReferenceReleaseLoader {

    /**
     * A kind's projection onto its rows (5e (a)). Stable rows are created or updated by code and never deleted; a row's
     * {@code release_id} is the release that last created or changed its content; membership rows are inserted per
     * release and never changed.
     */
    interface Projection {

        /**
         * Step 3: compares the kind's rows with stored release {@code stored} (whose file equals the stored release);
         * restores a stable row edited by hand to that content, keeping its {@code release_id}; gives a null
         * {@code release_id} whose content equals the entry the stored release's id; refuses a stable row whose code is
         * not in it ({@link #missingFromLastStored}, or with {@code unseenAfter} false the kind's own message), and a
         * membership set that differs from the file ({@link #membershipDiffers}).
         *
         * @param unseenAfter whether later, unseen releases follow (S &lt; N), which changes the refusal's words
         * @return the codes of the rows restored or filled
         */
        Set<String> reconcile(ReleaseFile stored, UUID storedId, boolean unseenAfter);

        /**
         * With no stored release (S = 0): refuses a stable row whose code is not in release 1. The refusal names the
         * release it was checked against: with one release file, release 1 is the current file (an antibiotic's or a
         * facility's refusal keeps today's words naming it); with more than one, it names release 1 (Erratum 2 to 5e,
         * E32, New (3)).
         *
         * @param moreThanOneFile whether the kind has more than one release file (N &gt; 1)
         */
        void refuseRowsOutside(ReleaseFile first, boolean moreThanOneFile);

        /** Step 4: projects one unseen release onto the rows as the release before it left them. */
        Counts project(ReleaseFile release, UUID releaseId);

        /** A kind that is stored but not yet projected: no rows (markers until M6.4). */
        Projection NONE = new Projection() {
            @Override
            public Set<String> reconcile(ReleaseFile stored, UUID storedId, boolean unseenAfter) {
                return Set.of();
            }

            @Override
            public void refuseRowsOutside(ReleaseFile first, boolean moreThanOneFile) {
                // no rows
            }

            @Override
            public Counts project(ReleaseFile release, UUID releaseId) {
                return Counts.ZERO;
            }
        };
    }

    /**
     * What one release wrote (5e (a), "The counts follow from this").
     *
     * @param added rows created
     * @param changed rows updated, except retirements (a reactivation is a change)
     * @param retired rows whose {@code active} went from true to false
     * @param written the codes of every row created or updated, for the start's distinct counts in {@code LoadSummary}
     */
    record Counts(int added, int changed, int retired, Set<String> written) {

        static final Counts ZERO = new Counts(0, 0, 0, Set.of());

        Counts {
            written = Set.copyOf(written);
        }
    }

    /**
     * What the start did, per kind: the distinct codes of the rows it created, updated or restored across every
     * processed release (5e (a), "What the start reports"), and the releases it stored.
     */
    record Loaded(Map<ReferenceKind, Set<String>> written, int releasesStored) {}

    private static final Logger log = LoggerFactory.getLogger(ReferenceReleaseLoader.class);

    private final ReferenceReleaseRepository releases;
    private final ApplicationEventPublisher events;
    private final Map<ReferenceKind, Projection> projections;

    ReferenceReleaseLoader(
            ReferenceReleaseRepository releases,
            ApplicationEventPublisher events,
            AntibioticRepository antibiotics,
            FacilityRepository facilities,
            Environment environment) {
        this.releases = releases;
        this.events = events;
        EnumMap<ReferenceKind, Projection> byKind = new EnumMap<>(ReferenceKind.class);
        // Grown step by step with ReferenceReleaseReader.ENABLED: M6.2 antibiotics, M6.3 facilities, M6.4 organisms
        // and markers' real projection, M6.6 screening tests and the expert vocabulary, M6.7 cards, M6.8 code maps.
        byKind.put(ReferenceKind.ANTIBIOTICS, new AntibioticProjection(antibiotics));
        // The seed's made-up facilities may exist only under the dev, demo and ci profiles (S3b.2; the seed's rule).
        byKind.put(
                ReferenceKind.FACILITIES,
                new FacilityProjection(facilities, ConfigLoader.syntheticFacilitiesAllowed(environment)));
        byKind.put(ReferenceKind.MARKERS, Projection.NONE);
        if (!byKind.keySet().equals(ReferenceReleaseReader.ENABLED.keySet())) {
            throw new IllegalStateException("Every kind read as releases needs a projection, and only those.");
        }
        this.projections = Collections.unmodifiableMap(byKind);
    }

    /**
     * The ordered path over every enabled kind of {@code files}, in {@code ConfigLoader.write}'s transaction.
     *
     * @param now the start's time: every release stored by this start has it as {@code loaded_at}
     * @throws ConfigLoadException with a fixed message naming the kind and the release (the transaction rolls back)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Loaded load(ConfigFiles files, Instant now) {
        Instant loadedAt = now.truncatedTo(ChronoUnit.MICROS);
        Map<ReferenceKind, Set<String>> written = new EnumMap<>(ReferenceKind.class);
        int stored = 0;
        for (ReferenceKind kind : ReferenceKind.values()) {
            Projection projection = projections.get(kind);
            if (projection == null) {
                continue;
            }
            Set<String> codes = new LinkedHashSet<>();
            stored += loadKind(kind, projection, files.releases(kind), loadedAt, codes);
            written.put(kind, Collections.unmodifiableSet(codes));
        }
        return new Loaded(Collections.unmodifiableMap(written), stored);
    }

    /** One kind's steps 2 to 4; returns how many releases it stored, and adds the written codes to {@code written}. */
    private int loadKind(
            ReferenceKind kind, Projection projection, List<ReleaseFile> files, Instant loadedAt, Set<String> written) {
        int highest = files.size();
        for (int i = 0; i < highest; i++) {
            if (files.get(i).number() != i + 1) {
                // ReferenceReleaseReader refuses a gap first; this only guards the order of the list it hands over.
                throw new IllegalStateException("The release files of " + kind.fileStem() + " are not in order.");
            }
        }

        // Step 2: every stored release against its own file, current or history.
        List<ReferenceRelease> stored = releases.findByKindOrderByReleaseAsc(kind);
        for (ReferenceRelease release : stored) {
            if (release.getRelease() > highest) {
                throw new ConfigLoadException(gone(kind, release.getRelease()));
            }
            if (!storedEqualsFile(release, files.get(release.getRelease() - 1))) {
                throw new ConfigLoadException(differs(kind, release.getRelease()));
            }
        }
        for (int i = 0; i < stored.size(); i++) {
            if (stored.get(i).getRelease() != i + 1) {
                throw new ConfigLoadException(storedGap(kind, i + 1));
            }
        }
        int lastStored = stored.size();

        // Step 3: the rows against stored release S, before any unseen release; or, with none stored, against
        // release 1.
        if (lastStored >= 1) {
            Set<String> restored = projection.reconcile(
                    files.get(lastStored - 1), stored.get(lastStored - 1).getId(), lastStored < highest);
            if (!restored.isEmpty()) {
                written.addAll(restored);
                // WARN: a row deleted or edited by hand and put back is a tampering signal. Counts only, no code. No
                // audit row is written for a restore (whether one should be is register item 127, stage 4's audit
                // vocabulary).
                log.warn("Reference rows restored: {} {}", kind.fileStem(), restored.size());
            }
        } else if (highest >= 1) {
            projection.refuseRowsOutside(files.getFirst(), highest > 1);
        }

        // Step 4: each unseen release, one at a time, in ascending number.
        for (int number = lastStored + 1; number <= highest; number++) {
            ReleaseFile release = files.get(number - 1);
            if (number >= 2 && kind != ReferenceKind.CODE_MAPS) {
                refuseLeftOut(kind, files.get(number - 2), release);
            }
            ReferenceRelease row = releases.save(new ReferenceRelease(release, loadedAt));
            UUID releaseId = Objects.requireNonNull(row.getId(), "release id");
            Counts counts = projection.project(release, releaseId);
            written.addAll(counts.written());
            events.publishEvent(new ReferenceReleaseLoaded(
                    UuidV7.next(),
                    loadedAt,
                    releaseId,
                    kind,
                    release.header().approvedByRole(),
                    number,
                    counts.added(),
                    counts.changed(),
                    counts.retired(),
                    release.header().approvedOn(),
                    release.header().confirmed(),
                    release.checksum()));
            log.info(
                    "Reference release loaded: {} {}, added {}, changed {}, retired {}",
                    kind.fileStem(),
                    number,
                    counts.added(),
                    counts.changed(),
                    counts.retired());
        }
        return highest - lastStored;
    }

    /**
     * Step 2's comparison of a stored release with its file (unit M6-U1a's privacy review, note 4): the stored checksum
     * equals the file's; the stored content is what that checksum says (the SHA-256 of its canonical form equals it), so
     * a row pre-inserted with a file's checksum and other content is not taken for the release; and the three header
     * columns (the approving role, the approval date, confirmed) equal the file's header.
     */
    private static boolean storedEqualsFile(ReferenceRelease stored, ReleaseFile file) {
        return stored.getChecksum().equals(file.checksum())
                && stored.getChecksum().equals(CanonicalJson.sha256(CanonicalJson.write(stored.getContent())))
                && stored.getApprovedByRole() == file.header().approvedByRole()
                && stored.getApprovedOn().equals(file.header().approvedOn())
                && stored.isConfirmed() == file.header().confirmed();
    }

    /** A code is never dropped (5e (a)): every release repeats every code of the release before it. */
    private static void refuseLeftOut(ReferenceKind kind, ReleaseFile previous, ReleaseFile release) {
        Set<String> kept = Set.copyOf(release.codes());
        for (String code : new TreeSet<>(previous.codes())) {
            if (!kept.contains(code)) {
                throw new ConfigLoadException(leavesOut(kind, release.number(), code));
            }
        }
    }

    // ---- the fixed messages (5e (a)); every one names the kind and the release, never a row's content ----

    static String leavesOut(ReferenceKind kind, int release, String code) {
        return "Release " + release + " of " + kind.fileStem() + " leaves out " + code + ", which release "
                + (release - 1) + " holds. A code is never dropped: set \"active\": false in a new release instead.";
    }

    static String differs(ReferenceKind kind, int release) {
        return "Release " + release + " of " + kind.fileStem() + " is stored but its file now differs. A published"
                + " release is never changed: make a new release instead.";
    }

    static String gone(ReferenceKind kind, int release) {
        return "Release " + release + " of " + kind.fileStem() + " is stored but its file is gone. Published releases"
                + " stay on disk (config/reference/history/).";
    }

    static String storedGap(ReferenceKind kind, int release) {
        return "Release " + release + " of " + kind.fileStem() + " is missing from the database, but a later release"
                + " of it is stored.";
    }

    /**
     * A stable row of a new kind missing from the release it was checked against, with no unseen release after it
     * (S = N) or none stored (S = 0): {@code "<Kind> code <code> is in the database but missing from release <N> of
     * <kind>."} (5e (a), "Separately").
     */
    static String missingFromRelease(String kindLabel, String code, ReferenceKind kind, int release) {
        return kindLabel + " code " + code + " is in the database but missing from release " + release + " of "
                + kind.fileStem() + ".";
    }

    /** The same with unseen releases after the last stored one (S &lt; N; stand-in round 5, finding 4). */
    static String missingFromLastStored(String kindLabel, String code, ReferenceKind kind, int release) {
        return kindLabel + " " + code + " is in the database but missing from release " + release + " of "
                + kind.fileStem() + ", the last stored release.";
    }

    static String membershipDiffers(ReferenceKind kind, int release) {
        return "The membership rows of release " + release + " of " + kind.fileStem() + " differ from its file; they"
                + " are written only by the loader.";
    }
}
