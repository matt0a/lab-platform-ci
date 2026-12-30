package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** Expert-system phenotype wordings (migration R6; stage 6, M6.6): reference data, not department-owned. By code. */
interface ExpertPhenotypeRepository extends JpaRepository<ExpertPhenotype, String> {

    /** Every phenotype wording, ordered by code (the table has no display order). */
    List<ExpertPhenotype> findAllByOrderByCodeAsc();

    /** The phenotypes that came from a release: the code maps' row 16 (M6.8). */
    List<ExpertPhenotype> findByReleaseIdIsNotNull();
}
