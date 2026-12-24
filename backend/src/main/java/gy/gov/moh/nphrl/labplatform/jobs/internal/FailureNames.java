package gy.gov.moh.nphrl.labplatform.jobs.internal;

/**
 * How the jobs module names a failure in its log lines (Amendment 11, Change 3): by the throwable's simple class name
 * only, never its message, cause or stack, which may hold anything a handler or a library put there. Used by the
 * poller, the runner, the maintenance and the health contributor alike, so the rule does not live in the optional
 * worker ({@link JobPoller} exists only while {@code labplatform.jobs.worker.enabled} is true).
 */
final class FailureNames {

    private FailureNames() {}

    /** The simple class name; an anonymous class has none, so a fixed word stands in for it. */
    static String simpleName(Throwable failure) {
        String name = failure.getClass().getSimpleName();
        return name.isEmpty() ? "anonymous class" : name;
    }
}
