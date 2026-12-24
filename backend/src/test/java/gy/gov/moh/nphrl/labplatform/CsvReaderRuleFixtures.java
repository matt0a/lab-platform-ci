package gy.gov.moh.nphrl.labplatform;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;

/**
 * Planted violations of {@code CsvReaderRulesTest} (main-application plan S5.5, E19), outside the scanned
 * {@code imports} packages so that the real scan stays clean. Never called.
 */
public final class CsvReaderRuleFixtures {

    private CsvReaderRuleFixtures() {}

    /** Wrong: Commons CSV's header settings, its row limit and its header accessor. */
    public static final class HeaderSetter {
        List<String> read(Reader reader) throws IOException {
            CSVFormat format = CSVFormat.RFC4180
                    .builder()
                    .setHeader()
                    .setSkipHeaderRecord(true)
                    .setMaxRows(20_000)
                    .get();
            try (CSVParser parser = format.parse(reader)) {
                return parser.getHeaderNames();
            }
        }
    }

    /** Wrong (Erratum 2, E55): two whole copies of the decoded text, as the first reader made them. */
    @SuppressWarnings("unused")
    public static final class TextCopier {
        // One method per kind of copy the rule denies (privacy review of S5-U2, N1), and two that it must tell apart.
        Object toStringCopy(java.nio.CharBuffer buf) {
            return buf.toString();
        }

        Object substringCopy(String text) {
            return text.substring(1);
        }

        Object valueOfObject(java.nio.CharBuffer buf) {
            return String.valueOf((Object) buf);
        }

        Object valueOfChars(char[] chars) {
            return String.valueOf(chars);
        }

        Object stringFromChars(char[] chars) {
            return new String(chars);
        }

        Object builderFromSequence(java.nio.CharBuffer buf) {
            return new StringBuilder(buf);
        }

        Object bufferFromString(String text) {
            return new StringBuffer(text);
        }

        Object appendSequence(StringBuilder builder, java.nio.CharBuffer buf) {
            return builder.append((CharSequence) buf);
        }

        Object appendObject(StringBuilder builder, java.nio.CharBuffer buf) {
            return builder.append((Object) buf);
        }

        Object appendChars(StringBuilder builder, char[] chars) {
            return builder.append(chars);
        }

        Object array(java.nio.CharBuffer buf) {
            return buf.array();
        }

        Object subSequence(java.nio.CharBuffer buf) {
            return buf.subSequence(0, 1);
        }

        Object chars(java.nio.CharBuffer buf) {
            return buf.chars();
        }

        Object duplicate(java.nio.CharBuffer buf) {
            return buf.duplicate();
        }

        Object slice(java.nio.CharBuffer buf) {
            return buf.slice();
        }

        Object copyOf(char[] chars) {
            return java.util.Arrays.copyOf(chars, chars.length);
        }

        Object copyOfRange(char[] chars) {
            return java.util.Arrays.copyOfRange(chars, 0, 1);
        }

        Object stringReader(String text) {
            return new java.io.StringReader(text);
        }

        Object charArrayReader(char[] chars) {
            return new java.io.CharArrayReader(chars);
        }

        // Added by the code review of S5-U2, round 1 (A1, B5).
        Object getIntoItsOwnArray(java.nio.CharBuffer buf) {
            char[] all = new char[buf.remaining()];
            buf.get(all);
            return all;
        }

        // Added by the code review of S5-U2, round 2 (suggestion 3): the absolute bulk form, and read into a buffer.
        Object getAbsoluteIntoItsOwnArray(java.nio.CharBuffer buf) {
            char[] all = new char[buf.remaining()];
            buf.get(buf.position(), all);
            return all;
        }

        Object readIntoAnotherBuffer(java.nio.CharBuffer buf) throws java.io.IOException {
            java.nio.CharBuffer other = java.nio.CharBuffer.allocate(buf.remaining());
            buf.read(other);
            return other;
        }

        Object put(java.nio.CharBuffer buf) {
            return java.nio.CharBuffer.allocate(buf.remaining()).put(buf);
        }

        Object codePoints(java.nio.CharBuffer buf) {
            return buf.codePoints();
        }

        Object objectsToString(java.nio.CharBuffer buf) {
            return java.util.Objects.toString(buf);
        }

        Object stringJoin(java.nio.CharBuffer buf) {
            return String.join(",", buf);
        }

        Object stringFormat(java.nio.CharBuffer buf) {
            return String.format("%s", buf);
        }

        Object toStringThroughObject(java.nio.CharBuffer buf) {
            Object text = buf;
            return text.toString();
        }

        Object toStringThroughCharSequence(java.nio.CharBuffer buf) {
            CharSequence text = buf;
            return text.toString();
        }

        Object toStringThroughBuffer(java.nio.CharBuffer buf) {
            java.nio.Buffer text = buf;
            return text.toString();
        }

        /** String concatenation with a non-constant operand: an invokedynamic call ArchUnit does not show. */
        Object concatenates(java.nio.CharBuffer buf) {
            return "" + buf;
        }

        /** Reading the buffer in place, as the counting reader does: no copy. */
        int readsInPlace(java.nio.CharBuffer buf) {
            return buf.get(buf.position()) + buf.remaining();
        }
    }

    /** Wrong: a streaming decode through an {@code InputStreamReader}, which can fail after rows were handed out. */
    public static final class StreamingDecoder {
        Reader open(byte[] bytes) {
            return new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8.newDecoder());
        }
    }
}
