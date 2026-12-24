package gy.gov.moh.nphrl.labplatform.shared;

/**
 * Names shared by every controller's OpenAPI annotations (plan step S1.11). The components they point to are
 * defined once in {@code shared.internal.OpenApiConfiguration}.
 *
 * <p>Conventions for every endpoint (the generated TypeScript client depends on them):
 *
 * <ul>
 *   <li>an explicit, stable {@code @Operation(operationId = "...")}: a verb plus the resource in camelCase
 *       ({@code login}, {@code getMe}, later e.g. {@code listResults}, {@code getResult}, {@code createSample}).
 *       Renaming one is a breaking change for the frontend;
 *   <li>every operation needs a bearer token ({@link #BEARER_AUTH}, applied globally) unless it opts out with an
 *       empty {@code @SecurityRequirements}; a 401 response is added automatically to every operation that needs
 *       a token;
 *   <li>every error response is {@link #PROBLEM_JSON}: {@link #PROBLEM} in general, {@link #VALIDATION_PROBLEM}
 *       for 400s with field errors.
 * </ul>
 */
public final class ApiDocs {

    /** Name of the HTTP bearer (JWT) security scheme. */
    public static final String BEARER_AUTH = "bearerAuth";

    /** RFC 9457 media type of every error response. */
    public static final String PROBLEM_JSON = "application/problem+json";

    /** Schema name of an RFC 9457 Problem Details body. */
    public static final String PROBLEM_SCHEMA = "Problem";

    /** Schema name of a 400 Problem Details body with the {@code errors: [{field, message}]} extension. */
    public static final String VALIDATION_PROBLEM_SCHEMA = "ValidationProblem";

    /** Schema name of one entry of {@code errors}. */
    public static final String PROBLEM_FIELD_ERROR_SCHEMA = "ProblemFieldError";

    /** {@code $ref} to {@link #PROBLEM_SCHEMA}, for {@code @Schema(ref = ...)}. */
    public static final String PROBLEM = "#/components/schemas/" + PROBLEM_SCHEMA;

    /** {@code $ref} to {@link #VALIDATION_PROBLEM_SCHEMA}, for {@code @Schema(ref = ...)}. */
    public static final String VALIDATION_PROBLEM = "#/components/schemas/" + VALIDATION_PROBLEM_SCHEMA;

    /** Description of the 503 {@code record-busy} answer of sample registration and result entry (plan S2.13). */
    public static final String RECORD_BUSY = "The record is busy (problem type /problems/record-busy): a database lock"
            + " wait timed out and this request was rolled back. It does not prove that nothing was saved: an earlier"
            + " request with the same key may have committed. Check the save (GET /api/v1/operations/{key}) or retry"
            + " it with the same key";

    private ApiDocs() {}
}
