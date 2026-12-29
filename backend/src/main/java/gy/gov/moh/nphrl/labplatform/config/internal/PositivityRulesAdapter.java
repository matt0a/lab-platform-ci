package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.PositivityRules;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The config module's {@link PositivityRules}, from the {@link ConfigCatalog} (department files loaded at startup). */
@Service
class PositivityRulesAdapter implements PositivityRules {

    private final DepartmentRepository departments;
    private final ConfigCatalog catalog;

    PositivityRulesAdapter(DepartmentRepository departments, ConfigCatalog catalog) {
        this.departments = departments;
        this.catalog = catalog;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PositivityRule> forTest(UUID departmentId, UUID testDefinitionId) {
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(testDefinitionId, "testDefinitionId");
        if (!AccessContextHolder.require().canSeeDepartment(departmentId)) {
            return Optional.empty();
        }
        return departments
                .findById(departmentId)
                .flatMap(department -> catalog.department(department).tests().stream()
                        .filter(test -> test.id().equals(testDefinitionId))
                        .findFirst())
                .map(test -> new PositivityRule(test.positiveValues(), test.excludeFromPositivityDenominator()));
    }
}
