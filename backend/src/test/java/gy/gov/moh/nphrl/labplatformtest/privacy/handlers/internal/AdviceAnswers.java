package gy.gov.moh.nphrl.labplatformtest.privacy.handlers.internal;

import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Planted controller advice (the fresh reading before round 3, finding 2 (a)): its {@code @ExceptionHandler} writes a
 * body with a raw count; the control writes a shown one. Outside the main package: no context scans it.
 *
 * <p>The holder is a {@code @TestConfiguration}, so Spring Boot's {@code TestTypeExcludeFilter} leaves it and the advice
 * nested in it out of any test's component scan, as {@code TestSourceStereotypesTest} requires (the form of
 * {@code labplatformtest.web.WebFixtures}). The advice keeps its own {@code @RestControllerAdvice}.
 */
@TestConfiguration(proxyBeanMethods = false)
public class AdviceAnswers {

    private AdviceAnswers() {}

    /** A raw count in an error body. */
    record AdvicePending(long open) {}

    /** The control. */
    record ShownAdvice(ShownCount open) {}

    /** The planted advice. */
    @RestControllerAdvice
    public static class Advice {

        @ExceptionHandler(UnsupportedOperationException.class)
        AdvicePending pending(UnsupportedOperationException problem) {
            return new AdvicePending(3);
        }

        @ExceptionHandler(ArithmeticException.class)
        ShownAdvice shown(ArithmeticException problem) {
            return null;
        }
    }
}
