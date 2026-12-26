package gy.gov.moh.nphrl.labplatform;

import static gy.gov.moh.nphrl.labplatform.ReporterWindow.CONSOLE_LINE;
import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.identity.internal.NoServletSessionExtension;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;

/**
 * A regression on Spring Boot's health endpoint (plan Amendment 24, change (f), step F.2): an unknown segment in the
 * MIDDLE of a health path answers 404, with no ERROR line. Since 4.1.3, {@code HealthEndpointSupport} answers 404 for
 * it; on 4.1.2, {@code getContributor} found no child for {@code nosuch} and the next loop's {@code Assert.state} threw
 * (4.1.2 lines 102 to 113): Tomcat logged the failure at ERROR ({@code Servlet.service() … threw exception}, cut by
 * text rule (d)), and the error dispatch to {@code /error}, which the API chain protects, answered an anonymous caller
 * 401 (observed at step F.2's fault 5 (ii); the plan had expected 500). {@code nosuch} is no group name, so the primary
 * group is used.
 *
 * <p>Its own context, with {@code management.endpoint.health.show-components=always}, so that {@code getResult} passes
 * its {@code !showComponents && !isRoot} check (4.1.2 lines 85 to 90) and reaches {@code getContributor}; real HTTP on a
 * random port, so an unhandled failure goes through Tomcat as in production. Closed after the class.
 *
 * <p><b>Kept apart:</b> {@code ActuatorHealthSignedInIT}'s production assertion (components hidden, so 404 for a
 * component on both versions) is unchanged and is not this regression. Fault 5 (ii) of step F.2 runs this class on
 * Spring Boot 4.1.2: its status (401, after a normal start) and its ERROR-line assertion both fail.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = "management.endpoint.health.show-components=always")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
// Main-application plan M3.11: no servlet session in any run of this class (a real server, new since the 21 Dec draft).
@ExtendWith(NoServletSessionExtension.class)
class HealthUnknownSegmentIT {

    private static final HttpClient HTTP =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    @LocalServerPort
    private int port;

    @AfterAll
    static void close() {
        HTTP.close();
    }

    /** The control: with components shown, a known component's path reaches the contributor and answers. */
    @Test
    void aKnownComponentAnswers() throws Exception {
        assertThat(get("/actuator/health/db").statusCode())
                .as("the database component, shown in this context")
                .isEqualTo(200);
    }

    /**
     * Both halves are collected softly (code review round 1 of unit F-U1, suggestion 2), so that a regression shows
     * the status AND the ERROR line: fault 5 (ii) of step F.2 (Spring Boot 4.1.2) turns both red. An ERROR line is a
     * console line of the fixed pattern ({@link ReporterWindow#CONSOLE_LINE}, which every reporter window checks
     * against a real line) whose level is {@code ERROR}. That pattern reads colourless lines only, so the capture is
     * first shown to hold console lines it reads and no colour sequence.
     */
    @Test
    void anUnknownMiddleSegmentAnswersNotFoundWithoutAnErrorLine(CapturedOutput output) throws Exception {
        String before = output.getAll();
        assertThat(before.lines().anyMatch(line -> CONSOLE_LINE.matcher(line).matches()))
                .as("the capture holds console lines of the fixed pattern (not vacuous)")
                .isTrue();
        assertThat(before.contains("\u001B["))
                .as("the console writes without colour, so the pattern reads its levels")
                .isFalse();
        int start = before.length();

        HttpResponse<String> response = get("/actuator/health/nosuch/x");

        List<String> errors = errorLines(output.getAll().substring(start));
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(response.statusCode()).as("/actuator/health/nosuch/x").isEqualTo(404);
        softly.assertThat(errors).as("ERROR lines written for the request").isEmpty();
        softly.assertAll();
    }

    /** The console lines of the fixed pattern at ERROR in {@code text}. */
    static List<String> errorLines(String text) {
        return text.lines()
                .filter(line -> {
                    Matcher console = CONSOLE_LINE.matcher(line);
                    return console.matches() && console.group(1).equals("ERROR");
                })
                .toList();
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(30))
                .GET()
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
