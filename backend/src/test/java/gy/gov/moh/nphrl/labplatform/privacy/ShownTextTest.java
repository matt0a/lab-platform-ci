package gy.gov.moh.nphrl.labplatform.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The one formatter (plan M4.8b; (f), "The formatter's contract"): every signature with a shown, a hidden and an absent
 * value; the rounding cases of today's {@code NumberTextTest} and the shared case file of {@code lib/format.test.ts};
 * the mark; and the same-answer rule: for each {@code k} in {5, 10, 50}, every hidden raw value gives one output per
 * signature. Expected interval texts were worked out independently of this code (the Wilson formula of the
 * {@code lab-qc-statistics} skill, in a scratch script), not by calling the engine.
 */
class ShownTextTest {

    private static final String DASH = "\u2013";

    private static final Audience FIGURES_ONLY = Audience.FIGURES_ONLY;

    private final SmallCounts engine = new SmallCounts(new PrivacyProperties(5, false));

    private ShownCount shown(long value) {
        return engine.count(value, 5, Audience.RECORD_READER);
    }

    private ShownRate shownRate(long numerator, long denominator) {
        return engine.rate(numerator, denominator, 5, Audience.RECORD_READER);
    }

    // ---- count ----

    @Test
    void aCountIsGroupedOrFewerThanItsThreshold() {
        assertThat(ShownText.count(shown(1284))).isEqualTo("1,284");
        assertThat(ShownText.count(shown(0))).isEqualTo("0");
        assertThat(ShownText.count(engine.count(3, 5, FIGURES_ONLY))).isEqualTo("Fewer than 5");
        assertThat(ShownText.count(engine.count(9, 10, FIGURES_ONLY))).isEqualTo("Fewer than 10");
    }

    @Test
    void aCountWithItsNounTakesThePluralWhenHidden() {
        assertThat(ShownText.count(shown(1), "result", "results")).isEqualTo("1 result");
        assertThat(ShownText.count(shown(3), "result", "results")).isEqualTo("3 results");
        assertThat(ShownText.count(shown(0), "result", "results")).isEqualTo("0 results");
        assertThat(ShownText.count(shown(1284), "result", "results")).isEqualTo("1,284 results");
        for (long raw = 1; raw <= 4; raw++) {
            assertThat(ShownText.count(engine.count(raw, 5, FIGURES_ONLY), "result", "results"))
                    .as("hidden %s", raw)
                    .isEqualTo("Fewer than 5 results");
        }
        assertThatThrownBy(() -> ShownText.count(shown(1), " ", "results"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- percent, bounds, interval ----

    @Test
    void aPercentInBothFormsOrHiddenOrAbsent() {
        ShownRate rate = shownRate(829, 2000);

        assertThat(ShownText.percent(rate, PercentForm.WITH_SIGN)).isEqualTo("41.5%");
        assertThat(ShownText.percent(rate, PercentForm.DIGITS)).isEqualTo("41.5");
        assertThat(ShownText.percent(engine.rate(3, 40, 5, FIGURES_ONLY), PercentForm.WITH_SIGN))
                .isEqualTo("Hidden");
        assertThat(ShownText.percent(shownRate(0, 0), PercentForm.WITH_SIGN)).isEqualTo(DASH);
        assertThat(ShownText.percent(engine.rate(20, 29, 5, Audience.RECORD_READER, 30), PercentForm.DIGITS))
                .as("too few: no share")
                .isEqualTo(DASH);
    }

    @Test
    void theBoundsAndTheIntervalInBothFormsOrHiddenOrAbsent() {
        ShownRate rate = shownRate(12, 100);
        ShownRate hidden = engine.rate(3, 100, 5, FIGURES_ONLY);
        ShownRate noBand = shownRate(0, 0);

        assertThat(ShownText.lower(rate, PercentForm.WITH_SIGN)).isEqualTo("7.0%");
        assertThat(ShownText.lower(rate, PercentForm.DIGITS)).isEqualTo("7.0");
        assertThat(ShownText.upper(rate, PercentForm.WITH_SIGN)).isEqualTo("19.8%");
        assertThat(ShownText.upper(rate, PercentForm.DIGITS)).isEqualTo("19.8");
        assertThat(ShownText.interval(rate, PercentForm.WITH_SIGN)).isEqualTo("7.0% to 19.8%");
        assertThat(ShownText.interval(rate, PercentForm.DIGITS)).isEqualTo("7.0 to 19.8");
        for (PercentForm form : PercentForm.values()) {
            assertThat(ShownText.lower(hidden, form)).isEqualTo("Hidden");
            assertThat(ShownText.upper(hidden, form)).isEqualTo("Hidden");
            assertThat(ShownText.interval(hidden, form)).isEqualTo("Hidden");
            assertThat(ShownText.lower(noBand, form)).isEqualTo(DASH);
            assertThat(ShownText.upper(noBand, form)).isEqualTo(DASH);
            assertThat(ShownText.interval(noBand, form)).isEqualTo(DASH);
        }
        assertThat(ShownText.interval(shownRate(5, 167), PercentForm.WITH_SIGN)).isEqualTo("1.3% to 6.8%");
        assertThat(ShownText.interval(shownRate(38, 40), PercentForm.WITH_SIGN)).isEqualTo("83.5% to 98.6%");
    }

    // ---- hours ----

    @Test
    void hoursFromMinutesOrHiddenOrAbsent() {
        assertThat(ShownText.hours(engine.measure(252.0, 40, 5, FIGURES_ONLY))).isEqualTo("4.2");
        assertThat(ShownText.hours(engine.measure(249.0, 40, 5, FIGURES_ONLY))).isEqualTo("4.2");
        assertThat(ShownText.hours(engine.measure(255.0, 40, 5, FIGURES_ONLY))).isEqualTo("4.3");
        assertThat(ShownText.hours(engine.measure(531.0, 40, 5, FIGURES_ONLY))).isEqualTo("8.9");
        assertThat(ShownText.hours(engine.measure(252.0, 4, 5, FIGURES_ONLY))).isEqualTo("Hidden");
        assertThat(ShownText.hours(engine.measure(null, 0, 5, FIGURES_ONLY))).isEqualTo(DASH);
    }

    // ---- change ----

    @Test
    void aChangeInEachBasisOrNoChangeOrHiddenOrAbsent() {
        assertThat(ShownText.change(engine.change(shown(2801), shown(2500))))
                .as("12.04% at one decimal")
                .isEqualTo("up 12.0%");
        assertThat(ShownText.change(engine.change(shown(30), shown(40)))).isEqualTo("down 25.0%");
        assertThat(ShownText.change(engine.change(shownRate(45, 100), shownRate(48, 100))))
                .isEqualTo("down 3.0 points");
        assertThat(ShownText.change(engine.change(
                        engine.measure(312.0, 40, 5, FIGURES_ONLY), engine.measure(240.0, 40, 5, FIGURES_ONLY))))
                .isEqualTo("up 1.2 hours");
        assertThat(ShownText.change(engine.change(shown(40), shown(12)))).isEqualTo("up from 12");
        assertThat(ShownText.change(engine.change(shown(12), shown(12)))).isEqualTo("no change");
        assertThat(ShownText.change(engine.change(shown(10001), shown(10000)))).isEqualTo("no change");
        assertThat(ShownText.change(engine.change(engine.count(3, 5, FIGURES_ONLY), shown(40))))
                .isEqualTo("Hidden");
        assertThat(ShownText.change(engine.change(shownRate(45, 100), shownRate(0, 0))))
                .isEqualTo(DASH);
    }

    // ---- rounding, carried over ----

    @Test
    void theRoundingCasesOfTodayCarryOver() {
        assertThat(ShownText.percent(shownRate(829, 2000), PercentForm.DIGITS))
                .as("0.4145: the 15-digit step")
                .isEqualTo("41.5");
        assertThat(ShownText.percent(shownRate(629, 2000), PercentForm.DIGITS))
                .as("0.3145")
                .isEqualTo("31.5");
        assertThat(ShownText.percent(shownRate(1, 2000), PercentForm.DIGITS))
                .as("0.0005")
                .isEqualTo("0.1");
        assertThat(ShownText.percent(shownRate(9, 2000), PercentForm.WITH_SIGN)).isEqualTo("0.5%");
        assertThat(ShownText.percent(shownRate(375, 2000), PercentForm.WITH_SIGN))
                .isEqualTo("18.8%");
        assertThat(ShownText.count(shown(1_234_567))).isEqualTo("1,234,567");
        assertThat(ShownText.count(shown(999))).isEqualTo("999");
        assertThat(ShownText.count(shown(1000))).isEqualTo("1,000");
    }

    /**
     * Every {@code number} case of the shared case file ({@code pdf/summary-cases.json}, built from the frontend's
     * {@code lib/format.ts}): {@code formatNumber} through the one rounding copy, the percent cases through
     * {@link ShownText#percent} on a rate of {@code value} times 2,000 out of 2,000.
     */
    @Test
    void everyNumberCaseOfTheSharedFileGivesTheSameText() throws IOException {
        JsonNode cases;
        try (InputStream file = getClass().getResourceAsStream("/pdf/summary-cases.json")) {
            assertThat(file).as("the shared case file").isNotNull();
            cases = JsonMapper.builder().build().readTree(file).get("number");
        }
        int ran = 0;
        for (JsonNode entry : cases) {
            JsonNode input = entry.get("input");
            String expected = entry.get("expected").get("text").asString();
            double value = Double.parseDouble(input.get("value").asString());
            String text = switch (input.get("fn").asString()) {
                case "formatNumber" ->
                    Numbers.number(value, input.get("decimals").asInt());
                case "formatPercent", "chartPercent" -> {
                    long numerator = Math.round(value * 2000);
                    assertThat(numerator / 2000.0)
                            .as("%s is a share of 2,000", value)
                            .isEqualTo(value);
                    yield ShownText.percent(shownRate(numerator, 2000), PercentForm.WITH_SIGN);
                }
                default -> throw new IllegalStateException("a function the cases do not use");
            };
            assertThat(text).as(entry.get("id").asString()).isEqualTo(expected);
            ran++;
        }
        assertThat(ran).isEqualTo(20);
    }

    // ---- the mark ----

    @Test
    void theMarkCarriesKindAndKey() {
        FigureMark mark = new FigureMark(FigureMark.Kind.LOWER, "kpi:results.positivity_rate");

        assertThat(mark.kind()).isEqualTo(FigureMark.Kind.LOWER);
        assertThat(mark.key()).isEqualTo("kpi:results.positivity_rate");
        assertThat(mark).isEqualTo(new FigureMark(FigureMark.Kind.LOWER, "kpi:results.positivity_rate"));
        assertThat(mark).isNotEqualTo(new FigureMark(FigureMark.Kind.UPPER, "kpi:results.positivity_rate"));
        assertThatThrownBy(() -> new FigureMark(FigureMark.Kind.COUNT, " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FigureMark(null, "kpi")).isInstanceOf(NullPointerException.class);
    }

    // ---- the same-answer rule ----

    @ParameterizedTest(name = "k = {0}")
    @ValueSource(ints = {5, 10, 50})
    void everyHiddenRawValueGivesOneOutputPerSignature(int k) {
        List<ShownCount> counts = new ArrayList<>();
        List<ShownRate> rates = new ArrayList<>();
        List<ShownMeasure> measures = new ArrayList<>();
        List<ShownChange> changes = new ArrayList<>();
        for (long raw = 1; raw <= k - 1; raw++) {
            counts.add(engine.count(raw, k, FIGURES_ONLY));
            rates.add(engine.rate(raw, 200, k, FIGURES_ONLY));
            rates.add(engine.rate(0, raw, k, FIGURES_ONLY));
            measures.add(engine.measure(raw * 30.0, raw, k, FIGURES_ONLY));
            changes.add(engine.change(engine.count(raw, k, FIGURES_ONLY), engine.count(29, k, FIGURES_ONLY)));
            changes.add(engine.change(engine.count(200, k, FIGURES_ONLY), engine.count(raw, k, FIGURES_ONLY)));
        }

        assertOneOutput(counts, ShownText::count, "Fewer than " + k);
        assertOneOutput(counts, count -> ShownText.count(count, "result", "results"), "Fewer than " + k + " results");
        assertOneOutput(counts, PlotValues::count, null);
        for (PercentForm form : PercentForm.values()) {
            assertOneOutput(rates, rate -> ShownText.percent(rate, form), "Hidden");
            assertOneOutput(rates, rate -> ShownText.lower(rate, form), "Hidden");
            assertOneOutput(rates, rate -> ShownText.upper(rate, form), "Hidden");
            assertOneOutput(rates, rate -> ShownText.interval(rate, form), "Hidden");
        }
        assertOneOutput(rates, PlotValues::rate, null);
        assertOneOutput(rates, PlotValues::lower, null);
        assertOneOutput(rates, PlotValues::upper, null);
        assertOneOutput(measures, ShownText::hours, "Hidden");
        assertOneOutput(measures, PlotValues::hours, null);
        assertOneOutput(changes, ShownText::change, "Hidden");
    }

    private static <T> void assertOneOutput(List<T> values, Function<T, Object> format, Object expected) {
        Set<Object> outputs = new LinkedHashSet<>();
        values.forEach(value -> outputs.add(format.apply(value)));
        assertThat(outputs).hasSize(1);
        assertThat(outputs.iterator().next()).isEqualTo(expected);
    }
}
