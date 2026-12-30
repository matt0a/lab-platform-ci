package gy.gov.moh.nphrl.labplatform.results.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.shared.Provenances;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * {@link AstResult#letter} makes the old letters entity's checks (main-application plan, stage 7, Erratum 1 to section
 * 5f, Y19 and Y22: step M7.6c): a letter other than S, I or R and an antibiotic code that is missing or not an
 * upper-case code are refused, each naming the field and no value; an accepted letter takes its test's department. A
 * unit test: no database, no save (the database's {@code ast_result_category_check} is {@code AstSchemaIT}'s). All
 * data is synthetic.
 */
class AstResultTest {

    private static final UUID MICRO = SeededDepartments.MICRO_ID;

    @Test
    void aLetterOtherThanSIOrRIsRefused() {
        AstTest test = lettersTest();

        assertThatThrownBy(() -> AstResult.letter(UUID.randomUUID(), "CIP", "SDD", Provenances.SYNTHETIC, test))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("interpretation must be S, I or R");
    }

    @Test
    void aLowerCaseAntibioticCodeIsRefused() {
        AstTest test = lettersTest();

        assertThatThrownBy(() -> AstResult.letter(UUID.randomUUID(), "cip", "S", Provenances.SYNTHETIC, test))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("antibiotic code must be an upper-case code");
    }

    @Test
    void aMissingAntibioticCodeIsRefused() {
        AstTest test = lettersTest();

        assertThatThrownBy(() -> AstResult.letter(UUID.randomUUID(), null, "S", Provenances.SYNTHETIC, test))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("antibiotic code must be an upper-case code");
    }

    @Test
    void anAcceptedLetterTakesItsTestsDepartment() {
        AstTest test = lettersTest();
        UUID letterId = UUID.randomUUID();

        AstResult row = AstResult.letter(letterId, "CIP", "S", Provenances.REAL, test);

        assertThat(row.getDepartmentId()).isEqualTo(MICRO);
        assertThat(row.getAstTestId()).isEqualTo(test.getId());
        assertThat(row.getId()).isEqualTo(letterId);
        assertThat(row.getAntibioticCode()).isEqualTo("CIP");
        assertThat(row.getCategory()).isEqualTo("S");
        assertThat(row.getOutcome()).isEqualTo(AstResult.Outcome.TESTED);
        assertThat(row.getMethod()).isEqualTo(AstResult.Method.NOT_RECORDED);
        assertThat(row.getReported()).isEqualTo(AstResult.Reported.REPORTED);
        assertThat(row.isSynthetic()).as("the letter's flag").isFalse();
        assertThat(row.isNew()).as("a save inserts").isTrue();
    }

    /**
     * A Microbiology letters test through its factory, of a synthetic isolate given its id, its department and its flag by
     * reflection (an isolate has them once it is saved with its result; no save here).
     */
    private static AstTest lettersTest() {
        ResultIsolate isolate = new ResultIsolate();
        ReflectionTestUtils.setField(isolate, "id", UUID.randomUUID());
        ReflectionTestUtils.setField(isolate, "departmentId", MICRO);
        ReflectionTestUtils.setField(isolate, "provenance", Provenances.SYNTHETIC);
        return AstTest.formLetters(
                isolate, UUID.randomUUID(), Instant.parse("2026-11-16T14:00:00Z"), UUID.randomUUID());
    }
}
