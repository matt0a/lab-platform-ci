package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.shared.ExactJson;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;
import tools.jackson.databind.JsonNode;

/**
 * One immutable version of a test's result form (table {@code form_schema}, V2): the JSON Schema and the UI
 * layout, stored as {@code jsonb} and mapped to Jackson 3 {@link JsonNode}s through Hibernate's Jackson 3
 * format mapper ({@code hibernate.type.json_format_mapper: jackson3} in {@code application.yaml}). Department
 * owned (copied from its test). {@link Immutable}: Hibernate never issues an UPDATE for it; a change is a new
 * version.
 */
@Entity
@Table(name = "form_schema")
@Filter(name = DepartmentFilter.NAME)
@Immutable
public class FormSchema {

    private static final Pattern SHA_256_HEX = Pattern.compile("[0-9a-f]{64}");

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Column(name = "test_definition_id", nullable = false, updatable = false)
    private UUID testDefinitionId;

    /** Schema version number within the test (the v&lt;N&gt; of the config files); not an optimistic lock. */
    @Column(name = "version", nullable = false, updatable = false)
    private int version;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "schema", nullable = false, updatable = false)
    private JsonNode schema;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "ui", nullable = false, updatable = false)
    private JsonNode ui;

    @Column(nullable = false, updatable = false)
    private String checksum;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected FormSchema() {
        // for JPA
    }

    /**
     * @param test the saved test this version belongs to (its department is copied, so the two always match)
     * @param checksum lowercase hex SHA-256 of the published files
     */
    public FormSchema(
            TestDefinition test, int version, JsonNode schema, JsonNode ui, String checksum, Instant createdAt) {
        Objects.requireNonNull(test, "test");
        if (version < 1) {
            throw new IllegalArgumentException("version must be >= 1");
        }
        if (checksum == null || !SHA_256_HEX.matcher(checksum).matches()) {
            throw new IllegalArgumentException("checksum must be a lowercase hex SHA-256");
        }
        this.departmentId = Objects.requireNonNull(test.getDepartmentId(), "test.departmentId");
        this.testDefinitionId = Objects.requireNonNull(test.getId(), "test must be saved first");
        this.version = version;
        this.schema = requireObject(schema, "schema");
        this.ui = requireObject(ui, "ui");
        this.checksum = checksum;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    private static JsonNode requireObject(JsonNode node, String name) {
        Objects.requireNonNull(node, name);
        if (!node.isObject()) {
            throw new IllegalArgumentException(name + " must be a JSON object");
        }
        return ExactJson.copyOf(node); // exact decimals, as the jsonb column returns them
    }

    public UUID getId() {
        return id;
    }

    public UUID getDepartmentId() {
        return departmentId;
    }

    public UUID getTestDefinitionId() {
        return testDefinitionId;
    }

    public int getVersion() {
        return version;
    }

    /** The JSON Schema (a copy: the stored version is immutable). */
    public JsonNode getSchema() {
        return schema.deepCopy();
    }

    /** The UI layout (a copy: the stored version is immutable). */
    public JsonNode getUi() {
        return ui.deepCopy();
    }

    public String getChecksum() {
        return checksum;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
