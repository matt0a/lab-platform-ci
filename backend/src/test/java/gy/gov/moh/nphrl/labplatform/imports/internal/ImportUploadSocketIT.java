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
 *   <li>E181 (c): the application's 408 and 429 for a marker file hold no marker of it.
 *   <li>One slot per person (S5.10q): a second upload by a person who holds a slot is busy, another person's admitted.
 *   <li>The limit on one person's uploads (S5.10t): two that ended while being received (Tomcat's 408 and the
 *       application's) count, and the third is 429 {@code import-limit-reached}.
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
            "labplatform.imports.max-rows=" + ImportUploadSocketIT.MAX_ROWS,
            // S5.10t: one person's uploads per hour. No case's login makes more than two that take a slot, but the one
            // that tests the limit; the counts are forgotten before each case.
            "labplatform.imports.uploads-per-person-per-hour=2"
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

    /**
     * Erratum 6's E181 (c): the 408 repeats no value cell of what the server had received. The headers, then at once the
     * body up to and including its first {@link HostileFiles#MARKERS} match, then the rest one byte every 4 s, so the
     * marker reaches the server before {@code R} and the body cannot finish before it. The control reads the bytes the
     * client wrote before it read the answer.
     */
    @Test
    void theTricklesApplication408HoldsNoMarkerOfTheBodyReceived() throws Exception {
        RawRequest request = withBody(
                template(),
                UploadFixtures.file("marker/number-and-released-at.csv").bytes());
        java.util.regex.Matcher first =
                HostileFiles.MARKERS.matcher(new String(request.body(), StandardCharsets.ISO_8859_1));
        assertThat(first.find()).as("the body holds a marker").isTrue();
        byte[] rest = Arrays.copyOfRange(request.body(), first.end(), request.body().length);
        assertThat(rest.length).as("one byte every 4 s cannot finish before R").isGreaterThanOrEqualTo(3);

        try (RawHttp raw = new RawHttp(port)) {
            raw.send(request.head());
            raw.send(Arrays.copyOf(request.body(), first.end()));
            raw.trickle(rest, Duration.ofSeconds(4));
            byte[] sentBeforeTheAnswer = raw.sent();
            RawHttp.Answer answer = raw.readAnswer();

            assertThat(answer.status()).isEqualTo(408);
            // The query and accession scan first, so a red marker scan is the marker's alone.
            assertTheApplicationsAnswer(answer, 408, "/problems/upload-too-slow", request);
            UploadTraces.assertHoldsNoMarker(answer.body(), sentBeforeTheAnswer);
        }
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
     * permits, and its 429 is read. Then both are reset, and both slots come back. Three different people of the
     * department (S5.10q), so the 429 is the full semaphore's and not the per-person rule's. The third sends a marker file
     * (E181 (c)): a pin that the fixed body repeats nothing of the request; since the 429 comes before the first read, no
     * fault in the body's handling could turn the marker scan red, and its real guard is the scan of the query values.
     */
    @Test
    void aThirdUploadWhileBothSlotsAreTakenIsBusy() throws Exception {
        assertThat(slots.free()).as("the default context: two slots").isEqualTo(2);
        Stored before = stored();
        RawRequest firstRequest = template();
        RawRequest secondRequest = template(SECOND_USERNAME);
        RawRequest thirdRequest = withBody(
                template(THIRD_USERNAME),
                UploadFixtures.file("marker/number-and-released-at.csv").bytes());
        try (RawHttp first = new RawHttp(port);
                RawHttp second = new RawHttp(port);
                RawHttp third = new RawHttp(port)) {
            first.send(firstRequest.head());
            first.trickle(firstRequest.body(), Duration.ofSeconds(4));
            second.send(secondRequest.head());
            second.trickle(secondRequest.body(), Duration.ofSeconds(4));
            awaitFree(0);
            assertThat(slots.holds(userId(THIRD_USERNAME)))
                    .as("the third person holds no slot, so only the full semaphore refuses them")
                    .isFalse();

            third.send(thirdRequest.whole());
            RawHttp.Answer answer = third.readAnswer();

            UploadTraces.assertHoldsNoMarker(answer.body(), third.sent());
            assertTheApplicationsAnswer(answer, 429, "/problems/import-busy", thirdRequest);
            first.reset();
            second.reset();
        }
        awaitFree(2);
        assertThat(stored()).as("nothing written").isEqualTo(before);
    }

    /**
     * S5.10q (Erratum 6, E175; register item 166): one upload slot per person. Person A trickles and holds one of the two
     * slots; A's second upload is answered 429 {@code import-busy} with a slot still free, and writes nothing; person B's
     * upload takes that slot (201: its load is refused by this context's row limit, which stores a load). A's trickle is
     * then reset, and the permit and A's hold go together.
     */
    @Test
    void aSecondUploadByAPersonWhoHoldsASlotIsBusyAndAnotherPersonIsAdmitted() throws Exception {
        assertThat(slots.free()).as("the default context: two slots").isEqualTo(2);
        RawRequest ofA = template();
        RawRequest ofB = template(SECOND_USERNAME);
        java.util.UUID personA = userId(USERNAME);
        Stored before = stored();
        try (RawHttp trickling = new RawHttp(port);
                RawHttp secondOfA = new RawHttp(port);
                RawHttp firstOfB = new RawHttp(port)) {
            trickling.send(ofA.head());
            trickling.trickle(ofA.body(), Duration.ofSeconds(4));
            awaitFree(1);
            assertThat(slots.holds(personA)).as("A holds the slot taken").isTrue();

            secondOfA.send(ofA.whole());
            assertTheApplicationsAnswer(secondOfA.readAnswer(), 429, "/problems/import-busy", ofA);
            assertThat(slots.free()).as("a slot was free, and still is").isEqualTo(1);
            assertThat(slots.holds(personA))
                    .as("A's refused upload does not give back A's running one")
                    .isTrue();
            assertThat(stored()).as("nothing written").isEqualTo(before);

            firstOfB.send(ofB.whole());
            assertThat(firstOfB.readAnswer().status())
                    .as("another person is admitted")
                    .isEqualTo(201);
            trickling.reset();
        }
        awaitFree(2);
        assertThat(slots.holds(personA)).as("A's hold went with the permit").isFalse();
    }

    /**
     * Codex's re-check of Erratum 6 (28 Dec 2026; E176a: every upload that took a slot counts, whatever it ends in): two
     * uploads end while their body is being received, one stalled (Tomcat's 408) and one trickled (the application's 408),
     * so nothing of them is stored, and the person's third, a whole file, is at this context's limit of two.
     */
    @Test
    void uploadsThatEndedWhileBeingReceivedCountTowardsThePersonsLimit() throws Exception {
        Stored before = stored();
        RawRequest request = template();
        try (RawHttp stalled = new RawHttp(port)) {
            stalled.send(request.head());
            stalled.send(Arrays.copyOf(request.body(), request.body().length / 2));
            assertThat(stalled.readAnswer().status()).as("the first upload").isEqualTo(408);
        }
        try (RawHttp trickled = new RawHttp(port)) {
            trickled.send(request.head());
            trickled.trickle(request.body(), Duration.ofSeconds(4));
            assertTheApplicationsAnswer(trickled.readAnswer(), 408, "/problems/upload-too-slow", request);
        }

        try (RawHttp third = new RawHttp(port)) {
            third.send(request.whole());
            assertTheApplicationsAnswer(third.readAnswer(), 429, "/problems/import-limit-reached", request);
        }

        assertThat(slots.free()).as("both slots free").isEqualTo(2);
        assertThat(stored()).as("nothing written by any of the three").isEqualTo(before);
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
