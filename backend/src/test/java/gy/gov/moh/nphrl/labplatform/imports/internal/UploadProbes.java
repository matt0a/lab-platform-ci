package gy.gov.moh.nphrl.labplatform.imports.internal;

import jakarta.servlet.Filter;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;

/**
 * Test-only probes of an upload (main-application plan 5c, step S5.10i, Erratum 1's E21 as moved by Erratum 4's E103).
 * A {@code @TestConfiguration}, so Spring Boot's test filter leaves it out of every component scan; a context imports
 * it.
 *
 * <ul>
 *   <li>{@link FirstRead}: a servlet filter on {@code /api/v1/imports} that wraps the request's input stream and counts
 *       down the armed latch on the stream's first read, before that read: so a case knows that THIS request reached
 *       its body read, and so took its slot, before it stalls, closes or resets the connection. Tomcat hands a socket to
 *       its worker asynchronously, so bytes sent do not show it (E21, Codex round 2, finding 2).
 *   <li>{@link ArmedHooks}: an {@link UploadHooks} whose {@code beforeParse} runs the armed action once (a throw, for
 *       "an exception in parsing").
 * </ul>
 *
 * Disarmed, both do nothing. Neither reads, keeps or prints anything of the body.
 */
@TestConfiguration(proxyBeanMethods = false)
class UploadProbes {

    @Bean
    FirstRead firstRead() {
        return new FirstRead();
    }

    @Bean
    FilterRegistrationBean<Filter> firstReadFilter(FirstRead firstRead) {
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>((request, response, chain) -> {
            if (request instanceof HttpServletRequest http) {
                chain.doFilter(firstRead.wrap(http), response);
            } else {
                chain.doFilter(request, response);
            }
        });
        registration.addUrlPatterns("/api/v1/imports");
        return registration;
    }

    @Bean
    ArmedHooks armedHooks() {
        return new ArmedHooks();
    }

    /** The latch of the next request's first body read. */
    static final class FirstRead {

        private final AtomicReference<CountDownLatch> armed = new AtomicReference<>(new CountDownLatch(0));

        /** A fresh latch for the next request that reads its body; returns it. */
        CountDownLatch arm() {
            CountDownLatch latch = new CountDownLatch(1);
            armed.set(latch);
            return latch;
        }

        static void await(CountDownLatch latch, Duration bound) throws InterruptedException {
            if (!latch.await(bound.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new AssertionError("the request did not reach its body read in time");
            }
        }

        HttpServletRequest wrap(HttpServletRequest request) {
            CountDownLatch latch = armed.get();
            return new HttpServletRequestWrapper(request) {
                private ServletInputStream wrapped;

                @Override
                public ServletInputStream getInputStream() throws IOException {
                    if (wrapped == null) {
                        wrapped = counting(super.getInputStream(), latch);
                    }
                    return wrapped;
                }
            };
        }

        private static ServletInputStream counting(ServletInputStream body, CountDownLatch latch) {
            return new ServletInputStream() {
                @Override
                public int read() throws IOException {
                    latch.countDown();
                    return body.read();
                }

                @Override
                public int read(byte[] buffer, int offset, int length) throws IOException {
                    latch.countDown();
                    return body.read(buffer, offset, length);
                }

                @Override
                public boolean isFinished() {
                    return body.isFinished();
                }

                @Override
                public boolean isReady() {
                    return body.isReady();
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    body.setReadListener(listener);
                }
            };
        }
    }

    /** An upload hook that runs its armed action once, then is disarmed again. */
    static final class ArmedHooks implements UploadHooks {

        private final AtomicReference<Runnable> beforeParse = new AtomicReference<>();

        void armBeforeParse(Runnable action) {
            beforeParse.set(action);
        }

        void disarm() {
            beforeParse.set(null);
        }

        @Override
        public void beforeParse() {
            Runnable action = beforeParse.getAndSet(null);
            if (action != null) {
                action.run();
            }
        }
    }
}
