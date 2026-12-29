package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Range;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * The organisms of Microbiology over one period (plan S3b.15, "Figures" and "API"): first isolates per organism and
 * specimen group, over the period and per calendar month, for the "Top organisms" table and the "Organisms over time"
 * chart, in one answer. Returned by {@code GET /api/v1/metrics/amr.organisms}.
 *
 * <p><b>Four deduplication keys.</b> Every count is of first isolates (S3b.7: the isolate of the sample received first,
 * then the lowest result id, then the lowest position, over the period and every facility, before any facility filter);
 * only the partition differs:
 *
 * <ul>
 *   <li>{@code all} of a period figure: once per patient and organism over the period (the {@code amr.top_organisms}
 *       key);
 *   <li>{@code blood}, {@code urine}, {@code other} of a period figure: once per patient, organism and specimen group;
 *   <li>{@code all} of a month figure: once per patient, organism and Guyana calendar month;
 *   <li>{@code blood}, {@code urine}, {@code other} of a month figure: once per patient, organism, specimen group and
 *       month.
 * </ul>
 *
 * So blood, urine and other need not add up to all, and the months need not add up to the period.
 *
 * <p>Aggregates only: no patient code, accession number, patient key or row id. Figures only: organisms are counted
 * and ranked; no antibiotic is named, ranked or recommended (D51).
 *
 * @param metric always {@code amr.organisms}
 * @param department department code ({@code micro})
 * @param range the period
 * @param facility the facility code the figures are filtered to, or null for every facility (national)
 * @param total period keys: the sum of {@code organisms[].total}, field by field
 * @param months every calendar month the period touches, clipped to it, in order
 * @param organisms every organism with a non-zero field in its {@code total} or in any {@code byMonth} entry, by
 *     {@code total.all} (highest first), then name, then code
 * @param topFive per specimen view, the codes of at most five organisms with a period count above 0 in it
 */
@Schema(
        name = "AmrOrganismsResult",
        description = "First isolates per organism of Microbiology over one period, by specimen group (blood, urine,"
                + " other) and by calendar month, for the top-organisms table and the organisms-over-time chart. Each"
                + " count is of first isolates, deduplicated nationally before any facility filter: all specimens once"
                + " per patient and organism, blood, urine and other once per patient, organism and specimen group,"
                + " so they need not add up to all; month figures once per patient, organism (and specimen group) and"
                + " month, so the months need not add up to the period. Aggregates only, never patient identifiers;"
                + " no antibiotic is named or ranked.",
        requiredProperties = {"metric", "department", "range", "facility", "total", "months", "organisms", "topFive"})
record AmrOrganismsResponse(
        @Schema(allowableValues = {"amr.organisms"}) String metric,

        @Schema(description = "Department code") String department,

        Range range,

        @Schema(
                types = {"string", "null"},
                description = "The facility code the figures are filtered to, or null for every facility (national)")
        String facility,

        @Schema(description = "Period keys: first isolates of the period; the sum of organisms[].total, field by field")
        SpecimenCounts total,

        @Schema(description = "Every calendar month the period touches, clipped to the period, in order")
        List<OrganismMonth> months,

        @Schema(
                description = "Every organism with a non-zero count in its total or in any byMonth entry (with a"
                        + " facility chosen, an organism may have month counts and a total of zeros), by total.all"
                        + " (highest first), then name, then code")
        List<OrganismCounts> organisms,

        @Schema(description = "Per specimen view, the organisms the chart draws: at most five codes each")
        TopFive topFive) {

    static final String METRIC = "amr.organisms";

    AmrOrganismsResponse {
        Objects.requireNonNull(metric, "metric");
        Objects.requireNonNull(department, "department");
        Objects.requireNonNull(range, "range");
        Objects.requireNonNull(total, "total");
        Objects.requireNonNull(topFive, "topFive");
        months = List.copyOf(months);
        organisms = List.copyOf(organisms);
    }

    /**
     * First isolates by specimen: {@code all} across specimens, {@code blood}, {@code urine} and {@code other} within
     * each specimen group, so they need not add up to {@code all}. Which deduplication key applies (period or month)
     * depends on where the counts are used.
     */
    @Schema(
            name = "AmrSpecimenCounts",
            description = "First isolates: all across specimens; blood, urine and other within each specimen group, so"
                    + " they need not add up to all. Period keys in a total, per-month keys in a month figure.",
            requiredProperties = {"all", "blood", "urine", "other"})
    record SpecimenCounts(
            @Schema(minimum = "0", description = "Across specimens: a patient counts once per organism")
            long all,

            @Schema(minimum = "0", description = "Blood: a patient counts once per organism within blood")
            long blood,

            @Schema(minimum = "0", description = "Urine: a patient counts once per organism within urine")
            long urine,

            @Schema(
                    minimum = "0",
                    description = "Every other specimen: a patient counts once per organism within other specimens")
            long other) {

        static final SpecimenCounts ZERO = new SpecimenCounts(0, 0, 0, 0);

        SpecimenCounts {
            if (all < 0 || blood < 0 || urine < 0 || other < 0) {
                throw new IllegalArgumentException("counts must be non-negative");
            }
        }

        /** These counts plus {@code more}, field by field. */
        SpecimenCounts plus(SpecimenCounts more) {
            return new SpecimenCounts(
                    all + more.all(), blood + more.blood(), urine + more.urine(), other + more.other());
        }

        /** True when any field is above 0. */
        boolean anyAboveZero() {
            return all > 0 || blood > 0 || urine > 0 || other > 0;
        }
    }

    /**
     * One calendar month of the period.
     *
     * @param key {@code YYYY-MM}
     * @param firstDay first day of the month within the period
     * @param lastDay last day of the month within the period
     * @param total per-month keys: the sum of the organisms' {@code byMonth} entries for this month
     */
    @Schema(
            name = "AmrOrganismMonth",
            description = "One calendar month the period touches, clipped to the period",
            requiredProperties = {"key", "firstDay", "lastDay", "total"})
    record OrganismMonth(
            @Schema(description = "Month YYYY-MM (Guyana calendar month of the sample's received time)")
            String key,

            @Schema(format = "date", description = "First day of the month within the period")
            LocalDate firstDay,

            @Schema(format = "date", description = "Last day of the month within the period")
            LocalDate lastDay,

            @Schema(
                    description = "Per-month keys (once per patient, organism and month; blood, urine and other also"
                            + " within the specimen group): the sum of the organisms' byMonth entries for this month")
            SpecimenCounts total) {

        OrganismMonth {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(firstDay, "firstDay");
            Objects.requireNonNull(lastDay, "lastDay");
            Objects.requireNonNull(total, "total");
        }
    }

    /**
     * One organism's first isolates.
     *
     * @param code organism code
     * @param name the organism's label in the newest form version that lists it
     * @param total period keys
     * @param byMonth per-month keys; same length and order as {@code months}
     */
    @Schema(
            name = "AmrOrganismCounts",
            description = "One organism's first isolates, over the period and per month",
            requiredProperties = {"code", "name", "total", "byMonth"})
    record OrganismCounts(
            @Schema(description = "Organism code") String code,

            @Schema(description = "Organism name (the label in the newest form version that lists it)")
            String name,

            @Schema(
                    description = "Period keys: all once per patient and organism over the period (as"
                            + " amr.top_organisms); blood, urine and other once per patient and organism within the"
                            + " specimen group")
            SpecimenCounts total,

            @Schema(
                    description = "Per-month keys, one entry per month of months (same length and order): all once per"
                            + " patient, organism and month; blood, urine and other also within the specimen group")
            List<SpecimenCounts> byMonth) {

        OrganismCounts {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(total, "total");
            byMonth = List.copyOf(byMonth);
        }
    }

    /**
     * The organisms the chart draws per specimen view: at most five codes each, with a period count above 0 in that
     * view, by that count (highest first), then name, then code.
     */
    @Schema(
            name = "AmrTopFive",
            description = "Per specimen view, at most five organism codes with a period count above 0 in it (total.all,"
                    + " total.blood or total.urine), by that count (highest first), then name, then code",
            requiredProperties = {"all", "blood", "urine"})
    record TopFive(
            @Schema(description = "Ranked by total.all") List<String> all,

            @Schema(description = "Ranked by total.blood") List<String> blood,

            @Schema(description = "Ranked by total.urine") List<String> urine) {

        TopFive {
            all = List.copyOf(all);
            blood = List.copyOf(blood);
            urine = List.copyOf(urine);
        }
    }
}
