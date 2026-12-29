package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.time.LocalDate;

/**
 * Every text of the PDF summary's figures (plan S3.10, U1b): the dashboard's own tile and chart texts the states carry
 * (pinned against the frontend by the shared case file) and the PDF's cell texts, notes, short Days texts, key lines,
 * no-data line, period lines, week reasons and asterisk line (pinned by the plan, "Content and layout"). One place for
 * all of them, so the later scans (D51, identifiers, glyphs) read one list.
 *
 * <p>Every text is built from numbers, dates and constants only: no user or configured text is concatenated here
 * except the department file's labels and series names, which the caller passes through unchanged. Figures only: no
 * text names, ranks or recommends a medicine (D51). Non-ASCII characters are written as escapes in the literals (the
 * en dash, U+2013).
 */
final class SummaryTexts {

    private SummaryTexts() {}

    // ---------------------------------------------------------------- the dashboard's tile texts

    static final String TESTS = "tests";

    static final String RESULTS = "results";

    static final String ELIGIBLE_RESULTS = "eligible results";

    static final String HOURS = "hours";

    static final String NO_ELIGIBLE_RESULTS = "No eligible results";

    static final String NO_RESULTS_RELEASED = "No results released";

    /** The screen's headline for a missing value with results behind it, a state the API never sends. */
    static final String NO_DATA = "No data";

    static final String NO_CHANGE = "no change";

    static final String CHOOSE_ANOTHER_RANGE = "Choose another time range.";

    static final String CHOOSE_ANOTHER_RANGE_OR_FACILITY = "Choose another time range or facility.";

    static final String QC_PREPARING_TEXT = "Quality-control results are being prepared";

    static final String QC_PREPARING_LINE = "The figures will appear here when they are ready.";

    static final String QC_NOT_PERMITTED_TEXT =
            "You do not have access to quality-control results for this department.";

    static final String NO_QC_RUNS = "No QC runs";

    static final String BLOOD_CULTURES = "blood cultures";

    static final String CONTAMINATION_LABEL = "Blood cultures possibly contaminated";

    /** "Low confidence: based on 18 eligible results." ({@code lowConfidenceNote}). */
    static String lowConfidenceNote(String count, String noun) {
        return "Low confidence: based on " + count + " " + noun + ".";
    }

    /** "1 run", "40 runs". */
    static String runs(long runs) {
        return NumberText.count(runs) + (runs == 1 ? " run" : " runs");
    }

    /** The cultures a Microbiology figure counts, by the file's specimen code. */
    static String culturesOf(String specimen) {
        if (specimen == null) {
            return "cultures";
        }
        return switch (specimen) {
            case "BLOOD" -> BLOOD_CULTURES;
            case "URINE" -> "urine cultures";
            case "OTHER" -> "cultures of other specimens";
            default -> "cultures";
        };
    }

    static String capitalise(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /** "1 performed blood culture", "40 performed blood cultures". */
    static String counted(long count, String plural) {
        return NumberText.count(count) + " " + (count == 1 ? plural.replaceFirst("cultures", "culture") : plural);
    }

    // ---------------------------------------------------------------- page 1, key figures (results)

    /** The "No data to compare" change cell: no previous value. */
    static final String NO_DATA_TO_COMPARE = "No data to compare";

    /** A rate or turnaround with fewer than 30 results on one side. */
    static final String TOO_FEW_TO_COMPARE = "Too few results to compare";

    /** Under the key figures when the period ends today. */
    static final String TODAY_COUNTS_NOTE = "Counts include today, which is not over yet, so they may still go up.";

    /** "This period": the figure as the tile formats it, or the tile's empty headline. */
    static String thisPeriod(KpiStates.Figure figure) {
        return figure.valueText();
    }

    /** "Previous period": the tile's previous value, or an en dash. */
    static String previousCell(KpiStates.Figure figure) {
        return figure.previousKnown() ? figure.previousText() : NumberText.NO_VALUE;
    }

    /** "95% CI": the tile's interval, "14.2% to 40.2%", or an en dash. */
    static String ciCell(KpiStates.Figure figure) {
        return ciCell(figure.interval());
    }

    /** An interval cell, "14.2% to 40.2%", or an en dash. */
    static String ciCell(KpiStates.Interval interval) {
        return interval == null ? NumberText.NO_VALUE : interval.lower() + " to " + interval.upper();
    }

    /** "Change": the change wording, "No data to compare", "Too few results to compare", or an en dash. */
    static String changeCell(KpiStates.Figure figure) {
        return switch (figure.change()) {
            case COMPARED -> figure.changeText();
            case NO_DATA_TO_COMPARE -> NO_DATA_TO_COMPARE;
            case TOO_FEW_TO_COMPARE -> TOO_FEW_TO_COMPARE;
            case DATA_STARTS, NO_FULL_EARLIER_PERIOD, NONE -> NumberText.NO_VALUE;
        };
    }

    /**
     * "Note", before the low-confidence note: "Data starts 26 May 2026" or "Data starts 26 May 2026; no full earlier
     * period" (the test count only), else null.
     */
    static String dataNote(KpiStates.Figure figure) {
        return switch (figure.change()) {
            case DATA_STARTS -> "Data starts " + NumberText.date(figure.dataFrom());
            case NO_FULL_EARLIER_PERIOD ->
                "Data starts " + NumberText.date(figure.dataFrom()) + "; no full earlier period";
            default -> null;
        };
    }

    // ---------------------------------------------------------------- page 1, key figures (QC status)

    static final String QC_BEING_PREPARED = "Being prepared";

    static final String QC_NOT_AVAILABLE = "Not available to this user";

    /** "This period" of the QC status row: "2 rejected of 40 runs", "No QC runs", "Being prepared", ... */
    static String qcThisPeriod(KpiStates.Qc qc) {
        return switch (qc.state()) {
            case RUNS ->
                NumberText.count(qc.status().rejected()) + " rejected of "
                        + runs(qc.status().runs());
            case NO_RUNS -> NO_QC_RUNS;
            case PREPARING -> QC_BEING_PREPARED;
            case NOT_PERMITTED -> QC_NOT_AVAILABLE;
        };
    }

    /** "Note" of the QC status row, the badge word first: "Reject; 3 with warnings; 1 awaiting corrective action". */
    static String qcNote(KpiStates.Qc qc) {
        if (qc.state() != KpiStates.QcState.RUNS) {
            return NumberText.NO_VALUE;
        }
        long open = qc.status().reviewOpen();
        return qc.badge().text() + "; " + NumberText.count(qc.status().warning()) + " with warnings; "
                + (open == 0 ? "none" : NumberText.count(open)) + " awaiting corrective action";
    }

    // ---------------------------------------------------------------- page 1, key figures (Microbiology "Counts")

    /** "1,250 performed, 34 rejected". */
    static String culturesCounts(long performed, long rejected) {
        return NumberText.count(performed) + " performed, " + NumberText.count(rejected) + " rejected";
    }

    /** "11 of 35 screened, 4 not screened"; "None screened, 4 not screened" when only unscreened isolates exist. */
    static String phenotypeCounts(long resistant, long screened, long notScreened) {
        String screenedText = screened == 0
                ? "None screened"
                : NumberText.count(resistant) + " of " + NumberText.count(screened) + " screened";
        return screenedText + ", " + NumberText.count(notScreened) + " not screened";
    }

    // ---------------------------------------------------------------- page 2, volume table (the dashboard's notes)

    /** The volume chart's note for a plotted week with days that have no data (U2 draws it hollow). */
    static final String WEEK_HOLLOW_NOTE = "Hollow marker: a week with days that have no data, so its total is lower.";

    /** The dashboard's note when the range holds no data at all; also printed under the PDF's volume table. */
    static final String NO_DATA_NOTE = "No data in this range.";

    /** The volume chart's today note: "18 Nov is today, so its count is not final (hollow marker)." */
    static String todayNote(LocalDate today) {
        return NumberText.dayMonth(today) + " is today, so its count is not final (hollow marker).";
    }

    /** "Data starts 27 May 2026.", printed once under the volume table when the data starts inside the period. */
    static String dataStartsNote(LocalDate dataFrom) {
        return "Data starts " + NumberText.date(dataFrom) + ".";
    }

    // ---------------------------------------------------------------- page 2, short Days texts and key lines

    static final String SO_FAR = "so far";

    static final String BEFORE_DATA = "before data";

    /** Under the tables whenever some row uses a short Days text. */
    static final String KEY_LINE = "Days: 3/7 is a week counted on 3 of its 7 days; so far includes today;"
            + " before data is before the data starts.";

    /** Microbiology's key line, under the cultures table when a month is a part month. */
    static final String MICRO_KEY_LINE = "Days: 12/31 is a month with 12 of its 31 days in the period.";

    /** "3/7": a week counted on 3 of its 7 days. */
    static String weekDays(int days) {
        return days + "/7";
    }

    /** The Days cell of a volume row: "", "so far", "before data", "3/7", "so far, 3/7". */
    static String daysText(VolumeTable.Row row) {
        return switch (row.kind()) {
            case DAY, WHOLE -> "";
            case DAY_SO_FAR -> SO_FAR;
            case BEFORE_DATA -> BEFORE_DATA;
            case HOLLOW, PART -> weekDays(row.knownDays());
            case THIS_WEEK_SO_FAR -> SO_FAR + ", " + weekDays(row.knownDays());
        };
    }

    /** The Days cell of a trend row: "", "3/7", "so far, 3/7". */
    static String daysText(TrendTable.Row row) {
        return switch (row.kind()) {
            case WHOLE -> "";
            case PART -> weekDays(row.days());
            case THIS_WEEK_SO_FAR -> SO_FAR + ", " + weekDays(row.days());
        };
    }

    /** A count cell of a page-2 table, "1,234,567", or an en dash for no count. */
    static String countCell(Long count) {
        return count == null ? NumberText.NO_VALUE : NumberText.count(count);
    }

    // ---------------------------------------------------------------- page 2, trend table

    /** Under the positivity table when some week has 0 &lt; n &lt; 30. */
    static final String ASTERISK_LINE = "* Low confidence: fewer than 30 eligible results that week.";

    /** The PDF's reason when the period has data but no whole Monday to Sunday week. */
    static final String NEEDS_WHOLE_WEEK =
            "The weekly chart needs at least one whole Monday to Sunday week; this period has none.";

    /** The PDF's reason when the one week has all seven days but is not over. */
    static final String WEEK_NOT_OVER =
            "The weekly chart shows only weeks that are over, and this week is not over yet.";

    static String reason(TrendTable.Reason reason) {
        return switch (reason) {
            case NEEDS_WHOLE_WEEK -> NEEDS_WHOLE_WEEK;
            case WEEK_NOT_OVER -> WEEK_NOT_OVER;
        };
    }

    /**
     * The no-data line, the first sentence of the dashboard's {@code rateEmptyText} or {@code turnaroundEmptyText}: "No
     * eligible results in 24 Aug - 21 Nov 2026.", "No results released on 21 Nov 2026." (its second sentence, "Choose
     * another time range.", is left out: a file has no controls).
     */
    static String noDataLine(TrendTable.Kind kind, LocalDate firstDay, LocalDate lastDay) {
        String noun = kind == TrendTable.Kind.POSITIVITY ? "No eligible results" : "No results released";
        return noun + " " + NumberText.inPeriod(NumberText.dateRange(firstDay, lastDay)) + ".";
    }

    /**
     * The positivity period line ({@code positivityLine}), figures by the tile rule (S3.6), the interval whenever the period
     * has bounds: "Dengue IgM positivity for the whole period: 12.6% (95% confidence interval 7.4% to 20.8%), from 95
     * eligible results."
     */
    static String positivityLine(String seriesName, Double rate, Double lower, Double upper, long n) {
        if (rate == null || n == 0) {
            return seriesName + " for the whole period: no eligible results.";
        }
        String interval = lower != null && upper != null
                ? " (95% confidence interval " + NumberText.chartPercent(lower) + " to "
                        + NumberText.chartPercent(upper) + ")"
                : "";
        return seriesName + " for the whole period: " + NumberText.chartPercent(rate) + interval + ", from "
                + NumberText.count(n) + " eligible " + (n == 1 ? "result" : "results") + ".";
    }

    /**
     * The turnaround period line ({@code turnaroundLine}): "Turnaround for the whole period: median 5.2 hours, 90th
     * percentile (P90) 9.0 hours, from 266 results released." The P90 is left out when there is none.
     *
     * @param p90Name the P90's legend name as the trend carries it ("90th percentile (P90)"), or null to leave the P90
     *     out (its figure was not read, as the dashboard leaves it out)
     */
    static String turnaroundLine(long n, Double medianMinutes, String p90Name, Double p90Minutes) {
        if (n == 0) {
            return "Turnaround for the whole period: no results released.";
        }
        String figures = "median " + hoursText(medianMinutes)
                + (p90Name != null ? ", " + p90Name + " " + hoursText(p90Minutes) : "");
        return "Turnaround for the whole period: " + figures + ", from " + NumberText.count(n) + " "
                + (n == 1 ? "result" : "results") + " released.";
    }

    private static String hoursText(Double minutes) {
        return minutes == null ? "no data" : NumberText.hours(minutes) + " " + HOURS;
    }

    /** "Positivity (%)" cell: the tile rule's digits (S3.6), "18.8*" with low confidence, or an en dash. */
    static String positivityCell(TrendTable.Row row) {
        if (row.rate() == null) {
            return NumberText.NO_VALUE;
        }
        return NumberText.chartPercentFigure(row.rate()) + (row.lowConfidence() ? "*" : "");
    }

    /** "95% CI (%)" cell: "6.6 to 43.0", or an en dash. */
    static String positivityIntervalCell(TrendTable.Row row) {
        if (row.lower() == null || row.upper() == null) {
            return NumberText.NO_VALUE;
        }
        return NumberText.chartPercentFigure(row.lower()) + " to " + NumberText.chartPercentFigure(row.upper());
    }

    /** "Median (hours)" or "P90 (hours)" cell: "4.2", or an en dash. */
    static String hoursCell(Double hours) {
        return hours == null ? NumberText.NO_VALUE : NumberText.number(hours, 1);
    }
}
