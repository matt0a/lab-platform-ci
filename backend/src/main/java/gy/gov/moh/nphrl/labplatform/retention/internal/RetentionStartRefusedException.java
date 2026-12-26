package gy.gov.moh.nphrl.labplatform.retention.internal;

/**
 * Startup failure of the retention module (main-application plan, section 5d, part (g); step M4.16a): the job switched
 * off outside the {@code test} and the {@code ci} profile ({@link RetentionSwitchGuard}), or a retention target whose
 * name has no keeping time, a malformed name or a name used twice ({@link RetentionJob}). The description and the action
 * are fixed texts; the only thing they may name is a target's code, a fixed code of the application, never a setting's
 * value. Reported by {@link RetentionStartRefusedFailureAnalyzer}.
 */
final class RetentionStartRefusedException extends IllegalStateException {

    private final String description;
    private final String action;

    RetentionStartRefusedException(String description, String action) {
        super(description + " " + action);
        this.description = description;
        this.action = action;
    }

    /** The report's description. */
    String description() {
        return description;
    }

    /** The report's action. */
    String action() {
        return action;
    }
}
