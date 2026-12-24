package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsApiSupport.NewResult.numeric;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Metrics, dashboards, the hub and the metric SQL with a restricted department (plan §2.6 items 4 and 5, step S3b.1;
 * tests first), on mixed-department fixtures: the exact totals each role gets with a cold cache and again after the
 * Director warmed it (a cached Director answer for the restricted department is never served to the Admin, whose
 * all-departments grant does not cover it), the native SQL's explicit allowed list, and the hub panels per role.
 */
class RestrictedDepartmentMetricsIT extends RestrictedDepartmentSupport {

    static final String HUB = "/api/v1/hub";

    @Autowired
    private ResultMetricsJdbc resultMetrics;

    @Autowired
    private PlatformTransactionManager transactionManager;

    /** Preset periods (the ones the cache stores) with a cold cache, then warmed by the Director. */
    @Test
    void theAdminNeverGetsRestrictedFiguresWithAColdOrADirectorWarmedCache() throws Exception {
        LocalDate yesterday = LocalDate.now(GUYANA).minusDays(1);
        String restrictedTest = newResultTest(RESTRICTED);
        String haemTest = newResultTest(HAEM_CHEM);
        store(
                numeric(RESTRICTED, restrictedTest, at(yesterday, 9), at(yesterday, 10), "5.0"),
                numeric(RESTRICTED, restrictedTest, at(yesterday, 10), at(yesterday, 11), "6.0"),
                numeric(HAEM_CHEM, haemTest, at(yesterday, 9), at(yesterday, 10), "5.0"));
        String restrictedVolume = "department=" + RESTRICTED_CODE + "&test=" + restrictedTest + "&range=7d";
        String haemVolume = "department=haem-chem&test=" + haemTest + "&range=7d";

        // Cold cache: the Admin is refused before anything is loaded or stored.
        int cold = cache.storedEntries();
        assertForbidden(metric(ADMIN, "results.volume", restrictedVolume));
        assertForbidden(dashboard(ADMIN, RESTRICTED_CODE, "range=7d"));
        assertThat(cache.storedEntries()).as("a refusal stores nothing").isEqualTo(cold);
        assertThat(count(metricOk(ADMIN, "results.volume", haemVolume))).isEqualTo(1);
        assertThat(codes(hubOk(ADMIN, "range=7d"))).containsExactly("haem-chem", "serology");

        // The Director warms the cache for the restricted department.
        assertThat(count(metricOk(DIRECTOR, "results.volume", restrictedVolume)))
                .isEqualTo(2);
        dashboardOk(DIRECTOR, RESTRICTED_CODE, "range=7d");
        assertThat(codes(hubOk(DIRECTOR, "range=7d")))
                .containsExactly("haem-chem", "micro", RESTRICTED_CODE, "serology");
        int warmed = cache.storedEntries();
        assertThat(warmed).as("the Director's presets are stored").isGreaterThan(cold);

        // Warm cache: still refused for the Admin, served or loaded for those the department is covered for.
        assertForbidden(metric(ADMIN, "results.volume", restrictedVolume));
        assertForbidden(dashboard(ADMIN, RESTRICTED_CODE, "range=7d"));
        assertThat(codes(hubOk(ADMIN, "range=7d"))).containsExactly("haem-chem", "serology");
        assertThat(metric(SEROLOGY_ENTRY, "results.volume", restrictedVolume)
                        .getResponse()
                        .getStatus())
                .as("no all-departments grant: an unknown department")
                .isEqualTo(404);
        assertThat(count(metricOk(MIXED_ADMIN, "results.volume", restrictedVolume)))
                .as("through the Data entry grant")
                .isEqualTo(2);
        assertThat(count(metricOk(RESTRICTED_ENTRY, "results.volume", restrictedVolume)))
                .isEqualTo(2);
        assertThat(count(metricOk(ADMIN, "results.volume", haemVolume)))
                .as("unchanged elsewhere")
                .isEqualTo(1);
        assertThat(codes(hubOk(MIXED_ADMIN, "range=7d")))
                .as("the Data entry grant holds no HUB_READ in the restricted department")
                .containsExactly("haem-chem", "serology");
    }

    /** Custom periods (never stored): the same answers. */
    @Test
    void theAdminGetsTheSameAnswersForACustomPeriod() throws Exception {
        LocalDate d0 = nextWindow();
        String period = period(d0, 7);
        String restrictedTest = newResultTest(RESTRICTED);
        store(numeric(RESTRICTED, restrictedTest, at(d0, 9), at(d0, 10), "5.0"));
        String restrictedVolume = "department=" + RESTRICTED_CODE + "&test=" + restrictedTest + "&" + period;

        assertForbidden(metric(ADMIN, "results.volume", restrictedVolume));
        assertThat(count(metricOk(DIRECTOR, "results.volume", restrictedVolume)))
                .isEqualTo(1);
        assertForbidden(metric(ADMIN, "results.volume", restrictedVolume));
        JsonNode directorHub = hubOk(DIRECTOR, period);
        assertThat(codes(directorHub)).containsExactly("haem-chem", "micro", RESTRICTED_CODE, "serology");
        assertThat(codes(hubOk(ADMIN, period))).containsExactly("haem-chem", "serology");
        assertThat(hubOk(ADMIN, period).get("departments"))
                .as("the Admin's panels are the Director's minus the restricted one")
                .containsExactly(HubIT.department(directorHub, "haem-chem"), HubIT.department(directorHub, "serology"));
        // S3b.10: the fixture department has no configuration file, so it configures no QC.
        JsonNode restricted = HubIT.department(directorHub, RESTRICTED_CODE);
        assertThat(restricted.get("kind").asString()).isEqualTo("RESULTS");
        assertThat(restricted.at("/qc/state").asString()).isEqualTo("NOT_CONFIGURED");
        assertThat(restricted.at("/qc/available").asBoolean()).isFalse();
        assertThat(restricted.at("/qc/runs").isNull()).isTrue();
        assertThat(restricted.at("/volume/value/count").asLong()).isEqualTo(1);
    }

    /** The native metric SQL expands to the explicit allowed list for the Admin and refuses the restricted one. */
    @Test
    void theMetricSqlUsesTheExplicitAllowedListAndRefusesTheRestrictedDepartment() {
        LocalDate day = nextWindow();
        String restrictedTest = newResultTest(RESTRICTED);
        String haemTest = newResultTest(HAEM_CHEM);
        store(
                numeric(RESTRICTED, restrictedTest, at(day, 9), at(day, 10), "5.0"),
                numeric(RESTRICTED, restrictedTest, at(day, 10), at(day, 11), "6.0"),
                numeric(HAEM_CHEM, haemTest, at(day, 9), at(day, 10), "5.0"));
        UUID restrictedTestId = testId(RESTRICTED, restrictedTest);
        UUID haemTestId = testId(HAEM_CHEM, haemTest);
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setReadOnly(true);

        within(ADMIN, transaction, () -> {
            assertThat(Set.of(ResultMetricsJdbc.allowed(jdbc, AccessContextHolder.require())))
                    .containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY);
            assertThatThrownBy(() -> resultMetrics.rollupSums(RESTRICTED, List.of(restrictedTestId), day, day, null))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> resultMetrics.turnaround(
                            RESTRICTED, List.of(restrictedTestId), at(day, 0), at(day.plusDays(1), 0), null, 0.5))
                    .isInstanceOf(AccessDeniedException.class);
            assertThat(total(resultMetrics.rollupSums(HAEM_CHEM, List.of(haemTestId), day, day, null)))
                    .isEqualTo(1);
            assertThat(total(
                            resultMetrics.rollupSums(HAEM_CHEM, List.of(haemTestId, restrictedTestId), day, day, null)))
                    .as("a restricted test named under Haem/Chem adds nothing")
                    .isEqualTo(1);
        });
        within(MIXED_ADMIN, transaction, () -> {
            assertThat(Set.of(ResultMetricsJdbc.allowed(jdbc, AccessContextHolder.require())))
                    .containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY, RESTRICTED);
            assertThat(total(resultMetrics.rollupSums(RESTRICTED, List.of(restrictedTestId), day, day, null)))
                    .isEqualTo(2);
        });
        within(DIRECTOR, transaction, () -> {
            assertThat(Set.of(ResultMetricsJdbc.allowed(jdbc, AccessContextHolder.require())))
                    .contains(HAEM_CHEM, SEROLOGY, RESTRICTED);
            assertThat(total(resultMetrics.rollupSums(RESTRICTED, List.of(restrictedTestId), day, day, null)))
                    .isEqualTo(2);
            assertThat(resultMetrics
                            .turnaround(
                                    RESTRICTED,
                                    List.of(restrictedTestId),
                                    at(day, 0),
                                    at(day.plusDays(1), 0),
                                    null,
                                    0.5)
                            .get(ResultMetricsJdbc.ALL)
                            .n())
                    .isEqualTo(2);
        });
    }

    /** Privacy review S3b.1, finding 2: the QC metric SQL itself refuses the Admin in the restricted department. */
    @Test
    void theQcMetricSqlRefusesTheAdminAndServesTheRolesTheRestrictedDepartmentIsCoveredFor() {
        LocalDate day = nextWindow();
        String test = newNumericTest(RESTRICTED);
        UUID testId = testId(RESTRICTED, test);
        numericLot(RESTRICTED, test, 1, "RLOT-" + Long.toString(System.nanoTime(), 36), "5.0", "0.1", at(day, 0));
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setReadOnly(true);

        within(ADMIN, transaction, () -> {
            assertThatThrownBy(() -> qcMetricsJdbc.runStatus(
                            RESTRICTED, List.of(testId), at(day, 0), at(day.plusDays(1), 0), null))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> qcMetricsJdbc.lotValues(
                            RESTRICTED, List.of(testId), true, List.of(), at(day, 0), at(day.plusDays(1), 0)))
                    .isInstanceOf(AccessDeniedException.class);
        });
        for (String username : List.of(DIRECTOR, MIXED_ADMIN, RESTRICTED_HEAD)) {
            within(username, transaction, () -> {
                assertThat(qcMetricsJdbc.runStatus(
                                RESTRICTED, List.of(testId), at(day, 0), at(day.plusDays(1), 0), null))
                        .as("%s: no run of this test yet", username)
                        .allSatisfy((group, counts) -> assertThat(counts.runs()).isZero());
                assertThat(qcMetricsJdbc.lotValues(
                                RESTRICTED, List.of(testId), true, List.of(), at(day, 0), at(day.plusDays(1), 0)))
                        .as("%s: no reading of the lot yet", username)
                        .isNotNull();
            });
        }
    }

    /**
     * Plan S2.16: where the data starts, in a restricted department. The roles it is covered for get the first day; the
     * Admin gets 403 with no {@code dataFrom}, and a department user without an all-departments grant 404 as before; the
     * SQL itself refuses the Admin.
     */
    @Test
    void dataFromIsServedOnlyToTheRolesTheRestrictedDepartmentIsCoveredFor() throws Exception {
        LocalDate day = nextWindow();
        String restrictedTest = newResultTest(RESTRICTED);
        store(
                numeric(RESTRICTED, restrictedTest, at(day.plusDays(2), 9), at(day.plusDays(2), 10), "5.0"),
                numeric(RESTRICTED, restrictedTest, at(day.plusDays(4), 9), at(day.plusDays(4), 10), "6.0"));
        String query = "department=" + RESTRICTED_CODE + "&test=" + restrictedTest + "&" + period(day, 7);

        for (String username : List.of(DIRECTOR, MIXED_ADMIN, RESTRICTED_ENTRY)) {
            assertThat(metricOk(username, "results.volume", query)
                            .get("dataFrom")
                            .asString())
                    .as(username)
                    .isEqualTo(day.plusDays(2).toString());
        }
        MvcResult admin = metric(ADMIN, "results.volume", query);
        assertForbidden(admin);
        assertThat(admin.getResponse().getContentAsString()).doesNotContain("dataFrom");
        MvcResult adminDashboard = dashboard(ADMIN, RESTRICTED_CODE, period(day, 7));
        assertForbidden(adminDashboard);
        assertThat(adminDashboard.getResponse().getContentAsString()).doesNotContain("dataFrom");
        MvcResult other = metric(SEROLOGY_ENTRY, "results.volume", query);
        assertThat(other.getResponse().getStatus()).isEqualTo(404);
        assertThat(other.getResponse().getContentAsString()).doesNotContain("dataFrom");

        UUID restrictedTestId = testId(RESTRICTED, restrictedTest);
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setReadOnly(true);
        within(
                ADMIN,
                transaction,
                () -> assertThatThrownBy(() -> resultMetrics.firstDay(RESTRICTED, List.of(restrictedTestId)))
                        .isInstanceOf(AccessDeniedException.class));
        within(
                ADMIN,
                transaction,
                () -> assertThat(resultMetrics.firstDay(HAEM_CHEM, List.of(restrictedTestId)))
                        .as("a restricted test named under Haem/Chem finds nothing")
                        .isNull());
        within(
                DIRECTOR,
                transaction,
                () -> assertThat(resultMetrics.firstDay(RESTRICTED, List.of(restrictedTestId)))
                        .isEqualTo(day.plusDays(2)));
    }

    // ---- helpers ----

    private void within(String username, TransactionTemplate transaction, Runnable work) {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(username))) {
            transaction.executeWithoutResult(status -> work.run());
        }
    }

    private static long total(Map<String, ResultMetricsJdbc.RollupSums> sums) {
        return sums.values().stream()
                .mapToLong(ResultMetricsJdbc.RollupSums::total)
                .sum();
    }

    private static long count(JsonNode metric) {
        return metric.at("/value/count").asLong();
    }

    private static void assertForbidden(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(403);
        assertThat(result.getResponse().getContentAsString())
                .doesNotContain(RESTRICTED_CODE)
                .doesNotContain("\"count\"");
    }

    private JsonNode hubOk(String username, String query) throws Exception {
        MvcResult result = getAs(username, HUB + "?" + query);
        assertThat(result.getResponse().getStatus())
                .as("hub %s: %s", query, result.getResponse().getContentAsString())
                .isEqualTo(200);
        return json(result);
    }

    private static List<String> codes(JsonNode hub) {
        List<String> codes = new ArrayList<>();
        hub.get("departments")
                .forEach(panel -> codes.add(panel.get("department").asString()));
        return codes;
    }
}
