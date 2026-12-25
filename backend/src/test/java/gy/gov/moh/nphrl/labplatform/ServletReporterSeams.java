package gy.gov.moh.nphrl.labplatform;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * The seams of the servlet-container cases of plan M2.6e2 (Amendment 13, correction 6: cases 12 and 14), shared by the
 * protected cases ({@code ServletContainerLoggingIT.TheRealApplication}) and the unprotected control
 * ({@code UnprotectedControlMain}), as {@link TransactionSeams} is for M2.6d1.
 *
 * <ul>
 *   <li>{@link Endpoints}: a test configuration with the test-only failing endpoint ({@value #FAILURE_PATH}, whose
 *       controller throws an {@code IllegalStateException} whose message is the three values) and the ERROR-dispatch
 *       counting filter ({@link ErrorDispatchCounter}, registered for {@code DispatcherType.ERROR} only, at
 *       {@code Ordered.HIGHEST_PRECEDENCE}, so that it is the OUTERMOST filter of the ERROR dispatch's chain).
 *   <li>{@link #signIn} and {@link #failingRequest}: case 12's request, signed in as a seeded role login.
 *   <li>{@link #uncaughtOnAnExecutorThread}: case 14's seam.
 * </ul>
 *
 * The request carries no value (the endpoint's path and the bearer token are all it sends); the values come only from
 * the controller's own exception.
 */
public final class ServletReporterSeams {

    /** The test-only endpoint of case 12; never in main sources. */
    public static final String FAILURE_PATH = "/api/v1/test-only/reporters/failure";

    /** The seeded role login case 12 signs in as (plan S1.5b: role logins only, never a person's name). */
    public static final String SIGN_IN_USER = "serology.entry";

    /** {@code LabPlatformApplication.UNCAUGHT_EXCEPTIONS_LOGGER}, for the control's package. */
    public static final String UNCAUGHT_EXCEPTIONS_LOGGER = LabPlatformApplication.UNCAUGHT_EXCEPTIONS_LOGGER;

    /** The name of the counting filter's registration bean. */
    public static final String COUNTER_REGISTRATION = "errorDispatchCounterRegistration";

    /** How long a connection to the application may take (code review of M2-U2b, second reader). */
    public static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    /** How long a request may take, sign-in and case 12 alike: a hung application ends the case, not the run. */
    public static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);

    private ServletReporterSeams() {}

    /** The client of case 12 and of section 12, with its connect time-out; the caller closes it. */
    public static HttpClient client() {
        return HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
    }

    // ---- case 12 ----

    /**
     * Signs in as {@link #SIGN_IN_USER} with {@code password} (a fixed fake of the test, passed to the application as
     * {@code labplatform.seed.user-password} in the {@code ci} profile, whose seeder creates the role logins) and
     * returns the access token; fails if the sign-in is refused.
     */
    public static String signIn(HttpClient http, URI base, JsonMapper json, String password) throws Exception {
        String body = json.writeValueAsString(Map.of("username", SIGN_IN_USER, "password", password));
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(base.resolve("/api/v1/auth/login"))
                        .timeout(REQUEST_TIMEOUT)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("sign-in refused: " + response.statusCode());
        }
        return json.readTree(response.body()).get("accessToken").asString();
    }

    /** Case 12's request: a signed-in GET of {@value #FAILURE_PATH}, after the counters are reset. */
    public static HttpResponse<String> failingRequest(HttpClient http, URI base, String token) throws Exception {
        Endpoints.CALLS.set(0);
        ErrorDispatchCounter.reset();
        return http.send(
                HttpRequest.newBuilder(base.resolve(FAILURE_PATH))
                        .timeout(REQUEST_TIMEOUT)
                        .header("Authorization", "Bearer " + token)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /**
     * Case 12's endpoint and the counting filter. Import into a test context, or add to the control child. The
     * controller is a member class of this configuration: Spring registers it with the configuration (a {@code @Bean}
     * for it as well would map the path twice), and a test configuration and its member classes are never picked up by
     * a component scan (Spring Boot's test type filter, active in the control child as well: M2.6d1's gate).
     */
    @TestConfiguration(proxyBeanMethods = false)
    public static class Endpoints {

        /** How often the failing endpoint ran since the last {@link #failingRequest}. */
        public static final AtomicInteger CALLS = new AtomicInteger();

        /**
         * Throws an exception whose message is the three values, of a type nothing in the application handles (the
         * application's {@code ApiExceptionHandler} extends {@code ResponseEntityExceptionHandler}, which does not take
         * an {@code IllegalStateException}).
         */
        @RestController
        static class ReporterFailureController {

            @GetMapping(FAILURE_PATH)
            String fail() {
                CALLS.incrementAndGet();
                throw TransactionSeams.failure(IllegalStateException.class);
            }
        }

        @Bean(COUNTER_REGISTRATION)
        FilterRegistrationBean<ErrorDispatchCounter> errorDispatchCounterRegistration() {
            FilterRegistrationBean<ErrorDispatchCounter> registration =
                    new FilterRegistrationBean<>(new ErrorDispatchCounter());
            registration.setName("errorDispatchCounter");
            registration.addUrlPatterns("/*");
            registration.setDispatcherTypes(EnumSet.of(DispatcherType.ERROR));
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
            return registration;
        }
    }

    /**
     * The ERROR-dispatch counting filter: for each dispatch that reaches it, counts the dispatch's type on entry, and
     * again only when the rest of the chain RETURNED NORMALLY. Registered for ERROR dispatches only, so a dispatch of
     * another type that reaches it shows a wrong registration; registered first in the ERROR chain, so a normal return
     * means the forwarded ERROR dispatch's filter chain (Tomcat 11.0.27, {@code ApplicationDispatcher.invoke}, line 512)
     * returned normally.
     */
    public static final class ErrorDispatchCounter implements Filter {

        private static final Map<DispatcherType, AtomicInteger> ENTERED = new ConcurrentHashMap<>();
        private static final Map<DispatcherType, AtomicInteger> COMPLETED = new ConcurrentHashMap<>();

        @Override
        public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
                throws IOException, ServletException {
            DispatcherType type = request.getDispatcherType();
            ENTERED.computeIfAbsent(type, any -> new AtomicInteger()).incrementAndGet();
            chain.doFilter(request, response);
            COMPLETED.computeIfAbsent(type, any -> new AtomicInteger()).incrementAndGet();
        }

        static void reset() {
            ENTERED.clear();
            COMPLETED.clear();
        }

        /** The dispatches that reached the filter since the last request, by type. */
        public static Map<DispatcherType, Integer> entered() {
            return snapshot(ENTERED);
        }

        /** The dispatches whose chain returned normally since the last request, by type. */
        public static Map<DispatcherType, Integer> completed() {
            return snapshot(COMPLETED);
        }

        private static Map<DispatcherType, Integer> snapshot(Map<DispatcherType, AtomicInteger> counts) {
            Map<DispatcherType, Integer> copy = new TreeMap<>();
            counts.forEach((type, count) -> copy.put(type, count.get()));
            return copy;
        }
    }

    // ---- case 14 ----

    /** What case 14's seam observed. */
    public record Uncaught(int ran, boolean noHandlerOfItsOwn, boolean terminated, boolean threadEnded) {}

    /**
     * Case 14 and control section 14: a task that throws {@code failure} on the thread of a plain single-thread
     * executor whose thread factory sets no handler (in the default thread group), so the JVM hands it to the default
     * uncaught-exception handler {@code LabPlatformApplication.main} installed.
     */
    public static Uncaught uncaughtOnAnExecutorThread(RuntimeException failure) throws InterruptedException {
        return uncaughtOnAnExecutorThread(failure, threadsMade -> {});
    }

    /**
     * The seam itself, with a hook for its own test ({@code ServletReporterSeamsTest}): {@code beforeShutdown} runs
     * between the task's submission and the executor's shutdown, and is given the number of threads the factory has
     * made so far.
     *
     * <p><b>Why every thread is joined.</b> When the task throws before {@code shutdown()} is called, the executor
     * makes a replacement worker, on the dying thread, BEFORE the exception leaves that thread and reaches the default
     * uncaught-exception handler ({@code ThreadPoolExecutor.processWorkerExit}). The executor can then be terminated,
     * and the replacement ended, while the handler has not yet written its line. Joining only the thread made last
     * therefore let this method return before the line was written (the shared run of 23 Dec 2026 failed on it once).
     * The thread that ran the task ends only after its handler has returned, so joining every thread the factory made
     * is what guarantees the handler's line is written when this method returns.
     */
    static Uncaught uncaughtOnAnExecutorThread(RuntimeException failure, Consumer<IntSupplier> beforeShutdown)
            throws InterruptedException {
        List<Thread> made = new CopyOnWriteArrayList<>();
        AtomicBoolean aHandlerOfItsOwn = new AtomicBoolean();
        AtomicInteger ran = new AtomicInteger();
        ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "reporters-case-14");
            if (thread.getUncaughtExceptionHandler() != thread.getThreadGroup()) {
                aHandlerOfItsOwn.set(true);
            }
            made.add(thread);
            return thread;
        });
        try {
            executor.execute(() -> {
                ran.incrementAndGet();
                throw failure;
            });
            beforeShutdown.accept(made::size);
        } finally {
            executor.shutdown();
        }
        boolean terminated = executor.awaitTermination(30, TimeUnit.SECONDS);
        boolean everyThreadEnded = !made.isEmpty();
        for (Thread thread : made) {
            thread.join(30_000);
            everyThreadEnded &= !thread.isAlive();
        }
        return new Uncaught(ran.get(), !made.isEmpty() && !aHandlerOfItsOwn.get(), terminated, everyThreadEnded);
    }
}
