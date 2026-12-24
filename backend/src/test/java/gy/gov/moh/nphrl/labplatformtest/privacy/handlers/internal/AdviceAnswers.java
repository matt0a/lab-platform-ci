package gy.gov.moh.nphrl.labplatformtest.privacy.handlers.internal;

import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Planted controller advice (the fresh reading before round 3, finding 2 (a)): its {@code @ExceptionHandler} writes a
 * body with a raw count; the control writes a shown one. Outside the main package: no context scans it.
 */
@RestControllerAdvice
public class AdviceAnswers {

    /** A raw count in an error body. */
    record AdvicePending(long open) {}

    /** The control. */
    record ShownAdvice(ShownCount open) {}

    @ExceptionHandler(UnsupportedOperationException.class)
    AdvicePending pending(UnsupportedOperationException problem) {
        return new AdvicePending(3);
    }

    @ExceptionHandler(ArithmeticException.class)
    ShownAdvice shown(ArithmeticException problem) {
        return null;
    }
}
