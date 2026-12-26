package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.Mockito.verifyNoInteractions;

import gy.gov.moh.nphrl.labplatform.LoggingPins;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.analytics.AmrSummaries;
import gy.gov.moh.nphrl.labplatform.analytics.ReportingPeriods;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrAntibiogramResponse.AmrAntibiogramAntibiotic;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrAntibiogramResponse.AmrAntibiogramCell;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrAntibiogramResponse.AmrAntibiogramLabelPart;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrAntibiogramResponse.AmrAntibiogramPanel;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrAntibiogramResponse.AmrAntibiogramRow;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricResponse.AmrPoint;
import gy.gov.moh.nphrl.labplatform.config.Antibiotics;
import gy.gov.moh.nphrl.labplatform.config.Antibiotics.Antibiotic;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code GET /api/v1/metrics/amr.antibiogram} of plan S3b.13 against PostgreSQL (tests first; acceptance rows 10 to
 * 14 and 16 to 18): the one grouping-sets statement and the figures on hand-checked Microbiology cultures with their
 * susceptibility results, written with plain SQL as result entry stores them (letters in the attributes and in
 * {@code result_isolate_susceptibility}). Exact answers nationally and per facility; the first isolate (a second
 * isolate adds nothing, ties, urine then blood); the fewer-than-30 rule; urine-only letters on other specimens;
 * facilities summing to the national answer and an inactive facility counting nationally only; agreement with
 * {@code amr.top_organisms}; errors; isolation (the Admin 403, other departments 404, before any AMR query or facility
 * lookup; another department's letters never counted); and no identifiers in the answer or the logs.
 *
 * <p><b>Dates.</b> Each test uses its own far-future year (2071 to 2078), which no other test of this database uses,
 * so every expected figure is hand-computable. The opt-in timing (row 39) uses 2079 for its bulk fixture and deletes it
 * afterwards.
 *
 * <p>Synthetic only: coded patients, standard organism and antibiotic vocabulary, illustrative facility codes. Figures
 * only: nothing here names an antibiotic as a choice or orders antibiotics by their figures (D51).
 */
@ExtendWith(OutputCaptureExtension.class)
class AmrAntibiogramIT extends MetricsApiSupport {

    static final UUID MICRO = SeededDepartments.MICRO_ID;
    static final String MICRO_CODE = SeededDepartments.MICRO_CODE;
    static final String MICRO_HEAD = "micro.head";
    static final String MICRO_ENTRY = "micro.entry";
    static final String ANTIBIOGRAM = "amr.antibiogram";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String EC = "ESCHERICHIA_COLI";
    private static final String KP = "KLEBSIELLA_PNEUMONIAE";
    private static final String SA = "STAPHYLOCOCCUS_AUREUS";
    private static final String CANDIDA = "CANDIDA_ALBICANS";

    /** The current culture form's panels (culture v3), in its order. */
    private static final List<String> GROUPS =
            List.of("ENTEROBACTERALES", "P_AERUGINOSA", "A_BAUMANNII", "S_AUREUS", "E_FAECALIS_FAECIUM");

    private static final List<String> ENTEROBACTERALES =
            List.of("AMP", "CXM", "CAZ", "IPM", "GEN", "AMK", "CIP", "NOR", "SXT", "NIT", "FOS");

    /** Row 39: the warm median target of {@code amr.antibiogram}, 180 days, every facility. */
    private static final long ANTIBIOGRAM_TARGET_MILLIS = 500;

    private static final int WARM_UP_REQUESTS = 3;
    private static final int TIMED_REQUESTS = 9;

    /** The bulk fixture's cultures a day (the seed has about 585 a month, about 19 a day). */
    private static final int BULK_CULTURES_PER_DAY = 24;

    /** The synthetic seed's letter rows (S3b.13 U4a: 7,401 on 927 of 1,205 isolates); the bulk writes more. */
    private static final int BULK_MINIMUM_LETTERS = 7_401;

    /** Well below the bulk fixture's first-isolate letters (about 11,000): the answer is known to count them. */
    private static final long BULK_MINIMUM_TESTED = 5_000;

    /** Blood (45%), urine (35%) and other organisms, weighted by repetition, as in AmrOrganismsIT's bulk fixture. */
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
            "PSEUDOMONAS_AERUGINOSA",
            "ENTEROBACTER_CLOACAE",
            "ACINETOBACTER_BAUMANNII",
            "ENTEROCOCCUS_FAECALIS",
            "SALMONELLA_SPP",
            "STREPTOCOCCUS_PNEUMONIAE",
            CANDIDA,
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
            "ENTEROCOCCUS_FAECALIS",
            "ENTEROBACTER_CLOACAE",
            "PSEUDOMONAS_AERUGINOSA",
            "CITROBACTER_FREUNDII",
            "MORGANELLA_MORGANII",
            "KLEBSIELLA_OXYTOCA");

    private static final List<String> BULK_OTHER = List.of(
            SA,
            SA,
            SA,
            SA,
            SA,
            "PSEUDOMONAS_AERUGINOSA",
            "PSEUDOMONAS_AERUGINOSA",
            EC,
            EC,
            KP,
            KP,
            "STREPTOCOCCUS_PYOGENES",
            "PROTEUS_MIRABILIS",
            "ENTEROBACTER_CLOACAE");

    /**
     * The bulk organisms' groups, as the current culture form's {@code x-enum-groups} gives them; organisms of the
     * group {@code OTHER} have no panel and are left out.
     */
    private static final Map<String, String> BULK_GROUPS = Map.ofEntries(
            Map.entry(EC, "ENTEROBACTERALES"),
            Map.entry(KP, "ENTEROBACTERALES"),
            Map.entry("KLEBSIELLA_OXYTOCA", "ENTEROBACTERALES"),
            Map.entry("ENTEROBACTER_CLOACAE", "ENTEROBACTERALES"),
            Map.entry("CITROBACTER_FREUNDII", "ENTEROBACTERALES"),
            Map.entry("PROTEUS_MIRABILIS", "ENTEROBACTERALES"),
            Map.entry("MORGANELLA_MORGANII", "ENTEROBACTERALES"),
            Map.entry("SERRATIA_MARCESCENS", "ENTEROBACTERALES"),
            Map.entry("SALMONELLA_SPP", "ENTEROBACTERALES"),
            Map.entry("PSEUDOMONAS_AERUGINOSA", "P_AERUGINOSA"),
            Map.entry("ACINETOBACTER_BAUMANNII", "A_BAUMANNII"),
            Map.entry(SA, "S_AUREUS"),
            Map.entry("ENTEROCOCCUS_FAECALIS", "E_FAECALIS_FAECIUM"));

    private static final Pattern PATIENT_CODE = Pattern.compile("P-[23456789ABCDEFGHJKMNPQRSTUVWXYZ]{6}");
    private static final Pattern ACCESSION = Pattern.compile("NPHRL-\\d{6}-\\d{4}");

    @Autowired
    private AmrMetricsService amr;

    @Autowired
    private Antibiotics antibiotics;

    @Autowired
    private AmrSummaries amrSummaries;

    @Autowired
    private ReportingPeriods reportingPeriods;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private UUID cultureTest;

    @BeforeEach
    void cultureTest() {
        cultureTest = testId(MICRO, "culture");
    }

    /** One isolate of a culture: its organism and its letters, antibiotic code to S, I or R. */
    private record Isolate(String organism, Map<String, String> letters) {}

    /** An isolate with the given code and letter pairs, in that order. */
    private static Isolate isolate(String organism, String... codesAndLetters) {
        Map<String, String> letters = new LinkedHashMap<>();
        for (int i = 0; i < codesAndLetters.length; i += 2) {
            letters.put(codesAndLetters[i], codesAndLetters[i + 1]);
        }
        return new Isolate(organism, letters);
    }

    // ---- the hand-checked fixture (rows 10, 11, 12 and 13) ----

    /**
     * The main fixture in March of {@code year}, every isolate in a culture of its own unless stated:
     *
     * <ul>
     *   <li>P1 to P30: E. coli in urine at GPH (1 to 30 March in turn). CIP: P1 to P20 S, P21 to P30 R. NIT: P1 to P28 S,
     *       P29 I, P30 none.
     *   <li>P1 again: a second E. coli in urine at NARH on 31 March with CIP R: not a first isolate, adds nothing,
     *       nationally or at NARH.
     *   <li>P31: E. coli in blood at NARH with CIP S and NIT S: CIP counts; NIT is urine only, so it counts nowhere but
     *       in excludedNonUrine.
     *   <li>P32: E. coli in urine at GPH without letters: a first isolate, in no cell.
     *   <li>P33: E. coli in urine at GPH on 2 March, then in blood at GPH on 5 March with NIT S: counts once (the urine
     *       one), and the blood letter is not a first isolate's.
     *   <li>P40: K. pneumoniae in blood at NARH with CIP S.
     *   <li>P41: S. aureus in a wound at GPH with OXA R.
     *   <li>P42: Candida albicans in blood at NARH (no panel).
     * </ul>
     *
     * Nationally: E. coli 33 first isolates; CIP tested 31 (P1 to P20 and P31 S, P21 to P30 R), 21 / 31; NIT tested 29
     * (28 S, 1 I), too few; excludedNonUrine 1; K. pneumoniae 1 (CIP 1 S; AMP and FOS not on its panel); S. aureus 1
     * (OXA 1 R); 1 unpanelled first isolate.
     */
    private void mainFixture(int year) {
        for (int p = 1; p <= 30; p++) {
            List<String> letters = new ArrayList<>(List.of("CIP", p <= 20 ? "S" : "R"));
            if (p <= 29) {
                letters.addAll(List.of("NIT", p <= 28 ? "S" : "I"));
            }
            UUID patient = patient();
            culture(day(year, 3, p), patient, "GPH", "URINE", isolate(EC, letters.toArray(String[]::new)));
            if (p == 1) {
                culture(day(year, 3, 31), patient, "NARH", "URINE", isolate(EC, "CIP", "R"));
            }
        }
        culture(day(year, 3, 6), patient(), "NARH", "BLOOD", isolate(EC, "CIP", "S", "NIT", "S"));
        culture(day(year, 3, 7), patient(), "GPH", "URINE", isolate(EC));
        UUID p33 = patient();
        culture(day(year, 3, 2), p33, "GPH", "URINE", isolate(EC));
        culture(day(year, 3, 5), p33, "GPH", "BLOOD", isolate(EC, "NIT", "S"));
        culture(day(year, 3, 8), patient(), "NARH", "BLOOD", isolate(KP, "CIP", "S"));
        culture(day(year, 3, 9), patient(), "GPH", "OTHER", isolate(SA, "OXA", "R"));
        culture(day(year, 3, 10), patient(), "NARH", "BLOOD", isolate(CANDIDA));
    }

    private static String mainPeriod(int year) {
        return "from=" + LocalDate.of(year, 3, 1) + "&to=" + LocalDate.of(year, 3, 31);
    }

    /**
     * Rows 10, 11 and 12: the exact answer nationally, worked by hand from {@link #mainFixture}: every panel of the
     * current form in its order (empty ones included), the organisms in the form's order, the cells in the panel's
     * order with names and AWaRe groups from the reference list, every state, the counts and shares, the urine-only
     * rule and excludedNonUrine.
     */
    @Test
    void exactFiguresFromAHandCheckedFixture() {
        mainFixture(2071);

        AmrAntibiogramResponse national = antibiogram(MICRO_HEAD, mainPeriod(2071), null);

        assertThat(national.metric()).isEqualTo("amr.antibiogram");
        assertThat(national.department()).isEqualTo(MICRO_CODE);
        assertThat(national.facility()).isNull();
        assertThat(national.range().firstDay()).isEqualTo(LocalDate.of(2071, 3, 1));
        assertThat(national.range().lastDay()).isEqualTo(LocalDate.of(2071, 3, 31));
        assertThat(national.range().days()).isEqualTo(31);
        assertThat(national.minimumTested()).isEqualTo(30);
        assertThat(national.breakpoints()).isEqualTo("CLSI M100, 36th edition");
        assertThat(national.awareEdition()).isEqualTo("WHO AWaRe classification, 2025");
        assertThat(national.illustrativePanel()).isTrue();
        assertThat(national.unpanelledFirstIsolates()).as("P42's Candida").isEqualTo(1);
        assertThat(national.excludedNonUrine()).as("P31's blood NIT").isEqualTo(1);

        assertThat(national.panels()).extracting(AmrAntibiogramPanel::group).containsExactlyElementsOf(GROUPS);
        assertThat(national.panels())
                .extracting(AmrAntibiogramPanel::label)
                .containsExactly(
                        "Enterobacterales",
                        "Pseudomonas aeruginosa",
                        "Acinetobacter baumannii complex",
                        "Staphylococcus aureus",
                        "Enterococcus faecalis and E. faecium");
        assertThat(national.panels().get(2).labelParts())
                .containsExactly(
                        new AmrAntibiogramLabelPart("Acinetobacter baumannii", true),
                        new AmrAntibiogramLabelPart(" complex", false));
        assertThat(national.panels().get(4).labelParts())
                .containsExactly(
                        new AmrAntibiogramLabelPart("Enterococcus faecalis", true),
                        new AmrAntibiogramLabelPart(" and ", false),
                        new AmrAntibiogramLabelPart("E. faecium", true));
        for (AmrAntibiogramPanel panel : national.panels()) {
            for (AmrAntibiogramAntibiotic column : panel.antibiotics()) {
                Antibiotic reference = antibiotics.find(column.code()).orElseThrow();
                assertThat(column.name())
                        .as("names come from the reference list")
                        .isEqualTo(reference.name());
                assertThat(column.awareGroup()).isEqualTo(reference.awareGroup());
                assertThat(column.urineOnly())
                        .as(column.code())
                        .isEqualTo(Set.of("NIT", "NOR", "FOS").contains(column.code()));
            }
        }

        AmrAntibiogramPanel enterobacterales = national.panels().get(0);
        assertThat(enterobacterales.antibiotics())
                .extracting(AmrAntibiogramAntibiotic::code)
                .containsExactlyElementsOf(ENTEROBACTERALES);
        assertThat(enterobacterales.antibiotics().get(10))
                .isEqualTo(new AmrAntibiogramAntibiotic("FOS", "Fosfomycin (oral)", "WATCH", true));
        assertThat(enterobacterales.organisms())
                .extracting(AmrAntibiogramRow::code)
                .containsExactly(EC, KP);

        AmrAntibiogramRow ecoli = enterobacterales.organisms().get(0);
        assertThat(ecoli.name()).isEqualTo("Escherichia coli");
        assertThat(ecoli.firstIsolates()).as("P1 to P33 once each").isEqualTo(33);
        Map<String, AmrAntibiogramCell> ecoliCells = cells(ecoli);
        assertThat(ecoliCells.get("CIP")).isEqualTo(cell("CIP", "PERCENT", 21, 0, 10, 21.0 / 31));
        assertThat(ecoliCells.get("CIP").susceptibleShare()).isCloseTo(0.677419, within(1e-6));
        assertThat(ecoliCells.get("NIT"))
                .as("urine only: 29 urine letters; P31's and P33's blood letters are not counted")
                .isEqualTo(cell("NIT", "TOO_FEW_ISOLATES", 28, 1, 0, null));
        for (String code : List.of("AMP", "CXM", "CAZ", "IPM", "GEN", "AMK", "NOR", "SXT", "FOS")) {
            assertThat(ecoliCells.get(code)).isEqualTo(cell(code, "NO_RESULTS", 0, 0, 0, null));
        }

        AmrAntibiogramRow klebsiella = enterobacterales.organisms().get(1);
        assertThat(klebsiella.firstIsolates()).isEqualTo(1);
        Map<String, AmrAntibiogramCell> kpCells = cells(klebsiella);
        assertThat(kpCells.get("AMP")).isEqualTo(cell("AMP", "NOT_ON_PANEL", 0, 0, 0, null));
        assertThat(kpCells.get("FOS")).isEqualTo(cell("FOS", "NOT_ON_PANEL", 0, 0, 0, null));
        assertThat(kpCells.get("CIP")).isEqualTo(cell("CIP", "TOO_FEW_ISOLATES", 1, 0, 0, null));

        assertThat(national.panels().get(1).organisms()).isEmpty();
        assertThat(national.panels().get(2).organisms()).isEmpty();
        assertThat(national.panels().get(4).organisms()).isEmpty();
        AmrAntibiogramPanel aureus = national.panels().get(3);
        assertThat(aureus.antibiotics())
                .extracting(AmrAntibiogramAntibiotic::code)
                .containsExactly("OXA", "CIP", "SXT", "ERY", "CLI", "VAN", "LNZ");
        assertThat(aureus.organisms()).singleElement().satisfies(row -> {
            assertThat(row.code()).isEqualTo(SA);
            assertThat(row.firstIsolates()).isEqualTo(1);
            assertThat(row.cells().get(0)).isEqualTo(cell("OXA", "TOO_FEW_ISOLATES", 0, 0, 1, null));
        });
    }

    /**
     * Row 13: deduplicated nationally first. At GPH: P1 to P30, P32 and P33 (32 first isolates), CIP 30 tested (20 S,
     * 10 R), a share from exactly 30; P1's later isolate at NARH counts nowhere. At NARH: P31 only for E. coli (CIP 1 S,
     * and its NIT letter in excludedNonUrine), P40's K. pneumoniae and P42's Candida. Every active facility's answer
     * sums to the national one, field by field.
     */
    @Test
    void facilitiesAreDeduplicatedNationallyFirstAndSumToTheNationalAnswer() {
        mainFixture(2072);
        String period = mainPeriod(2072);

        AmrAntibiogramResponse gph = antibiogram(MICRO_ENTRY, period, "GPH");
        assertThat(gph.facility()).isEqualTo("GPH");
        AmrAntibiogramRow gphEcoli = row(gph, EC);
        assertThat(gphEcoli.firstIsolates()).isEqualTo(32);
        assertThat(cells(gphEcoli).get("CIP")).isEqualTo(cell("CIP", "PERCENT", 20, 0, 10, 20.0 / 30));
        assertThat(cells(gphEcoli).get("NIT")).isEqualTo(cell("NIT", "TOO_FEW_ISOLATES", 28, 1, 0, null));
        assertThat(gph.excludedNonUrine()).isZero();
        assertThat(gph.unpanelledFirstIsolates()).isZero();
        assertThat(gph.panels().get(0).organisms())
                .extracting(AmrAntibiogramRow::code)
                .containsExactly(EC);

        AmrAntibiogramResponse narh = antibiogram(MICRO_HEAD, period, "NARH");
        AmrAntibiogramRow narhEcoli = row(narh, EC);
        assertThat(narhEcoli.firstIsolates())
                .as("P1's later isolate adds nothing at NARH")
                .isEqualTo(1);
        assertThat(cells(narhEcoli).get("CIP")).isEqualTo(cell("CIP", "TOO_FEW_ISOLATES", 1, 0, 0, null));
        assertThat(cells(narhEcoli).get("NIT")).isEqualTo(cell("NIT", "NO_RESULTS", 0, 0, 0, null));
        assertThat(narh.excludedNonUrine()).isEqualTo(1);
        assertThat(narh.unpanelledFirstIsolates()).isEqualTo(1);
        assertThat(row(narh, KP).firstIsolates()).isEqualTo(1);

        AmrAntibiogramResponse national = antibiogram(MICRO_HEAD, period, null);
        List<AmrAntibiogramResponse> facilityAnswers = new ArrayList<>();
        for (String facility : activeFacilities()) {
            AmrAntibiogramResponse answer = antibiogram(MICRO_HEAD, period, facility);
            assertThat(answer.panels())
                    .as("%s: every panel, in order", facility)
                    .extracting(AmrAntibiogramPanel::group)
                    .containsExactlyElementsOf(GROUPS);
            facilityAnswers.add(answer);
        }
        assertThat(sumOf(facilityAnswers)).isEqualTo(flatten(national));
    }

    /**
     * Row 13, second case: the main fixture plus one E. coli urine isolate with CIP S from a facility made inactive and
     * one from a sample without a facility, each of a new patient. Both count nationally (E. coli 35, CIP tested 33)
     * and in no active facility's answer, so the active facilities' sum falls short by exactly those two; the inactive
     * facility itself is 404 "Facility not found.".
     */
    @Test
    void anInactiveFacilityAndNoFacilityCountNationallyOnly() throws Exception {
        mainFixture(2073);
        culture(day(2073, 3, 15), patient(), "BRH", "URINE", isolate(EC, "CIP", "S"));
        culture(day(2073, 3, 16), patient(), null, "URINE", isolate(EC, "CIP", "S"));
        String period = mainPeriod(2073);

        jdbc.sql("UPDATE facility SET active = false WHERE code = 'BRH'").update();
        try {
            AmrAntibiogramResponse national = antibiogram(MICRO_HEAD, period, null);
            assertThat(row(national, EC).firstIsolates()).isEqualTo(35);
            assertThat(cells(row(national, EC)).get("CIP")).isEqualTo(cell("CIP", "PERCENT", 23, 0, 10, 23.0 / 33));

            List<String> active = activeFacilities();
            assertThat(active).doesNotContain("BRH");
            List<AmrAntibiogramResponse> facilityAnswers = new ArrayList<>();
            for (String facility : active) {
                facilityAnswers.add(antibiogram(MICRO_HEAD, period, facility));
            }
            Map<String, Long> expected = new LinkedHashMap<>(flatten(national));
            for (String field : List.of(
                    "ENTEROBACTERALES/" + EC + "/firstIsolates",
                    "ENTEROBACTERALES/" + EC + "/CIP/tested",
                    "ENTEROBACTERALES/" + EC + "/CIP/susceptible")) {
                assertThat(expected).containsKey(field);
                expected.merge(field, -2L, Long::sum);
            }
            assertThat(sumOf(facilityAnswers)).isEqualTo(expected);
            assertProblem(
                    antibiogramAt(MICRO_HEAD, "department=micro&" + period + "&facility=BRH"),
                    404,
                    "Facility not found.");
        } finally {
            jdbc.sql("UPDATE facility SET active = true WHERE code = 'BRH'").update();
        }
    }

    /**
     * Row 11, ties, in March 2074:
     *
     * <ul>
     *   <li>P1: two urine cultures received at the same instant with E. coli, the lower result id at GPH with CIP S,
     *       the higher at NARH (stored first) with CIP R: the lower id is the first isolate, so CIP is 1 S and NARH has
     *       nothing;
     *   <li>P2: one blood culture at WDRH listing K. pneumoniae twice, position 1 without letters and position 2 with
     *       CIP R: the lowest position is the first isolate, so K. pneumoniae counts once and CIP has no results;
     *   <li>P3: E. coli in urine at GPH on 2 March without letters, then in blood at GPH on 4 March with CIP S: counts
     *       once (urine then blood), in no CIP cell.
     * </ul>
     */
    @Test
    void tiesGoToTheEarliestThenTheLowerResultIdThenThePosition() {
        UUID p1 = patient();
        UUID base = UUID.randomUUID();
        long even = base.getLeastSignificantBits() & 0x0FFF_FFFF_FFFF_FFFEL;
        UUID lower = new UUID(base.getMostSignificantBits(), even);
        UUID higher = new UUID(base.getMostSignificantBits(), even + 1);
        Instant same = guyana(LocalDate.of(2074, 3, 10), 10, 0);
        culture(higher, same, p1, "NARH", "URINE", isolate(EC, "CIP", "R"));
        culture(lower, same, p1, "GPH", "URINE", isolate(EC, "CIP", "S"));
        culture(day(2074, 3, 12), patient(), "WDRH", "BLOOD", isolate(KP), isolate(KP, "CIP", "R"));
        UUID p3 = patient();
        culture(day(2074, 3, 2), p3, "GPH", "URINE", isolate(EC));
        culture(day(2074, 3, 4), p3, "GPH", "BLOOD", isolate(EC, "CIP", "S"));
        String period = "from=2074-03-01&to=2074-03-31";

        AmrAntibiogramResponse national = antibiogram(MICRO_HEAD, period, null);
        assertThat(row(national, EC).firstIsolates()).isEqualTo(2);
        assertThat(cells(row(national, EC)).get("CIP")).isEqualTo(cell("CIP", "TOO_FEW_ISOLATES", 1, 0, 0, null));
        assertThat(row(national, KP).firstIsolates()).isEqualTo(1);
        assertThat(cells(row(national, KP)).get("CIP")).isEqualTo(cell("CIP", "NO_RESULTS", 0, 0, 0, null));

        assertThat(antibiogram(MICRO_HEAD, period, "NARH").panels())
                .as("the higher result id counts nowhere")
                .allSatisfy(panel -> assertThat(panel.organisms()).isEmpty());
        assertThat(cells(row(antibiogram(MICRO_HEAD, period, "GPH"), EC)).get("CIP"))
                .isEqualTo(cell("CIP", "TOO_FEW_ISOLATES", 1, 0, 0, null));
    }

    /**
     * Row 14: each listed organism's firstIsolates equals {@code amr.top_organisms} for that organism, range and
     * facility, and every first isolate of {@code amr.top_organisms} is either listed or unpanelled; nationally and at
     * each facility of the fixture.
     */
    @Test
    void agreesWithTopOrganisms() {
        mainFixture(2075);
        String period = mainPeriod(2075);
        for (String facility : java.util.Arrays.asList(null, "GPH", "NARH")) {
            assertAgreesWithTopOrganisms(antibiogram(MICRO_HEAD, period, facility), period);
        }
    }

    // ---- the exports API (row 21's interface; plan "For exports") ----

    /**
     * {@code AmrSummaries.antibiogram} (what {@code exports} reads for the PDF's third page) copies the API's answer
     * field by field, nationally and for a facility, in the caller's REPEATABLE READ snapshot; and it refuses as
     * {@code culturesByMonth} does: an unknown department 404, the Admin 403 (also with an unknown facility, access
     * first), another department's head 404, an unknown facility 404, a results department an
     * {@link IllegalStateException}, and outside a REPEATABLE READ transaction an {@link IllegalStateException} from the
     * SQL. No share is given below the minimum (the fixture's NIT cell, 29 tested).
     */
    @Test
    void theExportsApiCopiesTheAnswerFieldByFieldAndRefusesAsTheOthersDo() {
        mainFixture(2078);
        LocalDate first = LocalDate.of(2078, 3, 1);
        LocalDate last = LocalDate.of(2078, 3, 31);
        List<FieldError> errors = new ArrayList<>();
        ReportingPeriods.Period period = reportingPeriods.parse(null, first.toString(), last.toString(), errors);
        assertThat(errors).isEmpty();

        for (String user : List.of(MICRO_HEAD, DIRECTOR)) {
            for (String facility : java.util.Arrays.asList(null, "GPH", "NARH")) {
                AmrSummaries.Antibiogram copied =
                        withinSnapshot(user, () -> amrSummaries.antibiogram(MICRO, period, facility));
                AmrAntibiogramResponse answer = antibiogram(user, mainPeriod(2078), facility);
                assertThat(copied).as("%s %s", user, facility).isEqualTo(copy(answer));
            }
        }
        AmrSummaries.Antibiogram national =
                withinSnapshot(MICRO_HEAD, () -> amrSummaries.antibiogram(MICRO, period, null));
        AmrSummaries.AntibiogramCell nit =
                national.panels().get(0).organisms().get(0).cells().get(9);
        assertThat(nit.antibiotic()).isEqualTo("NIT");
        assertThat(nit.state()).isEqualTo("TOO_FEW_ISOLATES");
        assertThat(nit.tested()).isEqualTo(29);
        assertThat(nit.susceptibleShare()).as("no share below 30 tested").isNull();
        assertThat(national.panels().get(0).organisms().get(0).cells().get(6).susceptibleShare())
                .isCloseTo(21.0 / 31, within(1e-12));

        record Case(String user, UUID department, String facility, Class<? extends Throwable> type) {}
        for (Case refused : List.of(
                new Case(MICRO_HEAD, UUID.randomUUID(), null, ErrorResponseException.class),
                new Case(ADMIN, MICRO, null, AccessDeniedException.class),
                new Case(ADMIN, MICRO, "NOPE", AccessDeniedException.class),
                new Case(HAEM_CHEM_HEAD, MICRO, null, ErrorResponseException.class),
                new Case(MICRO_HEAD, MICRO, "NOPE", ErrorResponseException.class),
                new Case(DIRECTOR, HAEM_CHEM, null, IllegalStateException.class))) {
            Throwable thrown = catchThrowable(() -> withinSnapshot(
                    refused.user(), () -> amrSummaries.antibiogram(refused.department(), period, refused.facility())));
            assertThat(thrown).as(refused.toString()).isInstanceOf(refused.type());
        }
        assertThat(catchThrowable(() -> as(MICRO_HEAD, () -> amrSummaries.antibiogram(MICRO, period, null))))
                .as("outside a REPEATABLE READ transaction")
                .isInstanceOf(IllegalStateException.class);
    }

    /** The answer as {@code AmrSummaries} should copy it, field by field. */
    private static AmrSummaries.Antibiogram copy(AmrAntibiogramResponse answer) {
        return new AmrSummaries.Antibiogram(
                answer.minimumTested(),
                answer.breakpoints(),
                answer.awareEdition(),
                answer.illustrativePanel(),
                answer.unpanelledFirstIsolates(),
                answer.excludedNonUrine(),
                answer.panels().stream()
                        .map(panel -> new AmrSummaries.AntibiogramPanel(
                                panel.group(),
                                panel.label(),
                                panel.labelParts().stream()
                                        .map(part -> new AmrSummaries.AntibiogramLabelPart(part.text(), part.italic()))
                                        .toList(),
                                panel.antibiotics().stream()
                                        .map(column -> new AmrSummaries.AntibiogramAntibiotic(
                                                column.code(), column.name(), column.awareGroup(), column.urineOnly()))
                                        .toList(),
                                panel.organisms().stream()
                                        .map(row -> new AmrSummaries.AntibiogramRow(
                                                row.code(),
                                                row.name(),
                                                row.firstIsolates(),
                                                row.cells().stream()
                                                        .map(cell -> new AmrSummaries.AntibiogramCell(
                                                                cell.antibiotic(),
                                                                cell.state(),
                                                                cell.tested(),
                                                                cell.susceptible(),
                                                                cell.intermediate(),
                                                                cell.resistant(),
                                                                cell.susceptibleShare()))
                                                        .toList()))
                                        .toList()))
                        .toList());
    }

    private <T> T withinSnapshot(String user, java.util.function.Supplier<T> work) {
        TransactionTemplate snapshot = new TransactionTemplate(transactionManager);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return as(user, () -> snapshot.execute(status -> work.get()));
    }

    // ---- errors (row 17) ----

    /**
     * Row 17: the field errors together in one 400 with fixed messages, the same as the other AMR metrics give; the
     * Admin with an unknown facility is 403 (access before the facility); an unknown and an inactive facility are 404
     * "Facility not found."; a department without cultures is 404. Nothing sent is echoed.
     */
    @Test
    void errorsAreProblemDetailsAndAccessIsCheckedBeforeTheFacility() throws Exception {
        String period = "from=2076-03-01&to=2076-03-31";
        String tooLong = "X".repeat(65);

        JsonNode together = assertProblem(antibiogramAt(MICRO_HEAD, "range=5d&facility=" + tooLong), 400, null);
        assertThat(fields(together)).containsExactlyInAnyOrder("department", "facility", "range");
        assertThat(together.toString()).doesNotContain(tooLong).doesNotContain("5d");
        for (String query : List.of(
                "range=5d&facility=" + tooLong,
                "department=" + tooLong + "&" + period,
                "department=micro&from=2076-03-31&to=2076-03-01",
                "department=micro&range=7d&from=2076-03-01",
                "department=micro&to=2076-03-01",
                "department=micro&from=2076-03-01&to=2078-03-31")) {
            JsonNode antibiogram = assertProblem(antibiogramAt(MICRO_HEAD, query), 400, null);
            JsonNode top = assertProblem(metric(MICRO_HEAD, "amr.top_organisms", query), 400, null);
            assertThat(antibiogram.get("errors")).as(query).isNotEmpty();
            assertThat(antibiogram.get("errors")).as(query).isEqualTo(top.get("errors"));
        }

        MvcResult adminNope = antibiogramAt(ADMIN, "department=micro&" + period + "&facility=NOPE");
        assertProblem(adminNope, 403, null);
        assertThat(body(adminNope)).as("the facility code sent is not echoed").doesNotContain("NOPE");
        MvcResult unknownFacility = antibiogramAt(MICRO_HEAD, "department=micro&" + period + "&facility=ZZZZ");
        assertProblem(unknownFacility, 404, "Facility not found.");
        assertThat(body(unknownFacility)).doesNotContain("ZZZZ");
        jdbc.sql("UPDATE facility SET active = false WHERE code = 'FWH'").update();
        try {
            assertProblem(
                    antibiogramAt(DIRECTOR, "department=micro&" + period + "&facility=FWH"),
                    404,
                    "Facility not found.");
        } finally {
            jdbc.sql("UPDATE facility SET active = true WHERE code = 'FWH'").update();
        }
        assertProblem(
                antibiogramAt(DIRECTOR, "department=haem-chem&" + period),
                404,
                "This department has no culture results.");
        assertThat(antibiogramOk(DIRECTOR, period + "&facility=FWH")
                        .get("facility")
                        .asString())
                .isEqualTo("FWH");
    }

    // ---- isolation (row 16) ----

    /**
     * Row 16: the Admin 403 and every Haem/Chem and Serology login 404, with no facility and with a known and an unknown
     * facility code, with the same body for every variant, before any AMR query and before any facility lookup; an
     * unknown department 404; the Director and Microbiology's users 200. Letters on another department's isolates (the
     * same patient's Haem/Chem result recorded ORGANISM_ISOLATED with an isolate and letters, in the same days) never
     * enter a count; they are deleted afterwards.
     */
    @Test
    void theAdminIsForbiddenOtherDepartmentsGetNotFoundAndOtherDepartmentsLettersNeverCount() throws Exception {
        UUID p1 = patient();
        culture(day(2077, 3, 5), p1, "GPH", "URINE", isolate(KP, "CIP", "S"));
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        UUID foreignSample = fixtures.sample(HAEM_CHEM, p1, accessionNo(), guyana(LocalDate.of(2077, 3, 3), 9, 0));
        UUID foreignResult = UUID.randomUUID();
        UUID haemTest = testId(HAEM_CHEM, "glucose");
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, interpretation, status, entered_by, entered_at, released_at)
                        SELECT :id, :sample, :department, t.id, t.current_form_schema_id, :receivedAt,
                               'ORGANISM_ISOLATED', 'ENTERED', :enteredBy, :receivedAt, :receivedAt
                          FROM test_definition t WHERE t.id = :test
                        """)
                .param("id", foreignResult)
                .param("sample", foreignSample)
                .param("department", HAEM_CHEM)
                .param("test", haemTest)
                .param("receivedAt", SqlFixtures.utc(guyana(LocalDate.of(2077, 3, 3), 9, 0)))
                .param("enteredBy", userId(ADMIN))
                .update();
        UUID foreignIsolate = fixtures.resultIsolate(HAEM_CHEM, foreignResult, 1);
        jdbc.sql("""
                        INSERT INTO result_isolate_susceptibility (id, isolate_id, department_id, antibiotic_code,
                                                                   interpretation)
                        VALUES (:id1, :isolate, :department, 'CIP', 'R'), (:id2, :isolate, :department, 'GEN', 'R')
                        """)
                .param("id1", UUID.randomUUID())
                .param("id2", UUID.randomUUID())
                .param("isolate", foreignIsolate)
                .param("department", HAEM_CHEM)
                .update();
        try {
            assertIsolation();
        } finally {
            jdbc.sql("DELETE FROM result_isolate_susceptibility WHERE isolate_id = :id")
                    .param("id", foreignIsolate)
                    .update();
            jdbc.sql("DELETE FROM result_isolate WHERE id = :id")
                    .param("id", foreignIsolate)
                    .update();
            jdbc.sql("DELETE FROM result WHERE id = :id")
                    .param("id", foreignResult)
                    .update();
            jdbc.sql("DELETE FROM sample WHERE id = :id")
                    .param("id", foreignSample)
                    .update();
        }
    }

    private void assertIsolation() throws Exception {
        String period = "department=micro&from=2077-03-01&to=2077-03-31";
        List<String> variants = List.of("", "&facility=GPH", "&facility=ZZZZ");
        Map<String, Integer> refused = new LinkedHashMap<>();
        refused.put(ADMIN, 403);
        for (String user : List.of(HAEM_CHEM_HEAD, HAEM_CHEM_ENTRY, SEROLOGY_HEAD, SEROLOGY_ENTRY)) {
            refused.put(user, 404);
        }
        for (Map.Entry<String, Integer> caller : refused.entrySet()) {
            JsonNode first = null;
            for (String variant : variants) {
                MvcResult response = antibiogramAt(caller.getKey(), period + variant);
                JsonNode problem = assertProblem(
                        response, caller.getValue(), caller.getValue() == 404 ? "Department not found." : null);
                assertThat(body(response)).doesNotContain("ZZZZ");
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
                antibiogramAt(MICRO_HEAD, "department=nope&from=2077-03-01&to=2077-03-31"),
                404,
                "Department not found.");
        verifyNoInteractions(amrMetricsJdbc);
        verifyNoInteractions(facilities);

        for (String user : List.of(DIRECTOR, MICRO_HEAD, MICRO_ENTRY)) {
            for (String facility : List.of("", "&facility=GPH")) {
                JsonNode answer = antibiogramOk(user, "from=2077-03-01&to=2077-03-31" + facility);
                JsonNode enterobacterales = answer.at("/panels/0");
                assertThat(enterobacterales.get("organisms").size()).as(user).isEqualTo(1);
                assertThat(enterobacterales.at("/organisms/0/code").asString()).isEqualTo(KP);
                assertThat(enterobacterales.at("/organisms/0/firstIsolates").asLong())
                        .as("%s%s: the other department's isolate is not counted", user, facility)
                        .isEqualTo(1);
                JsonNode cip = enterobacterales.at("/organisms/0/cells/6");
                assertThat(cip.get("antibiotic").asString()).isEqualTo("CIP");
                assertThat(cip.get("tested").asLong())
                        .as("%s%s: the other department's letters are not counted", user, facility)
                        .isEqualTo(1);
                assertThat(cip.get("susceptible").asLong()).isEqualTo(1);
                assertThat(cip.get("resistant").asLong()).isZero();
                assertThat(enterobacterales.at("/organisms/0/cells/4/tested").asLong())
                        .as("GEN")
                        .isZero();
            }
        }
    }

    // ---- no identifiers (row 18) ----

    /**
     * Row 18: the JSON property names are exactly the records'; no patient code, accession number, patient, result,
     * sample, form version, isolate or letter id, and no value matching the patient-code or accession patterns, in any
     * answer (three users, national and one facility); and the requests write no log line naming the endpoint, with
     * the application's and Spring's loggers at DEBUG none naming an identifier.
     */
    @Test
    void responsesCarryNoIdentifiersAndRequestsWriteNoLogLine(CapturedOutput output) throws Exception {
        String patientCode = patientCode();
        String accession = accessionNo();
        UUID patient = patient(patientCode);
        UUID result = culture(
                UUID.randomUUID(),
                accession,
                guyana(LocalDate.of(2077, 6, 5), 9, 0),
                patient,
                "GPH",
                "BLOOD",
                isolate(KP, "CIP", "S"),
                isolate(EC, "CIP", "R", "GEN", "S"));
        List<String> identifiers =
                new ArrayList<>(List.of(patientCode, accession, patient.toString(), result.toString()));
        identifiers.addAll(jdbc.sql("""
                        SELECT CAST(r.sample_id AS text) FROM result r WHERE r.id = :id
                        UNION ALL SELECT CAST(r.form_schema_id AS text) FROM result r WHERE r.id = :id
                        UNION ALL SELECT CAST(i.id AS text) FROM result_isolate i WHERE i.result_id = :id
                        UNION ALL SELECT CAST(t.id AS text) FROM result_isolate_susceptibility t
                                    JOIN result_isolate i ON i.id = t.isolate_id WHERE i.result_id = :id
                        """).param("id", result).query(String.class).list());
        assertThat(identifiers)
                .as("4 known, the sample, the form version, 2 isolates, 3 letters")
                .hasSize(11);
        String period = "from=2077-06-01&to=2077-06-30";
        for (String user : List.of(DIRECTOR, MICRO_HEAD, MICRO_ENTRY)) {
            tokenFor(user);
        }

        List<String> answers = new ArrayList<>();
        int logStart = output.getAll().length();
        for (String user : List.of(DIRECTOR, MICRO_HEAD, MICRO_ENTRY)) {
            for (String facility : List.of("", "&facility=GPH")) {
                JsonNode answer = antibiogramOk(user, period + facility);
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
            answers.add(antibiogramOk(MICRO_HEAD, period).toString());
        }
        String debugLogs = output.getAll().substring(debugStart);

        assertThat(answers.get(0)).as("the scan covered the fixture").contains("\"firstIsolates\":1");
        for (String text : answers) {
            for (String identifier : identifiers) {
                assertThat(text).doesNotContain(identifier);
            }
            assertThat(PATIENT_CODE.matcher(text).find()).as(text).isFalse();
            assertThat(ACCESSION.matcher(text).find()).as(text).isFalse();
        }
        assertThat(quietLogs)
                .as("no log line per request")
                .doesNotContain("amr.antibiogram")
                .doesNotContain("AmrMetrics")
                .doesNotContain("AmrAntibiogram");
        for (String identifier : identifiers) {
            assertThat(quietLogs).doesNotContain(identifier);
            assertThat(debugLogs).doesNotContain(identifier);
        }
    }

    /** The JSON property names of every object in the answer are exactly the records'. */
    private static void assertPropertyNames(JsonNode answer) {
        assertThat(names(answer))
                .containsExactlyInAnyOrder(
                        "metric",
                        "department",
                        "range",
                        "facility",
                        "minimumTested",
                        "breakpoints",
                        "awareEdition",
                        "illustrativePanel",
                        "unpanelledFirstIsolates",
                        "excludedNonUrine",
                        "panels");
        assertThat(names(answer.get("range")))
                .containsExactlyInAnyOrder("firstDay", "lastDay", "days", "from", "to", "preset");
        assertThat(answer.get("panels")).hasSize(GROUPS.size());
        for (JsonNode panel : answer.get("panels")) {
            assertThat(names(panel))
                    .containsExactlyInAnyOrder("group", "label", "labelParts", "antibiotics", "organisms");
            for (JsonNode part : panel.get("labelParts")) {
                assertThat(names(part)).containsExactlyInAnyOrder("text", "italic");
            }
            for (JsonNode antibiotic : panel.get("antibiotics")) {
                assertThat(names(antibiotic)).containsExactlyInAnyOrder("code", "name", "awareGroup", "urineOnly");
            }
            for (JsonNode organism : panel.get("organisms")) {
                assertThat(names(organism)).containsExactlyInAnyOrder("code", "name", "firstIsolates", "cells");
                for (JsonNode cell : organism.get("cells")) {
                    assertThat(names(cell))
                            .containsExactlyInAnyOrder(
                                    "antibiotic",
                                    "state",
                                    "tested",
                                    "susceptible",
                                    "intermediate",
                                    "resistant",
                                    "susceptibleShare");
                }
            }
        }
    }

    private static Set<String> names(JsonNode node) {
        return new HashSet<>(node.propertyNames());
    }

    // ---- warm timing (row 39, opt-in) ----

    /**
     * Row 39 (D72), the opt-in local performance check: {@code amr.antibiogram} over 180 days, every facility, answers
     * with a warm median under {@value #ANTIBIOGRAM_TARGET_MILLIS} ms over {@value #TIMED_REQUESTS} requests over HTTP
     * (MockMvc: security, controller, service, SQL and JSON), after {@value #WARM_UP_REQUESTS} untimed ones. Opt-in like
     * the other local performance checks (D26), because shared CI runners give unreliable timings:
     * {@code ./mvnw -B verify -Dit.test=AmrAntibiogramIT -Dlabplatform.perf=true}. Each request and the median are
     * written to {@code target/amr-timing/antibiogram-180d-warm.txt}.
     *
     * <p>This class's database holds only small fixtures (the seeded figures are checked in {@code MicroSeedIT}), so,
     * as {@code AmrOrganismsIT}'s timing does, the test writes a bulk fixture of its own above the synthetic seed's
     * Microbiology volume ({@link #bulkFixture}: more cultures and more letter rows than the seed's 7,401) in 2079 (a
     * year no other test uses), and deletes it again afterwards, so no other test of this database ever sees it. The
     * answer is checked against {@code amr.top_organisms} and must hold shares, so the timed requests are known to count
     * the bulk fixture's isolates and letters.
     */
    @Test
    @EnabledIfSystemProperty(named = "labplatform.perf", matches = "true")
    void aWarmHalfYearNationalAnswerTakesUnderHalfASecondLocally() throws Exception {
        LocalDate first = LocalDate.of(2079, 5, 21);
        LocalDate last = first.plusDays(179);
        String period = "from=" + first + "&to=" + last;
        tokenFor(MICRO_HEAD);
        BulkFixture bulk = bulkFixture(first, 180);
        try {
            bulk.analyze();
            assertThat(bulk.letters())
                    .as("more letter rows than the synthetic seed's 7,401 (S3b.13 U4a)")
                    .isGreaterThan(BULK_MINIMUM_LETTERS);
            AmrAntibiogramResponse answer = antibiogram(MICRO_HEAD, period, null);
            assertThat(answer.range().days()).isEqualTo(180);
            assertThat(answer.facility()).isNull();
            assertAgreesWithTopOrganisms(answer, period);
            List<AmrAntibiogramCell> answerCells = answer.panels().stream()
                    .flatMap(panel -> panel.organisms().stream())
                    .flatMap(row -> row.cells().stream())
                    .toList();
            long tested =
                    answerCells.stream().mapToLong(AmrAntibiogramCell::tested).sum();
            assertThat(tested)
                    .as("the bulk fixture's first-isolate letters are in the answer")
                    .isGreaterThan(BULK_MINIMUM_TESTED);
            assertThat(answerCells)
                    .as("shares are given over the half year")
                    .anyMatch(cell -> cell.state().equals(AmrAntibiogramResponse.PERCENT));

            for (int i = 0; i < WARM_UP_REQUESTS; i++) {
                antibiogramOk(MICRO_HEAD, period);
            }
            List<Long> millis = new ArrayList<>();
            List<String> lines = new ArrayList<>();
            lines.add("amr.antibiogram, 180 days, every facility (" + period + "): " + bulk.cultures() + " cultures, "
                    + bulk.isolates() + " isolates, " + bulk.letters() + " letters, " + bulk.patients()
                    + " patients, " + tested + " first-isolate letters counted; " + WARM_UP_REQUESTS
                    + " untimed requests first");
            for (int i = 1; i <= TIMED_REQUESTS; i++) {
                long start = System.nanoTime();
                MvcResult result = antibiogramAt(MICRO_HEAD, "department=micro&" + period);
                long elapsed = (System.nanoTime() - start) / 1_000_000;
                assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(200);
                millis.add(elapsed);
                lines.add("request " + i + ": " + elapsed + " ms");
            }
            long median = millis.stream().sorted().toList().get(TIMED_REQUESTS / 2);
            lines.add("median of " + TIMED_REQUESTS + ": " + median + " ms (target under " + ANTIBIOGRAM_TARGET_MILLIS
                    + " ms)");
            Path file = Path.of("target", "amr-timing", "antibiogram-180d-warm.txt");
            Files.createDirectories(file.getParent());
            Files.write(file, lines, StandardCharsets.UTF_8);
            lines.forEach(line -> System.out.println("[amr timing] " + line));

            assertThat(median)
                    .as("warm median of %d amr.antibiogram requests in ms (%s)", TIMED_REQUESTS, millis)
                    .isLessThan(ANTIBIOGRAM_TARGET_MILLIS);
        } finally {
            bulk.delete();
        }
        assertThat(jdbc.sql("SELECT count(*) FROM sample WHERE received_at >= :from AND received_at < :to")
                        .param("from", guyana(first, 0, 0).atOffset(ZoneOffset.UTC))
                        .param("to", guyana(last.plusDays(1), 0, 0).atOffset(ZoneOffset.UTC))
                        .query(Long.class)
                        .single())
                .as("the bulk fixture is gone again")
                .isZero();
    }

    /**
     * The timing's bulk fixture is written in one transaction (Codex review of U7): a failure part-way, here injected
     * after the patients, samples, results and isolates and before the letters, rolls back everything already written,
     * so no 2079 row is left in the database this class shares with the others. Runs without the perf flag (a week of
     * the fixture).
     */
    @Test
    void aBulkFixtureThatFailsPartWayLeavesNoRowBehind() {
        LocalDate first = LocalDate.of(2079, 5, 21);
        // The dated rows must be none at all: no other test uses this year. The fixture's patients are found by the ids
        // it wrote (S3.6 polish): random patient codes of other tests share the fixture's code format.
        assertThat(bulkRowsIn2079()).as("nothing in 2079 before").isZero();
        AtomicReference<String[]> fixturePatients = new AtomicReference<>();
        long[] writtenBeforeTheFailure = {0, 0};

        Throwable thrown = catchThrowable(() -> bulkFixture(first, 7, patientIds -> {
            fixturePatients.set(patientIds);
            writtenBeforeTheFailure[0] = bulkRowsIn2079();
            writtenBeforeTheFailure[1] = patientsWithIds(patientIds);
            throw new IllegalStateException("injected before the letters");
        }));

        assertThat(thrown).isInstanceOf(IllegalStateException.class).hasMessage("injected before the letters");
        assertThat(writtenBeforeTheFailure[0])
                .as("the earlier inserts had written dated rows inside the transaction")
                .isPositive();
        assertThat(fixturePatients.get()).as("the fixture's patients").isNotEmpty();
        assertThat(writtenBeforeTheFailure[1])
                .as("every patient of the fixture had been written inside the transaction")
                .isEqualTo(fixturePatients.get().length);
        assertThat(bulkRowsIn2079()).as("rolled back: no 2079 row left").isZero();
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
    private long bulkRowsIn2079() {
        return jdbc.sql("""
                        SELECT (SELECT count(*) FROM sample WHERE received_at >= :from AND received_at < :to)
                             + (SELECT count(*) FROM result WHERE received_at >= :from AND received_at < :to)
                             + (SELECT count(*) FROM result_isolate i JOIN result r ON r.id = i.result_id
                                 WHERE r.received_at >= :from AND r.received_at < :to)
                             + (SELECT count(*) FROM result_isolate_susceptibility t
                                  JOIN result_isolate i ON i.id = t.isolate_id JOIN result r ON r.id = i.result_id
                                 WHERE r.received_at >= :from AND r.received_at < :to)
                        """)
                .param("from", guyana(LocalDate.of(2079, 1, 1), 0, 0).atOffset(ZoneOffset.UTC))
                .param("to", guyana(LocalDate.of(2080, 1, 1), 0, 0).atOffset(ZoneOffset.UTC))
                .query(Long.class)
                .single();
    }

    /** What {@link #bulkFixture} wrote, and how to delete it again. */
    private record BulkFixture(
            JdbcClient jdbc, String[] patientIds, String[] sampleIds, String[] resultIds, int isolates, int letters) {

        int cultures() {
            return resultIds.length;
        }

        int patients() {
            return patientIds.length;
        }

        /** Fresh planner statistics for the written tables (after the fixture's commit; ANALYZE writes no row). */
        void analyze() {
            jdbc.sql("ANALYZE patient, sample, result, result_isolate, result_isolate_susceptibility")
                    .update();
        }

        /** Deletes the letters, isolates, results, samples and patients, in that order (the foreign keys restrict). */
        void delete() {
            jdbc.sql("""
                            DELETE FROM result_isolate_susceptibility
                             WHERE isolate_id IN (SELECT id FROM result_isolate
                                                   WHERE result_id = ANY(CAST(:ids AS uuid[])))
                            """).param("ids", resultIds).update();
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
     * synthetic seed's volume (row 39's timing), built as {@code AmrOrganismsIT}'s bulk fixture is:
     * {@value #BULK_CULTURES_PER_DAY} cultures a day between 07:30 and 13:15, 45% blood (one in seven isolated), 35%
     * urine (nine in twenty isolated) and 20% wounds (one in two isolated), the other cultures NO_GROWTH; every tenth
     * isolated culture with a second organism; 15% of cultures from a patient seen 37 cultures earlier (as the seed
     * reuses patients); facilities in turn over the active ones. Seven isolates in eight of an organism
     * with a panel carry letters (the seed: 927 of 1,205) for every antibiotic of its group's panel as the current form
     * lists it (read from the API's own answer), the urine-only ones on urine isolates only, about 80% S, 10% I and 10%
     * R; the organisms' panel exclusions are not left out, so excluded pairs add letter rows the form would refuse,
     * which only makes the fixture heavier. The letters are written as result entry stores them, in the attributes and
     * as {@code result_isolate_susceptibility} rows, set-based (one statement per table), all in one transaction: a
     * failure part-way rolls back every row already inserted, so either the whole fixture exists (and the caller
     * deletes it in {@code finally}) or none of it does.
     */
    private BulkFixture bulkFixture(LocalDate first, int days) {
        return bulkFixture(first, days, patientIds -> {});
    }

    /**
     * {@link #bulkFixture(LocalDate, int)}, running {@code beforeLetters} inside its transaction before the letters,
     * with the ids of the patients the fixture wrote.
     */
    private BulkFixture bulkFixture(LocalDate first, int days, Consumer<String[]> beforeLetters) {
        Map<String, List<AmrAntibiogramAntibiotic>> panels = new HashMap<>();
        for (AmrAntibiogramPanel panel :
                antibiogram(MICRO_HEAD, "from=" + first + "&to=" + first, null).panels()) {
            panels.put(panel.group(), panel.antibiotics());
        }
        assertThat(panels.keySet()).as("the current form's panels").containsExactlyInAnyOrderElementsOf(GROUPS);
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
        List<String> isolateIds = new ArrayList<>();
        List<String> isolateResults = new ArrayList<>();
        List<String> isolatePositions = new ArrayList<>();
        List<String> isolateOrganisms = new ArrayList<>();
        List<String> letterIsolates = new ArrayList<>();
        List<String> letterCodes = new ArrayList<>();
        List<String> letterValues = new ArrayList<>();
        int isolated = 0;
        int panelled = 0;
        // Codes other tests' random patients already hold are skipped (the codes are unique).
        Set<String> taken = new HashSet<>(jdbc.sql("SELECT patient_code FROM patient WHERE patient_code LIKE 'P-ZX%'")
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
                    StringBuilder next = new StringBuilder("P-ZX");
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
            accessions[i] = "NPHRL-%s-%04d".formatted(day.format(DateTimeFormatter.ofPattern("yyMMdd")), 8_000 + slot);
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
                    String organism = found.get(position);
                    String isolateId = UUID.randomUUID().toString();
                    ObjectNode entry = entries.addObject();
                    entry.put("organism", organism);
                    entry.put("screen_complete", true);
                    entry.putArray("phenotypes");
                    isolateIds.add(isolateId);
                    isolateResults.add(resultIds[i]);
                    isolatePositions.add(Integer.toString(position + 1));
                    isolateOrganisms.add(organism);
                    List<AmrAntibiogramAntibiotic> panel = panels.get(BULK_GROUPS.get(organism));
                    if (panel == null) {
                        continue;
                    }
                    if (panelled++ % 8 == 7) {
                        continue;
                    }
                    ObjectNode letters = entry.putObject("susceptibility");
                    for (int column = 0; column < panel.size(); column++) {
                        AmrAntibiogramAntibiotic antibiotic = panel.get(column);
                        if (antibiotic.urineOnly() && !specimen.equals("URINE")) {
                            continue;
                        }
                        int draw = (i * 31 + column * 7 + position) % 10;
                        String letter = draw < 8 ? "S" : draw == 8 ? "I" : "R";
                        letters.put(antibiotic.code(), letter);
                        letterIsolates.add(isolateId);
                        letterCodes.add(antibiotic.code());
                        letterValues.add(letter);
                    }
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
            jdbc.sql("""
                        INSERT INTO result_isolate (id, result_id, department_id, position, organism_code,
                                                    screen_complete, phenotypes)
                        SELECT CAST(id AS uuid), CAST(result AS uuid), :department, CAST(position AS smallint),
                               organism, true, CAST('{}' AS text[])
                          FROM unnest(CAST(:ids AS text[]), CAST(:results AS text[]), CAST(:positions AS text[]),
                                      CAST(:organisms AS text[])) AS i(id, result, position, organism)
                        """)
                    .param("ids", isolateIds.toArray(String[]::new))
                    .param("results", isolateResults.toArray(String[]::new))
                    .param("positions", isolatePositions.toArray(String[]::new))
                    .param("organisms", isolateOrganisms.toArray(String[]::new))
                    .param("department", MICRO)
                    .update();
            beforeLetters.accept(patientIds.toArray(String[]::new));
            jdbc.sql("""
                        INSERT INTO result_isolate_susceptibility (id, isolate_id, department_id, antibiotic_code,
                                                                   interpretation)
                        SELECT gen_random_uuid(), CAST(isolate AS uuid), :department, code, letter
                          FROM unnest(CAST(:isolates AS text[]), CAST(:codes AS text[]), CAST(:letters AS text[]))
                               AS t(isolate, code, letter)
                        """)
                    .param("isolates", letterIsolates.toArray(String[]::new))
                    .param("codes", letterCodes.toArray(String[]::new))
                    .param("letters", letterValues.toArray(String[]::new))
                    .param("department", MICRO)
                    .update();
        });
        return new BulkFixture(
                jdbc,
                patientIds.toArray(String[]::new),
                sampleIds,
                resultIds,
                isolateOrganisms.size(),
                letterCodes.size());
    }

    // ---- assertions ----

    /**
     * Each listed organism's firstIsolates equals {@code amr.top_organisms} (grouped by organism) for the same range
     * and facility, and the listed organisms plus the unpanelled first isolates equal its value.
     */
    private void assertAgreesWithTopOrganisms(AmrAntibiogramResponse answer, String period) {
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
        String name = answer.facility() == null ? "national" : answer.facility();
        Map<String, Long> topCounts = new HashMap<>();
        for (AmrPoint point : top.series()) {
            topCounts.put(point.key(), point.value().count());
        }
        long listed = 0;
        for (AmrAntibiogramPanel panel : answer.panels()) {
            for (AmrAntibiogramRow row : panel.organisms()) {
                assertThat(row.firstIsolates())
                        .as("%s %s", name, row.code())
                        .isEqualTo(topCounts.getOrDefault(row.code(), 0L));
                listed += row.firstIsolates();
            }
        }
        assertThat(listed + answer.unpanelledFirstIsolates())
                .as(name)
                .isEqualTo(top.value().count());
        assertThat(top.value().count()).as("%s: the fixture is counted", name).isPositive();
    }

    /** Every count of an answer, by name: per organism its first isolates and per cell its counts; and the notes. */
    private static Map<String, Long> flatten(AmrAntibiogramResponse answer) {
        Map<String, Long> fields = new LinkedHashMap<>();
        fields.put("unpanelledFirstIsolates", answer.unpanelledFirstIsolates());
        fields.put("excludedNonUrine", answer.excludedNonUrine());
        for (AmrAntibiogramPanel panel : answer.panels()) {
            for (AmrAntibiogramRow row : panel.organisms()) {
                String prefix = panel.group() + "/" + row.code() + "/";
                fields.put(prefix + "firstIsolates", row.firstIsolates());
                for (AmrAntibiogramCell cell : row.cells()) {
                    fields.put(prefix + cell.antibiotic() + "/tested", cell.tested());
                    fields.put(prefix + cell.antibiotic() + "/susceptible", cell.susceptible());
                    fields.put(prefix + cell.antibiotic() + "/intermediate", cell.intermediate());
                    fields.put(prefix + cell.antibiotic() + "/resistant", cell.resistant());
                }
            }
        }
        return fields;
    }

    /** The answers' counts summed by name. */
    private static Map<String, Long> sumOf(List<AmrAntibiogramResponse> answers) {
        Map<String, Long> sum = new LinkedHashMap<>();
        for (AmrAntibiogramResponse answer : answers) {
            flatten(answer).forEach((field, value) -> sum.merge(field, value, Long::sum));
        }
        return sum;
    }

    private static AmrAntibiogramRow row(AmrAntibiogramResponse answer, String organism) {
        return answer.panels().stream()
                .flatMap(panel -> panel.organisms().stream())
                .filter(row -> row.code().equals(organism))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no organism " + organism));
    }

    private static Map<String, AmrAntibiogramCell> cells(AmrAntibiogramRow row) {
        Map<String, AmrAntibiogramCell> cells = new LinkedHashMap<>();
        row.cells().forEach(cell -> cells.put(cell.antibiotic(), cell));
        return cells;
    }

    private static AmrAntibiogramCell cell(String antibiotic, String state, long s, long i, long r, Double share) {
        return new AmrAntibiogramCell(antibiotic, state, s + i + r, s, i, r, share);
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

    private UUID culture(Instant receivedAt, UUID patient, String facility, String specimen, Isolate... isolates) {
        return culture(UUID.randomUUID(), receivedAt, patient, facility, specimen, isolates);
    }

    private UUID culture(
            UUID resultId, Instant receivedAt, UUID patient, String facility, String specimen, Isolate... isolates) {
        return culture(resultId, accessionNo(), receivedAt, patient, facility, specimen, isolates);
    }

    /**
     * A Microbiology sample (of {@code facility}, or none when null) and its culture result recorded ORGANISM_ISOLATED
     * on the current form version with its isolates (each screened, no phenotype) and their letters, as result entry
     * stores them (S3b.4, S3b.13): the letters in the attributes ({@code isolates[n].susceptibility}, absent without
     * letters) and as {@code result_isolate_susceptibility} rows. An {@code OTHER} specimen is a wound.
     */
    private UUID culture(
            UUID resultId,
            String accession,
            Instant receivedAt,
            UUID patient,
            String facility,
            String specimen,
            Isolate... isolates) {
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
        for (Isolate isolate : isolates) {
            ObjectNode entry = entries.addObject();
            entry.put("organism", isolate.organism());
            entry.put("screen_complete", true);
            entry.putArray("phenotypes");
            if (!isolate.letters().isEmpty()) {
                ObjectNode letters = entry.putObject("susceptibility");
                isolate.letters().forEach(letters::put);
            }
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
        for (int i = 0; i < isolates.length; i++) {
            UUID isolateId = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO result_isolate (id, result_id, department_id, position, organism_code,
                                                        screen_complete, phenotypes)
                            VALUES (:id, :result, :department, CAST(:position AS smallint), :organism, true,
                                    CAST('{}' AS text[]))
                            """)
                    .param("id", isolateId)
                    .param("result", resultId)
                    .param("department", MICRO)
                    .param("position", i + 1)
                    .param("organism", isolates[i].organism())
                    .update();
            for (Map.Entry<String, String> letter : isolates[i].letters().entrySet()) {
                jdbc.sql("""
                                INSERT INTO result_isolate_susceptibility (id, isolate_id, department_id,
                                                                           antibiotic_code, interpretation)
                                VALUES (:id, :isolate, :department, :antibiotic, :letter)
                                """)
                        .param("id", UUID.randomUUID())
                        .param("isolate", isolateId)
                        .param("department", MICRO)
                        .param("antibiotic", letter.getKey())
                        .param("letter", letter.getValue())
                        .update();
            }
        }
        return resultId;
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

    /** {@code amr.antibiogram} through the service as {@code username}, for a custom {@code from=..&to=..} period. */
    private AmrAntibiogramResponse antibiogram(String username, String period, String facility) {
        Map<String, String> parameters = parameters(period);
        return as(
                username,
                () -> amr.antibiogram(MICRO_CODE, null, parameters.get("from"), parameters.get("to"), facility));
    }

    private static Map<String, String> parameters(String period) {
        Map<String, String> parameters = new LinkedHashMap<>();
        for (String pair : period.split("&")) {
            String[] parts = pair.split("=", 2);
            parameters.put(parts[0], parts[1]);
        }
        return parameters;
    }

    /** {@code GET /api/v1/metrics/amr.antibiogram?<query>} as {@code username}. */
    private MvcResult antibiogramAt(String username, String query) throws Exception {
        return metric(username, ANTIBIOGRAM, query);
    }

    /** The answer for Microbiology over HTTP, which must be 200. */
    private JsonNode antibiogramOk(String username, String query) throws Exception {
        return metricOk(username, ANTIBIOGRAM, "department=micro&" + query);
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

    private static String body(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString();
    }

    private static List<String> fields(JsonNode problem) {
        List<String> fields = new ArrayList<>();
        problem.get("errors").forEach(error -> fields.add(error.get("field").asString()));
        return fields;
    }
}
