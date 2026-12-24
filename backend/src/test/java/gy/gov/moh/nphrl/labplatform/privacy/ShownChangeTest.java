package gy.gov.moh.nphrl.labplatform.privacy;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Changes between periods (plan M4.8; R6): hidden when either side is hidden; the basis as {@code describeChange}
 * decides it today (a count below 30 before changes "from N", otherwise in percent; a rate in points; a turnaround in
 * hours); a change that rounds to 0.0 is "no change".
 */
class ShownChangeTest {

    private static final Audience FIGURES_ONLY = Audience.FIGURES_ONLY;

    private final SmallCounts engine = new SmallCounts(new PrivacyProperties(5, false));

    private ShownCount count(long raw) {
        return engine.count(raw, 5, FIGURES_ONLY);
    }

    @Test
    void aHiddenCurrentCountHidesTheChange() {
        ShownChange change = engine.change(count(3), count(40));

        assertThat(change.isHidden()).isTrue();
        assertThat(change.direction()).isNull();
        assertThat(change.basis()).isNull();
        assertThat(change.amount()).isNull();
        assertThat(change).hasToString("Hidden");
    }

    @Test
    void aHiddenPreviousCountHidesTheChange() {
        ShownChange change = engine.change(count(40), count(2));

        assertThat(change.isHidden()).isTrue();
        assertThat(change.basis()).isNull();
    }

    @Test
    void belowThirtyBeforeTheChangeIsFromTheCount() {
        ShownChange up = engine.change(count(40), count(12));
        ShownChange down = engine.change(count(5), count(29));
        ShownChange same = engine.change(count(12), count(12));

        assertThat(up.basis()).isEqualTo(ChangeBasis.FROM_COUNT);
        assertThat(up.direction()).isEqualTo(ChangeDirection.UP);
        assertThat(up).hasToString("up from 12");
        assertThat(down.direction()).isEqualTo(ChangeDirection.DOWN);
        assertThat(down).hasToString("down from 29");
        assertThat(same.direction()).isEqualTo(ChangeDirection.NONE);
        assertThat(same).hasToString("no change");
    }

    @Test
    void fromThirtyBeforeTheChangeIsInPercent() {
        ShownChange up = engine.change(count(112), count(100));
        ShownChange down = engine.change(count(30), count(40));

        assertThat(up.basis()).isEqualTo(ChangeBasis.PERCENT);
        assertThat(up.direction()).isEqualTo(ChangeDirection.UP);
        assertThat(up).hasToString("up 12.0%");
        assertThat(down.basis()).isEqualTo(ChangeBasis.PERCENT);
        assertThat(down).hasToString("down 25.0%");
    }

    /** A percent change that rounds to 0.0 at one decimal is "no change", as the dashboard decides it. */
    @Test
    void aChangeThatRoundsToZeroIsNoChange() {
        ShownChange tiny = engine.change(count(10001), count(10000));

        assertThat(tiny.direction()).isEqualTo(ChangeDirection.NONE);
        assertThat(tiny).hasToString("no change");
    }

    @Test
    void aRateChangesInPoints() {
        ShownRate now = engine.rate(45, 100, 5, FIGURES_ONLY);
        ShownRate before = engine.rate(48, 100, 5, FIGURES_ONLY);

        ShownChange change = engine.change(now, before);

        assertThat(change.basis()).isEqualTo(ChangeBasis.POINTS);
        assertThat(change.direction()).isEqualTo(ChangeDirection.DOWN);
        assertThat(change).hasToString("down 3.0 points");
    }

    @Test
    void aHiddenRateHidesTheChangeAndNoTestsLeavesItAbsent() {
        ShownRate shown = engine.rate(45, 100, 5, FIGURES_ONLY);

        ShownChange hidden = engine.change(shown, engine.rate(3, 100, 5, FIGURES_ONLY));
        ShownChange absent = engine.change(shown, engine.rate(0, 0, 5, FIGURES_ONLY));

        assertThat(hidden.isHidden()).isTrue();
        assertThat(absent.isHidden()).isFalse();
        assertThat(absent.direction()).isNull();
        assertThat(absent.basis()).isNull();
        assertThat(absent).hasToString("\u2013");
    }

    @Test
    void aTurnaroundChangesInHours() {
        ShownMeasure now = engine.measure(312.0, 40, 5, FIGURES_ONLY);
        ShownMeasure before = engine.measure(240.0, 40, 5, FIGURES_ONLY);

        ShownChange change = engine.change(now, before);

        assertThat(change.basis()).isEqualTo(ChangeBasis.HOURS);
        assertThat(change.direction()).isEqualTo(ChangeDirection.UP);
        assertThat(change).hasToString("up 1.2 hours");
    }

    @Test
    void aHiddenTurnaroundHidesTheChangeAndNoDataLeavesItAbsent() {
        ShownMeasure shown = engine.measure(312.0, 40, 5, FIGURES_ONLY);

        assertThat(engine.change(shown, engine.measure(240.0, 4, 5, FIGURES_ONLY))
                        .isHidden())
                .isTrue();
        ShownChange absent = engine.change(shown, engine.measure(null, 0, 5, FIGURES_ONLY));
        assertThat(absent.isHidden()).isFalse();
        assertThat(absent.direction()).isNull();
    }

    @Test
    void aRecordReaderSeesTheChangeOfSmallCounts() {
        ShownChange change =
                engine.change(engine.count(3, 5, Audience.RECORD_READER), engine.count(2, 5, Audience.RECORD_READER));

        assertThat(change.isHidden()).isFalse();
        assertThat(change).hasToString("up from 2");
    }
}
