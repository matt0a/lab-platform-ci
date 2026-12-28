package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The later saves' {@code toString} (main-application plan M1.6a, privacy review): Spring's response-body logger prints
 * the answer at DEBUG and TRACE, so neither record shows a record id or path.
 */
class LaterSavesTest {

    private static final UUID ID = UUID.fromString("01900000-0000-7000-8000-00000000abcd");
    private static final Instant SAVED_AT = Instant.parse("2026-12-08T14:41:00Z");

    private static OperationView.Resource resource() {
        return new OperationView.Resource("sample", ID, "/api/v1/samples/" + ID);
    }

    @Test
    void aLaterSaveShowsItsTimeButNoRecordIdOrPath() {
        LaterSave withRecord = new LaterSave(SAVED_AT, resource());
        LaterSave withoutRecord = new LaterSave(SAVED_AT, null);

        assertThat(withRecord.toString())
                .isEqualTo("LaterSave[savedAt=2026-12-08T14:41:00Z, resource=******]")
                .doesNotContain(ID.toString())
                .doesNotContain("/api/v1/samples");
        assertThat(withoutRecord.toString()).isEqualTo("LaterSave[savedAt=2026-12-08T14:41:00Z, resource=null]");
    }

    @Test
    void theLaterSavesShowOnlyTheirCountAndMore() {
        LaterSaves answer =
                new LaterSaves(List.of(new LaterSave(SAVED_AT, resource()), new LaterSave(SAVED_AT, null)), false);

        assertThat(answer.toString())
                .isEqualTo("LaterSaves[saves=2, more=false]")
                .doesNotContain(ID.toString())
                .doesNotContain("/api/v1/samples");
        assertThat(new LaterSaves(List.of(), true).toString()).isEqualTo("LaterSaves[saves=0, more=true]");
    }
}
