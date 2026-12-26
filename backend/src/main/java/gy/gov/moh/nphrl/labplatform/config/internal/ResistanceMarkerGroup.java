package gy.gov.moh.nphrl.labplatform.config.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.UuidGenerator;

/**
 * One membership of a markers release (table {@code resistance_marker_group}, migration R4; main-application plan,
 * stage 6, step M6.4): the marker applies to the organism group in that release. Versioned by release (5e (a), "The
 * current release"): each stored markers release inserts its complete set under its own id, and a row is never updated
 * or deleted ({@link Immutable}; the repository offers only an insert and one finder). Readers select the current
 * release's set. Reference data, not department-owned.
 */
@Entity
@Table(name = "resistance_marker_group")
@Immutable
public class ResistanceMarkerGroup {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "release_id", nullable = false, updatable = false)
    private UUID releaseId;

    @Column(name = "marker_code", nullable = false, updatable = false)
    private String markerCode;

    @Column(name = "group_code", nullable = false, updatable = false)
    private String groupCode;

    protected ResistanceMarkerGroup() {
        // for JPA
    }

    /** The membership of {@code markerCode} in {@code groupCode} in release {@code releaseId}. */
    ResistanceMarkerGroup(UUID releaseId, String markerCode, String groupCode) {
        this.releaseId = Objects.requireNonNull(releaseId, "releaseId");
        this.markerCode = Objects.requireNonNull(markerCode, "markerCode");
        this.groupCode = Objects.requireNonNull(groupCode, "groupCode");
    }

    public UUID getId() {
        return id;
    }

    public UUID getReleaseId() {
        return releaseId;
    }

    public String getMarkerCode() {
        return markerCode;
    }

    public String getGroupCode() {
        return groupCode;
    }

    /** The pair as one text, {@code MARKER|GROUP}, for comparing a release's set with its file. */
    String pair() {
        return markerCode + "|" + groupCode;
    }
}
