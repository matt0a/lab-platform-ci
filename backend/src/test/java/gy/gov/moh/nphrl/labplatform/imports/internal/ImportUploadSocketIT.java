package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusFile;
import gy.gov.moh.nphrl.labplatform.imports.corpus.HostileFiles;
import gy.gov.moh.nphrl.labplatform.imports.corpus.RequestRecipes.RawRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.test.context.ActiveProfiles;

/**
 * The receive phase over a real socket (main-application plan 5c (c) phase 1, step S5.10b, as changed by Erratum 1's
 * E1, E3, E11, E12, E13 and E21 and Erratum 4's E103), in the default context (two upload slots, from S5.10i), with a
 * receive deadline of 8 s so that a trickle ends in seconds (the start rule allows up to 25 s with the other defaults).
 *
 * <ul>
 *   <li>The connector's three settings, read back from the running server's protocol handler.
 *   <li>Stall: Tomcat's 408 no sooner than 5 s after the last byte and before the hang guard, with Boot's error answer
 *       (which settles E3's open point); nothing stored; Tomcat's work folder unchanged and no new temporary file
 *       holding the body.
 *   <li>Trickle: the application's 408 {@code upload-too-slow} no sooner than {@code R} and by {@code R + 5 s}.
 *   <li>Closed side: Tomcat's 400 with Boot's error answer; nothing stored. Reset: nothing stored.
 *   <li>Code review round 1, finding 2: a non-default reader limit in force ({@code max-rows} 4: none of the other
 *       cases reaches the reader): the five-row template is refused {@code TOO_MANY_ROWS}.
 *   <li>Privacy review round 1, note 7: the log lines of the stall's 408 and the closed side's 400 hold no marker of the
 *       body.
 * </ul>
 *
 * Synthetic data only: the corpus's glucose template and samples, and a role-style login with a fake password.
 */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
            ImportGateCase.DAILY_PURGE,
            ImportGateCase.DAILY_RETENTION,
            "labplatform.imports.receive-deadline=PT8S",
            "labplatform.imports.max-rows=" + ImportUploadSocketIT.MAX_ROWS
        })
@ActiveProfiles({"test", "ci"})
@ExtendWith(OutputCaptureExtension.class)
class ImportUploadSocketIT extends ImportUploadSocketCase {

    /** A row limit below the template's five rows (code review round 1, finding 2). */
    static final String MAX_ROWS = "4";

    /** The test's own logger: the log scan's positive control writes through it. */
    private static final Logger log = LoggerFactory.getLogger(ImportUploadSocketIT.class);

    static final Duration RECEIVE_DEADLINE = Duration.ofSeconds(8);

    /** The time a reset's ending is given before the tables are read (the server's read fails at once on a reset). */
    static final Duration AFTER_A_RESET = Duration.ofSeconds(3);

    @Autowired
    UploadSlots slots;

    @Test
    void theConnectorsThreeSettingsAreInForce() {
        assertThat(environment.getActiveProfiles()).containsExactlyInAnyOrder("test", "ci");
        AbstractHttp11Protocol<?> protocol = (AbstractHttp11Protocol<?>) ((TomcatWebServer) context.getWebServer())
                .getTomcat()
                .getConnector()
                .getProtocolHandler();

        assertThat(protocol.getDisableUploadTimeout()).isFalse();
        assertThat(protocol.getConnectionUploadTimeout()).isEqualTo(5_000);
        assertThat(protocol.getContinueResponseTiming()).isEqualTo("onRead");
    }

    @Test
    void aSenderThatStopsGetsTomcats408AfterTheReadTimeoutAndNothingIsStored() throws Exception {
        Stored before = stored();
        Set<String> work = workFolder();
        Set<String> temporary = UploadTraces.files(UploadTraces.temporaryFolder());
        RawRequest request = template();
        byte[] half = Arrays.copyOf(request.body(), request.body().length / 2);
        assertThat(new String(half, StandardCharsets.US_ASCII))
                .as("code review round 1, finding 7: the half body sent holds the scan's marker")
                .contains(UploadTraces.BODY_MARKER);

        try (RawHttp raw = new RawHttp(port)) {
            raw.send(request.head());
            raw.send(half);
            RawHttp.Answer answer = raw.readAnswer();

            assertThat(Duration.ofNanos(answer.arrivedNanos() - raw.lastByteNanos()))
                    .as("no sooner than the upload read timeout after the last byte")
                    .isGreaterThanOrEqualTo(READ_TIMEOUT.minus(GRANULARITY));
            assertBootsErrorAnswer(answer, 408, request);
        }
        assertThat(stored()).as("nothing in any table").isEqualTo(before);
        assertThat(workFolder()).as("Tomcat's work folder").isEqualTo(work);
        UploadTraces.assertNoNewTemporaryFileHoldsTheBody(temporary);
    }

    @Test
    void aSenderThatTricklesGetsTheApplications408ByTheReceiveDeadlinePlusOneReadTimeout() throws Exception {
        Stored before = stored();
        Set<String> temporary = UploadTraces.files(UploadTraces.temporaryFolder());
        RawRequest request = template();
        assertThat(request.body().length)
                .as("one byte every 4 s cannot finish before R")
                .isGreaterThanOrEqualTo(100);

        try (RawHttp raw = new RawHttp(port)) {
            raw.send(request.head());
            long headSent = raw.lastByteNanos();
            raw.trickle(request.body(), Duration.ofSeconds(4));
            RawHttp.Answer answer = raw.readAnswer();

            Duration after = Duration.ofNanos(answer.arrivedNanos() - headSent);
            assertThat(after).as("no sooner than R").isGreaterThanOrEqualTo(RECEIVE_DEADLINE.minus(GRANULARITY));
            assertThat(after)
                    .as("by R plus one read timeout")
                    .isLessThanOrEqualTo(RECEIVE_DEADLINE.plus(READ_TIMEOUT).plus(LATE_BY));
            assertTheApplicationsAnswer(answer, 408, "/problems/upload-too-slow", request);
        }
        assertThat(stored()).as("nothing written").isEqualTo(before);
        UploadTraces.assertNoNewTemporaryFileHoldsTheBody(temporary);
    }

    @Test
    void aSenderThatClosesItsSideMidBodyGetsTomcats400AndNothingIsStored() throws Exception {
        Stored before = stored();
        RawRequest request = template();

        try (RawHttp raw = new RawHttp(port)) {
            raw.send(request.head());
            raw.send(Arrays.copyOf(request.body(), request.body().length / 2));
            raw.shutdownOutput();
            assertBootsErrorAnswer(raw.readAnswer(), 400, request);
        }
        assertThat(stored()).as("nothing stored").isEqualTo(before);
    }

    /**
     * S5.10i (E21 New (2), moved by E103): the 429 when both slots are taken. Two uploads each trickle one byte every
     * 4 s, so neither times out before the third is answered; the third is sent only once the slot seam shows 0 free
     * permits, and its 429 is read. Then both are reset, and both slots come back.
     */
    @Test
    void aThirdUploadWhileBothSlotsAreTakenIsBusy() throws Exception {
        assertThat(slots.free()).as("the default context: two slots").isEqualTo(2);
        Stored before = stored();
        RawRequest request = template();
        try (RawHttp first = new RawHttp(port);
                RawHttp second = new RawHttp(port);
                RawHttp third = new RawHttp(port)) {
            for (RawHttp trickling : new RawHttp[] {first, second}) {
                trickling.send(request.head());
                trickling.trickle(request.body(), Duration.ofSeconds(4));
            }
            awaitFree(0);

            third.send(request.whole());
            RawHttp.Answer answer = third.readAnswer();

            assertTheApplicationsAnswer(answer, 429, "/problems/import-busy", request);
            first.reset();
            second.reset();
        }
        awaitFree(2);
        assertThat(stored()).as("nothing written").isEqualTo(before);
    }

    /** Waits for {@code expected} free slots, failing after ten seconds. */
    void awaitFree(int expected) throws InterruptedException {
        long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (slots.free() != expected) {
            if (System.nanoTime() > until) {
                throw new AssertionError("free slots stayed " + slots.free() + ", expected " + expected);
            }
            Thread.sleep(20);
        }
    }

    @Test
    void aResetMidBodyStoresNothing() throws Exception {
        Stored before = stored();
        RawRequest request = template();

        RawHttp raw = new RawHttp(port);
        raw.send(request.head());
        raw.send(Arrays.copyOf(request.body(), request.body().length / 2));
        raw.reset();
        Thread.sleep(AFTER_A_RESET.toMillis());

        assertThat(stored()).as("nothing stored").isEqualTo(before);
    }

    /**
     * Code review round 1, finding 2: the reader is given the settings' limits. With {@code max-rows} 4 in force, the
     * five-row template sent whole is refused {@code TOO_MANY_ROWS} (201, a {@code REFUSED} load). The three reader
     * limits travel in one value ({@code CsvRowSource.Limits}, built by {@code ImportsProperties.readerLimits()} and
     * passed as one constructor argument), so this one case proves the wiring of the cell and record limits too; that
     * value's mapping is {@code ImportsPropertiesTest}'s.
     */
    @Test
    void aNonDefaultRowLimitIsTheReadersLimit() throws Exception {
        assertThat(environment.getProperty("labplatform.imports.max-rows")).isEqualTo(MAX_ROWS);

        try (RawHttp raw = new RawHttp(port)) {
            raw.send(template().whole());
            RawHttp.Answer answer = raw.readAnswer();

            assertThat(answer.status()).isEqualTo(201);
            assertThat(jsonMapper.readTree(answer.body()).get("status").asString())
                    .isEqualTo("REFUSED");
            assertThat(jsonMapper.readTree(answer.body()).get("outcomeCode").asString())
                    .isEqualTo(ReadCode.TOO_MANY_ROWS.code());
        }
    }

    /**
     * Privacy review round 1, note 7: the log lines written while the server ends a stalled body (Tomcat's 408) and a
     * body whose sender closed its side (Tomcat's 400) hold no marker of the body. The body is a marker file of the corpus
     * (its markers are not touched by the log scrubber, unlike accession numbers), sent all but its last byte, which
     * holds one. The control (E142): a marker logged through the application's logging is found by the same scan of the
     * captured output.
     */
    @Test
    void theStallsAndTheClosedSidesLogLinesHoldNoMarkerOfTheBody(CapturedOutput output) throws Exception {
        CorpusFile file = UploadFixtures.file("marker/number-and-released-at.csv");
        byte[] allButTheLast = Arrays.copyOf(file.bytes(), file.bytes().length - 1);
        assertThat(HostileFiles.MARKERS
                        .matcher(new String(allButTheLast, StandardCharsets.ISO_8859_1))
                        .find())
                .as("the body sent, all but its last byte, holds a marker")
                .isTrue();
        String head = "POST /api/v1/imports?department=haem-chem&test=glucose HTTP/1.1\r\n"
                + "Host: localhost\r\nContent-Type: text/csv\r\nContent-Length: " + file.bytes().length + "\r\n"
                + "Authorization: Bearer " + token() + "\r\n\r\n";
        int from = output.getAll().length();

        try (RawHttp raw = new RawHttp(port)) {
            raw.send(head.getBytes(StandardCharsets.US_ASCII));
            raw.send(allButTheLast);
            assertThat(raw.readAnswer().status()).isEqualTo(408);
        }
        try (RawHttp raw = new RawHttp(port)) {
            raw.send(head.getBytes(StandardCharsets.US_ASCII));
            raw.send(allButTheLast);
            raw.shutdownOutput();
            assertThat(raw.readAnswer().status()).isEqualTo(400);
        }
        Thread.sleep(AFTER_A_RESET.toMillis());

        assertThat(HostileFiles.MARKERS.matcher(output.getAll().substring(from)).find())
                .as("no marker of the body in the log lines of the two endings")
                .isFalse();

        java.util.regex.Matcher marker =
                HostileFiles.MARKERS.matcher(new String(allButTheLast, StandardCharsets.ISO_8859_1));
        assertThat(marker.find()).isTrue();
        int before = output.getAll().length();
        log.info("Positive control of the marker scan: {}", marker.group());
        assertThat(HostileFiles.MARKERS
                        .matcher(output.getAll().substring(before))
                        .find())
                .as("the scan finds a marker that was logged")
                .isTrue();
    }
}
