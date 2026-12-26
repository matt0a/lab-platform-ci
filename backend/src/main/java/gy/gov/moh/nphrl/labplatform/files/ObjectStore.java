package gy.gov.moh.nphrl.labplatform.files;

import java.io.InputStream;
import java.util.Optional;

/**
 * Object storage (plan M2.12): whole objects stored and read by {@link ObjectKey}. The default adapter keeps them in a
 * folder ({@code internal.FilesystemObjectStore}, M2.13); an object store in the cloud plugs in behind this interface
 * later (stage 5 or 10) without any caller changing. Every adapter passes the same contract tests
 * ({@code ObjectStoreContract}).
 *
 * <p><b>No authorisation here.</b> The port checks no permission. A consumer's service checks the caller's permission
 * for the department (through {@code AccessContext}) before it builds a key or calls the port, and builds every key as
 * {@code <department code>/<module>/<UUIDv7>}. Only the consumer services named in {@code PortabilityArchitectureTest}
 * may use this interface (none in stage M2).
 *
 * <p><b>Whole objects.</b> A put replaces the object under its key as a whole or not at all: a reader sees the old
 * version or the new one, never a mix and never part of one. A get returns the whole object after checking its stored
 * length and checksum, or throws {@link CorruptObjectException}. An object is at most {@link #MAX_CONTENT_LENGTH} bytes,
 * because a get holds it in memory.
 *
 * <p><b>Failures.</b> A refused argument is an {@link IllegalArgumentException}; a storage failure is an
 * {@link java.io.UncheckedIOException}. The top-level message of every exception is fixed text that names no key and no
 * content. A storage failure keeps, as its cause, the file system's (or provider's) own exception, kept for diagnosis,
 * whose message names the path and therefore the key: a consumer translates these exceptions into its own answer and
 * never shows or logs the cause's message.
 *
 * <p><b>A failed put may have published.</b> A storage exception from {@link #put} can come after the new version was
 * published (for example when the folder holding it could not be forced to disk afterwards), so after a failed put the
 * key may hold the new version or the old one. A retry needs a fresh stream with the intended bytes (the first stream
 * has been read). Whether a retry is safe depends on the consumer's own rule for concurrent writers of one key: a retry
 * can overwrite a newer version that another writer stored in the meantime.
 */
public interface ObjectStore {

    /** The largest object, in bytes (64 MiB). */
    long MAX_CONTENT_LENGTH = 64L * 1024 * 1024;

    /** The text of the refusal of an object larger than {@link #MAX_CONTENT_LENGTH}, or of a negative length. */
    String TOO_LARGE = "An object must be from 0 to " + MAX_CONTENT_LENGTH + " bytes long.";

    /** The text of the refusal of content that ends before its stated length. Nothing is stored. */
    String CONTENT_SHORTER = "The content ended before its stated length; nothing was stored.";

    /** The text of the refusal of content that goes on after its stated length. Nothing is stored. */
    String CONTENT_LONGER = "The content is longer than its stated length; nothing was stored.";

    /**
     * Stores {@code length} bytes read from {@code content} under {@code key}, replacing any object stored there, as a
     * whole or not at all. The stream must hold exactly {@code length} bytes: the store reads one byte more to check that
     * it has ended, and refuses the put if it ends early ({@link #CONTENT_SHORTER}) or goes on ({@link #CONTENT_LONGER}).
     * The stream is not closed: it belongs to the caller.
     *
     * @param key where to store it
     * @param content the content; exactly {@code length} bytes
     * @param length the content's length, from 0 to {@link #MAX_CONTENT_LENGTH}
     * @param contentType its media type, checked by {@link StoredObject#requireValidContentType}
     */
    void put(ObjectKey key, InputStream content, long length, String contentType);

    /**
     * The whole object stored under {@code key}, checked against its stored length and checksum; empty if there is none.
     *
     * @throws CorruptObjectException if the stored object fails its checks
     */
    Optional<StoredObject> get(ObjectKey key);

    /**
     * Removes the object stored under {@code key}.
     *
     * @return whether there was one
     */
    boolean delete(ObjectKey key);

    /** Whether an object is stored under {@code key} (its content is not checked). */
    boolean exists(ObjectKey key);
}
