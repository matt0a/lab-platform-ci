package gy.gov.moh.nphrl.labplatform.config.internal;

/**
 * The department configuration could not be loaded, so the application must not start (plan §2.7). Messages are
 * fixed texts that name only configuration: file paths, department and test codes, schema versions. Never a data
 * value (and the configuration holds no patient data). Reported by {@link ConfigLoadFailureAnalyzer}.
 */
public class ConfigLoadException extends IllegalStateException {

    /** What to do, shown under the message in the startup failure report. */
    static final String ACTION = "Fix the files under src/main/resources/config (see the department-config skill). "
            + "A published form schema version never changes: add a new version file (v<N+1>) instead.";

    public ConfigLoadException(String message) {
        super(message);
    }

    public ConfigLoadException(String message, Throwable cause) {
        super(message, cause);
    }
}
