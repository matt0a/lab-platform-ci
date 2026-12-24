package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;

/**
 * The reference text scan (main-application plan, stage 6, 5e (h); step M6.1a): <b>every text field of a release file,
 * names included</b> (names, notes, labels, group labels, expert wordings: every JSON string value of the file, header
 * and illustrative note too), is matched against the main-code D51 word list {@value #WORD_LIST}, so that no reference
 * list can rank antibiotics, name one as a choice or give treatment, isolation or prescribing advice (D51, D71, D73,
 * D75). {@link ReferenceReleaseReader} calls it on every release file it reads, history copies too, after the header
 * and before the kind's entry parser, so a hit refuses the start in step 1, before any release is processed.
 *
 * <p>The list holds no antibiotic agent or class name (see the file's header), so scanning names refuses no antibiotic,
 * organism or card; it refuses a name such as "Ceftriaxone (first-line)". Keys are not text and are not scanned.
 *
 * <p>The list is read once, from the application's own classpath, never from the configuration location: it is part of
 * the reviewed code, not of a deployment's reference data, so a configuration folder outside the shipped classpath is
 * still scanned with it.
 */
final class ReferenceTextScan {

    /** The main-code word list, on the classpath. */
    static final String WORD_LIST = "config/reference/d51-words.txt";

    private static final Pattern WORDS = compile(lines(WORD_LIST));

    private ReferenceTextScan() {}

    /** The list's alternatives: its lines stripped, blank lines and lines starting with {@code #} left out. */
    static List<String> lines(String classpathResource) {
        try (InputStream in = new ClassPathResource(classpathResource).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .map(String::strip)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("The reference word list could not be read: " + classpathResource, e);
        }
    }

    /** The alternatives joined with {@code |}, matched case-insensitively (the test lists' rule). */
    static Pattern compile(List<String> alternatives) {
        if (alternatives.isEmpty()) {
            throw new IllegalStateException("The reference word list is empty.");
        }
        return Pattern.compile(String.join("|", alternatives), Pattern.CASE_INSENSITIVE);
    }

    /**
     * Refuses {@code root}, release {@code release} of {@code kind} read from {@code path}, if any text field holds a word
     * of the list: a {@link ConfigLoadException} with {@link #refused}'s message, naming the first such field.
     */
    static void scan(JsonNode root, ReferenceKind kind, int release, String path) {
        firstHit(root, WORDS).ifPresent(field -> {
            throw new ConfigLoadException(refused(kind, release, field, path));
        });
    }

    /**
     * The JSON pointer of the first text field, in document order, that holds a word of {@code words}; empty if none.
     */
    static Optional<String> firstHit(JsonNode root, Pattern words) {
        return firstHit(root, "", words);
    }

    private static Optional<String> firstHit(JsonNode node, String pointer, Pattern words) {
        if (node.isString()) {
            return words.matcher(node.asString()).find() ? Optional.of(pointer) : Optional.empty();
        }
        if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                Optional<String> hit = firstHit(node.get(i), pointer + "/" + i, words);
                if (hit.isPresent()) {
                    return hit;
                }
            }
        } else if (node.isObject()) {
            for (Map.Entry<String, JsonNode> property : node.properties()) {
                Optional<String> hit = firstHit(property.getValue(), pointer + "/" + escape(property.getKey()), words);
                if (hit.isPresent()) {
                    return hit;
                }
            }
        }
        return Optional.empty();
    }

    /** A JSON pointer token (RFC 6901): {@code ~} as {@code ~0}, {@code /} as {@code ~1}. */
    private static String escape(String key) {
        return key.replace("~", "~0").replace("/", "~1");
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
}
