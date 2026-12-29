package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/** Form schema versions. Resolved only by (test, version) within an authorised department (plan §2.3). */
public interface FormSchemaRepository extends JpaRepository<FormSchema, UUID> {

    Optional<FormSchema> findByTestDefinitionIdAndVersion(UUID testDefinitionId, int version);

    /** Every stored version of a test, oldest first (the config loader's immutability check). */
    List<FormSchema> findByTestDefinitionIdOrderByVersionAsc(UUID testDefinitionId);

    /** Every form schema version of a department (results list labels: id to version). */
    List<FormSchema> findByDepartmentId(UUID departmentId);
}
