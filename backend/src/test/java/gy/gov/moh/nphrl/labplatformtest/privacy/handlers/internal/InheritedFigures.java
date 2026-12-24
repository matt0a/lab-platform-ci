package gy.gov.moh.nphrl.labplatformtest.privacy.handlers.internal;

import gy.gov.moh.nphrl.labplatformtest.privacy.elsewhere.FigureController;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.web.bind.annotation.RestController;

/**
 * Planted controller (the fresh reading before round 3, finding 2 (b)): its only handler is inherited from an abstract
 * controller of another package, answering {@code RawBody}. Outside the main package: no context scans it.
 *
 * <p>The holder is a {@code @TestConfiguration}, so Spring Boot's {@code TestTypeExcludeFilter} leaves it and the
 * controller nested in it out of any test's component scan, as {@code TestSourceStereotypesTest} requires (the form of
 * {@code labplatformtest.web.WebFixtures}).
 */
@TestConfiguration(proxyBeanMethods = false)
public class InheritedFigures {

    private InheritedFigures() {}

    /** The planted controller. */
    @RestController
    public static class Controller extends FigureController<Bodies.RawBody> {}
}
