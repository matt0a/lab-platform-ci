package gy.gov.moh.nphrl.labplatform.accessioning;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Accession numbers {@code NPHRL-YYMMDD-NNNN}: the Guyana calendar day the sample was received, and a sequence
 * number per day (1 to 9999). Public so the seed generator numbers samples the same way.
 *
 * <p>An accession number is a patient identifier: never log it or put it in an exception message.
 */
public final class AccessionNumbers {

    /** The laboratory's time zone: the day in an accession number is a Guyana day. */
    public static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    /** Highest sequence number of a day (four digits). */
    public static final int MAX_SEQUENCE = 9999;

    /** The stored format (same rule as the database CHECK). */
    public static final Pattern FORMAT = Pattern.compile("NPHRL-([0-9]{2})([0-9]{2})([0-9]{2})-([0-9]{4})");

    private AccessionNumbers() {}

    /** The Guyana calendar day of {@code receivedAt}. */
    public static LocalDate guyanaDay(Instant receivedAt) {
        return LocalDate.ofInstant(receivedAt, GUYANA);
    }

    /**
     * @param day a day in 2000-2099
     * @param sequence 1 to {@link #MAX_SEQUENCE}
     */
    public static String format(LocalDate day, int sequence) {
        if (day.getYear() < 2000 || day.getYear() > 2099) {
            throw new IllegalArgumentException("accession days are in 2000-2099");
        }
        if (sequence < 1 || sequence > MAX_SEQUENCE) {
            throw new IllegalArgumentException("accession sequence numbers are 1-9999");
        }
        return "NPHRL-%02d%02d%02d-%04d"
                .formatted(day.getYear() % 100, day.getMonthValue(), day.getDayOfMonth(), sequence);
    }

    /** True if {@code value} has the stored format (the day is not checked). */
    public static boolean isWellFormed(String value) {
        return value != null && FORMAT.matcher(value).matches();
    }

    /** The NNNN part of a well-formed number (0 to 9999; 0 is never a valid sequence); empty otherwise. */
    public static java.util.OptionalInt sequenceOf(String value) {
        if (value == null) {
            return java.util.OptionalInt.empty();
        }
        Matcher matcher = FORMAT.matcher(value);
        return matcher.matches()
                ? java.util.OptionalInt.of(Integer.parseInt(matcher.group(4)))
                : java.util.OptionalInt.empty();
    }

    /** The day of a well-formed number whose YYMMDD is a real date in 2000-2099; empty otherwise. */
    public static Optional<LocalDate> dayOf(String value) {
        if (value == null) {
            return Optional.empty();
        }
        Matcher matcher = FORMAT.matcher(value);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        try {
            return Optional.of(LocalDate.of(
                    2000 + Integer.parseInt(matcher.group(1)),
                    Integer.parseInt(matcher.group(2)),
                    Integer.parseInt(matcher.group(3))));
        } catch (DateTimeException notADate) {
            return Optional.empty();
        }
    }
}
