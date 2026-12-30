package gy.gov.moh.nphrl.labplatform.analytics;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The AMR dashboard's KPI row as plain figures (plan S3b.12), for other modules that must state exactly the dashboard's
 * numbers: the Microbiology culture export's summary. Computed by the dashboard's own code ({@code internal}), so no AMR
 * formula exists outside the analytics module; the records below are copies of the internal answer, field by field.
 *
 * <p>Aggregates only: no patient code, accession number, patient key, result id or sample id. Figures only: no
 * antibiotic is ranked or recommended (D51); {@link #antibiogram} names antibiotics only as reference data, in a fixed
 * order that never depends on a figure.
 */
public interface AmrSummaries {

    /**
     * The department's AMR dashboard KPI row for the export's period, nationally ({@code facilityCode} null) or for one
     * active facility. Runs in the caller's REPEATABLE READ transaction; opens none of its own.
     *
     * @param departmentId a department whose dashboard is an AMR dashboard
     * @param period the period the caller's rows cover (already parsed; never parsed again)
     * @param facilityCode an active facility's code, or null for every facility
     * @throws org.springframework.security.access.AccessDeniedException (403) without {@code DASHBOARD_READ} there
     * @throws org.springframework.web.ErrorResponseException 404 for an unknown department or an unknown or inactive
     *     facility
     * @throws IllegalStateException outside a REPEATABLE READ transaction, or when the department's dashboard is not an
     *     AMR dashboard
     */
    Summary summarise(UUID departmentId, ReportingPeriods.Period period, String facilityCode);

    /**
     * The fewer-than-30 rule (agreed with the head of Microbiology, CLSI M39; D64): below this many tested (or
     * screened) first isolates no AMR share is given. The one definition of the number; the AMR figures use it too.
     */
    int MIN_ISOLATES = 30;

    /**
     * The cultures received by Guyana calendar month (plan S3.10, the PDF summary): {@code amr.cultures} grouped by month,
     * exactly as {@code GET /api/v1/metrics/amr.cultures?groupBy=month&facility=} answers it, nationally
     * ({@code facilityCode} null) or for one active facility. The metric and grouping are fixed; the caller chooses
     * none. The same checks as {@link #summarise}, in the same order, and the same transaction rule: runs in the
     * caller's REPEATABLE READ transaction and opens none.
     *
     * @param departmentId a department whose dashboard is an AMR dashboard
     * @param period the period (already parsed; never parsed again)
     * @param facilityCode an active facility's code, or null for every facility
     * @return one month per calendar month touching the period, in order, zero months included
     * @throws org.springframework.security.access.AccessDeniedException (403) without {@code DASHBOARD_READ} there
     * @throws org.springframework.web.ErrorResponseException 404 for an unknown department or an unknown or inactive
     *     facility
     * @throws IllegalStateException outside a REPEATABLE READ transaction, or when the department's dashboard is not an
     *     AMR dashboard
     */
    List<Month> culturesByMonth(UUID departmentId, ReportingPeriods.Period period, String facilityCode);

    /**
     * The cumulative antibiogram (plan S3b.13 and D101, the Microbiology PDF's third page): {@code amr.antibiogram}
     * exactly as {@code GET /api/v1/metrics/amr.antibiogram?facility=} answers it, nationally ({@code facilityCode}
     * null) or for one active facility, copied field by field. The same checks as {@link #summarise}, in the same
     * order, and the same transaction rule: runs in the caller's REPEATABLE READ transaction and opens none.
     *
     * <p>The fewer-than-30 rule is already applied: a cell below {@link Antibiogram#minimumTested()} has no share.
     * Antibiotic names are the reference list's, the one place an export may take a name from (plan S3b.13, "Exports
     * and the PDF"). Panels, organisms and antibiotics keep their fixed order, which never depends on any figure.
     *
     * @param departmentId a department whose dashboard is an AMR dashboard
     * @param period the period (already parsed; never parsed again)
     * @param facilityCode an active facility's code, or null for every facility
     * @throws org.springframework.security.access.AccessDeniedException (403) without {@code DASHBOARD_READ} there
     * @throws org.springframework.web.ErrorResponseException 404 for an unknown department or an unknown or inactive
     *     facility
     * @throws IllegalStateException outside a REPEATABLE READ transaction, or when the department's dashboard is not an
     *     AMR dashboard
     */
    Antibiogram antibiogram(UUID departmentId, ReportingPeriods.Period period, String facilityCode);

    /**
     * {@link #antibiogram}: the figures of {@code amr.antibiogram} without the request's echo.
     *
     * @param minimumTested the fewest tested first isolates a share is given for
     * @param breakpoints the breakpoint edition of the current form version's panels; null without panels
     * @param awareEdition the WHO AWaRe edition the groups come from
     * @param illustrativePanel true while the current form version marks its panel as invented
     * @param unpanelledFirstIsolates first isolates of organisms without a panel (not listed)
     * @param excludedNonUrine letters for urine-only antibiotics on first isolates that are not urine (not counted)
     * @param panels every panel of the current form version, in its order, even without organisms
     */
    record Antibiogram(
            int minimumTested,
            String breakpoints,
            String awareEdition,
            boolean illustrativePanel,
            long unpanelledFirstIsolates,
            long excludedNonUrine,
            List<AntibiogramPanel> panels) {

        public Antibiogram {
            Objects.requireNonNull(awareEdition, "awareEdition");
            if (minimumTested < MIN_ISOLATES) {
                throw new IllegalArgumentException("minimumTested is below the AMR minimum");
            }
            panels = List.copyOf(panels);
            for (AntibiogramPanel panel : panels) {
                for (AntibiogramRow row : panel.organisms()) {
                    for (AntibiogramCell cell : row.cells()) {
                        if (cell.susceptibleShare() != null && cell.tested() < minimumTested) {
                            throw new IllegalArgumentException("no share below the minimum tested");
                        }
                    }
                }
            }
        }
    }

    /** One organism group's table: its caption (as runs and joined), its antibiotic columns and its organisms. */
    record AntibiogramPanel(
            String group,
            String label,
            List<AntibiogramLabelPart> labelParts,
            List<AntibiogramAntibiotic> antibiotics,
            List<AntibiogramRow> organisms) {

        public AntibiogramPanel {
            Objects.requireNonNull(group, "group");
            Objects.requireNonNull(label, "label");
            labelParts = List.copyOf(labelParts);
            antibiotics = List.copyOf(antibiotics);
            organisms = List.copyOf(organisms);
        }
    }

    /** One run of a caption: its text and whether it is set in italics. */
    record AntibiogramLabelPart(String text, boolean italic) {

        public AntibiogramLabelPart {
            Objects.requireNonNull(text, "text");
        }
    }

    /** One column: the antibiotic's code, reference name, WHO AWaRe group and whether it counts urine isolates only. */
    record AntibiogramAntibiotic(String code, String name, String awareGroup, boolean urineOnly) {

        public AntibiogramAntibiotic {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(awareGroup, "awareGroup");
        }
    }

    /** One organism's row: its first isolates and one cell per antibiotic column, in the same order. */
    record AntibiogramRow(String code, String name, long firstIsolates, List<AntibiogramCell> cells) {

        public AntibiogramRow {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
            cells = List.copyOf(cells);
        }
    }

    /**
     * One cell: {@code PERCENT}, {@code TOO_FEW_ISOLATES}, {@code NO_RESULTS} or {@code NOT_ON_PANEL}, with the counts;
     * the share is set exactly in a {@code PERCENT} cell.
     */
    record AntibiogramCell(
            String antibiotic,
            String state,
            long tested,
            long susceptible,
            long intermediate,
            long resistant,
            Double susceptibleShare) {

        public AntibiogramCell {
            Objects.requireNonNull(antibiotic, "antibiotic");
            Objects.requireNonNull(state, "state");
            if ((susceptibleShare != null) != state.equals("PERCENT")) {
                throw new IllegalArgumentException("a share exactly in a PERCENT cell");
            }
        }
    }

    /**
     * One calendar month of {@link #culturesByMonth}.
     *
     * @param key the month, {@code YYYY-MM}
     * @param firstDay the first day of the month inside the period
     * @param lastDay the last day of the month inside the period
     * @param count cultures received in those days (REJECTED included, as the "Cultures received" KPI counts them)
     */
    record Month(String key, LocalDate firstDay, LocalDate lastDay, long count) {

        public Month {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(firstDay, "firstDay");
            Objects.requireNonNull(lastDay, "lastDay");
        }
    }

    /** The KPIs of the department's dashboard file, in file order. */
    record Summary(List<Kpi> kpis) {

        public Summary {
            kpis = List.copyOf(kpis);
        }
    }

    /**
     * One KPI of the department's dashboard file, with its figures; exactly one of the figure fields is set.
     *
     * @param metric the metric name, e.g. {@code amr.positivity}
     * @param label the KPI's label in the dashboard file
     * @param specimen the specimen group the KPI is limited to in the dashboard file, or null
     * @param count {@code amr.cultures}
     * @param rate {@code amr.positivity} and {@code amr.contamination}
     * @param phenotypes {@code amr.priority_resistance}, one per priority phenotype
     */
    record Kpi(String metric, String label, String specimen, Count count, Rate rate, List<Phenotype> phenotypes) {

        public Kpi {
            Objects.requireNonNull(metric, "metric");
            Objects.requireNonNull(label, "label");
            phenotypes = phenotypes == null ? null : List.copyOf(phenotypes);
            int set = (count == null ? 0 : 1) + (rate == null ? 0 : 1) + (phenotypes == null ? 0 : 1);
            if (set != 1) {
                throw new IllegalArgumentException("exactly one figure field is set");
            }
        }
    }

    /** {@code amr.cultures}: every culture received, with its count per culture category (REJECTED included). */
    record Count(long count, List<Category> categories) {

        public Count {
            categories = List.copyOf(categories);
        }
    }

    /** Cultures recorded with one category. */
    record Category(String category, long count) {}

    /**
     * {@code amr.positivity} and {@code amr.contamination}: Wilson 95% bounds; rate and bounds null with a zero
     * denominator.
     */
    record Rate(long numerator, long denominator, Double rate, Double lower, Double upper, boolean lowConfidence) {}

    /** {@code amr.priority_resistance}, one per phenotype; share and bounds null exactly when {@code tooFewIsolates}. */
    record Phenotype(
            String phenotype,
            long resistant,
            long screened,
            long notScreened,
            Double share,
            Double lower,
            Double upper,
            boolean tooFewIsolates) {

        public Phenotype {
            Objects.requireNonNull(phenotype, "phenotype");
            if ((share == null) != tooFewIsolates
                    || (lower == null) != tooFewIsolates
                    || (upper == null) != tooFewIsolates) {
                throw new IllegalArgumentException("the share and its bounds are null exactly when too few isolates");
            }
        }
    }
}
