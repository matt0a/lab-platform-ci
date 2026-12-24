package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Registered samples. Department-scoped by the Hibernate department filter; callers also pass the authorised department
 * explicitly or check the loaded sample's department.
 */
public interface SampleRepository extends JpaRepository<Sample, UUID> {

    /** A sample by accession number within one department (another department's sample is "not found"). */
    Optional<Sample> findByDepartmentIdAndAccessionNo(UUID departmentId, String accessionNo);

    /** A sample by accession number among the departments the current scope can see (department filter). */
    Optional<Sample> findByAccessionNo(String accessionNo);

    /**
     * The coded patient of a sample, reached only through the (department-filtered) sample: patients are shared
     * and have no department of their own, so there is no other way to load one by id (plan §2.3).
     */
    @Query("select p from Sample s join Patient p on p.id = s.patientId where s.id = :sampleId")
    Optional<Patient> findPatientOfSample(@Param("sampleId") UUID sampleId);
}
