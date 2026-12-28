package gy.gov.moh.nphrl.labplatform.analytics.internal;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * The AMR metrics of Microbiology (plan Stage 3b, metric matrix; step S3b.7), exactly as the plan's definitions say.
 * Every one is computed from the raw rows on each request (never cached, like the QC metrics, D29), in one REPEATABLE
 * READ snapshot, and every one takes the facility filter. None of them names, ranks or recommends an antibiotic (D51).
 *
 * <ul>
 *   <li>{@link #CULTURES}: cultures (one Microbiology culture result per sample), every category, REJECTED included;
 *   <li>{@link #POSITIVITY}: performed cultures (every category but REJECTED) with ORGANISM_ISOLATED, Wilson 95%;
 *   <li>{@link #CONTAMINATION}: performed blood cultures recorded CONTAMINATED, Wilson 95%;
 *   <li>{@link #PRIORITY_RESISTANCE}: share of screened first isolates with ESBL, CRE and MRSA (one series each);
 *   <li>{@link #TOP_ORGANISMS}: first isolates per organism.
 * </ul>
 *
 * <p>Counting unit of the last two: the first isolate per patient and organism over the selected range, deduplicated
 * nationally before facility filtering and grouping (plan, "First isolate"; CLSI M39).
 */
enum AmrMetric {
    CULTURES("amr.cultures", EnumSet.of(AmrGrouping.MONTH, AmrGrouping.FACILITY, AmrGrouping.SPECIMEN)),
    POSITIVITY("amr.positivity", EnumSet.of(AmrGrouping.SPECIMEN, AmrGrouping.MONTH, AmrGrouping.FACILITY)),
    CONTAMINATION("amr.contamination", EnumSet.of(AmrGrouping.MONTH, AmrGrouping.FACILITY)),
    PRIORITY_RESISTANCE("amr.priority_resistance", EnumSet.of(AmrGrouping.MONTH, AmrGrouping.FACILITY)),
    TOP_ORGANISMS("amr.top_organisms", EnumSet.of(AmrGrouping.ORGANISM));

    private final String metricName;
    private final Set<AmrGrouping> groupings;

    AmrMetric(String metricName, Set<AmrGrouping> groupings) {
        this.metricName = metricName;
        this.groupings = Set.copyOf(groupings);
    }

    /** The public name, e.g. {@code amr.positivity}. */
    String metricName() {
        return metricName;
    }

    /** The groupings of the plan's metric matrix. */
    Set<AmrGrouping> groupings() {
        return groupings;
    }

    boolean supports(AmrGrouping grouping) {
        return groupings.contains(grouping);
    }

    /** True for the metrics counted in first isolates (deduplicated per patient and organism). */
    boolean countsFirstIsolates() {
        return this == PRIORITY_RESISTANCE || this == TOP_ORGANISMS;
    }

    /**
     * True for the metrics a dashboard KPI may limit to one specimen group (S3b.9a): the ones counted in cultures that
     * group by specimen ({@code DepartmentDashboards.SPECIMEN_METRICS}, tested to be equal).
     */
    boolean takesSpecimen() {
        return !countsFirstIsolates() && supports(AmrGrouping.SPECIMEN);
    }

    static Optional<AmrMetric> fromName(String name) {
        return Arrays.stream(values())
                .filter(metric -> metric.metricName.equals(name))
                .findFirst();
    }
}
