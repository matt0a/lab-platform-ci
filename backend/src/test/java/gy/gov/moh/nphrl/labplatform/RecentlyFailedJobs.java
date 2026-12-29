package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/**
 * Test helper (plan M2.7, privacy review of M2-U3): one recently failed background job, planted by plain SQL, and the
 * checks on a health body that must show nothing of it. Used by {@code SmokeIT} (an anonymous caller) and
 * {@code ActuatorHealthSignedInIT} (a signed-in administrator). Every marker is synthetic.
 */
public final class RecentlyFailedJobs {

    /** The kind of the planted job: never to be seen in a health body. */
    public static final String KIND = "health-it-failed-marker";

    /** A value in the planted job's payload: never to be seen in a health body. */
    static final String PAYLOAD_MARKER = "health-it-payload";

    /** The planted job's error code: never to be seen in a health body. */
    static final String ERROR_CODE = "TEST_FAILURE";

    private RecentlyFailedJobs() {}

    /**
     * One {@code FAILED} job of Serology that finished an hour ago, with the columns a failure writes (V36, V37: no
     * lease, {@code finished_at} set, a short error code). The caller's context must read the system clock for the
     * queue, so the job counts as younger than 24 hours. Remove it again with {@link #remove}.
     *
     * @return the planted job's id
     */
    public static UUID plant(JdbcClient jdbc) {
        UUID id = UuidV7.next();
        Instant finished = Instant.now().minus(Duration.ofHours(1)).truncatedTo(ChronoUnit.MICROS);
        jdbc.sql("""
                        INSERT INTO job (id, department_id, kind, payload, status, attempts, run_after, last_error,
                                         created_at, finished_at)
                        VALUES (:id, :department, :kind, CAST(:payload AS jsonb), 'FAILED', 1, :created, :error,
                                :created, :finished)
                        """)
                .param("id", id)
                .param("department", SeededDepartments.SEROLOGY_ID)
                .param("kind", KIND)
                .param("payload", "{\"ref\": \"" + PAYLOAD_MARKER + "\"}")
                .param("error", ERROR_CODE)
                .param("created", finished.minusSeconds(60).atOffset(ZoneOffset.UTC))
                .param("finished", finished.atOffset(ZoneOffset.UTC))
                .update();
        return id;
    }

    /** Deletes the planted job. */
    public static void remove(JdbcClient jdbc, UUID id) {
        jdbc.sql("DELETE FROM job WHERE id = :id").param("id", id).update();
    }

    /**
     * The overall health body holds {@code status} with {@code expected} and nothing else, except the names of the
     * three health groups (the two probes and, from plan Amendment 16, {@code database}), which Spring Boot lists on the
     * overall body whatever {@code show-components} says (configuration, not data). The descriptions name field names
     * only.
     */
    public static void assertOverallStatusOnly(JsonNode body, String expected) {
        assertThat(body.propertyNames())
                .as("the overall body's fields")
                .contains("status")
                .isSubsetOf("status", "groups");
        assertThat(body.get("status").asString()).isEqualTo(expected);
        // Amendment 16, correction 1: the list must be there, so that its check cannot pass by its being absent.
        assertThat(body.has(GROUPS))
                .as("the overall body lists the health groups")
                .isTrue();
        JsonNode groups = body.get(GROUPS);
        assertThat(groups.size()).as("health groups listed").isEqualTo(3);
        assertThat(new String[] {
                    groups.get(0).asString(),
                    groups.get(1).asString(),
                    groups.get(2).asString()
                })
                .as("health groups listed")
                .containsExactlyInAnyOrder("database", "liveness", "readiness");
    }

    /** The overall body's field that lists the health groups. */
    static final String GROUPS = "groups";

    /**
     * A group's body (plan Amendment 16): {@code status} only, with {@code expected}; no components, no details. The
     * descriptions name field names only.
     */
    public static void assertGroupStatusOnly(JsonNode body, String expected) {
        assertThat(body.propertyNames()).as("the group body's fields").containsExactly("status");
        assertThat(body.get("status").asString()).isEqualTo(expected);
    }

    /** Nothing of the job or of the contributor's detail in a body; booleans, so a failure never repeats the body. */
    public static void assertNothingOfTheJob(String body, UUID job) {
        assertThat(body.contains("failedInLast24Hours"))
                .as("the contributor's detail")
                .isFalse();
        assertThat(body.contains("components")).as("components").isFalse();
        assertThat(body.contains("details")).as("details").isFalse();
        assertThat(body.contains(job.toString())).as("the job's id").isFalse();
        assertThat(body.contains(KIND)).as("the job's kind").isFalse();
        assertThat(body.contains(PAYLOAD_MARKER)).as("the job's payload").isFalse();
        assertThat(body.contains(ERROR_CODE)).as("the job's error code").isFalse();
        String department = SeededDepartments.SEROLOGY_ID.toString();
        assertThat(body.contains(department)).as("the job's department").isFalse();
    }
}
