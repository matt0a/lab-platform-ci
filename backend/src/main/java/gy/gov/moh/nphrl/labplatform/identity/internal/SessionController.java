package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.SessionEndReason;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.AdmittedSession;
import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Locale;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The session over HTTP (main-application plan M3.11b, section 5a (c) and (h)), in both identity modes:
 *
 * <ul>
 *   <li>{@code GET /api/v1/session}: the cookie's live session (binding, deadlines, server time, user). Exempt from
 *       the tab binding (M3.12). A request without an admitted session (a token of compatibility C1) answers the 401
 *       {@code session-ended}.
 *   <li>{@code POST /api/v1/auth/logout}: the first phase of sign-out. {@link SessionService#end} ends the lifetime
 *       ({@code SIGNED_OUT}) in the database only and the answer is {@code {providerLogoutUrl}}, always null until
 *       M3.18, <b>with no {@code Set-Cookie} at all</b>: no cookie is set or deleted, and the CSRF token is not renewed,
 *       so a late sign-out answer cannot touch a newer session's cookies.
 *   <li>{@code GET /api/v1/auth/mode} (public): the identity mode, and {@code providerLogoutOrigin}, null until M3.18.
 * </ul>
 *
 * <p>A refused request throws {@link SessionEndedException}, which the security filter's exception translation hands
 * to the entry point (the fixed {@code session-ended} body of {@link SessionProblems}); this class builds no problem
 * itself (stage 4's rule 5: no new problem maker). The session's two operations carry the {@code sessionCookie}
 * security scheme (Errata G2); the mode is public. Nothing is logged. No method takes an {@code HttpServletRequest}
 * ({@code WebArchitectureTest}): what the repository admitted is read through {@link CurrentRequest}.
 */
@RestController
@Tag(name = "identity", description = "Sign-in and the signed-in user")
class SessionController {

    private final SessionService sessions;
    private final SessionClock clock;
    private final AppUserRepository users;
    private final IdentityProperties identity;

    SessionController(
            SessionService sessions, SessionClock clock, AppUserRepository users, IdentityProperties identity) {
        this.sessions = sessions;
        this.clock = clock;
        this.users = users;
        this.identity = identity;
    }

    @GetMapping(SecurityConfiguration.SESSION_PATH)
    @Operation(
            operationId = "getSession",
            summary = "Current session",
            description = "The browser's live session: its tab binding, its idle and absolute deadlines, the server's"
                    + " time and the user. Needs the session cookie.")
    @SecurityRequirement(name = ApiDocs.SESSION_COOKIE)
    @ApiResponse(responseCode = "200", description = "The live session")
    @ApiResponse(
            responseCode = "401",
            description = "No live session (problem type /problems/session-ended)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    SessionResponse session() {
        AdmittedSession admitted = admitted();
        AppUser user = users.findById(admitted.userId()).orElseThrow(SessionEndedException::new);
        return new SessionResponse(
                admitted.binding(),
                admitted.idleDeadline(),
                admitted.absoluteDeadline(),
                clock.now(),
                new SessionResponse.User(user.getUsername(), user.getDisplayName()));
    }

    @PostMapping(SecurityConfiguration.LOGOUT_PATH)
    @Operation(
            operationId = "signOut",
            summary = "Sign out",
            parameters =
                    @Parameter(
                            name = SessionCookies.CSRF_HEADER,
                            in = ParameterIn.HEADER,
                            required = true,
                            description = "The forgery-protection token: the value of the readable CSRF cookie"
                                    + " (GET /api/v1/auth/csrf sets it when the browser has none)",
                            schema = @Schema(type = "string")),
            description = "Ends the session in the database. The answer sets and deletes no cookie: the old session"
                    + " cookie is simply no longer accepted, and the CSRF token stays as it is. providerLogoutUrl is where the browser may go next to end"
                    + " the identity provider's session; null when there is none.")
    @SecurityRequirement(name = ApiDocs.SESSION_COOKIE)
    @ApiResponse(responseCode = "200", description = "Signed out")
    @ApiResponse(
            responseCode = "401",
            description = "No live session (problem type /problems/session-ended)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "The forgery-protection token is missing or wrong; the session is not ended",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    LogoutResponse signOut() {
        AdmittedSession admitted = admitted();
        sessions.end(admitted.sessionId(), SessionEndReason.SIGNED_OUT, clock.now());
        return new LogoutResponse(null);
    }

    @GetMapping(SecurityConfiguration.MODE_PATH)
    @Operation(
            operationId = "getAuthMode",
            summary = "How users sign in",
            description = "The identity mode (local or oidc) and the origin of the provider's sign-out page, if any."
                    + " Public.")
    @SecurityRequirements
    @ApiResponse(responseCode = "200", description = "The identity mode")
    ModeResponse mode() {
        return new ModeResponse(identity.mode().strip().toLowerCase(Locale.ROOT), null);
    }

    /** The session the repository admitted for this request; otherwise the 401 {@code session-ended}. */
    private static AdmittedSession admitted() {
        return CurrentRequest.admittedSession().orElseThrow(SessionEndedException::new);
    }

    /**
     * The sign-out's answer.
     *
     * @param providerLogoutUrl where the browser may go to end the provider's session; null in local mode and with
     *     {@code logout-style=none} (always null until M3.18)
     */
    @Schema(name = "SignOutResponse", description = "The sign-out's answer", requiredProperties = "providerLogoutUrl")
    record LogoutResponse(
            @Schema(
                    types = {"string", "null"},
                    format = "uri")
            String providerLogoutUrl) {}

    /**
     * How users sign in.
     *
     * @param mode {@code local} or {@code oidc}
     * @param providerLogoutOrigin the only origin the browser may navigate to after sign-out; null when there is none
     *     (always null until M3.18)
     */
    @Schema(
            name = "AuthMode",
            description = "The identity mode",
            requiredProperties = {"mode", "providerLogoutOrigin"})
    record ModeResponse(
            @Schema(allowableValues = {"local", "oidc"}) String mode,
            @Schema(types = {"string", "null"}) String providerLogoutOrigin) {}
}
