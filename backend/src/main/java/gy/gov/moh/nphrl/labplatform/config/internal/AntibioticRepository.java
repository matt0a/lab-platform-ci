package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** Antibiotics (V32): reference data, not department-owned, so not filtered by department. Keyed by code. */
interface AntibioticRepository extends JpaRepository<Antibiotic, String> {

    /**
     * Every antibiotic that came from a release ({@code release_id} not null), active and retired: the target list of a
     * reference from another kind (the loader's shared reference check; M6.7, rows 7 and 9: a card's antibiotic entries
     * and exclusions).
     */
    List<Antibiotic> findByReleaseIdIsNotNull();
}
