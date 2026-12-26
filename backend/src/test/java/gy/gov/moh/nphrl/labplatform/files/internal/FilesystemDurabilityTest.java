package gy.gov.moh.nphrl.labplatform.files.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.files.ObjectKey;
import gy.gov.moh.nphrl.labplatform.files.internal.FilesystemObjectStore.CleanupHook;
import gy.gov.moh.nphrl.labplatform.files.internal.FilesystemObjectStore.FolderForcer;
import gy.gov.moh.nphrl.labplatform.files.internal.FilesystemObjectStore.PublicationHook;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * The file store's durability and its start-up clean-up under concurrency (Amendment 19, review findings 1 to 3), with
 * the forcing operation injected, so the folders forced, their order and their failures are observed on any system
 * (nothing here forces a real folder).
 *
 * <ul>
 *   <li>The start forces the root once; only the stated Windows limitation lets a store start without forcing folders;
 *       any other failure refuses the root.
 *   <li>Every put forces its whole chain, outermost first (the root, {@code objects}, and each folder down to the one
 *       above the file's folder), whether it created those folders or found them; then it moves the file; then it
 *       forces the file's folder. Nothing is remembered between puts (review round 2), so the same key again, a folder
 *       removed and recreated from outside, a replaced {@code objects} and a folder another writer recreated all get
 *       the whole chain forced. A failed force anywhere fails the put; the next put forces everything again.
 *   <li>The clean-up of {@code staging/} skips an entry that another instance published or removed in the meantime.
 * </ul>
 */
@ExtendWith(OutputCaptureExtension.class)
class FilesystemDurabilityTest {

    @TempDir
    Path base;

    private Path root;

    @BeforeEach
    void createRoot() throws IOException {
        root = Files.createDirectory(base.resolve("root")).toRealPath();
    }

    /**
     * Records every force as {@code force:<path relative to the root>} with its thread, and fails or blocks where told;
     * it never touches the disk.
     */
    final class RecordingForcer implements FolderForcer {

        final List<String> events = Collections.synchronizedList(new ArrayList<>());
        final Set<String> failOnce = ConcurrentHashMap.newKeySet();
        volatile String blockOn;
        volatile String blockingThread;
        final CountDownLatch blocked = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        @Override
        public void force(Path folder) throws IOException {
            String name = relative(folder);
            if (failOnce.remove(name)) {
                throw new IOException("planted force failure");
            }
            if (name.equals(blockOn) && Thread.currentThread().getName().equals(blockingThread)) {
                blocked.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            events.add("force:" + name + "@" + Thread.currentThread().getName());
        }

        /** The forces of one thread, without the thread name. */
        List<String> of(String thread) {
            synchronized (events) {
                return events.stream()
                        .filter(event -> event.endsWith("@" + thread))
                        .map(event -> event.substring(0, event.lastIndexOf('@')))
                        .toList();
            }
        }

        void clear() {
            events.clear();
        }
    }

    private String relative(Path path) {
        String name = root.relativize(path).toString().replace('\\', '/');
        return name.isEmpty() ? "<root>" : name;
    }

    private FilesystemObjectStore store(RecordingForcer forcer, PublicationHook hook) {
        return new FilesystemObjectStore(root, hook, forcer, false, CleanupHook.NONE);
    }

    private static void put(FilesystemObjectStore store, String key) {
        byte[] content = key.getBytes();
        store.put(ObjectKey.of(key), new ByteArrayInputStream(content), content.length, "text/plain");
    }

    private static String main() {
        return Thread.currentThread().getName();
    }

    // The start (finding 1).

    @Test
    void theStartForcesTheRootOnce() {
        RecordingForcer forcer = new RecordingForcer();

        FilesystemObjectStore store = store(forcer, PublicationHook.NONE);

        assertThat(forcer.of(main())).containsExactly("force:<root>");
        assertThat(store.forcesFolders()).isTrue();
    }

    @Test
    void anUnexpectedFailureOfTheStartsForceRefusesTheRoot() {
        FolderForcer failing = folder -> {
            throw new IOException("planted: an input/output error");
        };

        assertRefusedAtStart(failing, false);
        assertRefusedAtStart(failing, true);
    }

    @Test
    void anAccessDeniedForceIsAcceptedOnWindowsOnly() {
        FolderForcer denied = folder -> {
            throw new AccessDeniedException("planted");
        };

        assertRefusedAtStart(denied, false);
    }

    @Test
    void theWindowsLimitationGivesAStoreThatSaysItCannotForce(CapturedOutput output) {
        List<Path> forced = Collections.synchronizedList(new ArrayList<>());
        FolderForcer denied = folder -> {
            forced.add(folder);
            throw new AccessDeniedException("planted");
        };

        FilesystemObjectStore store =
                new FilesystemObjectStore(root, PublicationHook.NONE, denied, true, CleanupHook.NONE);
        put(store, "micro/imports/x");
        put(store, "micro/imports/x");

        assertThat(store.forcesFolders()).isFalse();
        assertThat(forced).as("the start's one attempt, nothing after it").containsExactly(root);
        assertThat(store.exists(ObjectKey.of("micro/imports/x"))).isTrue();
        assertThat(output.getAll()).contains("cannot force folders to disk on Windows");
    }

    private void assertRefusedAtStart(FolderForcer forcer, boolean windows) {
        assertThatThrownBy(
                        () -> new FilesystemObjectStore(root, PublicationHook.NONE, forcer, windows, CleanupHook.NONE))
                .isInstanceOfSatisfying(FilesRootRefusedException.class, refusal -> {
                    assertThat(refusal).hasMessage(FilesystemObjectStore.FOLDERS_NOT_DURABLE);
                    FailureAnalysis analysis = new FilesRootRefusedFailureAnalyzer().analyze(refusal);
                    assertThat(analysis.getDescription()).isEqualTo(FilesystemObjectStore.FOLDERS_NOT_DURABLE);
                    assertThat(analysis.getDescription() + analysis.getAction()).doesNotContain(root.toString());
                });
    }

    // The chain, re-established by every put (findings 2 of rounds 1 and 2): nothing is remembered between puts.

    /** The whole recorded sequence of one put of a key under {@code micro/imports/}. */
    static final List<String> MICRO_IMPORTS_PUT = List.of(
            "force:<root>",
            "force:objects",
            "force:objects/micro",
            "staged",
            "force:objects/micro/imports",
            "published");

    /** A store whose hook marks the staging and the publication among the forcer's events; the start's force cleared. */
    private FilesystemObjectStore markedStore(RecordingForcer forcer) {
        PublicationHook marks = new PublicationHook() {
            @Override
            public void staged(Path stagedFile) {
                forcer.events.add("staged@" + main());
            }

            @Override
            public void published(Path target) {
                forcer.events.add("published@" + main());
            }
        };
        FilesystemObjectStore store = store(forcer, marks);
        forcer.clear();
        return store;
    }

    @Test
    void everyPutForcesItsWholeChainOutermostFirstThenMovesThenForcesTheFilesFolder() {
        RecordingForcer forcer = new RecordingForcer();
        FilesystemObjectStore store = markedStore(forcer);

        put(store, "micro/imports/x");
        assertThat(forcer.of(main())).containsExactlyElementsOf(MICRO_IMPORTS_PUT);

        forcer.clear();
        put(store, "micro/imports/x");
        assertThat(forcer.of(main()))
                .as("the same key again: no shortening")
                .containsExactlyElementsOf(MICRO_IMPORTS_PUT);

        forcer.clear();
        put(store, "micro/imports/y");
        assertThat(forcer.of(main()))
                .as("another key in the same chain: no shortening")
                .containsExactlyElementsOf(MICRO_IMPORTS_PUT);

        forcer.clear();
        put(store, "x");
        assertThat(forcer.of(main()))
                .as("a key directly under objects: the root before the move, objects after it")
                .containsExactly("force:<root>", "staged", "force:objects", "published");
    }

    @Test
    void foldersFoundAlreadyThereAreForcedToo() throws IOException {
        RecordingForcer forcer = new RecordingForcer();
        FilesystemObjectStore store = markedStore(forcer);
        // Another writer created the chain and stopped before forcing anything.
        Files.createDirectories(store.objectsFolder().resolve("micro").resolve("imports"));

        put(store, "micro/imports/x");

        assertThat(forcer.of(main())).containsExactlyElementsOf(MICRO_IMPORTS_PUT);
    }

    @Test
    void aNestedFolderRemovedFromOutsideIsRecreatedWithItsWholeChainForced() throws IOException {
        RecordingForcer forcer = new RecordingForcer();
        FilesystemObjectStore store = markedStore(forcer);
        put(store, "micro/imports/x");
        // Outside the application: the folders removed, with the object in them.
        deleteTree(store.objectsFolder().resolve("micro"));
        assertThat(store.get(ObjectKey.of("micro/imports/x")))
                .as("an object in a removed folder reads as absent")
                .isEmpty();
        forcer.clear();

        put(store, "micro/imports/y");

        assertThat(forcer.of(main())).containsExactlyElementsOf(MICRO_IMPORTS_PUT);
        assertThat(store.exists(ObjectKey.of("micro/imports/y"))).isTrue();
    }

    @Test
    void anObjectsFolderReplacedFromOutsideIsForcedFromTheRootAgain() throws IOException {
        RecordingForcer forcer = new RecordingForcer();
        FilesystemObjectStore store = markedStore(forcer);
        put(store, "micro/x");
        // Outside the application: objects removed and a new, empty one put in its place.
        deleteTree(store.objectsFolder());
        Files.createDirectory(store.objectsFolder());
        forcer.clear();

        put(store, "micro/y");

        assertThat(forcer.of(main()))
                .containsExactly("force:<root>", "force:objects", "staged", "force:objects/micro", "published");
        assertThat(store.exists(ObjectKey.of("micro/x")))
                .as("lost with the old objects folder")
                .isFalse();
        assertThat(store.exists(ObjectKey.of("micro/y"))).isTrue();
    }

    @Test
    void aFolderAnotherWriterRecreatedIsForcedByTheNextPut() throws IOException {
        RecordingForcer forcer = new RecordingForcer();
        FilesystemObjectStore store = markedStore(forcer);
        put(store, "micro/imports/x");
        deleteTree(store.objectsFolder().resolve("micro"));
        // Another writer recreated the chain and stopped before forcing anything.
        Files.createDirectories(store.objectsFolder().resolve("micro").resolve("imports"));
        forcer.clear();

        put(store, "micro/imports/y");

        assertThat(forcer.of(main())).containsExactlyElementsOf(MICRO_IMPORTS_PUT);
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    void aSecondWriterForcesTheWholeChainWhileTheFirstIsStillForcingIt() throws Exception {
        RecordingForcer forcer = new RecordingForcer();
        FilesystemObjectStore store = store(forcer, PublicationHook.NONE);
        forcer.clear();
        // Writer A stops inside the force that makes micro's entry durable (the force of objects).
        forcer.blockOn = "objects";
        forcer.blockingThread = "writer-a";
        ExecutorService pool = Executors.newSingleThreadExecutor(runnable -> new Thread(runnable, "writer-a"));
        try {
            Future<?> writerA = pool.submit(() -> put(store, "micro/imports/a"));
            assertThat(forcer.blocked.await(30, TimeUnit.SECONDS)).isTrue();

            // Writer B finds micro and imports created, and forces the whole chain itself.
            put(store, "micro/imports/b");

            assertThat(forcer.of(main()))
                    .containsExactly(
                            "force:<root>", "force:objects", "force:objects/micro", "force:objects/micro/imports");
            forcer.release.countDown();
            writerA.get(30, TimeUnit.SECONDS);
        } finally {
            forcer.release.countDown();
            pool.shutdownNow();
        }
        assertThat(store.exists(ObjectKey.of("micro/imports/a"))).isTrue();
        assertThat(store.exists(ObjectKey.of("micro/imports/b"))).isTrue();
    }

    @Test
    void aFailedForceAnywhereInTheChainFailsThePutAndTheNextPutForcesItAllAgain() {
        int i = 0;
        for (String failing : List.of("<root>", "objects", "objects/micro")) {
            RecordingForcer forcer = new RecordingForcer();
            FilesystemObjectStore store = markedStore(forcer);
            String key = "micro/imports/" + i++;
            forcer.failOnce.add(failing);

            assertThatThrownBy(() -> put(store, key))
                    .as("a failed force of %s", failing)
                    .isInstanceOf(UncheckedIOException.class)
                    .hasMessage(FilesystemObjectStore.STORE_FAILED);
            assertThat(store.exists(ObjectKey.of(key)))
                    .as("failed before the move")
                    .isFalse();
            assertThat(forcer.of(main())).as("nothing staged after the failure").doesNotContain("staged");

            forcer.clear();
            put(store, key);
            assertThat(forcer.of(main()))
                    .as("the next put forces the whole chain again")
                    .containsExactlyElementsOf(MICRO_IMPORTS_PUT);
            assertThat(store.exists(ObjectKey.of(key))).isTrue();
        }
    }

    @Test
    void aFailedForceAfterTheMoveFailsThePutAfterPublication() {
        RecordingForcer forcer = new RecordingForcer();
        FilesystemObjectStore store = store(forcer, PublicationHook.NONE);
        put(store, "micro/x");
        forcer.clear();
        forcer.failOnce.add("objects/micro");

        assertThatThrownBy(() -> put(store, "micro/y"))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessage(FilesystemObjectStore.STORE_FAILED);
        assertThat(store.exists(ObjectKey.of("micro/y")))
                .as("published before the failed force")
                .isTrue();

        forcer.clear();
        put(store, "micro/z");
        assertThat(forcer.of(main())).containsExactly("force:<root>", "force:objects", "force:objects/micro");
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    void concurrentPutsIntoANewChainEachForceTheWholeChain() throws Exception {
        RecordingForcer forcer = new RecordingForcer();
        FilesystemObjectStore store = store(forcer, PublicationHook.NONE);
        forcer.clear();
        int writers = 8;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(writers);
        try {
            List<Future<?>> puts = new ArrayList<>();
            for (int i = 0; i < writers; i++) {
                String key = "dept/k/" + i;
                puts.add(pool.submit(() -> {
                    start.await();
                    put(store, key);
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> each : puts) {
                each.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        List<String> forces = forcer.events.stream()
                .map(event -> event.substring(0, event.lastIndexOf('@')))
                .toList();
        for (String folder : List.of("force:<root>", "force:objects", "force:objects/dept", "force:objects/dept/k")) {
            assertThat(forces.stream().filter(folder::equals).count())
                    .as("each put forces %s", folder)
                    .isEqualTo(writers);
        }
        for (int i = 0; i < writers; i++) {
            assertThat(store.exists(ObjectKey.of("dept/k/" + i))).isTrue();
        }
    }

    /** Removes a folder and everything in it, as something outside the application would. */
    private static void deleteTree(Path folder) throws IOException {
        try (Stream<Path> paths = Files.walk(folder)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    // The clean-up against other instances (finding 3).

    @Test
    void theCleanUpSkipsAnEntryAnotherInstancePublishedSinceTheListing() throws IOException {
        Path staging = Files.createDirectories(root.resolve("staging"));
        Path objects = Files.createDirectories(root.resolve("objects"));
        Path old = Files.write(staging.resolve("old.staged"), new byte[] {1});
        Files.setLastModifiedTime(old, FileTime.from(Instant.now().minus(Duration.ofHours(2))));
        Files.write(staging.resolve("fresh.staged"), new byte[] {2});
        CleanupHook publishes = new CleanupHook() {
            @Override
            public void listed(Path entry) throws IOException {
                if (entry.getFileName().toString().equals("old.staged")) {
                    Files.move(entry, objects.resolve("published"));
                }
            }
        };

        FilesystemObjectStore.Cleanup cleanup =
                FilesystemObjectStore.removeUnfinishedFiles(staging, Instant.now(), publishes);

        assertThat(cleanup).isEqualTo(new FilesystemObjectStore.Cleanup(0, 1));
        assertThat(objects.resolve("published")).exists();
    }

    @Test
    void theCleanUpSkipsAnEntryAnotherCleanUpRemovedBeforeItsDelete() throws IOException {
        Path staging = Files.createDirectories(root.resolve("staging"));
        Path old = Files.write(staging.resolve("old.staged"), new byte[] {1});
        Files.setLastModifiedTime(old, FileTime.from(Instant.now().minus(Duration.ofHours(2))));
        CleanupHook anotherCleanUp = new CleanupHook() {
            @Override
            public void read(Path entry) throws IOException {
                Files.delete(entry);
            }
        };

        FilesystemObjectStore.Cleanup cleanup =
                FilesystemObjectStore.removeUnfinishedFiles(staging, Instant.now(), anotherCleanUp);

        assertThat(cleanup).isEqualTo(new FilesystemObjectStore.Cleanup(0, 0));
        assertThat(staging).isEmptyDirectory();
    }

    @Test
    void aStartRacingAnotherInstancesCleanUpStillStarts() throws IOException {
        Path staging = Files.createDirectories(root.resolve("staging"));
        Path old = Files.write(staging.resolve("old.staged"), new byte[] {1});
        Files.setLastModifiedTime(old, FileTime.from(Instant.now().minus(Duration.ofHours(2))));
        CleanupHook removedFirst = new CleanupHook() {
            @Override
            public void listed(Path entry) throws IOException {
                Files.deleteIfExists(entry);
            }
        };

        FilesystemObjectStore store =
                new FilesystemObjectStore(root, PublicationHook.NONE, new RecordingForcer(), false, removedFirst);

        assertThat(store.stagingFolder()).isEmptyDirectory();
    }
}
