package gy.gov.moh.nphrl.labplatform.files;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One stored object as {@link ObjectStore#get} returns it (plan M2.12): its content type and the whole content, already
 * checked against its stored length and checksum. A get never returns part of an object.
 *
 * <p>The content is copied in and out, so no caller can change what another caller sees. {@link #toString()} names the
 * content type and the length only, never the content.
 *
 * @param contentType the media type given at put, for example {@code text/csv}; see {@link #requireValidContentType}
 * @param content the content
 */
public record StoredObject(String contentType, byte[] content) {

    /** The longest content type, in characters. */
    public static final int MAX_CONTENT_TYPE_LENGTH = 100;

    /**
     * A media type without parameters, in lower case: a type, a slash and a subtype, each starting with a letter or
     * digit, from {@code [a-z0-9.+-]}. For example {@code text/csv} or
     * {@code application/vnd.openxmlformats-officedocument.spreadsheetml.sheet}.
     */
    static final Pattern CONTENT_TYPE = Pattern.compile("[a-z0-9][a-z0-9.+-]*/[a-z0-9][a-z0-9.+-]*");

    /** The text of the refusal of a content type ({@link #requireValidContentType}). */
    public static final String INVALID_CONTENT_TYPE = "A content type must be a lower-case media type such as"
            + " text/csv, without parameters, of at most " + MAX_CONTENT_TYPE_LENGTH + " characters.";

    public StoredObject {
        requireValidContentType(contentType);
        Objects.requireNonNull(content, "content");
        if (content.length > ObjectStore.MAX_CONTENT_LENGTH) {
            throw new IllegalArgumentException(ObjectStore.TOO_LARGE);
        }
        content = content.clone();
    }

    /**
     * Refuses a content type that is not a lower-case media type without parameters, or is longer than
     * {@value #MAX_CONTENT_TYPE_LENGTH} characters ({@link IllegalArgumentException} with a fixed text). Every adapter
     * checks it at put, so every adapter accepts the same content types.
     *
     * @return the content type, unchanged
     */
    public static String requireValidContentType(String contentType) {
        Objects.requireNonNull(contentType, "contentType");
        if (contentType.length() > MAX_CONTENT_TYPE_LENGTH
                || !CONTENT_TYPE.matcher(contentType).matches()) {
            throw new IllegalArgumentException(INVALID_CONTENT_TYPE);
        }
        return contentType;
    }

    /** A copy of the content. */
    @Override
    public byte[] content() {
        return content.clone();
    }

    /** The content's length in bytes. */
    public int length() {
        return content.length;
    }

    /** A stream over the content (no copy is shared with another caller). */
    public InputStream openStream() {
        return new ByteArrayInputStream(content.clone());
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof StoredObject that
                && contentType.equals(that.contentType)
                && Arrays.equals(content, that.content);
    }

    @Override
    public int hashCode() {
        return 31 * contentType.hashCode() + Arrays.hashCode(content);
    }

    @Override
    public String toString() {
        return "StoredObject[contentType=" + contentType + ", length=" + content.length + "]";
    }
}
