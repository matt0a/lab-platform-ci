package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The tests-completed table of the PDF summary (plan S3.10, decision 4), built from the daily {@code results.volume}
 * and {@code dataFrom} exactly as the dashboard's {@code volumeChart.ts} builds its table, so both say the same for every
 * range ({@code VolumeTableTest} runs the shared case file's volume cases):
 *
 * <ul>
 *   <li>Up to 31 days, one row per day; beyond, one row per Monday week covering the range, cut to it.
 *   <li>A day before {@code dataFrom}, and a week whose last day is before it, has no count ({@code BEFORE_DATA}),
 *       never a 0. The week the data starts in counts only its days from {@code dataFrom} on.
 *   <li>Today's day is "so far"; weekly, the week holding today and the part weeks at either end are marked with the
 *       days they count.
 *   <li>With {@code dataFrom} null (no stored result at all) the API's zero counts stay counts; only a range wholly
 *       before the data has no counts, and then "No data in this range." is its only note.
 * </ul>
 *
 * <p>The notes are the four kinds the dashboard's chart gives that a summary keeps, with the dashboard's own texts, in
 * the chart's order. "Today" is a parameter (a Guyana calendar day), never the system clock.
 *
 * <p><b>Which notes the PDF prints.</b> Without charts (U1), only the data-starts and the no-data notes are printed under
 * the table ({@link #notesWithoutCharts()}). The hollow-week and today notes speak of a marker that exists only on a
 * chart: they wait for the charts (U2), and until then the table's Days column ("3/7", "so far") says the same. With
 * the charts (U2), {@link SummaryCharts#volume} prints the hollow-week, today and data-starts notes under the chart, and
 * only "No data in this range." stays under the table.
 *
 * @param daily one row per day (31 days or fewer), else one per Monday week
 * @param rows every day or week of the range, in order
 * @param notes the kept notes, in the chart's order
 */
record VolumeTable(boolean daily, List<Row> rows, List<Note> notes) {

    /** Longest range shown by day. */
    static final int DAILY_MAX_DAYS = 31;

    VolumeTable {
        rows = List.copyOf(rows);
        notes = List.copyOf(notes);
    }

    /**
     * The notes the PDF without charts prints under the table, in order: "Data starts 27 May 2026." and "No data in this
     * range."; never the hollow-week or today note, which refer to a chart marker.
     */
    List<Note> notesWithoutCharts() {
        return notes.stream()
                .filter(note -> note.kind() == NoteKind.DATA_STARTS || note.kind() == NoteKind.NO_DATA)
                .toList();
    }

    /** What a row counts. */
    enum Kind {
        /** A past day (or a day of a range with no stored result at all). */
        DAY,
        /** Today, so far. */
        DAY_SO_FAR,
        /** A whole week that is over, every day counted. */
        WHOLE,
        /** A whole week that is over in which the data starts: only its days from then on are counted. */
        HOLLOW,
        /** A part week at either end of the range. */
        PART,
        /** The week holding today. */
        THIS_WEEK_SO_FAR,
        /** A day, or a week ending, before the data starts: no count. */
        BEFORE_DATA
    }

    /**
     * One day or week.
     *
     * @param first the day, or the week's first day inside the range
     * @param last the day, or the week's last day inside the range
     * @param kind what it counts
     * @param knownDays days counted: 1 for a day, 7 for a whole week, the days with data for the other weeks, 0 before
     *     the data
     * @param count the tests, or null before the data starts
     */
    record Row(LocalDate first, LocalDate last, Kind kind, int knownDays, Long count) {

        Row {
            Objects.requireNonNull(first, "first");
            Objects.requireNonNull(last, "last");
            Objects.requireNonNull(kind, "kind");
        }
    }

    /** The kinds of note a summary keeps from the volume chart. */
    enum NoteKind {
        /** A plotted week counted on fewer days than it has. */
        HOLLOW,
        /** Today's day is not over. */
        TODAY,
        /** The data starts inside the range. */
        DATA_STARTS,
        /** The range holds no data at all. */
        NO_DATA
    }

    /** A note with the dashboard's text. */
    record Note(NoteKind kind, String text) {}

    /**
     * The table for a period.
     *
     * @param range the period
     * @param volume the daily volume: exactly one day per day of the period, in order
     * @param today today in Guyana
     * @throws IllegalArgumentException when the days do not cover the period one by one
     */
    static VolumeTable of(DashboardSummaries.Range range, DashboardSummaries.Volume volume, LocalDate today) {
        Objects.requireNonNull(today, "today");
        LocalDate from = range.firstDay();
        LocalDate to = range.lastDay();
        Map<LocalDate, Long> counts = byDay(from, to, volume.days());
        LocalDate dataFrom = volume.dataFrom();
        boolean startsInside = dataFrom != null && from.isBefore(dataFrom) && !dataFrom.isAfter(to);
        return NumberText.inclusiveDays(from, to) <= DAILY_MAX_DAYS
                ? daily(counts, dataFrom, today, startsInside)
                : weekly(from, to, counts, dataFrom, today, startsInside);
    }

    private static Map<LocalDate, Long> byDay(LocalDate from, LocalDate to, List<DashboardSummaries.Day> days) {
        Map<LocalDate, Long> counts = new LinkedHashMap<>();
        LocalDate expected = from;
        for (DashboardSummaries.Day day : days) {
            if (!day.day().equals(expected) || day.day().isAfter(to)) {
                throw new IllegalArgumentException("The volume must have one day per day of the period, in order");
            }
            counts.put(day.day(), day.count());
            expected = expected.plusDays(1);
        }
        if (!expected.equals(to.plusDays(1))) {
            throw new IllegalArgumentException("The volume must have one day per day of the period, in order");
        }
        return counts;
    }

    private static VolumeTable daily(
            Map<LocalDate, Long> counts, LocalDate dataFrom, LocalDate today, boolean startsInside) {
        List<Row> rows = new ArrayList<>();
        counts.forEach((day, count) -> {
            if (dataFrom != null && day.isBefore(dataFrom)) {
                rows.add(new Row(day, day, Kind.BEFORE_DATA, 0, null));
            } else {
                rows.add(new Row(day, day, day.equals(today) ? Kind.DAY_SO_FAR : Kind.DAY, 1, count));
            }
        });
        List<Note> notes = new ArrayList<>();
        if (rows.stream().allMatch(row -> row.kind() == Kind.BEFORE_DATA)) {
            notes.add(new Note(NoteKind.NO_DATA, SummaryTexts.NO_DATA_NOTE));
        } else {
            if (rows.stream().anyMatch(row -> row.kind() == Kind.DAY_SO_FAR)) {
                notes.add(new Note(NoteKind.TODAY, SummaryTexts.todayNote(today)));
            }
            if (startsInside) {
                notes.add(new Note(NoteKind.DATA_STARTS, SummaryTexts.dataStartsNote(dataFrom)));
            }
        }
        return new VolumeTable(true, rows, notes);
    }

    private static VolumeTable weekly(
            LocalDate from,
            LocalDate to,
            Map<LocalDate, Long> counts,
            LocalDate dataFrom,
            LocalDate today,
            boolean startsInside) {
        // Days before the data starts are not data: a week counts only its days from dataFrom on.
        boolean fromData = dataFrom != null && dataFrom.isAfter(from);
        List<Row> rows = new ArrayList<>();
        boolean anyData = false;
        for (LocalDate monday = NumberText.mondayOf(from); !monday.isAfter(to); monday = monday.plusDays(7)) {
            LocalDate first = monday.isBefore(from) ? from : monday;
            LocalDate sunday = monday.plusDays(6);
            LocalDate last = sunday.isAfter(to) ? to : sunday;
            int days = (int) NumberText.inclusiveDays(first, last);
            int known = 0;
            long sum = 0;
            for (LocalDate day = first; !day.isAfter(last); day = day.plusDays(1)) {
                if (!fromData || !day.isBefore(dataFrom)) {
                    known++;
                    sum += counts.get(day);
                }
            }
            Long value = known == 0 ? null : sum;
            anyData |= value != null;
            boolean soFar = !today.isBefore(first) && !today.isAfter(last);
            Row row;
            if (dataFrom != null && last.isBefore(dataFrom)) {
                row = new Row(first, last, Kind.BEFORE_DATA, 0, null);
            } else if (days == 7 && !soFar) {
                row = value != null && known < days
                        ? new Row(first, last, Kind.HOLLOW, known, value)
                        : new Row(first, last, Kind.WHOLE, 7, value);
            } else {
                row = new Row(first, last, soFar ? Kind.THIS_WEEK_SO_FAR : Kind.PART, known, value);
            }
            rows.add(row);
        }
        List<Note> notes = new ArrayList<>();
        if (!anyData) {
            notes.add(new Note(NoteKind.NO_DATA, SummaryTexts.NO_DATA_NOTE));
        } else {
            if (rows.stream().anyMatch(row -> row.kind() == Kind.HOLLOW)) {
                notes.add(new Note(NoteKind.HOLLOW, SummaryTexts.WEEK_HOLLOW_NOTE));
            }
            if (startsInside) {
                notes.add(new Note(NoteKind.DATA_STARTS, SummaryTexts.dataStartsNote(dataFrom)));
            }
        }
        return new VolumeTable(false, rows, notes);
    }
}
