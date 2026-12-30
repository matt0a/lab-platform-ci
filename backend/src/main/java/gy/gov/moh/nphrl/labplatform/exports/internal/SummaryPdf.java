package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;

/**
 * The PDF summary's format, media type and the page texts {@link SummaryTexts} does not hold (plan S3.10, "Content and
 * layout", the without-charts variants of U1): title, notice, Subject, headings, column headers, "How the figures are
 * counted" and the footer. Figures only: no text names, ranks or recommends a medicine (D51).
 */
final class SummaryPdf {

    private SummaryPdf() {}

    /** The {@code {format}} path value and file extension. */
    static final String FORMAT = "pdf";

    /** The response's {@code Content-Type}. */
    static final String MEDIA_TYPE = "application/pdf";

    /**
     * A results department's page count: exactly two, without charts as with them. A Microbiology file has the
     * antibiogram from {@link #FIRST_ANTIBIOGRAM_PAGE} on, on as many pages as its tables need (plan S3b.13, D118), so
     * its count comes from the layout ({@code SummaryPdfWriter.Layout.pages}).
     */
    static final int RESULTS_PAGES = 2;

    /** The page the antibiogram starts on (Microbiology). */
    static final int FIRST_ANTIBIOGRAM_PAGE = 3;

    /** Creator and Producer of the Info dictionary, and the start of the footer. */
    static final String PRODUCT = "NPHRL Lab Data Platform";

    /** The notice on page 1, as the on-screen banner writes it. */
    static final String NOTICE = CultureExportSummary.SYNTHETIC_NOTICE;

    /** The footer's left part, on every page. */
    static final String FOOTER = PRODUCT + ". " + NOTICE;

    /** The Info dictionary's Subject, with charts (U2; the Cut line table's with-charts text). */
    static final String SUBJECT = "Key figures, two charts and the tables behind them from the NPHRL Lab Data Platform"
            + " dashboard. Synthetic data, not for clinical use.";

    /**
     * The Info dictionary's Subject of a Microbiology file, with its antibiogram (plan S3b.13): {@link #SUBJECT}'s ending
     * kept, no doubled "and", no page count.
     */
    static final String MICRO_SUBJECT = "Key figures, two charts, the tables behind them and the antibiogram from the"
            + " NPHRL Lab Data Platform dashboard. Synthetic data, not for clinical use.";

    static final String KEY_FIGURES = "Key figures";

    static final String HOW_COUNTED = "How the figures are counted";

    static final String PAGE_2 = "Figures behind the summary";

    // ---------------------------------------------------------------- column headers

    static final String FIGURE = "Figure";
    static final String THIS_PERIOD = "This period";
    static final String CI = "95% CI";
    static final String PREVIOUS_PERIOD = "Previous period";
    static final String CHANGE = "Change";
    static final String NOTE = "Note";
    static final String COUNTS = "Counts";

    static final String DATE = "Date";
    static final String WEEK_STARTING = "Week starting";
    static final String DAYS = "Days";
    static final String TESTS = "Tests";
    static final String ELIGIBLE_RESULTS = "Eligible results";
    static final String POSITIVE = "Positive";
    static final String POSITIVITY_PERCENT = "Positivity (%)";
    static final String CI_PERCENT = "95% CI (%)";
    static final String RESULTS_RELEASED = "Results released";
    static final String MEDIAN_HOURS = "Median (hours)";
    static final String P90_HOURS = "P90 (hours)";
    static final String MONTH = "Month";
    static final String CULTURES_RECEIVED = "Cultures received";
    static final String PHENOTYPE = "Phenotype";
    static final String SCREENED = "Screened";
    static final String WITH_THE_PHENOTYPE = "With the phenotype";
    static final String NOT_SCREENED = "Not screened";
    static final String SHARE_PERCENT = "Share (%)";

    // ---------------------------------------------------------------- table titles

    /** The volume table's title when the department file has no day-grouped volume chart without a test. */
    static final String VOLUME_TITLE = "Tests completed per day";

    static final String PER_DAY = " per day";
    static final String PER_WEEK = " per week";

    static final String CULTURES_BY_MONTH = "Cultures received by month";

    static final String RESISTANCE_IN_PERIOD = "Priority resistance in the period";

    /** In the Microbiology titles and the Info title when no facility is chosen. */
    static final String ALL_FACILITIES = "all facilities";

    // ---------------------------------------------------------------- how the figures are counted

    static final String RESULTS_NOTE_DAY = "A result belongs to the Guyana calendar day its sample was received. Every"
            + " result received in the period is counted, released or not.";

    static final String RESULTS_NOTE_TURNAROUND =
            "Turnaround time runs from receipt to release, for released results only, in hours.";

    static final String RESULTS_NOTE_CHANGES = "Changes compare with the same number of days just before the period."
            + " Rates and turnaround times are compared only when both periods have at least 30 results.";

    static final String NOTE_CI = "95% CI: the 95% confidence interval (Wilson score).";

    static final String RESULTS_NOTE_LOW_CONFIDENCE = "Below 30 results a figure is marked low confidence.";

    /** Results note 6, with charts (U2; the Cut line table's with-charts text). */
    static final String RESULTS_NOTE_WEEKS = "Weekly tables list Monday to Sunday weeks; a part week at either end and"
            + " the week that is not over are marked as such. Charts draw whole weeks that are over only.";

    /** Results note 7 (no day-grouped volume chart in the file, Serology), with charts (U2). */
    static final String RESULTS_NOTE_VOLUME =
            "The dashboard shows tests completed as a figure; the table and chart here"
                    + " give the same count by day or week.";

    /** Results note 8, also Microbiology's last note. */
    static final String NOTE_SAME_FIGURES = "These are the dashboard's figures for the same period, read at the time"
            + " shown above. This file holds no patient-level data.";

    static final String MICRO_NOTE_RESISTANCE = "Resistance figures count each patient's first isolate of each"
            + " organism in the period once, across all facilities, as on the dashboard; it counts at the facility and"
            + " in the month of its own sample.";

    static final String MICRO_NOTE_CI = "95% CI: the 95% confidence interval (Wilson score). Below 30 performed"
            + " cultures (blood cultures for the blood figures) a figure is marked low confidence.";

    static final String MICRO_NOTE_MONTHS =
            "A month at either end of the period may be a part month; its days are given in the table.";

    /** Microbiology note 6, with charts (U2; the Cut line table's with-charts text). */
    static final String MICRO_NOTE_TILES = "The dashboard shows these figures as tiles; the tables and charts here give"
            + " the same figures by month and by phenotype.";

    // ---------------------------------------------------------------- the charts (U2)

    static final String AXIS_DATE = "Date";
    static final String AXIS_WEEK = "Week starting";
    static final String AXIS_MONTH = "Month";
    static final String AXIS_PHENOTYPE = "Phenotype";
    static final String AXIS_TESTS_PER_DAY = "Tests per day";
    static final String AXIS_TESTS_PER_WEEK = "Tests per week";
    static final String AXIS_POSITIVITY = "Positivity (%)";
    static final String AXIS_HOURS = "Hours";
    static final String AXIS_CULTURES = "Cultures received";
    static final String AXIS_ISOLATES = "Isolates";

    /** The phenotype chart's two series (its legend). */
    static final String SERIES_SCREENED = "Screened";

    static final String SERIES_WITH_PHENOTYPE = "With the phenotype";

    /** The dashboard's hollow-marker wording ({@code HOLLOW}, {@code positivityChart.ts}) for a week under 30. */
    static final String POSITIVITY_HOLLOW_NOTE =
            "Hollow marker: read with care, fewer than 30 eligible results that week.";

    /** The dashboard's gap notes ({@code positivityChart.ts}, {@code turnaroundChart.ts}). */
    static final String POSITIVITY_GAPS_NOTE = "Gaps show weeks with no eligible results.";

    static final String TURNAROUND_GAPS_NOTE = "Gaps show weeks with no results released.";

    /** Under the phenotype chart: what the label above each phenotype is. */
    static final String RESISTANCE_LABELS_NOTE =
            "Above each phenotype: the share of screened isolates with it, shown from 30 screened.";

    /**
     * "Tests completed per week. Hollow marker: ...": a chart's notes start with its title as a sentence of its own (S3.6
     * polish). A full stop, not a colon, so a note with a label of its own ("Hollow marker: ..." as on the dashboard,
     * "Part months, with their days on page 2: ...", "Above each phenotype: ...") never follows a second colon.
     */
    static String chartNotes(String title, List<String> notes) {
        return title + ". " + String.join(" ", notes);
    }

    /**
     * The part weeks a weekly chart does not draw, as a plain sentence after the chart's title (S3.6 polish): "The part
     * week 22 Oct - 25 Oct and this week so far (16 Nov - 22 Nov) are not drawn; page 2 lists them.", "The part week 20
     * Aug - 23 Aug is not drawn; page 2 lists it."
     */
    static String partWeeksNote(List<String> items) {
        if (items.isEmpty()) {
            throw new IllegalArgumentException("A part weeks note names at least one week");
        }
        String weeks = String.join(" and ", items);
        boolean one = items.size() == 1;
        return weeks.substring(0, 1).toUpperCase(Locale.ROOT) + weeks.substring(1) + (one ? " is" : " are")
                + " not drawn; page 2 lists " + (one ? "it." : "them.");
    }

    /** "the part week 22 Oct - 25 Oct", "the part week 1 Jan". */
    static String partWeek(LocalDate first, LocalDate last) {
        return "the part week " + span(first, last);
    }

    /** "this week so far (16 Nov - 22 Nov)". */
    static String thisWeekSoFar(LocalDate first, LocalDate last) {
        return "this week so far (" + span(first, last) + ")";
    }

    /** "Part months, with their days on page 2: Aug 2026 and Nov 2026." */
    static String partMonthsNote(List<String> months) {
        return "Part months, with their days on page 2: " + String.join(" and ", months) + ".";
    }

    private static String span(LocalDate first, LocalDate last) {
        return first.equals(last)
                ? NumberText.dayMonth(first)
                : NumberText.dayMonth(first) + NumberText.RANGE_DASH + NumberText.dayMonth(last);
    }

    // ---------------------------------------------------------------- built texts

    /** "Haematology/Chemistry summary". */
    static String title(String departmentName) {
        return departmentName + " summary";
    }

    /** "Period: 24 Aug - 21 Nov 2026 (90 days, Guyana time)", with an en dash. */
    static String periodLine(LocalDate first, LocalDate last) {
        long days = NumberText.inclusiveDays(first, last);
        return "Period: " + NumberText.dateRange(first, last) + " (" + NumberText.count(days)
                + (days == 1 ? " day" : " days") + ", Guyana time)";
    }

    /** "Generated: 22 Nov 2026, 14:32 GYT", in Guyana time. */
    static String generatedLine(Instant generatedAt) {
        LocalDateTime local =
                LocalDateTime.ofInstant(generatedAt.truncatedTo(ChronoUnit.MINUTES), CultureExportSummary.GUYANA);
        return "Generated: " + NumberText.date(local.toLocalDate()) + ", "
                + "%02d:%02d".formatted(local.getHour(), local.getMinute()) + " GYT";
    }

    /** "Facility: All facilities", "Facility: GPH - ..." (the heading's own text, an en dash). */
    static String facilityLine(CultureExportSummary.Heading heading) {
        return "Facility: " + heading.facilityText();
    }

    /** "Previous period, 26 May - 23 Aug 2026": the previous period always with its year. */
    static String previousHeader(LocalDate first, LocalDate last) {
        return PREVIOUS_PERIOD + ", " + NumberText.dateRange(first, last);
    }

    /** The Info dictionary's Title, ASCII only: "Haematology/Chemistry summary, 24 Aug 2026 to 21 Nov 2026". */
    static String infoTitle(String departmentName, String scope, LocalDate first, LocalDate last) {
        String title = title(departmentName) + (scope == null ? "" : ", " + scope) + ", " + NumberText.date(first)
                + " to " + NumberText.date(last);
        for (int index = 0; index < title.length(); index++) {
            char c = title.charAt(index);
            if (c < 0x20 || c > 0x7E) {
                throw new PdfText.UnsafeText();
            }
        }
        return title;
    }

    /** "Page 1 of 2"; "Page 4 of 4" in a Microbiology file whose antibiogram takes pages 3 and 4. */
    static String pageText(int page, int pages) {
        if (page < 1 || page > pages) {
            throw new IllegalArgumentException("a page of the document");
        }
        return "Page " + page + " of " + pages;
    }

    /** "12/31": a month with 12 of its 31 days in the period. */
    static String monthDays(int days, int length) {
        return days + "/" + length;
    }

    /** "Aug 2026". */
    static String month(LocalDate firstDay) {
        String date = NumberText.date(firstDay);
        return date.substring(date.indexOf(' ') + 1);
    }

    /** Every fixed text above and the antibiogram's ({@link AntibiogramCells#fixedTexts}), for the scans (D51). */
    static List<String> fixedTexts() {
        List<String> texts = new java.util.ArrayList<>(List.of(
                PRODUCT,
                NOTICE,
                FOOTER,
                SUBJECT,
                MICRO_SUBJECT,
                KEY_FIGURES,
                HOW_COUNTED,
                PAGE_2,
                RESULTS_NOTE_DAY,
                RESULTS_NOTE_TURNAROUND,
                RESULTS_NOTE_CHANGES,
                NOTE_CI,
                RESULTS_NOTE_LOW_CONFIDENCE,
                RESULTS_NOTE_WEEKS,
                RESULTS_NOTE_VOLUME,
                NOTE_SAME_FIGURES,
                MICRO_NOTE_RESISTANCE,
                MICRO_NOTE_CI,
                MICRO_NOTE_MONTHS,
                MICRO_NOTE_TILES,
                AXIS_DATE,
                AXIS_WEEK,
                AXIS_MONTH,
                AXIS_PHENOTYPE,
                AXIS_TESTS_PER_DAY,
                AXIS_TESTS_PER_WEEK,
                AXIS_POSITIVITY,
                AXIS_HOURS,
                AXIS_CULTURES,
                AXIS_ISOLATES,
                SERIES_SCREENED,
                SERIES_WITH_PHENOTYPE,
                POSITIVITY_HOLLOW_NOTE,
                POSITIVITY_GAPS_NOTE,
                TURNAROUND_GAPS_NOTE,
                RESISTANCE_LABELS_NOTE));
        texts.addAll(AntibiogramCells.fixedTexts());
        return List.copyOf(texts);
    }
}
