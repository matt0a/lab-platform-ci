package gy.gov.moh.nphrl.labplatform.identity.internal;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/v1/auth/csrf} (public): the bootstrap of the forgery-protection token (main-application plan section
 * 5a (h); Erratum 7 to section 5a, X148, step M3.12e). A browser without the CSRF cookie gets a new token, set as the
 * readable cookie {@link SessionCookies#csrf} builds; a browser that has one gets it back and no cookie is set. Either
 * way the answer is {@code {headerName, token}}. Nothing is read from or written to the database, and no session is
 * started or admitted: the request is public ({@link SecurityConfiguration}), so a session cookie or a bearer token on
 * it is ignored.
 *
 * <p>The cookie travels as a header of the declared answer, not written to the servlet response, and the request is read
 * through {@link CurrentRequest}: a controller takes neither ({@code WebArchitectureTest}). Another site learns nothing
 * from this request: it cannot read the answer (no CORS is configured). It can replace the token: a navigation it starts
 * carries no {@code SameSite=Strict} cookie, so the answer sets a new one, after which a tab that still holds the old value
 * gets 403 on its next write. A nuisance, not a forgery. Nothing here logs.
 */
@RestController
@Tag(name = "identity", description = "Sign-in and the signed-in user")
class CsrfController {

    private final AppCsrfTokenRepository csrfTokens;

    CsrfController(AppCsrfTokenRepository csrfTokens) {
        this.csrfTokens = csrfTokens;
    }

    @GetMapping(SecurityConfiguration.CSRF_PATH)
    @Operation(
            operationId = "getCsrfToken",
            summary = "Forgery-protection token",
            description = "The token to send in the named header on every write, on the sign-in and on the sign-out."
                    + " Sets the readable CSRF cookie when the browser has none; otherwise returns the token the browser"
                    + " already has and sets no cookie. Public.")
    @SecurityRequirements
    @ApiResponse(responseCode = "200", description = "The token and the header to send it in")
    ResponseEntity<CsrfResponse> csrf() {
        HttpServletRequest request = CurrentRequest.get().orElseThrow();
        CsrfToken held = csrfTokens.loadToken(request);
        CsrfToken token = held == null ? csrfTokens.generateToken(request) : held;
        ResponseEntity.BodyBuilder answer = ResponseEntity.ok();
        if (held == null) {
            answer.header(
                    HttpHeaders.SET_COOKIE,
                    SessionCookies.csrf(token.getToken()).toString());
        }
        return answer.body(new CsrfResponse(token.getHeaderName(), token.getToken()));
    }

    /**
     * The bootstrap's answer. {@link #toString()} masks the token (Spring MVC logs a returned value at DEBUG).
     *
     * @param headerName the header to send the token in ({@code X-XSRF-TOKEN})
     * @param token the token, the value of the readable cookie
     */
    @Schema(
            name = "CsrfToken",
            description = "The forgery-protection token and the header to send it in",
            requiredProperties = {"headerName", "token"})
    record CsrfResponse(String headerName, String token) {

        @Override
        public String toString() {
            return "CsrfResponse[headerName=" + headerName + ", token=******]";
        }
    }
}
