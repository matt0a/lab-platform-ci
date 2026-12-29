package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * The gate under {@code test,prod,ci}: closed, {@code prod} wins (S5.10a, (d)); see {@link ImportGateCase}. With
 * {@code prod} active the context states the {@code oidc} identity mode (M3.9 refuses {@code local} there).
 */
@SpringBootTest(
        properties = {
            ImportGateCase.DAILY_PURGE,
            ImportGateCase.DAILY_RETENTION,
            ImportGateCase.OIDC_MODE,
            ImportGateCase.NO_SEED_PASSWORD,
            ImportGateCase.OIDC_ISSUER,
            ImportGateCase.OIDC_CLIENT,
            ImportGateCase.OIDC_ORIGIN,
            ImportGateCase.OIDC_FRESH,
            ImportGateCase.OIDC_LOGOUT,
            ImportGateCase.REAL_INSTALLATION
        })
@ActiveProfiles({"test", "prod", "ci"})
class ImportGateProdAndCiIT extends ImportGateCase {

    @Test
    void prodClosesTheGateThoughCiIsActive() throws Exception {
        assertThat(environment.getActiveProfiles()).containsExactlyInAnyOrder("test", "prod", "ci");
        assertThat(environment.getProperty("labplatform.identity.mode")).isEqualTo("oidc");
        assertClosed();
    }
}
