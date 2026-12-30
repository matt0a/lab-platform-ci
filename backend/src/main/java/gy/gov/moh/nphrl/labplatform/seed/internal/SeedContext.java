package gy.gov.moh.nphrl.labplatform.seed.internal;

import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;

/**
 * The fixed inputs of one seed run (synthetic-data skill): the random seed, the anchor date and the 180-day window
 * ending on it, in America/Guyana calendar days.
 *
 * <p><b>Day numbering</b> (used by every generator, the planted QC problems and the stage-2 golden file): day
 * {@code 0} is the first day of the window ({@code anchor - 179}) and day {@code 179} is the anchor itself.
 *
 * <p><b>Random streams:</b> each generator asks for a named stream ({@link #random(String)}), an
 * {@code L64X128MixRandom} seeded from {@link #SEED} and the stream name. Streams are independent, so adding a new
 * generator (or changing one test's draws) never changes the data of the others.
 *
 * <p><b>Cutoff</b> (plan S2.14): the instant the seed treats as "now", captured once at the start of the run,
 * {@code min(now, end of the anchor day)}. The clinical generator draws every value exactly as without it and then
 * keeps or leaves out whole rows by it (never changing a row), so no seeded patient, sample or result lies in the
 * future of the run. The clinical data is fully determined by the seed, the anchor and the cutoff; a later cutoff only
 * adds rows. <b>QC is not cut:</b> the QC generator ignores the cutoff. Its anchor-day runs start between 07:00 and
 * 08:15 (numeric controls) and between 09:00 and 11:00 (kit controls, and the HIV Ag/Ab ELISA's limit controls on
 * working days, all four read at the run's instant; S3.13 U4a4b, D56 kept by D109), each reading a few minutes apart,
 * so a seed run on the anchor day before about 11:30 Guyana time still writes QC runs later than its own time. Seed
 * at or after 11:30 on the anchor day (or on a later day) to avoid future QC runs.
 *
 * @param seed the random seed ({@link #SEED} in production)
 * @param anchor the last day of data
 * @param cutoff no kept patient, sample or result has a time after this (QC rows excepted); at most {@link #end()}
 */
record SeedContext(long seed, LocalDate anchor, Instant cutoff) {

    /** The fixed seed of the synthetic-data skill. */
    static final long SEED = 20261116L;

    /** Number of days of data, ending on the anchor date. */
    static final int DAYS = 180;

    /** Guyana time (UTC-4, no daylight saving): days and clock times of the seeded data are local. */
    static final ZoneId ZONE = ZoneId.of("America/Guyana");

    private static final String ALGORITHM = "L64X128MixRandom";

    SeedContext {
        Objects.requireNonNull(anchor, "anchor");
        Objects.requireNonNull(cutoff, "cutoff");
        if (cutoff.isAfter(endOf(anchor))) {
            throw new IllegalArgumentException("The cutoff must not be after the end of the anchor day.");
        }
    }

    /** A context whose cutoff is the end of the anchor day: the whole 180 days (a run after the anchor day). */
    SeedContext(long seed, LocalDate anchor) {
        this(seed, anchor, endOf(anchor));
    }

    /** The fixed seed and {@code anchor}, with the whole anchor day ({@code cutoff} = end of the anchor day). */
    static SeedContext of(LocalDate anchor) {
        return new SeedContext(SEED, anchor);
    }

    /**
     * The production context of a run started at {@code now}: the fixed seed, {@code anchor}, and the cutoff
     * {@code min(now, end of the anchor day)}.
     */
    static SeedContext of(LocalDate anchor, Instant now) {
        Objects.requireNonNull(now, "now");
        Instant end = endOf(anchor);
        return new SeedContext(SEED, anchor, now.isBefore(end) ? now : end);
    }

    /** The end of the anchor day (midnight after it, Guyana time): exclusive end of the 180 days. */
    Instant end() {
        return endOf(anchor);
    }

    private static Instant endOf(LocalDate anchor) {
        return Objects.requireNonNull(anchor, "anchor")
                .plusDays(1)
                .atStartOfDay(ZONE)
                .toInstant();
    }

    /** The calendar date of day {@code day} (0 = first day, 179 = anchor). */
    LocalDate date(int day) {
        if (day < 0 || day >= DAYS) {
            throw new IllegalArgumentException("day must be between 0 and " + (DAYS - 1));
        }
        return anchor.minusDays(DAYS - 1L - day);
    }

    /**
     * The first seed day on or after {@code day} that falls Monday to Friday in Guyana (S3.13 U4a4b): the run days of
     * a test that runs on working days only, such as the HIV Ag/Ab ELISA.
     *
     * @throws IllegalArgumentException if {@code day} is outside 0-179 or no working day follows it in the window
     */
    int workingDayOnOrAfter(int day) {
        date(day); // checks the range
        for (int candidate = day; candidate < DAYS; candidate++) {
            if (isWorkingDay(candidate)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("No working day in the window on or after day " + day);
    }

    /** True if day {@code day} falls Monday to Friday (Guyana calendar day; public holidays are ignored in the MVP). */
    boolean isWorkingDay(int day) {
        DayOfWeek weekday = date(day).getDayOfWeek();
        return weekday != DayOfWeek.SATURDAY && weekday != DayOfWeek.SUNDAY;
    }

    /** Midnight at the start of day {@code day}, Guyana time. */
    Instant dayStart(int day) {
        return date(day).atStartOfDay(ZONE).toInstant();
    }

    /** A new generator for the named stream; the same name always gives the same sequence. */
    RandomGenerator random(String stream) {
        return RandomGeneratorFactory.of(ALGORITHM).create(seed ^ fnv1a64(stream));
    }

    /** FNV-1a 64-bit hash of the UTF-8 bytes (stable across JVMs, unlike identity hash codes). */
    static long fnv1a64(String text) {
        long hash = 0xcbf29ce484222325L;
        for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
            hash ^= b & 0xff;
            hash *= 0x100000001b3L;
        }
        return hash;
    }
}
