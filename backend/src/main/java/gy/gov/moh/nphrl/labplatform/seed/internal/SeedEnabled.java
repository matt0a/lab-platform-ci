package gy.gov.moh.nphrl.labplatform.seed.internal;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;

/**
 * Every seed bean exists only with {@code labplatform.seed.enabled=true}: without it the application has no seed
 * code path at all (no reset, no inserts).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@ConditionalOnBooleanProperty(SeedEnabled.PROPERTY)
@interface SeedEnabled {

    String PROPERTY = "labplatform.seed.enabled";
}
