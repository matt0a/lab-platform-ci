package gy.gov.moh.nphrl.labplatform.config;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * <b>The stored reference releases, read back</b> (main-application plan, stage 6, 5e (a) and (g); step M6.8a): the
 * rows of {@code reference_release}, each a whole release file as it was loaded, never changed. For audit and for later
 * plans (5e (a), "What a change means for old results": what a list said can always be read back); no screen, figure or
 * export of stage 6 reads an old release.
 *
 * <p>Reference data, not department-owned, and no patient data.
 */
public interface ReferenceData {

    /** The current release of {@code kind}, its highest stored number; empty for a kind with no stored release. */
    Optional<Release> current(ReferenceKind kind);

    /** The stored release with this id, whole; empty for an unknown or null id. */
    Optional<Release> release(UUID id);

    /**
     * One stored release.
     *
     * @param number the release number, from 1 with no gap per kind
     * @param approvedByRole the header's role: the content's source while {@code confirmed} is false, the confirming role
     *     once it is true (Erratum 2 to 5e, E23)
     * @param confirmed false for a provisional list
     * @param checksum lower-case hexadecimal SHA-256 of the file's canonical JSON
     * @param loadedAt when the start that stored it ran
     * @param content the whole file as loaded, header included; the record keeps its own copy and every call returns a
     *     new copy, so no caller can change what another reads
     */
    record Release(
            UUID id,
            ReferenceKind kind,
            int number,
            ApprovingRole approvedByRole,
            LocalDate approvedOn,
            boolean confirmed,
            String checksum,
            Instant loadedAt,
            JsonNode content) {

        public Release {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(approvedByRole, "approvedByRole");
            Objects.requireNonNull(approvedOn, "approvedOn");
            Objects.requireNonNull(checksum, "checksum");
            Objects.requireNonNull(loadedAt, "loadedAt");
            content = Objects.requireNonNull(content, "content").deepCopy();
        }

        /** The whole file as loaded; a copy. */
        @Override
        public JsonNode content() {
            return content.deepCopy();
        }
    }
}
