package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.shared.Provenance;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.Immutable;
import org.springframework.data.domain.Persistable;

/**
 * One susceptibility test (table {@code ast_test}, migration A2; main-application plan, stage 7, step M7.2, design
 * choice (c)): one set of results for one isolate, from one source, with the interpretation setting it was read with
 * and, for an instrument file, its card. Department-owned (the isolate's department, enforced by a composite foreign
 * key); the department filter and the write guard apply. Written once with its results and never changed
 * ({@link Immutable}). Holds no patient identifier and ranks nothing.
 */
@Entity
@Table(name = "ast_test")
@Filter(name = DepartmentFilter.NAME)
@Immutable
public class AstTest implements Persistable<UUID> {

    /** {@code ast_test_source_check}: where the results came from. */
    public enum Source {
        /** Letters typed on the culture form; the only source written in this version. */
        FORM_LETTERS,
        /** An instrument file (stage 8a; no writer yet). */
        VITEK_FILE,
        /** SEDRI-LIMS (no writer yet). */
        SEDRI_LIMS,
        /** DisaLab (no writer yet). */
        DISALAB
    }

    @Id
    private UUID id;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Column(name = "isolate_id", nullable = false, updatable = false)
    private UUID isolateId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Source source;

    @Column(name = "card_code", updatable = false)
    private String cardCode;

    @Column(name = "interpretation_setting_id", nullable = false, updatable = false)
    private UUID interpretationSettingId;

    @Column(name = "recorded_at", nullable = false, updatable = false)
    private Instant recordedAt;

    @Column(name = "recorded_by", nullable = false, updatable = false)
    private UUID recordedBy;

    /** Whether the row is real or synthetic: its isolate's value, copied; never stamped (section 5d, step M4.33b). */
    @Column(name = "is_synthetic", nullable = false, updatable = false)
    private Provenance provenance;

    /**
     * True until the row is saved or loaded: the id is assigned here, not generated, so a save must insert, never merge
     * (step M7.3).
     */
    @Transient
    private boolean newRow;

    protected AstTest() {
        // for JPA
    }

    private AstTest(
            UUID departmentId,
            UUID isolateId,
            Source source,
            UUID interpretationSettingId,
            Instant recordedAt,
            UUID recordedBy,
            Provenance provenance) {
        this.id = UuidV7.next();
        this.departmentId = departmentId;
        this.isolateId = isolateId;
        this.source = source;
        this.interpretationSettingId = interpretationSettingId;
        this.recordedAt = recordedAt;
        this.recordedBy = recordedBy;
        this.provenance = Objects.requireNonNull(provenance, "provenance");
        this.newRow = true;
    }

    /**
     * The letters test of a saved isolate (step M7.3, design choice (c)): source {@code FORM_LETTERS}, no card, the
     * setting of the result's form version, the result's entry time and user, the isolate's department and flag.
     */
    static AstTest formLetters(
            ResultIsolate isolate, UUID interpretationSettingId, Instant recordedAt, UUID recordedBy) {
        Objects.requireNonNull(isolate, "isolate");
        return new AstTest(
                isolate.getDepartmentId(),
                Objects.requireNonNull(isolate.getId(), "isolate must be saved first"),
                Source.FORM_LETTERS,
                Objects.requireNonNull(interpretationSettingId, "interpretationSettingId"),
                Objects.requireNonNull(recordedAt, "recordedAt"),
                Objects.requireNonNull(recordedBy, "recordedBy"),
                isolate.provenance());
    }

    @Override
    public boolean isNew() {
        return newRow;
    }

    @PostPersist
    @PostLoad
    void stored() {
        newRow = false;
    }

    public UUID getId() {
        return id;
    }

    public UUID getDepartmentId() {
        return departmentId;
    }

    public UUID getIsolateId() {
        return isolateId;
    }

    public Source getSource() {
        return source;
    }

    public String getCardCode() {
        return cardCode;
    }

    public UUID getInterpretationSettingId() {
        return interpretationSettingId;
    }

    public Instant getRecordedAt() {
        return recordedAt;
    }

    public UUID getRecordedBy() {
        return recordedBy;
    }

    public boolean isSynthetic() {
        return provenance.synthetic();
    }
}
