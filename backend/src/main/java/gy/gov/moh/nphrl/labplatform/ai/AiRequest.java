package gy.gov.moh.nphrl.labplatform.ai;

import java.util.Objects;

/**
 * One question for the {@link AiProvider} port (plan M2.14).
 *
 * <p>The question is plain language with aggregate figures only: never a patient identifier (patient code, accession
 * number), a name or a single record. It is 1 to {@value #MAX_LENGTH} characters, not blank, and holds no control
 * character other than a line feed ({@code \n}) or a tab. A carriage return is refused too, so a consumer must
 * normalise line endings ({@code \r\n} and {@code \r} to {@code \n}) before it builds a request. A refusal is an
 * {@link IllegalArgumentException} with a fixed text that never repeats the question; {@link #toString()} gives the
 * length only.
 *
 * @param question the question
 */
public record AiRequest(String question) {

    /** The longest question, in characters. */
    public static final int MAX_LENGTH = 2000;

    static final String BLANK = "An AI question must not be blank.";

    static final String TOO_LONG = "An AI question must be at most " + MAX_LENGTH + " characters.";

    static final String CONTROL_CHARACTER =
            "An AI question must not hold a control character other than a line break or a tab.";

    public AiRequest {
        Objects.requireNonNull(question, "question");
        if (question.isBlank()) {
            throw new IllegalArgumentException(BLANK);
        }
        if (question.length() > MAX_LENGTH) {
            throw new IllegalArgumentException(TOO_LONG);
        }
        if (question.chars().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\t')) {
            throw new IllegalArgumentException(CONTROL_CHARACTER);
        }
    }

    /** The length only, never the question. */
    @Override
    public String toString() {
        return "AiRequest[question=" + question.length() + " characters]";
    }
}
