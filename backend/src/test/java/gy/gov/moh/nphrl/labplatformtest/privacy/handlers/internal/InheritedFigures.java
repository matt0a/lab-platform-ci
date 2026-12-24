package gy.gov.moh.nphrl.labplatformtest.privacy.handlers.internal;

import gy.gov.moh.nphrl.labplatformtest.privacy.elsewhere.FigureController;
import org.springframework.web.bind.annotation.RestController;

/**
 * Planted controller (the fresh reading before round 3, finding 2 (b)): its only handler is inherited from an abstract
 * controller of another package, answering {@code RawBody}. Outside the main package: no context scans it.
 */
@RestController
public class InheritedFigures extends FigureController<Bodies.RawBody> {}
