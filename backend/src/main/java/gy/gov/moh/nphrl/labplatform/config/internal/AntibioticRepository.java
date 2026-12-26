package gy.gov.moh.nphrl.labplatform.config.internal;

import org.springframework.data.jpa.repository.JpaRepository;

/** Antibiotics (V32): reference data, not department-owned, so not filtered by department. Keyed by code. */
interface AntibioticRepository extends JpaRepository<Antibiotic, String> {}
