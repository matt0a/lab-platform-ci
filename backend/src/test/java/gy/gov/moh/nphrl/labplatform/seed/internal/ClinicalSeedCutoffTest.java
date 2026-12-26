package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Patient;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Result;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Sample;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The seed cutoff (plan S2.14): the generator draws every value exactly as without a cutoff, then keeps or leaves out
 * whole rows, never changing one. A sample is kept when it was collected and received at or before the cutoff; a
 * result when it was entered at or before it (released results were entered on release); a patient with a kept sample.
 * So no kept row has a time after the cutoff, and a later cutoff only adds rows.
 */
class ClinicalSeedCutoffTest {

    private static final LocalDate ANCHOR = LocalDate.parse("2026-11-16");
    private static final Map<String, ResultForm> FORMS = RealResultForms.load();

    /** The whole 180 days: the data of a run after the anchor day. */
    private static final ClinicalSeedData FULL = generate(SeedContext.of(ANCHOR));

    /** 14:00 on the anchor day, Guyana time. */
    private static final Instant TWO_PM = guyana(ANCHOR, 14, 0);

    private static final ClinicalSeedData AT_TWO_PM = generate(SeedContext.of(ANCHOR, TWO_PM));

    private static ClinicalSeedData generate(SeedContext context) {
        return new ClinicalSeedGenerator().generate(FORMS, context);
    }

    private static Instant guyana(LocalDate day, int hour, int minute) {
        return day.atTime(LocalTime.of(hour, minute)).atZone(SeedContext.ZONE).toInstant();
    }

    // ---- the cutoff itself ----

    @Test
    void theCutoffIsTheEarlierOfNowAndTheEndOfTheAnchorDay() {
        Instant end = guyana(ANCHOR.plusDays(1), 0, 0);

        assertThat(SeedContext.of(ANCHOR).cutoff()).isEqualTo(end);
        assertThat(SeedContext.of(ANCHOR).end()).isEqualTo(end);
        assertThat(SeedContext.of(ANCHOR, TWO_PM).cutoff()).isEqualTo(TWO_PM);
        assertThat(SeedContext.of(ANCHOR, end.plusSeconds(3 * 86_400)).cutoff()).isEqualTo(end);
        assertThat(SeedContext.of(ANCHOR, end).cutoff()).isEqualTo(end);
        assertThatThrownBy(() -> new SeedContext(SeedContext.SEED, ANCHOR, end.plusNanos(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- past anchor ----

    /** A run after the anchor day keeps the whole anchor day: the same rows as a run long after it. */
    @Test
    void aPastAnchorKeepsTheWholeAnchorDay() {
        ClinicalSeedData later = generate(SeedContext.of(ANCHOR, Instant.parse("2027-01-01T00:00:00Z")));

        assertThat(ClinicalSeedGeneratorTest.canonical(later)).isEqualTo(ClinicalSeedGeneratorTest.canonical(FULL));
        assertThat(FULL.samples().stream().filter(s -> s.day() == SeedContext.DAYS - 1))
                .isNotEmpty();
        assertThat(FULL.samples().stream()
                        .map(Sample::receivedAt)
                        .max(Instant::compareTo)
                        .orElseThrow())
                .as("the whole anchor day, past 14:00")
                .isAfter(TWO_PM);
    }

    // ---- same-day anchor at 14:00 ----

    @Test
    void aSameDayRunAtTwoPmKeepsNoTimeAfterTwoPm() {
        assertThat(AT_TWO_PM.samples()).isNotEmpty().allSatisfy(s -> {
            assertThat(s.collectedAt()).isBeforeOrEqualTo(TWO_PM);
            assertThat(s.receivedAt()).isBeforeOrEqualTo(TWO_PM);
        });
        assertThat(AT_TWO_PM.results()).isNotEmpty().allSatisfy(r -> {
            assertThat(r.receivedAt()).isBeforeOrEqualTo(r.enteredAt());
            assertThat(r.enteredAt()).isBeforeOrEqualTo(TWO_PM);
            if (r.releasedAt() != null) {
                assertThat(r.releasedAt()).isBeforeOrEqualTo(TWO_PM);
            }
        });
        assertThat(AT_TWO_PM.patients())
                .allSatisfy(p -> assertThat(p.createdAt()).isBeforeOrEqualTo(TWO_PM));
        assertThat(AT_TWO_PM.samples().stream().filter(s -> s.day() == SeedContext.DAYS - 1))
                .as("the anchor day's morning is there")
                .isNotEmpty();
    }

    /** Kept rows are the full rows unchanged, selected by the rule; nothing is altered. */
    @Test
    void theKeptRowsAreExactlyTheFullRowsTheRuleSelects() {
        Map<UUID, Sample> keptSamples = byId(
                FULL.samples().stream()
                        .filter(s -> !s.collectedAt().isAfter(TWO_PM)
                                && !s.receivedAt().isAfter(TWO_PM))
                        .toList(),
                Sample::id);
        List<Result> keptResults = FULL.results().stream()
                .filter(r ->
                        keptSamples.containsKey(r.sampleId()) && !r.enteredAt().isAfter(TWO_PM))
                .toList();
        Set<UUID> patientsWithSamples =
                keptSamples.values().stream().map(Sample::patientId).collect(Collectors.toSet());

        assertThat(AT_TWO_PM.samples())
                .containsExactlyElementsOf(FULL.samples().stream()
                        .filter(s -> keptSamples.containsKey(s.id()))
                        .toList());
        assertThat(AT_TWO_PM.results()).containsExactlyElementsOf(keptResults);
        assertThat(AT_TWO_PM.patients())
                .containsExactlyElementsOf(FULL.patients().stream()
                        .filter(p -> patientsWithSamples.contains(p.id()))
                        .toList());
    }

    /** A sample received before 14:00 whose result is entered after it is there without that result. */
    @Test
    void aSampleReceivedBeforeTwoPmWhoseResultIsEnteredLaterIsKeptWithoutIt() {
        Set<UUID> keptSamples = AT_TWO_PM.samples().stream().map(Sample::id).collect(Collectors.toSet());
        Set<UUID> keptResults = AT_TWO_PM.results().stream().map(Result::id).collect(Collectors.toSet());

        List<Result> enteredLater = FULL.results().stream()
                .filter(r -> keptSamples.contains(r.sampleId()) && r.enteredAt().isAfter(TWO_PM))
                .toList();

        assertThat(enteredLater)
                .as("released results of the morning's samples are entered after 14:00")
                .anySatisfy(r -> assertThat(r.releasedAt()).isNotNull());
        assertThat(enteredLater).allSatisfy(r -> assertThat(keptResults).doesNotContain(r.id()));
    }

    /**
     * A result that is unreleased in the full data (its release would fall after the anchor day, or it was held back)
     * and was entered after 14:00 is left out, not kept with its later entry time.
     */
    @Test
    void anOriginallyUnreleasedResultEnteredAfterTwoPmIsLeftOut() {
        Set<UUID> keptResults = AT_TWO_PM.results().stream().map(Result::id).collect(Collectors.toSet());

        List<Result> unreleasedEnteredLater = FULL.results().stream()
                .filter(r -> r.releasedAt() == null && r.enteredAt().isAfter(TWO_PM))
                .toList();

        assertThat(unreleasedEnteredLater).isNotEmpty();
        assertThat(unreleasedEnteredLater)
                .allSatisfy(r -> assertThat(keptResults).doesNotContain(r.id()));
        assertThat(AT_TWO_PM.results())
                .as("unreleased results entered before 14:00 stay, unreleased")
                .anySatisfy(r -> assertThat(r.releasedAt()).isNull());
    }

    // ---- Guyana midnight edges ----

    /** A run at the very start of the anchor day (Guyana midnight, 04:00 UTC) has nothing of the anchor day. */
    @Test
    void aRunAtGuyanaMidnightStartingTheAnchorDayHasNoAnchorDayRows() {
        Instant midnight = guyana(ANCHOR, 0, 0);
        assertThat(midnight).isEqualTo(Instant.parse("2026-11-16T04:00:00Z"));

        ClinicalSeedData data = generate(SeedContext.of(ANCHOR, midnight));

        assertThat(data.samples())
                .isNotEmpty()
                .allSatisfy(s -> assertThat(s.receivedAt()).isBefore(midnight));
        assertThat(data.samples().stream().filter(s -> s.day() == SeedContext.DAYS - 1))
                .isEmpty();
        assertThat(data.results()).allSatisfy(r -> assertThat(r.enteredAt()).isBeforeOrEqualTo(midnight));
        assertThat(data.samples().stream().filter(s -> s.day() == SeedContext.DAYS - 2))
                .as("the day before is complete")
                .hasSameSizeAs(FULL.samples().stream()
                        .filter(s -> s.day() == SeedContext.DAYS - 2)
                        .toList());
    }

    /** A run at or after the midnight ending the anchor day keeps everything. */
    @Test
    void aRunAtOrAfterTheMidnightEndingTheAnchorDayKeepsEverything() {
        Instant end = guyana(ANCHOR.plusDays(1), 0, 0);
        String full = ClinicalSeedGeneratorTest.canonical(FULL);

        assertThat(ClinicalSeedGeneratorTest.canonical(generate(SeedContext.of(ANCHOR, end))))
                .isEqualTo(full);
        assertThat(ClinicalSeedGeneratorTest.canonical(generate(SeedContext.of(ANCHOR, end.plusNanos(1)))))
                .isEqualTo(full);
    }

    /** "At or before": a sample received exactly at the cutoff is kept; one nanosecond earlier it is not. */
    @Test
    void aSampleReceivedExactlyAtTheCutoffIsKept() {
        Sample last = AT_TWO_PM.samples().stream()
                .max((a, b) -> a.receivedAt().compareTo(b.receivedAt()))
                .orElseThrow();

        ClinicalSeedData exactly = generate(SeedContext.of(ANCHOR, last.receivedAt()));
        ClinicalSeedData justBefore =
                generate(SeedContext.of(ANCHOR, last.receivedAt().minusNanos(1)));

        assertThat(exactly.samples()).contains(last);
        assertThat(justBefore.samples()).doesNotContain(last);
    }

    // ---- determinism ----

    /**
     * SHA-256 of the canonical rows for {@link SeedContext#SEED}, anchor 2026-11-16 and the cutoff 14:00 Guyana time
     * on that day (a fixed clock), as {@code ClinicalSeedGeneratorTest} pins the whole 180 days.
     *
     * <p>S3.14 (D117) changed it (from {@link #PINNED_SHA256_AT_TWO_PM_WITHOUT_ELISA}): the HIV Ag/Ab ELISA results
     * were added; {@link #theOtherRowsAtTwoPmAreUnchangedByTheElisa} shows every other row is as before.
     */
    private static final String PINNED_SHA256_AT_TWO_PM =
            "0e4670a3a1eae58ae904a0b0142034f4f73a02a52404bf05a2192a401f3b043d";

    /** The 14:00 pin before S3.14, without HIV Ag/Ab ELISA results. */
    private static final String PINNED_SHA256_AT_TWO_PM_WITHOUT_ELISA =
            "a484cc7f4c52dcd47ba69bc82160308b34fda3a2cb323a5acb4ce35c313290c5";

    /** S3.14: at the 14:00 cutoff too, without the ELISA results the rows give the previous pin. */
    @Test
    void theOtherRowsAtTwoPmAreUnchangedByTheElisa() throws Exception {
        ClinicalSeedData withoutElisa = ClinicalSeedGeneratorTest.withoutElisa(AT_TWO_PM);

        assertThat(withoutElisa.results()).hasSizeLessThan(AT_TWO_PM.results().size());
        assertThat(sha256(ClinicalSeedGeneratorTest.canonical(withoutElisa)))
                .isEqualTo(PINNED_SHA256_AT_TWO_PM_WITHOUT_ELISA);
    }

    // ---- HIV Ag/Ab ELISA results at a quarter's start (S3.14) ----

    /** A quarter that begins on a Saturday (1 April 2028): no working day until Monday 3 April. */
    private static final LocalDate QUARTER = LocalDate.parse("2028-04-01");

    /**
     * The kept ELISA rows are exactly the generated ELISA results entered at or before "now" (the same rule as
     * {@link #theKeptRowsAreExactlyTheFullRowsTheRuleSelects}), whatever their day: at a weekend that opens a quarter
     * and before 07:30 on its first Monday the quarter holds none; at the end of the Monday it holds the Monday's; at
     * 07:00 on the Tuesday a Monday result is kept only if it was entered by then (the late-entry case with a
     * test-only seed: {@link #aPreviousDaysElisaResultEnteredAfterTheNextMorningsCutoffIsAbsentAndOneEnteredBeforeItIsKept}).
     * Each "now" is a run on that day (anchor = that day), as the seed runs in CI; each case compares sets, never a
     * count by date alone.
     */
    @Test
    void elisaRowsAreKeptExactlyWhenEnteredByTheCutoff() {
        assertThat(QUARTER.getDayOfWeek()).isEqualTo(java.time.DayOfWeek.SATURDAY);
        assertThat(QUARTER.getDayOfMonth()).isEqualTo(1);
        assertThat(QUARTER.getMonthValue() % 3).isEqualTo(1);
        LocalDate sunday = QUARTER.plusDays(1);
        LocalDate monday = QUARTER.plusDays(2);
        LocalDate tuesday = QUARTER.plusDays(3);

        // (a) the Saturday and the Sunday, to the end of each day: nothing in the quarter.
        assertThat(keptElisaOfTheQuarter(QUARTER, SeedContext.of(QUARTER).end()))
                .isEmpty();
        assertThat(keptElisaOfTheQuarter(sunday, SeedContext.of(sunday).end())).isEmpty();
        // (b) the Monday at 07:00, before the first weekday receipt at 07:30: still nothing.
        assertThat(keptElisaOfTheQuarter(monday, guyana(monday, 7, 0))).isEmpty();
        // (c) the end of the Monday: the Monday's ELISA results, 1 to 3 on a working day, all entered by then.
        assertThat(keptElisaOfTheQuarter(monday, SeedContext.of(monday).end()))
                .hasSizeBetween(1, 3)
                .allSatisfy(
                        r -> assertThat(r.receivedAt().atZone(SeedContext.ZONE).toLocalDate())
                                .isEqualTo(monday));
        // (d) the Tuesday at 07:00, with the production seed: the same rule (its Monday has one ELISA result, entered
        // by then, so it is kept). The late-entry case needs a test-only seed: see the next test.
        Instant tuesdayMorning = guyana(tuesday, 7, 0);
        assertThat(keptElisaOfTheQuarter(SeedContext.SEED, tuesday, tuesdayMorning))
                .hasSize(1)
                .allSatisfy(r -> assertThat(r.enteredAt()).isBeforeOrEqualTo(tuesdayMorning));
    }

    /**
     * A test-only seed ({@code SEED + 1}; the production seed and every pin are untouched) whose run on Tuesday
     * 4 April 2028 gives the quarter's first Monday two ELISA results: one released on the Tuesday after 07:00, so
     * entered then, and one entered on the Monday. (With the production seed the Monday of a Tuesday run always has
     * one ELISA result: the ELISA's draws depend only on the pattern of working days, not on the dates.)
     */
    private static final long LATE_ENTRY_SEED = SeedContext.SEED + 1;

    /**
     * Plan S3.14, acceptance row 11, case (d): at 07:00 on the Tuesday, a Monday ELISA result entered later on the
     * Tuesday is absent, and one entered by 07:00 is present; the kept set is exactly the rule's.
     */
    @Test
    void aPreviousDaysElisaResultEnteredAfterTheNextMorningsCutoffIsAbsentAndOneEnteredBeforeItIsKept() {
        LocalDate monday = QUARTER.plusDays(2);
        LocalDate tuesday = QUARTER.plusDays(3);
        Instant tuesdayMorning = guyana(tuesday, 7, 0);

        List<Result> mondays = elisaOfTheQuarter(generate(new SeedContext(LATE_ENTRY_SEED, tuesday))).stream()
                .filter(r ->
                        r.receivedAt().atZone(SeedContext.ZONE).toLocalDate().equals(monday))
                .toList();
        List<Result> enteredLater = mondays.stream()
                .filter(r -> r.enteredAt().isAfter(tuesdayMorning))
                .toList();
        List<Result> enteredBefore = mondays.stream()
                .filter(r -> !r.enteredAt().isAfter(tuesdayMorning))
                .toList();
        assertThat(enteredLater)
                .as("a Monday result entered on the Tuesday after 07:00")
                .isNotEmpty()
                .allSatisfy(r -> {
                    assertThat(r.releasedAt()).as("entered on its release (D8)").isEqualTo(r.enteredAt());
                    assertThat(r.enteredAt().atZone(SeedContext.ZONE).toLocalDate())
                            .isEqualTo(tuesday);
                });
        assertThat(enteredBefore)
                .as("a Monday result entered by 07:00 on the Tuesday")
                .isNotEmpty();

        List<Result> kept = keptElisaOfTheQuarter(LATE_ENTRY_SEED, tuesday, tuesdayMorning);
        assertThat(kept).doesNotContainAnyElementsOf(enteredLater);
        assertThat(kept).containsAll(enteredBefore);
        assertThat(kept)
                .as("nothing received on the Tuesday before 07:30")
                .containsExactlyInAnyOrderElementsOf(enteredBefore);
    }

    /** As {@link #keptElisaOfTheQuarter(long, LocalDate, Instant)} with the production seed. */
    private static List<Result> keptElisaOfTheQuarter(LocalDate anchor, Instant now) {
        return keptElisaOfTheQuarter(SeedContext.SEED, anchor, now);
    }

    /**
     * The ELISA rows of the quarter kept by a run on {@code anchor} at {@code now} with {@code seed}, after checking
     * that they are exactly the whole day's generated ELISA rows of the quarter whose sample was received and whose
     * result was entered at or before {@code now}.
     */
    private static List<Result> keptElisaOfTheQuarter(long seed, LocalDate anchor, Instant now) {
        Instant end = new SeedContext(seed, anchor).end();
        SeedContext context = new SeedContext(seed, anchor, now.isBefore(end) ? now : end);
        List<Result> kept = elisaOfTheQuarter(generate(context));
        Instant cutoff = context.cutoff();
        ClinicalSeedData whole = generate(new SeedContext(seed, anchor));
        Set<UUID> keptSamples = whole.samples().stream()
                .filter(s -> !s.collectedAt().isAfter(cutoff) && !s.receivedAt().isAfter(cutoff))
                .map(Sample::id)
                .collect(Collectors.toSet());
        List<Result> expected = elisaOfTheQuarter(whole).stream()
                .filter(r ->
                        keptSamples.contains(r.sampleId()) && !r.enteredAt().isAfter(cutoff))
                .toList();

        assertThat(kept).as("%s at %s", anchor, now).containsExactlyElementsOf(expected);
        return kept;
    }

    /** The ELISA results received in the quarter (on or after {@link #QUARTER}, Guyana time). */
    private static List<Result> elisaOfTheQuarter(ClinicalSeedData data) {
        return data.results().stream()
                .filter(r -> r.testCode().equals(ClinicalSeedGenerator.HIV_ELISA))
                .filter(r ->
                        !r.receivedAt().atZone(SeedContext.ZONE).toLocalDate().isBefore(QUARTER))
                .toList();
    }

    @Test
    void theSameSeedAnchorAndCutoffGiveIdenticalRows() throws Exception {
        ClinicalSeedData again = generate(SeedContext.of(ANCHOR, TWO_PM));

        assertThat(ClinicalSeedGeneratorTest.canonical(again))
                .isEqualTo(ClinicalSeedGeneratorTest.canonical(AT_TWO_PM));
        assertThat(sha256(ClinicalSeedGeneratorTest.canonical(AT_TWO_PM))).isEqualTo(PINNED_SHA256_AT_TWO_PM);
    }

    /**
     * Two cutoffs: every row present at the earlier one is present, identical, at the later one (only additions). A
     * result entered between the two is absent at 12:00 and present at 14:00, with its sample at both.
     */
    @Test
    void aLaterCutoffOnlyAddsRows() {
        Instant noon = guyana(ANCHOR, 12, 0);
        ClinicalSeedData atNoon = generate(SeedContext.of(ANCHOR, noon));

        assertThat(AT_TWO_PM.patients()).containsAll(atNoon.patients());
        assertThat(AT_TWO_PM.samples()).containsAll(atNoon.samples());
        assertThat(AT_TWO_PM.results()).containsAll(atNoon.results());
        Map<UUID, Sample> samplesAtNoon = byId(atNoon.samples(), Sample::id);
        Map<UUID, Patient> patientsAtNoon = byId(atNoon.patients(), Patient::id);
        assertThat(patientsAtNoon).isNotEmpty();

        List<Result> enteredBetween = AT_TWO_PM.results().stream()
                .filter(r -> r.enteredAt().isAfter(noon))
                .toList();
        assertThat(enteredBetween)
                .as("results entered between 12:00 and 14:00")
                .isNotEmpty()
                .anySatisfy(r -> assertThat(samplesAtNoon).containsKey(r.sampleId()));
        assertThat(atNoon.results()).doesNotContainAnyElementsOf(enteredBetween);
    }

    private static <T> Map<UUID, T> byId(List<T> rows, Function<T, UUID> id) {
        return rows.stream().collect(Collectors.toMap(id, Function.identity()));
    }

    private static String sha256(String text) throws Exception {
        return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }
}
