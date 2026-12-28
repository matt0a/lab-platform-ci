package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.DepartmentFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.FormVersion;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.QcTestFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.TestFile;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * Provides {@link QcConfigDirectory} from the loaded configuration files ({@link ConfigCatalog}) and the test
 * definitions in the database. Departments the current scope cannot see are left out.
 */
@Service
class QcConfigDirectoryAdapter implements QcConfigDirectory {

    private final ConfigCatalog catalog;
    private final DepartmentRepository departments;
    private final TestDefinitionRepository tests;

    QcConfigDirectoryAdapter(ConfigCatalog catalog, DepartmentRepository departments, TestDefinitionRepository tests) {
        this.catalog = catalog;
        this.departments = departments;
        this.tests = tests;
    }

    @Override
    @Transactional(readOnly = true)
    public List<QcTest> findAll() {
        AccessContext access = AccessContextHolder.require();
        ConfigFiles files = catalog.files()
                .orElseThrow(() -> new IllegalStateException("The department configuration has not been loaded."));
        List<QcTest> all = new ArrayList<>();
        for (DepartmentFile file : files.departments()) {
            Department department = departments
                    .findByCode(file.code())
                    .orElseThrow(() -> new IllegalStateException("A configured department is missing."));
            if (!access.canSeeDepartment(department.getId())) {
                continue;
            }
            for (QcTestFile qc : file.qc()) {
                all.add(toQcTest(department, file, qc));
            }
        }
        return List.copyOf(all);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<QcTest> find(UUID departmentId, String testCode) {
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(testCode, "testCode");
        AccessContext access = AccessContextHolder.require();
        ConfigFiles files = catalog.files()
                .orElseThrow(() -> new IllegalStateException("The department configuration has not been loaded."));
        // The same rule as findAll: a department the scope cannot see has no QC configuration for it.
        if (!access.canSeeDepartment(departmentId)) {
            return Optional.empty();
        }
        Optional<Department> department = departments.findById(departmentId);
        if (department.isEmpty()) {
            return Optional.empty();
        }
        for (DepartmentFile file : files.departments()) {
            if (!file.code().equals(department.get().getCode())) {
                continue;
            }
            for (QcTestFile qc : file.qc()) {
                if (qc.test().equals(testCode)) {
                    return Optional.of(toQcTest(department.get(), file, qc));
                }
            }
        }
        return Optional.empty();
    }

    private QcTest toQcTest(Department department, DepartmentFile file, QcTestFile qc) {
        TestDefinition test = tests.findByDepartmentIdAndCode(department.getId(), qc.test())
                .orElseThrow(() -> new IllegalStateException("A configured test is missing from the database."));
        TestFile testFile = file.test(qc.test())
                .orElseThrow(() -> new IllegalStateException("A QC entry names a test missing from its file."));
        if (!qc.limitControls().isEmpty()) {
            return limitQc(department, test, testFile, qc);
        }
        if (qc.levels().isEmpty()) {
            return new KitQc(
                    department.getId(),
                    department.getCode(),
                    test.getId(),
                    test.getCode(),
                    qc.kitControls().stream()
                            .map(control -> new KitControl(control.name(), control.expected()))
                            .toList());
        }
        return new NumericQc(
                department.getId(),
                department.getCode(),
                test.getId(),
                test.getCode(),
                test.getUnit(),
                test.getDisplayDecimals(),
                // The loader refused a numeric QC test whose current form has no plausible range (S2.16).
                testFile.current().plausibleRange(),
                qc.levels().stream()
                        .map(level -> new ControlLevel(level.level(), level.lot(), level.mean(), level.sd()))
                        .toList());
    }

    /**
     * A qualitative test's limit controls (S3.13 U4a, D107). The test has no unit (it is qualitative), so the unit,
     * display decimals and plausible range are those of the value field in its current form version, which the loader
     * has checked (a number with {@code x-unit}, {@code x-decimals}, {@code minimum} and {@code maximum}).
     */
    private static LimitQc limitQc(Department department, TestDefinition test, TestFile testFile, QcTestFile qc) {
        FormVersion form = testFile.current();
        JsonNode value = form.schema().path("properties").path(testFile.valueField());
        return new LimitQc(
                department.getId(),
                department.getCode(),
                test.getId(),
                test.getCode(),
                value.path("x-unit").asString(),
                value.path("x-decimals").intValue(),
                form.plausibleRange(),
                qc.limitControls().stream()
                        .map(control -> new LimitControl(
                                control.level(), control.name(), control.lot(), control.side(), control.limit()))
                        .toList());
    }
}
