package gy.gov.moh.nphrl.labplatform.files.internal;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of the file store (plan M2.13).
 *
 * @param root {@code labplatform.files.root}, not set by default: the absolute path of the existing folder that holds
 *     the stored objects. When it is not set, or set to {@code false}, there is no {@code ObjectStore} bean
 *     ({@link FilesConfiguration}); nothing uses one in stage M2. When it is set, the folder is checked at startup
 *     ({@link FilesystemObjectStore}).
 */
@ConfigurationProperties("labplatform.files")
record FilesProperties(String root) {

    static final String ROOT_EMPTY = "labplatform.files.root is set but empty: give the absolute path of an existing"
            + " folder, or leave it unset.";

    static final String ROOT_INVALID = "labplatform.files.root is not a valid path on this system.";

    /**
     * The root as a path; refuses an empty or invalid value with a {@link FilesRootRefusedException} and a fixed text
     * (the value is never repeated).
     */
    Path rootPath() {
        if (root == null || root.isBlank()) {
            throw new FilesRootRefusedException(ROOT_EMPTY);
        }
        try {
            return Path.of(root);
        } catch (InvalidPathException e) {
            // The exception's own text repeats the value; it is not kept, not even as the cause.
            throw new FilesRootRefusedException(ROOT_INVALID);
        }
    }
}
