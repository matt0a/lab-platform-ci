package gy.gov.moh.nphrl.labplatform;

import gy.gov.moh.nphrl.labplatform.accessioning.internal.SampleRepository;
import gy.gov.moh.nphrl.labplatform.config.internal.FormSchemaRepository;
import gy.gov.moh.nphrl.labplatform.config.internal.TestDefinitionRepository;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.identity.SecondPerson;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcLotRepository;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcMeasurementRepository;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcRunRepository;
import gy.gov.moh.nphrl.labplatform.results.internal.Result;
import gy.gov.moh.nphrl.labplatform.results.internal.ResultComponentRepository;
import gy.gov.moh.nphrl.labplatform.results.internal.ResultIsolateRepository;
import gy.gov.moh.nphrl.labplatform.results.internal.ResultRepository;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.hibernate.Filter;
import org.hibernate.Session;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Test-only beans for the scoping tests (plan step S1.6): a small "scoped service" over the S1.4 entities and a
 * department-scoped endpoint under {@code /api/v1/test-only/scoping}. They live in the test sources only, are not
 * found by component scanning (nested in a {@code @TestConfiguration}) and exist only in contexts that import
 * this class.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import({
    ScopingTestConfiguration.ScopedProbeService.class,
    ScopingTestConfiguration.ScopedProbeController.class,
    ScopingTestConfiguration.CommitGuardProbe.class,
    ScopingTestConfiguration.CommitGuardProbeNested.class,
    ScopingTestConfiguration.CommitGuardProbeController.class
})
public class ScopingTestConfiguration {

    /**
     * Reads every department-owned entity through its repository, as a real service would. Transactions start
     * here, so the department filter is bound from the scope the caller opened.
     */
    public static class ScopedProbeService {

        private final EntityManager entityManager;
        private final Map<String, JpaRepository<?, UUID>> repositories;
        private final ResultRepository results;

        public ScopedProbeService(
                EntityManager entityManager,
                TestDefinitionRepository tests,
                FormSchemaRepository formSchemas,
                SampleRepository samples,
                ResultRepository results,
                ResultComponentRepository components,
                ResultIsolateRepository isolates,
                QcLotRepository lots,
                QcRunRepository runs,
                QcMeasurementRepository measurements) {
            this.entityManager = entityManager;
            this.results = results;
            Map<String, JpaRepository<?, UUID>> byEntity = new LinkedHashMap<>();
            byEntity.put("TestDefinition", tests);
            byEntity.put("FormSchema", formSchemas);
            byEntity.put("Sample", samples);
            byEntity.put("Result", results);
            byEntity.put("ResultComponent", components);
            byEntity.put("ResultIsolate", isolates);
            byEntity.put("QcLot", lots);
            byEntity.put("QcRun", runs);
            byEntity.put("QcMeasurement", measurements);
            this.repositories = Map.copyOf(byEntity);
        }

        /** Entity name to (row id to department id) of every row a list query returns. */
        @Transactional(readOnly = true)
        public Map<String, Map<UUID, UUID>> listAll() {
            return repositories.entrySet().stream()
                    .collect(Collectors.toMap(Map.Entry::getKey, entry -> rows(entry.getValue())));
        }

        /** Entity name to whether load-by-id of the given row returns it. */
        @Transactional(readOnly = true)
        public Map<String, Boolean> findEachById(Map<String, UUID> idsByEntity) {
            return idsByEntity.entrySet().stream()
                    .collect(Collectors.toMap(
                            Map.Entry::getKey,
                            entry -> repositories
                                    .get(entry.getKey())
                                    .findById(entry.getValue())
                                    .isPresent()));
        }

        /** Counts results with a JPQL count (no explicit department condition). */
        @Transactional(readOnly = true)
        public long countResults() {
            return results.count();
        }

        /** Entity name to whether {@code existsById} reports the given row. */
        @Transactional(readOnly = true)
        public Map<String, Boolean> existsEachById(Map<String, UUID> idsByEntity) {
            return idsByEntity.entrySet().stream()
                    .collect(Collectors.toMap(
                            Map.Entry::getKey,
                            entry -> repositories.get(entry.getKey()).existsById(entry.getValue())));
        }

        /**
         * {@code getReferenceById} on a result, then reads its department through the (lazy) reference, which
         * makes Hibernate load the row.
         */
        @Transactional(readOnly = true)
        public UUID departmentThroughReference(UUID resultId) {
            return results.getReferenceById(resultId).getDepartmentId();
        }

        /** The JPQL list query with an explicit department parameter, unchecked (filter only). */
        @Transactional(readOnly = true)
        public List<UUID> resultIdsOfDepartmentUnchecked(UUID departmentId) {
            return results.findByDepartmentReceivedBetween(
                            departmentId, Instant.EPOCH, Instant.parse("2100-01-01T00:00:00Z"), PageRequest.of(0, 500))
                    .map(Result::getId)
                    .getContent();
        }

        /**
         * The service-check pattern for a list: {@code requireDepartment} before reading. With
         * {@code disableFilter} the Hibernate filter is switched off first, to prove the check alone refuses.
         */
        @Transactional(readOnly = true)
        public List<UUID> resultIdsOfDepartmentChecked(UUID departmentId, boolean disableFilter) {
            if (disableFilter) {
                session().disableFilter(DepartmentFilter.NAME);
            }
            AccessContextHolder.requireDepartment(departmentId, Permission.RESULT_READ);
            return resultIdsOfDepartmentUnchecked(departmentId);
        }

        /**
         * The service-check pattern for load-by-id: a row of a department the caller may not read is "not found".
         * With {@code disableFilter} the Hibernate filter is switched off first.
         */
        @Transactional(readOnly = true)
        public CheckedRead readResultChecked(UUID resultId, boolean disableFilter) {
            if (disableFilter) {
                session().disableFilter(DepartmentFilter.NAME);
            }
            Optional<Result> loaded = results.findById(resultId);
            AccessContext access = AccessContextHolder.require();
            Optional<ResultRow> returned = loaded.filter(
                            result -> access.hasPermission(result.getDepartmentId(), Permission.RESULT_READ))
                    .map(ResultRow::of);
            return new CheckedRead(loaded.isPresent(), returned);
        }

        /** Results the caller may read (filter plus permission check), for the test endpoint. */
        @Transactional(readOnly = true)
        public List<ResultRow> readableResults() {
            AccessContextHolder.requirePermission(Permission.RESULT_READ);
            AccessContext access = AccessContextHolder.require();
            return results.findAll().stream()
                    .filter(result -> access.hasPermission(result.getDepartmentId(), Permission.RESULT_READ))
                    .map(ResultRow::of)
                    .toList();
        }

        /**
         * The checks of a result verification (main-application plan M3.5, plan (f)), in the order a real verification
         * will make them, for the test-only verify endpoint: a result the caller may not read (no {@code RESULT_READ}
         * in its department, also where the department is visible, as to a Viewer) is not found (empty: 404, never
         * confirming it exists; privacy review of unit M3-U2, P2); without {@code RESULT_VERIFY} in the result's
         * department, 403; for the user who entered it, 403 ({@link SecondPerson}). Writes nothing: the verification
         * workflow itself belongs to each department's stage.
         */
        @Transactional
        public Optional<ResultRow> verifyChecked(UUID resultId) {
            AccessContext access = AccessContextHolder.require();
            Optional<Result> visible = results.findById(resultId)
                    .filter(result -> access.hasPermission(result.getDepartmentId(), Permission.RESULT_READ));
            if (visible.isEmpty()) {
                return Optional.empty();
            }
            Result result = visible.get();
            access.requireDepartment(result.getDepartmentId(), Permission.RESULT_VERIFY);
            SecondPerson.requireDifferentFrom(result.getEnteredBy());
            return Optional.of(ResultRow.of(result));
        }

        /**
         * How the department filter is bound in a transaction of the current scope: empty when it is disabled
         * (all departments), otherwise the bound department ids.
         */
        @Transactional(readOnly = true)
        public Optional<Set<UUID>> boundDepartmentIds() {
            Filter filter = session().getEnabledFilter(DepartmentFilter.NAME);
            if (filter == null) {
                return Optional.empty();
            }
            Object value = ((org.hibernate.internal.FilterImpl) filter).getParameterValue(DepartmentFilter.PARAMETER);
            return Optional.of(
                    ((Collection<?>) value).stream().map(UUID.class::cast).collect(Collectors.toUnmodifiableSet()));
        }

        private Session session() {
            return entityManager.unwrap(Session.class);
        }

        private static Map<UUID, UUID> rows(JpaRepository<?, UUID> repository) {
            return repository.findAll().stream()
                    .collect(Collectors.toMap(ScopedProbeService::idOf, ScopedProbeService::departmentOf));
        }

        private static UUID idOf(Object entity) {
            return (UUID) invoke(entity, "getId");
        }

        private static UUID departmentOf(Object entity) {
            return (UUID) invoke(entity, "getDepartmentId");
        }

        private static Object invoke(Object entity, String getter) {
            try {
                return entity.getClass().getMethod(getter).invoke(entity);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** Outcome of {@link ScopedProbeService#readResultChecked}: was the row loaded, and was it returned. */
    public record CheckedRead(boolean loaded, Optional<ResultRow> returned) {}

    /** A result as the test endpoint returns it. */
    public record ResultRow(UUID id, UUID departmentId) {
        static ResultRow of(Result result) {
            return new ResultRow(result.getId(), result.getDepartmentId());
        }
    }

    /** What the test endpoint saw: the scope during the request and the readable results. */
    public record ScopedResults(String scope, List<ResultRow> results) {}

    /** A department-scoped endpoint, like the real ones of S1.8 (404 for a row of another department). */
    @RestController
    @RequestMapping("/api/v1/test-only/scoping")
    public static class ScopedProbeController {

        private final ScopedProbeService service;

        public ScopedProbeController(ScopedProbeService service) {
            this.service = service;
        }

        @GetMapping("/results")
        @PreAuthorize("hasAuthority('RESULT_READ')")
        public ScopedResults results() {
            return new ScopedResults(scopeName(), service.readableResults());
        }

        @GetMapping("/results/{id}")
        @PreAuthorize("hasAuthority('RESULT_READ')")
        public ResultRow result(@PathVariable UUID id) {
            return service.readResultChecked(id, false)
                    .returned()
                    .orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND));
        }

        /** One department's results: refused by {@code requireDepartment} (403) for another department. */
        @GetMapping("/departments/{departmentId}/results")
        @PreAuthorize("hasAuthority('RESULT_READ')")
        public List<UUID> departmentResults(@PathVariable UUID departmentId) {
            return service.resultIdsOfDepartmentChecked(departmentId, false);
        }

        /**
         * Main-application plan M3.5: the second-person rule over HTTP. {@code @PreAuthorize} is the coarse gate
         * (RESULT_VERIFY in at least one department); the service checks the result's department and the enterer.
         */
        @PostMapping("/results/{id}/verify")
        @PreAuthorize("hasAuthority('RESULT_VERIFY')")
        public ResultRow verify(@PathVariable UUID id) {
            return service.verifyChecked(id).orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND));
        }

        /** Needs a permission only Admin and Director have: a {@code @PreAuthorize} refusal for everyone else. */
        @GetMapping("/audit-probe")
        @PreAuthorize("hasAuthority('AUDIT_READ')")
        public List<UUID> auditProbe() {
            return List.of();
        }

        /** Fails after the scope was set, to prove the holder is cleared on the error path too. */
        @GetMapping("/failure")
        public ResultRow failure() {
            AccessContextHolder.require();
            throw new IllegalStateException("simulated failure inside a scoped request (test only)");
        }

        private static String scopeName() {
            ExecutionScope scope = AccessContextHolder.require().scope();
            return scope.getClass().getSimpleName();
        }
    }

    /**
     * Main-application plan M3.11a: the commit guard's test-only scoped write. One row in the request's transaction
     * and, in a nested {@code REQUIRES_NEW} transaction, a second row, both into {@code commit_guard_probe}, a table
     * {@code CommitGuardIT} creates in its own database (no migration; any other context never calls it). Also a
     * read-only read of the same table.
     */
    public static class CommitGuardProbe {

        private final JdbcClient jdbc;
        private final CommitGuardProbeNested nested;

        public CommitGuardProbe(JdbcClient jdbc, CommitGuardProbeNested nested) {
            this.jdbc = jdbc;
            this.nested = nested;
        }

        @Transactional
        public void write(String marker) {
            AccessContextHolder.require();
            jdbc.sql("INSERT INTO commit_guard_probe (id, marker, part) VALUES (:id, :marker, 'outer')")
                    .param("id", UUID.randomUUID())
                    .param("marker", marker)
                    .update();
            nested.writeSecond(marker);
        }

        @Transactional(readOnly = true)
        public int read(String marker) {
            AccessContextHolder.require();
            return jdbc.sql("SELECT count(*) FROM commit_guard_probe WHERE marker = :marker")
                    .param("marker", marker)
                    .query(Integer.class)
                    .single();
        }
    }

    /** The nested transaction of {@link CommitGuardProbe#write}: its own commit, its own check. */
    public static class CommitGuardProbeNested {

        private final JdbcClient jdbc;

        public CommitGuardProbeNested(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void writeSecond(String marker) {
            jdbc.sql("INSERT INTO commit_guard_probe (id, marker, part) VALUES (:id, :marker, 'nested')")
                    .param("id", UUID.randomUUID())
                    .param("marker", marker)
                    .update();
        }
    }

    /** {@code POST} writes, {@code GET} reads, under {@code /api/v1/test-only/commit-guard/{marker}}. */
    @RestController
    @RequestMapping("/api/v1/test-only/commit-guard")
    public static class CommitGuardProbeController {

        private final CommitGuardProbe probe;

        public CommitGuardProbeController(CommitGuardProbe probe) {
            this.probe = probe;
        }

        @PostMapping("/{marker}")
        public Map<String, String> write(@PathVariable String marker) {
            probe.write(marker);
            return Map.of("written", marker);
        }

        @GetMapping("/{marker}")
        public Map<String, Integer> read(@PathVariable String marker) {
            return Map.of("rows", probe.read(marker));
        }
    }
}
