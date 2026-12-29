package gy.gov.moh.nphrl.labplatform.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.ControlLevel;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.KitControl;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.KitQc;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.LimitControl;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.LimitQc;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.NumericQc;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.QcTest;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.Side;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The config module's QC configuration API (S1.10): the loaded {@code qc} sections with the test ids from the
 * database, only for the departments the current scope can see, and fail closed without a scope.
 */
class QcConfigDirectoryIT extends DepartmentIsolationIT {

    @Autowired
    private QcConfigDirectory qcConfig;

    @Test
    void theSystemScopeSeesTheQcConfigurationOfBothDepartments() {
        List<QcTest> tests = AccessContextHolder.callInSystemScope("qc-config-test", qcConfig::findAll);

        assertThat(tests)
                .extracting(QcTest::departmentCode, QcTest::testCode)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("haem-chem", "haemoglobin"),
                        org.assertj.core.groups.Tuple.tuple("haem-chem", "wbc"),
                        org.assertj.core.groups.Tuple.tuple("haem-chem", "glucose"),
                        org.assertj.core.groups.Tuple.tuple("haem-chem", "creatinine"),
                        org.assertj.core.groups.Tuple.tuple("serology", "dengue_igm"),
                        org.assertj.core.groups.Tuple.tuple("serology", "hiv_rapid"),
                        org.assertj.core.groups.Tuple.tuple("serology", "syphilis_rpr"),
                        // S3.13 U4a3 (D107): appended, so the entries before it keep their positions.
                        org.assertj.core.groups.Tuple.tuple("serology", "hiv_elisa"));
        NumericQc glucose = (NumericQc) tests.get(2);
        assertThat(glucose.departmentId()).isEqualTo(HAEM_CHEM);
        assertThat(glucose.testDefinitionId()).isEqualTo(testId(HAEM_CHEM, "glucose"));
        assertThat(glucose.unit()).isEqualTo("mmol/L");
        assertThat(glucose.displayDecimals()).isEqualTo(1);
        // S2.16: the plausible range of the current form's value field.
        assertThat(glucose.plausibleRange())
                .isEqualTo(new NumericRanges.Range(new BigDecimal("0.5"), new BigDecimal("60.0")));
        assertThat(glucose.levels())
                .containsExactly(
                        new ControlLevel(1, "GLU-L1-2611", new BigDecimal("5.0"), new BigDecimal("0.15")),
                        new ControlLevel(2, "GLU-L2-2611", new BigDecimal("15.0"), new BigDecimal("0.4")));
        // S2.15 (D61): haematology has a third control level.
        NumericQc haemoglobin = (NumericQc) tests.get(0);
        assertThat(haemoglobin.levels()).extracting(ControlLevel::level).containsExactly(1, 2, 3);
        assertThat(haemoglobin.levels().get(2))
                .isEqualTo(new ControlLevel(3, "HGB-L3-2611", new BigDecimal("17.5"), new BigDecimal("0.3")));
        KitQc dengue = (KitQc) tests.get(4);
        assertThat(dengue.testDefinitionId()).isEqualTo(testId(SEROLOGY, "dengue_igm"));
        assertThat(dengue.controls())
                .containsExactly(
                        new KitControl("Positive control", "POSITIVE"), new KitControl("Negative control", "NEGATIVE"));
        KitQc hiv = (KitQc) tests.get(5);
        assertThat(hiv.testDefinitionId()).isEqualTo(testId(SEROLOGY, "hiv_rapid"));
        assertThat(hiv.controls())
                .containsExactly(
                        new KitControl("Positive control", "POSITIVE"), new KitControl("Negative control", "NEGATIVE"));
        // S3.13 U4a3 (D107): the HIV Ag/Ab ELISA's limit controls, with the unit, decimals and range of its form's
        // OD field (the test itself is qualitative and has no unit).
        LimitQc elisa = (LimitQc) tests.get(7);
        assertThat(elisa.departmentId()).isEqualTo(SEROLOGY);
        assertThat(elisa.testDefinitionId()).isEqualTo(testId(SEROLOGY, "hiv_elisa"));
        assertThat(elisa.unit()).isEqualTo("OD");
        assertThat(elisa.displayDecimals()).isEqualTo(3);
        assertThat(elisa.plausibleRange()).isEqualTo(new NumericRanges.Range(BigDecimal.ZERO, new BigDecimal("4")));
        assertThat(elisa.controls())
                .extracting(LimitControl::level, LimitControl::name, LimitControl::lot, LimitControl::side)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(1, "Negative control mean", "HIVE-2611", Side.BELOW),
                        org.assertj.core.groups.Tuple.tuple(2, "Highest negative control", "HIVE-2611", Side.BELOW),
                        org.assertj.core.groups.Tuple.tuple(3, "Antibody positive control", "HIVE-2611", Side.ABOVE),
                        org.assertj.core.groups.Tuple.tuple(4, "Antigen positive control", "HIVE-2611", Side.ABOVE));
        assertThat(elisa.controls())
                .extracting(LimitControl::limit)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(
                        new BigDecimal("0.150"),
                        new BigDecimal("0.170"),
                        new BigDecimal("0.900"),
                        new BigDecimal("0.900"));
        assertThat(tests)
                .as("retired tests get no QC (S2.15)")
                .extracting(QcTest::testCode)
                .doesNotContain("dengue_ns1", "hiv_screen");
    }

    @Test
    void aDepartmentUserSeesOnlyTheirDepartmentsQcConfiguration() {
        List<QcTest> tests;
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(SEROLOGY_ENTRY))) {
            tests = qcConfig.findAll();
        }

        assertThat(tests)
                .isNotEmpty()
                .allSatisfy(test -> assertThat(test.departmentId()).isEqualTo(SEROLOGY));
    }

    @Test
    void failsClosedWithoutAScope() {
        assertThatThrownBy(qcConfig::findAll).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> qcConfig.find(SEROLOGY, "hiv_elisa")).isInstanceOf(IllegalStateException.class);
    }

    /**
     * Codex review of S3.13 U4a (part 1): one test's QC configuration by department and test code, equal to its entry
     * in {@link QcConfigDirectory#findAll()}, under the same access rule: another department's user gets nothing.
     */
    @Test
    void oneTestIsFoundDirectlyUnderTheSameAccessRule() {
        List<QcTest> all = AccessContextHolder.callInSystemScope("qc-config-test", qcConfig::findAll);
        for (QcTest expected : all) {
            assertThat(AccessContextHolder.callInSystemScope(
                            "qc-config-test", () -> qcConfig.find(expected.departmentId(), expected.testCode())))
                    .as("%s %s", expected.departmentCode(), expected.testCode())
                    .contains(expected);
        }

        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(SEROLOGY_ENTRY))) {
            assertThat(qcConfig.find(SEROLOGY, "hiv_elisa")).get().isInstanceOf(LimitQc.class);
            assertThat(qcConfig.find(SEROLOGY, "no_such_test")).isEmpty();
            assertThat(qcConfig.find(SEROLOGY, "glucose"))
                    .as("a test of another department, named under this one")
                    .isEmpty();
            assertThat(qcConfig.find(SEROLOGY, "dengue_ns1"))
                    .as("a retired test has no QC (S2.15)")
                    .isEmpty();
        }
        try (AccessContextHolder.OpenScope scope =
                AccessContextHolder.openUserScope(accessContextOf(HAEM_CHEM_ENTRY))) {
            assertThat(qcConfig.find(SEROLOGY, "hiv_elisa"))
                    .as("another department's user cannot read it")
                    .isEmpty();
            assertThat(qcConfig.find(HAEM_CHEM, "glucose")).get().isInstanceOf(NumericQc.class);
            assertThat(qcConfig.find(UUID.randomUUID(), "glucose"))
                    .as("an unknown department")
                    .isEmpty();
        }
    }

    private UUID testId(UUID department, String code) {
        return jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = :code")
                .param("department", department)
                .param("code", code)
                .query(UUID.class)
                .single();
    }
}
