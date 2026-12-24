package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Root;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.NoRepositoryBean;
import org.springframework.data.repository.Repository;

/**
 * Test-only classes for {@code QcReadinessArchitectureTest} (plan S2.5, review round 3): for every way of reading QC
 * evaluations (native SQL, plain, schema-qualified or quoted, in strings and text blocks; JPQL/HQL; Criteria; a Spring
 * Data repository of {@link QcRun} or {@link QcMeasurement} under any name) one reader without {@link QcReadiness},
 * which the rule must catch, and one with it, which the rule must accept. Plus classes that are not readers: an
 * operation-kind code, a repository writer, and a repository of another entity. None of them is ever run; the
 * repositories carry {@link NoRepositoryBean}, so Spring Data never instantiates them.
 */
public final class QcReadinessRuleFixtures {

    private QcReadinessRuleFixtures() {}

    // ---- native SQL ----

    /** Plain table name in a string constant. */
    public static final class UnguardedPlainSql {
        static final String SQL = "SELECT status FROM qc_run WHERE department_id = ANY(:allowed)";

        String sql() {
            return SQL;
        }
    }

    /** Schema-qualified table name in a text block. */
    public static final class UnguardedQualifiedSqlTextBlock {
        static final String SQL = """
                SELECT q.status, q.review_state
                  FROM public.qc_run q
                 WHERE q.department_id = ANY(:allowed)
                """;

        String sql() {
            return SQL;
        }
    }

    /** Quoted table name after a JOIN, in a text block. */
    public static final class UnguardedQuotedSqlTextBlock {
        static final String SQL = """
                SELECT m.violations
                  FROM qc_lot l
                  JOIN "qc_measurement" m ON m.qc_lot_id = l.id
                """;

        String sql() {
            return SQL;
        }
    }

    /** Quoted schema and table, after a comma (an old-style join). */
    public static final class UnguardedQuotedQualifiedSqlAfterComma {
        static final String SQL = "SELECT m.z_score FROM qc_lot l, \"public\".\"qc_measurement\" m";

        String sql() {
            return SQL;
        }
    }

    /** A guarded native SQL reader (qualified, in a text block). */
    public static final class GuardedNativeSqlTextBlock {
        static final String SQL = """
                SELECT count(*) FROM public."qc_run" q
                """;

        private final QcReadiness readiness;

        GuardedNativeSqlTextBlock(QcReadiness readiness) {
            this.readiness = readiness;
        }

        String sql() {
            readiness.requireReady();
            return SQL;
        }
    }

    // ---- JPQL / HQL ----

    public static final class UnguardedJpql {
        static final String JPQL = "select r.status from QcRun r where r.departmentId = :department";

        String jpql() {
            return JPQL;
        }
    }

    /** Fully qualified entity name after a JOIN. */
    public static final class UnguardedQualifiedJpqlJoin {
        static final String JPQL =
                "select l.id from QcLot l join gy.gov.moh.nphrl.labplatform.qc.internal.QcMeasurement m"
                        + " on m.qcLotId = l.id";

        String jpql() {
            return JPQL;
        }
    }

    public static final class GuardedJpql {
        static final String JPQL = "select m.violations from QcMeasurement m";

        private final QcReadiness readiness;

        GuardedJpql(QcReadiness readiness) {
            this.readiness = readiness;
        }

        String jpql() {
            readiness.requireReady();
            return JPQL;
        }
    }

    // ---- Criteria ----

    public static final class UnguardedCriteria {
        private final EntityManager entityManager;

        UnguardedCriteria(EntityManager entityManager) {
            this.entityManager = entityManager;
        }

        List<QcMeasurement> all() {
            CriteriaBuilder builder = entityManager.getCriteriaBuilder();
            CriteriaQuery<QcMeasurement> query = builder.createQuery(QcMeasurement.class);
            Root<QcMeasurement> root = query.from(QcMeasurement.class);
            return entityManager.createQuery(query.select(root)).getResultList();
        }
    }

    /** An entity read by id through the entity manager (no query text at all). */
    public static final class UnguardedEntityManagerFind {
        private final EntityManager entityManager;

        UnguardedEntityManagerFind(EntityManager entityManager) {
            this.entityManager = entityManager;
        }

        QcRun run(UUID id) {
            return entityManager.find(QcRun.class, id);
        }
    }

    public static final class GuardedCriteria {
        private final EntityManager entityManager;
        private final QcReadiness readiness;

        GuardedCriteria(EntityManager entityManager, QcReadiness readiness) {
            this.entityManager = entityManager;
            this.readiness = readiness;
        }

        List<QcRun> all() {
            readiness.requireReady();
            CriteriaQuery<QcRun> query = entityManager.getCriteriaBuilder().createQuery(QcRun.class);
            return entityManager
                    .createQuery(query.select(query.from(QcRun.class)))
                    .getResultList();
        }
    }

    // ---- repositories, found by their domain type ----

    /** A repository of {@link QcRun} under a name the rule has never heard of. */
    @NoRepositoryBean
    public interface RunArchive extends Repository<QcRun, UUID> {
        List<QcRun> findByDepartmentId(UUID departmentId);
    }

    /** A repository of {@link QcMeasurement} that a writer only saves through. */
    @NoRepositoryBean
    public interface MeasurementStore extends CrudRepository<QcMeasurement, UUID> {}

    /** A repository of another entity: not a QC evaluation read. */
    @NoRepositoryBean
    public interface LotArchive extends Repository<QcLot, UUID> {
        List<QcLot> findByDepartmentId(UUID departmentId);
    }

    /** A repository of another entity whose own query reads QC runs (as {@code QcBackfillProgressRepository} does). */
    @NoRepositoryBean
    public interface LotQueries extends Repository<QcLot, UUID> {
        @org.springframework.data.jpa.repository.Query("select r.id from QcRun r where r.departmentId = :department")
        List<UUID> runIds(UUID department);
    }

    public static final class UnguardedRepositoryReader {
        private final RunArchive runs;

        UnguardedRepositoryReader(RunArchive runs) {
            this.runs = runs;
        }

        int count(UUID department) {
            return runs.findByDepartmentId(department).size();
        }
    }

    public static final class UnguardedCrudRepositoryReader {
        private final MeasurementStore measurements;

        UnguardedCrudRepositoryReader(MeasurementStore measurements) {
            this.measurements = measurements;
        }

        long count() {
            return measurements.count();
        }
    }

    public static final class UnguardedQueryRepositoryReader {
        private final LotQueries lots;

        UnguardedQueryRepositoryReader(LotQueries lots) {
            this.lots = lots;
        }

        int runs(UUID department) {
            return lots.runIds(department).size();
        }
    }

    public static final class GuardedRepositoryReader {
        private final RunArchive runs;
        private final QcReadiness readiness;

        GuardedRepositoryReader(RunArchive runs, QcReadiness readiness) {
            this.runs = runs;
            this.readiness = readiness;
        }

        int count(UUID department) {
            readiness.requireReady();
            return runs.findByDepartmentId(department).size();
        }
    }

    // ---- not readers ----

    /** Saves through a QC repository and reads nothing. */
    public static final class RepositoryWriterOnly {
        private final MeasurementStore measurements;

        RepositoryWriterOnly(MeasurementStore measurements) {
            this.measurements = measurements;
        }

        void store(QcMeasurement measurement) {
            measurements.save(measurement);
        }
    }

    /** Reads a repository of another entity. */
    public static final class OtherEntityReader {
        private final LotArchive lots;

        OtherEntityReader(LotArchive lots) {
            this.lots = lots;
        }

        int count(UUID department) {
            return lots.findByDepartmentId(department).size();
        }
    }

    /** Names {@code qc_run} as an operation kind, as {@code OperationKind} does (no SQL). */
    public static final class OperationKindLike {
        static final String KIND = "qc_run";

        static final String MESSAGE = "must be sample, result or qc_run";

        static final String DOC = "the key of a qc_run save (POST /api/v1/operations, kind qc_run)";

        List<String> codes() {
            return List.of(KIND, MESSAGE, DOC);
        }
    }

    /** Names the entity type only in identifiers and descriptors (QcRunKey, QcRunStatus), never as a query source. */
    public static final class EntityNamesWithoutQueries {
        static final String TEXT = "QcRunKey and QcRunStatus come from the QcRun of a run";

        String text() {
            return TEXT;
        }
    }
}
