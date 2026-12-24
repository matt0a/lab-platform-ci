package gy.gov.moh.nphrl.labplatformtest.privacy.handlers.internal;

import gy.gov.moh.nphrl.labplatformtest.privacy.elsewhere.FigureRoutes;
import org.springframework.web.bind.annotation.RestController;

/**
 * Planted controller (the fresh reading before round 3, finding 2 (b)): its only handler is a mapped default method of
 * an interface of another package, answering {@code RawDefault}.
 */
@RestController
public class InheritedDefaults implements FigureRoutes<Bodies.RawDefault> {}
