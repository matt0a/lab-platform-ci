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
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/**
 * The contract every {@link ObjectStore} adapter passes (plan M2.13): put then get returns the same bytes; an overwrite
 * replaces the whole object; delete; a missing key; a corrupted content byte fails its checksum; a truncated object
 * fails its length check; and the port's refusals (content shorter or longer than stated, a length outside the
 * limits, an invalid content type), each of which stores nothing. Every adapter lives in {@code files.internal}
 * ({@code PortabilityArchitectureTest}), so this contract lives there too; an adapter's test extends it and says how to
 * damage a stored object in its own storage.
 */
abstract class ObjectStoreContract {

    /** Keys as a consumer builds them: department code, module, an invented UUIDv7. */
    static final ObjectKey KEY = ObjectKey.of("micro/imports/0193b7e2-5f0c-7a41-9d3e-2b8c4f6a1e07");

    static final ObjectKey OTHER_KEY = ObjectKey.of("serology/imports/0193b7e2-6a10-7c22-8e4f-3a9d5b7c2f18");

    /** The adapter under test, over empty storage at the start of every test. */
    abstract ObjectStore store();

    /** Changes one byte of the stored content of {@code key} in the adapter's storage, leaving its checksum as it was. */
    abstract void corruptOneContentByte(ObjectKey key) throws IOException;

    /** Removes the last byte of the stored representation of {@code key} in the adapter's storage. */
    abstract void truncate(ObjectKey key) throws IOException;

    /** Synthetic content: {@code length} bytes from a fixed seed. */
    static byte[] content(int length, long seed) {
        byte[] content = new byte[length];
        new Random(seed).nextBytes(content);
        return content;
    }

    static void put(ObjectStore store, ObjectKey key, byte[] content, String contentType) {
        store.put(key, new ByteArrayInputStream(content), content.length, contentType);
    }

    @Test
    void putThenGetReturnsTheSameBytes() {
        // Larger than one copy buffer, so the content is written in several pieces.
        byte[] content = content(300_000, 1);
        put(store(), KEY, content, "text/csv");

        assertThat(store().exists(KEY)).isTrue();
        StoredObject stored = store().get(KEY).orElseThrow();
        assertThat(stored.content()).isEqualTo(content);
        assertThat(stored.contentType()).isEqualTo("text/csv");
        assertThat(stored.length()).isEqualTo(300_000);
    }

    @Test
    void anEmptyObjectIsStoredAndRead() {
        put(store(), KEY, new byte[0], "application/octet-stream");

        assertThat(store().exists(KEY)).isTrue();
        assertThat(store().get(KEY)).contains(new StoredObject("application/octet-stream", new byte[0]));
    }

    @Test
    void anOverwriteReplacesTheWholeObject() {
        put(store(), KEY, content(200_000, 2), "text/csv");
        byte[] shorter = content(1_000, 3);
        put(store(), KEY, shorter, "application/pdf");

        assertThat(store().get(KEY)).contains(new StoredObject("application/pdf", shorter));
    }

    @Test
    void deleteRemovesTheObjectAndOnlyThatObject() {
        put(store(), KEY, content(10, 4), "text/csv");
        put(store(), OTHER_KEY, content(10, 5), "text/csv");

        assertThat(store().delete(KEY)).isTrue();
        assertThat(store().exists(KEY)).isFalse();
        assertThat(store().get(KEY)).isEmpty();
        assertThat(store().delete(KEY)).as("a second delete finds nothing").isFalse();
        assertThat(store().get(OTHER_KEY)).contains(new StoredObject("text/csv", content(10, 5)));
    }

    @Test
    void aMissingKeyIsAbsent() {
        assertThat(store().get(KEY)).isEmpty();
        assertThat(store().exists(KEY)).isFalse();
        assertThat(store().delete(KEY)).isFalse();
    }

    @Test
    void aCorruptedContentByteFailsItsChecksum() throws IOException {
        put(store(), KEY, content(5_000, 6), "text/csv");
        corruptOneContentByte(KEY);

        assertThatThrownBy(() -> store().get(KEY))
                .isInstanceOf(CorruptObjectException.class)
                .message()
                .doesNotContain(KEY.value());
    }

    @Test
    void aTruncatedObjectFailsItsLengthCheck() throws IOException {
        put(store(), KEY, content(5_000, 7), "text/csv");
        truncate(KEY);

        assertThatThrownBy(() -> store().get(KEY))
                .isInstanceOf(CorruptObjectException.class)
                .message()
                .doesNotContain(KEY.value());
    }

    @Test
    void contentShorterThanItsStatedLengthIsRefusedAndStoresNothing() {
        byte[] previous = content(100, 8);
        put(store(), KEY, previous, "text/csv");

        assertThatThrownBy(() -> store().put(KEY, new ByteArrayInputStream(content(10, 9)), 11, "text/csv"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ObjectStore.CONTENT_SHORTER);
        assertThatThrownBy(() -> store().put(OTHER_KEY, new ByteArrayInputStream(new byte[0]), 1, "text/csv"))
                .hasMessage(ObjectStore.CONTENT_SHORTER);

        assertThat(store().get(KEY)).as("the previous version stays").contains(new StoredObject("text/csv", previous));
        assertThat(store().exists(OTHER_KEY)).as("an absent key stays absent").isFalse();
    }

    @Test
    void contentLongerThanItsStatedLengthIsRefusedAndStoresNothing() {
        byte[] previous = content(100, 10);
        put(store(), KEY, previous, "text/csv");

        assertThatThrownBy(() -> store().put(KEY, new ByteArrayInputStream(content(11, 11)), 10, "text/csv"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ObjectStore.CONTENT_LONGER);
        assertThatThrownBy(() -> store().put(OTHER_KEY, new ByteArrayInputStream(new byte[1]), 0, "text/csv"))
                .hasMessage(ObjectStore.CONTENT_LONGER);

        assertThat(store().get(KEY)).contains(new StoredObject("text/csv", previous));
        assertThat(store().exists(OTHER_KEY)).isFalse();
    }

    @Test
    void aLengthOutsideTheLimitsIsRefusedBeforeTheContentIsRead() {
        for (long length : new long[] {-1, ObjectStore.MAX_CONTENT_LENGTH + 1, Long.MAX_VALUE}) {
            assertThatThrownBy(() -> store().put(KEY, new UnreadableStream(), length, "text/csv"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(ObjectStore.TOO_LARGE);
        }
        assertThat(store().exists(KEY)).isFalse();
    }

    @Test
    void anInvalidContentTypeIsRefusedAndStoresNothing() {
        assertThatThrownBy(() -> store().put(KEY, new UnreadableStream(), 1, "Text/CSV"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(StoredObject.INVALID_CONTENT_TYPE);
        assertThat(store().exists(KEY)).isFalse();
    }

    @Test
    void theCallersStreamIsNotClosed() {
        AtomicBoolean closed = new AtomicBoolean();
        InputStream stream = new ByteArrayInputStream(content(10, 12)) {
            @Override
            public void close() {
                closed.set(true);
            }
        };
        store().put(KEY, stream, 10, "text/csv");

        assertThat(closed).isFalse();
    }

    /** A stream that must never be read: the put is refused before it reads anything. */
    static final class UnreadableStream extends InputStream {

        @Override
        public int read() {
            throw new AssertionError("the content was read although the put was refused");
        }
    }
}
