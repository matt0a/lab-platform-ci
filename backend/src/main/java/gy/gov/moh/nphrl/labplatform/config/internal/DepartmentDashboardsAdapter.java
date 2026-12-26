package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The config module's {@link DepartmentDashboards}, from the department files installed by the last load
 * ({@link ConfigCatalog#files()}). A department the current scope cannot see is answered empty, before anything is
 * read.
 */
@Service
class DepartmentDashboardsAdapter implements DepartmentDashboards {

    private final DepartmentRepository departments;
    private final ConfigCatalog catalog;

    DepartmentDashboardsAdapter(DepartmentRepository departments, ConfigCatalog catalog) {
        this.departments = departments;
        this.catalog = catalog;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Dashboard> forDepartment(UUID departmentId) {
        Objects.requireNonNull(departmentId, "departmentId");
        if (!AccessContextHolder.require().canSeeDepartment(departmentId)) {
            return Optional.empty();
        }
        ConfigFiles files = catalog.files()
                .orElseThrow(() -> new IllegalStateException("The department configuration has not been loaded."));
        return departments
                .findById(departmentId)
                .flatMap(department -> files.department(department.getCode()))
                .map(ConfigFiles.DepartmentFile::dashboard);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hubPanel(UUID departmentId) {
        Objects.requireNonNull(departmentId, "departmentId");
        ConfigFiles files = catalog.files()
                .orElseThrow(() -> new IllegalStateException("The department configuration has not been loaded."));
        return departments
                .findById(departmentId)
                .flatMap(department -> files.department(department.getCode()))
                .map(ConfigFiles.DepartmentFile::hubPanel)
                .orElse(true);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean qcConfigured(UUID departmentId) {
        Objects.requireNonNull(departmentId, "departmentId");
        return departments
                .findById(departmentId)
                .map(department -> qcConfiguredFor(department.getCode()))
                .orElse(false);
    }

    /**
     * Whether the department with this code has QC configured: at least one {@code qc} test in its configuration file;
     * false when it has no file. The one source for the hub's {@code NOT_CONFIGURED} ({@link #qcConfigured(UUID)}) and
     * the department list's {@code qcConfigured} (S3.6a). Reads the loaded configuration only, no database row, so it
     * needs no transaction; not final, so a call through the Spring proxy reaches this bean.
     */
    boolean qcConfiguredFor(String code) {
        Objects.requireNonNull(code, "code");
        ConfigFiles files = catalog.files()
                .orElseThrow(() -> new IllegalStateException("The department configuration has not been loaded."));
        return files.department(code).map(file -> !file.qc().isEmpty()).orElse(false);
    }
}
