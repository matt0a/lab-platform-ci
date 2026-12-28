package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * The limit on one person's uploads within an hour, at the endpoint (main-application plan 5c, step S5.10t, Erratum 6's
 * E176a; register item 166), in a context of its own with {@code uploads-per-person-per-hour} 2 and the default two upload
 * slots. The window itself is {@code UploadCountsTest}'s. Synthetic data only.
 *
 * <ul>
 *   <li>A person's third upload is 429 {@code import-limit-reached}, after a staged load and a refused file (both
 *       count): nothing written, nothing sent repeated, the slot and the person's hold given back.
 *   <li>Another person of the department is then still admitted.
 *   <li>An upload that ends before anything is stored counts too: here one whose transaction fails (503); one whose
 *       receive fails (408) is {@code ImportUploadSocketIT}'s, which needs a socket.
 *   <li>An upload answered 429 {@code import-busy} is not counted.
 * </ul>
 */
@SpringBootTest(
        properties = {
            ImportGateCase.DAILY_PURGE,
            ImportGateCase.DAILY_RETENTION,
            "labplatform.imports.uploads-per-person-per-hour=2"
        })
@ActiveProfiles({"test", "ci"})
@Import({DeadlineHooks.class, DelayedConnections.class})
class ImportUploadPerPersonIT extends ImportGateCase {

    @Autowired
    UploadSlots slots;

    @Autowired
    DeadlineHooks.Armed hooks;

    @Autowired
    DelayedConnections.Arm connections;

    @AfterEach
    void disarm() {
        hooks.disarm();
        connections.disarm();
    }

    @Test
    void aThirdUploadWithinTheHourIsRefusedAfterAStagedLoadAndARefusedFile() throws Exception {
        String token = token();
        reachTheLimit(token);
        long loads = loads();
        long audited = audited();
        byte[] body = SyntheticFiles.template("glucose").bytes();

        MvcResult third = upload(token, body);

        assertThat(third.getResponse().getStatus()).as("the third upload").isEqualTo(429);
        JsonNode problem = json(third);
        assertThat(problem.get("type").asString()).isEqualTo("/problems/import-limit-reached");
        assertThat(problem.get("detail").asString())
                .isEqualTo(
                        "You have uploaded the most files allowed in one hour. Nothing was loaded. Try again later.");
        assertThat(loads()).as("no load").isEqualTo(loads);
        assertThat(audited()).as("no audit row").isEqualTo(audited);
        assertThat(slots.free()).as("both slots free after the refusal").isEqualTo(2);
        assertThat(slots.holds(userId(USERNAME)))
                .as("the person's hold went with the permit")
                .isFalse();
    }

    /** The answer repeats nothing sent, and another person of the department is admitted. */
    @Test
    void theAnswerRepeatsNothingSentAndAnotherPersonIsAdmitted() throws Exception {
        String token = token();
        reachTheLimit(token);
        byte[] body = SyntheticFiles.template("glucose").bytes();

        MvcResult third = upload(token, body);

        assertThat(third.getResponse().getStatus()).isEqualTo(429);
        UploadTraces.assertRepeatsNothingSent(
                third.getResponse().getContentAsString(),
                "department=haem-chem&test=glucose\n" + new String(body, StandardCharsets.US_ASCII));
        assertThat(upload(token(SECOND_USERNAME), body).getResponse().getStatus())
                .as("another person's first upload")
                .isEqualTo(201);
    }

    /**
     * Codex's re-check of Erratum 6 (28 Dec 2026; E176a: every upload that took a slot counts, whatever it ends in): the
     * first upload fails in its transaction (503 {@code import-database-busy}), so it leaves nothing behind, and it uses
     * the allowance all the same: with one stored load after it, the third upload is at the limit.
     */
    @Test
    void anUploadWhoseTransactionFailedCountsThoughItStoredNothing() throws Exception {
        String token = token();
        byte[] body = SyntheticFiles.template("glucose").bytes();
        long before = loads();
        hooks.armBeforeParse(connections::failNext);
        MvcResult failed = upload(token, body);
        assertThat(failed.getResponse().getStatus()).as("the first upload").isEqualTo(503);
        assertThat(json(failed).get("type").asString()).isEqualTo("/problems/import-database-busy");
        assertThat(loads()).as("it stored nothing").isEqualTo(before);
        assertThat(upload(token, body).getResponse().getStatus())
                .as("the second upload")
                .isEqualTo(201);

        MvcResult third = upload(token, body);

        assertThat(third.getResponse().getStatus()).as("the third upload").isEqualTo(429);
        assertThat(json(third).get("type").asString()).isEqualTo("/problems/import-limit-reached");
    }

    /** An upload answered 429 is not counted: after a busy one, the person still has both uploads. */
    @Test
    void anUploadAnsweredBusyIsNotCounted() throws Exception {
        String token = token();
        UUID person = userId(USERNAME);
        assertThat(slots.tryTake(person)).as("the person holds a slot").isTrue();
        try {
            MvcResult busy = upload(token, SyntheticFiles.template("glucose").bytes());
            assertThat(busy.getResponse().getStatus()).isEqualTo(429);
            assertThat(json(busy).get("type").asString()).isEqualTo("/problems/import-busy");
        } finally {
            slots.giveBack(person);
        }

        reachTheLimit(token);
    }

    /** The person's two uploads of the hour: a staged load, then a file the reader refuses. */
    private void reachTheLimit(String token) throws Exception {
        MvcResult staged = upload(token, SyntheticFiles.template("glucose").bytes());
        assertThat(staged.getResponse().getStatus()).as("the first upload").isEqualTo(201);
        assertThat(json(staged).get("status").asString()).isEqualTo("STAGED");
        MvcResult refused =
                upload(token, UploadFixtures.file("excel/semicolon.csv").bytes());
        assertThat(refused.getResponse().getStatus()).as("the second upload").isEqualTo(201);
        assertThat(json(refused).get("status").asString()).isEqualTo("REFUSED");
    }

    private MvcResult upload(String token, byte[] body) throws Exception {
        return mockMvc.perform(post("/api/v1/imports")
                        .param("department", "haem-chem")
                        .param("test", "glucose")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType("text/csv")
                        .content(body))
                .andReturn();
    }

    private JsonNode json(MvcResult result) throws Exception {
        return jsonMapper.readTree(result.getResponse().getContentAsString());
    }

    private long audited() {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'IMPORT_BATCH_STAGED'")
                .query(Long.class)
                .single();
    }
}
