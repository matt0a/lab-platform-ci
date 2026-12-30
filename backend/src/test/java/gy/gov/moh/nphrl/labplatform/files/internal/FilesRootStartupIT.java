package gy.gov.moh.nphrl.labplatform.files.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.files.ObjectKey;
import gy.gov.moh.nphrl.labplatform.files.ObjectStore;
import gy.gov.moh.nphrl.labplatform.files.StoredObject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The whole application starts with {@code labplatform.files.root} set (plan M2.13, acceptance): the
 * {@link ObjectStore} bean is the filesystem adapter over that folder, which now holds {@code objects/} and
 * {@code staging/}, and an object goes in and comes back out. Its own application context and database (a temporary
 * folder as the root); the start without the setting is {@link FilesStartupIT}'s.
 *
 * <p>It also holds the integrated logging case of plan Amendment 19 (f), owed once the unit was laid onto the branch
 * that has the redacting appender: a storage failure whose cause and suppressed exception both name a path, logged
 * through the application's own logging (the configuration this context's start applied), shows neither path.
 */
@ExtendWith(OutputCaptureExtension.class)
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class FilesRootStartupIT {

    private static final Logger LOG = LoggerFactory.getLogger(FilesRootStartupIT.class);

    /** Created once per test run (the property may be read more than once). */
    private static final Path ROOT = createRoot();

    @DynamicPropertySource
    static void fileRoot(DynamicPropertyRegistry registry) {
        registry.add("labplatform.files.root", ROOT::toString);
    }

    @Autowired
    private ObjectStore store;

    @Test
    void theApplicationStartsWithTheFilesystemStoreOverTheConfiguredFolder() {
        assertThat(store).isInstanceOf(FilesystemObjectStore.class);
        assertThat(ROOT.resolve(FilesystemObjectStore.OBJECTS)).isDirectory();
        assertThat(ROOT.resolve(FilesystemObjectStore.STAGING)).isDirectory();

        ObjectKey key = ObjectKey.of("micro/imports/0193b7e2-5f0c-7a41-9d3e-2b8c4f6a1e07");
        byte[] content = "week,count\n1,3\n".getBytes(StandardCharsets.US_ASCII);
        store.put(key, new ByteArrayInputStream(content), content.length, "text/csv");

        assertThat(store.get(key)).contains(new StoredObject("text/csv", content));
        assertThat(store.delete(key)).isTrue();
        assertThat(store.exists(key)).isFalse();
    }

    /**
     * A put that fails after its file was staged: the store throws its fixed {@link FilesystemObjectStore#STORE_FAILED}
     * with the file system's exception as the cause, whose message names the staged file and the target, and a
     * suppressed exception that names the target again. Both paths are in the throwable (checked first, so the case
     * cannot pass with nothing to hide); a consumer logs the failure through the application's logging, and the
     * captured output holds the class names and the withheld-message token, but neither path, nor the key's distinct
     * segment, nor the private folder's name.
     */
    @Test
    void aStorageFailureIsLoggedWithoutAnyPathItsExceptionsName(CapturedOutput output) throws IOException {
        Path ownRoot = Files.createDirectory(ROOT.resolve("own-root-8c2f5a"));
        String segment = "logcase-4b7e1d93";
        ObjectKey key = ObjectKey.of("micro/imports/" + segment);
        FilesystemObjectStore.PublicationHook failing = new FilesystemObjectStore.PublicationHook() {
            @Override
            public void staged(Path stagedFile) throws IOException {
                Path target = ownRoot.resolve(FilesystemObjectStore.OBJECTS).resolve(key.value());
                FileSystemException failure =
                        new FileSystemException(stagedFile.toString(), target.toString(), "planted failure");
                failure.addSuppressed(new NoSuchFileException(target.toString()));
                throw failure;
            }
        };
        FilesystemObjectStore failingStore = new FilesystemObjectStore(ownRoot, failing);
        byte[] content = "week,count\n1,3\n".getBytes(StandardCharsets.US_ASCII);
        int start = output.getAll().length();

        UncheckedIOException failure = catchThrowableOfType(
                UncheckedIOException.class,
                () -> failingStore.put(key, new ByteArrayInputStream(content), content.length, "text/csv"));

        assertThat(failure).hasMessage(FilesystemObjectStore.STORE_FAILED);
        assertThat(failure.getCause())
                .as("the cause names the paths: there is something to hide")
                .isInstanceOf(FileSystemException.class)
                .hasMessageContaining(segment)
                .hasMessageContaining(ownRoot.getFileName().toString());
        assertThat(failure.getCause().getSuppressed()).hasSize(1);
        assertThat(failure.getCause().getSuppressed()[0].getMessage()).contains(segment);

        LOG.error("A consumer's storage failure (logging case of Amendment 19)", failure);

        String logged = output.getAll().substring(start);
        assertThat(logged)
                .as("the line was logged, through the redacting appender")
                .contains("A consumer's storage failure (logging case of Amendment 19)")
                .contains(UncheckedIOException.class.getName())
                .contains(FileSystemException.class.getName())
                .contains(NoSuchFileException.class.getName())
                .contains("[message withheld");
        assertThat(logged)
                .as("no path, no key segment, no private folder name")
                .doesNotContain(segment)
                .doesNotContain(ownRoot.getFileName().toString())
                .doesNotContain(ROOT.getFileName().toString())
                .doesNotContain("planted failure");
    }

    @AfterAll
    static void removeRoot() throws IOException {
        try (Stream<Path> paths = Files.walk(ROOT)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("labplatform-files-it-");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
