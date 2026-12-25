package gy.gov.moh.nphrl.labplatform.results.internal;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/** Components of multi-part results (unused by the MVP demo tests). */
public interface ResultComponentRepository extends JpaRepository<ResultComponent, UUID> {

    List<ResultComponent> findByResultIdOrderByDisplayOrder(UUID resultId);
}
