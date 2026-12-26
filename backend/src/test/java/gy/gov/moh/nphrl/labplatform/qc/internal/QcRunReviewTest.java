package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The run review life cycle of plan S2.3a on the entity alone (no database): every combination of review state,
 * derived status and "a reject rule was added", and closing.
 */
class QcRunReviewTest {

    private static final UUID DEPARTMENT = UUID.fromString("0190a000-0000-7000-8000-000000000001");
    private static final UUID TEST = UUID.fromString("0190a000-0000-7000-8000-000000000002");
    private static final Instant T0 = Instant.parse("2026-11-16T12:00:00Z");
    private static final Instant T1 = T0.plusSeconds(60);
    private static final Instant T2 = T0.plusSeconds(120);
    private static final Instant T3 = T0.plusSeconds(180);

    @Test
    void aNewRunIsAcceptedWithNoReview() {
        QcRun run = new QcRun(DEPARTMENT, TEST, T0);

        assertThat(run.getStatus()).isEqualTo(QcRunStatus.ACCEPTED);
        assertThat(run.getReviewState()).isEqualTo(QcReviewState.NONE);
        assertThat(run.getReviewChangedAt()).isNull();
    }

    /**
     * Every row of the transition table: start state (reached from a new run), derived status, rule added, then the
     * expected transition and review state.
     */
    @ParameterizedTest(name = "{0} + {1} (rule added: {2}) -> {3}, {4}")
    @CsvSource({
        "NONE,   ACCEPTED, false, UNCHANGED, NONE",
        "NONE,   WARNING,  false, UNCHANGED, NONE",
        "NONE,   REJECTED, true,  OPENED,    OPEN",
        "NONE,   REJECTED, false, OPENED,    OPEN",
        "OPEN,   REJECTED, true,  UNCHANGED, OPEN",
        "OPEN,   REJECTED, false, UNCHANGED, OPEN",
        "OPEN,   WARNING,  false, CLEARED,   NONE",
        "OPEN,   ACCEPTED, false, CLEARED,   NONE",
        "CLOSED, REJECTED, true,  REOPENED,  OPEN",
        "CLOSED, REJECTED, false, UNCHANGED, CLOSED",
        "CLOSED, WARNING,  false, UNCHANGED, CLOSED",
        "CLOSED, ACCEPTED, false, UNCHANGED, CLOSED"
    })
    void transitions(
            QcReviewState start,
            QcRunStatus derived,
            boolean ruleAdded,
            QcReviewTransition expectedTransition,
            QcReviewState expectedReview) {
        QcRun run = runIn(start);
        Instant before = run.getReviewChangedAt();

        QcReviewTransition transition = run.applyEvaluation(derived, ruleAdded, T3);

        assertThat(transition).isEqualTo(expectedTransition);
        assertThat(run.getStatus()).isEqualTo(derived);
        assertThat(run.getReviewState()).isEqualTo(expectedReview);
        assertThat(run.getReviewChangedAt())
                .isEqualTo(expectedTransition == QcReviewTransition.UNCHANGED ? before : T3);
        // The V11 CHECK: review is NONE unless the run is rejected or was closed.
        assertThat(run.getReviewState() != QcReviewState.OPEN || run.getStatus() == QcRunStatus.REJECTED)
                .isTrue();
    }

    @Test
    void openCloseReopen() {
        QcRun run = new QcRun(DEPARTMENT, TEST, T0);

        assertThat(run.applyEvaluation(QcRunStatus.REJECTED, true, T1)).isEqualTo(QcReviewTransition.OPENED);
        assertThat(run.closeReview(T2)).isEqualTo(QcReviewTransition.CLOSED);
        assertThat(run.getReviewState()).isEqualTo(QcReviewState.CLOSED);
        assertThat(run.getReviewChangedAt()).isEqualTo(T2);
        assertThat(run.getStatus()).isEqualTo(QcRunStatus.REJECTED);

        assertThat(run.applyEvaluation(QcRunStatus.REJECTED, true, T3)).isEqualTo(QcReviewTransition.REOPENED);
        assertThat(run.getReviewState()).isEqualTo(QcReviewState.OPEN);
        assertThat(run.getReviewChangedAt()).isEqualTo(T3);
    }

    @Test
    void runAndReviewTimesAreHeldAtDatabasePrecision() {
        QcRun run = new QcRun(DEPARTMENT, TEST, T0.plusNanos(1_900));
        assertThat(run.getRunAt()).isEqualTo(T0.plusNanos(1_000));

        run.applyEvaluation(QcRunStatus.REJECTED, true, T1.plusNanos(999));
        assertThat(run.getReviewChangedAt()).isEqualTo(T1);

        run.closeReview(T2.plusNanos(2_500));
        assertThat(run.getReviewChangedAt()).isEqualTo(T2.plusNanos(2_000));
    }

    @Test
    void onlyAnOpenReviewCanBeClosed() {
        QcRun none = new QcRun(DEPARTMENT, TEST, T0);
        QcRun closed = runIn(QcReviewState.CLOSED);

        assertThatThrownBy(() -> none.closeReview(T3)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> closed.closeReview(T3)).isInstanceOf(IllegalStateException.class);
        assertThat(none.getReviewState()).isEqualTo(QcReviewState.NONE);
        assertThat(none.getReviewChangedAt()).isNull();
        assertThat(closed.getReviewState()).isEqualTo(QcReviewState.CLOSED);
        assertThat(closed.getReviewChangedAt()).isEqualTo(T2);
    }

    private static QcRun runIn(QcReviewState state) {
        QcRun run = new QcRun(DEPARTMENT, TEST, T0);
        if (state != QcReviewState.NONE) {
            run.applyEvaluation(QcRunStatus.REJECTED, true, T1);
        }
        if (state == QcReviewState.CLOSED) {
            run.closeReview(T2);
        }
        assertThat(run.getReviewState()).isEqualTo(state);
        return run;
    }
}
