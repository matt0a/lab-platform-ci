package gy.gov.moh.nphrl.labplatform.identity.internal;

import com.nimbusds.jwt.proc.BadJWTException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * Signing and validation of the platform's own access tokens (plan §2.5): HS256 with {@code JWT_SECRET}, issuer
 * {@value #ISSUER}, audience {@value #AUDIENCE}. When Cognito arrives only this class (issuer and decoder) and
 * the login screen change.
 *
 * <p>The decoder is pinned to HS256 (an HS384/HS512 or {@code alg=none} token is rejected even when signed with
 * the right key) and requires {@code sub}, {@code iat} and {@code exp}, the issuer and the audience, allowing
 * {@link #CLOCK_SKEW} of clock skew.
 */
@Configuration(proxyBeanMethods = false)
class TokenConfiguration {

    static final String ISSUER = "nphrl-lab-platform";
    static final String AUDIENCE = "nphrl-lab-platform-api";
    static final Duration CLOCK_SKEW = Duration.ofSeconds(30);

    @Bean
    JwtEncoder accessTokenEncoder(JwtProperties properties) {
        return NimbusJwtEncoder.withSecretKey(secretKey(properties))
                .algorithm(MacAlgorithm.HS256)
                .build();
    }

    @Bean
    JwtDecoder accessTokenDecoder(JwtProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(secretKey(properties))
                .macAlgorithm(MacAlgorithm.HS256)
                // Checked on the raw claims: Spring's claim mapping later fills a missing iat with exp - 1 s.
                .jwtProcessorCustomizer(processor -> processor.setJWTClaimsSetVerifier((claims, context) -> {
                    if (claims.getIssueTime() == null) {
                        throw new BadJWTException("Missing iat claim");
                    }
                }))
                .build();
        decoder.setJwtValidator(accessTokenValidator());
        return decoder;
    }

    static OAuth2TokenValidator<Jwt> accessTokenValidator() {
        JwtTimestampValidator timestamps = new JwtTimestampValidator(CLOCK_SKEW);
        timestamps.setAllowEmptyExpiryClaim(false);
        // createDefaultWithValidators keeps these and adds the typ (JWT or absent) and x5t checks.
        return JwtValidators.createDefaultWithValidators(List.of(
                timestamps,
                new JwtIssuerValidator(ISSUER),
                new JwtAudienceValidator(AUDIENCE),
                new JwtClaimValidator<Object>(
                        JwtClaimNames.SUB, subject -> subject instanceof String text && !text.isBlank())));
    }

    private static SecretKey secretKey(JwtProperties properties) {
        properties.requireValidSecret();
        return new SecretKeySpec(properties.jwtSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }
}
