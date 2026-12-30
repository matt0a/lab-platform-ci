package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.ControlLevel;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.KitControl;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.KitQc;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.LimitControl;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.LimitQc;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.NumericQc;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.QcTest;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.Side;
import gy.gov.moh.nphrl.labplatform.seed.internal.PlantedQcProblems.FixedZ;
import gy.gov.moh.nphrl.labplatform.seed.internal.PlantedQcProblems.KitReading;
import gy.gov.moh.nphrl.labplatform.seed.internal.PlantedQcProblems.LimitReading;
import gy.gov.moh.nphrl.labplatform.seed.internal.PlantedQcProblems.UniformZ;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Lot;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Measurement;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Run;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.random.RandomGenerator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generates the QC seed (plan S1.10, synthetic-data skill) from the QC configuration, in memory and without a
 * database, so it can be tested directly. Deterministic: each test has its own random stream
 * ({@code qc/<department>/<test>}, plus {@code .../ids} for the row ids).
 *
 * <p><b>Numeric tests</b> (Haem/Chem): every configured control level (three for haemoglobin and WBC, two for glucose
 * and creatinine, S2.15) gets two lots. The lot in the configuration is
 * the current one, in use from day {@value #LOT_CHANGE_DAY}; the previous lot (days 0-89) has a derived lot number
 * (three months earlier, e.g. {@code GLU-L1-2611} → {@code GLU-L1-2608}) and a target mean
 * {@value #PREVIOUS_LOT_OFFSET_TEXT} SD lower, with the same SD. One run per day (weekends too), every level in it:
 * the run starts between 07:00 and 08:15 Guyana time and the levels are read 3-9 minutes apart. Readings are
 * {@code target + z * SD} with z ~ N(0, 1), rounded to the test's display decimals + {@value #EXTRA_DECIMALS}, and
 * redrawn while their exact z-score would
 *
 * <ul>
 *   <li>complete a reject rule ({@link RejectRuleGuard}), or change a planted pattern that follows it, or
 *   <li>lie on a rule limit (0, ±1, ±2, ±3 SD, within {@value #THRESHOLD_MARGIN}), so exact and floating-point
 *       evaluations agree.
 * </ul>
 *
 * <p><b>Qualitative tests</b> (Serology): one lot per kit control for the whole window, one run per day between 09:00
 * and 11:00, the controls read 2-6 minutes apart, each reading its expected value. The configuration names no retired
 * test (the loader refuses one), so retired tests get no seeded lots or runs.
 *
 * <p><b>Limit controls</b> (the HIV Ag/Ab ELISA, S3.13 U4a4b, D107): one lot per control for the whole window, one run
 * per working day (Monday to Friday, Guyana time) between 09:00 and 11:00, all four controls read at the run's instant
 * (one plate). Every run makes the same five draws (the time, three Gaussians and one uniform; {@link #LIMIT_MODELS}),
 * so a planted reading never shifts later draws. The clamps keep every drawn reading at least 0.030 OD inside its kit
 * limit, and the highest negative control is never below the negative control mean. A limit-control test without a
 * reading model here, or whose configured levels, sides or limits do not match it, is refused before anything is
 * generated.
 *
 * <p>The {@link PlantedQcProblems} replace the drawn readings on their days.
 *
 * <p>Plan S2.16: the generator refuses, before generating anything, a configuration where a lot it would create (the
 * configured one or the derived previous one) has its target mean ± 10 SD outside the test's plausible range.
 */
final class QcSeedGenerator {

    /** Day of the lot change: the configured (current) lot is used from this day on. */
    static final int LOT_CHANGE_DAY = 90;

    /** Readings carry this many decimals more than the test displays. */
    static final int EXTRA_DECIMALS = 2;

    /** A z-score this close to a rule limit is redrawn. */
    static final double THRESHOLD_MARGIN = 1e-6;

    static final String PREVIOUS_LOT_OFFSET_TEXT = "0.8";

    private static final BigDecimal PREVIOUS_LOT_OFFSET = new BigDecimal(PREVIOUS_LOT_OFFSET_TEXT);

    private static final LocalTime NUMERIC_RUN_FROM = LocalTime.of(7, 0);
    private static final int NUMERIC_RUN_WINDOW_SECONDS = 75 * 60;
    private static final LocalTime KIT_RUN_FROM = LocalTime.of(9, 0);
    private static final int KIT_RUN_WINDOW_SECONDS = 120 * 60;

    private static final int MAX_DRAWS = 10_000;

    private static final Pattern LOT_WITH_YEAR_MONTH = Pattern.compile("^(.*?)(\\d{2})(\\d{2})$");

    /**
     * @param tests the QC configuration ({@code QcConfigDirectory.findAll()}); every planted problem must name a
     *     configured test and level or control
     */
    QcSeedData generate(List<QcTest> tests, SeedContext context) {
        checkPlantedProblemsAreConfigured(tests);
        checkLotsFitThePlausibleRange(tests);
        checkLimitControlsHaveAReadingModel(tests);
        List<Lot> lots = new ArrayList<>();
        List<Run> runs = new ArrayList<>();
        List<Measurement> measurements = new ArrayList<>();
        for (QcTest test : tests) {
            switch (test) {
                case NumericQc numeric -> numeric(numeric, context, lots, runs, measurements);
                case KitQc kit -> kit(kit, context, lots, runs, measurements);
                case LimitQc limit -> limit(limit, context, lots, runs, measurements);
            }
        }
        return new QcSeedData(lots, runs, measurements);
    }

    // ---- numeric controls ----

    private static void numeric(
            NumericQc test, SeedContext context, List<Lot> lots, List<Run> runs, List<Measurement> measurements) {
        String stream = "qc/" + test.departmentCode() + "/" + test.testCode();
        RandomGenerator random = context.random(stream);
        SeedIds ids = new SeedIds(context.random(stream + "/ids"));
        int scale = test.displayDecimals() + EXTRA_DECIMALS;
        Instant windowStart = context.dayStart(0);
        Instant change = context.dayStart(LOT_CHANGE_DAY);

        // Per level: [previous lot, current lot].
        Map<Integer, Lot[]> lotsByLevel = new TreeMap<>();
        for (ControlLevel level : test.levels()) {
            BigDecimal previousMean = previousMean(level, scale);
            Lot previous = new Lot(
                    ids.next(windowStart),
                    test.departmentId(),
                    test.testDefinitionId(),
                    test.testCode(),
                    QcSeedData.NUMERIC,
                    level.level(),
                    null,
                    previousLotNumber(level.lot()),
                    previousMean,
                    level.sd(),
                    null,
                    null,
                    null,
                    windowStart,
                    change);
            Lot current = new Lot(
                    ids.next(change),
                    test.departmentId(),
                    test.testDefinitionId(),
                    test.testCode(),
                    QcSeedData.NUMERIC,
                    level.level(),
                    null,
                    level.lot(),
                    level.mean(),
                    level.sd(),
                    null,
                    null,
                    null,
                    change,
                    null);
            lotsByLevel.put(level.level(), new Lot[] {previous, current});
            lots.add(previous);
            lots.add(current);
        }

        Map<Integer, Map<Integer, BigDecimal>> planted = plantedValues(test, lotsByLevel, scale, random);
        Map<Integer, List<Double>> history = new HashMap<>();
        lotsByLevel.keySet().forEach(level -> history.put(level, new ArrayList<>()));

        for (int day = 0; day < SeedContext.DAYS; day++) {
            if (day == LOT_CHANGE_DAY) {
                // Sequences never span a lot change.
                history.values().forEach(List::clear);
            }
            int lotIndex = day < LOT_CHANGE_DAY ? 0 : 1;
            Instant runAt = context.date(day)
                    .atTime(NUMERIC_RUN_FROM)
                    .plusSeconds(random.nextInt(NUMERIC_RUN_WINDOW_SECONDS))
                    .atZone(SeedContext.ZONE)
                    .toInstant();
            Map<Integer, Instant> measuredAt = new LinkedHashMap<>();
            Instant time = runAt;
            for (int level : lotsByLevel.keySet()) {
                if (!measuredAt.isEmpty()) {
                    time = time.plusSeconds(random.nextInt(180, 541));
                }
                measuredAt.put(level, time);
            }

            Map<Integer, BigDecimal> values = new TreeMap<>();
            Map<Integer, Double> zScores = new TreeMap<>();
            for (int level : lotsByLevel.keySet()) {
                BigDecimal value = planted.getOrDefault(level, Map.of()).get(day);
                if (value != null) {
                    values.put(level, value);
                    zScores.put(level, zScore(value, lotsByLevel.get(level)[lotIndex]));
                }
            }
            for (int level : lotsByLevel.keySet()) {
                if (values.containsKey(level)) {
                    continue;
                }
                Lot lot = lotsByLevel.get(level)[lotIndex];
                List<Double> plantedAfter = plantedBlockAfter(planted, lotsByLevel.get(level), level, day);
                BigDecimal value = draw(
                        random,
                        lot,
                        scale,
                        history.get(level),
                        zScores.values().stream().toList(),
                        plantedAfter);
                values.put(level, value);
                zScores.put(level, zScore(value, lot));
            }
            zScores.forEach((level, z) -> history.get(level).add(z));

            Run run = new Run(ids.next(runAt), test.departmentId(), test.testDefinitionId(), runAt, day);
            runs.add(run);
            for (int level : lotsByLevel.keySet()) {
                Instant at = measuredAt.get(level);
                measurements.add(new Measurement(
                        ids.next(at),
                        test.departmentId(),
                        test.testDefinitionId(),
                        QcSeedData.NUMERIC,
                        run.id(),
                        lotsByLevel.get(level)[lotIndex].id(),
                        values.get(level),
                        null,
                        at,
                        day));
            }
        }
    }

    /** A normal-noise reading that completes no reject rule and leaves the planted patterns unchanged. */
    private static BigDecimal draw(
            RandomGenerator random,
            Lot lot,
            int scale,
            List<Double> previous,
            List<Double> otherLevels,
            List<Double> plantedAfter) {
        for (int attempt = 0; attempt < MAX_DRAWS; attempt++) {
            BigDecimal value = valueAt(lot, random.nextGaussian(), scale);
            double z = zScore(value, lot);
            if (onRuleLimit(z)
                    || RejectRuleGuard.rejects(previous, z, otherLevels)
                    || (!plantedAfter.isEmpty() && RejectRuleGuard.disturbsPlanted(previous, z, plantedAfter))) {
                continue;
            }
            return value;
        }
        throw new IllegalStateException("The QC seed could not draw a reading without a reject pattern.");
    }

    /** Level → day → value of the planted readings of this test (drawn before the daily readings). */
    private static Map<Integer, Map<Integer, BigDecimal>> plantedValues(
            NumericQc test, Map<Integer, Lot[]> lotsByLevel, int scale, RandomGenerator random) {
        Map<Integer, Map<Integer, BigDecimal>> planted = new TreeMap<>();
        for (FixedZ fixed : PlantedQcProblems.FIXED) {
            if (!fixed.test().equals(test.testCode())) {
                continue;
            }
            for (int i = 0; i < fixed.zScores().size(); i++) {
                int day = fixed.firstDay() + i;
                Lot lot = lotOn(lotsByLevel.get(fixed.level()), day);
                BigDecimal exact = lot.targetMean().add(fixed.zScores().get(i).multiply(lot.targetSd()));
                BigDecimal value;
                try {
                    // Stored exactly, so the recomputed z-score is exactly the planted one.
                    value = exact.setScale(scale, RoundingMode.UNNECESSARY);
                } catch (ArithmeticException e) {
                    throw new IllegalStateException(
                            "A planted QC value needs more decimals than the readings carry.", e);
                }
                planted.computeIfAbsent(fixed.level(), level -> new TreeMap<>()).put(day, value);
            }
        }
        for (UniformZ uniform : PlantedQcProblems.UNIFORM) {
            if (!uniform.test().equals(test.testCode())) {
                continue;
            }
            for (int day = uniform.firstDay(); day <= uniform.lastDay(); day++) {
                Lot lot = lotOn(lotsByLevel.get(uniform.level()), day);
                planted.computeIfAbsent(uniform.level(), level -> new TreeMap<>())
                        .put(day, drawUniform(random, lot, scale, uniform));
            }
        }
        return planted;
    }

    private static BigDecimal drawUniform(RandomGenerator random, Lot lot, int scale, UniformZ uniform) {
        double low = uniform.low().doubleValue();
        double high = uniform.high().doubleValue();
        for (int attempt = 0; attempt < MAX_DRAWS; attempt++) {
            BigDecimal value = valueAt(lot, random.nextDouble(low, high), scale);
            BigDecimal z = exactZ(value, lot);
            if (z.compareTo(uniform.low()) >= 0 && z.compareTo(uniform.high()) <= 0) {
                return value;
            }
        }
        throw new IllegalStateException("The QC seed could not draw a planted shift reading.");
    }

    /** The planted z-scores on the days right after {@code day}, while they are consecutive and in the same lot. */
    private static List<Double> plantedBlockAfter(
            Map<Integer, Map<Integer, BigDecimal>> planted, Lot[] lots, int level, int day) {
        Map<Integer, BigDecimal> byDay = planted.getOrDefault(level, Map.of());
        List<Double> block = new ArrayList<>();
        Lot lot = lotOn(lots, day);
        for (int next = day + 1; next < SeedContext.DAYS && byDay.containsKey(next); next++) {
            if (lotOn(lots, next) != lot) {
                break;
            }
            block.add(zScore(byDay.get(next), lot));
        }
        return block;
    }

    private static Lot lotOn(Lot[] lots, int day) {
        return day < LOT_CHANGE_DAY ? lots[0] : lots[1];
    }

    private static BigDecimal valueAt(Lot lot, double z, int scale) {
        return lot.targetMean()
                .add(BigDecimal.valueOf(z).multiply(lot.targetSd()))
                .setScale(scale, RoundingMode.HALF_UP);
    }

    /** The exact z-score of a stored value against its lot's targets. */
    static BigDecimal exactZ(BigDecimal value, Lot lot) {
        return value.subtract(lot.targetMean()).divide(lot.targetSd(), MathContext.DECIMAL64);
    }

    private static double zScore(BigDecimal value, Lot lot) {
        return exactZ(value, lot).doubleValue();
    }

    private static boolean onRuleLimit(double z) {
        double magnitude = Math.abs(z);
        for (int limit = 0; limit <= 3; limit++) {
            if (Math.abs(magnitude - limit) < THRESHOLD_MARGIN) {
                return true;
            }
        }
        return false;
    }

    /** Three months before a lot number ending in YYMM ({@code GLU-L1-2611} → {@code GLU-L1-2608}); else {@code -P}. */
    static String previousLotNumber(String lot) {
        Matcher matcher = LOT_WITH_YEAR_MONTH.matcher(lot);
        if (matcher.matches()) {
            int month = Integer.parseInt(matcher.group(3));
            if (month >= 1 && month <= 12) {
                YearMonth previous = YearMonth.of(2000 + Integer.parseInt(matcher.group(2)), month)
                        .minusMonths(3);
                return matcher.group(1)
                        + String.format(Locale.ROOT, "%02d%02d", previous.getYear() % 100, previous.getMonthValue());
            }
        }
        return lot + "-P";
    }

    // ---- kit controls ----

    private static void kit(
            KitQc test, SeedContext context, List<Lot> lots, List<Run> runs, List<Measurement> measurements) {
        String stream = "qc/" + test.departmentCode() + "/" + test.testCode();
        RandomGenerator random = context.random(stream);
        SeedIds ids = new SeedIds(context.random(stream + "/ids"));
        Instant windowStart = context.dayStart(0);

        Map<String, Lot> lotsByControl = new LinkedHashMap<>();
        for (KitControl control : test.controls()) {
            Lot lot = new Lot(
                    ids.next(windowStart),
                    test.departmentId(),
                    test.testDefinitionId(),
                    test.testCode(),
                    QcSeedData.CATEGORICAL,
                    null,
                    control.name(),
                    kitLotNumber(test.testCode(), control.name()),
                    null,
                    null,
                    control.expected(),
                    null,
                    null,
                    windowStart,
                    null);
            lotsByControl.put(control.name(), lot);
            lots.add(lot);
        }

        for (int day = 0; day < SeedContext.DAYS; day++) {
            Instant runAt = context.date(day)
                    .atTime(KIT_RUN_FROM)
                    .plusSeconds(random.nextInt(KIT_RUN_WINDOW_SECONDS))
                    .atZone(SeedContext.ZONE)
                    .toInstant();
            Run run = new Run(ids.next(runAt), test.departmentId(), test.testDefinitionId(), runAt, day);
            runs.add(run);
            Instant time = runAt;
            boolean first = true;
            for (KitControl control : test.controls()) {
                if (!first) {
                    time = time.plusSeconds(random.nextInt(120, 361));
                }
                first = false;
                measurements.add(new Measurement(
                        ids.next(time),
                        test.departmentId(),
                        test.testDefinitionId(),
                        QcSeedData.CATEGORICAL,
                        run.id(),
                        lotsByControl.get(control.name()).id(),
                        null,
                        kitReading(test.testCode(), control, day),
                        time,
                        day));
            }
        }
    }

    private static String kitReading(String test, KitControl control, int day) {
        for (KitReading planted : PlantedQcProblems.KIT) {
            if (planted.test().equals(test) && planted.control().equals(control.name()) && planted.day() == day) {
                return planted.reads();
            }
        }
        return control.expected();
    }

    /** E.g. {@code dengue_igm}, {@code Positive control} → {@code DENGUE-IGM-PC-01}. */
    static String kitLotNumber(String test, String control) {
        StringBuilder initials = new StringBuilder();
        for (String word : control.trim().split("\\s+")) {
            initials.append(Character.toUpperCase(word.charAt(0)));
        }
        return test.toUpperCase(Locale.ROOT).replace('_', '-') + "-" + initials + "-01";
    }

    // ---- limit controls (S3.13 U4a4b, D107) ----

    /** Optical densities carry the ELISA form's three decimals. */
    private static final int OD_SCALE = 3;

    /**
     * The range of one limit control's drawn readings, {@code [min, max]} at {@value #OD_SCALE} decimals; the
     * configured control must have this level and {@code side}, and both ends must meet its kit limit.
     */
    record LimitModel(int level, Side side, BigDecimal min, BigDecimal max) {}

    private static final BigDecimal NC_MEAN_MIN = new BigDecimal("0.030");
    private static final BigDecimal NC_MEAN_MAX = new BigDecimal("0.120");
    private static final BigDecimal HIGHEST_NC_MIN = new BigDecimal("0.034");
    private static final BigDecimal HIGHEST_NC_MAX = new BigDecimal("0.140");
    private static final BigDecimal AB_PC_MIN = new BigDecimal("1.400");
    private static final BigDecimal AB_PC_MAX = new BigDecimal("2.900");
    private static final BigDecimal AG_PC_MIN = new BigDecimal("1.100");
    private static final BigDecimal AG_PC_MAX = new BigDecimal("2.600");

    /**
     * The limit-control tests the seed can generate, by test code, with the range of each control's drawn readings
     * ({@link #drawElisa}): the HIV Ag/Ab ELISA's negative control mean N(0.065, 0.010) clamped to 0.030-0.120, highest
     * negative control the mean plus U(0.004, 0.030) and at most 0.140, antibody positive control N(2.10, 0.20) clamped
     * to 1.40-2.90, antigen positive control N(1.70, 0.18) clamped to 1.10-2.60 (plan S3.13 U4a4b).
     */
    static final Map<String, List<LimitModel>> LIMIT_MODELS = Map.of(
            "hiv_elisa",
            List.of(
                    new LimitModel(1, Side.BELOW, NC_MEAN_MIN, NC_MEAN_MAX),
                    new LimitModel(2, Side.BELOW, HIGHEST_NC_MIN, HIGHEST_NC_MAX),
                    new LimitModel(3, Side.ABOVE, AB_PC_MIN, AB_PC_MAX),
                    new LimitModel(4, Side.ABOVE, AG_PC_MIN, AG_PC_MAX)));

    static final String LIMIT_WITHOUT_MODEL = "The QC seed has no reading model for a configured limit-control test, or"
            + " its configured levels, sides or limits do not match it. Nothing was written.";

    static final String PLANT_NOT_CONFIGURED = "A planted QC problem names a limit control that is not configured.";

    static final String PLANT_DOES_NOT_BREACH =
            "A planted limit reading does not breach its kit limit or lies outside the plausible range.";

    private static void limit(
            LimitQc test, SeedContext context, List<Lot> lots, List<Run> runs, List<Measurement> measurements) {
        String stream = "qc/" + test.departmentCode() + "/" + test.testCode();
        RandomGenerator random = context.random(stream);
        SeedIds ids = new SeedIds(context.random(stream + "/ids"));
        Instant windowStart = context.dayStart(0);

        Map<Integer, Lot> lotsByLevel = new TreeMap<>();
        for (LimitControl control : test.controls()) {
            Lot lot = new Lot(
                    ids.next(windowStart),
                    test.departmentId(),
                    test.testDefinitionId(),
                    test.testCode(),
                    QcSeedData.LIMIT,
                    control.level(),
                    control.name(),
                    control.lot(),
                    null,
                    null,
                    null,
                    limitSide(control.side()),
                    control.limit(),
                    windowStart,
                    null);
            lotsByLevel.put(control.level(), lot);
            lots.add(lot);
        }

        // Seed day -> level -> planted value; each plant on its day counted from the test's first run.
        Map<Integer, Map<Integer, BigDecimal>> planted = new TreeMap<>();
        for (LimitReading plant : PlantedQcProblems.LIMIT) {
            if (plant.test().equals(test.testCode())) {
                planted.computeIfAbsent(PlantedQcProblems.limitPlantDay(context, plant.day()), day -> new TreeMap<>())
                        .put(plant.level(), plant.value());
            }
        }

        for (int day = 0; day < SeedContext.DAYS; day++) {
            if (!context.isWorkingDay(day)) {
                continue;
            }
            Instant runAt = context.date(day)
                    .atTime(KIT_RUN_FROM)
                    .plusSeconds(random.nextInt(KIT_RUN_WINDOW_SECONDS))
                    .atZone(SeedContext.ZONE)
                    .toInstant();
            // Drawn on every run, planted or not, so a plant never shifts later draws.
            Map<Integer, BigDecimal> drawn = drawElisa(random);
            Map<Integer, BigDecimal> plants = planted.getOrDefault(day, Map.of());
            Run run = new Run(ids.next(runAt), test.departmentId(), test.testDefinitionId(), runAt, day);
            runs.add(run);
            for (Map.Entry<Integer, Lot> entry : lotsByLevel.entrySet()) {
                // One plate: every control is read at the run's instant.
                measurements.add(new Measurement(
                        ids.next(runAt),
                        test.departmentId(),
                        test.testDefinitionId(),
                        QcSeedData.LIMIT,
                        run.id(),
                        entry.getValue().id(),
                        plants.getOrDefault(entry.getKey(), drawn.get(entry.getKey())),
                        null,
                        runAt,
                        day));
            }
        }
    }

    /** One run's drawn readings by level: three Gaussians and one uniform, always in this order. */
    private static Map<Integer, BigDecimal> drawElisa(RandomGenerator random) {
        BigDecimal ncMean = clamp(od(0.065 + 0.010 * random.nextGaussian()), NC_MEAN_MIN, NC_MEAN_MAX);
        BigDecimal highestNc = od(ncMean.doubleValue() + random.nextDouble(0.004, 0.030))
                .max(ncMean)
                .min(HIGHEST_NC_MAX);
        BigDecimal abPc = clamp(od(2.10 + 0.20 * random.nextGaussian()), AB_PC_MIN, AB_PC_MAX);
        BigDecimal agPc = clamp(od(1.70 + 0.18 * random.nextGaussian()), AG_PC_MIN, AG_PC_MAX);
        return Map.of(1, ncMean, 2, highestNc, 3, abPc, 4, agPc);
    }

    private static BigDecimal od(double value) {
        return BigDecimal.valueOf(value).setScale(OD_SCALE, RoundingMode.HALF_UP);
    }

    private static BigDecimal clamp(BigDecimal value, BigDecimal min, BigDecimal max) {
        return value.max(min).min(max);
    }

    private static String limitSide(Side side) {
        return switch (side) {
            case BELOW -> QcSeedData.BELOW;
            case ABOVE -> QcSeedData.ABOVE;
        };
    }

    /** True if {@code value} meets its kit limit: strictly below a BELOW limit, strictly above an ABOVE one. */
    static boolean meetsLimit(Side side, BigDecimal limit, BigDecimal value) {
        return switch (side) {
            case BELOW -> value.compareTo(limit) < 0;
            case ABOVE -> value.compareTo(limit) > 0;
        };
    }

    /**
     * Every limit-control test has a reading model ({@link #LIMIT_MODELS}) with its configured levels and sides, in
     * order, and both ends of each control's drawn range meet the configured limit and lie in the plausible range, so
     * no drawn reading can breach its limit. Checked before anything is generated; fixed message.
     */
    private static void checkLimitControlsHaveAReadingModel(List<QcTest> tests) {
        for (QcTest test : tests) {
            if (!(test instanceof LimitQc limit)) {
                continue;
            }
            List<LimitModel> models = LIMIT_MODELS.get(limit.testCode());
            if (models == null || models.size() != limit.controls().size()) {
                throw new IllegalStateException(LIMIT_WITHOUT_MODEL);
            }
            for (int i = 0; i < models.size(); i++) {
                LimitModel model = models.get(i);
                LimitControl control = limit.controls().get(i);
                if (control.level() != model.level()
                        || control.side() != model.side()
                        || !meetsLimit(control.side(), control.limit(), model.min())
                        || !meetsLimit(control.side(), control.limit(), model.max())
                        || !limit.plausibleRange().contains(model.min())
                        || !limit.plausibleRange().contains(model.max())) {
                    throw new IllegalStateException(LIMIT_WITHOUT_MODEL);
                }
            }
        }
    }

    /** The previous lot's target mean: {@value #PREVIOUS_LOT_OFFSET_TEXT} SD below the configured lot's. */
    private static BigDecimal previousMean(ControlLevel level, int scale) {
        return level.mean().subtract(level.sd().multiply(PREVIOUS_LOT_OFFSET)).setScale(scale, RoundingMode.HALF_UP);
    }

    // ---- lots must fit the plausible range (S2.16) ----

    static final String LOT_OUTSIDE_PLAUSIBLE_RANGE = "The QC seed would create a control lot whose target mean ± "
            + QcConfigDirectory.PLAUSIBLE_RANGE_MARGIN_SD + " SD lies outside its test's plausible range, so QC entry"
            + " could refuse a real QC failure on it. Nothing was written.";

    /**
     * Plan S2.16: QC entry refuses a reading outside the test's plausible range, so every lot the seed creates, the
     * configured one (also checked at startup) and the previous one it derives, must have its target mean ±
     * {@value QcConfigDirectory#PLAUSIBLE_RANGE_MARGIN_SD} SD inside it. Checked before anything is generated, so a
     * refused seed writes nothing. Fixed message, no configured values.
     */
    private static void checkLotsFitThePlausibleRange(List<QcTest> tests) {
        for (QcTest test : tests) {
            if (test instanceof NumericQc numeric) {
                int scale = numeric.displayDecimals() + EXTRA_DECIMALS;
                for (ControlLevel level : numeric.levels()) {
                    if (!QcConfigDirectory.targetsFit(numeric.plausibleRange(), level.mean(), level.sd())
                            || !QcConfigDirectory.targetsFit(
                                    numeric.plausibleRange(), previousMean(level, scale), level.sd())) {
                        throw new IllegalStateException(LOT_OUTSIDE_PLAUSIBLE_RANGE);
                    }
                }
            }
        }
    }

    // ---- planted problems must match the configuration ----

    private static void checkPlantedProblemsAreConfigured(List<QcTest> tests) {
        for (FixedZ fixed : PlantedQcProblems.FIXED) {
            requireLevel(tests, fixed.test(), fixed.level());
        }
        for (UniformZ uniform : PlantedQcProblems.UNIFORM) {
            requireLevel(tests, uniform.test(), uniform.level());
        }
        for (KitReading kit : PlantedQcProblems.KIT) {
            boolean configured = tests.stream()
                    .anyMatch(test -> test instanceof KitQc k
                            && k.testCode().equals(kit.test())
                            && k.controls().stream().anyMatch(c -> c.name().equals(kit.control())));
            if (!configured) {
                throw new IllegalStateException("A planted QC problem names a kit control that is not configured.");
            }
        }
        for (LimitReading plant : PlantedQcProblems.LIMIT) {
            LimitQc test = tests.stream()
                    .filter(t -> t instanceof LimitQc l && l.testCode().equals(plant.test()))
                    .map(LimitQc.class::cast)
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException(PLANT_NOT_CONFIGURED));
            LimitControl control = test.controls().stream()
                    .filter(c -> c.level() == plant.level())
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException(PLANT_NOT_CONFIGURED));
            if (meetsLimit(control.side(), control.limit(), plant.value())
                    || !test.plausibleRange().contains(plant.value())) {
                throw new IllegalStateException(PLANT_DOES_NOT_BREACH);
            }
        }
    }

    private static void requireLevel(List<QcTest> tests, String test, int level) {
        boolean configured = tests.stream()
                .anyMatch(t -> t instanceof NumericQc n
                        && n.testCode().equals(test)
                        && n.levels().stream().anyMatch(l -> l.level() == level));
        if (!configured) {
            throw new IllegalStateException("A planted QC problem names a control level that is not configured.");
        }
    }
}
