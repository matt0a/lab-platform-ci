package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Window;
import gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods.Period;
import gy.gov.moh.nphrl.labplatform.analytics.ResultSummary;
import gy.gov.moh.nphrl.labplatform.analytics.WilsonInterval;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.TestLabel;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The positivity lines of the export summary (S2.15, privacy review round 1): a retired test without rows in the file is
 * left out, a retired test with rows and every test offered now are written, and a positivity figure without a label
 * fails loudly instead of being skipped.
 */
class ExportSummaryPositivityTest {

    private static final UUID DENGUE_IGM = UUID.fromString("00000000-0000-7000-8000-000000000001");
    private static final UUID HIV_RAPID = UUID.fromString("00000000-0000-7000-8000-000000000002");
    private static final UUID DENGUE_NS1 = UUID.fromString("00000000-0000-7000-8000-000000000003");
    private static final UUID HIV_SCREEN = UUID.fromString("00000000-0000-7000-8000-000000000004");

    private static final Map<UUID, TestLabel> LABELS = labels();

    private static Map<UUID, TestLabel> labels() {
        Map<UUID, TestLabel> labels = new LinkedHashMap<>();
        labels.put(DENGUE_IGM, new TestLabel("dengue_igm", "Dengue IgM ELISA", false, null, null, false));
        labels.put(HIV_RAPID, new TestLabel("hiv_rapid", "HIV rapid test", false, null, null, false));
        labels.put(DENGUE_NS1, new TestLabel("dengue_ns1", "Dengue NS1 antigen", false, null, null, true));
        labels.put(HIV_SCREEN, new TestLabel("hiv_screen", "HIV screen", false, null, null, true));
        return labels;
    }

    private static ExportSummary summary(Map<UUID, TestLabel> labels, Set<UUID> exported) {
        Map<UUID, WilsonInterval> positivity = new LinkedHashMap<>();
        positivity.put(DENGUE_IGM, WilsonInterval.of(1, 2));
        positivity.put(HIV_RAPID, WilsonInterval.of(0, 0));
        positivity.put(DENGUE_NS1, WilsonInterval.of(1, 1));
        positivity.put(HIV_SCREEN, WilsonInterval.of(0, 0));
        ResultSummary figures = new ResultSummary(
                3, WilsonInterval.of(0, 3), positivity, new ResultSummary.Turnaround(0, null, null, 3, 0));
        LocalDate day = LocalDate.parse("2026-11-16");
        ExportSummary.Heading heading = new ExportSummary.Heading(
                "serology", "Serology", new Period(null, Window.of(day, day)), Instant.parse("2026-11-16T16:00:00Z"));
        return new ExportSummary(heading, 3, figures, labels, exported);
    }

    private static List<String> positivityLabels(ExportSummary summary) {
        return summary.lines().stream()
                .map(ExportSummary.Line::label)
                .filter(label -> label.startsWith("Positivity, ") && label.indexOf(", ", "Positivity, ".length()) < 0)
                .toList();
    }

    @Test
    void aRetiredTestWithoutRowsHasNoLinesAndOneWithRowsKeepsThem() {
        ExportSummary summary = summary(LABELS, Set.of(DENGUE_IGM, DENGUE_NS1));

        assertThat(positivityLabels(summary))
                .containsExactly(
                        "Positivity, Dengue IgM ELISA", "Positivity, HIV rapid test", "Positivity, Dengue NS1 antigen");
        assertThat(summary.lines().stream().map(ExportSummary.Line::label))
                .noneMatch(label -> label.startsWith("Positivity, HIV screen"));
    }

    @Test
    void aTestOfferedNowAlwaysHasItsLinesEvenWithoutRows() {
        ExportSummary summary = summary(LABELS, Set.of());

        assertThat(positivityLabels(summary))
                .containsExactly("Positivity, Dengue IgM ELISA", "Positivity, HIV rapid test");
        assertThat(summary.lines().stream()
                        .filter(line -> line.label().equals("Positivity, HIV rapid test"))
                        .map(ExportSummary.Line::value))
                .containsExactly(ExportSummary.NO_TESTS);
    }

    @Test
    void aPositivityFigureWithoutALabelFailsInsteadOfBeingSkipped() {
        Map<UUID, TestLabel> missing = new LinkedHashMap<>(LABELS);
        missing.remove(HIV_SCREEN);

        assertThatThrownBy(() -> summary(missing, Set.of()).lines())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("A positivity figure of a test without a label.");
        Map<UUID, TestLabel> missingCurrent = new LinkedHashMap<>(LABELS);
        missingCurrent.remove(HIV_RAPID);
        assertThatThrownBy(() -> summary(missingCurrent, Set.of(HIV_RAPID)).lines())
                .isInstanceOf(IllegalStateException.class);
    }
}
