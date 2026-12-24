package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The weekly trend table follows the dashboard's rules (plan S3.10; rows U1-6 and U1-8): every {@code trend} case of the
 * shared case file gives its state, reason, texts and rows in {@link TrendTable}, with the chart rule for the table's
 * and the period line's percentages; and the PDF's own texts (no-data line, reasons, cells, asterisk) are the pinned
 * ones.
 */
class TrendTableTest {

    @Test
    void everyTrendCaseGivesTheDashboardsStateAndRows() {
        List<JsonNode> cases = SummaryCases.cases("trend");
        SoftAssertions softly = new SoftAssertions();
        int ran = 0;
        for (JsonNode entry : cases) {
            String id = SummaryCases.id(entry);
            TrendTable table = table(entry);
            JsonNode expected = entry.get("expected");
            SummaryCases.assertFields(expected, SummaryCases.TREND_FIELDS, id + ": expected");
            boolean positivityCase = "POSITIVITY".equals(SummaryCases.text(entry.get("input"), "kind"));
            expected.get("rows")
                    .forEach(row -> SummaryCases.assertFields(
                            row,
                            positivityCase ? SummaryCases.POSITIVITY_ROW_FIELDS : SummaryCases.TURNAROUND_ROW_FIELDS,
                            id + ": a row"));
            softly.assertThat(table.state().name()).as("%s: state", id).isEqualTo(SummaryCases.text(expected, "state"));
            softly.assertThat(table.reason() == null ? null : table.reason().name())
                    .as("%s: reason", id)
                    .isEqualTo(SummaryCases.text(expected, "reason"));
            // The dashboard's empty text is the PDF's no-data line followed by its "Choose another time range." hint.
            softly.assertThat(
                            table.noDataLine() == null
                                    ? null
                                    : table.noDataLine() + " " + SummaryTexts.CHOOSE_ANOTHER_RANGE)
                    .as("%s: emptyText", id)
                    .isEqualTo(SummaryCases.text(expected, "emptyText"));
            softly.assertThat(table.periodLine())
                    .as("%s: periodLine", id)
                    .isEqualTo(SummaryCases.text(expected, "periodLine"));
            boolean positivity = table.kind() == TrendTable.Kind.POSITIVITY;
            List<String> rows = new ArrayList<>();
            table.rows().forEach(row -> rows.add(positivity ? positivityRow(row) : turnaroundRow(row)));
            List<String> expectedRows = new ArrayList<>();
            expected.get("rows")
                    .forEach(row ->
                            expectedRows.add(positivity ? expectedPositivityRow(row) : expectedTurnaroundRow(row)));
            softly.assertThat(rows).as("%s: rows", id).isEqualTo(expectedRows);
            ran++;
        }
        softly.assertAll();
        assertThat(ran).as("trend cases run").isEqualTo(cases.size());
        assertThat(cases).hasSize(SummaryCases.PLANNED_COUNTS.get("trend"));
    }

    @Test
    void noDataGivesTheNoDataLineOnlyWithOnForOneDay() {
        TrendTable week = table(entry("trend-positivity-no-data-7d"));
        assertThat(week.noDataLine()).isEqualTo("No eligible results in 12 Nov \u2013 18 Nov 2026.");
        assertThat(week.periodLine()).isNull();
        assertThat(week.reason()).isNull();
        assertThat(week.rows()).isEmpty();
        assertThat(table(entry("trend-positivity-no-data-one-day")).noDataLine())
                .isEqualTo("No eligible results on 21 Nov 2026.");
        assertThat(table(entry("trend-turnaround-no-data-one-day")).noDataLine())
                .isEqualTo("No results released on 21 Nov 2026.");
    }

    @Test
    void dataOnlyInPartWeeksGivesThePeriodLineAndTheReason() {
        TrendTable part = table(entry("trend-positivity-part-weeks-only"));
        assertThat(part.state()).isEqualTo(TrendTable.State.TEXT_ONLY);
        assertThat(SummaryTexts.reason(part.reason()))
                .isEqualTo("The weekly chart needs at least one whole Monday to Sunday week; this period has none.");
        // The bracketed interval is there whatever the chart's ci says.
        assertThat(table(entry("trend-positivity-ci-false-part-weeks")).periodLine())
                .isEqualTo("Dengue IgM positivity for the whole period: 12.6% (95% confidence interval 7.4% to 20.8%),"
                        + " from 95 eligible results.");
        assertThat(table(entry("trend-positivity-one-eligible-result")).periodLine())
                .endsWith("from 1 eligible result.");
        assertThat(table(entry("trend-turnaround-one-result")).periodLine()).endsWith("from 1 result released.");
        assertThat(SummaryTexts.reason(
                        table(entry("trend-turnaround-week-not-over")).reason()))
                .isEqualTo("The weekly chart shows only weeks that are over, and this week is not over yet.");
    }

    @Test
    void theCellsUseTheTileRuleAndMarkLowConfidenceForPositivityOnly() {
        TrendTable weeks = table(entry("trend-positivity-weeks"));
        TrendTable.Row big = weeks.rows().get(1);
        // 829 of 2,000 as the tile reads it (S3.6; 41.4 before).
        assertThat(SummaryTexts.positivityCell(big)).isEqualTo("41.5");
        assertThat(SummaryTexts.positivityIntervalCell(big)).isEqualTo("39.3 to 43.6");
        assertThat(SummaryTexts.countCell(big.n())).isEqualTo("2,000");
        assertThat(SummaryTexts.countCell(big.positive())).isEqualTo("829");
        TrendTable.Row empty = weeks.rows().get(2);
        assertThat(SummaryTexts.positivityCell(empty)).isEqualTo("\u2013");
        assertThat(SummaryTexts.positivityIntervalCell(empty)).isEqualTo("\u2013");
        assertThat(SummaryTexts.countCell(empty.positive())).isEqualTo("\u2013");
        TrendTable.Row small = weeks.rows().get(3);
        assertThat(SummaryTexts.positivityCell(small)).isEqualTo("18.8*");
        assertThat(SummaryTexts.daysText(weeks.rows().get(0))).isEqualTo("6/7");
        assertThat(SummaryTexts.daysText(big)).isEmpty();
        assertThat(SummaryTexts.daysText(weeks.rows().getLast())).isEqualTo("so far, 3/7");
        assertThat(SummaryTexts.ASTERISK_LINE).isEqualTo("* Low confidence: fewer than 30 eligible results that week.");

        TrendTable turnaround = table(entry("trend-turnaround-weeks"));
        assertThat(turnaround.rows()).noneMatch(TrendTable.Row::lowConfidence);
        TrendTable.Row twelve = turnaround.rows().get(3);
        assertThat(SummaryTexts.hoursCell(twelve.medianHours())).isEqualTo("4.5");
        assertThat(SummaryTexts.hoursCell(twelve.p90Hours())).isEqualTo("10.0");
        assertThat(SummaryTexts.hoursCell(turnaround.rows().get(2).medianHours()))
                .isEqualTo("\u2013");
    }

    @Test
    void noTrendGivesNoTable() {
        JsonNode input = entry("trend-positivity-weeks").get("input");
        assertThat(TrendTable.of(null, SummaryCases.trendRange(input), LocalDate.of(2026, 11, 18)))
                .isEmpty();
    }

    @Test
    void theTitleAndCiAreTheChartsOwn() {
        TrendTable table = table(entry("trend-positivity-ci-false-part-weeks"));
        assertThat(table.title()).isEqualTo("Dengue IgM positivity by week");
        assertThat(table.ci()).isFalse();
    }

    private static JsonNode entry(String id) {
        return SummaryCases.cases("trend").stream()
                .filter(entry -> SummaryCases.id(entry).equals(id))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("no case " + id));
    }

    private static TrendTable table(JsonNode entry) {
        JsonNode input = entry.get("input");
        DashboardSummaries.Trend trend = SummaryCases.trend(input);
        return TrendTable.of(trend, SummaryCases.trendRange(input), SummaryCases.date(input, "today"))
                .orElseThrow(() -> new AssertionError(SummaryCases.id(entry) + ": no table"));
    }

    private static String positivityRow(TrendTable.Row row) {
        return row.monday() + " " + row.kind() + " days " + row.days() + " n " + row.n() + " positive "
                + row.positive() + " rate " + (row.rate() == null ? null : NumberText.chartPercent(row.rate()))
                + " interval "
                + (row.lower() == null
                        ? null
                        : NumberText.chartPercent(row.lower()) + " to " + NumberText.chartPercent(row.upper()))
                + " low " + row.lowConfidence();
    }

    private static String expectedPositivityRow(JsonNode row) {
        return SummaryCases.text(row, "monday") + " " + SummaryCases.text(row, "kind") + " days "
                + SummaryCases.lng(row, "days") + " n " + SummaryCases.lng(row, "n") + " positive "
                + SummaryCases.lng(row, "positive") + " rate " + SummaryCases.text(row, "rate") + " interval "
                + SummaryCases.text(row, "interval") + " low " + SummaryCases.bool(row, "lowConfidence");
    }

    private static String turnaroundRow(TrendTable.Row row) {
        return row.monday() + " " + row.kind() + " days " + row.days() + " n " + row.n() + " median "
                + (row.medianHours() == null ? null : NumberText.number(row.medianHours(), 1)) + " p90 "
                + (row.p90Hours() == null ? null : NumberText.number(row.p90Hours(), 1));
    }

    private static String expectedTurnaroundRow(JsonNode row) {
        return SummaryCases.text(row, "monday") + " " + SummaryCases.text(row, "kind") + " days "
                + SummaryCases.lng(row, "days") + " n " + SummaryCases.lng(row, "n") + " median "
                + SummaryCases.text(row, "median") + " p90 " + SummaryCases.text(row, "p90");
    }
}
