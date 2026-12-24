package gy.gov.moh.nphrl.labplatform.qc.internal;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** QC lots. Department-scoped by the Hibernate department filter from S1.6 in addition to the parameters. */
public interface QcLotRepository extends JpaRepository<QcLot, UUID> {

    List<QcLot> findByDepartmentIdAndTestDefinitionIdOrderByValidFrom(UUID departmentId, UUID testDefinitionId);

    /** Every lot of a department (the QC lots lookup of S2.6a; index qc_lot_department_test_idx). */
    List<QcLot> findByDepartmentId(UUID departmentId);

    /**
     * A visible lot's period of use as stored now, as plain values: unlike {@code findById}, never a copy the
     * persistence context loaded earlier in the transaction (e.g. before the per-test lock). Empty for an unknown
     * lot and for one the scope cannot see.
     */
    @Query("select new gy.gov.moh.nphrl.labplatform.qc.internal.QcLotPeriod(l.id, l.validFrom, l.validTo)"
            + " from QcLot l where l.id = :id")
    Optional<QcLotPeriod> findPeriodById(@Param("id") UUID id);

    /**
     * A visible lot's department, as a plain value without loading the lot (before the per-test lock). Empty for an
     * unknown lot and for one the scope cannot see (department filter). The QC writes then require {@code QC_READ}
     * or {@code QC_ENTER} there before they say anything else about the lot (adversarial review of unit M3-U2).
     */
    @Query("select l.departmentId from QcLot l where l.id = :id")
    Optional<UUID> findDepartmentIdById(@Param("id") UUID id);
}
