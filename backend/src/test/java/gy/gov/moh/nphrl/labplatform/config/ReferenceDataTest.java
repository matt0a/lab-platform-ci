package gy.gov.moh.nphrl.labplatform.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A stored release read back (stage 6, M6.8a) keeps its own copy of its content, and hands out a new copy on every
 * call, so no caller can change what another caller reads.
 */
class ReferenceDataTest {

    private static final String NOTE = "Illustrative values (Decision D12): a test-only release.";

    @Test
    void theRecordCopiesTheContentItIsGiven() {
        ObjectNode given = JsonMapper.builder().build().createObjectNode().put("x-illustrative", NOTE);
        ReferenceData.Release release = release(given);

        given.put("x-illustrative", "changed by a test");

        assertThat(release.content().get("x-illustrative").asString()).isEqualTo(NOTE);
    }

    @Test
    void everyCallReturnsItsOwnCopy() {
        ReferenceData.Release release =
                release(JsonMapper.builder().build().createObjectNode().put("x-illustrative", NOTE));

        ((ObjectNode) release.content()).put("x-illustrative", "changed by a test");

        assertThat(release.content().get("x-illustrative").asString()).isEqualTo(NOTE);
    }

    private static ReferenceData.Release release(ObjectNode content) {
        return new ReferenceData.Release(
                UUID.fromString("01900000-0000-7000-8000-000000000001"),
                ReferenceKind.MARKERS,
                1,
                ApprovingRole.BIOINFORMATICS_OFFICER,
                LocalDate.of(2026, 12, 21),
                false,
                "0".repeat(64),
                Instant.parse("2026-12-21T12:00:00Z"),
                content);
    }
}
