package gy.gov.moh.nphrl.labplatform.imports.internal;

import org.apache.catalina.connector.Connector;
import org.apache.coyote.ProtocolHandler;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.springframework.boot.tomcat.TomcatConnectorCustomizer;
import org.springframework.stereotype.Component;

/**
 * The HTTP connector's three settings for request bodies (main-application plan 5c (c) phase 1, as changed by Erratum
 * 1's E1; step S5.10b). Spring Boot has no property for them; Boot's Tomcat auto-configuration applies every
 * {@link TomcatConnectorCustomizer} bean to the server. They apply to every request body; the application's other
 * bodies are at most 64 KiB ({@code JsonRequestReader}).
 *
 * <ul>
 *   <li>{@code disableUploadTimeout=false} and {@code connectionUploadTimeout=5000} ms: after the request's headers,
 *       each blocking read of the body waits at most 5 s for a byte; a read that gets none fails, and Tomcat answers
 *       408 itself. So a sender that stops cannot hold the request (its handler and its work) longer than 5 s beyond
 *       its last byte. Tomcat's default reads the body under the 60 s connection timeout.
 *   <li>{@code continueResponseTiming=onRead}: Tomcat sends {@code 100 Continue} only when the handler first reads the
 *       body, so a sender that waits for it receives a refusal given before any read (411, 413, 415) without sending
 *       the body. Tomcat's default sends it before the application runs.
 * </ul>
 *
 * No fallback is needed (S5.1, Q1): the read timeout acts on a body read through {@code getInputStream()}. This class
 * is the only one of the module that names a Tomcat type; the upload's handler names none and catches no read failure
 * (E3, E35).
 */
@Component
class UploadConnectorCustomizer implements TomcatConnectorCustomizer {

    /** The upload read timeout: the longest wait for a byte of a request body. */
    static final int UPLOAD_READ_TIMEOUT_MILLIS = 5_000;

    /** Tomcat's name for "send 100 Continue when the body is first read". */
    static final String CONTINUE_ON_READ = "onRead";

    static final String NOT_HTTP11 =
            "The HTTP connector is not Tomcat's HTTP/1.1 connector; the upload read timeout cannot be set.";

    @Override
    public void customize(Connector connector) {
        ProtocolHandler handler = connector.getProtocolHandler();
        if (!(handler instanceof AbstractHttp11Protocol<?> http)) {
            // Fail closed: without the read timeout a stalled sender would hold its request for Tomcat's 60 s.
            throw new IllegalStateException(NOT_HTTP11);
        }
        http.setDisableUploadTimeout(false);
        http.setConnectionUploadTimeout(UPLOAD_READ_TIMEOUT_MILLIS);
        http.setContinueResponseTiming(CONTINUE_ON_READ);
    }
}
