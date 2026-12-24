package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/** Departments (reference data, not department-scoped: the list a user may see is filtered by the service). */
public interface DepartmentRepository extends JpaRepository<Department, UUID> {

    Optional<Department> findByCode(String code);
}
