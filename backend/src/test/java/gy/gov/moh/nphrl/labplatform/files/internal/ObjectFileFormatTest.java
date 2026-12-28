package gy.gov.moh.nphrl.labplatform.files.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.files.CorruptObjectException;
import gy.gov.moh.nphrl.labplatform.files.ObjectKey;
import gy.gov.moh.nphrl.labplatform.files.ObjectStore;
import gy.gov.moh.nphrl.labplatform.files.StoredObject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.stream.Stream;
import java.util.zip.CRC32C;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The stored format, version 1, against an independently made fixture (Amendment 19, review finding 5): the whole file
 * for a small known content and content type, computed by {@code files/object-file-v1/make_fixture.py} (a Python script
 * that implements the amendment's layout table by itself and is not run by the build). The reader reads it to the
 * expected object; the writer, alone and through the store, produces exactly its bytes. Then headers whose CRC32C is
 * valid but one field is not: each is refused with its documented text, so every field check is exercised past the
 * header check.
 *
 * <p>The test's own helpers (SHA-256, CRC32C) come from the JDK, not from {@link ObjectFileFormat}.
 */
class ObjectFileFormatTest {

    static final String FIXTURE = "/files/object-file-v1/text-csv.v1.hex";

    static final byte[] CONTENT = "week,count\n1,3\n".getBytes(StandardCharsets.US_ASCII);

    static final String CONTENT_TYPE = "text/csv";

    @TempDir
    Path base;

    /** The fixture's bytes (the hex file, whitespace ignored). */
    static byte[] fixture() throws IOException {
        try (InputStream in = ObjectFileFormatTest.class.getResourceAsStream(FIXTURE)) {
            assertThat(in).as("the fixture %s on the test class path", FIXTURE).isNotNull();
            String hex = new String(in.readAllBytes(), StandardCharsets.US_ASCII).replaceAll("\\s", "");
            return HexFormat.of().parseHex(hex);
        }
    }

    @Test
    void theFixtureIsTheAmendmentsLayoutForItsContent() throws IOException {
        byte[] fixture = fixture();
        ByteBuffer buffer = ByteBuffer.wrap(fixture);

        assertThat(fixture).hasSize(160 + CONTENT.length);
        assertThat(new String(fixture, 0, 8, StandardCharsets.US_ASCII)).isEqualTo("NPOBJECT");
        assertThat(buffer.getInt(8)).isEqualTo(1);
        assertThat(buffer.getLong(12)).isEqualTo(CONTENT.length);
        assertThat(Arrays.copyOfRange(fixture, 20, 52)).isEqualTo(sha256(CONTENT));
        assertThat(buffer.getShort(52)).isEqualTo((short) CONTENT_TYPE.length());
        assertThat(new String(fixture, 54, CONTENT_TYPE.length(), StandardCharsets.US_ASCII))
                .isEqualTo(CONTENT_TYPE);
        assertThat(Arrays.copyOfRange(fixture, 54 + CONTENT_TYPE.length(), 156)).containsOnly(0);
        assertThat(buffer.getInt(156)).isEqualTo(crc32c(fixture));
        assertThat(Arrays.copyOfRange(fixture, 160, fixture.length)).isEqualTo(CONTENT);
    }

    @Test
    void theReaderReadsTheIndependentFixture() throws IOException {
        Path file = Files.write(base.resolve("fixture.object"), fixture());

        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            assertThat(ObjectFileFormat.read(channel)).isEqualTo(new StoredObject(CONTENT_TYPE, CONTENT));
        }
    }

    @Test
    void theWriterProducesExactlyTheFixturesBytes() throws IOException {
        ByteBuffer header = ObjectFileFormat.header(CONTENT.length, sha256(CONTENT), CONTENT_TYPE);
        byte[] written = new byte[header.remaining() + CONTENT.length];
        header.get(written, 0, ObjectFileFormat.HEADER_LENGTH);
        System.arraycopy(CONTENT, 0, written, ObjectFileFormat.HEADER_LENGTH, CONTENT.length);

        assertThat(HexFormat.of().formatHex(written)).isEqualTo(HexFormat.of().formatHex(fixture()));
    }

    @Test
    void theStoreWritesExactlyTheFixtureAndReadsAFileHoldingIt() throws IOException {
        Path root = Files.createDirectory(base.resolve("root"));
        FilesystemObjectStore store = new FilesystemObjectStore(
                root,
                FilesystemObjectStore.PublicationHook.NONE,
                folder -> {},
                false,
                FilesystemObjectStore.CleanupHook.NONE);
        ObjectKey written = ObjectKey.of("micro/imports/0193b7e2-5f0c-7a41-9d3e-2b8c4f6a1e07");
        store.put(written, new ByteArrayInputStream(CONTENT), CONTENT.length, CONTENT_TYPE);

        assertThat(Files.readAllBytes(store.objectsFolder().resolve(written.value())))
                .isEqualTo(fixture());

        Path placed = store.objectsFolder().resolve("serology").resolve("fixture");
        Files.createDirectories(placed.getParent());
        Files.write(placed, fixture());
        assertThat(store.get(ObjectKey.of("serology/fixture"))).contains(new StoredObject(CONTENT_TYPE, CONTENT));
    }

    /**
     * The writer refuses what it must never write (pre-gate 2: removing its own length check was caught by no test).
     */
    @Test
    void theWriterRefusesALengthOutsideTheLimitsAWrongDigestAndAnInvalidContentType() {
        byte[] digest = sha256(CONTENT);
        assertThatThrownBy(() -> ObjectFileFormat.header(-1, digest, CONTENT_TYPE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ObjectStore.TOO_LARGE);
        assertThatThrownBy(() -> ObjectFileFormat.header(ObjectStore.MAX_CONTENT_LENGTH + 1, digest, CONTENT_TYPE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ObjectStore.TOO_LARGE);
        assertThatThrownBy(() -> ObjectFileFormat.header(CONTENT.length, Arrays.copyOf(digest, 31), CONTENT_TYPE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ObjectFileFormat.header(CONTENT.length, digest, "Text/CSV"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(StoredObject.INVALID_CONTENT_TYPE);
        assertThat(ObjectFileFormat.header(ObjectStore.MAX_CONTENT_LENGTH, digest, CONTENT_TYPE)
                        .remaining())
                .isEqualTo(ObjectFileFormat.HEADER_LENGTH);
    }

    /** Changes one field of a header (the buffer is big-endian, over the whole file). */
    interface FieldChange {
        void apply(ByteBuffer file);
    }

    static Stream<Arguments> headersWithAValidCrcAndAnInvalidField() {
        return Stream.of(
                Arguments.of(
                        "content length negative",
                        (FieldChange) file -> file.putLong(12, -1L),
                        ObjectFileFormat.NOT_THIS_FORMAT),
                Arguments.of(
                        "content length above the limit",
                        (FieldChange) file -> file.putLong(12, ObjectStore.MAX_CONTENT_LENGTH + 1),
                        ObjectFileFormat.NOT_THIS_FORMAT),
                Arguments.of(
                        "content-type length 0 (content-type area zeroed, so the padding is valid)",
                        (FieldChange) file -> {
                            file.putShort(52, (short) 0);
                            // Without this, text/csv left at offset 54 would be refused as non-zero padding first.
                            for (int i = 54; i < 154; i++) {
                                file.put(i, (byte) 0);
                            }
                        },
                        ObjectFileFormat.NOT_THIS_FORMAT),
                Arguments.of(
                        "content-type length 101",
                        (FieldChange) file -> file.putShort(52, (short) 101),
                        ObjectFileFormat.NOT_THIS_FORMAT),
                Arguments.of(
                        "content-type length 65535",
                        (FieldChange) file -> file.putShort(52, (short) 0xFFFF),
                        ObjectFileFormat.NOT_THIS_FORMAT),
                Arguments.of(
                        "a content type that fails the rule",
                        (FieldChange) file -> file.put(54, (byte) 'T'),
                        ObjectFileFormat.NOT_THIS_FORMAT),
                Arguments.of(
                        "non-zero padding after the content type",
                        (FieldChange) file -> file.put(54 + CONTENT_TYPE.length(), (byte) 1),
                        ObjectFileFormat.NOT_THIS_FORMAT),
                Arguments.of(
                        "non-zero reserved bytes",
                        (FieldChange) file -> file.put(155, (byte) 1),
                        ObjectFileFormat.NOT_THIS_FORMAT),
                Arguments.of(
                        "an unknown version",
                        (FieldChange) file -> file.putInt(8, 2),
                        ObjectFileFormat.UNKNOWN_VERSION),
                Arguments.of(
                        "a wrong marker",
                        (FieldChange) file -> file.put(0, (byte) 'X'),
                        ObjectFileFormat.NOT_THIS_FORMAT));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("headersWithAValidCrcAndAnInvalidField")
    void aHeaderWithAValidCrcAndAnInvalidFieldIsRefusedWithItsText(String name, FieldChange change, String text)
            throws IOException {
        byte[] file = fixture();
        change.apply(ByteBuffer.wrap(file));
        ByteBuffer.wrap(file).putInt(156, crc32c(file));

        assertThatThrownBy(() -> ObjectFileFormat.readHeader(Arrays.copyOf(file, ObjectFileFormat.HEADER_LENGTH)))
                .as(name)
                .isInstanceOf(CorruptObjectException.class)
                .hasMessage(text);
        Path stored = Files.write(base.resolve("changed.object"), file);
        try (FileChannel channel = FileChannel.open(stored, StandardOpenOption.READ)) {
            assertThatThrownBy(() -> ObjectFileFormat.read(channel))
                    .as(name + ", through a whole file")
                    .isInstanceOf(CorruptObjectException.class)
                    .hasMessage(text);
        }
    }

    /** The CRC32C (JDK) of bytes 0 to 155. */
    static int crc32c(byte[] file) {
        CRC32C crc = new CRC32C();
        crc.update(file, 0, 156);
        return (int) crc.getValue();
    }

    static byte[] sha256(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
