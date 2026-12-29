package gy.gov.moh.nphrl.labplatform.results.internal;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * The susceptibility results of culture isolates (S3b.13); department-filtered like every department-owned entity.
 */
public interface ResultIsolateSusceptibilityRepository extends JpaRepository<ResultIsolateSusceptibility, UUID> {

    List<ResultIsolateSusceptibility> findByIsolateIdInOrderByIsolateIdAscAntibioticCodeAsc(
            Collection<UUID> isolateIds);
}
