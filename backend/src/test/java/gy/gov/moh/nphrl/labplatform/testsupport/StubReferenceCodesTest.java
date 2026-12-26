package gy.gov.moh.nphrl.labplatform.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes;
import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes.CodeKind;
import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes.CodeSystem;
import org.junit.jupiter.api.Test;

/** The test-only stub of the code maps (stage 6, M6.8a) maps nothing, for every kind and system. */
class StubReferenceCodesTest {

    @Test
    void everythingIsUnmappedAndNothingHasAnOutsideCode() {
        StubReferenceCodes stub = new StubReferenceCodes();
        for (CodeKind kind : CodeKind.values()) {
            for (CodeSystem system : CodeSystem.values()) {
                assertThat(stub.resolve(kind, system, "AMP")).isInstanceOf(ReferenceCodes.Resolution.Unmapped.class);
                assertThat(stub.resolve(kind, system, null)).isInstanceOf(ReferenceCodes.Resolution.Unmapped.class);
                assertThat(stub.external(kind, system, "AMP")).isEmpty();
            }
        }
        assertThat(stub.currentMapRelease()).isNull();
    }

    /** The two enums of 5e (g) as written there: each code list names its release kind, both expert lists one. */
    @Test
    void eachCodeKindNamesItsReleaseKindAndTheSystemsAreTheFour() {
        assertThat(CodeKind.values())
                .extracting(CodeKind::name, kind -> kind.releaseKind().fileStem())
                .containsExactly(
                        tuple("ORGANISM", "organisms"),
                        tuple("ANTIBIOTIC", "antibiotics"),
                        tuple("FACILITY", "facilities"),
                        tuple("AST_CARD", "cards"),
                        tuple("SCREEN_TEST", "screening-tests"),
                        tuple("EXPERT_PHENOTYPE", "expert-vocabulary"),
                        tuple("EXPERT_CONFIDENCE", "expert-vocabulary"));
        assertThat(CodeSystem.values())
                .extracting(Enum::name)
                .containsExactly("VITEK_NAME", "VITEK_CODE", "DISALAB", "WHONET");
    }
}
