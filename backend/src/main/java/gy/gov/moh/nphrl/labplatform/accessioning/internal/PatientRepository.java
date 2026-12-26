package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * Coded patients. Looked up only by exact code at sample registration (create or reuse); there is deliberately no
 * listing or search method (plan §2.3: no endpoint lists patients). A plain {@link Repository} declaring only these
 * methods, not a {@code JpaRepository}: patients are shared across departments and not department-filtered, so
 * no {@code findAll}, {@code findAllById} or {@code findById} path exists that could list or probe them.
 */
public interface PatientRepository extends Repository<Patient, UUID> {

    /** Inserts a new patient (the entity is immutable). */
    Patient save(Patient patient);

    /** {@link #save} followed by a flush, so constraint violations surface immediately. */
    Patient saveAndFlush(Patient patient);

    /** Flushes pending inserts. */
    void flush();

    /** The patient with exactly this code (create-or-reuse at sample registration). */
    Optional<Patient> findByPatientCode(String patientCode);
}
