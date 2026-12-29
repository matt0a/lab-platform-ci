package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The config module's {@link IsolateVocabularies}: the tests with an {@code isolatesField} from the
 * {@link ConfigCatalog}, and every stored version of their forms from the (department-filtered) repository. Parsed
 * vocabularies are cached by form schema id: a published version never changes (checksum-checked at startup).
 */
@Service
class IsolateVocabulariesAdapter implements IsolateVocabularies {

    private final DepartmentRepository departments;
    private final FormSchemaRepository schemas;
    private final ConfigCatalog catalog;
    private final Map<UUID, Vocabulary> parsed = new ConcurrentHashMap<>();

    IsolateVocabulariesAdapter(DepartmentRepository departments, FormSchemaRepository schemas, ConfigCatalog catalog) {
        this.departments = departments;
        this.schemas = schemas;
        this.catalog = catalog;
    }

    @Override
    @Transactional(readOnly = true)
    public List<IsolateTest> forDepartment(UUID departmentId) {
        Objects.requireNonNull(departmentId, "departmentId");
        if (!AccessContextHolder.require().canSeeDepartment(departmentId)) {
            return List.of();
        }
        return departments
                .findById(departmentId)
                .map(department -> catalog.department(department).tests().stream()
                        .filter(test -> test.isolatesField() != null)
                        .map(test -> new IsolateTest(test.id(), test.code(), versions(test)))
                        .toList())
                .orElse(List.of());
    }

    private Map<UUID, Vocabulary> versions(ConfigCatalog.TestView test) {
        Map<UUID, Vocabulary> versions = new LinkedHashMap<>();
        schemas.findByTestDefinitionIdOrderByVersionAsc(test.id())
                .forEach(schema -> versions.put(
                        schema.getId(),
                        parsed.computeIfAbsent(
                                schema.getId(),
                                id -> IsolateVocabularyParser.parse(
                                        id, schema.getVersion(), schema.getSchema(), test.isolatesField()))));
        return versions;
    }
}
