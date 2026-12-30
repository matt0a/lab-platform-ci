package gy.gov.moh.nphrl.labplatform.files.internal;

/**
 * The start refuses the file store's folder ({@code labplatform.files.root}; plan M2.13, pre-review point 6): empty,
 * not a valid path, relative, missing, a file, a link, {@code objects} or {@code staging} not real folders, a folder
 * inside {@code staging}, or a folder that cannot be forced to disk (other than the accepted Windows limitation;
 * Amendment 19). The message is one of the fixed texts of {@link FilesProperties} and
 * {@link FilesystemObjectStore}: it never holds the configured value or any path. Reported by
 * {@link FilesRootRefusedFailureAnalyzer} with {@link #ACTION}.
 */
final class FilesRootRefusedException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    /** The one fixed action for every refusal; it names the setting, never its value. */
    static final String ACTION = "Set labplatform.files.root (LABPLATFORM_FILES_ROOT) to the absolute real path of an"
            + " existing folder on a local disk that belongs to the application's user and whose staging folder holds"
            + " files only, or remove the setting (or set it to false) to start without file storage.";

    FilesRootRefusedException(String reason) {
        super(reason);
    }
}
