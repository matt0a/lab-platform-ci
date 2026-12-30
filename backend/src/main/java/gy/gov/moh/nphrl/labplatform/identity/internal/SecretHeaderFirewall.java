package gy.gov.moh.nphrl.labplatform.identity.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.util.Enumeration;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.http.HttpHeaders;
import org.springframework.security.web.firewall.FirewalledRequest;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.security.web.firewall.StrictHttpFirewall;

/**
 * Spring Security's own firewall, with one difference: when it refuses the value of a header that can hold a secret, the
 * value is in no exception (Codex's review of unit M3-U5c, round 3). Spring's {@link StrictHttpFirewall} refuses a value
 * with a character it does not allow when the header is read, whoever reads it, and names the whole value in the message
 * of its {@link RequestRejectedException} (spring-security-web 7.1.4); a secret with one such character appended is still a
 * secret.
 *
 * <p>So the request handed to Spring's firewall is wrapped first. Spring's wrapper reads every value through this one,
 * which asks Spring's own question ({@link StrictHttpFirewall#ALLOWED_HEADER_VALUES}, not a copy of it) of the headers in
 * {@link #SECRET_HEADERS} and refuses with a fixed text, before Spring's exception is made. The same type at the same
 * moment, so the answer is the same; Spring still checks what passes. Every other header, and everything else the firewall
 * checks, is Spring's alone, unchanged.
 */
final class SecretHeaderFirewall extends StrictHttpFirewall {

    /** Never the value, and never which header. */
    static final String REFUSED =
            "The request was rejected because a header that can hold a secret has a value that is not allowed.";

    /** The headers that can hold a secret, in any letter case. */
    static final Set<String> SECRET_HEADERS = secretHeaders();

    private static Set<String> secretHeaders() {
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        names.add(SessionCookies.CSRF_HEADER);
        names.add(SessionCookies.BINDING_HEADER);
        names.add(HttpHeaders.AUTHORIZATION);
        names.add(HttpHeaders.COOKIE);
        return names;
    }

    @Override
    public FirewalledRequest getFirewalledRequest(HttpServletRequest request) {
        return super.getFirewalledRequest(new SecretHeaders(request));
    }

    /** The request as it came, but for the refusal above. */
    private static final class SecretHeaders extends HttpServletRequestWrapper {

        SecretHeaders(HttpServletRequest request) {
            super(request);
        }

        @Override
        public String getHeader(String name) {
            return checked(name, super.getHeader(name));
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            Enumeration<String> values = super.getHeaders(name);
            if (values == null) {
                return null;
            }
            return new Enumeration<>() {
                @Override
                public boolean hasMoreElements() {
                    return values.hasMoreElements();
                }

                @Override
                public String nextElement() {
                    return checked(name, values.nextElement());
                }
            };
        }

        private static String checked(String name, String value) {
            if (name != null && value != null && SECRET_HEADERS.contains(name) && !ALLOWED_HEADER_VALUES.test(value)) {
                throw new RequestRejectedException(REFUSED);
            }
            return value;
        }
    }
}
