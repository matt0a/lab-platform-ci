package gy.gov.moh.nphrl.labplatform.identity;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Objects;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * An answer whose patient-level read has been audited (main-application plan, section 5d, part (c); step M4.5a). Only
 * {@link ReadAudit} makes one, and only after the audit row for that very body has committed: the constructor is
 * package-private. A handler declared to return {@code Audited<…>} therefore cannot answer an unaudited body; a path
 * without an audit can only return {@code null} (no body) or throw.
 *
 * <ul>
 *   <li><b>Written as its body.</b> {@link #body()} carries {@code @JsonValue}, so Jackson writes the body as if it had
 *       been returned directly; springdoc unwraps it like {@code ResponseEntity} ({@code identity.internal
 *       .AuditedOpenApi}), so the API description does not change either.
 *   <li><b>Good for its own request only.</b> The constructor records the current request's attributes;
 *       {@link #body()}, which Jackson calls before it writes any token, throws {@link IllegalStateException} under
 *       any other request (or none), so an {@code Audited} kept from an earlier request is never written.
 *   <li><b>Never logged with its body.</b> {@link #toString()} is a fixed text. {@code equals} and {@code hashCode} are
 *       {@link Object}'s. It is not {@code Serializable} and has no public creator, so nothing reads one from JSON.
 * </ul>
 *
 * @param <T> the body's type; the first type parameter, which springdoc unwraps
 */
public final class Audited<T> {

    /** The fixed {@link #toString()}: a log line that prints an {@code Audited} prints no body. */
    public static final String TEXT = "Audited[body not shown]";

    private final T body;
    private final RequestAttributes request;

    /**
     * Made only by {@link ReadAudit}, after the body's audit row has committed.
     *
     * @throws IllegalStateException if no request is being answered on this thread
     */
    Audited(T body) {
        this.body = Objects.requireNonNull(body, "body");
        this.request = RequestContextHolder.currentRequestAttributes();
    }

    /**
     * The audited body, written by Jackson in its place.
     *
     * @throws IllegalStateException under a request other than the one it was audited in, or under none
     */
    @JsonValue
    public T body() {
        if (RequestContextHolder.getRequestAttributes() != request) {
            throw new IllegalStateException("An audited answer is written only in the request it was audited in.");
        }
        return body;
    }

    @Override
    public String toString() {
        return TEXT;
    }
}
