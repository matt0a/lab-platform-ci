package gy.gov.moh.nphrl.labplatform.files.internal;

import gy.gov.moh.nphrl.labplatform.files.ObjectKey;
import gy.gov.moh.nphrl.labplatform.files.ObjectStore;
import gy.gov.moh.nphrl.labplatform.files.StoredObject;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The default {@link ObjectStore}: objects in a folder (plan M2.13, with Amendment 19), created only when
 * {@code labplatform.files.root} is set ({@link FilesConfiguration}).
 *
 * <p><b>Layout: metadata outside the key namespace.</b> Under the root there are two folders this store uses:
 * {@value #OBJECTS}, where a key maps to {@code objects/<key>}, and {@value #STAGING}, for files being written. Every key
 * is resolved under {@code objects/}, so no key can address {@code staging/} or anything outside {@code objects/} (the
 * key {@code staging/x} is the file {@code objects/staging/x}). There are no sidecar files. Other entries in the root
 * (such as {@code lost+found} on a mounted volume) are left alone.
 *
 * <p><b>One atomic representation.</b> Each object is one file: a fixed header (format marker and version, content
 * length, SHA-256 of the content, content type; {@link ObjectFileFormat}) followed by the content. A put writes the
 * whole file in {@code staging/} under a random name, forces it to disk, then publishes it with one atomic move
 * ({@link StandardCopyOption#ATOMIC_MOVE}), which replaces any existing file. Content and checksum therefore change
 * together or not at all. A get reads header and content through one opened file and checks length and checksum; a
 * mismatch is a {@code CorruptObjectException}, never a partial object. On Linux, where both hosting targets run, a
 * reader that has the file open keeps reading the version it opened, so a concurrent overwrite never mixes versions.
 *
 * <p><b>Durability.</b> A consumer records a key in the database once {@code put} returns, so a put that returned must
 * survive a power cut, and so must every folder entry on the way to its file. Every put re-establishes that for its
 * whole chain; nothing is remembered between puts (Amendment 19, review round 2: a remembered folder could have been
 * removed and recreated since). A put:
 *
 * <ol>
 *   <li>forces, outermost first, the root (which holds the entry of {@code objects/}), {@code objects/}, and each
 *       folder below it down to the one above the file's folder, whether this put created those folders or found them
 *       there;
 *   <li>moves the staged file into place;
 *   <li>forces the file's own folder, so the new entry is on disk.
 * </ol>
 *
 * For a key {@code micro/imports/x} that is: the root, {@code objects}, {@code objects/micro}, the move,
 * {@code objects/micro/imports}. The start forces the root once, after creating {@code objects/} and
 * {@code staging/}. A force that fails fails the put (an {@link UncheckedIOException}); the next put forces its whole
 * chain again anyway. A failure of step 3 comes after the object was published ({@link ObjectStore}'s "Failures").
 * Forcing is done by a {@link FolderForcer}, the folder's {@code fsync} on Linux.
 *
 * <p><b>Changes from outside.</b> Folders under the root are not to be removed or replaced by anything but this
 * application while it runs. If one is, a later put makes its own chain durable again (step 1 forces every folder of
 * the chain, whoever created it), an object in a removed folder reads as absent, and nothing else is promised.
 *
 * <p><b>Where folders cannot be forced.</b> The start forces the root once. That succeeds on Linux. The one accepted
 * failure is the documented Windows limitation, recognised exactly: the system's {@code os.name} starts with
 * {@code Windows} and the force throws {@link AccessDeniedException} (the JDK's {@code CreateFile} call for a channel
 * lacks {@code FILE_FLAG_BACKUP_SEMANTICS}, so opening a folder as a channel fails with {@code ERROR_ACCESS_DENIED}).
 * Then folders are not forced in this store's life, and one INFO line says so. Any other failure, on any system, stops
 * the start with {@link #FOLDERS_NOT_DURABLE}: the folder cannot be made durable.
 *
 * <p><b>Leftovers.</b> At startup, files in {@code staging/} (from a put that was cut short) whose last-write time is
 * more than {@link #UNFINISHED_FILE_MARGIN} before this machine's clock are deleted; younger ones are left. The margin is
 * a heuristic, not a guarantee: it compares the time the writing machine's clock stamped on the file with the reading
 * machine's clock, so clock differences, a clock that jumps, and a put that stalls longer than the margin can let a
 * start delete a file that another instance is still writing. That put then fails at its move (its staged file is
 * gone); nothing stored is corrupted, since a staged file is never read. An entry that disappears during the clean-up
 * (another instance published it, or another start removed it) is an ordinary concurrent removal: it is skipped and not
 * counted. A link there is judged by its own time and deleted itself, never what it points to. A folder inside
 * {@code staging/} stops the start.
 *
 * <p><b>Containment for every operation.</b> At startup the root must be an absolute path to an existing folder that is
 * not a symbolic link (nor, on Windows, a junction); it is resolved to its real path once. For put, get, delete and
 * exists, the target is {@code objects/} resolved with the key and normalised, which must lie under {@code objects/};
 * every existing path component from {@code objects/} down to the target is checked without following links, and the
 * operation is refused ({@link SecurityException}) if any is a symbolic link, a junction or another special entry;
 * files are opened with {@link LinkOption#NOFOLLOW_LINKS}. The check and the open are separate steps, so a link swapped
 * in between by someone who can write inside the root is not caught by the check; the open of the target itself still
 * does not follow a link (on Linux it fails; on Windows the JDK refuses a link it opened). The stated model: the folder
 * is writable only by the application's user.
 *
 * <p><b>A folder-based store's limits.</b> A key and a longer key that starts with it and {@code /} (such as {@code a}
 * and {@code a/b}) cannot both be stored, since one would be a file and the other a folder: the second put is refused
 * ({@link IllegalStateException}). Consumer keys ({@code <department>/<module>/<UUIDv7>}) never collide so. A delete
 * removes the file only and leaves its (possibly empty) folders, since removing them would race a concurrent put.
 *
 * <p><b>Failures and privacy.</b> A refusal of the root at startup is a {@link FilesRootRefusedException}, reported by
 * {@link FilesRootRefusedFailureAnalyzer}. The top-level message of every exception is fixed text that names no key, no
 * path and no content. A storage failure ({@link UncheckedIOException}) keeps the file system's own exception as its
 * cause, for diagnosis; that cause's message names the path and therefore the key, so a consumer translates these
 * exceptions and never shows or logs the cause's message. No log line names a key, a path or any content: the start
 * logs counts and an exception's class name only.
 */
class FilesystemObjectStore implements ObjectStore {

    private static final Logger log = LoggerFactory.getLogger(FilesystemObjectStore.class);

    static final String OBJECTS = "objects";

    static final String STAGING = "staging";

    static final String STAGED_SUFFIX = ".staged";

    /** How long before this machine's clock a leftover in {@code staging/} must have been last written to be deleted. */
    static final Duration UNFINISHED_FILE_MARGIN = Duration.ofHours(1);

    static final String ROOT_NOT_ABSOLUTE = "labplatform.files.root must be an absolute path.";

    static final String ROOT_MISSING = "labplatform.files.root must name an existing folder; it does not exist.";

    static final String ROOT_IS_A_LINK = "labplatform.files.root must be a folder, not a symbolic link (or another kind"
            + " of link): give the folder's real path.";

    static final String ROOT_NOT_A_FOLDER = "labplatform.files.root must name a folder; it names something else.";

    static final String LAYOUT_BROKEN =
            "The file store's objects and staging folders must be real folders, not files or links.";

    static final String STAGING_HOLDS_A_FOLDER =
            "The file store's staging folder holds a folder; only unfinished object files may be there.";

    static final String FOLDERS_NOT_DURABLE = "The file store's folder could not be forced to disk at start, so stored"
            + " files might not survive a power cut.";

    static final String LINK_REFUSED =
            "A stored object's path holds a symbolic link, a junction or another special entry; refused.";

    static final String OUTSIDE_THE_STORE = "An object key resolved outside the store; refused.";

    static final String KEY_CONFLICT =
            "A key and a longer key that starts with it and '/' cannot both be stored in this folder-based store.";

    static final String STORE_FAILED = "The object could not be stored.";

    static final String READ_FAILED = "The object could not be read.";

    static final String DELETE_FAILED = "The object could not be deleted.";

    static final String CHECK_FAILED = "The file store's folder could not be checked.";

    private static final int COPY_BUFFER = 64 * 1024;

    /**
     * Test seam around the publication (the atomic move): called with the staged file after it is complete and forced,
     * and with the target after the move and the force of its folder. The default does nothing.
     */
    interface PublicationHook {

        PublicationHook NONE = new PublicationHook() {};

        default void staged(Path stagedFile) throws IOException {}

        default void published(Path target) {}
    }

    /** Forces a folder's entries to disk. The real one is {@link #FSYNC}; tests record or fail the calls. */
    @FunctionalInterface
    interface FolderForcer {

        void force(Path folder) throws IOException;
    }

    /** The real forcing: the folder opened as a channel without following links, then {@code force(true)}. */
    static final FolderForcer FSYNC = FilesystemObjectStore::forceFolder;

    /**
     * Test seam in the start's clean-up of {@code staging/}: called after an entry was listed, and after its attributes
     * were read (before a delete). The default does nothing.
     */
    interface CleanupHook {

        CleanupHook NONE = new CleanupHook() {};

        default void listed(Path entry) throws IOException {}

        default void read(Path entry) throws IOException {}
    }

    /** What one clean-up did: leftovers removed and younger ones kept (entries that vanished count in neither). */
    record Cleanup(int removed, int kept) {}

    private final Path root;
    private final Path objects;
    private final Path staging;
    private final boolean forcesFolders;
    private final PublicationHook hook;
    private final FolderForcer forcer;

    FilesystemObjectStore(Path root) {
        this(root, PublicationHook.NONE);
    }

    FilesystemObjectStore(Path root, PublicationHook hook) {
        this(root, hook, FSYNC, onWindows(), CleanupHook.NONE);
    }

    /**
     * @param windows whether this system is Windows (the one place where a failed folder force is accepted); the real
     *     value is {@link #onWindows()}
     */
    FilesystemObjectStore(
            Path root, PublicationHook hook, FolderForcer forcer, boolean windows, CleanupHook cleanupHook) {
        this.hook = Objects.requireNonNull(hook, "hook");
        this.forcer = Objects.requireNonNull(forcer, "forcer");
        this.root = realRoot(root);
        this.objects = folder(this.root.resolve(OBJECTS));
        this.staging = folder(this.root.resolve(STAGING));
        // One force of the root makes both entries durable, and is the probe of whether folders can be forced at all.
        this.forcesFolders = forceRootAtStart(this.root, forcer, windows);
        removeUnfinishedFiles(staging, Instant.now(), Objects.requireNonNull(cleanupHook, "cleanupHook"));
    }

    /** The {@code objects/} folder, as resolved at startup. */
    Path objectsFolder() {
        return objects;
    }

    /** The {@code staging/} folder, as resolved at startup. */
    Path stagingFolder() {
        return staging;
    }

    /** Whether this store forces folders to disk (false only under the accepted Windows limitation). */
    boolean forcesFolders() {
        return forcesFolders;
    }

    /** Whether this JVM runs on Windows, by {@code os.name}. */
    static boolean onWindows() {
        return System.getProperty("os.name", "").startsWith("Windows");
    }

    @Override
    public void put(ObjectKey key, InputStream content, long length, String contentType) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(content, "content");
        if (length < 0 || length > MAX_CONTENT_LENGTH) {
            throw new IllegalArgumentException(TOO_LARGE);
        }
        StoredObject.requireValidContentType(contentType);
        Path target = resolve(key);
        Path staged = staging.resolve(UUID.randomUUID() + STAGED_SUFFIX);
        boolean published = false;
        try {
            createParentFolders(target);
            if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException(KEY_CONFLICT);
            }
            // Step 1: every folder of the chain durable, whoever created it.
            makeChainDurable(target.getParent());
            write(staged, content, length, contentType);
            hook.staged(staged);
            // Checked again right before the move, to keep the window for a swapped-in link short.
            refuseLinks(target);
            // Step 2.
            Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE);
            published = true;
            // Step 3: the move changed the file's folder.
            if (forcesFolders) {
                forcer.force(target.getParent());
            }
            hook.published(target);
        } catch (IOException e) {
            throw new UncheckedIOException(STORE_FAILED, e);
        } finally {
            if (!published) {
                deleteQuietly(staged);
            }
        }
    }

    @Override
    public Optional<StoredObject> get(ObjectKey key) {
        Path target = resolve(key);
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        try (FileChannel channel = FileChannel.open(target, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.of(ObjectFileFormat.read(channel));
        } catch (NoSuchFileException e) {
            // Deleted between the check and the open.
            return Optional.empty();
        } catch (IOException e) {
            throw new UncheckedIOException(READ_FAILED, e);
        }
    }

    @Override
    public boolean delete(ObjectKey key) {
        Path target = resolve(key);
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try {
            return Files.deleteIfExists(target);
        } catch (IOException e) {
            throw new UncheckedIOException(DELETE_FAILED, e);
        }
    }

    @Override
    public boolean exists(ObjectKey key) {
        return Files.isRegularFile(resolve(key), LinkOption.NOFOLLOW_LINKS);
    }

    /** The key's file under {@code objects/}, contained and without a link on its existing path. */
    private Path resolve(ObjectKey key) {
        Objects.requireNonNull(key, "key");
        Path target = objects.resolve(key.value()).normalize();
        if (!target.startsWith(objects) || target.equals(objects)) {
            throw new SecurityException(OUTSIDE_THE_STORE);
        }
        refuseLinks(target);
        return target;
    }

    /**
     * Refuses the operation if any existing component from {@code objects/} down to {@code target} (the target
     * included) is a symbolic link, a junction or another special entry, read without following links. Stops at the
     * first component that does not exist or is not a folder: nothing below it exists.
     */
    private void refuseLinks(Path target) {
        Path current = objects;
        for (Path name : objects.relativize(target)) {
            current = current.resolve(name);
            BasicFileAttributes attributes;
            try {
                attributes = Files.readAttributes(current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException e) {
                return;
            } catch (IOException e) {
                throw new UncheckedIOException(CHECK_FAILED, e);
            }
            if (attributes.isSymbolicLink() || attributes.isOther()) {
                throw new SecurityException(LINK_REFUSED);
            }
            if (!attributes.isDirectory()) {
                return;
            }
        }
    }

    /** Creates the folders between {@code objects/} and the target, one at a time, each checked without following. */
    private void createParentFolders(Path target) throws IOException {
        Path parent = target.getParent();
        if (parent.equals(objects)) {
            return;
        }
        Path current = objects;
        for (Path name : objects.relativize(parent)) {
            current = current.resolve(name);
            try {
                Files.createDirectory(current);
            } catch (FileAlreadyExistsException e) {
                // Made earlier, or by a concurrent put; checked below like any other.
            }
            BasicFileAttributes attributes =
                    Files.readAttributes(current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attributes.isSymbolicLink() || attributes.isOther()) {
                throw new SecurityException(LINK_REFUSED);
            }
            if (!attributes.isDirectory()) {
                throw new IllegalStateException(KEY_CONFLICT);
            }
        }
    }

    /**
     * Makes the entry of every folder from {@code objects/} down to {@code fileFolder} durable, on every put: forces,
     * outermost first, every folder from the root down to the one above {@code fileFolder} (each holds the entry of the
     * next). Nothing is remembered; a failed force throws.
     */
    private void makeChainDurable(Path fileFolder) throws IOException {
        if (!forcesFolders) {
            return;
        }
        Deque<Path> chain = new ArrayDeque<>();
        for (Path current = fileFolder.getParent(); ; current = current.getParent()) {
            chain.push(current);
            if (current.equals(root)) {
                break;
            }
        }
        for (Path folder : chain) {
            forcer.force(folder);
        }
    }

    /** Forces a folder's entries to disk (Linux: {@code fsync} on the folder). */
    private static void forceFolder(Path folder) throws IOException {
        try (FileChannel channel = FileChannel.open(folder, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            channel.force(true);
        }
    }

    /**
     * Forces the root once at start (making the entries of {@code objects/} and {@code staging/} durable). Returns
     * false only under the accepted Windows limitation ({@code windows} and an {@link AccessDeniedException}); any other
     * failure refuses the root.
     */
    static boolean forceRootAtStart(Path root, FolderForcer forcer, boolean windows) {
        try {
            forcer.force(root);
            return true;
        } catch (AccessDeniedException e) {
            if (windows) {
                log.info("The file store cannot force folders to disk on Windows (the JDK cannot open a folder as a"
                        + " channel); stored files are still forced");
                return false;
            }
            log.error(
                    "The file store's folder could not be forced to disk ({})",
                    e.getClass().getSimpleName());
            throw new FilesRootRefusedException(FOLDERS_NOT_DURABLE);
        } catch (IOException e) {
            log.error(
                    "The file store's folder could not be forced to disk ({})",
                    e.getClass().getSimpleName());
            throw new FilesRootRefusedException(FOLDERS_NOT_DURABLE);
        }
    }

    /** Writes the whole object file to {@code staged}: header, content, then the real header; forced to disk. */
    private static void write(Path staged, InputStream content, long length, String contentType) throws IOException {
        try (FileChannel channel = FileChannel.open(
                staged, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            // A zero header first; the real one is written once the digest is known.
            ObjectFileFormat.writeFully(channel, ByteBuffer.allocate(ObjectFileFormat.HEADER_LENGTH), 0);
            MessageDigest digest = ObjectFileFormat.sha256();
            byte[] buffer = new byte[COPY_BUFFER];
            long remaining = length;
            long position = ObjectFileFormat.HEADER_LENGTH;
            while (remaining > 0) {
                int read = content.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read < 0) {
                    throw new IllegalArgumentException(CONTENT_SHORTER);
                }
                digest.update(buffer, 0, read);
                ObjectFileFormat.writeFully(channel, ByteBuffer.wrap(buffer, 0, read), position);
                position += read;
                remaining -= read;
            }
            if (content.read() >= 0) {
                throw new IllegalArgumentException(CONTENT_LONGER);
            }
            ObjectFileFormat.writeFully(channel, ObjectFileFormat.header(length, digest.digest(), contentType), 0);
            channel.force(true);
        }
    }

    private static void deleteQuietly(Path staged) {
        try {
            Files.deleteIfExists(staged);
        } catch (IOException e) {
            // Left for a later start's clean-up; the path is not logged.
            log.warn(
                    "An unfinished object file could not be deleted ({}); a later start removes it",
                    e.getClass().getSimpleName());
        }
    }

    /** The configured root, checked, as its real path. */
    static Path realRoot(Path configured) {
        Objects.requireNonNull(configured, "root");
        if (!configured.isAbsolute()) {
            throw new FilesRootRefusedException(ROOT_NOT_ABSOLUTE);
        }
        Path root = configured.normalize();
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            throw new FilesRootRefusedException(ROOT_MISSING);
        } catch (IOException e) {
            throw new UncheckedIOException(CHECK_FAILED, e);
        }
        if (attributes.isSymbolicLink() || attributes.isOther()) {
            throw new FilesRootRefusedException(ROOT_IS_A_LINK);
        }
        if (!attributes.isDirectory()) {
            throw new FilesRootRefusedException(ROOT_NOT_A_FOLDER);
        }
        try {
            return root.toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(CHECK_FAILED, e);
        }
    }

    /** {@code objects/} or {@code staging/}: created if missing, and refused unless it is a real folder. */
    private static Path folder(Path path) {
        try {
            Files.createDirectory(path);
        } catch (FileAlreadyExistsException e) {
            // Already there: checked below.
        } catch (IOException e) {
            throw new UncheckedIOException(CHECK_FAILED, e);
        }
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            throw new UncheckedIOException(CHECK_FAILED, e);
        }
        if (attributes.isSymbolicLink() || attributes.isOther() || !attributes.isDirectory()) {
            throw new FilesRootRefusedException(LAYOUT_BROKEN);
        }
        return path;
    }

    /** {@link #removeUnfinishedFiles(Path, Instant, CleanupHook)} without a seam. */
    static Cleanup removeUnfinishedFiles(Path staging, Instant now) {
        return removeUnfinishedFiles(staging, now, CleanupHook.NONE);
    }

    /**
     * Deletes the leftovers in {@code staging/} whose last-write time is before {@code now} minus
     * {@link #UNFINISHED_FILE_MARGIN}; keeps younger ones (a heuristic: see the class description). An entry that
     * vanishes before its attributes are read, or before its delete, was published or removed by another instance: it is
     * skipped and counted in neither number. A link is judged by its own time and deleted itself. Logs the two counts,
     * never a name.
     */
    static Cleanup removeUnfinishedFiles(Path staging, Instant now, CleanupHook hook) {
        Instant cutOff = now.minus(UNFINISHED_FILE_MARGIN);
        int removed = 0;
        int kept = 0;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(staging)) {
            for (Path entry : entries) {
                hook.listed(entry);
                BasicFileAttributes attributes;
                try {
                    attributes = Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                } catch (NoSuchFileException e) {
                    // Published or removed by another instance since the listing: an ordinary concurrent removal.
                    continue;
                }
                if (attributes.isDirectory()) {
                    throw new FilesRootRefusedException(STAGING_HOLDS_A_FOLDER);
                }
                hook.read(entry);
                if (attributes.lastModifiedTime().toInstant().isBefore(cutOff)) {
                    // A file, or a link (deleted itself, never what it points to). Gone already: not counted.
                    if (Files.deleteIfExists(entry)) {
                        removed++;
                    }
                } else {
                    kept++;
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(CHECK_FAILED, e);
        }
        if (removed > 0 || kept > 0) {
            log.info(
                    "File store start: removed {} unfinished object file(s) from staging; kept {} last written within"
                            + " the margin",
                    removed,
                    kept);
        }
        return new Cleanup(removed, kept);
    }
}
