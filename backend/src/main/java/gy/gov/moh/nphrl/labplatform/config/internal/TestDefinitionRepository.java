package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/** Test definitions. Department-owned: scoped by the department filter, and callers pass the authorised department explicitly. */
public interface TestDefinitionRepository extends JpaRepository<TestDefinition, UUID> {

    Optional<TestDefinition> findByDepartmentIdAndCode(UUID departmentId, String code);

    List<TestDefinition> findByDepartmentIdOrderByCode(UUID departmentId);
}
