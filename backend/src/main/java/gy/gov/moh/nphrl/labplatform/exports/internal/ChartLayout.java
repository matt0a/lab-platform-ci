package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.exports.internal.PdfFonts.Face;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryDocument.Tone;
import gy.gov.moh.nphrl.labplatform.exports.internal.SummaryPdfWriter.Box;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.IntFunction;

/**
 * The two charts of the PDF summary as pure geometry (plan S3.10, U2): what a chart shows ({@link Chart}, built by
 * {@link SummaryCharts}) laid out inside its block into points, lines, bands, bars, markers and the strings around them
 * ({@link Geometry}), with no PDFBox type; {@link PdfChartPainter} paints the shapes and {@link SummaryPdfWriter} draws
 * the strings, so the writer's fit test measures chart text as it measures every other string.
 *
 * <p>Two drawing primitives only:
 *
 * <ul>
 *   <li><b>Line</b> ({@link Line}): one or two series on a category axis of days or Monday weeks, circle and triangle
 *       markers; a value axis from 0 (whole-number ticks for counts, 0 to 100 for rates, hours); a {@link Marker#GAP}
 *       breaks the line and is never drawn as 0; a {@link Marker#HOLLOW} point is a hollow marker (the line stops at its
 *       edge); a point with no valued neighbour is a marker with no line; an optional band (the first series' interval,
 *       clipped to 0 and 1) filled with {@link PdfTokens#CHART_1_BAND}, the series colour blended on white, so no
 *       transparency group is needed; a chart with no value at all draws no line and states
 *       {@link SummaryTexts#NO_DATA_NOTE}.
 *   <li><b>Bars</b> ({@link Bars}): vertical bars, one or two series per category (palette 1 and 2), and an optional
 *       label above each category.
 * </ul>
 *
 * <p>Tick labels on the category axis are thinned (every k-th, the smallest k at which no two labels come closer than
 * {@value #LABEL_GAP} pt); dates are "24 Aug", with the year added to the first label and the first of each new year
 * when the chart spans two years; months are "Aug 2026". A block is exactly {@value #HEIGHT} pt tall: the title
 * (11/600, one line), the period (8, muted) with the legend on its right, the plot (at least {@value #MIN_PLOT} pt), the
 * tick labels (7.5) and the axis titles (8; the value axis title set vertically beside its tick labels).
 */
final class ChartLayout {

    private ChartLayout() {}

    /** A chart block's height in points, never squeezed. */
    static final float HEIGHT = 180f;

    /** The plot area's least height. */
    static final float MIN_PLOT = 120f;

    /** Tick labels and bar labels. */
    static final float TICK_SIZE = 7.5f;

    /** The chart title (semibold). */
    static final float TITLE_SIZE = PdfTokens.HEADING;

    /** Rows of the block above the plot: the title, then the period and legend. */
    private static final float TITLE_ROW = 13f;

    private static final float PERIOD_ROW = 10f;

    /** Between a tick label's box and the plot's edge, and below the period row. */
    private static final float TICK_GAP = 5f;

    /** Least room between two tick labels on the category axis. */
    static final float LABEL_GAP = 3f;

    private static final float COLUMN_GAP = 3f;

    static final float LINE_WIDTH = 1.25f;

    static final float GRID_WIDTH = 0.5f;

    static final float AXIS_WIDTH = 0.75f;

    static final float MARKER_RADIUS = 2.25f;

    private static final float TICK_MARK = 3f;

    /** Tenths in an hour: an hours axis prints one decimal, so it steps by whole tenths. */
    private static final long HOURS_TENTHS = 10;

    private static final float LEGEND_SYMBOL = 6f;

    private static final float LEGEND_GAP = 8f;

    /** The share of a category the bars of one category take. */
    private static final float BAR_GROUP = 0.6f;

    private static final float BAR_GROUP_MAX = 40f;

    /** Room above the tallest bar for its label: the axis runs to at least this times the tallest value. */
    private static final double LABEL_HEADROOM = 1.15;

    static final String TITLE_TOO_LONG = "A chart title is wider than its chart.";

    static final String DOES_NOT_FIT = "A chart does not fit its block.";

    // ---------------------------------------------------------------- what a chart shows

    /** How a point is drawn. */
    enum Marker {
        /** A value with a filled marker. */
        SOLID,
        /** A value with a hollow marker (part of a week counted; today; n below 30). */
        HOLLOW,
        /** No value: the line breaks here, never drawn as 0. */
        GAP
    }

    /** What a category of a line chart is. */
    enum Bucket {
        DAY,
        WEEK
    }

    /** A series' marker. */
    enum Shape {
        CIRCLE,
        TRIANGLE
    }

    /** The value axis. */
    enum Scale {
        /** Counts: from 0, whole-number ticks. */
        COUNT,
        /** Proportions from 0 to 1, labelled 0 to 100 (the axis title carries "%"). */
        PERCENT,
        /** Hours: from 0, ticks in whole tenths (one decimal). */
        HOURS
    }

    /**
     * One plotted point.
     *
     * @param date the day, or the week's Monday
     * @param value the value (a count, a proportion, hours), null exactly for a gap
     * @param marker how it is drawn
     * @param lower the band's lower bound (the first series only), or null
     * @param upper the band's upper bound, or null
     */
    record Point(LocalDate date, Double value, Marker marker, Double lower, Double upper) {

        Point {
            Objects.requireNonNull(date, "date");
            Objects.requireNonNull(marker, "marker");
            if ((value == null) != (marker == Marker.GAP)) {
                throw new IllegalArgumentException("A point has a value exactly when it is not a gap");
            }
        }

        static Point of(LocalDate date, Double value, Marker marker) {
            return new Point(date, value, marker, null, null);
        }
    }

    /** A line series: its legend name, marker shape, colour and points. */
    record Series(String name, Shape shape, PdfTokens.Colour colour, List<Point> points) {

        Series {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(shape, "shape");
            Objects.requireNonNull(colour, "colour");
            points = List.copyOf(points);
        }
    }

    /** What a chart block draws. */
    sealed interface Spec permits Line, Bars, TextOnly {}

    /**
     * The line primitive.
     *
     * @param band whether the first series' interval is drawn as a band
     */
    record Line(Bucket bucket, Scale scale, String xTitle, String yTitle, List<Series> series, boolean band)
            implements Spec {

        Line {
            Objects.requireNonNull(bucket, "bucket");
            Objects.requireNonNull(scale, "scale");
            Objects.requireNonNull(xTitle, "xTitle");
            Objects.requireNonNull(yTitle, "yTitle");
            series = List.copyOf(series);
            if (series.isEmpty() || series.size() > 2) {
                throw new IllegalArgumentException("A line chart has one or two series");
            }
            int size = series.getFirst().points().size();
            for (Series one : series) {
                if (one.points().size() != size) {
                    throw new IllegalArgumentException("The series of a line chart have the same categories");
                }
                for (int index = 0; index < size; index++) {
                    if (!one.points()
                            .get(index)
                            .date()
                            .equals(series.getFirst().points().get(index).date())) {
                        throw new IllegalArgumentException("The series of a line chart have the same categories");
                    }
                }
            }
        }

        List<LocalDate> dates() {
            return series.getFirst().points().stream().map(Point::date).toList();
        }
    }

    /** A bar series: its legend name and colour. */
    record BarSeries(String name, PdfTokens.Colour colour) {

        BarSeries {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(colour, "colour");
        }
    }

    /**
     * One category of bars.
     *
     * @param category its axis label
     * @param values one count per series
     * @param label the text above it, or null
     * @param labelFigure whether the label is a figure (digits in fixed-width cells)
     */
    record Bar(String category, List<Long> values, String label, boolean labelFigure) {

        Bar {
            Objects.requireNonNull(category, "category");
            values = List.copyOf(values);
        }
    }

    /** The bars primitive. */
    record Bars(String xTitle, String yTitle, List<BarSeries> series, List<Bar> bars) implements Spec {

        Bars {
            Objects.requireNonNull(xTitle, "xTitle");
            Objects.requireNonNull(yTitle, "yTitle");
            series = List.copyOf(series);
            bars = List.copyOf(bars);
            if (series.isEmpty() || series.size() > 2) {
                throw new IllegalArgumentException("A bar chart has one or two series");
            }
            for (Bar bar : bars) {
                if (bar.values().size() != series.size()) {
                    throw new IllegalArgumentException("A bar has one value per series");
                }
            }
        }
    }

    /** No plot: the lines the dashboard shows instead of a chart (no data, or no whole week to draw). */
    record TextOnly(List<String> lines) implements Spec {

        TextOnly {
            lines = List.copyOf(lines);
        }
    }

    /**
     * A chart of the summary.
     *
     * @param title its title (one line)
     * @param period the period under the title
     * @param notes its notes, in order, printed under the charts at the full width (at most two lines)
     * @param spec what it draws
     */
    record Chart(String title, String period, List<String> notes, Spec spec) {

        Chart {
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(period, "period");
            notes = List.copyOf(notes);
            Objects.requireNonNull(spec, "spec");
        }
    }

    // ---------------------------------------------------------------- the geometry

    /** A position in page coordinates. */
    record XY(float x, float y) {}

    /** Something painted, in painting order. */
    sealed interface Primitive permits Stroke, Area, Rect, Mark {}

    /** A polyline. */
    record Stroke(PdfTokens.Colour colour, float width, List<XY> points) implements Primitive {

        Stroke {
            points = List.copyOf(points);
        }
    }

    /** A filled polygon (the band). */
    record Area(PdfTokens.Colour colour, List<XY> points) implements Primitive {

        Area {
            points = List.copyOf(points);
        }
    }

    /** A filled rectangle (a bar, a legend square). */
    record Rect(PdfTokens.Colour colour, Box box) implements Primitive {}

    /** A marker: filled, or stroked only when hollow. */
    record Mark(Shape shape, PdfTokens.Colour colour, boolean hollow, XY centre) implements Primitive {}

    /**
     * A string of the chart, placed: {@link SummaryPdfWriter} draws it and checks it against its cell.
     *
     * @param vertical set upwards from ({@code x}, {@code baseline}): {@code x} is then the baseline's position across
     *     and {@code baseline} where the text starts
     */
    record Label(
            String text,
            Face face,
            float size,
            Tone tone,
            boolean figure,
            float x,
            float baseline,
            boolean vertical,
            Box cell) {}

    /** A tick label of an axis: its text and where on the axis it sits. */
    record Tick(String label, float at) {}

    /**
     * A plotted point, for the tests: its series, date, value, marker, position (null for a gap) and whether it has no
     * valued neighbour (a marker with no line).
     */
    record Plotted(int series, LocalDate date, Double value, Marker marker, XY at, boolean isolated) {}

    /**
     * A laid-out chart.
     *
     * @param plot the plot area (null for a text-only chart)
     * @param yTicks the value axis' ticks, bottom up
     * @param xTicks the category axis' labelled ticks (after thinning)
     * @param primitives the shapes, in painting order
     * @param labels every string
     * @param plotted every point of a line chart, by series then date
     * @param empty whether nothing was plotted ({@link SummaryTexts#NO_DATA_NOTE} is stated)
     */
    record Geometry(
            Box plot,
            List<Tick> yTicks,
            List<Tick> xTicks,
            List<Primitive> primitives,
            List<Label> labels,
            List<Plotted> plotted,
            boolean empty) {}

    // ---------------------------------------------------------------- laying out

    /**
     * Lays a chart out in its block, {@value #HEIGHT} pt tall.
     *
     * @param chart the chart
     * @param block the block
     * @param fonts the fonts' measurements
     * @param digitCells whether figures are drawn in fixed-width digit cells
     * @throws IllegalStateException when the title takes more than one line or a string does not fit
     */
    static Geometry layout(Chart chart, Box block, PdfFonts fonts, boolean digitCells) {
        return new Builder(chart, block, fonts, digitCells).build();
    }

    /** The value axis: its top and its ticks. */
    record Axis(double max, List<Double> ticks, int decimals) {}

    /**
     * The value axis for a largest value: from 0 to a round top with at most four steps (1, 2 or 5 times a power of
     * ten); rates always 0 to 1 in quarters. Every step is exact at the precision its labels print, so each tick label
     * reads back as its tick and no two are the same: counts step by whole numbers (at least 1); hours print one
     * decimal, the precision of a turnaround everywhere else (TAT hours 1 dp), so they step by at least 0.1 hour and by
     * whole tenths below one hour (0.1, 0.2, 0.5), and also by 2.5 from one hour up (2.5, 25, ...).
     */
    static Axis axis(Scale scale, double largest) {
        if (scale == Scale.PERCENT) {
            return new Axis(1, List.of(0.0, 0.25, 0.5, 0.75, 1.0), 0);
        }
        double top = Math.max(largest, 0);
        double step;
        if (top == 0) {
            step = 1;
        } else {
            double raw = top / 4;
            double magnitude = Math.pow(10, Math.floor(Math.log10(raw)));
            double norm = raw / magnitude;
            double nice;
            if (norm <= 1) {
                nice = 1;
            } else if (norm <= 2) {
                nice = 2;
            } else if (norm <= 2.5 && scale == Scale.HOURS && magnitude >= 1) {
                // 2.5 hours and up only: 0.25 would need a second decimal.
                nice = 2.5;
            } else if (norm <= 5) {
                nice = 5;
            } else {
                nice = 10;
            }
            step = nice * magnitude;
            if (scale == Scale.COUNT) {
                step = Math.max(1, Math.round(step));
            }
        }
        // The step in the smallest unit the labels print (a whole count, a tenth of an hour), at least one of them; a
        // tick is a whole number of those units, so it is the double nearest its printed value (3 tenths is 0.3, not
        // 3 x 0.1 = 0.30000000000000004).
        long perWhole = scale == Scale.HOURS ? HOURS_TENTHS : 1;
        long units = Math.max(1, Math.round(step * perWhole));
        long steps = Math.max(1, (long) Math.ceil(top * perWhole / units - 1e-9));
        List<Double> ticks = new ArrayList<>();
        for (long index = 0; index <= steps; index++) {
            ticks.add((double) (index * units) / perWhole);
        }
        int decimals = units % perWhole != 0 ? 1 : 0;
        return new Axis(ticks.getLast(), ticks, decimals);
    }

    /** A value axis tick's text: "1,284", "2.5", "75" (rates in percent, the axis title carries "%"). */
    static String tickText(Scale scale, double value, int decimals) {
        return switch (scale) {
            case COUNT -> NumberText.count(Math.round(value));
            case PERCENT -> NumberText.number(value * 100, 0);
            case HOURS -> NumberText.number(value, decimals);
        };
    }

    /**
     * The category labels of a line chart: "24 Aug", with the year on the first label shown and on the first shown in
     * each new year when the dates span two years.
     */
    static List<String> dateLabels(List<LocalDate> dates, List<Integer> shown) {
        boolean years = !dates.isEmpty()
                && dates.getFirst().getYear() != dates.getLast().getYear();
        List<String> labels = new ArrayList<>();
        Integer previousYear = null;
        for (int index : shown) {
            LocalDate date = dates.get(index);
            boolean withYear = years && (previousYear == null || previousYear != date.getYear());
            labels.add(withYear ? NumberText.date(date) : NumberText.dayMonth(date));
            previousYear = date.getYear();
        }
        return labels;
    }

    private static final class Builder {

        private final Chart chart;
        private final Box block;
        private final PdfFonts.Metrics regular;
        private final PdfFonts.Metrics semibold;
        private final boolean digitCells;
        private final List<Primitive> primitives = new ArrayList<>();
        private final List<Label> labels = new ArrayList<>();
        private final List<Plotted> plotted = new ArrayList<>();
        private final List<Tick> yTicks = new ArrayList<>();
        private final List<Tick> xTicks = new ArrayList<>();

        Builder(Chart chart, Box block, PdfFonts fonts, boolean digitCells) {
            this.chart = chart;
            this.block = block;
            this.regular = fonts.metrics(Face.REGULAR);
            this.semibold = fonts.metrics(Face.SEMIBOLD);
            this.digitCells = digitCells;
        }

        float width(String text, float size, boolean figure) {
            PdfText.require(text, regular);
            return figure && digitCells ? regular.tabularWidth(text, size) : regular.width(text, size);
        }

        Geometry build() {
            if (block.top() - block.bottom() < HEIGHT - 0.01f) {
                throw new IllegalStateException(DOES_NOT_FIT);
            }
            float top = block.top();
            // The title, one line.
            PdfText.require(chart.title(), semibold);
            if (semibold.width(chart.title(), TITLE_SIZE) > block.right() - block.left()) {
                throw new IllegalStateException(TITLE_TOO_LONG);
            }
            labels.add(new Label(
                    chart.title(),
                    Face.SEMIBOLD,
                    TITLE_SIZE,
                    Tone.TEXT,
                    false,
                    block.left(),
                    top - semibold.ascent(TITLE_SIZE),
                    false,
                    block));
            // The period, muted, with the legend on its right.
            float periodTop = top - TITLE_ROW;
            float periodBaseline = periodTop - regular.ascent(PdfTokens.SMALL);
            labels.add(new Label(
                    chart.period(),
                    Face.REGULAR,
                    PdfTokens.SMALL,
                    Tone.MUTED,
                    false,
                    block.left(),
                    periodBaseline,
                    false,
                    block));
            float periodRight = block.left() + width(chart.period(), PdfTokens.SMALL, false);
            float plotTop = periodTop - PERIOD_ROW - TICK_GAP;
            // From the bottom: the category axis title, then the tick labels.
            float xTitleBaseline = block.bottom() + regular.descent(PdfTokens.SMALL);
            float tickRow = regular.ascent(TICK_SIZE) + regular.descent(TICK_SIZE);
            float plotBottom = xTitleBaseline + regular.ascent(PdfTokens.SMALL) + 1 + tickRow + TICK_GAP;
            if (plotTop - plotBottom < MIN_PLOT) {
                throw new IllegalStateException(DOES_NOT_FIT);
            }
            return switch (chart.spec()) {
                case Line line -> {
                    legend(line.series().size() > 1 ? lineLegend(line) : List.of(), periodBaseline, periodRight);
                    yield line(line, plotBottom, plotTop, xTitleBaseline);
                }
                case Bars bars -> {
                    legend(bars.series().size() > 1 ? barLegend(bars) : List.of(), periodBaseline, periodRight);
                    yield bars(bars, plotBottom, plotTop, xTitleBaseline);
                }
                case TextOnly text -> textOnly(text, plotTop);
            };
        }

        // ---- legend

        private record LegendItem(String name, PdfTokens.Colour colour, Shape shape) {}

        private List<LegendItem> lineLegend(Line line) {
            return line.series().stream()
                    .map(series -> new LegendItem(series.name(), series.colour(), series.shape()))
                    .toList();
        }

        private List<LegendItem> barLegend(Bars bars) {
            return bars.series().stream()
                    .map(series -> new LegendItem(series.name(), series.colour(), null))
                    .toList();
        }

        /** The legend, right-aligned on the period's row; refused when it would reach the period. */
        private void legend(List<LegendItem> items, float baseline, float periodRight) {
            if (items.isEmpty()) {
                return;
            }
            float total = 0;
            for (int index = 0; index < items.size(); index++) {
                total += (index > 0 ? LEGEND_GAP : 0)
                        + LEGEND_SYMBOL
                        + 2
                        + width(items.get(index).name(), PdfTokens.SMALL, false);
            }
            float x = block.right() - total;
            if (x < periodRight + LEGEND_GAP) {
                throw new IllegalStateException(DOES_NOT_FIT);
            }
            float middle = baseline + (regular.ascent(PdfTokens.SMALL) - regular.descent(PdfTokens.SMALL)) / 2 - 1;
            for (int index = 0; index < items.size(); index++) {
                LegendItem item = items.get(index);
                if (index > 0) {
                    x += LEGEND_GAP;
                }
                if (item.shape() == null) {
                    float half = LEGEND_SYMBOL / 2;
                    primitives.add(
                            new Rect(item.colour(), new Box(x, middle - half, x + LEGEND_SYMBOL, middle + half)));
                } else {
                    primitives.add(new Stroke(
                            item.colour(), LINE_WIDTH, List.of(new XY(x, middle), new XY(x + LEGEND_SYMBOL, middle))));
                    primitives.add(new Mark(item.shape(), item.colour(), false, new XY(x + LEGEND_SYMBOL / 2, middle)));
                }
                x += LEGEND_SYMBOL + 2;
                labels.add(new Label(
                        item.name(), Face.REGULAR, PdfTokens.SMALL, Tone.TEXT, false, x, baseline, false, block));
                x += width(item.name(), PdfTokens.SMALL, false);
            }
        }

        // ---- axes

        /** The value axis title (vertical), its tick labels and grid lines; returns the plot's left edge. */
        private float valueAxis(String title, Scale scale, Axis axis, float plotBottom, float plotTop) {
            float titleHeight = regular.ascent(PdfTokens.SMALL) + regular.descent(PdfTokens.SMALL);
            float titleWidth = width(title, PdfTokens.SMALL, false);
            float middle = (plotBottom + plotTop) / 2;
            Box titleCell = new Box(block.left(), plotBottom, block.left() + titleHeight, plotTop);
            labels.add(new Label(
                    title,
                    Face.REGULAR,
                    PdfTokens.SMALL,
                    Tone.MUTED,
                    false,
                    block.left() + regular.ascent(PdfTokens.SMALL),
                    middle - titleWidth / 2,
                    true,
                    titleCell));
            List<String> texts = new ArrayList<>();
            float widest = 0;
            for (double value : axis.ticks()) {
                String text = tickText(scale, value, axis.decimals());
                texts.add(text);
                widest = Math.max(widest, width(text, TICK_SIZE, true));
            }
            float labelsLeft = block.left() + titleHeight + COLUMN_GAP;
            float labelsRight = labelsLeft + widest;
            float plotLeft = labelsRight + COLUMN_GAP;
            float plotHeight = plotTop - plotBottom;
            float centre = (regular.ascent(TICK_SIZE) - regular.descent(TICK_SIZE)) / 2;
            Box cell = new Box(labelsLeft, block.bottom(), labelsRight, block.top());
            for (int index = 0; index < axis.ticks().size(); index++) {
                float y = (float) (plotBottom + axis.ticks().get(index) / axis.max() * plotHeight);
                String text = texts.get(index);
                labels.add(new Label(
                        text,
                        Face.REGULAR,
                        TICK_SIZE,
                        Tone.MUTED,
                        true,
                        labelsRight - width(text, TICK_SIZE, true),
                        y - centre,
                        false,
                        cell));
                yTicks.add(new Tick(text, y));
                if (index > 0) {
                    primitives.add(new Stroke(
                            PdfTokens.GRID, GRID_WIDTH, List.of(new XY(plotLeft, y), new XY(block.right(), y))));
                }
            }
            return plotLeft;
        }

        /** The category axis: the axis line, thinned tick labels with their marks, and the title centred. */
        private void categoryAxis(
                IntFunction<List<String>> labelsOf,
                int count,
                float plotLeft,
                float plotRight,
                float plotBottom,
                String title,
                float titleBaseline) {
            float step = (plotRight - plotLeft) / Math.max(1, count);
            float baseline = plotBottom - TICK_GAP - regular.ascent(TICK_SIZE);
            for (int every = 1; every <= Math.max(1, count); every++) {
                List<Integer> shown = new ArrayList<>();
                for (int index = 0; index < count; index += every) {
                    shown.add(index);
                }
                List<String> texts = labelsOf.apply(every);
                List<float[]> spans = new ArrayList<>();
                boolean fits = true;
                for (int position = 0; position < shown.size(); position++) {
                    float centre = plotLeft + (shown.get(position) + 0.5f) * step;
                    float textWidth = width(texts.get(position), TICK_SIZE, false);
                    float left = Math.max(block.left(), Math.min(centre - textWidth / 2, block.right() - textWidth));
                    if (!spans.isEmpty() && left < spans.getLast()[1] + LABEL_GAP) {
                        fits = false;
                        break;
                    }
                    spans.add(new float[] {left, left + textWidth, centre});
                }
                if (!fits) {
                    continue;
                }
                for (int position = 0; position < shown.size(); position++) {
                    float[] span = spans.get(position);
                    labels.add(new Label(
                            texts.get(position),
                            Face.REGULAR,
                            TICK_SIZE,
                            Tone.MUTED,
                            false,
                            span[0],
                            baseline,
                            false,
                            block));
                    xTicks.add(new Tick(texts.get(position), span[2]));
                    primitives.add(new Stroke(
                            PdfTokens.BORDER,
                            AXIS_WIDTH,
                            List.of(new XY(span[2], plotBottom), new XY(span[2], plotBottom - TICK_MARK))));
                }
                break;
            }
            primitives.add(new Stroke(
                    PdfTokens.BORDER,
                    AXIS_WIDTH,
                    List.of(new XY(plotLeft, plotBottom), new XY(plotRight, plotBottom))));
            float titleWidth = width(title, PdfTokens.SMALL, false);
            float titleLeft = Math.max(block.left(), (plotLeft + plotRight) / 2 - titleWidth / 2);
            labels.add(new Label(
                    title, Face.REGULAR, PdfTokens.SMALL, Tone.MUTED, false, titleLeft, titleBaseline, false, block));
        }

        // ---- the line primitive

        private Geometry line(Line line, float plotBottom, float plotTop, float xTitleBaseline) {
            double largest = 0;
            boolean anyValue = false;
            for (Series series : line.series()) {
                for (Point point : series.points()) {
                    if (point.value() != null) {
                        anyValue = true;
                        largest = Math.max(largest, point.value());
                    }
                }
            }
            Axis axis = axis(line.scale(), largest);
            // Grid lines and band come first, under everything.
            float plotLeft = valueAxis(line.yTitle(), line.scale(), axis, plotBottom, plotTop);
            float plotRight = block.right();
            List<LocalDate> dates = line.dates();
            int count = dates.size();
            float step = (plotRight - plotLeft) / Math.max(1, count);
            float height = plotTop - plotBottom;
            double max = axis.max();
            java.util.function.DoubleUnaryOperator yOf = value -> plotBottom + Math.min(value, max) / max * height;

            if (line.band() && anyValue) {
                List<Point> points = line.series().getFirst().points();
                List<Integer> run = new ArrayList<>();
                for (int index = 0; index <= count; index++) {
                    boolean banded = index < count && banded(points.get(index), line.scale());
                    if (banded) {
                        run.add(index);
                    }
                    if (!banded || index == count) {
                        if (run.size() >= 2) {
                            List<XY> polygon = new ArrayList<>();
                            for (int at : run) {
                                polygon.add(new XY(plotLeft + (at + 0.5f) * step, (float)
                                        yOf.applyAsDouble(clip(points.get(at).upper()))));
                            }
                            for (int position = run.size() - 1; position >= 0; position--) {
                                int at = run.get(position);
                                polygon.add(new XY(plotLeft + (at + 0.5f) * step, (float)
                                        yOf.applyAsDouble(clip(points.get(at).lower()))));
                            }
                            primitives.add(new Area(PdfTokens.CHART_1_BAND, polygon));
                        }
                        run.clear();
                    }
                }
            }
            categoryAxis(
                    every -> {
                        List<Integer> shown = new ArrayList<>();
                        for (int index = 0; index < count; index += every) {
                            shown.add(index);
                        }
                        return dateLabels(dates, shown);
                    },
                    count,
                    plotLeft,
                    plotRight,
                    plotBottom,
                    line.xTitle(),
                    xTitleBaseline);
            Box plot = new Box(plotLeft, plotBottom, plotRight, plotTop);
            if (!anyValue) {
                statement(plot);
                return geometry(plot, true);
            }
            List<Mark> marks = new ArrayList<>();
            for (int seriesIndex = 0; seriesIndex < line.series().size(); seriesIndex++) {
                Series series = line.series().get(seriesIndex);
                List<Point> points = series.points();
                for (int index = 0; index < count; index++) {
                    Point point = points.get(index);
                    if (point.value() == null) {
                        plotted.add(new Plotted(seriesIndex, point.date(), null, Marker.GAP, null, false));
                        continue;
                    }
                    XY at = new XY(plotLeft + (index + 0.5f) * step, (float) yOf.applyAsDouble(point.value()));
                    boolean before = index > 0 && points.get(index - 1).value() != null;
                    boolean after = index + 1 < count && points.get(index + 1).value() != null;
                    plotted.add(new Plotted(
                            seriesIndex, point.date(), point.value(), point.marker(), at, !before && !after));
                    marks.add(new Mark(series.shape(), series.colour(), point.marker() == Marker.HOLLOW, at));
                    if (after) {
                        Point next = points.get(index + 1);
                        XY to = new XY(plotLeft + (index + 1.5f) * step, (float) yOf.applyAsDouble(next.value()));
                        primitives.add(new Stroke(
                                series.colour(),
                                LINE_WIDTH,
                                List.of(
                                        point.marker() == Marker.HOLLOW ? towards(at, to) : at,
                                        next.marker() == Marker.HOLLOW ? towards(to, at) : to)));
                    }
                }
            }
            primitives.addAll(marks);
            return geometry(plot, false);
        }

        private static boolean banded(Point point, Scale scale) {
            return scale == Scale.PERCENT && point.value() != null && point.lower() != null && point.upper() != null;
        }

        private static double clip(double proportion) {
            return Math.max(0, Math.min(1, proportion));
        }

        /** {@code from} moved towards {@code to} by a marker's radius: a line stops at a hollow marker's edge. */
        private static XY towards(XY from, XY to) {
            float dx = to.x() - from.x();
            float dy = to.y() - from.y();
            float length = (float) Math.hypot(dx, dy);
            if (length <= MARKER_RADIUS) {
                return from;
            }
            return new XY(from.x() + dx / length * MARKER_RADIUS, from.y() + dy / length * MARKER_RADIUS);
        }

        private void statement(Box plot) {
            String text = SummaryTexts.NO_DATA_NOTE;
            float textWidth = width(text, PdfTokens.SMALL, false);
            labels.add(new Label(
                    text,
                    Face.REGULAR,
                    PdfTokens.SMALL,
                    Tone.MUTED,
                    false,
                    (plot.left() + plot.right()) / 2 - textWidth / 2,
                    (plot.bottom() + plot.top()) / 2,
                    false,
                    plot));
        }

        // ---- the bars primitive

        private Geometry bars(Bars bars, float plotBottom, float plotTop, float xTitleBaseline) {
            double largest = 0;
            boolean anyLabel = false;
            for (Bar bar : bars.bars()) {
                for (long value : bar.values()) {
                    largest = Math.max(largest, value);
                }
                anyLabel |= bar.label() != null;
            }
            Axis axis = axis(Scale.COUNT, anyLabel ? largest * LABEL_HEADROOM : largest);
            float plotLeft = valueAxis(bars.yTitle(), Scale.COUNT, axis, plotBottom, plotTop);
            float plotRight = block.right();
            int count = bars.bars().size();
            float step = (plotRight - plotLeft) / Math.max(1, count);
            float group = Math.min(step * BAR_GROUP, BAR_GROUP_MAX);
            float barWidth = group / bars.series().size();
            float height = plotTop - plotBottom;
            Box plot = new Box(plotLeft, plotBottom, plotRight, plotTop);
            for (int index = 0; index < count; index++) {
                Bar bar = bars.bars().get(index);
                float centre = plotLeft + (index + 0.5f) * step;
                float left = centre - group / 2;
                float tallest = plotBottom;
                for (int series = 0; series < bars.series().size(); series++) {
                    long value = bar.values().get(series);
                    float top = (float) (plotBottom + value / axis.max() * height);
                    tallest = Math.max(tallest, top);
                    if (value > 0) {
                        primitives.add(new Rect(
                                bars.series().get(series).colour(),
                                new Box(left + series * barWidth, plotBottom, left + (series + 1) * barWidth, top)));
                    }
                }
                if (bar.label() != null) {
                    float textWidth = width(bar.label(), TICK_SIZE, bar.labelFigure());
                    labels.add(new Label(
                            bar.label(),
                            Face.REGULAR,
                            TICK_SIZE,
                            Tone.TEXT,
                            bar.labelFigure(),
                            centre - textWidth / 2,
                            tallest + 2 + regular.descent(TICK_SIZE),
                            false,
                            new Box(plotLeft + index * step, plotBottom, plotLeft + (index + 1) * step, plotTop)));
                }
            }
            categoryAxis(
                    every -> {
                        List<String> shown = new ArrayList<>();
                        for (int index = 0; index < count; index += every) {
                            shown.add(bars.bars().get(index).category());
                        }
                        return shown;
                    },
                    count,
                    plotLeft,
                    plotRight,
                    plotBottom,
                    bars.xTitle(),
                    xTitleBaseline);
            return geometry(plot, count == 0);
        }

        // ---- text only

        private Geometry textOnly(TextOnly text, float top) {
            float baseline = top - regular.ascent(PdfTokens.SMALL);
            float room = block.right() - block.left();
            for (String paragraph : text.lines()) {
                for (String line : wrap(paragraph, room)) {
                    if (baseline - regular.descent(PdfTokens.SMALL) < block.bottom()) {
                        throw new IllegalStateException(DOES_NOT_FIT);
                    }
                    labels.add(new Label(
                            line,
                            Face.REGULAR,
                            PdfTokens.SMALL,
                            Tone.TEXT,
                            false,
                            block.left(),
                            baseline,
                            false,
                            block));
                    baseline -= 10;
                }
                baseline -= 2;
            }
            return geometry(null, false);
        }

        /** Greedy wrapping at spaces; a word wider than the room is refused. */
        private List<String> wrap(String text, float room) {
            List<String> lines = new ArrayList<>();
            String line = "";
            for (String word : text.split(" ")) {
                String candidate = line.isEmpty() ? word : line + " " + word;
                if (!line.isEmpty() && width(candidate, PdfTokens.SMALL, false) > room) {
                    lines.add(line);
                    line = word;
                } else {
                    line = candidate;
                }
                if (width(line, PdfTokens.SMALL, false) > room) {
                    throw new IllegalStateException(SummaryPdfWriter.WIDER_THAN_ITS_CELL);
                }
            }
            lines.add(line);
            return lines;
        }

        private Geometry geometry(Box plot, boolean empty) {
            return new Geometry(
                    plot,
                    List.copyOf(yTicks),
                    List.copyOf(xTicks),
                    List.copyOf(primitives),
                    List.copyOf(labels),
                    List.copyOf(plotted),
                    empty);
        }
    }
}
