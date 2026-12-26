package gy.gov.moh.nphrl.labplatform.imports.internal;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * The states of a load (main-application plan 5c (d)) and the moves between them. A load is created in
 * {@link #STAGED}, {@link #REFUSED} or {@link #NOTHING_TO_LOAD} ({@link #CREATED_IN}); every later change of state is one
 * {@link Move}, written by {@link ImportBatchJdbc#move} as one compare-and-set {@code UPDATE}.
 */
enum BatchStatus {
    STAGED,
    ACCEPTING,
    ACCEPTED,
    REVERSING,
    REVERSED,
    DISCARDED,
    REFUSED,
    NOTHING_TO_LOAD;

    /** The states a load is inserted in: staged, refused (the file refused) or with nothing new to load. */
    static final Set<BatchStatus> CREATED_IN = EnumSet.of(STAGED, REFUSED, NOTHING_TO_LOAD);

    /** Final states: nothing moves a load out of them. {@link #ACCEPTED} is stable but may still be reversed. */
    static final Set<BatchStatus> FINAL = EnumSet.of(REVERSED, DISCARDED, REFUSED, NOTHING_TO_LOAD);

    /** True for a final state ({@link #FINAL}). */
    boolean isFinal() {
        return FINAL.contains(this);
    }

    /**
     * True while {@code finished_at} is null: before a load is accepted or settled. Every other state has an end time
     * (the migration's {@code import_batch_finished_when_settled_check}).
     */
    boolean unfinished() {
        return this == STAGED || this == ACCEPTING;
    }

    /** What a move does to the operation's generation. */
    enum Generation {
        KEEP,
        /** {@code operation_generation + 1}: a request that starts a job, or a refusal or recovery that ends one. */
        RAISE
    }

    /** What a move does to {@code operation_started_at}. */
    enum OperationStart {
        KEEP,
        /** Set to now: a request that starts a job. */
        NOW,
        /** Set to null: ends the operation (a success, a refusal or a recovery). */
        CLEAR
    }

    /** What a move does to {@code finished_at}. */
    enum Finish {
        KEEP,
        /** Set to now: a final state, or {@link #ACCEPTED}. */
        NOW
    }

    /**
     * Every move of plan 5c (d), with the columns it sets besides {@code status} and {@code version} (which every
     * move raises by one). The plan's rules: a request that starts a job raises the generation and sets the start; a
     * refusal or a recovery raises the generation and clears the start; entering a final state or {@code ACCEPTED} sets
     * {@code finished_at}. A success (accepted, reversed) keeps the generation and clears the start, because the column
     * is "set when the current operation … was requested; null otherwise" (plan (d); the table's
     * {@code import_batch_operation_started_check}; code review of S5-U2, round 1). A person's or the expiry's discard
     * keeps both (a staged load has no start).
     */
    enum Move {
        /** A person requests the accept (S5.13). */
        ACCEPT_REQUESTED(STAGED, ACCEPTING, Generation.RAISE, OperationStart.NOW, Finish.KEEP),
        /** The accept job inserted the new rows (S5.13a). */
        ACCEPT_SUCCEEDED(ACCEPTING, ACCEPTED, Generation.KEEP, OperationStart.CLEAR, Finish.NOW),
        /** The accept job refused: no longer permitted, or changed since the preview (S5.13a, S5.13b). */
        ACCEPT_REFUSED(ACCEPTING, STAGED, Generation.RAISE, OperationStart.CLEAR, Finish.KEEP),
        /** The sweep returned a stuck accept (S5.15). */
        ACCEPT_RECOVERED(ACCEPTING, STAGED, Generation.RAISE, OperationStart.CLEAR, Finish.KEEP),
        /** The accept job found the profile no longer current or the test retired (S5.13b). */
        ACCEPT_DISCARDED(ACCEPTING, DISCARDED, Generation.RAISE, OperationStart.CLEAR, Finish.NOW),
        /** A refresh at accept left no new row (S5.13b). */
        ACCEPT_FOUND_NOTHING(ACCEPTING, NOTHING_TO_LOAD, Generation.RAISE, OperationStart.CLEAR, Finish.NOW),
        /** A person requests the reverse (S5.14). */
        REVERSE_REQUESTED(ACCEPTED, REVERSING, Generation.RAISE, OperationStart.NOW, Finish.KEEP),
        /** The reverse job deleted what the load inserted (S5.14a). */
        REVERSE_SUCCEEDED(REVERSING, REVERSED, Generation.KEEP, OperationStart.CLEAR, Finish.NOW),
        /** The reverse job refused: no longer permitted, or changed since the load (S5.14, S5.14a). */
        REVERSE_REFUSED(REVERSING, ACCEPTED, Generation.RAISE, OperationStart.CLEAR, Finish.NOW),
        /** The sweep returned a stuck reverse (S5.15). */
        REVERSE_RECOVERED(REVERSING, ACCEPTED, Generation.RAISE, OperationStart.CLEAR, Finish.NOW),
        /** A person discards a staged load (S5.10d). */
        DISCARDED_BY_PERSON(STAGED, DISCARDED, Generation.KEEP, OperationStart.KEEP, Finish.NOW),
        /** The sweep discards a staged load past its expiry (S5.15). */
        STAGING_EXPIRED(STAGED, DISCARDED, Generation.KEEP, OperationStart.KEEP, Finish.NOW);

        private final BatchStatus from;
        private final BatchStatus to;
        private final Generation generation;
        private final OperationStart operationStart;
        private final Finish finish;

        Move(BatchStatus from, BatchStatus to, Generation generation, OperationStart operationStart, Finish finish) {
            this.from = from;
            this.to = to;
            this.generation = generation;
            this.operationStart = operationStart;
            this.finish = finish;
        }

        BatchStatus from() {
            return from;
        }

        BatchStatus to() {
            return to;
        }

        Generation generation() {
            return generation;
        }

        OperationStart operationStart() {
            return operationStart;
        }

        Finish finish() {
            return finish;
        }
    }

    /** The first move from {@code from} to {@code to}, if the plan has one. */
    static Optional<Move> find(BatchStatus from, BatchStatus to) {
        return Arrays.stream(Move.values())
                .filter(move -> move.from() == from && move.to() == to)
                .findFirst();
    }

    /** Whether any move leads from {@code from} to {@code to}. */
    static boolean canMove(BatchStatus from, BatchStatus to) {
        return find(from, to).isPresent();
    }
}
