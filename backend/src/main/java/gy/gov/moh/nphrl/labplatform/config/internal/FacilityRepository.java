package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/** Facilities (V27): reference data, not department-owned, so not filtered by department. */
interface FacilityRepository extends JpaRepository<Facility, UUID> {

    Optional<Facility> findByCode(String code);

    List<Facility> findAllByOrderByNameAscCodeAsc();

    List<Facility> findByActiveTrueOrderByNameAscCodeAsc();
}
