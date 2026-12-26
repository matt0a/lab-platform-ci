package gy.gov.moh.nphrl.labplatform.identity;

import gy.gov.moh.nphrl.labplatform.shared.CanonicalJson;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.JsonNode;

/**
 * Idempotent creates (plan steps S1.8b, D26, and S1.13b): a create runs at most once per operation key, and a retry
 * gets the stored response. Lives in {@code identity} because keys belong to the signed-in user and a replay
 * re-checks that user's grants; every create module already depends on {@code identity}.
 *
 * <p>The {@code Idempotency-Key} is an operation key issued by the server ({@code POST /api/v1/operations}) to the
 * caller for one department and one {@link OperationKind}. Call {@link #create} from inside the create's
 * {@code @Transactional} service method; everything below happens in that one transaction.
 *
 * <p><b>Lock order</b> (every create, every kind): (1) the operation row ({@code SELECT ... FOR UPDATE}), (2) the
 * idempotency claim ({@code INSERT ... ON CONFLICT DO NOTHING} into {@code idempotency_record}), (3) the per-day
 * accession lock and any other domain locks, taken inside {@code create}. Abandon and acknowledge take only (1).
 *
 * <ol>
 *   <li>The caller's operation row with this key is locked. No such row: the endpoint's own 403 if the caller cannot
 *       create in the requested department ({@code department} throws), otherwise 404 if the key was issued to
 *       another user and 400 (a field error on {@code Idempotency-Key}) if it was never issued. The caller must hold
 *       the kind's create permission in the operation's department now, otherwise 404 (nothing about it is
 *       returned).
 *   <li>ABANDONED: 409 "This save was cancelled from another window, so nothing was saved", nothing written.
 *   <li>COMPLETED: the stored response is replayed: 404 if the caller no longer holds the request's permission in
 *       its department, 409 if this request differs (another body, path or department), otherwise its stored status
 *       and body.
 *   <li>ISSUED: the request's kind and {@code department} must be the operation's (400 otherwise; {@code department}
 *       resolves and checks the target department and throws the endpoint's own 403/404), the key is claimed,
 *       {@code create} runs, its result is stored as the response, and the operation becomes COMPLETED with a link
 *       to the stored response and the created record.
 * </ol>
 */
public interface IdempotentCreates {

    /** The request header. */
    String HEADER = "Idempotency-Key";

    /**
     * @param kind what the request creates; its permission is needed in the department to create, and again to replay
     * @param department resolves the target department after checking the permission there (throws otherwise)
     * @param create the domain create, run once after the key is claimed
     * @param responseType the type of the stored response, to read it back
     * @param resourceId the internal id of the record a response describes (linked from the operation)
     * @return the response: {@code 201} and the new body, or the stored status and body of the earlier request
     */
    <T> Created<T> create(
            Request request,
            OperationKind kind,
            Supplier<UUID> department,
            Supplier<T> create,
            Class<T> responseType,
            Function<T, UUID> resourceId);

    /**
     * The outcome of an idempotent create.
     *
     * @param status the HTTP status to answer with (201 for a new record; the stored one for a replay)
     * @param body the response body
     */
    record Created<T>(int status, T body) {

        /** Leaves out the body (it may contain identifiers). */
        @Override
        public String toString() {
            return "IdempotentCreates.Created[status=" + status + "]";
        }
    }

    /**
     * One create request as identified for idempotency.
     *
     * @param key the operation key sent by the client
     * @param fingerprint lowercase hex SHA-256 of method, path, department code and canonical JSON body
     */
    record Request(UUID key, String fingerprint) {

        private static final Pattern UUID_TEXT =
                Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

        public Request {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(fingerprint, "fingerprint");
        }

        /**
         * The request of a create endpoint.
         *
         * @param keyHeader the {@code Idempotency-Key} header as sent (may be null)
         * @param method e.g. {@code POST}
         * @param path the endpoint path, e.g. {@code /api/v1/samples}
         * @param body the request body as parsed; its {@code department} member is the department code
         * @throws ErrorResponseException 400 with a field error on {@code Idempotency-Key} if it is missing or not a
         *     UUID (the value is never echoed)
         */
        public static Request of(String keyHeader, String method, String path, JsonNode body) {
            if (keyHeader == null || keyHeader.isBlank()) {
                throw Problems.invalid(
                        HEADER,
                        "is required: ask for a key with POST /api/v1/operations before each new save and"
                                + " send the same key when retrying it");
            }
            if (!UUID_TEXT.matcher(keyHeader).matches()) {
                throw Problems.invalid(HEADER, "must be a UUID");
            }
            String department =
                    body.path("department").isString() ? body.path("department").asString() : "";
            String fingerprint =
                    CanonicalJson.sha256(method + "\n" + path + "\n" + department + "\n" + CanonicalJson.write(body));
            return new Request(UUID.fromString(keyHeader), fingerprint);
        }

        /** Leaves out the key (it is the client's handle on its operation). */
        @Override
        public String toString() {
            return "IdempotentCreates.Request[key=******]";
        }
    }
}
