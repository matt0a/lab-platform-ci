package gy.gov.moh.nphrl.labplatformtest.privacy.handlers.internal;

import gy.gov.moh.nphrl.labplatformtest.privacy.elsewhere.FigureController;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.web.bind.annotation.RestController;

/**
 * The control of {@code InheritedFigures}: the same inherited handler, answering a shown count. The holder is a
 * {@code @TestConfiguration}, so the test filter leaves the nested controller out of any test's component scan.
 */
@TestConfiguration(proxyBeanMethods = false)
public class ShownFigures {

    private ShownFigures() {}

    /** The control controller. */
    @RestController
    public static class Controller extends FigureController<Bodies.ShownBody> {}
}
