package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods.Period;
import gy.gov.moh.nphrl.labplatform.analytics.WilsonInterval;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The <i>Summary</i> sheet of a Microbiology culture workbook (plan S3b.12): what was exported, the number of rows, and
 * the Microbiology dashboard's own KPI figures for the same period and facility ({@link AmrSummaries}, computed by the
 * dashboard's code in the export's snapshot), with the dashboard's wording ({@code amrKpiTiles}) and its rules: a rate
 * with no performed cultures is "{@value #NO_CULTURES}", a resistance share needs
 * {@value #MIN_ISOLATES} screened isolates. It says why counting the rows can differ from the resistance figures. No
 * identifier is part of it, and no text names, ranks or recommends an antibiotic (D51).
 *
 * @param heading department, facility, period and generation time
 * @param rows number of data rows
 * @param figures the dashboard's KPI figures
 */
record CultureExportSummary(Heading heading, long rows, AmrSummaries.Summary figures) {

    static final String TITLE = "Microbiology cultures export";

    /** As the on-screen banner writes it, full stop included (browser review S3b.12); S3.1 keeps its own text. */
    static final String SYNTHETIC_NOTICE = "Synthetic data, not for clinical use.";

    static final String ALL_FACILITIES = "All facilities";

    static final String NO_CULTURES = "No cultures";

    static final String NO_ISOLATES = "No isolates";

    static final String TOO_FEW_ISOLATES = "Too few isolates";

    /** Below this many screened isolates the dashboard gives no share (D64, the agreed fewer-than-30 rule). */
    static final int MIN_ISOLATES = 30;

    static final String POPULATION_ALL =
            "All cultures received in this period, whatever their result (rejected samples included), at all facilities";

    static final String POPULATION_FACILITY =
            "All cultures received in this period, whatever their result (rejected samples included), at this facility";

    static final String HOW_COUNTED = "Each patient's first isolate of each organism in the period is counted once,"
            + " across all facilities, as on the dashboard; it counts at the facility and in the month of its own sample."
            + " A culture listed in this file whose isolate repeats an organism the same patient already had earlier in"
            + " the period, at any facility, is not counted again, so counting the rows can give more resistant isolates"
            + " than the figures above.";

    static final String MINIMUM =
            "A share is given from 30 screened isolates, as on the dashboard; below that, only the counts.";

    /** The three priority phenotypes in the dashboard's order, each with the organisms it is counted among. */
    static final Map<String, String> PHENOTYPE_LABELS = Map.of(
            "ESBL", "ESBL among Enterobacterales",
            "CRE", "CRE among Enterobacterales",
            "MRSA", "MRSA among Staphylococcus aureus");

    static final List<String> PHENOTYPE_ORDER = List.of("ESBL", "CRE", "MRSA");

    static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    CultureExportSummary {
        Objects.requireNonNull(heading, "heading");
        Objects.requireNonNull(figures, "figures");
    }

    /**
     * What a culture export covers.
     *
     * @param departmentCode department code (file name)
     * @param departmentName department name
     * @param facility the facility the export is filtered to, or null for all facilities
     * @param period the period
     * @param generatedAt when the file was generated
     */
    record Heading(
            String departmentCode, String departmentName, FacilityName facility, Period period, Instant generatedAt) {

        Heading {
            Objects.requireNonNull(departmentCode, "departmentCode");
            Objects.requireNonNull(departmentName, "departmentName");
            Objects.requireNonNull(period, "period");
            Objects.requireNonNull(generatedAt, "generatedAt");
        }

        LocalDate firstDay() {
            return period.window().firstDay();
        }

        LocalDate lastDay() {
            return period.window().lastDay();
        }

        /** Generation time in Guyana, to the second. */
        LocalDateTime generatedAtGuyana() {
            return LocalDateTime.ofInstant(generatedAt.truncatedTo(ChronoUnit.SECONDS), GUYANA);
        }

        /**
         * "All facilities", or the facility as the screen writes it: code, en dash, name (never with an invisible
         * character; the name comes from {@code Facilities}).
         */
        String facilityText() {
            return facility == null ? ALL_FACILITIES : facility.code() + " – " + facility.name();
        }

        /**
         * The file name: {@code <department>-all-facilities-<first>-<last>.<extension>} nationally,
         * {@code <department>-<FACILITY CODE>-<first>-<last>.<extension>} for one facility. Facility codes are upper
         * case ({@code [A-Z0-9][A-Z0-9_-]{0,31}}), so they cannot collide with the lower-case {@code all-facilities}.
         */
        String fileName(String extension) {
            String scope = facility == null ? "all-facilities" : facility.code();
            return departmentCode + "-" + scope + "-" + firstDay() + "-" + lastDay() + "." + extension;
        }
    }

    /** A facility's code and its name as {@code Facilities} lists it. */
    record FacilityName(String code, String name) {

        FacilityName {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
        }
    }

    /** How a summary value is written. */
    enum Kind {
        /** Text (formula-guarded). */
        TEXT,
        /**
         * An explanation or note: text (formula-guarded) written with wrap text and top alignment in Excel, so a long
         * sentence stays inside its column.
         */
        NOTE,
        /** A whole number. */
        COUNT,
        /** A fraction in [0, 1], shown as a percentage. */
        PERCENT,
        /** A Guyana calendar day. */
        DATE,
        /** A Guyana date and time. */
        DATE_TIME
    }

    /**
     * One line of the summary: a label and a value of {@code kind}.
     *
     * @param value {@link String}, {@link Long}, {@link Double}, {@link LocalDate} or {@link LocalDateTime}
     */
    record Line(String label, Kind kind, Object value) {

        Line {
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(value, "value");
        }
    }

    /** The heading lines, then the figures, in sheet order. */
    List<Line> lines() {
        List<Line> lines = new ArrayList<>();
        lines.add(new Line("Department", Kind.TEXT, heading.departmentName()));
        lines.add(new Line("Department code", Kind.TEXT, heading.departmentCode()));
        lines.add(new Line("Facility", Kind.TEXT, heading.facilityText()));
        lines.add(new Line("First day (Guyana)", Kind.DATE, heading.firstDay()));
        lines.add(new Line("Last day (Guyana)", Kind.DATE, heading.lastDay()));
        lines.add(new Line("Days", Kind.COUNT, heading.period().window().days()));
        lines.add(new Line("Generated at (Guyana time)", Kind.DATE_TIME, heading.generatedAtGuyana()));
        lines.add(new Line(
                "Cultures included", Kind.NOTE, heading.facility() == null ? POPULATION_ALL : POPULATION_FACILITY));
        lines.add(new Line("Rows", Kind.COUNT, rows));
        for (AmrSummaries.Kpi kpi : figures.kpis()) {
            switch (kpi.metric()) {
                case "amr.cultures" -> cultures(lines, kpi);
                case "amr.positivity" ->
                    rate(
                            lines,
                            capitalise(culturesOf(kpi.specimen())) + " positive",
                            "number positive",
                            culturesOf(kpi.specimen()),
                            kpi);
                case "amr.contamination" ->
                    // Contamination is always over performed blood cultures (plan Stage 3b definitions).
                    rate(
                            lines,
                            "Blood cultures possibly contaminated",
                            "number possibly contaminated",
                            "blood cultures",
                            kpi);
                case "amr.priority_resistance" -> phenotypes(lines, kpi);
                default -> throw new IllegalStateException("A dashboard KPI the culture summary cannot write.");
            }
        }
        lines.add(new Line("Resistance figures, how they are counted", Kind.NOTE, HOW_COUNTED));
        lines.add(new Line("Resistance figures, minimum", Kind.NOTE, MINIMUM));
        return lines;
    }

    private static void cultures(List<Line> lines, AmrSummaries.Kpi kpi) {
        AmrSummaries.Count count = require(kpi.count());
        long rejected = count.categories().stream()
                .filter(category -> category.category().equals("REJECTED"))
                .mapToLong(AmrSummaries.Category::count)
                .sum();
        String noun = capitalise(culturesOf(kpi.specimen()));
        lines.add(new Line(noun + " received", Kind.COUNT, count.count()));
        lines.add(new Line(noun + " performed", Kind.COUNT, Math.max(0, count.count() - rejected)));
        lines.add(new Line(noun + " rejected (not cultured)", Kind.COUNT, rejected));
    }

    private static void rate(List<Line> lines, String label, String numeratorLabel, String noun, AmrSummaries.Kpi kpi) {
        AmrSummaries.Rate rate = require(kpi.rate());
        boolean none = rate.denominator() == 0 || rate.rate() == null;
        lines.add(none ? new Line(label, Kind.TEXT, NO_CULTURES) : new Line(label, Kind.PERCENT, rate.rate()));
        lines.add(bound(label + ", 95% interval, lower", none, rate.lower()));
        lines.add(bound(label + ", 95% interval, upper", none, rate.upper()));
        lines.add(new Line(label + ", " + numeratorLabel, Kind.COUNT, rate.numerator()));
        lines.add(new Line(label + ", " + noun + " performed", Kind.COUNT, rate.denominator()));
        // The API's own mark (WilsonInterval: 0 < n < 30; false with no cultures, which read "No cultures").
        if (rate.lowConfidence()) {
            lines.add(new Line(
                    label + ", note",
                    Kind.NOTE,
                    "Fewer than " + WilsonInterval.LOW_CONFIDENCE_BELOW + " performed " + noun
                            + ": the interval is wide."));
        }
    }

    private static Line bound(String label, boolean none, Double value) {
        return none || value == null ? new Line(label, Kind.TEXT, NO_CULTURES) : new Line(label, Kind.PERCENT, value);
    }

    private static void phenotypes(List<Line> lines, AmrSummaries.Kpi kpi) {
        List<AmrSummaries.Phenotype> shares = require(kpi.phenotypes());
        for (AmrSummaries.Phenotype share : shares) {
            if (!PHENOTYPE_LABELS.containsKey(share.phenotype())) {
                throw new IllegalStateException("A priority phenotype the culture summary cannot write.");
            }
        }
        for (String phenotype : PHENOTYPE_ORDER) {
            AmrSummaries.Phenotype share = shares.stream()
                    .filter(candidate -> candidate.phenotype().equals(phenotype))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("A priority phenotype is missing from the figures."));
            String label = PHENOTYPE_LABELS.get(phenotype);
            String state = state(share);
            lines.add(state == null ? new Line(label, Kind.PERCENT, share.share()) : new Line(label, Kind.TEXT, state));
            lines.add(
                    state == null
                            ? new Line(label + ", 95% interval, lower", Kind.PERCENT, share.lower())
                            : new Line(label + ", 95% interval, lower", Kind.TEXT, state));
            lines.add(
                    state == null
                            ? new Line(label + ", 95% interval, upper", Kind.PERCENT, share.upper())
                            : new Line(label + ", 95% interval, upper", Kind.TEXT, state));
            lines.add(new Line(label + ", resistant", Kind.COUNT, share.resistant()));
            lines.add(new Line(label + ", screened", Kind.COUNT, share.screened()));
            lines.add(new Line(label + ", not screened", Kind.COUNT, share.notScreened()));
        }
    }

    /**
     * The dashboard tile's state: "No isolates" with none screened or unscreened; "Too few isolates" below
     * {@value #MIN_ISOLATES} screened (the API's {@code tooFewIsolates}, D64, D65); null when the share is given.
     */
    static String state(AmrSummaries.Phenotype share) {
        if (share.screened() == 0 && share.notScreened() == 0) {
            return NO_ISOLATES;
        }
        if (share.tooFewIsolates() || share.share() == null || share.screened() < MIN_ISOLATES) {
            return TOO_FEW_ISOLATES;
        }
        return null;
    }

    /** "blood cultures", "urine cultures", "cultures of other specimens", or "cultures" (no specimen limit). */
    static String culturesOf(String specimen) {
        if (specimen == null) {
            return "cultures";
        }
        return switch (specimen) {
            case "BLOOD" -> "blood cultures";
            case "URINE" -> "urine cultures";
            case "OTHER" -> "cultures of other specimens";
            default -> throw new IllegalStateException("A specimen group the culture summary cannot write.");
        };
    }

    private static String capitalise(String text) {
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    private static <T> T require(T figure) {
        if (figure == null) {
            throw new IllegalStateException("A dashboard KPI without the figures of its metric.");
        }
        return figure;
    }
}
