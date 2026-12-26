package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.WilsonInterval;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Range;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Rate;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * One AMR metric over one period (plan S3b.7): the value over the whole period and optionally a series. Aggregates
 * only: no patient code, accession number, patient key, result id or sample id. Figures only: no antibiotic is named,
 * ranked or recommended (D51). Full precision; the frontend rounds.
 *
 * <p>Returned by {@code GET /api/v1/metrics/amr.*} and inside the Microbiology dashboard's KPIs (S3b.9a).
 *
 * @param metric the metric name, e.g. {@code amr.positivity}
 * @param department department code ({@code micro})
 * @param range the period
 * @param facility the facility code the figures are filtered to, or null for every facility (national)
 * @param specimen the specimen group the cultures are limited to (a dashboard KPI, S3b.9a), or null for every specimen
 * @param groupBy the grouping of {@code series}, or null
 * @param value the value over the whole period (for the facility, if filtered)
 * @param series one point per month, facility, specimen group or organism, in order; empty without {@code groupBy}
 */
@Schema(
        name = "AmrMetricResult",
        description = "One AMR metric of Microbiology over one period: the value, and optionally a series by month,"
                + " facility, specimen group or organism. Aggregates only, never patient identifiers; figures only, no"
                + " antibiotic is named or recommended.",
        requiredProperties = {"metric", "department", "range", "facility", "specimen", "groupBy", "value", "series"})
record AmrMetricResponse(
        @Schema(
                allowableValues = {
                    "amr.cultures",
                    "amr.positivity",
                    "amr.contamination",
                    "amr.priority_resistance",
                    "amr.top_organisms"
                })
        String metric,

        @Schema(description = "Department code") String department,

        Range range,

        @Schema(
                types = {"string", "null"},
                description = "The facility code the figures are filtered to, or null for every facility (national)")
        String facility,

        @Schema(
                types = {"string", "null"},
                description = "The specimen group the cultures are limited to (BLOOD, URINE or OTHER; a dashboard"
                        + " KPI), or null for every specimen")
        String specimen,

        @Schema(
                types = {"string", "null"},
                description = "Grouping of series: month, facility, specimen or organism; null for a single value")
        String groupBy,

        @Schema(description = "The value over the whole period")
        AmrValue value,

        @Schema(description = "One point per month, facility, specimen group or organism; empty without groupBy")
        List<AmrPoint> series) {

    AmrMetricResponse {
        series = List.copyOf(series);
    }

    /**
     * One point of a series.
     *
     * @param key month {@code YYYY-MM}, facility code ({@link AmrFigures#NO_FACILITY} for cultures without one),
     *     specimen group or organism code
     * @param label facility, specimen group or organism name; null for months
     * @param firstDay first day of a month within the period (null for other groupings)
     * @param lastDay last day of a month within the period (null for other groupings)
     */
    @Schema(
            name = "AmrPoint",
            description = "One point of an AMR series",
            requiredProperties = {"key", "label", "firstDay", "lastDay", "value"})
    record AmrPoint(
            @Schema(
                    description = "Month YYYY-MM, facility code (_NONE for cultures whose sample names no facility),"
                            + " specimen group (BLOOD, URINE, OTHER) or organism code")
            String key,

            @Schema(
                    types = {"string", "null"},
                    description = "Facility, specimen group or organism name; null for months")
            String label,

            @Schema(
                    types = {"string", "null"},
                    format = "date",
                    description = "First day of the month within the period; null for other groupings")
            LocalDate firstDay,

            @Schema(
                    types = {"string", "null"},
                    format = "date",
                    description = "Last day of the month within the period; null for other groupings")
            LocalDate lastDay,

            AmrValue value) {}

    /**
     * The value of an AMR metric; the members of the metric's kind are set, the others null.
     *
     * @param count {@code amr.cultures}: cultures; {@code amr.top_organisms}: first isolates
     * @param categories {@code amr.cultures}: cultures per category, in the plan's order
     * @param rate {@code amr.positivity} and {@code amr.contamination}: the rate with its Wilson 95% interval (null
     *     rate and bounds when no culture was performed, "No cultures")
     * @param phenotypes {@code amr.priority_resistance}: one share per priority phenotype (ESBL, CRE, MRSA)
     */
    @Schema(
            name = "AmrValue",
            description = "The value of an AMR metric: the members of the metric's kind are set, the others null",
            requiredProperties = {"count", "categories", "rate", "phenotypes"})
    record AmrValue(
            @Schema(
                    types = {"integer", "null"},
                    format = "int64",
                    minimum = "0",
                    description = "amr.cultures: cultures; amr.top_organisms: first isolates")
            Long count,

            @Schema(
                    types = {"array", "null"},
                    description = "amr.cultures: cultures per category, in the fixed category order")
            List<CategoryCount> categories,

            @Schema(
                    types = {"object", "null"},
                    description = "amr.positivity and amr.contamination: the rate with its Wilson 95% interval;"
                            + " null rate and bounds when no culture was performed (No cultures)")
            Rate rate,

            @Schema(
                    types = {"array", "null"},
                    description = "amr.priority_resistance: one share per priority phenotype (ESBL, CRE, MRSA)")
            List<PhenotypeShare> phenotypes) {

        AmrValue {
            categories = categories == null ? null : List.copyOf(categories);
            phenotypes = phenotypes == null ? null : List.copyOf(phenotypes);
        }

        static AmrValue ofCultures(long count, List<CategoryCount> categories) {
            return new AmrValue(count, categories, null, null);
        }

        static AmrValue ofRate(Rate rate) {
            return new AmrValue(null, null, rate, null);
        }

        static AmrValue ofPhenotypes(List<PhenotypeShare> phenotypes) {
            return new AmrValue(null, null, null, phenotypes);
        }

        static AmrValue ofCount(long count) {
            return new AmrValue(count, null, null, null);
        }
    }

    /** Cultures recorded with one category. */
    @Schema(
            name = "AmrCategoryCount",
            description = "Cultures recorded with one category",
            requiredProperties = {"category", "count"})
    record CategoryCount(
            @Schema(
                    allowableValues = {
                        "NO_GROWTH",
                        "NO_SIGNIFICANT_GROWTH",
                        "MIXED_GROWTH",
                        "CONTAMINATED",
                        "ORGANISM_ISOLATED",
                        "REJECTED"
                    })
            String category,

            @Schema(minimum = "0") long count) {}

    /**
     * The share of screened first isolates with one phenotype (plan, "Phenotype share"), labelled "share of screened
     * isolates".
     *
     * @param phenotype {@code ESBL}, {@code CRE} or {@code MRSA}
     * @param resistant first isolates with the phenotype (numerator)
     * @param screened first isolates of organisms the phenotype applies to, with a complete screen (denominator)
     * @param notScreened first isolates of organisms the phenotype applies to, without a complete screen ("not
     *     screened"; outside the denominator)
     * @param share {@code resistant / screened}, or null when {@code tooFewIsolates}
     * @param lower Wilson 95% lower bound, or null when {@code tooFewIsolates}
     * @param upper Wilson 95% upper bound, or null when {@code tooFewIsolates}
     * @param tooFewIsolates true when fewer than {@value AmrFigures#MIN_ISOLATES} isolates were screened (zero
     *     included): the share is not given, shown as "Too few isolates" (the agreed fewer-than-30 rule, CLSI M39)
     */
    @Schema(
            name = "AmrPhenotypeShare",
            description = "The share of screened first isolates with one resistance phenotype, with the first isolates"
                    + " not screened counted apart. Null share and bounds when fewer than 30 isolates were screened"
                    + " (tooFewIsolates).",
            requiredProperties = {
                "phenotype",
                "resistant",
                "screened",
                "notScreened",
                "share",
                "lower",
                "upper",
                "tooFewIsolates"
            })
    record PhenotypeShare(
            @Schema(allowableValues = {"ESBL", "CRE", "MRSA"})
            String phenotype,

            @Schema(minimum = "0", description = "Screened first isolates with the phenotype")
            long resistant,

            @Schema(
                    minimum = "0",
                    description = "First isolates of organisms the phenotype applies to, with a complete screen")
            long screened,

            @Schema(
                    minimum = "0",
                    description = "First isolates of organisms the phenotype applies to, without a complete screen"
                            + " (not screened; outside the denominator)")
            long notScreened,

            @Schema(
                    types = {"number", "null"},
                    description = "resistant / screened; null when too few isolates")
            Double share,

            @Schema(
                    types = {"number", "null"},
                    description = "Wilson 95% lower bound; null when too few isolates")
            Double lower,

            @Schema(
                    types = {"number", "null"},
                    description = "Wilson 95% upper bound; null when too few isolates")
            Double upper,

            @Schema(description = "True when fewer than 30 first isolates were screened (zero included)")
            boolean tooFewIsolates) {

        PhenotypeShare {
            Objects.requireNonNull(phenotype, "phenotype");
            if (resistant < 0 || screened < 0 || notScreened < 0 || resistant > screened) {
                throw new IllegalArgumentException("counts must be non-negative and resistant at most screened");
            }
            if ((share == null) != tooFewIsolates
                    || (lower == null) != tooFewIsolates
                    || (upper == null) != tooFewIsolates) {
                throw new IllegalArgumentException("the share and its bounds are null exactly when too few isolates");
            }
        }

        /** The share, or the "too few isolates" flag below {@value AmrFigures#MIN_ISOLATES} screened isolates. */
        static PhenotypeShare of(String phenotype, long resistant, long screened, long notScreened) {
            if (screened < AmrFigures.MIN_ISOLATES) {
                return new PhenotypeShare(phenotype, resistant, screened, notScreened, null, null, null, true);
            }
            WilsonInterval interval = WilsonInterval.of(resistant, screened);
            return new PhenotypeShare(
                    phenotype,
                    resistant,
                    screened,
                    notScreened,
                    interval.rate(),
                    interval.lower(),
                    interval.upper(),
                    false);
        }
    }
}
