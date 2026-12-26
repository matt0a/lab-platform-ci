package gy.gov.moh.nphrl.labplatform.shared;

import java.time.Instant;

/**
 * One kind of row that the daily retention job purges (main-application plan, section 5d, part (g); step M4.16a). A
 * module that owns such rows declares one Spring bean implementing this interface; the job ({@code retention} module)
 * finds every such bean, asks its own settings for the target's keeping time by {@link #name()}, and calls
 * {@link #purgeOlderThan} once a day in a transaction of its own, then records the purge ({@link RetentionPurged}) in
 * that same transaction.
 *
 * <p><b>A target does not carry its period</b> (plan round 4, finding 5). It reads no setting and depends on nothing of
 * the {@code retention} module: its keeping time is the job's setting of the same name
 * ({@code labplatform.retention.<name>}), bound and checked in one place. A target whose name has no setting there stops
 * the start with a fixed message naming the target's code. A test that registers a target with a test-only name supplies
 * its period through a test {@code retention.RetentionPeriods} bean.
 *
 * <p>The keeping times themselves are not decided: the Director decides them (plan S4-Q1). Each setting has a default
 * that is an assumption to confirm, and limits ({@code ENVIRONMENT.md}, "Retention").
 */
public interface RetentionTarget {

    /**
     * The target's fixed kebab-case code (for example {@code projection-acks}): the name of its setting, its lock and its
     * audit row's {@code target}. Never a value from data.
     */
    String name();

    /**
     * Deletes this target's rows older than {@code cutoff} (strictly before it), in the caller's transaction, and
     * returns how many it deleted. Rows a user or the laboratory still needs are never deleted, whatever their age.
     *
     * @param cutoff the instant before which rows are old enough to go
     * @return the number of rows deleted, 0 or more
     */
    long purgeOlderThan(Instant cutoff);
}
