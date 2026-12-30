package gy.gov.moh.nphrl.labplatform.identity.internal;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

/**
 * Registers the identity module's configuration properties and checks them at startup, so a missing or too
 * short {@code JWT_SECRET} stops the application immediately (not at the first login) with a message that
 * never contains the value. The seed password ({@link SeedProperties}) is checked only when the dev seeder
 * actually needs it. The identity mode's rules are {@link IdentityModeGuard}'s (main-application plan M3.9), which
 * runs before any bean here is created; the password encoder exists only in the {@code local} mode
 * ({@link LocalSignInConfiguration}).
 *
 * <p><b>Never postponed</b> (plan Amendment 21, step M2.8b; raised by the privacy review of unit M2-U2a, note 4).
 * With {@code spring.main.lazy-initialization=true}, Spring Boot makes every bean lazy unless something keeps it eager.
 * In a start with no profile (a deployment) nothing needs this class at start (Spring Boot looks the security filter
 * up only at the first request), so the check would move to the first request. (Until M3.9 the password encoder was
 * declared here, so in {@code dev}, {@code demo} and {@code ci} the dev user seeder, an {@code ApplicationRunner},
 * created this class after the web server had started; since M3.9 the encoder is {@link LocalSignInConfiguration}'s
 * and nothing needs this class at start in any profile.) Two independent means keep the check at bean creation,
 * before the web server starts:
 *
 * <ul>
 *   <li>{@code @Lazy(false)}: Spring Boot's {@code LazyInitializationBeanFactoryPostProcessor} leaves alone a bean
 *       definition whose laziness is already set;
 *   <li>{@link SmartInitializingSingleton}: the same post-processor always keeps beans of that type eager. Its
 *       callback runs the same checks again at the end of singleton pre-instantiation, before the web server starts.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@Lazy(false)
@EnableConfigurationProperties({JwtProperties.class, SeedProperties.class, IdentityProperties.class})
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

    private void check() {
        jwtProperties.requireValidSecret();
        jwtProperties.requireValidTokenLifetime();
    }
}
