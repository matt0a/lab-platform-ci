package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.verifyNoInteractions;

import gy.gov.moh.nphrl.labplatform.LoggingPins;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricResponse.AmrPoint;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrOrganismsResponse.OrganismCounts;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrOrganismsResponse.OrganismMonth;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrOrganismsResponse.SpecimenCounts;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrOrganismsResponse.TopFive;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code GET /api/v1/metrics/amr.organisms} of plan S3b.15 against PostgreSQL (tests first): first isolates per
 * organism by specimen group and by month under the four deduplication keys, on hand-checked Microbiology fixtures
 * written with plain SQL. Exact answers nationally and per facility (the plan's A, B and C cases); agreement with
 * {@code amr.top_organisms}; facility sums; the per-month key independent of the range; ties; an empty period; errors;
 * isolation (the Admin 403, other departments 404, before any AMR query or facility lookup); and no identifiers in the
 * answer or the logs.
 *
 * <p><b>Dates.</b> Each test uses its own far-future year (2081 to 2089), which no other test of this database uses
 * (the metric windows of {@link MetricsApiSupport#nextWindow()} start in 2001 and end a year before today; the OpenAPI
 * tests' months are in 2093 and 2094), so every expected figure is hand-computable, months read as in the plan (September, October)
 * and the shared window budget is not spent on the long ranges these tests need. The opt-in timing (row 31) uses 2095
 * for its bulk fixture and deletes it afterwards.
 *
 * <p>Synthetic only: coded patients, standard organism vocabulary, illustrative facility codes.
 */
@ExtendWith(OutputCaptureExtension.class)
class AmrOrganismsIT extends MetricsApiSupport {

    static final UUID MICRO = SeededDepartments.MICRO_ID;
    static final String MICRO_CODE = SeededDepartments.MICRO_CODE;
    static final String MICRO_HEAD = "micro.head";
    static final String MICRO_ENTRY = "micro.entry";
    static final String ORGANISMS = "amr.organisms";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String EC = "ESCHERICHIA_COLI";
    private static final String KP = "KLEBSIELLA_PNEUMONIAE";
    private static final String SA = "STAPHYLOCOCCUS_AUREUS";
    private static final String PA = "PSEUDOMONAS_AERUGINOSA";
    private static final String EF = "ENTEROCOCCUS_FAECALIS";

    private static final SpecimenCounts ZERO = SpecimenCounts.ZERO;

    /** Row 31: the warm median target of {@code amr.organisms}, 180 days, every facility. */
    private static final long ORGANISMS_TARGET_MILLIS = 500;

    private static final int WARM_UP_REQUESTS = 3;
    private static final int TIMED_REQUESTS = 9;

    /** The bulk fixture's cultures a day (the seed has about 585 a month, about 19 a day). */
    private static final int BULK_CULTURES_PER_DAY = 24;

    /** Well below the bulk fixture's first isolates (about 1,300): the answer is known to count it. */
    private static final long BULK_MINIMUM_FIRST_ISOLATES = 1_000;

    /** Blood (45%), urine (35%) and other organisms, weighted by repetition like the seed's lists. */
    private static final List<String> BULK_BLOOD = List.of(
            EC,
            EC,
            EC,
            EC,
            KP,
            KP,
            KP,
            SA,
            SA,
            SA,
            PA,
            "ENTEROBACTER_CLOACAE",
            "ACINETOBACTER_BAUMANNII",
            EF,
            "SALMONELLA_SPP",
            "STREPTOCOCCUS_PNEUMONIAE",
            "CANDIDA_ALBICANS",
            "SERRATIA_MARCESCENS");

    private static final List<String> BULK_URINE = List.of(
            EC,
            EC,
            EC,
            EC,
            EC,
            EC,
            EC,
            EC,
            EC,
            EC,
            KP,
            KP,
            KP,
            "PROTEUS_MIRABILIS",
            EF,
            "ENTEROBACTER_CLOACAE",
            PA,
            "CITROBACTER_FREUNDII",
            "MORGANELLA_MORGANII",
            "KLEBSIELLA_OXYTOCA");

    private static final List<String> BULK_OTHER = List.of(
            SA,
            SA,
            SA,
            SA,
            SA,
            PA,
            PA,
            EC,
            EC,
            KP,
            KP,
            "STREPTOCOCCUS_PYOGENES",
            "PROTEUS_MIRABILIS",
            "ENTEROBACTER_CLOACAE");

    private static final Pattern PATIENT_CODE = Pattern.compile("P-[23456789ABCDEFGHJKMNPQRSTUVWXYZ]{6}");
    private static final Pattern ACCESSION = Pattern.compile("NPHRL-\\d{6}-\\d{4}");

    @Autowired
    private AmrMetricsService amr;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private UUID cultureTest;

    @BeforeEach
    void cultureTest() {
        cultureTest = testId(MICRO, "culture");
    }

    // ---- the hand-checked fixture (rows 1, 2, 5 and 6) ----

    /**
     * The main fixture in {@code year} (A = GPH, B = NARH, C = MRH; WDRH is the first facility of the B case), every
     * isolate in a culture of its own unless stated:
     *
     * <ul>
     *   <li>P1, E. coli: urine at GPH 3 Sep, blood at GPH 5 Sep, urine at MRH 10 Oct (the C fixture);
     *   <li>P2, E. coli: urine at WDRH 6 Oct, blood at NARH 8 Oct, a second blood at WDRH 10 Oct (the B case; the
     *       second blood adds nothing under any key);
     *   <li>P3, K. pneumoniae: urine at GPH 15 Sep, urine at NARH 20 Oct (first seen at A in September, then at B in
     *       October);
     *   <li>P4: one blood culture at GPH on 22 Aug with K. pneumoniae and S. aureus (two organisms in one culture);
     *   <li>P6, S. aureus: wound (an other specimen) at GPH 1 Nov, blood at GPH 3 Nov;
     *   <li>P7, K. pneumoniae: blood at NARH 25 Sep and 5 Oct (a new month counts again);
     *   <li>P8, P. aeruginosa: urine at GPH at 23:30 Guyana time on 30 Sep (already 1 Oct in UTC), urine at GPH 2 Oct;
     *   <li>P9, E. faecalis: urine at GPH at 23:30 Guyana time on 12 Nov, the period's last day (already 13 Nov in
     *       UTC): it counts, in November;
     *   <li>P10, K. pneumoniae: blood at GPH at 23:30 Guyana time on 19 Aug, the day before the period's first day
     *       (already 20 Aug in UTC): it counts nowhere.
     * </ul>
     *
     * The period is 20 Aug to 12 Nov: August and November are part months. Without P9 and P10 these are the isolates
     * of {@code AmrFiguresTest}'s national rows.
     */
    private void mainFixture(int year) {
        UUID p1 = patient();
        culture(day(year, 9, 3), p1, "GPH", "URINE", EC);
        culture(day(year, 9, 5), p1, "GPH", "BLOOD", EC);
        culture(day(year, 10, 10), p1, "MRH", "URINE", EC);
        UUID p2 = patient();
        culture(day(year, 10, 6), p2, "WDRH", "URINE", EC);
        culture(day(year, 10, 8), p2, "NARH", "BLOOD", EC);
        culture(day(year, 10, 10), p2, "WDRH", "BLOOD", EC);
        UUID p3 = patient();
        culture(day(year, 9, 15), p3, "GPH", "URINE", KP);
        culture(day(year, 10, 20), p3, "NARH", "URINE", KP);
        culture(day(year, 8, 22), patient(), "GPH", "BLOOD", KP, SA);
        UUID p6 = patient();
        culture(day(year, 11, 1), p6, "GPH", "OTHER", SA);
        culture(day(year, 11, 3), p6, "GPH", "BLOOD", SA);
        UUID p7 = patient();
        culture(day(year, 9, 25), p7, "NARH", "BLOOD", KP);
        culture(day(year, 10, 5), p7, "NARH", "BLOOD", KP);
        UUID p8 = patient();
        culture(guyana(LocalDate.of(year, 9, 30), 23, 30), p8, "GPH", "URINE", PA);
        culture(day(year, 10, 2), p8, "GPH", "URINE", PA);
        culture(guyana(LocalDate.of(year, 11, 12), 23, 30), patient(), "GPH", "URINE", EF);
        culture(guyana(LocalDate.of(year, 8, 19), 23, 30), patient(), "GPH", "BLOOD", KP);
    }

    private static String mainPeriod(int year) {
        return "from=" + LocalDate.of(year, 8, 20) + "&to=" + LocalDate.of(year, 11, 12);
    }

    /**
     * Row 1 (with rows 2, 5 and 6): the exact answer nationally and for A, B, C and WDRH, worked by hand from the
     * isolates of {@link #mainFixture} ({@code AmrFiguresTest}'s national rows plus P9's E. faecalis in November; P10's
     * K. pneumoniae on the day before the period is in no figure).
     */
    @Test
    void exactFiguresFromAHandCheckedFixture() throws Exception {
        mainFixture(2081);
        String period = mainPeriod(2081);

        AmrOrganismsResponse national = organisms(MICRO_HEAD, period, null);
        assertThat(national.metric()).isEqualTo("amr.organisms");
        assertThat(national.department()).isEqualTo(MICRO_CODE);
        assertThat(national.facility()).isNull();
        assertThat(national.range().firstDay()).isEqualTo(LocalDate.of(2081, 8, 20));
        assertThat(national.range().lastDay()).isEqualTo(LocalDate.of(2081, 11, 12));
        assertThat(national.range().days()).isEqualTo(85);
        assertThat(national.range().preset()).isNull();
        assertThat(national.months())
                .as("every month the period touches, clipped; P8's 23:30 isolate in September")
                .containsExactly(
                        new OrganismMonth(
                                "2081-08", LocalDate.of(2081, 8, 20), LocalDate.of(2081, 8, 31), counts(2, 2, 0, 0)),
                        new OrganismMonth(
                                "2081-09", LocalDate.of(2081, 9, 1), LocalDate.of(2081, 9, 30), counts(4, 2, 3, 0)),
                        new OrganismMonth(
                                "2081-10", LocalDate.of(2081, 10, 1), LocalDate.of(2081, 10, 31), counts(5, 2, 4, 0)),
                        new OrganismMonth(
                                "2081-11", LocalDate.of(2081, 11, 1), LocalDate.of(2081, 11, 12), counts(2, 1, 1, 1)));
        assertThat(national.organisms())
                .containsExactly(
                        organism(
                                KP,
                                "Klebsiella pneumoniae",
                                counts(3, 2, 1, 0),
                                counts(1, 1, 0, 0),
                                counts(2, 1, 1, 0),
                                counts(2, 1, 1, 0),
                                ZERO),
                        organism(
                                EC,
                                "Escherichia coli",
                                counts(2, 2, 2, 0),
                                ZERO,
                                counts(1, 1, 1, 0),
                                counts(2, 1, 2, 0),
                                ZERO),
                        organism(
                                SA,
                                "Staphylococcus aureus",
                                counts(2, 2, 0, 1),
                                counts(1, 1, 0, 0),
                                ZERO,
                                ZERO,
                                counts(1, 1, 0, 1)),
                        organism(EF, "Enterococcus faecalis", counts(1, 0, 1, 0), ZERO, ZERO, ZERO, counts(1, 0, 1, 0)),
                        organism(
                                PA,
                                "Pseudomonas aeruginosa",
                                counts(1, 0, 1, 0),
                                ZERO,
                                counts(1, 0, 1, 0),
                                counts(1, 0, 1, 0),
                                ZERO));
        assertThat(national.total()).isEqualTo(counts(9, 6, 5, 1));
        assertThat(national.topFive())
                .isEqualTo(new TopFive(List.of(KP, EC, SA, EF, PA), List.of(EC, KP, SA), List.of(EC, EF, KP, PA)));
        assertThat(find(national, KP).byMonth().get(0))
                .as("P10's isolate at 23:30 on the day before the period counts nowhere")
                .isEqualTo(counts(1, 1, 0, 0));
        assertThat(find(national, EF).byMonth().get(3))
                .as("P9's isolate at 23:30 on the period's last day counts in November")
                .isEqualTo(counts(1, 0, 1, 0));

        // A (GPH): E. coli all 1, blood 1, urine 1 in the period and in September (P1); P2's later blood at WDRH and
        // P3's and P8's later isolates elsewhere or in October count where and when they are first.
        AmrOrganismsResponse a = organisms(MICRO_ENTRY, period, "GPH");
        assertThat(a.facility()).isEqualTo("GPH");
        assertThat(a.organisms())
                .containsExactly(
                        organism(
                                KP,
                                "Klebsiella pneumoniae",
                                counts(2, 1, 1, 0),
                                counts(1, 1, 0, 0),
                                counts(1, 0, 1, 0),
                                ZERO,
                                ZERO),
                        organism(
                                SA,
                                "Staphylococcus aureus",
                                counts(2, 2, 0, 1),
                                counts(1, 1, 0, 0),
                                ZERO,
                                ZERO,
                                counts(1, 1, 0, 1)),
                        organism(EF, "Enterococcus faecalis", counts(1, 0, 1, 0), ZERO, ZERO, ZERO, counts(1, 0, 1, 0)),
                        organism(EC, "Escherichia coli", counts(1, 1, 1, 0), ZERO, counts(1, 1, 1, 0), ZERO, ZERO),
                        organism(
                                PA,
                                "Pseudomonas aeruginosa",
                                counts(1, 0, 1, 0),
                                ZERO,
                                counts(1, 0, 1, 0),
                                counts(1, 0, 1, 0),
                                ZERO));
        assertThat(a.total()).isEqualTo(counts(7, 4, 4, 1));
        assertThat(a.months())
                .extracting(OrganismMonth::total)
                .containsExactly(counts(2, 2, 0, 0), counts(3, 1, 3, 0), counts(1, 0, 1, 0), counts(2, 1, 1, 1));
        assertThat(a.topFive())
                .isEqualTo(new TopFive(List.of(KP, SA, EF, EC, PA), List.of(SA, EC, KP), List.of(EF, EC, KP, PA)));

        // B (NARH): E. coli all 0, blood 1 (P2's first isolate across specimens was at WDRH); K. pneumoniae's October
        // (P3 and P7, each first in October) is above its period (P7 only, P3's first isolate was at A).
        AmrOrganismsResponse b = organisms(DIRECTOR, period, "NARH");
        assertThat(b.organisms())
                .containsExactly(
                        organism(
                                KP,
                                "Klebsiella pneumoniae",
                                counts(1, 1, 0, 0),
                                ZERO,
                                counts(1, 1, 0, 0),
                                counts(2, 1, 1, 0),
                                ZERO),
                        organism(EC, "Escherichia coli", counts(0, 1, 0, 0), ZERO, ZERO, counts(0, 1, 0, 0), ZERO));
        assertThat(b.total()).isEqualTo(counts(1, 2, 0, 0));
        assertThat(b.months())
                .extracting(OrganismMonth::total)
                .containsExactly(ZERO, counts(1, 1, 0, 0), counts(2, 2, 1, 0), ZERO);
        assertThat(b.topFive()).isEqualTo(new TopFive(List.of(KP), List.of(EC, KP), List.of()));
        assertThat(b.topFive().blood()).contains(EC);
        assertThat(b.topFive().all()).doesNotContain(EC);

        // C (MRH): E. coli listed with a total of zeros and October all 1, urine 1; nothing else, nothing ranked.
        AmrOrganismsResponse c = organisms(MICRO_HEAD, period, "MRH");
        assertThat(c.organisms())
                .containsExactly(organism(EC, "Escherichia coli", ZERO, ZERO, ZERO, counts(1, 0, 1, 0), ZERO));
        assertThat(c.total()).isEqualTo(ZERO);
        assertThat(c.months()).extracting(OrganismMonth::total).containsExactly(ZERO, ZERO, counts(1, 0, 1, 0), ZERO);
        assertThat(c.topFive()).isEqualTo(new TopFive(List.of(), List.of(), List.of()));

        // WDRH: P2's first isolate across specimens (urine); the second blood there adds nothing.
        AmrOrganismsResponse wdrh = organisms(MICRO_HEAD, period, "WDRH");
        assertThat(wdrh.organisms())
                .containsExactly(
                        organism(EC, "Escherichia coli", counts(1, 0, 1, 0), ZERO, ZERO, counts(1, 0, 1, 0), ZERO));
        assertThat(wdrh.topFive()).isEqualTo(new TopFive(List.of(EC), List.of(), List.of(EC)));

        // Over HTTP: the same answer as JSON.
        JsonNode http = organismsOk(MICRO_HEAD, period + "&facility=NARH");
        assertThat(http.at("/organisms/1/code").asString()).isEqualTo(EC);
        assertThat(http.at("/organisms/1/total/all").asLong()).isZero();
        assertThat(http.at("/organisms/1/total/blood").asLong()).isEqualTo(1);
        assertThat(http.at("/organisms/0/byMonth/2/all").asLong()).isEqualTo(2);
        assertThat(http.at("/months/2/key").asString()).isEqualTo("2081-10");
        assertThat(http.at("/topFive/blood/0").asString()).isEqualTo(EC);
    }

    // ---- agreement, sums and inequalities (rows 4 and 5) ----

    /**
     * Row 4 (and row 5's sums): on the main fixture, nationally and for every active facility, the organisms sum to
     * {@code total} and each month's organisms to {@code months[].total}; {@code total.all} and each organism's
     * {@code total.all} equal {@code amr.top_organisms} (an organism missing there counts as 0 there, C's E. coli); the
     * national inequalities that hold, and per facility only the one that holds; the active facilities (the fixture
     * has no inactive facility and no sample without one) sum to the national answer in every field.
     */
    @Test
    void agreesWithTopOrganisms() {
        mainFixture(2082);
        String period = mainPeriod(2082);
        AmrOrganismsResponse national = organisms(MICRO_HEAD, period, null);
        assertThat(national.total()).as("the fixture is counted").isEqualTo(counts(9, 6, 5, 1));

        List<String> active = activeFacilities();
        assertThat(active).contains("GPH", "NARH", "MRH", "WDRH");
        List<AmrOrganismsResponse> facilityAnswers = new ArrayList<>();
        for (String facility : active) {
            facilityAnswers.add(organisms(MICRO_HEAD, period, facility));
        }

        List<AmrOrganismsResponse> answers = new ArrayList<>(facilityAnswers);
        answers.add(national);
        for (AmrOrganismsResponse answer : answers) {
            String name = answer.facility() == null ? "national" : answer.facility();
            assertSums(answer, name);
            assertAgreesWithTopOrganisms(answer, period, name);
            for (OrganismCounts organism : answer.organisms()) {
                assertAllAtMostSpecimens(organism.total(), name + " " + organism.code() + " period");
                for (SpecimenCounts month : organism.byMonth()) {
                    assertAllAtMostSpecimens(month, name + " " + organism.code() + " month");
                }
            }
        }

        // Nationally, all specimens is at least each specimen, and each month at most the period, field by field.
        for (OrganismCounts organism : national.organisms()) {
            SpecimenCounts total = organism.total();
            assertThat(total.all())
                    .as(organism.code())
                    .isGreaterThanOrEqualTo(total.blood())
                    .isGreaterThanOrEqualTo(total.urine())
                    .isGreaterThanOrEqualTo(total.other());
            for (SpecimenCounts month : organism.byMonth()) {
                assertThat(month.all()).as(organism.code()).isLessThanOrEqualTo(total.all());
                assertThat(month.blood()).as(organism.code()).isLessThanOrEqualTo(total.blood());
                assertThat(month.urine()).as(organism.code()).isLessThanOrEqualTo(total.urine());
                assertThat(month.other()).as(organism.code()).isLessThanOrEqualTo(total.other());
            }
        }

        // The active facilities sum to the national answer, every field of total, months and byMonth.
        assertThat(sumOf(facilityAnswers)).isEqualTo(flatten(national));
        // Row 5: deduplicated nationally before the filter; B's October above B's period for K. pneumoniae (P3).
        AmrOrganismsResponse narh = facilityAnswers.get(active.indexOf("NARH"));
        OrganismCounts narhKp = find(narh, KP);
        assertThat(narhKp.byMonth().get(2).all()).isEqualTo(2);
        assertThat(narhKp.total().all()).isEqualTo(1);
        assertThat(find(facilityAnswers.get(active.indexOf("GPH")), KP)
                        .byMonth()
                        .get(1))
                .as("P3 counts at A in September")
                .isEqualTo(counts(1, 0, 1, 0));
    }

    /**
     * Row 5, second case: the main fixture plus one E. coli urine isolate (October) from a facility made inactive and
     * one from a sample without a facility, each of a new patient. Both count nationally and in no active facility's
     * answer, so the active facilities' sum falls short by exactly those two (all 2 and urine 2 in the period, in
     * October and for E. coli), and nowhere else.
     */
    @Test
    void anInactiveFacilityAndNoFacilityCountNationallyOnly() throws Exception {
        mainFixture(2083);
        culture(day(2083, 10, 15), patient(), "BRH", "URINE", EC);
        culture(day(2083, 10, 16), patient(), null, "URINE", EC);
        String period = mainPeriod(2083);

        jdbc.sql("UPDATE facility SET active = false WHERE code = 'BRH'").update();
        try {
            AmrOrganismsResponse national = organisms(MICRO_HEAD, period, null);
            assertThat(national.total()).isEqualTo(counts(11, 6, 7, 1));
            assertThat(find(national, EC).total()).isEqualTo(counts(4, 2, 4, 0));
            assertThat(find(national, EC).byMonth().get(2)).isEqualTo(counts(4, 1, 4, 0));
            assertThat(national.months().get(2).total()).isEqualTo(counts(7, 2, 6, 0));

            List<String> active = activeFacilities();
            assertThat(active).doesNotContain("BRH");
            List<AmrOrganismsResponse> facilityAnswers = new ArrayList<>();
            for (String facility : active) {
                facilityAnswers.add(organisms(MICRO_HEAD, period, facility));
            }
            Map<String, Long> expected = new LinkedHashMap<>(flatten(national));
            for (String field : List.of(
                    "total.all",
                    "total.urine",
                    "months[2083-10].all",
                    "months[2083-10].urine",
                    "organism[" + EC + "].all",
                    "organism[" + EC + "].urine",
                    "organism[" + EC + "][2083-10].all",
                    "organism[" + EC + "][2083-10].urine")) {
                assertThat(expected).containsKey(field);
                expected.merge(field, -2L, Long::sum);
            }
            assertThat(sumOf(facilityAnswers)).isEqualTo(expected);
            assertProblem(
                    organismsAt(MICRO_HEAD, "department=micro&" + period + "&facility=BRH"),
                    404,
                    "Facility not found.");
        } finally {
            jdbc.sql("UPDATE facility SET active = true WHERE code = 'BRH'").update();
        }
    }

    // ---- the per-month key (row 3) ----

    /**
     * Row 3: P1 has K. pneumoniae in blood on 20 Sep and 15 Oct, P2 in urine on 5 Oct. October 2084 is whole in a
     * 90-day range (25 Sep to 23 Dec) and in a 180-day range (27 Jun to 23 Dec); P1's September isolate lies only in
     * the 180-day range. October is all 2, blood 1, urine 1 in both (P1 counts again in a new month; under the
     * round-1 rule P1 would have dropped out of the 180-day October), and the 180-day months add up to more than the
     * period (September 1 + October 2 against 2).
     */
    @Test
    void monthCountDoesNotDependOnRange() {
        UUID p1 = patient();
        culture(day(2084, 9, 20), p1, "GPH", "BLOOD", KP);
        culture(day(2084, 10, 15), p1, "GPH", "BLOOD", KP);
        culture(day(2084, 10, 5), patient(), "NARH", "URINE", KP);

        AmrOrganismsResponse ninety = organisms(MICRO_HEAD, "from=2084-09-25&to=2084-12-23", null);
        AmrOrganismsResponse longer = organisms(MICRO_HEAD, "from=2084-06-27&to=2084-12-23", null);

        assertThat(ninety.range().days()).isEqualTo(90);
        assertThat(longer.range().days()).isEqualTo(180);
        assertThat(ninety.months())
                .extracting(OrganismMonth::key)
                .containsExactly("2084-09", "2084-10", "2084-11", "2084-12");
        assertThat(longer.months())
                .extracting(OrganismMonth::key)
                .containsExactly("2084-06", "2084-07", "2084-08", "2084-09", "2084-10", "2084-11", "2084-12");
        OrganismMonth october =
                new OrganismMonth("2084-10", LocalDate.of(2084, 10, 1), LocalDate.of(2084, 10, 31), counts(2, 1, 1, 0));
        assertThat(ninety.months().get(1)).isEqualTo(october);
        assertThat(longer.months().get(4)).isEqualTo(october);
        assertThat(find(ninety, KP).byMonth().get(1)).isEqualTo(counts(2, 1, 1, 0));
        assertThat(find(longer, KP).byMonth().get(4)).isEqualTo(counts(2, 1, 1, 0));

        assertThat(find(longer, KP).byMonth().get(3)).as("P1 in September").isEqualTo(counts(1, 1, 0, 0));
        assertThat(find(longer, KP).total()).as("once in the period: P1 and P2").isEqualTo(counts(2, 1, 1, 0));
        assertThat(find(ninety, KP).total())
                .as("P1's first isolate in the 90 days is October's")
                .isEqualTo(counts(2, 1, 1, 0));
        assertThat(ninety.months().get(0).firstDay()).isEqualTo(LocalDate.of(2084, 9, 25));
        assertThat(ninety.months().get(3).lastDay()).isEqualTo(LocalDate.of(2084, 12, 23));
    }

    // ---- period keys and ties (row 2) ----

    /**
     * Row 2, in March 2085:
     *
     * <ul>
     *   <li>P1: two urine cultures received at the same instant on 10 Mar with K. pneumoniae, the lower result id at
     *       GPH, the higher at NARH (stored first): the lower id wins under every key, so NARH has nothing;
     *   <li>P2: one blood culture at WDRH listing E. coli twice (positions 1 and 2): counts once;
     *   <li>P3, P. aeruginosa at GPH: urine on 2 Mar, blood on 4 Mar, blood again on 6 Mar: all 1, blood 1, urine 1,
     *       other 0 (the third adds nothing);
     *   <li>P4: one urine culture at GPH with S. aureus and E. faecalis: one each.
     * </ul>
     */
    @Test
    void periodKeysCountAPatientOnceAndTiesGoToTheLowerResultIdThenPosition() {
        UUID p1 = patient();
        UUID base = UUID.randomUUID();
        long even = base.getLeastSignificantBits() & 0x0FFF_FFFF_FFFF_FFFEL;
        UUID lower = new UUID(base.getMostSignificantBits(), even);
        UUID higher = new UUID(base.getMostSignificantBits(), even + 1);
        Instant same = guyana(LocalDate.of(2085, 3, 10), 10, 0);
        culture(higher, same, p1, "NARH", "URINE", KP);
        culture(lower, same, p1, "GPH", "URINE", KP);
        culture(day(2085, 3, 12), patient(), "WDRH", "BLOOD", EC, EC);
        UUID p3 = patient();
        culture(day(2085, 3, 2), p3, "GPH", "URINE", PA);
        culture(day(2085, 3, 4), p3, "GPH", "BLOOD", PA);
        culture(day(2085, 3, 6), p3, "GPH", "BLOOD", PA);
        culture(day(2085, 3, 15), patient(), "GPH", "URINE", SA, EF);
        String period = "from=2085-03-01&to=2085-03-31";

        AmrOrganismsResponse national = organisms(MICRO_HEAD, period, null);
        assertThat(national.organisms())
                .containsExactly(
                        organism(EF, "Enterococcus faecalis", counts(1, 0, 1, 0), counts(1, 0, 1, 0)),
                        organism(EC, "Escherichia coli", counts(1, 1, 0, 0), counts(1, 1, 0, 0)),
                        organism(KP, "Klebsiella pneumoniae", counts(1, 0, 1, 0), counts(1, 0, 1, 0)),
                        organism(PA, "Pseudomonas aeruginosa", counts(1, 1, 1, 0), counts(1, 1, 1, 0)),
                        organism(SA, "Staphylococcus aureus", counts(1, 0, 1, 0), counts(1, 0, 1, 0)));
        assertThat(national.total()).isEqualTo(counts(5, 2, 4, 0));
        assertThat(national.topFive())
                .isEqualTo(new TopFive(List.of(EF, EC, KP, PA, SA), List.of(EC, PA), List.of(EF, KP, PA, SA)));

        assertThat(find(organisms(MICRO_HEAD, period, "GPH"), KP).total())
                .as("the lower result id, at GPH, under every key")
                .isEqualTo(counts(1, 0, 1, 0));
        assertThat(find(organisms(MICRO_HEAD, period, "GPH"), KP).byMonth()).containsExactly(counts(1, 0, 1, 0));
        AmrOrganismsResponse narh = organisms(MICRO_HEAD, period, "NARH");
        assertThat(narh.organisms())
                .as("the higher result id counts under no key")
                .isEmpty();
        assertThat(narh.total()).isEqualTo(ZERO);
        assertThat(organisms(MICRO_HEAD, period, "WDRH").organisms())
                .containsExactly(organism(EC, "Escherichia coli", counts(1, 1, 0, 0), counts(1, 1, 0, 0)));
    }

    // ---- empty period (row 8) ----

    /** Row 8: a period without isolates lists its months with zero totals, no organism and empty top-five lists. */
    @Test
    void anEmptyPeriodListsItsMonthsWithZeros() {
        AmrOrganismsResponse empty = organisms(DIRECTOR, "from=2086-03-15&to=2086-06-12", null);

        assertThat(empty.range().days()).isEqualTo(90);
        assertThat(empty.months())
                .containsExactly(
                        new OrganismMonth("2086-03", LocalDate.of(2086, 3, 15), LocalDate.of(2086, 3, 31), ZERO),
                        new OrganismMonth("2086-04", LocalDate.of(2086, 4, 1), LocalDate.of(2086, 4, 30), ZERO),
                        new OrganismMonth("2086-05", LocalDate.of(2086, 5, 1), LocalDate.of(2086, 5, 31), ZERO),
                        new OrganismMonth("2086-06", LocalDate.of(2086, 6, 1), LocalDate.of(2086, 6, 12), ZERO));
        assertThat(empty.total()).isEqualTo(ZERO);
        assertThat(empty.organisms()).isEmpty();
        assertThat(empty.topFive()).isEqualTo(new TopFive(List.of(), List.of(), List.of()));
        assertThat(organisms(MICRO_HEAD, "from=2086-03-15&to=2086-06-12", "GPH").organisms())
                .isEmpty();
    }

    // ---- errors (row 10) ----

    /**
     * Row 10: the field errors together in one 400 with fixed messages; the Admin with an unknown facility is 403
     * (access before the facility); an unknown and an inactive facility are 404 "Facility not found."; a department
     * without cultures is 404.
     */
    @Test
    void errorsAreProblemDetailsAndAccessIsCheckedBeforeTheFacility() throws Exception {
        String period = "from=2087-03-01&to=2087-03-31";
        String tooLong = "X".repeat(65);

        JsonNode together = assertProblem(organismsAt(MICRO_HEAD, "range=5d&facility=" + tooLong), 400, null);
        assertThat(fields(together)).containsExactlyInAnyOrder("department", "facility", "range");
        assertThat(together.toString()).doesNotContain(tooLong).doesNotContain("5d");
        JsonNode departmentTooLong =
                assertProblem(organismsAt(MICRO_HEAD, "department=" + tooLong + "&" + period), 400, null);
        assertThat(fields(departmentTooLong)).containsExactly("department");
        assertThat(fields(assertProblem(
                        organismsAt(MICRO_HEAD, "department=micro&from=2087-03-31&to=2087-03-01"), 400, null)))
                .containsExactly("to");

        MvcResult adminNope = organismsAt(ADMIN, "department=micro&" + period + "&facility=NOPE");
        assertProblem(adminNope, 403, null);
        assertThat(body(adminNope)).as("the facility code sent is not echoed").doesNotContain("NOPE");
        MvcResult unknownFacility = organismsAt(MICRO_HEAD, "department=micro&" + period + "&facility=ZZZZ");
        assertProblem(unknownFacility, 404, "Facility not found.");
        assertThat(body(unknownFacility))
                .as("the facility code sent is not echoed")
                .doesNotContain("ZZZZ");
        jdbc.sql("UPDATE facility SET active = false WHERE code = 'FWH'").update();
        try {
            assertProblem(
                    organismsAt(DIRECTOR, "department=micro&" + period + "&facility=FWH"), 404, "Facility not found.");
        } finally {
            jdbc.sql("UPDATE facility SET active = true WHERE code = 'FWH'").update();
        }
        assertProblem(
                organismsAt(DIRECTOR, "department=haem-chem&" + period),
                404,
                "This department has no culture results.");
        assertThat(organismsOk(DIRECTOR, period + "&facility=FWH")
                        .get("facility")
                        .asString())
                .as("active again")
                .isEqualTo("FWH");
    }

    /**
     * Review follow-up (code review round 1, finding 1): {@code amr.organisms} and the other AMR metrics share one
     * set of request checks, so the same bad input gives the same {@code errors} array from {@code amr.top_organisms}
     * and from {@code amr.organisms}.
     */
    @Test
    void theSameBadInputGivesTheSameErrorsAsTheOtherAmrMetrics() throws Exception {
        String tooLong = "X".repeat(65);
        for (String query : List.of(
                "range=5d&facility=" + tooLong,
                "department=" + tooLong + "&from=2087-03-01&to=2087-03-31",
                "department=micro&from=2087-03-31&to=2087-03-01",
                "department=micro&range=7d&from=2087-03-01",
                "department=micro&to=2087-03-01",
                "department=micro&from=2087-03-01&to=2089-03-31")) {
            JsonNode organisms = assertProblem(organismsAt(MICRO_HEAD, query), 400, null);
            JsonNode top = assertProblem(metric(MICRO_HEAD, "amr.top_organisms", query), 400, null);
            assertThat(organisms.get("errors")).as(query).isNotEmpty();
            assertThat(organisms.get("errors")).as(query).isEqualTo(top.get("errors"));
        }
    }

    /**
     * Privacy review round 1, finding 4: the 400 for a bad range depends only on the parameters, so a Haem/Chem login
     * and {@code micro.head} get the same body; and a Haem/Chem login gets byte-identical 404 bodies for a department
     * that does not exist and for Microbiology, which it does not know.
     */
    @Test
    void refusalsDoNotRevealWhetherMicrobiologyExists() throws Exception {
        String badRange = "department=micro&range=5d";
        MvcResult haemBadRange = organismsAt(HAEM_CHEM_HEAD, badRange);
        MvcResult microBadRange = organismsAt(MICRO_HEAD, badRange);
        assertProblem(haemBadRange, 400, null);
        assertProblem(microBadRange, 400, null);
        assertThat(body(haemBadRange)).isEqualTo(body(microBadRange));

        String period = "&from=2088-03-01&to=2088-03-31";
        MvcResult nope = organismsAt(HAEM_CHEM_HEAD, "department=nope" + period);
        MvcResult micro = organismsAt(HAEM_CHEM_HEAD, "department=micro" + period);
        assertProblem(nope, 404, "Department not found.");
        assertProblem(micro, 404, "Department not found.");
        assertThat(body(micro)).isEqualTo(body(nope));
        verifyNoInteractions(amrMetricsJdbc);
        verifyNoInteractions(facilities);
    }

    // ---- isolation (row 9) ----

    /**
     * Row 9: the Admin 403 and every Haem/Chem and Serology login 404, with no facility and with a known and an unknown
     * facility code, with the same body for every variant, before any AMR query and before any facility lookup; an
     * unknown department 404; the Director and Microbiology's users 200. A mixed-department fixture (the same patient's
     * earlier Haem/Chem and Serology results recorded ORGANISM_ISOLATED with isolates, in the same days) never enters a
     * count. The mixed-department rows are deleted afterwards ({@link ForeignRows#delete()}): the test classes sharing
     * this database (such as {@code MetricsIT}) list every Serology and Haem/Chem test and their results. The deletion
     * is one transaction, and its failure never hides a failure of the assertions ({@link #runThenCleanUp}).
     */
    @Test
    void theAdminIsForbiddenOtherDepartmentsGetNotFoundAndOtherDepartmentsRowsNeverCount() throws Exception {
        UUID p1 = patient();
        culture(day(2088, 3, 5), p1, "GPH", "URINE", KP);
        ForeignRows foreign = new ForeignRows();
        runThenCleanUp(
                () -> {
                    foreign.isolate(HAEM_CHEM, "glucose", p1, guyana(LocalDate.of(2088, 3, 3), 9, 0));
                    foreign.isolate(SEROLOGY, "dengue_igm", p1, guyana(LocalDate.of(2088, 3, 4), 9, 0));
                    foreign.isolate(
                            HAEM_CHEM, "haemoglobin", foreign.patient(), guyana(LocalDate.of(2088, 3, 6), 9, 0));
                    assertIsolation();
                },
                foreign::delete);
        foreign.assertGone();
    }

    /** The assertions of {@link #theAdminIsForbiddenOtherDepartmentsGetNotFoundAndOtherDepartmentsRowsNeverCount()}. */
    private void assertIsolation() throws Exception {
        String period = "department=micro&from=2088-03-01&to=2088-03-31";
        List<String> variants = List.of("", "&facility=GPH", "&facility=ZZZZ");
        Map<String, Integer> refused = new LinkedHashMap<>();
        refused.put(ADMIN, 403);
        for (String user : List.of(HAEM_CHEM_HEAD, HAEM_CHEM_ENTRY, SEROLOGY_HEAD, SEROLOGY_ENTRY)) {
            refused.put(user, 404);
        }

        for (Map.Entry<String, Integer> caller : refused.entrySet()) {
            JsonNode first = null;
            for (String variant : variants) {
                MvcResult response = organismsAt(caller.getKey(), period + variant);
                JsonNode problem = assertProblem(
                        response, caller.getValue(), caller.getValue() == 404 ? "Department not found." : null);
                assertThat(body(response))
                        .as("%s%s: the facility code sent is not echoed", caller.getKey(), variant)
                        .doesNotContain("ZZZZ");
                if (first == null) {
                    first = problem;
                } else {
                    assertThat(problem)
                            .as("%s%s: the same answer", caller.getKey(), variant)
                            .isEqualTo(first);
                }
            }
        }
        assertProblem(
                organismsAt(MICRO_HEAD, "department=nope&from=2088-03-01&to=2088-03-31"), 404, "Department not found.");
        verifyNoInteractions(amrMetricsJdbc);
        verifyNoInteractions(facilities);

        for (String user : List.of(DIRECTOR, MICRO_HEAD, MICRO_ENTRY)) {
            for (String facility : List.of("", "&facility=GPH")) {
                JsonNode answer = organismsOk(user, "from=2088-03-01&to=2088-03-31" + facility);
                assertThat(answer.at("/organisms").size()).as(user).isEqualTo(1);
                assertThat(answer.at("/organisms/0/code").asString()).isEqualTo(KP);
                assertThat(answer.at("/total/all").asLong())
                        .as("%s%s: the other departments' isolates are not counted", user, facility)
                        .isEqualTo(1);
                assertThat(answer.at("/total/urine").asLong()).isEqualTo(1);
                assertThat(answer.at("/total/blood").asLong()).isZero();
            }
        }
    }

    // ---- no identifiers (row 11) ----

    /**
     * Row 11: the JSON property names are exactly the records'; no patient code, accession number, patient, result,
     * sample, form version or isolate id, and no value matching the patient-code or accession patterns, in any answer
     * (three users, national and one facility); and the requests write no log line naming the endpoint, with the
     * application's and Spring's loggers at DEBUG none naming an identifier.
     */
    @Test
    void responsesCarryNoIdentifiersAndRequestsWriteNoLogLine(CapturedOutput output) throws Exception {
        String patientCode = patientCode();
        String accession = accessionNo();
        UUID patient = patient(patientCode);
        UUID result = culture(
                UUID.randomUUID(), accession, guyana(LocalDate.of(2089, 3, 5), 9, 0), patient, "GPH", "BLOOD", KP, EC);
        List<String> identifiers =
                new ArrayList<>(List.of(patientCode, accession, patient.toString(), result.toString()));
        identifiers.addAll(jdbc.sql("""
                        SELECT CAST(r.sample_id AS text) FROM result r WHERE r.id = :id
                        UNION ALL SELECT CAST(r.form_schema_id AS text) FROM result r WHERE r.id = :id
                        UNION ALL SELECT CAST(i.id AS text) FROM result_isolate i WHERE i.result_id = :id
                        """).param("id", result).query(String.class).list());
        assertThat(identifiers)
                .as("4 known, the sample, the form version, 2 isolates")
                .hasSize(8);
        String period = "from=2089-03-01&to=2089-03-31";
        for (String user : List.of(DIRECTOR, MICRO_HEAD, MICRO_ENTRY)) {
            tokenFor(user);
        }

        List<String> answers = new ArrayList<>();
        int logStart = output.getAll().length();
        for (String user : List.of(DIRECTOR, MICRO_HEAD, MICRO_ENTRY)) {
            for (String facility : List.of("", "&facility=GPH")) {
                JsonNode answer = organismsOk(user, period + facility);
                assertPropertyNames(answer);
                answers.add(answer.toString());
            }
        }
        String quietLogs = output.getAll().substring(logStart);

        LoggingSystem loggingSystem = LoggingSystem.get(getClass().getClassLoader());
        Map<String, LogLevel> debug = new LinkedHashMap<>();
        List.of("gy.gov.moh.nphrl.labplatform", "org.springframework.web", "org.springframework.security")
                .forEach(name -> debug.put(name, LogLevel.DEBUG));
        int debugStart = output.getAll().length();
        try (LoggingPins.Raised raised = LoggingPins.raise(loggingSystem, debug)) {
            LoggingPins.assertEffective(loggingSystem);
            answers.add(organismsOk(MICRO_HEAD, period).toString());
        }
        String debugLogs = output.getAll().substring(debugStart);

        assertThat(answers.get(0)).as("the scan covered the fixture").contains("\"all\":2");
        for (String text : answers) {
            for (String identifier : identifiers) {
                assertThat(text).doesNotContain(identifier);
            }
            assertThat(PATIENT_CODE.matcher(text).find()).as(text).isFalse();
            assertThat(ACCESSION.matcher(text).find()).as(text).isFalse();
        }
        assertThat(quietLogs)
                .as("no log line per request")
                .doesNotContain("amr.organisms")
                .doesNotContain("AmrMetrics")
                .doesNotContain("AmrOrganisms");
        for (String identifier : identifiers) {
            assertThat(quietLogs).doesNotContain(identifier);
            assertThat(debugLogs).doesNotContain(identifier);
        }
    }

    // ---- warm timing (row 31, opt-in) ----

    /**
     * Row 31 (D72), the opt-in local performance check: {@code amr.organisms} over 180 days, every facility, answers
     * with a warm median under {@value #ORGANISMS_TARGET_MILLIS} ms over {@value #TIMED_REQUESTS} requests over HTTP
     * (MockMvc: security, controller, service, SQL and JSON), after {@value #WARM_UP_REQUESTS} untimed ones. Opt-in like
     * the other local performance checks (D26), because shared CI runners give unreliable timings:
     * {@code ./mvnw -B verify -Dlabplatform.perf=true}. Each request and the median are written to
     * {@code target/amr-timing/organisms-180d-warm.txt}.
     *
     * <p>This class's database holds only small fixtures, so the test writes a bulk fixture of its own at more than the
     * synthetic seed's Microbiology volume ({@link #bulkFixture}) in 2095 (a year no other test uses), and deletes it
     * again afterwards, so no other test of this database ever sees it. The answer is checked against
     * {@code amr.top_organisms}, so the timed requests are known to count the bulk fixture.
     */
    @Test
    @EnabledIfSystemProperty(named = "labplatform.perf", matches = "true")
    void aWarmHalfYearNationalAnswerTakesUnderHalfASecondLocally() throws Exception {
        LocalDate first = LocalDate.of(2095, 5, 21);
        LocalDate last = first.plusDays(179);
        String period = "from=" + first + "&to=" + last;
        tokenFor(MICRO_HEAD);
        BulkFixture bulk = bulkFixture(first, 180);
        try {
            bulk.analyze();
            AmrOrganismsResponse answer = organisms(MICRO_HEAD, period, null);
            assertThat(answer.range().days()).isEqualTo(180);
            assertThat(answer.months()).hasSize(7);
            assertThat(answer.total().all())
                    .as("the bulk fixture's first isolates are in the answer")
                    .isGreaterThan(BULK_MINIMUM_FIRST_ISOLATES);
            assertAgreesWithTopOrganisms(answer, period, "bulk");

            for (int i = 0; i < WARM_UP_REQUESTS; i++) {
                organismsOk(MICRO_HEAD, period);
            }
            List<Long> millis = new ArrayList<>();
            List<String> lines = new ArrayList<>();
            lines.add("amr.organisms, 180 days, every facility (" + period + "): " + bulk.cultures() + " cultures, "
                    + bulk.isolates() + " isolates, " + bulk.patients() + " patients, "
                    + answer.total().all()
                    + " first isolates; " + WARM_UP_REQUESTS + " untimed requests first");
            for (int i = 1; i <= TIMED_REQUESTS; i++) {
                long start = System.nanoTime();
                MvcResult result = organismsAt(MICRO_HEAD, "department=micro&" + period);
                long elapsed = (System.nanoTime() - start) / 1_000_000;
                assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(200);
                millis.add(elapsed);
                lines.add("request " + i + ": " + elapsed + " ms");
            }
            long median = millis.stream().sorted().toList().get(TIMED_REQUESTS / 2);
            lines.add("median of " + TIMED_REQUESTS + ": " + median + " ms (target under " + ORGANISMS_TARGET_MILLIS
                    + " ms)");
            Path file = Path.of("target", "amr-timing", "organisms-180d-warm.txt");
            Files.createDirectories(file.getParent());
            Files.write(file, lines, StandardCharsets.UTF_8);
            lines.forEach(line -> System.out.println("[amr timing] " + line));

            assertThat(median)
                    .as("warm median of %d amr.organisms requests in ms (%s)", TIMED_REQUESTS, millis)
                    .isLessThan(ORGANISMS_TARGET_MILLIS);
        } finally {
            bulk.delete();
        }
    }

    /** The JSON property names of every object in the answer are exactly the records'. */
    private static void assertPropertyNames(JsonNode answer) {
        Set<String> counts = Set.of("all", "blood", "urine", "other");
        assertThat(names(answer))
                .containsExactlyInAnyOrder(
                        "metric", "department", "range", "facility", "total", "months", "organisms", "topFive");
        assertThat(names(answer.get("range")))
                .containsExactlyInAnyOrder("firstDay", "lastDay", "days", "from", "to", "preset");
        assertThat(names(answer.get("total"))).isEqualTo(counts);
        assertThat(names(answer.get("topFive"))).containsExactlyInAnyOrder("all", "blood", "urine");
        for (JsonNode month : answer.get("months")) {
            assertThat(names(month)).containsExactlyInAnyOrder("key", "firstDay", "lastDay", "total");
            assertThat(names(month.get("total"))).isEqualTo(counts);
        }
        for (JsonNode organism : answer.get("organisms")) {
            assertThat(names(organism)).containsExactlyInAnyOrder("code", "name", "total", "byMonth");
            assertThat(names(organism.get("total"))).isEqualTo(counts);
            for (JsonNode month : organism.get("byMonth")) {
                assertThat(names(month)).isEqualTo(counts);
            }
        }
    }

    private static Set<String> names(JsonNode node) {
        return new HashSet<>(node.propertyNames());
    }

    // ---- assertions ----

    /** {@code total} sums the organisms' totals and each month's total their {@code byMonth}, field by field. */
    private static void assertSums(AmrOrganismsResponse answer, String name) {
        SpecimenCounts total = ZERO;
        for (OrganismCounts organism : answer.organisms()) {
            assertThat(organism.byMonth()).as(name).hasSameSizeAs(answer.months());
            assertThat(organism.total().anyAboveZero()
                            || organism.byMonth().stream().anyMatch(SpecimenCounts::anyAboveZero))
                    .as("%s %s has a non-zero field", name, organism.code())
                    .isTrue();
            total = total.plus(organism.total());
        }
        assertThat(total).as(name).isEqualTo(answer.total());
        for (int i = 0; i < answer.months().size(); i++) {
            SpecimenCounts month = ZERO;
            for (OrganismCounts organism : answer.organisms()) {
                month = month.plus(organism.byMonth().get(i));
            }
            assertThat(month)
                    .as("%s month %d", name, i)
                    .isEqualTo(answer.months().get(i).total());
        }
    }

    /**
     * {@code total.all} and each organism's {@code total.all} equal {@code amr.top_organisms} (value and series) for the
     * same range and facility; an organism of {@code organisms} missing there has 0 here, and every organism there is
     * here with the same count.
     */
    private void assertAgreesWithTopOrganisms(AmrOrganismsResponse answer, String period, String name) {
        Map<String, String> parameters = parameters(period);
        AmrMetricResponse top = as(
                MICRO_HEAD,
                () -> amr.metric(
                        "amr.top_organisms",
                        MICRO_CODE,
                        null,
                        parameters.get("from"),
                        parameters.get("to"),
                        "organism",
                        answer.facility()));
        assertThat(answer.total().all()).as(name).isEqualTo(top.value().count());
        Map<String, Long> topCounts = new HashMap<>();
        for (AmrPoint point : top.series()) {
            topCounts.put(point.key(), point.value().count());
        }
        for (OrganismCounts organism : answer.organisms()) {
            assertThat(organism.total().all())
                    .as("%s %s", name, organism.code())
                    .isEqualTo(topCounts.getOrDefault(organism.code(), 0L));
        }
        for (Map.Entry<String, Long> entry : topCounts.entrySet()) {
            assertThat(find(answer, entry.getKey()).total().all())
                    .as("%s %s", name, entry.getKey())
                    .isEqualTo(entry.getValue());
        }
    }

    /** Per facility and nationally: all specimens at most blood + urine + other. */
    private static void assertAllAtMostSpecimens(SpecimenCounts counts, String name) {
        assertThat(counts.all()).as(name).isLessThanOrEqualTo(counts.blood() + counts.urine() + counts.other());
    }

    /** Every field of an answer, by name: total, each month's total, and each organism's total and month. */
    private static Map<String, Long> flatten(AmrOrganismsResponse answer) {
        Map<String, Long> fields = new LinkedHashMap<>();
        put(fields, "total", answer.total());
        for (OrganismMonth month : answer.months()) {
            put(fields, "months[" + month.key() + "]", month.total());
        }
        for (OrganismCounts organism : answer.organisms()) {
            put(fields, "organism[" + organism.code() + "]", organism.total());
            for (int i = 0; i < answer.months().size(); i++) {
                put(
                        fields,
                        "organism[" + organism.code() + "]["
                                + answer.months().get(i).key() + "]",
                        organism.byMonth().get(i));
            }
        }
        return fields;
    }

    /** The answers' fields summed by name; every field of every answer, zeros included. */
    private static Map<String, Long> sumOf(List<AmrOrganismsResponse> answers) {
        Map<String, Long> sum = new LinkedHashMap<>();
        for (AmrOrganismsResponse answer : answers) {
            flatten(answer).forEach((field, value) -> sum.merge(field, value, Long::sum));
        }
        return sum;
    }

    private static void put(Map<String, Long> fields, String prefix, SpecimenCounts counts) {
        fields.put(prefix + ".all", counts.all());
        fields.put(prefix + ".blood", counts.blood());
        fields.put(prefix + ".urine", counts.urine());
        fields.put(prefix + ".other", counts.other());
    }

    // ---- fixtures ----

    private UUID patient() {
        return patient(patientCode());
    }

    private UUID patient(String code) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
                        VALUES (:id, :code, 'F', '25-34', 4, now())
                        """).param("id", id).param("code", code).update();
        return id;
    }

    /** A culture recorded ORGANISM_ISOLATED with {@code organisms} at positions 1, 2, ...; returns its result id. */
    private UUID culture(Instant receivedAt, UUID patient, String facility, String specimen, String... organisms) {
        return culture(UUID.randomUUID(), receivedAt, patient, facility, specimen, organisms);
    }

    private UUID culture(
            UUID resultId, Instant receivedAt, UUID patient, String facility, String specimen, String... organisms) {
        return culture(resultId, accessionNo(), receivedAt, patient, facility, specimen, organisms);
    }

    /**
     * A Microbiology sample (of {@code facility}, or none when null) and its culture result recorded ORGANISM_ISOLATED
     * with its isolates (each screened, no phenotype), as result entry stores them (S3b.4). An {@code OTHER} specimen
     * is a wound.
     */
    private UUID culture(
            UUID resultId,
            String accession,
            Instant receivedAt,
            UUID patient,
            String facility,
            String specimen,
            String... organisms) {
        UUID schema = jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                .param("id", cultureTest)
                .query(UUID.class)
                .single();
        UUID facilityId = facility == null
                ? null
                : jdbc.sql("SELECT id FROM facility WHERE code = :code")
                        .param("code", facility)
                        .query(UUID.class)
                        .single();
        UUID sample = UUID.randomUUID();
        OffsetDateTime received = receivedAt.atOffset(ZoneOffset.UTC);
        jdbc.sql("""
                        INSERT INTO sample (id, accession_no, patient_id, department_id, received_at, priority,
                                            created_at, facility_id)
                        VALUES (:id, :accession, :patient, :department, :receivedAt, 'ROUTINE', now(), :facility)
                        """)
                .param("id", sample)
                .param("accession", accession)
                .param("patient", patient)
                .param("department", MICRO)
                .param("receivedAt", received)
                .param("facility", facilityId)
                .update();
        ObjectNode attributes = JSON.createObjectNode();
        attributes.put("specimen", specimen);
        if (specimen.equals("OTHER")) {
            attributes.put("specimen_other", "WOUND");
        }
        attributes.put("category", "ORGANISM_ISOLATED");
        ArrayNode entries = attributes.putArray("isolates");
        for (String organism : organisms) {
            ObjectNode entry = entries.addObject();
            entry.put("organism", organism);
            entry.put("screen_complete", true);
            entry.putArray("phenotypes");
        }
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, interpretation, attributes, status, entered_by, entered_at,
                                            released_at)
                        VALUES (:id, :sample, :department, :test, :schema, :receivedAt, 'ORGANISM_ISOLATED',
                                CAST(:attributes AS jsonb), 'ENTERED', :enteredBy, :receivedAt, :receivedAt)
                        """)
                .param("id", resultId)
                .param("sample", sample)
                .param("department", MICRO)
                .param("test", cultureTest)
                .param("schema", schema)
                .param("receivedAt", received)
                .param("attributes", JSON.writeValueAsString(attributes))
                .param("enteredBy", userId(MICRO_ENTRY))
                .update();
        for (int i = 0; i < organisms.length; i++) {
            jdbc.sql("""
                            INSERT INTO result_isolate (id, result_id, department_id, position, organism_code,
                                                        screen_complete, phenotypes)
                            VALUES (:id, :result, :department, CAST(:position AS smallint), :organism, true,
                                    CAST('{}' AS text[]))
                            """)
                    .param("id", UUID.randomUUID())
                    .param("result", resultId)
                    .param("department", MICRO)
                    .param("position", i + 1)
                    .param("organism", organisms[i])
                    .update();
        }
        return resultId;
    }

    /**
     * The mixed-department rows of the isolation test (row 9), and how to delete them again. They use the other
     * departments' configured tests at their current form versions and never create a test: a new test definition
     * would be listed, with its results, by every later test class sharing this database (for example {@code MetricsIT}'s
     * positivity by test and the Serology dashboard), long after this test has finished.
     */
    private final class ForeignRows {

        private final List<UUID> patients = new ArrayList<>();
        private final List<UUID> samples = new ArrayList<>();
        private final List<UUID> results = new ArrayList<>();
        private final long testsBefore = testDefinitions();

        /** A coded patient for these rows only (deleted with them). */
        UUID patient() {
            UUID id = AmrOrganismsIT.this.patient();
            patients.add(id);
            return id;
        }

        /**
         * Another department's sample for {@code patient} and a result of its configured test {@code test} recorded
         * ORGANISM_ISOLATED with a Klebsiella pneumoniae isolate (composite keys keep every row in its department).
         */
        void isolate(UUID department, String test, UUID patient, Instant receivedAt) {
            SqlFixtures fixtures = new SqlFixtures(jdbc);
            UUID testId = testId(department, test);
            UUID form = jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                    .param("id", testId)
                    .query(UUID.class)
                    .single();
            UUID sample = fixtures.sample(department, patient, accessionNo(), receivedAt);
            samples.add(sample);
            UUID result = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                                received_at, interpretation, status, entered_by, entered_at,
                                                released_at)
                            VALUES (:id, :sample, :department, :test, :schema, :receivedAt, 'ORGANISM_ISOLATED',
                                    'ENTERED', :enteredBy, :receivedAt, :receivedAt)
                            """)
                    .param("id", result)
                    .param("sample", sample)
                    .param("department", department)
                    .param("test", testId)
                    .param("schema", form)
                    .param("receivedAt", SqlFixtures.utc(receivedAt))
                    .param("enteredBy", userId(ADMIN))
                    .update();
            results.add(result);
            fixtures.resultIsolate(department, result, 1);
        }

        /**
         * Deletes the isolates, results, samples and patients written, children first and by their exact ids (the
         * caller runs it in one transaction, {@link #runThenCleanUp}).
         */
        void delete() {
            String[] resultIds = ids(results);
            String[] sampleIds = ids(samples);
            String[] patientIds = ids(patients);
            jdbc.sql("DELETE FROM result_isolate WHERE result_id = ANY(CAST(:ids AS uuid[]))")
                    .param("ids", resultIds)
                    .update();
            jdbc.sql("DELETE FROM result WHERE id = ANY(CAST(:ids AS uuid[]))")
                    .param("ids", resultIds)
                    .update();
            jdbc.sql("DELETE FROM sample WHERE id = ANY(CAST(:ids AS uuid[]))")
                    .param("ids", sampleIds)
                    .update();
            jdbc.sql("DELETE FROM patient WHERE id = ANY(CAST(:ids AS uuid[]))")
                    .param("ids", patientIds)
                    .update();
        }

        /**
         * After {@link #delete()} has committed: nothing written is left, and the number of test definitions is
         * unchanged.
         */
        void assertGone() {
            String[] resultIds = ids(results);
            String[] sampleIds = ids(samples);
            String[] patientIds = ids(patients);
            assertThat(jdbc.sql("""
                            SELECT (SELECT count(*) FROM result_isolate
                                     WHERE result_id = ANY(CAST(:results AS uuid[])))
                                 + (SELECT count(*) FROM result WHERE id = ANY(CAST(:results AS uuid[])))
                                 + (SELECT count(*) FROM sample WHERE id = ANY(CAST(:samples AS uuid[])))
                                 + (SELECT count(*) FROM patient WHERE id = ANY(CAST(:patients AS uuid[])))
                            """)
                            .param("results", resultIds)
                            .param("samples", sampleIds)
                            .param("patients", patientIds)
                            .query(Long.class)
                            .single())
                    .as("no mixed-department row is left for the other test classes")
                    .isZero();
            assertThat(testDefinitions())
                    .as("the mixed-department fixture creates no test definition")
                    .isEqualTo(testsBefore);
        }

        private static String[] ids(List<UUID> ids) {
            return ids.stream().map(UUID::toString).toArray(String[]::new);
        }
    }

    /** The number of test definitions of every department. */
    private long testDefinitions() {
        return jdbc.sql("SELECT count(*) FROM test_definition")
                .query(Long.class)
                .single();
    }

    /**
     * The timing's bulk fixture is written in one transaction (Codex review of S3b.13 U7, which found the same fault in
     * AmrAntibiogramIT's copy): a failure part-way, here injected after the patients, samples and results and before
     * the isolates, rolls back everything already written, so no 2095 row is left in the database this class shares
     * with the others. Runs without the perf flag (a week of the fixture).
     */
    @Test
    void aBulkFixtureThatFailsPartWayLeavesNoRowBehind() {
        LocalDate first = LocalDate.of(2095, 5, 21);
        // The dated rows must be none at all: no other test uses this year. The fixture's patients are found by the ids
        // it wrote (S3.6 polish): random patient codes of other tests share the fixture's code format.
        assertThat(bulkRowsIn2095()).as("nothing in 2095 before").isZero();
        AtomicReference<String[]> fixturePatients = new AtomicReference<>();
        long[] writtenBeforeTheFailure = {0, 0};

        Throwable thrown = catchThrowable(() -> bulkFixture(first, 7, patientIds -> {
            fixturePatients.set(patientIds);
            writtenBeforeTheFailure[0] = bulkRowsIn2095();
            writtenBeforeTheFailure[1] = patientsWithIds(patientIds);
            throw new IllegalStateException("injected before the isolates");
        }));

        assertThat(thrown).isInstanceOf(IllegalStateException.class).hasMessage("injected before the isolates");
        assertThat(writtenBeforeTheFailure[0])
                .as("the earlier inserts had written dated rows inside the transaction")
                .isPositive();
        assertThat(fixturePatients.get()).as("the fixture's patients").isNotEmpty();
        assertThat(writtenBeforeTheFailure[1])
                .as("every patient of the fixture had been written inside the transaction")
                .isEqualTo(fixturePatients.get().length);
        assertThat(bulkRowsIn2095()).as("rolled back: no 2095 row left").isZero();
        assertThat(patientsWithIds(fixturePatients.get()))
                .as("rolled back: no patient of the fixture left")
                .isZero();
    }

    /** How many of the patients with these ids exist. */
    private long patientsWithIds(String[] ids) {
        return jdbc.sql("SELECT count(*) FROM patient WHERE id = ANY(CAST(:ids AS uuid[]))")
                .param("ids", ids)
                .query(Long.class)
                .single();
    }

    /** The dated rows of the bulk fixture's year (samples, results and what hangs off them); no patients. */
    private long bulkRowsIn2095() {
        return jdbc.sql("""
                        SELECT (SELECT count(*) FROM sample WHERE received_at >= :from AND received_at < :to)
                             + (SELECT count(*) FROM result WHERE received_at >= :from AND received_at < :to)
                             + (SELECT count(*) FROM result_isolate i JOIN result r ON r.id = i.result_id
                                 WHERE r.received_at >= :from AND r.received_at < :to)
                        """)
                .param("from", guyana(LocalDate.of(2095, 1, 1), 0, 0).atOffset(ZoneOffset.UTC))
                .param("to", guyana(LocalDate.of(2096, 1, 1), 0, 0).atOffset(ZoneOffset.UTC))
                .query(Long.class)
                .single();
    }

    /** What {@link #bulkFixture} wrote, and how to delete it again. */
    private record BulkFixture(
            JdbcClient jdbc, String[] patientIds, String[] sampleIds, String[] resultIds, int isolates) {

        int cultures() {
            return resultIds.length;
        }

        int patients() {
            return patientIds.length;
        }

        /** Fresh planner statistics for the written tables (after the fixture's commit; ANALYZE writes no row). */
        void analyze() {
            jdbc.sql("ANALYZE patient, sample, result, result_isolate").update();
        }

        /** Deletes the isolates, results, samples and patients written, in that order (the foreign keys restrict). */
        void delete() {
            jdbc.sql("DELETE FROM result_isolate WHERE result_id = ANY(CAST(:ids AS uuid[]))")
                    .param("ids", resultIds)
                    .update();
            jdbc.sql("DELETE FROM result WHERE id = ANY(CAST(:ids AS uuid[]))")
                    .param("ids", resultIds)
                    .update();
            jdbc.sql("DELETE FROM sample WHERE id = ANY(CAST(:ids AS uuid[]))")
                    .param("ids", sampleIds)
                    .update();
            jdbc.sql("DELETE FROM patient WHERE id = ANY(CAST(:ids AS uuid[]))")
                    .param("ids", patientIds)
                    .update();
        }
    }

    /**
     * A deterministic bulk of Microbiology cultures over {@code days} Guyana days from {@code first}, above the
     * synthetic seed's volume (row 31's timing): {@value #BULK_CULTURES_PER_DAY} cultures a day between 07:30 and 13:15,
     * 45% blood (one in seven isolated), 35% urine (nine in twenty isolated) and 20% wounds (one in two isolated), the
     * other cultures NO_GROWTH; every tenth isolated culture with a second organism; 15% of cultures from a patient seen
     * 37 cultures earlier (as the seed reuses patients); facilities in turn over the active ones. Written set-based (one
     * statement per table) with the same columns as {@link #culture}, all in one transaction: a failure part-way rolls
     * back every row already inserted, so either the whole fixture exists (and the caller deletes it in
     * {@code finally}) or none of it does.
     */
    private BulkFixture bulkFixture(LocalDate first, int days) {
        return bulkFixture(first, days, patientIds -> {});
    }

    /**
     * {@link #bulkFixture(LocalDate, int)}, running {@code beforeIsolates} inside its transaction before the isolates,
     * with the ids of the patients the fixture wrote.
     */
    private BulkFixture bulkFixture(LocalDate first, int days, Consumer<String[]> beforeIsolates) {
        String alphabet = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
        UUID schema = jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                .param("id", cultureTest)
                .query(UUID.class)
                .single();
        List<UUID> facilityIds = jdbc.sql("SELECT id FROM facility WHERE active ORDER BY code")
                .query(UUID.class)
                .list();
        int cultures = days * BULK_CULTURES_PER_DAY;
        List<String> patientIds = new ArrayList<>();
        List<String> patientCodes = new ArrayList<>();
        String[] culturePatients = new String[cultures];
        String[] sampleIds = new String[cultures];
        String[] accessions = new String[cultures];
        String[] received = new String[cultures];
        String[] facilitiesOf = new String[cultures];
        String[] resultIds = new String[cultures];
        String[] interpretations = new String[cultures];
        String[] attributes = new String[cultures];
        List<String> isolateResults = new ArrayList<>();
        List<String> isolatePositions = new ArrayList<>();
        List<String> isolateOrganisms = new ArrayList<>();
        int isolated = 0;
        // Codes other tests' random patients already hold are skipped (the codes are unique).
        Set<String> taken = new HashSet<>(jdbc.sql("SELECT patient_code FROM patient WHERE patient_code LIKE 'P-ZY%'")
                .query(String.class)
                .list());
        int nextCode = 0;
        for (int i = 0; i < cultures; i++) {
            if (i >= 37 && i % 20 < 3) {
                culturePatients[i] = culturePatients[i - 37];
            } else {
                int n = patientIds.size();
                String code;
                do {
                    StringBuilder next = new StringBuilder("P-ZY");
                    for (int power = 29_791; power >= 1; power /= 31) {
                        next.append(alphabet.charAt(nextCode / power % 31));
                    }
                    nextCode++;
                    code = next.toString();
                } while (taken.contains(code));
                patientIds.add(UUID.randomUUID().toString());
                patientCodes.add(code);
                culturePatients[i] = patientIds.get(n);
            }
            LocalDate day = first.plusDays(i / BULK_CULTURES_PER_DAY);
            int slot = i % BULK_CULTURES_PER_DAY;
            sampleIds[i] = UUID.randomUUID().toString();
            resultIds[i] = UUID.randomUUID().toString();
            accessions[i] = "NPHRL-%s-%04d".formatted(day.format(DateTimeFormatter.ofPattern("yyMMdd")), 9_000 + slot);
            received[i] = guyana(day, 7, 30).plusSeconds(slot * 900L).toString();
            facilitiesOf[i] = facilityIds.get(i % facilityIds.size()).toString();
            int kind = i % 20;
            int turn = i / 20;
            String specimen = kind < 9 ? "BLOOD" : kind < 16 ? "URINE" : "OTHER";
            List<String> organisms = switch (specimen) {
                case "BLOOD" -> BULK_BLOOD;
                case "URINE" -> BULK_URINE;
                default -> BULK_OTHER;
            };
            boolean grows = switch (specimen) {
                case "BLOOD" -> turn % 7 == 0;
                case "URINE" -> turn % 20 < 9;
                default -> turn % 2 == 0;
            };
            ObjectNode culture = JSON.createObjectNode();
            culture.put("specimen", specimen);
            if (specimen.equals("OTHER")) {
                culture.put("specimen_other", "WOUND");
            }
            culture.put("category", grows ? "ORGANISM_ISOLATED" : "NO_GROWTH");
            ArrayNode entries = culture.putArray("isolates");
            if (grows) {
                List<String> found = new ArrayList<>();
                found.add(organisms.get((i * 7 + turn) % organisms.size()));
                if (isolated % 10 == 9) {
                    String second = organisms.get((i * 11 + turn + 1) % organisms.size());
                    if (!second.equals(found.get(0))) {
                        found.add(second);
                    }
                }
                for (int position = 0; position < found.size(); position++) {
                    ObjectNode entry = entries.addObject();
                    entry.put("organism", found.get(position));
                    entry.put("screen_complete", true);
                    entry.putArray("phenotypes");
                    isolateResults.add(resultIds[i]);
                    isolatePositions.add(Integer.toString(position + 1));
                    isolateOrganisms.add(found.get(position));
                }
                isolated++;
            }
            interpretations[i] = grows ? "ORGANISM_ISOLATED" : "NO_GROWTH";
            attributes[i] = JSON.writeValueAsString(culture);
        }

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.sql("""
                        INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
                        SELECT CAST(id AS uuid), code, 'F', '25-34', 4, now()
                          FROM unnest(CAST(:ids AS text[]), CAST(:codes AS text[])) AS p(id, code)
                        """)
                    .param("ids", patientIds.toArray(String[]::new))
                    .param("codes", patientCodes.toArray(String[]::new))
                    .update();
            jdbc.sql("""
                        INSERT INTO sample (id, accession_no, patient_id, department_id, received_at, priority,
                                            created_at, facility_id)
                        SELECT CAST(id AS uuid), accession, CAST(patient AS uuid), :department,
                               CAST(received AS timestamptz), 'ROUTINE', now(), CAST(facility AS uuid)
                          FROM unnest(CAST(:ids AS text[]), CAST(:accessions AS text[]), CAST(:patients AS text[]),
                                      CAST(:received AS text[]), CAST(:facilities AS text[]))
                               AS s(id, accession, patient, received, facility)
                        """)
                    .param("ids", sampleIds)
                    .param("accessions", accessions)
                    .param("patients", culturePatients)
                    .param("received", received)
                    .param("facilities", facilitiesOf)
                    .param("department", MICRO)
                    .update();
            jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, interpretation, attributes, status, entered_by, entered_at,
                                            released_at)
                        SELECT CAST(id AS uuid), CAST(sample AS uuid), :department, :test, :schema,
                               CAST(received AS timestamptz), interpretation, CAST(attributes AS jsonb), 'ENTERED',
                               :enteredBy, CAST(received AS timestamptz), CAST(received AS timestamptz)
                          FROM unnest(CAST(:ids AS text[]), CAST(:samples AS text[]), CAST(:received AS text[]),
                                      CAST(:interpretations AS text[]), CAST(:attributes AS text[]))
                               AS r(id, sample, received, interpretation, attributes)
                        """)
                    .param("ids", resultIds)
                    .param("samples", sampleIds)
                    .param("received", received)
                    .param("interpretations", interpretations)
                    .param("attributes", attributes)
                    .param("department", MICRO)
                    .param("test", cultureTest)
                    .param("schema", schema)
                    .param("enteredBy", userId(MICRO_ENTRY))
                    .update();
            beforeIsolates.accept(patientIds.toArray(String[]::new));
            jdbc.sql("""
                        INSERT INTO result_isolate (id, result_id, department_id, position, organism_code,
                                                    screen_complete, phenotypes)
                        SELECT gen_random_uuid(), CAST(result AS uuid), :department, CAST(position AS smallint),
                               organism, true, CAST('{}' AS text[])
                          FROM unnest(CAST(:results AS text[]), CAST(:positions AS text[]),
                                      CAST(:organisms AS text[])) AS i(result, position, organism)
                        """)
                    .param("results", isolateResults.toArray(String[]::new))
                    .param("positions", isolatePositions.toArray(String[]::new))
                    .param("organisms", isolateOrganisms.toArray(String[]::new))
                    .param("department", MICRO)
                    .update();
        });
        return new BulkFixture(jdbc, patientIds.toArray(String[]::new), sampleIds, resultIds, isolateOrganisms.size());
    }

    /** 10:00 Guyana time on the day. */
    private static Instant day(int year, int month, int dayOfMonth) {
        return guyana(LocalDate.of(year, month, dayOfMonth), 10, 0);
    }

    private static Instant guyana(LocalDate day, int hour, int minute) {
        return day.atTime(hour, minute).atZone(GUYANA).toInstant();
    }

    private List<String> activeFacilities() {
        return jdbc.sql("SELECT code FROM facility WHERE active ORDER BY code")
                .query(String.class)
                .list();
    }

    // ---- reading ----

    /** {@code amr.organisms} through the service as {@code username}, for a custom {@code from=..&to=..} period. */
    private AmrOrganismsResponse organisms(String username, String period, String facility) {
        Map<String, String> parameters = parameters(period);
        return as(
                username,
                () -> amr.organisms(MICRO_CODE, null, parameters.get("from"), parameters.get("to"), facility));
    }

    private static Map<String, String> parameters(String period) {
        Map<String, String> parameters = new LinkedHashMap<>();
        for (String pair : period.split("&")) {
            String[] parts = pair.split("=", 2);
            parameters.put(parts[0], parts[1]);
        }
        return parameters;
    }

    /** {@code GET /api/v1/metrics/amr.organisms?<query>} as {@code username}. */
    private MvcResult organismsAt(String username, String query) throws Exception {
        return metric(username, ORGANISMS, query);
    }

    /** The answer for Microbiology over HTTP, which must be 200. */
    private JsonNode organismsOk(String username, String query) throws Exception {
        return metricOk(username, ORGANISMS, "department=micro&" + query);
    }

    private static OrganismCounts find(AmrOrganismsResponse answer, String code) {
        return answer.organisms().stream()
                .filter(organism -> organism.code().equals(code))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no organism " + code));
    }

    private static OrganismCounts organism(String code, String name, SpecimenCounts total, SpecimenCounts... byMonth) {
        return new OrganismCounts(code, name, total, List.of(byMonth));
    }

    private static SpecimenCounts counts(long all, long blood, long urine, long other) {
        return new SpecimenCounts(all, blood, urine, other);
    }

    /** The response is {@code status} with an RFC 9457 Problem Details body (and {@code detail}, if given). */
    private JsonNode assertProblem(MvcResult result, int status, String detail) throws Exception {
        String body = result.getResponse().getContentAsString();
        assertThat(result.getResponse().getStatus()).as(body).isEqualTo(status);
        assertThat(result.getResponse().getContentType()).as(body).startsWith("application/problem+json");
        JsonNode problem = json(result);
        assertThat(problem.get("status").asInt()).isEqualTo(status);
        if (detail != null) {
            assertThat(problem.get("detail").asString()).isEqualTo(detail);
        }
        return problem;
    }

    /** The whole response body, as sent. */
    private static String body(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString();
    }

    private static List<String> fields(JsonNode problem) {
        List<String> fields = new ArrayList<>();
        problem.get("errors").forEach(error -> fields.add(error.get("field").asString()));
        return fields;
    }
}
