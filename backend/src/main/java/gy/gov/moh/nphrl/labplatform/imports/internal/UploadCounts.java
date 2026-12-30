package gy.gov.moh.nphrl.labplatform.imports.internal;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * How many uploads each person made in the last hour on this instance (main-application plan 5c, step S5.10r, Erratum 6's
 * E176; register item 166): at most {@code labplatform.imports.uploads-per-person-per-hour}. A person at the limit may
 * upload again once an hour has passed since the first of the uploads still counted.
 *
 * <p><b>What it holds:</b> a user id and the times of that person's counted uploads on the monotonic clock
 * ({@link Deadline#SYSTEM}), nothing else: no department, test or file. It is in memory only, one per instance (a restart
 * empties it), and is never stored, logged, exported, shown in metrics or served by an endpoint.
 *
 * <p><b>How long:</b> each {@link #tryCount} first removes every person's times older than an hour, and a person with none
 * left. There is no scheduled sweep: a time older than an hour is dropped at the first such call after it, by anyone, or
 * at a restart.
 *
 * <p>{@link ImportService} asks it twice (step S5.10t, E176a; Erratum 8, E218): before a slot is taken, by
 * {@link #atLimit}, which counts nothing, and once the upload has its slot, by {@link #tryCount}, which alone counts. So
 * every upload that took a slot and was under the limit counts, whatever it ends in; one answered 429 does not.
 */
@Component
final class UploadCounts {

    /** The window. Its edge is {@link Deadline}'s: exactly an hour later an upload is still counted, just after it not. */
    static final Duration WINDOW = Duration.ofHours(1);

    private final int most;
    private final LongSupplier nanos;

    /** By person, when each counted upload leaves the window, oldest first. A list is replaced, never changed. */
    private final ConcurrentHashMap<UUID, List<Deadline>> counted = new ConcurrentHashMap<>();

    @Autowired
    UploadCounts(ImportsProperties properties) {
        this(properties.uploadsPerPersonPerHour(), Deadline.SYSTEM);
    }

    /** With a monotonic source of its own, for the unit test. */
    UploadCounts(int most, LongSupplier nanos) {
        this.most = most;
        this.nanos = nanos;
    }

    /**
     * Counts one upload of {@code person} now, unless they have reached the limit within the last hour. The check and the
     * addition are one atomic step per person.
     *
     * @param person the access context's user, never anything the request sends
     * @return whether the upload was counted; false when the person is at the limit, and nothing is counted then
     */
    boolean tryCount(UUID person) {
        for (UUID each : counted.keySet()) {
            counted.computeIfPresent(each, (who, uploads) -> {
                List<Deadline> kept = inTheWindow(uploads);
                return kept.isEmpty() ? null : kept;
            });
        }
        boolean[] admitted = {false};
        counted.compute(person, (who, uploads) -> {
            List<Deadline> kept = uploads == null ? List.of() : inTheWindow(uploads);
            if (kept.size() >= most) {
                return kept;
            }
            admitted[0] = true;
            List<Deadline> withThisOne = new ArrayList<>(kept);
            withThisOne.add(Deadline.after(nanos.getAsLong(), WINDOW, nanos));
            return List.copyOf(withThisOne);
        });
        return admitted[0];
    }

    /**
     * Whether {@code person} has reached the limit within the last hour. It reads only: nothing is counted and nothing is
     * removed. {@link ImportService} asks it before it takes a slot; only {@link #tryCount} decides an upload, since this
     * answer can be stale by the time it is used.
     */
    boolean atLimit(UUID person) {
        List<Deadline> uploads = counted.get(person);
        return uploads != null && inTheWindow(uploads).size() >= most;
    }

    private static List<Deadline> inTheWindow(List<Deadline> uploads) {
        return uploads.stream().filter(leaves -> !leaves.passed()).toList();
    }

    /**
     * The people with an upload held now: a seam that {@code UploadCountsTest} reads. No production class may reach it
     * ({@code UploadCountsRuleTest}): it names the recent uploaders.
     */
    Set<UUID> people() {
        return Set.copyOf(counted.keySet());
    }

    /**
     * Forgets every count: a seam for test support only, so that a test context's cases do not use up one another's
     * uploads. No production class may reach it ({@code UploadCountsRuleTest}).
     */
    void forgetAll() {
        counted.clear();
    }
}
