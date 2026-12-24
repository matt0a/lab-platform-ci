package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries.Duration;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries.Kpi;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries.QcStatus;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries.Range;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries.Rate;
import gy.gov.moh.nphrl.labplatform.analytics.DashboardSummaries.Value;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Made-up dashboard figures for the PDF writer's unit tests (plan S3.10, U1-11): the Serology and Haem/Chem KPI rows,
 * volume and trend as {@link DashboardSummaries} carries them, at their widest (seven-digit counts, "100.0" shares,
 * every note) or plain. Labels and titles are the department files' own; the figures are invented.
 */
final class SummaryFixtures {

    /** A seven-digit count, the widest the plan sizes the columns for. */
    static final long WIDE = 1_234_567;

    private SummaryFixtures() {}

    // ---------------------------------------------------------------- Microbiology

    /** The Microbiology figures of one period: the KPI row and the cultures by month. */
    /**
     * The Microbiology figures of one period: the KPI row, the cultures by month and the antibiogram (S3b.13 U6c: at
     * the widest every organism with "100.0%" over "9,999", otherwise one organism per panel with every cell state).
     */
    record Micro(AmrSummaries.Summary figures, List<AmrSummaries.Month> months, AmrSummaries.Antibiogram antibiogram) {}

    /** A phenotype's figures; the share and bounds only from 30 screened (the API's rule). */
    static AmrSummaries.Phenotype phenotype(
            String code, long resistant, long screened, long notScreened, double share, double lower, double upper) {
        boolean tooFew = screened < CultureExportSummary.MIN_ISOLATES;
        return new AmrSummaries.Phenotype(
                code,
                resistant,
                screened,
                notScreened,
                tooFew ? null : share,
                tooFew ? null : lower,
                tooFew ? null : upper,
                tooFew);
    }

    /**
     * Microbiology's KPI row as {@code micro.json} has it (cultures, culture positivity over every specimen, blood-culture
     * positivity, contamination, priority resistance; metric, label and specimen pinned to the file by
     * {@code CultureSummaryContentTest.fixtureKpisMatchMicroJson}) and the cultures by month: at their widest
     * seven-digit counts, both positivity KPIs low confidence (29 of 29 performed, "100.0% to 100.0%", the note shown),
     * "12 of 390 performed blood cultures", an ESBL share at 30 screened with "100.0% to 100.0%", CRE too few (29
     * screened) and MRSA with no isolates; otherwise plain figures.
     */
    static Micro micro(LocalDate first, LocalDate last, boolean widest) {
        long big = widest ? WIDE : 1_284;
        List<AmrSummaries.Kpi> kpis = List.of(
                new AmrSummaries.Kpi(
                        "amr.cultures",
                        "Cultures",
                        null,
                        new AmrSummaries.Count(
                                big,
                                List.of(
                                        new AmrSummaries.Category("REJECTED", 34),
                                        new AmrSummaries.Category("NO_GROWTH", big - 34))),
                        null,
                        null),
                new AmrSummaries.Kpi(
                        "amr.positivity",
                        "Culture positivity",
                        null,
                        null,
                        widest
                                ? new AmrSummaries.Rate(29, 29, 1.0, 1.0, 1.0, true)
                                : new AmrSummaries.Rate(400, 1_254, 400 / 1_254.0, 0.294, 0.345, false),
                        null),
                new AmrSummaries.Kpi(
                        "amr.positivity",
                        "Blood-culture positivity",
                        "BLOOD",
                        null,
                        widest
                                ? new AmrSummaries.Rate(29, 29, 1.0, 1.0, 1.0, true)
                                : new AmrSummaries.Rate(12, 390, 12 / 390.0, 0.0177, 0.0532, false),
                        null),
                new AmrSummaries.Kpi(
                        "amr.contamination",
                        "Blood-culture contamination",
                        null,
                        null,
                        new AmrSummaries.Rate(12, 390, 12 / 390.0, 0.0177, 0.0532, false),
                        null),
                new AmrSummaries.Kpi(
                        "amr.priority_resistance",
                        "Priority resistance, share of screened isolates",
                        null,
                        null,
                        null,
                        widest
                                ? List.of(
                                        phenotype("ESBL", 30, 30, WIDE, 1.0, 1.0, 1.0),
                                        phenotype("CRE", 29, 29, WIDE, 0, 0, 0),
                                        phenotype("MRSA", 0, 0, 0, 0, 0, 0))
                                : List.of(
                                        phenotype("ESBL", 11, 35, 4, 11 / 35.0, 0.18, 0.48),
                                        phenotype("CRE", 0, 0, 4, 0, 0, 0),
                                        phenotype("MRSA", 1, 1, 0, 0, 0, 0))));
        List<AmrSummaries.Month> months = new ArrayList<>();
        for (LocalDate month = first.withDayOfMonth(1); !month.isAfter(last); month = month.plusMonths(1)) {
            LocalDate from = month.isBefore(first) ? first : month;
            LocalDate end = month.withDayOfMonth(month.lengthOfMonth());
            LocalDate to = end.isAfter(last) ? last : end;
            months.add(new AmrSummaries.Month(
                    "%04d-%02d".formatted(month.getYear(), month.getMonthValue()), from, to, widest ? WIDE : 40));
        }
        return new Micro(
                new AmrSummaries.Summary(kpis),
                months,
                widest
                        ? amrAntibiogram(Rows.EVERY_ORGANISM, Cells.WIDEST, 1_284, 2)
                        : amrAntibiogram(Rows.FIRST_OF_EACH, Cells.EVERY_STATE, 3, 0));
    }

    /**
     * Microbiology at its widest with seven-digit counts on every rate row too: culture positivity, blood-culture
     * positivity and contamination at 1,234,567 of 1,234,567 ("1,234,567 of 1,234,567 performed blood cultures", the
     * widest Counts cell; S3b.15 U1b review, deferred to U2). At that n no row is low confidence.
     */
    static Micro microSevenDigitRates(LocalDate first, LocalDate last) {
        Micro widest = micro(first, last, true);
        List<AmrSummaries.Kpi> kpis = new ArrayList<>();
        for (AmrSummaries.Kpi kpi : widest.figures().kpis()) {
            kpis.add(
                    kpi.rate() == null
                            ? kpi
                            : new AmrSummaries.Kpi(
                                    kpi.metric(),
                                    kpi.label(),
                                    kpi.specimen(),
                                    kpi.count(),
                                    new AmrSummaries.Rate(WIDE, WIDE, 1.0, 1.0, 1.0, false),
                                    kpi.phenotypes()));
        }
        return new Micro(new AmrSummaries.Summary(kpis), widest.months(), widest.antibiogram());
    }

    /** A Microbiology heading, nationally ({@code facility} null) or for one facility. */
    static CultureExportSummary.Heading microHeading(
            LocalDate first, LocalDate last, CultureExportSummary.FacilityName facility, java.time.Instant generated) {
        return new CultureExportSummary.Heading(
                "micro",
                "Microbiology",
                facility,
                new gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods.Period(
                        null, gy.gov.moh.nphrl.labplatform.analytics.PeriodComparison.Window.of(first, last)),
                generated);
    }

    // ---------------------------------------------------------------- results departments

    static Range range(LocalDate first, LocalDate last) {
        return new Range(first, last, NumberText.inclusiveDays(first, last));
    }

    static Range previous(LocalDate first, LocalDate last) {
        long days = NumberText.inclusiveDays(first, last);
        return range(first.minusDays(days), first.minusDays(1));
    }

    static Value count(long count) {
        return new Value(count, null, null, null);
    }

    static Value rate(long numerator, long denominator, Double rate, Double lower, Double upper) {
        return new Value(null, new Rate(numerator, denominator, rate, lower, upper), null, null);
    }

    static Value minutes(long n, Double minutes) {
        return new Value(null, null, new Duration(n, minutes), null);
    }

    static Value qc(long runs, long accepted, long warning, long rejected, long open) {
        return new Value(null, null, null, new QcStatus(runs, accepted, warning, rejected, open));
    }

    /**
     * Serology's KPI row (the file's labels), each with a note: a count whose data starts inside the comparison window
     * and one whose data starts inside the period, a low-confidence positivity with its interval and too few to compare,
     * a turnaround too few to compare, and QC with runs (or {@code qcState} as given).
     */
    static List<Kpi> serologyKpis(Range range, boolean widest, String qcState) {
        long big = widest ? WIDE : 1_284;
        LocalDate first = range.firstDay();
        LocalDate previousFirst = first.minusDays(range.days());
        List<Kpi> kpis = new ArrayList<>();
        kpis.add(new Kpi(
                "results.volume",
                "Tests completed",
                null,
                true,
                false,
                previousFirst.plusDays(3),
                count(big),
                count(big - 1),
                null));
        kpis.add(new Kpi(
                "results.volume",
                "Dengue IgM tests",
                "dengue_igm",
                true,
                false,
                range.days() > 1 ? first.plusDays(1) : first,
                count(big),
                count(0),
                null));
        kpis.add(new Kpi(
                "results.positivity_rate",
                "Dengue IgM positivity",
                "dengue_igm",
                true,
                true,
                first,
                widest ? rate(29, 29, 1.0, 1.0, 1.0) : rate(10, 40, 0.25, 0.14189, 0.40242),
                rate(40, 40, 1.0, 0.9, 1.0),
                null));
        kpis.add(new Kpi(
                "results.tat_median",
                "Median turnaround time",
                null,
                true,
                false,
                first,
                minutes(29, widest ? 59_994.0 : 252.0),
                minutes(40, 240.0),
                null));
        kpis.add(new Kpi(
                "qc.status",
                "QC status",
                null,
                false,
                false,
                null,
                "READY".equals(qcState) ? qc(big, 1, big, big, big) : null,
                null,
                qcState));
        return kpis;
    }

    /** Haem/Chem's KPI row (the file's labels): no {@code ci} anywhere. */
    static List<Kpi> haemChemKpis(Range range, boolean widest, String qcState) {
        long big = widest ? WIDE : 40;
        LocalDate first = range.firstDay();
        LocalDate previousFirst = first.minusDays(range.days());
        List<Kpi> kpis = new ArrayList<>();
        kpis.add(new Kpi(
                "results.volume",
                "Tests completed",
                null,
                true,
                false,
                previousFirst.plusDays(3),
                count(big),
                count(3),
                null));
        kpis.add(new Kpi(
                "results.abnormal_rate",
                "Abnormal results",
                null,
                true,
                false,
                first,
                widest ? rate(29, 29, 1.0, 1.0, 1.0) : rate(10, 40, 0.25, 0.14189, 0.40242),
                rate(4, 40, 0.1, 0.04, 0.23),
                null));
        kpis.add(new Kpi(
                "results.tat_median",
                "Median turnaround time",
                null,
                true,
                false,
                first,
                minutes(29, widest ? 59_994.0 : 252.0),
                minutes(40, 240.0),
                null));
        kpis.add(new Kpi(
                "results.tat_p90",
                "90th percentile turnaround time",
                null,
                true,
                false,
                first,
                minutes(29, widest ? 59_994.0 : 540.0),
                minutes(40, 600.0),
                null));
        kpis.add(new Kpi(
                "qc.status",
                "QC status",
                null,
                false,
                false,
                null,
                "READY".equals(qcState) ? qc(big, 1, 3, 2, 1) : null,
                null,
                qcState));
        return kpis;
    }

    /** The daily volume, {@code daily} a day, with the data starting on {@code dataFrom}. */
    static DashboardSummaries.Volume volume(Range range, String chartTitle, LocalDate dataFrom, long daily) {
        List<DashboardSummaries.Day> days = new ArrayList<>();
        for (LocalDate day = range.firstDay(); !day.isAfter(range.lastDay()); day = day.plusDays(1)) {
            days.add(new DashboardSummaries.Day(day, dataFrom != null && day.isBefore(dataFrom) ? 0 : daily));
        }
        return new DashboardSummaries.Volume(chartTitle, dataFrom, days);
    }

    /**
     * The weekly positivity trend: at their widest every week is "100.0" with "100.0 to 100.0", every other week with
     * 29 eligible results (asterisk) and the rest with seven-digit counts.
     */
    static DashboardSummaries.Trend positivity(Range range, boolean widest) {
        List<DashboardSummaries.Week> weeks = new ArrayList<>();
        int index = 0;
        for (LocalDate monday = NumberText.mondayOf(range.firstDay());
                !monday.isAfter(range.lastDay());
                monday = monday.plusDays(7)) {
            long n = widest ? (index % 2 == 0 ? 29 : WIDE) : (index % 2 == 0 ? 20 : 40);
            Value value = widest ? rate(n, n, 1.0, 1.0, 1.0) : rate(n / 4, n, 0.25, 0.1, 0.45);
            weeks.add(week(range, monday, value, null));
            index++;
        }
        return new DashboardSummaries.Trend(
                DashboardSummaries.TrendKind.POSITIVITY,
                "Dengue IgM positivity by week",
                "Dengue IgM positivity",
                null,
                true,
                widest ? rate(WIDE, WIDE, 1.0, 1.0, 1.0) : rate(95, 380, 0.25, 0.21, 0.3),
                null,
                weeks);
    }

    /** The weekly turnaround trend with its P90. */
    static DashboardSummaries.Trend turnaround(Range range, boolean widest) {
        List<DashboardSummaries.Week> weeks = new ArrayList<>();
        for (LocalDate monday = NumberText.mondayOf(range.firstDay());
                !monday.isAfter(range.lastDay());
                monday = monday.plusDays(7)) {
            long n = widest ? WIDE : 40;
            weeks.add(
                    week(range, monday, minutes(n, widest ? 59_994.0 : 252.0), minutes(n, widest ? 59_994.0 : 540.0)));
        }
        return new DashboardSummaries.Trend(
                DashboardSummaries.TrendKind.TURNAROUND,
                "Turnaround time by week (median and 90th percentile)",
                "Median",
                SummaryCases.P90_SERIES_NAME,
                false,
                minutes(widest ? WIDE : 266, 312.0),
                minutes(widest ? WIDE : 266, 540.0),
                weeks);
    }

    private static DashboardSummaries.Week week(Range range, LocalDate monday, Value value, Value p90) {
        LocalDate first = monday.isBefore(range.firstDay()) ? range.firstDay() : monday;
        LocalDate sunday = monday.plusDays(6);
        LocalDate last = sunday.isAfter(range.lastDay()) ? range.lastDay() : sunday;
        return new DashboardSummaries.Week(monday, first, last, value, p90);
    }

    /** A Serology summary for the period, widest or plain. */
    static DashboardSummaries.Summary serology(LocalDate first, LocalDate last, boolean widest, String qcState) {
        Range range = range(first, last);
        LocalDate dataFrom = range.days() > 7 ? first.plusDays(9) : null;
        return new DashboardSummaries.Summary(
                range,
                previous(first, last),
                serologyKpis(range, widest, qcState),
                volume(range, null, dataFrom, widest ? 200_000 : 40),
                positivity(range, widest));
    }

    /** A Haem/Chem summary for the period, widest or plain. */
    static DashboardSummaries.Summary haemChem(LocalDate first, LocalDate last, boolean widest, String qcState) {
        Range range = range(first, last);
        LocalDate dataFrom = range.days() > 7 ? first.plusDays(9) : null;
        return new DashboardSummaries.Summary(
                range,
                previous(first, last),
                haemChemKpis(range, widest, qcState),
                volume(range, "Tests completed per day", dataFrom, widest ? 200_000 : 120),
                turnaround(range, widest));
    }

    // ---------------------------------------------------------------- the antibiogram (S3b.13 U6b, D118)

    /** One row of {@code config/antibiotics.json}: the reference list, in its fixed order. */
    record ReferenceAntibiotic(String code, String name, String aware) {}

    /**
     * The reference list as the file holds it, read from the classpath (never from a document under test), in its
     * order: the reference names the D51 slot checks compare with.
     */
    static List<ReferenceAntibiotic> referenceAntibiotics() {
        try (java.io.InputStream in = SummaryFixtures.class.getResourceAsStream("/config/antibiotics.json")) {
            tools.jackson.databind.JsonNode file =
                    tools.jackson.databind.json.JsonMapper.builder().build().readTree(in);
            List<ReferenceAntibiotic> list = new ArrayList<>();
            file.get("antibiotics")
                    .forEach(row -> list.add(new ReferenceAntibiotic(
                            row.get("code").asString(),
                            row.get("name").asString(),
                            row.get("aware").asString())));
            return List.copyOf(list);
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    /** The reference names, in the file's order. */
    static List<String> referenceNames() {
        return referenceAntibiotics().stream().map(ReferenceAntibiotic::name).toList();
    }

    /** One panel of the invented panel ({@code culture.v3}, made up, D106): its label runs, organisms and antibiotics. */
    record FixturePanel(List<SummaryDocument.Run> label, List<String> organisms, List<String> antibiotics) {}

    /** The invented panel's groups in the form's order, every organism with a panel (15), as {@code culture.v3}. */
    static final List<FixturePanel> PANELS = List.of(
            new FixturePanel(
                    List.of(new SummaryDocument.Run("Enterobacterales", false)),
                    List.of(
                            "Escherichia coli",
                            "Klebsiella pneumoniae",
                            "Klebsiella oxytoca",
                            "Enterobacter cloacae complex",
                            "Citrobacter freundii",
                            "Proteus mirabilis",
                            "Morganella morganii",
                            "Serratia marcescens",
                            "Salmonella species",
                            "Shigella species"),
                    List.of("AMP", "CXM", "CAZ", "IPM", "GEN", "AMK", "CIP", "NOR", "SXT", "NIT", "FOS")),
            new FixturePanel(
                    List.of(new SummaryDocument.Run("Pseudomonas aeruginosa", true)),
                    List.of("Pseudomonas aeruginosa"),
                    List.of("TZP", "CAZ", "IPM", "CIP")),
            new FixturePanel(
                    List.of(
                            new SummaryDocument.Run("Acinetobacter baumannii", true),
                            new SummaryDocument.Run(" complex", false)),
                    List.of("Acinetobacter baumannii complex"),
                    List.of("CAZ", "IPM", "GEN", "AMK", "CIP", "SXT")),
            new FixturePanel(
                    List.of(new SummaryDocument.Run("Staphylococcus aureus", true)),
                    List.of("Staphylococcus aureus"),
                    List.of("OXA", "CIP", "SXT", "ERY", "CLI", "VAN", "LNZ")),
            new FixturePanel(
                    List.of(
                            new SummaryDocument.Run("Enterococcus faecalis", true),
                            new SummaryDocument.Run(" and ", false),
                            new SummaryDocument.Run("E. faecium", true)),
                    List.of("Enterococcus faecalis", "Enterococcus faecium"),
                    List.of("AMP", "NIT", "VAN", "LNZ")));

    /** The codes counted on urine isolates only ({@code x-urine-only}). */
    static final java.util.Set<String> URINE_ONLY = java.util.Set.of("NIT", "NOR", "FOS");

    /** A cell's state for the fixture: every cell "100.0%" over "9,999" (the widest), or a mix of every state. */
    enum Cells {
        WIDEST,
        EVERY_STATE
    }

    /** How many organism rows the antibiogram fixture has. */
    enum Rows {
        /** The first organism of each panel: five rows; everything fits on page 3 (three pages in all). */
        FIRST_OF_EACH,
        /** Every organism with a panel, 15 rows: the fullest state today (pages 3 and 4, D118). */
        EVERY_ORGANISM,
        /**
         * Every panel twice with every organism (10 tables, 30 rows): more than today, so the antibiogram needs a third
         * page of its own (five pages in all).
         */
        EVERY_PANEL_TWICE,
        /**
         * Every organism, with the large panel (Enterobacterales) moved after the four small ones (a made-up order for
         * the balance rule's test only): two pages, best balanced by a break after the fourth table, not the first.
         */
        LARGE_PANEL_LAST,
        /**
         * One panel only (Enterobacterales) with every organism twice (20 rows): the table does not fit page 3 with the
         * key and the note, and there is no other table to move, so the key and the note go to page 4.
         */
        ONE_LARGE_TABLE
    }

    /**
     * The antibiogram for the period: the organism rows {@code rows} says (in the form's order, panels in the form's
     * order, the largest with 11 columns), first isolates "9,999", the cells as {@code cells} says, the period and
     * facility lines, the description, the illustrative line and the sources line, the longest short-range line, the
     * combined key of all 17 antibiotics in the reference list's order, and the note with its conditional sentences for
     * {@code unpanelled} and {@code excluded}.
     */
    static SummaryDocument.Antibiogram antibiogram(
            CultureExportSummary.Heading heading, Cells cells, Rows rows, long unpanelled, long excluded) {
        java.util.Map<String, ReferenceAntibiotic> byCode = new java.util.LinkedHashMap<>();
        referenceAntibiotics().forEach(row -> byCode.put(row.code(), row));
        List<SummaryDocument.AntibiogramTable> tables = new ArrayList<>();
        java.util.Set<String> inTables = new java.util.HashSet<>();
        int state = 0;
        List<FixturePanel> panels = new ArrayList<>(PANELS);
        if (rows == Rows.EVERY_PANEL_TWICE) {
            panels.addAll(PANELS);
        } else if (rows == Rows.LARGE_PANEL_LAST) {
            panels.add(panels.removeFirst());
        } else if (rows == Rows.ONE_LARGE_TABLE) {
            panels = List.of(PANELS.getFirst());
        }
        for (FixturePanel panel : panels) {
            List<SummaryDocument.AntibioticColumn> columns = new ArrayList<>();
            for (String code : panel.antibiotics()) {
                columns.add(new SummaryDocument.AntibioticColumn(
                        code, AntibiogramCells.awareWord(byCode.get(code).aware())));
                inTables.add(code);
            }
            List<String> organisms = new ArrayList<>(
                    rows == Rows.FIRST_OF_EACH ? panel.organisms().subList(0, 1) : panel.organisms());
            if (rows == Rows.ONE_LARGE_TABLE) {
                organisms.addAll(panel.organisms());
            }
            List<SummaryDocument.OrganismRow> organismRows = new ArrayList<>();
            for (String organism : organisms) {
                List<AntibiogramCells.CellText> texts = new ArrayList<>();
                for (String code : panel.antibiotics()) {
                    texts.add(AntibiogramCells.cell(
                            cells == Cells.WIDEST ? widestCell(code) : everyStateCell(code, state++)));
                }
                organismRows.add(new SummaryDocument.OrganismRow(
                        AntibiogramCells.organismRuns(organism), NumberText.count(9_999), texts));
            }
            tables.add(new SummaryDocument.AntibiogramTable(panel.label(), columns, organismRows, null));
        }
        List<SummaryDocument.KeyEntry> key = new ArrayList<>();
        for (ReferenceAntibiotic row : byCode.values()) {
            if (inTables.contains(row.code())) {
                key.add(new SummaryDocument.KeyEntry(
                        row.code(),
                        row.name(),
                        AntibiogramCells.awareWord(row.aware()),
                        URINE_ONLY.contains(row.code())));
            }
        }
        return new SummaryDocument.Antibiogram(
                List.of(SummaryPdf.periodLine(heading.firstDay(), heading.lastDay()), SummaryPdf.facilityLine(heading)),
                intro(),
                // The longest short-range line ("... Choose a longer custom range (up to 366 days)."), at 358 days.
                SummaryDocument.Text.words(AntibiogramCells.shortRangeLine(mostlyTooFew(), 358)),
                tables,
                null,
                key,
                SummaryDocument.Text.words(AntibiogramCells.note(unpanelled, excluded)));
    }

    /** The description, the illustrative-panel line and the sources line, as words. */
    static List<SummaryDocument.Text> intro() {
        return List.of(
                SummaryDocument.Text.words(AntibiogramCells.DESCRIPTION),
                SummaryDocument.Text.words(AntibiogramCells.ILLUSTRATIVE_PANEL_LINE),
                SummaryDocument.Text.words(
                        AntibiogramCells.sourcesLine("CLSI M100, 36th edition", "WHO AWaRe classification, 2025")));
    }

    /** The widest cell: "100.0%" over "9,999". */
    static AmrSummaries.AntibiogramCell widestCell(String code) {
        return new AmrSummaries.AntibiogramCell(code, "PERCENT", 9_999, 9_999, 0, 0, 1.0);
    }

    /**
     * Every state in turn: a percentage over 9,999, "Too few" over 29 (with S, I and R counts that are never
     * printed), "No results" (two lines in its cell), and the dash.
     */
    static AmrSummaries.AntibiogramCell everyStateCell(String code, int index) {
        return switch (index % 4) {
            case 0 -> widestCell(code);
            case 1 -> new AmrSummaries.AntibiogramCell(code, "TOO_FEW_ISOLATES", 29, 17, 5, 7, null);
            case 2 -> new AmrSummaries.AntibiogramCell(code, "NO_RESULTS", 0, 0, 0, 0, null);
            default -> new AmrSummaries.AntibiogramCell(code, "NOT_ON_PANEL", 3, 1, 1, 1, null);
        };
    }

    /** An antibiogram whose cells are mostly under the minimum, for the short-range line. */
    private static AmrSummaries.Antibiogram mostlyTooFew() {
        return new AmrSummaries.Antibiogram(
                AmrSummaries.MIN_ISOLATES,
                "CLSI M100, 36th edition",
                "WHO AWaRe classification, 2025",
                true,
                0,
                0,
                List.of(new AmrSummaries.AntibiogramPanel(
                        "ENTEROBACTERALES",
                        "Enterobacterales",
                        List.of(new AmrSummaries.AntibiogramLabelPart("Enterobacterales", false)),
                        List.of(),
                        List.of(new AmrSummaries.AntibiogramRow(
                                "ESCHERICHIA_COLI",
                                "Escherichia coli",
                                12,
                                List.of(new AmrSummaries.AntibiogramCell(
                                        "CIP", "TOO_FEW_ISOLATES", 12, 9, 1, 2, null)))))));
    }

    /** The reference list's codes in its fixed order: the key's order ({@code CultureSummaryContent.of}). */
    static List<String> referenceCodes() {
        return referenceAntibiotics().stream().map(ReferenceAntibiotic::code).toList();
    }

    /**
     * The antibiogram as {@link AmrSummaries#antibiogram} gives it, made up from the invented panel: the panels and
     * organisms {@code rows} says, every organism with 9,999 first isolates, the cells as {@code cells} says (with the
     * S, I and R counts a real cell keeps), the breakpoint and AWaRe editions, the illustrative flag, and
     * {@code unpanelled} and {@code excluded} for the note.
     */
    static AmrSummaries.Antibiogram amrAntibiogram(Rows rows, Cells cells, long unpanelled, long excluded) {
        java.util.Map<String, ReferenceAntibiotic> byCode = new java.util.LinkedHashMap<>();
        referenceAntibiotics().forEach(row -> byCode.put(row.code(), row));
        List<FixturePanel> panels = new ArrayList<>(PANELS);
        if (rows == Rows.EVERY_PANEL_TWICE) {
            panels.addAll(PANELS);
        } else if (rows == Rows.LARGE_PANEL_LAST) {
            panels.add(panels.removeFirst());
        } else if (rows == Rows.ONE_LARGE_TABLE) {
            panels = List.of(PANELS.getFirst());
        }
        List<AmrSummaries.AntibiogramPanel> result = new ArrayList<>();
        int state = 0;
        for (FixturePanel panel : panels) {
            List<AmrSummaries.AntibiogramAntibiotic> antibiotics = new ArrayList<>();
            for (String code : panel.antibiotics()) {
                ReferenceAntibiotic reference = byCode.get(code);
                antibiotics.add(new AmrSummaries.AntibiogramAntibiotic(
                        code, reference.name(), reference.aware(), URINE_ONLY.contains(code)));
            }
            List<String> organisms = new ArrayList<>(
                    rows == Rows.FIRST_OF_EACH ? panel.organisms().subList(0, 1) : panel.organisms());
            if (rows == Rows.ONE_LARGE_TABLE) {
                organisms.addAll(panel.organisms());
            }
            List<AmrSummaries.AntibiogramRow> organismRows = new ArrayList<>();
            for (String organism : organisms) {
                List<AmrSummaries.AntibiogramCell> rowCells = new ArrayList<>();
                for (String code : panel.antibiotics()) {
                    rowCells.add(cells == Cells.WIDEST ? widestCell(code) : everyStateCell(code, state++));
                }
                organismRows.add(new AmrSummaries.AntibiogramRow(
                        organism.toUpperCase(java.util.Locale.ROOT).replace(' ', '_'), organism, 9_999, rowCells));
            }
            List<AmrSummaries.AntibiogramLabelPart> label = panel.label().stream()
                    .map(run -> new AmrSummaries.AntibiogramLabelPart(run.text(), run.italic()))
                    .toList();
            result.add(new AmrSummaries.AntibiogramPanel(
                    panel.antibiotics().getFirst() + "-" + result.size(),
                    label.stream()
                            .map(AmrSummaries.AntibiogramLabelPart::text)
                            .collect(java.util.stream.Collectors.joining()),
                    label,
                    antibiotics,
                    organismRows));
        }
        return new AmrSummaries.Antibiogram(
                AmrSummaries.MIN_ISOLATES,
                "CLSI M100, 36th edition",
                "WHO AWaRe classification, 2025",
                true,
                unpanelled,
                excluded,
                result);
    }
}
