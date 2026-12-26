package gy.gov.moh.nphrl.labplatform.identity.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;

/**
 * Every 401 from the API chain has the same shape: an RFC 9457 Problem Details body with one fixed message and a
 * {@code WWW-Authenticate: Bearer} challenge ({@code error="invalid_token"} when a token was presented but
 * rejected). The body never says why a token was rejected (expired, forged, disabled user, ...).
 */
final class ProblemDetailsAuthenticationEntryPoint implements AuthenticationEntryPoint {

    static final String BODY = "{\"type\":\"about:blank\",\"title\":\"Unauthorized\",\"status\":401,"
            + "\"detail\":\"Sign in to continue: a valid access token is required.\"}";

    /**
     * Main-application plan M3.11: a refused session answers {@link SessionProblems#SESSION_ENDED_BODY} (no bearer
     * challenge, no cookie) when the failure is {@link SessionEndedException} (the user went inactive after admission),
     * or when the request carried a session cookie that was not admitted and no bearer token was rejected (a rejected
     * bearer token keeps today's {@code invalid_token} answer, compatibility C1). Every other case is unchanged.
     */
    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException failure)
            throws IOException {
        if (failure instanceof SessionEndedException
                || (!(failure instanceof OAuth2AuthenticationException)
                        && AppSecurityContextRepository.sessionRefused(request))) {
            SessionProblems.write(response, SessionProblems.SESSION_ENDED_BODY);
            return;
        }
        String challenge =
                failure instanceof OAuth2AuthenticationException ? "Bearer error=\"invalid_token\"" : "Bearer";
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, challenge);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(BODY);
    }
}
