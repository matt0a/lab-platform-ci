package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * The gate with no synthetic profile ({@code test} alone) and the setting on: admitted, and the load is not synthetic
 * (S5.10a); see {@link ImportGateCase}.
 */
@SpringBootTest(properties = ImportGateCase.OPEN)
class ImportGateNoSyntheticProfileOpenedIT extends ImportGateCase {

    @Test
    void theSettingAdmitsTheUploadAndItsLoadIsNotSynthetic() throws Exception {
        assertThat(environment.getActiveProfiles()).containsExactly("test");
        assertAdmitted(false);
    }
}
