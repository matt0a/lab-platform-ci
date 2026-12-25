package gy.gov.moh.nphrl.labplatform.identity.internal;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Registers the identity module's configuration properties and checks them at startup, so a missing or too
 * short {@code JWT_SECRET} stops the application immediately (not at the first login) with a message that
 * never contains the value. The seed password ({@link SeedProperties}) is checked only when the dev seeder
 * actually needs it.
 *
 * <p><b>Never postponed</b> (plan Amendment 21, step M2.8b; raised by the privacy review of unit M2-U2a, note 4).
 * With {@code spring.main.lazy-initialization=true}, Spring Boot makes every bean lazy unless something keeps it eager.
 * In a start with no profile (a deployment) nothing needs this class at start (Spring Boot looks the security filter
 * up only at the first request), so the check would move to the first request. In {@code dev}, {@code demo} and
 * {@code ci} the dev user seeder, an {@code ApplicationRunner}, would create it through the password encoder, so there
 * the check would come after the web server has started and before readiness. Two independent means keep the check
 * at bean creation, before the web server starts:
 *
 * <ul>
 *   <li>{@code @Lazy(false)}: Spring Boot's {@code LazyInitializationBeanFactoryPostProcessor} leaves alone a bean
 *       definition whose laziness is already set;
 *   <li>{@link SmartInitializingSingleton}: the same post-processor always keeps beans of that type eager. Its
 *       callback runs the same checks again at the end of singleton pre-instantiation, before the web server starts.
 * </ul>
 *
 * The class-level {@code @Lazy(false)} also makes the one {@code @Bean} here, the password encoder, eager; it has no
 * dependencies and no effect at start.
 */
@Configuration(proxyBeanMethods = false)
@Lazy(false)
@EnableConfigurationProperties({JwtProperties.class, SeedProperties.class})
class IdentityConfiguration implements SmartInitializingSingleton {

    private final JwtProperties jwtProperties;

    IdentityConfiguration(JwtProperties jwtProperties) {
        this.jwtProperties = jwtProperties;
        check();
    }

    /**
     * The same checks at the end of singleton pre-instantiation, before the web server starts: what keeps this bean
     * eager by its type (see the class comment).
     */
    @Override
    public void afterSingletonsInstantiated() {
        check();
    }

    /** BCrypt with the default cost (10), for login checks and the dev user seeder. */
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    private void check() {
        jwtProperties.requireValidSecret();
        jwtProperties.requireValidTokenLifetime();
    }
}
