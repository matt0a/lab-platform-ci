package gy.gov.moh.nphrl.labplatform.shared;

/**
 * What purged the rows that a {@link RetentionPurged} records (main-application plan, section 5d, part (g); step
 * M4.16a). Its {@link #code()} is the audit row's {@code "source"}: a fixed kebab-case code, so it passes
 * {@code EventCodes.requireCode}. Step M4.16 adds {@code SESSIONS} (stage M3's reaper of sign-in attempts) as a new
 * member, which the plan allows without reopening the contract.
 */
public enum RetentionSource {

    /** The daily retention job ({@code retention} module), for every registered target. */
    RETENTION("retention"),

    /** The daily purge of finished background jobs ({@code jobs} module), which keeps its own schedule. */
    JOBS("jobs");

    private final String code;

    RetentionSource(String code) {
        this.code = code;
    }

    /** The fixed code written as the audit row's {@code "source"}. */
    public String code() {
        return code;
    }
}
