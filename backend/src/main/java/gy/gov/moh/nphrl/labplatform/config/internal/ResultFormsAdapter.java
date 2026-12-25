package gy.gov.moh.nphrl.labplatform.config.internal;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import gy.gov.moh.nphrl.labplatform.config.ImportProjection;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigCatalog.TestView;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * The config module's {@link ResultForms}: configured tests from the {@link ConfigCatalog} and form versions from
 * the (department-filtered) repositories. Compiled schemas are cached by form schema id: a published version never
 * changes (checksum-checked at startup), so its compiled form never goes stale.
 */
@Service
class ResultFormsAdapter implements ResultForms {

    /** A test code longer than this is never looked up (column and CHECK limits). */
    private static final int MAX_CODE_LENGTH = 64;

    private final DepartmentRepository departments;
    private final TestDefinitionRepository tests;
    private final FormSchemaRepository schemas;
    private final ConfigCatalog catalog;
    private final Map<UUID, Schema> compiled = new ConcurrentHashMap<>();

    ResultFormsAdapter(
            DepartmentRepository departments,
            TestDefinitionRepository tests,
            FormSchemaRepository schemas,
            ConfigCatalog catalog) {
        this.departments = departments;
        this.tests = tests;
        this.schemas = schemas;
        this.catalog = catalog;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ResultForm> currentForm(UUID departmentId, String testCode) {
        Objects.requireNonNull(departmentId, "departmentId");
        if (testCode == null || testCode.length() > MAX_CODE_LENGTH) {
            return Optional.empty();
        }
        return visibleDepartment(departmentId)
                .flatMap(department -> catalog.department(department).test(testCode))
                .map(ResultFormsAdapter::form);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasVersion(UUID departmentId, UUID testDefinitionId, int version) {
        return schemas.findByTestDefinitionIdAndVersion(testDefinitionId, version)
                .filter(schema -> schema.getDepartmentId().equals(departmentId))
                .isPresent();
    }

    @Override
    @Transactional(readOnly = true)
    public List<AttributeError> validate(ResultForm form, JsonNode attributes) {
        Schema schema = compiled.computeIfAbsent(
                form.formSchemaId(),
                id -> FormSchemaDialect.compile(schemas.findById(id)
                        .orElseThrow(() -> new IllegalStateException("The current form schema is not visible."))
                        .getSchema()));
        return schema.validate(attributes).stream()
                .map(ResultFormsAdapter::normalised)
                .distinct()
                .sorted(Comparator.comparing(AttributeError::pointer).thenComparing(AttributeError::keyword))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ImportProjection importProjection(ResultForm form) {
        // The stored copy is jsonb, which does not keep the order of an object's keys; the projection is in the form's
        // order, so it is computed from the version's file as loaded at start (the same bytes, checksum-checked).
        FormSchema stored = schemas.findById(form.formSchemaId())
                .orElseThrow(() -> new IllegalStateException("The form schema is not visible."));
        ConfigFiles files = catalog.files()
                .orElseThrow(() -> new IllegalStateException("The department configuration has not been loaded."));
        JsonNode schema = departments
                .findById(stored.getDepartmentId())
                .flatMap(department -> files.department(department.getCode()))
                .flatMap(department -> department.test(form.testCode()))
                .map(test -> test.versions().get(stored.getVersion()))
                .map(ConfigFiles.FormVersion::schema)
                .orElseThrow(() -> new IllegalStateException("The form version is not in the configuration files."));
        return ImportProjections.of(schema, form.isolatesField());
    }

    @Override
    @Transactional(readOnly = true)
    public TestLabels labels(UUID departmentId) {
        Set<String> retired = retiredTestCodes(departmentId);
        Map<UUID, TestLabel> labels = new HashMap<>();
        tests.findByDepartmentIdOrderByCode(departmentId)
                .forEach(test -> labels.put(
                        test.getId(),
                        new TestLabel(
                                test.getCode(),
                                test.getName(),
                                test.getResultType() == ResultType.NUMERIC,
                                test.getUnit(),
                                test.getResultType() == ResultType.NUMERIC ? test.getDisplayDecimals() : null,
                                retired.contains(test.getCode()))));
        Map<UUID, Integer> versions = new HashMap<>();
        schemas.findByDepartmentId(departmentId).forEach(schema -> versions.put(schema.getId(), schema.getVersion()));
        return new TestLabels(labels, versions);
    }

    /**
     * The codes of the department's tests retired in its file (S2.15), from the loaded files; empty for a department the
     * (department-filtered) repository does not return.
     */
    private Set<String> retiredTestCodes(UUID departmentId) {
        ConfigFiles files = catalog.files()
                .orElseThrow(() -> new IllegalStateException("The department configuration has not been loaded."));
        Set<String> retired = new HashSet<>();
        departments
                .findById(departmentId)
                .flatMap(department -> files.department(department.getCode()))
                .ifPresent(file -> file.tests().stream()
                        .filter(ConfigFiles.TestFile::retired)
                        .forEach(test -> retired.add(test.code())));
        return retired;
    }

    /** The department, if the current scope may see it (the catalog is only read after that check). */
    private Optional<Department> visibleDepartment(UUID departmentId) {
        if (!AccessContextHolder.require().canSeeDepartment(departmentId)) {
            return Optional.empty();
        }
        return departments.findById(departmentId);
    }

    private static ResultForm form(TestView test) {
        return new ResultForm(
                test.id(),
                test.code(),
                test.name(),
                test.resultType() == ResultType.NUMERIC,
                test.unit(),
                test.displayDecimals(),
                test.formSchemaId(),
                test.formSchemaVersion(),
                test.valueField(),
                test.interpretationField(),
                test.isolatesField(),
                test.ranges(),
                test.plausibleRange(),
                test.retired());
    }

    /** Field path as in {@code config-fixtures/README.md}: required/additionalProperties name the property. */
    private static AttributeError normalised(Error error) {
        String location = error.getInstanceLocation().toString();
        boolean namesProperty =
                error.getKeyword().equals("required") || error.getKeyword().equals("additionalProperties");
        String pointer = namesProperty && error.getProperty() != null ? location + "/" + error.getProperty() : location;
        return new AttributeError(pointer, error.getKeyword(), location);
    }
}
