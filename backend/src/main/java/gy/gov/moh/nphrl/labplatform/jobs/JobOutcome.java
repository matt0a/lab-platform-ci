package gy.gov.moh.nphrl.labplatform.jobs;

import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * How a job ended, as its {@link JobHandler} reports it (plan M2.5a, Amendment 9, correction 4). Either way the job is
 * finished ({@code DONE}) and is not retried; a handler that fails throws instead, and the runner retries it (M2.6).
 *
 * <ul>
 *   <li>{@link #done()}: the job did its work. No code is stored.
 *   <li>{@link #doneWith(String)}: the job is finished without doing its usual work, and the code says why (for example
 *       {@code NOTIFICATION_NOT_IN_DEPARTMENT}, M2.9). The code is stored in the job's {@code outcome_code}.
 * </ul>
 *
 * <p>A code is an upper-case constant of the handler's own source ({@code ^[A-Z][A-Z0-9_]{0,63}$}): never an
 * exception's message, never anything read from a payload, a row or a request. It is checked when the outcome is made,
 * and a refusal never repeats the value.
 */
public final class JobOutcome {

    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");

    private static final JobOutcome DONE = new JobOutcome(null);

    private final String code;

    private JobOutcome(String code) {
        this.code = code;
    }

    /** The job did its work. */
    public static JobOutcome done() {
        return DONE;
    }

    /**
     * The job is finished without doing its usual work, for the reason {@code code}.
     *
     * @throws NullPointerException if {@code code} is null
     * @throws IllegalArgumentException if {@code code} is not an upper-case code of at most 64 characters
     */
    public static JobOutcome doneWith(String code) {
        Objects.requireNonNull(code, "code");
        if (!CODE.matcher(code).matches()) {
            throw new IllegalArgumentException(
                    "An outcome code is an upper-case letter then at most 63 upper-case letters, digits or _.");
        }
        return new JobOutcome(code);
    }

    /** The code of {@link #doneWith(String)}; empty for {@link #done()}. */
    public Optional<String> code() {
        return Optional.ofNullable(code);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof JobOutcome outcome && Objects.equals(code, outcome.code);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(code);
    }

    @Override
    public String toString() {
        return code == null ? "JobOutcome[done]" : "JobOutcome[done with " + code + "]";
    }
}
