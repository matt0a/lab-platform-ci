package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** The gate under {@code test,ci}: open, and the load is synthetic (S5.10a); see {@link ImportGateCase}. */
@SpringBootTest(properties = {ImportGateCase.DAILY_PURGE, ImportGateCase.DAILY_RETENTION})
@ActiveProfiles({"test", "ci"})
class ImportGateCiIT extends ImportGateCase {

    @Test
    void theGateIsOpenAndTheLoadIsSynthetic() throws Exception {
        assertThat(environment.getActiveProfiles()).containsExactlyInAnyOrder("test", "ci");
        assertAdmitted(true);
    }
}
