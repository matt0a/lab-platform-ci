package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries.Category;
import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries.Count;
import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries.Kpi;
import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries.Phenotype;
import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries.Rate;
import gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Window;
import gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods.Period;
import gy.gov.moh.nphrl.labplatform.analytics.WilsonInterval;
import gy.gov.moh.nphrl.labplatform.exports.internal.CultureExportSummary.FacilityName;
import gy.gov.moh.nphrl.labplatform.exports.internal.CultureExportSummary.Heading;
import gy.gov.moh.nphrl.labplatform.exports.internal.CultureExportSummary.Kind;
import gy.gov.moh.nphrl.labplatform.exports.internal.CultureExportSummary.Line;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The culture workbook's summary lines and wording (plan S3b.12, A5, A17; tests first), built directly from the public
 * figure records: the heading, the facility line, the culture counts, the two blood-culture rates with "No cultures" for
 * a zero denominator, the three phenotype states of the dashboard tile ("No isolates", "Too few isolates" below 30
 * screened, the share from 30) with the counts always written, and the two notes on how the resistance figures are
 * counted.
 */
class CultureExportSummaryTest {

    private static final LocalDate FIRST = LocalDate.of(2026, 8, 24);
    private static final LocalDate LAST = LocalDate.of(2026, 11, 21);
    private static final Period PERIOD = new Period("90d", Window.of(FIRST, LAST));
    private static final Instant GENERATED = Instant.parse("2026-11-21T14:30:15.250Z");

    /** U+2060, the invisible word joiner of the screen's titles, which no export text may hold. */
    private static final String WORD_JOINER = String.valueOf((char) 0x2060);

    private static final Heading NATIONAL = new Heading("micro", "Microbiology", null, PERIOD, GENERATED);
    private static final Heading DEMO_B = new Heading(
            "micro", "Microbiology", new FacilityName("DEMO-B", "Demo Hospital B (made-up)"), PERIOD, GENERATED);

    @Test
    void theHeadingLinesNameTheDepartmentFacilityPeriodAndPopulation() {
        Map<String, Line> national = lines(new CultureExportSummary(NATIONAL, 12, figures(12, 2, 40, 9, 40, 3)));
        Map<String, Line> facility = lines(new CultureExportSummary(DEMO_B, 12, figures(12, 2, 40, 9, 40, 3)));

        assertThat(national.get("Department").value()).isEqualTo("Microbiology");
        assertThat(national.get("Department code").value()).isEqualTo("micro");
        assertThat(national.get("Facility").value()).isEqualTo("All facilities");
        assertThat(facility.get("Facility").value()).isEqualTo("DEMO-B – Demo Hospital B (made-up)");
        assertThat(national.get("First day (Guyana)").value()).isEqualTo(FIRST);
        assertThat(national.get("Last day (Guyana)").value()).isEqualTo(LAST);
        assertThat(national.get("Days").value()).isEqualTo(90L);
        assertThat(national.get("Generated at (Guyana time)").value())
                .isEqualTo(LocalDateTime.of(2026, 11, 21, 10, 30, 15));
        assertThat(national.get("Cultures included").value())
                .isEqualTo("All cultures received in this period, whatever their result (rejected samples included),"
                        + " at all facilities");
        assertThat(facility.get("Cultures included").value())
                .isEqualTo("All cultures received in this period, whatever their result (rejected samples included),"
                        + " at this facility");
        assertThat(national.get("Rows").value()).isEqualTo(12L);
    }

    @Test
    void theLinesComeInTheDocumentedOrder() {
        List<String> labels = new CultureExportSummary(NATIONAL, 12, figures(12, 2, 40, 9, 40, 3))
                .lines().stream().map(Line::label).toList();

        assertThat(labels)
                .containsExactly(
                        "Department",
                        "Department code",
                        "Facility",
                        "First day (Guyana)",
                        "Last day (Guyana)",
                        "Days",
                        "Generated at (Guyana time)",
                        "Cultures included",
                        "Rows",
                        "Cultures received",
                        "Cultures performed",
                        "Cultures rejected (not cultured)",
                        "Blood cultures positive",
                        "Blood cultures positive, 95% interval, lower",
                        "Blood cultures positive, 95% interval, upper",
                        "Blood cultures positive, number positive",
                        "Blood cultures positive, blood cultures performed",
                        "Blood cultures possibly contaminated",
                        "Blood cultures possibly contaminated, 95% interval, lower",
                        "Blood cultures possibly contaminated, 95% interval, upper",
                        "Blood cultures possibly contaminated, number possibly contaminated",
                        "Blood cultures possibly contaminated, blood cultures performed",
                        "ESBL among Enterobacterales",
                        "ESBL among Enterobacterales, 95% interval, lower",
                        "ESBL among Enterobacterales, 95% interval, upper",
                        "ESBL among Enterobacterales, resistant",
                        "ESBL among Enterobacterales, screened",
                        "ESBL among Enterobacterales, not screened",
                        "CRE among Enterobacterales",
                        "CRE among Enterobacterales, 95% interval, lower",
                        "CRE among Enterobacterales, 95% interval, upper",
                        "CRE among Enterobacterales, resistant",
                        "CRE among Enterobacterales, screened",
                        "CRE among Enterobacterales, not screened",
                        "MRSA among Staphylococcus aureus",
                        "MRSA among Staphylococcus aureus, 95% interval, lower",
                        "MRSA among Staphylococcus aureus, 95% interval, upper",
                        "MRSA among Staphylococcus aureus, resistant",
                        "MRSA among Staphylococcus aureus, screened",
                        "MRSA among Staphylococcus aureus, not screened",
                        "Resistance figures, how they are counted",
                        "Resistance figures, minimum");
    }

    /** Line 6: received is the amr.cultures count, rejected its REJECTED category, performed the difference. */
    @Test
    void cultureCountsFollowTheDashboardTile() {
        Map<String, Line> lines = lines(new CultureExportSummary(NATIONAL, 12, figures(12, 2, 40, 9, 40, 3)));

        assertThat(lines.get("Cultures received")).isEqualTo(new Line("Cultures received", Kind.COUNT, 12L));
        assertThat(lines.get("Cultures performed").value()).isEqualTo(10L);
        assertThat(lines.get("Cultures rejected (not cultured)").value()).isEqualTo(2L);
    }

    @Test
    void ratesCarryTheirIntervalAndCountsAndANoteBelowThirty() {
        Map<String, Line> many = lines(new CultureExportSummary(NATIONAL, 50, figures(50, 0, 40, 9, 40, 3)));
        Map<String, Line> few = lines(new CultureExportSummary(NATIONAL, 50, figures(50, 0, 29, 1, 29, 1)));
        WilsonInterval positivity = WilsonInterval.of(9, 40);

        assertThat(many.get("Blood cultures positive"))
                .isEqualTo(new Line("Blood cultures positive", Kind.PERCENT, positivity.rate()));
        assertThat(many.get("Blood cultures positive, 95% interval, lower").value())
                .isEqualTo(positivity.lower());
        assertThat(many.get("Blood cultures positive, 95% interval, upper").value())
                .isEqualTo(positivity.upper());
        assertThat(many.get("Blood cultures positive, number positive").value()).isEqualTo(9L);
        assertThat(many.get("Blood cultures positive, blood cultures performed").value())
                .isEqualTo(40L);
        assertThat(many).doesNotContainKey("Blood cultures positive, note");
        assertThat(many.get("Blood cultures possibly contaminated, number possibly contaminated")
                        .value())
                .isEqualTo(3L);

        assertThat(few.get("Blood cultures positive, note").value())
                .isEqualTo("Fewer than 30 performed blood cultures: the interval is wide.");
        assertThat(few.get("Blood cultures possibly contaminated, note").value())
                .isEqualTo("Fewer than 30 performed blood cultures: the interval is wide.");
    }

    /**
     * S3b.15 (U1b): {@code micro.json}'s all-specimens positivity KPI (no specimen) writes the "Cultures positive" block
     * after "Cultures rejected (not cultured)" and before the blood block: the rate, its interval, the number positive
     * and the cultures performed, with the note at 29 performed cultures and not at 30. The blood block keeps its
     * labels and values.
     */
    @Test
    void aPositivityKpiWithoutASpecimenWritesTheCulturesPositiveBlock() {
        CultureExportSummary five =
                new CultureExportSummary(NATIONAL, 1_300, figuresOfMicroJson(1_300, 46, 400, 1_254));
        List<String> labels = five.lines().stream().map(Line::label).toList();
        int rejected = labels.indexOf("Cultures rejected (not cultured)");
        assertThat(labels.subList(rejected, rejected + 7))
                .containsExactly(
                        "Cultures rejected (not cultured)",
                        "Cultures positive",
                        "Cultures positive, 95% interval, lower",
                        "Cultures positive, 95% interval, upper",
                        "Cultures positive, number positive",
                        "Cultures positive, cultures performed",
                        "Blood cultures positive");

        Map<String, Line> lines = lines(five);
        WilsonInterval all = WilsonInterval.of(400, 1_254);
        assertThat(lines.get("Cultures positive")).isEqualTo(new Line("Cultures positive", Kind.PERCENT, all.rate()));
        assertThat(lines.get("Cultures positive, 95% interval, lower"))
                .isEqualTo(new Line("Cultures positive, 95% interval, lower", Kind.PERCENT, all.lower()));
        assertThat(lines.get("Cultures positive, 95% interval, upper"))
                .isEqualTo(new Line("Cultures positive, 95% interval, upper", Kind.PERCENT, all.upper()));
        assertThat(lines.get("Cultures positive, number positive"))
                .isEqualTo(new Line("Cultures positive, number positive", Kind.COUNT, 400L));
        assertThat(lines.get("Cultures positive, cultures performed"))
                .isEqualTo(new Line("Cultures positive, cultures performed", Kind.COUNT, 1_254L));
        assertThat(lines).doesNotContainKey("Cultures positive, note");

        // The blood block is the same with and without the new KPI.
        Map<String, Line> four = lines(new CultureExportSummary(NATIONAL, 1_300, figures(1_300, 46, 40, 9, 40, 3)));
        for (Map.Entry<String, Line> line : four.entrySet()) {
            if (line.getKey().startsWith("Blood cultures")) {
                assertThat(lines.get(line.getKey())).as(line.getKey()).isEqualTo(line.getValue());
            }
        }
        assertThat(labels.stream().filter(label -> label.startsWith("Blood cultures")))
                .containsExactlyElementsOf(four.keySet().stream()
                        .filter(label -> label.startsWith("Blood cultures"))
                        .toList());

        Map<String, Line> twentyNine = lines(new CultureExportSummary(NATIONAL, 30, figuresOfMicroJson(30, 1, 3, 29)));
        assertThat(twentyNine.get("Cultures positive, note"))
                .isEqualTo(new Line(
                        "Cultures positive, note",
                        Kind.NOTE,
                        "Fewer than 30 performed cultures: the interval is wide."));
        assertThat(twentyNine.get("Cultures positive, cultures performed").value())
                .isEqualTo(29L);
        Map<String, Line> thirty = lines(new CultureExportSummary(NATIONAL, 30, figuresOfMicroJson(30, 0, 3, 30)));
        assertThat(thirty).doesNotContainKey("Cultures positive, note");

        Map<String, Line> none = lines(new CultureExportSummary(NATIONAL, 0, figuresOfMicroJson(0, 0, 0, 0)));
        for (String label : List.of(
                "Cultures positive",
                "Cultures positive, 95% interval, lower",
                "Cultures positive, 95% interval, upper")) {
            assertThat(none.get(label)).as(label).isEqualTo(new Line(label, Kind.TEXT, "No cultures"));
        }
        assertThat(none.get("Cultures positive, cultures performed").value()).isEqualTo(0L);
        assertThat(none).doesNotContainKey("Cultures positive, note");
    }

    /** A zero denominator is "No cultures", never 0 (A17); the counts are still written. */
    @Test
    void aZeroDenominatorIsNoCultures() {
        Map<String, Line> lines = lines(new CultureExportSummary(NATIONAL, 0, figures(0, 0, 0, 0, 0, 0)));

        for (String label : List.of(
                "Blood cultures positive",
                "Blood cultures positive, 95% interval, lower",
                "Blood cultures positive, 95% interval, upper",
                "Blood cultures possibly contaminated",
                "Blood cultures possibly contaminated, 95% interval, lower",
                "Blood cultures possibly contaminated, 95% interval, upper")) {
            assertThat(lines.get(label)).as(label).isEqualTo(new Line(label, Kind.TEXT, "No cultures"));
        }
        assertThat(lines.get("Blood cultures positive, blood cultures performed")
                        .value())
                .isEqualTo(0L);
        assertThat(lines).doesNotContainKey("Blood cultures positive, note");
        assertThat(lines.get("Cultures received").value()).isEqualTo(0L);
    }

    /**
     * The three states of the dashboard tile (A5): none screened and none unscreened is "No isolates"; fewer than 30
     * screened (0 with some unscreened, 1, 29) is "Too few isolates"; 30 screened gives the share with its interval.
     * The resistant, screened and not-screened counts are always written.
     */
    @ParameterizedTest
    @CsvSource({
        "0, 0, 0, No isolates",
        "0, 0, 4, Too few isolates",
        "1, 1, 0, Too few isolates",
        "3, 29, 2, Too few isolates",
        "6, 30, 1, ",
    })
    void phenotypeStates(long resistant, long screened, long notScreened, String state) {
        Phenotype cre = Phenotype30.of("CRE", resistant, screened, notScreened);
        Map<String, Line> lines = lines(new CultureExportSummary(NATIONAL, 1, figures(cre)));
        String label = "CRE among Enterobacterales";

        if (state == null) {
            WilsonInterval share = WilsonInterval.of(resistant, screened);
            assertThat(lines.get(label)).isEqualTo(new Line(label, Kind.PERCENT, share.rate()));
            assertThat(lines.get(label + ", 95% interval, lower").value()).isEqualTo(share.lower());
            assertThat(lines.get(label + ", 95% interval, upper").value()).isEqualTo(share.upper());
        } else {
            assertThat(lines.get(label)).isEqualTo(new Line(label, Kind.TEXT, state));
            assertThat(lines.get(label + ", 95% interval, lower").value()).isEqualTo(state);
            assertThat(lines.get(label + ", 95% interval, upper").value()).isEqualTo(state);
        }
        assertThat(lines.get(label + ", resistant")).isEqualTo(new Line(label + ", resistant", Kind.COUNT, resistant));
        assertThat(lines.get(label + ", screened").value()).isEqualTo(screened);
        assertThat(lines.get(label + ", not screened").value()).isEqualTo(notScreened);
    }

    @Test
    void theNotesSayHowTheResistanceFiguresAreCounted() {
        Map<String, Line> lines = lines(new CultureExportSummary(NATIONAL, 12, figures(12, 2, 40, 9, 40, 3)));

        assertThat(lines.get("Resistance figures, how they are counted").value())
                .isEqualTo("Each patient's first isolate of each organism in the period is counted once, across all"
                        + " facilities, as on the dashboard; it counts at the facility and in the month of its own"
                        + " sample. A culture listed in this file whose isolate repeats an organism the same patient"
                        + " already had earlier in the period, at any facility, is not counted again, so counting the"
                        + " rows can give more resistant isolates than the figures above.");
        assertThat(lines.get("Resistance figures, minimum").value())
                .isEqualTo("A share is given from 30 screened isolates, as on the dashboard; below that, only the"
                        + " counts.");
    }

    @Test
    void theFileNameNamesTheFacilityOrAllFacilities() {
        assertThat(NATIONAL.fileName("csv")).isEqualTo("micro-all-facilities-2026-08-24-2026-11-21.csv");
        assertThat(DEMO_B.fileName("xlsx")).isEqualTo("micro-DEMO-B-2026-08-24-2026-11-21.xlsx");
    }

    @Test
    void noLineHoldsAnInvisibleCharacter() {
        for (Heading heading : List.of(NATIONAL, DEMO_B)) {
            new CultureExportSummary(heading, 12, figures(12, 2, 40, 9, 40, 3))
                    .lines()
                    .forEach(line -> {
                        assertThat(line.label()).doesNotContain(WORD_JOINER);
                        assertThat(String.valueOf(line.value())).doesNotContain(WORD_JOINER);
                    });
            assertThat(heading.fileName("csv")).doesNotContain(WORD_JOINER);
        }
    }

    @Test
    void aKpiTheSummaryCannotWriteFailsTheSummary() {
        AmrSummaries.Summary unknown = new AmrSummaries.Summary(
                List.of(new Kpi("amr.top_organisms", "Top", null, new Count(1, List.of()), null, null)));

        assertThatThrownBy(() -> new CultureExportSummary(NATIONAL, 1, unknown).lines())
                .isInstanceOf(IllegalStateException.class);
    }

    // ---- figures ----

    /** The phenotype share as the API computes it (share and bounds from 30 screened isolates). */
    private static final class Phenotype30 {

        static Phenotype of(String phenotype, long resistant, long screened, long notScreened) {
            if (screened < 30) {
                return new Phenotype(phenotype, resistant, screened, notScreened, null, null, null, true);
            }
            WilsonInterval share = WilsonInterval.of(resistant, screened);
            return new Phenotype(
                    phenotype, resistant, screened, notScreened, share.rate(), share.lower(), share.upper(), false);
        }
    }

    /**
     * The four KPIs {@code micro.json} had before S3b.15: cultures (with REJECTED), blood positivity, contamination, and
     * ESBL, CRE and MRSA with zero isolates.
     */
    private static AmrSummaries.Summary figures(
            long cultures,
            long rejected,
            long bloodPerformed,
            long bloodPositive,
            long contaminationPerformed,
            long contaminated) {
        return new AmrSummaries.Summary(List.of(
                culturesKpi(cultures, rejected),
                rateKpi("amr.positivity", "BLOOD", bloodPositive, bloodPerformed),
                rateKpi("amr.contamination", null, contaminated, contaminationPerformed),
                phenotypesKpi(
                        Phenotype30.of("ESBL", 0, 0, 0),
                        Phenotype30.of("CRE", 0, 0, 0),
                        Phenotype30.of("MRSA", 0, 0, 0))));
    }

    /**
     * The five KPIs of {@code micro.json} (S3b.15): cultures (with REJECTED), positivity over every specimen, blood
     * positivity (9 of 40), contamination (3 of 40), and ESBL, CRE and MRSA with zero isolates.
     */
    private static AmrSummaries.Summary figuresOfMicroJson(
            long cultures, long rejected, long allPositive, long allPerformed) {
        return new AmrSummaries.Summary(List.of(
                culturesKpi(cultures, rejected),
                rateKpi("amr.positivity", null, allPositive, allPerformed),
                rateKpi("amr.positivity", "BLOOD", 9, 40),
                rateKpi("amr.contamination", null, 3, 40),
                phenotypesKpi(
                        Phenotype30.of("ESBL", 0, 0, 0),
                        Phenotype30.of("CRE", 0, 0, 0),
                        Phenotype30.of("MRSA", 0, 0, 0))));
    }

    private static AmrSummaries.Summary figures(Phenotype cre) {
        return new AmrSummaries.Summary(List.of(
                culturesKpi(1, 0),
                rateKpi("amr.positivity", "BLOOD", 0, 0),
                rateKpi("amr.contamination", null, 0, 0),
                // The API's order (ESBL, CRE, MRSA) is not relied on: the summary writes them in the dashboard's.
                phenotypesKpi(Phenotype30.of("MRSA", 0, 0, 0), cre, Phenotype30.of("ESBL", 0, 0, 0))));
    }

    private static Kpi culturesKpi(long count, long rejected) {
        return new Kpi(
                "amr.cultures",
                "Cultures",
                null,
                new Count(
                        count,
                        List.of(new Category("NO_GROWTH", count - rejected), new Category("REJECTED", rejected))),
                null,
                null);
    }

    private static Kpi rateKpi(String metric, String specimen, long numerator, long denominator) {
        WilsonInterval interval = WilsonInterval.of(numerator, denominator);
        return new Kpi(
                metric,
                "Label from the dashboard file",
                specimen,
                null,
                new Rate(
                        numerator,
                        denominator,
                        interval.rate(),
                        interval.lower(),
                        interval.upper(),
                        interval.lowConfidence()),
                null);
    }

    private static Kpi phenotypesKpi(Phenotype... phenotypes) {
        return new Kpi("amr.priority_resistance", "Priority resistance", null, null, null, List.of(phenotypes));
    }

    private static Map<String, Line> lines(CultureExportSummary summary) {
        Map<String, Line> lines = new LinkedHashMap<>();
        summary.lines().forEach(line -> lines.put(line.label(), line));
        return lines;
    }
}
