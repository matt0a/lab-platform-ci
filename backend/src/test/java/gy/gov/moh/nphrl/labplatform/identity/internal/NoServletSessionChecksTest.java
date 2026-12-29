package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultMatcher;

/**
 * The check every test base's MockMvc applies to every answer ({@code alwaysExpect}, main-application plan M3.11) can
 * fail: each of its rules is shown refusing an answer that breaks it, beside an answer that keeps it. Without these
 * cases a check that never fails would leave every integration test green. Synthetic values only ("test only").
 */
class NoServletSessionChecksTest {

    private static final ResultMatcher CHECK = NoServletSessionChecks.noServletSession();

    @Test
    void anAnswerWithNoSessionAndOnlyTheApplicationsCookiesPasses() {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.addHeader(HttpHeaders.SET_COOKIE, SessionCookies.SESSION + "=test-only; Path=/; Secure; HttpOnly");
        response.addHeader(HttpHeaders.SET_COOKIE, SessionCookies.CSRF + "=test-only; Path=/; Secure");

        assertThatCode(() -> CHECK.match(result(new MockHttpServletRequest("POST", "/api/v1/x"), response)))
                .doesNotThrowAnyException();
    }

    @Test
    void aServletSessionIsRefused() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/me");
        request.getSession(true);

        assertThatThrownBy(() -> CHECK.match(result(request, new MockHttpServletResponse())))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("A servlet session exists");
    }

    @Test
    void jsessionidIsRefused() {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.addHeader(HttpHeaders.SET_COOKIE, "JSESSIONID=test-only; Path=/");

        assertThatThrownBy(() -> CHECK.match(result(new MockHttpServletRequest("GET", "/api/v1/me"), response)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("JSESSIONID");
    }

    @Test
    void aCookieOutsideTheThreeIsRefusedAndItsValueIsNotPrinted() {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.addCookie(new jakarta.servlet.http.Cookie("other", "value-test-only"));

        assertThatThrownBy(() -> CHECK.match(result(new MockHttpServletRequest("GET", "/api/v1/me"), response)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("other")
                .hasMessageNotContaining("value-test-only");
    }

    @Test
    void theSignOutAnswerAndASessionEndedAnswerSetNoCookieAtAll() throws Exception {
        MockHttpServletResponse signOut = new MockHttpServletResponse();
        signOut.addHeader(HttpHeaders.SET_COOKIE, SessionCookies.CSRF + "=test-only; Path=/");
        assertThatThrownBy(() -> CHECK.match(
                        result(new MockHttpServletRequest("POST", SecurityConfiguration.LOGOUT_PATH), signOut)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("must set no cookie");

        MockHttpServletResponse ended = new MockHttpServletResponse();
        ended.setStatus(401);
        ended.getWriter().write(SessionProblems.SESSION_ENDED_BODY);
        ended.addHeader(HttpHeaders.SET_COOKIE, SessionCookies.SESSION + "=; Max-Age=0; Path=/");
        assertThatThrownBy(() -> CHECK.match(result(new MockHttpServletRequest("GET", "/api/v1/me"), ended)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("must set no cookie");
    }

    private static MvcResult result(MockHttpServletRequest request, MockHttpServletResponse response) {
        MvcResult result = mock(MvcResult.class);
        when(result.getRequest()).thenReturn(request);
        when(result.getResponse()).thenReturn(response);
        return result;
    }
}
