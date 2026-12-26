package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The identity settings (main-application plan M3.9, section 5a (a) to (c)). Bound, not validated here: the rules are
 * {@link IdentityModeGuard}'s, which runs before this record is bound, so a refused value is reported by its fixed text
 * and never by a binding report that could repeat it. In M3.9 nothing reads the {@code oidc} part yet: the client
 * registration comes in M3.15b, and each later step checks what its settings must hold. The client secret
 * ({@code OIDC_CLIENT_SECRET}) joins in M3.15a with the secrets directory's allow-list; the username binding's settings
 * in M3.19.
 *
 * @param mode {@code local} or {@code oidc}; no default
 * @param oidc the provider's settings, used only in {@code oidc} mode
 */
@ConfigurationProperties("labplatform.identity")
public record IdentityProperties(String mode, @DefaultValue Oidc oidc) {

    /**
     * @param issuerUri the provider's issuer (OIDC discovery reads {@code <issuer>/.well-known/openid-configuration})
     * @param clientId the application's client id at the provider
     * @param scopes the scopes asked for
     * @param publicOrigin the origin users open the application at; the redirect URI is built from it, never from the
     *     request
     * @param mfaCheck how the ID token shows the second factor: {@code amr-mfa}, {@code acr-in}, {@code amr-combination}
     *     or {@code provider-enforced} (section 5a (b))
     * @param mfaPolicyVerification with {@code provider-enforced}: the reference to the checklist item recording who
     *     checked the provider's mandatory MFA policy
     * @param freshAuthenticationVerification the reference to the checklist item recording that the provider honours
     *     {@code prompt=login} and {@code max_age=0} and returns {@code auth_time} (section 5a (c))
     * @param logoutStyle {@code rp-initiated}, {@code cognito} or {@code none} (section 5a (c))
     * @param authTimeSkew the tolerance of the {@code auth_time} check (section 5a (c); at most 10 seconds, checked in
     *     M3.16)
     */
    public record Oidc(
            String issuerUri,
            String clientId,
            @DefaultValue("openid") List<String> scopes,
            String publicOrigin,
            @DefaultValue("amr-mfa") String mfaCheck,
            String mfaPolicyVerification,
            String freshAuthenticationVerification,
            String logoutStyle,
            @DefaultValue("PT2S") Duration authTimeSkew) {}
}
