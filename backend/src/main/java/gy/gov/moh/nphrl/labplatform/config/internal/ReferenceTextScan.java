package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import tools.jackson.databind.JsonNode;

/**
 * The reference text scan (main-application plan, stage 6, 5e (h); step M6.1a, hardened after unit M6-U1a's reviews):
 * <b>every text field of a release file, names included</b> (names, notes, labels, group labels, expert wordings: every
 * JSON string value of the file, header and illustrative note too), is matched against the main-code D51 word list
 * {@value #WORD_LIST}, to catch listed wording that ranks antibiotics, names one as a choice or gives treatment,
 * isolation or prescribing advice (D51, D71, D73, D75). The list is not exhaustive (Erratum 3 to 5e, E62): the review
 * of each release with content against D51 is the last line. {@link ReferenceReleaseReader} loads the list at the start
 * of every read ({@link #load}), before any file, and scans every release file it reads, history copies too, after the
 * header and before the kind's entry parser, so a hit refuses the start in step 1, before any release is processed.
 *
 * <ul>
 *   <li><b>The list</b> holds no antibiotic agent or class name (see the file's header), so scanning names refuses no
 *       antibiotic, organism or card; it refuses a name such as "Ceftriaxone (first-line)". It is read from the
 *       application's own classpath, never from the configuration location: it is reviewed code, not a deployment's
 *       reference data. A missing or empty list, or one whose marker lines are repeated or out of order, stops every
 *       start with a fixed message (the reader loads it even when no release file exists).
 *   <li><b>Its three parts</b> (Erratum 3 to 5e, E62; step M6.9c; {@link #parts}): (i) the shared lists' lines; (ii),
 *       after the marker line {@value #EVERY_KIND_MARKER}, reference-only lines for every kind; (iii), after the marker
 *       line {@value #EXPERT_VOCABULARY_MARKER}, reference-only lines for the expert vocabulary only (decision D337
 *       (6)). Every kind's release files are scanned with parts (i) and (ii); an expert-vocabulary release file, every
 *       string of it (its codes, labels, class labels, note and header strings), with part (iii) as well.
 *   <li><b>A normalised copy</b> of each value is matched ({@link #normalise}), so that text pasted from a document
 *       cannot pass by its typography: Unicode NFKD with combining marks removed (an accented letter matches as its
 *       base letter), format characters and the other default-ignorable code points removed, every dash to "-",
 *       every space separator and control character to a space, runs of white space collapsed. The stored content and
 *       its checksum are the file's own; only the copy is normalised. Not caught, by design: look-alike letters of
 *       other scripts, a word split across two fields, a word written without its separator ("firstline"), and words
 *       joined with an underscore, as a code joins them ({@code FIRST_LINE}, {@code SEVERE_ALERT}): an underscore is
 *       a word character and no separator, so a line with a word boundary on that side does not match there; a line
 *       without one still does ({@code RECOMMENDED_X} is refused). Also missed, and pinned by no test: an unassigned
 *       default-ignorable code point (category Cn, for example U+2065) inside a word, which the copy does not remove
 *       (it is neither a format character nor named by {@code isIgnorable}).
 *   <li><b>The message</b> names the kind, the release, the field's JSON pointer and the file, never the field's
 *       text. A pointer token repeats a key only when the key is a short plain name ({@link #PLAIN_KEY}) that holds no
 *       word of the list itself; any other key is written {@code <member n>} (its place in its object), so no file text
 *       reaches the message through a key either. Array members are written by index. Keys are otherwise not scanned:
 *       each kind's parser closes its key set.
 * </ul>
 */
final class ReferenceTextScan {

    /** The main-code word list, on the classpath. */
    static final String WORD_LIST = "config/reference/d51-words.txt";

    /** Its location for a resource loader: absolute on the classpath, never relative to the configuration location. */
    static final String WORD_LIST_LOCATION = "classpath:" + WORD_LIST;

    /** A key a pointer may repeat: a letter, then letters, digits or hyphens, at most 40 characters in all. */
    static final Pattern PLAIN_KEY = Pattern.compile("[A-Za-z][A-Za-z0-9-]{0,39}");

    /**
     * The marker line that opens part (ii) of the list, its reference-only lines for every kind (Erratum 3 to 5e, E62;
     * step M6.9c). In the shared lists' format a line starting with {@code #} is a comment; the scan's reader
     * recognises this line, and the shared lists never hold it.
     */
    static final String EVERY_KIND_MARKER = "#@ reference-only: every kind";

    /**
     * The marker line that opens part (iii), its reference-only lines for the expert vocabulary only (Erratum 3 to 5e,
     * E62; decision D337 (6); step M6.9c).
     */
    static final String EXPERT_VOCABULARY_MARKER = "#@ reference-only: expert vocabulary";

    private static final Pattern WHITE_SPACE_RUN = Pattern.compile("[\\s\\p{Z}]+");

    /**
     * The list's three parts, each its alternatives in file order (Erratum 3 to 5e, E62): (i) the shared lists' lines,
     * (ii) reference-only lines for every kind, (iii) reference-only lines for the expert vocabulary only.
     */
    record Parts(List<String> shared, List<String> everyKind, List<String> expertVocabulary) {

        Parts {
            shared = List.copyOf(shared);
            everyKind = List.copyOf(everyKind);
            expertVocabulary = List.copyOf(expertVocabulary);
        }
    }

    /** Parts (i) and (ii): what every kind's release files are scanned with. */
    private final Pattern words;

    /** Parts (i), (ii) and (iii): what an expert-vocabulary release file is scanned with (D337 (6)). */
    private final Pattern expertWords;

    private ReferenceTextScan(Pattern words, Pattern expertWords) {
        this.words = words;
        this.expertWords = expertWords;
    }

    /**
     * The scan with the application's word list, resolved by the application's resource loader as an absolute
     * {@code classpath:} location ({@value #WORD_LIST_LOCATION}): the application's classpath, whatever the configuration
     * location is. Refuses a missing or empty list with a fixed message.
     */
    static ReferenceTextScan load(ResourceLoader loader) {
        return load(loader.getResource(WORD_LIST_LOCATION), WORD_LIST);
    }

    /**
     * The scan with the word list {@code resource}, called {@code name} in the messages. The list is a parameter (the
     * main copy in the application, {@link #load(ResourceLoader)}), so a test can give the scan a copy of its own.
     */
    static ReferenceTextScan load(Resource resource, String name) {
        Parts parts = parts(resource, name);
        List<String> everyKind = new ArrayList<>(parts.shared());
        everyKind.addAll(parts.everyKind());
        List<String> expertVocabulary = new ArrayList<>(everyKind);
        expertVocabulary.addAll(parts.expertVocabulary());
        return new ReferenceTextScan(compile(everyKind, name), compile(expertVocabulary, name));
    }

    /**
     * The list's three parts (Erratum 3 to 5e, E62; step M6.9c): its lines stripped, blank lines and lines starting
     * with {@code #} left out, except the two marker lines, {@value #EVERY_KIND_MARKER} and
     * {@value #EXPERT_VOCABULARY_MARKER}: the lines before the first marker are part (i), those after it part (ii), and
     * those after the second marker part (iii). Each marker may stand once, part (ii)'s before part (iii)'s; a list
     * with a marker repeated or out of order is refused with {@link #markersOutOfOrder} (Erratum 4 to 5e, E161). A list
     * with part (iii)'s marker and no part (ii) marker is not out of order: its part (ii) is empty
     * ({@code ReferenceWordListTest} pins the shipped list with both). A missing or unreadable resource is refused with
     * {@link #listMissing}, without the cause (nothing of the file's text).
     */
    static Parts parts(Resource resource, String name) {
        if (!resource.exists()) {
            throw new ConfigLoadException(listMissing(name));
        }
        List<String> lines;
        try (InputStream in = resource.getInputStream()) {
            lines = new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .map(String::strip)
                    .toList();
        } catch (IOException unreadable) {
            throw new ConfigLoadException(listMissing(name));
        }
        List<List<String>> parts = List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        int part = 0;
        for (String line : lines) {
            if (line.equals(EVERY_KIND_MARKER) || line.equals(EXPERT_VOCABULARY_MARKER)) {
                int next = line.equals(EVERY_KIND_MARKER) ? 1 : 2;
                if (next <= part) {
                    throw new ConfigLoadException(markersOutOfOrder(name));
                }
                part = next;
            } else if (!line.isEmpty() && !line.startsWith("#")) {
                parts.get(part).add(line);
            }
        }
        return new Parts(parts.get(0), parts.get(1), parts.get(2));
    }

    /** The alternatives joined with {@code |}, matched case-insensitively (the test lists' rule); none: refused. */
    static Pattern compile(List<String> alternatives, String classpathResource) {
        if (alternatives.isEmpty()) {
            throw new ConfigLoadException(listEmpty(classpathResource));
        }
        return Pattern.compile(String.join("|", alternatives), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    /**
     * Refuses {@code root}, release {@code release} of {@code kind} read from {@code path}, if any text field holds a word
     * of the list {@code kind} is scanned with ({@link #wordsFor}): a {@link ConfigLoadException} with
     * {@link #refused}'s message, naming the first such field. Every string of the file is a text field: its codes,
     * names, labels, notes and header strings alike.
     */
    void scan(JsonNode root, ReferenceKind kind, int release, String path) {
        firstHit(root, wordsFor(kind)).ifPresent(field -> {
            throw new ConfigLoadException(refused(kind, release, field, path));
        });
    }

    /**
     * The JSON pointer (see the class comment) of the first text field, in document order, that holds a word of parts
     * (i) and (ii), the list every kind is scanned with.
     */
    Optional<String> firstHit(JsonNode root) {
        return firstHit(root, words);
    }

    /** The same with the list {@code kind} is scanned with. */
    Optional<String> firstHit(JsonNode root, ReferenceKind kind) {
        return firstHit(root, wordsFor(kind));
    }

    /**
     * The list a kind's release files are scanned with (Erratum 3 to 5e, E62; decision D337 (6)): parts (i) and (ii)
     * for every kind; parts (i), (ii) and (iii) for the expert vocabulary, the one kind today whose texts are an
     * instrument's own wordings. A later kind takes part (iii) only by its own reviewed plan text (decision D340 (4)).
     */
    private Pattern wordsFor(ReferenceKind kind) {
        return kind == ReferenceKind.EXPERT_VOCABULARY ? expertWords : words;
    }

    private Optional<String> firstHit(JsonNode root, Pattern list) {
        return firstHit(root, "", list);
    }

    private Optional<String> firstHit(JsonNode node, String pointer, Pattern list) {
        if (node.isString()) {
            return holdsAWord(node.asString(), list) ? Optional.of(pointer) : Optional.empty();
        }
        if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                Optional<String> hit = firstHit(node.get(i), pointer + "/" + i, list);
                if (hit.isPresent()) {
                    return hit;
                }
            }
        } else if (node.isObject()) {
            int member = 0;
            for (Map.Entry<String, JsonNode> property : node.properties()) {
                Optional<String> hit =
                        firstHit(property.getValue(), pointer + "/" + token(property.getKey(), member, list), list);
                if (hit.isPresent()) {
                    return hit;
                }
                member++;
            }
        }
        return Optional.empty();
    }

    /** Whether the normalised copy of {@code text} holds a word of parts (i) and (ii), the list of every kind. */
    boolean holdsAWord(String text) {
        return holdsAWord(text, words);
    }

    private static boolean holdsAWord(String text, Pattern list) {
        return list.matcher(normalise(text)).find();
    }

    /**
     * A pointer token for {@code key}, the {@code member}-th property of its object: the key itself only when it is a
     * short plain name holding no word of the list the file is scanned with, else {@code <member n>}. (A plain key
     * needs no RFC 6901 escape.)
     */
    private static String token(String key, int member, Pattern list) {
        if (PLAIN_KEY.matcher(key).matches() && !holdsAWord(key, list)) {
            return key;
        }
        return "<member " + member + ">";
    }

    /**
     * The copy a value is matched as (the matching copy only: the stored content and its checksum keep the file's own
     * text): Unicode NFKD, so that an accented letter becomes its base letter and a combining mark; combining marks
     * (category Mn, the combining grapheme joiner and the variation selectors among them) removed; format characters
     * (category Cf: the soft hyphen, the zero-width characters) and the other default-ignorable code points that are
     * neither ({@link #isIgnorable}) removed; every dash (category Pd, U+2011 among them) to "-"; every space separator
     * (category Zs) and every control character (category Cc, the next-line character among them) to a space; runs of
     * white space collapsed to one space.
     */
    static String normalise(String text) {
        String decomposed = Normalizer.normalize(text, Normalizer.Form.NFKD);
        StringBuilder out = new StringBuilder(decomposed.length());
        decomposed.codePoints().forEach(codePoint -> {
            int type = Character.getType(codePoint);
            if (type == Character.NON_SPACING_MARK || type == Character.FORMAT || isIgnorable(codePoint)) {
                return;
            }
            if (type == Character.DASH_PUNCTUATION || codePoint == 0x2011) {
                out.append('-');
            } else if (type == Character.SPACE_SEPARATOR || type == Character.CONTROL) {
                out.append(' ');
            } else {
                out.appendCodePoint(codePoint);
            }
        });
        return WHITE_SPACE_RUN.matcher(out).replaceAll(" ");
    }

    /**
     * The default-ignorable code points that are neither combining marks nor format characters, which an invisible
     * character could otherwise hide a word behind: the combining grapheme joiner (U+034F), the Mongolian free
     * variation selectors and vowel separator (U+180B to U+180F), the variation selectors (U+FE00 to U+FE0F and
     * U+E0100 to U+E01EF) and the Hangul fillers (U+115F, U+1160, U+3164, U+FFA0). Some of them are also category Mn;
     * they are named here so that the rule does not depend on that.
     */
    static boolean isIgnorable(int codePoint) {
        return codePoint == 0x034F
                || (codePoint >= 0x180B && codePoint <= 0x180F)
                || (codePoint >= 0xFE00 && codePoint <= 0xFE0F)
                || (codePoint >= 0xE0100 && codePoint <= 0xE01EF)
                || codePoint == 0x115F
                || codePoint == 0x1160
                || codePoint == 0x3164
                || codePoint == 0xFFA0;
    }

    /**
     * The scan's one fixed message: the kind, the release, the field and the file; never the field's text, so the
     * message repeats no wording.
     */
    static String refused(ReferenceKind kind, int release, String field, String path) {
        return "Release " + release + " of " + kind.fileStem() + " holds, in " + field + ", a word that reference"
                + " data never uses (treatment, isolation or prescribing advice, ranking, or naming an antibiotic as a"
                + " choice; " + WORD_LIST + "): " + path + ".";
    }

    /** A missing or unreadable word list (every start stops). */
    static String listMissing(String classpathResource) {
        return "The reference word list is missing from the application: " + classpathResource
                + ". Every reference release is scanned with it, so no start goes on without it.";
    }

    /**
     * A word list whose marker lines are repeated or out of order (every start stops; Erratum 4 to 5e, E161): names the
     * list only, never a line or a word of it.
     */
    static String markersOutOfOrder(String classpathResource) {
        return "The reference word list's marker lines are repeated or out of order: " + classpathResource
                + ". Every reference release is scanned with it, so no start goes on until it is corrected.";
    }

    /** A word list with no word (every start stops). */
    static String listEmpty(String classpathResource) {
        return "The reference word list holds no word: " + classpathResource
                + ". Every reference release is scanned with it, so no start goes on without it.";
    }
}
