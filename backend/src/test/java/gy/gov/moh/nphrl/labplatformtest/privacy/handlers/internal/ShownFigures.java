package gy.gov.moh.nphrl.labplatformtest.privacy.handlers.internal;

import gy.gov.moh.nphrl.labplatformtest.privacy.elsewhere.FigureController;
import org.springframework.web.bind.annotation.RestController;

/** The control of {@code InheritedFigures}: the same inherited handler, answering a shown count. */
@RestController
public class ShownFigures extends FigureController<Bodies.ShownBody> {}
