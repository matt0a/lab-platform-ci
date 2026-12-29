package gy.gov.moh.nphrl.labplatform.identity.internal;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * The password encoder, in the {@code local} identity mode only (main-application plan M3.9, section 5a (a): "every
 * local-password bean exists only in {@code local} mode"). Moved here from {@link IdentityConfiguration}, so in
 * {@code oidc} mode no {@link PasswordEncoder} bean exists at all.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnLocalIdentityMode
class LocalSignInConfiguration {

    /** BCrypt with the default cost (10), for login checks and the dev user seeder. */
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
