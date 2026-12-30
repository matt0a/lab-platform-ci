package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.InvalidCsrfTokenException;

/**
 * Where the forgery-protection token is read from (main-application plan, Erratum 7 to section 5a, X148, step M3.12j):
 * the {@code X-XSRF-TOKEN} header, as it is, and never a form parameter; that handling a request does not load it; and
 * that a value which is not the expected one goes no further, into no exception's text.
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
        request.addHeader("X-XSRF-TOKEN", token.getToken());

        assertThat(token.getToken().equals(handler.resolveCsrfTokenValue(request, token)))
                .as("the header's value, not masked or decoded")
                .isTrue();
    }

    @Test
    void aValueThatIsNotTheExpectedOneIsNotHandedOn() {
        for (String sent :
                List.of(SENT, "", token.getToken() + "x", token.getToken().substring(1))) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/samples");
            request.addHeader("X-XSRF-TOKEN", sent);

            assertThat(handler.resolveCsrfTokenValue(request, token) == null)
                    .as("a value of %d characters is handed on as nothing", sent.length())
                    .isTrue();
        }
    }

    /**
     * Codex's review of unit M3-U5c, round 2, finding 2, through Spring's own {@code CsrfFilter} with the application's
     * repository and handler: a write whose header holds another value than its cookie is refused, and neither value is in
     * the text of the refusal's exception, its {@code toString()}, its causes or its stack trace. The control: the same
     * write with the cookie's own value passes. Compared as booleans, so a failure prints neither value.
     */
    @Test
    void aRefusedValueIsInNoTextOfTheRefusal() throws Exception {
        String held = "synthetic-test-only-held-token";
        AtomicReference<AccessDeniedException> refusal = new AtomicReference<>();
        CsrfFilter filter = new CsrfFilter(new AppCsrfTokenRepository());
        filter.setRequestHandler(handler);
        filter.setRequireCsrfProtectionMatcher(request -> true);
        filter.setAccessDeniedHandler((request, response, denied) -> refusal.set(denied));

        MockFilterChain refusedChain = new MockFilterChain();
        filter.doFilter(write(held, SENT), new MockHttpServletResponse(), refusedChain);
        MockFilterChain passedChain = new MockFilterChain();
        filter.doFilter(write(held, held), new MockHttpServletResponse(), passedChain);

        assertThat(refusedChain.getRequest() == null).as("refused").isTrue();
        assertThat(refusal.get() instanceof InvalidCsrfTokenException)
                .as("as an invalid token, a cookie being there")
                .isTrue();
        StringWriter everything = new StringWriter();
        refusal.get().printStackTrace(new PrintWriter(everything, true));
        String text = everything + "\n" + refusal.get().getMessage() + "\n" + refusal.get();
        assertThat(text.contains(SENT)).as("the value sent is in the text").isFalse();
        assertThat(text.contains(held)).as("the value held is in the text").isFalse();
        assertThat(passedChain.getRequest() != null)
                .as("control: the cookie's own value passes")
                .isTrue();
    }

    private static MockHttpServletRequest write(String cookie, String header) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/samples");
        request.setCookies(new Cookie(SessionCookies.CSRF, cookie));
        request.addHeader(SessionCookies.CSRF_HEADER, header);
        return request;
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
