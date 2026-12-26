package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.Ordered;
import org.springframework.core.PriorityOrdered;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * The identity mode and its start rules (main-application plan M3.9, section 5a (a)). {@code labplatform.identity.mode}
 * is {@code local} or {@code oidc}, with no default:
 *
 * <ul>
 *   <li>a missing or blank mode, or any other value, stops the start;
 *   <li>{@code local} (passwords checked by the application: today's token sign-in, and from M3.11 the local session
 *       sign-in) is refused unless at least one profile is active and every active profile is {@code dev}, {@code demo},
 *       {@code ci} or {@code test}: the profiles of synthetic data and tests;
 *   <li>{@code oidc} is allowed in every profile and needs its settings ({@link #REQUIRED_OIDC_SETTINGS}, and
 *       {@code mfa-policy-verification} with {@code mfa-check=provider-enforced}; presence only: what each must hold
 *       is checked by the steps that use them, M3.15b to M3.17). {@code SEED_USER_PASSWORD} is refused in it: no
 *       password exists in that mode.
 * </ul>
 *
 * <p><b>When it runs.</b> A {@link BeanFactoryPostProcessor}, ordered first: Spring runs every one of them before any
 * singleton is created, so the rules are applied before the database, the web server or any other bean is touched,
 * and lazy initialisation cannot postpone them (Amendment 21's concern: a bean factory post-processor is never made
 * lazy). It reads the environment as the context sees it, after every configuration file, the command line and any
 * initializer (such as the tests' stand-in for the profile files) have contributed. The local-password beans
 * themselves carry {@link ConditionalOnLocalIdentityMode}, so in {@code oidc} mode they never exist.
 *
 * <p>A refusal is an {@link IdentityModeException} with a fixed text naming settings and profiles only, reported by
 * {@link IdentityModeFailureAnalyzer}; no value is ever printed.
 */
@Component
class IdentityModeGuard implements BeanFactoryPostProcessor, EnvironmentAware, PriorityOrdered {

    static final String MODE = "labplatform.identity.mode";
    static final String LOCAL = "local";
    static final String OIDC = "oidc";

    /** The profiles in which {@code local} is allowed: synthetic data and tests only. */
    static final Set<String> LOCAL_PROFILES = Set.of("dev", "demo", "ci", "test");

    static final String OIDC_PREFIX = "labplatform.identity.oidc.";

    /** The settings {@code oidc} needs in every case (M3.9: presence only). {@code OIDC_CLIENT_SECRET} joins in M3.15a. */
    static final List<String> REQUIRED_OIDC_SETTINGS = List.of(
            OIDC_PREFIX + "issuer-uri",
            OIDC_PREFIX + "client-id",
            OIDC_PREFIX + "public-origin",
            OIDC_PREFIX + "fresh-authentication-verification",
            OIDC_PREFIX + "logout-style");

    static final String MFA_CHECK = OIDC_PREFIX + "mfa-check";
    static final String PROVIDER_ENFORCED = "provider-enforced";
    static final String MFA_POLICY_VERIFICATION = OIDC_PREFIX + "mfa-policy-verification";

    static final String SEED_PASSWORD = "labplatform.seed.user-password";

    private Environment environment;

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
        check(environment);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    /**
     * Applies the rules to {@code environment}.
     *
     * @return the mode, {@link #LOCAL} or {@link #OIDC}
     * @throws IdentityModeException with a fixed text if a rule is broken
     */
    static String check(Environment environment) {
        String mode = environment.getProperty(MODE);
        if (mode == null || mode.isBlank()) {
            throw IdentityModeException.missing();
        }
        return switch (mode) {
            case LOCAL -> {
                String[] active = environment.getActiveProfiles();
                if (active.length == 0) {
                    throw IdentityModeException.localOutsideSyntheticProfiles();
                }
                for (String profile : active) {
                    if (!LOCAL_PROFILES.contains(profile)) {
                        throw IdentityModeException.localOutsideSyntheticProfiles();
                    }
                }
                yield LOCAL;
            }
            case OIDC -> {
                if (present(environment, SEED_PASSWORD)) {
                    throw IdentityModeException.seedPasswordInOidc();
                }
                List<String> missing = new ArrayList<>();
                for (String setting : REQUIRED_OIDC_SETTINGS) {
                    if (!present(environment, setting)) {
                        missing.add(setting);
                    }
                }
                if (PROVIDER_ENFORCED.equals(environment.getProperty(MFA_CHECK))
                        && !present(environment, MFA_POLICY_VERIFICATION)) {
                    missing.add(MFA_POLICY_VERIFICATION);
                }
                if (!missing.isEmpty()) {
                    throw IdentityModeException.oidcSettingsMissing(
                            missing.stream().sorted().toList());
                }
                yield OIDC;
            }
            default -> throw IdentityModeException.unknown();
        };
    }

    private static boolean present(Environment environment, String setting) {
        String value = environment.getProperty(setting);
        return value != null && !value.isBlank();
    }
}
