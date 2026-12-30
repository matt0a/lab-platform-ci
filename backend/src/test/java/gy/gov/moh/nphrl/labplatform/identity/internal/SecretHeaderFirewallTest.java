package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.DefaultSecurityFilterChain;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.firewall.HttpFirewall;
import org.springframework.security.web.firewall.HttpStatusRequestRejectedHandler;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.security.web.firewall.StrictHttpFirewall;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;

/**
 * The application's firewall against Spring's own (Codex's review of unit M3-U5c, round 3): it allows and refuses the same,
 * and a refused value of a header that can hold a secret is in no exception's text. No assertion prints a value.
 *
 * <p>Planted faults (evidence {@code REVIEW-3.md}): our wrapper left out, a text that names the value, and our question
 * loosened to let U+0085 through each turn both cases about the text red.
 */
class SecretHeaderFirewallTest {

    private static final String SECRET = "synthetic-test-only-secret";
    private static final String OTHER = "X-Synthetic-Other";

    private final HttpFirewall ours = new SecretHeaderFirewall();
    private final HttpFirewall springs = new StrictHttpFirewall();

    /** What Spring Security 7.1.4 allows: the kind of value, and whether it is allowed. */
    private static final Map<String, Boolean> ALLOWED = new LinkedHashMap<>();

    /** The kinds' own characters, by the same key. */
    private static final Map<String, String> ADDED = new LinkedHashMap<>();

    static {
        kind("plain ASCII", "", true);
        kind("a space and punctuation", " ;=,\"", true);
        kind("a tab", "\t", true);
        kind("a letter outside ASCII", String.valueOf((char) 0xE9), true);
        kind("a control character", String.valueOf((char) 0x01), false);
        kind("delete", String.valueOf((char) 0x7F), false);
        kind("U+0085", String.valueOf((char) 0x85), false);
        kind("an unassigned code point", String.valueOf((char) 0x0378), false);
    }

    private static void kind(String name, String added, boolean allowed) {
        ADDED.put(name, added);
        ALLOWED.put(name, allowed);
    }

    /** Spring's answer and ours for each kind of value, in each header, by both ways of reading it. */
    @Test
    void itAllowsAndRefusesWhatSpringsFirewallDoesAndNamesNoSecret() {
        for (String header :
                List.of("X-XSRF-TOKEN", "x-xsrf-token", "X-Session-Binding", "Authorization", "Cookie", OTHER)) {
            ALLOWED.forEach((kind, allowed) -> {
                MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/samples");
                request.addHeader(header, SECRET + ADDED.get(kind));
                for (boolean all : List.of(false, true)) {
                    String where = header + ", " + kind + (all ? ", getHeaders" : ", getHeader");
                    RequestRejectedException springs = refusal(this.springs, request, header, all);
                    RequestRejectedException ours = refusal(this.ours, request, header, all);

                    assertThat(springs == null).as("Spring allows: %s", where).isEqualTo(allowed);
                    assertThat(ours == null).as("ours allows: %s", where).isEqualTo(allowed);
                    if (allowed) {
                        continue;
                    }
                    assertThat(everyText(springs).contains(SECRET))
                            .as("control: Spring's text names the value: %s", where)
                            .isTrue();
                    if (header.equals(OTHER)) {
                        assertThat(ours.getMessage().equals(springs.getMessage()))
                                .as("another header's refusal is Spring's own: %s", where)
                                .isTrue();
                    } else {
                        assertThat(everyText(ours).contains(SECRET))
                                .as("the secret is in the text: %s", where)
                                .isFalse();
                        assertThat(ours).hasNoCause();
                    }
                }
            });
        }
    }

    /**
     * Through Spring's filter chain with the application's CSRF repository and handler: the rejected-request handler gets a
     * rejection without the secret and answers 400, as with Spring's own firewall (the control, whose rejection has it).
     */
    @Test
    void theRejectedRequestHandlerNeverReceivesTheToken() throws Exception {
        AtomicReference<RequestRejectedException> received = new AtomicReference<>();

        int ourStatus = refusedWrite(ours, received);
        RequestRejectedException our = received.get();
        int springsStatus = refusedWrite(springs, received);
        RequestRejectedException spring = received.get();

        assertThat(ourStatus).isEqualTo(400).isEqualTo(springsStatus);
        assertThat(everyText(spring).contains(SECRET))
                .as("control: Spring's rejection names the token")
                .isTrue();
        assertThat(everyText(our).contains(SECRET))
                .as("the token is in the rejection's text")
                .isFalse();
    }

    private static int refusedWrite(HttpFirewall firewall, AtomicReference<RequestRejectedException> received)
            throws Exception {
        CsrfFilter csrf = new CsrfFilter(new AppCsrfTokenRepository());
        csrf.setRequestHandler(new AppCsrfTokenRequestHandler());
        FilterChainProxy chain =
                new FilterChainProxy(new DefaultSecurityFilterChain(AnyRequestMatcher.INSTANCE, List.<Filter>of(csrf)));
        chain.setFirewall(firewall);
        chain.setRequestRejectedHandler((request, response, rejected) -> {
            received.set(rejected);
            new HttpStatusRequestRejectedHandler().handle(request, response, rejected);
        });
        MockHttpServletRequest write = new MockHttpServletRequest("POST", "/api/v1/samples");
        write.setCookies(new Cookie(SessionCookies.CSRF, SECRET));
        write.addHeader(SessionCookies.CSRF_HEADER, SECRET + (char) 0x85);
        MockHttpServletResponse response = new MockHttpServletResponse();
        received.set(null);
        chain.doFilter(write, response, new MockFilterChain());
        return response.getStatus();
    }

    private static RequestRejectedException refusal(
            HttpFirewall firewall, HttpServletRequest request, String header, boolean all) {
        HttpServletRequest firewalled = firewall.getFirewalledRequest(request);
        try {
            if (all) {
                Enumeration<String> values = firewalled.getHeaders(header);
                while (values.hasMoreElements()) {
                    values.nextElement();
                }
            } else {
                firewalled.getHeader(header);
            }
            return null;
        } catch (RequestRejectedException refused) {
            return refused;
        }
    }

    private static String everyText(Throwable thrown) {
        StringWriter text = new StringWriter();
        thrown.printStackTrace(new PrintWriter(text, true));
        return thrown.getMessage() + "\n" + thrown + "\n" + text;
    }
}
