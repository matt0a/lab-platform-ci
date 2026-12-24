package gy.gov.moh.nphrl.labplatformtest.privacy.handlers.internal;

import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Planted controller (the fresh reading before round 3, finding 2 (a)): an {@code @ExceptionHandler} inside a controller
 * writes a body with a raw count; the control writes a shown one.
 *
 * <p>The holder is a {@code @TestConfiguration}, so Spring Boot's {@code TestTypeExcludeFilter} leaves it and the
 * controller nested in it out of any test's component scan, as {@code TestSourceStereotypesTest} requires (the form of
 * {@code labplatformtest.web.WebFixtures}). The controller keeps its own {@code @RestController}, so
 * {@code PrivacyArchitectureTest} still sees it as Spring would.
 */
@TestConfiguration(proxyBeanMethods = false)
public class ExceptionAnswers {

    private ExceptionAnswers() {}

    /** A raw count in an error body. */
    record Pending(long open) {}

    /** The control. */
    record ShownPending(ShownCount open) {}

    /** The planted controller. */
    @RestController
    public static class Controller {

        @GetMapping("/planted/exceptions")
        String ok() {
            return "";
        }

        @ExceptionHandler(IllegalStateException.class)
        ResponseEntity<Pending> tooMany(IllegalStateException problem) {
            return ResponseEntity.status(409).body(new Pending(3));
        }

        @ExceptionHandler(IllegalArgumentException.class)
        ShownPending shown(IllegalArgumentException problem) {
            return null;
        }
    }
}
