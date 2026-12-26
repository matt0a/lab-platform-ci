package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.Immutable;

/**
 * One interpretation setting (table {@code interpretation_setting}, migration A1; main-application plan, stage 7, step
 * M7.1, design choice (b)): the guideline a department's susceptibility results were read with, as stated, and for an
 * instrument the parameter set, its date and the software version. It records what was stated; it never ranks or
 * recommends anything.
 *
 * <p>Department-owned: the department filter applies. Read-only here ({@link Immutable}, no public constructor): rows are
 * written only by {@link InterpretationSettingsJdbc} ({@code INSERT ... ON CONFLICT DO NOTHING} on the unique key), and
 * by migration A1 for Microbiology's form statement. A row is never changed or deleted in use.
 */
@Entity
@Table(name = "interpretation_setting")
@Filter(name = DepartmentFilter.NAME)
@Immutable
public class InterpretationSetting {

    /** {@code interpretation_setting_standard_check}. */
    public enum Standard {
        CLSI,
        EUCAST,
        NOT_STATED
    }

    /** {@code interpretation_setting_origin_check}: where the statement came from. */
    public enum Origin {
        /** The breakpoint statement of the result's form version ({@code x-breakpoints}). */
        FORM_STATEMENT,
        /** An instrument's report (stage 8a; no writer in this version). */
        INSTRUMENT_REPORT,
        /** A setting the department states (no writer in this version). */
        DEPARTMENT_SETTING
    }

    @Id
    private UUID id;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Standard standard;

    @Column(name = "guideline_text", updatable = false)
    private String guidelineText;

    @Column(name = "parameter_set_name", updatable = false)
    private String parameterSetName;

    @Column(name = "parameter_set_modified_on", updatable = false)
    private LocalDate parameterSetModifiedOn;

    @Column(name = "software_version", updatable = false)
    private String softwareVersion;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Origin origin;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected InterpretationSetting() {
        // for JPA
    }

    public UUID getId() {
        return id;
    }

    public UUID getDepartmentId() {
        return departmentId;
    }

    public Standard getStandard() {
        return standard;
    }

    public String getGuidelineText() {
        return guidelineText;
    }

    public String getParameterSetName() {
        return parameterSetName;
    }

    public LocalDate getParameterSetModifiedOn() {
        return parameterSetModifiedOn;
    }

    public String getSoftwareVersion() {
        return softwareVersion;
    }

    public Origin getOrigin() {
        return origin;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
