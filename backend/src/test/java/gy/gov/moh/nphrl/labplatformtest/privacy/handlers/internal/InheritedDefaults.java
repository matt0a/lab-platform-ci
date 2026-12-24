package gy.gov.moh.nphrl.labplatformtest.privacy.handlers.internal;

import gy.gov.moh.nphrl.labplatformtest.privacy.elsewhere.FigureRoutes;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.web.bind.annotation.RestController;

/**
 * Planted controllers (the fresh reading before round 3, finding 2 (b)): the only handler of each is a mapped default
 * method of an interface of another package; {@code Controller} answers {@code RawDefault}, and {@code ShownController},
 * the control added in code review round 3 (suggestion 6), answers a shown count the same way.
 *
 * <p>The holder is a {@code @TestConfiguration}, so Spring Boot's {@code TestTypeExcludeFilter} leaves it and the
 * controllers nested in it out of any test's component scan, as {@code TestSourceStereotypesTest} requires (the form of
 * {@code labplatformtest.web.WebFixtures}).
 */
@TestConfiguration(proxyBeanMethods = false)
public class InheritedDefaults {

    private InheritedDefaults() {}

    /** The planted controller. */
    @RestController
    public static class Controller implements FigureRoutes<Bodies.RawDefault> {}

    /** The control. */
    @RestController
    public static class ShownController implements FigureRoutes<Bodies.ShownDefault> {}
}
