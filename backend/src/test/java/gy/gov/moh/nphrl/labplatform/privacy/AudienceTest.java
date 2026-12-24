package gy.gov.moh.nphrl.labplatform.privacy;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Plan M4.8 (R0): every file that leaves the department is figures-only, whoever made it. */
class AudienceTest {

    @Test
    void leavingTheDepartmentIsFiguresOnly() {
        assertThat(Audience.leavingDepartment()).isEqualTo(Audience.FIGURES_ONLY);
    }

    @Test
    void thereAreExactlyTwoAudiences() {
        assertThat(Audience.values()).containsExactly(Audience.RECORD_READER, Audience.FIGURES_ONLY);
    }
}
