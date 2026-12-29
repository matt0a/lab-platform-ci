package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrAntibiogramResponse.AmrAntibiogramAntibiotic;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrAntibiogramResponse.AmrAntibiogramCell;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrAntibiogramResponse.AmrAntibiogramLabelPart;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrAntibiogramResponse.AmrAntibiogramPanel;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrAntibiogramResponse.AmrAntibiogramRow;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.AntibiogramRow;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.Bucket;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.CultureRow;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.IsolateRow;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.OrganismIsolateRow;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricResponse.AmrPoint;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricResponse.AmrValue;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricResponse.CategoryCount;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricResponse.PhenotypeShare;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrOrganismsResponse.OrganismCounts;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrOrganismsResponse.OrganismMonth;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrOrganismsResponse.SpecimenCounts;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrOrganismsResponse.TopFive;
import gy.gov.moh.nphrl.labplatform.analytics.internal.MetricResponse.Rate;
import gy.gov.moh.nphrl.labplatform.config.Antibiotics;
import gy.gov.moh.nphrl.labplatform.config.Antibiotics.Antibiotic;
import gy.gov.moh.nphrl.labplatform.config.Facilities.Facility;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.AntibioticPanels;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.LabelRun;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Organism;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Panel;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Vocabulary;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The AMR figures of plan S3b.7 (tests first), on hand-checked aggregated rows, without a database: every culture
 * category, positivity and blood-culture contamination with their Wilson intervals (vectors P1, P2, P4, P8 and P9 of
 * the {@code lab-qc-statistics} test vectors), zero denominators, priority-resistance shares with ineligible organisms,
 * incomplete screens and empty phenotype sets, eligibility per form version, the fewer-than-30 rule, specimen groups,
 * and series whose month and facility figures sum to the national ones. The deduplication itself is SQL, proven in
 * {@code AmrMetricsIT}.
 */
class AmrFiguresTest {

    private static final double EPS = 1e-6;

    private static final UUID V1 = UUID.fromString("01900000-0000-7000-8000-00000000a001");
    private static final UUID V2 = UUID.fromString("01900000-0000-7000-8000-00000000a002");

    /**
     * A small organism list (illustrative): Klebsiella and E. coli are Enterobacterales, S. aureus is S_AUREUS,
     * coagulase-negative staphylococci are OTHER. In version 2 the made-up organism {@code TEST_ORGANISM} moves from
     * OTHER to ENTEROBACTERALES, to prove eligibility is read from each result's own version.
     */
    private static final Map<String, Set<String>> ELIGIBLE = Map.of(
            "ESBL", Set.of("ENTEROBACTERALES"),
            "CRE", Set.of("ENTEROBACTERALES"),
            "MBL", Set.of("ENTEROBACTERALES", "P_AERUGINOSA", "A_BAUMANNII"),
            "MRSA", Set.of("S_AUREUS"),
            "VRE", Set.of("E_FAECALIS_FAECIUM"),
            "ICR", Set.of("S_AUREUS"));

    private static final Map<UUID, Vocabulary> VOCABULARIES = Map.of(
            V1,
            new Vocabulary(
                    V1,
                    1,
                    List.of(
                            new Organism("KLEBSIELLA_PNEUMONIAE", "Klebsiella pneumoniae", "ENTEROBACTERALES"),
                            new Organism("ESCHERICHIA_COLI", "Escherichia coli", "ENTEROBACTERALES"),
                            new Organism("STAPHYLOCOCCUS_AUREUS", "Staphylococcus aureus", "S_AUREUS"),
                            new Organism("COAG_NEG_STAPHYLOCOCCI", "Coagulase-negative staphylococci", "OTHER"),
                            new Organism("TEST_ORGANISM", "Test organism (old name)", "OTHER")),
                    ELIGIBLE,
                    AntibioticPanels.NONE),
            V2,
            new Vocabulary(
                    V2,
                    2,
                    List.of(
                            new Organism("KLEBSIELLA_PNEUMONIAE", "Klebsiella pneumoniae", "ENTEROBACTERALES"),
                            new Organism("TEST_ORGANISM", "Test organism", "ENTEROBACTERALES")),
                    ELIGIBLE,
                    AntibioticPanels.NONE));

    // ---- cultures, positivity, contamination ----

    /**
     * Twelve cultures, every category: blood NO_GROWTH 1, CONTAMINATED 1, ORGANISM_ISOLATED 2, REJECTED 1; urine
     * NO_GROWTH 1, NO_SIGNIFICANT_GROWTH 1, ORGANISM_ISOLATED 2, REJECTED 1; other MIXED_GROWTH 1, ORGANISM_ISOLATED 1.
     */
    private static final List<CultureRow> TWELVE = List.of(
            culture("2001-01", "GPH", "BLOOD", "NO_GROWTH", 1),
            culture("2001-01", "GPH", "BLOOD", "CONTAMINATED", 1),
            culture("2001-01", "NARH", "BLOOD", "ORGANISM_ISOLATED", 2),
            culture("2001-02", "GPH", "BLOOD", "REJECTED", 1),
            culture("2001-02", "NARH", "URINE", "NO_GROWTH", 1),
            culture("2001-02", "NARH", "URINE", "NO_SIGNIFICANT_GROWTH", 1),
            culture("2001-02", "GPH", "URINE", "ORGANISM_ISOLATED", 2),
            culture("2001-01", null, "URINE", "REJECTED", 1),
            culture("2001-02", "NARH", "OTHER", "MIXED_GROWTH", 1),
            culture("2001-01", "GPH", "OTHER", "ORGANISM_ISOLATED", 1));

    @Test
    void culturesCountEveryCategoryRejectedIncludedInThePlansOrder() {
        AmrValue value = AmrFigures.cultures(TWELVE);

        assertThat(value.count()).isEqualTo(12);
        assertThat(value.categories())
                .containsExactly(
                        new CategoryCount("NO_GROWTH", 2),
                        new CategoryCount("NO_SIGNIFICANT_GROWTH", 1),
                        new CategoryCount("MIXED_GROWTH", 1),
                        new CategoryCount("CONTAMINATED", 1),
                        new CategoryCount("ORGANISM_ISOLATED", 5),
                        new CategoryCount("REJECTED", 2));
        assertThat(value.rate()).isNull();
        assertThat(value.phenotypes()).isNull();
        assertThat(AmrFigures.cultures(List.of()).count()).isZero();
        assertThat(AmrFigures.cultures(List.of()).categories())
                .as("every category is listed, with zeros")
                .hasSize(6)
                .allSatisfy(count -> assertThat(count.count()).isZero());
    }

    /** 5 organisms isolated out of 10 performed cultures (12 minus 2 rejected): vector P1. */
    @Test
    void positivityIsOrganismIsolatedOutOfPerformedCultures() {
        Rate rate = AmrFigures.positivity(TWELVE).rate();

        assertRate(rate, 5, 10, 0.5, 0.236590, 0.763410, true);
    }

    /** Blood: 1 contaminated out of 4 performed (5 blood cultures, 1 rejected). Wilson by hand below. */
    @Test
    void contaminationIsContaminatedOutOfPerformedBloodCultures() {
        Rate rate = AmrFigures.contamination(TWELVE).rate();

        // p = 0.25, n = 4, z² = 3.8416: denominator 1.9604; centre (0.25 + 0.4802) / 1.9604 = 0.372475;
        // half-width 1.96 · √(0.046875 + 0.060025) / 1.9604 = 1.96 · 0.326956 / 1.9604 = 0.326889;
        // so 0.045586 to 0.699364.
        assertRate(rate, 1, 4, 0.25, 0.045586, 0.699364, true);
    }

    @Test
    void zeroDenominatorsGiveNoRateNeverZero() {
        List<CultureRow> rejectedOnly = List.of(culture("2001-01", "GPH", "BLOOD", "REJECTED", 3));
        List<CultureRow> urineOnly = List.of(culture("2001-01", "GPH", "URINE", "CONTAMINATED", 2));

        assertRate(AmrFigures.positivity(List.of()).rate(), 0, 0, null, null, null, false);
        assertRate(AmrFigures.positivity(rejectedOnly).rate(), 0, 0, null, null, null, false);
        assertRate(AmrFigures.contamination(rejectedOnly).rate(), 0, 0, null, null, null, false);
        assertRate(AmrFigures.contamination(urineOnly).rate(), 0, 0, null, null, null, false);
        assertThat(AmrFigures.positivity(urineOnly).rate().denominator())
                .as("a contaminated urine culture was performed")
                .isEqualTo(2);
        assertRate(AmrFigures.positivity(urineOnly).rate(), 0, 2, 0.0, 0.0, 0.657628, true);
        assertRate(
                AmrFigures.positivity(List.of(culture("2001-01", "GPH", "BLOOD", "NO_GROWTH", 10)))
                        .rate(),
                0,
                10,
                0.0,
                0.0,
                0.277540,
                true);
    }

    // ---- priority resistance ----

    /**
     * Screened first isolates of eligible organisms: ESBL 1 of 3 Enterobacterales (one with an empty phenotype set),
     * 2 not screened; CRE 0 of 3; MRSA 1 of 1 S. aureus, 1 not screened. Coagulase-negative staphylococci (OTHER) count
     * nowhere, screened or not. All below 30: the flag, not a share; the counts are kept.
     */
    @Test
    void priorityResistanceCountsScreenedEligibleFirstIsolatesAndNotScreenedApart() {
        List<IsolateRow> rows = List.of(
                isolate(V1, "KLEBSIELLA_PNEUMONIAE", true, Set.of("ESBL"), 1),
                isolate(V1, "KLEBSIELLA_PNEUMONIAE", true, Set.of(), 1),
                isolate(V1, "ESCHERICHIA_COLI", true, Set.of("MBL"), 1),
                isolate(V1, "ESCHERICHIA_COLI", false, Set.of(), 2),
                isolate(V1, "STAPHYLOCOCCUS_AUREUS", true, Set.of("MRSA", "ICR"), 1),
                isolate(V1, "STAPHYLOCOCCUS_AUREUS", false, Set.of(), 1),
                isolate(V1, "COAG_NEG_STAPHYLOCOCCI", true, Set.of(), 4),
                isolate(V1, "COAG_NEG_STAPHYLOCOCCI", false, Set.of(), 2));

        List<PhenotypeShare> shares =
                AmrFigures.priorityResistance(rows, VOCABULARIES).phenotypes();

        assertThat(shares)
                .containsExactly(
                        new PhenotypeShare("ESBL", 1, 3, 2, null, null, null, true),
                        new PhenotypeShare("CRE", 0, 3, 2, null, null, null, true),
                        new PhenotypeShare("MRSA", 1, 1, 1, null, null, null, true));
    }

    @Test
    void noScreenedIsolatesIsTooFewIsolatesWithZeroCounts() {
        assertThat(AmrFigures.priorityResistance(List.of(), VOCABULARIES).phenotypes())
                .containsExactly(
                        new PhenotypeShare("ESBL", 0, 0, 0, null, null, null, true),
                        new PhenotypeShare("CRE", 0, 0, 0, null, null, null, true),
                        new PhenotypeShare("MRSA", 0, 0, 0, null, null, null, true));
        assertThat(AmrFigures.priorityResistance(
                                List.of(isolate(V1, "KLEBSIELLA_PNEUMONIAE", false, Set.of(), 7)), VOCABULARIES)
                        .phenotypes()
                        .getFirst())
                .as("only unscreened isolates: no denominator, 7 not screened")
                .isEqualTo(new PhenotypeShare("ESBL", 0, 0, 7, null, null, null, true));
    }

    /** The fewer-than-30 rule: 29 screened is the flag, 30 a share; 12 of 40 is vector P8. */
    @Test
    void aShareNeedsAtLeastThirtyScreenedIsolates() {
        PhenotypeShare twentyNine = esbl(List.of(
                isolate(V1, "KLEBSIELLA_PNEUMONIAE", true, Set.of("ESBL"), 9),
                isolate(V1, "KLEBSIELLA_PNEUMONIAE", true, Set.of(), 20)));
        PhenotypeShare thirty = esbl(List.of(
                isolate(V1, "KLEBSIELLA_PNEUMONIAE", true, Set.of("ESBL"), 9),
                isolate(V1, "ESCHERICHIA_COLI", true, Set.of(), 21)));
        PhenotypeShare forty = esbl(List.of(
                isolate(V1, "KLEBSIELLA_PNEUMONIAE", true, Set.of("ESBL", "CRE"), 12),
                isolate(V1, "ESCHERICHIA_COLI", true, Set.of(), 28)));

        assertThat(twentyNine.tooFewIsolates()).isTrue();
        assertThat(twentyNine.share()).isNull();
        assertThat(twentyNine.screened()).isEqualTo(29);
        assertThat(thirty.tooFewIsolates()).isFalse();
        assertThat(thirty.share()).isCloseTo(0.3, within(EPS));
        assertThat(forty.tooFewIsolates()).isFalse();
        assertThat(forty.resistant()).isEqualTo(12);
        assertThat(forty.screened()).isEqualTo(40);
        assertThat(forty.share()).isCloseTo(0.3, within(EPS));
        assertThat(forty.lower()).isCloseTo(0.180747, within(EPS));
        assertThat(forty.upper()).isCloseTo(0.454303, within(EPS));
    }

    /** The same organism code is eligible or not by the form version its result was entered on. */
    @Test
    void eligibilityComesFromEachIsolatesOwnFormVersion() {
        List<IsolateRow> rows = List.of(
                isolate(V1, "TEST_ORGANISM", true, Set.of(), 5), isolate(V2, "TEST_ORGANISM", true, Set.of("ESBL"), 2));

        PhenotypeShare share = esbl(rows);

        assertThat(share.screened())
                .as("only the version-2 isolates are Enterobacterales")
                .isEqualTo(2);
        assertThat(share.resistant()).isEqualTo(2);
        assertThatThrownBy(() -> AmrFigures.priorityResistance(
                        List.of(isolate(UUID.randomUUID(), "TEST_ORGANISM", true, Set.of(), 1)), VOCABULARIES))
                .as("an unknown form version is a programming error, never silently dropped")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aPhenotypeShareRefusesInconsistentFigures() {
        assertThatThrownBy(() -> new PhenotypeShare("ESBL", 2, 1, 0, null, null, null, true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PhenotypeShare("ESBL", 0, 40, 0, null, null, null, false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- top organisms ----

    @Test
    void topOrganismsRankFirstIsolatesByCountThenName() {
        List<IsolateRow> rows = List.of(
                isolate(V1, "STAPHYLOCOCCUS_AUREUS", true, Set.of(), 2),
                isolate(V1, "ESCHERICHIA_COLI", false, Set.of(), 1),
                isolate(V1, "KLEBSIELLA_PNEUMONIAE", true, Set.of(), 1),
                isolate(V1, "ESCHERICHIA_COLI", true, Set.of("ESBL"), 1),
                isolate(V2, "TEST_ORGANISM", true, Set.of(), 1));

        List<Bucket> buckets = AmrFigures.organismBuckets(rows, VOCABULARIES);
        List<AmrPoint> series = AmrFigures.series(
                AmrMetric.TOP_ORGANISMS, AmrGrouping.ORGANISM, buckets, List.of(), rows, VOCABULARIES);

        assertThat(AmrFigures.firstIsolates(rows).count()).isEqualTo(6);
        assertThat(series)
                .extracting(
                        AmrPoint::key, AmrPoint::label, point -> point.value().count())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("ESCHERICHIA_COLI", "Escherichia coli", 2L),
                        org.assertj.core.groups.Tuple.tuple("STAPHYLOCOCCUS_AUREUS", "Staphylococcus aureus", 2L),
                        org.assertj.core.groups.Tuple.tuple("KLEBSIELLA_PNEUMONIAE", "Klebsiella pneumoniae", 1L),
                        org.assertj.core.groups.Tuple.tuple("TEST_ORGANISM", "Test organism", 1L));
    }

    // ---- series ----

    @Test
    void monthBucketsCoverEveryMonthOfThePeriodClippedToIt() {
        assertThat(AmrFigures.monthBuckets(LocalDate.of(2001, 1, 15), LocalDate.of(2001, 3, 2)))
                .containsExactly(
                        new Bucket("2001-01", null, LocalDate.of(2001, 1, 15), LocalDate.of(2001, 1, 31)),
                        new Bucket("2001-02", null, LocalDate.of(2001, 2, 1), LocalDate.of(2001, 2, 28)),
                        new Bucket("2001-03", null, LocalDate.of(2001, 3, 1), LocalDate.of(2001, 3, 2)));
    }

    @Test
    void specimenGroupsAreBloodUrineAndOther() {
        List<AmrPoint> series = AmrFigures.series(
                AmrMetric.POSITIVITY,
                AmrGrouping.SPECIMEN,
                AmrFigures.specimenBuckets(),
                TWELVE,
                List.of(),
                VOCABULARIES);

        assertThat(series).extracting(AmrPoint::key).containsExactly("BLOOD", "URINE", "OTHER");
        assertThat(series).extracting(AmrPoint::label).containsExactly("Blood", "Urine", "Other");
        assertThat(series.get(0).value().rate().numerator()).isEqualTo(2);
        assertThat(series.get(0).value().rate().denominator()).isEqualTo(4);
        assertThat(series.get(1).value().rate().numerator()).isEqualTo(2);
        assertThat(series.get(1).value().rate().denominator()).isEqualTo(4);
        assertThat(series.get(2).value().rate().numerator()).isEqualTo(1);
        assertThat(series.get(2).value().rate().denominator()).isEqualTo(2);
    }

    /**
     * Facility buckets: every active facility, the inactive one only with data, and the cultures without a facility;
     * with a filter, that facility alone.
     */
    @Test
    void facilityBucketsListActiveFacilitiesInactiveOnesWithDataAndNoFacility() {
        List<Facility> facilities = List.of(
                new Facility(UUID.randomUUID(), "BRH", "Bartica (test)", 7, true),
                new Facility(UUID.randomUUID(), "GPH", "Georgetown (test)", 4, true),
                new Facility(UUID.randomUUID(), "OLD", "Inactive with data (test)", 4, false),
                new Facility(UUID.randomUUID(), "GONE", "Inactive without data (test)", 4, false),
                new Facility(UUID.randomUUID(), "NARH", "New Amsterdam (test)", 6, true));

        assertThat(AmrFigures.facilityBuckets(facilities, null, Set.of("GPH", "OLD", AmrFigures.NO_FACILITY)))
                .extracting(Bucket::key)
                .containsExactly("BRH", "GPH", "OLD", "NARH", AmrFigures.NO_FACILITY);
        assertThat(AmrFigures.facilityBuckets(facilities, facilities.get(4), Set.of("NARH")))
                .containsExactly(new Bucket("NARH", "New Amsterdam (test)", null, null));
    }

    /** Month and facility figures sum to the national figure, for every culture metric. */
    @Test
    void monthAndFacilityFiguresSumToTheNationalFigure() {
        List<Facility> facilities = List.of(
                new Facility(UUID.randomUUID(), "GPH", "Georgetown (test)", 4, true),
                new Facility(UUID.randomUUID(), "NARH", "New Amsterdam (test)", 6, true));
        List<Bucket> months = AmrFigures.monthBuckets(LocalDate.of(2001, 1, 1), LocalDate.of(2001, 2, 28));
        List<Bucket> byFacility =
                AmrFigures.facilityBuckets(facilities, null, Set.of("GPH", "NARH", AmrFigures.NO_FACILITY));

        for (AmrMetric metric : List.of(AmrMetric.CULTURES, AmrMetric.POSITIVITY, AmrMetric.CONTAMINATION)) {
            AmrValue national = AmrFigures.value(metric, TWELVE, List.of(), VOCABULARIES);
            for (List<Bucket> buckets : List.of(months, byFacility)) {
                AmrGrouping grouping = buckets == months ? AmrGrouping.MONTH : AmrGrouping.FACILITY;
                List<AmrPoint> series = AmrFigures.series(metric, grouping, buckets, TWELVE, List.of(), VOCABULARIES);
                if (metric == AmrMetric.CULTURES) {
                    assertThat(series.stream()
                                    .mapToLong(point -> point.value().count())
                                    .sum())
                            .as("%s by %s", metric, grouping)
                            .isEqualTo(national.count());
                } else {
                    assertThat(series.stream()
                                    .mapToLong(point -> point.value().rate().numerator())
                                    .sum())
                            .as("%s numerator by %s", metric, grouping)
                            .isEqualTo(national.rate().numerator());
                    assertThat(series.stream()
                                    .mapToLong(point -> point.value().rate().denominator())
                                    .sum())
                            .as("%s denominator by %s", metric, grouping)
                            .isEqualTo(national.rate().denominator());
                }
            }
        }
        assertThat(
                        AmrFigures.series(
                                        AmrMetric.CULTURES,
                                        AmrGrouping.FACILITY,
                                        byFacility,
                                        TWELVE,
                                        List.of(),
                                        VOCABULARIES)
                                .stream()
                                .map(point -> point.key() + "=" + point.value().count())
                                .toList())
                .containsExactly("GPH=6", "NARH=5", AmrFigures.NO_FACILITY + "=1");
    }

    @Test
    void priorityResistanceByMonthAndFacilitySumsToTheNationalCounts() {
        List<IsolateRow> rows = new ArrayList<>();
        rows.add(isolate("2001-01", "GPH", V1, "KLEBSIELLA_PNEUMONIAE", true, Set.of("ESBL", "CRE"), 3));
        rows.add(isolate("2001-01", "NARH", V1, "ESCHERICHIA_COLI", true, Set.of(), 4));
        rows.add(isolate("2001-02", "GPH", V1, "STAPHYLOCOCCUS_AUREUS", true, Set.of("MRSA"), 2));
        rows.add(isolate("2001-02", "NARH", V1, "KLEBSIELLA_PNEUMONIAE", false, Set.of(), 1));
        AmrValue national = AmrFigures.priorityResistance(rows, VOCABULARIES);
        List<Bucket> months = AmrFigures.monthBuckets(LocalDate.of(2001, 1, 1), LocalDate.of(2001, 2, 28));

        List<AmrPoint> series = AmrFigures.series(
                AmrMetric.PRIORITY_RESISTANCE, AmrGrouping.MONTH, months, List.of(), rows, VOCABULARIES);

        for (int i = 0; i < AmrFigures.PRIORITY_PHENOTYPES.size(); i++) {
            int phenotype = i;
            PhenotypeShare total = national.phenotypes().get(phenotype);
            assertThat(series.stream()
                            .mapToLong(point ->
                                    point.value().phenotypes().get(phenotype).resistant())
                            .sum())
                    .isEqualTo(total.resistant());
            assertThat(series.stream()
                            .mapToLong(point ->
                                    point.value().phenotypes().get(phenotype).screened())
                            .sum())
                    .isEqualTo(total.screened());
            assertThat(series.stream()
                            .mapToLong(point ->
                                    point.value().phenotypes().get(phenotype).notScreened())
                            .sum())
                    .isEqualTo(total.notScreened());
        }
        assertThat(national.phenotypes())
                .extracting(PhenotypeShare::phenotype, PhenotypeShare::resistant, PhenotypeShare::screened)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("ESBL", 3L, 7L),
                        org.assertj.core.groups.Tuple.tuple("CRE", 3L, 7L),
                        org.assertj.core.groups.Tuple.tuple("MRSA", 2L, 2L));
    }

    // ---- organisms by specimen and month (plan S3b.15) ----

    /** Organism labels for the organism figures: version 1, and version 2 renaming Klebsiella pneumoniae. */
    private static final Map<UUID, Vocabulary> ORGANISM_VOCABULARIES = Map.of(
            V1,
            new Vocabulary(
                    V1,
                    1,
                    List.of(
                            new Organism("ESCHERICHIA_COLI", "Escherichia coli", "ENTEROBACTERALES"),
                            new Organism("KLEBSIELLA_PNEUMONIAE", "Klebsiella pneumoniae (old)", "ENTEROBACTERALES"),
                            new Organism("STAPHYLOCOCCUS_AUREUS", "Staphylococcus aureus", "S_AUREUS"),
                            new Organism("PSEUDOMONAS_AERUGINOSA", "Pseudomonas aeruginosa", "P_AERUGINOSA")),
                    ELIGIBLE,
                    AntibioticPanels.NONE),
            V2,
            new Vocabulary(
                    V2,
                    2,
                    List.of(new Organism("KLEBSIELLA_PNEUMONIAE", "Klebsiella pneumoniae", "ENTEROBACTERALES")),
                    ELIGIBLE,
                    AntibioticPanels.NONE));

    private static final SpecimenCounts ZERO = SpecimenCounts.ZERO;

    private static final String EC = "ESCHERICHIA_COLI";
    private static final String KP = "KLEBSIELLA_PNEUMONIAE";
    private static final String SA = "STAPHYLOCOCCUS_AUREUS";
    private static final String PA = "PSEUDOMONAS_AERUGINOSA";

    /**
     * The rows {@code AmrMetricsJdbc.organismIsolates} gives for the hand-checked fixture of {@code AmrOrganismsIT}
     * without its two period-edge isolates (P9 and P10, which the SQL range decides)
     * (period 20 Aug to 12 Nov 2081; A = GPH, B = NARH, C = MRH), worked by hand from the raw isolates; columns: first
     * overall, first in its specimen group, first in its month, first in its specimen group and month.
     *
     * <ul>
     *   <li>P1, E. coli: urine at GPH 3 Sep, blood at GPH 5 Sep, urine at MRH 10 Oct (the C fixture);
     *   <li>P2, E. coli: urine at WDRH 6 Oct, blood at NARH 8 Oct, blood at WDRH 10 Oct (the B case; the third adds
     *       nothing and has no row);
     *   <li>P3, K. pneumoniae: urine at GPH 15 Sep, urine at NARH 20 Oct;
     *   <li>P4: one blood culture at GPH on 22 Aug with K. pneumoniae and S. aureus;
     *   <li>P6, S. aureus: wound (other) at GPH 1 Nov, blood at GPH 3 Nov;
     *   <li>P7, K. pneumoniae: blood at NARH 25 Sep and 5 Oct;
     *   <li>P8, P. aeruginosa: urine at GPH 30 Sep 23:30 Guyana time, urine at GPH 2 Oct.
     * </ul>
     */
    private static final List<OrganismIsolateRow> NATIONAL_ROWS = List.of(
            organismRow("2081-09", "GPH", EC, "URINE", 1, 1, 1, 1), // P1
            organismRow("2081-09", "GPH", EC, "BLOOD", 0, 1, 0, 1), // P1
            organismRow("2081-10", "MRH", EC, "URINE", 0, 0, 1, 1), // P1
            organismRow("2081-10", "WDRH", EC, "URINE", 1, 1, 1, 1), // P2
            organismRow("2081-10", "NARH", EC, "BLOOD", 0, 1, 0, 1), // P2
            organismRow("2081-09", "GPH", KP, "URINE", 1, 1, 1, 1), // P3
            organismRow("2081-10", "NARH", KP, "URINE", 0, 0, 1, 1), // P3
            organismRow("2081-08", "GPH", KP, "BLOOD", 1, 1, 1, 1), // P4
            organismRow("2081-08", "GPH", SA, "BLOOD", 1, 1, 1, 1), // P4
            organismRow("2081-11", "GPH", SA, "OTHER", 1, 1, 1, 1), // P6
            organismRow("2081-11", "GPH", SA, "BLOOD", 0, 1, 0, 1), // P6
            organismRow("2081-09", "NARH", KP, "BLOOD", 1, 1, 1, 1), // P7
            organismRow("2081-10", "NARH", KP, "BLOOD", 0, 0, 1, 1), // P7
            organismRow("2081-09", "GPH", PA, "URINE", 1, 1, 1, 1), // P8
            organismRow("2081-10", "GPH", PA, "URINE", 0, 0, 1, 1)); // P8

    private static final LocalDate ORGANISMS_FROM = LocalDate.of(2081, 8, 20);
    private static final LocalDate ORGANISMS_TO = LocalDate.of(2081, 11, 12);

    /**
     * The national answer, worked by hand from {@link #NATIONAL_ROWS}: K. pneumoniae all 3 (P3, P4, P7), blood 2 (P4,
     * P7), urine 1 (P3); E. coli all 2, blood 2, urine 2 (P1 and P2 each in both); S. aureus all 2, blood 2 (P4, P6),
     * other 1 (P6); P. aeruginosa all 1, urine 1. Months: August K. pneumoniae and S. aureus (P4); September E. coli
     * (P1, once in all), K. pneumoniae (P3 urine, P7 blood), P. aeruginosa (P8, 23:30 on the 30th); October E. coli all
     * 2 (P1 at MRH, P2 at WDRH), blood 1 (P2 at NARH), urine 2, K. pneumoniae all 2 (P3, P7 again in a new month),
     * P. aeruginosa 1 (P8 again); November S. aureus all 1 (P6), blood 1, other 1.
     */
    @Test
    void organismsFromTheHandCheckedNationalRows() {
        AmrFigures.Organisms figures = AmrFigures.organisms(
                NATIONAL_ROWS, AmrFigures.monthBuckets(ORGANISMS_FROM, ORGANISMS_TO), ORGANISM_VOCABULARIES);

        assertThat(figures.months())
                .containsExactly(
                        new OrganismMonth(
                                "2081-08", LocalDate.of(2081, 8, 20), LocalDate.of(2081, 8, 31), counts(2, 2, 0, 0)),
                        new OrganismMonth(
                                "2081-09", LocalDate.of(2081, 9, 1), LocalDate.of(2081, 9, 30), counts(4, 2, 3, 0)),
                        new OrganismMonth(
                                "2081-10", LocalDate.of(2081, 10, 1), LocalDate.of(2081, 10, 31), counts(5, 2, 4, 0)),
                        new OrganismMonth(
                                "2081-11", LocalDate.of(2081, 11, 1), LocalDate.of(2081, 11, 12), counts(1, 1, 0, 1)));
        assertThat(figures.organisms())
                .containsExactly(
                        new OrganismCounts(
                                KP,
                                "Klebsiella pneumoniae",
                                counts(3, 2, 1, 0),
                                List.of(counts(1, 1, 0, 0), counts(2, 1, 1, 0), counts(2, 1, 1, 0), ZERO)),
                        new OrganismCounts(
                                EC,
                                "Escherichia coli",
                                counts(2, 2, 2, 0),
                                List.of(ZERO, counts(1, 1, 1, 0), counts(2, 1, 2, 0), ZERO)),
                        new OrganismCounts(
                                SA,
                                "Staphylococcus aureus",
                                counts(2, 2, 0, 1),
                                List.of(counts(1, 1, 0, 0), ZERO, ZERO, counts(1, 1, 0, 1))),
                        new OrganismCounts(
                                PA,
                                "Pseudomonas aeruginosa",
                                counts(1, 0, 1, 0),
                                List.of(ZERO, counts(1, 0, 1, 0), counts(1, 0, 1, 0), ZERO)));
        assertThat(figures.total()).isEqualTo(counts(8, 6, 4, 1));
        assertThat(figures.topFive())
                .isEqualTo(new TopFive(List.of(KP, EC, SA, PA), List.of(EC, KP, SA), List.of(EC, KP, PA)));
        assertSums(figures);
    }

    /**
     * One facility's rows (B = NARH): E. coli with a period count only in blood (P2's first isolate across specimens
     * was at WDRH), and K. pneumoniae whose October (P3 again, P7 again) is above its period (P7 only).
     */
    @Test
    void aFacilitysOrganismCanCountUnderBloodButNotAllSpecimensAndAMonthAboveThePeriod() {
        List<OrganismIsolateRow> narh = NATIONAL_ROWS.stream()
                .filter(row -> "NARH".equals(row.facility()))
                .toList();

        AmrFigures.Organisms figures = AmrFigures.organisms(
                narh, AmrFigures.monthBuckets(ORGANISMS_FROM, ORGANISMS_TO), ORGANISM_VOCABULARIES);

        assertThat(figures.organisms())
                .containsExactly(
                        new OrganismCounts(
                                KP,
                                "Klebsiella pneumoniae",
                                counts(1, 1, 0, 0),
                                List.of(ZERO, counts(1, 1, 0, 0), counts(2, 1, 1, 0), ZERO)),
                        new OrganismCounts(
                                EC,
                                "Escherichia coli",
                                counts(0, 1, 0, 0),
                                List.of(ZERO, ZERO, counts(0, 1, 0, 0), ZERO)));
        assertThat(figures.total()).isEqualTo(counts(1, 2, 0, 0));
        assertThat(figures.months())
                .extracting(OrganismMonth::total)
                .containsExactly(ZERO, counts(1, 1, 0, 0), counts(2, 2, 1, 0), ZERO);
        assertThat(figures.topFive()).isEqualTo(new TopFive(List.of(KP), List.of(EC, KP), List.of()));
        assertSums(figures);
    }

    /** The C fixture (MRH): E. coli listed with a total of zeros and an October count; nothing ranked. */
    @Test
    void anOrganismWithOnlyMonthCountsIsListedWithAZeroTotalAndNotRanked() {
        List<OrganismIsolateRow> mrh = NATIONAL_ROWS.stream()
                .filter(row -> "MRH".equals(row.facility()))
                .toList();

        AmrFigures.Organisms figures =
                AmrFigures.organisms(mrh, AmrFigures.monthBuckets(ORGANISMS_FROM, ORGANISMS_TO), ORGANISM_VOCABULARIES);

        assertThat(figures.organisms())
                .containsExactly(new OrganismCounts(
                        EC, "Escherichia coli", ZERO, List.of(ZERO, ZERO, counts(1, 0, 1, 0), ZERO)));
        assertThat(figures.total()).isEqualTo(ZERO);
        assertThat(figures.months())
                .extracting(OrganismMonth::total)
                .containsExactly(ZERO, ZERO, counts(1, 0, 1, 0), ZERO);
        assertThat(figures.topFive()).isEqualTo(new TopFive(List.of(), List.of(), List.of()));
    }

    /**
     * Ranking: at most five per view, by that view's period count (highest first), then name, then code; only counts
     * above 0. Seven organisms in one month: A 4 all (blood 1, urine 3), B 3 (blood 3), C 3 (urine 2, other 1), D 2
     * (blood 2), "Same name" codes Y and X 1 each (blood), Z with other specimens only.
     */
    @Test
    void theTopFiveOfEachViewAreRankedByCountThenNameThenCode() {
        Map<UUID, Vocabulary> vocabulary = Map.of(
                V1,
                new Vocabulary(
                        V1,
                        1,
                        List.of(
                                new Organism("ORG_A", "Delta organism", "OTHER"),
                                new Organism("ORG_B", "Alpha organism", "OTHER"),
                                new Organism("ORG_C", "Beta organism", "OTHER"),
                                new Organism("ORG_D", "Gamma organism", "OTHER"),
                                new Organism("ORG_Y", "Same name", "OTHER"),
                                new Organism("ORG_X", "Same name", "OTHER"),
                                new Organism("ORG_Z", "Zeta organism", "OTHER")),
                        ELIGIBLE,
                        AntibioticPanels.NONE));
        List<OrganismIsolateRow> rows = List.of(
                organismRow("2081-03", "GPH", "ORG_A", "BLOOD", 1, 1, 1, 1),
                organismRow("2081-03", "GPH", "ORG_A", "URINE", 3, 3, 3, 3),
                organismRow("2081-03", "GPH", "ORG_B", "BLOOD", 3, 3, 3, 3),
                organismRow("2081-03", "GPH", "ORG_C", "URINE", 2, 2, 2, 2),
                organismRow("2081-03", "GPH", "ORG_C", "OTHER", 1, 1, 1, 1),
                organismRow("2081-03", "GPH", "ORG_D", "BLOOD", 2, 2, 2, 2),
                organismRow("2081-03", "GPH", "ORG_Y", "BLOOD", 1, 1, 1, 1),
                organismRow("2081-03", "GPH", "ORG_X", "BLOOD", 1, 1, 1, 1),
                organismRow("2081-03", "GPH", "ORG_Z", "OTHER", 0, 1, 0, 1));

        AmrFigures.Organisms figures = AmrFigures.organisms(
                rows, AmrFigures.monthBuckets(LocalDate.of(2081, 3, 1), LocalDate.of(2081, 3, 31)), vocabulary);

        assertThat(figures.organisms())
                .extracting(OrganismCounts::code)
                .as("all-specimens count, then name, then code; Z (all 0) last")
                .containsExactly("ORG_A", "ORG_B", "ORG_C", "ORG_D", "ORG_X", "ORG_Y", "ORG_Z");
        assertThat(figures.topFive().all())
                .as("A 4; B 3 and C 3 by name (Alpha, Beta); D 2; X and Y 1 with the same name, by code: Y left out")
                .containsExactly("ORG_A", "ORG_B", "ORG_C", "ORG_D", "ORG_X");
        assertThat(figures.topFive().blood())
                .as("B 3, D 2, then A, X, Y at 1: A (Delta) before Same name; X before Y")
                .containsExactly("ORG_B", "ORG_D", "ORG_A", "ORG_X", "ORG_Y");
        assertThat(figures.topFive().urine()).as("only counts above 0").containsExactly("ORG_A", "ORG_C");
        assertThat(figures.total())
                .as("all 4 + 3 + 3 + 2 + 1 + 1 + 0; blood 1 + 3 + 2 + 1 + 1; urine 3 + 2; other 1 + 1")
                .isEqualTo(counts(14, 8, 5, 2));
    }

    /** No isolates: every month listed with zero totals, no organism, nothing ranked. */
    @Test
    void anEmptyPeriodListsItsMonthsWithZeros() {
        AmrFigures.Organisms figures = AmrFigures.organisms(
                List.of(),
                AmrFigures.monthBuckets(LocalDate.of(2081, 1, 30), LocalDate.of(2081, 3, 2)),
                ORGANISM_VOCABULARIES);

        assertThat(figures.months())
                .containsExactly(
                        new OrganismMonth("2081-01", LocalDate.of(2081, 1, 30), LocalDate.of(2081, 1, 31), ZERO),
                        new OrganismMonth("2081-02", LocalDate.of(2081, 2, 1), LocalDate.of(2081, 2, 28), ZERO),
                        new OrganismMonth("2081-03", LocalDate.of(2081, 3, 1), LocalDate.of(2081, 3, 2), ZERO));
        assertThat(figures.organisms()).isEmpty();
        assertThat(figures.total()).isEqualTo(ZERO);
        assertThat(figures.topFive()).isEqualTo(new TopFive(List.of(), List.of(), List.of()));
    }

    /** An organism no form version lists is named by its code; a row outside the period's months is refused. */
    @Test
    void anUnlistedOrganismIsNamedByItsCodeAndARowOutsideThePeriodIsRefused() {
        List<Bucket> march = AmrFigures.monthBuckets(LocalDate.of(2081, 3, 1), LocalDate.of(2081, 3, 31));

        assertThat(AmrFigures.organisms(
                                List.of(organismRow("2081-03", null, "NOT_LISTED", "URINE", 1, 1, 1, 1)),
                                march,
                                ORGANISM_VOCABULARIES)
                        .organisms())
                .singleElement()
                .satisfies(organism -> assertThat(organism.name()).isEqualTo("NOT_LISTED"));
        assertThatThrownBy(() -> AmrFigures.organisms(
                        List.of(organismRow("2081-04", "GPH", EC, "URINE", 1, 1, 1, 1)), march, ORGANISM_VOCABULARIES))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> organismRow("2081-03", "GPH", EC, "SPUTUM", 1, 1, 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- antibiogram (plan S3b.13, rows 10, 11, 12 and 15, unit halves) ----

    private static final UUID AB2 = UUID.fromString("01900000-0000-7000-8000-00000000b002");
    private static final UUID AB3 = UUID.fromString("01900000-0000-7000-8000-00000000b003");

    private static final String CANDIDA = "CANDIDA_ALBICANS";

    private static final String BREAKPOINTS = "CLSI M100, 36th edition";
    private static final String AWARE = "WHO AWaRe classification, 2025";

    /** A part of the antibiotic reference list, in its fixed order by class (names as in antibiotics.json). */
    private static final Antibiotics REFERENCE = new ReferenceList(
            List.of(
                    new Antibiotic("AMP", "Ampicillin", "ACCESS", true),
                    new Antibiotic("OXA", "Oxacillin", "ACCESS", true),
                    new Antibiotic("TZP", "Piperacillin-tazobactam", "WATCH", true),
                    new Antibiotic("GEN", "Gentamicin", "ACCESS", true),
                    new Antibiotic("CIP", "Ciprofloxacin", "WATCH", true),
                    new Antibiotic("NOR", "Norfloxacin", "WATCH", true),
                    new Antibiotic("SXT", "Trimethoprim-sulfamethoxazole", "ACCESS", true),
                    new Antibiotic("NIT", "Nitrofurantoin", "ACCESS", true),
                    new Antibiotic("FOS", "Fosfomycin (oral)", "WATCH", true),
                    new Antibiotic("VAN", "Vancomycin", "WATCH", true)),
            AWARE);

    private static final List<Organism> PANEL_ORGANISMS = List.of(
            new Organism(EC, "Escherichia coli", "ENTEROBACTERALES"),
            new Organism(KP, "Klebsiella pneumoniae", "ENTEROBACTERALES"),
            new Organism(PA, "Pseudomonas aeruginosa", "P_AERUGINOSA"),
            new Organism(SA, "Staphylococcus aureus", "S_AUREUS"),
            new Organism(CANDIDA, "Candida albicans", "OTHER"));

    /**
     * Two versions of a small, made-up culture form with panels. Version 3 (current): Enterobacterales AMP, CIP, NIT,
     * FOS (K. pneumoniae excludes AMP and FOS); P. aeruginosa TZP, CIP; S. aureus OXA, VAN; NIT and FOS urine only.
     * Version 2 (older): Enterobacterales AMP, GEN, CIP, NOR, SXT, NIT (K. pneumoniae excludes AMP); S. aureus OXA,
     * VAN; NIT and NOR urine only. Candida albicans is OTHER, which has no panel in either.
     */
    private static final Map<UUID, Vocabulary> PANEL_VOCABULARIES = Map.of(
            AB3,
            new Vocabulary(
                    AB3,
                    3,
                    PANEL_ORGANISMS,
                    ELIGIBLE,
                    new AntibioticPanels(
                            List.of(
                                    new Panel(
                                            "ENTEROBACTERALES",
                                            List.of(new LabelRun("Enterobacterales", false)),
                                            List.of("AMP", "CIP", "NIT", "FOS")),
                                    new Panel(
                                            "P_AERUGINOSA",
                                            List.of(new LabelRun("Pseudomonas aeruginosa", true)),
                                            List.of("TZP", "CIP")),
                                    new Panel(
                                            "S_AUREUS",
                                            List.of(new LabelRun("Staphylococcus aureus", true)),
                                            List.of("OXA", "VAN"))),
                            Map.of(KP, List.of("AMP", "FOS")),
                            List.of("NIT", "FOS"),
                            BREAKPOINTS,
                            true)),
            AB2,
            new Vocabulary(
                    AB2,
                    2,
                    PANEL_ORGANISMS,
                    ELIGIBLE,
                    new AntibioticPanels(
                            List.of(
                                    new Panel(
                                            "ENTEROBACTERALES",
                                            List.of(new LabelRun("Enterobacterales", false)),
                                            List.of("AMP", "GEN", "CIP", "NOR", "SXT", "NIT")),
                                    new Panel(
                                            "S_AUREUS",
                                            List.of(new LabelRun("Staphylococcus aureus", true)),
                                            List.of("OXA", "VAN"))),
                            Map.of(KP, List.of("AMP")),
                            List.of("NIT", "NOR"),
                            BREAKPOINTS,
                            true)));

    private static final AmrAntibiogramAntibiotic AMP =
            new AmrAntibiogramAntibiotic("AMP", "Ampicillin", "ACCESS", false);
    private static final AmrAntibiogramAntibiotic CIP =
            new AmrAntibiogramAntibiotic("CIP", "Ciprofloxacin", "WATCH", false);
    private static final AmrAntibiogramAntibiotic NIT =
            new AmrAntibiogramAntibiotic("NIT", "Nitrofurantoin", "ACCESS", true);
    private static final AmrAntibiogramAntibiotic FOS =
            new AmrAntibiogramAntibiotic("FOS", "Fosfomycin (oral)", "WATCH", true);

    /**
     * Row 10: the exact figures of a hand-checked national fixture (current version only).
     *
     * <ul>
     *   <li>E. coli: 40 urine and 10 blood first isolates. AMP urine 12 S, 3 I, 25 R and blood 4 S, 6 R: tested 50,
     *       16 S, so 16 / 50 = 0.32. CIP urine 20 S, 9 R and blood 1 S: tested 30 (the minimum), 21 S, so 0.7. NIT urine
     *       30 S, 1 I, 2 R: tested 33, 30 / 33 = 0.909091; NIT blood 1 S counts nowhere but in excludedNonUrine. FOS: no
     *       letter, no results.
     *   <li>K. pneumoniae: 29 blood first isolates; CIP 10 S, 9 I, 10 R: tested 29, too few (row 12); AMP and FOS are
     *       excluded for it (not on the panel); NIT no results.
     *   <li>P. aeruginosa: no first isolate, so its panel is listed without organisms.
     *   <li>S. aureus: 30 first isolates of other specimens; OXA 10 S, 10 I, 10 R: tested 30, 10 / 30 = 0.333333 (row
     *       12: I and R are not susceptible); VAN no results.
     *   <li>Candida albicans: 3 blood first isolates, OTHER has no panel: not listed, counted as unpanelled.
     * </ul>
     */
    @Test
    void antibiogramFromAHandCheckedFixture() {
        List<AntibiogramRow> rows = List.of(
                total(AB3, EC, "URINE", 40),
                total(AB3, EC, "BLOOD", 10),
                letters(AB3, EC, "URINE", "AMP", 12, 3, 25),
                letters(AB3, EC, "BLOOD", "AMP", 4, 0, 6),
                letters(AB3, EC, "URINE", "CIP", 20, 0, 9),
                letters(AB3, EC, "BLOOD", "CIP", 1, 0, 0),
                letters(AB3, EC, "URINE", "NIT", 30, 1, 2),
                letters(AB3, EC, "BLOOD", "NIT", 1, 0, 0),
                total(AB3, KP, "BLOOD", 29),
                letters(AB3, KP, "BLOOD", "CIP", 10, 9, 10),
                total(AB3, SA, "OTHER", 30),
                letters(AB3, SA, "OTHER", "OXA", 10, 10, 10),
                total(AB3, CANDIDA, "BLOOD", 3));

        AmrFigures.Antibiogram figures = AmrFigures.antibiogram(rows, PANEL_VOCABULARIES, REFERENCE);

        assertThat(figures)
                .isEqualTo(new AmrFigures.Antibiogram(
                        30,
                        BREAKPOINTS,
                        AWARE,
                        true,
                        3,
                        1,
                        List.of(
                                new AmrAntibiogramPanel(
                                        "ENTEROBACTERALES",
                                        "Enterobacterales",
                                        List.of(new AmrAntibiogramLabelPart("Enterobacterales", false)),
                                        List.of(AMP, CIP, NIT, FOS),
                                        List.of(
                                                new AmrAntibiogramRow(
                                                        EC,
                                                        "Escherichia coli",
                                                        50,
                                                        List.of(
                                                                cell("AMP", "PERCENT", 16, 3, 31, 0.32),
                                                                cell("CIP", "PERCENT", 21, 0, 9, 0.7),
                                                                cell("NIT", "PERCENT", 30, 1, 2, 30.0 / 33),
                                                                cell("FOS", "NO_RESULTS", 0, 0, 0, null))),
                                                new AmrAntibiogramRow(
                                                        KP,
                                                        "Klebsiella pneumoniae",
                                                        29,
                                                        List.of(
                                                                cell("AMP", "NOT_ON_PANEL", 0, 0, 0, null),
                                                                cell("CIP", "TOO_FEW_ISOLATES", 10, 9, 10, null),
                                                                cell("NIT", "NO_RESULTS", 0, 0, 0, null),
                                                                cell("FOS", "NOT_ON_PANEL", 0, 0, 0, null))))),
                                new AmrAntibiogramPanel(
                                        "P_AERUGINOSA",
                                        "Pseudomonas aeruginosa",
                                        List.of(new AmrAntibiogramLabelPart("Pseudomonas aeruginosa", true)),
                                        List.of(
                                                new AmrAntibiogramAntibiotic(
                                                        "TZP", "Piperacillin-tazobactam", "WATCH", false),
                                                CIP),
                                        List.of()),
                                new AmrAntibiogramPanel(
                                        "S_AUREUS",
                                        "Staphylococcus aureus",
                                        List.of(new AmrAntibiogramLabelPart("Staphylococcus aureus", true)),
                                        List.of(
                                                new AmrAntibiogramAntibiotic("OXA", "Oxacillin", "ACCESS", false),
                                                new AmrAntibiogramAntibiotic("VAN", "Vancomycin", "WATCH", false)),
                                        List.of(new AmrAntibiogramRow(
                                                SA,
                                                "Staphylococcus aureus",
                                                30,
                                                List.of(
                                                        cell("OXA", "PERCENT", 10, 10, 10, 1.0 / 3),
                                                        cell("VAN", "NO_RESULTS", 0, 0, 0, null))))))));

        // The shares by hand, at full precision (rounding is for display only).
        List<AmrAntibiogramCell> ecoli =
                figures.panels().get(0).organisms().get(0).cells();
        assertThat(ecoli.get(0).susceptibleShare()).isCloseTo(0.32, within(EPS));
        assertThat(ecoli.get(1).susceptibleShare()).isCloseTo(0.7, within(EPS));
        assertThat(ecoli.get(1).tested()).as("exactly 30 tested gives a share").isEqualTo(30);
        assertThat(ecoli.get(2).susceptibleShare()).isCloseTo(0.909091, within(EPS));
        assertThat(figures.panels().get(2).organisms().get(0).cells().get(0).susceptibleShare())
                .as("10 S, 10 I and 10 R: 33.3...%")
                .isCloseTo(0.333333, within(EPS));
    }

    /**
     * Row 10, urine only: a blood E. coli first isolate with NIT S adds nothing to the NIT cell but counts in
     * firstIsolates, and excludedNonUrine is 1; a urine E. coli first isolate with NIT S counts in the NIT cell.
     */
    @Test
    void aUrineOnlyLetterCountsOnUrineFirstIsolatesOnly() {
        List<AntibiogramRow> blood = List.of(total(AB3, EC, "BLOOD", 1), letters(AB3, EC, "BLOOD", "NIT", 1, 0, 0));
        AmrFigures.Antibiogram bloodOnly = AmrFigures.antibiogram(blood, PANEL_VOCABULARIES, REFERENCE);

        AmrAntibiogramRow ecoli = bloodOnly.panels().get(0).organisms().getFirst();
        assertThat(ecoli.firstIsolates()).isEqualTo(1);
        assertThat(ecoli.cells().get(2)).isEqualTo(cell("NIT", "NO_RESULTS", 0, 0, 0, null));
        assertThat(bloodOnly.excludedNonUrine()).isEqualTo(1);

        List<AntibiogramRow> both = new ArrayList<>(blood);
        both.add(total(AB3, EC, "URINE", 1));
        both.add(letters(AB3, EC, "URINE", "NIT", 1, 0, 0));
        AmrFigures.Antibiogram withUrine = AmrFigures.antibiogram(both, PANEL_VOCABULARIES, REFERENCE);

        ecoli = withUrine.panels().get(0).organisms().getFirst();
        assertThat(ecoli.firstIsolates()).isEqualTo(2);
        assertThat(ecoli.cells().get(2)).isEqualTo(cell("NIT", "TOO_FEW_ISOLATES", 1, 0, 0, null));
        assertThat(withUrine.excludedNonUrine()).isEqualTo(1);
    }

    /**
     * Row 12: 29 urine and 1 blood first isolates with FOS letters give TOO_FEW_ISOLATES with tested 29 (the blood
     * letter is not counted); 30 urine give PERCENT; none give NO_RESULTS. A cell below the minimum keeps its counts
     * and has no share.
     */
    @Test
    void theFewerThanThirtyRuleCountsTestedFirstIsolatesOnly() {
        AmrAntibiogramCell fos29 = ecoliCell(
                List.of(
                        total(AB3, EC, "URINE", 29),
                        total(AB3, EC, "BLOOD", 1),
                        letters(AB3, EC, "URINE", "FOS", 27, 1, 1),
                        letters(AB3, EC, "BLOOD", "FOS", 1, 0, 0)),
                "FOS");
        assertThat(fos29).isEqualTo(cell("FOS", "TOO_FEW_ISOLATES", 27, 1, 1, null));
        assertThat(fos29.tested()).isEqualTo(29);

        AmrAntibiogramCell fos30 =
                ecoliCell(List.of(total(AB3, EC, "URINE", 30), letters(AB3, EC, "URINE", "FOS", 27, 1, 2)), "FOS");
        assertThat(fos30.state()).isEqualTo("PERCENT");
        assertThat(fos30.susceptibleShare()).isCloseTo(0.9, within(EPS));

        assertThat(ecoliCell(List.of(total(AB3, EC, "URINE", 30)), "FOS"))
                .isEqualTo(cell("FOS", "NO_RESULTS", 0, 0, 0, null));
    }

    /**
     * Row 11: firstIsolates sums the total rows over specimen groups and form versions, isolates without letters
     * included; a cell's tested count is only those with a letter, and letters of the same antibiotic under two
     * versions add up.
     */
    @Test
    void firstIsolatesSumOverSpecimensAndVersionsAndIsolatesWithoutLettersCountThereOnly() {
        AmrFigures.Antibiogram figures = AmrFigures.antibiogram(
                List.of(
                        total(AB2, EC, "URINE", 3),
                        total(AB3, EC, "BLOOD", 2),
                        total(AB3, EC, "OTHER", 1),
                        letters(AB2, EC, "URINE", "CIP", 0, 0, 1),
                        letters(AB3, EC, "BLOOD", "CIP", 2, 0, 0)),
                PANEL_VOCABULARIES,
                REFERENCE);

        AmrAntibiogramRow ecoli = figures.panels().get(0).organisms().getFirst();
        assertThat(ecoli.firstIsolates()).isEqualTo(6);
        assertThat(ecoli.cells().get(1)).isEqualTo(cell("CIP", "TOO_FEW_ISOLATES", 2, 0, 1, null));
        assertThat(ecoli.cells().get(0)).isEqualTo(cell("AMP", "NO_RESULTS", 0, 0, 0, null));
        assertThat(figures.unpanelledFirstIsolates()).isZero();
        assertThat(figures.excludedNonUrine()).isZero();
    }

    /**
     * Row 15: letters recorded under the older version for antibiotics no longer on the current panel (GEN, NOR, SXT)
     * add columns after the panel's own, in the reference list's order (GEN, NOR, SXT, whatever the rows' order),
     * named from the reference list; NOR, urine only in the older version, stays urine only, so its blood letter is
     * not counted. The extra columns are the group's: K. pneumoniae shows them as no results (not "not on the panel");
     * the S. aureus panel gains none. NOT_ON_PANEL comes from the current version's exclusion (AMP and FOS for
     * K. pneumoniae).
     */
    @Test
    void olderVersionLettersAddColumnsAfterThePanelInReferenceOrder() {
        AmrFigures.Antibiogram figures = AmrFigures.antibiogram(
                List.of(
                        total(AB2, EC, "URINE", 5),
                        total(AB2, EC, "BLOOD", 1),
                        letters(AB2, EC, "URINE", "SXT", 2, 0, 1),
                        letters(AB2, EC, "URINE", "GEN", 4, 0, 1),
                        letters(AB2, EC, "URINE", "CIP", 1, 0, 0),
                        letters(AB2, EC, "BLOOD", "NOR", 1, 0, 0),
                        total(AB3, EC, "URINE", 1),
                        letters(AB3, EC, "URINE", "CIP", 0, 0, 1),
                        total(AB3, KP, "BLOOD", 2),
                        total(AB2, SA, "OTHER", 1),
                        letters(AB2, SA, "OTHER", "OXA", 1, 0, 0)),
                PANEL_VOCABULARIES,
                REFERENCE);

        AmrAntibiogramPanel enterobacterales = figures.panels().get(0);
        assertThat(enterobacterales.antibiotics())
                .containsExactly(
                        AMP,
                        CIP,
                        NIT,
                        FOS,
                        new AmrAntibiogramAntibiotic("GEN", "Gentamicin", "ACCESS", false),
                        new AmrAntibiogramAntibiotic("NOR", "Norfloxacin", "WATCH", true),
                        new AmrAntibiogramAntibiotic("SXT", "Trimethoprim-sulfamethoxazole", "ACCESS", false));
        assertThat(enterobacterales.organisms())
                .containsExactly(
                        new AmrAntibiogramRow(
                                EC,
                                "Escherichia coli",
                                7,
                                List.of(
                                        cell("AMP", "NO_RESULTS", 0, 0, 0, null),
                                        cell("CIP", "TOO_FEW_ISOLATES", 1, 0, 1, null),
                                        cell("NIT", "NO_RESULTS", 0, 0, 0, null),
                                        cell("FOS", "NO_RESULTS", 0, 0, 0, null),
                                        cell("GEN", "TOO_FEW_ISOLATES", 4, 0, 1, null),
                                        cell("NOR", "NO_RESULTS", 0, 0, 0, null),
                                        cell("SXT", "TOO_FEW_ISOLATES", 2, 0, 1, null))),
                        new AmrAntibiogramRow(
                                KP,
                                "Klebsiella pneumoniae",
                                2,
                                List.of(
                                        cell("AMP", "NOT_ON_PANEL", 0, 0, 0, null),
                                        cell("CIP", "NO_RESULTS", 0, 0, 0, null),
                                        cell("NIT", "NO_RESULTS", 0, 0, 0, null),
                                        cell("FOS", "NOT_ON_PANEL", 0, 0, 0, null),
                                        cell("GEN", "NO_RESULTS", 0, 0, 0, null),
                                        cell("NOR", "NO_RESULTS", 0, 0, 0, null),
                                        cell("SXT", "NO_RESULTS", 0, 0, 0, null))));
        assertThat(figures.excludedNonUrine()).isEqualTo(1);
        assertThat(figures.panels().get(2).antibiotics())
                .extracting(AmrAntibiogramAntibiotic::code)
                .containsExactly("OXA", "VAN");
        assertThat(figures.panels().get(2).organisms().getFirst().cells().getFirst())
                .isEqualTo(cell("OXA", "TOO_FEW_ISOLATES", 1, 0, 0, null));
    }

    /**
     * A NOT_ON_PANEL cell reports letters recorded for an excluded pair as counts, never as a share, whatever their
     * number.
     */
    @Test
    void aCellNotOnThePanelNeverHasAShare() {
        AmrFigures.Antibiogram figures = AmrFigures.antibiogram(
                List.of(total(AB3, KP, "URINE", 40), letters(AB3, KP, "URINE", "FOS", 40, 0, 0)),
                PANEL_VOCABULARIES,
                REFERENCE);

        assertThat(figures.panels().get(0).organisms().getFirst().cells().get(3))
                .isEqualTo(cell("FOS", "NOT_ON_PANEL", 40, 0, 0, null));
    }

    /**
     * Row 25's figures half: organisms and antibiotics keep the form's and the reference list's order whatever the
     * figures; a fixture with ascending shares and one with descending shares give the same order.
     */
    @Test
    void theOrderIsFixedWhateverTheFigures() {
        List<AntibiogramRow> ascending = List.of(
                total(AB3, EC, "URINE", 40),
                letters(AB3, EC, "URINE", "AMP", 0, 0, 40),
                letters(AB3, EC, "URINE", "CIP", 20, 0, 20),
                letters(AB3, EC, "URINE", "NIT", 40, 0, 0),
                total(AB3, KP, "URINE", 400),
                letters(AB3, KP, "URINE", "CIP", 400, 0, 0));
        List<AntibiogramRow> descending = List.of(
                total(AB3, EC, "URINE", 400),
                letters(AB3, EC, "URINE", "AMP", 400, 0, 0),
                letters(AB3, EC, "URINE", "CIP", 20, 0, 20),
                letters(AB3, EC, "URINE", "NIT", 0, 0, 40),
                total(AB3, KP, "URINE", 40),
                letters(AB3, KP, "URINE", "CIP", 0, 0, 40));

        for (List<AntibiogramRow> rows : List.of(ascending, descending, ascending.reversed())) {
            AmrAntibiogramPanel panel = AmrFigures.antibiogram(rows, PANEL_VOCABULARIES, REFERENCE)
                    .panels()
                    .getFirst();
            assertThat(panel.organisms()).extracting(AmrAntibiogramRow::code).containsExactly(EC, KP);
            assertThat(panel.antibiotics())
                    .extracting(AmrAntibiogramAntibiotic::code)
                    .containsExactly("AMP", "CIP", "NIT", "FOS");
            for (AmrAntibiogramRow row : panel.organisms()) {
                assertThat(row.cells())
                        .extracting(AmrAntibiogramCell::antibiotic)
                        .containsExactly("AMP", "CIP", "NIT", "FOS");
            }
        }
    }

    /**
     * A current form version without panels lists no panel: every first isolate is unpanelled, and there is no
     * breakpoint edition and no illustrative panel. An empty period gives every panel without organisms.
     */
    @Test
    void aVersionWithoutPanelsListsNothingAndAnEmptyPeriodListsEveryPanel() {
        AmrFigures.Antibiogram none = AmrFigures.antibiogram(
                List.of(new AntibiogramRow(V2, KP, "URINE", null, true, 2, 0, 0, 0)), VOCABULARIES, REFERENCE);
        assertThat(none.panels()).isEmpty();
        assertThat(none.unpanelledFirstIsolates()).isEqualTo(2);
        assertThat(none.breakpoints()).isNull();
        assertThat(none.illustrativePanel()).isFalse();

        AmrFigures.Antibiogram empty = AmrFigures.antibiogram(List.of(), PANEL_VOCABULARIES, REFERENCE);
        assertThat(empty.panels())
                .extracting(AmrAntibiogramPanel::group)
                .containsExactly("ENTEROBACTERALES", "P_AERUGINOSA", "S_AUREUS");
        assertThat(empty.panels())
                .allSatisfy(panel -> assertThat(panel.organisms()).isEmpty());
        assertThat(empty.unpanelledFirstIsolates()).isZero();
        assertThat(empty.excludedNonUrine()).isZero();
        assertThat(empty.minimumTested()).isEqualTo(AmrFigures.MIN_ISOLATES);
    }

    /**
     * Refused: a row of a form version without a vocabulary; an antibiotic missing from the reference list; two
     * current versions; no version; rows that break their own shape.
     */
    @Test
    void inconsistentAntibiogramInputIsRefused() {
        UUID unknown = UUID.fromString("01900000-0000-7000-8000-00000000b099");
        assertThatThrownBy(() ->
                        AmrFigures.antibiogram(List.of(total(unknown, EC, "URINE", 1)), PANEL_VOCABULARIES, REFERENCE))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AmrFigures.antibiogram(
                        List.of(letters(AB3, EC, "URINE", "LNZ", 1, 0, 0)), PANEL_VOCABULARIES, REFERENCE))
                .isInstanceOf(IllegalStateException.class);
        Map<UUID, Vocabulary> twoCurrent = new java.util.HashMap<>(PANEL_VOCABULARIES);
        twoCurrent.put(unknown, new Vocabulary(unknown, 3, PANEL_ORGANISMS, ELIGIBLE, AntibioticPanels.NONE));
        assertThatThrownBy(() -> AmrFigures.antibiogram(List.of(), twoCurrent, REFERENCE))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AmrFigures.antibiogram(List.of(), Map.of(), REFERENCE))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new AntibiogramRow(AB3, EC, "URINE", null, false, 0, 1, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AntibiogramRow(AB3, EC, "URINE", "CIP", true, 1, 0, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AntibiogramRow(AB3, EC, "SPUTUM", null, true, 1, 0, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AntibiogramRow(AB3, EC, "URINE", "CIP", false, 0, -1, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AntibiogramRow(AB3, EC, "URINE", null, true, 1, 1, 0, 0))
                .as("no letters on a total row")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AntibiogramRow(AB3, EC, "URINE", "CIP", false, 1, 1, 0, 0))
                .as("no first isolates on an antibiotic row")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AmrAntibiogramCell("CIP", "PERCENT", 1, 1, 0, 0, null))
                .as("a PERCENT cell has a share")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AmrAntibiogramCell("CIP", "TOO_FEW_ISOLATES", 2, 1, 0, 0, null))
                .as("tested is S + I + R")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AmrAntibiogramCell("CIP", "TOO_FEW_ISOLATES", 1, 1, 0, 0, 1.0))
                .as("no share below the minimum")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * U3 reviews (privacy 2, Codex 1): the API record and the exports record refuse a share below the minimum, and a
     * minimum below 30 ({@code AmrSummaries.MIN_ISOLATES}): with a minimum of 30 a PERCENT cell with 29 tested is
     * refused and 30 and 31 are accepted; a minimum of 29 is refused even without any cell. The figures use the same
     * minimum.
     */
    @Test
    void theAntibiogramRecordsEnforceTheThirtyIsolateMinimum() {
        assertThat(AmrSummaries.MIN_ISOLATES).isEqualTo(30);
        assertThat(AmrFigures.MIN_ISOLATES).isEqualTo(AmrSummaries.MIN_ISOLATES);

        assertThatThrownBy(() -> response(30, 29))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("no share below the minimum tested");
        assertThat(response(30, 30).panels()).hasSize(1);
        assertThat(response(30, 31).panels()).hasSize(1);
        assertThatThrownBy(() -> response(29, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("minimumTested is below the AMR minimum");
        assertThatThrownBy(() -> response(1, 30))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("minimumTested is below the AMR minimum");

        assertThatThrownBy(() -> exported(30, 29))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("no share below the minimum tested");
        assertThat(exported(30, 30).panels()).hasSize(1);
        assertThat(exported(30, 31).panels()).hasSize(1);
        assertThatThrownBy(() -> exported(29, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("minimumTested is below the AMR minimum");
        assertThatThrownBy(() -> exported(1, 30))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("minimumTested is below the AMR minimum");
    }

    /**
     * The API record with {@code minimumTested}, and one PERCENT cell with {@code tested} first isolates, all S (none
     * when {@code tested} is 0).
     */
    private static AmrAntibiogramResponse response(int minimumTested, long tested) {
        List<AmrAntibiogramRow> rows = tested == 0
                ? List.of()
                : List.of(new AmrAntibiogramRow(
                        EC,
                        "Escherichia coli",
                        tested,
                        List.of(new AmrAntibiogramCell("CIP", "PERCENT", tested, tested, 0, 0, 1.0))));
        return new AmrAntibiogramResponse(
                "amr.antibiogram",
                "micro",
                new MetricResponse.Range(
                        LocalDate.of(2081, 3, 1),
                        LocalDate.of(2081, 3, 31),
                        31,
                        java.time.Instant.parse("2081-03-01T04:00:00Z"),
                        java.time.Instant.parse("2081-04-01T04:00:00Z"),
                        null),
                null,
                minimumTested,
                BREAKPOINTS,
                AWARE,
                true,
                0,
                0,
                List.of(new AmrAntibiogramPanel(
                        "ENTEROBACTERALES",
                        "Enterobacterales",
                        List.of(new AmrAntibiogramLabelPart("Enterobacterales", false)),
                        List.of(CIP),
                        rows)));
    }

    /** The exports record, built the same way as {@link #response}. */
    private static AmrSummaries.Antibiogram exported(int minimumTested, long tested) {
        List<AmrSummaries.AntibiogramRow> rows = tested == 0
                ? List.of()
                : List.of(new AmrSummaries.AntibiogramRow(
                        EC,
                        "Escherichia coli",
                        tested,
                        List.of(new AmrSummaries.AntibiogramCell("CIP", "PERCENT", tested, tested, 0, 0, 1.0))));
        return new AmrSummaries.Antibiogram(
                minimumTested,
                BREAKPOINTS,
                AWARE,
                true,
                0,
                0,
                List.of(new AmrSummaries.AntibiogramPanel(
                        "ENTEROBACTERALES",
                        "Enterobacterales",
                        List.of(new AmrSummaries.AntibiogramLabelPart("Enterobacterales", false)),
                        List.of(new AmrSummaries.AntibiogramAntibiotic("CIP", "Ciprofloxacin", "WATCH", false)),
                        rows)));
    }

    private static AntibiogramRow total(UUID version, String organism, String specimen, long firstIsolates) {
        return new AntibiogramRow(version, organism, specimen, null, true, firstIsolates, 0, 0, 0);
    }

    private static AntibiogramRow letters(
            UUID version, String organism, String specimen, String antibiotic, long s, long i, long r) {
        return new AntibiogramRow(version, organism, specimen, antibiotic, false, 0, s, i, r);
    }

    private static AmrAntibiogramCell cell(String antibiotic, String state, long s, long i, long r, Double share) {
        return new AmrAntibiogramCell(antibiotic, state, s + i + r, s, i, r, share);
    }

    /** The E. coli cell of {@code antibiotic} on the current Enterobacterales panel. */
    private static AmrAntibiogramCell ecoliCell(List<AntibiogramRow> rows, String antibiotic) {
        AmrAntibiogramRow ecoli = AmrFigures.antibiogram(rows, PANEL_VOCABULARIES, REFERENCE)
                .panels()
                .getFirst()
                .organisms()
                .getFirst();
        assertThat(ecoli.code()).isEqualTo(EC);
        return ecoli.cells().stream()
                .filter(cell -> cell.antibiotic().equals(antibiotic))
                .findFirst()
                .orElseThrow();
    }

    /** A fixed reference list for the figures, without a database. */
    private record ReferenceList(List<Antibiotic> list, String awareEdition) implements Antibiotics {

        @Override
        public java.util.Optional<Antibiotic> find(String code) {
            return list.stream()
                    .filter(antibiotic -> antibiotic.code().equals(code))
                    .findFirst();
        }
    }

    /** {@code total} sums the organisms' totals and each month's total their {@code byMonth}, field by field. */
    private static void assertSums(AmrFigures.Organisms figures) {
        SpecimenCounts total = ZERO;
        for (OrganismCounts organism : figures.organisms()) {
            total = total.plus(organism.total());
            assertThat(organism.byMonth()).hasSameSizeAs(figures.months());
        }
        assertThat(total).isEqualTo(figures.total());
        for (int i = 0; i < figures.months().size(); i++) {
            SpecimenCounts month = ZERO;
            for (OrganismCounts organism : figures.organisms()) {
                month = month.plus(organism.byMonth().get(i));
            }
            assertThat(month).isEqualTo(figures.months().get(i).total());
        }
    }

    private static OrganismIsolateRow organismRow(
            String month,
            String facility,
            String organism,
            String specimen,
            long firstOverall,
            long firstInSpecimen,
            long firstInMonth,
            long firstInSpecimenMonth) {
        return new OrganismIsolateRow(
                month,
                facility,
                organism.equals(KP) ? V2 : V1,
                organism,
                specimen,
                firstOverall,
                firstInSpecimen,
                firstInMonth,
                firstInSpecimenMonth);
    }

    private static SpecimenCounts counts(long all, long blood, long urine, long other) {
        return new SpecimenCounts(all, blood, urine, other);
    }

    // ---- helpers ----

    private static PhenotypeShare esbl(List<IsolateRow> rows) {
        return AmrFigures.priorityResistance(rows, VOCABULARIES).phenotypes().getFirst();
    }

    private static CultureRow culture(String month, String facility, String specimen, String category, long n) {
        return new CultureRow(month, facility, specimen, category, n);
    }

    private static IsolateRow isolate(UUID version, String organism, boolean screen, Set<String> phenotypes, long n) {
        return isolate("2001-01", "GPH", version, organism, screen, phenotypes, n);
    }

    private static IsolateRow isolate(
            String month,
            String facility,
            UUID version,
            String organism,
            boolean screen,
            Set<String> phenotypes,
            long n) {
        return new IsolateRow(month, facility, version, organism, screen, phenotypes, n);
    }

    private static void assertRate(
            Rate rate,
            long numerator,
            long denominator,
            Double expected,
            Double lower,
            Double upper,
            boolean lowConfidence) {
        assertThat(rate.numerator()).isEqualTo(numerator);
        assertThat(rate.denominator()).isEqualTo(denominator);
        if (expected == null) {
            assertThat(rate.rate()).isNull();
            assertThat(rate.lower()).isNull();
            assertThat(rate.upper()).isNull();
        } else {
            assertThat(rate.rate()).isCloseTo(expected, within(EPS));
            assertThat(rate.lower()).isCloseTo(lower, within(EPS));
            assertThat(rate.upper()).isCloseTo(upper, within(EPS));
        }
        assertThat(rate.lowConfidence()).isEqualTo(lowConfidence);
    }
}
