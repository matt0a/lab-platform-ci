package gy.gov.moh.nphrl.labplatform.imports.internal;

import static gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.as;
import static gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.signedIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.Browser;
import gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles;
import jakarta.servlet.Filter;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * The upload's deadlines count from the session's admission (main-application plan 5c (c), step S5.10p, Erratum 6's
 * E177), through the real endpoint, in a context of its own: {@code receive-deadline} 2 s, {@code request-deadline} 10 s,
 * {@code write-allowance} 3 s, and a servlet filter that, when a case arms it, waits 3 s between the admission and the
 * handler's first line. It is registered last, so it runs after the security chain, in which {@code AccessContextFilter}
 * records the admitted session around everything that follows.
 *
 * <ul>
 *   <li>Admitted by its session cookie, with the wait: the receive deadline had passed before the first read, so the
 *       upload is 408 {@code upload-too-slow} at that read; nothing written, the slot and the person's hold given back.
 *   <li>The control, the same upload by bearer token (compatibility C1, until step M3.28) with the wait: 201, because a
 *       token's request has no admission instant and counts from the handler's first line.
 *   <li>Admitted by its session cookie, without the wait: 201.
 * </ul>
 *
 * <p>Planted faults (E177): (1) T0 left at the first line and (2) {@code sinceAdmission()} answering zero each turn the
 * first case red (201 for 408).
 *
 * <p><b>No secret in the output.</b> The session is held only as a {@link Browser}, which masks its values, and MockMvc's
 * printing of a failed case's requests, which would show the cookie, the CSRF value and the binding, is off on the base
 * class ({@code @AutoConfigureMockMvc(print = MockMvcPrint.NONE)}; Erratum 7, E197). Synthetic data only.
 */
@SpringBootTest(
        properties = {
            ImportGateCase.DAILY_PURGE,
            ImportGateCase.DAILY_RETENTION,
            "labplatform.imports.request-deadline=PT10S",
            "labplatform.imports.write-allowance=PT3S",
            "labplatform.imports.receive-deadline=PT2S"
        })
@ActiveProfiles({"test", "ci"})
@Import(ImportAdmissionIT.WaitAfterAdmission.class)
class ImportAdmissionIT extends ImportGateCase {

    /** Longer than the receive deadline (2 s) and shorter than the parse deadline (10 - 3 = 7 s). */
    static final Duration WAIT = Duration.ofSeconds(3);

    @Autowired
    UploadSlots slots;

    @Autowired
    ArmedWait held;

    @BeforeEach
    void disarmed() {
        held.disarm();
    }

    @AfterEach
    void disarmAfter() {
        held.disarm();
    }

    @Test
    void aCookieAdmittedUploadHeldPastTheReceiveDeadlineIsTooSlowAtItsFirstRead() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, USERNAME, PASSWORD);
        Stored before = stored();
        byte[] body = SyntheticFiles.template("glucose").bytes();
        held.arm();

        MvcResult result = mockMvc.perform(as(browser, upload(body))).andReturn();

        assertThat(result.getResponse().getStatus())
                .as("R counts from the admission, 3 s before the handler's first line")
                .isEqualTo(408);
        String answer = result.getResponse().getContentAsString();
        assertThat(jsonMapper.readTree(answer).get("type").asString()).isEqualTo("/problems/upload-too-slow");
        assertThat(held.waited()).as("the filter held this upload").isEqualTo(1);
        assertThat(stored()).as("nothing written").isEqualTo(before);
        assertThat(slots.free()).as("both slots free").isEqualTo(2);
        assertThat(slots.holds(userId(USERNAME))).as("the person holds no slot").isFalse();
        UploadTraces.assertRepeatsNothingSent(
                answer, "department=haem-chem&test=glucose\n" + new String(body, StandardCharsets.US_ASCII));
    }

    /** The control: the same wait, a token's request, whose T0 is the handler's first line until step M3.28. */
    @Test
    void theSameUploadByBearerTokenCountsFromTheHandlersFirstLine() throws Exception {
        String token = token();
        held.arm();

        MvcResult result = mockMvc.perform(
                        upload(SyntheticFiles.template("glucose").bytes())
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        assertThat(held.waited()).as("the filter held this upload too").isEqualTo(1);
    }

    @Test
    void aCookieAdmittedUploadThatIsNotHeldIsLoaded() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, USERNAME, PASSWORD);

        MvcResult result = mockMvc.perform(
                        as(browser, upload(SyntheticFiles.template("glucose").bytes())))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        assertThat(held.waited()).as("disarmed: no wait").isZero();
    }

    // ==== helpers ====

    /** What the upload can store: loads, staged rows and the upload's audit rows. */
    record Stored(long loads, long rows, long auditRows) {}

    Stored stored() {
        return new Stored(
                jdbc.sql("SELECT count(*) FROM import_batch").query(Long.class).single(),
                jdbc.sql("SELECT count(*) FROM import_row").query(Long.class).single(),
                jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'IMPORT_BATCH_STAGED'")
                        .query(Long.class)
                        .single());
    }

    static MockHttpServletRequestBuilder upload(byte[] body) {
        return post("/api/v1/imports")
                .param("department", "haem-chem")
                .param("test", "glucose")
                .contentType("text/csv")
                .content(body);
    }

    /** The filter's switch: armed, the next upload waits {@link #WAIT} once; disarmed (the default), none does. */
    static final class ArmedWait {

        private final AtomicBoolean armed = new AtomicBoolean();
        private final AtomicInteger waited = new AtomicInteger();

        void arm() {
            armed.set(true);
        }

        void disarm() {
            armed.set(false);
            waited.set(0);
        }

        /** How many uploads waited since the case began. */
        int waited() {
            return waited.get();
        }

        void waitIfArmed() {
            if (!armed.getAndSet(false)) {
                return;
            }
            try {
                Thread.sleep(WAIT.toMillis());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting", interrupted);
            }
            waited.incrementAndGet();
        }
    }

    /** Nested, and a test configuration, so no component scan finds it; this class imports it. */
    @TestConfiguration(proxyBeanMethods = false)
    static class WaitAfterAdmission {

        @Bean
        ArmedWait armedWait() {
            return new ArmedWait();
        }

        @Bean
        FilterRegistrationBean<Filter> waitAfterAdmissionFilter(ArmedWait armedWait) {
            FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>((request, response, chain) -> {
                armedWait.waitIfArmed();
                chain.doFilter(request, response);
            });
            registration.addUrlPatterns("/api/v1/imports");
            registration.setOrder(Ordered.LOWEST_PRECEDENCE);
            return registration;
        }
    }
}
