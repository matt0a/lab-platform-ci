package gy.gov.moh.nphrl.labplatform.testsupport;

import java.util.ArrayList;
import java.util.List;

/**
 * A small lexer for the test sources' scans (moved out of {@code DotEnvStandInScanTest} by Amendment 14, correction 2,
 * step M2.6g, so that the marker guard {@code SyntheticMarkersTest} can use it too). It is not a Java parser: it tells
 * comments, string literals, text blocks and character literals from code, which is all the scans need.
 */
public final class JavaSourceLexer {

    private JavaSourceLexer() {}

    /**
     * A Java source with comments removed (their line breaks kept) and every string, text-block and char literal
     * replaced by a placeholder: {@code "#i"} for the i-th string or text block in {@link #literals} (its content as
     * written, escapes not processed), {@code 'c'} for a char literal. Line breaks inside a text block follow its
     * placeholder, so line numbers of the code are those of the source. {@link #comments} holds the text of each
     * comment, as written, in order.
     */
    public record Lexed(String code, List<String> literals, List<String> comments) {}

    public static Lexed lex(String source) {
        StringBuilder code = new StringBuilder(source.length());
        List<String> literals = new ArrayList<>();
        List<String> comments = new ArrayList<>();
        int i = 0;
        int length = source.length();
        while (i < length) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < length && source.charAt(i + 1) == '/') {
                int start = i;
                while (i < length && source.charAt(i) != '\n') {
                    i++;
                }
                comments.add(source.substring(start, i));
            } else if (c == '/' && i + 1 < length && source.charAt(i + 1) == '*') {
                int end = source.indexOf("*/", i + 2);
                end = end < 0 ? length : end + 2;
                comments.add(source.substring(i, end));
                appendLineBreaks(code, source, i, end);
                i = end;
            } else if (source.startsWith("\"\"\"", i)) {
                int end = closing(source, i + 3, "\"\"\"");
                literals.add(source.substring(i + 3, Math.max(i + 3, end - 3)));
                code.append("\"#").append(literals.size() - 1).append('"');
                appendLineBreaks(code, source, i, end);
                i = end;
            } else if (c == '"') {
                int end = closing(source, i + 1, "\"");
                literals.add(source.substring(i + 1, Math.max(i + 1, end - 1)));
                code.append("\"#").append(literals.size() - 1).append('"');
                i = end;
            } else if (c == '\'') {
                i = closing(source, i + 1, "'");
                code.append("'c'");
            } else {
                code.append(c);
                i++;
            }
        }
        return new Lexed(code.toString(), literals, comments);
    }

    /**
     * {@code literal} (a literal's content as written) with its Unicode escapes decoded as Java decodes them before it
     * tokenises: a backslash that is preceded by an even number of backslashes, one or more {@code u}, and four
     * hexadecimal digits. Other escape sequences ({@code \n}, {@code \\}) are left as written.
     */
    public static String decodeUnicodeEscapes(String literal) {
        StringBuilder decoded = new StringBuilder(literal.length());
        int i = 0;
        while (i < literal.length()) {
            int end = unicodeEscapeEnd(literal, i);
            if (end > 0) {
                decoded.append((char) Integer.parseInt(literal.substring(end - 4, end), 16));
                i = end;
            } else {
                decoded.append(literal.charAt(i));
                i++;
            }
        }
        return decoded.toString();
    }

    /**
     * {@code literal} (a string literal's or text block's content as written) decoded as Java decodes it (code review
     * of M2-U2a, round 1, finding 3): first its Unicode escapes (any number of {@code u}), then the escape sequences of
     * JLS 3.10.7: {@code \b \t \n \f \r \s \" \' \\}, octal escapes ({@code \0} to {@code \377}), and a backslash
     * before a line end (a text block's line continuation), which joins the next line; there the next line's leading
     * spaces and tabs are dropped as well, over-approximating Java's removal of incidental white space so that a
     * prefix split across a continuation is still found. An unknown escape is kept as written.
     */
    public static String decodeJavaEscapes(String literal) {
        String text = decodeUnicodeEscapes(literal);
        StringBuilder decoded = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c != '\\' || i + 1 >= text.length()) {
                decoded.append(c);
                i++;
                continue;
            }
            char next = text.charAt(i + 1);
            switch (next) {
                case 'b' -> decoded.append('\b');
                case 't' -> decoded.append('\t');
                case 'n' -> decoded.append('\n');
                case 'f' -> decoded.append('\f');
                case 'r' -> decoded.append('\r');
                case 's' -> decoded.append(' ');
                case '"', '\'', '\\' -> decoded.append(next);
                case '\n', '\r' -> {
                    int j = i + 2;
                    if (next == '\r' && j < text.length() && text.charAt(j) == '\n') {
                        j++;
                    }
                    while (j < text.length() && (text.charAt(j) == ' ' || text.charAt(j) == '\t')) {
                        j++;
                    }
                    i = j;
                    continue;
                }
                default -> {
                    if (next >= '0' && next <= '7') {
                        int max = next <= '3' ? 3 : 2;
                        int j = i + 1;
                        int value = 0;
                        while (j < text.length() && j < i + 1 + max && text.charAt(j) >= '0' && text.charAt(j) <= '7') {
                            value = value * 8 + (text.charAt(j) - '0');
                            j++;
                        }
                        decoded.append((char) value);
                        i = j;
                        continue;
                    }
                    decoded.append(c).append(next);
                }
            }
            i += 2;
        }
        return decoded.toString();
    }

    /**
     * Rule L5 of the marker guard (Amendment 14, correction 2): every Unicode escape OUTSIDE a string literal, text
     * block or character literal (in code or in a comment), and every escape INSIDE one that decodes to {@code "},
     * {@code '}, a backslash, a carriage return or a line feed, as findings with their line. Such escapes are refused
     * because Java translates them before it finds where tokens begin and end, so they would make the scans read
     * other tokens than the compiler does; refused, the scans and the compiler see the same tokens.
     */
    public static List<String> unicodeEscapeFindings(String source) {
        List<String> findings = new ArrayList<>();
        int state = CODE;
        int line = 1;
        int i = 0;
        int length = source.length();
        while (i < length) {
            char c = source.charAt(i);
            int end = unicodeEscapeEnd(source, i);
            if (end > 0) {
                char decoded = (char) Integer.parseInt(source.substring(end - 4, end), 16);
                if (state == CODE || state == LINE_COMMENT || state == BLOCK_COMMENT) {
                    findings.add("line " + line + ": a Unicode escape outside a literal");
                } else if (decoded == '"' || decoded == '\'' || decoded == '\\' || decoded == '\r' || decoded == '\n') {
                    findings.add("line " + line + ": a Unicode escape inside a literal that ends or changes a token");
                }
                i = end;
                continue;
            }
            if (c == '\n') {
                line++;
            }
            switch (state) {
                case CODE -> {
                    if (source.startsWith("//", i)) {
                        state = LINE_COMMENT;
                        i += 2;
                    } else if (source.startsWith("/*", i)) {
                        state = BLOCK_COMMENT;
                        i += 2;
                    } else if (source.startsWith("\"\"\"", i)) {
                        state = TEXT_BLOCK;
                        i += 3;
                    } else if (c == '"') {
                        state = STRING;
                        i++;
                    } else if (c == '\'') {
                        state = CHARACTER;
                        i++;
                    } else {
                        i++;
                    }
                }
                case LINE_COMMENT -> {
                    if (c == '\n') {
                        state = CODE;
                    }
                    i++;
                }
                case BLOCK_COMMENT -> {
                    if (source.startsWith("*/", i)) {
                        state = CODE;
                        i += 2;
                    } else {
                        i++;
                    }
                }
                case TEXT_BLOCK -> {
                    if (c == '\\') {
                        if (isLineFeed(source, i + 1)) {
                            line++;
                        }
                        i += 2;
                    } else if (source.startsWith("\"\"\"", i)) {
                        state = CODE;
                        i += 3;
                    } else {
                        i++;
                    }
                }
                default -> { // STRING or CHARACTER
                    char delimiter = state == STRING ? '"' : '\'';
                    if (c == '\\') {
                        i += 2;
                    } else if (c == delimiter || c == '\n') {
                        state = CODE;
                        i++;
                    } else {
                        i++;
                    }
                }
            }
        }
        return findings;
    }

    private static final int CODE = 0;
    private static final int LINE_COMMENT = 1;
    private static final int BLOCK_COMMENT = 2;
    private static final int STRING = 3;
    private static final int TEXT_BLOCK = 4;
    private static final int CHARACTER = 5;

    /** Whether the character at {@code index} is a line feed (an escaped line end in a text block). */
    private static boolean isLineFeed(String source, int index) {
        return index < source.length() && source.charAt(index) == '\n';
    }

    /**
     * The index just after the Unicode escape that starts at {@code index}, or {@code -1}: a backslash preceded by an
     * even number of backslashes, one or more {@code u}, four hexadecimal digits (JLS 3.3).
     */
    private static int unicodeEscapeEnd(String text, int index) {
        if (text.charAt(index) != '\\') {
            return -1;
        }
        int before = 0;
        for (int k = index - 1; k >= 0 && text.charAt(k) == '\\'; k--) {
            before++;
        }
        if (before % 2 != 0) {
            return -1;
        }
        int j = index + 1;
        if (j >= text.length() || text.charAt(j) != 'u') {
            return -1;
        }
        while (j < text.length() && text.charAt(j) == 'u') {
            j++;
        }
        if (j + 4 > text.length()) {
            return -1;
        }
        for (int k = j; k < j + 4; k++) {
            if (Character.digit(text.charAt(k), 16) < 0) {
                return -1;
            }
        }
        return j + 4;
    }

    /** The index just after the first unescaped {@code delimiter} from {@code from} (or the end of a line for a string). */
    private static int closing(String source, int from, String delimiter) {
        boolean singleLine = delimiter.length() == 1;
        int i = from;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == '\\') {
                i += 2;
            } else if (source.startsWith(delimiter, i)) {
                return i + delimiter.length();
            } else if (singleLine && c == '\n') {
                return i;
            } else {
                i++;
            }
        }
        return source.length();
    }

    private static void appendLineBreaks(StringBuilder code, String source, int from, int to) {
        for (int i = from; i < to; i++) {
            if (source.charAt(i) == '\n') {
                code.append('\n');
            }
        }
    }
}
