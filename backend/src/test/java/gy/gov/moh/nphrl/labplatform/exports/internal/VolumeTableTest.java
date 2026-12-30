package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The volume table follows the dashboard's construction (plan S3.10, decision 4; rows U1-5 and U1-8): every
 * {@code volume} case of the shared case file gives its rows and its four kept note kinds in {@link VolumeTable}, and
 * the short Days texts are the pinned ones.
 */
class VolumeTableTest {

    @Test
    void everyVolumeCaseGivesTheDashboardsRowsAndNotes() {
        List<JsonNode> cases = SummaryCases.cases("volume");
        SoftAssertions softly = new SoftAssertions();
        int ran = 0;
        for (JsonNode entry : cases) {
            String id = SummaryCases.id(entry);
            VolumeTable table = table(entry);
            JsonNode expected = entry.get("expected");
            SummaryCases.assertFields(expected, SummaryCases.VOLUME_FIELDS, id + ": expected");
            expected.get("rows")
                    .forEach(row -> SummaryCases.assertFields(row, SummaryCases.VOLUME_ROW_FIELDS, id + ": a row"));
            expected.get("notes")
                    .forEach(note -> SummaryCases.assertFields(note, SummaryCases.VOLUME_NOTE_FIELDS, id + ": a note"));
            List<String> rows = new ArrayList<>();
            table.rows()
                    .forEach(row ->
                            rows.add(row(row.first(), row.last(), row.kind().name(), row.knownDays(), row.count())));
            List<String> expectedRows = new ArrayList<>();
            expected.get("rows")
                    .forEach(row -> expectedRows.add(row(
                            SummaryCases.date(row, "first"),
                            SummaryCases.date(row, "last"),
                            SummaryCases.text(row, "kind"),
                            SummaryCases.lng(row, "knownDays").intValue(),
                            SummaryCases.lng(row, "count"))));
            softly.assertThat(rows).as("%s: rows", id).isEqualTo(expectedRows);
            List<String> notes = new ArrayList<>();
            table.notes().forEach(note -> notes.add(note.kind().name() + ": " + note.text()));
            List<String> expectedNotes = new ArrayList<>();
            expected.get("notes")
                    .forEach(note -> expectedNotes.add(
                            SummaryCases.text(note, "kind") + ": " + SummaryCases.text(note, "text")));
            softly.assertThat(notes).as("%s: notes", id).isEqualTo(expectedNotes);
            ran++;
        }
        softly.assertAll();
        assertThat(ran).as("volume cases run").isEqualTo(cases.size());
        assertThat(cases).hasSize(SummaryCases.PLANNED_COUNTS.get("volume"));
    }

    @Test
    void theShortDaysTextsArePinnedPerKind() {
        VolumeTable year = table(entry("volume-year-data-starts-wednesday"));
        assertThat(year.daily()).isFalse();
        assertThat(SummaryTexts.daysText(year.rows().get(0))).isEqualTo("before data");
        assertThat(SummaryTexts.countCell(year.rows().get(0).count())).isEqualTo("\u2013");
        VolumeTable.Row start = year.rows().get(21);
        assertThat(start.kind()).isEqualTo(VolumeTable.Kind.HOLLOW);
        assertThat(SummaryTexts.daysText(start)).isEqualTo("5/7");
        assertThat(SummaryTexts.daysText(year.rows().get(22))).isEmpty();
        assertThat(SummaryTexts.daysText(year.rows().getLast())).isEqualTo("so far, 3/7");
        assertThat(SummaryTexts.daysText(table(entry("volume-custom-weekly-crossing-data-start"))
                        .rows()
                        .getLast()))
                .isEqualTo("3/7");

        VolumeTable week = table(entry("volume-7d-ending-wednesday-today"));
        assertThat(week.daily()).isTrue();
        assertThat(SummaryTexts.daysText(week.rows().get(0))).isEmpty();
        assertThat(SummaryTexts.daysText(week.rows().getLast())).isEqualTo("so far");

        VolumeTable ninety = table(entry("volume-90d-ending-sunday-today"));
        assertThat(SummaryTexts.countCell(ninety.rows().get(1).count())).isEqualTo("7,000");
        assertThat(SummaryTexts.daysText(ninety.rows().getLast())).isEqualTo("so far, 7/7");
        assertThat(SummaryTexts.KEY_LINE)
                .isEqualTo("Days: 3/7 is a week counted on 3 of its 7 days; so far includes today;"
                        + " before data is before the data starts.");
    }

    @Test
    void withoutChartsOnlyTheDataStartsAndNoDataNotesArePrinted() {
        VolumeTable year = table(entry("volume-year-data-starts-wednesday"));
        assertThat(year.notes())
                .extracting(VolumeTable.Note::kind)
                .containsExactly(VolumeTable.NoteKind.HOLLOW, VolumeTable.NoteKind.DATA_STARTS);
        assertThat(year.notesWithoutCharts())
                .extracting(VolumeTable.Note::text)
                .containsExactly("Data starts 27 May 2026.");

        VolumeTable crossing = table(entry("volume-custom-daily-crossing-data-start"));
        assertThat(crossing.notesWithoutCharts())
                .extracting(VolumeTable.Note::text)
                .containsExactly("Data starts 27 May 2026.");

        VolumeTable today = table(entry("volume-7d-ending-wednesday-today"));
        assertThat(today.notes()).extracting(VolumeTable.Note::kind).containsExactly(VolumeTable.NoteKind.TODAY);
        assertThat(today.notesWithoutCharts()).isEmpty();

        assertThat(table(entry("volume-daily-before-data")).notesWithoutCharts())
                .extracting(VolumeTable.Note::text)
                .containsExactly("No data in this range.");

        // Across every case: never a note about a chart marker.
        for (JsonNode entry : SummaryCases.cases("volume")) {
            assertThat(table(entry).notesWithoutCharts())
                    .as(SummaryCases.id(entry))
                    .extracting(VolumeTable.Note::kind)
                    .doesNotContain(VolumeTable.NoteKind.HOLLOW, VolumeTable.NoteKind.TODAY);
        }
    }

    @Test
    void aRangeEndingBeforeTodayEndsWithAWholeWeek() {
        VolumeTable past = table(entry("volume-weekly-ending-past-sunday"));
        assertThat(past.rows().getLast().kind()).isEqualTo(VolumeTable.Kind.WHOLE);
        assertThat(SummaryTexts.daysText(past.rows().getLast())).isEmpty();
        assertThat(past.notes()).isEmpty();
    }

    @Test
    void thirtyOneDaysAreDailyAndThirtyTwoWeekly() {
        assertThat(table(entry("volume-31d-ending-sunday-today")).daily()).isTrue();
        assertThat(table(entry("volume-32d-weekly")).daily()).isFalse();
    }

    @Test
    void withNoStoredResultTheZerosAreCountsAndOnlyAPeriodBeforeTheDataHasNone() {
        VolumeTable none = table(entry("volume-daily-datafrom-null"));
        assertThat(none.rows()).allSatisfy(row -> assertThat(row.count()).isZero());
        assertThat(none.notes()).extracting(VolumeTable.Note::kind).containsExactly(VolumeTable.NoteKind.TODAY);
        VolumeTable before = table(entry("volume-weekly-before-data"));
        assertThat(before.rows()).allSatisfy(row -> assertThat(row.count()).isNull());
        assertThat(before.notes()).extracting(VolumeTable.Note::text).containsExactly("No data in this range.");
    }

    @Test
    void theSeriesMustCoverEveryDayOfThePeriod() {
        LocalDate from = LocalDate.of(2026, 11, 16);
        DashboardSummaries.Range range = new DashboardSummaries.Range(from, from.plusDays(2), 3);
        DashboardSummaries.Volume gap = new DashboardSummaries.Volume(
                null,
                from,
                List.of(new DashboardSummaries.Day(from, 1), new DashboardSummaries.Day(from.plusDays(2), 1)));
        assertThatThrownBy(() -> VolumeTable.of(range, gap, from)).isInstanceOf(IllegalArgumentException.class);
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

    private static String row(LocalDate first, LocalDate last, String kind, int knownDays, Long count) {
        return first + ".." + last + " " + kind + " known " + knownDays + " count " + count;
    }
}
