package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Number and date text for the PDF summary (plan S3.10, decision 6; row U1-8): every {@code number} case of the shared
 * case file, both percentage rules ({@code percent-*}, the tiles; {@code chart-percent-*}, the weekly tables and period
 * lines), and the house date formats.
 */
class NumberTextTest {

    @Test
    void everyNumberCaseGivesTheDashboardsText() {
        List<JsonNode> cases = SummaryCases.cases("number");
        SoftAssertions softly = new SoftAssertions();
        int ran = 0;
        for (JsonNode entry : cases) {
            String id = SummaryCases.id(entry);
            JsonNode input = entry.get("input");
            double value = Double.parseDouble(SummaryCases.text(input, "value"));
            String fn = SummaryCases.text(input, "fn");
            String text = switch (fn) {
                case "formatNumber" ->
                    NumberText.number(value, SummaryCases.lng(input, "decimals").intValue());
                case "formatPercent" -> NumberText.tilePercent(value);
                case "chartPercent" -> NumberText.chartPercent(value);
                default -> throw new IllegalStateException(id + ": a number function the cases do not use: " + fn);
            };
            SummaryCases.assertFields(entry.get("expected"), SummaryCases.NUMBER_FIELDS, id + ": expected");
            softly.assertThat(text).as("case %s", id).isEqualTo(SummaryCases.text(entry.get("expected"), "text"));
            ran++;
        }
        softly.assertAll();
        // Guard: every case of the kind ran, and the file holds the planned number of them.
        assertThat(ran).as("number cases run").isEqualTo(cases.size());
        assertThat(cases).hasSize(SummaryCases.PLANNED_COUNTS.get("number"));
    }

    @Test
    void weeklyTablesAndPeriodLinesRoundPercentagesAsTheTilesDo() {
        // S3.6: 829 of 2,000 reads 41.5% in the table as on the tile (0.4145 * 100 is 41.449999999999996, tidied to
        // 41.45 at 15 significant digits, then half up); before S3.6 the table read 41.4%.
        assertThat(NumberText.tilePercent(0.4145)).isEqualTo("41.5%");
        assertThat(NumberText.chartPercent(0.4145)).isEqualTo("41.5%");
        assertThat(NumberText.chartPercentFigure(0.4145)).isEqualTo("41.5");
        assertThat(NumberText.chartPercent(0.0045)).isEqualTo("0.5%");
        assertThat(NumberText.chartPercentFigure(0.0045)).isEqualTo("0.5");
        for (double share : new double[] {0, 0.0045, 0.1875, 0.3145, 0.4145, 0.5, 0.99999, 1}) {
            assertThat(NumberText.chartPercent(share)).as("%s", share).isEqualTo(NumberText.tilePercent(share));
            assertThat(NumberText.chartPercentFigure(share) + "%")
                    .as("%s", share)
                    .isEqualTo(NumberText.tilePercent(share));
        }
    }

    @Test
    void countsAndHoursAreGroupedAndRounded() {
        assertThat(NumberText.count(0)).isEqualTo("0");
        assertThat(NumberText.count(1_234_567)).isEqualTo("1,234,567");
        assertThat(NumberText.count(999)).isEqualTo("999");
        assertThat(NumberText.count(1000)).isEqualTo("1,000");
        assertThat(NumberText.hours(252)).isEqualTo("4.2");
        assertThat(NumberText.hours(255)).isEqualTo("4.3");
        assertThat(NumberText.hours(531)).isEqualTo("8.9");
    }

    @Test
    void numbersRefuseWhatTheDashboardRefuses() {
        assertThatThrownBy(() -> NumberText.number(Double.NaN, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> NumberText.number(Double.POSITIVE_INFINITY, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> NumberText.number(1, 7)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> NumberText.tilePercent(-0.1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> NumberText.chartPercent(1.5)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void datesFollowTheHouseFormats() {
        assertThat(NumberText.date(LocalDate.of(2026, 5, 27))).isEqualTo("27 May 2026");
        assertThat(NumberText.date(LocalDate.of(2026, 9, 3))).isEqualTo("3 Sep 2026");
        assertThat(NumberText.dayMonth(LocalDate.of(2026, 11, 18))).isEqualTo("18 Nov");
        assertThat(NumberText.dateRange(LocalDate.of(2026, 8, 24), LocalDate.of(2026, 11, 21)))
                .isEqualTo("24 Aug \u2013 21 Nov 2026");
        assertThat(NumberText.dateRange(LocalDate.of(2025, 12, 2), LocalDate.of(2026, 1, 30)))
                .isEqualTo("2 Dec 2025 \u2013 30 Jan 2026");
        assertThat(NumberText.dateRange(LocalDate.of(2026, 11, 21), LocalDate.of(2026, 11, 21)))
                .isEqualTo("21 Nov 2026");
        assertThat(NumberText.inPeriod("21 Nov 2026")).isEqualTo("on 21 Nov 2026");
        assertThat(NumberText.inPeriod("12 Nov \u2013 18 Nov 2026")).isEqualTo("in 12 Nov \u2013 18 Nov 2026");
        assertThatThrownBy(() -> NumberText.dateRange(LocalDate.of(2026, 1, 2), LocalDate.of(2026, 1, 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void weeksStartOnMonday() {
        assertThat(NumberText.mondayOf(LocalDate.of(2026, 11, 22))).isEqualTo(LocalDate.of(2026, 11, 16));
        assertThat(NumberText.mondayOf(LocalDate.of(2026, 11, 16))).isEqualTo(LocalDate.of(2026, 11, 16));
        assertThat(NumberText.inclusiveDays(LocalDate.of(2026, 11, 16), LocalDate.of(2026, 11, 22)))
                .isEqualTo(7);
    }
}
