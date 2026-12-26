package gy.gov.moh.nphrl.labplatform.imports.internal;

import static gy.gov.moh.nphrl.labplatform.imports.internal.BatchStatus.ACCEPTED;
import static gy.gov.moh.nphrl.labplatform.imports.internal.BatchStatus.ACCEPTING;
import static gy.gov.moh.nphrl.labplatform.imports.internal.BatchStatus.DISCARDED;
import static gy.gov.moh.nphrl.labplatform.imports.internal.BatchStatus.NOTHING_TO_LOAD;
import static gy.gov.moh.nphrl.labplatform.imports.internal.BatchStatus.REFUSED;
import static gy.gov.moh.nphrl.labplatform.imports.internal.BatchStatus.REVERSED;
import static gy.gov.moh.nphrl.labplatform.imports.internal.BatchStatus.REVERSING;
import static gy.gov.moh.nphrl.labplatform.imports.internal.BatchStatus.STAGED;
import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.imports.internal.BatchStatus.Finish;
import gy.gov.moh.nphrl.labplatform.imports.internal.BatchStatus.Generation;
import gy.gov.moh.nphrl.labplatform.imports.internal.BatchStatus.Move;
import gy.gov.moh.nphrl.labplatform.imports.internal.BatchStatus.OperationStart;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The states of a load and every move between them (main-application plan 5c (d), S5.3), written out here from the
 * plan's text independently of {@link BatchStatus}, with the columns each move sets ({@code BatchStatusTest} in the
 * plan's words: "every move of (d), ACCEPTING → DISCARDED included").
 */
class BatchStatusTest {

    /** Plan 5c (d), "States", as pairs: exactly these moves exist (a pair may have more than one move). */
    private static final Set<List<BatchStatus>> PLAN_MOVES = Set.of(
            List.of(STAGED, ACCEPTING),
            List.of(ACCEPTING, ACCEPTED),
            List.of(ACCEPTED, REVERSING),
            List.of(REVERSING, REVERSED),
            List.of(ACCEPTING, STAGED),
            List.of(REVERSING, ACCEPTED),
            List.of(STAGED, DISCARDED),
            List.of(ACCEPTING, DISCARDED),
            List.of(ACCEPTING, NOTHING_TO_LOAD));

    @Test
    void theMovesAreExactlyThePlans() {
        Set<List<BatchStatus>> pairs = Arrays.stream(Move.values())
                .map(move -> List.of(move.from(), move.to()))
                .collect(Collectors.toSet());

        assertThat(pairs).isEqualTo(PLAN_MOVES);
        assertThat(BatchStatus.canMove(ACCEPTING, DISCARDED)).isTrue();
        assertThat(BatchStatus.canMove(STAGED, ACCEPTED))
                .as("accept goes through ACCEPTING")
                .isFalse();
        assertThat(BatchStatus.canMove(ACCEPTED, STAGED)).isFalse();
        assertThat(BatchStatus.find(REVERSING, REVERSED)).contains(Move.REVERSE_SUCCEEDED);
    }

    @Test
    void aLoadIsCreatedStagedRefusedOrWithNothingToLoadAndNothingLeavesAFinalState() {
        assertThat(BatchStatus.CREATED_IN).containsExactlyInAnyOrder(STAGED, REFUSED, NOTHING_TO_LOAD);
        assertThat(BatchStatus.FINAL).containsExactlyInAnyOrder(REVERSED, DISCARDED, REFUSED, NOTHING_TO_LOAD);
        for (Move move : Move.values()) {
            assertThat(move.from().isFinal())
                    .as("%s leaves a final state", move)
                    .isFalse();
        }
        assertThat(ACCEPTED.isFinal())
                .as("ACCEPTED is stable but may still be reversed")
                .isFalse();
        assertThat(Arrays.stream(Move.values()).map(Move::to).filter(REFUSED::equals))
                .as("REFUSED is only ever created, never moved into")
                .isEmpty();
    }

    /** The migration's {@code import_batch_finished_when_settled_check}: no end exactly while STAGED or ACCEPTING. */
    @Test
    void onlyStagedAndAcceptingAreUnfinished() {
        assertThat(Arrays.stream(BatchStatus.values()).filter(BatchStatus::unfinished))
                .containsExactlyInAnyOrder(STAGED, ACCEPTING);
    }

    /**
     * Plan 5c (d): a request that starts a job raises the generation and sets the start; a refusal or a recovery raises
     * the generation and clears the start; entering a final state or ACCEPTED sets the end; a success and a discard by a
     * person or the expiry keep the generation and the start.
     */
    @ParameterizedTest
    @EnumSource(Move.class)
    void eachMoveSetsTheColumnsThePlanGivesIt(Move move) {
        Kind kind = KINDS.stream()
                .filter(candidate -> candidate.moves().contains(move))
                .findFirst()
                .orElseThrow();
        assertThat(move.generation()).as("generation").isEqualTo(kind.generation());
        assertThat(move.operationStart()).as("operation start").isEqualTo(kind.operationStart());
        boolean ends = move.to().isFinal() || move.to() == ACCEPTED;
        assertThat(move.finish()).as("finished_at").isEqualTo(ends ? Finish.NOW : Finish.KEEP);
        assertThat(move.to().unfinished())
                .as("the end time agrees with the migration's check after the move")
                .isEqualTo(move.finish() == Finish.KEEP && move.from().unfinished());
    }

    /** The kinds of move of plan 5c (d), each listed by name, so that a new move must be placed in one. */
    private record Kind(Set<Move> moves, Generation generation, OperationStart operationStart) {}

    private static final List<Kind> KINDS = List.of(
            new Kind(EnumSet.of(Move.ACCEPT_REQUESTED, Move.REVERSE_REQUESTED), Generation.RAISE, OperationStart.NOW),
            new Kind(
                    EnumSet.of(
                            Move.ACCEPT_REFUSED,
                            Move.ACCEPT_RECOVERED,
                            Move.ACCEPT_DISCARDED,
                            Move.ACCEPT_FOUND_NOTHING,
                            Move.REVERSE_REFUSED,
                            Move.REVERSE_RECOVERED),
                    Generation.RAISE,
                    OperationStart.CLEAR),
            // A success keeps the generation and clears the start: "null otherwise" (code review of S5-U2, round 1).
            new Kind(EnumSet.of(Move.ACCEPT_SUCCEEDED, Move.REVERSE_SUCCEEDED), Generation.KEEP, OperationStart.CLEAR),
            new Kind(EnumSet.of(Move.DISCARDED_BY_PERSON, Move.STAGING_EXPIRED), Generation.KEEP, OperationStart.KEEP));

    @Test
    void everyMoveIsOfExactlyOneKind() {
        for (Move move : Move.values()) {
            assertThat(KINDS.stream().filter(kind -> kind.moves().contains(move)))
                    .as("%s", move)
                    .hasSize(1);
        }
    }

    /**
     * The table's {@code import_batch_operation_started_check}, walked over every move: starting from a load whose
     * start is set exactly while an accept or reverse runs, every move leaves it so (plan (d): "null otherwise").
     */
    @Test
    void everyMoveKeepsTheStartSetExactlyWhileAnOperationRuns() {
        Set<BatchStatus> running = EnumSet.of(BatchStatus.ACCEPTING, BatchStatus.REVERSING);
        for (Move move : Move.values()) {
            boolean startBefore = running.contains(move.from());
            boolean startAfter = switch (move.operationStart()) {
                case NOW -> true;
                case CLEAR -> false;
                case KEEP -> startBefore;
            };
            assertThat(startAfter).as("%s", move).isEqualTo(running.contains(move.to()));
        }
    }
}
