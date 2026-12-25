package gy.gov.moh.nphrl.labplatform.config;

import gy.gov.moh.nphrl.labplatform.shared.AuditedEvent;
import gy.gov.moh.nphrl.labplatform.shared.EventCodes;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A reference release was stored for the first time, at start-up, from the reviewed configuration files
 * (main-application plan, stage 6, 5e (f); step M6.1). Published once per release by the one ordered path of
 * {@code config.internal.ReferenceReleaseLoader}, inside the start's one configuration transaction, so the audit row
 * ({@code REFERENCE_RELEASE_LOADED}) commits with the release or not at all. A restart that stores no new release
 * publishes nothing.
 *
 * <p><b>A system event</b> (stage 4's actor rule, 5d (a)): no person asked for it, so it has no actor and no actor
 * component; {@link #actorId()} returns null, {@link #systemAllowed()} true and {@link #source()}
 * {@value #SOURCE}, each an explicit method (no record component may be named {@code systemAllowed} or {@code source},
 * Amendment 27 (e), K3).
 *
 * <p>Codes, counts, dates and ids only: no list content, no file text.
 *
 * @param eventId UUIDv7 of this event (audit deduplication)
 * @param occurredAt when the start stored the release
 * @param releaseId the stored {@code reference_release} row
 * @param kind the release's kind
 * @param approvedByRole the role the release's header names: the approver when {@code confirmed}, otherwise the
 *     list's source or compiler
 * @param release the release number, from 1
 * @param added rows the release created
 * @param changed rows the release updated, except retirements (a reactivation is a change)
 * @param retired rows the release retired ({@code active} from true to false)
 * @param approvedOn the date its header carries: the approval's when {@code confirmed}, otherwise the day the list
 *     was received or compiled
 * @param confirmed false for a provisional list
 * @param checksum the SHA-256 of the release file's canonical JSON, 64 lower-case hexadecimal characters
 */
public record ReferenceReleaseLoaded(
        UUID eventId,
        Instant occurredAt,
        UUID releaseId,
        ReferenceKind kind,
        ApprovingRole approvedByRole,
        int release,
        int added,
        int changed,
        int retired,
        LocalDate approvedOn,
        boolean confirmed,
        String checksum)
        implements AuditedEvent {

    /** What caused the event: the start-up configuration load (a fixed kebab-case code, {@code EventCodes}). */
    public static final String SOURCE = "config-load";

    private static final Pattern SHA_256_HEX = Pattern.compile("[0-9a-f]{64}");

    public ReferenceReleaseLoaded {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(releaseId, "releaseId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(approvedByRole, "approvedByRole");
        Objects.requireNonNull(approvedOn, "approvedOn");
        EventCodes.requireCode(checksum, "checksum");
        if (!SHA_256_HEX.matcher(checksum).matches()) {
            throw new IllegalArgumentException("checksum must be a lower-case hexadecimal SHA-256");
        }
        if (release < 1) {
            throw new IllegalArgumentException("release must be at least 1");
        }
        if (added < 0 || changed < 0 || retired < 0) {
            throw new IllegalArgumentException("added, changed and retired must not be negative");
        }
    }

    /** None: a release is loaded by the start, not by a person. */
    @Override
    public UUID actorId() {
        return null;
    }

    /** True: this event type may have no actor (stage 4's reviewed list {@code SYSTEM_EVENT_TYPES}, M6.1). */
    @Override
    public boolean systemAllowed() {
        return true;
    }

    /** {@value #SOURCE}, which the audit row keeps in its {@code diff} under the key {@code "source"}. */
    @Override
    public String source() {
        return SOURCE;
    }
}
