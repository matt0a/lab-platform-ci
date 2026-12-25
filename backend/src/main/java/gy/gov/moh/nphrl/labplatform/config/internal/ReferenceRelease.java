package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ApprovingRole;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;
import tools.jackson.databind.JsonNode;

/**
 * One stored reference release (table {@code reference_release}, migration R1; main-application plan, stage 6, step
 * M6.1). Written once by {@link ReferenceReleaseLoader} and never changed: {@link Immutable}, so Hibernate never issues
 * an UPDATE, and the table is append-only by grants (class B). Reference data, not department-owned.
 */
@Entity
@Table(name = "reference_release")
@Immutable
public class ReferenceRelease {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private ReferenceKind kind;

    @Column(name = "release", nullable = false, updatable = false)
    private int release;

    @Column(nullable = false, updatable = false)
    private String checksum;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false)
    private JsonNode content;

    @Enumerated(EnumType.STRING)
    @Column(name = "approved_by_role", nullable = false, updatable = false)
    private ApprovingRole approvedByRole;

    @Column(name = "approved_on", nullable = false, updatable = false)
    private LocalDate approvedOn;

    @Column(nullable = false, updatable = false)
    private boolean confirmed;

    @Column(name = "loaded_at", nullable = false, updatable = false)
    private Instant loadedAt;

    protected ReferenceRelease() {
        // for JPA
    }

    /** The release of {@code file}, stored at {@code loadedAt}. */
    ReferenceRelease(ReleaseFile file, Instant loadedAt) {
        Objects.requireNonNull(file, "file");
        this.kind = file.kind();
        this.release = file.number();
        this.checksum = file.checksum();
        this.content = file.content();
        this.approvedByRole = file.header().approvedByRole();
        this.approvedOn = file.header().approvedOn();
        this.confirmed = file.header().confirmed();
        this.loadedAt = Objects.requireNonNull(loadedAt, "loadedAt");
    }

    public UUID getId() {
        return id;
    }

    public ReferenceKind getKind() {
        return kind;
    }

    public int getRelease() {
        return release;
    }

    public String getChecksum() {
        return checksum;
    }

    public JsonNode getContent() {
        return content;
    }

    public ApprovingRole getApprovedByRole() {
        return approvedByRole;
    }

    public LocalDate getApprovedOn() {
        return approvedOn;
    }

    public boolean isConfirmed() {
        return confirmed;
    }

    public Instant getLoadedAt() {
        return loadedAt;
    }
}
