package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import gy.gov.moh.nphrl.labplatform.imports.corpus.RequestRecipes.RawRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MvcResult;

/**
 * The upload slot's release, in a context of its own with one slot (main-application plan 5c (c)'s limits table,
 * step S5.10i, exactly as Erratum 1's E21 New (2) writes it and Erratum 4's E103 moves it): with two slots, one leaked
 * permit would still admit a second upload.
 *
 * <ul>
 *   <li>The context is fresh, so the semaphore starts clean; before each case its free permits, read through the
 *       package-private seam ({@link UploadSlots#free()}), are 1.
 *   <li>After each ending they are 1 again, and a second upload is admitted (201). The endings: success, a reader
 *       refusal, the stall's 408, the trickle's 408, the 400, a reset and an exception in parsing.
 *   <li>Every in-flight ending (the stall, the trickle, the closed side, the reset) first proves that the slot was
 *       taken by THIS request: the seam reports 0 free permits, and the first-read latch ({@link UploadProbes.FirstRead})
 *       confirms that the request reached its body read. Only then does the case stall, close or reset.
 *   <li>The permits are read once the sender has read the answer (the handler's {@code finally} runs before the answer
 *       is written); for the reset, which the sender cannot observe, the case awaits 1 free permit under a hang guard
 *       and then admits a replacement upload, which must succeed.
 * </ul>
 *
 * A receive deadline of 8 s, as in {@link ImportUploadSocketIT}. Synthetic data only.
 */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
            ImportGateCase.DAILY_PURGE,
            ImportGateCase.DAILY_RETENTION,
            "labplatform.imports.receive-deadline=PT8S",
            "labplatform.imports.uploads-at-once=1",
            // S5.10j: a body limit below the default, above every file these cases send.
            "labplatform.imports.body-limit-bytes=" + ImportUploadOneSlotIT.BODY_LIMIT
        })
@ActiveProfiles({"test", "ci"})
@Import(UploadProbes.class)
class ImportUploadOneSlotIT extends ImportUploadSocketCase {

    /** Waits for a state the server reaches on its own (a slot taken or given back): the hang guard of the seam. */
    static final Duration STATE_BOUND = Duration.ofSeconds(10);

    /** The non-default body limit of this context (S5.10j). */
    static final String BODY_LIMIT = "100000";

    @Autowired
    UploadSlots slots;

    @Autowired
    UploadProbes.FirstRead firstRead;

    @Autowired
    UploadProbes.ArmedHooks hooks;

    /** A fresh context: the semaphore starts clean, at one free slot (E21, round 1, finding 7). */
    @BeforeEach
    void oneFreeSlotBeforeEachCase() {
        hooks.disarm();
        assertThat(slots.free()).as("one free slot before the case").isEqualTo(1);
    }

    @AfterEach
    void disarm() {
        hooks.disarm();
    }

    @Test
    void afterASuccess() throws Exception {
        try (RawHttp raw = new RawHttp(port)) {
            raw.send(template().whole());
            assertThat(raw.readAnswer().status()).isEqualTo(201);
        }
        theSlotIsFreeAndASecondUploadIsAdmitted();
    }

    @Test
    void afterAReaderRefusal() throws Exception {
        try (RawHttp raw = new RawHttp(port)) {
            raw.send(
                    withBody(UploadFixtures.file("excel/semicolon.csv").bytes()).whole());
            RawHttp.Answer answer = raw.readAnswer();
            assertThat(answer.status()).isEqualTo(201);
            assertThat(jsonMapper.readTree(answer.body()).get("status").asString())
                    .isEqualTo("REFUSED");
        }
        theSlotIsFreeAndASecondUploadIsAdmitted();
    }

    @Test
    void afterTheStallsTomcat408() throws Exception {
        try (RawHttp raw = halfSentAndReading()) {
            assertThat(raw.readAnswer().status()).isEqualTo(408);
        }
        theSlotIsFreeAndASecondUploadIsAdmitted();
    }

    @Test
    void afterTheTricklesApplication408() throws Exception {
        RawRequest request = template();
        CountDownLatch reading = firstRead.arm();
        try (RawHttp raw = new RawHttp(port)) {
            raw.send(request.head());
            raw.trickle(request.body(), Duration.ofSeconds(4));
            UploadProbes.FirstRead.await(reading, STATE_BOUND);
            assertThat(slots.free()).as("this request holds the slot").isZero();
            RawHttp.Answer answer = raw.readAnswer();
            assertThat(answer.status()).isEqualTo(408);
            assertThat(jsonMapper.readTree(answer.body()).get("type").asString())
                    .isEqualTo("/problems/upload-too-slow");
        }
        theSlotIsFreeAndASecondUploadIsAdmitted();
    }

    @Test
    void afterTheClosedSides400() throws Exception {
        try (RawHttp raw = halfSentAndReading()) {
            raw.shutdownOutput();
            assertThat(raw.readAnswer().status()).isEqualTo(400);
        }
        theSlotIsFreeAndASecondUploadIsAdmitted();
    }

    /** The sender cannot observe a reset's ending: the case awaits one free slot under the bound, then replaces. */
    @Test
    void afterAReset() throws Exception {
        RawHttp raw = halfSentAndReading();
        raw.reset();
        awaitFree(1);
        theSlotIsFreeAndASecondUploadIsAdmitted();
    }

    @Test
    void afterAnExceptionInParsing() throws Exception {
        hooks.armBeforeParse(() -> {
            throw new IllegalStateException("planted by the test");
        });
        try (RawHttp raw = new RawHttp(port)) {
            raw.send(template().whole());
            assertThat(raw.readAnswer().status()).isEqualTo(500);
        }
        theSlotIsFreeAndASecondUploadIsAdmitted();
    }

    /**
     * S5.10j (E92, E127): a non-default limit is in force, and the check comes before the read. A request whose
     * {@code Content-Length} is one byte over the setting, with no body sent, is answered 413 {@code file-too-large} at
     * once (well before the upload read timeout, which a request that waited for its body would meet), and the slot
     * stays free. No second safeguard: S5.10's bounded buffer would answer 413 only once a body passed the limit, and
     * none is sent.
     */
    @Test
    void aDeclaredLengthOneOverTheSettingIsRefusedAtOnceWithNoBodySent() throws Exception {
        int overTheLimit = Integer.parseInt(BODY_LIMIT) + 1;
        assertThat(overTheLimit)
                .as("below the default, so only the setting refuses it")
                .isLessThan(Integer.parseInt(ImportsProperties.DEFAULT_BODY_LIMIT_BYTES));
        Stored before = stored();
        String head = new String(template().head(), StandardCharsets.US_ASCII)
                .replaceFirst("Content-Length: [0-9]+", "Content-Length: " + overTheLimit);

        try (RawHttp raw = new RawHttp(port)) {
            raw.send(head.getBytes(StandardCharsets.US_ASCII));
            RawHttp.Answer answer = raw.readAnswer();

            assertThat(answer.status()).isEqualTo(413);
            assertThat(Duration.ofNanos(answer.arrivedNanos() - raw.lastByteNanos()))
                    .as("at once: before the upload read timeout")
                    .isLessThan(READ_TIMEOUT.minus(Duration.ofSeconds(2)));
            assertThat(jsonMapper.readTree(answer.body()).get("type").asString())
                    .isEqualTo("/problems/file-too-large");
        }
        assertThat(slots.free()).as("the slot stays free").isEqualTo(1);
        assertThat(stored()).isEqualTo(before);
    }

    /** E24 (S5.10d): the list of loads carries the body limit in force, here this context's non-default one. */
    @Test
    void theListOfLoadsCarriesTheBodyLimitInForce() throws Exception {
        MvcResult list = mockMvc.perform(get("/api/v1/imports")
                        .param("department", "haem-chem")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token()))
                .andReturn();

        assertThat(list.getResponse().getStatus()).isEqualTo(200);
        assertThat(jsonMapper
                        .readTree(list.getResponse().getContentAsString())
                        .get("uploadLimitBytes")
                        .asInt())
                .as("the setting, not the default")
                .isEqualTo(Integer.parseInt(BODY_LIMIT))
                .isNotEqualTo(Integer.parseInt(ImportsProperties.DEFAULT_BODY_LIMIT_BYTES));
    }

    // ==== helpers ====

    /** After an ending: one free slot, and a replacement upload is admitted (201), after which the slot is free again. */
    void theSlotIsFreeAndASecondUploadIsAdmitted() throws Exception {
        assertThat(slots.free()).as("one free slot after the ending").isEqualTo(1);
        UploadFixtures.removeLoadsAndCorpusResults(jdbc);
        try (RawHttp replacement = new RawHttp(port)) {
            replacement.send(template().whole());
            assertThat(replacement.readAnswer().status())
                    .as("the replacement upload is admitted")
                    .isEqualTo(201);
        }
        assertThat(slots.free()).isEqualTo(1);
    }

    /**
     * Sends the head and half the body, and returns once THIS request has reached its body read (the first-read latch)
     * and holds the one slot (the seam's 0).
     */
    RawHttp halfSentAndReading() throws Exception {
        RawRequest request = template();
        CountDownLatch reading = firstRead.arm();
        RawHttp raw = new RawHttp(port);
        raw.send(request.head());
        raw.send(Arrays.copyOf(request.body(), request.body().length / 2));
        UploadProbes.FirstRead.await(reading, STATE_BOUND);
        assertThat(slots.free()).as("this request holds the slot").isZero();
        return raw;
    }

    /** Waits for {@code expected} free slots, failing at {@link #STATE_BOUND}. */
    void awaitFree(int expected) throws InterruptedException {
        long until = System.nanoTime() + STATE_BOUND.toNanos();
        while (slots.free() != expected) {
            if (System.nanoTime() > until) {
                throw new AssertionError("free slots stayed " + slots.free() + ", expected " + expected);
            }
            Thread.sleep(20);
        }
    }

    /** The template's request with another body and its length. */
    RawRequest withBody(byte[] body) throws Exception {
        return withBody(template(), body);
    }
}
