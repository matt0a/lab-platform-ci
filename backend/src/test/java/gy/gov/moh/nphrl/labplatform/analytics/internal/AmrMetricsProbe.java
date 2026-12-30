package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import org.springframework.context.ApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Test-only: reads the AMR metrics of plan S3b.7 exactly as {@code GET /api/v1/metrics/amr.*} computes them (the same
 * service method, its authorisation and its REPEATABLE READ snapshot), as one user, and returns the response as the
 * JSON the API sends. For tests outside this package that check what the Microbiology dashboard would show, such as
 * the planted stories of the synthetic seed (S3b.8).
 */
public final class AmrMetricsProbe {

    private final AmrMetricsService service;
    private final JsonMapper json;

    public AmrMetricsProbe(ApplicationContext context) {
        this.service = context.getBean(AmrMetricsService.class);
        this.json = context.getBean(JsonMapper.class);
    }

    /**
     * One AMR metric of Microbiology, as {@code access}.
     *
     * @param range a preset ({@code 90d}, ...) or null with {@code from} and {@code to} (ISO dates, inclusive)
     * @param groupBy month, facility, specimen or organism; null for the value alone
     * @param facility a facility code, or null for every facility
     */
    public JsonNode metric(
            AccessContext access,
            String metric,
            String range,
            String from,
            String to,
            String groupBy,
            String facility) {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(access)) {
            return json.valueToTree(service.metric(metric, "micro", range, from, to, groupBy, facility));
        }
    }

    /**
     * {@code amr.organisms} of Microbiology (plan S3b.15), as {@code access}: the same service method as
     * {@code GET /api/v1/metrics/amr.organisms}, returned as the JSON the API sends.
     *
     * @param range a preset ({@code 90d}, ...) or null with {@code from} and {@code to} (ISO dates, inclusive)
     * @param facility a facility code, or null for every facility
     */
    public JsonNode organisms(AccessContext access, String range, String from, String to, String facility) {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(access)) {
            return json.valueToTree(service.organisms("micro", range, from, to, facility));
        }
    }

    /**
     * {@code amr.antibiogram} of Microbiology (plan S3b.13), as {@code access}: the same service method as
     * {@code GET /api/v1/metrics/amr.antibiogram}, returned as the JSON the API sends (for the seeded checks, row 24).
     *
     * @param range a preset ({@code 90d}, ...) or null with {@code from} and {@code to} (ISO dates, inclusive)
     * @param facility a facility code, or null for every facility
     */
    public JsonNode antibiogram(AccessContext access, String range, String from, String to, String facility) {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(access)) {
            return json.valueToTree(service.antibiogram("micro", range, from, to, facility));
        }
    }
}
