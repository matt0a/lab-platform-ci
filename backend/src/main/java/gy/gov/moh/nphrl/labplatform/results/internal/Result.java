package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.results.ResultFlag;
import gy.gov.moh.nphrl.labplatform.shared.ExactJson;
import gy.gov.moh.nphrl.labplatform.shared.InstallationProvenanceListener;
import gy.gov.moh.nphrl.labplatform.shared.InstallationStamped;
import gy.gov.moh.nphrl.labplatform.shared.Provenance;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;
import tools.jackson.databind.JsonNode;

/**
 * One test result for one sample (table {@code result}, V5). Department-owned: the department filter scopes
 * it by {@link #getDepartmentId()}. The sample, test and form schema belong to other modules and are
 * referenced by id only (module boundaries); the database's composite FKs guarantee they all belong to the same
 * department and test.
 *
 * <p>{@code receivedAt} is the sample's, copied so that the results list and dashboards filter by
 * {@code (department_id, received_at)} without joining {@code sample}; the composite FK keeps it equal (and
 * cascades a correction on the sample), so it is never written by an UPDATE from here.
 */
@Entity
@Table(name = "result")
@Filter(name = DepartmentFilter.NAME)
@EntityListeners(InstallationProvenanceListener.class)
public class Result implements InstallationStamped {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "sample_id", nullable = false, updatable = false)
    private UUID sampleId;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Column(name = "test_definition_id", nullable = false, updatable = false)
    private UUID testDefinitionId;

    @Column(name = "form_schema_id", nullable = false, updatable = false)
    private UUID formSchemaId;

    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    @Column(name = "value_numeric")
    private BigDecimal valueNumeric;

    @Column(name = "value_text")
    private String valueText;

    private String interpretation;

    /** Flag names ({@code text[]}); exposed as a set of {@link ResultFlag}. */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false)
    private String[] flags;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private JsonNode attributes;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ResultStatus status;

    @Column(name = "entered_by", nullable = false, updatable = false)
    private UUID enteredBy;

    @Column(name = "entered_at", nullable = false, updatable = false)
    private Instant enteredAt;

    @Column(name = "released_at")
    private Instant releasedAt;

    /**
     * Whether the row is real or synthetic. A typed result's is null until it is stamped, at insert, with what the
     * installation states; a loaded result takes its load's through the constructor that names it (S5.9b).
     */
    @Column(name = "is_synthetic", nullable = false, updatable = false)
    private Provenance provenance;

    /** The {@code ResultRecorded} event of this entry; null for rows loaded without an event (the synthetic seed). */
    @Column(name = "recorded_event_id", updatable = false)
    private UUID recordedEventId;

    @Version
    private long version;

    protected Result() {
        // for JPA
    }

    /**
     * A new result in status {@link ResultStatus#ENTERED}, not yet released. It states no synthetic flag: the
     * installation's is stamped on it at insert.
     *
     * @param sampleId the sample tested, of department {@code departmentId}
     * @param sampleReceivedAt the sample's {@code received_at} (must be equal, enforced by the database)
     * @param testDefinitionId a test of department {@code departmentId}
     * @param formSchemaId the version of that test's form the result was entered on
     * @param attributes department-specific fields, already validated against the form schema
     */
    public Result(
            UUID sampleId,
            UUID departmentId,
            Instant sampleReceivedAt,
            UUID testDefinitionId,
            UUID formSchemaId,
            ResultValue value,
            JsonNode attributes,
            UUID enteredBy,
            Instant enteredAt) {
        this.sampleId = Objects.requireNonNull(sampleId, "sampleId");
        this.departmentId = Objects.requireNonNull(departmentId, "departmentId");
        this.receivedAt = Objects.requireNonNull(sampleReceivedAt, "sampleReceivedAt");
        this.testDefinitionId = Objects.requireNonNull(testDefinitionId, "testDefinitionId");
        this.formSchemaId = Objects.requireNonNull(formSchemaId, "formSchemaId");
        Objects.requireNonNull(value, "value");
        this.valueNumeric = value.numeric();
        this.valueText = value.text();
        this.interpretation = value.interpretation();
        this.flags = FlagColumns.toColumn(value.flags());
        Objects.requireNonNull(attributes, "attributes");
        if (!attributes.isObject()) {
            throw new IllegalArgumentException("attributes must be a JSON object");
        }
        // Exact decimals, as the jsonb column returns them (no spurious update on flush).
        this.attributes = ExactJson.copyOf(attributes);
        this.status = ResultStatus.ENTERED;
        this.enteredBy = Objects.requireNonNull(enteredBy, "enteredBy");
        this.enteredAt = Objects.requireNonNull(enteredAt, "enteredAt");
    }

    /**
     * As {@link #Result(UUID, UUID, Instant, UUID, UUID, ResultValue, JsonNode, UUID, Instant)}, with the row's
     * {@code is_synthetic} stated here rather than stamped at insert (plan S5.9b: a loaded result takes its load's flag).
     */
    public Result(
            UUID sampleId,
            UUID departmentId,
            Instant sampleReceivedAt,
            UUID testDefinitionId,
            UUID formSchemaId,
            ResultValue value,
            JsonNode attributes,
            UUID enteredBy,
            Instant enteredAt,
            Provenance provenance) {
        this(
                sampleId,
                departmentId,
                sampleReceivedAt,
                testDefinitionId,
                formSchemaId,
                value,
                attributes,
                enteredBy,
                enteredAt);
        this.provenance = Objects.requireNonNull(provenance, "provenance");
    }

    /** Releases the result (in the MVP at entry, Decision D8); never before the sample was received. */
    public void release(Instant at) {
        Objects.requireNonNull(at, "at");
        if (at.isBefore(receivedAt)) {
            throw new IllegalArgumentException("a result cannot be released before the sample was received");
        }
        this.releasedAt = at;
    }

    /** Links the result to the event that records its entry; set once, before the result is first saved. */
    public void recordedBy(UUID eventId) {
        this.recordedEventId = Objects.requireNonNull(eventId, "eventId");
    }

    public UUID getRecordedEventId() {
        return recordedEventId;
    }

    public UUID getId() {
        return id;
    }

    public UUID getSampleId() {
        return sampleId;
    }

    public UUID getDepartmentId() {
        return departmentId;
    }

    public UUID getTestDefinitionId() {
        return testDefinitionId;
    }

    public UUID getFormSchemaId() {
        return formSchemaId;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }

    public ResultValue getValue() {
        return new ResultValue(valueNumeric, valueText, interpretation, getFlags());
    }

    public BigDecimal getValueNumeric() {
        return valueNumeric;
    }

    public String getValueText() {
        return valueText;
    }

    public String getInterpretation() {
        return interpretation;
    }

    public Set<ResultFlag> getFlags() {
        return FlagColumns.fromColumn(flags);
    }

    /** The department-specific fields (a copy). */
    public JsonNode getAttributes() {
        return attributes.deepCopy();
    }

    public ResultStatus getStatus() {
        return status;
    }

    public UUID getEnteredBy() {
        return enteredBy;
    }

    public Instant getEnteredAt() {
        return enteredAt;
    }

    public Instant getReleasedAt() {
        return releasedAt;
    }

    /**
     * For readers: whether the result is synthetic.
     *
     * @throws IllegalStateException before the result is saved, while nothing is stated yet
     */
    public boolean isSynthetic() {
        return provenance().synthetic();
    }

    /**
     * For copies: a record made from this result takes the same value.
     *
     * @throws IllegalStateException before the result is saved, while nothing is stated yet
     */
    public Provenance provenance() {
        if (provenance == null) {
            throw new IllegalStateException("The result's synthetic flag is not stated yet.");
        }
        return provenance;
    }

    @Override
    public boolean provenanceStated() {
        return provenance != null;
    }

    @Override
    public void stampProvenance(Provenance stated) {
        Objects.requireNonNull(stated, "stated");
        if (provenance != null) {
            throw new IllegalStateException("The result's synthetic flag is already stated.");
        }
        this.provenance = stated;
    }

    public long getVersion() {
        return version;
    }
}
