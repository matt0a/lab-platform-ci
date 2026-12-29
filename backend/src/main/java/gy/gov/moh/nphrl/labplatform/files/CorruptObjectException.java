package gy.gov.moh.nphrl.labplatform.files;

/**
 * A stored object failed its checks on get (plan M2.12, M2.13): its stored length or its checksum does not match its
 * content, or it is not in the adapter's format. The object is never returned in part. The message is fixed text: it
 * names neither the key nor any content.
 */
public class CorruptObjectException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public CorruptObjectException(String message) {
        super(message);
    }
}
