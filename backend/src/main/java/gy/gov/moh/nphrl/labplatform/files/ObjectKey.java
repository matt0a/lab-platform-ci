package gy.gov.moh.nphrl.labplatform.files;

import java.util.Objects;
import java.util.Set;

/**
 * The key of one stored object (plan M2.12, with the pre-review additions of 14 Dec 2026). Its rules keep a key usable
 * unchanged as a relative file path on Linux and on Windows and as an object-store key, so the adapters need no escaping
 * and two different keys never name the same file. An adapter may still have limits of its own: the folder adapter
 * cannot hold both {@code a} and {@code a/b}, and on Windows a deep root plus a long key may pass the system's path
 * length limit.
 *
 * <p>A key is 1 to {@value #MAX_LENGTH} characters, each from {@code [a-z0-9/._-]}, made of one or more segments
 * separated by single slashes. It is refused if it:
 *
 * <ul>
 *   <li>is empty, or starts or ends with a slash (a folder-only key);
 *   <li>has an empty segment ({@code a//b});
 *   <li>has a {@code .} or {@code ..} segment;
 *   <li>has a segment longer than {@value #MAX_SEGMENT_LENGTH} characters (the usual longest file name);
 *   <li>has a segment that ends with {@code .} (Windows drops trailing dots, so {@code micro./x} would be the file
 *       {@code micro/x});
 *   <li>has a segment that is, or begins up to its first dot with, a Windows device name such as {@code nul} or
 *       {@code nul.txt}: Microsoft's reserved names {@code con}, {@code prn}, {@code aux}, {@code nul}, {@code com1} to
 *       {@code com9} and {@code lpt1} to {@code lpt9}, and, as two additional conservative refusals, {@code com0} and
 *       {@code lpt0}. The reserved forms ending in a superscript digit ({@code com} or {@code lpt} followed by
 *       superscript one, two or three) cannot occur, since the alphabet is ASCII. {@code console}, {@code nul0} and
 *       {@code com10} are ordinary names.
 * </ul>
 *
 * A backslash, an upper-case letter, a space and every other character are refused. A refusal is an
 * {@link IllegalArgumentException} with a fixed text for each rule: the refused value is never repeated.
 *
 * <p>Keys are built only by the consumer's service, after it has checked the caller's permission for the department:
 * {@code <department code>/<module>/<UUIDv7>}, for example {@code micro/imports/0193b7e2-5f0c-7a41-9d3e-2b8c4f6a1e07}
 * (an invented id). A key never holds a patient identifier, a name or anything a user typed.
 *
 * @param value the key, as validated
 */
public record ObjectKey(String value) {

    /** The longest key, in characters (each one byte: the alphabet is ASCII). */
    public static final int MAX_LENGTH = 512;

    /** The longest segment, in characters: the longest file name on the usual Linux and Windows file systems. */
    public static final int MAX_SEGMENT_LENGTH = 255;

    /** Windows device names, refused as a whole segment or as the part of a segment before its first dot. */
    static final Set<String> DEVICE_NAMES = Set.of(
            "con", "prn", "aux", "nul", "com0", "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
            "lpt0", "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9");

    static final String EMPTY = "An object key must not be empty.";

    static final String TOO_LONG = "An object key must be at most " + MAX_LENGTH + " characters.";

    static final String CHARACTERS = "An object key may hold only a to z, 0 to 9, '/', '.', '_' and '-'.";

    static final String SLASH_AT_AN_END = "An object key must not start or end with '/'.";

    static final String EMPTY_SEGMENT = "An object key must not hold an empty segment ('//').";

    static final String DOT_SEGMENT = "An object key must not hold a '.' or '..' segment.";

    static final String SEGMENT_TOO_LONG =
            "An object key's segments must be at most " + MAX_SEGMENT_LENGTH + " characters each.";

    static final String TRAILING_DOT = "An object key's segments must not end with '.'.";

    static final String DEVICE_NAME = "An object key's segments must not be, or begin with, a Windows device name"
            + " (con, prn, aux, nul, com0 to com9, lpt0 to lpt9).";

    public ObjectKey {
        Objects.requireNonNull(value, "value");
        if (value.isEmpty()) {
            throw new IllegalArgumentException(EMPTY);
        }
        if (value.length() > MAX_LENGTH) {
            throw new IllegalArgumentException(TOO_LONG);
        }
        for (int i = 0; i < value.length(); i++) {
            if (!allowed(value.charAt(i))) {
                throw new IllegalArgumentException(CHARACTERS);
            }
        }
        if (value.charAt(0) == '/' || value.charAt(value.length() - 1) == '/') {
            throw new IllegalArgumentException(SLASH_AT_AN_END);
        }
        // Neither end is a slash, so split keeps every segment and none is trailing.
        for (String segment : value.split("/", -1)) {
            requireValidSegment(segment);
        }
    }

    /** The same as {@code new ObjectKey(value)}. */
    public static ObjectKey of(String value) {
        return new ObjectKey(value);
    }

    /** The segment rules, in this order, so each refused form has one stated message. */
    private static void requireValidSegment(String segment) {
        if (segment.isEmpty()) {
            throw new IllegalArgumentException(EMPTY_SEGMENT);
        }
        if (segment.equals(".") || segment.equals("..")) {
            throw new IllegalArgumentException(DOT_SEGMENT);
        }
        if (segment.length() > MAX_SEGMENT_LENGTH) {
            throw new IllegalArgumentException(SEGMENT_TOO_LONG);
        }
        if (segment.endsWith(".")) {
            throw new IllegalArgumentException(TRAILING_DOT);
        }
        int dot = segment.indexOf('.');
        if (DEVICE_NAMES.contains(dot < 0 ? segment : segment.substring(0, dot))) {
            throw new IllegalArgumentException(DEVICE_NAME);
        }
    }

    private static boolean allowed(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '/' || c == '.' || c == '_' || c == '-';
    }
}
