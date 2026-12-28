package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.csrf.CsrfToken;

/**
 * Where the forgery-protection token is read from (main-application plan, Erratum 7 to section 5a, X148, step M3.12j):
 * the {@code X-XSRF-TOKEN} header, as it is, and never a form parameter; and that handling a request does not load it.
 * No assertion prints a value.
 *
 * <p>Planted fault (the step's): the handler reading the parameter too (Spring's default) turns
 * {@link #aFormParameterIsNotRead} red.
 */
class AppCsrfTokenRequestHandlerTest {

    private static final String SENT = "synthetic-test-only-csrf";

    private final AppCsrfTokenRequestHandler handler = new AppCsrfTokenRequestHandler();
    private final CsrfToken token = new AppCsrfTokenRepository().generateToken(new MockHttpServletRequest());

    /** Handling a request makes the token available and loads nothing: it is asked for when it is first read. */
    @Test
    void handlingARequestDoesNotAskForTheTokenUntilItIsRead() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/samples");
        AtomicInteger asked = new AtomicInteger();

        handler.handle(request, new MockHttpServletResponse(), () -> {
            asked.incrementAndGet();
            return token;
        });
        Object byType = request.getAttribute(CsrfToken.class.getName());
        Object byName = request.getAttribute("_csrf");
        int askedByHandling = asked.get();
        boolean sameToken =
                byType instanceof CsrfToken available && available.getToken().equals(token.getToken());

        assertThat(byType instanceof CsrfToken).as("the attribute by type").isTrue();
        assertThat(byName instanceof CsrfToken)
                .as("the attribute by its default name")
                .isTrue();
        assertThat(askedByHandling).as("asked for by handling the request").isZero();
        assertThat(sameToken).as("read, it is the supplier's token").isTrue();
        assertThat(asked.get()).as("asked for once it is read").isOne();
    }

    @Test
    void theHeaderIsReadAsItIs() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/samples");
        request.addHeader("X-XSRF-TOKEN", SENT);

        assertThat(SENT.equals(handler.resolveCsrfTokenValue(request, token)))
                .as("the header's value, not masked or decoded")
                .isTrue();
    }

    @Test
    void aFormParameterIsNotRead() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/samples");
        request.setParameter(token.getParameterName(), SENT);

        assertThat(handler.resolveCsrfTokenValue(request, token) == null)
                .as("a token in a form parameter is not read")
                .isTrue();
    }
}
