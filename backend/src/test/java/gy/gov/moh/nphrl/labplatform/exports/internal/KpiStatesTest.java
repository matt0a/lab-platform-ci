package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import java.util.ArrayList;
import java.util.List;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The key figures' states (plan S3.10, decision 5; row U1-8): every {@code kpi}, {@code qc} and {@code amr} case of the
 * shared case file gives, in Java, exactly the states and texts the dashboard's tiles give; then the key-figures cell
 * texts {@link SummaryTexts} builds from those states are the ones pinned under "Key figures".
 */
class KpiStatesTest {

    // ---------------------------------------------------------------- the case file, every case

    @Test
    void everyKpiCaseGivesTheTilesStates() {
        List<JsonNode> cases = SummaryCases.cases("kpi");
        SoftAssertions softly = new SoftAssertions();
        int ran = 0;
        for (JsonNode entry : cases) {
            String id = SummaryCases.id(entry);
            KpiStates.Figure figure = figure(entry);
            JsonNode expected = entry.get("expected");
            SummaryCases.assertFields(expected, SummaryCases.KPI_FIELDS, id + ": expected");
            softly.assertThat(figure.value().name())
                    .as("%s: value", id)
                    .isEqualTo(SummaryCases.text(expected, "value"));
            softly.assertThat(figure.valueText())
                    .as("%s: valueText", id)
                    .isEqualTo(SummaryCases.text(expected, "valueText"));
            softly.assertThat(figure.lowConfidence())
                    .as("%s: lowConfidence", id)
                    .isEqualTo(SummaryCases.bool(expected, "lowConfidence"));
            softly.assertThat(figure.lowConfidenceNote())
                    .as("%s: lowConfidenceNote", id)
                    .isEqualTo(SummaryCases.text(expected, "lowConfidenceNote"));
            softly.assertThat(interval(figure.interval()))
                    .as("%s: interval", id)
                    .isEqualTo(interval(expected.get("interval")));
            softly.assertThat(figure.change().name())
                    .as("%s: change", id)
                    .isEqualTo(SummaryCases.text(expected, "change"));
            softly.assertThat(figure.changeText())
                    .as("%s: changeText", id)
                    .isEqualTo(SummaryCases.text(expected, "changeText"));
            softly.assertThat(figure.previousKnown())
                    .as("%s: previousKnown", id)
                    .isEqualTo(SummaryCases.bool(expected, "previousKnown"));
            softly.assertThat(figure.previousText())
                    .as("%s: previousText", id)
                    .isEqualTo(SummaryCases.text(expected, "previousText"));
            ran++;
        }
        softly.assertAll();
        assertThat(ran).as("kpi cases run").isEqualTo(cases.size());
        assertThat(cases).hasSize(SummaryCases.PLANNED_COUNTS.get("kpi"));
    }

    @Test
    void everyQcCaseGivesTheTilesStates() {
        List<JsonNode> cases = SummaryCases.cases("qc");
        SoftAssertions softly = new SoftAssertions();
        int ran = 0;
        for (JsonNode entry : cases) {
            String id = SummaryCases.id(entry);
            KpiStates.Qc qc = qc(entry);
            JsonNode expected = entry.get("expected");
            SummaryCases.assertFields(expected, SummaryCases.QC_FIELDS, id + ": expected");
            softly.assertThat(qc.state().name()).as("%s: qc", id).isEqualTo(SummaryCases.text(expected, "qc"));
            softly.assertThat(qc.badge() == null ? null : qc.badge().text())
                    .as("%s: badge", id)
                    .isEqualTo(SummaryCases.text(expected, "badge"));
            softly.assertThat(qc.headline()).as("%s: headline", id).isEqualTo(SummaryCases.text(expected, "headline"));
            softly.assertThat(qc.lines()).as("%s: lines", id).isEqualTo(strings(expected.get("lines")));
            ran++;
        }
        softly.assertAll();
        assertThat(ran).as("qc cases run").isEqualTo(cases.size());
        assertThat(cases).hasSize(SummaryCases.PLANNED_COUNTS.get("qc"));
    }

    @Test
    void everyAmrCaseGivesTheTilesStates() {
        List<JsonNode> cases = SummaryCases.cases("amr");
        SoftAssertions softly = new SoftAssertions();
        int ran = 0;
        for (JsonNode entry : cases) {
            String id = SummaryCases.id(entry);
            List<KpiStates.AmrTile> tiles = amr(entry);
            SummaryCases.assertFields(entry.get("expected"), SummaryCases.AMR_FIELDS, id + ": expected");
            List<JsonNode> expectedTiles = new ArrayList<>();
            entry.get("expected").get("tiles").forEach(expectedTiles::add);
            softly.assertThat(tiles).as("%s: tiles", id).hasSameSizeAs(expectedTiles);
            for (int index = 0; index < Math.min(tiles.size(), expectedTiles.size()); index++) {
                KpiStates.AmrTile tile = tiles.get(index);
                JsonNode expected = expectedTiles.get(index);
                SummaryCases.assertFields(expected, SummaryCases.AMR_TILE_FIELDS, id + ": tile " + index);
                softly.assertThat(tile.label())
                        .as("%s: tile %d label", id, index)
                        .isEqualTo(SummaryCases.text(expected, "label"));
                softly.assertThat(tile.state().name())
                        .as("%s: tile %d state", id, index)
                        .isEqualTo(SummaryCases.text(expected, "state"));
                softly.assertThat(tile.headline())
                        .as("%s: tile %d headline", id, index)
                        .isEqualTo(SummaryCases.text(expected, "headline"));
                softly.assertThat(tile.lines())
                        .as("%s: tile %d lines", id, index)
                        .isEqualTo(strings(expected.get("lines")));
                softly.assertThat(interval(tile.interval()))
                        .as("%s: tile %d interval", id, index)
                        .isEqualTo(interval(expected.get("interval")));
                softly.assertThat(tile.lowConfidence())
                        .as("%s: tile %d lowConfidence", id, index)
                        .isEqualTo(SummaryCases.bool(expected, "lowConfidence"));
                softly.assertThat(tile.lowConfidenceNote())
                        .as("%s: tile %d lowConfidenceNote", id, index)
                        .isEqualTo(SummaryCases.text(expected, "lowConfidenceNote"));
            }
            ran++;
        }
        softly.assertAll();
        assertThat(ran).as("amr cases run").isEqualTo(cases.size());
        assertThat(cases).hasSize(SummaryCases.PLANNED_COUNTS.get("amr"));
    }

    // ---------------------------------------------------------------- key-figures cells (results)

    @Test
    void theKeyFiguresCellsOfAComparedFigure() {
        KpiStates.Figure tests = figure("kpi-volume-compared");
        assertThat(SummaryTexts.thisPeriod(tests)).isEqualTo("1,284");
        assertThat(SummaryTexts.previousCell(tests)).isEqualTo("1,146");
        assertThat(SummaryTexts.changeCell(tests)).isEqualTo("up 12.0%");
        assertThat(SummaryTexts.ciCell(tests)).isEqualTo("\u2013");
        assertThat(SummaryTexts.dataNote(tests)).isNull();

        assertThat(SummaryTexts.changeCell(figure("kpi-volume-small-previous-up")))
                .isEqualTo("up from 3");
        assertThat(SummaryTexts.changeCell(figure("kpi-volume-small-previous-same")))
                .isEqualTo("no change");
        assertThat(SummaryTexts.changeCell(figure("kpi-rate-data-starts-inside-period")))
                .isEqualTo("up 5.0 pts");

        KpiStates.Figure turnaround = figure("kpi-tat-compared");
        assertThat(SummaryTexts.thisPeriod(turnaround)).isEqualTo("4.2 hours");
        assertThat(SummaryTexts.previousCell(turnaround)).isEqualTo("4.5 hours");
        assertThat(SummaryTexts.changeCell(turnaround)).isEqualTo("down 0.3 hours");

        KpiStates.Figure positivity = figure("kpi-positivity-ci-compared");
        assertThat(SummaryTexts.thisPeriod(positivity)).isEqualTo("25.0%");
        assertThat(SummaryTexts.ciCell(positivity)).isEqualTo("14.2% to 40.2%");
        assertThat(SummaryTexts.changeCell(positivity)).isEqualTo("up 3.9 pts");
    }

    @Test
    void theKeyFiguresCellsOfEveryChangeState() {
        assertThat(SummaryTexts.changeCell(figure("kpi-volume-compare-false"))).isEqualTo("No data to compare");
        assertThat(SummaryTexts.previousCell(figure("kpi-volume-compare-false")))
                .isEqualTo("\u2013");
        assertThat(SummaryTexts.changeCell(figure("kpi-rate-n20-previous-n0"))).isEqualTo("No data to compare");
        assertThat(SummaryTexts.changeCell(figure("kpi-rate-n29-previous-30"))).isEqualTo("Too few results to compare");

        KpiStates.Figure starts = figure("kpi-volume-data-starts-inside-period");
        assertThat(SummaryTexts.changeCell(starts)).isEqualTo("\u2013");
        assertThat(SummaryTexts.previousCell(starts)).isEqualTo("\u2013");
        assertThat(SummaryTexts.dataNote(starts)).isEqualTo("Data starts 1 Nov 2026");

        KpiStates.Figure noFull = figure("kpi-volume-data-starts-in-comparison-window");
        assertThat(SummaryTexts.changeCell(noFull)).isEqualTo("\u2013");
        assertThat(SummaryTexts.dataNote(noFull)).isEqualTo("Data starts 1 Oct 2026; no full earlier period");

        KpiStates.Figure none = figure("kpi-positivity-n0");
        assertThat(SummaryTexts.thisPeriod(none)).isEqualTo("No eligible results");
        assertThat(SummaryTexts.changeCell(none)).isEqualTo("\u2013");
        assertThat(SummaryTexts.ciCell(none)).isEqualTo("\u2013");
        assertThat(SummaryTexts.thisPeriod(figure("kpi-tat-n0-no-previous"))).isEqualTo("No results released");
        assertThat(SummaryTexts.thisPeriod(figure("kpi-volume-zero-no-data"))).isEqualTo("No tests");
        // Suppressed, but the previous value is still stated, as the empty tile states it.
        assertThat(SummaryTexts.previousCell(figure("kpi-tat-n0-with-previous")))
                .isEqualTo("5.0 hours");
    }

    @Test
    void theLowConfidenceNoteIsTheTilesOwnTextWithItsNoun() {
        assertThat(figure("kpi-positivity-ci-n18").lowConfidenceNote())
                .isEqualTo("Low confidence: based on 18 eligible results.");
        assertThat(figure("kpi-positivity-ci-n1").lowConfidenceNote())
                .isEqualTo("Low confidence: based on 1 eligible result.");
        assertThat(figure("kpi-rate-n1").lowConfidenceNote()).isEqualTo("Low confidence: based on 1 test.");
        assertThat(figure("kpi-tat-n1").lowConfidenceNote()).isEqualTo("Low confidence: based on 1 result.");
        assertThat(figure("kpi-tat-n29").lowConfidenceNote()).isEqualTo("Low confidence: based on 29 results.");
    }

    // ---------------------------------------------------------------- key-figures cells (QC)

    @Test
    void theQcStatusRowStatesTheRunsAndTheBadgeFirst() {
        KpiStates.Qc reject = qc("qc-reject-warnings-awaiting");
        assertThat(SummaryTexts.qcThisPeriod(reject)).isEqualTo("2 rejected of 40 runs");
        assertThat(SummaryTexts.qcNote(reject)).isEqualTo("Reject; 3 with warnings; 1 awaiting corrective action");
        KpiStates.Qc one = qc("qc-one-run");
        assertThat(SummaryTexts.qcThisPeriod(one)).isEqualTo("0 rejected of 1 run");
        assertThat(SummaryTexts.qcNote(one)).isEqualTo("Pass; 0 with warnings; none awaiting corrective action");
        KpiStates.Qc thousands = qc("qc-thousands");
        assertThat(SummaryTexts.qcThisPeriod(thousands)).isEqualTo("1,234 rejected of 12,345 runs");
        assertThat(SummaryTexts.qcNote(thousands))
                .isEqualTo("Reject; 2,000 with warnings; 1,001 awaiting corrective action");

        assertThat(SummaryTexts.qcThisPeriod(qc("qc-no-runs"))).isEqualTo("No QC runs");
        assertThat(SummaryTexts.qcNote(qc("qc-no-runs"))).isEqualTo("\u2013");
        for (String id : List.of("qc-preparing", "qc-failed", "qc-disabled")) {
            assertThat(SummaryTexts.qcThisPeriod(qc(id))).as(id).isEqualTo("Being prepared");
            assertThat(SummaryTexts.qcNote(qc(id))).as(id).isEqualTo("\u2013");
        }
        assertThat(SummaryTexts.qcThisPeriod(qc("qc-not-permitted"))).isEqualTo("Not available to this user");
    }

    @Test
    void theQcTileSentencesAreParityOnlyAndNeverAPdfCell() {
        assertThat(qc("qc-reject-warnings-awaiting").parityOnly())
                .containsExactly("2 rejected", "of 40 runs, 3 with warnings.", "1 awaiting corrective action.");
        // "No QC runs" is also the PDF's own cell, so it is not parity only.
        assertThat(qc("qc-no-runs").parityOnly())
                .containsExactly("None recorded in 23 Oct \u2013 21 Nov 2026. Choose another time range.");
        assertThat(qc("qc-not-permitted").parityOnly())
                .containsExactly("You do not have access to quality-control results for this department.");
        for (JsonNode entry : SummaryCases.cases("qc")) {
            KpiStates.Qc qc = qc(entry);
            assertThat(qc.parityOnly())
                    .as(SummaryCases.id(entry))
                    .doesNotContain(SummaryTexts.qcThisPeriod(qc), SummaryTexts.qcNote(qc));
        }
    }

    @Test
    void theAmrTileLinesAreParityOnlyAndNeverAPdfCell() {
        for (JsonNode entry : SummaryCases.cases("amr")) {
            for (KpiStates.AmrTile tile : amr(entry)) {
                assertThat(tile.parityOnly()).as(SummaryCases.id(entry)).isEqualTo(tile.lines());
                assertThat(tile.parityOnly())
                        .as(SummaryCases.id(entry))
                        .doesNotContain(tile.headline(), tile.counts(), SummaryTexts.ciCell(tile.interval()));
            }
        }
    }

    // ---------------------------------------------------------------- key-figures cells (Microbiology)

    @Test
    void theMicrobiologyRowsStateTheCountsBehindEachFigure() {
        KpiStates.AmrTile cultures = amr("amr-cultures").get(0);
        assertThat(cultures.headline()).isEqualTo("1,284");
        assertThat(cultures.counts()).isEqualTo("1,250 performed, 34 rejected");
        KpiStates.AmrTile noCultures = amr("amr-cultures-zero").get(0);
        assertThat(noCultures.headline()).isEqualTo("No cultures received");
        assertThat(noCultures.counts()).isEqualTo("\u2013");

        KpiStates.AmrTile contamination = amr("amr-contamination-390-performed").get(0);
        assertThat(contamination.label()).isEqualTo("Blood cultures possibly contaminated");
        assertThat(contamination.headline()).isEqualTo("3.1%");
        assertThat(contamination.counts()).isEqualTo("12 of 390 performed blood cultures");
        assertThat(SummaryTexts.ciCell(contamination.interval())).isEqualTo("1.8% to 5.3%");
        assertThat(amr("amr-contamination-29-performed").get(0).lowConfidenceNote())
                .isEqualTo("Low confidence: based on 29 blood cultures.");
        KpiStates.AmrTile one = amr("amr-positivity-1-performed").get(0);
        assertThat(one.counts()).isEqualTo("1 of 1 performed blood culture");
        assertThat(one.lowConfidenceNote()).isEqualTo("Low confidence: based on 1 blood culture.");
        KpiStates.AmrTile nonePerformed = amr("amr-positivity-none-performed").get(0);
        assertThat(nonePerformed.headline()).isEqualTo("No blood cultures performed");
        assertThat(nonePerformed.counts()).isEqualTo("\u2013");
        assertThat(SummaryTexts.ciCell(nonePerformed.interval())).isEqualTo("\u2013");

        List<KpiStates.AmrTile> shares = amr("amr-resistance-29-30");
        assertThat(shares)
                .extracting(KpiStates.AmrTile::label)
                .containsExactly(
                        "ESBL among Enterobacterales",
                        "CRE among Enterobacterales",
                        "MRSA among Staphylococcus aureus");
        assertThat(shares.get(2).headline()).isEqualTo("31.4%");
        assertThat(shares.get(2).counts()).isEqualTo("11 of 35 screened, 4 not screened");
        assertThat(shares.get(0).headline()).isEqualTo("Too few isolates");
        assertThat(shares.get(0).counts()).isEqualTo("5 of 29 screened, 2 not screened");

        List<KpiStates.AmrTile> small = amr("amr-resistance-small");
        assertThat(small.get(0).headline()).isEqualTo("No isolates");
        assertThat(small.get(0).counts()).isEqualTo("\u2013");
        assertThat(small.get(1).counts()).isEqualTo("None screened, 4 not screened");
        assertThat(small.get(2).counts()).isEqualTo("0 of 1 screened, 0 not screened");
    }

    @Test
    void theAmrAdviceNamesTheFacilityOnlyWhenOneIsChosen() {
        JsonNode input = entry("amr", "amr-cultures-zero").get("input");
        assertThat(KpiStates.amr(SummaryCases.amrKpi(input), true).get(0).lines())
                .containsExactly("Choose another time range or facility.");
        assertThat(KpiStates.amr(SummaryCases.amrKpi(input), false).get(0).lines())
                .containsExactly("Choose another time range.");
    }

    @Test
    void aKpiWithoutATileHasNoState() {
        DashboardSummaries.Range range = SummaryCases.range(
                entry("kpi", "kpi-volume-compared").get("input").get("range"));
        DashboardSummaries.Kpi violations = new DashboardSummaries.Kpi(
                "qc.violations",
                "QC rule violations",
                null,
                false,
                false,
                null,
                new DashboardSummaries.Value(null, null, null, null),
                null,
                "READY");
        assertThat(KpiStates.of(violations, range, range)).isEmpty();
        DashboardSummaries.Kpi unknown =
                new DashboardSummaries.Kpi("results.unknown", "Unknown", null, false, false, null, null, null, null);
        assertThat(KpiStates.of(unknown, range, range)).isEmpty();
        AmrSummaries.Kpi none =
                new AmrSummaries.Kpi("amr.priority_resistance", "Priority resistance", null, null, null, List.of());
        assertThat(KpiStates.amr(none, false)).isEmpty();
    }

    // ---------------------------------------------------------------- helpers

    private static JsonNode entry(String kind, String id) {
        return SummaryCases.cases(kind).stream()
                .filter(entry -> SummaryCases.id(entry).equals(id))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("no case " + id));
    }

    private static KpiStates.Figure figure(String id) {
        return figure(entry("kpi", id));
    }

    private static KpiStates.Figure figure(JsonNode entry) {
        JsonNode input = entry.get("input");
        KpiStates.State state = KpiStates.of(
                        SummaryCases.kpi(input),
                        SummaryCases.range(input.get("range")),
                        SummaryCases.range(input.get("previousRange")))
                .orElseThrow(() -> new AssertionError(SummaryCases.id(entry) + ": no state"));
        assertThat(state).as(SummaryCases.id(entry)).isInstanceOf(KpiStates.Figure.class);
        return (KpiStates.Figure) state;
    }

    private static KpiStates.Qc qc(String id) {
        return qc(entry("qc", id));
    }

    private static KpiStates.Qc qc(JsonNode entry) {
        JsonNode input = entry.get("input");
        KpiStates.State state = KpiStates.of(
                        SummaryCases.kpi(input),
                        SummaryCases.range(input.get("range")),
                        SummaryCases.range(input.get("previousRange")))
                .orElseThrow(() -> new AssertionError(SummaryCases.id(entry) + ": no state"));
        assertThat(state).as(SummaryCases.id(entry)).isInstanceOf(KpiStates.Qc.class);
        return (KpiStates.Qc) state;
    }

    private static List<KpiStates.AmrTile> amr(String id) {
        return amr(entry("amr", id));
    }

    private static List<KpiStates.AmrTile> amr(JsonNode entry) {
        JsonNode input = entry.get("input");
        return KpiStates.amr(SummaryCases.amrKpi(input), SummaryCases.facilityChosen(input));
    }

    private static List<String> strings(JsonNode list) {
        List<String> strings = new ArrayList<>();
        list.forEach(item -> strings.add(item.asString()));
        return strings;
    }

    private static List<String> interval(KpiStates.Interval interval) {
        return interval == null ? null : List.of(interval.lower(), interval.upper());
    }

    private static List<String> interval(JsonNode interval) {
        if (SummaryCases.isNull(interval)) {
            return null;
        }
        SummaryCases.assertFields(interval, SummaryCases.INTERVAL_FIELDS, "an expected interval");
        return List.of(SummaryCases.text(interval, "lower"), SummaryCases.text(interval, "upper"));
    }
}
