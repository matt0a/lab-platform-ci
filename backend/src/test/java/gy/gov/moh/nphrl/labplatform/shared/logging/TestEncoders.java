package gy.gov.moh.nphrl.labplatform.shared.logging;

/**
 * Test sources only: a {@link ScrubbingEncoder} with another pattern than its fixed one, for tests outside this package
 * that need a field the fixed pattern does not print (plan M2.6b, correction 3: the pattern is not configurable, and the
 * constructor that takes one is package-private, out of Joran's reach).
 */
public final class TestEncoders {

    private TestEncoders() {}

    /** A not yet started scrubbing encoder that renders with {@code pattern}. */
    public static ScrubbingEncoder withPattern(String pattern) {
        return new ScrubbingEncoder(pattern);
    }
}
