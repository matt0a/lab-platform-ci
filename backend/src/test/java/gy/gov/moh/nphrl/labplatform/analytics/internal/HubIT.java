package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static gy.gov.moh.nphrl.labplatform.AmrKpiLookup.kpi;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsApiSupport.NewResult.numeric;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.MetricsApiSupport.NewResult.qualitative;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.MicroCultureFixtures.kp;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import gy.gov.moh.nphrl.labplatform.LoggingPins;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.analytics.StatisticsPreparingException;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparationState;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService.NewReading;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcWriteResult;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * The Director hub, {@code GET /api/v1/hub} (plan S2.10a): every department the caller may see side by side, with
 * volume, positivity where the department's dashboard configures it, median turnaround time (each with the change from
 * the previous period) and the QC status (open rejected runs and the last violation), all computed by the S2.5 metric
 * services. Proven here: hand-computed figures on fixtures in windows of their own, equality with the department
 * dashboards for the same period (custom and preset, so also through the cache), {@code HUB_READ} isolation (department
 * users 403, also after the Director warmed the cache, and in the service itself), the QC readiness contract for an
 * aggregate response (PREPARING, FAILED, DISABLED, an unevaluated reading, recovery to READY), 503 while the rollups are
 * built, 400 for an invalid period, the exact payload shape, and no identifiers in the payload or the logs.
 *
 * <p>S3b.10: the Director's Microbiology panel (kind AMR) on {@link MicroCultureFixtures}' six cultures, equal to the
 * Microbiology dashboard for the same period, national only, off with {@code hubPanel} false, never in the Admin's
 * answer, uncached; and QC {@code NOT_CONFIGURED} for a department that configures no QC, decided before the
 * permission and the QC readiness.
 */
@ExtendWith(OutputCaptureExtension.class)
class HubIT extends MetricsApiSupport {

    static final String HUB = "/api/v1/hub";

    static final String MICRO_HEAD = "micro.head";
    static final String MICRO_ENTRY = "micro.entry";

    private static final double EXACT = 1e-9;

    @Autowired
    private HubService hubService;

    private MicroCultureFixtures micro;

    @BeforeEach
    void cultures() {
        micro = new MicroCultureFixtures(jdbc, testId(SeededDepartments.MICRO_ID, "culture"), userId(MICRO_ENTRY));
    }

    // ---- figures ----

    @Test
    void theHubShowsEachDepartmentsFiguresForThePeriodWithTheChangeFromThePreviousOne() throws Exception {
        LocalDate d0 = nextWindow();
        Fixture fixture = fixture(d0);

        JsonNode hub = hubOk(DIRECTOR, period(d0, 7));

        assertThat(hub.at("/range/firstDay").asString()).isEqualTo(d0.toString());
        assertThat(hub.at("/range/lastDay").asString()).isEqualTo(d0.plusDays(6).toString());
        assertThat(hub.at("/range/preset").isNull()).isTrue();
        assertThat(hub.at("/previousRange/firstDay").asString())
                .isEqualTo(d0.minusDays(7).toString());
        assertThat(codes(hub)).containsExactly("haem-chem", "micro", "serology");

        JsonNode haem = department(hub, "haem-chem");
        assertThat(haem.get("departmentName").asString()).isEqualTo("Haematology/Chemistry");
        assertThat(haem.get("kind").asString()).isEqualTo("RESULTS");
        assertThat(haem.get("amrKpis").isNull()).isTrue();
        assertThat(haem.at("/volume/metric").asString()).isEqualTo("results.volume");
        assertThat(haem.at("/volume/value/count").asLong()).isEqualTo(3);
        assertThat(haem.at("/volume/previous/count").asLong()).isEqualTo(1);
        assertThat(haem.at("/volume/change/absoluteChange").asDouble()).isEqualTo(2.0);
        assertThat(haem.at("/volume/change/percentChange").asDouble()).isCloseTo(200.0, within(EXACT));
        assertThat(haem.get("positivity").isNull())
                .as("Haem/Chem configures no positivity")
                .isTrue();
        assertThat(haem.at("/turnaroundMedian/metric").asString()).isEqualTo("results.tat_median");
        assertThat(haem.at("/turnaroundMedian/value/duration/minutes").asDouble())
                .isEqualTo(120.0);
        assertThat(haem.at("/turnaroundMedian/previous/duration/minutes").asDouble())
                .isEqualTo(60.0);
        assertThat(haem.at("/turnaroundMedian/change/absoluteChange").asDouble())
                .isEqualTo(60.0);

        JsonNode haemQc = haem.get("qc");
        assertThat(haemQc.get("available").asBoolean()).isTrue();
        assertThat(haemQc.get("state").asString()).isEqualTo("READY");
        assertThat(haemQc.get("openRejectedRuns").asLong()).isEqualTo(1);
        assertThat(haemQc.at("/runs/runs").asLong()).isEqualTo(3);
        assertThat(haemQc.at("/runs/accepted").asLong()).isEqualTo(1);
        assertThat(haemQc.at("/runs/warning").asLong()).isEqualTo(1);
        assertThat(haemQc.at("/runs/rejected").asLong()).isEqualTo(1);
        JsonNode haemLast = haemQc.get("lastViolation");
        assertThat(haemLast.get("test").asString()).isEqualTo(fixture.numericTest());
        assertThat(haemLast.get("level").asInt()).isEqualTo(1);
        assertThat(haemLast.get("control").isNull()).isTrue();
        assertThat(strings(haemLast.get("rules")))
                .as("the latest flagged reading (day 2, z = -2.33), not the earlier rejection")
                .containsExactly("1-2s");
        assertThat(haemLast.get("reject").asBoolean()).isFalse();
        assertThat(Instant.parse(haemLast.get("measuredAt").asString())).isEqualTo(at(d0.plusDays(2), 8));

        JsonNode serology = department(hub, "serology");
        assertThat(serology.at("/volume/value/count").asLong()).isEqualTo(5);
        assertThat(serology.at("/volume/previous/count").asLong()).isEqualTo(1);
        JsonNode positivity = serology.get("positivity");
        // S2.15 (D60): the hub's positivity is the dashboard's first positivity KPI, now dengue IgM.
        assertThat(positivity.get("label").asString()).isEqualTo("Dengue IgM positivity");
        assertThat(positivity.at("/result/metric").asString()).isEqualTo("results.positivity_rate");
        assertThat(positivity.at("/result/test").asString()).isEqualTo("dengue_igm");
        assertThat(positivity.at("/result/value/rate/numerator").asLong()).isEqualTo(2);
        assertThat(positivity.at("/result/value/rate/denominator").asLong())
                .as("no exclusions: every reported dengue IgM result counts")
                .isEqualTo(4);
        assertThat(positivity.at("/result/value/rate/rate").asDouble()).isCloseTo(0.5, within(EXACT));
        assertThat(positivity.at("/result/previous/rate/rate").asDouble()).isZero();
        assertThat(positivity.at("/result/change/kind").asString()).isEqualTo("RATE");
        assertThat(serology.at("/turnaroundMedian/value/duration/minutes").asDouble())
                .isEqualTo(60.0);
        JsonNode serologyQc = serology.get("qc");
        assertThat(serologyQc.get("openRejectedRuns").asLong()).isEqualTo(1);
        JsonNode serologyLast = serologyQc.get("lastViolation");
        assertThat(serologyLast.get("test").asString()).isEqualTo(fixture.kitTest());
        assertThat(serologyLast.get("level").isNull()).isTrue();
        assertThat(serologyLast.get("control").asString()).isEqualTo("Positive control");
        assertThat(strings(serologyLast.get("rules"))).containsExactly("KIT_CONTROL_MISMATCH");
        assertThat(serologyLast.get("reject").asBoolean()).isTrue();
    }

    /**
     * S3b.10 (replaces "the Admin sees the same hub as the Director"): the Admin's hub is the Director's minus the
     * restricted Microbiology panel, and holds nothing about Microbiology.
     */
    @Test
    void theAdminSeesTheDirectorsHubWithoutMicrobiology() throws Exception {
        LocalDate d0 = nextWindow();
        fixture(d0);
        micro.fixture(d0);

        for (String query : List.of(period(d0, 7), "range=7d", "")) {
            JsonNode director = hubOk(DIRECTOR, query);
            MvcResult admin = hub(ADMIN, query);
            assertThat(admin.getResponse().getStatus()).isEqualTo(200);
            JsonNode adminHub = json(admin);

            assertThat(codes(director)).as(query).containsExactly("haem-chem", "micro", "serology");
            assertThat(codes(adminHub)).as(query).containsExactly("haem-chem", "serology");
            assertThat(adminHub.get("departments"))
                    .as("the Admin's panels are the Director's minus Microbiology")
                    .containsExactly(department(director, "haem-chem"), department(director, "serology"));
            assertThat(adminHub.get("range")).isEqualTo(director.get("range"));
            assertThat(adminHub.get("previousRange")).isEqualTo(director.get("previousRange"));
            assertThat(admin.getResponse().getContentAsString())
                    .as("nothing about the restricted department")
                    .doesNotContain("micro")
                    .doesNotContain("Microbiology")
                    .doesNotContain("amr.")
                    .doesNotContain("culture")
                    .doesNotContain("ESBL");
        }
    }

    /**
     * S3b.10 privacy review (defence in depth): the Admin's hub never reads the AMR SQL. With cultures in the window,
     * the spy on {@link AmrMetricsJdbc} sees no call during the Admin's request (custom, preset and default, also after
     * the Director's request for the same query), while the Director's request in between reaches both AMR queries, so
     * the spy is proven live.
     */
    @Test
    void theAdminsHubNeverReadsTheAmrQueries() throws Exception {
        LocalDate d0 = nextWindow();
        micro.fixture(d0);
        clearInvocations(amrMetricsJdbc);

        for (String query : List.of(period(d0, 7), "range=7d", "")) {
            assertThat(codes(hubOk(ADMIN, query))).as(query).containsExactly("haem-chem", "serology");
            verifyNoInteractions(amrMetricsJdbc);

            JsonNode director = hubOk(DIRECTOR, query);
            assertThat(department(director, "micro").get("kind").asString())
                    .as(query)
                    .isEqualTo("AMR");
            if (query.startsWith("from=")) {
                // The fixture's window is far from today, so only the custom period holds its cultures.
                assertThat(department(director, "micro")
                                .at("/amrKpis/0/amr/value/count")
                                .asLong())
                        .as("the Director's panel read the six cultures")
                        .isEqualTo(6);
            }
            verify(amrMetricsJdbc, atLeastOnce()).cultures(any(), any(), any(), any(), any());
            verify(amrMetricsJdbc, atLeastOnce()).firstIsolates(any(), any(), any(), any(), any());
            clearInvocations(amrMetricsJdbc);

            assertThat(codes(hubOk(ADMIN, query)))
                    .as("after the Director's request: %s", query)
                    .containsExactly("haem-chem", "serology");
            verifyNoInteractions(amrMetricsJdbc);
        }
    }

    // ---- the Microbiology panel (S3b.10) ----

    /**
     * Hand-checked on the six cultures of {@link MicroCultureFixtures#fixture} in a window of their own: kind AMR, no
     * results figures, QC not configured, and the five AMR KPIs (the all-specimens positivity from S3b.15).
     */
    @Test
    void theDirectorsMicrobiologyPanelIsTheAmrKpiRowOfTheHandCheckedCultures() throws Exception {
        LocalDate d0 = nextWindow();
        micro.fixture(d0);

        JsonNode panel = department(hubOk(DIRECTOR, period(d0, 7)), "micro");

        assertThat(panel.get("departmentName").asString()).isEqualTo("Microbiology");
        assertThat(panel.get("kind").asString()).isEqualTo("AMR");
        assertThat(panel.get("volume").isNull()).isTrue();
        assertThat(panel.get("turnaroundMedian").isNull()).isTrue();
        assertThat(panel.get("positivity").isNull()).isTrue();
        assertUnavailable(panel.get("qc"), "NOT_CONFIGURED");

        JsonNode kpis = panel.get("amrKpis");
        List<String> metrics = new ArrayList<>();
        kpis.forEach(kpi -> metrics.add(kpi.get("metric").asString()));
        assertThat(metrics)
                .containsExactly(
                        "amr.cultures",
                        "amr.positivity",
                        "amr.positivity",
                        "amr.contamination",
                        "amr.priority_resistance");
        for (JsonNode kpi : kpis) {
            assertThat(kpi.at("/amr/facility").isNull()).as("national").isTrue();
            assertThat(kpi.get("result").isNull()).isTrue();
            assertThat(kpi.get("compare").asBoolean()).as("no comparison").isFalse();
        }
        assertThat(kpis.get(0).at("/amr/value/count").asLong()).isEqualTo(6);
        JsonNode blood = kpi(kpis, "amr.positivity", "BLOOD");
        assertThat(blood.get("specimen").asString()).isEqualTo("BLOOD");
        assertThat(blood.at("/amr/value/rate/numerator").asLong()).isEqualTo(2);
        assertThat(blood.at("/amr/value/rate/denominator").asLong()).isEqualTo(4);
        JsonNode contamination = kpi(kpis, "amr.contamination", null);
        assertThat(contamination.at("/amr/value/rate/numerator").asLong()).isEqualTo(1);
        assertThat(contamination.at("/amr/value/rate/denominator").asLong()).isEqualTo(4);
        JsonNode resistance = kpi(kpis, "amr.priority_resistance", null);
        assertThat(resistance.get("label").asString()).isEqualTo("Priority resistance, share of screened isolates");
        assertThat(resistance.get("ci").asBoolean()).isTrue();
        // S3b.15: the all-specimens positivity KPI is in the hub's answer too (3 of 5 performed cultures); the hub
        // view leaves it out on screen.
        JsonNode allSpecimens = kpi(kpis, "amr.positivity", null);
        assertThat(allSpecimens.get("label").asString()).isEqualTo("Culture positivity");
        assertThat(allSpecimens.at("/amr/value/rate/numerator").asLong()).isEqualTo(3);
        assertThat(allSpecimens.at("/amr/value/rate/denominator").asLong()).isEqualTo(5);
        JsonNode phenotypes = resistance.at("/amr/value/phenotypes");
        JsonNode esbl = share(phenotypes, "ESBL");
        assertThat(esbl.get("resistant").asLong()).isEqualTo(1);
        assertThat(esbl.get("screened").asLong()).isEqualTo(2);
        assertThat(esbl.get("notScreened").asLong()).isEqualTo(1);
        assertThat(esbl.get("tooFewIsolates").asBoolean()).isTrue();
        assertThat(esbl.get("share").isNull()).isTrue();
        JsonNode cre = share(phenotypes, "CRE");
        assertThat(cre.get("resistant").asLong()).isEqualTo(1);
        assertThat(cre.get("screened").asLong()).isEqualTo(2);
        assertThat(cre.get("notScreened").asLong())
                .as("the unscreened Klebsiella")
                .isEqualTo(1);
        assertThat(cre.get("tooFewIsolates").asBoolean()).isTrue();
        assertThat(cre.get("share").isNull()).isTrue();
        JsonNode mrsa = share(phenotypes, "MRSA");
        assertThat(mrsa.get("screened").asLong()).as("no S. aureus").isZero();
        assertThat(mrsa.get("notScreened").asLong()).isZero();
        assertThat(mrsa.get("tooFewIsolates").asBoolean())
                .as("zero screened is below 30")
                .isTrue();
        assertThat(mrsa.get("share").isNull()).isTrue();
    }

    /**
     * The panel's {@code amrKpis} equal, as JSON, the {@code kpis} of the Microbiology dashboard for the same query, for
     * the Director and for {@code micro.head}, custom and preset; the hub's range equals the dashboard's.
     */
    @Test
    void theMicrobiologyPanelEqualsTheMicrobiologyDashboardForTheSameRange() throws Exception {
        LocalDate d0 = nextWindow();
        micro.fixture(d0);

        for (String query : List.of(period(d0, 7), period(d0.minusDays(3), 14), "range=7d", "range=30d", "")) {
            JsonNode hub = hubOk(DIRECTOR, query);
            JsonNode amrKpis = department(hub, "micro").get("amrKpis");
            for (String user : List.of(DIRECTOR, MICRO_HEAD)) {
                JsonNode dashboard = dashboardOk(user, "micro", query);
                assertThat(amrKpis).as(user + " " + query).isEqualTo(dashboard.get("kpis"));
                assertThat(hub.get("range")).as(user + " " + query).isEqualTo(dashboard.get("range"));
                assertThat(department(hub, "micro").get("departmentName")).isEqualTo(dashboard.get("departmentName"));
            }
        }
    }

    /** National only: the hub takes no facility, so a facility parameter changes nothing. */
    @Test
    void theHubIsNationalOnlyAndIgnoresAFacility() throws Exception {
        LocalDate d0 = nextWindow();
        micro.fixture(d0);
        String period = period(d0, 7);

        assertThat(hubOk(DIRECTOR, "range=7d&facility=GPH")).isEqualTo(hubOk(DIRECTOR, "range=7d"));
        JsonNode withFacility = hubOk(DIRECTOR, period + "&facility=GPH");
        assertThat(withFacility).isEqualTo(hubOk(DIRECTOR, period));
        assertThat(department(withFacility, "micro")
                        .at("/amrKpis/0/amr/value/count")
                        .asLong())
                .as("every facility, not GPH's three")
                .isEqualTo(6);
    }

    /**
     * The panel flag: stubbed false, the Director's hub lists Haem/Chem and Serology only, each equal to the panel-on
     * answer's; with the real config (on since S3b.10) it lists Microbiology between them.
     */
    @Test
    void microbiologyIsOnTheHubThroughItsPanelFlag() throws Exception {
        LocalDate d0 = nextWindow();
        fixture(d0);
        micro.fixture(d0);
        String period = period(d0, 7);
        assertThat(accessContextOf(DIRECTOR).canSeeDepartment(SeededDepartments.MICRO_ID))
                .as("the Director covers Microbiology")
                .isTrue();

        JsonNode on = hubOk(DIRECTOR, period);
        assertThat(codes(on)).containsExactly("haem-chem", "micro", "serology");

        doReturn(false).when(departmentDashboards).hubPanel(SeededDepartments.MICRO_ID);
        JsonNode off = hubOk(DIRECTOR, period);

        assertThat(codes(off)).containsExactly("haem-chem", "serology");
        assertThat(off.get("departments")).containsExactly(department(on, "haem-chem"), department(on, "serology"));
    }

    /** Never cached: a culture saved between two hub requests shows in the second. */
    @Test
    void aCultureSavedBetweenTwoHubRequestsShowsInTheSecond() throws Exception {
        LocalDate d0 = nextWindow();
        String period = period(d0, 7);
        assertThat(department(hubOk(DIRECTOR, period), "micro")
                        .at("/amrKpis/0/amr/value/count")
                        .asLong())
                .isZero();

        micro.stored(at(d0, 9), "GPH", "BLOOD", "ORGANISM_ISOLATED", kp(true, "CRE"));

        JsonNode kpis = department(hubOk(DIRECTOR, period), "micro").get("amrKpis");
        assertThat(kpis.get(0).at("/amr/value/count").asLong()).isEqualTo(1);
        assertThat(kpi(kpis, "amr.positivity", "BLOOD")
                        .at("/amr/value/rate/numerator")
                        .asLong())
                .isEqualTo(1);
        assertThat(share(kpi(kpis, "amr.priority_resistance", null).at("/amr/value/phenotypes"), "CRE")
                        .get("resistant")
                        .asLong())
                .isEqualTo(1);
    }

    // ---- QC not configured (S3b.10) ----

    /** A department whose file configures no QC has the QC state NOT_CONFIGURED, also without QC_READ there. */
    @Test
    void aDepartmentWithoutQcConfiguredHasTheQcStateNotConfiguredBeforeThePermission() throws Exception {
        LocalDate d0 = nextWindow();
        fixture(d0);
        String period = period(d0, 7);
        JsonNode before = hubOk(DIRECTOR, period);
        doReturn(false).when(departmentDashboards).qcConfigured(SEROLOGY);

        JsonNode hub = hubOk(DIRECTOR, period);
        assertUnavailable(department(hub, "serology").get("qc"), "NOT_CONFIGURED");
        JsonNode serology = department(hub, "serology");
        assertThat(serology.get("volume"))
                .isEqualTo(department(before, "serology").get("volume"));
        assertThat(serology.get("positivity"))
                .isEqualTo(department(before, "serology").get("positivity"));
        assertThat(department(hub, "haem-chem")).isEqualTo(department(before, "haem-chem"));

        String noQc = testRole("TEST_HUB_NO_QC", "HUB_READ", "DASHBOARD_READ");
        String withQc = testRole("TEST_HUB_DASHBOARD", "HUB_READ", "DASHBOARD_READ", "QC_READ");
        String user = testUser("hub.noqccfg.", Map.of(HAEM_CHEM, List.of(withQc), SEROLOGY, List.of(noQc)));
        assertUnavailable(department(hubOk(user, period), "serology").get("qc"), "NOT_CONFIGURED");
    }

    /** The hub's figures are the department dashboards' figures for the same period, custom or preset (cached). */
    @Test
    void theHubsNumbersEqualTheDepartmentDashboardsForTheSameRange() throws Exception {
        LocalDate d0 = nextWindow();
        fixture(d0);

        for (String query : List.of(period(d0, 7), period(d0.minusDays(3), 14), "range=7d", "range=30d", "")) {
            for (String user : List.of(DIRECTOR, ADMIN)) {
                JsonNode hub = hubOk(user, query);
                for (String code : List.of("haem-chem", "serology")) {
                    JsonNode dashboard = dashboardOk(user, code, query);
                    JsonNode panel = department(hub, code);
                    String what = user + " " + code + " " + query;
                    assertThat(hub.get("range")).as(what).isEqualTo(dashboard.get("range"));
                    assertThat(hub.get("previousRange")).as(what).isEqualTo(dashboard.get("previousRange"));
                    assertThat(panel.get("departmentName")).as(what).isEqualTo(dashboard.get("departmentName"));
                    assertThat(panel.get("volume"))
                            .as(what)
                            .isEqualTo(entry(dashboard.get("kpis"), "results.volume", null)
                                    .get("result"));
                    assertThat(panel.get("turnaroundMedian"))
                            .as(what)
                            .isEqualTo(entry(dashboard.get("kpis"), "results.tat_median", null)
                                    .get("result"));
                    JsonNode qcKpi =
                            entry(dashboard.get("kpis"), "qc.status", null).get("qc");
                    assertThat(panel.at("/qc/runs")).as(what).isEqualTo(qcKpi.at("/result/value/qcStatus"));
                    assertThat(panel.at("/qc/openRejectedRuns").asLong())
                            .as(what)
                            .isEqualTo(qcKpi.at("/result/value/qcStatus/reviewOpen")
                                    .asLong());
                }
                assertThat(department(hub, "serology").at("/positivity/result"))
                        .isEqualTo(entry(
                                        dashboardOk(user, "serology", query).get("kpis"),
                                        "results.positivity_rate",
                                        "dengue_igm")
                                .get("result"));
            }
        }
    }

    // ---- QC status: which runs and which reading (S2.10a review, Codex 2) ----

    /**
     * The period is the runs' time in {@code [from, to)}: a run one second before the first day and a run at the very
     * start of the day after the last are left out even though their readings were measured inside the period; a run
     * at the very start of the first day counts; a run inside whose reading was measured after the period counts, and
     * is the latest violation.
     */
    @Test
    void theQcStatusCoversTheRunsOfThePeriodByTheirRunTimeWithExclusiveEnd() throws Exception {
        LocalDate d0 = nextWindow();
        String test = newNumericTest(HAEM_CHEM);
        UUID lot = numericLot(HAEM_CHEM, test, 1, "HUB-BND", "5.0", "0.15", at(d0.minusDays(30), 0));
        evaluatedRun(test, lot, at(d0, 0).minusSeconds(1), at(d0.plusDays(3), 12), "REJECTED", "1-3s");
        evaluatedRun(test, lot, at(d0.plusDays(7), 0), at(d0.plusDays(5), 12), "REJECTED", "2-2s");
        evaluatedRun(test, lot, at(d0, 0), at(d0, 0), "WARNING", "1-2s");
        evaluatedRun(test, lot, at(d0.plusDays(6), 23), at(d0.plusDays(7), 1), "REJECTED", "4-1s");

        JsonNode qc = department(hubOk(DIRECTOR, period(d0, 7)), "haem-chem").get("qc");

        assertThat(qc.at("/runs/runs").asLong()).isEqualTo(2);
        assertThat(qc.at("/runs/warning").asLong()).isEqualTo(1);
        assertThat(qc.get("openRejectedRuns").asLong())
                .as("the rejected runs outside the period are not counted")
                .isEqualTo(1);
        assertThat(strings(qc.at("/lastViolation/rules"))).containsExactly("4-1s");
        assertThat(Instant.parse(qc.at("/lastViolation/measuredAt").asString())).isEqualTo(at(d0.plusDays(7), 1));
    }

    /** Readings measured at the same moment: the one with the greater id is the latest, as QC sequences order them. */
    @Test
    void readingsMeasuredAtTheSameMomentAreOrderedByIdDescending() throws Exception {
        LocalDate d0 = nextWindow();
        String test = newNumericTest(HAEM_CHEM);
        UUID lot = numericLot(HAEM_CHEM, test, 1, "HUB-TIE", "5.0", "0.15", at(d0.minusDays(30), 0));
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        boolean firstIsGreater = jdbc.sql("SELECT CAST(:a AS uuid) > CAST(:b AS uuid)")
                .param("a", first.toString())
                .param("b", second.toString())
                .query(Boolean.class)
                .single();
        UUID greater = firstIsGreater ? first : second;
        UUID smaller = firstIsGreater ? second : first;
        Instant when = at(d0.plusDays(2), 8);
        // The smaller id is written first, so a query without the id order would tend to pick it.
        evaluatedRun(test, lot, when, when, "REJECTED", smaller, "4-1s");
        evaluatedRun(test, lot, when, when, "REJECTED", greater, "10x");

        JsonNode qc = department(hubOk(DIRECTOR, period(d0, 7)), "haem-chem").get("qc");

        assertThat(strings(qc.at("/lastViolation/rules"))).containsExactly("10x");
        assertThat(qc.get("openRejectedRuns").asLong()).isEqualTo(2);
    }

    /**
     * S3.13 U4a5, row 21 (D107): a limit run counts in Serology's QC section like any run, and its last violation
     * names the control by both its level and its name (a limit control has both), with the rule KIT_LIMIT.
     */
    @Test
    void aLimitControlsViolationIsTheLastViolationWithItsLevelAndName() throws Exception {
        LocalDate d0 = nextWindow();
        // The configured HIV Ag/Ab ELISA, with lots of its own in use in this test's window only: a new Serology test
        // would join the other tests' lists of Serology tests in this shared database.
        String test = "hiv_elisa";
        UUID testId = testId(SEROLOGY, test);
        UUID ncMean = UUID.randomUUID();
        UUID agPc = UUID.randomUUID();
        for (Object[] lot : List.of(
                new Object[] {ncMean, 1, "Negative control mean", "BELOW"},
                new Object[] {agPc, 4, "Antigen positive control", "ABOVE"})) {
            jdbc.sql("""
                            INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level,
                                                control_name, lot_no, limit_side, limit_value, valid_from, valid_to)
                            VALUES (:id, :department, :test, 'LIMIT', :level, :name, :lotNo, :side, :limit, :from,
                                    :to)
                            """)
                    .param("id", lot[0])
                    .param("department", SEROLOGY)
                    .param("test", testId)
                    .param("level", lot[1])
                    .param("name", lot[2])
                    .param("lotNo", "HUB-HIVE-" + lot[1])
                    .param("side", lot[3])
                    .param("limit", new java.math.BigDecimal(lot[3].equals("BELOW") ? "0.150" : "0.900"))
                    .param("from", SqlFixtures.utc(at(d0, 0)))
                    .param("to", SqlFixtures.utc(at(d0.plusDays(7), 0)))
                    .update();
        }
        Instant valid = at(d0.plusDays(1), 9);
        run(
                SEROLOGY_ENTRY,
                SEROLOGY,
                test,
                valid,
                NewReading.numeric(ncMean, new java.math.BigDecimal("0.065"), valid),
                NewReading.numeric(agPc, new java.math.BigDecimal("1.700"), valid));
        Instant failed = at(d0.plusDays(2), 9);
        run(
                SEROLOGY_ENTRY,
                SEROLOGY,
                test,
                failed,
                NewReading.numeric(ncMean, new java.math.BigDecimal("0.065"), failed),
                NewReading.numeric(agPc, new java.math.BigDecimal("0.840"), failed));

        JsonNode qc = department(hubOk(DIRECTOR, period(d0, 7)), "serology").get("qc");

        assertThat(qc.at("/runs/runs").asLong()).isEqualTo(2);
        assertThat(qc.at("/runs/rejected").asLong()).isEqualTo(1);
        assertThat(qc.get("openRejectedRuns").asLong()).isEqualTo(1);
        JsonNode last = qc.get("lastViolation");
        assertThat(last.get("test").asString()).isEqualTo(test);
        assertThat(last.get("level").asInt()).isEqualTo(4);
        assertThat(last.get("control").asString()).isEqualTo("Antigen positive control");
        assertThat(strings(last.get("rules"))).containsExactly("KIT_LIMIT");
        assertThat(last.get("reject").asBoolean()).isTrue();
        assertThat(Instant.parse(last.get("measuredAt").asString())).isEqualTo(failed);
    }

    /** A period without runs: zero open rejected runs and no last violation, also with a rejected run just before. */
    @Test
    void aPeriodWithoutRunsHasNoOpenRejectionsAndNoLastViolation() throws Exception {
        LocalDate d0 = nextWindow();
        String test = newNumericTest(HAEM_CHEM);
        UUID lot = numericLot(HAEM_CHEM, test, 1, "HUB-NONE", "5.0", "0.15", at(d0.minusDays(30), 0));
        evaluatedRun(test, lot, at(d0, 0).minusSeconds(1), at(d0, 0).minusSeconds(1), "REJECTED", "1-3s");

        JsonNode qc = department(hubOk(DIRECTOR, period(d0, 7)), "haem-chem").get("qc");

        assertThat(qc.get("available").asBoolean()).isTrue();
        assertThat(qc.get("openRejectedRuns").asLong()).isZero();
        assertThat(qc.at("/runs/runs").asLong()).isZero();
        assertThat(qc.get("lastViolation").isNull()).isTrue();
    }

    // ---- departments shown (S2.10a review, Codex 3) ----

    @Test
    void anEmptyDepartmentListGivesAnEmptyHub() throws Exception {
        doReturn(List.of()).when(departmentDirectory).findAll();

        JsonNode hub = hubOk(DIRECTOR, "range=7d");

        assertThat(hub.get("departments")).isEmpty();
        assertThat(hub.at("/range/preset").asString()).isEqualTo("7d");
    }

    /**
     * S3b.10 (replaces S3b.2's "registered but not on the hub" and "with its panel switched on"): Microbiology is on the
     * Director's hub with its AMR panel, never a generic results panel; the Admin's never lists it (restricted
     * department, D54).
     */
    @Test
    void microbiologyIsOnTheDirectorsHubOnlyAndNeverAsAResultsPanel() throws Exception {
        JsonNode director = hubOk(DIRECTOR, "range=7d");

        assertThat(codes(director)).containsExactly("haem-chem", "micro", "serology");
        assertThat(department(director, "micro").get("kind").asString()).isEqualTo("AMR");
        assertThat(codes(hubOk(ADMIN, "range=7d"))).containsExactly("haem-chem", "serology");
    }

    /** A department without a dashboard configuration still has its figures, and no positivity. */
    @Test
    void aDepartmentWithoutDashboardConfigurationHasFiguresAndNoPositivity() throws Exception {
        LocalDate d0 = nextWindow();
        fixture(d0);
        doReturn(Optional.empty()).when(departmentDashboards).forDepartment(SEROLOGY);

        JsonNode serology = department(hubOk(DIRECTOR, period(d0, 7)), "serology");

        assertThat(serology.get("positivity").isNull()).isTrue();
        assertThat(serology.at("/volume/value/count").asLong()).isEqualTo(5);
        assertThat(serology.at("/turnaroundMedian/value/duration/minutes").asDouble())
                .isEqualTo(60.0);
        assertThat(serology.at("/qc/openRejectedRuns").asLong()).isEqualTo(1);
    }

    /** A panel needs both HUB_READ and DASHBOARD_READ in its department; either alone leaves it out. */
    @Test
    void aPanelNeedsBothHubReadAndDashboardReadInItsDepartment() throws Exception {
        String hubOnly = testRole("TEST_HUB_ONLY", "HUB_READ");
        String hubAndDashboard = testRole("TEST_HUB_DASHBOARD", "HUB_READ", "DASHBOARD_READ", "QC_READ");
        String withoutDashboard =
                testUser("hub.nodash.", Map.of(HAEM_CHEM, List.of(hubOnly), SEROLOGY, List.of(hubAndDashboard)));
        String withoutHub =
                testUser("hub.nohub.", Map.of(HAEM_CHEM, List.of("DATA_ENTRY"), SEROLOGY, List.of(hubAndDashboard)));

        for (String user : List.of(withoutDashboard, withoutHub)) {
            assertThat(codes(hubOk(user, "range=7d"))).as(user).containsExactly("serology");
        }
    }

    // ---- QC_READ (S2.10a review, privacy 1) ----

    /** A department's QC section needs QC_READ there; without it the section is typed unavailable, with no values. */
    @Test
    void aQcSectionNeedsQcReadInItsDepartment() throws Exception {
        LocalDate d0 = nextWindow();
        fixture(d0);
        String noQc = testRole("TEST_HUB_NO_QC", "HUB_READ", "DASHBOARD_READ");
        String withQc = testRole("TEST_HUB_DASHBOARD", "HUB_READ", "DASHBOARD_READ", "QC_READ");
        String user = testUser("hub.noqc.", Map.of(HAEM_CHEM, List.of(withQc), SEROLOGY, List.of(noQc)));

        MvcResult result = hub(user, period(d0, 7));

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode hub = json(result);
        assertUnavailable(department(hub, "serology").get("qc"), "NOT_PERMITTED");
        assertThat(department(hub, "serology").at("/volume/value/count").asLong())
                .as("the results figures are unaffected")
                .isEqualTo(5);
        assertThat(department(hub, "haem-chem").at("/qc/openRejectedRuns").asLong())
                .isEqualTo(1);
        assertThat(department(hub, "serology").toString()).doesNotContain("KIT_CONTROL_MISMATCH");
    }

    // ---- isolation ----

    @Test
    void departmentUsersGet403AlsoAfterTheDirectorWarmedTheCache() throws Exception {
        LocalDate d0 = nextWindow();
        fixture(d0);
        micro.fixture(d0);
        hubOk(DIRECTOR, "range=7d");
        hubOk(DIRECTOR, period(d0, 7));
        String bothHeads =
                testUser("both.heads.", Map.of(HAEM_CHEM, List.of("LAB_HEAD"), SEROLOGY, List.of("LAB_HEAD")));

        for (String user : List.of(
                HAEM_CHEM_HEAD, HAEM_CHEM_ENTRY, SEROLOGY_HEAD, SEROLOGY_ENTRY, MICRO_HEAD, MICRO_ENTRY, bothHeads)) {
            for (String query : List.of("range=7d", period(d0, 7), "range=1y")) {
                MvcResult refused = hub(user, query);
                assertThat(refused.getResponse().getStatus())
                        .as(user + " " + query)
                        .isEqualTo(403);
                assertThat(MediaType.parseMediaType(refused.getResponse().getContentType())
                                .equalsTypeAndSubtype(MediaType.APPLICATION_PROBLEM_JSON))
                        .as("Problem Details")
                        .isTrue();
                assertThat(refused.getResponse().getContentAsString())
                        .as("no figures and no department in a refusal")
                        .doesNotContain("departments")
                        .doesNotContain("haem-chem")
                        .doesNotContain("Microbiology")
                        .doesNotContain("amr.")
                        .doesNotContain("count");
            }
        }
        assertThat(getWithToken("not-a-token", HUB).getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void theRefusalComesBeforeReadinessSoA503IsNeverShownToADepartmentUser() throws Exception {
        qcReadiness.force(QcPreparationState.PREPARING);
        rollupReadiness.forceBuilding(true);

        assertThat(hub(SEROLOGY_ENTRY, "").getResponse().getStatus()).isEqualTo(403);
        assertThat(hub(HAEM_CHEM_HEAD, "").getResponse().getStatus()).isEqualTo(403);
    }

    /** Defence in depth: the service itself refuses a caller without HUB_READ, whatever the controller does. */
    @Test
    void theServiceRefusesACallerWithoutHubRead() {
        for (String user : List.of(HAEM_CHEM_HEAD, SEROLOGY_ENTRY)) {
            try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(user))) {
                assertThatThrownBy(() -> hubService.hub("7d", null, null))
                        .as(user)
                        .isInstanceOf(AccessDeniedException.class);
            }
        }
    }

    // ---- QC readiness ----

    @ParameterizedTest(name = "{0}")
    @EnumSource(
            value = QcPreparationState.class,
            names = {"PREPARING", "FAILED", "DISABLED"})
    void whileQcResultsAreNotReadyEveryQcSectionIsUnavailableAndTheRestIsUnaffected(QcPreparationState state)
            throws Exception {
        LocalDate d0 = nextWindow();
        fixture(d0);
        micro.fixture(d0);
        String period = period(d0, 7);
        JsonNode ready = hubOk(DIRECTOR, period);

        qcReadiness.force(state);
        MvcResult preparing = hub(DIRECTOR, period);
        assertThat(preparing.getResponse().getStatus()).isEqualTo(200);
        JsonNode hub = json(preparing);
        // S3b.10: QC not configured is decided first, so Microbiology never reads "being prepared".
        assertUnavailable(department(hub, "micro").get("qc"), "NOT_CONFIGURED");
        assertThat(department(hub, "micro"))
                .as("the AMR figures are unaffected")
                .isEqualTo(department(ready, "micro"));
        assertThat(department(hub, "micro").at("/amrKpis/0/amr/value/count").asLong())
                .isEqualTo(6);
        for (String code : List.of("haem-chem", "serology")) {
            JsonNode panel = department(hub, code);
            assertUnavailable(panel.get("qc"), state.name());
            assertThat(panel.get("volume"))
                    .as("results figures are unaffected")
                    .isEqualTo(department(ready, code).get("volume"));
            assertThat(panel.get("turnaroundMedian"))
                    .isEqualTo(department(ready, code).get("turnaroundMedian"));
            assertThat(panel.get("positivity"))
                    .isEqualTo(department(ready, code).get("positivity"));
        }
        assertThat(preparing.getResponse().getContentAsString())
                .as("no QC counts, statuses or rules anywhere")
                .doesNotContain("reviewOpen")
                .doesNotContain("1-2s")
                .doesNotContain("KIT_CONTROL_MISMATCH");

        qcReadiness.release();
        JsonNode recovered = hubOk(DIRECTOR, period);
        assertThat(recovered)
                .as("after recovery to READY the evaluated values return")
                .isEqualTo(ready);
        assertThat(department(recovered, "haem-chem").at("/qc/openRejectedRuns").asLong())
                .isEqualTo(1);
    }

    /**
     * S3b.10 review: QC not configured is decided before the QC readiness for a results panel too. With Serology's QC
     * stubbed as not configured, under each forced state Serology's QC section stays NOT_CONFIGURED while Haem/Chem's
     * shows the forced state.
     */
    @ParameterizedTest(name = "{0}")
    @EnumSource(
            value = QcPreparationState.class,
            names = {"PREPARING", "FAILED", "DISABLED"})
    void qcNotConfiguredIsDecidedBeforeTheQcReadinessForAResultsPanel(QcPreparationState state) throws Exception {
        LocalDate d0 = nextWindow();
        fixture(d0);
        String period = period(d0, 7);
        doReturn(false).when(departmentDashboards).qcConfigured(SEROLOGY);

        qcReadiness.force(state);
        JsonNode hub = hubOk(DIRECTOR, period);

        assertUnavailable(department(hub, "serology").get("qc"), "NOT_CONFIGURED");
        assertThat(department(hub, "serology").at("/volume/value/count").asLong())
                .as("Serology's results figures are unaffected")
                .isEqualTo(5);
        assertUnavailable(department(hub, "haem-chem").get("qc"), state.name());
        assertUnavailable(department(hub, "micro").get("qc"), "NOT_CONFIGURED");
    }

    /**
     * A raw reading written without its evaluation (as a seed does before the backfill) while the state still says
     * READY: that department's QC section is unavailable (never counted as an accepted run); the other department is
     * unaffected; after the evaluation the reading appears with its real status.
     */
    @Test
    void aDepartmentWithAnUnevaluatedReadingShowsItsQcSectionAsBeingPrepared() throws Exception {
        LocalDate d0 = nextWindow();
        String period = period(d0, 7);
        String test = newNumericTest(HAEM_CHEM);
        UUID lot = numericLot(HAEM_CHEM, test, 1, "HUB-RAW", "5.0", "0.15", at(d0.minusDays(30), 0));
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        UUID run = fixtures.qcRun(HAEM_CHEM, testId(HAEM_CHEM, test), at(d0, 8));
        fixtures.numericQcMeasurement(
                HAEM_CHEM, testId(HAEM_CHEM, test), run, lot, 5.9, at(d0, 8), userId(HAEM_CHEM_ENTRY));
        assertThat(qcReadiness.state()).isEqualTo(QcPreparationState.READY);

        JsonNode hub = hubOk(DIRECTOR, period);
        assertUnavailable(department(hub, "haem-chem").get("qc"), "PREPARING");
        assertThat(department(hub, "serology").at("/qc/available").asBoolean())
                .as("Serology's QC is evaluated")
                .isTrue();

        reevaluate(HAEM_CHEM_HEAD, HAEM_CHEM, test);

        JsonNode evaluated = department(hubOk(DIRECTOR, period), "haem-chem").get("qc");
        assertThat(evaluated.get("available").asBoolean()).isTrue();
        assertThat(evaluated.at("/runs/accepted").asLong()).isZero();
        assertThat(evaluated.at("/runs/rejected").asLong()).as("z = +6: 1-3s").isEqualTo(1);
        assertThat(evaluated.get("openRejectedRuns").asLong()).isEqualTo(1);
        assertThat(strings(evaluated.at("/lastViolation/rules"))).containsExactly("1-2s", "1-3s");
    }

    @Test
    void whileTheRollupsAreBuiltTheHubIs503() throws Exception {
        rollupReadiness.forceBuilding(true);

        MvcResult building = hub(DIRECTOR, "range=7d");
        assertThat(building.getResponse().getStatus()).isEqualTo(503);
        assertThat(building.getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("10");
        assertThat(building.getResponse().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        assertThat(json(building).get("title").asString()).isEqualTo(StatisticsPreparingException.TITLE);

        rollupReadiness.forceBuilding(false);
        assertThat(hub(DIRECTOR, "range=7d").getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void anInvalidPeriodIs400WithFieldErrors() throws Exception {
        MvcResult reversed = hub(DIRECTOR, "from=2026-11-02&to=2026-11-01");
        assertThat(reversed.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(reversed).at("/errors/0/field").asString()).isEqualTo("to");
        MvcResult preset = hub(DIRECTOR, "range=1y");
        assertThat(preset.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(preset).at("/errors/0/field").asString()).isEqualTo("range");
    }

    // ---- shape and privacy ----

    @Test
    void thePayloadHasExactlyTheDocumentedShape() throws Exception {
        LocalDate d0 = nextWindow();
        fixture(d0);
        micro.fixture(d0);

        JsonNode hub = hubOk(DIRECTOR, period(d0, 7));

        assertThat(fields(hub)).containsExactlyInAnyOrder("range", "previousRange", "departments");
        int amrPanels = 0;
        for (JsonNode panel : hub.get("departments")) {
            assertThat(fields(panel))
                    .containsExactlyInAnyOrder(
                            "department",
                            "departmentName",
                            "kind",
                            "volume",
                            "positivity",
                            "turnaroundMedian",
                            "qc",
                            "amrKpis");
            assertThat(fields(panel.get("qc")))
                    .containsExactlyInAnyOrder("available", "state", "openRejectedRuns", "runs", "lastViolation");
            if (panel.get("kind").asString().equals("AMR")) {
                amrPanels++;
                assertThat(panel.get("volume").isNull()).isTrue();
                assertThat(panel.get("positivity").isNull()).isTrue();
                assertThat(panel.get("turnaroundMedian").isNull()).isTrue();
                assertUnavailable(panel.get("qc"), "NOT_CONFIGURED");
                assertThat(panel.get("amrKpis")).hasSize(5);
                for (JsonNode kpi : panel.get("amrKpis")) {
                    assertThat(fields(kpi))
                            .containsExactlyInAnyOrder(
                                    "metric", "label", "test", "compare", "ci", "specimen", "result", "qc", "amr");
                    assertThat(fields(kpi.get("amr")))
                            .containsExactlyInAnyOrder(
                                    "metric",
                                    "department",
                                    "range",
                                    "facility",
                                    "specimen",
                                    "groupBy",
                                    "value",
                                    "series");
                }
            } else {
                assertThat(panel.get("kind").asString()).isEqualTo("RESULTS");
                assertThat(panel.get("amrKpis").isNull()).isTrue();
                assertThat(panel.get("volume").isObject()).isTrue();
                assertThat(panel.get("turnaroundMedian").isObject()).isTrue();
                assertThat(fields(panel.at("/qc/lastViolation")))
                        .containsExactlyInAnyOrder(
                                "test", "testName", "level", "control", "rules", "reject", "measuredAt");
            }
        }
        assertThat(amrPanels).isEqualTo(1);
        assertThat(fields(department(hub, "serology").get("positivity"))).containsExactlyInAnyOrder("label", "result");
    }

    /**
     * The hub over a period with results and QC runs whose identifiers are known: no patient code, accession number,
     * result, sample, QC run or reading id appears in the payload or in any log line, with the application's and
     * Spring's loggers at DEBUG.
     */
    @Test
    void noIdentifierInThePayloadOrTheLogs(CapturedOutput output) throws Exception {
        LoggingSystem loggingSystem = LoggingSystem.get(getClass().getClassLoader());
        LocalDate d0 = nextWindow();
        Fixture fixture = fixture(d0);
        List<String> identifiers = new ArrayList<>();
        fixture.results()
                .forEach(result -> identifiers.addAll(List.of(
                        result.patientCode(),
                        result.accessionNo(),
                        result.resultId().toString(),
                        result.sampleId().toString())));
        fixture.qcRuns().forEach(run -> {
            identifiers.add(run.runId().toString());
            run.readingIds().forEach(reading -> identifiers.add(reading.toString()));
        });
        // S3b.10: the Microbiology cultures' patient codes, accession numbers, patient, result and sample ids too.
        micro.fixture(d0).forEach(culture -> identifiers.addAll(culture.identifiers()));
        tokenFor(DIRECTOR);
        int logStart = output.getAll().length();

        Map<String, LogLevel> debug = new LinkedHashMap<>();
        List.of("gy.gov.moh.nphrl.labplatform", "org.springframework.web", "org.springframework.security")
                .forEach(name -> debug.put(name, LogLevel.DEBUG));
        String payload;
        try (LoggingPins.Raised raised = LoggingPins.raise(loggingSystem, debug)) {
            LoggingPins.assertEffective(loggingSystem);
            payload = hub(DIRECTOR, period(d0, 7)).getResponse().getContentAsString();
        }
        String logs = output.getAll().substring(logStart);

        assertThat(payload).as("the payload holds figures").contains("\"count\":3");
        assertThat(payload).as("the Microbiology panel's figures were read").contains("\"count\":6");
        for (String identifier : identifiers) {
            assertThat(payload).doesNotContain(identifier);
            assertThat(logs).doesNotContain(identifier);
        }
    }

    // ---- fixtures and helpers ----

    /**
     * Everything the figures test expects, in the 7-day period from {@code d0} and the 7 days before it:
     *
     * <ul>
     *   <li>Haem/Chem glucose: turnaround 60, 180 and 120 minutes in the period (median 120), 60 before it.
     *   <li>Serology: dengue IgM POSITIVE, POSITIVE, NEGATIVE, NEGATIVE and one HIV screen NON_REACTIVE (a retired
     *       test's stored result, S2.15: it still counts in the volume) in the period (turnaround 60 each), one dengue
     *       IgM NEGATIVE before it.
     *   <li>Haem/Chem QC (a fresh test, one level 5.0 ± 0.15): day 0 accepted, day 1 rejected (z = +4: 1-2s, 1-3s;
     *       review open), day 2 warning (z = -2.33: 1-2s).
     *   <li>Serology QC (dengue IgM with a positive kit control lot of this window): day 3 reads NEGATIVE
     *       (KIT_CONTROL_MISMATCH; review open).
     * </ul>
     */
    private Fixture fixture(LocalDate d0) {
        List<StoredResult> results = store(
                numeric(HAEM_CHEM, "glucose", at(d0, 9), at(d0, 10), "5.0"),
                numeric(HAEM_CHEM, "glucose", at(d0, 10), at(d0, 13), "8.0", "HIGH"),
                numeric(HAEM_CHEM, "glucose", at(d0.plusDays(1), 9), at(d0.plusDays(1), 11), "5.5"),
                numeric(HAEM_CHEM, "glucose", at(d0.minusDays(3), 9), at(d0.minusDays(3), 10), "5.1"),
                qualitative(SEROLOGY, "dengue_igm", at(d0, 9), "POSITIVE", 4),
                qualitative(SEROLOGY, "dengue_igm", at(d0.plusDays(1), 9), "POSITIVE", 3),
                qualitative(SEROLOGY, "dengue_igm", at(d0.plusDays(2), 9), "NEGATIVE", 4),
                qualitative(SEROLOGY, "dengue_igm", at(d0.plusDays(3), 9), "NEGATIVE", 6),
                qualitative(SEROLOGY, "hiv_screen", at(d0.plusDays(3), 10), "NON_REACTIVE", 4),
                qualitative(SEROLOGY, "dengue_igm", at(d0.minusDays(2), 9), "NEGATIVE", 4));

        String numericTest = newNumericTest(HAEM_CHEM);
        UUID level1 = numericLot(HAEM_CHEM, numericTest, 1, "HUB-L1", "5.0", "0.15", at(d0.minusDays(30), 0));
        List<QcWriteResult> runs = new ArrayList<>();
        String[] values = {"5.0", "5.6", "4.65"};
        for (int day = 0; day < values.length; day++) {
            Instant when = at(d0.plusDays(day), 8);
            runs.add(run(HAEM_CHEM_ENTRY, HAEM_CHEM, numericTest, when, reading(level1, values[day], when)));
        }

        // The configured dengue IgM test, not a fresh one: a new Serology test would join every other test's
        // "by test" series in this shared database (MetricsIT). The kit lot is unique and in use only around this
        // window; kit (categorical) lots are not part of qc.precision.
        String kitTest = "dengue_igm";
        UUID positiveControl = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, control_name, lot_no,
                                            expected_value, valid_from, valid_to)
                        VALUES (:id, :department, :test, 'CATEGORICAL', 'Positive control', :lotNo, 'POSITIVE', :from,
                                :to)
                        """)
                .param("id", positiveControl)
                .param("department", SEROLOGY)
                .param("test", testId(SEROLOGY, kitTest))
                .param(
                        "lotNo",
                        "HUB-KIT-" + Long.toString(System.nanoTime(), 36).toUpperCase(java.util.Locale.ROOT))
                .param("from", SqlFixtures.utc(at(d0.minusDays(30), 0)))
                .param("to", SqlFixtures.utc(at(d0.plusDays(30), 0)))
                .update();
        Instant kitRun = at(d0.plusDays(3), 8);
        runs.add(run(
                SEROLOGY_ENTRY,
                SEROLOGY,
                kitTest,
                kitRun,
                NewReading.categorical(positiveControl, "NEGATIVE", kitRun)));
        return new Fixture(numericTest, kitTest, results, runs);
    }

    record Fixture(String numericTest, String kitTest, List<StoredResult> results, List<QcWriteResult> qcRuns) {}

    /** An evaluated Haem/Chem run with one reading that violates {@code rules} (REJECTED runs have an open review). */
    private void evaluatedRun(
            String test, UUID lot, Instant runAt, Instant measuredAt, String status, String... rules) {
        evaluatedRun(test, lot, runAt, measuredAt, status, UUID.randomUUID(), rules);
    }

    private void evaluatedRun(
            String test, UUID lot, Instant runAt, Instant measuredAt, String status, UUID readingId, String... rules) {
        UUID testId = testId(HAEM_CHEM, test);
        UUID run = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_run (id, department_id, test_definition_id, run_at, status, review_state,
                                            review_changed_at)
                        VALUES (:id, :department, :test, :runAt, :status, :review,
                                CASE WHEN :review = 'NONE' THEN NULL ELSE now() END)
                        """)
                .param("id", run)
                .param("department", HAEM_CHEM)
                .param("test", testId)
                .param("runAt", SqlFixtures.utc(runAt))
                .param("status", status)
                .param("review", status.equals("REJECTED") ? "OPEN" : "NONE")
                .update();
        jdbc.sql("""
                        INSERT INTO qc_measurement (id, department_id, test_definition_id, control_type, qc_run_id,
                                                    qc_lot_id, value_numeric, measured_at, z_score, violations,
                                                    evaluated_at, entered_by)
                        VALUES (:id, :department, :test, 'NUMERIC', :run, :lot, 5.0, :measuredAt, 0,
                                CAST(:rules AS text[]), now(), :enteredBy)
                        """)
                .param("id", readingId)
                .param("department", HAEM_CHEM)
                .param("test", testId)
                .param("run", run)
                .param("lot", lot)
                .param("measuredAt", SqlFixtures.utc(measuredAt))
                .param("rules", rules)
                .param("enteredBy", userId(HAEM_CHEM_ENTRY))
                .update();
    }

    private MvcResult hub(String username, String query) throws Exception {
        return getAs(username, query.isEmpty() ? HUB : HUB + "?" + query);
    }

    private JsonNode hubOk(String username, String query) throws Exception {
        MvcResult result = hub(username, query);
        assertThat(result.getResponse().getStatus())
                .as("hub %s: %s", query, result.getResponse().getContentAsString())
                .isEqualTo(200);
        return json(result);
    }

    static JsonNode department(JsonNode hub, String code) {
        for (JsonNode panel : hub.get("departments")) {
            if (panel.get("department").asString().equals(code)) {
                return panel;
            }
        }
        throw new AssertionError("no department " + code + " in the hub");
    }

    private static List<String> codes(JsonNode hub) {
        List<String> codes = new ArrayList<>();
        hub.get("departments")
                .forEach(panel -> codes.add(panel.get("department").asString()));
        return codes;
    }

    static JsonNode share(JsonNode phenotypes, String phenotype) {
        for (JsonNode share : phenotypes) {
            if (share.get("phenotype").asString().equals(phenotype)) {
                return share;
            }
        }
        throw new AssertionError("no share " + phenotype);
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asString()));
        return values;
    }

    private static Set<String> fields(JsonNode node) {
        return new TreeSet<>(node.propertyNames());
    }

    private static void assertUnavailable(JsonNode qc, String state) {
        assertThat(qc.get("available").asBoolean()).isFalse();
        assertThat(qc.get("state").asString()).isEqualTo(state);
        assertThat(qc.get("openRejectedRuns").isNull()).as("no counts").isTrue();
        assertThat(qc.get("runs").isNull()).as("no statuses").isTrue();
        assertThat(qc.get("lastViolation").isNull()).as("no rules").isTrue();
    }
}
