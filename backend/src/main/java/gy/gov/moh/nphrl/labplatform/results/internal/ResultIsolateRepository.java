package gy.gov.moh.nphrl.labplatform.results.internal;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/** The isolates of Microbiology culture results (S3b.4); department-filtered like every department-owned entity. */
public interface ResultIsolateRepository extends JpaRepository<ResultIsolate, UUID> {

    List<ResultIsolate> findByResultIdOrderByPosition(UUID resultId);
}
