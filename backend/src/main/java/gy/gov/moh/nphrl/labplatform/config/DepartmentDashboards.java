package gy.gov.moh.nphrl.labplatform.config;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The dashboard section of each department file (department-config skill, plan S2.5): the KPI row and the charts,
 * each naming one metric of the analytics semantic layer, never SQL. Read and validated at startup with the rest of
 * the file; the analytics module computes the values ({@code GET /api/v1/departments/{code}/dashboard}).
 *
 * <p>Part of the config module's public API. Configuration, not data: it holds no patient information. Call inside the
 * caller's access scope: only departments the scope can see are answered.
 */
public interface DepartmentDashboards {

    /**
     * The AMR metrics of Microbiology (plan Stage 3b metric matrix, S3b.7), named by its dashboard file from S3b.9a. In
     * a dashboard file they are KPIs only: a dashboard holds either AMR KPIs only or none, an AMR KPI names no test (the
     * figures cover every culture test of the department), and the department has a test with isolates. Charts read
     * {@code GET /api/v1/metrics/amr.*} directly. The analytics AMR catalogue is tested to name exactly these.
     */
    Set<String> AMR_METRICS = Set.of(
            "amr.cultures", "amr.positivity", "amr.contamination", "amr.priority_resistance", "amr.top_organisms");

    /**
     * The metric vocabulary a department file may name (plan §2.8). {@code qc.precision} replaced {@code qc.cv} in
     * S2.5: a CV is only meaningful for one control lot and level, never pooled. S3b.9a added the {@link #AMR_METRICS}.
     * Adding a metric means Java code and tests in the analytics module first; the analytics catalogues are tested to
     * name exactly these.
     */
    Set<String> METRICS = Set.of(
            "results.volume",
            "results.positivity_rate",
            "results.tat_median",
            "results.tat_p90",
            "results.abnormal_rate",
            "qc.status",
            "qc.violations",
            "qc.precision",
            "amr.cultures",
            "amr.positivity",
            "amr.contamination",
            "amr.priority_resistance",
            "amr.top_organisms");

    /**
     * The specimen groups an AMR KPI may be limited to (S3b.9a, "blood-culture positivity"): the groups the AMR metrics
     * group by (plan Stage 3b), blood, urine and everything else.
     */
    List<String> SPECIMENS = List.of("BLOOD", "URINE", "OTHER");

    /** The AMR metrics a KPI may limit to one specimen group: the ones counted in cultures that group by specimen. */
    Set<String> SPECIMEN_METRICS = Set.of("amr.cultures", "amr.positivity");

    /** How a chart may group its values: Guyana day, Monday-based week, patient region, or test. */
    List<String> GROUP_BY = List.of("day", "week", "region", "test");

    /** Chart types (no pie charts: ui-standards). */
    Set<String> CHART_TYPES = Set.of("line", "bar");

    /**
     * How each metric can be grouped (plan S2.5): {@code results.*} every way, {@code qc.status} and
     * {@code qc.violations} by day, week or test (QC runs have no patient region), {@code qc.precision} not at all (one
     * series per lot). The single definition: the startup reader and the analytics catalogue both use it. The
     * {@link #AMR_METRICS} are absent on purpose: a dashboard file never charts them (their groupings are the metric
     * matrix's, served by {@code GET /api/v1/metrics/amr.*}).
     */
    Map<String, Set<String>> GROUPINGS = Map.of(
            "results.volume", Set.copyOf(GROUP_BY),
            "results.positivity_rate", Set.copyOf(GROUP_BY),
            "results.tat_median", Set.copyOf(GROUP_BY),
            "results.tat_p90", Set.copyOf(GROUP_BY),
            "results.abnormal_rate", Set.copyOf(GROUP_BY),
            "qc.status", Set.of("day", "week", "test"),
            "qc.violations", Set.of("day", "week", "test"),
            "qc.precision", Set.of());

    /** Metrics that can be compared with the previous period: {@code results.*} only. The single definition. */
    Set<String> COMPARABLE = Set.of(
            "results.volume",
            "results.positivity_rate",
            "results.tat_median",
            "results.tat_p90",
            "results.abnormal_rate");

    /** Whether {@code metric} (a name of {@link #METRICS}) can be grouped by {@code groupBy}. */
    static boolean supportsGrouping(String metric, String groupBy) {
        return GROUPINGS.getOrDefault(metric, Set.of()).contains(groupBy);
    }

    /** Whether {@code metric} (a name of {@link #METRICS}) can be compared with the previous period. */
    static boolean supportsComparison(String metric) {
        return COMPARABLE.contains(metric);
    }

    /** Whether {@code metric} is one of the {@link #AMR_METRICS}. */
    static boolean isAmr(String metric) {
        return AMR_METRICS.contains(metric);
    }

    /**
     * The dashboard of {@code departmentId}; empty when the current scope cannot see the department or it has no
     * configuration file.
     *
     * @throws IllegalStateException with no access scope (fail closed) or before the configuration is loaded
     */
    Optional<Dashboard> forDepartment(UUID departmentId);

    /**
     * Whether the department has a panel on the Director hub: its file's {@code hubPanel} flag (S3b.2), true when the
     * file leaves it out or the department has no file. Since S3b.10 Microbiology's panel is on: the hub builds it from
     * the AMR KPI row of its dashboard, never a generic panel from results metrics.
     *
     * @throws IllegalStateException before the configuration is loaded
     */
    boolean hubPanel(UUID departmentId);

    /**
     * Whether the department configures QC (S3b.10): its file has at least one {@code qc} test. False when the file has
     * no QC section, or the department has no file (QC lots come from configuration, so such a department never has
     * QC). The hub shows a department without QC with the QC state {@code NOT_CONFIGURED} and no QC tile.
     *
     * @throws IllegalStateException before the configuration is loaded
     */
    boolean qcConfigured(UUID departmentId);

    /**
     * One department's dashboard, in file order.
     *
     * @param kpis the KPI row
     * @param charts the charts
     */
    record Dashboard(List<Kpi> kpis, List<Chart> charts) {

        /** No KPIs and no charts (a department file without a dashboard section). */
        public static final Dashboard EMPTY = new Dashboard(List.of(), List.of());

        public Dashboard {
            kpis = List.copyOf(kpis);
            charts = List.copyOf(charts);
        }

        /**
         * True for an AMR dashboard (S3b.9a): its KPIs name {@link #AMR_METRICS}; the startup reader allows no other
         * entry next to them and no AMR chart.
         */
        public boolean amr() {
            return kpis.stream().anyMatch(kpi -> isAmr(kpi.metric()));
        }
    }

    /**
     * One KPI.
     *
     * @param metric a name out of {@link #METRICS}
     * @param label display label, sentence case
     * @param test a test code of the department, or null for every test
     * @param comparePrevious true to show the change against the previous period of the same length
     * @param ci true to show the 95% interval of a rate
     * @param specimen {@link #SPECIMEN_METRICS} only: the specimen group (out of {@link #SPECIMENS}) the figures are
     *     limited to (S3b.9a), or null for every specimen
     */
    record Kpi(String metric, String label, String test, boolean comparePrevious, boolean ci, String specimen) {

        public Kpi {
            Objects.requireNonNull(metric, "metric");
            Objects.requireNonNull(label, "label");
        }

        /** A KPI over every specimen (every KPI but an AMR one limited to a specimen group). */
        public Kpi(String metric, String label, String test, boolean comparePrevious, boolean ci) {
            this(metric, label, test, comparePrevious, ci, null);
        }
    }

    /**
     * One chart.
     *
     * @param type {@code line} or {@code bar}
     * @param metric a name out of {@link #METRICS}
     * @param title display title, sentence case
     * @param test a test code of the department, or null for every test
     * @param groupBy one of {@link #GROUP_BY}, or null for a single value
     * @param ci true to show the 95% interval of a rate
     */
    record Chart(String type, String metric, String title, String test, String groupBy, boolean ci) {

        public Chart {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(metric, "metric");
            Objects.requireNonNull(title, "title");
        }
    }
}
