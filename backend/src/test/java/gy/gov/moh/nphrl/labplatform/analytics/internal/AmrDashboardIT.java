package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static gy.gov.moh.nphrl.labplatform.AmrKpiLookup.kpi;
import static gy.gov.moh.nphrl.labplatform.analytics.internal.MicroCultureFixtures.kp;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import gy.gov.moh.nphrl.labplatform.analytics.internal.MicroCultureFixtures.Isolate;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * The Microbiology dashboard and the AMR metric endpoints over HTTP (plan S3b.9a; tests first), on hand-checked
 * Microbiology fixtures written with plain SQL in Guyana-day windows of their own:
 *
 * <ul>
 *   <li>contract: {@code GET /api/v1/departments/micro/dashboard} answers the configured KPI row (cultures, blood-culture
 *       positivity, contamination, the ESBL, CRE and MRSA shares with their "not screened" counts), each KPI equal to
 *       its {@code GET /api/v1/metrics/amr.*} answer, and no charts;
 *   <li>the facility filter on the dashboard and every metric; an unknown or inactive facility is 404, and a facility on
 *       a dashboard without AMR figures is 400;
 *   <li>isolation at the HTTP layer with the Problem Details body (privacy review S3b.7, suggestion 4): the Admin gets
 *       403 and every other department's users 404, with or without a facility (authorisation before the facility
 *       lookup, so nobody outside can probe facility codes) and before any AMR query; the Director and Microbiology's
 *       users get 200;
 *   <li>no identifiers in any response; figures current on the next request after a save (never cached).
 * </ul>
 *
 * <p>Synthetic only: coded patients, standard organism and phenotype vocabulary, illustrative facility codes.
 */
class AmrDashboardIT extends MetricsApiSupport {

    static final UUID MICRO = SeededDepartments.MICRO_ID;
    static final String MICRO_HEAD = "micro.head";
    static final String MICRO_ENTRY = "micro.entry";
    static final String DASHBOARD = "/api/v1/departments/micro/dashboard";

    /**
     * S2.15 (D61): the AMR dashboard and metrics take the "This quarter" and "This year" presets like the other metrics
     * (the same period parser): from the first day of the current calendar quarter, or 1 January, to today in Guyana,
     * with a previous period of the same number of days.
     */
    @Test
    void theAmrDashboardAndMetricsTakeThisQuarterAndThisYear() throws Exception {
        LocalDate today = LocalDate.now(GUYANA);
        LocalDate quarter = LocalDate.of(today.getYear(), (today.getMonthValue() - 1) / 3 * 3 + 1, 1);
        LocalDate year = LocalDate.of(today.getYear(), 1, 1);

        MvcResult metric = getAs(MICRO_HEAD, "/api/v1/metrics/amr.cultures?department=micro&range=quarter");
        MvcResult dashboard = getAs(MICRO_HEAD, DASHBOARD + "?range=year");

        assertThat(metric.getResponse().getStatus())
                .as(metric.getResponse().getContentAsString())
                .isEqualTo(200);
        JsonNode metricRange = json(metric).get("range");
        assertThat(metricRange.get("preset").asString()).isEqualTo("quarter");
        assertThat(metricRange.get("firstDay").asString()).isEqualTo(quarter.toString());
        assertThat(metricRange.get("lastDay").asString()).isEqualTo(today.toString());
        assertThat(dashboard.getResponse().getStatus())
                .as(dashboard.getResponse().getContentAsString())
                .isEqualTo(200);
        JsonNode dashboardRange = json(dashboard).get("range");
        assertThat(dashboardRange.get("preset").asString()).isEqualTo("year");
        assertThat(dashboardRange.get("firstDay").asString()).isEqualTo(year.toString());
        assertThat(dashboardRange.get("lastDay").asString()).isEqualTo(today.toString());
        long days = java.time.temporal.ChronoUnit.DAYS.between(year, today) + 1;
        assertThat(dashboardRange.get("days").asLong()).isEqualTo(days);
        assertThat(json(dashboard).at("/previousRange/lastDay").asString())
                .isEqualTo(year.minusDays(1).toString());
        assertThat(json(dashboard).at("/previousRange/days").asLong()).isEqualTo(days);
    }

    /** The five AMR metrics, each with one grouping it supports. */
    static final List<String> AMR_QUERIES = List.of(
            "amr.cultures?groupBy=specimen",
            "amr.positivity?groupBy=facility",
            "amr.contamination?groupBy=month",
            "amr.priority_resistance?groupBy=facility",
            "amr.top_organisms?groupBy=organism");

    // ---- contract ----

    /**
     * Six cultures: blood at GPH (NO_GROWTH, CONTAMINATED, ORGANISM_ISOLATED with CRE Klebsiella), blood at NARH
     * (ORGANISM_ISOLATED with an unscreened Klebsiella; REJECTED) and urine at NARH (ORGANISM_ISOLATED, E. coli with
     * ESBL).
     */
    @Test
    void theDashboardIsTheConfiguredAmrKpiRowWithTheMetricEndpointsFigures() throws Exception {
        LocalDate d0 = nextWindow();
        fixture(d0);
        String period = period(d0, 7);

        JsonNode dashboard = dashboardOk(MICRO_HEAD, "micro", period);

        assertThat(dashboard.get("department").asString()).isEqualTo("micro");
        assertThat(dashboard.get("departmentName").asString()).isEqualTo("Microbiology");
        assertThat(dashboard.get("charts"))
                .as("the charts read the metric endpoints")
                .isEmpty();
        JsonNode kpis = dashboard.get("kpis");
        assertThat(metrics(kpis))
                .containsExactly(
                        "amr.cultures",
                        "amr.positivity",
                        "amr.positivity",
                        "amr.contamination",
                        "amr.priority_resistance");
        for (JsonNode kpi : kpis) {
            assertThat(kpi.get("result").isNull()).isTrue();
            assertThat(kpi.get("qc").isNull()).isTrue();
            assertThat(kpi.get("test").isNull()).isTrue();
            assertThat(kpi.get("compare").asBoolean()).isFalse();
            assertThat(kpi.at("/amr/facility").isNull()).isTrue();
            assertThat(kpi.at("/amr/groupBy").isNull()).isTrue();
            assertThat(kpi.at("/amr/series")).isEmpty();
            assertThat(kpi.at("/amr/range")).isEqualTo(dashboard.get("range"));
        }

        // Cultures: all six, REJECTED included.
        assertThat(kpis.get(0).at("/amr/value/count").asLong()).isEqualTo(6);
        assertThat(kpis.get(0).get("specimen").isNull()).isTrue();

        // S3b.15: culture positivity over every specimen: 3 of 5 performed cultures (REJECTED left out), the
        // positivity card's whole-period figure (the value of amr.positivity?groupBy=specimen).
        JsonNode allSpecimens = kpi(kpis, "amr.positivity", null);
        assertThat(allSpecimens.get("label").asString()).isEqualTo("Culture positivity");
        assertThat(allSpecimens.get("specimen").isNull()).isTrue();
        assertThat(allSpecimens.at("/amr/specimen").isNull()).isTrue();
        assertThat(allSpecimens.get("ci").asBoolean()).isTrue();
        assertRate(allSpecimens.at("/amr/value/rate"), 3, 5);

        // Blood-culture positivity: 2 of 4 performed blood cultures (the urine culture is left out).
        JsonNode positivity = kpi(kpis, "amr.positivity", "BLOOD");
        assertThat(positivity.get("label").asString()).isEqualTo("Blood-culture positivity");
        assertThat(positivity.get("specimen").asString()).isEqualTo("BLOOD");
        assertThat(positivity.at("/amr/specimen").asString()).isEqualTo("BLOOD");
        assertThat(positivity.get("ci").asBoolean()).isTrue();
        assertRate(positivity.at("/amr/value/rate"), 2, 4);
        JsonNode bySpecimen = metricOk(MICRO_HEAD, "amr.positivity", "department=micro&groupBy=specimen&" + period);
        assertThat(positivity.at("/amr/value"))
                .isEqualTo(point(bySpecimen, "BLOOD").get("value"));
        assertThat(allSpecimens.at("/amr/value"))
                .as("the new KPI is the card's whole-period figure")
                .isEqualTo(bySpecimen.get("value"));

        // Contamination: 1 of 4 performed blood cultures.
        assertRate(kpi(kpis, "amr.contamination", null).at("/amr/value/rate"), 1, 4);
        assertThat(kpi(kpis, "amr.contamination", null).get("specimen").isNull())
                .isTrue();

        // Priority resistance: ESBL and CRE over two screened Enterobacterales, one not screened; no S. aureus.
        JsonNode shares = kpi(kpis, "amr.priority_resistance", null).at("/amr/value/phenotypes");
        assertThat(share(shares, "ESBL").get("resistant").asLong()).isEqualTo(1);
        assertThat(share(shares, "ESBL").get("screened").asLong()).isEqualTo(2);
        assertThat(share(shares, "ESBL").get("notScreened").asLong()).isEqualTo(1);
        assertThat(share(shares, "CRE").get("resistant").asLong()).isEqualTo(1);
        assertThat(share(shares, "CRE").get("notScreened").asLong()).isEqualTo(1);
        assertThat(share(shares, "MRSA").get("screened").asLong()).isZero();
        assertThat(share(shares, "ESBL").get("tooFewIsolates").asBoolean()).isTrue();
        assertThat(share(shares, "ESBL").get("share").isNull()).isTrue();

        // Every KPI without a specimen equals its metric endpoint's answer (S3b.15: the new positivity KPI too).
        List<String> withoutSpecimen = new ArrayList<>();
        for (JsonNode kpi : kpis) {
            if (!kpi.get("specimen").isNull()) {
                continue;
            }
            String metric = kpi.get("metric").asString();
            withoutSpecimen.add(metric);
            assertThat(kpi.get("amr")).as(metric).isEqualTo(metricOk(MICRO_HEAD, metric, "department=micro&" + period));
        }
        assertThat(withoutSpecimen)
                .containsExactly("amr.cultures", "amr.positivity", "amr.contamination", "amr.priority_resistance");
    }

    /** The facility filter: the dashboard and every metric answer for the samples one facility sent. */
    @Test
    void theFacilityFilterNarrowsTheDashboardAndEveryMetric() throws Exception {
        LocalDate d0 = nextWindow();
        fixture(d0);
        String period = period(d0, 7);

        JsonNode gph =
                dashboardOk(MICRO_ENTRY, "micro", period + "&facility=GPH").get("kpis");
        JsonNode narh =
                dashboardOk(MICRO_ENTRY, "micro", period + "&facility=NARH").get("kpis");
        JsonNode national = dashboardOk(MICRO_ENTRY, "micro", period).get("kpis");

        for (JsonNode kpi : gph) {
            assertThat(kpi.at("/amr/facility").asString()).isEqualTo("GPH");
        }
        assertThat(gph.get(0).at("/amr/value/count").asLong()).isEqualTo(3);
        assertThat(narh.get(0).at("/amr/value/count").asLong()).isEqualTo(3);
        assertRate(kpi(gph, "amr.positivity", "BLOOD").at("/amr/value/rate"), 1, 3);
        assertRate(kpi(narh, "amr.positivity", "BLOOD").at("/amr/value/rate"), 1, 1);
        assertRate(kpi(gph, "amr.contamination", null).at("/amr/value/rate"), 1, 3);
        assertRate(kpi(narh, "amr.contamination", null).at("/amr/value/rate"), 0, 1);
        assertThat(share(kpi(gph, "amr.priority_resistance", null).at("/amr/value/phenotypes"), "CRE")
                        .get("resistant")
                        .asLong())
                .isEqualTo(1);
        assertThat(share(kpi(narh, "amr.priority_resistance", null).at("/amr/value/phenotypes"), "CRE")
                        .get("resistant")
                        .asLong())
                .isZero();
        assertThat(share(kpi(narh, "amr.priority_resistance", null).at("/amr/value/phenotypes"), "ESBL")
                        .get("resistant")
                        .asLong())
                .isEqualTo(1);
        assertThat(gph.get(0).at("/amr/value/count").asLong()
                        + narh.get(0).at("/amr/value/count").asLong())
                .as("the two facilities sum to the national count")
                .isEqualTo(national.get(0).at("/amr/value/count").asLong());

        // S3b.15: the all-specimens positivity per facility (GPH: 1 of 3 performed blood cultures; NARH: the blood
        // and the urine culture grew an organism, the REJECTED one is left out), each the value of
        // amr.positivity?groupBy=specimen for the same facility.
        assertRate(kpi(gph, "amr.positivity", null).at("/amr/value/rate"), 1, 3);
        assertRate(kpi(narh, "amr.positivity", null).at("/amr/value/rate"), 2, 2);
        assertRate(kpi(national, "amr.positivity", null).at("/amr/value/rate"), 3, 5);
        for (String facility : List.of("GPH", "NARH")) {
            JsonNode answer = facility.equals("GPH") ? gph : narh;
            assertThat(kpi(answer, "amr.positivity", null).at("/amr/value"))
                    .as(facility)
                    .isEqualTo(metricOk(
                                    MICRO_ENTRY,
                                    "amr.positivity",
                                    "department=micro&groupBy=specimen&facility=" + facility + "&" + period)
                            .get("value"));
        }

        for (String query : AMR_QUERIES) {
            String metric = query.substring(0, query.indexOf('?'));
            JsonNode filtered = metricOk(
                    MICRO_ENTRY,
                    metric,
                    query.substring(query.indexOf('?') + 1) + "&department=micro&facility=NARH&" + period);
            assertThat(filtered.get("facility").asString()).as(query).isEqualTo("NARH");
            assertThat(filtered.get("metric").asString()).isEqualTo(metric);
        }
        assertThat(metricOk(MICRO_ENTRY, "amr.cultures", "department=micro&facility=GPH&" + period)
                        .at("/value/count")
                        .asLong())
                .isEqualTo(3);
    }

    /** An unknown or inactive facility is a 404 with Problem Details; a facility on another dashboard is a 400. */
    @Test
    void anUnknownOrInactiveFacilityIsNotFoundAndOtherDashboardsRefuseAFacility() throws Exception {
        LocalDate d0 = nextWindow();
        String period = period(d0, 7);

        assertProblem(dashboard(MICRO_HEAD, "micro", period + "&facility=ZZZZ"), 404);
        for (String query : AMR_QUERIES) {
            assertProblem(
                    metric(
                            MICRO_HEAD,
                            query.substring(0, query.indexOf('?')),
                            "department=micro&facility=ZZZZ&" + period),
                    404);
        }
        jdbc.sql("UPDATE facility SET active = false WHERE code = 'FWH'").update();
        try {
            assertProblem(dashboard(DIRECTOR, "micro", period + "&facility=FWH"), 404);
            assertProblem(metric(DIRECTOR, "amr.cultures", "department=micro&facility=FWH&" + period), 404);
        } finally {
            jdbc.sql("UPDATE facility SET active = true WHERE code = 'FWH'").update();
        }
        assertThat(dashboardOk(DIRECTOR, "micro", period + "&facility=FWH")
                        .at("/kpis/0/amr/facility")
                        .asString())
                .as("active again")
                .isEqualTo("FWH");

        JsonNode tooLong = assertProblem(dashboard(MICRO_HEAD, "micro", period + "&facility=" + "X".repeat(65)), 400);
        assertThat(tooLong.toString()).contains("facility");
        JsonNode haemChem = assertProblem(dashboard(HAEM_CHEM_HEAD, "haem-chem", period + "&facility=GPH"), 400);
        assertThat(haemChem.get("errors").get(0).get("field").asString()).isEqualTo("facility");
        assertThat(dashboardOk(HAEM_CHEM_HEAD, "haem-chem", period)
                        .at("/kpis/0/amr")
                        .isNull())
                .as("other dashboards are unchanged: no AMR figures")
                .isTrue();
        assertProblem(metric(MICRO_HEAD, "amr.contamination", "department=micro&groupBy=specimen&" + period), 400);
        assertProblem(metric(MICRO_HEAD, "amr.unknown", "department=micro&" + period), 404);
    }

    /**
     * Another department's routes answer the same 404 with or without a facility, before any facility lookup: an AMR
     * metric for a department the caller cannot see ("Department not found.") or one without cultures ("This department
     * has no culture results."), and a dashboard the caller cannot see (a 404, never the facility 400).
     */
    @Test
    void anotherDepartmentAnswersTheSameNotFoundWithOrWithoutAFacility() throws Exception {
        String period = period(nextWindow(), 7);
        List<String> variants = List.of("", "&facility=GPH", "&facility=ZZZZ");

        record Case(String user, String path, String detail) {}
        List<Case> cases = List.of(
                new Case(MICRO_HEAD, METRICS + "amr.cultures?department=haem-chem&" + period, "Department not found."),
                new Case(
                        DIRECTOR,
                        METRICS + "amr.cultures?department=haem-chem&" + period,
                        "This department has no culture results."),
                new Case(SEROLOGY_ENTRY, "/api/v1/departments/haem-chem/dashboard?" + period, "Department not found."));
        for (Case call : cases) {
            JsonNode first = null;
            for (String variant : variants) {
                JsonNode problem = assertProblem(getAs(call.user(), call.path() + variant), 404);
                assertThat(problem.get("detail").asString())
                        .as("%s %s%s", call.user(), call.path(), variant)
                        .isEqualTo(call.detail());
                if (first == null) {
                    first = problem;
                } else {
                    assertThat(problem)
                            .as("%s %s%s", call.user(), call.path(), variant)
                            .isEqualTo(first);
                }
            }
        }
        verifyNoInteractions(amrMetricsJdbc);
        verifyNoInteractions(facilities);
    }

    // ---- isolation (DepartmentIsolationIT, HTTP layer) ----

    /**
     * Admin 403 and other departments 404 on all six routes, with no facility and with a known, an unknown and an
     * inactive facility code, before any AMR query and before any facility lookup, with the same Problem Details body
     * for every facility variant: an unauthorised caller cannot tell facility codes apart. The Director and
     * Microbiology's users get 200.
     */
    @Test
    void theAdminIsForbiddenOtherDepartmentsGetNotFoundAndNobodyOutsideCanProbeFacilities() throws Exception {
        LocalDate d0 = nextWindow();
        fixture(d0);
        String period = period(d0, 7);
        List<String> variants = List.of("", "&facility=GPH", "&facility=ZZZZ", "&facility=FWH");
        Map<String, Integer> refused = new LinkedHashMap<>();
        refused.put(ADMIN, 403);
        for (String user : List.of(HAEM_CHEM_HEAD, HAEM_CHEM_ENTRY, SEROLOGY_HEAD, SEROLOGY_ENTRY)) {
            refused.put(user, 404);
        }
        List<String> routes = new ArrayList<>();
        routes.add(DASHBOARD + "?" + period);
        for (String query : AMR_QUERIES) {
            routes.add(METRICS + query.substring(0, query.indexOf('?')) + "?department=micro&" + period);
        }

        jdbc.sql("UPDATE facility SET active = false WHERE code = 'FWH'").update();
        try {
            for (Map.Entry<String, Integer> caller : refused.entrySet()) {
                for (String route : routes) {
                    JsonNode first = null;
                    for (String variant : variants) {
                        JsonNode problem = assertProblem(getAs(caller.getKey(), route + variant), caller.getValue());
                        if (first == null) {
                            first = problem;
                        } else {
                            assertThat(problem)
                                    .as("%s %s%s: the same answer for every facility", caller.getKey(), route, variant)
                                    .isEqualTo(first);
                        }
                    }
                }
            }
        } finally {
            jdbc.sql("UPDATE facility SET active = true WHERE code = 'FWH'").update();
        }
        verifyNoInteractions(amrMetricsJdbc);
        verifyNoInteractions(facilities);

        for (String user : List.of(DIRECTOR, MICRO_HEAD, MICRO_ENTRY)) {
            JsonNode kpis = dashboardOk(user, "micro", period).get("kpis");
            assertThat(kpis.get(0).at("/amr/value/count").asLong()).as(user).isEqualTo(6);
            for (String query : AMR_QUERIES) {
                String metric = query.substring(0, query.indexOf('?'));
                metricOk(user, metric, query.substring(query.indexOf('?') + 1) + "&department=micro&" + period);
                metricOk(user, metric, "department=micro&facility=GPH&" + period);
            }
        }
        verify(facilities, atLeastOnce()).findByCode("GPH");
    }

    /** Aggregates only: no patient code, accession number or row id in any dashboard or metric answer. */
    @Test
    void responsesCarryNoIdentifiers() throws Exception {
        LocalDate d0 = nextWindow();
        String patientCode = patientCode();
        String accession = accessionNo();
        UUID patient = patient(patientCode);
        UUID result = culture(accession, at(d0, 9), patient, "GPH", "BLOOD", "ORGANISM_ISOLATED", kp(true, "CRE"));
        UUID sample = jdbc.sql("SELECT sample_id FROM result WHERE id = :id")
                .param("id", result)
                .query(UUID.class)
                .single();
        String period = period(d0, 7);

        List<String> answers = new ArrayList<>();
        for (String user : List.of(DIRECTOR, MICRO_HEAD, MICRO_ENTRY)) {
            for (String facility : List.of("", "&facility=GPH")) {
                answers.add(dashboardOk(user, "micro", period + facility).toString());
                for (String query : AMR_QUERIES) {
                    String metric = query.substring(0, query.indexOf('?'));
                    answers.add(metricOk(
                                    user,
                                    metric,
                                    query.substring(query.indexOf('?') + 1) + "&department=micro&" + period + facility)
                            .toString());
                }
            }
        }
        assertThat(answers)
                .hasSize(3 * 2 * 6)
                .allSatisfy(text -> assertThat(text)
                        .doesNotContain(patientCode)
                        .doesNotContain(accession)
                        .doesNotContain(patient.toString())
                        .doesNotContain(result.toString())
                        .doesNotContain(sample.toString()));
        assertThat(answers.get(0)).as("the scan covered the fixture").contains("\"resistant\":1");
    }

    /** Never cached: a culture saved after a dashboard answer shows on the next request. */
    @Test
    void aNewCultureShowsOnTheNextRequest() throws Exception {
        LocalDate d0 = nextWindow();
        String period = period(d0, 7);
        assertThat(dashboardOk(MICRO_HEAD, "micro", period)
                        .at("/kpis/0/amr/value/count")
                        .asLong())
                .isZero();

        culture(accessionNo(), at(d0, 9), patient(patientCode()), "GPH", "BLOOD", "ORGANISM_ISOLATED", kp(true, "CRE"));

        JsonNode kpis = dashboardOk(MICRO_HEAD, "micro", period).get("kpis");
        assertThat(kpis.get(0).at("/amr/value/count").asLong()).isEqualTo(1);
        assertThat(share(kpi(kpis, "amr.priority_resistance", null).at("/amr/value/phenotypes"), "CRE")
                        .get("resistant")
                        .asLong())
                .isEqualTo(1);
    }

    // ---- fixtures (shared with the hub tests: MicroCultureFixtures, S3b.10) ----

    private MicroCultureFixtures micro;

    @BeforeEach
    void cultures() {
        micro = new MicroCultureFixtures(jdbc, testId(MICRO, "culture"), userId(MICRO_ENTRY));
    }

    /** The six cultures of the contract tests ({@link MicroCultureFixtures#fixture}). */
    private void fixture(LocalDate d0) {
        micro.fixture(d0);
    }

    private UUID patient(String code) {
        return micro.patient(code);
    }

    private UUID culture(
            String accession,
            Instant receivedAt,
            UUID patient,
            String facility,
            String specimen,
            String category,
            Isolate... isolates) {
        return micro.culture(accession, receivedAt, patient, facility, specimen, category, isolates);
    }

    // ---- reading ----

    /** The response is {@code status} with an RFC 9457 Problem Details body; returns the body. */
    private JsonNode assertProblem(MvcResult result, int status) throws Exception {
        String body = result.getResponse().getContentAsString();
        assertThat(result.getResponse().getStatus()).as(body).isEqualTo(status);
        assertThat(result.getResponse().getContentType()).as(body).startsWith("application/problem+json");
        JsonNode problem = json(result);
        assertThat(problem.get("status").asInt()).isEqualTo(status);
        assertThat(problem.get("title").asString()).isNotBlank();
        return problem;
    }

    private static List<String> metrics(JsonNode kpis) {
        List<String> names = new ArrayList<>();
        kpis.forEach(kpi -> names.add(kpi.get("metric").asString()));
        return names;
    }

    private static JsonNode point(JsonNode response, String key) {
        for (JsonNode point : response.get("series")) {
            if (point.get("key").asString().equals(key)) {
                return point;
            }
        }
        throw new AssertionError("no point " + key);
    }

    private static JsonNode share(JsonNode phenotypes, String phenotype) {
        for (JsonNode share : phenotypes) {
            if (share.get("phenotype").asString().equals(phenotype)) {
                return share;
            }
        }
        throw new AssertionError("no share " + phenotype);
    }

    private static void assertRate(JsonNode rate, long numerator, long denominator) {
        assertThat(rate.get("numerator").asLong()).isEqualTo(numerator);
        assertThat(rate.get("denominator").asLong()).isEqualTo(denominator);
    }
}
