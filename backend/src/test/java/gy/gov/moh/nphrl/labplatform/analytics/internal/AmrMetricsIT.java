package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.verifyNoInteractions;

import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricResponse.AmrPoint;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricResponse.CategoryCount;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricResponse.PhenotypeShare;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Rate;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.IsolateTest;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.testsupport.LetterRows;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The AMR metrics of plan S3b.7 against PostgreSQL (tests first), on hand-checked Microbiology fixtures written with
 * plain SQL, each in Guyana-day windows of its own: every category and specimen group, three-isolate cultures,
 * ineligible organisms, incomplete screens and empty phenotype sets; the first-isolate rule across months (in Guyana
 * time), across facilities, with a changed phenotype and in ties, deduplicated nationally before the facility filter
 * and over the selected range only; month and facility figures summing to the national ones; figures current after a
 * save (never cached); and isolation: the Admin and other departments are refused before any AMR query, the Director
 * and Microbiology's own users are served, and the SQL binds the explicit allowed list in one REPEATABLE READ snapshot.
 *
 * <p>Synthetic only: coded patients, standard organism and phenotype vocabulary, illustrative facility codes.
 */
class AmrMetricsIT extends MetricsApiSupport {

    static final UUID MICRO = SeededDepartments.MICRO_ID;
    static final String MICRO_CODE = SeededDepartments.MICRO_CODE;
    static final String MICRO_HEAD = "micro.head";
    static final String MICRO_ENTRY = "micro.entry";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    private AmrMetricsService amr;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private IsolateVocabularies vocabularies;

    // ---- cultures, positivity, contamination ----

    /**
     * Eight cultures of the window plus one the day before it: blood NO_GROWTH, CONTAMINATED, ORGANISM_ISOLATED and
     * REJECTED; urine NO_SIGNIFICANT_GROWTH and ORGANISM_ISOLATED; other (wound) MIXED_GROWTH and other (ear)
     * NO_GROWTH.
     */
    @Test
    void everyCategoryAndSpecimenGroupFromTheRawRows() {
        LocalDate d0 = nextWindow();
        culture(at(d0.minusDays(1), 10), patient(), "GPH", "BLOOD", null, "ORGANISM_ISOLATED", kp(true, "ESBL"));
        culture(at(d0, 9), patient(), "GPH", "BLOOD", null, "NO_GROWTH");
        culture(at(d0, 10), patient(), "GPH", "BLOOD", null, "CONTAMINATED");
        culture(at(d0, 11), patient(), "NARH", "BLOOD", null, "ORGANISM_ISOLATED", kp(true, "ESBL"));
        culture(at(d0, 12), patient(), "NARH", "BLOOD", null, "REJECTED");
        culture(at(d0.plusDays(1), 9), patient(), "GPH", "URINE", null, "NO_SIGNIFICANT_GROWTH");
        culture(at(d0.plusDays(1), 10), patient(), "NARH", "URINE", null, "ORGANISM_ISOLATED", ec(true));
        culture(at(d0.plusDays(2), 9), patient(), "GPH", "OTHER", "WOUND", "MIXED_GROWTH");
        culture(at(d0.plusDays(2), 10), patient(), "GPH", "OTHER", "EAR", "NO_GROWTH");
        String period = period(d0, 7);

        AmrMetricResponse cultures = metric(MICRO_HEAD, "amr.cultures", period, null, null);
        assertThat(cultures.metric()).isEqualTo("amr.cultures");
        assertThat(cultures.department()).isEqualTo(MICRO_CODE);
        assertThat(cultures.facility()).isNull();
        assertThat(cultures.value().count()).isEqualTo(8);
        assertThat(cultures.value().categories())
                .containsExactly(
                        new CategoryCount("NO_GROWTH", 2),
                        new CategoryCount("NO_SIGNIFICANT_GROWTH", 1),
                        new CategoryCount("MIXED_GROWTH", 1),
                        new CategoryCount("CONTAMINATED", 1),
                        new CategoryCount("ORGANISM_ISOLATED", 2),
                        new CategoryCount("REJECTED", 1));

        // Positivity: 2 of 7 performed; blood 1 of 3, urine 1 of 2, other 0 of 2.
        AmrMetricResponse positivity = metric(MICRO_HEAD, "amr.positivity", period, "specimen", null);
        assertCounts(positivity.value().rate(), 2, 7);
        assertThat(positivity.series()).extracting(AmrPoint::key).containsExactly("BLOOD", "URINE", "OTHER");
        assertCounts(positivity.series().get(0).value().rate(), 1, 3);
        assertCounts(positivity.series().get(1).value().rate(), 1, 2);
        assertCounts(positivity.series().get(2).value().rate(), 0, 2);
        assertThat(positivity.series().get(2).value().rate().rate()).isEqualTo(0.0);

        // Contamination: 1 of 3 performed blood cultures.
        AmrMetricResponse contamination = metric(MICRO_HEAD, "amr.contamination", period, "facility", null);
        assertCounts(contamination.value().rate(), 1, 3);
        assertThat(point(contamination, "GPH").value().rate()).satisfies(rate -> assertCounts(rate, 1, 2));
        assertThat(point(contamination, "NARH").value().rate()).satisfies(rate -> assertCounts(rate, 0, 1));
        assertThat(point(contamination, "MRH").value().rate())
                .as("an active facility without cultures: no rate, never 0")
                .satisfies(rate -> {
                    assertCounts(rate, 0, 0);
                    assertThat(rate.rate()).isNull();
                    assertThat(rate.lower()).isNull();
                    assertThat(rate.upper()).isNull();
                });
    }

    @Test
    void aPeriodWithoutCulturesHasZeroCountsAndNoRates() {
        LocalDate d0 = nextWindow();
        String period = period(d0, 7);

        assertThat(metric(DIRECTOR, "amr.cultures", period, null, null).value().count())
                .isZero();
        Rate positivity =
                metric(DIRECTOR, "amr.positivity", period, null, null).value().rate();
        assertCounts(positivity, 0, 0);
        assertThat(positivity.rate()).isNull();
        assertThat(metric(DIRECTOR, "amr.priority_resistance", period, null, null)
                        .value()
                        .phenotypes())
                .containsExactly(
                        new PhenotypeShare("ESBL", 0, 0, 0, null, null, null, true),
                        new PhenotypeShare("CRE", 0, 0, 0, null, null, null, true),
                        new PhenotypeShare("MRSA", 0, 0, 0, null, null, null, true));
        assertThat(metric(DIRECTOR, "amr.top_organisms", period, "organism", null)
                        .series())
                .isEmpty();
    }

    // ---- isolates ----

    /**
     * Three cultures, two with three isolates: A has Klebsiella (ESBL and CRE), S. aureus (MRSA) and an unscreened
     * E. faecium; B has E. coli (screened, none found), coagulase-negative staphylococci (screened; no phenotype
     * applies) and an unscreened Klebsiella; C has S. aureus (screened, none found).
     */
    @Test
    void threeIsolateCulturesIneligibleOrganismsIncompleteScreensAndEmptyPhenotypes() {
        LocalDate d0 = nextWindow();
        culture(
                at(d0, 9),
                patient(),
                "GPH",
                "BLOOD",
                null,
                "ORGANISM_ISOLATED",
                kp(true, "ESBL", "CRE"),
                isolate("STAPHYLOCOCCUS_AUREUS", true, "MRSA"),
                isolate("ENTEROCOCCUS_FAECIUM", false));
        culture(
                at(d0, 10),
                patient(),
                "GPH",
                "URINE",
                null,
                "ORGANISM_ISOLATED",
                ec(true),
                isolate("COAG_NEG_STAPHYLOCOCCI", true),
                kp(false));
        culture(
                at(d0, 11),
                patient(),
                "NARH",
                "BLOOD",
                null,
                "ORGANISM_ISOLATED",
                isolate("STAPHYLOCOCCUS_AUREUS", true));
        String period = period(d0, 7);

        assertThat(metric(MICRO_ENTRY, "amr.priority_resistance", period, null, null)
                        .value()
                        .phenotypes())
                .containsExactly(
                        new PhenotypeShare("ESBL", 1, 2, 1, null, null, null, true),
                        new PhenotypeShare("CRE", 1, 2, 1, null, null, null, true),
                        new PhenotypeShare("MRSA", 1, 2, 0, null, null, null, true));
        AmrMetricResponse top = metric(MICRO_ENTRY, "amr.top_organisms", period, "organism", null);
        assertThat(top.value().count()).isEqualTo(7);
        assertThat(top.series().stream()
                        .map(point -> point.key() + "=" + point.value().count())
                        .toList())
                .containsExactly(
                        "KLEBSIELLA_PNEUMONIAE=2",
                        "STAPHYLOCOCCUS_AUREUS=2",
                        "COAG_NEG_STAPHYLOCOCCI=1",
                        "ENTEROCOCCUS_FAECIUM=1",
                        "ESCHERICHIA_COLI=1");
        assertThat(top.series().getFirst().label()).isEqualTo("Klebsiella pneumoniae");
        assertThat(metric(MICRO_ENTRY, "amr.cultures", period, null, null)
                        .value()
                        .count())
                .as("cultures, not isolates")
                .isEqualTo(3);
    }

    /**
     * The first-isolate rule across a Guyana month boundary and across facilities, with a changed phenotype:
     *
     * <ul>
     *   <li>P1: Klebsiella at GPH at 23:30 on the last day of month M (Guyana; already month M+1 in UTC), then
     *       Klebsiella with CRE at NARH the next morning: the GPH isolate in month M counts, the CRE one does not;
     *   <li>P2: E. coli at NARH (none found), then E. coli with ESBL at GPH three days later: the NARH one counts,
     *       without ESBL;
     *   <li>P3: Klebsiella with ESBL at NARH, once.
     * </ul>
     */
    @Test
    void theFirstIsolateIsDeduplicatedNationallyAcrossMonthsAndFacilitiesBeforeTheFacilityFilter() {
        // A 70-day period: a window of 10 weeks.
        LocalDate d0 = nextWindow(10);
        LocalDate monthEnd = YearMonth.from(d0.plusDays(20)).atEndOfMonth();
        UUID p1 = patient();
        UUID p2 = patient();
        UUID p3 = patient();
        culture(guyana(monthEnd, 23, 30), p1, "GPH", "BLOOD", null, "ORGANISM_ISOLATED", kp(true));
        culture(at(monthEnd.plusDays(1), 8), p1, "NARH", "BLOOD", null, "ORGANISM_ISOLATED", kp(true, "CRE"));
        culture(at(monthEnd.plusDays(2), 9), p2, "NARH", "URINE", null, "ORGANISM_ISOLATED", ec(true));
        culture(at(monthEnd.plusDays(5), 9), p2, "GPH", "URINE", null, "ORGANISM_ISOLATED", ec(true, "ESBL"));
        culture(at(monthEnd.plusDays(3), 9), p3, "NARH", "URINE", null, "ORGANISM_ISOLATED", kp(true, "ESBL"));
        String period = period(d0, 70);
        String m = YearMonth.from(monthEnd).toString();
        String next = YearMonth.from(monthEnd).plusMonths(1).toString();

        AmrMetricResponse national = metric(MICRO_HEAD, "amr.priority_resistance", period, null, null);
        assertThat(national.value().phenotypes())
                .containsExactly(
                        new PhenotypeShare("ESBL", 1, 3, 0, null, null, null, true),
                        new PhenotypeShare("CRE", 0, 3, 0, null, null, null, true),
                        new PhenotypeShare("MRSA", 0, 0, 0, null, null, null, true));

        AmrMetricResponse byMonth = metric(MICRO_HEAD, "amr.priority_resistance", period, "month", null);
        assertThat(esbl(point(byMonth, m)))
                .as("P1's first isolate, in Guyana month M")
                .satisfies(share -> {
                    assertThat(share.screened()).isEqualTo(1);
                    assertThat(share.resistant()).isZero();
                });
        assertThat(esbl(point(byMonth, next))).satisfies(share -> {
            assertThat(share.screened()).isEqualTo(2);
            assertThat(share.resistant()).isEqualTo(1);
        });
        assertThat(cre(point(byMonth, next)).resistant())
                .as("P1's later CRE isolate is not counted")
                .isZero();
        assertSumsToNational(byMonth, national);

        AmrMetricResponse byFacility = metric(MICRO_HEAD, "amr.priority_resistance", period, "facility", null);
        assertThat(esbl(point(byFacility, "GPH")).screened()).isEqualTo(1);
        assertThat(esbl(point(byFacility, "GPH")).resistant())
                .as("P2's later ESBL isolate at GPH is not counted")
                .isZero();
        assertThat(esbl(point(byFacility, "NARH")).screened()).isEqualTo(2);
        assertThat(esbl(point(byFacility, "NARH")).resistant()).isEqualTo(1);
        assertSumsToNational(byFacility, national);

        // The facility filter applies after deduplication: NARH keeps P2's and P3's first isolates, never P1's CRE.
        AmrMetricResponse narh = metric(MICRO_HEAD, "amr.priority_resistance", period, null, "NARH");
        assertThat(narh.facility()).isEqualTo("NARH");
        assertThat(narh.value().phenotypes())
                .containsExactly(
                        new PhenotypeShare("ESBL", 1, 2, 0, null, null, null, true),
                        new PhenotypeShare("CRE", 0, 2, 0, null, null, null, true),
                        new PhenotypeShare("MRSA", 0, 0, 0, null, null, null, true));
        assertThat(organisms(metric(MICRO_HEAD, "amr.top_organisms", period, "organism", "NARH")))
                .containsExactly("ESCHERICHIA_COLI=1", "KLEBSIELLA_PNEUMONIAE=1");
        assertThat(organisms(metric(MICRO_HEAD, "amr.top_organisms", period, "organism", "GPH")))
                .containsExactly("KLEBSIELLA_PNEUMONIAE=1");
        assertThat(organisms(metric(MICRO_HEAD, "amr.top_organisms", period, "organism", null)))
                .containsExactly("KLEBSIELLA_PNEUMONIAE=2", "ESCHERICHIA_COLI=1");

        // Cultures are not deduplicated: every culture counts at its own facility and month.
        AmrMetricResponse cultures = metric(MICRO_HEAD, "amr.cultures", period, "facility", null);
        assertThat(cultures.value().count()).isEqualTo(5);
        assertThat(point(cultures, "GPH").value().count()).isEqualTo(2);
        assertThat(point(cultures, "NARH").value().count()).isEqualTo(3);
        assertThat(point(metric(MICRO_HEAD, "amr.cultures", period, "month", null), m)
                        .value()
                        .count())
                .as("23:30 Guyana on the last day belongs to month M")
                .isEqualTo(1);
        assertThat(cultures.series().stream().mapToLong(p -> p.value().count()).sum())
                .isEqualTo(5);
    }

    /**
     * Ties: two cultures of one patient received at the same instant (the lower result id wins, whichever was stored
     * first), and one culture listing the same organism twice (the lower position wins).
     */
    @Test
    void tiesAreBrokenByResultIdThenPosition() {
        LocalDate d0 = nextWindow();
        UUID tiedPatient = patient();
        UUID base = UUID.randomUUID();
        long even = base.getLeastSignificantBits() & 0x0FFF_FFFF_FFFF_FFFEL;
        UUID lower = new UUID(base.getMostSignificantBits(), even);
        UUID higher = new UUID(base.getMostSignificantBits(), even + 1);
        Instant same = at(d0, 10);
        culture(higher, same, tiedPatient, "NARH", "BLOOD", null, "ORGANISM_ISOLATED", kp(true));
        culture(lower, same, tiedPatient, "GPH", "URINE", null, "ORGANISM_ISOLATED", kp(true, "ESBL"));
        culture(
                at(d0.plusDays(1), 9),
                patient(),
                "GPH",
                "BLOOD",
                null,
                "ORGANISM_ISOLATED",
                kp(false),
                kp(true, "CRE"));
        String period = period(d0, 7);

        AmrMetricResponse national = metric(DIRECTOR, "amr.priority_resistance", period, "facility", null);
        assertThat(national.value().phenotypes())
                .containsExactly(
                        new PhenotypeShare("ESBL", 1, 1, 1, null, null, null, true),
                        new PhenotypeShare("CRE", 0, 1, 1, null, null, null, true),
                        new PhenotypeShare("MRSA", 0, 0, 0, null, null, null, true));
        assertThat(esbl(point(national, "GPH")).resistant())
                .as("the lower result id, at GPH")
                .isEqualTo(1);
        assertThat(esbl(point(national, "NARH")).screened()).isZero();
        assertThat(metric(DIRECTOR, "amr.top_organisms", period, null, null)
                        .value()
                        .count())
                .isEqualTo(2);
    }

    /** The first isolate is the first within the selected range: an earlier one outside the range does not hide it. */
    @Test
    void deduplicationIsOverTheSelectedRangeOnly() {
        LocalDate d0 = nextWindow();
        UUID patient = patient();
        culture(at(d0.plusDays(1), 9), patient, "GPH", "BLOOD", null, "ORGANISM_ISOLATED", kp(true, "CRE"));
        culture(at(d0.plusDays(10), 9), patient, "GPH", "BLOOD", null, "ORGANISM_ISOLATED", kp(true));

        assertThat(cre(metric(MICRO_HEAD, "amr.priority_resistance", period(d0, 21), null, null)
                        .value()))
                .isEqualTo(new PhenotypeShare("CRE", 1, 1, 0, null, null, null, true));
        assertThat(cre(metric(MICRO_HEAD, "amr.priority_resistance", period(d0.plusDays(5), 16), null, null)
                        .value()))
                .isEqualTo(new PhenotypeShare("CRE", 0, 1, 0, null, null, null, true));
    }

    /** Thirty screened first isolates give a share with its Wilson interval; 29 give the flag. */
    @Test
    void thirtyScreenedFirstIsolatesGiveAShare() {
        LocalDate d0 = nextWindow();
        for (int i = 0; i < 29; i++) {
            culture(at(d0, 8), patient(), "GPH", "URINE", null, "ORGANISM_ISOLATED", ec(true, i < 9 ? "ESBL" : null));
        }
        String period = period(d0, 7);
        assertThat(esbl(metric(MICRO_HEAD, "amr.priority_resistance", period, null, null)
                        .value()))
                .isEqualTo(new PhenotypeShare("ESBL", 9, 29, 0, null, null, null, true));

        culture(at(d0.plusDays(1), 8), patient(), "GPH", "URINE", null, "ORGANISM_ISOLATED", ec(true));
        PhenotypeShare thirty = esbl(metric(MICRO_HEAD, "amr.priority_resistance", period, null, null)
                .value());

        assertThat(thirty.tooFewIsolates()).isFalse();
        assertThat(thirty.screened()).isEqualTo(30);
        assertThat(thirty.share()).isEqualTo(0.3);
        assertThat(thirty.lower()).isNotNull().isGreaterThan(0.0);
        assertThat(thirty.upper()).isNotNull().isLessThan(1.0);
    }

    /** Never cached (D29): a culture saved after a read shows on the next read. */
    @Test
    void figuresAreCurrentAfterASave() {
        LocalDate d0 = nextWindow();
        String period = period(d0, 7);
        culture(at(d0, 9), patient(), "GPH", "BLOOD", null, "NO_GROWTH");
        assertThat(metric(MICRO_HEAD, "amr.cultures", period, null, null)
                        .value()
                        .count())
                .isEqualTo(1);

        culture(at(d0, 10), patient(), "GPH", "BLOOD", null, "ORGANISM_ISOLATED", kp(true, "CRE"));

        assertThat(metric(MICRO_HEAD, "amr.cultures", period, null, null)
                        .value()
                        .count())
                .isEqualTo(2);
        assertThat(cre(metric(MICRO_HEAD, "amr.priority_resistance", period, null, null)
                                .value())
                        .resistant())
                .isEqualTo(1);
    }

    // ---- parameters ----

    @Test
    void parametersAreValidatedWithFixedMessages() {
        LocalDate d0 = nextWindow();
        String from = d0.toString();
        String to = d0.plusDays(6).toString();

        assertStatus(
                () -> as(MICRO_HEAD, () -> amr.metric("amr.unknown", MICRO_CODE, null, from, to, null, null)), 404);
        assertStatus(
                () -> as(
                        MICRO_HEAD,
                        () -> amr.metric("amr.contamination", MICRO_CODE, null, from, to, "specimen", null)),
                400);
        assertStatus(
                () -> as(MICRO_HEAD, () -> amr.metric("amr.cultures", MICRO_CODE, null, from, to, "region", null)),
                400);
        assertStatus(
                () -> as(MICRO_HEAD, () -> amr.metric("amr.cultures", MICRO_CODE, "7d", from, to, null, null)), 400);
        assertStatus(
                () -> as(MICRO_HEAD, () -> amr.metric("amr.cultures", MICRO_CODE, null, from, to, null, "ZZZZ")), 404);
        assertStatus(
                () -> as(MICRO_HEAD, () -> amr.metric("amr.cultures", MICRO_CODE, null, from, to, null, "no such")),
                404);
        assertStatus(
                () -> as(DIRECTOR, () -> amr.metric("amr.cultures", "haem-chem", null, from, to, null, null)), 404);
        assertThat(metric(MICRO_HEAD, "amr.cultures", period(d0, 7), null, "GPH")
                        .facility())
                .isEqualTo("GPH");
    }

    /** An inactive facility cannot be filtered on (404), but its figures stay in the national series. */
    @Test
    void anInactiveFacilityIsNotFound() {
        LocalDate d0 = nextWindow();
        culture(at(d0, 9), patient(), "MDRH", "BLOOD", null, "NO_GROWTH");
        String period = period(d0, 7);
        jdbc.sql("UPDATE facility SET active = false WHERE code = 'MDRH'").update();
        try {
            assertStatus(
                    () -> as(
                            MICRO_HEAD,
                            () -> amr.metric(
                                    "amr.cultures",
                                    MICRO_CODE,
                                    null,
                                    d0.toString(),
                                    d0.plusDays(6).toString(),
                                    null,
                                    "MDRH")),
                    404);
            assertThat(point(metric(MICRO_HEAD, "amr.cultures", period, "facility", null), "MDRH")
                            .value()
                            .count())
                    .isEqualTo(1);
        } finally {
            jdbc.sql("UPDATE facility SET active = true WHERE code = 'MDRH'").update();
        }
    }

    /**
     * The config module's isolate vocabulary: Microbiology's culture test with every stored form version, read from the
     * form's hints; nothing for a department without isolates or one the caller cannot see.
     */
    @Test
    void theOrganismGroupsComeFromTheCultureFormsVersions() {
        List<IsolateTest> tests = as(MICRO_HEAD, () -> vocabularies.forDepartment(MICRO));
        UUID current = jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                .param("id", testId(MICRO, "culture"))
                .query(UUID.class)
                .single();

        assertThat(tests).singleElement().satisfies(test -> {
            assertThat(test.testCode()).isEqualTo("culture");
            assertThat(test.versions()).containsKey(current);
            assertThat(test.versions().get(current).eligible("KLEBSIELLA_PNEUMONIAE", "CRE"))
                    .isTrue();
            assertThat(test.versions().get(current).eligible("COAG_NEG_STAPHYLOCOCCI", "MRSA"))
                    .isFalse();
        });
        assertThat(as(DIRECTOR, () -> vocabularies.forDepartment(HAEM_CHEM))).isEmpty();
        assertThat(as(ADMIN, () -> vocabularies.forDepartment(MICRO)))
                .as("the Admin's scope does not cover Microbiology")
                .isEmpty();
        assertThat(as(HAEM_CHEM_HEAD, () -> vocabularies.forDepartment(MICRO))).isEmpty();
    }

    // ---- isolation ----

    /**
     * The Admin (its all-departments grant does not cover the restricted Microbiology department, S3b.1) gets 403 and
     * every other department's users 404, before any AMR query; the Director and Microbiology's users are served.
     */
    @Test
    void theAdminAndOtherDepartmentsAreRefusedBeforeAnyQuery() {
        LocalDate d0 = nextWindow();
        culture(at(d0, 9), patient(), "GPH", "BLOOD", null, "ORGANISM_ISOLATED", kp(true, "CRE"));
        String from = d0.toString();
        String to = d0.plusDays(6).toString();

        for (AmrMetric metric : AmrMetric.values()) {
            Throwable admin = catchThrowable(
                    () -> as(ADMIN, () -> amr.metric(metric.metricName(), MICRO_CODE, null, from, to, null, null)));
            assertThat(admin).as("%s, Admin", metric).isInstanceOf(AccessDeniedException.class);
            for (String user : List.of(HAEM_CHEM_HEAD, HAEM_CHEM_ENTRY, SEROLOGY_HEAD, SEROLOGY_ENTRY)) {
                assertStatus(
                        () -> as(user, () -> amr.metric(metric.metricName(), MICRO_CODE, null, from, to, null, null)),
                        404);
            }
        }
        verifyNoInteractions(amrMetricsJdbc);

        String period = period(d0, 7);
        for (String user : List.of(DIRECTOR, MICRO_HEAD, MICRO_ENTRY)) {
            assertThat(cre(metric(user, "amr.priority_resistance", period, null, null)
                                    .value())
                            .resistant())
                    .as(user)
                    .isEqualTo(1);
        }
    }

    /** The SQL itself: the Admin's explicit allowed list leaves Microbiology out and the AMR SQL refuses it. */
    @Test
    void theAmrSqlBindsTheExplicitAllowedListAndRefusesTheAdmin() {
        LocalDate d0 = nextWindow();
        culture(at(d0, 9), patient(), "GPH", "BLOOD", null, "ORGANISM_ISOLATED", kp(true, "CRE"));
        TransactionTemplate snapshot = new TransactionTemplate(transactionManager);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        List<UUID> tests = List.of(testId(MICRO, "culture"));
        Instant from = at(d0, 0);
        Instant to = at(d0.plusDays(7), 0);

        within(ADMIN, snapshot, () -> {
            assertThat(Set.of(ResultMetricsJdbc.allowed(jdbc, AccessContextHolder.require())))
                    .doesNotContain(MICRO)
                    .contains(HAEM_CHEM, SEROLOGY);
            assertThatThrownBy(() -> amrMetricsJdbc.cultures(MICRO, tests, from, to, null))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> amrMetricsJdbc.firstIsolates(MICRO, tests, from, to, null))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> amrMetricsJdbc.organismIsolates(MICRO, tests, from, to, null))
                    .isInstanceOf(AccessDeniedException.class);
        });
        within(HAEM_CHEM_HEAD, snapshot, () -> {
            assertThatThrownBy(() -> amrMetricsJdbc.cultures(MICRO, tests, from, to, null))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> amrMetricsJdbc.organismIsolates(MICRO, tests, from, to, null))
                    .isInstanceOf(AccessDeniedException.class);
        });
        within(DIRECTOR, snapshot, () -> {
            assertThat(amrMetricsJdbc.cultures(MICRO, tests, from, to, null))
                    .singleElement()
                    .satisfies(row -> assertThat(row.n()).isEqualTo(1));
            assertThat(amrMetricsJdbc.cultures(HAEM_CHEM, tests, from, to, null))
                    .as("Microbiology's culture test named under Haem/Chem adds nothing")
                    .isEmpty();
            assertThat(amrMetricsJdbc.organismIsolates(MICRO, tests, from, to, null))
                    .singleElement()
                    .satisfies(row -> assertThat(row.firstOverall()).isEqualTo(1));
            assertThat(amrMetricsJdbc.organismIsolates(HAEM_CHEM, tests, from, to, null))
                    .as("Microbiology's culture test named under Haem/Chem adds nothing to amr.organisms")
                    .isEmpty();
        });
    }

    /** One snapshot: the SQL refuses to run outside a transaction or in one weaker than REPEATABLE READ. */
    @Test
    void theAmrSqlRunsOnlyInARepeatableReadSnapshot() {
        LocalDate d0 = nextWindow();
        TransactionTemplate readCommitted = new TransactionTemplate(transactionManager);
        readCommitted.setReadOnly(true);
        List<UUID> tests = List.of(testId(MICRO, "culture"));
        Instant from = at(d0, 0);
        Instant to = at(d0.plusDays(7), 0);

        within(
                DIRECTOR,
                readCommitted,
                () -> assertThatThrownBy(() -> amrMetricsJdbc.firstIsolates(MICRO, tests, from, to, null))
                        .isInstanceOf(IllegalStateException.class));
        within(
                DIRECTOR,
                readCommitted,
                () -> assertThatThrownBy(() -> amrMetricsJdbc.organismIsolates(MICRO, tests, from, to, null))
                        .isInstanceOf(IllegalStateException.class));
        as(DIRECTOR, () -> {
            assertThatThrownBy(() -> amrMetricsJdbc.cultures(MICRO, tests, from, to, null))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> amrMetricsJdbc.organismIsolates(MICRO, tests, from, to, null))
                    .isInstanceOf(IllegalStateException.class);
            return null;
        });
    }

    /** Aggregates only: no patient code or accession number anywhere in a response. */
    @Test
    void responsesCarryNoPatientIdentifiers() {
        LocalDate d0 = nextWindow();
        String patientCode = patientCode();
        String accession = accessionNo();
        UUID patient = patient(patientCode);
        UUID result = culture(
                UUID.randomUUID(),
                accession,
                null,
                at(d0, 9),
                patient,
                "GPH",
                "BLOOD",
                null,
                "ORGANISM_ISOLATED",
                kp(true, "CRE"));
        UUID sample = jdbc.sql("SELECT sample_id FROM result WHERE id = :id")
                .param("id", result)
                .query(UUID.class)
                .single();
        UUID formSchema = jdbc.sql("SELECT form_schema_id FROM result WHERE id = :id")
                .param("id", result)
                .query(UUID.class)
                .single();
        List<String> isolateIds = jdbc.sql("SELECT CAST(id AS text) FROM result_isolate WHERE result_id = :id")
                .param("id", result)
                .query(String.class)
                .list();
        String period = period(d0, 7);

        int scanned = 0;
        for (String user : List.of(DIRECTOR, MICRO_HEAD, MICRO_ENTRY)) {
            for (String facility : Arrays.asList(null, "GPH")) {
                for (AmrMetric metric : AmrMetric.values()) {
                    List<String> groupings = new ArrayList<>();
                    groupings.add(null);
                    metric.groupings().forEach(grouping -> groupings.add(grouping.code()));
                    for (String grouping : groupings) {
                        AmrMetricResponse response = metric(user, metric.metricName(), period, grouping, facility);
                        String text = JSON.writeValueAsString(response);
                        assertThat(text)
                                .as("%s %s by %s for %s", user, metric, grouping, facility)
                                .doesNotContain(patientCode)
                                .doesNotContain(accession)
                                .doesNotContain(patient.toString())
                                .doesNotContain(result.toString())
                                .doesNotContain(sample.toString())
                                .doesNotContain(formSchema.toString());
                        isolateIds.forEach(id -> assertThat(text).doesNotContain(id));
                        scanned++;
                    }
                }
            }
        }
        assertThat(scanned)
                .as("every metric, grouping, facility filter and user")
                .isEqualTo(3 * 2 * 16);
        assertThat(metric(MICRO_ENTRY, "amr.priority_resistance", period, null, "GPH")
                        .value()
                        .phenotypes())
                .as("the scan covered the fixture's figures")
                .anySatisfy(share -> assertThat(share.resistant()).isEqualTo(1));
    }

    // ---- stored form versions ----

    /**
     * Each isolate is judged by the form version its culture was entered on, end to end (Codex S3b.7 round 1): a later
     * culture form version (stored for this test only, with eligibility changed: Klebsiella pneumoniae regrouped out of
     * the Enterobacterales, coagulase-negative staphylococci regrouped as S. aureus) next to the published one. The
     * counts are the same on the first request (the new version's vocabulary not yet parsed) and on later ones (cached).
     *
     * <ul>
     *   <li>current version: Klebsiella with ESBL (counts for ESBL and CRE), coagulase-negative staphylococci with a
     *       complete screen (no phenotype applies);
     *   <li>later version: Klebsiella with a complete screen (no phenotype applies there), coagulase-negative
     *       staphylococci with MRSA (counts for MRSA there).
     * </ul>
     *
     * The later version and the cultures stored on it are removed afterwards, whatever the outcome: every class of
     * {@link MetricsApiSupport} shares this database, and {@code amr.antibiogram} takes its panels from the newest
     * stored culture form version, so a later version left behind would regroup Klebsiella pneumoniae for every class
     * that runs after this one ({@code AmrAntibiogramIT}). The removal is one transaction (all of it or none), and a
     * failure of the removal never hides a failure of the test body ({@link #runThenCleanUp}). The test then checks
     * that the newest stored version is again the one it started from.
     */
    @Test
    void eachIsolateIsJudgedByItsOwnStoredFormVersionColdAndWarm() throws Exception {
        LocalDate d0 = nextWindow();
        UUID test = testId(MICRO, "culture");
        UUID current = jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                .param("id", test)
                .query(UUID.class)
                .single();
        assertThat(newestCultureVersion(test))
                .as("the newest stored version before the test")
                .isEqualTo(current);
        UUID later = laterCultureVersion(test, current);
        runThenCleanUp(() -> judgedByOwnVersion(d0, current, later), () -> removeCultureVersion(later));
        assertThat(newestCultureVersion(test))
                .as("the newest stored culture form version is again the one the test started from")
                .isEqualTo(current);
        assertThat(jdbc.sql("SELECT count(*) FROM result WHERE form_schema_id = :later")
                        .param("later", later)
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(as(MICRO_HEAD, () -> vocabularies.forDepartment(MICRO)))
                .singleElement()
                .satisfies(isolates ->
                        assertThat(isolates.versions()).containsKey(current).doesNotContainKey(later));
    }

    /** The body of {@link #eachIsolateIsJudgedByItsOwnStoredFormVersionColdAndWarm}, with the later version stored. */
    private void judgedByOwnVersion(LocalDate d0, UUID current, UUID later) {
        cultureOnVersion(current, at(d0, 9), patient(), "GPH", "BLOOD", "ORGANISM_ISOLATED", kp(true, "ESBL"));
        cultureOnVersion(
                current,
                at(d0, 10),
                patient(),
                "GPH",
                "BLOOD",
                "ORGANISM_ISOLATED",
                isolate("COAG_NEG_STAPHYLOCOCCI", true));
        cultureOnVersion(later, at(d0, 11), patient(), "NARH", "URINE", "ORGANISM_ISOLATED", kp(true));
        cultureOnVersion(
                later,
                at(d0, 12),
                patient(),
                "NARH",
                "BLOOD",
                "ORGANISM_ISOLATED",
                isolate("COAG_NEG_STAPHYLOCOCCI", true, "MRSA"));
        String period = period(d0, 7);
        List<PhenotypeShare> expected = List.of(
                new PhenotypeShare("ESBL", 1, 1, 0, null, null, null, true),
                new PhenotypeShare("CRE", 0, 1, 0, null, null, null, true),
                new PhenotypeShare("MRSA", 1, 1, 0, null, null, null, true));

        for (String round : List.of("cold", "warm", "warm again")) {
            AmrMetricResponse national = metric(MICRO_HEAD, "amr.priority_resistance", period, "facility", null);
            assertThat(national.value().phenotypes()).as(round).containsExactlyElementsOf(expected);
            assertThat(point(national, "GPH").value().phenotypes())
                    .as("%s: the current version's isolates", round)
                    .containsExactly(
                            new PhenotypeShare("ESBL", 1, 1, 0, null, null, null, true),
                            new PhenotypeShare("CRE", 0, 1, 0, null, null, null, true),
                            new PhenotypeShare("MRSA", 0, 0, 0, null, null, null, true));
            assertThat(point(national, "NARH").value().phenotypes())
                    .as("%s: the later version's isolates", round)
                    .containsExactly(
                            new PhenotypeShare("ESBL", 0, 0, 0, null, null, null, true),
                            new PhenotypeShare("CRE", 0, 0, 0, null, null, null, true),
                            new PhenotypeShare("MRSA", 1, 1, 0, null, null, null, true));
            assertThat(metric(DIRECTOR, "amr.priority_resistance", period, null, "NARH")
                            .value()
                            .phenotypes())
                    .as("%s: the Director, NARH only", round)
                    .containsExactly(
                            new PhenotypeShare("ESBL", 0, 0, 0, null, null, null, true),
                            new PhenotypeShare("CRE", 0, 0, 0, null, null, null, true),
                            new PhenotypeShare("MRSA", 1, 1, 0, null, null, null, true));
        }
        assertThat(as(MICRO_HEAD, () -> vocabularies.forDepartment(MICRO)))
                .singleElement()
                .satisfies(isolates -> {
                    assertThat(isolates.versions()).containsKeys(current, later);
                    assertThat(isolates.versions().get(current).eligible("KLEBSIELLA_PNEUMONIAE", "ESBL"))
                            .isTrue();
                    assertThat(isolates.versions().get(later).eligible("KLEBSIELLA_PNEUMONIAE", "ESBL"))
                            .isFalse();
                    assertThat(isolates.versions().get(later).eligible("COAG_NEG_STAPHYLOCOCCI", "MRSA"))
                            .isTrue();
                });
    }

    /**
     * Stores a later version of the culture form (test only, and never the test's current version): the current schema
     * with Klebsiella pneumoniae in group OTHER and coagulase-negative staphylococci in group S_AUREUS. Returns its id.
     * The database is shared by every class of {@link MetricsApiSupport}, so the caller removes it again
     * ({@link #removeCultureVersion}).
     */
    private UUID laterCultureVersion(UUID test, UUID current) {
        String schemaText = jdbc.sql("SELECT CAST(schema AS text) FROM form_schema WHERE id = :id")
                .param("id", current)
                .query(String.class)
                .single();
        ObjectNode schema = (ObjectNode) JSON.readTree(schemaText);
        ObjectNode groups = (ObjectNode) schema.at("/properties/isolates/items/properties/organism/x-enum-groups");
        groups.put("KLEBSIELLA_PNEUMONIAE", "OTHER");
        groups.put("COAG_NEG_STAPHYLOCOCCI", "S_AUREUS");
        int version = jdbc.sql("SELECT max(version) + 1 FROM form_schema WHERE test_definition_id = :test")
                .param("test", test)
                .query(Integer.class)
                .single();
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO form_schema
                            (id, department_id, test_definition_id, version, schema, ui, checksum, created_at)
                        SELECT :id, department_id, test_definition_id, :version, CAST(:schema AS jsonb), ui,
                               :checksum, now()
                          FROM form_schema WHERE id = :current
                        """)
                .param("id", id)
                .param("version", version)
                .param("schema", JSON.writeValueAsString(schema))
                .param("checksum", "d".repeat(64))
                .param("current", current)
                .update();
        return id;
    }

    /**
     * Removes a culture form version stored by {@link #laterCultureVersion} and what was stored on it, in foreign-key
     * order: the susceptibility results and isolates of its cultures, the cultures, their samples, then the version.
     * The caller runs it in one transaction ({@link #runThenCleanUp}).
     */
    private void removeCultureVersion(UUID formSchema) {
        List<UUID> samples = jdbc.sql("SELECT sample_id FROM result WHERE form_schema_id = :schema")
                .param("schema", formSchema)
                .query(UUID.class)
                .list();
        // Stage 7, M7.3: the letters of both tables first (LetterRows), with this context's client.
        LetterRows.deleteForIsolates(
                jdbc,
                jdbc.sql("""
                                SELECT i.id FROM result_isolate i JOIN result r ON r.id = i.result_id
                                 WHERE r.form_schema_id = :schema
                                """).param("schema", formSchema).query(UUID.class).list());
        jdbc.sql("""
                        DELETE FROM result_isolate WHERE result_id IN
                            (SELECT id FROM result WHERE form_schema_id = :schema)
                        """).param("schema", formSchema).update();
        jdbc.sql("DELETE FROM result WHERE form_schema_id = :schema")
                .param("schema", formSchema)
                .update();
        if (!samples.isEmpty()) {
            jdbc.sql("DELETE FROM sample WHERE id IN (:samples)")
                    .param("samples", samples)
                    .update();
        }
        jdbc.sql("DELETE FROM form_schema WHERE id = :schema")
                .param("schema", formSchema)
                .update();
    }

    /** The id of the newest stored version of the culture form ({@code amr.antibiogram} takes its panels from it). */
    private UUID newestCultureVersion(UUID test) {
        return jdbc.sql("""
                        SELECT id FROM form_schema WHERE test_definition_id = :test
                         ORDER BY version DESC LIMIT 1
                        """).param("test", test).query(UUID.class).single();
    }

    // ---- fixtures ----

    /** An isolate of a fixture culture. */
    record Isolate(String organism, boolean screenComplete, List<String> phenotypes) {}

    static Isolate isolate(String organism, boolean screenComplete, String... phenotypes) {
        List<String> values = new ArrayList<>();
        for (String phenotype : phenotypes) {
            if (phenotype != null) {
                values.add(phenotype);
            }
        }
        return new Isolate(organism, screenComplete, values);
    }

    static Isolate kp(boolean screenComplete, String... phenotypes) {
        return isolate("KLEBSIELLA_PNEUMONIAE", screenComplete, phenotypes);
    }

    static Isolate ec(boolean screenComplete, String... phenotypes) {
        return isolate("ESCHERICHIA_COLI", screenComplete, phenotypes);
    }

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

    private UUID culture(
            Instant receivedAt,
            UUID patient,
            String facility,
            String specimen,
            String specimenOther,
            String category,
            Isolate... isolates) {
        return culture(UUID.randomUUID(), receivedAt, patient, facility, specimen, specimenOther, category, isolates);
    }

    private UUID culture(
            UUID resultId,
            Instant receivedAt,
            UUID patient,
            String facility,
            String specimen,
            String specimenOther,
            String category,
            Isolate... isolates) {
        return culture(
                resultId,
                accessionNo(),
                null,
                receivedAt,
                patient,
                facility,
                specimen,
                specimenOther,
                category,
                isolates);
    }

    /** A culture entered on the form version {@code formSchema} (not necessarily the current one). */
    private UUID cultureOnVersion(
            UUID formSchema,
            Instant receivedAt,
            UUID patient,
            String facility,
            String specimen,
            String category,
            Isolate... isolates) {
        return culture(
                UUID.randomUUID(),
                accessionNo(),
                formSchema,
                receivedAt,
                patient,
                facility,
                specimen,
                null,
                category,
                isolates);
    }

    /**
     * A Microbiology sample and its culture result (with its isolates), as result entry stores them (S3b.4), on form
     * version {@code formSchema} (null: the current one).
     */
    private UUID culture(
            UUID resultId,
            String accession,
            UUID formSchema,
            Instant receivedAt,
            UUID patient,
            String facility,
            String specimen,
            String specimenOther,
            String category,
            Isolate... isolates) {
        UUID test = testId(MICRO, "culture");
        UUID schema = formSchema != null
                ? formSchema
                : jdbc.sql("SELECT current_form_schema_id FROM test_definition WHERE id = :id")
                        .param("id", test)
                        .query(UUID.class)
                        .single();
        UUID facilityId = jdbc.sql("SELECT id FROM facility WHERE code = :code")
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
        if (specimenOther != null) {
            attributes.put("specimen_other", specimenOther);
        }
        attributes.put("category", category);
        if (isolates.length > 0) {
            ArrayNode entries = attributes.putArray("isolates");
            for (Isolate isolate : isolates) {
                ObjectNode entry = entries.addObject();
                entry.put("organism", isolate.organism());
                entry.put("screen_complete", isolate.screenComplete());
                if (isolate.screenComplete()) {
                    ArrayNode phenotypes = entry.putArray("phenotypes");
                    isolate.phenotypes().forEach(phenotypes::add);
                }
            }
        }
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, interpretation, attributes, status, entered_by, entered_at,
                                            released_at)
                        VALUES (:id, :sample, :department, :test, :schema, :receivedAt, :category,
                                CAST(:attributes AS jsonb), 'ENTERED', :enteredBy, :receivedAt, :receivedAt)
                        """)
                .param("id", resultId)
                .param("sample", sample)
                .param("department", MICRO)
                .param("test", test)
                .param("schema", schema)
                .param("receivedAt", received)
                .param("category", category)
                .param("attributes", JSON.writeValueAsString(attributes))
                .param("enteredBy", userId(MICRO_ENTRY))
                .update();
        for (int i = 0; i < isolates.length; i++) {
            jdbc.sql("""
                            INSERT INTO result_isolate (id, result_id, department_id, position, organism_code,
                                                        screen_complete, phenotypes)
                            VALUES (:id, :result, :department, CAST(:position AS smallint), :organism, :screen,
                                    CAST(:phenotypes AS text[]))
                            """)
                    .param("id", UUID.randomUUID())
                    .param("result", resultId)
                    .param("department", MICRO)
                    .param("position", i + 1)
                    .param("organism", isolates[i].organism())
                    .param("screen", isolates[i].screenComplete())
                    .param("phenotypes", isolates[i].phenotypes().toArray(String[]::new))
                    .update();
        }
        return resultId;
    }

    /** {@code hour}:{@code minute} on {@code day} in Guyana. */
    private static Instant guyana(LocalDate day, int hour, int minute) {
        return day.atTime(hour, minute).atZone(GUYANA).toInstant();
    }

    // ---- reading ----

    /** The metric with a custom {@code from=..&to=..} period, as {@code username}. */
    private AmrMetricResponse metric(String username, String metric, String period, String groupBy, String facility) {
        Map<String, String> parameters = new LinkedHashMap<>();
        for (String pair : period.split("&")) {
            String[] parts = pair.split("=", 2);
            parameters.put(parts[0], parts[1]);
        }
        return as(
                username,
                () -> amr.metric(
                        metric, MICRO_CODE, null, parameters.get("from"), parameters.get("to"), groupBy, facility));
    }

    private void within(String username, TransactionTemplate transaction, Runnable work) {
        as(username, () -> {
            transaction.executeWithoutResult(status -> work.run());
            return null;
        });
    }

    private static AmrPoint point(AmrMetricResponse response, String key) {
        return response.series().stream()
                .filter(point -> point.key().equals(key))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no point " + key));
    }

    private static PhenotypeShare esbl(AmrPoint point) {
        return esbl(point.value());
    }

    private static PhenotypeShare esbl(AmrMetricResponse.AmrValue value) {
        return share(value, "ESBL");
    }

    private static PhenotypeShare cre(AmrPoint point) {
        return cre(point.value());
    }

    private static PhenotypeShare cre(AmrMetricResponse.AmrValue value) {
        return share(value, "CRE");
    }

    private static PhenotypeShare share(AmrMetricResponse.AmrValue value, String phenotype) {
        return value.phenotypes().stream()
                .filter(share -> share.phenotype().equals(phenotype))
                .findFirst()
                .orElseThrow();
    }

    private static List<String> organisms(AmrMetricResponse response) {
        return response.series().stream()
                .map(point -> point.key() + "=" + point.value().count())
                .toList();
    }

    private static void assertSumsToNational(AmrMetricResponse series, AmrMetricResponse national) {
        for (PhenotypeShare total : national.value().phenotypes()) {
            long resistant = 0;
            long screened = 0;
            long notScreened = 0;
            for (AmrPoint point : series.series()) {
                PhenotypeShare share = share(point.value(), total.phenotype());
                resistant += share.resistant();
                screened += share.screened();
                notScreened += share.notScreened();
            }
            assertThat(List.of(resistant, screened, notScreened))
                    .as("%s by %s sums to the national figure", total.phenotype(), series.groupBy())
                    .containsExactly(total.resistant(), total.screened(), total.notScreened());
        }
    }

    private static void assertCounts(Rate rate, long numerator, long denominator) {
        assertThat(rate.numerator()).isEqualTo(numerator);
        assertThat(rate.denominator()).isEqualTo(denominator);
    }

    private static void assertStatus(Runnable call, int status) {
        Throwable thrown = catchThrowable(call::run);
        assertThat(thrown).isInstanceOf(ErrorResponseException.class);
        assertThat(((ErrorResponseException) thrown).getStatusCode().value()).isEqualTo(status);
    }
}
