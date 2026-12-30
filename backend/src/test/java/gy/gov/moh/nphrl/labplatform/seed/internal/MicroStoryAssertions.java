package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/**
 * The acceptance of plan S3b.8, asserted through the S3b.7 AMR metrics (the figures the Microbiology dashboard shows)
 * on seeded data ending on {@code anchor}: the ESBL rise, the CRE cluster, the contamination story, the 30 rule, the
 * volumes and the facilities. Shared by the golden anchor ({@code MicroSeedIT}, full seed) and the anchor sweep
 * ({@code MicroSeedSweepIT}, Microbiology only, fixed clock per anchor). The numbers are the plan's; never loosen
 * them here.
 */
final class MicroStoryAssertions {

    /** One AMR metric of Microbiology as the Microbiology lab head (the JSON of {@code GET /api/v1/metrics/...}). */
    @FunctionalInterface
    interface Metrics {
        JsonNode get(String metric, String range, String from, String to, String groupBy, String facility);
    }

    private final LocalDate anchor;
    private final Metrics metrics;

    MicroStoryAssertions(LocalDate anchor, Metrics metrics) {
        this.anchor = anchor;
        this.metrics = metrics;
    }

    /** The calendar date of seed day {@code day} (0 = first day of the 180, 179 = the anchor). */
    LocalDate date(int day) {
        return anchor.minusDays(SeedContext.DAYS - 1L - day);
    }

    // ---- ESBL rise ----

    /**
     * At the story facility: resistant ESBL first isolates in the last 60 days at least twice those in the 60 days
     * before; each complete calendar month inside the last 60 days above the mean of the earlier complete months; the
     * ESBL share in the last 90 days higher than in the 90 days before, with at least 30 screened in both; and its
     * Klebsiella pneumoniae first isolates rising over the same windows ({@code amr.top_organisms}).
     */
    void esblRise() {
        String facility = MicroSeedGenerator.ESBL_FACILITY;
        long last60 = esbl(window(120, 179), facility).path("resistant").asLong();
        long previous60 = esbl(window(60, 119), facility).path("resistant").asLong();
        assertThat(last60)
                .as(
                        "ESBL at %s: last 60 days (%s) vs the 60 before (%s), anchor %s",
                        facility, last60, previous60, anchor)
                .isGreaterThanOrEqualTo(2 * previous60);

        JsonNode byMonth = metric("amr.priority_resistance", window(0, 179), "month", facility);
        LocalDate lastSixtyFrom = date(120);
        List<Long> inside = new ArrayList<>();
        List<Long> earlier = new ArrayList<>();
        for (JsonNode point : byMonth.path("series")) {
            LocalDate first = LocalDate.parse(point.path("firstDay").asString());
            LocalDate last = LocalDate.parse(point.path("lastDay").asString());
            boolean complete = first.getDayOfMonth() == 1
                    && last.equals(YearMonth.from(first).atEndOfMonth());
            if (!complete) {
                continue;
            }
            long resistant =
                    phenotype(point.path("value"), "ESBL").path("resistant").asLong();
            if (!first.isBefore(lastSixtyFrom)) {
                inside.add(resistant);
            } else if (last.isBefore(lastSixtyFrom)) {
                earlier.add(resistant);
            }
        }
        assertThat(inside)
                .as("complete months inside the last 60 days, anchor %s", anchor)
                .isNotEmpty();
        assertThat(earlier).as("earlier complete months, anchor %s", anchor).isNotEmpty();
        double earlierMean =
                earlier.stream().mapToLong(Long::longValue).average().orElseThrow();
        assertThat(inside)
                .as(
                        "ESBL by complete month inside the last 60 days %s vs earlier %s, anchor %s",
                        inside, earlier, anchor)
                .allSatisfy(count -> assertThat((double) count).isGreaterThan(earlierMean));

        JsonNode last90 = esbl(window(90, 179), facility);
        JsonNode previous90 = esbl(window(0, 89), facility);
        assertThat(last90.path("screened").asLong()).isGreaterThanOrEqualTo(30);
        assertThat(previous90.path("screened").asLong()).isGreaterThanOrEqualTo(30);
        assertThat(last90.path("tooFewIsolates").asBoolean()).isFalse();
        assertThat(previous90.path("tooFewIsolates").asBoolean()).isFalse();
        assertThat(last90.path("share").asDouble())
                .as("ESBL share at %s, last 90 vs the 90 before, anchor %s", facility, anchor)
                .isGreaterThan(previous90.path("share").asDouble());

        assertThat(klebsiella(window(120, 179), facility))
                .as("K. pneumoniae at %s, last 60 days vs the 60 before, anchor %s", facility, anchor)
                .isGreaterThan(klebsiella(window(60, 119), facility));
        assertThat(klebsiella(window(90, 179), facility))
                .as("K. pneumoniae at %s, last 90 days vs the 90 before, anchor %s", facility, anchor)
                .isGreaterThan(klebsiella(window(0, 89), facility));
    }

    // ---- CRE cluster ----

    /**
     * At least 4 CRE first isolates at the cluster facility and at most 1 at any other facility, over a 90-day range
     * ({@code range=90d} when the metrics' clock is the anchor, else the same 90 days as a custom range) and the
     * 180 days, and at least 4 at the cluster facility in a custom range of the cluster's 21 days.
     *
     * @param preset90 use the {@code 90d} preset (the metrics' clock is on the anchor day)
     */
    void creCluster(boolean preset90) {
        JsonNode ninety = preset90
                ? metrics.get("amr.priority_resistance", "90d", null, null, "facility", null)
                : metric("amr.priority_resistance", window(90, 179), "facility", null);
        if (preset90) {
            assertThat(ninety.path("range").path("firstDay").asString()).isEqualTo(date(90).toString());
            assertThat(ninety.path("range").path("lastDay").asString()).isEqualTo(anchor.toString());
        }
        assertCluster(ninety, "90 days");
        assertCluster(metric("amr.priority_resistance", window(0, 179), "facility", null), "180 days");

        String[] cluster = window(MicroSeedGenerator.CRE_FIRST_DAY, MicroSeedGenerator.CRE_LAST_DAY);
        JsonNode weeks = metric("amr.priority_resistance", cluster, null, MicroSeedGenerator.CRE_FACILITY);
        assertThat(phenotype(weeks.path("value"), "CRE").path("resistant").asLong())
                .as("CRE at %s within the cluster's 21 days, anchor %s", MicroSeedGenerator.CRE_FACILITY, anchor)
                .isGreaterThanOrEqualTo(4);
    }

    private void assertCluster(JsonNode byFacility, String range) {
        assertThat(byFacility
                        .path("series")
                        .valueStream()
                        .map(point -> point.path("key").asString()))
                .as("the cluster facility's point over %s, anchor %s", range, anchor)
                .contains(MicroSeedGenerator.CRE_FACILITY);
        for (JsonNode point : byFacility.path("series")) {
            long cre = phenotype(point.path("value"), "CRE").path("resistant").asLong();
            if (!point.path("key").asString().startsWith("DEMO-")) {
                assertThat(cre)
                        .as("D66: no CRE at the real facility %s over %s, anchor %s", point.path("key"), range, anchor)
                        .isZero();
            }
            if (point.path("key").asString().equals(MicroSeedGenerator.CRE_FACILITY)) {
                assertThat(cre)
                        .as("CRE at the cluster facility over %s, anchor %s", range, anchor)
                        .isGreaterThanOrEqualTo(4);
            } else {
                assertThat(cre)
                        .as("CRE at %s over %s, anchor %s", point.path("key").asString(), range, anchor)
                        .isLessThanOrEqualTo(1);
            }
        }
    }

    // ---- contamination ----

    /** Over the 180 days the story facility's blood-culture contamination is at least twice the national rate. */
    void contamination() {
        JsonNode response = metric("amr.contamination", window(0, 179), "facility", null);
        JsonNode national = response.path("value").path("rate");
        JsonNode story = point(response, MicroSeedGenerator.CONTAMINATION_FACILITY)
                .path("value")
                .path("rate");
        assertThat(story.path("denominator").asLong()).isGreaterThanOrEqualTo(60);
        double nationalRate = national.path("rate").asDouble();
        assertThat(story.path("rate").asDouble())
                .as("contamination at %s vs national %s, anchor %s", story, national, anchor)
                .isGreaterThanOrEqualTo(2 * nationalRate);
        // D66: nothing stands out at a real facility. The Wilson lower bound of every real facility's rate is at or
        // below the national rate, and where at least 60 blood cultures were performed the rate itself is below twice
        // the national rate.
        int real = 0;
        for (JsonNode point : response.path("series")) {
            String code = point.path("key").asString();
            if (code.startsWith("DEMO-")) {
                continue;
            }
            real++;
            JsonNode rate = point.path("value").path("rate");
            if (rate.path("denominator").asLong() == 0) {
                continue;
            }
            assertThat(rate.path("lower").asDouble())
                    .as("Wilson lower bound of the contamination at %s, anchor %s", code, anchor)
                    .isLessThanOrEqualTo(nationalRate);
            if (rate.path("denominator").asLong() >= 60) {
                assertThat(rate.path("rate").asDouble())
                        .as("contamination at %s (%s), anchor %s", code, rate, anchor)
                        .isLessThan(2 * nationalRate);
            }
        }
        assertThat(real).isEqualTo(10);
    }

    // ---- D66 ----

    /**
     * The three story facilities are the seed's made-up ones, stored as synthetic and active with their made-up names,
     * and no real facility has a CRE first isolate over the 180 days.
     */
    void storiesSitAtMadeUpFacilities(JdbcClient jdbc) {
        assertThat(List.of(
                        MicroSeedGenerator.ESBL_FACILITY,
                        MicroSeedGenerator.CRE_FACILITY,
                        MicroSeedGenerator.CONTAMINATION_FACILITY))
                .containsExactlyInAnyOrder("DEMO-A", "DEMO-B", "DEMO-C");
        assertThat(jdbc.sql("""
                        SELECT code || '|' || name || '|' || active FROM facility WHERE is_synthetic ORDER BY code
                        """).query(String.class).list())
                .containsExactly(
                        "DEMO-A|Demo Hospital A (made-up)|true",
                        "DEMO-B|Demo Hospital B (made-up)|true",
                        "DEMO-C|Demo Health Centre C (made-up)|true");
        JsonNode byFacility = metric("amr.priority_resistance", window(0, 179), "facility", null);
        int real = 0;
        for (JsonNode point : byFacility.path("series")) {
            if (!point.path("key").asString().startsWith("DEMO-")) {
                real++;
                assertThat(phenotype(point.path("value"), "CRE")
                                .path("resistant")
                                .asLong())
                        .as("CRE at the real facility %s, anchor %s", point.path("key"), anchor)
                        .isZero();
            }
        }
        assertThat(real).isEqualTo(10);
        // No real facility has any contaminated blood culture (privacy review, round 2: quota 0 there).
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM result r JOIN sample s ON s.id = r.sample_id
                          JOIN facility f ON f.id = s.facility_id
                         WHERE r.interpretation = 'CONTAMINATED' AND NOT f.is_synthetic
                        """).query(Long.class).single())
                .as("contaminated blood cultures at real facilities, anchor %s", anchor)
                .isZero();
        // Every planted story isolate (all CRE, and the ESBL rise) is at a made-up facility.
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM result_isolate i JOIN result r ON r.id = i.result_id
                          JOIN sample s ON s.id = r.sample_id JOIN facility f ON f.id = s.facility_id
                         WHERE 'CRE' = ANY(i.phenotypes) AND NOT f.is_synthetic
                        """).query(Long.class).single()).isZero();
    }

    // ---- resistance at real facilities ----

    /**
     * Privacy review, round 2: nothing about resistance stands out at a real facility. For each real facility with 30
     * or more screened isolates over the 180 days, the Wilson 95% lower bound of its ESBL share and of its MRSA share
     * is at or below the national share.
     *
     * @return how many (facility, phenotype) pairs reached 30 screened isolates and were checked
     */
    int realFacilitiesShowNoResistanceThatStandsOut() {
        JsonNode byFacility = metric("amr.priority_resistance", window(0, 179), "facility", null);
        int checked = 0;
        int esblChecked = 0;
        for (String phenotype : List.of("ESBL", "MRSA")) {
            JsonNode national = phenotype(byFacility.path("value"), phenotype);
            assertThat(national.path("share").isNumber())
                    .as("national %s share", phenotype)
                    .isTrue();
            double nationalShare = national.path("share").asDouble();
            for (JsonNode point : byFacility.path("series")) {
                String code = point.path("key").asString();
                JsonNode share = phenotype(point.path("value"), phenotype);
                if (code.startsWith("DEMO-") || share.path("screened").asLong() < 30) {
                    continue;
                }
                checked++;
                if (phenotype.equals("ESBL")) {
                    esblChecked++;
                }
                assertThat(share.path("lower").asDouble())
                        .as(
                                "Wilson lower bound of the %s share at %s (%s) vs national %s, anchor %s",
                                phenotype, code, share, nationalShare, anchor)
                        .isLessThanOrEqualTo(nationalShare);
            }
        }
        // The ESBL check must cover at least one real facility, so it can never go empty unnoticed (code review,
        // round 3); MRSA reaches 30 screened isolates at no real facility with the current volumes.
        assertThat(esblChecked)
                .as("real facilities with 30 or more screened Enterobacterales, anchor %s", anchor)
                .isGreaterThanOrEqualTo(1);
        return checked;
    }

    // ---- the 30 rule ----

    /**
     * At least one monthly per-facility resistance cell answers "too few isolates" with its counts (no share), while
     * the national ESBL share over the 180 days and in every complete month is given.
     */
    void thirtyRule() {
        boolean tooFewWithCounts = false;
        for (String facility : List.of("MDRH", "LRH", "MRH", "BRH", "FWH", "SRH", "LHC")) {
            JsonNode byMonth = metric("amr.priority_resistance", window(0, 179), "month", facility);
            for (JsonNode point : byMonth.path("series")) {
                JsonNode esbl = phenotype(point.path("value"), "ESBL");
                if (esbl.path("tooFewIsolates").asBoolean()) {
                    assertThat(esbl.path("share").isNull()).isTrue();
                    assertThat(esbl.path("lower").isNull()).isTrue();
                    assertThat(esbl.path("screened").asLong()).isLessThan(30);
                    if (esbl.path("screened").asLong() > 0) {
                        tooFewWithCounts = true;
                    }
                }
            }
        }
        assertThat(tooFewWithCounts)
                .as("a monthly per-facility cell with too few isolates and its counts, anchor %s", anchor)
                .isTrue();

        JsonNode national = metric("amr.priority_resistance", window(0, 179), "month", null);
        JsonNode whole = phenotype(national.path("value"), "ESBL");
        assertThat(whole.path("tooFewIsolates").asBoolean()).isFalse();
        assertThat(whole.path("share").isNumber()).isTrue();
        int completeMonths = 0;
        for (JsonNode point : national.path("series")) {
            LocalDate first = LocalDate.parse(point.path("firstDay").asString());
            LocalDate last = LocalDate.parse(point.path("lastDay").asString());
            if (first.getDayOfMonth() == 1 && last.equals(YearMonth.from(first).atEndOfMonth())) {
                completeMonths++;
                assertThat(phenotype(point.path("value"), "ESBL").path("share").isNumber())
                        .as(
                                "national ESBL share in %s, anchor %s",
                                point.path("key").asString(), anchor)
                        .isTrue();
            }
        }
        assertThat(completeMonths).isGreaterThanOrEqualTo(4);
    }

    // ---- volumes, facilities, alerts ----

    /**
     * Every complete weekday's culture count lies within [20 x 0.95, 30 x 1.1] = [19, 33], and the 180-day isolate yield
     * (positivity of performed cultures, {@code amr.positivity}) within 0.28-0.38.
     *
     * @param anchorDayComplete false when the run's cutoff fell during the anchor day
     */
    void volumes(JdbcClient jdbc, boolean anchorDayComplete) {
        Map<LocalDate, Long> perDay = jdbc
                .sql("""
                        SELECT (received_at AT TIME ZONE 'America/Guyana')::date AS day, count(*) AS n
                          FROM result WHERE department_id = :micro GROUP BY 1
                        """)
                .param("micro", SeededDepartments.MICRO_ID)
                .query((rs, n) -> Map.entry(rs.getObject("day", LocalDate.class), rs.getLong("n")))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        int weekdays = 0;
        for (int day = 0; day < SeedContext.DAYS; day++) {
            LocalDate date = date(day);
            if (date.getDayOfWeek().getValue() > 5 || (date.equals(anchor) && !anchorDayComplete)) {
                continue;
            }
            weekdays++;
            assertThat(perDay.getOrDefault(date, 0L))
                    .as("cultures on %s %s", date.getDayOfWeek(), date)
                    .isBetween(19L, 33L);
        }
        assertThat(weekdays).isGreaterThanOrEqualTo(127);

        JsonNode yield = metric("amr.positivity", window(0, 179), null, null)
                .path("value")
                .path("rate");
        assertThat(yield.path("rate").asDouble())
                .as("isolate yield, anchor %s", anchor)
                .isBetween(0.28, 0.38);
    }

    /** Every Microbiology sample names an active facility; no culture falls in the "no facility" bucket; no alerts. */
    void facilitiesAndNoAlerts(JdbcClient jdbc) {
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM sample s LEFT JOIN facility f ON f.id = s.facility_id
                         WHERE s.department_id = :micro AND (f.id IS NULL OR NOT f.active)
                        """)
                        .param("micro", SeededDepartments.MICRO_ID)
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM sample WHERE department_id = :micro")
                        .param("micro", SeededDepartments.MICRO_ID)
                        .query(Long.class)
                        .single())
                .isGreaterThan(3000);
        JsonNode byFacility = metric("amr.cultures", window(0, 179), "facility", null);
        assertThat(byFacility
                        .path("series")
                        .valueStream()
                        .map(point -> point.path("key").asString()))
                .doesNotContain("_NONE")
                .containsAll(MicroSeedGenerator.FACILITY_WEIGHTS.keySet());
        assertThat(jdbc.sql("SELECT count(*) FROM alert_event")
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM notification")
                        .query(Long.class)
                        .single())
                .isZero();
    }

    // ---- susceptibility results (S3b.13 U4b) ----

    /**
     * Plan S3b.13 rows 22 and 23, seeded halves, read from the stored rows: every isolate's
     * {@code attributes.isolates[n].susceptibility} (absent meaning none) equals its {@code ast_result} rows (under its
     * {@code ast_test}) exactly, nothing more on either side; every row synthetic and of Microbiology; letters only on
     * screened
     * isolates of organisms with a panel; NIT, NOR and FOS only on urine isolates; NOR equals CIP; OXA, VAN and LNZ never
     * I; every phenotype's forced letters are R wherever the code has a letter; S. aureus without MRSA has OXA S, VAN is S
     * on S. aureus and on enterococci without VRE, LNZ always S; Enterobacterales have IPM S without CRE and R with it,
     * and at the real facilities never I or R.
     */
    void seededLetters(JdbcClient jdbc) {
        // Stage 7, M7.6: read from the new tables, ast_result with its ast_test for the isolate, the category in the
        // letter's place; the same rows as the old table's by construction (the same ids, letters and flags).
        assertThat(count(jdbc, "SELECT count(*) FROM ast_result WHERE department_id = :micro"))
                .as("seeded susceptibility results, anchor %s", anchor)
                .isGreaterThan(5000);
        assertThat(count(jdbc, """
                        SELECT count(*) FROM ast_result
                         WHERE NOT is_synthetic OR department_id <> :micro
                        """)).isZero();
        assertThat(count(jdbc, """
                        SELECT count(*) FROM ast_test
                         WHERE NOT is_synthetic OR department_id <> :micro
                        """))
                .as("every letters test synthetic and of Microbiology too")
                .isZero();
        assertThat(count(jdbc, """
                        SELECT count(*) FROM result_isolate i JOIN result r ON r.id = i.result_id
                          LEFT JOIN LATERAL (SELECT jsonb_object_agg(x.antibiotic_code, x.category) AS letters
                                               FROM ast_result x JOIN ast_test a ON a.id = x.ast_test_id
                                              WHERE a.isolate_id = i.id) l ON true
                         WHERE i.department_id = :micro
                           AND (r.attributes -> 'isolates' -> (i.position - 1) -> 'susceptibility')
                               IS DISTINCT FROM l.letters
                        """))
                .as("attributes and table agree, isolate by isolate, anchor %s", anchor)
                .isZero();
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM ast_result x JOIN ast_test a ON a.id = x.ast_test_id
                          JOIN result_isolate i ON i.id = a.isolate_id
                         WHERE x.department_id = :micro
                           AND (NOT i.screen_complete OR i.organism_code NOT IN (:panelled))
                        """)
                        .param("micro", SeededDepartments.MICRO_ID)
                        .param("panelled", List.copyOf(MicroSeedGenerator.BASE_PROFILES.keySet()))
                        .query(Long.class)
                        .single())
                .as("letters only on screened isolates of organisms with a panel")
                .isZero();
        assertThat(count(jdbc, """
                        SELECT count(*) FROM ast_result x JOIN ast_test a ON a.id = x.ast_test_id
                          JOIN result_isolate i ON i.id = a.isolate_id JOIN result r ON r.id = i.result_id
                         WHERE x.department_id = :micro AND x.antibiotic_code IN ('NIT', 'NOR', 'FOS')
                           AND r.attributes ->> 'specimen' <> 'URINE'
                        """)).as("NIT, NOR and FOS on urine only").isZero();
        assertThat(count(jdbc, """
                        SELECT count(*) FROM ast_result n JOIN ast_test nt ON nt.id = n.ast_test_id
                          LEFT JOIN (ast_result c JOIN ast_test ct ON ct.id = c.ast_test_id)
                                 ON ct.isolate_id = nt.isolate_id AND c.antibiotic_code = 'CIP'
                         WHERE n.department_id = :micro AND n.antibiotic_code = 'NOR'
                           AND c.category IS DISTINCT FROM n.category
                        """)).as("NOR equals CIP").isZero();
        assertThat(count(jdbc, """
                        SELECT count(*) FROM ast_result
                         WHERE department_id = :micro AND antibiotic_code IN ('OXA', 'VAN', 'LNZ') AND category = 'I'
                        """)).isZero();
        MicroSeedGenerator.FORCED.forEach((phenotype, codes) -> assertThat(jdbc.sql("""
                                SELECT count(*) FROM ast_result x JOIN ast_test a ON a.id = x.ast_test_id
                                  JOIN result_isolate i ON i.id = a.isolate_id
                                 WHERE x.department_id = :micro AND :phenotype = ANY(i.phenotypes)
                                   AND x.antibiotic_code IN (:codes) AND x.category <> 'R'
                                """)
                        .param("micro", SeededDepartments.MICRO_ID)
                        .param("phenotype", phenotype)
                        .param("codes", codes)
                        .query(Long.class)
                        .single())
                .as("%s forces R on %s, anchor %s", phenotype, codes, anchor)
                .isZero());
        assertThat(count(jdbc, """
                        SELECT count(*) FROM result_isolate i
                          LEFT JOIN (ast_result x JOIN ast_test a ON a.id = x.ast_test_id)
                                 ON a.isolate_id = i.id AND x.antibiotic_code = 'OXA'
                         WHERE i.department_id = :micro AND i.organism_code = 'STAPHYLOCOCCUS_AUREUS' AND i.screen_complete
                           AND x.category IS DISTINCT FROM
                               (CASE WHEN 'MRSA' = ANY(i.phenotypes) THEN 'R' ELSE 'S' END)
                        """)).as("OXA R exactly with MRSA, else S").isZero();
        assertThat(count(jdbc, """
                        SELECT count(*) FROM result_isolate i
                          LEFT JOIN (ast_result x JOIN ast_test a ON a.id = x.ast_test_id)
                                 ON a.isolate_id = i.id AND x.antibiotic_code = 'VAN'
                         WHERE i.department_id = :micro AND i.screen_complete
                           AND i.organism_code IN ('STAPHYLOCOCCUS_AUREUS', 'ENTEROCOCCUS_FAECALIS', 'ENTEROCOCCUS_FAECIUM')
                           AND x.category IS DISTINCT FROM
                               (CASE WHEN 'VRE' = ANY(i.phenotypes) THEN 'R' ELSE 'S' END)
                        """)).as("VAN R exactly with VRE, else S").isZero();
        assertThat(count(jdbc, """
                        SELECT count(*) FROM ast_result
                         WHERE department_id = :micro AND antibiotic_code = 'LNZ' AND category <> 'S'
                        """)).isZero();
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM result_isolate i
                          LEFT JOIN (ast_result x JOIN ast_test a ON a.id = x.ast_test_id)
                                 ON a.isolate_id = i.id AND x.antibiotic_code = 'IPM'
                         WHERE i.department_id = :micro AND i.screen_complete AND i.organism_code IN (:enterobacterales)
                           AND i.organism_code NOT IN ('SALMONELLA_SPP', 'SHIGELLA_SPP')
                           AND x.category IS DISTINCT FROM
                               (CASE WHEN 'CRE' = ANY(i.phenotypes) THEN 'R' ELSE 'S' END)
                        """)
                        .param("micro", SeededDepartments.MICRO_ID)
                        .param("enterobacterales", List.copyOf(MicroSeedGenerator.ENTEROBACTERALES))
                        .query(Long.class)
                        .single())
                .as("Enterobacterales: IPM S without CRE, R with it, anchor %s", anchor)
                .isZero();
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM ast_result x JOIN ast_test a ON a.id = x.ast_test_id
                          JOIN result_isolate i ON i.id = a.isolate_id
                          JOIN result r ON r.id = i.result_id JOIN sample s ON s.id = r.sample_id
                          JOIN facility f ON f.id = s.facility_id
                         WHERE x.department_id = :micro AND x.antibiotic_code = 'IPM' AND x.category <> 'S'
                           AND i.organism_code IN (:enterobacterales) AND f.code NOT LIKE 'DEMO-%'
                        """)
                        .param("micro", SeededDepartments.MICRO_ID)
                        .param("enterobacterales", List.copyOf(MicroSeedGenerator.ENTEROBACTERALES))
                        .query(Long.class)
                        .single())
                .as("D66, D88: no carbapenem I or R Enterobacterales at a real facility, anchor %s", anchor)
                .isZero();
    }

    /**
     * Plan S3b.13 row 14 on seeded data: each organism row's first isolates of {@code amr.antibiogram} (the JSON the
     * API sends) equals {@code amr.top_organisms} for that organism, period and facility, and the listed rows plus the
     * unpanelled first isolates equal its total.
     */
    void antibiogramAgreesWithTopOrganisms(JsonNode antibiogram, String[] window, String facility) {
        JsonNode top = metric("amr.top_organisms", window, "organism", facility);
        Map<String, Long> counts = new java.util.HashMap<>();
        top.path("series")
                .forEach(point -> counts.put(
                        point.path("key").asString(),
                        point.path("value").path("count").asLong()));
        String name = (facility == null ? "national" : facility) + " " + window[0] + " to " + window[1];
        long listed = 0;
        for (JsonNode panel : antibiogram.path("panels")) {
            for (JsonNode row : panel.path("organisms")) {
                assertThat(row.path("firstIsolates").asLong())
                        .as("%s %s", name, row.path("code").asString())
                        .isEqualTo(counts.getOrDefault(row.path("code").asString(), 0L));
                listed += row.path("firstIsolates").asLong();
            }
        }
        assertThat(listed + antibiogram.path("unpanelledFirstIsolates").asLong())
                .as(name)
                .isEqualTo(top.path("value").path("count").asLong());
        assertThat(listed).as("%s: rows listed", name).isPositive();
    }

    private static long count(JdbcClient jdbc, String sql) {
        return jdbc.sql(sql)
                .param("micro", SeededDepartments.MICRO_ID)
                .query(Long.class)
                .single();
    }

    // ---- helpers ----

    /** A custom range from seed day {@code first} to {@code last}, inclusive. */
    String[] window(int first, int last) {
        return new String[] {date(first).toString(), date(last).toString()};
    }

    private JsonNode metric(String metric, String[] window, String groupBy, String facility) {
        return metrics.get(metric, null, window[0], window[1], groupBy, facility);
    }

    private JsonNode esbl(String[] window, String facility) {
        return phenotype(
                metric("amr.priority_resistance", window, null, facility).path("value"), "ESBL");
    }

    private long klebsiella(String[] window, String facility) {
        JsonNode top = metric("amr.top_organisms", window, "organism", facility);
        for (JsonNode point : top.path("series")) {
            if (point.path("key").asString().equals("KLEBSIELLA_PNEUMONIAE")) {
                return point.path("value").path("count").asLong();
            }
        }
        return 0;
    }

    private static JsonNode phenotype(JsonNode value, String phenotype) {
        for (JsonNode share : value.path("phenotypes")) {
            if (share.path("phenotype").asString().equals(phenotype)) {
                return share;
            }
        }
        throw new AssertionError("no " + phenotype + " share");
    }

    private static JsonNode point(JsonNode response, String key) {
        for (JsonNode point : response.path("series")) {
            if (point.path("key").asString().equals(key)) {
                return point;
            }
        }
        throw new AssertionError("no point " + key);
    }
}
