package gy.gov.moh.nphrl.labplatform.identity;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a handler method whose answer carries a patient identifier but is not read-audited, with the reason
 * (main-application plan, section 5d, part (c); step M4.5a). The rule on declared answer types
 * ({@code ReadAuditArchitectureTest}, M4.5b) accepts such a handler only if it is also on that test's reviewed
 * {@code READ_AUDIT_EXEMPT_ALLOW_LIST} with the same reason. Today that list holds the two creates, whose replay returns
 * the stored answer only to the caller who made it (part (a), "Creates are not read-audited").
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ReadAuditExempt {

    /** Why this answer is not read-audited. */
    String value();
}
