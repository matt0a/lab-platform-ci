package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.InputStream;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /api/v1/auth/local/sign-in} (public; {@code local} mode only): username and password in, a session out
 * (main-application plan M3.11, section 5a (c)). The answer sets the session cookie ({@link SessionCookies#session}) and
 * carries the session as {@code GET /api/v1/session} shows it, so the tab adopts the binding of the sign-in it made
 * itself (section 5a (h)). The body is read as the legacy login reads it ({@link LoginRequestReader}: never bound, never
 * echoed). A session cookie the browser still carries is ended as {@code REPLACED} by the new lifetime.
 *
 * <p>What the answer carries: on success, status 200, the JSON body and exactly two {@code Set-Cookie}s: the session
 * cookie, and the CSRF cookie with a new token ({@link SessionCookies#csrf}; step M3.12k), made only after the session
 * exists, so a token known before the sign-in is refused on the first write after it. On any refusal, the problem of the
 * legacy login and no {@code Set-Cookie}: a refused sign-in changes no CSRF cookie (Amendment 23 (d)). The sign-in itself
 * needs the CSRF token, also without a session cookie ({@link SessionCsrfRule}): without it, the chain answers 403 before
 * this class. A body that is not {@code application/json} is refused 415 by Spring MVC before it is read, with a valid
 * token too: a cross-site form can send {@code text/plain} or a form encoding without a preflight (privacy review of unit
 * M3-U4a, round 1, finding 2).
 */
@RestController
@ConditionalOnLocalIdentityMode
@RequestMapping("/api/v1/auth/local")
@Tag(name = "identity", description = "Sign-in and the signed-in user")
class LocalSignInController {

    private final LoginRequestReader requestReader;
    private final LocalSignInService signIns;
    private final SessionClock clock;
    private final AppCsrfTokenRepository csrfTokens;

    LocalSignInController(
            LoginRequestReader requestReader,
            LocalSignInService signIns,
            SessionClock clock,
            AppCsrfTokenRepository csrfTokens) {
        this.requestReader = requestReader;
        this.signIns = signIns;
        this.clock = clock;
        this.csrfTokens = csrfTokens;
    }

    @PostMapping(value = "/sign-in", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(
            operationId = "signInLocal",
            summary = "Sign in with a username and password",
            parameters =
                    @Parameter(
                            name = SessionCookies.CSRF_HEADER,
                            in = ParameterIn.HEADER,
                            required = true,
                            description = "The forgery-protection token: the value of the readable CSRF cookie"
                                    + " (GET /api/v1/auth/csrf sets it when the browser has none)",
                            schema = @Schema(type = "string")),
            description = "Checks the username and password and starts a session: the answer sets the session cookie"
                    + " (HttpOnly) and a new value of the readable CSRF cookie, which every later write must send in the"
                    + " X-XSRF-TOKEN header, and returns the session's binding and deadlines. A session cookie the"
                    + " browser still carries is replaced. Public; available in local identity mode only.")
    @SecurityRequirements
    @ApiResponse(responseCode = "200", description = "Signed in; the session cookie and a new CSRF cookie are set")
    @ApiResponse(
            responseCode = "400",
            description = "Missing, empty or too long username or password, or a body that is not a JSON object",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "401",
            description = "Wrong username or password, or the user is disabled (never says which)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "The forgery-protection token is missing or wrong; nothing was checked and no cookie is set",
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
                            schema = @Schema(implementation = AuthController.LoginRequest.class)))
    ResponseEntity<SessionResponse> signIn(InputStream body) {
        LoginRequestReader.Credentials credentials = requestReader.read(body);
        // The cookie the browser still carries, ended as REPLACED by the new lifetime. Read through CurrentRequest: a
        // controller may take only WebArchitectureTest's listed parameter forms (no HttpServletRequest).
        LocalSignInService.SignedIn signedIn =
                signIns.signIn(credentials.username(), credentials.password(), CurrentRequest.sessionToken());
        // The session exists: only now is the forgery-protection token renewed.
        String renewed = csrfTokens.newTokenValue(CurrentRequest.get().orElseThrow());
        // The cookies travel as headers of the declared answer, not written to the servlet response, so the handler
        // writes nothing itself (stage 4's rule 2: an HttpServletResponse parameter counts as a streamed answer).
        return ResponseEntity.ok()
                .header(
                        HttpHeaders.SET_COOKIE,
                        SessionCookies.session(signedIn.session().token()).toString(),
                        SessionCookies.csrf(renewed).toString())
                .body(new SessionResponse(
                        signedIn.session().binding(),
                        signedIn.session().idleDeadline(),
                        signedIn.session().absoluteDeadline(),
                        clock.now(),
                        new SessionResponse.User(signedIn.username(), signedIn.displayName())));
    }
}
