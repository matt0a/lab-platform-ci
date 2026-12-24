package gy.gov.moh.nphrl.labplatform.imports.internal;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The strict grammars of a cell (main-application plan 5c (c), S5.5), one per column type that the reader types itself.
 * Each takes the cell exactly as Commons CSV gives it (nothing trimmed: a cell with spaces at its ends fails its grammar;
 * Erratum 2, E52) and gives a typed value or a {@link ReadCode}.
 * Nothing is guessed: a regional date, an exponent or a thousands separator is refused, never read another way.
 *
 * <ul>
 *   <li>A number, of a number or an integer field: a plain decimal, {@code -?digits[.digits]} ({@link #NUMBER}). The
 *       bounds of deferred item 51, and that an integer field holds a whole number, are the row validation's (S5.7).
 *   <li>A date-time: {@code YYYY-MM-DD HH:MM}, seconds allowed, a real date and time, read as Guyana time (a time
 *       without an offset is Guyana time).
 *   <li>A date: {@code YYYY-MM-DD}, a real date.
 *   <li>A boolean: {@code TRUE}, {@code FALSE}, {@code true} or {@code false} (Excel writes the first two).
 * </ul>
 */
final class CellGrammar {

    static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    /** A plain decimal: digits, optionally a point and digits; an optional minus sign. Nothing else. */
    static final Pattern NUMBER = Pattern.compile("-?[0-9]+(?:\\.[0-9]+)?");

    static final Pattern DATE_TIME =
            Pattern.compile("([0-9]{4})-([0-9]{2})-([0-9]{2}) ([0-9]{2}):([0-9]{2})(?::([0-9]{2}))?");

    static final Pattern DATE = Pattern.compile("([0-9]{4})-([0-9]{2})-([0-9]{2})");

    static final Set<String> TRUE = Set.of("TRUE", "true");

    static final Set<String> FALSE = Set.of("FALSE", "false");

    private CellGrammar() {}

    /** A typed value, or the code of why the cell is not one. */
    record Parsed(Object value, ReadCode problem) {

        static Parsed of(Object value) {
            return new Parsed(value, null);
        }

        static Parsed refused(ReadCode problem) {
            return new Parsed(null, problem);
        }

        boolean ok() {
            return problem == null;
        }

        /** Never prints the value. */
        @Override
        public String toString() {
            return ok() ? "Parsed[ok]" : "Parsed[" + problem + "]";
        }
    }

    static Parsed number(String cell) {
        return NUMBER.matcher(cell).matches() ? Parsed.of(new BigDecimal(cell)) : Parsed.refused(ReadCode.NOT_A_NUMBER);
    }

    /** A date-time in Guyana time, as an instant. */
    static Parsed dateTime(String cell) {
        Matcher matcher = DATE_TIME.matcher(cell);
        if (!matcher.matches()) {
            return Parsed.refused(ReadCode.DATE_NOT_YEAR_MONTH_DAY);
        }
        try {
            LocalDateTime local = LocalDateTime.of(
                    Integer.parseInt(matcher.group(1)),
                    Integer.parseInt(matcher.group(2)),
                    Integer.parseInt(matcher.group(3)),
                    Integer.parseInt(matcher.group(4)),
                    Integer.parseInt(matcher.group(5)),
                    matcher.group(6) == null ? 0 : Integer.parseInt(matcher.group(6)));
            // Guyana has one offset all year (no daylight saving), so every local time is exactly one instant.
            Instant instant = local.atZone(GUYANA).toInstant();
            return Parsed.of(instant);
        } catch (DateTimeException e) {
            return Parsed.refused(ReadCode.DATE_NOT_YEAR_MONTH_DAY);
        }
    }

    static Parsed date(String cell) {
        Matcher matcher = DATE.matcher(cell);
        if (!matcher.matches()) {
            return Parsed.refused(ReadCode.DATE_NOT_YEAR_MONTH_DAY);
        }
        try {
            return Parsed.of(LocalDate.of(
                    Integer.parseInt(matcher.group(1)),
                    Integer.parseInt(matcher.group(2)),
                    Integer.parseInt(matcher.group(3))));
        } catch (DateTimeException e) {
            return Parsed.refused(ReadCode.DATE_NOT_YEAR_MONTH_DAY);
        }
    }

    static Parsed bool(String cell) {
        if (TRUE.contains(cell)) {
            return Parsed.of(Boolean.TRUE);
        }
        if (FALSE.contains(cell)) {
            return Parsed.of(Boolean.FALSE);
        }
        return Parsed.refused(ReadCode.NOT_TRUE_OR_FALSE);
    }

    /** A code of a reviewed pattern: the whole cell matches it. */
    static Parsed code(String cell, Pattern pattern) {
        return pattern.matcher(cell).matches() ? Parsed.of(cell) : Parsed.refused(ReadCode.PATTERN);
    }
}
