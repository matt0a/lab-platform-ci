package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static gy.gov.moh.nphrl.labplatform.AmrKpiLookup.kpi;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.MicroCultureFixtures.kp;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.time.LocalDate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * One snapshot for the Director hub's Microbiology panel (plan S3b.10), in the {@link QcFreshnessIT} style: the hub
 * request is held on its own thread with latches right after its first AMR SQL has read (a spy on
 * {@link AmrMetricsJdbc#cultures}, no hook in production code); meanwhile a positive blood culture with one CRE
 * <i>Klebsiella pneumoniae</i> isolate (screen complete) is saved and committed in the same window; then the request is
 * released. The held answer's four AMR KPIs must all describe the old state (the hub reads every panel in one
 * REPEATABLE READ snapshot, so the later culture queries and the first-isolate query must not see the save), and the
 * next hub request shows the new culture in every one of them.
 *
 * <p>Synthetic only: coded patients, standard organism and phenotype vocabulary, illustrative facility codes.
 */
class AmrHubSnapshotIT extends MetricsApiSupport {

    private ExecutorService threads;

    private MicroCultureFixtures micro;

    @BeforeEach
    void start() {
        threads = Executors.newFixedThreadPool(1);
        micro = new MicroCultureFixtures(jdbc, testId(SeededDepartments.MICRO_ID, "culture"), userId("micro.entry"));
    }

    @AfterEach
    void stop() {
        threads.shutdownNow();
    }

    @Test
    void aHeldHubAnswersItsOwnSnapshotForEveryAmrKpiAndTheNextHubShowsTheSave() throws Exception {
        LocalDate d0 = nextWindow();
        micro.fixture(d0);
        String period = period(d0, 7);

        CountDownLatch read = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        doAnswer(invocation -> {
                    Object rows = invocation.callRealMethod();
                    if (first.getAndSet(false)) {
                        read.countDown();
                        assertThat(release.await(60, TimeUnit.SECONDS)).isTrue();
                    }
                    return rows;
                })
                .when(amrMetricsJdbc)
                .cultures(any(), any(), any(), any(), any());

        Future<JsonNode> held = threads.submit(() -> hubOk(period));
        assertThat(read.await(60, TimeUnit.SECONDS))
                .as("the hub reached its first AMR SQL")
                .isTrue();
        try {
            micro.stored(at(d0, 13), "GPH", "BLOOD", "ORGANISM_ISOLATED", kp(true, "CRE"));
        } finally {
            release.countDown();
        }
        JsonNode old = HubIT.department(held.get(60, TimeUnit.SECONDS), "micro").get("amrKpis");
        JsonNode now = HubIT.department(hubOk(period), "micro").get("amrKpis");

        // The held answer: the six cultures of the fixture only.
        assertThat(cultures(old)).as("cultures").isEqualTo(6);
        assertThat(bloodPositivity(old).at("/amr/value/rate/numerator").asLong())
                .as("blood positivity numerator")
                .isEqualTo(2);
        assertThat(bloodPositivity(old).at("/amr/value/rate/denominator").asLong())
                .as("blood positivity denominator")
                .isEqualTo(4);
        assertThat(contamination(old).at("/amr/value/rate/denominator").asLong())
                .as("contamination denominator")
                .isEqualTo(4);
        assertThat(cre(old).get("resistant").asLong()).as("CRE resistant").isEqualTo(1);
        assertThat(cre(old).get("screened").asLong()).as("CRE screened").isEqualTo(2);

        // The next hub: the saved culture in every KPI.
        assertThat(cultures(now)).isEqualTo(7);
        assertThat(bloodPositivity(now).at("/amr/value/rate/numerator").asLong())
                .isEqualTo(3);
        assertThat(bloodPositivity(now).at("/amr/value/rate/denominator").asLong())
                .isEqualTo(5);
        assertThat(contamination(now).at("/amr/value/rate/denominator").asLong())
                .isEqualTo(5);
        assertThat(cre(now).get("resistant").asLong()).isEqualTo(2);
        assertThat(cre(now).get("screened").asLong()).isEqualTo(3);
    }

    private JsonNode hubOk(String query) throws Exception {
        MvcResult result = getAs(DIRECTOR, HubIT.HUB + "?" + query);
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        return json(result);
    }

    private static long cultures(JsonNode kpis) {
        return kpis.get(0).at("/amr/value/count").asLong();
    }

    private static JsonNode cre(JsonNode kpis) {
        return HubIT.share(kpi(kpis, "amr.priority_resistance", null).at("/amr/value/phenotypes"), "CRE");
    }

    private static JsonNode bloodPositivity(JsonNode kpis) {
        return kpi(kpis, "amr.positivity", "BLOOD");
    }

    private static JsonNode contamination(JsonNode kpis) {
        return kpi(kpis, "amr.contamination", null);
    }
}
