package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The two department lock keys of plan 5c (o) (S5.3): the staging lock and the apply lock are different keys for the
 * same department (a path never takes both, so an upload and an accept never wait for each other), each key belongs to
 * one department, and a key holds the department id and nothing else.
 */
class ImportLocksTest {

    private static final UUID HAEM_CHEM = UUID.fromString("01900000-0000-7000-8000-000000000101");
    private static final UUID SEROLOGY = UUID.fromString("01900000-0000-7000-8000-000000000102");

    @Test
    void theStagingAndApplyKeysAreTheirPrefixAndTheDepartmentId() {
        assertThat(ImportLocks.stagingKey(HAEM_CHEM)).isEqualTo("import-stage:" + HAEM_CHEM);
        assertThat(ImportLocks.applyKey(HAEM_CHEM)).isEqualTo("import-apply:" + HAEM_CHEM);
    }

    @Test
    void theKeysDifferBetweenTheTwoLocksAndBetweenDepartments() {
        assertThat(ImportLocks.stagingKey(HAEM_CHEM)).isNotEqualTo(ImportLocks.applyKey(HAEM_CHEM));
        assertThat(ImportLocks.stagingKey(HAEM_CHEM)).isNotEqualTo(ImportLocks.stagingKey(SEROLOGY));
        assertThat(ImportLocks.applyKey(HAEM_CHEM)).isNotEqualTo(ImportLocks.applyKey(SEROLOGY));
        assertThatThrownBy(() -> ImportLocks.stagingKey(null)).isInstanceOf(NullPointerException.class);
    }
}
