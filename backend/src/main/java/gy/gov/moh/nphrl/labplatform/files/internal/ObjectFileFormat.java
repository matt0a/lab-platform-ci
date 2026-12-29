package gy.gov.moh.nphrl.labplatform.files.internal;

import gy.gov.moh.nphrl.labplatform.files.CorruptObjectException;
import gy.gov.moh.nphrl.labplatform.files.ObjectStore;
import gy.gov.moh.nphrl.labplatform.files.StoredObject;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.zip.CRC32C;

/**
 * The file format of one stored object (plan M2.13, "one atomic representation"): a fixed header of
 * {@value #HEADER_LENGTH} bytes followed by the content, in one file, so that content and checksum change together or
 * not at all.
 *
 * <p>The header, big-endian:
 *
 * <table>
 *   <caption>Header fields</caption>
 *   <tr><th>Offset</th><th>Bytes</th><th>Field</th></tr>
 *   <tr><td>0</td><td>8</td><td>format marker, the ASCII text {@code NPOBJECT}</td></tr>
 *   <tr><td>8</td><td>4</td><td>format version, {@value #VERSION}</td></tr>
 *   <tr><td>12</td><td>8</td><td>content length in bytes</td></tr>
 *   <tr><td>20</td><td>32</td><td>SHA-256 of the content</td></tr>
 *   <tr><td>52</td><td>2</td><td>length of the content type in bytes (1 to 100)</td></tr>
 *   <tr><td>54</td><td>100</td><td>content type, US-ASCII, padded with zero bytes</td></tr>
 *   <tr><td>154</td><td>2</td><td>reserved, zero</td></tr>
 *   <tr><td>156</td><td>4</td><td>CRC32C of bytes 0 to 155, so a damaged header (the content type included) is found
 *       too</td></tr>
 * </table>
 *
 * <p>A read checks, in this order: the file is at least as long as the header (else the length check fails); marker,
 * version and header check; the file is exactly header plus content length (the length check); the content's SHA-256
 * (the checksum). Every failure is a {@link CorruptObjectException} with a fixed text; nothing is returned in part.
 */
final class ObjectFileFormat {

    static final int VERSION = 1;

    static final int HEADER_LENGTH = 160;

    static final int CONTENT_LENGTH_AT = 12;

    static final int DIGEST_AT = 20;

    static final int DIGEST_LENGTH = 32;

    static final int CONTENT_TYPE_LENGTH_AT = 52;

    static final int CONTENT_TYPE_AT = 54;

    static final int RESERVED_AT = 154;

    static final int CHECK_AT = 156;

    private static final byte[] MARKER = "NPOBJECT".getBytes(StandardCharsets.US_ASCII);

    static final String NOT_THIS_FORMAT = "A stored object is not in this store's format.";

    static final String UNKNOWN_VERSION = "A stored object has a format version this store cannot read.";

    static final String HEADER_CHECK_FAILED = "A stored object's header fails its check.";

    static final String LENGTH_CHECK_FAILED = "A stored object fails its length check.";

    static final String CHECKSUM_FAILED = "A stored object fails its checksum.";

    private ObjectFileFormat() {}

    /** A new SHA-256 digest (every Java platform has one). */
    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /** The header for content of {@code length} bytes with this digest and content type, ready to write. */
    static ByteBuffer header(long length, byte[] sha256, String contentType) {
        if (length < 0 || length > ObjectStore.MAX_CONTENT_LENGTH) {
            throw new IllegalArgumentException(ObjectStore.TOO_LARGE);
        }
        if (sha256.length != DIGEST_LENGTH) {
            throw new IllegalArgumentException("A SHA-256 digest has 32 bytes.");
        }
        byte[] type = StoredObject.requireValidContentType(contentType).getBytes(StandardCharsets.US_ASCII);
        ByteBuffer header = ByteBuffer.allocate(HEADER_LENGTH);
        header.put(MARKER);
        header.putInt(VERSION);
        header.putLong(length);
        header.put(sha256);
        header.putShort((short) type.length);
        header.put(type);
        // The padding after the type and the reserved bytes stay zero (allocate zeroes the buffer).
        header.putInt(CHECK_AT, check(header.array()));
        return header.clear();
    }

    /** The fields of a header, checked. */
    record Header(long length, byte[] sha256, String contentType) {}

    /** Reads and checks a header of exactly {@value #HEADER_LENGTH} bytes. */
    static Header readHeader(byte[] header) {
        if (header.length != HEADER_LENGTH) {
            throw new CorruptObjectException(LENGTH_CHECK_FAILED);
        }
        ByteBuffer buffer = ByteBuffer.wrap(header);
        if (!Arrays.equals(header, 0, MARKER.length, MARKER, 0, MARKER.length)) {
            throw new CorruptObjectException(NOT_THIS_FORMAT);
        }
        if (buffer.getInt(MARKER.length) != VERSION) {
            throw new CorruptObjectException(UNKNOWN_VERSION);
        }
        if (buffer.getInt(CHECK_AT) != check(header)) {
            throw new CorruptObjectException(HEADER_CHECK_FAILED);
        }
        long length = buffer.getLong(CONTENT_LENGTH_AT);
        int typeLength = Short.toUnsignedInt(buffer.getShort(CONTENT_TYPE_LENGTH_AT));
        if (length < 0
                || length > ObjectStore.MAX_CONTENT_LENGTH
                || typeLength < 1
                || typeLength > StoredObject.MAX_CONTENT_TYPE_LENGTH
                || !zero(header, CONTENT_TYPE_AT + typeLength, CHECK_AT)) {
            throw new CorruptObjectException(NOT_THIS_FORMAT);
        }
        String contentType = new String(header, CONTENT_TYPE_AT, typeLength, StandardCharsets.US_ASCII);
        try {
            StoredObject.requireValidContentType(contentType);
        } catch (IllegalArgumentException e) {
            throw new CorruptObjectException(NOT_THIS_FORMAT);
        }
        return new Header(length, Arrays.copyOfRange(header, DIGEST_AT, DIGEST_AT + DIGEST_LENGTH), contentType);
    }

    /**
     * Reads one whole object from an opened file and checks it. Everything is read through this one channel, so a
     * concurrent replacement of the file (a new version moved over it) is never mixed in: on Linux the opened file stays
     * the version that was opened.
     */
    static StoredObject read(FileChannel channel) throws IOException {
        long size = channel.size();
        if (size < HEADER_LENGTH) {
            throw new CorruptObjectException(LENGTH_CHECK_FAILED);
        }
        byte[] headerBytes = new byte[HEADER_LENGTH];
        readFully(channel, ByteBuffer.wrap(headerBytes), 0);
        Header header = readHeader(headerBytes);
        if (size != HEADER_LENGTH + header.length()) {
            throw new CorruptObjectException(LENGTH_CHECK_FAILED);
        }
        byte[] content = new byte[Math.toIntExact(header.length())];
        readFully(channel, ByteBuffer.wrap(content), HEADER_LENGTH);
        if (!MessageDigest.isEqual(sha256().digest(content), header.sha256())) {
            throw new CorruptObjectException(CHECKSUM_FAILED);
        }
        return new StoredObject(header.contentType(), content);
    }

    /** Writes the whole buffer at {@code position}. */
    static void writeFully(FileChannel channel, ByteBuffer buffer, long position) throws IOException {
        long at = position;
        while (buffer.hasRemaining()) {
            at += channel.write(buffer, at);
        }
    }

    /** Fills the whole buffer from {@code position}; a file that ends first fails the length check. */
    private static void readFully(FileChannel channel, ByteBuffer buffer, long position) throws IOException {
        long at = position;
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer, at);
            if (read < 0) {
                throw new CorruptObjectException(LENGTH_CHECK_FAILED);
            }
            at += read;
        }
    }

    /** CRC32C of the header's bytes before the check field. */
    private static int check(byte[] header) {
        CRC32C crc = new CRC32C();
        crc.update(header, 0, CHECK_AT);
        return (int) crc.getValue();
    }

    private static boolean zero(byte[] bytes, int from, int to) {
        for (int i = from; i < to; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return true;
    }
}
