package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.imports.corpus.RequestRecipes;
import gy.gov.moh.nphrl.labplatform.imports.corpus.RequestRecipes.RawRequest;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import tools.jackson.databind.JsonNode;

/**
 * The shared part of the upload's socket contexts (main-application plan 5c (c) phase 1; steps S5.10b, S5.10i, S5.10j):
 * a running server on a random port, reached with {@link RawHttp}, so a case decides byte by byte what the server
 * receives and when. Its name does not end in {@code IT}, so no run selects it on its own (Erratum 5 to section 5c,
 * E141: one top-level {@code …IT} class per context).
 *
 * <p>It builds on {@link ImportGateCase} (the builder's choice, recorded in the evidence of S5.10b): the same synthetic
 * Data entry login of Haem/Chem with its fake password, the corpus's samples, the loads removed before each case, and
 * the context closed after its class. Each context runs under {@code test,ci} (so imports are open and loads are
 * synthetic) with the purge's and retention's daily schedules (E141).
 *
 * <p>What a case asserts is <b>when the answer arrives and what was stored</b>, never when the connection closes (E21).
 */
abstract class ImportUploadSocketCase extends ImportGateCase {

    /** The upload read timeout the connector is given ({@link UploadConnectorCustomizer}). */
    static final Duration READ_TIMEOUT = Duration.ofMillis(UploadConnectorCustomizer.UPLOAD_READ_TIMEOUT_MILLIS);

    /** Clock granularity between the test's clock and the server's: the only slack in "no sooner than". */
    static final Duration GRANULARITY = Duration.ofMillis(50);

    /** Scheduling slack in "by": a thread may be late to wake. */
    static final Duration LATE_BY = Duration.ofSeconds(2);

    @LocalServerPort
    int port;

    @Autowired
    ServletWebServerApplicationContext context;

    /** The glucose template as a raw {@code text/csv} request with its length and the case's bearer token. */
    RawRequest template() throws Exception {
        return template(USERNAME);
    }

    /** As {@link #template()}, sent by the login {@code username} ({@link ImportGateCase#token(String)}). */
    RawRequest template(String username) throws Exception {
        return RequestRecipes.textCsvTemplate().withHeader("Authorization", "Bearer " + token(username));
    }

    /** {@code request} with another body and that body's length. */
    static RawRequest withBody(RawRequest request, byte[] body) {
        String head = new String(request.head(), StandardCharsets.US_ASCII)
                .replaceFirst("Content-Length: [0-9]+", "Content-Length: " + body.length);
        return new RawRequest("body", head.getBytes(StandardCharsets.US_ASCII), body);
    }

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

    /**
     * Boot's error answer for a request the container ended (E3): {@code application/json} with exactly
     * {@code timestamp}, {@code status}, {@code error} and {@code path}, the path {@code /api/v1/imports}, and nothing
     * of what was sent ({@link UploadTraces#assertRepeatsNothingSent}, with its control).
     */
    void assertBootsErrorAnswer(RawHttp.Answer answer, int status, RawRequest sent) {
        assertThat(answer.status()).isEqualTo(status);
        assertThat(answer.headers().get("content-type"))
                .as("Boot's error answer, not the security chain's (E3's open point)")
                .startsWith("application/json");
        JsonNode body = jsonMapper.readTree(answer.body());
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("timestamp", "status", "error", "path");
        assertThat(body.get("path").asString()).isEqualTo("/api/v1/imports");
        assertThat(body.get("status").asInt()).isEqualTo(status);
        UploadTraces.assertRepeatsNothingSent(answer.body(), new String(sent.whole(), StandardCharsets.US_ASCII));
    }

    /**
     * The application's own Problem Details answer (408, 429, 503; privacy review round 1, note 4): its status, its
     * problem type, and nothing of what was sent, as Boot's answer is scanned.
     */
    void assertTheApplicationsAnswer(RawHttp.Answer answer, int status, String type, RawRequest sent) {
        assertThat(answer.status()).isEqualTo(status);
        assertThat(answer.headers().get("content-type")).startsWith("application/problem+json");
        assertThat(jsonMapper.readTree(answer.body()).get("type").asString()).isEqualTo(type);
        UploadTraces.assertRepeatsNothingSent(answer.body(), new String(sent.whole(), StandardCharsets.US_ASCII));
    }

    /** The files of Tomcat's work folder for this context ({@code jakarta.servlet.context.tempdir}). */
    Set<String> workFolder() throws IOException {
        File folder = (File) context.getServletContext().getAttribute("jakarta.servlet.context.tempdir");
        return UploadTraces.files(folder.toPath());
    }
}
