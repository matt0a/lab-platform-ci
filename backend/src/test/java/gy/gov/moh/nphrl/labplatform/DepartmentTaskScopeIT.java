package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.ScopingTestConfiguration.ScopedProbeService;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.scheduling.annotation.Async;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * The async listener pattern of plan §2.2 with a real, test-only listener: {@code @Async
 * @TransactionalEventListener} without a transaction opens a {@code DepartmentTaskScope} from the event's
 * department and calls a separate {@code REQUIRES_NEW} handler, whose transaction binds the department filter.
 *
 * <p>The async executor is a single pooled platform thread here (instead of the production virtual threads), so
 * consecutive events provably run on the same thread and can show that no scope leaks from one to the next.
 */
@TestPropertySource(
        properties = {
            "spring.threads.virtual.enabled=false",
            "spring.task.execution.pool.core-size=1",
            "spring.task.execution.pool.max-size=1"
        })
@Import(DepartmentTaskScopeIT.AsyncProbes.class)
class DepartmentTaskScopeIT extends DepartmentIsolationIT {

    private static final Duration WAIT = Duration.ofSeconds(20);

    @Autowired
    private ApplicationEventPublisher events;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private ScopedProbeListener listener;

    @Autowired
    private WrongProbeListener wrongListener;

    @Autowired
    private ScopedProbeService service;

    @Test
    void asyncListenerSeesOnlyItsDepartmentAndLeavesNoScopeBehind() throws Exception {
        DepartmentRows haem = departmentRows(HAEM_CHEM);
        DepartmentRows serology = departmentRows(SEROLOGY);

        ScopeProbe first = new ScopeProbe(UUID.randomUUID(), SEROLOGY, false);
        publishAfterCommit(first);
        Observation ok = listener.observation(first.probeId()).get(WAIT.toSeconds(), TimeUnit.SECONDS);

        assertThat(ok.failure()).isNull();
        assertThat(ok.holderEmptyAtStart()).isTrue();
        assertThat(ok.holderEmptyAtEnd()).isTrue();
        ok.seen()
                .forEach((entity, rows) -> assertThat(Set.copyOf(rows.values()))
                        .as("departments seen in %s by the Serology task", entity)
                        .containsOnly(SEROLOGY));
        serology.departmentOwnedIds()
                .forEach((entity, id) -> assertThat(ok.seen().get(entity)).containsKey(id));
        haem.departmentOwnedIds()
                .forEach((entity, id) -> assertThat(ok.seen().get(entity)).doesNotContainKey(id));
        awaitPublication(first.probeId(), true);

        // A failing handler: the publication stays incomplete and the holder is cleared.
        ScopeProbe failing = new ScopeProbe(UUID.randomUUID(), SEROLOGY, true);
        publishAfterCommit(failing);
        Observation failed = listener.observation(failing.probeId()).get(WAIT.toSeconds(), TimeUnit.SECONDS);

        assertThat(failed.failure()).hasMessageContaining("simulated handler failure");
        assertThat(failed.holderEmptyAtEnd()).isTrue();
        assertThat(failed.thread()).isEqualTo(ok.thread());
        awaitPublication(failing.probeId(), false);
        assertThat(publicationStatus(failing.probeId())).isEqualTo("FAILED");

        // The next event on the same pooled thread starts with an empty holder.
        ScopeProbe next = new ScopeProbe(UUID.randomUUID(), HAEM_CHEM, false);
        publishAfterCommit(next);
        Observation after = listener.observation(next.probeId()).get(WAIT.toSeconds(), TimeUnit.SECONDS);

        assertThat(after.thread()).isEqualTo(ok.thread());
        assertThat(after.holderEmptyAtStart()).isTrue();
        assertThat(after.failure()).isNull();
        after.seen()
                .forEach((entity, rows) -> assertThat(Set.copyOf(rows.values()))
                        .as("departments seen in %s by the Haem/Chem task", entity)
                        .containsOnly(HAEM_CHEM));
        awaitPublication(next.probeId(), true);
    }

    @Test
    void scopeOpenedInsideATransactionalListenerFailsClosed() throws Exception {
        departmentRows(SEROLOGY);

        WrongProbe opensScope = new WrongProbe(UUID.randomUUID(), SEROLOGY, true);
        publishAfterCommit(opensScope);
        Throwable refused = wrongListener.failure(opensScope.probeId()).get(WAIT.toSeconds(), TimeUnit.SECONDS);

        assertThat(refused).isInstanceOf(IllegalStateException.class).hasMessageContaining("before the transaction");

        WrongProbe readsWithoutScope = new WrongProbe(UUID.randomUUID(), SEROLOGY, false);
        publishAfterCommit(readsWithoutScope);
        Throwable closed = wrongListener.failure(readsWithoutScope.probeId()).get(WAIT.toSeconds(), TimeUnit.SECONDS);

        assertThat(NestedExceptionUtils.getMostSpecificCause(closed))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fail closed");
        awaitPublication(readsWithoutScope.probeId(), false);
    }

    @Test
    void systemScopeWorksWithoutAnHttpRequest() throws Exception {
        DepartmentRows haem = departmentRows(HAEM_CHEM);
        DepartmentRows serology = departmentRows(SEROLOGY);

        // A plain new thread: no request attributes (the test thread has MockMvc's), no security context.
        CompletableFuture<Map<String, Map<UUID, UUID>>> result = new CompletableFuture<>();
        Thread.ofPlatform().start(() -> {
            try {
                assertThat(RequestContextHolder.getRequestAttributes()).isNull();
                Map<String, Map<UUID, UUID>> listed =
                        AccessContextHolder.callInSystemScope("scope-test", service::listAll);
                assertThat(AccessContextHolder.current()).isEmpty();
                result.complete(listed);
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });
        Map<String, Map<UUID, UUID>> seen = result.get(WAIT.toSeconds(), TimeUnit.SECONDS);

        haem.departmentOwnedIds()
                .forEach((entity, id) -> assertThat(seen.get(entity)).containsKey(id));
        serology.departmentOwnedIds()
                .forEach((entity, id) -> assertThat(seen.get(entity)).containsKey(id));
    }

    private void publishAfterCommit(Object event) {
        transactions.executeWithoutResult(status -> events.publishEvent(event));
    }

    private void awaitPublication(UUID probeId, boolean completed) {
        await().atMost(WAIT).untilAsserted(() -> {
            Boolean done = jdbc.sql("""
                            SELECT completion_date IS NOT NULL FROM event_publication
                             WHERE strpos(serialized_event, :probeId) > 0
                            """)
                    .param("probeId", probeId.toString())
                    .query(Boolean.class)
                    .single();
            assertThat(done).isEqualTo(completed);
            if (!completed) {
                assertThat(publicationStatus(probeId)).isEqualTo("FAILED");
            }
        });
    }

    private String publicationStatus(UUID probeId) {
        return jdbc.sql("SELECT status FROM event_publication WHERE strpos(serialized_event, :probeId) > 0")
                .param("probeId", probeId.toString())
                .query(String.class)
                .single();
    }

    /** Test-only event of one department. */
    public record ScopeProbe(UUID probeId, UUID departmentId, boolean fail) {}

    /** Test-only event for the wrong listener shape. */
    public record WrongProbe(UUID probeId, UUID departmentId, boolean openScopeInside) {}

    /** What the listener observed for one event. */
    public record Observation(
            String thread,
            boolean holderEmptyAtStart,
            Map<String, Map<UUID, UUID>> seen,
            Throwable failure,
            boolean holderEmptyAtEnd) {}

    @TestConfiguration(proxyBeanMethods = false)
    @Import({ScopedProbeListener.class, ScopedProbeHandler.class, WrongProbeListener.class})
    static class AsyncProbes {}

    /** Right shape: async, after commit, no transaction; opens the scope, then calls the REQUIRES_NEW handler. */
    public static class ScopedProbeListener {

        private final ScopedProbeHandler handler;
        private final Map<UUID, CompletableFuture<Observation>> observations = new ConcurrentHashMap<>();

        public ScopedProbeListener(ScopedProbeHandler handler) {
            this.handler = handler;
        }

        @Async
        @TransactionalEventListener
        public void on(ScopeProbe probe) {
            String thread = Thread.currentThread().getName();
            boolean emptyAtStart = AccessContextHolder.current().isEmpty();
            Map<String, Map<UUID, UUID>> seen = null;
            RuntimeException failure = null;
            try {
                seen = AccessContextHolder.callInDepartmentTask(
                        probe.departmentId(),
                        "scope-probe",
                        Set.of(Permission.RESULT_READ),
                        () -> handler.handle(probe));
            } catch (RuntimeException e) {
                failure = e;
                throw e;
            } finally {
                observation(probe.probeId())
                        .complete(new Observation(
                                thread,
                                emptyAtStart,
                                seen,
                                failure,
                                AccessContextHolder.current().isEmpty()));
            }
        }

        public CompletableFuture<Observation> observation(UUID probeId) {
            return observations.computeIfAbsent(probeId, id -> new CompletableFuture<>());
        }
    }

    /** The handler: its own transaction, started inside the scope, so the filter is bound to the department. */
    public static class ScopedProbeHandler {

        private final ScopedProbeService service;

        public ScopedProbeHandler(ScopedProbeService service) {
            this.service = service;
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
        public Map<String, Map<UUID, UUID>> handle(ScopeProbe probe) {
            AccessContextHolder.requireDepartment(probe.departmentId(), Permission.RESULT_READ);
            Map<String, Map<UUID, UUID>> seen = service.listAll();
            if (probe.fail()) {
                throw new IllegalStateException("simulated handler failure (test only)");
            }
            return seen;
        }
    }

    /** Wrong shape (forbidden by ScopingArchitectureTest in production code): a transactional listener. */
    public static class WrongProbeListener {

        private final ScopedProbeService service;
        private final Map<UUID, CompletableFuture<Throwable>> failures = new ConcurrentHashMap<>();

        public WrongProbeListener(ScopedProbeService service) {
            this.service = service;
        }

        @Async
        @TransactionalEventListener
        @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
        public void on(WrongProbe probe) {
            try {
                if (probe.openScopeInside()) {
                    AccessContextHolder.callInDepartmentTask(
                            probe.departmentId(), "scope-probe", Set.of(Permission.RESULT_READ), service::listAll);
                } else {
                    service.listAll(); // joins the listener's transaction, which began without a scope
                }
                failure(probe.probeId()).complete(null);
            } catch (RuntimeException e) {
                failure(probe.probeId()).complete(e);
                throw e;
            }
        }

        public CompletableFuture<Throwable> failure(UUID probeId) {
            return failures.computeIfAbsent(probeId, id -> new CompletableFuture<>());
        }
    }
}
