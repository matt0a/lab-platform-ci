package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.accessioning.AccessionNumbers;
import gy.gov.moh.nphrl.labplatform.config.Facilities;
import gy.gov.moh.nphrl.labplatform.config.Facilities.Facility;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Panel;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Vocabulary;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Patient;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Result;
import gy.gov.moh.nphrl.labplatform.seed.internal.MicroSeedData.Isolate;
import gy.gov.moh.nphrl.labplatform.seed.internal.MicroSeedData.LetterTest;
import gy.gov.moh.nphrl.labplatform.seed.internal.MicroSeedData.MicroSample;
import gy.gov.moh.nphrl.labplatform.seed.internal.MicroSeedData.Susceptibility;
import gy.gov.moh.nphrl.labplatform.seed.internal.SeedJdbc.SyntheticFacility;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.random.RandomGenerator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Generates 180 days of made-up Microbiology registrations and cultures (plan S3b.8, D62, D65, D66) in memory and
 * without a database, so it can be tested directly. <b>Every parameter here is invented</b> (D62): nothing is
 * calibrated against NPHRL's records, spreadsheets or questionnaire answers. Deterministic for the seed, the anchor and
 * the cutoff (S2.14), with random streams of its own ({@code micro/...}), so the clinical and QC data are unchanged.
 *
 * <ul>
 *   <li><b>Volumes</b> (D65, believable rather than chart-filling): a base of {@value #BASE_LOW}-{@value #BASE_HIGH}
 *       cultures per weekday, times the clinical seed's Haem/Chem day factors (Mon 1.1, Tue-Thu 1.0, Fri 0.95;
 *       Saturday 25% and Sunday 10% of the day's base). One culture per sample.
 *   <li><b>Facilities</b> ({@link #FACILITY_WEIGHTS}, D66): the three busiest senders are made up ({@link #MADE_UP}:
 *       "Demo Hospital A (made-up)" 29%, "Demo Hospital B (made-up)" 23%, "Demo Health Centre C (made-up)" 10%, codes
 *       under {@code DEMO-}, created by the seed where it runs) and carry every planted story; the ten real facilities
 *       of {@code config/facilities.json} share the other 38% (GPH 8% down to MDRH 1%) and one parameter set, with
 *       nothing that stands out. The made-up facilities' regions are arbitrary (A in region 4, B in 3, C in 5). Every
 *       sample names an active facility; patients mostly live in their facility's region.
 *   <li><b>Specimens</b>: blood 45%, urine 35%, other 20% (wound, body fluid, ear, eye, tissue, upper respiratory,
 *       other site).
 *   <li><b>Categories</b>: {@value #REJECTED_SHARE} rejected. Blood-culture contamination is a <b>quota</b>, not a
 *       draw (D66): per facility, over its performed blood cultures in order of receipt, a culture is "possible
 *       contamination" whenever a running total of its quota per culture crosses the next whole number:
 *       {@value #CONTAMINATION_STORY_PER_100}/100 at the contamination story's facility,
 *       {@value #CONTAMINATION_MADE_UP_PER_100}/100 at the other two made-up facilities and
 *       {@value #CONTAMINATION_REAL_PER_100} at every real facility (S3b.8 privacy review, round 2: a single
 *       contaminated culture at a small real hospital would read as, say, "1 of 9 = 11%" in a short view). Every
 *       facility's rate over the 180 days is within one culture of its quota. Among the others,
 *       blood 14% organism isolated (else no growth), urine 45% isolated, other specimens 50% isolated; the rest no
 *       growth, insignificant or mixed growth. Isolate yield about 0.32 (floor 0.28-0.38).
 *   <li><b>Isolates</b>: one to three per positive culture (distinct organisms), drawn from an organism mix per
 *       specimen in which Enterobacterales are about 60% of isolates (floor 50%); the resistance screen is complete on
 *       {@value #SCREEN_COMPLETE} of isolates (floor 80%), and only then are phenotypes recorded, only eligible ones:
 *       ESBL in E. coli 12%, K. pneumoniae 20%, other Enterobacterales 5%; MBL in P. aeruginosa 4% and
 *       A. baumannii 8%; MRSA 25% and inducible clindamycin resistance 10% in S. aureus; VRE in E. faecalis 1% and
 *       E. faecium 10%. No CRE outside the planted stories.
 *   <li><b>Susceptibility results</b> (S3b.13, D106; letters only, no MIC), from their own stream
 *       ({@value #AST_STREAM}), drawn after the planted stories, so every other value is unchanged. For every isolate,
 *       in draft order, whose screen is complete and whose organism group has a panel in the culture form
 *       ({@code x-panels}, read through the form's {@link Vocabulary}): one uniform draw per antibiotic of the group
 *       panel, in panel order, whatever happens to it next, so the stream's position depends only on the isolate list.
 *       <b>Precedence, one rule:</b> first the panel decides which codes get a letter at all (on the group panel, not
 *       excluded for the organism, and, for a urine-only code, only on a urine isolate); only then does a rate or a
 *       forced outcome apply, and only to those codes. So a seeded culture never holds a letter the culture form would
 *       refuse. The letter is S when the draw is below the profile's rate ({@link #RATES}, invented, D62); otherwise I
 *       with a quarter of the remaining probability and R with the rest ({@link #NEVER_INTERMEDIATE} never get I). The
 *       isolate's profile follows its organism and phenotypes ({@link #profile}); the phenotypes then force R
 *       ({@link #FORCED}), and {@link #SAME_AS} copies one code's letter to another. Unscreened isolates and organisms
 *       without a panel get no letter. The letters are written in the culture's {@code attributes} (each isolate's
 *       {@code susceptibility}, keys in panel order, left out when the isolate has none) and as rows
 *       ({@link MicroSeedData#susceptibilities()}), as result entry writes both; from stage 7's M7.3 each isolate with
 *       letters also gets a letters test ({@link MicroSeedData#letterTests()}), its id from a stream of its own
 *       ({@value #AST_TEST_ID_STREAM}), so every other id is unchanged.
 *   <li><b>Planted stories</b>, all at made-up facilities (each planted culture <i>replaces</i> a positive blood or
 *       urine culture already drawn for that day at that facility: its organism, phenotype and patient change, never the
 *       number of cultures; each sits on a new patient with no other sample, so first-isolate deduplication never
 *       removes it; a contaminated culture is never one):
 *       <ol>
 *         <li><b>ESBL rise</b> at {@value #ESBL_FACILITY}: {@value #ESBL_PLANTS} ESBL Klebsiella pneumoniae over the
 *             last 60 days (days {@value #ESBL_FROM_DAY}-179), on a rising ramp, so ESBL among the facility's screened
 *             Enterobacterales and its K. pneumoniae count both rise;
 *         <li><b>CRE cluster</b> at {@value #CRE_FACILITY}: {@link #CRE_CLUSTER_DAYS} K. pneumoniae with CRE within days
 *             {@value #CRE_FIRST_DAY}-{@value #CRE_LAST_DAY} (21 days), plus one sporadic CRE at each of the other two
 *             made-up facilities ({@link #SPORADIC_CRE});
 *         <li><b>Contamination</b>: the higher contamination quota at {@value #CONTAMINATION_FACILITY}.
 *       </ol>
 *   <li><b>Times</b> (Guyana): received weekdays 07:30-15:00, weekends 08:00-12:00, more in the morning (as the clinical
 *       seed); collected 0-12 h before. Turnaround: rejected 1-4 h; negative blood cultures 5 days; positive or
 *       contaminated blood about 54 h; urine about 36 h; other specimens about 60 h. Entry is release (D8). A culture
 *       whose release would fall on the anchor day or later is <b>pending</b> (unreleased). Its entry time is its
 *       release time, but no later than a minute before the cutoff, unless it was received within the last 90 minutes
 *       before the cutoff, where the minimum wins: it is never entered earlier than its own 15-90 minutes after receipt
 *       (drawn per culture), and a culture whose minimum falls after the cutoff is not written yet. In formula:
 *       {@code entered = max(receipt + 15-90 min, min(release, cutoff - 1 min))} (S3b.8 review: a pending culture's
 *       final category is not entered half an hour after receipt unless it arrived on the anchor day). Pending from the
 *       anchor day on, not after it as in the clinical seed: cultures take days, so a run during the anchor day would
 *       otherwise leave out, by the cutoff, cultures received up to five days earlier, and those days would look short.
 *       The cutoff only changes the entry time of pending cultures and leaves out anchor-day rows; ids, values and
 *       every released culture never depend on it.
 *   <li><b>Patients</b>: coded {@code P-XXXXXX}, never a code already taken ({@code takenCodes}: the codes in the
 *       database, the clinical seed's included); a culture belongs to an earlier patient of the same facility with
 *       probability {@value #REUSE} (repeat cultures), planted cultures never.
 *   <li><b>Accession numbers</b>: per Guyana day of receipt, in order of receipt, from
 *       {@value #ACCESSION_SEQUENCE_START} (a block of their own above the clinical seed's numbers).
 *   <li><b>Cutoff</b> ({@link SeedContext#cutoff()}): after everything is generated, only the rows at or before the
 *       cutoff are kept, as in the clinical seed.
 * </ul>
 */
final class MicroSeedGenerator {

    static final String TEST_CODE = "culture";

    /** First sequence number of the seeded Microbiology accession numbers each day ({@code NPHRL-YYMMDD-7001}). */
    static final int ACCESSION_SEQUENCE_START = 7001;

    static final double BASE_LOW = 20;
    static final double BASE_HIGH = 30;

    static final double REJECTED_SHARE = 0.03;

    /** Probability that a culture belongs to an earlier patient of the same facility. */
    static final double REUSE = 0.15;

    static final double SCREEN_COMPLETE = 0.88;

    /** The blood-culture contamination quota, per 100 performed blood cultures, at every real facility: none. */
    static final int CONTAMINATION_REAL_PER_100 = 0;

    /** The quota at the made-up facilities without the contamination story (DEMO-A, DEMO-B). */
    static final int CONTAMINATION_MADE_UP_PER_100 = 2;

    /** The quota at the contamination story's facility. */
    static final int CONTAMINATION_STORY_PER_100 = 12;

    /** Blood cultures with an organism, among those the contamination quota did not mark. */
    static final double BLOOD_ISOLATED = 0.14;

    /** The made-up facilities of the planted stories (D66): codes under {@code DEMO-}, arbitrary regions. */
    static final List<SyntheticFacility> MADE_UP = List.of(
            new SyntheticFacility(Facilities.SYNTHETIC_CODE_PREFIX + "A", "Demo Hospital A (made-up)", 4),
            new SyntheticFacility(Facilities.SYNTHETIC_CODE_PREFIX + "B", "Demo Hospital B (made-up)", 3),
            new SyntheticFacility(Facilities.SYNTHETIC_CODE_PREFIX + "C", "Demo Health Centre C (made-up)", 5));

    static final String ESBL_FACILITY = "DEMO-A";
    static final String CRE_FACILITY = "DEMO-B";
    static final String CONTAMINATION_FACILITY = "DEMO-C";

    static final int ESBL_PLANTS = 28;

    /** The last 60 days: days 120-179. */
    static final int ESBL_FROM_DAY = SeedContext.DAYS - 60;

    static final int CRE_FIRST_DAY = 135;
    static final int CRE_LAST_DAY = 155;

    /** Target days of the CRE cluster (each planted on the nearest day with a candidate, within the 21 days). */
    static final List<Integer> CRE_CLUSTER_DAYS = List.of(135, 139, 143, 147, 151, 155);

    /** One sporadic CRE at each of the other two made-up facilities: facility, organism, target day, window. */
    record Sporadic(String facility, String organism, int day, int firstDay, int lastDay) {}

    static final List<Sporadic> SPORADIC_CRE = List.of(
            new Sporadic(ESBL_FACILITY, "ESCHERICHIA_COLI", 30, 20, 40),
            new Sporadic(CONTAMINATION_FACILITY, "ENTEROBACTER_CLOACAE", 100, 90, 110));

    /**
     * Share of the cultures from each facility (invented, D62): the three made-up ones (D66), then the codes of
     * {@code config/facilities.json}.
     */
    static final Map<String, Double> FACILITY_WEIGHTS = orderedWeights(
            "DEMO-A", 0.29, "DEMO-B", 0.23, "DEMO-C", 0.10, "GPH", 0.08, "NARH", 0.06, "WDRH", 0.05, "LHC", 0.045,
            "SRH", 0.035, "FWH", 0.035, "BRH", 0.025, "MRH", 0.02, "LRH", 0.02, "MDRH", 0.01);

    static final Map<String, Double> SPECIMEN_WEIGHTS = orderedWeights("BLOOD", 0.45, "URINE", 0.35, "OTHER", 0.20);

    static final Map<String, Double> OTHER_SPECIMEN_WEIGHTS = orderedWeights(
            "WOUND",
            0.40,
            "FLUID",
            0.15,
            "EAR",
            0.12,
            "UPPER_RESPIRATORY",
            0.12,
            "EYE",
            0.08,
            "TISSUE",
            0.08,
            "OTHER_SITE",
            0.05);

    static final Map<String, Double> BLOOD_ORGANISMS = orderedWeights(
            "ESCHERICHIA_COLI", 0.20,
            "KLEBSIELLA_PNEUMONIAE", 0.16,
            "STAPHYLOCOCCUS_AUREUS", 0.16,
            "PSEUDOMONAS_AERUGINOSA", 0.06,
            "ENTEROBACTER_CLOACAE", 0.05,
            "ACINETOBACTER_BAUMANNII", 0.05,
            "ENTEROCOCCUS_FAECALIS", 0.05,
            "SALMONELLA_SPP", 0.04,
            "STREPTOCOCCUS_PNEUMONIAE", 0.04,
            "CANDIDA_ALBICANS", 0.04,
            "SERRATIA_MARCESCENS", 0.03,
            "STREPTOCOCCUS_AGALACTIAE", 0.03,
            "OTHER_ORGANISM", 0.03,
            "PROTEUS_MIRABILIS", 0.02,
            "KLEBSIELLA_OXYTOCA", 0.02,
            "CANDIDA_OTHER", 0.02);

    static final Map<String, Double> URINE_ORGANISMS = orderedWeights(
            "ESCHERICHIA_COLI", 0.50,
            "KLEBSIELLA_PNEUMONIAE", 0.14,
            "PROTEUS_MIRABILIS", 0.07,
            "ENTEROCOCCUS_FAECALIS", 0.06,
            "ENTEROBACTER_CLOACAE", 0.04,
            "PSEUDOMONAS_AERUGINOSA", 0.04,
            "CITROBACTER_FREUNDII", 0.03,
            "MORGANELLA_MORGANII", 0.02,
            "KLEBSIELLA_OXYTOCA", 0.02,
            "STAPHYLOCOCCUS_AUREUS", 0.02,
            "STREPTOCOCCUS_AGALACTIAE", 0.02,
            "CANDIDA_ALBICANS", 0.02,
            "ENTEROCOCCUS_FAECIUM", 0.01,
            "OTHER_ORGANISM", 0.01);

    static final Map<String, Double> OTHER_ORGANISMS = orderedWeights(
            "STAPHYLOCOCCUS_AUREUS", 0.26,
            "PSEUDOMONAS_AERUGINOSA", 0.12,
            "ESCHERICHIA_COLI", 0.10,
            "KLEBSIELLA_PNEUMONIAE", 0.08,
            "STREPTOCOCCUS_PYOGENES", 0.08,
            "PROTEUS_MIRABILIS", 0.06,
            "ENTEROBACTER_CLOACAE", 0.05,
            "ACINETOBACTER_BAUMANNII", 0.05,
            "HAEMOPHILUS_INFLUENZAE", 0.04,
            "STREPTOCOCCUS_PNEUMONIAE", 0.04,
            "ENTEROCOCCUS_FAECALIS", 0.03,
            "COAG_NEG_STAPHYLOCOCCI", 0.03,
            "CANDIDA_ALBICANS", 0.03,
            "OTHER_ORGANISM", 0.02,
            "MORGANELLA_MORGANII", 0.01);

    /** The Enterobacterales of the culture form (its {@code x-enum-groups}; checked against the form in tests). */
    static final Set<String> ENTEROBACTERALES = Set.of(
            "ESCHERICHIA_COLI",
            "KLEBSIELLA_PNEUMONIAE",
            "KLEBSIELLA_OXYTOCA",
            "ENTEROBACTER_CLOACAE",
            "CITROBACTER_FREUNDII",
            "PROTEUS_MIRABILIS",
            "MORGANELLA_MORGANII",
            "SERRATIA_MARCESCENS",
            "SALMONELLA_SPP",
            "SHIGELLA_SPP");

    /** The form's phenotype order. */
    static final List<String> PHENOTYPE_ORDER = List.of("ESBL", "CRE", "MBL", "MRSA", "VRE", "ICR");

    // ---- susceptibility results (S3b.13) ----

    /** The susceptibility letters' own random stream: one draw per isolate with letters and antibiotic of its panel. */
    static final String AST_STREAM = "micro/ast";

    /** The ids of the susceptibility rows: a stream of their own, so no other id changes. */
    static final String AST_ID_STREAM = "micro/ids/susceptibility";

    /**
     * The breakpoint statement of the culture form version the seed writes letters on ({@code x-breakpoints}), which is
     * also the text of the interpretation setting its letters tests cite (main-application plan, stage 7, M7.3: migration
     * A1's row, found by {@code SeedJdbc} on its unique key). {@link #checkForm} refuses a current form whose statement
     * differs (review of unit M7-U1, code 7).
     */
    static final String FORM_STATEMENT = "CLSI M100, 36th edition";

    static final String FORM_STATEMENT_DIFFERS = "The current culture form's breakpoint statement is not the one the"
            + " seed's interpretation setting names, so the synthetic seed writes nothing.";

    /**
     * The ids of the letters tests (main-application plan, stage 7, M7.3: one {@code ast_test} per isolate with
     * letters): a stream of their own, never an existing one, so every other id and every pin stays.
     */
    static final String AST_TEST_ID_STREAM = "micro/ids/ast-tests";

    /**
     * How one antibiotic's letter is decided in a profile: drawn ({@code fixed} null; S when the draw is below
     * {@code susceptible}) or a fixed letter.
     */
    record Rule(double susceptible, String fixed) {

        /** The letter for draw {@code u} in [0, 1). */
        String letter(String antibiotic, double u) {
            if (fixed != null) {
                return fixed;
            }
            if (u < susceptible) {
                return "S";
            }
            boolean intermediate = !NEVER_INTERMEDIATE.contains(antibiotic) && u < susceptible + (1 - susceptible) / 4;
            return intermediate ? "I" : "R";
        }
    }

    /** Always S. */
    static final Rule S = new Rule(1, "S");

    /** Always R. */
    static final Rule R = new Rule(0, "R");

    /** S with this probability; otherwise I with a quarter of the rest and R with the remainder. */
    static Rule rate(double susceptible) {
        return new Rule(susceptible, null);
    }

    /** Antibiotic codes that are never recorded I (S or R only). */
    static final Set<String> NEVER_INTERMEDIATE = Set.of("OXA", "VAN", "LNZ");

    /** A code whose letter is another code's letter on the same isolate (where both have one). */
    static final Map<String, String> SAME_AS = Map.of("NOR", "CIP");

    /**
     * The invented rates, per profile and antibiotic code (D62, D106: illustrative, not NPHRL data). Each profile holds
     * exactly the codes it can give a letter to, apart from those of {@link #SAME_AS}; a code is used only where the
     * culture form puts it on the organism's panel (the precedence rule), so one profile serves organisms with
     * different exclusions. Fixed letters ({@link #S}, {@link #R}) are the forced outcomes of the profile.
     */
    static final Map<String, Map<String, Rule>> RATES = rateTable(
            "ESCHERICHIA_COLI",
            rules(
                    "AMP",
                    rate(0.45),
                    "CXM",
                    rate(0.85),
                    "CAZ",
                    rate(0.97),
                    "IPM",
                    S,
                    "GEN",
                    rate(0.88),
                    "AMK",
                    rate(0.98),
                    "CIP",
                    rate(0.72),
                    "SXT",
                    rate(0.60),
                    "NIT",
                    rate(0.95),
                    "FOS",
                    rate(0.97)),
            "KLEBSIELLA",
            rules(
                    "CXM",
                    rate(0.85),
                    "CAZ",
                    rate(0.95),
                    "IPM",
                    S,
                    "GEN",
                    rate(0.85),
                    "AMK",
                    rate(0.97),
                    "CIP",
                    rate(0.80),
                    "SXT",
                    rate(0.75),
                    "NIT",
                    rate(0.60)),
            "ENTEROBACTER_CITROBACTER",
            rules(
                    "CAZ",
                    rate(0.85),
                    "IPM",
                    S,
                    "GEN",
                    rate(0.92),
                    "AMK",
                    rate(0.98),
                    "CIP",
                    rate(0.88),
                    "SXT",
                    rate(0.80),
                    "NIT",
                    rate(0.75)),
            "SERRATIA_MORGANELLA",
            rules(
                    "CAZ",
                    rate(0.92),
                    "IPM",
                    S,
                    "GEN",
                    rate(0.92),
                    "AMK",
                    rate(0.98),
                    "CIP",
                    rate(0.88),
                    "SXT",
                    rate(0.85)),
            "PROTEUS_MIRABILIS",
            rules(
                    "AMP",
                    rate(0.75),
                    "CXM",
                    rate(0.90),
                    "CAZ",
                    rate(0.98),
                    "IPM",
                    S,
                    "GEN",
                    rate(0.92),
                    "AMK",
                    rate(0.98),
                    "CIP",
                    rate(0.85),
                    "SXT",
                    rate(0.70)),
            "SALMONELLA_SHIGELLA",
            rules("AMP", rate(0.85), "CAZ", rate(0.99), "CIP", rate(0.90), "SXT", rate(0.90)),
            "ESBL_ESCHERICHIA_COLI",
            rules(
                    "AMP",
                    R,
                    "CXM",
                    R,
                    "CAZ",
                    rate(0.10),
                    "IPM",
                    S,
                    "GEN",
                    rate(0.55),
                    "AMK",
                    rate(0.92),
                    "CIP",
                    rate(0.30),
                    "SXT",
                    rate(0.35),
                    "NIT",
                    rate(0.85),
                    "FOS",
                    rate(0.95)),
            // The other Enterobacterales with ESBL: FOS is excluded for every one of them.
            "ESBL",
            rules(
                    "AMP",
                    R,
                    "CXM",
                    R,
                    "CAZ",
                    rate(0.10),
                    "IPM",
                    S,
                    "GEN",
                    rate(0.55),
                    "AMK",
                    rate(0.92),
                    "CIP",
                    rate(0.30),
                    "SXT",
                    rate(0.35),
                    "NIT",
                    rate(0.50)),
            "CRE",
            rules(
                    "AMP",
                    R,
                    "CXM",
                    R,
                    "CAZ",
                    R,
                    "IPM",
                    R,
                    "GEN",
                    rate(0.50),
                    "AMK",
                    rate(0.75),
                    "CIP",
                    rate(0.20),
                    "SXT",
                    rate(0.30),
                    "NIT",
                    rate(0.50),
                    "FOS",
                    rate(0.85)),
            "PSEUDOMONAS_AERUGINOSA",
            rules("TZP", rate(0.82), "CAZ", rate(0.85), "IPM", rate(0.85), "CIP", rate(0.80)),
            "PSEUDOMONAS_AERUGINOSA_MBL",
            rules("TZP", R, "CAZ", R, "IPM", R, "CIP", rate(0.30)),
            "ACINETOBACTER_BAUMANNII",
            rules(
                    "CAZ",
                    rate(0.50),
                    "IPM",
                    rate(0.60),
                    "GEN",
                    rate(0.55),
                    "AMK",
                    rate(0.65),
                    "CIP",
                    rate(0.45),
                    "SXT",
                    rate(0.55)),
            // MBL: CAZ and IPM R, the other rates halved.
            "ACINETOBACTER_BAUMANNII_MBL",
            rules("CAZ", R, "IPM", R, "GEN", rate(0.275), "AMK", rate(0.325), "CIP", rate(0.225), "SXT", rate(0.275)),
            "STAPHYLOCOCCUS_AUREUS",
            rules(
                    "OXA",
                    S,
                    "CIP",
                    rate(0.85),
                    "SXT",
                    rate(0.96),
                    "ERY",
                    rate(0.75),
                    "CLI",
                    rate(0.92),
                    "VAN",
                    S,
                    "LNZ",
                    S),
            "STAPHYLOCOCCUS_AUREUS_MRSA",
            rules(
                    "OXA",
                    R,
                    "CIP",
                    rate(0.40),
                    "SXT",
                    rate(0.96),
                    "ERY",
                    rate(0.45),
                    "CLI",
                    rate(0.80),
                    "VAN",
                    S,
                    "LNZ",
                    S),
            "ENTEROCOCCUS_FAECALIS",
            rules("AMP", rate(0.97), "NIT", rate(0.97), "VAN", S, "LNZ", S),
            "ENTEROCOCCUS_FAECIUM",
            rules("AMP", rate(0.15), "NIT", rate(0.40), "VAN", S, "LNZ", S));

    /** Each organism with a panel to its profile without phenotypes. */
    static final Map<String, String> BASE_PROFILES = Map.ofEntries(
            Map.entry("ESCHERICHIA_COLI", "ESCHERICHIA_COLI"),
            Map.entry("KLEBSIELLA_PNEUMONIAE", "KLEBSIELLA"),
            Map.entry("KLEBSIELLA_OXYTOCA", "KLEBSIELLA"),
            Map.entry("ENTEROBACTER_CLOACAE", "ENTEROBACTER_CITROBACTER"),
            Map.entry("CITROBACTER_FREUNDII", "ENTEROBACTER_CITROBACTER"),
            Map.entry("SERRATIA_MARCESCENS", "SERRATIA_MORGANELLA"),
            Map.entry("MORGANELLA_MORGANII", "SERRATIA_MORGANELLA"),
            Map.entry("PROTEUS_MIRABILIS", "PROTEUS_MIRABILIS"),
            Map.entry("SALMONELLA_SPP", "SALMONELLA_SHIGELLA"),
            Map.entry("SHIGELLA_SPP", "SALMONELLA_SHIGELLA"),
            Map.entry("PSEUDOMONAS_AERUGINOSA", "PSEUDOMONAS_AERUGINOSA"),
            Map.entry("ACINETOBACTER_BAUMANNII", "ACINETOBACTER_BAUMANNII"),
            Map.entry("STAPHYLOCOCCUS_AUREUS", "STAPHYLOCOCCUS_AUREUS"),
            Map.entry("ENTEROCOCCUS_FAECALIS", "ENTEROCOCCUS_FAECALIS"),
            Map.entry("ENTEROCOCCUS_FAECIUM", "ENTEROCOCCUS_FAECIUM"));

    /**
     * The letters each phenotype forces to R, after the profile's rates and only on codes that have a letter (the
     * precedence rule: never on an excluded code, and a urine-only code only on a urine isolate).
     */
    static final Map<String, List<String>> FORCED = Map.of(
            "ESBL", List.of("AMP", "CXM"),
            "CRE", List.of("AMP", "CXM", "CAZ", "IPM"),
            "MBL", List.of("TZP", "CAZ", "IPM"),
            "MRSA", List.of("OXA"),
            "ICR", List.of("ERY", "CLI"),
            "VRE", List.of("VAN"));

    private static final LocalTime WEEKDAY_FROM = LocalTime.of(7, 30);
    private static final long WEEKDAY_WINDOW_SECONDS = Duration.ofMinutes(450).toSeconds();
    private static final LocalTime WEEKEND_FROM = LocalTime.of(8, 0);
    private static final long WEEKEND_WINDOW_SECONDS = Duration.ofHours(4).toSeconds();
    private static final double MORNING_SKEW = 1.8;
    private static final long MAX_COLLECTION_DELAY_SECONDS =
            Duration.ofHours(12).toSeconds();

    /** Patients living in their facility's region. */
    private static final double HOME_REGION = 0.9;

    private static final JsonMapper WRITER = JsonMapper.builder().build();

    /**
     * One isolate before ids are assigned.
     *
     * @param susceptibility antibiotic code to its letter, in panel order; empty until the letters are drawn, and for
     *     an isolate without letters
     */
    record IsolateDraft(
            String organism, boolean screenComplete, List<String> phenotypes, Map<String, String> susceptibility) {

        IsolateDraft {
            phenotypes = List.copyOf(phenotypes);
            susceptibility = Collections.unmodifiableMap(new LinkedHashMap<>(susceptibility));
        }

        /** An isolate without letters (they are drawn after the planted stories). */
        IsolateDraft(String organism, boolean screenComplete, List<String> phenotypes) {
            this(organism, screenComplete, phenotypes, Map.of());
        }

        IsolateDraft withSusceptibility(Map<String, String> letters) {
            return new IsolateDraft(organism, screenComplete, phenotypes, letters);
        }
    }

    /**
     * A registration before its category is decided ({@code categoryDraw} is its uniform draw for that step).
     *
     * @param performedBlood a blood specimen that was not rejected (the contamination metric's denominator)
     */
    private record Registration(
            int day,
            String facility,
            String specimen,
            String specimenOther,
            Instant receivedAt,
            Instant collectedAt,
            boolean urgent,
            boolean rejected,
            double categoryDraw) {

        boolean performedBlood() {
            return !rejected && specimen.equals("BLOOD");
        }
    }

    /** A culture before patients, ids and accession numbers are assigned; {@code planted} for the stories. */
    private record Draft(
            int day,
            String facility,
            String specimen,
            String specimenOther,
            String category,
            List<IsolateDraft> isolates,
            Instant receivedAt,
            Instant collectedAt,
            boolean urgent,
            long turnaroundSeconds,
            boolean planted) {

        Draft planted(IsolateDraft isolate) {
            return new Draft(
                    day,
                    facility,
                    specimen,
                    specimenOther,
                    category,
                    List.of(isolate),
                    receivedAt,
                    collectedAt,
                    urgent,
                    turnaroundSeconds,
                    true);
        }

        /** The same culture with these isolates (their letters drawn). */
        Draft withIsolates(List<IsolateDraft> drawn) {
            return new Draft(
                    day,
                    facility,
                    specimen,
                    specimenOther,
                    category,
                    List.copyOf(drawn),
                    receivedAt,
                    collectedAt,
                    urgent,
                    turnaroundSeconds,
                    planted);
        }

        boolean hasPhenotype(String phenotype) {
            return isolates.stream().anyMatch(isolate -> isolate.phenotypes().contains(phenotype));
        }
    }

    /**
     * @param culture the culture test's current form ({@code ResultForms.currentForm(micro, "culture")})
     * @param vocabulary that form version's isolate vocabulary ({@code IsolateVocabularies}), whose antibiotic panels
     *     decide which letters may be written; a version without panels gets no letters
     * @param facilities facility code → facility; every facility of {@link #FACILITY_WEIGHTS} (the made-up ones
     *     included, created by the seed first) must be present and active
     * @param takenCodes patient codes already in use (never drawn again)
     * @throws IllegalStateException if the form does not have the fields the generator writes, the vocabulary is not
     *     the form's, the rate table does not cover a panel, a facility is missing or inactive, or a planted story
     *     finds no culture to replace
     */
    MicroSeedData generate(
            ResultForm culture,
            Vocabulary vocabulary,
            Map<String, Facility> facilities,
            Set<String> takenCodes,
            SeedContext context) {
        checkForm(culture, vocabulary);
        Map<String, Facility> byCode = checkedFacilities(facilities);

        // 1. Registrations, day by day.
        RandomGenerator random = context.random("micro/cultures");
        List<Registration> registrations = new ArrayList<>();
        for (int day = 0; day < SeedContext.DAYS; day++) {
            long count = dailyCount(context.date(day).getDayOfWeek(), random);
            for (long i = 0; i < count; i++) {
                registrations.add(registration(day, context, random));
            }
        }
        // Stable: equal times keep their order.
        registrations.sort(Comparator.comparing(Registration::receivedAt));

        // 2. Categories in order of receipt: the contamination quota first, then the draws among the others.
        RandomGenerator results = context.random("micro/results");
        Map<String, Integer> bloodSeen = new HashMap<>();
        List<Draft> drafts = new ArrayList<>();
        for (Registration registration : registrations) {
            boolean contaminated = false;
            if (registration.performedBlood()) {
                int n = bloodSeen.merge(registration.facility(), 1, Integer::sum);
                int per100 = contaminationPer100(registration.facility());
                contaminated = (n * per100) / 100 > ((n - 1) * per100) / 100;
            }
            String category = registration.rejected()
                    ? "REJECTED"
                    : contaminated ? "CONTAMINATED" : category(registration.specimen(), registration.categoryDraw());
            List<IsolateDraft> isolates =
                    category.equals("ORGANISM_ISOLATED") ? isolates(registration.specimen(), results) : List.of();
            drafts.add(new Draft(
                    registration.day(),
                    registration.facility(),
                    registration.specimen(),
                    registration.specimenOther(),
                    category,
                    isolates,
                    registration.receivedAt(),
                    registration.collectedAt(),
                    registration.urgent(),
                    turnaroundSeconds(registration.specimen(), category, results),
                    false));
        }

        // 3. The planted stories replace drawn cultures.
        plant(drafts);

        // 3b. The susceptibility letters of the final isolates, from their own stream (S3b.13).
        drawSusceptibility(drafts, vocabulary, context.random(AST_STREAM));

        // 4. Patients, accession numbers, ids, entry and release.
        RandomGenerator patientRandom = context.random("micro/patients");
        SeedIds patientIds = new SeedIds(context.random("micro/ids/patients"));
        SeedIds sampleIds = new SeedIds(context.random("micro/ids/samples"));
        SeedIds resultIds = new SeedIds(context.random("micro/ids/results"));
        SeedIds isolateIds = new SeedIds(context.random("micro/ids/isolates"));
        SeedIds susceptibilityIds = new SeedIds(context.random(AST_ID_STREAM));
        SeedIds letterTestIds = new SeedIds(context.random(AST_TEST_ID_STREAM));
        RandomGenerator entryRandom = context.random("micro/entry");
        // Releases from the start of the anchor day on are still pending (see the class comment, "Times").
        Instant pendingFrom = context.dayStart(SeedContext.DAYS - 1);
        Instant latestEntry = context.cutoff().minusSeconds(60);

        Set<String> codes = new HashSet<>(takenCodes);
        Map<String, List<Patient>> pools = new HashMap<>();
        List<Patient> patients = new ArrayList<>();
        List<MicroSample> samples = new ArrayList<>();
        List<Result> cultures = new ArrayList<>();
        List<Isolate> isolates = new ArrayList<>();
        List<Susceptibility> susceptibilities = new ArrayList<>();
        List<LetterTest> letterTests = new ArrayList<>();
        List<UUID> planted = new ArrayList<>();
        Map<LocalDate, Integer> nextSequence = new HashMap<>();
        for (Draft draft : drafts) {
            Facility facility = byCode.get(draft.facility());
            List<Patient> pool = pools.computeIfAbsent(draft.facility(), code -> new ArrayList<>());
            Patient patient;
            if (!draft.planted() && !pool.isEmpty() && patientRandom.nextDouble() < REUSE) {
                patient = pool.get(patientRandom.nextInt(pool.size()));
            } else {
                patient = newPatient(patientRandom, codes, patientIds, draft.receivedAt(), facility.region());
                patients.add(patient);
                if (!draft.planted()) {
                    pool.add(patient);
                }
            }
            LocalDate receivedDay = AccessionNumbers.guyanaDay(draft.receivedAt());
            int sequence = nextSequence.merge(receivedDay, ACCESSION_SEQUENCE_START, (old, ignored) -> old + 1);
            if (sequence > AccessionNumbers.MAX_SEQUENCE) {
                throw new IllegalStateException("Too many seeded samples on one day for the seed's accession range.");
            }
            MicroSample sample = new MicroSample(
                    sampleIds.next(draft.receivedAt()),
                    AccessionNumbers.format(receivedDay, sequence),
                    patient.id(),
                    facility.code(),
                    facility.id(),
                    draft.collectedAt(),
                    draft.receivedAt(),
                    draft.urgent() ? "URGENT" : "ROUTINE",
                    draft.day());
            samples.add(sample);

            Instant release = draft.receivedAt().plusSeconds(draft.turnaroundSeconds());
            Instant earlyEntry = draft.receivedAt().plus(15 + entryRandom.nextInt(76), ChronoUnit.MINUTES);
            boolean pending = !release.isBefore(pendingFrom);
            Instant entered = pending ? latest(earlyEntry, earliest(release, latestEntry)) : release;
            // Ids carry the receipt time, so they never depend on the cutoff.
            UUID resultId = resultIds.next(draft.receivedAt());
            if (draft.planted()) {
                planted.add(resultId);
            }
            cultures.add(new Result(
                    resultId,
                    sample.id(),
                    SeededDepartments.MICRO_ID,
                    culture.testDefinitionId(),
                    culture.formSchemaId(),
                    culture.testCode(),
                    culture.version(),
                    draft.receivedAt(),
                    null,
                    draft.category(),
                    List.of(),
                    attributes(draft),
                    entered,
                    pending ? null : release,
                    draft.day()));
            for (int position = 0; position < draft.isolates().size(); position++) {
                IsolateDraft isolate = draft.isolates().get(position);
                UUID isolateId = isolateIds.next(draft.receivedAt());
                isolates.add(new Isolate(
                        isolateId,
                        resultId,
                        position + 1,
                        isolate.organism(),
                        isolate.screenComplete(),
                        isolate.phenotypes()));
                if (!isolate.susceptibility().isEmpty()) {
                    // Stage 7, M7.3: the isolate's letters test, from its own stream (never the letters' ids).
                    letterTests.add(new LetterTest(letterTestIds.next(draft.receivedAt()), isolateId));
                }
                isolate.susceptibility()
                        .forEach((antibiotic, letter) -> susceptibilities.add(new Susceptibility(
                                susceptibilityIds.next(draft.receivedAt()), isolateId, antibiotic, letter)));
            }
        }
        return keptAt(context.cutoff(), patients, samples, cultures, isolates, susceptibilities, planted, letterTests);
    }

    /** The contamination quota of {@code facility}, per 100 performed blood cultures: one value for every real one. */
    static int contaminationPer100(String facility) {
        if (facility.equals(CONTAMINATION_FACILITY)) {
            return CONTAMINATION_STORY_PER_100;
        }
        return facility.startsWith(Facilities.SYNTHETIC_CODE_PREFIX)
                ? CONTAMINATION_MADE_UP_PER_100
                : CONTAMINATION_REAL_PER_100;
    }

    private static Instant earliest(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    private static Instant latest(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }

    /**
     * The rows of a run whose "now" is {@code cutoff} (S2.14), as in the clinical seed: samples collected and received
     * at or before it, their results entered at or before it, those results' isolates and their susceptibility
     * results, and the patients with a kept sample. Order is kept.
     */
    private static MicroSeedData keptAt(
            Instant cutoff,
            List<Patient> patients,
            List<MicroSample> samples,
            List<Result> results,
            List<Isolate> isolates,
            List<Susceptibility> susceptibilities,
            List<UUID> planted,
            List<LetterTest> letterTests) {
        List<MicroSample> keptSamples = samples.stream()
                .filter(s -> !s.collectedAt().isAfter(cutoff) && !s.receivedAt().isAfter(cutoff))
                .toList();
        Set<UUID> sampleIds = new HashSet<>();
        Set<UUID> patientIds = new HashSet<>();
        keptSamples.forEach(s -> {
            sampleIds.add(s.id());
            patientIds.add(s.patientId());
        });
        List<Result> keptResults = results.stream()
                .filter(r -> sampleIds.contains(r.sampleId()) && !r.enteredAt().isAfter(cutoff))
                .toList();
        Set<UUID> resultIds = new HashSet<>();
        keptResults.forEach(r -> resultIds.add(r.id()));
        List<Isolate> keptIsolates =
                isolates.stream().filter(i -> resultIds.contains(i.resultId())).toList();
        Set<UUID> isolateIds = new HashSet<>();
        keptIsolates.forEach(i -> isolateIds.add(i.id()));
        List<Susceptibility> keptSusceptibilities = susceptibilities.stream()
                .filter(s -> isolateIds.contains(s.isolateId()))
                .toList();
        List<Patient> keptPatients =
                patients.stream().filter(p -> patientIds.contains(p.id())).toList();
        List<UUID> keptPlanted = planted.stream().filter(resultIds::contains).toList();
        List<LetterTest> keptLetterTests = letterTests.stream()
                .filter(test -> isolateIds.contains(test.isolateId()))
                .toList();
        return new MicroSeedData(
                keptPatients,
                keptSamples,
                keptResults,
                keptIsolates,
                keptSusceptibilities,
                keptPlanted,
                keptLetterTests);
    }

    // ---- configuration ----

    private static void checkForm(ResultForm culture, Vocabulary vocabulary) {
        if (culture == null) {
            throw new IllegalStateException("The configuration has no current result form for micro/culture.");
        }
        if (culture.retired()
                || culture.numeric()
                || !TEST_CODE.equals(culture.testCode())
                || !"category".equals(culture.interpretationField())
                || !"isolates".equals(culture.isolatesField())) {
            throw new IllegalStateException(
                    "The current result form of micro/culture does not have the fields the seed writes.");
        }
        if (vocabulary == null
                || !vocabulary.formSchemaId().equals(culture.formSchemaId())
                || vocabulary.version() != culture.version()) {
            throw new IllegalStateException(
                    "The isolate vocabulary given to the Microbiology seed is not the current culture form's.");
        }
        // Stage 7 (M7.3; review of unit M7-U1, code 7): the letters tests cite the setting of this statement.
        if (!vocabulary.antibioticPanels().panels().isEmpty()
                && !FORM_STATEMENT.equals(vocabulary.antibioticPanels().breakpoints())) {
            throw new IllegalStateException(FORM_STATEMENT_DIFFERS);
        }
        checkRates(vocabulary);
    }

    /**
     * Every organism of the form with an antibiotic panel has a profile, and every profile it can take gives a letter
     * rule to every code the form reports for it (S3b.13), so no isolate meets a code without a rule. The phenotype
     * profiles are checked for the organisms the phenotype applies to in the form.
     *
     * @throws IllegalStateException if the rate table does not cover a panel
     */
    private static void checkRates(Vocabulary vocabulary) {
        for (var organism : vocabulary.organisms()) {
            Optional<Panel> panel = vocabulary.panelFor(organism.code());
            if (panel.isEmpty()) {
                continue;
            }
            Set<List<String>> phenotypeSets = new HashSet<>();
            phenotypeSets.add(List.of());
            for (String phenotype : PHENOTYPE_ORDER) {
                if (vocabulary.eligible(organism.code(), phenotype)) {
                    phenotypeSets.add(List.of(phenotype));
                }
            }
            for (List<String> phenotypes : phenotypeSets) {
                Map<String, Rule> rules = RATES.get(profile(organism.code(), phenotypes));
                for (String antibiotic : panel.get().antibiotics()) {
                    if (vocabulary.onPanel(organism.code(), antibiotic)
                            && (rules == null
                                    || (!rules.containsKey(antibiotic)
                                            && !(SAME_AS.containsKey(antibiotic)
                                                    && rules.containsKey(SAME_AS.get(antibiotic)))))) {
                        throw new IllegalStateException(
                                "The Microbiology seed's rate table does not cover the culture form's antibiotic panel.");
                    }
                }
            }
        }
    }

    private static Map<String, Facility> checkedFacilities(Map<String, Facility> facilities) {
        Map<String, Facility> checked = new LinkedHashMap<>();
        for (String code : FACILITY_WEIGHTS.keySet()) {
            Facility facility = facilities.get(code);
            if (facility == null || !facility.active() || !facility.code().equals(code)) {
                throw new IllegalStateException("The Microbiology seed needs the active facility " + code + ".");
            }
            checked.put(code, facility);
        }
        return checked;
    }

    // ---- cultures ----

    private static long dailyCount(DayOfWeek dayOfWeek, RandomGenerator random) {
        double base = random.nextDouble(BASE_LOW, BASE_HIGH);
        double factor = switch (dayOfWeek) {
            case SATURDAY -> ClinicalSeedGenerator.HAEM_CHEM_SATURDAY;
            case SUNDAY -> ClinicalSeedGenerator.HAEM_CHEM_SUNDAY;
            default -> ClinicalSeedGenerator.HAEM_CHEM_WEEKDAY_FACTORS[dayOfWeek.getValue() - 1];
        };
        return Math.round(base * factor);
    }

    private static Registration registration(int day, SeedContext context, RandomGenerator random) {
        String facility = pick(FACILITY_WEIGHTS, random);
        String specimen = pick(SPECIMEN_WEIGHTS, random);
        String specimenOther = specimen.equals("OTHER") ? pick(OTHER_SPECIMEN_WEIGHTS, random) : null;

        LocalDate date = context.date(day);
        boolean weekend = date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY;
        LocalTime from = weekend ? WEEKEND_FROM : WEEKDAY_FROM;
        long window = weekend ? WEEKEND_WINDOW_SECONDS : WEEKDAY_WINDOW_SECONDS;
        long offset = (long) (window * Math.pow(random.nextDouble(), MORNING_SKEW));
        Instant received =
                date.atTime(from).atZone(SeedContext.ZONE).toInstant().plusSeconds(offset);
        Instant collected = received.minusSeconds(random.nextLong(MAX_COLLECTION_DELAY_SECONDS + 1));
        boolean urgent = random.nextDouble() < (specimen.equals("BLOOD") ? 0.20 : 0.05);
        boolean rejected = random.nextDouble() < REJECTED_SHARE;
        return new Registration(
                day, facility, specimen, specimenOther, received, collected, urgent, rejected, random.nextDouble());
    }

    /** The category of a performed culture the contamination quota did not mark. */
    private static String category(String specimen, double u) {
        return switch (specimen) {
            case "BLOOD" -> u < BLOOD_ISOLATED ? "ORGANISM_ISOLATED" : "NO_GROWTH";
            case "URINE" ->
                u < 0.45
                        ? "ORGANISM_ISOLATED"
                        : u < 0.75 ? "NO_GROWTH" : u < 0.90 ? "NO_SIGNIFICANT_GROWTH" : "MIXED_GROWTH";
            default ->
                u < 0.50
                        ? "ORGANISM_ISOLATED"
                        : u < 0.85 ? "NO_GROWTH" : u < 0.90 ? "NO_SIGNIFICANT_GROWTH" : "MIXED_GROWTH";
        };
    }

    private static List<IsolateDraft> isolates(String specimen, RandomGenerator random) {
        double u = random.nextDouble();
        int count = specimen.equals("BLOOD") ? (u < 0.92 ? 1 : 2) : (u < 0.85 ? 1 : u < 0.97 ? 2 : 3);
        Map<String, Double> organisms = switch (specimen) {
            case "BLOOD" -> BLOOD_ORGANISMS;
            case "URINE" -> URINE_ORGANISMS;
            default -> OTHER_ORGANISMS;
        };
        List<String> chosen = new ArrayList<>();
        while (chosen.size() < count) {
            String organism = pick(organisms, random);
            if (!chosen.contains(organism)) {
                chosen.add(organism);
            }
        }
        List<IsolateDraft> isolates = new ArrayList<>();
        for (String organism : chosen) {
            boolean screened = random.nextDouble() < SCREEN_COMPLETE;
            isolates.add(new IsolateDraft(organism, screened, screened ? phenotypes(organism, random) : List.of()));
        }
        return isolates;
    }

    /** The phenotypes of a screened isolate (eligible ones only; never CRE outside the planted stories). */
    private static List<String> phenotypes(String organism, RandomGenerator random) {
        List<String> found = new ArrayList<>();
        switch (organism) {
            case "ESCHERICHIA_COLI" -> add(found, "ESBL", random, 0.12);
            case "KLEBSIELLA_PNEUMONIAE" -> add(found, "ESBL", random, 0.20);
            case "PSEUDOMONAS_AERUGINOSA" -> add(found, "MBL", random, 0.04);
            case "ACINETOBACTER_BAUMANNII" -> add(found, "MBL", random, 0.08);
            case "STAPHYLOCOCCUS_AUREUS" -> {
                add(found, "MRSA", random, 0.25);
                add(found, "ICR", random, 0.10);
            }
            case "ENTEROCOCCUS_FAECALIS" -> add(found, "VRE", random, 0.01);
            case "ENTEROCOCCUS_FAECIUM" -> add(found, "VRE", random, 0.10);
            default -> {
                if (ENTEROBACTERALES.contains(organism)) {
                    add(found, "ESBL", random, 0.05);
                }
            }
        }
        return found;
    }

    private static void add(List<String> found, String phenotype, RandomGenerator random, double probability) {
        if (random.nextDouble() < probability) {
            found.add(phenotype);
        }
    }

    private static long turnaroundSeconds(String specimen, String category, RandomGenerator random) {
        if (category.equals("REJECTED")) {
            return Duration.ofHours(1).toSeconds()
                    + random.nextLong(Duration.ofHours(3).toSeconds() + 1);
        }
        if (specimen.equals("BLOOD") && category.equals("NO_GROWTH")) {
            return Duration.ofDays(5).toSeconds()
                    + random.nextLong(Duration.ofHours(6).toSeconds() + 1);
        }
        double medianHours = switch (specimen) {
            case "BLOOD" -> 54;
            case "URINE" -> 36;
            default -> 60;
        };
        double sigma = specimen.equals("BLOOD") ? 0.25 : 0.30;
        return Math.max(
                Duration.ofHours(4).toSeconds(),
                Math.round(Math.exp(random.nextGaussian(Math.log(medianHours * 3600), sigma))));
    }

    // ---- planted stories ----

    /**
     * Replaces drawn positive blood or urine cultures with the planted ones, deterministically (no random draws): the
     * ESBL rise, the CRE cluster and the sporadic CRE, all at made-up facilities (D66). A culture is planted at most
     * once, and never a contaminated one (only cultures with an organism are candidates).
     *
     * @throws IllegalStateException if a story finds no culture to replace within its days
     */
    private static void plant(List<Draft> drafts) {
        Map<Integer, List<Integer>> byDay = new HashMap<>();
        for (int i = 0; i < drafts.size(); i++) {
            byDay.computeIfAbsent(drafts.get(i).day(), day -> new ArrayList<>()).add(i);
        }
        IsolateDraft esblKlebsiella = new IsolateDraft("KLEBSIELLA_PNEUMONIAE", true, List.of("ESBL"));
        for (int day : esblDays()) {
            replace(drafts, byDay, ESBL_FACILITY, day, ESBL_FROM_DAY, SeedContext.DAYS - 1, esblKlebsiella, true);
        }
        IsolateDraft creKlebsiella = new IsolateDraft("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE"));
        for (int day : CRE_CLUSTER_DAYS) {
            replace(drafts, byDay, CRE_FACILITY, day, CRE_FIRST_DAY, CRE_LAST_DAY, creKlebsiella, false);
        }
        for (Sporadic sporadic : SPORADIC_CRE) {
            replace(
                    drafts,
                    byDay,
                    sporadic.facility(),
                    sporadic.day(),
                    sporadic.firstDay(),
                    sporadic.lastDay(),
                    new IsolateDraft(sporadic.organism(), true, List.of("CRE")),
                    false);
        }
    }

    /**
     * The target days of the {@value #ESBL_PLANTS} ESBL plants over the last 60 days, on a ramp: day {@code d} weighs
     * {@code 1 + (d - 120) / 59}, so the last day weighs twice the first; plant {@code k} goes to the first day where
     * the cumulative weight reaches {@code (k + 0.5) / n} of the total.
     */
    static List<Integer> esblDays() {
        int first = ESBL_FROM_DAY;
        int last = SeedContext.DAYS - 1;
        double[] cumulative = new double[last - first + 1];
        double total = 0;
        for (int d = first; d <= last; d++) {
            total += 1 + (double) (d - first) / (last - first);
            cumulative[d - first] = total;
        }
        List<Integer> days = new ArrayList<>();
        for (int k = 0; k < ESBL_PLANTS; k++) {
            double threshold = (k + 0.5) / ESBL_PLANTS * total;
            int d = 0;
            while (cumulative[d] < threshold) {
                d++;
            }
            days.add(first + d);
        }
        return days;
    }

    /**
     * Plants {@code isolate} on the first candidate culture of {@code day} (in draw order), else of the nearest day
     * within {@code [firstDay, lastDay]} (later day first on ties): a positive blood or urine culture of the facility,
     * not planted yet, and (for the ESBL rise) without an ESBL isolate, so every plant adds one.
     */
    private static void replace(
            List<Draft> drafts,
            Map<Integer, List<Integer>> byDay,
            String facility,
            int day,
            int firstDay,
            int lastDay,
            IsolateDraft isolate,
            boolean withoutEsbl) {
        List<Integer> days = new ArrayList<>();
        days.add(day);
        for (int distance = 1; distance <= lastDay - firstDay; distance++) {
            days.add(day + distance);
            days.add(day - distance);
        }
        for (int candidateDay : days) {
            if (candidateDay < firstDay || candidateDay > lastDay) {
                continue;
            }
            for (int index : byDay.getOrDefault(candidateDay, List.of())) {
                Draft draft = drafts.get(index);
                if (draft.facility().equals(facility)
                        && draft.category().equals("ORGANISM_ISOLATED")
                        && (draft.specimen().equals("BLOOD") || draft.specimen().equals("URINE"))
                        && !draft.planted()
                        && !(withoutEsbl && draft.hasPhenotype("ESBL"))) {
                    drafts.set(index, draft.planted(isolate));
                    return;
                }
            }
        }
        throw new IllegalStateException("A planted Microbiology story found no culture to replace.");
    }

    // ---- susceptibility results (S3b.13) ----

    /**
     * Draws the letters of every final isolate, in draft order and, within a culture, in isolate order, and puts them
     * on the drafts. Only screened isolates of organisms with a panel draw; see {@link #letters}.
     */
    private static void drawSusceptibility(List<Draft> drafts, Vocabulary vocabulary, RandomGenerator ast) {
        for (int i = 0; i < drafts.size(); i++) {
            Draft draft = drafts.get(i);
            if (draft.isolates().isEmpty()) {
                continue;
            }
            List<IsolateDraft> drawn = new ArrayList<>();
            for (IsolateDraft isolate : draft.isolates()) {
                drawn.add(
                        isolate.screenComplete()
                                ? isolate.withSusceptibility(letters(
                                        isolate.organism(), isolate.phenotypes(), draft.specimen(), vocabulary, ast))
                                : isolate);
            }
            drafts.set(i, draft.withIsolates(drawn));
        }
    }

    /**
     * The letters of one screened isolate, keyed by antibiotic code in panel order (empty for an organism without a
     * panel, which draws nothing). One draw per antibiotic of the group panel, in panel order, always. Then, under the
     * precedence rule: a code gets a letter only when the form reports it for the organism and, for a urine-only code,
     * the specimen is urine; its profile's rule gives the letter; the phenotypes force theirs ({@link #FORCED}) on the
     * codes that have one; and {@link #SAME_AS} copies a letter.
     *
     * @param specimen the culture's specimen ({@code BLOOD}, {@code URINE} or {@code OTHER})
     * @throws IllegalStateException if a code with a letter has no rule
     */
    static Map<String, String> letters(
            String organism, List<String> phenotypes, String specimen, Vocabulary vocabulary, RandomGenerator ast) {
        Optional<Panel> panel = vocabulary.panelFor(organism);
        if (panel.isEmpty()) {
            return Map.of();
        }
        Map<String, Rule> rules = RATES.getOrDefault(profile(organism, phenotypes), Map.of());
        Map<String, String> letters = new LinkedHashMap<>();
        for (String antibiotic : panel.get().antibiotics()) {
            double u = ast.nextDouble();
            boolean reported = vocabulary.onPanel(organism, antibiotic)
                    && (!vocabulary.antibioticPanels().isUrineOnly(antibiotic) || specimen.equals("URINE"));
            if (!reported) {
                continue;
            }
            Rule rule = rules.get(antibiotic);
            if (rule != null) {
                letters.put(antibiotic, rule.letter(antibiotic, u));
            } else if (SAME_AS.containsKey(antibiotic)) {
                // Filled in below, once the source has its final letter; the key keeps its panel position.
                letters.put(antibiotic, null);
            } else {
                throw new IllegalStateException(
                        "The Microbiology seed's rate table does not cover the culture form's antibiotic panel.");
            }
        }
        for (String phenotype : phenotypes) {
            for (String antibiotic : FORCED.getOrDefault(phenotype, List.of())) {
                letters.computeIfPresent(antibiotic, (code, letter) -> "R");
            }
        }
        for (Map.Entry<String, String> entry : letters.entrySet()) {
            if (entry.getValue() == null) {
                String source = letters.get(SAME_AS.get(entry.getKey()));
                if (source == null) {
                    throw new IllegalStateException(
                            "The Microbiology seed's rate table does not cover the culture form's antibiotic panel.");
                }
                entry.setValue(source);
            }
        }
        return letters;
    }

    /**
     * The rate profile ({@link #RATES}) of an isolate: CRE, then ESBL, for Enterobacterales; MBL for
     * <i>P. aeruginosa</i> and <i>A. baumannii</i>; MRSA for <i>S. aureus</i>; otherwise the organism's own. ICR and
     * VRE change no rate: they only force letters ({@link #FORCED}). Null for an organism without a profile.
     */
    static String profile(String organism, List<String> phenotypes) {
        if (ENTEROBACTERALES.contains(organism)) {
            if (phenotypes.contains("CRE")) {
                return "CRE";
            }
            if (phenotypes.contains("ESBL")) {
                return organism.equals("ESCHERICHIA_COLI") ? "ESBL_ESCHERICHIA_COLI" : "ESBL";
            }
        }
        return switch (organism) {
            case "PSEUDOMONAS_AERUGINOSA", "ACINETOBACTER_BAUMANNII" ->
                phenotypes.contains("MBL") ? organism + "_MBL" : organism;
            case "STAPHYLOCOCCUS_AUREUS" -> phenotypes.contains("MRSA") ? organism + "_MRSA" : organism;
            default -> BASE_PROFILES.get(organism);
        };
    }

    // ---- results ----

    /** The culture form's fields, as result entry stores them. */
    private static JsonNode attributes(Draft draft) {
        ObjectNode attributes = JsonNodeFactory.instance.objectNode();
        attributes.put("specimen", draft.specimen());
        if (draft.specimenOther() != null) {
            attributes.put("specimen_other", draft.specimenOther());
        }
        attributes.put("category", draft.category());
        if (!draft.isolates().isEmpty()) {
            ArrayNode entries = attributes.putArray("isolates");
            for (IsolateDraft isolate : draft.isolates()) {
                ObjectNode entry = entries.addObject();
                entry.put("organism", isolate.organism());
                entry.put("screen_complete", isolate.screenComplete());
                if (isolate.screenComplete()) {
                    ArrayNode phenotypes = entry.putArray("phenotypes");
                    PHENOTYPE_ORDER.stream()
                            .filter(isolate.phenotypes()::contains)
                            .forEach(phenotypes::add);
                }
                // S3b.13: the letters in panel order; no key when the isolate has none (never an empty object).
                if (!isolate.susceptibility().isEmpty()) {
                    ObjectNode letters = entry.putObject("susceptibility");
                    isolate.susceptibility().forEach(letters::put);
                }
            }
        }
        // As the jsonb column returns it.
        return WRITER.readTree(WRITER.writeValueAsString(attributes));
    }

    // ---- patients ----

    private static Patient newPatient(
            RandomGenerator random, Set<String> codes, SeedIds ids, Instant createdAt, int facilityRegion) {
        String code;
        do {
            StringBuilder text = new StringBuilder("P-");
            for (int i = 0; i < 6; i++) {
                text.append(
                        ClinicalSeedGenerator.ALPHABET.charAt(random.nextInt(ClinicalSeedGenerator.ALPHABET.length())));
            }
            code = text.toString();
        } while (!codes.add(code));
        String sex = random.nextDouble() < ClinicalSeedGenerator.FEMALE_SHARE ? "F" : "M";
        String ageBand = ClinicalSeedGenerator.AGE_BANDS[
                ClinicalSeedGenerator.weighted(ClinicalSeedGenerator.AGE_WEIGHTS, random)];
        int region = random.nextDouble() < HOME_REGION
                ? facilityRegion
                : ClinicalSeedGenerator.weighted(ClinicalSeedGenerator.REGION_WEIGHTS, random) + 1;
        return new Patient(ids.next(createdAt), code, sex, ageBand, region, createdAt);
    }

    // ---- helpers ----

    private static String pick(Map<String, Double> weights, RandomGenerator random) {
        double u = random.nextDouble();
        double cumulative = 0;
        String last = null;
        for (Map.Entry<String, Double> entry : weights.entrySet()) {
            cumulative += entry.getValue();
            last = entry.getKey();
            if (u < cumulative) {
                return last;
            }
        }
        return last;
    }

    /** Antibiotic code, rule, code, rule, ... in order. */
    private static Map<String, Rule> rules(Object... codesAndRules) {
        Map<String, Rule> rules = new LinkedHashMap<>();
        for (int i = 0; i < codesAndRules.length; i += 2) {
            if (rules.put((String) codesAndRules[i], (Rule) codesAndRules[i + 1]) != null) {
                throw new IllegalStateException("a code appears twice in a rate profile");
            }
        }
        return Collections.unmodifiableMap(rules);
    }

    /** Profile name, rules, name, rules, ... in order (a map that answers a null key with nothing). */
    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Rule>> rateTable(Object... namesAndRules) {
        Map<String, Map<String, Rule>> table = new LinkedHashMap<>();
        for (int i = 0; i < namesAndRules.length; i += 2) {
            table.put((String) namesAndRules[i], (Map<String, Rule>) namesAndRules[i + 1]);
        }
        return Collections.unmodifiableMap(table);
    }

    private static Map<String, Double> orderedWeights(Object... keysAndWeights) {
        Map<String, Double> weights = new LinkedHashMap<>();
        double total = 0;
        for (int i = 0; i < keysAndWeights.length; i += 2) {
            double weight = (Double) keysAndWeights[i + 1];
            weights.put((String) keysAndWeights[i], weight);
            total += weight;
        }
        if (Math.abs(total - 1) > 1e-9) {
            throw new IllegalStateException("weights must sum to 1");
        }
        return Collections.unmodifiableMap(weights);
    }
}
