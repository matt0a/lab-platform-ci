package gy.gov.moh.nphrl.labplatform.identity.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;

/**
 * Every 403 from the API chain has the same shape: an RFC 9457 Problem Details body with one fixed message, for
 * a {@code @PreAuthorize} refusal and an {@code AccessContext.requireDepartment} refusal alike. Written directly
 * (no error dispatch), and the body never names the department, the user or the permission that was missing.
 * Same style as {@link ProblemDetailsAuthenticationEntryPoint}.
 */
final class ProblemDetailsAccessDeniedHandler implements AccessDeniedHandler {

    static final String BODY = "{\"type\":\"about:blank\",\"title\":\"Forbidden\",\"status\":403,"
            + "\"detail\":\"You do not have permission to do this.\"}";

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException denied)
            throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(HttpStatus.FORBIDDEN.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(BODY);
    }
}
