package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/**
 * A bean that exists only in the {@code local} identity mode (main-application plan M3.9, section 5a (a)): every
 * local-password bean, the password encoder, the local sign-in service and controller, the password-check gate, the
 * sign-in brake and the dev user seeder. With {@code labplatform.identity.mode=oidc}, or with no mode at all (which
 * {@link IdentityModeGuard} refuses anyway), none of them is created, so no password is ever checked or seeded.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@ConditionalOnProperty(prefix = "labplatform.identity", name = "mode", havingValue = IdentityModeGuard.LOCAL)
@interface ConditionalOnLocalIdentityMode {}
