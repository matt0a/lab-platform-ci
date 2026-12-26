package gy.gov.moh.nphrl.labplatform.shared.logging;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A label (Amendment 14, correction 2, step M2.6g): the annotated test class hands a synthetic marker's text to a
 * statement, a logger or another sink, or searches for it, through {@link SyntheticMarkers.Marker#boundaryText()}.
 * {@code SyntheticMarkersTest}'s rule L2 refuses that accessor in any other class. The annotation is not a list that
 * grants access, and no test pins the set of annotated classes; it tells a reader where markers become text.
 */
@Documented
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.TYPE)
public @interface MarkerBoundary {}
