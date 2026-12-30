package gy.gov.moh.nphrl.labplatform;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import tools.jackson.databind.JsonNode;

/**
 * Finds one Microbiology KPI in a dashboard's {@code kpis} or a hub panel's {@code amrKpis} by its metric and specimen
 * (plan S3b.15, U1b). Since {@code micro.json} lists {@code amr.positivity} twice (all specimens, then blood), a lookup
 * by position or by the first KPI with a metric could silently read the wrong KPI; this one fails the test unless
 * exactly one KPI matches.
 */
public final class AmrKpiLookup {

    private AmrKpiLookup() {}

    /**
     * The one KPI with {@code metric} and {@code specimen}.
     *
     * @param kpis the KPI array of a dashboard or hub answer
     * @param metric the KPI's metric, for example {@code amr.positivity}
     * @param specimen the KPI's specimen group ({@code BLOOD}), or null for a KPI without one (a missing or null
     *     {@code specimen})
     * @throws AssertionError when no KPI or more than one matches
     */
    public static JsonNode kpi(JsonNode kpis, String metric, String specimen) {
        Objects.requireNonNull(kpis, "kpis");
        Objects.requireNonNull(metric, "metric");
        List<JsonNode> matches = new ArrayList<>();
        for (JsonNode kpi : kpis) {
            if (metric.equals(text(kpi, "metric")) && Objects.equals(specimen, text(kpi, "specimen"))) {
                matches.add(kpi);
            }
        }
        if (matches.size() != 1) {
            throw new AssertionError("Expected exactly one KPI " + metric + (specimen == null ? "" : "/" + specimen)
                    + ", found " + matches.size() + ".");
        }
        return matches.getFirst();
    }

    private static String text(JsonNode kpi, String field) {
        JsonNode value = kpi.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }
}
