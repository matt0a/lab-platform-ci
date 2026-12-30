package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * How {@code ClinicalSeedIT} and {@code MicroSeedIT} report stored texts that look like personal data (plan M1.8, C30).
 * A failure says how many texts matched and what kind of thing each one looks like ("looks like a phone number"),
 * never the text itself: a stored text can hold a synthetic accession number or patient code, and a real one if the
 * seed ever went wrong, and neither belongs in test output.
 *
 * <p>Detection is exactly the seed tests' own: a text matches when {@code pattern.matcher(text).find()} is true for at
 * least one of the checks they pass in. Only what a failure prints is decided here. {@link LooksLikePersonalDataTest}
 * proves that no matched text reaches the message.
 */
final class LooksLikePersonalData {

    static final String EMAIL_ADDRESS = "looks like an email address";
    static final String PHONE_NUMBER = "looks like a phone number";
    static final String NAME = "looks like a name";
    static final String HONORIFIC = "looks like a title before a name";

    /** At most this many matching texts are listed one by one (by their categories only); the rest are counted. */
    static final int LISTED = 50;

    /** One kind of personal data, and the pattern the seed test uses for it. */
    record Check(String category, Pattern pattern) {}

    /**
     * What a scan found: how many texts it read, how many matched, and for each matching text (in scan order) the
     * categories it matched. Holds no text.
     */
    record Findings(int scanned, int matching, List<List<String>> categoriesPerMatch) {

        Findings {
            categoriesPerMatch =
                    List.copyOf(categoriesPerMatch.stream().map(List::copyOf).toList());
        }

        /** The failure message: counts and categories only. */
        String message() {
            Map<String, Integer> byCategory = new LinkedHashMap<>();
            for (List<String> categories : categoriesPerMatch) {
                categories.forEach(category -> byCategory.merge(category, 1, Integer::sum));
            }
            StringBuilder message = new StringBuilder()
                    .append(matching)
                    .append(" of ")
                    .append(scanned)
                    .append(" stored texts look like personal data (the texts are not printed).");
            byCategory.forEach((category, count) -> message.append(System.lineSeparator())
                    .append("  ")
                    .append(category)
                    .append(": ")
                    .append(count));
            for (int i = 0; i < Math.min(LISTED, categoriesPerMatch.size()); i++) {
                message.append(System.lineSeparator())
                        .append("  matching text ")
                        .append(i + 1)
                        .append(": ")
                        .append(String.join(", ", categoriesPerMatch.get(i)));
            }
            if (categoriesPerMatch.size() > LISTED) {
                message.append(System.lineSeparator())
                        .append("  and ")
                        .append(categoriesPerMatch.size() - LISTED)
                        .append(" more matching texts");
            }
            return message.toString();
        }

        /** Asserts that no text matched; on failure the message is {@link #message()} alone. */
        void assertNoneMatch() {
            assertThat(matching).withFailMessage(this::message).isZero();
        }
    }

    private LooksLikePersonalData() {}

    /** Scans every text with every check; a text counts once, with every category it matched. */
    static Findings scan(List<String> texts, List<Check> checks) {
        List<List<String>> categoriesPerMatch = new ArrayList<>();
        for (String text : texts) {
            List<String> categories = new ArrayList<>();
            for (Check check : checks) {
                if (check.pattern().matcher(text).find()) {
                    categories.add(check.category());
                }
            }
            if (!categories.isEmpty()) {
                categoriesPerMatch.add(categories);
            }
        }
        return new Findings(texts.size(), categoriesPerMatch.size(), categoriesPerMatch);
    }
}
