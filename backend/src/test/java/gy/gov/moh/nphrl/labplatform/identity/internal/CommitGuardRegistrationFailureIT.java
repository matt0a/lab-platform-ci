package gy.gov.moh.nphrl.labplatform.identity.internal;

import static gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.as;
import static gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.signedIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.zaxxer.hikari.HikariDataSource;
import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.Browser;
import gy.gov.moh.nphrl.labplatform.shared.RequestTooSlowException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The commit guard when its registration fails inside a real transaction (main-application plan M3.11c, Errata E4, with
 * Errata 3, X31: a top-level class beside {@code CommitGuardIT}, with its own context and the background workers off).
 * The context replaces the production guard bean ({@code admittedRequestCommitGuard}) with one built through the
 * package-private constructor and a registration function that throws while {@link Registration#fail} is set. A
 * {@code @Bean} method of the scanned component's own class replaces the scanned definition without bean overriding
 * being switched on (spring-context 7.0.12 {@code ConfigurationClassBeanDefinitionReader} 335-343), and Spring Boot adds
 * every {@code TransactionExecutionListener} bean to the transaction manager, so this context has exactly one guard,
 * this one ({@link #thisContextHasExactlyOneGuardAndItIsTheTestOne}).
 *
 * <p>One guarded write through the test endpoint ({@code ScopingTestConfiguration.CommitGuardProbe}: a row in the
 * request's transaction and a second in a nested {@code REQUIRES_NEW}): with the registration failing it answers 503
 * {@code request-too-slow}, commits neither row, writes one fixed WARN line per transaction and no exception class or
 * message, leaves the main pool's active-connection count as it was, and leaves no resource and no synchronisation on
 * the request's thread (a filter outside the whole chain looks). The positive control is the same request with the
 * registration working: both rows committed. Each request runs on a thread of its own, so a planted fault that leaves
 * resources bound cannot leak them into the next test.
 *
 * <p>Planted faults (M3.11c): the catch in {@code afterBegin} removed (the request fails instead of answering 503, and
 * the resource, synchronisation and pool assertions go red with it); the missing-registration refusal removed from the
 * guard's own {@code beforeCommit} (both rows commit, 200).
 */
@Import(CommitGuardRegistrationFailureIT.FailingRegistrationBeans.class)
@TestPropertySource(properties = "labplatform.rollups.nightly-cron=-")
@ExtendWith(OutputCaptureExtension.class)
class CommitGuardRegistrationFailureIT extends DepartmentIsolationIT {

    private static final String PROBE = "/api/v1/test-only/commit-guard/";
    private static final String REGISTRATION_LINE = "could not register its session check";

    @Autowired
    private Registration registration;

    @Autowired
    private AfterChainFilter afterChain;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private ApplicationContext context;

    @BeforeEach
    void prepare() {
        jdbc.sql("""
                CREATE TABLE IF NOT EXISTS commit_guard_probe (
                    id uuid PRIMARY KEY, marker text NOT NULL, part text NOT NULL)
                """).update();
        registration.fail.set(false);
        afterChain.reset();
    }

    @AfterEach
    void restore() {
        registration.fail.set(false);
    }

    @Test
    void thisContextHasExactlyOneGuardAndItIsTheTestOne() {
        assertThat(context.getBeansOfType(AdmittedRequestCommitGuard.class))
                .containsOnlyKeys("admittedRequestCommitGuard");
        assertThat(context.getBean("admittedRequestCommitGuard"))
                .isSameAs(context.getBean(FailingRegistrationBeans.class).built.get());
    }

    @Test
    void aFailingRegistrationRefusesTheWriteWith503AndLeavesNothingOpen(CapturedOutput output) throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        String marker = marker();
        int activeBefore = activeConnections();
        int outputBefore = output.getAll().length();

        registration.fail.set(true);
        Answer answer = guardedWrite(browser, marker);
        registration.fail.set(false);

        String window = output.getAll().substring(outputBefore);
        SoftAssertions soft = new SoftAssertions();
        soft.assertThat(answer.failure())
                .as("the request failed instead of answering")
                .isNull();
        soft.assertThat(answer.status()).as("503 request-too-slow").isEqualTo(503);
        if (answer.result() != null) {
            // path(), not get(): a body without a type (a 200 under a planted fault) is reported, not a null.
            soft.assertThat(json(answer.result()).path("type").asString(""))
                    .as("the problem type")
                    .isEqualTo(RequestTooSlowException.TYPE.toString());
        }
        soft.assertThat(rows(marker)).as("neither row committed").isZero();
        soft.assertThat(occurrences(window, REGISTRATION_LINE))
                .as("one fixed WARN line per transaction: the outer and the nested")
                .isEqualTo(2);
        soft.assertThat(window)
                .as("no exception class or message")
                .doesNotContain(Registration.MESSAGE)
                .doesNotContain("IllegalStateException");
        soft.assertThat(activeConnections())
                .as("the main pool's active connections")
                .isEqualTo(activeBefore);
        soft.assertThat(afterChain.seen.get())
                .as("the filter outside the chain ran")
                .isTrue();
        soft.assertThat(afterChain.resourcesLeft.get())
                .as("resources bound after the chain")
                .isEmpty();
        soft.assertThat(afterChain.synchronisationActive.get())
                .as("synchronisation active after the chain")
                .isFalse();
        soft.assertAll();
    }

    /** The positive control: the same request with the registration working commits both rows. */
    @Test
    void theSameWriteWithAWorkingRegistrationCommitsBothRows(CapturedOutput output) throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        String marker = marker();
        int activeBefore = activeConnections();
        int outputBefore = output.getAll().length();

        Answer answer = guardedWrite(browser, marker);

        assertThat(answer.failure()).isNull();
        assertThat(answer.status()).isEqualTo(200);
        assertThat(rows(marker)).isEqualTo(2);
        assertThat(occurrences(output.getAll().substring(outputBefore), REGISTRATION_LINE))
                .isZero();
        assertThat(activeConnections()).isEqualTo(activeBefore);
        assertThat(afterChain.seen.get()).isTrue();
        assertThat(afterChain.resourcesLeft.get()).isEmpty();
        assertThat(afterChain.synchronisationActive.get()).isFalse();
    }

    // ---- helpers ----

    /** The answer of one request, or the failure that left {@code perform}. */
    record Answer(MvcResult result, Throwable failure) {

        int status() {
            return result == null ? -1 : result.getResponse().getStatus();
        }
    }

    /** One guarded write, on a thread of its own. */
    private Answer guardedWrite(Browser browser, String marker) throws InterruptedException {
        ExecutorService thread = Executors.newSingleThreadExecutor();
        try {
            return new Answer(
                    thread.submit(() -> mockMvc.perform(as(browser, post(PROBE + marker)))
                                    .andReturn())
                            .get(20, TimeUnit.SECONDS),
                    null);
        } catch (ExecutionException failure) {
            return new Answer(null, failure.getCause());
        } catch (java.util.concurrent.TimeoutException timeout) {
            return new Answer(null, timeout);
        } finally {
            thread.shutdownNow();
        }
    }

    private int activeConnections() throws java.sql.SQLException {
        return dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections();
    }

    private int rows(String marker) {
        return jdbc.sql("SELECT count(*) FROM commit_guard_probe WHERE marker = :marker")
                .param("marker", marker)
                .query(Integer.class)
                .single();
    }

    private static int occurrences(String text, String part) {
        return text.split(java.util.regex.Pattern.quote(part), -1).length - 1;
    }

    private static String marker() {
        return "m-" + UUID.randomUUID();
    }

    /** The registration function of this context's guard: the manager's, or a throw while {@link #fail} is set. */
    static final class Registration {

        static final String MESSAGE = "SENTINEL-registration-test-only";

        final AtomicBoolean fail = new AtomicBoolean();

        void register(TransactionSynchronization synchronization) {
            if (fail.get()) {
                throw new IllegalStateException(MESSAGE);
            }
            TransactionSynchronizationManager.registerSynchronization(synchronization);
        }
    }

    /** Outside the whole chain: what the probe's thread still holds once the request is answered. */
    static final class AfterChainFilter extends OncePerRequestFilter {

        final AtomicBoolean seen = new AtomicBoolean();
        final AtomicReference<java.util.Set<Object>> resourcesLeft = new AtomicReference<>(java.util.Set.of());
        final AtomicBoolean synchronisationActive = new AtomicBoolean();

        void reset() {
            seen.set(false);
            resourcesLeft.set(java.util.Set.of());
            synchronisationActive.set(false);
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            try {
                chain.doFilter(request, response);
            } finally {
                if (request.getRequestURI().startsWith(PROBE)) {
                    resourcesLeft.set(java.util.Set.copyOf(
                            TransactionSynchronizationManager.getResourceMap().keySet()));
                    synchronisationActive.set(TransactionSynchronizationManager.isSynchronizationActive());
                    seen.set(true);
                }
            }
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FailingRegistrationBeans {

        final AtomicReference<AdmittedRequestCommitGuard> built = new AtomicReference<>();

        @Bean
        Registration commitGuardTestRegistration() {
            return new Registration();
        }

        /** Replaces the scanned production guard: same name, same class, built through the test seam. */
        @Bean
        AdmittedRequestCommitGuard admittedRequestCommitGuard(
                ObjectProvider<SessionService> sessions,
                SessionClock clock,
                SessionHooks hooks,
                RequestBudgetProperties properties,
                Registration registration) {
            AdmittedRequestCommitGuard guard =
                    new AdmittedRequestCommitGuard(sessions, clock, hooks, properties, registration::register);
            built.set(guard);
            return guard;
        }

        @Bean
        AfterChainFilter commitGuardAfterChainFilter() {
            return new AfterChainFilter();
        }

        @Bean
        FilterRegistrationBean<AfterChainFilter> commitGuardAfterChainFilterRegistration(AfterChainFilter filter) {
            FilterRegistrationBean<AfterChainFilter> registration = new FilterRegistrationBean<>(filter);
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
            return registration;
        }
    }
}
