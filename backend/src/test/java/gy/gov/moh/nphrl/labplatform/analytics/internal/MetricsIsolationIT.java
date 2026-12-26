package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsApiSupport.NewResult.numeric;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsApiSupport.NewResult.qualitative;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.LoggingPins;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Department isolation of the metrics and the dashboard (plan §2.6 item 4, S2.5), proven behaviourally on
 * mixed-department fixtures: the exact totals each role gets, again after the Director has warmed the cache (a cached
 * Director result is never served to a department user), the SQL classes refusing a department outside the scope, and
 * no patient code, accession number or row id in any payload or log line.
 */
@ExtendWith(OutputCaptureExtension.class)
class MetricsIsolationIT extends MetricsApiSupport {

    private static final List<String> ALL_METRICS = List.of(
            "results.volume",
            "results.positivity_rate",
            "results.abnormal_rate",
            "results.tat_median",
            "results.tat_p90",
            "qc.status",
            "qc.violations",
            "qc.precision");

    @org.springframework.beans.factory.annotation.Autowired
    private ResultMetricsJdbc resultMetrics;

    @org.springframework.beans.factory.annotation.Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void eachRoleGetsExactlyItsDepartmentsTotalsAlsoAfterTheDirectorWarmedTheCache() throws Exception {
        LocalDate d0 = nextWindow();
        String period = period(d0, 7);
        store(
                qualitative(SEROLOGY, "dengue_ns1", at(d0, 9), "POS", 4),
                qualitative(SEROLOGY, "dengue_ns1", at(d0, 10), "NEG", 4),
                numeric(HAEM_CHEM, "glucose", at(d0, 9), at(d0, 10), "5.0"),
                numeric(HAEM_CHEM, "glucose", at(d0, 10), at(d0, 11), "8.0", "HIGH"),
                numeric(HAEM_CHEM, "glucose", at(d0, 11), at(d0, 12), "5.5"));

        // The Director warms the cache for both departments first.
        Map<String, JsonNode> director = new LinkedHashMap<>();
        for (String department : List.of("serology", "haem-chem")) {
            director.put(department, metricOk(DIRECTOR, "results.volume", "department=" + department + "&" + period));
            dashboardOk(DIRECTOR, department, period);
        }
        assertThat(director.get("serology").at("/value/count").asLong()).isEqualTo(2);
        assertThat(director.get("haem-chem").at("/value/count").asLong()).isEqualTo(3);
        int storedAfterDirector = cache.storedEntries();

        assertThat(metricOk(SEROLOGY_ENTRY, "results.volume", "department=serology&" + period)
                        .at("/value/count")
                        .asLong())
                .isEqualTo(2);
        assertThat(cache.storedEntries())
                .as("custom periods are computed per request and never stored (S2.5 review); the warmed cache is"
                        + " covered with presets below")
                .isLessThanOrEqualTo(storedAfterDirector);
        assertThat(metric(SEROLOGY_ENTRY, "results.volume", "department=haem-chem&" + period)
                        .getResponse()
                        .getStatus())
                .as("the Director's cached Haem/Chem figures are not served to a Serology user")
                .isEqualTo(404);
        assertThat(dashboard(SEROLOGY_ENTRY, "haem-chem", period).getResponse().getStatus())
                .isEqualTo(404);
        assertThat(metricOk(HAEM_CHEM_HEAD, "results.volume", "department=haem-chem&" + period)
                        .at("/value/count")
                        .asLong())
                .isEqualTo(3);
        assertThat(metricOk(HAEM_CHEM_HEAD, "results.abnormal_rate", "department=haem-chem&" + period)
                        .at("/value/rate/numerator")
                        .asLong())
                .isEqualTo(1);
        JsonNode serologyDashboard = dashboardOk(SEROLOGY_HEAD, "serology", period);
        assertThat(entry(serologyDashboard.get("kpis"), "results.volume", null)
                        .at("/result/value/count")
                        .asLong())
                .isEqualTo(2);
        JsonNode haemDashboard = dashboardOk(HAEM_CHEM_ENTRY, "haem-chem", period);
        assertThat(entry(haemDashboard.get("kpis"), "results.volume", null)
                        .at("/result/value/count")
                        .asLong())
                .isEqualTo(3);
        for (String metric : ALL_METRICS) {
            assertThat(metric(HAEM_CHEM_ENTRY, metric, "department=serology&" + period)
                            .getResponse()
                            .getStatus())
                    .as(metric)
                    .isEqualTo(404);
        }
    }

    /**
     * The cache warmed by the Director with preset periods (the ones that are stored): a department user's request is
     * loaded under its own key, never served the Director's entry. Proven with the turnaround time, which reads the
     * raw rows: a save whose rollup has not been recomputed yet (no version change) shows at once in a fresh load, and
     * not in a stored one.
     */
    @Test
    void aPresetWarmedByTheDirectorIsNeverServedToADepartmentUser() throws Exception {
        LocalDate yesterday = LocalDate.now(GUYANA).minusDays(1);
        String haemTest = newResultTest(HAEM_CHEM);
        store(
                numeric(HAEM_CHEM, haemTest, at(yesterday, 9), at(yesterday, 10), "5.0"),
                numeric(HAEM_CHEM, haemTest, at(yesterday, 10), at(yesterday, 11), "6.0"),
                numeric(HAEM_CHEM, haemTest, at(yesterday, 11), at(yesterday, 12), "7.0"),
                qualitative(SEROLOGY, "dengue_ns1", at(yesterday, 9), "POS", 4));
        String serologyTat = "department=serology&test=dengue_ns1&range=7d";
        String haemVolume = "department=haem-chem&test=" + haemTest + "&range=7d";

        int beforeDirector = cache.storedEntries();
        long directorTat = metricOk(DIRECTOR, "results.tat_median", serologyTat)
                .at("/value/duration/n")
                .asLong();
        assertThat(metricOk(DIRECTOR, "results.volume", haemVolume)
                        .at("/value/count")
                        .asLong())
                .isEqualTo(3);
        dashboardOk(DIRECTOR, "serology", "range=7d");
        dashboardOk(DIRECTOR, "haem-chem", "range=7d");
        assertThat(cache.storedEntries())
                .as("the Director's presets are stored")
                .isGreaterThan(beforeDirector);

        // A save whose rollup recompute has not run: raw rows change, rollup versions do not.
        store(false, qualitative(SEROLOGY, "dengue_ns1", at(yesterday, 10), "NEG", 4));

        int afterDirector = cache.storedEntries();
        assertThat(metricOk(SEROLOGY_ENTRY, "results.tat_median", serologyTat)
                        .at("/value/duration/n")
                        .asLong())
                .as("loaded for the Serology user's own scope, not the Director's stored answer")
                .isEqualTo(directorTat + 1);
        assertThat(cache.storedEntries()).as("and stored under its own key").isGreaterThan(afterDirector);
        assertThat(metricOk(DIRECTOR, "results.tat_median", serologyTat)
                        .at("/value/duration/n")
                        .asLong())
                .as("the Director's entry is still the stored one")
                .isEqualTo(directorTat);
        assertThat(metric(SEROLOGY_ENTRY, "results.volume", haemVolume)
                        .getResponse()
                        .getStatus())
                .as("the Director's stored Haem/Chem figures are not served to a Serology user")
                .isEqualTo(404);
        assertThat(dashboard(SEROLOGY_ENTRY, "haem-chem", "range=7d")
                        .getResponse()
                        .getStatus())
                .isEqualTo(404);
        assertThat(metricOk(HAEM_CHEM_ENTRY, "results.volume", haemVolume)
                        .at("/value/count")
                        .asLong())
                .isEqualTo(3);
        assertThat(metric(HAEM_CHEM_ENTRY, "results.tat_median", serologyTat)
                        .getResponse()
                        .getStatus())
                .isEqualTo(404);
        AccessContextHolder.runInSystemScope(
                "metrics-test", () -> rollups.recompute(SEROLOGY, testId(SEROLOGY, "dengue_ns1"), yesterday));
    }

    /** The SQL classes themselves refuse a department outside the scope, before any SQL, for every role. */
    @Test
    void theMetricSqlRefusesADepartmentOutsideTheScope() {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setReadOnly(true);
        LocalDate day = LocalDate.of(2001, 1, 1);
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(SEROLOGY_HEAD))) {
            transaction.executeWithoutResult(status -> {
                assertThatThrownBy(
                                () -> resultMetrics.rollupSums(HAEM_CHEM, List.of(UUID.randomUUID()), day, day, null))
                        .isInstanceOf(AccessDeniedException.class);
                assertThatThrownBy(
                                () -> resultMetrics.turnaround(HAEM_CHEM, List.of(), at(day, 0), at(day, 1), null, 0.5))
                        .isInstanceOf(AccessDeniedException.class);
                assertThatThrownBy(() -> qcMetricsJdbc.runStatus(HAEM_CHEM, List.of(), at(day, 0), at(day, 1), null))
                        .isInstanceOf(AccessDeniedException.class);
                assertThatThrownBy(() ->
                                qcMetricsJdbc.lotValues(HAEM_CHEM, List.of(), true, List.of(), at(day, 0), at(day, 1)))
                        .isInstanceOf(AccessDeniedException.class);
            });
        }
        assertThatThrownBy(() -> transaction.executeWithoutResult(
                        status -> resultMetrics.rollupSums(SEROLOGY, List.of(), day, day, null)))
                .as("no scope: fail closed")
                .isInstanceOf(IllegalStateException.class);
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(SEROLOGY_HEAD))) {
            assertThatThrownBy(() -> resultMetrics.rollupSums(SEROLOGY, List.of(), day, day, null))
                    .as("outside a transaction: fail closed")
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    /**
     * Every metric (every grouping) and both dashboards over a period with results whose patient codes and accession
     * numbers are known: none of them, nor a sample or result id, appears in any payload or log line, with the
     * application's and Spring's loggers at DEBUG.
     */
    @Test
    void noPatientIdentifierOrRowIdInAnyPayloadOrLog(CapturedOutput output) throws Exception {
        LoggingSystem loggingSystem = LoggingSystem.get(getClass().getClassLoader());
        LocalDate d0 = nextWindow();
        String period = period(d0, 7);
        List<StoredResult> stored = store(
                qualitative(SEROLOGY, "dengue_ns1", at(d0, 9), "POS", 3),
                qualitative(SEROLOGY, "hiv_screen", at(d0.plusDays(1), 9), "REACTIVE", 5),
                numeric(HAEM_CHEM, "glucose", at(d0, 9), at(d0, 10), "8.0", "HIGH"),
                numeric(HAEM_CHEM, "creatinine", at(d0, 9), null, "70"));
        List<String> identifiers = new ArrayList<>();
        stored.forEach(result -> identifiers.addAll(List.of(
                result.patientCode(),
                result.accessionNo(),
                result.resultId().toString(),
                result.sampleId().toString())));
        tokenFor(DIRECTOR);
        int logStart = output.getAll().length();

        Map<String, LogLevel> debug = new LinkedHashMap<>();
        List.of("gy.gov.moh.nphrl.labplatform", "org.springframework.web", "org.springframework.security")
                .forEach(name -> debug.put(name, LogLevel.DEBUG));
        List<String> payloads = new ArrayList<>();
        try (LoggingPins.Raised raised = LoggingPins.raise(loggingSystem, debug)) {
            LoggingPins.assertEffective(loggingSystem);
            for (String department : List.of("serology", "haem-chem")) {
                for (String metric : ALL_METRICS) {
                    for (String groupBy :
                            List.of("", "&groupBy=day", "&groupBy=week", "&groupBy=region", "&groupBy=test")) {
                        MvcResult result =
                                metric(DIRECTOR, metric, "department=" + department + "&" + period + groupBy);
                        payloads.add(result.getResponse().getContentAsString());
                    }
                }
                payloads.add(
                        dashboard(DIRECTOR, department, period).getResponse().getContentAsString());
            }
        }
        String logs = output.getAll().substring(logStart);

        assertThat(String.join("\n", payloads)).as("the payloads hold figures").contains("\"count\":1");
        for (String identifier : identifiers) {
            assertThat(payloads).noneMatch(payload -> payload.contains(identifier));
            assertThat(logs).doesNotContain(identifier);
        }
    }
}
