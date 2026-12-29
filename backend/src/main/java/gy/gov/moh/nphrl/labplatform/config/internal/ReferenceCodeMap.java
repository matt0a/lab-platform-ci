package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes.CodeKind;
import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes.CodeSystem;
import gy.gov.moh.nphrl.labplatform.config.internal.CodeMapReleaseFile.Direction;
import gy.gov.moh.nphrl.labplatform.config.internal.CodeMapReleaseFile.MapEntry;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.UuidGenerator;

/**
 * One map of a code-map release (table {@code reference_code_map}, migration R8; stage 6, step M6.8): an outside code
 * system's value and the platform code it stands for, in one list. Versioned by release: inserted once by the loader,
 * never updated or deleted ({@link Immutable}; the repository offers an insert and finders only). Reference data, not
 * department-owned, and no patient data; never shown to staff.
 */
@Entity
@Table(name = "reference_code_map")
@Immutable
public class ReferenceCodeMap {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "release_id", nullable = false, updatable = false)
    private UUID releaseId;

    @Enumerated(EnumType.STRING)
    @Column(name = "code_kind", nullable = false, updatable = false)
    private CodeKind codeKind;

    @Enumerated(EnumType.STRING)
    @Column(name = "code_system", nullable = false, updatable = false)
    private CodeSystem codeSystem;

    @Column(name = "external_value", nullable = false, updatable = false)
    private String externalValue;

    @Column(name = "normalised_value", nullable = false, updatable = false)
    private String normalisedValue;

    @Column(name = "platform_code", nullable = false, updatable = false)
    private String platformCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Direction direction;

    protected ReferenceCodeMap() {
        // for JPA
    }

    /** The row of {@code entry} in release {@code releaseId}. */
    ReferenceCodeMap(UUID releaseId, MapEntry entry) {
        this.releaseId = Objects.requireNonNull(releaseId, "releaseId");
        this.codeKind = entry.codeKind();
        this.codeSystem = entry.codeSystem();
        this.externalValue = entry.externalValue();
        this.normalisedValue = entry.normalisedValue();
        this.platformCode = entry.platformCode();
        this.direction = entry.direction();
    }

    public UUID getId() {
        return id;
    }

    public UUID getReleaseId() {
        return releaseId;
    }

    public CodeKind getCodeKind() {
        return codeKind;
    }

    public CodeSystem getCodeSystem() {
        return codeSystem;
    }

    public String getExternalValue() {
        return externalValue;
    }

    public String getNormalisedValue() {
        return normalisedValue;
    }

    public String getPlatformCode() {
        return platformCode;
    }

    Direction getDirection() {
        return direction;
    }

    /** What the row is about, for a release's counts. */
    String identity() {
        return identity(codeKind, codeSystem, normalisedValue, direction, platformCode);
    }

    /** The row as one text, for comparing a release's set with its file. */
    String line() {
        return line(codeKind, codeSystem, externalValue, normalisedValue, platformCode, direction);
    }

    /**
     * What a map is about, for a release's counts, keyed as the release's two keys are (migration R8). A map that maps
     * inward ({@code INBOUND} or {@code BOTH}) is the one inward map of its normalised value in its kind and system (the
     * inward key), so its code kind, code system and normalised value identify it, and a change of its platform code or
     * of its inward direction is a change. A map that maps outward only ({@code OUTBOUND}) may share its outside value
     * with another (unit M6-U3's code review round 1, finding 2), but is the one outward map of its platform code (the
     * outward key), so its code kind, code system and platform code identify it, and a revised outside code for that
     * platform code is a change (the confirm round, finding 2). A NUL cannot occur in a code or in an outside value (the
     * parser refuses control characters), so the joined text is unambiguous.
     */
    static String identity(
            CodeKind kind, CodeSystem system, String normalisedValue, Direction direction, String platformCode) {
        String common = kind + "\u0000" + system + "\u0000";
        return direction.inbound() ? common + "IN\u0000" + normalisedValue : common + "OUT\u0000" + platformCode;
    }

    /**
     * What a map maps to, for a release's counts: an entry whose identity is unchanged but whose value differs is
     * {@code changed}. An inward map's platform code and direction; an outward-only map's outside value as the release
     * writes it (what a file sent out carries) and direction.
     */
    static String countedValue(Direction direction, String platformCode, String externalValue) {
        return (direction.inbound() ? platformCode : externalValue) + "\u0000" + direction;
    }

    /** What the row maps to, for a release's counts ({@link #countedValue(Direction, String, String)}). */
    String countedValue() {
        return countedValue(direction, platformCode, externalValue);
    }

    /** One map as one text; the NUL separator cannot occur in a code, and an outside value is compared whole. */
    static String line(
            CodeKind kind,
            CodeSystem system,
            String externalValue,
            String normalisedValue,
            String platformCode,
            Direction direction) {
        return kind + "\u0000" + system + "\u0000" + normalisedValue + "\u0000" + externalValue + "\u0000"
                + platformCode + "\u0000" + direction;
    }

    /** No outside value is printed. */
    @Override
    public String toString() {
        return "ReferenceCodeMap[" + id + ", " + codeKind + ", " + codeSystem + ", " + platformCode + ", " + direction
                + "]";
    }
}
