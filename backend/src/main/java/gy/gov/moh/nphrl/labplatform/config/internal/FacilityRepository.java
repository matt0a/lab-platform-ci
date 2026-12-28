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

    /** The facilities that came from a release (never the seed's made-up ones): the code maps' row 13 (M6.8). */
    List<Facility> findByReleaseIdIsNotNull();
}
