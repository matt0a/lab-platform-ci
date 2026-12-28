package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The states of the dashboard's KPI tiles, worked out once in Java for the PDF summary (plan S3.10, decisions 2 and 5):
 * suppressed or shown, low confidence, the interval, and whether and how the figure is compared with the previous
 * period. The rules are the dashboard's ({@code kpiTile} and {@code volumeTile} in {@code dashboardView.ts},
 * {@code Kpi.tsx}, {@code QcKpi.tsx}, {@code amrKpiTiles} in {@code amrView.ts}); the shared case file
 * ({@code KpiStatesTest}) holds both sides to the same answers.
 *
 * <p>Besides the states, each record keeps the tile's own headline and, for QC and Microbiology, the tile's other lines,
 * exactly as the dashboard writes them: the case file pins those, so the figures the PDF states are proven to be the
 * screen's. The QC headline and lines and the Microbiology lines are <b>parity only; never printed</b> (decision 2:
 * no dashboard sentence other than {@code describeChange}'s wording is ported to the file). The PDF prints its own cell
 * texts, built from these states by {@link SummaryTexts}. {@link Qc#parityOnly()} and {@link AmrTile#parityOnly()}
 * list those texts, so the writer's test can assert that none of them is drawn.
 *
 * <p>Only the test-count tile reads where the data starts ({@code DATA_STARTS}, {@code NO_FULL_EARLIER_PERIOD}); rates
 * and turnaround are compared only with at least 30 results on both sides, and only when a previous value exists.
 */
final class KpiStates {

    /** Below this many results a figure is low confidence, and a rate or turnaround is not compared (lab-qc-statistics). */
    static final int LOW_CONFIDENCE_N = 30;

    private KpiStates() {}

    /** What a figure measures, which decides its format and its change wording. */
    enum Kind {
        /** A whole number; changes in percent of the previous count ("up from 3" below 30). */
        COUNT,
        /** A proportion shown as a percentage; changes in percentage points. */
        RATE,
        /** A turnaround in hours; changes in hours. */
        HOURS
    }

    /** The tile's value state. The screen's third state, "No data" with n above zero, is one the API never sends. */
    enum ValueState {
        SHOWN,
        SUPPRESSED
    }

    /** What the tile says about the previous period. */
    enum Change {
        /** {@code describeChange}'s wording: "up 12.0%", "down 4.2 pts", "up from 3", "no change". */
        COMPARED,
        /** No previous value: not compared, or no results in the previous period. */
        NO_DATA_TO_COMPARE,
        /** A rate or turnaround with fewer than 30 results on one side. */
        TOO_FEW_TO_COMPARE,
        /** The test count whose data starts inside the period. */
        DATA_STARTS,
        /** The test count whose data starts inside the comparison window. */
        NO_FULL_EARLIER_PERIOD,
        /** Nothing is said (a suppressed figure). */
        NONE
    }

    /** A 95% interval's bounds as the tile prints them (the tile rule): "14.2%", "40.2%". */
    record Interval(String lower, String upper) {}

    /** The state of one results KPI: a figure tile or the QC status tile. */
    sealed interface State permits Figure, Qc {

        String label();
    }

    /**
     * A figure tile ({@code results.*}).
     *
     * @param label the KPI's label in the department file
     * @param kind count, rate or hours
     * @param ci the KPI asks for its rate's interval
     * @param value shown or suppressed
     * @param valueText the tile's headline: the figure as the tile formats it ("1,284", "25.0%", "4.2 hours") or the
     *     empty headline ("No tests", "No eligible results", "No results released")
     * @param lowConfidence the tile marks the figure low confidence
     * @param lowConfidenceNote the tile's note, "Low confidence: based on 18 eligible results.", or null
     * @param interval the interval as the tile prints it, or null (no {@code ci}, suppressed, or no bounds)
     * @param change what the tile says about the previous period
     * @param changeText {@code describeChange}'s text before " vs ", for {@code COMPARED} only
     * @param dataFrom the first day with data of the KPI's tests, or null
     * @param previousKnown the tile has a previous value
     * @param previousText that value as the tile formats it, or null
     */
    record Figure(
            String label,
            Kind kind,
            boolean ci,
            ValueState value,
            String valueText,
            boolean lowConfidence,
            String lowConfidenceNote,
            Interval interval,
            Change change,
            String changeText,
            LocalDate dataFrom,
            boolean previousKnown,
            String previousText)
            implements State {

        Figure {
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(value, "value");
            Objects.requireNonNull(valueText, "valueText");
            Objects.requireNonNull(change, "change");
        }
    }

    /** The QC status tile's state. */
    enum QcState {
        RUNS,
        NO_RUNS,
        /** Being prepared, also while preparing failed or is switched off, as the dashboard shows it. */
        PREPARING,
        NOT_PERMITTED
    }

    /** The QC status in one word, as the tile's badge says it. */
    enum Badge {
        PASS("Pass"),
        WARNING("Warning"),
        REJECT("Reject");

        private final String text;

        Badge(String text) {
            this.text = text;
        }

        String text() {
            return text;
        }
    }

    /**
     * The QC status tile.
     *
     * @param label the KPI's label
     * @param state runs, no runs, being prepared, not permitted
     * @param badge {@code RUNS} only: the badge, else null
     * @param headline the tile's headline ("2 rejected", "No QC runs", the preparing or not-permitted text); parity
     *     only, never printed as it is (decision 2): the PDF uses {@link SummaryTexts#qcThisPeriod}, which for no runs
     *     happens to be the same "No QC runs"
     * @param lines the tile's other lines; parity only, never printed (decision 2): the PDF uses
     *     {@link SummaryTexts#qcNote}
     * @param status {@code RUNS} and {@code NO_RUNS}: the run counts, else null
     */
    record Qc(
            String label,
            QcState state,
            Badge badge,
            String headline,
            List<String> lines,
            DashboardSummaries.QcStatus status)
            implements State {

        Qc {
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(state, "state");
            lines = List.copyOf(lines);
        }

        /**
         * The tile texts kept for the parity check only, which the PDF never draws: the headline and the lines, less
         * any that equal the row's own PDF cells ("No QC runs").
         */
        List<String> parityOnly() {
            List<String> texts = new ArrayList<>();
            texts.add(headline);
            texts.addAll(lines);
            texts.removeIf(
                    text -> text.equals(SummaryTexts.qcThisPeriod(this)) || text.equals(SummaryTexts.qcNote(this)));
            return List.copyOf(texts);
        }
    }

    /** What an AMR tile shows. */
    enum AmrState {
        SHOWN,
        /** No cultures received, or no culture performed behind a rate. */
        EMPTY,
        NO_ISOLATES,
        TOO_FEW_ISOLATES
    }

    /**
     * One Microbiology tile ({@code amrKpiTiles}).
     *
     * @param label the tile's label, built from constants (never the department file's text)
     * @param state shown, empty, no isolates, too few isolates
     * @param headline the tile's headline ("1,284", "3.1%", "No cultures received", "Too few isolates")
     * @param lines the tile's other lines in order, the interval and the low-confidence note apart; parity only, never
     *     printed (decision 2): the PDF uses {@code counts} and its own notes
     * @param interval the interval as the tile prints it, or null
     * @param lowConfidence the tile marks the figure low confidence
     * @param lowConfidenceNote "Low confidence: based on 29 blood cultures.", or null
     * @param counts the PDF's "Counts" cell ({@link SummaryTexts}): "1,250 performed, 34 rejected", "12 of 390 performed
     *     blood cultures", "11 of 35 screened, 4 not screened", or an en dash
     */
    record AmrTile(
            String label,
            AmrState state,
            String headline,
            List<String> lines,
            Interval interval,
            boolean lowConfidence,
            String lowConfidenceNote,
            String counts) {

        AmrTile {
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(headline, "headline");
            lines = List.copyOf(lines);
            Objects.requireNonNull(counts, "counts");
        }

        /** The tile texts kept for the parity check only, which the PDF never draws: the lines. */
        List<String> parityOnly() {
            return lines;
        }
    }

    // ---------------------------------------------------------------- results departments

    /**
     * The state of one KPI of a results department, or empty for a KPI the dashboard shows no tile for
     * ({@code qc.violations}, {@code qc.precision}, an unknown metric, or a results KPI without figures).
     *
     * @param range the period
     * @param previousRange the previous period of the same length (the comparison window)
     */
    static Optional<State> of(
            DashboardSummaries.Kpi kpi, DashboardSummaries.Range range, DashboardSummaries.Range previousRange) {
        Objects.requireNonNull(range, "range");
        Objects.requireNonNull(previousRange, "previousRange");
        if (kpi.metric().startsWith("qc.")) {
            return qc(kpi, range);
        }
        if (kpi.value() == null) {
            return Optional.empty();
        }
        return switch (kpi.metric()) {
            case "results.volume" -> Optional.of(render(volumeTile(kpi, range, previousRange)));
            case "results.positivity_rate", "results.abnormal_rate" -> Optional.of(render(rateTile(kpi)));
            case "results.tat_median", "results.tat_p90" -> Optional.of(render(turnaroundTile(kpi)));
            default -> Optional.empty();
        };
    }

    /**
     * What a tile is given ({@code FigureTile} in {@code dashboardView.ts}). {@code previous} null is "no previous value",
     * whether the KPI is not compared or the previous period has none (the tile treats both alike); {@code n} and
     * {@code previousN} null are "not given" (counts; {@code previousN} also when not compared).
     */
    private record Tile(
            String label,
            Kind kind,
            boolean ci,
            Double value,
            String unit,
            Double previous,
            Long n,
            Long previousN,
            String nNoun,
            String emptyText,
            Double lower,
            Double upper,
            Change startChange,
            LocalDate dataFrom) {}

    /** {@code volumeTile}: the test count, decided from where the data starts (S2.16). */
    private static Tile volumeTile(
            DashboardSummaries.Kpi kpi, DashboardSummaries.Range range, DashboardSummaries.Range window) {
        Long count = kpi.value().count();
        Double value = count == null ? null : count.doubleValue();
        Long before = kpi.previous() == null ? null : kpi.previous().count();
        Double previous = null;
        Change start = null;
        LocalDate dataFrom = kpi.dataFrom();
        boolean compared = kpi.compare();
        if (dataFrom == null) {
            // No stored result: a comparison count of 0 is no data to compare with (S2.15b).
            previous = compared && before != null && before != 0 ? before.doubleValue() : null;
        } else if (range.lastDay().isBefore(dataFrom)) {
            previous = null;
        } else if (range.firstDay().isBefore(dataFrom)) {
            start = Change.DATA_STARTS;
        } else if (!compared || window.lastDay().isBefore(dataFrom)) {
            previous = null;
        } else if (window.firstDay().isBefore(dataFrom)) {
            start = Change.NO_FULL_EARLIER_PERIOD;
        } else {
            previous = before == null ? null : before.doubleValue();
        }
        return new Tile(
                kpi.label(),
                Kind.COUNT,
                kpi.ci(),
                value,
                null,
                previous,
                null,
                null,
                null,
                null,
                null,
                null,
                start,
                dataFrom);
    }

    /** A positivity or abnormal rate. */
    private static Tile rateTile(DashboardSummaries.Kpi kpi) {
        DashboardSummaries.Rate rate = kpi.value().rate();
        DashboardSummaries.Rate before =
                kpi.compare() && kpi.previous() != null ? kpi.previous().rate() : null;
        boolean positivity = "results.positivity_rate".equals(kpi.metric());
        boolean bounds = kpi.ci() && rate != null && rate.lower() != null && rate.upper() != null;
        return new Tile(
                kpi.label(),
                Kind.RATE,
                kpi.ci(),
                rate == null ? null : rate.rate(),
                null,
                before == null ? null : before.rate(),
                rate == null ? 0 : rate.denominator(),
                kpi.compare() ? (before == null ? 0 : before.denominator()) : null,
                positivity ? SummaryTexts.ELIGIBLE_RESULTS : null,
                positivity ? SummaryTexts.NO_ELIGIBLE_RESULTS : null,
                bounds ? rate.lower() : null,
                bounds ? rate.upper() : null,
                null,
                kpi.dataFrom());
    }

    /** A median or 90th percentile turnaround, in hours. */
    private static Tile turnaroundTile(DashboardSummaries.Kpi kpi) {
        DashboardSummaries.Duration duration = kpi.value().duration();
        DashboardSummaries.Duration before =
                kpi.compare() && kpi.previous() != null ? kpi.previous().duration() : null;
        return new Tile(
                kpi.label(),
                Kind.HOURS,
                kpi.ci(),
                hours(duration),
                SummaryTexts.HOURS,
                kpi.compare() ? hours(before) : null,
                duration == null ? 0 : duration.n(),
                kpi.compare() ? (before == null ? 0 : before.n()) : null,
                SummaryTexts.RESULTS,
                SummaryTexts.NO_RESULTS_RELEASED,
                null,
                null,
                null,
                kpi.dataFrom());
    }

    private static Double hours(DashboardSummaries.Duration duration) {
        return duration == null || duration.minutes() == null ? null : NumberText.toHours(duration.minutes());
    }

    /** {@code Kpi.tsx}: the tile's states from what it is given. */
    private static Figure render(Tile tile) {
        Double value = tile.value();
        Double previous = tile.previous();
        Long n = tile.n();
        String noun = tile.nNoun() == null ? SummaryTexts.TESTS : tile.nNoun();
        // A count of 0 with no count before (0 or none) is nothing to show, not "0, no change".
        boolean noCount =
                tile.kind() == Kind.COUNT && value != null && value == 0 && (previous == null || previous == 0);
        boolean noTests = n != null && n == 0;
        boolean previousKnown = previous != null;
        String previousText = previousKnown ? withUnit(tile, previous) : null;
        if (noTests || value == null || noCount) {
            String headline = noTests || noCount
                    ? (tile.emptyText() != null ? tile.emptyText() : "No " + noun)
                    : SummaryTexts.NO_DATA;
            return new Figure(
                    tile.label(),
                    tile.kind(),
                    tile.ci(),
                    ValueState.SUPPRESSED,
                    headline,
                    false,
                    null,
                    null,
                    Change.NONE,
                    null,
                    tile.dataFrom(),
                    previousKnown,
                    previousText);
        }
        String note = lowConfidenceNote(n, noun);
        Interval interval = tile.kind() == Kind.RATE && tile.lower() != null && tile.upper() != null
                ? new Interval(NumberText.tilePercent(tile.lower()), NumberText.tilePercent(tile.upper()))
                : null;
        Change change;
        String changeText = null;
        if (tile.startChange() != null) {
            change = tile.startChange();
        } else if (previous != null && !comparable(tile.kind(), n, tile.previousN())) {
            change = Change.TOO_FEW_TO_COMPARE;
        } else if (previous == null) {
            change = Change.NO_DATA_TO_COMPARE;
        } else {
            change = Change.COMPARED;
            changeText = describeChange(tile.kind(), value, previous);
        }
        return new Figure(
                tile.label(),
                tile.kind(),
                tile.ci(),
                ValueState.SHOWN,
                withUnit(tile, value),
                note != null,
                note,
                interval,
                change,
                changeText,
                tile.dataFrom(),
                previousKnown,
                previousText);
    }

    /** {@code formatKpiValue} with the unit after it ("4.2 hours"); rates carry their own "%". */
    private static String withUnit(Tile tile, double value) {
        String text = switch (tile.kind()) {
            case RATE -> NumberText.tilePercent(value);
            case HOURS -> NumberText.number(value, 1);
            case COUNT -> NumberText.number(value, 0);
        };
        return tile.unit() != null && tile.kind() != Kind.RATE ? text + " " + tile.unit() : text;
    }

    /** A rate or turnaround is compared only when both periods have at least 30 results; counts always. */
    private static boolean comparable(Kind kind, Long n, Long previousN) {
        if (kind == Kind.COUNT || previousN == null) {
            return true;
        }
        return (n == null ? 0 : n) >= LOW_CONFIDENCE_N && previousN >= LOW_CONFIDENCE_N;
    }

    /**
     * {@code describeChange} without its " vs ..." part (the column header carries the window), on the same double
     * arithmetic: a count changes in percent (from the count below 30), a rate in points, hours in hours; a change that
     * rounds to 0.0 is "no change".
     */
    static String describeChange(Kind kind, double current, double previous) {
        if (kind == Kind.COUNT && previous < LOW_CONFIDENCE_N) {
            if (current == previous) {
                return SummaryTexts.NO_CHANGE;
            }
            return (current > previous ? "up" : "down") + " from " + NumberText.number(previous, 0);
        }
        double change;
        String suffix;
        switch (kind) {
            case RATE -> {
                change = (current - previous) * 100;
                suffix = " pts";
            }
            case COUNT -> {
                change = ((current - previous) / previous) * 100;
                suffix = "%";
            }
            default -> {
                change = current - previous;
                suffix = " " + SummaryTexts.HOURS;
            }
        }
        String shown = NumberText.number(Math.abs(change), 1);
        if (shown.equals("0.0")) {
            return SummaryTexts.NO_CHANGE;
        }
        return (change > 0 ? "up" : "down") + " " + shown + suffix;
    }

    /** {@code lowConfidenceNote}: "Low confidence: based on 18 tests." when 0 &lt; n &lt; 30, else null. */
    static String lowConfidenceNote(Long n, String noun) {
        if (n == null || n <= 0 || n >= LOW_CONFIDENCE_N) {
            return null;
        }
        String singular = noun.endsWith("s") ? noun.substring(0, noun.length() - 1) : noun;
        return SummaryTexts.lowConfidenceNote(NumberText.count(n), n == 1 ? singular : noun);
    }

    // ---------------------------------------------------------------- QC

    /** {@code kpiTile} for {@code qc.*} and {@code QcKpi.tsx}. */
    private static Optional<State> qc(DashboardSummaries.Kpi kpi, DashboardSummaries.Range range) {
        String label = kpi.label();
        if ("NOT_PERMITTED".equals(kpi.qcState())) {
            return Optional.of(
                    new Qc(label, QcState.NOT_PERMITTED, null, SummaryTexts.QC_NOT_PERMITTED_TEXT, List.of(), null));
        }
        // The readiness contract (S2.5): an unavailable section is never shown as passing or zero.
        if (!"READY".equals(kpi.qcState()) || kpi.value() == null) {
            return Optional.of(new Qc(
                    label,
                    QcState.PREPARING,
                    null,
                    SummaryTexts.QC_PREPARING_TEXT,
                    List.of(SummaryTexts.QC_PREPARING_LINE),
                    null));
        }
        DashboardSummaries.QcStatus status = kpi.value().qcStatus();
        if (!"qc.status".equals(kpi.metric()) || status == null) {
            return Optional.empty();
        }
        if (status.runs() == 0) {
            String period = NumberText.inPeriod(NumberText.dateRange(range.firstDay(), range.lastDay()));
            return Optional.of(new Qc(
                    label,
                    QcState.NO_RUNS,
                    null,
                    SummaryTexts.NO_QC_RUNS,
                    List.of("None recorded " + period + ". " + SummaryTexts.CHOOSE_ANOTHER_RANGE),
                    status));
        }
        Badge badge = status.rejected() > 0 ? Badge.REJECT : status.warning() > 0 ? Badge.WARNING : Badge.PASS;
        String review = status.reviewOpen() == 0
                ? "None awaiting corrective action."
                : NumberText.count(status.reviewOpen()) + " awaiting corrective action.";
        return Optional.of(new Qc(
                label,
                QcState.RUNS,
                badge,
                NumberText.count(status.rejected()) + " rejected",
                List.of(
                        "of " + SummaryTexts.runs(status.runs()) + ", " + NumberText.count(status.warning())
                                + " with warnings.",
                        review),
                status));
    }

    // ---------------------------------------------------------------- Microbiology

    /**
     * The tiles of one Microbiology KPI ({@code amrKpiTiles}): one for cultures, positivity and contamination, one per
     * priority phenotype (ESBL, CRE, MRSA, in that order) for priority resistance; empty for anything else. Every AMR
     * rate shows its interval, as {@code micro.json} sets {@code ci} on all three (plan S3.10, decision 5).
     *
     * @param facilityChosen the figures are for one facility: the advice says "or facility"
     */
    static List<AmrTile> amr(AmrSummaries.Kpi kpi, boolean facilityChosen) {
        String advice =
                facilityChosen ? SummaryTexts.CHOOSE_ANOTHER_RANGE_OR_FACILITY : SummaryTexts.CHOOSE_ANOTHER_RANGE;
        String specimen = kpi.specimen();
        return switch (kpi.metric()) {
            case "amr.cultures" -> List.of(culturesTile(kpi.count(), specimen, advice));
            case "amr.positivity", "amr.contamination" -> List.of(rateTile(kpi, specimen, advice));
            case "amr.priority_resistance" -> phenotypeTiles(kpi.phenotypes(), advice);
            default -> List.of();
        };
    }

    private static AmrTile culturesTile(AmrSummaries.Count figures, String specimen, String advice) {
        long count = figures == null ? 0 : figures.count();
        long rejected = figures == null
                ? 0
                : figures.categories().stream()
                        .filter(category -> "REJECTED".equals(category.category()))
                        .mapToLong(AmrSummaries.Category::count)
                        .findFirst()
                        .orElse(0);
        long performed = Math.max(0, count - rejected);
        String noun = SummaryTexts.culturesOf(specimen);
        String label = SummaryTexts.capitalise(noun) + " received";
        if (count == 0) {
            return new AmrTile(
                    label,
                    AmrState.EMPTY,
                    "No " + noun + " received",
                    List.of(advice),
                    null,
                    false,
                    null,
                    NumberText.NO_VALUE);
        }
        return new AmrTile(
                label,
                AmrState.SHOWN,
                NumberText.count(count),
                List.of(NumberText.count(performed) + " performed, " + NumberText.count(rejected) + " rejected."),
                null,
                false,
                null,
                SummaryTexts.culturesCounts(performed, rejected));
    }

    private static AmrTile rateTile(AmrSummaries.Kpi kpi, String specimen, String advice) {
        AmrSummaries.Rate rate = kpi.rate();
        long numerator = rate == null ? 0 : rate.numerator();
        long denominator = rate == null ? 0 : rate.denominator();
        boolean positivity = "amr.positivity".equals(kpi.metric());
        // Contamination is always over performed blood cultures (plan Stage 3b definitions).
        String noun = positivity ? SummaryTexts.culturesOf(specimen) : SummaryTexts.BLOOD_CULTURES;
        String label = positivity ? SummaryTexts.capitalise(noun) + " positive" : SummaryTexts.CONTAMINATION_LABEL;
        Double value = denominator > 0 && rate != null ? rate.rate() : null;
        if (value == null) {
            return new AmrTile(
                    label,
                    AmrState.EMPTY,
                    "No " + noun + " performed",
                    List.of(advice),
                    null,
                    false,
                    null,
                    NumberText.NO_VALUE);
        }
        String performed = SummaryTexts.counted(denominator, "performed " + noun);
        String countText = NumberText.count(numerator) + " of " + performed
                + (positivity ? " grew an organism." : " recorded as possible contamination.");
        Interval interval = rate.lower() != null && rate.upper() != null
                ? new Interval(NumberText.tilePercent(rate.lower()), NumberText.tilePercent(rate.upper()))
                : null;
        String note = lowConfidenceNote(denominator, noun);
        return new AmrTile(
                label,
                AmrState.SHOWN,
                NumberText.tilePercent(value),
                List.of(countText),
                interval,
                note != null,
                note,
                NumberText.count(numerator) + " of " + performed);
    }

    private static List<AmrTile> phenotypeTiles(List<AmrSummaries.Phenotype> shares, String advice) {
        List<AmrTile> tiles = new ArrayList<>();
        for (String phenotype : CultureExportSummary.PHENOTYPE_ORDER) {
            AmrSummaries.Phenotype entry = shares == null
                    ? null
                    : shares.stream()
                            .filter(share -> phenotype.equals(share.phenotype()))
                            .findFirst()
                            .orElse(null);
            if (entry == null) {
                continue;
            }
            // A share only when the API gives one; never one worked out from the counts.
            boolean tooFew = entry.tooFewIsolates() || entry.share() == null;
            boolean none = entry.screened() == 0 && entry.notScreened() == 0;
            String label = CultureExportSummary.PHENOTYPE_LABELS.get(phenotype);
            List<String> lines = new ArrayList<>();
            if (!none) {
                lines.add(
                        entry.screened() == 0
                                ? "No screened isolates."
                                : phenotype + " in " + NumberText.count(entry.resistant()) + " of "
                                        + NumberText.count(entry.screened()) + " screened "
                                        + (entry.screened() == 1 ? "isolate." : "isolates."));
                lines.add(NumberText.count(entry.notScreened()) + " not screened.");
            }
            String counts = none
                    ? NumberText.NO_VALUE
                    : SummaryTexts.phenotypeCounts(entry.resistant(), entry.screened(), entry.notScreened());
            if (tooFew) {
                lines.add(advice);
                tiles.add(new AmrTile(
                        label,
                        none ? AmrState.NO_ISOLATES : AmrState.TOO_FEW_ISOLATES,
                        none ? CultureExportSummary.NO_ISOLATES : CultureExportSummary.TOO_FEW_ISOLATES,
                        lines,
                        null,
                        false,
                        null,
                        counts));
            } else {
                Interval interval = entry.lower() != null && entry.upper() != null
                        ? new Interval(NumberText.tilePercent(entry.lower()), NumberText.tilePercent(entry.upper()))
                        : null;
                tiles.add(new AmrTile(
                        label,
                        AmrState.SHOWN,
                        NumberText.tilePercent(entry.share()),
                        lines,
                        interval,
                        false,
                        null,
                        counts));
            }
        }
        return tiles;
    }
}
