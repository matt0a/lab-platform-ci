package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

/**
 * How text and times are written to export files (plan S3.1).
 *
 * <p><b>Formula injection.</b> A text cell that starts with {@code =}, {@code +}, {@code -}, {@code @}, a tab or a
 * carriage return, also after leading spaces, tabs or line breaks, could be run as a formula by a spreadsheet. Such a
 * text is written with a leading apostrophe: in CSV
 * the character {@code '} is put in front of it ({@link #csv}); in Excel the cell is a text cell carrying Excel's own
 * leading-apostrophe marker (the "quote prefix" cell style), so it is shown unchanged and never evaluated
 * ({@link #needsGuard}). Numbers, dates and booleans are written as such, never as text, so they need no guard.
 */
final class TextCells {

    /** Times are written in the lab's zone, Guyana (UTC−4, no daylight saving). */
    static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    /** ISO 8601 with the offset, to the second, e.g. {@code 2026-11-16T09:30:00-04:00}. */
    static final DateTimeFormatter CSV_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssXXX");

    private TextCells() {}

    /**
     * True if {@code text} starts with a character a spreadsheet could take for the start of a formula: {@code =},
     * {@code +}, {@code -}, {@code @}, a tab or a carriage return, also after leading spaces, tabs and line breaks (which
     * some spreadsheets skip before reading a formula; privacy review S3.1).
     */
    static boolean needsGuard(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        char first = text.charAt(0);
        if (first == '\t' || first == '\r') {
            return true;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                continue;
            }
            return c == '=' || c == '+' || c == '-' || c == '@';
        }
        return false;
    }

    /** {@code text} as a CSV field: empty for null, with a leading {@code '} when it needs the guard. */
    static String csv(String text) {
        if (text == null) {
            return "";
        }
        return needsGuard(text) ? "'" + text : text;
    }

    /** A time as CSV text (ISO 8601 with offset, Guyana time); empty for null. */
    static String csv(Instant time) {
        return time == null
                ? ""
                : CSV_TIME.format(time.truncatedTo(ChronoUnit.SECONDS).atZone(GUYANA));
    }

    /** A time as an Excel date-time value (Guyana local time, to the second), or null. */
    static LocalDateTime excel(Instant time) {
        return time == null ? null : LocalDateTime.ofInstant(time.truncatedTo(ChronoUnit.SECONDS), GUYANA);
    }
}
