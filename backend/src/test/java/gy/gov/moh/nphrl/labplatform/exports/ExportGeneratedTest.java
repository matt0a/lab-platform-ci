package gy.gov.moh.nphrl.labplatform.exports;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The export event's facility (plan S3b.12, A13): only a culture export has one; a culture export without one is
 * national.
 */
class ExportGeneratedTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 16);

    @Test
    void aFacilityCodeWithoutACultureExportIsRefused() {
        assertThatThrownBy(() -> event(false, "NARH"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("only a culture export has a facility");
    }

    @Test
    void aResultsExportHasNoFacilityAndACultureExportMayHaveOne() {
        assertThat(event(false, null).facilityCode()).isNull();
        assertThat(event(false, null).cultureExport()).isFalse();
        assertThat(event(true, null).facilityCode()).as("all facilities").isNull();
        assertThat(event(true, null).cultureExport()).isTrue();
        assertThat(event(true, "NARH").facilityCode()).isEqualTo("NARH");
    }

    /**
     * Plan S3.10: a Microbiology PDF summary is a culture export (its event carries the facility, or none for all
     * facilities); a results PDF has none. Its row count is what the figures cover, the shape unchanged.
     */
    @Test
    void aMicrobiologyPdfEventCarriesItsFacility() {
        ExportGenerated micro = new ExportGenerated(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "pdf",
                "90d",
                DAY,
                DAY,
                1_284,
                UUID.randomUUID(),
                Instant.EPOCH,
                true,
                "GPH");
        assertThat(micro.format()).isEqualTo("pdf");
        assertThat(micro.facilityCode()).isEqualTo("GPH");
        assertThat(micro.rowCount()).isEqualTo(1_284);
        assertThatThrownBy(() -> new ExportGenerated(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "pdf",
                        null,
                        DAY,
                        DAY,
                        40,
                        UUID.randomUUID(),
                        Instant.EPOCH,
                        false,
                        "GPH"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theS31ChecksStillHold() {
        assertThatThrownBy(() -> new ExportGenerated(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "csv",
                        "30d",
                        DAY,
                        DAY,
                        -1,
                        UUID.randomUUID(),
                        Instant.EPOCH,
                        true,
                        null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ExportGenerated(
                        UUID.randomUUID(),
                        null,
                        "csv",
                        "30d",
                        DAY,
                        DAY,
                        0,
                        UUID.randomUUID(),
                        Instant.EPOCH,
                        true,
                        null))
                .isInstanceOf(NullPointerException.class);
    }

    private static ExportGenerated event(boolean cultureExport, String facilityCode) {
        return new ExportGenerated(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "xlsx",
                null,
                DAY,
                DAY,
                3,
                UUID.randomUUID(),
                Instant.EPOCH,
                cultureExport,
                facilityCode);
    }
}
