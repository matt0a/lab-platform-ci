package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.InputStream;
import java.time.Instant;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /api/v1/auth/login} (public): username and password in, access token out (plan §2.4, §2.5).
 *
 * <p>The body is read as a raw stream and validated by {@link LoginRequestReader}, not bound with
 * {@code @Valid @RequestBody}: Spring MVC logs the bound argument and every resolved binding or validation
 * exception at DEBUG, and those quote the submitted values. Invalid input gets 400 Problem Details with
 * {@code errors: [{field, message}]} and never echoes a value.
 */
@RestController
@ConditionalOnLocalIdentityMode
@RequestMapping("/api/v1/auth")
@Tag(name = "identity", description = "Sign-in and the signed-in user")
class AuthController {

    private final LoginRequestReader requestReader;
    private final LoginService loginService;

    AuthController(LoginRequestReader requestReader, LoginService loginService) {
        this.requestReader = requestReader;
        this.loginService = loginService;
    }

    @PostMapping("/login")
    @Operation(
            operationId = "login",
            summary = "Sign in",
            description = "Checks the username and password and returns an access token for the other endpoints."
                    + " Public: the only operation that needs no token.")
    // Opts out of the global bearerAuth requirement: documented as "security: []".
    @SecurityRequirements
    @ApiResponse(responseCode = "200", description = "Signed in")
    @ApiResponse(
            responseCode = "400",
            description = "Missing, empty or too long username or password, or a body that is not a JSON object",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "401",
            description = "Wrong username or password, or the user is disabled (never says which)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "429",
            description = "Too many failed sign-in attempts for this username; wait and try again",
            headers =
                    @Header(
                            name = "Retry-After",
                            description = "Seconds to wait before trying again",
                            schema = @Schema(type = "integer", minimum = "1")),
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "503",
            description = "Too many sign-ins are being checked at once; try again in a moment",
            headers =
                    @Header(
                            name = "Retry-After",
                            description = "Seconds to wait before trying again",
                            schema = @Schema(type = "integer", minimum = "1")),
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true,
            content =
                    @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = LoginRequest.class)))
    LoginResponse login(InputStream body) {
        LoginRequestReader.Credentials credentials = requestReader.read(body);
        LoginService.LoginResult result = loginService.login(credentials.username(), credentials.password());
        return new LoginResponse(
                result.token().value(),
                result.token().expiresAt(),
                new LoginResponse.User(result.username(), result.displayName()));
    }

    /**
     * Login form, as documented in the OpenAPI description (validated by {@link LoginRequestReader}).
     *
     * @param username 1-{@value LoginRequestReader#MAX_USERNAME_LENGTH} characters, case-insensitive
     * @param password 1-{@value LoginRequestReader#MAX_PASSWORD_LENGTH} characters. Longer passwords are refused
     *     with a field error; when checking, BCrypt compares only the first 72 bytes of the password.
     */
    @Schema(name = "LoginRequest", description = "Username and password")
    record LoginRequest(
            @Schema(
                    requiredMode = Schema.RequiredMode.REQUIRED,
                    minLength = 1,
                    maxLength = LoginRequestReader.MAX_USERNAME_LENGTH,
                    description = "Login name, case-insensitive")
            String username,

            @Schema(
                    requiredMode = Schema.RequiredMode.REQUIRED,
                    minLength = 1,
                    maxLength = LoginRequestReader.MAX_PASSWORD_LENGTH,
                    format = "password",
                    description = "Password")
            String password) {

        @Override
        public String toString() {
            return "LoginRequest[username=******, password=******]";
        }
    }

    /**
     * Successful login. {@link #toString()} masks the token and the username (Spring MVC logs the returned
     * value at DEBUG).
     *
     * @param accessToken HS256 JWT to send as {@code Authorization: Bearer ...}
     * @param expiresAt when the token stops being accepted (UTC)
     * @param user who signed in
     */
    @Schema(
            name = "LoginResponse",
            description = "Access token and the user who signed in",
            requiredProperties = {"accessToken", "expiresAt", "user"})
    record LoginResponse(String accessToken, Instant expiresAt, User user) {

        @Schema(
                name = "SignedInUser",
                description = "Who signed in",
                requiredProperties = {"username", "displayName"})
        record User(String username, String displayName) {

            @Override
            public String toString() {
                return "User[username=******, displayName=" + displayName + "]";
            }
        }

        @Override
        public String toString() {
            return "LoginResponse[accessToken=******, expiresAt=" + expiresAt + ", user=" + user + "]";
        }
    }
}
