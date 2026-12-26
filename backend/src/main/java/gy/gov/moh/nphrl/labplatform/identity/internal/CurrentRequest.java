package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.AdmittedSession;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * The current HTTP request, for the identity controllers that need what the session repository found for it (the
 * admitted session) or the session cookie it carries (main-application plan M3.11b). A controller cannot take an
 * {@code HttpServletRequest} parameter: {@code WebArchitectureTest} allows only its listed parameter forms (plan M2.17).
 * Spring Boot binds the request to the thread before the security filter runs ({@code OrderedRequestContextFilter} at
 * -105, M3.3 record item 13), and MockMvc binds it too.
 */
final class CurrentRequest {

    private CurrentRequest() {}

    /** The request bound to this thread, if any. */
    static Optional<HttpServletRequest> get() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                ? Optional.of(attributes.getRequest())
                : Optional.empty();
    }

    /** The session the repository admitted for the current request, if any. Never loads. */
    static Optional<AdmittedSession> admittedSession() {
        return get().map(AppSecurityContextRepository::admittedSession);
    }

    /** The session cookie's value the current request carries, or null. */
    static String sessionToken() {
        return get().map(SessionCookies::sessionToken).orElse(null);
    }
}
