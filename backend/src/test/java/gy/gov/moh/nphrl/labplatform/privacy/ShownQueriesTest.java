package gy.gov.moh.nphrl.labplatform.privacy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongFunction;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * The same-answer rule of plan (f), "The shown types' queries" (round 4, finding 6): for each threshold {@code k} in
 * {5, 10, 50} and every hidden raw value from 1 to {@code k - 1}, every query ({@code isHidden}, {@code isZero},
 * {@code hasNoTests}, {@code isLowConfidence}, {@code hasBand}, {@code isTooFew}, {@code hasData}, {@code direction},
 * {@code basis}), the JSON, {@code toString()}, {@code equals} and {@code hashCode} give one answer. So nothing a
 * consumer may read tells one hidden value from another. {@code k} = 50 is the case where hidden values straddle every
 * fixed threshold of 30.
 *
 * <p>Each case builds every hidden variant with the engine, reduces each to one "answer" (all its queries and its JSON),
 * and requires exactly one distinct answer, plus pairwise {@code equals} and equal hash codes.
 */
class ShownQueriesTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** The other side of a rate or a change: below and above 30, and well above. */
    private static final long[] OTHER_SIDES = {29, 31, 60, 200};

    private final SmallCounts engine = new SmallCounts(new PrivacyProperties(5, false));

    private static final Audience FIGURES_ONLY = Audience.FIGURES_ONLY;

    // ---- counts ----

    @ParameterizedTest(name = "k = {0}")
    @ValueSource(ints = {5, 10, 50})
    void everyHiddenCountGivesOneAnswer(int k) {
        List<ShownCount> hidden = hiddenRange(k, raw -> engine.count(raw, k, FIGURES_ONLY));

        assertOneAnswer(hidden, ShownQueriesTest::answer);
        for (ShownCount count : hidden) {
            assertThat(count.isHidden()).isTrue();
            assertThat(count.isZero()).as("a hidden count is never zero").isFalse();
            assertThat(count.toString()).isEqualTo("Fewer than " + k);
            assertThat(count.toString().replace(String.valueOf(k), ""))
                    .as("no digit other than k")
                    .doesNotContainPattern("[0-9]");
        }
    }

    @Test
    void isZeroIsTrueOnlyForAShownZero() {
        assertThat(engine.count(0, 5, FIGURES_ONLY).isZero()).isTrue();
        assertThat(engine.count(5, 5, FIGURES_ONLY).isZero()).isFalse();
        assertThat(engine.count(1, 5, FIGURES_ONLY).isZero()).isFalse();
    }

    @Test
    void twoHiddenCountsAreEqualButNotUnderDifferentThresholds() {
        ShownCount one = engine.count(1, 5, FIGURES_ONLY);
        ShownCount four = engine.count(4, 5, FIGURES_ONLY);

        assertThat(one).isEqualTo(four).hasSameHashCodeAs(four);
        assertThat(one).isNotEqualTo(engine.count(1, 10, FIGURES_ONLY));
        assertThat(engine.count(5, 5, FIGURES_ONLY)).isNotEqualTo(engine.count(6, 5, FIGURES_ONLY));
    }

    // ---- rates ----

    @ParameterizedTest(name = "k = {0}")
    @ValueSource(ints = {5, 10, 50})
    void everyRateHiddenByItsNumeratorGivesOneAnswer(int k) {
        for (long denominator : OTHER_SIDES) {
            for (int minimum : new int[] {0, 30}) {
                List<ShownRate> hidden = new ArrayList<>();
                for (long numerator = 1; numerator <= Math.min(k - 1, denominator); numerator++) {
                    hidden.add(rate(numerator, denominator, k, minimum));
                }
                assertOneAnswer(hidden, ShownQueriesTest::answer);
                assertThat(hidden).allSatisfy(rate -> assertHiddenRate(rate));
            }
        }
    }

    @ParameterizedTest(name = "k = {0}")
    @ValueSource(ints = {5, 10, 50})
    void everyRateHiddenByItsDenominatorGivesOneAnswer(int k) {
        for (long numerator : new long[] {0, 1, 29, 31}) {
            for (int minimum : new int[] {0, 30}) {
                List<ShownRate> hidden = new ArrayList<>();
                for (long denominator = Math.max(numerator, 1); denominator <= k - 1; denominator++) {
                    hidden.add(rate(numerator, denominator, k, minimum));
                }
                if (hidden.isEmpty()) {
                    // A numerator of k or more cannot sit over a hidden denominator (29 and 31 for k = 5 or 10).
                    assertThat(numerator).isGreaterThanOrEqualTo(k);
                    continue;
                }
                assertOneAnswer(hidden, ShownQueriesTest::answer);
                assertThat(hidden).allSatisfy(rate -> assertHiddenRate(rate));
            }
        }
    }

    private static void assertHiddenRate(ShownRate rate) {
        assertThat(rate.isHidden()).isTrue();
        assertThat(rate.hasNoTests()).isFalse();
        assertThat(rate.isLowConfidence()).isFalse();
        assertThat(rate.hasBand()).isFalse();
        assertThat(rate.isTooFew()).isFalse();
        assertThat(rate).hasToString("Hidden");
    }

    // ---- measures ----

    @ParameterizedTest(name = "k = {0}")
    @ValueSource(ints = {5, 10, 50})
    void everyMeasureWithAHiddenNGivesOneAnswer(int k) {
        List<ShownMeasure> hidden = hiddenRange(k, n -> engine.measure(n * 7.5, n, k, FIGURES_ONLY));

        assertOneAnswer(hidden, ShownQueriesTest::answer);
        assertThat(hidden).allSatisfy(measure -> {
            assertThat(measure.isHidden()).isTrue();
            assertThat(measure.hasData()).isTrue();
            assertThat(measure.isLowConfidence()).isFalse();
            assertThat(measure).hasToString("Hidden");
        });
    }

    // ---- changes ----

    @ParameterizedTest(name = "k = {0}")
    @ValueSource(ints = {5, 10, 50})
    void everyCountChangeHiddenOnEitherSideGivesOneAnswer(int k) {
        for (long other : OTHER_SIDES) {
            List<ShownChange> hidden = new ArrayList<>();
            ShownCount shown = engine.count(other, k, FIGURES_ONLY);
            for (long raw = 1; raw <= k - 1; raw++) {
                hidden.add(engine.change(engine.count(raw, k, FIGURES_ONLY), shown));
                hidden.add(engine.change(shown, engine.count(raw, k, FIGURES_ONLY)));
            }
            assertOneAnswer(hidden, ShownQueriesTest::answer);
            assertThat(hidden).allSatisfy(ShownQueriesTest::assertHiddenChange);
        }
    }

    @ParameterizedTest(name = "k = {0}")
    @ValueSource(ints = {5, 10, 50})
    void everyRateChangeHiddenOnEitherSideGivesOneAnswer(int k) {
        for (long other : OTHER_SIDES) {
            List<ShownChange> hidden = new ArrayList<>();
            ShownRate shown = engine.rate(other / 2, other, k, FIGURES_ONLY);
            for (long raw = 1; raw <= k - 1; raw++) {
                hidden.add(engine.change(engine.rate(raw, 200, k, FIGURES_ONLY), shown));
                hidden.add(engine.change(shown, engine.rate(0, raw, k, FIGURES_ONLY)));
            }
            assertOneAnswer(hidden, ShownQueriesTest::answer);
            assertThat(hidden).allSatisfy(ShownQueriesTest::assertHiddenChange);
        }
    }

    @ParameterizedTest(name = "k = {0}")
    @ValueSource(ints = {5, 10, 50})
    void everyTurnaroundChangeHiddenOnEitherSideGivesOneAnswer(int k) {
        for (long other : OTHER_SIDES) {
            List<ShownChange> hidden = new ArrayList<>();
            ShownMeasure shown = engine.measure(240.0, other, k, FIGURES_ONLY);
            for (long raw = 1; raw <= k - 1; raw++) {
                hidden.add(engine.change(engine.measure(raw * 30.0, raw, k, FIGURES_ONLY), shown));
                hidden.add(engine.change(shown, engine.measure(raw * 30.0, raw, k, FIGURES_ONLY)));
            }
            assertOneAnswer(hidden, ShownQueriesTest::answer);
            assertThat(hidden).allSatisfy(ShownQueriesTest::assertHiddenChange);
        }
    }

    private static void assertHiddenChange(ShownChange change) {
        assertThat(change.isHidden()).isTrue();
        assertThat(change.direction()).isNull();
        assertThat(change.basis()).isNull();
        assertThat(change).hasToString("Hidden");
    }

    // ---- what no shown type offers ----

    @Test
    void noShownTypeIsComparable() {
        assertThat(List.of(ShownCount.class, ShownRate.class, ShownMeasure.class, ShownChange.class))
                .noneMatch(Comparable.class::isAssignableFrom);
    }

    // ---- helpers ----

    private ShownRate rate(long numerator, long denominator, int k, int minimum) {
        return minimum == 0
                ? engine.rate(numerator, denominator, k, FIGURES_ONLY)
                : engine.rate(numerator, denominator, k, FIGURES_ONLY, minimum);
    }

    private static <T> List<T> hiddenRange(int k, LongFunction<T> make) {
        return LongStream.rangeClosed(1, k - 1).mapToObj(make).toList();
    }

    /** Exactly one answer, and every pair equal with equal hash codes. */
    private static <T> void assertOneAnswer(List<T> values, java.util.function.Function<T, String> answer) {
        assertThat(values).isNotEmpty();
        Set<String> answers = new LinkedHashSet<>();
        values.forEach(value -> answers.add(answer.apply(value)));
        assertThat(answers).as("distinct answers over the hidden values").hasSize(1);
        T first = values.getFirst();
        assertThat(values)
                .allSatisfy(value -> assertThat(value).isEqualTo(first).hasSameHashCodeAs(first));
    }

    private static String answer(ShownCount count) {
        return "hidden=" + count.isHidden() + " zero=" + count.isZero() + " text=" + count + " json="
                + JSON.writeValueAsString(count);
    }

    private static String answer(ShownRate rate) {
        return "hidden=" + rate.isHidden() + " noTests=" + rate.hasNoTests() + " low=" + rate.isLowConfidence()
                + " band=" + rate.hasBand() + " tooFew=" + rate.isTooFew() + " numerator=" + answer(rate.numerator())
                + " denominator=" + answer(rate.denominator()) + " text=" + rate + " json="
                + JSON.writeValueAsString(rate);
    }

    private static String answer(ShownMeasure measure) {
        return "hidden=" + measure.isHidden() + " data=" + measure.hasData() + " low=" + measure.isLowConfidence()
                + " n=" + answer(measure.n()) + " text=" + measure + " json=" + JSON.writeValueAsString(measure);
    }

    private static String answer(ShownChange change) {
        return "hidden=" + change.isHidden() + " direction=" + change.direction() + " basis=" + change.basis()
                + " text=" + change + " json=" + JSON.writeValueAsString(change);
    }
}
