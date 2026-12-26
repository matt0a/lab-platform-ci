package gy.gov.moh.nphrl.labplatform.identity.internal;

import jakarta.servlet.http.HttpSessionEvent;
import jakarta.servlet.http.HttpSessionListener;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The no-servlet-session rule of the whole stage (main-application plan M3.11, section 5a (c), "No servlet session,
 * anywhere"): no path may create an {@code HttpSession}. Spring Boot registers this listener with the servlet
 * container (an {@code HttpSessionListener} bean), so in a running application every session the container creates is
 * reported by one fixed ERROR line, without its id or anything about the request.
 *
 * <p>Tests: MockMvc's mock sessions do not reach container listeners, so the test bases check every MockMvc answer
 * themselves ({@code alwaysExpect}); for tests on a real server, a JUnit extension compares {@link #created()} before
 * and after the class.
 */
@Component
class ServletSessionSentinel implements HttpSessionListener {

    static final String CREATED_LINE = "A servlet session was created; the application must never create one";

    private static final Logger log = LoggerFactory.getLogger(ServletSessionSentinel.class);

    private static final AtomicLong CREATED = new AtomicLong();

    @Override
    public void sessionCreated(HttpSessionEvent event) {
        CREATED.incrementAndGet();
        log.error(CREATED_LINE);
    }

    /** How many servlet sessions this JVM's containers have created (the tests' extension reads it). */
    static long created() {
        return CREATED.get();
    }
}
