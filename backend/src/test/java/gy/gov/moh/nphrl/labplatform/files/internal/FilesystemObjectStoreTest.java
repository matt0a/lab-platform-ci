package gy.gov.moh.nphrl.labplatform.files.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import gy.gov.moh.nphrl.labplatform.files.CorruptObjectException;
import gy.gov.moh.nphrl.labplatform.files.ObjectKey;
import gy.gov.moh.nphrl.labplatform.files.ObjectStore;
import gy.gov.moh.nphrl.labplatform.files.StoredObject;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * The filesystem adapter (plan M2.13) on a temporary folder: the {@link ObjectStoreContract}, then what is particular
 * to a folder: the file layout and format, reads during concurrent overwrites, interruption on both sides of the
 * publication (the atomic move), keys named like the store's own folders, containment (symbolic links refused for every
 * operation, a symbolic-link root refused at startup), the startup checks and clean-up, and the one limit of a
 * folder-based store (a key and a longer key under it); and, from the pre-review points of 14 Dec 2026, the age margin
 * for leftovers and whether folders are forced to disk.
 *
 * <p>Where the system refuses to create symbolic links (some Windows set-ups), the tests that need one are skipped with
 * a visible assumption message. Reads during concurrent overwrites run on Linux only, where both hosting targets run
 * (plan M2.13: "On the Linux containers both targets run, a reader that has the file open keeps reading the version it
 * opened"). CI on Linux runs all of them.
 */
class FilesystemObjectStoreTest extends ObjectStoreContract {

    static final String LINKS_UNAVAILABLE =
            "This system refuses to create symbolic links (some Windows set-ups); CI on Linux runs this test.";

    static final String LINUX_ONLY =
            "Reads during concurrent overwrites are proven on Linux, where both hosting targets"
                    + " run (plan M2.13); this system is not Linux. CI on Linux runs this test.";

    /** Comfortably older than the margin, for leftovers a start must remove. */
    static final Duration OLD = FilesystemObjectStore.UNFINISHED_FILE_MARGIN.plusHours(1);

    @TempDir
    Path base;

    private Path root;
    private Path outside;
    private FilesystemObjectStore store;

    @BeforeEach
    void createStore() throws IOException {
        root = Files.createDirectory(base.resolve("root"));
        outside = Files.createDirectory(base.resolve("outside"));
        store = new FilesystemObjectStore(root);
    }

    @Override
    ObjectStore store() {
        return store;
    }

    @Override
    void corruptOneContentByte(ObjectKey key) throws IOException {
        Path file = fileOf(key);
        long contentLength = Files.size(file) - ObjectFileFormat.HEADER_LENGTH;
        flip(file, ObjectFileFormat.HEADER_LENGTH + contentLength / 2);
    }

    @Override
    void truncate(ObjectKey key) throws IOException {
        Path file = fileOf(key);
        truncateTo(file, Files.size(file) - 1);
    }

    // The layout and the format.

    @Test
    void anObjectIsOneFileOfHeaderAndContentWithNoSidecar() throws IOException {
        byte[] content = content(1_234, 81);
        put(store, KEY, content, "text/csv");

        Path file = fileOf(KEY);
        assertThat(file).isRegularFile();
        byte[] bytes = Files.readAllBytes(file);
        assertThat(bytes).hasSize(ObjectFileFormat.HEADER_LENGTH + 1_234);
        assertThat(new String(bytes, 0, 8, StandardCharsets.US_ASCII)).isEqualTo("NPOBJECT");
        assertThat(Arrays.copyOfRange(
                        bytes, ObjectFileFormat.DIGEST_AT, ObjectFileFormat.DIGEST_AT + ObjectFileFormat.DIGEST_LENGTH))
                .isEqualTo(ObjectFileFormat.sha256().digest(content));
        assertThat(Arrays.copyOfRange(bytes, ObjectFileFormat.HEADER_LENGTH, bytes.length))
                .isEqualTo(content);
        assertThat(entries(file.getParent())).containsExactly(file.getFileName().toString());
        assertThat(entries(store.stagingFolder())).isEmpty();
        assertThat(entries(root)).containsExactly("objects", "staging");
    }

    @Test
    void eachDamageIsReportedByTheCheckItFails() throws IOException {
        assertDamage(file -> flip(file, ObjectFileFormat.HEADER_LENGTH + 500), ObjectFileFormat.CHECKSUM_FAILED);
        assertDamage(file -> truncateTo(file, Files.size(file) - 1), ObjectFileFormat.LENGTH_CHECK_FAILED);
        assertDamage(file -> truncateTo(file, 10), ObjectFileFormat.LENGTH_CHECK_FAILED);
        assertDamage(
                file -> Files.write(file, new byte[] {0}, StandardOpenOption.APPEND),
                ObjectFileFormat.LENGTH_CHECK_FAILED);
        // The CRC32C over the header finds a damaged content type or digest.
        assertDamage(file -> flip(file, ObjectFileFormat.CONTENT_TYPE_AT), ObjectFileFormat.HEADER_CHECK_FAILED);
        assertDamage(file -> flip(file, ObjectFileFormat.DIGEST_AT), ObjectFileFormat.HEADER_CHECK_FAILED);
        assertDamage(file -> flip(file, ObjectFileFormat.CONTENT_LENGTH_AT + 7), ObjectFileFormat.HEADER_CHECK_FAILED);
        assertDamage(file -> flip(file, 0), ObjectFileFormat.NOT_THIS_FORMAT);
        assertDamage(file -> flip(file, 11), ObjectFileFormat.UNKNOWN_VERSION);
    }

    private interface Damage {
        void apply(Path file) throws IOException;
    }

    private void assertDamage(Damage damage, String message) throws IOException {
        put(store, KEY, content(1_000, 71), "text/csv");
        damage.apply(fileOf(KEY));

        assertThatThrownBy(() -> store.get(KEY))
                .isInstanceOf(CorruptObjectException.class)
                .hasMessage(message);
        assertThat(store.delete(KEY)).isTrue();
    }

    // Reads during concurrent overwrites.

    @Test
    @Timeout(value = 3, unit = TimeUnit.MINUTES)
    void readsDuringConcurrentOverwritesAlwaysReturnOneWholeVersion() throws Exception {
        assumeTrue(onLinux(), LINUX_ONLY);
        byte[] first = content(150_000, 21);
        byte[] second = content(90_000, 22);
        // Different lengths and content types, so a header of one version with content of the other is caught too.
        StoredObject versionOne = new StoredObject("text/csv", first);
        StoredObject versionTwo = new StoredObject("application/octet-stream", second);
        put(store, KEY, first, "text/csv");

        int putsPerWriter = 150;
        AtomicBoolean writing = new AtomicBoolean(true);
        AtomicInteger reads = new AtomicInteger();
        Queue<String> problems = new ConcurrentLinkedQueue<>();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> writers = new ArrayList<>();
            for (int w = 0; w < 2; w++) {
                int writer = w;
                writers.add(pool.submit(() -> {
                    for (int i = 0; i < putsPerWriter; i++) {
                        boolean one = (i + writer) % 2 == 0;
                        put(store, KEY, one ? first : second, one ? "text/csv" : "application/octet-stream");
                    }
                    return null;
                }));
            }
            List<Future<?>> readers = new ArrayList<>();
            for (int r = 0; r < 2; r++) {
                readers.add(pool.submit(() -> {
                    int own = 0;
                    while (writing.get() || own < 50) {
                        try {
                            Optional<StoredObject> read = store.get(KEY);
                            if (read.isEmpty()) {
                                problems.add("absent during an overwrite");
                            } else if (!read.get().equals(versionOne)
                                    && !read.get().equals(versionTwo)) {
                                problems.add("neither version: " + read.get());
                            }
                        } catch (RuntimeException e) {
                            problems.add(e.getClass().getSimpleName() + ": " + e.getMessage());
                        }
                        own++;
                        reads.incrementAndGet();
                    }
                    return null;
                }));
            }
            for (Future<?> writer : writers) {
                writer.get(150, TimeUnit.SECONDS);
            }
            writing.set(false);
            for (Future<?> reader : readers) {
                reader.get(60, TimeUnit.SECONDS);
            }
        } finally {
            writing.set(false);
            pool.shutdownNow();
        }

        assertThat(problems).as("reads that were not one whole version").isEmpty();
        assertThat(reads.get()).isGreaterThanOrEqualTo(100);
        assertThat(store.get(KEY)).hasValueSatisfying(last -> assertThat(last).isIn(versionOne, versionTwo));
        assertThat(entries(store.stagingFolder())).isEmpty();
    }

    // Interruption at the publication boundary.

    /** Stands for the process stopping at that point. */
    static final class StoppedHere extends RuntimeException {

        private static final long serialVersionUID = 1L;

        StoppedHere() {
            super("stopped by the test");
        }
    }

    @Test
    void aPutStoppedBeforeTheMoveLeavesThePreviousVersionAndTheNextStartRemovesItsLeftover() throws IOException {
        byte[] previous = content(2_000, 41);
        put(store, KEY, previous, "text/csv");
        FilesystemObjectStore stopping = new FilesystemObjectStore(root, new FilesystemObjectStore.PublicationHook() {
            @Override
            public void staged(Path stagedFile) throws IOException {
                // What a stop here leaves behind: the complete staged file. It is copied, because a put that fails
                // in-process removes its own staged file; a stopped process would not. Its time is set back past the
                // margin, as if the next start came more than an hour later.
                Path left = Files.copy(stagedFile, stagedFile.resolveSibling("left-" + stagedFile.getFileName()));
                Files.setLastModifiedTime(left, FileTime.from(Instant.now().minus(OLD)));
                throw new StoppedHere();
            }
        });

        assertThatThrownBy(() -> put(stopping, KEY, content(3_000, 42), "application/pdf"))
                .isInstanceOf(StoppedHere.class);
        assertThatThrownBy(() -> put(stopping, OTHER_KEY, content(3_000, 43), "text/csv"))
                .isInstanceOf(StoppedHere.class);

        assertThat(store.get(KEY)).as("the previous version").contains(new StoredObject("text/csv", previous));
        assertThat(store.exists(OTHER_KEY)).as("a key that was absent").isFalse();
        assertThat(entries(store.stagingFolder())).hasSize(2).allMatch(name -> name.startsWith("left-"));

        FilesystemObjectStore restarted = new FilesystemObjectStore(root);

        assertThat(entries(restarted.stagingFolder()))
                .as("leftovers removed at the next start")
                .isEmpty();
        assertThat(restarted.get(KEY)).contains(new StoredObject("text/csv", previous));
        assertThat(restarted.exists(OTHER_KEY)).isFalse();
    }

    @Test
    void aPutStoppedRightAfterTheMoveLeavesTheNewVersionCompleteAndReadable() throws IOException {
        put(store, KEY, content(2_000, 44), "text/csv");
        byte[] next = content(3_000, 45);
        FilesystemObjectStore stopping = new FilesystemObjectStore(root, new FilesystemObjectStore.PublicationHook() {
            @Override
            public void published(Path target) {
                throw new StoppedHere();
            }
        });

        assertThatThrownBy(() -> put(stopping, KEY, next, "application/pdf")).isInstanceOf(StoppedHere.class);

        assertThat(store.get(KEY)).contains(new StoredObject("application/pdf", next));
        assertThat(entries(store.stagingFolder())).isEmpty();
        assertThat(new FilesystemObjectStore(root).get(KEY)).contains(new StoredObject("application/pdf", next));
    }

    // Metadata-key collisions.

    @Test
    void keysNamedLikeTheStoresOwnFoldersStayUnderObjects() throws IOException {
        ObjectKey stagingLike = ObjectKey.of("staging/x");
        ObjectKey objectsLike = ObjectKey.of("objects/x");
        ObjectKey plain = ObjectKey.of("x");
        put(store, stagingLike, content(100, 51), "text/csv");
        put(store, objectsLike, content(100, 52), "text/csv");
        put(store, plain, content(100, 53), "text/csv");

        assertThat(store.get(stagingLike)).contains(new StoredObject("text/csv", content(100, 51)));
        assertThat(store.get(objectsLike)).contains(new StoredObject("text/csv", content(100, 52)));
        assertThat(store.get(plain)).contains(new StoredObject("text/csv", content(100, 53)));
        assertThat(entries(store.stagingFolder())).as("the real staging folder").isEmpty();
        assertThat(entries(root)).containsExactly("objects", "staging");
        assertThat(store.objectsFolder().resolve("staging").resolve("x")).isRegularFile();
        assertThat(store.objectsFolder().resolve("objects").resolve("x")).isRegularFile();

        // A start's clean-up empties the real staging folder only.
        FilesystemObjectStore restarted = new FilesystemObjectStore(root);
        assertThat(restarted.get(stagingLike)).contains(new StoredObject("text/csv", content(100, 51)));
        assertThat(restarted.delete(stagingLike)).isTrue();
        assertThat(restarted.get(objectsLike)).contains(new StoredObject("text/csv", content(100, 52)));
        assertThat(restarted.get(plain)).contains(new StoredObject("text/csv", content(100, 53)));
    }

    // Containment.

    @Test
    void aLinkInsideObjectsToAFileOutsideTheRootIsRefusedForEveryOperation() throws IOException {
        assumeTrue(symbolicLinksCanBeMade(base), LINKS_UNAVAILABLE);
        byte[] outsideContent = content(64, 31);
        Path outsideFile = Files.write(outside.resolve("outside.bin"), outsideContent);
        Path folder =
                Files.createDirectories(store.objectsFolder().resolve("micro").resolve("imports"));
        Path link = Files.createSymbolicLink(folder.resolve("linked"), outsideFile);
        ObjectKey linked = ObjectKey.of("micro/imports/linked");

        assertRefused(() -> store.get(linked));
        assertRefused(() -> store.exists(linked));
        assertRefused(() -> store.delete(linked));
        assertRefused(() -> put(store, linked, content(8, 32), "text/csv"));

        assertThat(outsideFile).hasBinaryContent(outsideContent);
        assertThat(Files.isSymbolicLink(link))
                .as("the link itself is left as it was")
                .isTrue();
        assertThat(entries(store.stagingFolder())).isEmpty();
    }

    @Test
    void aSymbolicLinkFolderOnTheWayIsRefusedForEveryOperation() throws IOException {
        assumeTrue(symbolicLinksCanBeMade(base), LINKS_UNAVAILABLE);
        // Another store's object outside this root, reachable through a linked folder.
        FilesystemObjectStore elsewhere = new FilesystemObjectStore(outside);
        put(elsewhere, ObjectKey.of("dept/x"), content(100, 33), "text/csv");
        Files.createSymbolicLink(
                store.objectsFolder().resolve("dept"), elsewhere.objectsFolder().resolve("dept"));

        assertRefused(() -> store.get(ObjectKey.of("dept/x")));
        assertRefused(() -> store.exists(ObjectKey.of("dept/x")));
        assertRefused(() -> store.delete(ObjectKey.of("dept/x")));
        assertRefused(() -> put(store, ObjectKey.of("dept/y"), content(8, 34), "text/csv"));
        assertRefused(() -> put(store, ObjectKey.of("dept/x"), content(8, 35), "text/csv"));

        assertThat(elsewhere.get(ObjectKey.of("dept/x"))).contains(new StoredObject("text/csv", content(100, 33)));
        assertThat(elsewhere.exists(ObjectKey.of("dept/y"))).isFalse();
    }

    @Test
    void aRootThatIsASymbolicLinkStopsTheStartWithAClearMessage() throws IOException {
        assumeTrue(symbolicLinksCanBeMade(base), LINKS_UNAVAILABLE);
        Path link = Files.createSymbolicLink(base.resolve("root-link"), root);

        assertThatThrownBy(() -> new FilesystemObjectStore(link))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(FilesystemObjectStore.ROOT_IS_A_LINK);
    }

    @Test
    void anObjectsFolderThatIsASymbolicLinkStopsTheStart() throws IOException {
        assumeTrue(symbolicLinksCanBeMade(base), LINKS_UNAVAILABLE);
        Path otherRoot = Files.createDirectory(base.resolve("linked-objects"));
        Files.createSymbolicLink(otherRoot.resolve("objects"), outside);

        assertThatThrownBy(() -> new FilesystemObjectStore(otherRoot))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(FilesystemObjectStore.LAYOUT_BROKEN);
    }

    @Test
    void aLeftoverLinkInStagingIsJudgedByItsOwnTimeAndNeverFollowed() throws IOException {
        assumeTrue(symbolicLinksCanBeMade(base), LINKS_UNAVAILABLE);
        Instant old = Instant.now().minus(OLD);
        // An old link to a fresh file: removed, the file untouched.
        byte[] freshContent = content(16, 36);
        Path freshFile = Files.write(outside.resolve("fresh.bin"), freshContent);
        Path oldLink = Files.createSymbolicLink(store.stagingFolder().resolve("old-link.staged"), freshFile);
        setOwnTime(oldLink, old);
        // A fresh link to an old file: kept, the file untouched.
        byte[] oldContent = content(16, 37);
        Path oldFile = Files.write(outside.resolve("old.bin"), oldContent);
        Files.setLastModifiedTime(oldFile, FileTime.from(old));
        Files.createSymbolicLink(store.stagingFolder().resolve("fresh-link.staged"), oldFile);

        FilesystemObjectStore restarted = new FilesystemObjectStore(root);

        assertThat(entries(restarted.stagingFolder())).containsExactly("fresh-link.staged");
        assertThat(freshFile).hasBinaryContent(freshContent);
        assertThat(oldFile).hasBinaryContent(oldContent);
    }

    /** Sets a link's own modification time (not its target's); skips the test where the system cannot. */
    private static void setOwnTime(Path link, Instant time) {
        try {
            Files.getFileAttributeView(link, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
                    .setTimes(FileTime.from(time), null, null);
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "This system cannot set a symbolic link's own time; CI on Linux runs this test.");
        }
    }

    // Startup.

    @Test
    void theStartCreatesTheTwoFoldersAndKeepsStoredObjects() throws IOException {
        assertThat(root.resolve("objects")).isDirectory();
        assertThat(root.resolve("staging")).isDirectory();
        put(store, KEY, content(10, 91), "text/csv");

        FilesystemObjectStore restarted = new FilesystemObjectStore(root);

        assertThat(restarted.get(KEY)).contains(new StoredObject("text/csv", content(10, 91)));
        assertThat(entries(root)).containsExactly("objects", "staging");
    }

    @Test
    void theStartRemovesOldLeftoversAndKeepsFreshOnesThatAnotherInstanceMayBeWriting() throws IOException {
        Path oldOne = Files.write(store.stagingFolder().resolve("old-one.staged"), content(10, 92));
        Path oldTwo = Files.write(store.stagingFolder().resolve("old-two.staged"), new byte[0]);
        Files.setLastModifiedTime(oldOne, FileTime.from(Instant.now().minus(OLD)));
        Files.setLastModifiedTime(oldTwo, FileTime.from(Instant.now().minus(OLD)));
        Files.write(store.stagingFolder().resolve("fresh.staged"), content(10, 93));

        FilesystemObjectStore restarted = new FilesystemObjectStore(root);

        assertThat(entries(restarted.stagingFolder())).containsExactly("fresh.staged");
    }

    @Test
    void theMarginIsOneHourCountedFromTheLastWrite() throws IOException {
        assertThat(FilesystemObjectStore.UNFINISHED_FILE_MARGIN).isEqualTo(Duration.ofHours(1));
        Instant written = Instant.parse("2026-12-14T12:00:00Z");
        Path leftover = Files.write(store.stagingFolder().resolve("left.staged"), content(10, 94));
        Files.setLastModifiedTime(leftover, FileTime.from(written));

        FilesystemObjectStore.removeUnfinishedFiles(store.stagingFolder(), written.plus(Duration.ofMinutes(59)));
        assertThat(entries(store.stagingFolder()))
                .as("59 minutes after the last write")
                .containsExactly("left.staged");

        FilesystemObjectStore.removeUnfinishedFiles(store.stagingFolder(), written.plus(Duration.ofMinutes(61)));
        assertThat(entries(store.stagingFolder()))
                .as("61 minutes after the last write")
                .isEmpty();
    }

    // Durability.

    @Test
    void foldersAreForcedOnLinuxAndNotWhereTheJdkCannotOpenAFolder() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        assumeTrue(os.startsWith("linux") || os.startsWith("windows"), "Checked on Linux and Windows only.");

        // The real forcing on this system (the store above was started with it). On Windows the JDK's CreateFile lacks
        // FILE_FLAG_BACKUP_SEMANTICS, so opening a folder as a channel fails with AccessDeniedException: the one
        // accepted case. On Linux the folder's fsync succeeds.
        assertThat(store.forcesFolders()).isEqualTo(os.startsWith("linux"));
        assertThat(FilesystemObjectStore.onWindows()).isEqualTo(os.startsWith("windows"));
        assertThat(FilesystemObjectStore.forceRootAtStart(
                        store.objectsFolder(), FilesystemObjectStore.FSYNC, FilesystemObjectStore.onWindows()))
                .isEqualTo(os.startsWith("linux"));
    }

    @Test
    void theStartRefusesARootThatIsMissingRelativeOrAFile() throws IOException {
        assertThatThrownBy(() -> new FilesystemObjectStore(base.resolve("missing")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(FilesystemObjectStore.ROOT_MISSING);
        assertThatThrownBy(() -> new FilesystemObjectStore(Path.of("relative", "root")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(FilesystemObjectStore.ROOT_NOT_ABSOLUTE);
        Path file = Files.write(base.resolve("a-file"), new byte[] {1});
        assertThatThrownBy(() -> new FilesystemObjectStore(file))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(FilesystemObjectStore.ROOT_NOT_A_FOLDER);
    }

    @Test
    void theStartRefusesAnObjectsOrStagingEntryThatIsAFile() throws IOException {
        Path objectsFile = Files.createDirectory(base.resolve("objects-is-a-file"));
        Files.write(objectsFile.resolve("objects"), new byte[] {1});
        assertThatThrownBy(() -> new FilesystemObjectStore(objectsFile))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(FilesystemObjectStore.LAYOUT_BROKEN);

        Path stagingFile = Files.createDirectory(base.resolve("staging-is-a-file"));
        Files.write(stagingFile.resolve("staging"), new byte[] {1});
        assertThatThrownBy(() -> new FilesystemObjectStore(stagingFile))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(FilesystemObjectStore.LAYOUT_BROKEN);
    }

    @Test
    void theStartRefusesAFolderInStaging() throws IOException {
        Files.createDirectory(store.stagingFolder().resolve("a-folder"));

        assertThatThrownBy(() -> new FilesystemObjectStore(root))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(FilesystemObjectStore.STAGING_HOLDS_A_FOLDER);
    }

    // The one limit of a folder-based store.

    @Test
    void aKeyAndALongerKeyUnderItCannotBothBeStored() {
        put(store, ObjectKey.of("micro/a"), content(10, 61), "text/csv");
        assertThatThrownBy(() -> put(store, ObjectKey.of("micro/a/b"), content(10, 62), "text/csv"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(FilesystemObjectStore.KEY_CONFLICT);
        assertThat(store.get(ObjectKey.of("micro/a/b"))).isEmpty();
        assertThat(store.exists(ObjectKey.of("micro/a/b"))).isFalse();
        assertThat(store.delete(ObjectKey.of("micro/a/b"))).isFalse();

        put(store, ObjectKey.of("serology/c/d"), content(10, 63), "text/csv");
        assertThatThrownBy(() -> put(store, ObjectKey.of("serology/c"), content(10, 64), "text/csv"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(FilesystemObjectStore.KEY_CONFLICT);
        assertThat(store.get(ObjectKey.of("serology/c"))).isEmpty();
        assertThat(store.exists(ObjectKey.of("serology/c"))).isFalse();
        assertThat(store.delete(ObjectKey.of("serology/c"))).isFalse();

        assertThat(store.get(ObjectKey.of("micro/a"))).contains(new StoredObject("text/csv", content(10, 61)));
        assertThat(store.get(ObjectKey.of("serology/c/d"))).contains(new StoredObject("text/csv", content(10, 63)));
    }

    // Helpers.

    private Path fileOf(ObjectKey key) {
        return store.objectsFolder().resolve(key.value());
    }

    private static void assertRefused(Runnable operation) {
        assertThatThrownBy(operation::run)
                .isInstanceOf(SecurityException.class)
                .hasMessage(FilesystemObjectStore.LINK_REFUSED);
    }

    private static void flip(Path file, long at) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            ByteBuffer one = ByteBuffer.allocate(1);
            channel.read(one, at);
            one.put(0, (byte) (one.get(0) ^ 0x01));
            one.clear();
            channel.write(one, at);
        }
    }

    private static void truncateTo(Path file, long size) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.truncate(size);
        }
    }

    private static List<String> entries(Path folder) throws IOException {
        try (Stream<Path> listed = Files.list(folder)) {
            return listed.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    /** Whether this system lets the test create a symbolic link (Windows needs a privilege or developer mode). */
    static boolean symbolicLinksCanBeMade(Path folder) {
        Path link = folder.resolve("link-probe");
        try {
            Files.createSymbolicLink(link, folder);
            Files.delete(link);
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            return false;
        }
    }

    /** Whether this JVM runs on Linux, where both hosting targets run. */
    static boolean onLinux() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("linux");
    }
}
