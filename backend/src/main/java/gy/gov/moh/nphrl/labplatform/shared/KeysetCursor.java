package gy.gov.moh.nphrl.labplatform.shared;

import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.web.ErrorResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A position in a keyset-paged list (main-application plan M1.9, inventory C5): the sort key of the boundary row (its
 * time and its record id, the tie-break) and the direction to read from it. Lists sorted by {@code (time, id)} read
 * the rows {@code after} or {@code before} that key, so a page costs the same at any depth and rows with the same
 * time page stably.
 *
 * <p><b>Text form.</b> Unpadded base64url (RFC 4648 section 5) of the UTF-8 JSON object
 * {@code {"v":1,"dir":"after","at":"2026-11-30T14:05:09.123456Z","id":"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b"}}:
 * exactly these four members, in this order, with no white space; {@code v} the format version ({@link #VERSION}),
 * {@code dir} {@code after} or {@code before}, {@code at} the time as {@link Instant#toString()} writes it (UTC, the
 * shortest fraction), {@code id} the record id in lower-case canonical form. Each cursor has exactly one text.
 *
 * <p><b>Only a position.</b> A cursor holds no patient identifier, no filter and no department: the list endpoint
 * applies its filters and the caller's department scope on every page, so a forged cursor can only move the
 * starting point inside rows the caller may already read. Any well-formed UUID is accepted as the tie-break (the
 * application's ids are UUIDv7; test fixtures also use random ids).
 *
 * <p><b>Refusals.</b> {@link #decode} refuses every text that is not exactly the text of a cursor of this version
 * (malformed, truncated, padded, extended, re-encoded, too long) with a 400 Problem Details field error on
 * {@code cursor} from {@link Problems}: {@link #INVALID_MESSAGE}, or {@link #OUT_OF_DATE_MESSAGE} for a well-formed
 * document of another version. The messages are fixed and never quote the submitted text; no refusal has a cause.
 */
public record KeysetCursor(Instant at, UUID id, Direction direction) {

    /** The query parameter and the field of its errors. */
    public static final String FIELD = "cursor";

    /** The format version written by {@link #encode()}; any other version is refused as out of date. */
    public static final int VERSION = 1;

    /** Longest accepted text, checked before decoding (the longest cursor of this version has 139 characters). */
    public static final int MAX_LENGTH = 256;

    public static final String INVALID_MESSAGE = "is not a valid position in this list";
    public static final String OUT_OF_DATE_MESSAGE = "is out of date; go back to the first page";

    /**
     * The page-number parameter the four keyset lists took before (plan M1.19): removed, and refused when sent, with
     * a field error of this name.
     */
    public static final String OFFSET_PAGE = "page";

    /** The field error on {@link #OFFSET_PAGE}: one fixed text on all four lists, never the submitted value. */
    public static final String OFFSET_PAGE_REFUSED =
            "is no longer accepted; page through the list with cursor (nextCursor or previousCursor)";

    /** Earliest time of a cursor: the first instant of year 1 (UTC). */
    static final Instant EARLIEST = Instant.parse("0001-01-01T00:00:00Z");

    /** Latest time of a cursor: the last instant of year 9999 (UTC), inside PostgreSQL's {@code timestamptz} range. */
    static final Instant LATEST = Instant.parse("9999-12-31T23:59:59.999999999Z");

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> MEMBERS = Set.of("v", "dir", "at", "id");

    /** Which side of the boundary row a page reads. */
    public enum Direction {
        /** The rows that follow the boundary row in the list's order (the next page). */
        AFTER("after"),
        /** The rows that precede the boundary row in the list's order (the previous page). */
        BEFORE("before");

        private final String text;

        Direction(String text) {
            this.text = text;
        }

        /** The direction's text in the cursor's JSON. */
        public String text() {
            return text;
        }

        private static Direction fromText(String text) {
            for (Direction direction : values()) {
                if (direction.text.equals(text)) {
                    return direction;
                }
            }
            return null;
        }
    }

    /**
     * @throws NullPointerException if a part is missing
     * @throws IllegalArgumentException if {@code at} is outside years 1 to 9999
     */
    public KeysetCursor {
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(direction, "direction");
        if (!holds(at)) {
            throw new IllegalArgumentException("A cursor time must be within years 1 to 9999");
        }
    }

    /**
     * Whether a cursor can hold {@code at} (years 1 to 9999). A list builds a cursor from a boundary row only when this
     * holds; a row outside these years gets no cursor on its side, so its page is still answered (M1-U4 privacy review,
     * note 1). Such a row can be written with SQL, or come from a sample registered with a supplied accession number
     * before M1-U5 bounded the received time; and a row stored in the first two days of year 1 is read back in year 0,
     * because the JDBC driver and Hibernate convert times before the Gregorian reform (15 October 1582) between the
     * Julian and the Gregorian calendar (M1-U5 review, finding 3). Where a page has no cursor on a side, a client asks
     * for a larger page or a narrower range, or starts the list again from its first page.
     */
    public static boolean holds(Instant at) {
        return !at.isBefore(EARLIEST) && !at.isAfter(LATEST);
    }

    /**
     * The cursor's time at the database's precision: truncated to the microsecond, as {@code timestamptz} stores times
     * (M1-U5 review, finding 1). A cursor a list wrote never holds more; a forged one may, and the JDBC driver would
     * round a finer time when binding it. Lists use this one instant for every comparison of a page (the keyset key and
     * any time bound), so the comparisons agree. The cursor and its text keep the time as given.
     */
    public Instant atMicroseconds() {
        return at.truncatedTo(ChronoUnit.MICROS);
    }

    /** The position of the rows after the row with this sort key. */
    public static KeysetCursor after(Instant at, UUID id) {
        return new KeysetCursor(at, id, Direction.AFTER);
    }

    /** The position of the rows before the row with this sort key. */
    public static KeysetCursor before(Instant at, UUID id) {
        return new KeysetCursor(at, id, Direction.BEFORE);
    }

    /** The cursor's text (see the class comment); the same cursor always gives the same text. */
    public String encode() {
        ObjectNode document = JSON.createObjectNode();
        document.put("v", VERSION);
        document.put("dir", direction.text());
        document.put("at", at.toString());
        document.put("id", id.toString());
        return Base64.getUrlEncoder().withoutPadding().encodeToString(JSON.writeValueAsBytes(document));
    }

    /**
     * The cursor written as {@code text} by {@link #encode()}.
     *
     * @throws ErrorResponseException 400 Problem Details with one field error on {@code cursor}, for a missing, empty,
     *     too long, malformed or truncated text ({@link #INVALID_MESSAGE}) or another version
     *     ({@link #OUT_OF_DATE_MESSAGE})
     */
    public static KeysetCursor decode(String text) {
        Reading reading = read(text);
        if (reading.cursor() == null) {
            throw Problems.invalid(FIELD, reading.refusal());
        }
        return reading.cursor();
    }

    /**
     * For query parsers that report every invalid parameter at once (M1.10): the cursor written as {@code text}, or
     * null with the refusal {@link #decode(String)} would give added to {@code errors} as a field error on
     * {@code cursor}.
     */
    public static KeysetCursor decode(String text, List<FieldError> errors) {
        Reading reading = read(text);
        if (reading.cursor() == null) {
            errors.add(new FieldError(FIELD, reading.refusal()));
        }
        return reading.cursor();
    }

    /**
     * The refusal of the removed page-number parameter (plan M1.19), the same on all four keyset lists: when the request
     * carries {@link #OFFSET_PAGE} at all, with any value (an empty one included), a field error on it with
     * {@link #OFFSET_PAGE_REFUSED} is added to {@code errors}. The value is never read or repeated.
     *
     * @param page the parameter as the controller received it; null when the request does not carry it
     */
    public static void refuseOffsetPage(String page, List<FieldError> errors) {
        if (page != null) {
            errors.add(new FieldError(OFFSET_PAGE, OFFSET_PAGE_REFUSED));
        }
    }

    /** A decoded cursor, or the fixed message of its refusal. */
    private record Reading(KeysetCursor cursor, String refusal) {

        static Reading refused() {
            return new Reading(null, INVALID_MESSAGE);
        }
    }

    private static Reading read(String text) {
        if (text == null || text.isEmpty() || text.length() > MAX_LENGTH) {
            return Reading.refused();
        }
        byte[] bytes;
        try {
            bytes = Base64.getUrlDecoder().decode(text);
        } catch (IllegalArgumentException notBase64Url) {
            return Reading.refused();
        }
        JsonNode document;
        try {
            document = JSON.readTree(bytes);
        } catch (JacksonException notJson) {
            // Dropped without its message or cause: Jackson quotes the submitted text.
            return Reading.refused();
        }
        if (document == null || !document.isObject()) {
            return Reading.refused();
        }
        JsonNode version = document.get("v");
        if (version == null || !version.isIntegralNumber()) {
            return Reading.refused();
        }
        if (!version.canConvertToInt() || version.intValue() != VERSION) {
            return new Reading(null, OUT_OF_DATE_MESSAGE);
        }
        if (!Set.copyOf(document.propertyNames()).equals(MEMBERS)) {
            return Reading.refused();
        }
        Direction direction = document.get("dir").isString()
                ? Direction.fromText(document.get("dir").asString())
                : null;
        Instant at = instant(document.get("at"));
        UUID id = uuid(document.get("id"));
        if (direction == null || at == null || id == null) {
            return Reading.refused();
        }
        KeysetCursor cursor = new KeysetCursor(at, id, direction);
        // Exactly one text per cursor: anything else (other member order, white space, a time or id written
        // differently, padding, extra bytes or bits) is not a text this application wrote.
        if (!cursor.encode().equals(text)) {
            return Reading.refused();
        }
        return new Reading(cursor, null);
    }

    private static Instant instant(JsonNode node) {
        if (!node.isString()) {
            return null;
        }
        Instant at;
        try {
            at = Instant.parse(node.asString());
        } catch (DateTimeParseException notATime) {
            return null;
        }
        return at.isBefore(EARLIEST) || at.isAfter(LATEST) ? null : at;
    }

    private static UUID uuid(JsonNode node) {
        if (!node.isString()) {
            return null;
        }
        try {
            return UUID.fromString(node.asString());
        } catch (IllegalArgumentException notAUuid) {
            return null;
        }
    }
}
