package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Area;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Bar;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.BarSeries;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Bars;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Bucket;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Chart;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Geometry;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Label;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Line;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Mark;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Marker;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Plotted;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Point;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Rect;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Scale;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Series;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Shape;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.Stroke;
import gy.gov.moh.nphrl.labplatform.exports.internal.ChartLayout.XY;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryPdfWriter.Box;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The charts' geometry (plan S3.10, U2-2 to U2-5): the volume chart's plotted points equal the frontend's for every
 * volume case of the shared case file ({@code expected.chart}, read here and never changed), and the line and bars
 * primitives and the ticks as the plan states them, on made-up inputs where the file has none (a point with no
 * neighbour, 53 weekly buckets).
 */
class ChartLayoutTest {

    static final PdfFonts FONTS = SummaryPdfWriterTest.FONTS;

    static final boolean DIGIT_CELLS = SummaryPdfWriter.digitCells(FONTS);

    /** A right-hand block as the writer places it. */
    static final Box BLOCK = new Box(240, 300, 240 + SummaryPdfWriter.CHART_WIDTHS[1], 300 + ChartLayout.HEIGHT);

    /** A left-hand block. */
    static final Box LEFT_BLOCK = new Box(42, 300, 42 + SummaryPdfWriter.CHART_WIDTHS[0], 300 + ChartLayout.HEIGHT);

    private static final LocalDate MONDAY = LocalDate.of(2026, 8, 3);

    // ---- U2-3: the volume chart's plotted points are the frontend's ----

    @Test
    void everyVolumeCaseDrawsTheFrontendsPoints() {
        List<JsonNode> cases = SummaryCases.cases("volume");
        SoftAssertions softly = new SoftAssertions();
        int ran = 0;
        for (JsonNode entry : cases) {
            String id = SummaryCases.id(entry);
            JsonNode chart = entry.get("expected").get("chart");
            SummaryCases.assertFields(chart, SummaryCases.CHART_FIELDS, id + ": expected.chart");
            chart.get("points")
                    .forEach(point -> SummaryCases.assertFields(point, SummaryCases.POINT_FIELDS, id + ": a point"));
            JsonNode input = entry.get("input");
            VolumeTable table = table(entry);
            Chart built = SummaryCharts.volume(
                    table, "Tests completed per day", SummaryCases.date(input, "from"), SummaryCases.date(input, "to"));
            Line line = (Line) built.spec();
            softly.assertThat(line.bucket().name()).as("%s: bucket", id).isEqualTo(SummaryCases.text(chart, "bucket"));
            softly.assertThat(line.series()).as("%s: no comparison line", id).hasSize(1);
            List<String> expected = new ArrayList<>();
            chart.get("points")
                    .forEach(point -> expected.add(point(
                            SummaryCases.date(point, "date"),
                            SummaryCases.lng(point, "count"),
                            SummaryCases.text(point, "marker"))));
            List<String> actual = new ArrayList<>();
            line.series()
                    .getFirst()
                    .points()
                    .forEach(point -> actual.add(point(
                            point.date(),
                            point.value() == null ? null : Math.round(point.value()),
                            point.marker().name())));
            softly.assertThat(actual).as("%s: points", id).isEqualTo(expected);
            // Laid out: the same points, in the same order, a gap never drawn (no position, never at 0).
            Geometry geometry = ChartLayout.layout(built, LEFT_BLOCK, FONTS, DIGIT_CELLS);
            List<String> plotted = new ArrayList<>();
            for (Plotted point : geometry.plotted()) {
                plotted.add(point(
                        point.date(),
                        point.value() == null ? null : Math.round(point.value()),
                        point.marker().name()));
                softly.assertThat(point.at() == null)
                        .as("%s: %s has a position exactly when it has a value", id, point.date())
                        .isEqualTo(point.marker() == Marker.GAP);
            }
            if (geometry.empty()) {
                softly.assertThat(expected)
                        .as("%s: nothing plotted only when every point is a gap", id)
                        .allMatch(text -> text.endsWith("GAP"));
                softly.assertThat(texts(geometry)).as(id).contains(SummaryTexts.NO_DATA_NOTE);
            } else {
                softly.assertThat(plotted).as("%s: plotted", id).isEqualTo(expected);
            }
            ran++;
        }
        softly.assertAll();
        assertThat(ran).isEqualTo(cases.size()).isEqualTo(SummaryCases.PLANNED_COUNTS.get("volume"));
    }

    /**
     * The volume chart's notes: the start week hollow with the dashboard's hollow-marker note; daily, today hollow with
     * the today note; "Data starts ..." under the chart; the part weeks named; "No data in this range." stated in the
     * empty plot, not as a note.
     */
    @Test
    void theVolumeChartsNotesAreTheDashboards() {
        Chart year = SummaryCharts.volume(
                table(entry("volume-year-data-starts-wednesday")),
                "Tests completed per day",
                LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 11, 18));
        assertThat(year.title()).isEqualTo("Tests completed per week");
        assertThat(year.notes())
                .containsExactly(
                        "Hollow marker: a week with days that have no data, so its total is lower.",
                        "Data starts 27 May 2026.",
                        "The part week 1 Jan – 4 Jan and this week so far (16 Nov – 18 Nov) are not drawn;"
                                + " page 2 lists them.");
        Line line = (Line) year.spec();
        assertThat(line.xTitle()).isEqualTo("Week starting");
        assertThat(line.yTitle()).isEqualTo("Tests per week");

        Chart week = SummaryCharts.volume(
                table(entry("volume-7d-ending-wednesday-today")),
                null,
                LocalDate.of(2026, 11, 12),
                LocalDate.of(2026, 11, 18));
        assertThat(week.title()).isEqualTo("Tests completed per day");
        assertThat(week.notes()).containsExactly("18 Nov is today, so its count is not final (hollow marker).");
        assertThat(((Line) week.spec()).xTitle()).isEqualTo("Date");
        assertThat(((Line) week.spec()).yTitle()).isEqualTo("Tests per day");

        Chart before = SummaryCharts.volume(
                table(entry("volume-weekly-before-data")), null, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 31));
        assertThat(before.notes()).isEmpty();
        Geometry empty = ChartLayout.layout(before, LEFT_BLOCK, FONTS, DIGIT_CELLS);
        assertThat(empty.empty()).isTrue();
        assertThat(texts(empty)).contains("No data in this range.");
        assertThat(empty.primitives()).noneMatch(primitive -> primitive instanceof Mark);

        Chart past = SummaryCharts.volume(
                table(entry("volume-weekly-ending-past-sunday")),
                null,
                LocalDate.of(2026, 8, 20),
                LocalDate.of(2026, 11, 15));
        assertThat(past.notes()).containsExactly("The part week 20 Aug – 23 Aug is not drawn; page 2 lists it.");
        // S3.6 polish: a chart's notes follow its title as a sentence of its own, never a colon.
        assertThat(SummaryPdf.chartNotes(past.title(), past.notes()))
                .isEqualTo("Tests completed per week. The part week 20 Aug – 23 Aug is not drawn; page 2 lists it.");
        assertThat(SummaryPdf.chartNotes(year.title(), year.notes()))
                .isEqualTo("Tests completed per week. Hollow marker: a week with days that have no data, so its total"
                        + " is lower. Data starts 27 May 2026. The part week 1 Jan – 4 Jan and this week so far"
                        + " (16 Nov – 18 Nov) are not drawn; page 2 lists them.");
    }

    // ---- S3.6 polish: each chart's note line ----

    /**
     * Every chart of both PDF variants (results: tests completed per day and per week, positivity and turnaround by
     * week; cultures: cultures by month and priority resistance, for all facilities and for a facility), with every
     * combination of the notes it can have at their widest: the drawn title-plus-notes text has at most one colon before
     * its first full stop, the title is a sentence of its own, no sentence has two colons, and the whole fits in the
     * writer's {@value SummaryPdfWriter#CHART_NOTE_LINES} lines at the full width in the notes' face and size.
     */
    @Test
    void everyChartNoteLineHasOneColonAtMostPerSentenceAndFitsTwoLines() {
        LocalDate today = SummaryPdfWriterTest.TODAY;
        List<String> titles = new ArrayList<>();
        for (int days : List.of(31, 32)) {
            LocalDate first = today.minusDays(days - 1L);
            for (SummaryDocument document : List.of(
                    SummaryPdfWriterTest.results("Serology", SummaryFixtures.serology(first, today, false, "READY")),
                    SummaryPdfWriterTest.results(
                            "Haematology/Chemistry", SummaryFixtures.haemChem(first, today, false, "READY")))) {
                document.charts().forEach(chart -> titles.add(chart.title()));
            }
        }
        LocalDate first = today.minusDays(89);
        SummaryFixtures.Micro micro = SummaryFixtures.micro(first, today, false);
        for (CultureExportSummary.FacilityName facility : java.util.Arrays.asList(
                null, new CultureExportSummary.FacilityName("DEMO-B", "Demo Hospital B (made-up)"))) {
            CultureSummaryContent.of(
                            SummaryFixtures.microHeading(first, today, facility, SummaryPdfWriterTest.GENERATED),
                            micro.figures(),
                            micro.months(),
                            micro.antibiogram(),
                            SummaryFixtures.referenceCodes())
                    .charts()
                    .forEach(chart -> titles.add(chart.title()));
        }
        assertThat(titles.stream().distinct().toList())
                .containsExactlyInAnyOrder(
                        "Tests completed per day",
                        "Tests completed per week",
                        "Dengue IgM positivity by week",
                        "Turnaround time by week (median and 90th percentile)",
                        "Cultures received by month, all facilities",
                        "Priority resistance in the period, all facilities",
                        "Cultures received by month, DEMO-B",
                        "Priority resistance in the period, DEMO-B");

        // The widest texts the notes can hold, measured in the notes' face and size over ten years of dates.
        PdfFonts.Metrics regular = FONTS.metrics(PdfFonts.Face.REGULAR);
        List<String> partWeeks = new ArrayList<>();
        List<String> soFar = new ArrayList<>();
        List<String> dataStarts = new ArrayList<>();
        List<String> todays = new ArrayList<>();
        List<String> months = new ArrayList<>();
        for (LocalDate day = LocalDate.of(2026, 1, 1); day.getYear() <= 2035; day = day.plusDays(1)) {
            for (int length = 0; length < 7; length++) {
                if (length < 6) {
                    partWeeks.add(SummaryPdf.partWeek(day, day.plusDays(length)));
                }
                soFar.add(SummaryPdf.thisWeekSoFar(day, day.plusDays(length)));
            }
            dataStarts.add(SummaryTexts.dataStartsNote(day));
            todays.add(SummaryTexts.todayNote(day));
            if (day.getDayOfMonth() == 1) {
                months.add(SummaryPdf.month(day));
            }
        }
        String partWeek = widest(regular, partWeeks);
        String thisWeek = widest(regular, soFar);
        String month = widest(regular, months);
        List<String> parts = List.of(
                SummaryPdf.partWeeksNote(List.of(partWeek)),
                SummaryPdf.partWeeksNote(List.of(thisWeek)),
                SummaryPdf.partWeeksNote(List.of(partWeek, thisWeek)),
                SummaryPdf.partWeeksNote(List.of(partWeek, partWeek)));
        String todayNote = widest(regular, todays);
        String starts = widest(regular, dataStarts);

        // Each chart's notes in the order its builder adds them, every subset, the part weeks in each of their forms.
        Map<String, List<List<String>>> combinations = new HashMap<>();
        combinations.put("Tests completed per day", subsets(List.of(List.of(todayNote), List.of(starts))));
        combinations.put(
                "Tests completed per week",
                subsets(List.of(List.of(SummaryTexts.WEEK_HOLLOW_NOTE), List.of(starts), parts)));
        combinations.put(
                "Dengue IgM positivity by week",
                subsets(List.of(
                        List.of(SummaryPdf.POSITIVITY_HOLLOW_NOTE), List.of(SummaryPdf.POSITIVITY_GAPS_NOTE), parts)));
        combinations.put(
                "Turnaround time by week (median and 90th percentile)",
                subsets(List.of(List.of(SummaryPdf.TURNAROUND_GAPS_NOTE), parts)));
        List<List<String>> monthNotes = List.of(
                List.of(SummaryPdf.partMonthsNote(List.of(month))),
                List.of(SummaryPdf.partMonthsNote(List.of(month, month))));
        List<List<String>> resistanceNotes = List.of(List.of(SummaryPdf.RESISTANCE_LABELS_NOTE));

        SoftAssertions softly = new SoftAssertions();
        int checked = 0;
        for (String title : titles.stream().distinct().toList()) {
            List<List<String>> options = title.startsWith(SummaryPdf.CULTURES_BY_MONTH)
                    ? monthNotes
                    : title.startsWith(SummaryPdf.RESISTANCE_IN_PERIOD) ? resistanceNotes : combinations.get(title);
            softly.assertThat(options).as("%s: its notes", title).isNotEmpty();
            for (List<String> notes : options) {
                String text = SummaryPdf.chartNotes(title, notes);
                int stop = text.indexOf('.');
                softly.assertThat(stop).as(text).isPositive();
                softly.assertThat(colons(text.substring(0, stop)))
                        .as("colons before the first full stop: %s", text)
                        .isLessThanOrEqualTo(1);
                softly.assertThat(text).as("the title as a sentence").startsWith(title + ". ");
                for (String sentence : text.split("(?<=\\.) ")) {
                    softly.assertThat(colons(sentence))
                            .as("colons in \"%s\" of %s", sentence, text)
                            .isLessThanOrEqualTo(1);
                }
                softly.assertThat(lines(regular, text))
                        .as("lines of %s", text)
                        .isLessThanOrEqualTo(SummaryPdfWriter.CHART_NOTE_LINES);
                checked++;
            }
        }
        softly.assertAll();
        // Each group left out or one of its entries, less the empty choice: daily 2 x 2 - 1 = 3; weekly and positivity
        // 2 x 2 x 5 - 1 = 19 each; turnaround 2 x 5 - 1 = 9; then cultures 2 and resistance 1, for each of two scopes.
        assertThat(checked).isEqualTo(3 + 19 + 19 + 9 + 2 * (2 + 1));

        // The longest realistic Serology positivity line and the Microbiology part-months line, as drawn.
        assertThat(SummaryPdf.chartNotes(
                        "Dengue IgM positivity by week",
                        List.of(
                                SummaryPdf.POSITIVITY_HOLLOW_NOTE,
                                SummaryPdf.POSITIVITY_GAPS_NOTE,
                                SummaryPdf.partWeeksNote(List.of(
                                        SummaryPdf.partWeek(LocalDate.of(2026, 9, 2), LocalDate.of(2026, 9, 6)),
                                        SummaryPdf.thisWeekSoFar(
                                                LocalDate.of(2026, 11, 30), LocalDate.of(2026, 11, 30)))))))
                .isEqualTo("Dengue IgM positivity by week. Hollow marker: read with care, fewer than 30 eligible"
                        + " results that week. Gaps show weeks with no eligible results. The part week 2 Sep – 6 Sep"
                        + " and this week so far (30 Nov) are not drawn; page 2 lists them.");
        assertThat(SummaryPdf.chartNotes(
                        "Cultures received by month, all facilities",
                        List.of(SummaryPdf.partMonthsNote(List.of("Aug 2026", "Nov 2026")))))
                .isEqualTo("Cultures received by month, all facilities. Part months, with their days on page 2:"
                        + " Aug 2026 and Nov 2026.");
    }

    /** The widest of {@code texts} in the notes' face and size. */
    private static String widest(PdfFonts.Metrics metrics, List<String> texts) {
        return texts.stream()
                .max(java.util.Comparator.comparingDouble(text -> metrics.width(text, PdfTokens.SMALL)))
                .orElseThrow();
    }

    /** Every non-empty choice of at most one entry from each group, in the groups' order. */
    private static List<List<String>> subsets(List<List<String>> groups) {
        List<List<String>> result = new ArrayList<>();
        result.add(List.of());
        for (List<String> group : groups) {
            List<List<String>> next = new ArrayList<>(result);
            for (List<String> chosen : result) {
                for (String entry : group) {
                    List<String> longer = new ArrayList<>(chosen);
                    longer.add(entry);
                    next.add(longer);
                }
            }
            result = next;
        }
        return result.stream().filter(chosen -> !chosen.isEmpty()).toList();
    }

    private static long colons(String text) {
        return text.chars().filter(c -> c == ':').count();
    }

    /** The lines {@code text} takes at the full width, wrapped at spaces as the writer wraps a note. */
    private static int lines(PdfFonts.Metrics metrics, String text) {
        int lines = 1;
        String line = "";
        for (String word : text.split(" ")) {
            String candidate = line.isEmpty() ? word : line + " " + word;
            if (!line.isEmpty() && metrics.width(candidate, PdfTokens.SMALL) > SummaryPdfWriter.CONTENT_WIDTH) {
                lines++;
                line = word;
            } else {
                line = candidate;
            }
        }
        return lines;
    }

    // ---- U2-2: the line primitive ----

    /**
     * A SOLID point with no valued neighbour on either side is a marker with no line; a gap breaks the line and is
     * never drawn as 0; zeros inside the data are solid points at 0; a hollow point is a hollow marker and the line
     * stops at its edge.
     */
    @Test
    void aPointWithNoNeighbourIsAMarkerWithoutALine() {
        List<Point> points = List.of(
                Point.of(MONDAY, null, Marker.GAP),
                Point.of(MONDAY.plusWeeks(1), 40.0, Marker.SOLID),
                Point.of(MONDAY.plusWeeks(2), null, Marker.GAP),
                Point.of(MONDAY.plusWeeks(3), 0.0, Marker.SOLID),
                Point.of(MONDAY.plusWeeks(4), 30.0, Marker.HOLLOW),
                Point.of(MONDAY.plusWeeks(5), null, Marker.GAP));
        Geometry geometry = layout(line(Scale.COUNT, false, series("Tests", Shape.CIRCLE, PdfTokens.CHART_1, points)));
        List<Plotted> plotted = geometry.plotted();
        assertThat(plotted)
                .extracting(Plotted::marker)
                .containsExactly(Marker.GAP, Marker.SOLID, Marker.GAP, Marker.SOLID, Marker.HOLLOW, Marker.GAP);
        assertThat(plotted).extracting(Plotted::isolated).containsExactly(false, true, false, false, false, false);
        // Gaps have no position: never drawn as 0.
        assertThat(plotted.get(0).at()).isNull();
        assertThat(plotted.get(2).at()).isNull();
        // The zero inside the data is a point on the axis.
        assertThat(plotted.get(3).at().y()).isEqualTo(geometry.plot().bottom());

        List<Stroke> lines = seriesLines(geometry, PdfTokens.CHART_1);
        // One segment only: from the zero to the hollow point, stopping at the hollow marker's edge.
        assertThat(lines).hasSize(1);
        XY from = lines.getFirst().points().getFirst();
        XY to = lines.getFirst().points().getLast();
        assertThat(from).isEqualTo(plotted.get(3).at());
        assertThat(distance(to, plotted.get(4).at())).isCloseTo(ChartLayout.MARKER_RADIUS, within());
        // The isolated point has a marker and no line touches it.
        XY lonely = plotted.get(1).at();
        assertThat(lines).allSatisfy(line -> assertThat(line.points()).doesNotContain(lonely));
        List<Mark> marks = marks(geometry);
        assertThat(marks).extracting(Mark::centre).contains(lonely);
        assertThat(marks)
                .filteredOn(Mark::hollow)
                .extracting(Mark::centre)
                .containsExactly(plotted.get(4).at());
        assertThat(marks).filteredOn(mark -> !mark.hollow()).hasSize(2);
    }

    /**
     * Axis titles with units on both axes; a count axis from 0 with whole-number ticks; a rate axis 0 to 100 (the "%" in
     * its title); hours from 0; the value axis title set vertically.
     */
    @Test
    void theAxesStartAtZeroWithTheirTitles() {
        Geometry counts = layout(new Line(
                Bucket.DAY,
                Scale.COUNT,
                SummaryPdf.AXIS_DATE,
                SummaryPdf.AXIS_TESTS_PER_DAY,
                List.of(series("Tests", Shape.CIRCLE, PdfTokens.CHART_1, values(7, 3.0, 11.0, 13.0))),
                false));
        assertThat(counts.yTicks().getFirst().label()).isEqualTo("0");
        assertThat(counts.yTicks().getFirst().at()).isEqualTo(counts.plot().bottom());
        assertThat(counts.yTicks()).extracting(ChartLayout.Tick::label).allMatch(label -> label.matches("[0-9,]+"));
        assertThat(texts(counts)).contains("Date", "Tests per day");
        Label title = counts.labels().stream()
                .filter(label -> label.text().equals("Tests per day"))
                .findFirst()
                .orElseThrow();
        assertThat(title.vertical()).isTrue();

        Geometry rates = layout(
                line(Scale.PERCENT, true, series("Positivity", Shape.CIRCLE, PdfTokens.CHART_1, values(4, 0.1, 0.2))));
        assertThat(rates.yTicks()).extracting(ChartLayout.Tick::label).containsExactly("0", "25", "50", "75", "100");
        assertThat(rates.yTicks().getLast().at()).isCloseTo(rates.plot().top(), within());
        assertThat(texts(rates)).contains("Positivity (%)", "Week starting");

        Geometry hours = layout(new Line(
                Bucket.WEEK,
                Scale.HOURS,
                SummaryPdf.AXIS_WEEK,
                SummaryPdf.AXIS_HOURS,
                List.of(series("Median", Shape.CIRCLE, PdfTokens.CHART_1, values(4, 4.2, 5.1))),
                false));
        assertThat(hours.yTicks().getFirst().label()).isEqualTo("0");
        assertThat(texts(hours)).contains("Hours");

        // Whole-number ticks for small counts, never "0.5".
        assertThat(ChartLayout.axis(Scale.COUNT, 3).ticks()).allMatch(value -> value == Math.rint(value));
        assertThat(ChartLayout.axis(Scale.COUNT, 0).ticks()).containsExactly(0.0, 1.0);
        assertThat(ChartLayout.axis(Scale.COUNT, 1_234_567).max()).isGreaterThanOrEqualTo(1_234_567);
    }

    /**
     * Every value-axis tick label reads back as its tick's value at the printed precision, no two are the same, the
     * first is 0 and the last at or above the largest value, for short turnaround times (0.1 and 0.9 hours, where one
     * decimal cannot show a step of 0.025 or 0.25), tiny counts and tiny rates; and the axis still fits its block.
     */
    @Test
    void valueAxisTickLabelsAreExactAndDistinct() {
        Map<Scale, List<Double>> maxima = Map.of(
                Scale.HOURS, List.of(0.1, 0.9, 0.04, 0.26, 0.95, 2.5, 9.0, 0.0),
                Scale.COUNT, List.of(0.0, 1.0, 2.0, 3.0, 7.0),
                Scale.PERCENT, List.of(0.0, 0.001, 0.02, 1.0));
        SoftAssertions softly = new SoftAssertions();
        PdfFonts.Metrics regular = FONTS.metrics(PdfFonts.Face.REGULAR);
        float tickHeight = regular.ascent(ChartLayout.TICK_SIZE) + regular.descent(ChartLayout.TICK_SIZE);
        maxima.forEach((scale, values) -> {
            for (double largest : values) {
                String what = scale + " up to " + largest;
                ChartLayout.Axis axis = ChartLayout.axis(scale, largest);
                List<String> labels = axis.ticks().stream()
                        .map(value -> ChartLayout.tickText(scale, value, axis.decimals()))
                        .toList();
                assertExact(softly, what, scale, axis.ticks(), labels, largest);
                if (scale == Scale.COUNT) {
                    softly.assertThat(labels).as(what).allMatch(label -> label.matches("[0-9,]+"));
                }
                // Laid out: the same labels, bottom up from the plot's bottom, apart, inside the block.
                Geometry geometry = layout(new Line(
                        Bucket.WEEK,
                        scale,
                        SummaryPdf.AXIS_WEEK,
                        scale == Scale.HOURS
                                ? SummaryPdf.AXIS_HOURS
                                : scale == Scale.PERCENT ? SummaryPdf.AXIS_POSITIVITY : SummaryPdf.AXIS_TESTS_PER_WEEK,
                        List.of(series("Median", Shape.CIRCLE, PdfTokens.CHART_1, values(4, largest / 2, largest))),
                        false));
                List<ChartLayout.Tick> ticks = geometry.yTicks();
                softly.assertThat(ticks)
                        .extracting(ChartLayout.Tick::label)
                        .as(what)
                        .isEqualTo(labels);
                softly.assertThat(ticks.getFirst().at())
                        .as(what)
                        .isEqualTo(geometry.plot().bottom());
                softly.assertThat(ticks.getLast().at())
                        .as(what)
                        .isCloseTo(geometry.plot().top(), within());
                for (int index = 1; index < ticks.size(); index++) {
                    softly.assertThat(
                                    ticks.get(index).at() - ticks.get(index - 1).at())
                            .as(
                                    "%s: room between %s and %s",
                                    what,
                                    ticks.get(index - 1).label(),
                                    ticks.get(index).label())
                            .isGreaterThanOrEqualTo(tickHeight);
                }
                for (Label label : geometry.labels()) {
                    softly.assertThat(label.cell().left()).as(what).isGreaterThanOrEqualTo(BLOCK.left());
                    softly.assertThat(label.cell().right()).as(what).isLessThanOrEqualTo(BLOCK.right());
                    softly.assertThat(label.cell().bottom()).as(what).isGreaterThanOrEqualTo(BLOCK.bottom());
                    softly.assertThat(label.cell().top()).as(what).isLessThanOrEqualTo(BLOCK.top());
                }
            }
        });
        softly.assertAll();
        // The two cases of the review, as printed.
        assertThat(tickLabels(Scale.HOURS, 0.1)).containsExactly("0.0", "0.1");
        assertThat(tickLabels(Scale.HOURS, 0.9)).containsExactly("0.0", "0.5", "1.0");
    }

    private static void assertExact(
            SoftAssertions softly, String what, Scale scale, List<Double> ticks, List<String> labels, double largest) {
        double factor = scale == Scale.PERCENT ? 100 : 1;
        for (int index = 0; index < ticks.size(); index++) {
            double read = Double.parseDouble(labels.get(index).replace(",", ""));
            softly.assertThat(read)
                    .as("%s: tick %s printed %s", what, ticks.get(index), labels.get(index))
                    .isCloseTo(ticks.get(index) * factor, org.assertj.core.data.Offset.offset(1e-9));
        }
        softly.assertThat(labels).as(what).doesNotHaveDuplicates();
        softly.assertThat(ticks.size()).as(what).isGreaterThanOrEqualTo(2);
        softly.assertThat(ticks.getFirst()).as(what).isZero();
        softly.assertThat(Double.parseDouble(labels.getFirst().replace(",", "")))
                .as(what)
                .isZero();
        softly.assertThat(ticks.getLast()).as(what).isGreaterThanOrEqualTo(largest);
    }

    private static List<String> tickLabels(Scale scale, double largest) {
        ChartLayout.Axis axis = ChartLayout.axis(scale, largest);
        return axis.ticks().stream()
                .map(value -> ChartLayout.tickText(scale, value, axis.decimals()))
                .toList();
    }

    /** Two series: circle and triangle markers in palette 1 and 2, with a legend on the period's row. */
    @Test
    void twoSeriesHaveCircleAndTriangleMarkersAndALegend() {
        Geometry geometry = layout(new Line(
                Bucket.WEEK,
                Scale.HOURS,
                SummaryPdf.AXIS_WEEK,
                SummaryPdf.AXIS_HOURS,
                List.of(
                        series("Median", Shape.CIRCLE, PdfTokens.CHART_1, values(4, 4.2, 5.1, 3.9, 4.4)),
                        series(
                                SummaryCases.P90_SERIES_NAME,
                                Shape.TRIANGLE,
                                PdfTokens.CHART_2,
                                values(4, 9.0, 10.5, 8.1, 9.9))),
                false));
        List<Mark> marks = marks(geometry);
        assertThat(marks)
                .filteredOn(mark -> mark.colour().equals(PdfTokens.CHART_1))
                .isNotEmpty()
                .allMatch(mark -> mark.shape() == Shape.CIRCLE);
        assertThat(marks)
                .filteredOn(mark -> mark.colour().equals(PdfTokens.CHART_2))
                .isNotEmpty()
                .allMatch(mark -> mark.shape() == Shape.TRIANGLE);
        assertThat(texts(geometry)).contains("Median", SummaryCases.P90_SERIES_NAME);
        Label period = label(geometry, "24 Aug – 21 Nov 2026");
        Label legend = label(geometry, "Median");
        assertThat(legend.baseline()).isEqualTo(period.baseline());
        assertThat(legend.x()).isGreaterThan(period.x());
        // One series: no legend.
        Geometry one =
                layout(line(Scale.COUNT, false, series("Tests", Shape.CIRCLE, PdfTokens.CHART_1, values(4, 5.0))));
        assertThat(texts(one)).doesNotContain("Tests");
    }

    /**
     * The band: the first series' interval clipped to 0 and 1, filled with the solid blend of the series colour on white
     * ({@code #D9EAF4}), broken at gaps; no other fill colour.
     */
    @Test
    void theBandIsClippedAndOpaque() {
        List<Point> points = new ArrayList<>();
        points.add(new Point(MONDAY, 0.02, Marker.SOLID, -0.05, 0.1));
        points.add(new Point(MONDAY.plusWeeks(1), 0.98, Marker.HOLLOW, 0.9, 1.2));
        points.add(Point.of(MONDAY.plusWeeks(2), null, Marker.GAP));
        points.add(new Point(MONDAY.plusWeeks(3), 0.5, Marker.SOLID, 0.4, 0.6));
        points.add(new Point(MONDAY.plusWeeks(4), 0.5, Marker.SOLID, 0.4, 0.6));
        Geometry geometry =
                layout(line(Scale.PERCENT, true, series("Positivity", Shape.CIRCLE, PdfTokens.CHART_1, points)));
        List<Area> bands = geometry.primitives().stream()
                .filter(primitive -> primitive instanceof Area)
                .map(Area.class::cast)
                .toList();
        // Two runs: weeks 1 and 2, then weeks 4 and 5; the gap breaks the band.
        assertThat(bands).hasSize(2);
        assertThat(bands).allMatch(band -> band.colour().equals(PdfTokens.CHART_1_BAND));
        assertThat(PdfTokens.CHART_1_BAND.hex()).isEqualTo("#D9EAF4");
        Box plot = geometry.plot();
        for (Area band : bands) {
            assertThat(band.points())
                    .allSatisfy(point -> assertThat(point.y()).isBetween(plot.bottom() - 0.01f, plot.top() + 0.01f));
        }
        // The first run reaches both clipped bounds: -0.05 drawn at 0, 1.2 at 1.
        assertThat(bands.getFirst().points())
                .anySatisfy(point -> assertThat(point.y()).isCloseTo(plot.bottom(), within()))
                .anySatisfy(point -> assertThat(point.y()).isCloseTo(plot.top(), within()));
        // The band lies under the lines and markers.
        int lastBand = geometry.primitives().lastIndexOf(bands.getLast());
        int firstMark = geometry.primitives().indexOf(marks(geometry).getFirst());
        assertThat(lastBand).isLessThan(firstMark);
    }

    /** An empty series draws nothing and states "No data in this range."; so does a chart of gaps only. */
    @Test
    void anEmptySeriesStatesNoData() {
        for (List<Point> points : List.of(
                List.<Point>of(),
                List.of(Point.of(MONDAY, null, Marker.GAP), Point.of(MONDAY.plusWeeks(1), null, Marker.GAP)))) {
            Geometry geometry =
                    layout(line(Scale.COUNT, false, series("Tests", Shape.CIRCLE, PdfTokens.CHART_1, points)));
            assertThat(geometry.empty()).isTrue();
            assertThat(texts(geometry)).contains("No data in this range.");
            assertThat(geometry.primitives()).noneMatch(primitive -> primitive instanceof Mark);
            assertThat(seriesLines(geometry, PdfTokens.CHART_1)).isEmpty();
        }
    }

    // ---- U2-4: the bars primitive ----

    /** Cultures by month: one series in palette 1, a bar per month with a count, "Aug 2026" labels. */
    @Test
    void culturesByMonthAreBarsInPaletteOne() {
        List<AmrSummaries.Month> months = List.of(
                new AmrSummaries.Month("2026-08", LocalDate.of(2026, 8, 24), LocalDate.of(2026, 8, 31), 12),
                new AmrSummaries.Month("2026-09", LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30), 40),
                new AmrSummaries.Month("2026-10", LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), 0),
                new AmrSummaries.Month("2026-11", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 21), 30));
        Chart chart =
                SummaryCharts.cultures(months, "all facilities", LocalDate.of(2026, 8, 24), LocalDate.of(2026, 11, 21));
        assertThat(chart.notes()).containsExactly("Part months, with their days on page 2: Aug 2026 and Nov 2026.");
        Geometry geometry = ChartLayout.layout(chart, LEFT_BLOCK, FONTS, DIGIT_CELLS);
        List<Rect> bars = rects(geometry);
        // Three bars (a month with no culture has none), every one in palette 1, from the axis.
        assertThat(bars).hasSize(3).allMatch(bar -> bar.colour().equals(PdfTokens.CHART_1));
        assertThat(bars).allMatch(bar -> bar.box().bottom() == geometry.plot().bottom());
        assertThat(geometry.xTicks()).extracting(ChartLayout.Tick::label).contains("Aug 2026");
        assertThat(geometry.xTicks()).allMatch(tick -> tick.label().matches("[A-Z][a-z]{2} [0-9]{4}"));
        assertThat(texts(geometry)).contains("Month", "Cultures received");
    }

    /**
     * Priority resistance: per phenotype, screened (palette 1) and with the phenotype (palette 2), labelled "31.4%"
     * with 30 or more screened, "Too few isolates" from 1 to 29 screened or with isolates none of which was screened,
     * "No isolates" with none; phenotypes by code only.
     */
    @Test
    void resistanceBarsAreLabelledAsThePhenotypeTiles() {
        AmrSummaries.Kpi kpi = new AmrSummaries.Kpi(
                "amr.priority_resistance",
                "Priority resistance, share of screened isolates",
                null,
                null,
                null,
                List.of(
                        SummaryFixtures.phenotype("ESBL", 11, 35, 4, 11 / 35.0, 0.18, 0.48),
                        SummaryFixtures.phenotype("CRE", 3, 12, 0, 0, 0, 0),
                        SummaryFixtures.phenotype("MRSA", 0, 0, 0, 0, 0, 0)));
        Chart chart = resistance(kpi);
        Bars bars = (Bars) chart.spec();
        assertThat(bars.bars()).extracting(Bar::category).containsExactly("ESBL", "CRE", "MRSA");
        assertThat(bars.bars()).extracting(Bar::label).containsExactly("31.4%", "Too few isolates", "No isolates");
        assertThat(bars.bars()).extracting(Bar::labelFigure).containsExactly(true, false, false);
        assertThat(bars.bars().getFirst().values()).containsExactly(35L, 11L);
        assertThat(bars.series()).extracting(BarSeries::colour).containsExactly(PdfTokens.CHART_1, PdfTokens.CHART_2);
        assertThat(bars.series()).extracting(BarSeries::name).containsExactly("Screened", "With the phenotype");

        Geometry geometry = ChartLayout.layout(chart, BLOCK, FONTS, DIGIT_CELLS);
        List<Rect> rects = rects(geometry).stream()
                .filter(rect -> rect.box().bottom() == geometry.plot().bottom())
                .toList();
        // ESBL two bars, CRE two bars, MRSA none.
        assertThat(rects).hasSize(4);
        assertThat(rects)
                .extracting(Rect::colour)
                .containsExactly(PdfTokens.CHART_1, PdfTokens.CHART_2, PdfTokens.CHART_1, PdfTokens.CHART_2);
        Label share = label(geometry, "31.4%");
        assertThat(share.figure()).isTrue();
        // Above the taller bar of its category.
        assertThat(share.baseline()).isGreaterThan(rects.getFirst().box().top());
        assertThat(texts(geometry)).contains("Too few isolates", "No isolates", "Screened", "With the phenotype");

        // Isolates, none screened: "Too few isolates".
        Chart unscreened = resistance(new AmrSummaries.Kpi(
                kpi.metric(),
                kpi.label(),
                null,
                null,
                null,
                List.of(SummaryFixtures.phenotype("CRE", 0, 0, 4, 0, 0, 0))));
        assertThat(((Bars) unscreened.spec()).bars()).extracting(Bar::label).containsExactly("Too few isolates");
    }

    // ---- U2-5: ticks ----

    /** 366 days: 53 weekly buckets, the tick labels thinned so none overlap, the year on the first and on a new year. */
    @Test
    void fiftyThreeWeeksAreThinnedSoNoLabelsOverlap() {
        LocalDate first = LocalDate.of(2025, 11, 24);
        List<Point> points = new ArrayList<>();
        for (int week = 0; week < 53; week++) {
            points.add(Point.of(first.plusWeeks(week), 1_234_567.0, Marker.SOLID));
        }
        for (Box block : List.of(LEFT_BLOCK, BLOCK)) {
            Geometry geometry = ChartLayout.layout(
                    new Chart(
                            "Tests completed per week",
                            "24 Nov 2025 – 23 Nov 2026",
                            List.of(),
                            line(Scale.COUNT, false, series("Tests", Shape.CIRCLE, PdfTokens.CHART_1, points))),
                    block,
                    FONTS,
                    DIGIT_CELLS);
            assertThat(geometry.plotted()).hasSize(53);
            List<ChartLayout.Tick> ticks = geometry.xTicks();
            assertThat(ticks.size()).isGreaterThan(2).isLessThan(53);
            assertNoOverlap(geometry, ticks);
            assertThat(ticks.getFirst().label()).isEqualTo("24 Nov 2025");
            assertThat(ticks).extracting(ChartLayout.Tick::label).anyMatch(label -> label.endsWith(" 2026"));
            // Thinned evenly: every k-th week from the first.
            float step = ticks.get(1).at() - ticks.getFirst().at();
            for (int index = 1; index < ticks.size(); index++) {
                assertThat(ticks.get(index).at() - ticks.get(index - 1).at()).isCloseTo(step, within());
            }
        }
        assertThat(ChartLayout.dateLabels(List.of(LocalDate.of(2026, 8, 3), LocalDate.of(2026, 9, 7)), List.of(0, 1)))
                .containsExactly("3 Aug", "7 Sep");
    }

    /** 31 days are daily: a label per day where it fits, none overlapping, "24 Aug" style. */
    @Test
    void thirtyOneDaysAreDaily() {
        Chart chart = SummaryCharts.volume(
                table(entry("volume-31d-ending-sunday-today")),
                "Tests completed per day",
                LocalDate.of(2026, 10, 23),
                LocalDate.of(2026, 11, 22));
        Line line = (Line) chart.spec();
        assertThat(line.bucket()).isEqualTo(Bucket.DAY);
        assertThat(line.series().getFirst().points()).hasSize(31);
        Geometry geometry = ChartLayout.layout(chart, LEFT_BLOCK, FONTS, DIGIT_CELLS);
        assertThat(geometry.xTicks()).isNotEmpty();
        assertThat(geometry.xTicks().getFirst().label()).isEqualTo("23 Oct");
        assertNoOverlap(geometry, geometry.xTicks());
    }

    /** Thirteen months of a year are labelled "Aug 2026" style and thinned. */
    @Test
    void monthsAreLabelledWithTheirYear() {
        List<AmrSummaries.Month> months = new ArrayList<>();
        for (LocalDate month = LocalDate.of(2025, 11, 1);
                !month.isAfter(LocalDate.of(2026, 11, 1));
                month = month.plusMonths(1)) {
            months.add(new AmrSummaries.Month(
                    month.toString().substring(0, 7), month, month.withDayOfMonth(month.lengthOfMonth()), 1_234_567));
        }
        Geometry geometry = ChartLayout.layout(
                SummaryCharts.cultures(months, "all facilities", LocalDate.of(2025, 11, 1), LocalDate.of(2026, 11, 30)),
                LEFT_BLOCK,
                FONTS,
                DIGIT_CELLS);
        assertThat(geometry.xTicks()).extracting(ChartLayout.Tick::label).contains("Nov 2025");
        assertThat(geometry.xTicks()).allMatch(tick -> tick.label().matches("[A-Z][a-z]{2} [0-9]{4}"));
        assertNoOverlap(geometry, geometry.xTicks());
    }

    // ---- the block ----

    /** The block is 180 pt with a plot of at least 120; a title longer than one line is refused. */
    @Test
    void theBlockIsFixedAndTheTitleOneLine() {
        Geometry geometry =
                layout(line(Scale.COUNT, false, series("Tests", Shape.CIRCLE, PdfTokens.CHART_1, values(4, 1.0))));
        Box plot = geometry.plot();
        assertThat(plot.top() - plot.bottom()).isGreaterThanOrEqualTo(ChartLayout.MIN_PLOT);
        assertThat(plot.top()).isLessThan(BLOCK.top());
        assertThat(plot.bottom()).isGreaterThan(BLOCK.bottom());
        for (Label label : geometry.labels()) {
            assertThat(label.cell().left()).isGreaterThanOrEqualTo(BLOCK.left());
            assertThat(label.cell().right()).isLessThanOrEqualTo(BLOCK.right());
        }
        // The longest configured trend title fits the right block on one line.
        assertThat(FONTS.metrics(PdfFonts.Face.SEMIBOLD)
                        .width("Turnaround time by week (median and 90th percentile)", ChartLayout.TITLE_SIZE))
                .isLessThanOrEqualTo(SummaryPdfWriter.CHART_WIDTHS[1]);
        Chart longTitle = new Chart(
                "Turnaround time by week (median and 90th percentile) at every facility of the region",
                "24 Aug – 21 Nov 2026",
                List.of(),
                line(Scale.COUNT, false, series("Tests", Shape.CIRCLE, PdfTokens.CHART_1, values(4, 1.0))));
        assertThatThrownBy(() -> ChartLayout.layout(longTitle, BLOCK, FONTS, DIGIT_CELLS))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(ChartLayout.TITLE_TOO_LONG);
    }

    // ---- helpers ----

    static Geometry layout(Line line) {
        return ChartLayout.layout(
                new Chart("A chart", "24 Aug – 21 Nov 2026", List.of(), line), BLOCK, FONTS, DIGIT_CELLS);
    }

    static Line line(Scale scale, boolean band, Series series) {
        return new Line(
                Bucket.WEEK,
                scale,
                SummaryPdf.AXIS_WEEK,
                scale == Scale.PERCENT ? SummaryPdf.AXIS_POSITIVITY : SummaryPdf.AXIS_TESTS_PER_WEEK,
                List.of(series),
                band);
    }

    static Series series(String name, Shape shape, PdfTokens.Colour colour, List<Point> points) {
        return new Series(name, shape, colour, points);
    }

    /** {@code count} solid weekly points from {@link #MONDAY}, cycling through {@code values}. */
    static List<Point> values(int count, double... values) {
        List<Point> points = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            points.add(Point.of(MONDAY.plusWeeks(index), values[index % values.length], Marker.SOLID));
        }
        return points;
    }

    static List<String> texts(Geometry geometry) {
        return geometry.labels().stream().map(Label::text).toList();
    }

    static Label label(Geometry geometry, String text) {
        return geometry.labels().stream()
                .filter(label -> label.text().equals(text))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no label " + text));
    }

    static List<Mark> marks(Geometry geometry) {
        return geometry.primitives().stream()
                .filter(primitive -> primitive instanceof Mark)
                .map(Mark.class::cast)
                .filter(mark -> geometry.plot() == null
                        || mark.centre().y() <= geometry.plot().top())
                .toList();
    }

    static List<Rect> rects(Geometry geometry) {
        return geometry.primitives().stream()
                .filter(primitive -> primitive instanceof Rect)
                .map(Rect.class::cast)
                .filter(rect -> rect.box().top() <= geometry.plot().top())
                .toList();
    }

    /** The series' line segments inside the plot (the legend's sample line is above it). */
    static List<Stroke> seriesLines(Geometry geometry, PdfTokens.Colour colour) {
        return geometry.primitives().stream()
                .filter(primitive -> primitive instanceof Stroke)
                .map(Stroke.class::cast)
                .filter(stroke -> stroke.colour().equals(colour))
                .filter(stroke -> stroke.points().stream()
                        .allMatch(point -> point.y() <= geometry.plot().top()))
                .toList();
    }

    static void assertNoOverlap(Geometry geometry, List<ChartLayout.Tick> ticks) {
        List<Label> labels = new ArrayList<>();
        for (ChartLayout.Tick tick : ticks) {
            labels.add(label(geometry, tick.label()));
        }
        PdfFonts.Metrics regular = FONTS.metrics(PdfFonts.Face.REGULAR);
        for (int index = 1; index < labels.size(); index++) {
            Label previous = labels.get(index - 1);
            float previousRight = previous.x() + regular.width(previous.text(), previous.size());
            assertThat(labels.get(index).x())
                    .as("%s after %s", labels.get(index).text(), previous.text())
                    .isGreaterThanOrEqualTo(previousRight + ChartLayout.LABEL_GAP - 0.01f);
        }
    }

    private static Chart resistance(AmrSummaries.Kpi kpi) {
        List<KpiStates.AmrTile> tiles = KpiStates.amr(kpi, false);
        Map<String, AmrSummaries.Phenotype> phenotypes = new HashMap<>();
        kpi.phenotypes().forEach(entry -> phenotypes.put(entry.phenotype(), entry));
        return SummaryCharts.resistance(
                tiles, phenotypes, "all facilities", LocalDate.of(2026, 8, 24), LocalDate.of(2026, 11, 21));
    }

    private static float distance(XY one, XY two) {
        return (float) Math.hypot(one.x() - two.x(), one.y() - two.y());
    }

    private static org.assertj.core.data.Offset<Float> within() {
        return org.assertj.core.data.Offset.offset(0.01f);
    }

    private static JsonNode entry(String id) {
        return SummaryCases.cases("volume").stream()
                .filter(entry -> SummaryCases.id(entry).equals(id))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("no case " + id));
    }

    private static VolumeTable table(JsonNode entry) {
        JsonNode input = entry.get("input");
        return VolumeTable.of(
                SummaryCases.volumeRange(input), SummaryCases.volume(input), SummaryCases.date(input, "today"));
    }

    private static String point(LocalDate date, Long count, String marker) {
        return date + " " + count + " " + marker;
    }
}
