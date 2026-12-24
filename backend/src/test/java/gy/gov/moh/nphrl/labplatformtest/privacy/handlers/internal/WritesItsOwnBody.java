package gy.gov.moh.nphrl.labplatformtest.privacy.handlers.internal;

import jakarta.servlet.http.HttpServletResponse;
import java.io.OutputStream;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Planted controller (the fresh reading before round 3, suggestion 8): handlers that write their own body through the
 * servlet response and through an output stream, where no answer type says what is written.
 *
 * <p>The holder is a {@code @TestConfiguration}, so Spring Boot's {@code TestTypeExcludeFilter} leaves it and the
 * controller nested in it out of any test's component scan, as {@code TestSourceStereotypesTest} requires (the form of
 * {@code labplatformtest.web.WebFixtures}).
 */
@TestConfiguration(proxyBeanMethods = false)
public class WritesItsOwnBody {

    private WritesItsOwnBody() {}

    /** The planted controller. */
    @RestController
    public static class Controller {

        @GetMapping("/planted/own")
        void own(HttpServletResponse response) {}

        @GetMapping("/planted/stream")
        void stream(OutputStream out) {}
    }
}
