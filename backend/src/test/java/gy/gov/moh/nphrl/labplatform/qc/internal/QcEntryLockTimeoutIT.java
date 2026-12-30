package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * Every database lock wait of a QC entry is bounded by {@code labplatform.qc.lock-timeout} (Codex review of S2.6a,
 * round 1): not only the per-test advisory lock, but also the operation row the entry locks first and the rows it
 * writes after the advisory lock. A row held beyond the limit by another connection makes the entry answer 503 "QC
 * data is busy" with {@code Retry-After} in about the limit, with nothing written and the key still usable; the limit
 * is transaction-local, so no pooled connection keeps it.
 *
 * <p>Its own context with a 1-second QC limit and a longer entry limit ({@code labplatform.entry.lock-timeout}, S2.13),
 * so sample registration is shown to keep its own limit. {@code EntryLockTimeoutIT} has the opposite settings. Each
 * test runs under a hard limit: an unbounded wait fails the test from outside instead of hanging the build.
 */
@TestPropertySource(properties = {"labplatform.qc.lock-timeout=PT1S", "labplatform.entry.lock-timeout=PT8S"})
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class QcEntryLockTimeoutIT extends QcApiSupport {

    /** Generous against the 1-second limit, far below "waits until the holder lets go". */
    private static final Duration ANSWERED_WITHIN = Duration.ofSeconds(15);

    private ExecutorService threads;

    @BeforeEach
    void startThreads() {
        threads = Executors.newFixedThreadPool(1);
    }

    @AfterEach
    void stopThreads() {
        threads.shutdownNow();
    }

    @Test
    void anOperationRowHeldBeyondTheLimitIs503AndTheKeyStillWorksAfterwards() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        java.util.Map<String, Object> body = runBody(test, T, List.of(reading(numericLot(test, 1), 100)));
        String token = tokenFor(HAEM_CHEM_ENTRY);
        String key = issueKeyWithToken(token, QC_KIND, test.department());
        QcCounts before = qcCounts(test);

        MvcResult busy;
        try (Connection holder = holdLock("SELECT id FROM operation WHERE id = ? FOR UPDATE", UUID.fromString(key))) {
            Future<MvcResult> entry = threads.submit(() -> postWithTokenAndKey(token, QC_RUNS, body, key));
            busy = entry.get(ANSWERED_WITHIN.toSeconds(), TimeUnit.SECONDS);
            holder.rollback();
        }

        assertBusy(busy);
        assertThat(qcCounts(test)).isEqualTo(before);
        assertThat(operationStatus(key)).isEqualTo("ISSUED");
        assertLockTimeoutNotKeptOnPooledConnections();
        MvcResult retry = postWithTokenAndKey(token, QC_RUNS, body, key);
        assertThat(retry.getResponse().getStatus())
                .as(retry.getResponse().getContentAsString())
                .isEqualTo(201);
    }

    @Test
    void aRunRowHeldBeyondTheLimitIs503AndNothingIsWritten() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID level2 = numericLot(test, 2);
        UUID run = id(enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(numericLot(test, 1), 100))));
        String token = tokenFor(HAEM_CHEM_ENTRY);
        String key = issueKeyWithToken(token, QC_KIND, test.department());
        QcCounts before = qcCounts(test);

        MvcResult busy;
        try (Connection holder = holdLock("SELECT id FROM qc_run WHERE id = ? FOR UPDATE", run)) {
            Future<MvcResult> entry =
                    threads.submit(() -> postWithTokenAndKey(token, readingsPath(run), reading(level2, 204), key));
            busy = entry.get(ANSWERED_WITHIN.toSeconds(), TimeUnit.SECONDS);
            holder.rollback();
        }

        assertBusy(busy);
        assertThat(qcCounts(test)).isEqualTo(before);
        assertThat(operationStatus(key)).isEqualTo("ISSUED");
        assertLockTimeoutNotKeptOnPooledConnections();
        MvcResult retry = postWithTokenAndKey(token, readingsPath(run), reading(level2, 204), key);
        assertThat(retry.getResponse().getStatus())
                .as(retry.getResponse().getContentAsString())
                .isEqualTo(201);
        assertThat(json(retry).get("status").asString()).isEqualTo("REJECTED");
    }

    /**
     * S2.13: sample registration keeps its own limit. With the QC limit at 1 second and the entry limit at 8, a
     * registration whose operation row is held for about 3 seconds waits and then saves.
     */
    @Test
    void sampleRegistrationKeepsTheEntryLimitNotTheQcLimit() throws Exception {
        String token = tokenFor(HAEM_CHEM_ENTRY);
        String key = issueKeyWithToken(token, "sample", "haem-chem");
        java.util.Map<String, Object> body = sampleBody("haem-chem");

        Future<MvcResult> registration;
        try (Connection holder = holdLock("SELECT id FROM operation WHERE id = ? FOR UPDATE", UUID.fromString(key))) {
            registration = threads.submit(() -> postWithTokenAndKey(token, SAMPLES, body, key));
            awaitBlockedOn(OPERATION_ROW_LOCK);
            Thread.sleep(3_000);
            holder.rollback();
        }
        MvcResult saved = registration.get(ANSWERED_WITHIN.toSeconds(), TimeUnit.SECONDS);

        assertThat(saved.getResponse().getStatus())
                .as("waited past the 1-second QC limit: %s", saved.getResponse().getContentAsString())
                .isEqualTo(201);
        settle(token, key);
    }

    private void assertBusy(MvcResult busy) throws Exception {
        assertThat(busy.getResponse().getStatus())
                .as(busy.getResponse().getContentAsString())
                .isEqualTo(503);
        JsonNode problem = json(busy);
        assertThat(problem.get("title").asString()).isEqualTo(QcLockTimeoutException.TITLE);
        assertThat(problem.get("detail").asString()).isEqualTo(QcLockTimeoutException.DETAIL);
        assertThat(busy.getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isNotBlank();
    }
}
