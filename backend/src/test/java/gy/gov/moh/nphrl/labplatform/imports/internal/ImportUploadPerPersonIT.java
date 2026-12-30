package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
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
 *   <li>Review round 1, privacy note 1: a person at the limit is refused before any slot is taken, so repeated tries keep
 *       no slot from anyone else; and when that first answer is stale, the count after the slot refuses the upload and
 *       gives the slot and the hold back.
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

    /** Data entry of Haem/Chem and Viewer of Serology: created by the one case that uses it. */
    private static final String ALSO_A_VIEWER = "imports.gate.entry.viewer";

    @Autowired
    WatchedSlots slots;

    @Autowired
    DeadlineHooks.Armed hooks;

    @Autowired
    DelayedConnections.Arm connections;

    @AfterEach
    void disarm() {
        hooks.disarm();
        connections.disarm();
        slots.reset();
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
        long auditedBefore = audited();
        hooks.armBeforeParse(connections::failNext);
        MvcResult failed = upload(token, body);
        assertThat(failed.getResponse().getStatus()).as("the first upload").isEqualTo(503);
        assertThat(json(failed).get("type").asString()).isEqualTo("/problems/import-database-busy");
        assertThat(loads()).as("it stored no load").isEqualTo(before);
        assertThat(audited()).as("and no audit row").isEqualTo(auditedBefore);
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

    /**
     * Review round 1, privacy note 1. One of the two slots is held by a third person, so a slot taken for a moment by a
     * refused try could answer the second person busy. The person at the limit repeats tries all the while the second
     * person uploads twice: none of those tries takes a slot, and both uploads are admitted.
     */
    @Test
    void aPersonAtTheLimitWhoRepeatsTriesTakesNoSlotFromAnotherPerson() throws Exception {
        String atTheLimit = token();
        String second = token(SECOND_USERNAME);
        token(THIRD_USERNAME);
        reachTheLimit(atTheLimit);
        UUID third = userId(THIRD_USERNAME);
        byte[] body = SyntheticFiles.template("glucose").bytes();
        slots.reset();
        AtomicBoolean stop = new AtomicBoolean();
        CountDownLatch firstTry = new CountDownLatch(1);
        Set<String> answersToTheTries = ConcurrentHashMap.newKeySet();
        List<Integer> secondPersons = new ArrayList<>();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        assertThat(slots.tryTake(third))
                .as("a third person holds one of the two slots")
                .isTrue();
        try {
            Future<Integer> tries = pool.submit(() -> {
                int made = 0;
                while (!stop.get()) {
                    MvcResult refused = upload(atTheLimit, body);
                    answersToTheTries.add(refused.getResponse().getStatus() + " "
                            + json(refused).get("type").asString());
                    made++;
                    firstTry.countDown();
                }
                return made;
            });
            assertThat(firstTry.await(30, TimeUnit.SECONDS))
                    .as("the tries have begun")
                    .isTrue();
            for (int upload = 0; upload < 2; upload++) {
                secondPersons.add(upload(second, body).getResponse().getStatus());
            }
            stop.set(true);

            assertThat(tries.get(30, TimeUnit.SECONDS)).as("tries made").isPositive();
        } finally {
            stop.set(true);
            slots.giveBack(third);
            pool.shutdownNow();
        }
        assertThat(slots.taken()).as("slots taken by the person at the limit").doesNotContain(userId(USERNAME));
        assertThat(answersToTheTries).containsExactly("429 /problems/import-limit-reached");
        assertThat(secondPersons).as("the second person's uploads, never busy").containsExactly(201, 201);
    }

    /**
     * The order for a person at the limit. While others hold every slot, the answer is {@code import-limit-reached}, not
     * {@code import-busy}: trying again in a minute would not help them, and it takes no slot to say so. While they hold
     * a slot themselves, a second upload is {@code import-busy}, as S5.10q says for anyone.
     */
    @Test
    void aPersonAtTheLimitIsToldSoWhileEverySlotIsTakenByOthers() throws Exception {
        String token = token();
        UUID person = userId(USERNAME);
        reachTheLimit(token);
        byte[] body = SyntheticFiles.template("glucose").bytes();
        List<UUID> others = List.of(UUID.randomUUID(), UUID.randomUUID());
        others.forEach(other -> assertThat(slots.tryTake(other)).isTrue());
        try {
            assertThat(slots.free()).as("both slots are taken").isZero();
            assertLimitReached(upload(token, body));
        } finally {
            others.forEach(slots::giveBack);
        }

        assertThat(slots.tryTake(person)).as("the person's own running upload").isTrue();
        try {
            MvcResult second = upload(token, body);
            assertThat(second.getResponse().getStatus()).isEqualTo(429);
            assertThat(json(second).get("type").asString()).isEqualTo("/problems/import-busy");
        } finally {
            slots.giveBack(person);
        }
    }

    /**
     * The limit is asked after every admission check: a person at it gets the same 404, 403 and 413 as anyone else. The
     * login loads files in Haem/Chem and is a Viewer in Serology, so it knows that department and may not load there.
     */
    @Test
    void aPersonAtTheLimitStillGetsTheAdmissionChecksAnswers() throws Exception {
        dataEntryOfHaemChem(ALSO_A_VIEWER);
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = 'VIEWER'
                        """)
                .param("id", UUID.randomUUID())
                .param("user", userId(ALSO_A_VIEWER))
                .param("department", SeededDepartments.SEROLOGY_ID)
                .update();
        String token = token(ALSO_A_VIEWER);
        reachTheLimit(token);
        byte[] body = SyntheticFiles.template("glucose").bytes();
        byte[] overTheLimit = UploadFixtures.file("size/body-5mib-plus-one.csv").bytes();

        assertThat(upload(token, "no-such-department", body).getResponse().getStatus())
                .as("an unknown department")
                .isEqualTo(404);
        assertThat(upload(token, "serology", body).getResponse().getStatus())
                .as("a department without the import permission")
                .isEqualTo(403);
        assertThat(upload(token, "haem-chem", overTheLimit).getResponse().getStatus())
                .as("a declared length over the body limit")
                .isEqualTo(413);
        assertLimitReached(upload(token, body));
    }

    /**
     * The question before the slot can be stale: here another upload of the same person is counted after it answered "not
     * at the limit" and before the slot is taken. The count after the slot refuses the upload, and the permit and the
     * hold go back.
     */
    @Test
    void aStaleAnswerBeforeTheSlotIsCaughtByTheCountAfterIt() throws Exception {
        String token = token();
        UUID person = userId(USERNAME);
        byte[] body = SyntheticFiles.template("glucose").bytes();
        assertThat(upload(token, body).getResponse().getStatus())
                .as("one of two")
                .isEqualTo(201);
        slots.reset();
        long loads = loads();
        slots.beforeTheNextTake(() -> assertThat(uploadCounts.tryCount(person))
                .as("counted meanwhile")
                .isTrue());

        MvcResult refused = upload(token, body);

        assertThat(refused.getResponse().getStatus())
                .as("refused after the slot")
                .isEqualTo(429);
        assertThat(json(refused).get("type").asString()).isEqualTo("/problems/import-limit-reached");
        assertThat(slots.taken()).as("this upload had its slot").containsExactly(person);
        assertThat(slots.free()).as("the permit went back").isEqualTo(2);
        assertThat(slots.holds(person)).as("the hold went with it").isFalse();
        assertThat(loads()).as("no load").isEqualTo(loads);
    }

    /** The application's slots, watched: who took one, and an action to run once just before the next take. */
    static class WatchedSlots extends UploadSlots {

        private final List<UUID> taken = new CopyOnWriteArrayList<>();
        private final AtomicReference<Runnable> beforeTheNextTake = new AtomicReference<>();

        WatchedSlots(ImportsProperties properties) {
            super(properties);
        }

        @Override
        boolean tryTake(UUID person) {
            Runnable action = beforeTheNextTake.getAndSet(null);
            if (action != null) {
                action.run();
            }
            boolean took = super.tryTake(person);
            if (took) {
                taken.add(person);
            }
            return took;
        }

        List<UUID> taken() {
            return List.copyOf(taken);
        }

        void beforeTheNextTake(Runnable action) {
            beforeTheNextTake.set(action);
        }

        /** Forgets what was watched, never a hold or a permit. */
        void reset() {
            taken.clear();
            beforeTheNextTake.set(null);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Watched {

        @Bean
        @Primary
        WatchedSlots watchedSlots(ImportsProperties properties) {
            return new WatchedSlots(properties);
        }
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

    private void assertLimitReached(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(429);
        assertThat(json(result).get("type").asString()).isEqualTo("/problems/import-limit-reached");
    }

    private MvcResult upload(String token, byte[] body) throws Exception {
        return upload(token, "haem-chem", body);
    }

    private MvcResult upload(String token, String department, byte[] body) throws Exception {
        return mockMvc.perform(post("/api/v1/imports")
                        .param("department", department)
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
