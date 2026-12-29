package gy.gov.moh.nphrl.labplatform.ai;

import java.util.Objects;

/**
 * The answer an {@link AiProvider} returns (plan M2.14): plain text, which the caller shows as the service's answer,
 * never as advice from the laboratory. {@link #toString()} gives the length only, never the text.
 *
 * @param text the answer; may be empty, never null
 */
public record AiReply(String text) {

    public AiReply {
        Objects.requireNonNull(text, "text");
    }

    /** The length only, never the text. */
    @Override
    public String toString() {
        return "AiReply[text=" + text.length() + " characters]";
    }
}
